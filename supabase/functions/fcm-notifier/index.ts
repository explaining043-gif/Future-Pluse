import { createClient } from "npm:@supabase/supabase-js@2";
import { isServiceRoleAuthorized } from "../_shared/auth.ts";
import {
    buildHighPriorityDataFcmPayload,
    checkFcmSignalEligibility
} from "../_shared/fcmPayload.ts";
import { createFunctionLogger, persistExecutionLog, sanitizeLogMessage } from "../_shared/logger.ts";
import {
    defaultEngineSelection,
    filterOutboxRecipientByEngine,
    mapPreferenceRowToSelection,
    type EngineSelectionRecord
} from "../_shared/engineRouter.ts";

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

let cachedOAuthToken: { token: string; clientEmail: string; expiresAtMs: number } | null = null;

async function getGoogleAccessToken(clientEmail: string, privateKeyPem: string): Promise<string> {
    const nowMs = Date.now();
    if (
        cachedOAuthToken &&
        cachedOAuthToken.clientEmail === clientEmail &&
        cachedOAuthToken.expiresAtMs - nowMs > 60_000
    ) {
        return cachedOAuthToken.token;
    }

    const now = Math.floor(nowMs / 1000);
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
        }),
        signal: AbortSignal.timeout(5000)
    });

    if (!tokenRes.ok) {
        const errText = await tokenRes.text();
        throw new Error(`OAuth token exchange failed: ${tokenRes.status} ${errText}`);
    }

    const tokenData = await tokenRes.json();
    if (!tokenData.access_token) {
        throw new Error("OAuth response missing access_token");
    }
    const expiresInSec = Math.max(300, Number(tokenData.expires_in ?? 3600) || 3600);
    cachedOAuthToken = {
        token: tokenData.access_token,
        clientEmail,
        expiresAtMs: nowMs + (expiresInSec - 300) * 1000
    };
    return tokenData.access_token;
}

