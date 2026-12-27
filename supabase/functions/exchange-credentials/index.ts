import { createClient } from "npm:@supabase/supabase-js@2";
import { BinanceFuturesAdapter } from "../_shared/binanceFuturesAdapter.ts";
import { BybitV5Adapter } from "../_shared/bybitV5Adapter.ts";
import {
    encryptCredentialsPayload,
    maskApiKey
} from "../_shared/cryptoSigning.ts";
import type { ExchangeEnvironment, ExchangeId } from "../_shared/exchangeTypes.ts";
import { createFunctionLogger, sanitizeLogMessage } from "../_shared/logger.ts";

const CORS_HEADERS = {
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
    "Access-Control-Allow-Methods": "GET, POST, DELETE, OPTIONS"
};

function jsonResponse(body: unknown, status: number, extraHeaders: Record<string, string> = {}): Response {
    return new Response(JSON.stringify(body), {
        status,
        headers: {
            "Content-Type": "application/json",
            ...CORS_HEADERS,
            ...extraHeaders
        }
    });
}

async function resolveAuthenticatedUser(
    req: Request,
    supabaseUrl: string,
    supabaseAnonKey: string
): Promise<{ userId: string | null; error: string | null }> {
    const authHeader = req.headers.get("authorization") ?? req.headers.get("Authorization") ?? "";
    const token = authHeader.replace(/^\s*Bearer\s+/i, "").trim();
    if (!token) return { userId: null, error: "Missing bearer session token" };

    const authClient = createClient(supabaseUrl, supabaseAnonKey, {
        global: { headers: { Authorization: `Bearer ${token}` } },
        auth: { persistSession: false }
    });
    const { data, error } = await authClient.auth.getUser(token);
    if (error || !data?.user?.id) {
        return { userId: null, error: "Invalid or expired user session" };
    }
    return { userId: data.user.id, error: null };
}

