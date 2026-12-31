/**
 * Dedicated Auto Position Tracking & Management Notification Formatter & FCM Dispatcher.
 *
 * Strict scope guarantees:
 * - Applies ONLY to confirmed Auto Position Tracking events (Binance & Bybit).
 * - Never modifies general trading signal notifications or cloud scanner notifications.
 * - Reuses existing `fcm_device_tokens` table & `FIREBASE_SERVICE_ACCOUNT` secret (free/$0).
 * - Displays exact trading pair & exchange (Binance/Bybit) on every notification.
 * - Displays actual closed percentage (%) ONLY on profit-taking events — NEVER monetary amounts.
 * - Prevents duplicate delivery via `notification_sent` atomic DB flag + deterministic `dedup_key`.
 */

import type { ExchangeId } from "./exchangeTypes.ts";
import type { PositionManagementEventType } from "./positionTracker.ts";

export const AUTO_POSITION_PUSH_EVENT_TYPES: ReadonlySet<PositionManagementEventType> = new Set([
    "AUTO_MANAGEMENT_ENABLED",
    "PARTIAL_CLOSE_COMPLETED",
    "TP1_COMPLETED",
    "TP2_COMPLETED",
    "TP3_COMPLETED",
    "BREAK_EVEN_ACTIVATED",
    "TRAILING_STOP_UPDATED",
    "STOP_LOSS_HIT",
    "FINAL_POSITION_CLOSED",
    "EXECUTION_FAILED",
    "EMERGENCY_STOP_ACTIVATED"
]);

const PRESERVE_SERVER_COPY_EVENT_TYPES: ReadonlySet<string> = new Set([
    "TRAILING_STOP_UPDATED",
    "EXECUTION_FAILED",
    "AUTO_MANAGEMENT_ENABLED",
    "EMERGENCY_STOP_ACTIVATED"
]);

export function formatExchangeLabel(exchange: ExchangeId | string): string {
    return String(exchange).trim().toUpperCase() === "BINANCE" ? "Binance" : "Bybit";
}

export function normalizeClosedPercent(closedQty: number, baseQty: number): number | null {
    if (!Number.isFinite(closedQty) || !Number.isFinite(baseQty) || closedQty <= 0 || baseQty <= 0) {
        return null;
    }
    const raw = (closedQty / baseQty) * 100;
    const clamped = Math.min(100, Math.max(0.1, raw));
    // Round to nearest integer when close to whole percent, else 1 decimal place
    const rounded1 = Math.round(clamped * 10) / 10;
    return Math.abs(rounded1 - Math.round(rounded1)) < 0.05 ? Math.round(rounded1) : rounded1;
}

export function formatClosedPercentText(closedPct: number | null | undefined): string | null {
    if (closedPct === null || closedPct === undefined || !Number.isFinite(closedPct) || closedPct <= 0) {
        return null;
    }
    const clamped = Math.min(100, Math.max(0.1, closedPct));
    const rounded = Math.abs(clamped - Math.round(clamped)) < 0.05
        ? String(Math.round(clamped))
        : (Math.round(clamped * 10) / 10).toFixed(1);
    return `${rounded}%`;
}

