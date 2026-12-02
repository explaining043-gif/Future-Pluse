import { createClient } from "npm:@supabase/supabase-js@2";
import { isServiceRoleAuthorized } from "../_shared/auth.ts";

function base64url(input: Uint8Array | string): string {
    const bytes = typeof input === "string" ? new TextEncoder().encode(input) : input;
    let binary = "";
    for (let i = 0; i < bytes.length; i++) binary += String.fromCharCode(bytes[i]);
    return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

async function importPrivateKey(pem: string): Promise<CryptoKey> {
    const cleanPem = pem
        .replace(/-----BEGIN PRIVATE KEY-----/, "")
        .replace(/-----END PRIVATE KEY-----/, "")
        .replace(/\\n/g, "")
        .replace(/\s+/g, "");
    const binaryDer = Uint8Array.from(atob(cleanPem), (c) => c.charCodeAt(0));

    return await crypto.subtle.importKey(
        "pkcs8",
        binaryDer.buffer,
        {
            name: "RSASSA-PKCS1-v1_5",
            hash: { name: "SHA-256" }
        },
        false,
        ["sign"]
    );
}

async function getGoogleAccessToken(clientEmail: string, privateKeyPem: string): Promise<string> {
    const now = Math.floor(Date.now() / 1000);
    const header = { alg: "RS256", typ: "JWT" };
    const claimSet = {
        iss: clientEmail,
        scope: "https://www.googleapis.com/auth/firebase.messaging",
        aud: "https://oauth2.googleapis.com/token",
        exp: now + 3600,
        iat: now
    };

    const encodedHeader = base64url(JSON.stringify(header));
    const encodedClaimSet = base64url(JSON.stringify(claimSet));
    const signingInput = `${encodedHeader}.${encodedClaimSet}`;

    const key = await importPrivateKey(privateKeyPem);
    const signature = await crypto.subtle.sign(
        "RSASSA-PKCS1-v1_5",
        key,
        new TextEncoder().encode(signingInput)
    );
    const jwt = `${signingInput}.${base64url(new Uint8Array(signature))}`;

    const tokenRes = await fetch("https://oauth2.googleapis.com/token", {
        method: "POST",
        headers: { "Content-Type": "application/x-www-form-urlencoded" },
        body: new URLSearchParams({
            grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
            assertion: jwt
        })
    });

    if (!tokenRes.ok) {
        const errText = await tokenRes.text();
        throw new Error(`OAuth token exchange failed: ${tokenRes.status} ${errText}`);
    }

    const tokenData = await tokenRes.json();
    if (!tokenData.access_token) {
        throw new Error("OAuth response missing access_token");
    }
    return tokenData.access_token;
}

function asFcmStr(v: unknown, fallback = ""): string {
    if (v === null || v === undefined) return fallback;
    return String(v);
}

Deno.serve(async (req) => {
    try {
        const supabaseUrl = Deno.env.get("SUPABASE_URL");
        const supabaseServiceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
        if (!supabaseUrl || !supabaseServiceKey) {
            return new Response(JSON.stringify({ error: "Missing Supabase environment variables" }), {
                headers: { "Content-Type": "application/json" },
                status: 500
            });
        }

        if (!(await isServiceRoleAuthorized(req, supabaseUrl, supabaseServiceKey))) {
            return new Response(JSON.stringify({ error: "Unauthorized: service_role authorization required" }), {
                headers: { "Content-Type": "application/json" },
                status: 401
            });
        }

        const saEnv = Deno.env.get("FIREBASE_SERVICE_ACCOUNT");
        if (!saEnv || !saEnv.trim()) {
            return new Response(JSON.stringify({
                error: "FIREBASE_SERVICE_ACCOUNT secret not configured; outbox events retained in PENDING/RETRY"
            }), {
                headers: { "Content-Type": "application/json" },
                status: 503
            });
        }

        let projectId = "futurespulse-1cf9b";
        let accessToken: string;
        try {
            const sa = JSON.parse(saEnv);
            if (!sa.client_email || !sa.private_key) {
                throw new Error("Service account JSON missing client_email or private_key");
            }
            projectId = sa.project_id || projectId;
            accessToken = await getGoogleAccessToken(sa.client_email, sa.private_key);
        } catch (authErr: any) {
            return new Response(JSON.stringify({
                error: `FIREBASE_SERVICE_ACCOUNT OAuth failed: ${authErr.message}`
            }), {
                headers: { "Content-Type": "application/json" },
                status: 503
            });
        }

        const supabase = createClient(supabaseUrl, supabaseServiceKey);

        let body: { signalIds?: string[]; mode?: string; limit?: number } = {};
        try {
            if (req.method === "POST") {
                const raw = await req.text();
                if (raw.trim().length > 0) body = JSON.parse(raw);
            }
        } catch {
            // Ignore empty/non-JSON body
        }

        const nowMs = Date.now();
        const nowIso = new Date(nowMs).toISOString();

        // 0. If explicit signalIds are provided, ensure outbox rows exist idempotently first
        if (Array.isArray(body.signalIds) && body.signalIds.length > 0) {
            await supabase.rpc("enqueue_signal_outbox_events", {
                p_signal_ids: body.signalIds.slice(0, 100)
            });
        }

        // 1. Mark overdue PENDING/RETRY rows EXPIRED so expired setups are not pushed stale
        await supabase
            .from("notification_outbox")
            .update({ status: "EXPIRED", updated_at: nowIso })
            .in("status", ["PENDING", "RETRY"])
            .lte("expires_at", nowIso);

        // 2. Load due PENDING/RETRY outbox rows
        const maxBatch = Math.max(1, Math.min(100, Number(body.limit ?? 50) || 50));
        let outboxQuery = supabase
            .from("notification_outbox")
            .select("*")
            .in("status", ["PENDING", "RETRY"])
            .lte("next_retry_at", nowIso)
            .gt("expires_at", nowIso)
            .order("created_at", { ascending: true })
            .limit(maxBatch);

        if (Array.isArray(body.signalIds) && body.signalIds.length > 0) {
            outboxQuery = outboxQuery.in("signal_id", body.signalIds.slice(0, 100));
        }

        const { data: dueEvents, error: outboxErr } = await outboxQuery;
        if (outboxErr) {
            throw new Error(`Failed to fetch notification_outbox: ${outboxErr.message}`);
        }
        if (!dueEvents || dueEvents.length === 0) {
            return new Response(JSON.stringify({ message: "No due notification outbox events", sentCount: 0 }), {
                headers: { "Content-Type": "application/json" },
                status: 200
            });
        }

        // 3. Load associated canonical signals and device tokens
        const signalIds = [...new Set(dueEvents.map((e: any) => e.signal_id))];
        const deviceIds = [...new Set(dueEvents.map((e: any) => e.device_id))];

        const [{ data: signalRows }, { data: tokenRows }] = await Promise.all([
            supabase.from("trading_signals").select("*").in("signal_id", signalIds),
            supabase.from("fcm_device_tokens").select("device_id, fcm_token, notifications_enabled").in("device_id", deviceIds)
        ]);

        const signalMap = new Map<string, any>((signalRows ?? []).map((s: any) => [s.signal_id, s]));
        const tokenMap = new Map<string, any>((tokenRows ?? []).map((t: any) => [t.device_id, t]));

        let sentCount = 0;
        let retryCount = 0;
        let failedCount = 0;
        let skippedCount = 0;

        for (const ev of dueEvents) {
            // Atomically claim this outbox row so concurrent invocations never double-send
            const nextAttempt = Number(ev.attempt_count ?? 0) + 1;
            const maxAttempts = Number(ev.max_attempts ?? 5);
            const { data: claimedRow } = await supabase
                .from("notification_outbox")
                .update({
                    status: "SENDING",
                    attempt_count: nextAttempt,
                    updated_at: new Date().toISOString()
                })
                .eq("event_id", ev.event_id)
                .in("status", ["PENDING", "RETRY"])
                .select("*")
                .maybeSingle();

            if (!claimedRow) {
                skippedCount++;
                continue;
            }

            const sig = signalMap.get(ev.signal_id);
            const tok = tokenMap.get(ev.device_id);
            if (!sig || !tok || !tok.notifications_enabled || !tok.fcm_token) {
                await supabase
                    .from("notification_outbox")
                    .update({
                        status: "FAILED",
                        last_error: !sig
                            ? "Missing canonical trading_signal"
                            : "Device token missing or notifications disabled",
                        updated_at: new Date().toISOString()
                    })
                    .eq("event_id", ev.event_id);
                failedCount++;
                continue;
            }

            let httpCode: number | null = null;
            let errorMsg: string | null = null;
            let fcmMessageId: string | null = null;
            let finalOutboxStatus: "SENT" | "RETRY" | "FAILED" = "FAILED";

            try {
                const dirLabel = sig.direction === "CONFIRMED_LONG" ? "LONG" : "SHORT";
                const reasonShort = sig.signal_reason ? ` | ${String(sig.signal_reason).slice(0, 80)}` : "";
                const fcmPayload = {
                    message: {
                        token: tok.fcm_token,
                        android: {
                            priority: "high"
                        },
                        notification: {
                            title: `FuturesPulse: ${dirLabel} ${sig.symbol} (${sig.entry_timeframe})`,
                            body: `Entry: ${sig.entry_price} | Score: ${sig.confidence_score}/100 | TP1: ${sig.tp1} | SL: ${sig.stop_loss}${reasonShort}`
                        },
                        data: {
                            type: "SIGNAL_ALERT",
                            event_id: asFcmStr(ev.event_id),
                            signal_id: asFcmStr(sig.signal_id),
                            symbol: asFcmStr(sig.symbol),
                            direction: asFcmStr(sig.direction),
                            timeframe: asFcmStr(sig.entry_timeframe),
                            entry_price: asFcmStr(sig.entry_price),
                            entry_zone_low: asFcmStr(sig.entry_zone_low),
                            entry_zone_high: asFcmStr(sig.entry_zone_high),
                            stop_loss: asFcmStr(sig.stop_loss),
                            tp1: asFcmStr(sig.tp1),
                            tp2: asFcmStr(sig.tp2),
                            tp3: asFcmStr(sig.tp3),
                            confidence: asFcmStr(sig.confidence_score),
                            signal_quality: asFcmStr(sig.signal_quality),
                            regime: asFcmStr(sig.regime),
                            signal_reason: asFcmStr(sig.signal_reason).slice(0, 350),
                            invalidation_condition: asFcmStr(sig.invalidation_condition).slice(0, 300),
                            score_summary: asFcmStr(sig.score_summary).slice(0, 250),
                            candle_confirmation_time_ms: asFcmStr(sig.candle_confirmation_time_ms),
                            expires_at_ms: asFcmStr(sig.expires_at_ms)
                        }
                    }
                };

                const fcmRes = await fetch(`https://fcm.googleapis.com/v1/projects/${projectId}/messages:send`, {
                    method: "POST",
                    headers: {
                        "Content-Type": "application/json",
                        "Authorization": `Bearer ${accessToken}`
                    },
                    body: JSON.stringify(fcmPayload),
                    signal: AbortSignal.timeout(10_000)
                });

                httpCode = fcmRes.status;
                const respText = await fcmRes.text();
                if (fcmRes.ok) {
                    const parsed = JSON.parse(respText || "{}");
                    fcmMessageId = typeof parsed?.name === "string" ? parsed.name : null;
                    finalOutboxStatus = "SENT";
                    sentCount++;
                } else {
                    errorMsg = respText.slice(0, 500);
                    const isUnregistered = fcmRes.status === 404 ||
                        errorMsg.includes("UNREGISTERED") ||
                        errorMsg.includes("INVALID_ARGUMENT") ||
                        errorMsg.includes("SENDER_ID_MISMATCH");

                    if (isUnregistered) {
                        await supabase
                            .from("fcm_device_tokens")
                            .update({ notifications_enabled: false, updated_at: new Date().toISOString() })
                            .eq("device_id", tok.device_id);
                        finalOutboxStatus = "FAILED";
                        failedCount++;
                    } else if (nextAttempt >= maxAttempts) {
                        finalOutboxStatus = "FAILED";
                        failedCount++;
                    } else {
                        finalOutboxStatus = "RETRY";
                        retryCount++;
                    }
                }
            } catch (e: any) {
                errorMsg = e?.message ?? String(e);
                if (nextAttempt >= maxAttempts) {
                    finalOutboxStatus = "FAILED";
                    failedCount++;
                } else {
                    finalOutboxStatus = "RETRY";
                    retryCount++;
                }
            }

            const updateTimeIso = new Date().toISOString();
            const backoffSec = Math.min(600, 30 * Math.pow(2, Math.max(0, nextAttempt - 1)));
            const nextRetryIso = new Date(Date.now() + backoffSec * 1000).toISOString();

            await supabase
                .from("notification_outbox")
                .update({
                    status: finalOutboxStatus,
                    http_status_code: httpCode,
                    fcm_message_id: fcmMessageId,
                    last_error: errorMsg,
                    sent_at: finalOutboxStatus === "SENT" ? updateTimeIso : null,
                    next_retry_at: finalOutboxStatus === "RETRY" ? nextRetryIso : claimedRow.next_retry_at,
                    updated_at: updateTimeIso
                })
                .eq("event_id", ev.event_id);

            await supabase.from("signal_notification_logs").insert({
                signal_id: sig.signal_id,
                device_id: tok.device_id,
                status: finalOutboxStatus,
                http_status_code: httpCode,
                error_message: errorMsg,
                sent_at: finalOutboxStatus === "SENT" ? updateTimeIso : null
            });
        }

        return new Response(JSON.stringify({
            success: true,
            processed: dueEvents.length,
            sentCount,
            retryCount,
            failedCount,
            skippedCount
        }), {
            headers: { "Content-Type": "application/json" },
            status: 200
        });
    } catch (err: any) {
        return new Response(JSON.stringify({ error: err?.message ?? String(err) }), {
            headers: { "Content-Type": "application/json" },
            status: 500
        });
    }
});