Deno.serve(async (req) => {
    if (req.method === "OPTIONS") {
        return new Response("ok", { headers: CORS_HEADERS });
    }
    const logger = createFunctionLogger("exchange-credentials", req);
    try {
        const supabaseUrl = (Deno.env.get("SUPABASE_URL") ?? "").trim().replace(/\/+$/, "");
        const serviceKey = (Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "").trim();
        const anonKey = (Deno.env.get("SUPABASE_ANON_KEY") ?? serviceKey).trim();
        const masterKey = (Deno.env.get("EXCHANGE_CREDENTIALS_MASTER_KEY") ?? "").trim();

        if (!supabaseUrl || !serviceKey) {
            return jsonResponse({ error: "Server configuration incomplete" }, 500);
        }

        const { userId, error: authErr } = await resolveAuthenticatedUser(req, supabaseUrl, anonKey);
        if (!userId) {
            return jsonResponse({ error: authErr ?? "Unauthorized" }, 401);
        }

        const admin = createClient(supabaseUrl, serviceKey, { auth: { persistSession: false } });

        // GET: return masked metadata only — NEVER returns apiKey or apiSecret ciphertext
        if (req.method === "GET") {
            const { data, error } = await admin
                .from("exchange_credentials")
                .select("id, exchange, environment, api_key_masked, key_version, trade_only_confirmed, withdrawals_disabled_confirmed, ip_whitelist_recommended_ack, connection_status, position_mode, last_verified_at, last_error, migrated_from_device, updated_at")
                .eq("user_id", userId)
                .order("exchange", { ascending: true });
            if (error) {
                return jsonResponse({ error: sanitizeLogMessage(error.message) }, 500);
            }
            return jsonResponse({ credentials: data ?? [] }, 200);
        }

        // DELETE: remove credentials for a specific exchange + environment owned by caller
        if (req.method === "DELETE") {
            const url = new URL(req.url);
            const exchange = (url.searchParams.get("exchange") ?? "").trim().toUpperCase();
            const env = (url.searchParams.get("environment") ?? "TESTNET").trim().toUpperCase();
            if ((exchange !== "BINANCE" && exchange !== "BYBIT") ||
                (env !== "DEMO" && env !== "TESTNET" && env !== "LIVE")) {
                return jsonResponse({ error: "Valid exchange and environment required" }, 400);
            }
            const { error } = await admin
                .from("exchange_credentials")
                .delete()
                .eq("user_id", userId)
                .eq("exchange", exchange)
                .eq("environment", env);
            if (error) {
                return jsonResponse({ error: sanitizeLogMessage(error.message) }, 500);
            }
            // Automatically switch off that exchange's automation flag when credentials are removed
            const disableCol = exchange === "BINANCE" ? { binance_enabled: false } : { bybit_enabled: false };
            await admin
                .from("auto_management_settings")
                .update({ ...disableCol, updated_at: new Date().toISOString() })
                .eq("user_id", userId);
            return jsonResponse({ deleted: true, exchange, environment: env }, 200);
        }

        // POST: save/rotate/verify trade-only API credentials encrypted with AES-256-GCM
        if (req.method === "POST") {
            if (masterKey.length < 32) {
                return jsonResponse({
                    error: "EXCHANGE_CREDENTIALS_MASTER_KEY secret (>= 32 chars) must be configured in Supabase Edge Function Secrets before saving exchange keys."
                }, 503);
            }

            const body = await req.json().catch(() => null) as Record<string, unknown> | null;
            if (!body) return jsonResponse({ error: "Invalid JSON body" }, 400);

            const exchange = String(body.exchange ?? "").trim().toUpperCase() as ExchangeId;
            const environment = String(body.environment ?? "TESTNET").trim().toUpperCase() as ExchangeEnvironment;
            const apiKey = String(body.apiKey ?? "").trim();
            const apiSecret = String(body.apiSecret ?? "").trim();
            const tradeOnlyConfirmed = body.tradeOnlyConfirmed === true;
            const withdrawalsDisabledConfirmed = body.withdrawalsDisabledConfirmed === true;
            const ipWhitelistAck = body.ipWhitelistAck === true;
            const migratedFromDevice = body.migratedFromDevice === true;

            if (exchange !== "BINANCE" && exchange !== "BYBIT") {
                return jsonResponse({ error: "exchange must be BINANCE or BYBIT" }, 400);
            }
            if (environment !== "DEMO" && environment !== "TESTNET" && environment !== "LIVE") {
                return jsonResponse({ error: "environment must be DEMO, TESTNET, or LIVE" }, 400);
            }
            if (apiKey.length < 8 || apiSecret.length < 12) {
                return jsonResponse({ error: "API key and secret appear invalid" }, 400);
            }
            if (!tradeOnlyConfirmed || !withdrawalsDisabledConfirmed) {
                return jsonResponse({
                    error: "Security requirement: confirm trade-only permissions and disabled withdrawals before storing exchange keys."
                }, 400);
            }

            // Verify read-only connectivity FIRST (never places an order)
            const probe = exchange === "BINANCE"
                ? await new BinanceFuturesAdapter({ exchange, environment, apiKey, apiSecret }).checkPermissionsAndConnectivity()
                : await new BybitV5Adapter({ exchange, environment, apiKey, apiSecret }).checkPermissionsAndConnectivity();

            if (!probe.connected) {
                return jsonResponse({
                    verified: false,
                    error: sanitizeLogMessage(probe.error ?? "Exchange connectivity verification failed"),
                    exchange,
                    environment
                }, 400);
            }

            // Encrypt credentials with AES-256-GCM before DB persistence
            const envelope = await encryptCredentialsPayload(
                JSON.stringify({ apiKey, apiSecret }),
                masterKey
            );
            const masked = maskApiKey(apiKey);
            const nowIso = new Date().toISOString();

            const { error: upsertErr } = await admin
                .from("exchange_credentials")
                .upsert({
                    user_id: userId,
                    exchange,
                    environment,
                    api_key_masked: masked,
                    encrypted_payload: envelope,
                    trade_only_confirmed: tradeOnlyConfirmed,
                    withdrawals_disabled_confirmed: withdrawalsDisabledConfirmed,
                    ip_whitelist_recommended_ack: ipWhitelistAck,
                    connection_status: "CONNECTED",
                    position_mode: probe.positionMode,
                    last_verified_at: nowIso,
                    last_error: null,
                    migrated_from_device: migratedFromDevice,
                    updated_at: nowIso
                }, { onConflict: "user_id,exchange,environment" });

            if (upsertErr) {
                return jsonResponse({ error: sanitizeLogMessage(upsertErr.message) }, 500);
            }

            // Never auto-switch to LIVE, and never flip automation switches ON.
            // Keep settings.environment aligned with newly connected DEMO/TESTNET keys so Sync immediately finds them.
            if (environment === "DEMO" || environment === "TESTNET") {
                const { data: existingSettings } = await admin
                    .from("auto_management_settings")
                    .select("user_id")
                    .eq("user_id", userId)
                    .maybeSingle();
                if (existingSettings?.user_id) {
                    await admin
                        .from("auto_management_settings")
                        .update({ environment, updated_at: nowIso })
                        .eq("user_id", userId);
                } else {
                    await admin
                        .from("auto_management_settings")
                        .insert({ user_id: userId, environment, updated_at: nowIso });
                }
            }

            await admin.from("management_audit_logs").insert({
                user_id: userId,
                exchange,
                environment,
                action_type: migratedFromDevice ? "CREDENTIAL_MIGRATED_SERVER_SIDE" : "CREDENTIAL_SAVED_SERVER_SIDE",
                outcome: "CONFIRMED",
                reason: `Verified ${exchange} (${environment}) trade-only key (${masked}) stored with AES-256-GCM encryption.`
            });

            logger.info("credential_saved", `Saved verified ${exchange} ${environment} metadata`);

            return jsonResponse({
                verified: true,
                exchange,
                environment,
                apiKeyMasked: masked,
                connectionStatus: "CONNECTED",
                positionMode: probe.positionMode,
                migratedFromDevice,
                verifiedAt: nowIso
            }, 200);
        }

        return jsonResponse({ error: "Method not allowed" }, 405);
    } catch (err: unknown) {
        logger.error("exchange_credentials_err", "EXCHANGE_CRED_ERROR", sanitizeLogMessage(err));
        return jsonResponse({ error: "Internal credential service error" }, 500);
    }
});