export function buildAutoPositionNotificationCopy(params: {
    eventType: PositionManagementEventType;
    symbol: string;
    exchange: ExchangeId | string;
    closedPct?: number | null;
}): { title: string; body: string } {
    const cleanSymbol = params.symbol.trim().toUpperCase();
    const exchangeLabel = formatExchangeLabel(params.exchange);
    const pctText = formatClosedPercentText(params.closedPct);

    switch (params.eventType) {
        case "PARTIAL_CLOSE_COMPLETED":
            return {
                title: pctText
                    ? `💰 ${cleanSymbol} – ${pctText} Position Closed`
                    : `💰 ${cleanSymbol} – Partial Profit Taken`,
                body: pctText
                    ? `Nice work! ${pctText} of your ${cleanSymbol} position was closed on ${exchangeLabel}.`
                    : `Nice work! Part of your ${cleanSymbol} position was closed on ${exchangeLabel}.`
            };
        case "TP1_COMPLETED":
            return {
                title: `🎯 ${cleanSymbol} – TP1 Achieved`,
                body: pctText
                    ? `Congrats! First take-profit target hit on ${exchangeLabel} (${pctText} closed).`
                    : `Congrats! First take-profit target confirmed on ${exchangeLabel}.`
            };
        case "TP2_COMPLETED":
            return {
                title: `🎯 ${cleanSymbol} – TP2 Achieved`,
                body: pctText
                    ? `Second take-profit target hit on ${exchangeLabel} (${pctText} closed).`
                    : `Second take-profit target confirmed on ${exchangeLabel}.`
            };
        case "TP3_COMPLETED":
            return {
                title: `🎯 ${cleanSymbol} – TP3 Achieved`,
                body: pctText
                    ? `Third take-profit target hit on ${exchangeLabel} (${pctText} closed).`
                    : `Third take-profit target confirmed on ${exchangeLabel}.`
            };
        case "BREAK_EVEN_ACTIVATED":
            return {
                title: `🛡️ ${cleanSymbol} – Stop Loss Moved to Entry`,
                body: `Capital protected! Stop Loss confirmed at Entry (Break-Even) on ${exchangeLabel}.`
            };
        case "TRAILING_STOP_UPDATED":
            return {
                title: `🛡️ ${cleanSymbol} – Stop Loss Updated`,
                body: `Verified Stop Loss updated on ${exchangeLabel}.`
            };
        case "STOP_LOSS_HIT":
            return {
                title: `🛑 ${cleanSymbol} – Stop Loss Hit`,
                body: `Exchange confirmed Stop Loss triggered and ${cleanSymbol} position closed on ${exchangeLabel}.`
            };
        case "FINAL_POSITION_CLOSED":
            return {
                title: `✅ ${cleanSymbol} – Final Position Closed`,
                body: `Your ${cleanSymbol} position is now completely closed on ${exchangeLabel}.`
            };
        case "AUTO_MANAGEMENT_ENABLED":
            return {
                title: `⚡ ${cleanSymbol} – Auto Management Enabled`,
                body: `Authorized FuturePlus to manage your ${cleanSymbol} position on ${exchangeLabel}.`
            };
        case "EXECUTION_FAILED":
            return {
                title: `⚠️ ${cleanSymbol} – Auto Action Failed`,
                body: `An automated action for ${cleanSymbol} failed on ${exchangeLabel}. Open Auto Management to review.`
            };
        case "EMERGENCY_STOP_ACTIVATED":
            return {
                title: "🚨 Emergency Stop Activated",
                body: "All automated execution halted immediately. Existing exchange SL/TP orders remain untouched."
            };
        default:
            return {
                title: `${cleanSymbol} – ${params.eventType.replace(/_/g, " ")}`,
                body: `Confirmed update for ${cleanSymbol} on ${exchangeLabel}.`
            };
    }
}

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
        { name: "RSASSA-PKCS1-v1_5", hash: { name: "SHA-256" } },
        false,
        ["sign"]
    );
}

let cachedToken: { token: string; clientEmail: string; expiresAtMs: number } | null = null;

async function getFcmAccessToken(clientEmail: string, privateKeyPem: string): Promise<string> {
    const nowMs = Date.now();
    if (cachedToken && cachedToken.clientEmail === clientEmail && cachedToken.expiresAtMs - nowMs > 60_000) {
        return cachedToken.token;
    }
    const now = Math.floor(nowMs / 1000);
    const header = base64url(JSON.stringify({ alg: "RS256", typ: "JWT" }));
    const claims = base64url(JSON.stringify({
        iss: clientEmail,
        scope: "https://www.googleapis.com/auth/firebase.messaging",
        aud: "https://oauth2.googleapis.com/token",
        exp: now + 3600,
        iat: now
    }));
    const signingInput = `${header}.${claims}`;
    const key = await importPrivateKey(privateKeyPem);
    const sig = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(signingInput));
    const jwt = `${signingInput}.${base64url(new Uint8Array(sig))}`;

    const resp = await fetch("https://oauth2.googleapis.com/token", {
        method: "POST",
        headers: { "Content-Type": "application/x-www-form-urlencoded" },
        body: new URLSearchParams({
            grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
            assertion: jwt
        }),
        signal: AbortSignal.timeout(5000)
    });
    if (!resp.ok) {
        throw new Error(`FCM OAuth token exchange failed (${resp.status})`);
    }
    const data = await resp.json() as { access_token?: string; expires_in?: number };
    if (!data.access_token) throw new Error("FCM OAuth missing access_token");
    const expiresInSec = Math.max(300, Number(data.expires_in ?? 3600) || 3600);
    cachedToken = { token: data.access_token, clientEmail, expiresAtMs: nowMs + (expiresInSec - 300) * 1000 };
    return data.access_token;
}