Deno.serve(async (req) => {
    const logger = createFunctionLogger("fcm-notifier", req);
    let supabase: ReturnType<typeof createClient> | null = null;
    try {
        const supabaseUrl = (Deno.env.get("SUPABASE_URL") ?? "").trim().replace(/\/+$/, "");
        const supabaseServiceKey = (Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "").trim();
        if (!supabaseUrl || !supabaseServiceKey) {
            logger.error("env_check", "MISSING_ENV_VARS", "Missing SUPABASE_URL or SUPABASE_SERVICE_ROLE_KEY", {
                httpStatus: 500
            });
            return new Response(JSON.stringify({
                error: "Missing Supabase environment variables",
                requestId: logger.requestId,
                executionId: logger.executionId
            }), {
                headers: logger.responseHeaders(),
                status: 500
            });
        }

        if (!(await isServiceRoleAuthorized(req, supabaseUrl, supabaseServiceKey))) {
            logger.warn("authorize_caller", "UNAUTHORIZED_CALLER", "Rejected fcm-notifier caller: service_role authorization required", {
                httpStatus: 401
            });
            return new Response(JSON.stringify({
                error: "Unauthorized: service_role authorization required",
                requestId: logger.requestId,
                executionId: logger.executionId
            }), {
                headers: logger.responseHeaders(),
                status: 401
            });
        }

        const saEnv = (Deno.env.get("FIREBASE_SERVICE_ACCOUNT") ?? Deno.env.get("FIREBASE_SERVICE_ACCOUNT_JSON") ?? "").trim();
        if (!saEnv) {
            logger.warn("fcm_credentials", "MISSING_FIREBASE_SERVICE_ACCOUNT", "FIREBASE_SERVICE_ACCOUNT secret not configured; outbox events retained in PENDING/RETRY", {
                httpStatus: 503
            });
            return new Response(JSON.stringify({
                error: "FIREBASE_SERVICE_ACCOUNT secret not configured; outbox events retained in PENDING/RETRY",
                requestId: logger.requestId,
                executionId: logger.executionId
            }), {
                headers: logger.responseHeaders(),
                status: 503
            });
        }

        let serviceAccount: { client_email: string; private_key: string; project_id?: string };
        try {
            const sa = JSON.parse(saEnv);
            if (!sa.client_email || !sa.private_key) {
                throw new Error("Service account JSON missing client_email or private_key");
            }
            serviceAccount = sa;
        } catch (authErr: any) {
            logger.error("fcm_oauth", "FIREBASE_OAUTH_FAILED", `FIREBASE_SERVICE_ACCOUNT JSON invalid: ${sanitizeLogMessage(authErr)}`, {
                httpStatus: 503
            });
            return new Response(JSON.stringify({
                error: `FIREBASE_SERVICE_ACCOUNT invalid: ${sanitizeLogMessage(authErr)}`,
                requestId: logger.requestId,
                executionId: logger.executionId
            }), {
                headers: logger.responseHeaders(),
                status: 503
            });
        }

        supabase = createClient(supabaseUrl, supabaseServiceKey);

        let body: { signalIds?: string[]; mode?: string; limit?: number } = {};
        try {
            if (req.method === "POST") {
                const raw = await req.text();
                if (raw.trim().length > 0) body = JSON.parse(raw);
            }
        } catch (parseErr) {
            logger.warn("parse_body", "INVALID_JSON_BODY", `Ignored malformed JSON body: ${sanitizeLogMessage(parseErr)}`, {
                httpStatus: 200
            });
        }

        const nowMs = Date.now();
        const nowIso = new Date(nowMs).toISOString();

        // 0. If explicit signalIds are provided, ensure outbox rows exist idempotently first
        if (Array.isArray(body.signalIds) && body.signalIds.length > 0) {
            const { error: enqErr } = await supabase.rpc("enqueue_signal_outbox_events", {
                p_signal_ids: body.signalIds.slice(0, 100)
            });
            if (enqErr) {
                logger.warn("enqueue_signal_outbox", "RPC_ENQUEUE_OUTBOX_WARN", enqErr.message, {
                    httpStatus: 500
                });
            }
        }

        // 1. Mark overdue PENDING/RETRY rows EXPIRED so expired setups are not pushed stale
        const { error: expireErr } = await supabase
            .from("notification_outbox")
            .update({ status: "EXPIRED", updated_at: nowIso })
            .in("status", ["PENDING", "RETRY"])
            .lte("expires_at", nowIso);
        if (expireErr) {
            logger.warn("expire_outbox_rows", "OUTBOX_EXPIRE_WARN", expireErr.message);
        }

        // 2. Load due PENDING/RETRY outbox rows (bounded batch so Edge invocation always finishes fast)
        const maxBatch = Math.max(1, Math.min(50, Number(body.limit ?? 20) || 20));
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
            logger.info("fetch_due_outbox", "No due notification outbox events", { httpStatus: 200 });
            return new Response(JSON.stringify({
                message: "No due notification outbox events",
                sentCount: 0,
                requestId: logger.requestId,
                executionId: logger.executionId
            }), {
                headers: logger.responseHeaders(),
                status: 200
            });
        }

        // Obtain Google OAuth token only when there are actually due events to send
        const projectId = serviceAccount.project_id || "futurespulse-1cf9b";
        let accessToken: string;
        try {
            accessToken = await getGoogleAccessToken(serviceAccount.client_email, serviceAccount.private_key);
        } catch (authErr: any) {
            logger.error("fcm_oauth", "FIREBASE_OAUTH_FAILED", `FIREBASE_SERVICE_ACCOUNT OAuth failed: ${sanitizeLogMessage(authErr)}`, {
                httpStatus: 503
            });
            return new Response(JSON.stringify({
                error: `FIREBASE_SERVICE_ACCOUNT OAuth failed: ${sanitizeLogMessage(authErr)}`,
                requestId: logger.requestId,
                executionId: logger.executionId
            }), {
                headers: logger.responseHeaders(),
                status: 503
            });
        }

        // 3. Load associated canonical signals and device tokens
        const signalIds = [...new Set(dueEvents.map((e: any) => e.signal_id))];
        const deviceIds = [...new Set(dueEvents.map((e: any) => e.device_id))];

        const [
            { data: signalRows, error: sigLoadErr },
            { data: tokenRows, error: tokLoadErr }
        ] = await Promise.all([
            supabase.from("trading_signals")
                .select("signal_id, symbol, direction, entry_timeframe, entry_price, entry_zone_low, entry_zone_high, stop_loss, tp1, tp2, tp3, confidence_score, signal_quality, regime, engine_id, engine_version, configuration_version, selection_revision, signal_reason, invalidation_condition, score_summary, institutional_ai_summary, ai_decision_status, ai_final_decision, candle_confirmation_time_ms, expires_at_ms, lifecycle_status")
                .in("signal_id", signalIds),
            supabase.from("fcm_device_tokens").select("device_id, user_id, fcm_token, notifications_enabled").in("device_id", deviceIds)
        ]);
        if (sigLoadErr) {
            throw new Error(`Failed to load trading_signals for outbox: ${sigLoadErr.message}`);
        }
        if (tokLoadErr) {
            throw new Error(`Failed to load fcm_device_tokens for outbox: ${tokLoadErr.message}`);
        }

        const userIds = [...new Set((tokenRows ?? []).map((t: any) => t?.user_id).filter(Boolean).map(String))];
        const userPrefMap = new Map<string, EngineSelectionRecord>();
        if (userIds.length > 0) {
            const { data: prefRows } = await supabase
                .from("user_engine_preferences")
                .select("*")
                .in("user_id", userIds);
            for (const row of (prefRows ?? [])) {
                if (row?.user_id) {
                    userPrefMap.set(String(row.user_id), mapPreferenceRowToSelection(row, String(row.user_id)));
                }
            }
        }

        const signalMap = new Map<string, any>((signalRows ?? []).map((s: any) => [s.signal_id, s]));
        const tokenMap = new Map<string, any>((tokenRows ?? []).map((t: any) => [t.device_id, t]));

        let sentCount = 0;
        let retryCount = 0;
        let failedCount = 0;
        let skippedCount = 0;
        const notificationLogsBatch: any[] = [];

        const processOutboxEvent = async (ev: any) => {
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
                return;
            }

            const sig = signalMap.get(ev.signal_id);
            const tok = tokenMap.get(ev.device_id);
            const eligibility = checkFcmSignalEligibility(sig, Date.now());
            const recipientSelection: EngineSelectionRecord = tok?.user_id
                ? (userPrefMap.get(String(tok.user_id)) ?? defaultEngineSelection(String(tok.user_id)))
                : defaultEngineSelection(null);
            const engineCheck = filterOutboxRecipientByEngine(sig?.engine_id, recipientSelection);
            if (!eligibility.eligible || !engineCheck.allowed || !tok || !tok.notifications_enabled || !tok.fcm_token) {
                const reason = !eligibility.eligible
                    ? (eligibility.reason ?? "Signal ineligible")
                    : !engineCheck.allowed
                        ? (engineCheck.reason ?? "Engine mismatch suppressed")
                        : "Device token missing or notifications disabled";
                const finalBlockStatus = !eligibility.eligible
                    ? (eligibility.suppressStatus ?? "FAILED")
                    : "FAILED";
                const { error: blockUpdErr } = await supabase
                    .from("notification_outbox")
                    .update({
                        status: finalBlockStatus,
                        last_error: reason,
                        updated_at: new Date().toISOString()
                    })
                    .eq("event_id", ev.event_id);
                if (blockUpdErr) {
                    logger.warn("update_blocked_outbox", "OUTBOX_BLOCK_UPDATE_WARN", blockUpdErr.message, {
                        retryCount: nextAttempt,
                        details: { eventId: ev.event_id }
                    });
                }
                if (!engineCheck.allowed) {
                    skippedCount++;
                } else {
                    failedCount++;
                }
                return;
            }

            let httpCode: number | null = null;
            let errorMsg: string | null = null;
            let fcmMessageId: string | null = null;
            let finalOutboxStatus: "SENT" | "RETRY" | "FAILED" = "FAILED";

            try {
                const fcmPayload = buildHighPriorityDataFcmPayload({
                    token: tok.fcm_token,
                    eventId: String(ev.event_id),
                    sig,
                    eventType: typeof ev.event_type === "string" && ev.event_type ? ev.event_type : "SIGNAL_CONFIRMED",
                    eventVersion: Number(ev.event_version ?? 1) || 1
                });

                const fcmRes = await fetch(`https://fcm.googleapis.com/v1/projects/${projectId}/messages:send`, {
                    method: "POST",
                    headers: {
                        "Content-Type": "application/json",
                        "Authorization": `Bearer ${accessToken}`
                    },
                    body: JSON.stringify(fcmPayload),
                    signal: AbortSignal.timeout(5_000)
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
                        const { error: disErr } = await supabase
                            .from("fcm_device_tokens")
                            .update({ notifications_enabled: false, updated_at: new Date().toISOString() })
                            .eq("device_id", tok.device_id);
                        if (disErr) {
                            logger.warn("disable_unregistered_device", "DEVICE_DISABLE_WARN", disErr.message, {
                                retryCount: nextAttempt
                            });
                        }
                        finalOutboxStatus = "FAILED";
                        failedCount++;
                    } else if (nextAttempt >= maxAttempts) {
                        finalOutboxStatus = "FAILED";
                        failedCount++;
                    } else {
                        finalOutboxStatus = "RETRY";
                        retryCount++;
                    }
                    logger.warn("fcm_send", "FCM_HTTP_ERROR", `FCM send failed with HTTP ${fcmRes.status}: ${errorMsg}`, {
                        httpStatus: fcmRes.status,
                        retryCount: nextAttempt,
                        details: { eventId: ev.event_id, signalId: sig.signal_id, finalOutboxStatus }
                    });
                }
            } catch (e: any) {
                errorMsg = sanitizeLogMessage(e);
                if (nextAttempt >= maxAttempts) {
                    finalOutboxStatus = "FAILED";
                    failedCount++;
                } else {
                    finalOutboxStatus = "RETRY";
                    retryCount++;
                }
                logger.error("fcm_send", "FCM_REQUEST_EXCEPTION", errorMsg, {
                    httpStatus: 502,
                    retryCount: nextAttempt,
                    details: { eventId: ev.event_id, signalId: sig.signal_id, finalOutboxStatus }
                });
            }

            const updateTimeIso = new Date().toISOString();
            const backoffSec = Math.min(600, 30 * Math.pow(2, Math.max(0, nextAttempt - 1)));
            const nextRetryIso = new Date(Date.now() + backoffSec * 1000).toISOString();

            const { error: obUpdErr } = await supabase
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
            if (obUpdErr) {
                logger.error("update_outbox_status", "OUTBOX_UPDATE_ERROR", obUpdErr.message, {
                    retryCount: nextAttempt,
                    details: { eventId: ev.event_id }
                });
            }

            notificationLogsBatch.push({
                signal_id: sig.signal_id,
                device_id: tok.device_id,
                status: finalOutboxStatus,
                http_status_code: httpCode,
                error_message: errorMsg,
                sent_at: finalOutboxStatus === "SENT" ? updateTimeIso : null
            });
        };

        for (let i = 0; i < dueEvents.length; i += 5) {
            await Promise.allSettled(dueEvents.slice(i, i + 5).map(processOutboxEvent));
        }

        if (notificationLogsBatch.length > 0) {
            const { error: logInsErr } = await supabase
                .from("signal_notification_logs")
                .insert(notificationLogsBatch);
            if (logInsErr) {
                logger.warn("insert_notification_log", "NOTIFICATION_LOG_WARN", logInsErr.message, {
                    retryCount
                });
            }
        }

        logger.info("fcm_batch_complete", `Processed ${dueEvents.length} outbox events`, {
            httpStatus: 200,
            details: { sentCount, retryCount, failedCount, skippedCount }
        });

        return new Response(JSON.stringify({
            success: true,
            processed: dueEvents.length,
            sentCount,
            retryCount,
            failedCount,
            skippedCount,
            requestId: logger.requestId,
            executionId: logger.executionId
        }), {
            headers: logger.responseHeaders(),
            status: 200
        });
    } catch (err: any) {
        const entry = logger.error("fcm_notifier_unhandled", "FCM_NOTIFIER_ERROR", err, { httpStatus: 500 });
        await persistExecutionLog(supabase, { level: "ERROR", entry });
        return new Response(JSON.stringify({
            error: entry.message,
            errorCode: entry.errorCode,
            requestId: logger.requestId,
            executionId: logger.executionId
        }), {
            headers: logger.responseHeaders(),
            status: 500
        });
    }
});