export interface AutoPositionPushDispatchResult {
    sentEvents: number;
    pendingEvents: number;
    skippedReason: string | null;
    lastError: string | null;
}

/**
 * Dispatches any unsent confirmed Auto Position Tracking events for a user via FCM v1.
 * Marks `notification_sent = true` strictly when at least one device accepted the message.
 * Surfaces explicit `skippedReason` / `lastError` diagnostics instead of failing silently.
 */
export async function dispatchPendingAutoPositionNotifications(params: {
    admin: any;
    userId: string;
}): Promise<AutoPositionPushDispatchResult> {
    const saEnv = (Deno.env.get("FIREBASE_SERVICE_ACCOUNT") ?? Deno.env.get("FIREBASE_SERVICE_ACCOUNT_JSON") ?? "").trim();
    if (!saEnv) {
        console.warn("[autoPositionNotifications] Skipped: FIREBASE_SERVICE_ACCOUNT secret not configured");
        return {
            sentEvents: 0,
            pendingEvents: 0,
            skippedReason: "FIREBASE_SERVICE_ACCOUNT_NOT_CONFIGURED",
            lastError: "FIREBASE_SERVICE_ACCOUNT secret is missing in Supabase Edge Functions."
        };
    }

    const { data: pendingEvents, error: evErr } = await params.admin
        .from("position_management_events")
        .select("id, user_id, position_key, dedup_key, event_type, exchange, symbol, title, body, payload, occurred_at_ms")
        .eq("user_id", params.userId)
        .eq("notification_sent", false)
        .in("event_type", [...AUTO_POSITION_PUSH_EVENT_TYPES])
        .order("occurred_at_ms", { ascending: true })
        .limit(20);

    if (evErr) {
        const msg = String(evErr.message ?? evErr);
        console.warn("[autoPositionNotifications] Event query failed:", msg);
        return { sentEvents: 0, pendingEvents: 0, skippedReason: "EVENT_QUERY_ERROR", lastError: msg.slice(0, 200) };
    }
    if (!Array.isArray(pendingEvents) || pendingEvents.length === 0) {
        return { sentEvents: 0, pendingEvents: 0, skippedReason: null, lastError: null };
    }

    const { data: tokenRows, error: tokenErr } = await params.admin
        .from("fcm_device_tokens")
        .select("fcm_token, notifications_enabled")
        .eq("user_id", params.userId)
        .eq("notifications_enabled", true);

    if (tokenErr) {
        const msg = String(tokenErr.message ?? tokenErr);
        console.warn("[autoPositionNotifications] Token query failed:", msg);
        return {
            sentEvents: 0,
            pendingEvents: pendingEvents.length,
            skippedReason: "TOKEN_QUERY_ERROR",
            lastError: msg.slice(0, 200)
        };
    }

    const tokens = (tokenRows ?? [])
        .map((t: any) => String(t?.fcm_token ?? "").trim())
        .filter((t: string) => t.length > 0);
    if (tokens.length === 0) {
        console.warn(`[autoPositionNotifications] Skipped: no active FCM tokens linked to user=${params.userId}`);
        return {
            sentEvents: 0,
            pendingEvents: pendingEvents.length,
            skippedReason: "NO_ACTIVE_DEVICE_TOKENS",
            lastError: "No active FCM device token is linked to this signed-in account."
        };
    }

    let sa: { client_email: string; private_key: string; project_id?: string };
    try {
        sa = JSON.parse(saEnv);
        if (!sa.client_email || !sa.private_key) throw new Error("Missing service account keys");
    } catch (err: unknown) {
        const msg = err instanceof Error ? err.message : String(err);
        console.warn("[autoPositionNotifications] Invalid FIREBASE_SERVICE_ACCOUNT JSON:", msg);
        return {
            sentEvents: 0,
            pendingEvents: pendingEvents.length,
            skippedReason: "INVALID_FIREBASE_SERVICE_ACCOUNT",
            lastError: msg.slice(0, 200)
        };
    }

    let accessToken: string;
    try {
        accessToken = await getFcmAccessToken(sa.client_email, sa.private_key);
    } catch (err: unknown) {
        const msg = err instanceof Error ? err.message : String(err);
        console.warn("[autoPositionNotifications] FCM OAuth failed:", msg);
        return {
            sentEvents: 0,
            pendingEvents: pendingEvents.length,
            skippedReason: "FCM_OAUTH_FAILED",
            lastError: msg.slice(0, 200)
        };
    }

    const projectId = sa.project_id || "futurespulse-1cf9b";
    const endpoint = `https://fcm.googleapis.com/v1/projects/${projectId}/messages:send`;
    let sentEvents = 0;
    let lastError: string | null = null;
    let lastSkippedReason: string | null = null;

    for (const ev of pendingEvents) {
        const evType = String(ev.event_type ?? "").trim().toUpperCase() as PositionManagementEventType;
        const allowBlankSymbol = evType === "EMERGENCY_STOP_ACTIVATED";
        const cleanSymbol = String(ev.symbol ?? "").trim().toUpperCase();
        if (!cleanSymbol && !allowBlankSymbol) continue;

        const exchange = String(ev.exchange ?? "BYBIT").trim().toUpperCase();
        const closedPctRaw = Number((ev.payload as Record<string, unknown> | null)?.closedPct);
        const closedPct = Number.isFinite(closedPctRaw) && closedPctRaw > 0 ? closedPctRaw : null;
        const closedPctStr = closedPct !== null ? String(closedPct) : "";

        const fallbackCopy = buildAutoPositionNotificationCopy({
            eventType: evType,
            symbol: cleanSymbol || "GLOBAL",
            exchange,
            closedPct
        });
        const useServerCopy = PRESERVE_SERVER_COPY_EVENT_TYPES.has(evType);
        const msgTitle = useServerCopy && String(ev.title ?? "").trim().length > 0
            ? String(ev.title).trim()
            : fallbackCopy.title;
        const msgBody = useServerCopy && String(ev.body ?? "").trim().length > 0
            ? String(ev.body).trim()
            : fallbackCopy.body;

        let acceptedCount = 0;
        for (const token of tokens) {
            const message = {
                message: {
                    token,
                    android: {
                        priority: "high",
                        ttl: "3600s"
                    },
                    data: {
                        message_category: "AUTO_POSITION_EVENT",
                        event_type: evType,
                        dedup_key: String(ev.dedup_key),
                        position_key: String(ev.position_key),
                        symbol: cleanSymbol,
                        exchange,
                        closed_pct: closedPctStr,
                        title: msgTitle,
                        body: msgBody,
                        occurred_at_ms: String(ev.occurred_at_ms ?? Date.now()),
                        channel_id: "futures_auto_management"
                    }
                }
            };
            const resp = await fetch(endpoint, {
                method: "POST",
                headers: {
                    Authorization: `Bearer ${accessToken}`,
                    "Content-Type": "application/json"
                },
                body: JSON.stringify(message),
                signal: AbortSignal.timeout(5000)
            }).catch((err: unknown) => {
                lastError = err instanceof Error ? err.message : String(err);
                lastSkippedReason = "FCM_NETWORK_ERROR";
                console.warn("[autoPositionNotifications] FCM fetch error:", lastError);
                return null;
            });

            if (resp?.ok) {
                acceptedCount++;
            } else if (resp) {
                const errText = await resp.text().catch(() => "");
                const isUnregistered = resp.status === 404 || /UNREGISTERED|Requested entity was not found/i.test(errText);
                lastError = `FCM HTTP ${resp.status}: ${errText.slice(0, 160)}`;
                lastSkippedReason = isUnregistered ? "FCM_TOKEN_UNREGISTERED" : `FCM_HTTP_${resp.status}`;
                console.warn("[autoPositionNotifications] FCM rejected message:", lastError);
                if (isUnregistered) {
                    await params.admin
                        .from("fcm_device_tokens")
                        .update({ notifications_enabled: false })
                        .eq("fcm_token", token)
                        .eq("user_id", params.userId);
                }
            }
        }

        if (acceptedCount > 0) {
            const { error: updErr } = await params.admin
                .from("position_management_events")
                .update({ notification_sent: true })
                .eq("id", ev.id)
                .eq("user_id", params.userId);
            if (updErr) {
                console.warn("[autoPositionNotifications] Failed marking notification_sent:", updErr.message);
            }
            sentEvents++;
        }
    }

    return {
        sentEvents,
        pendingEvents: pendingEvents.length - sentEvents,
        skippedReason: sentEvents > 0 ? null : lastSkippedReason,
        lastError: sentEvents > 0 ? null : lastError
    };
}
