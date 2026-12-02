import { createClient } from "npm:@supabase/supabase-js@2";
import { isServiceRoleAuthorized } from "../_shared/auth.ts";

// Helper to base64url encode
function base64url(input: Uint8Array | string): string {
    const bytes = typeof input === "string" ? new TextEncoder().encode(input) : input;
    let binary = "";
    for (let i = 0; i < bytes.length; i++) binary += String.fromCharCode(bytes[i]);
    return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

// Convert PEM private key to CryptoKey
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

// Mint Google OAuth2 access token using Service Account JWT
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
                error: "FIREBASE_SERVICE_ACCOUNT secret not configured; FCM notifications skipped without marking SENT"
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

        let body: { signalIds?: string[] } = {};
        try {
            if (req.method === "POST") {
                const raw = await req.text();
                if (raw.trim().length > 0) body = JSON.parse(raw);
            }
        } catch {
            // Ignore empty/non-JSON body
        }

        // 1. Fetch active unexpired trading signals (or requested signalIds)
        const nowMs = Date.now();
        let sigQuery = supabase
            .from("trading_signals")
            .select("*")
            .gt("expires_at_ms", nowMs)
            .order("created_at", { ascending: false })
            .limit(20);

        if (Array.isArray(body.signalIds) && body.signalIds.length > 0) {
            sigQuery = supabase
                .from("trading_signals")
                .select("*")
                .in("signal_id", body.signalIds.slice(0, 50));
        }

        const { data: signals, error: sigErr } = await sigQuery;

        if (sigErr) {
            throw new Error(`Failed to fetch trading_signals: ${sigErr.message}`);
        }
        if (!signals || signals.length === 0) {
            return new Response(JSON.stringify({ message: "No active unexpired signals for notification", dispatchedCount: 0 }), {
                headers: { "Content-Type": "application/json" },
                status: 200
            });
        }

        // 2. Fetch registered active device tokens
        const { data: tokens, error: tokErr } = await supabase
            .from("fcm_device_tokens")
            .select("fcm_token, device_id")
            .eq("notifications_enabled", true);

        if (tokErr) {
            throw new Error(`Failed to fetch fcm_device_tokens: ${tokErr.message}`);
        }
        if (!tokens || tokens.length === 0) {
            return new Response(JSON.stringify({ message: "No active FCM device tokens registered", dispatchedCount: 0 }), {
                headers: { "Content-Type": "application/json" },
                status: 200
            });
        }

        let sentCount = 0;
        let failedCount = 0;

        for (const sig of signals) {
            for (const tok of tokens) {
                // Idempotency check: skip only if already SENT to this device
                const { data: existingSent } = await supabase
                    .from("signal_notification_logs")
                    .select("notification_id")
                    .eq("signal_id", sig.signal_id)
                    .eq("device_id", tok.device_id)
                    .eq("status", "SENT")
                    .maybeSingle();

                if (existingSent) continue;

                let deliveryStatus = "FAILED";
                let httpCode: number | null = null;
                let errorMsg: string | null = null;

                try {
                    const dirLabel = sig.direction === "CONFIRMED_LONG" ? "LONG" : "SHORT";
                    const fcmPayload = {
                        message: {
                            token: tok.fcm_token,
                            notification: {
                                title: `FuturesPulse: ${dirLabel} ${sig.symbol} (${sig.entry_timeframe})`,
                                body: `Entry: ${sig.entry_price} | Score: ${sig.confidence_score}/100 | TP1: ${sig.tp1} | SL: ${sig.stop_loss}`
                            },
                            data: {
                                symbol: String(sig.symbol),
                                direction: String(sig.direction),
                                timeframe: String(sig.entry_timeframe),
                                signal_id: String(sig.signal_id),
                                entry_price: String(sig.entry_price),
                                stop_loss: String(sig.stop_loss),
                                tp1: String(sig.tp1)
                            }
                        }
                    };

                    const fcmRes = await fetch(`https://fcm.googleapis.com/v1/projects/${projectId}/messages:send`, {
                        method: "POST",
                        headers: {
                            "Content-Type": "application/json",
                            "Authorization": `Bearer ${accessToken}`
                        },
                        body: JSON.stringify(fcmPayload)
                    });

                    httpCode = fcmRes.status;
                    if (fcmRes.ok) {
                        deliveryStatus = "SENT";
                        sentCount++;
                    } else {
                        deliveryStatus = "FAILED";
                        errorMsg = await fcmRes.text();
                        failedCount++;
                        if (fcmRes.status === 404 || errorMsg.includes("UNREGISTERED")) {
                            await supabase
                                .from("fcm_device_tokens")
                                .update({ notifications_enabled: false, updated_at: new Date().toISOString() })
                                .eq("device_id", tok.device_id);
                        }
                    }
                } catch (e: any) {
                    deliveryStatus = "FAILED";
                    errorMsg = e.message;
                    failedCount++;
                }

                await supabase.from("signal_notification_logs").insert({
                    signal_id: sig.signal_id,
                    device_id: tok.device_id,
                    status: deliveryStatus,
                    http_status_code: httpCode,
                    error_message: errorMsg,
                    sent_at: deliveryStatus === "SENT" ? new Date().toISOString() : null
                });
            }
        }

        return new Response(JSON.stringify({
            success: true,
            sentCount,
            failedCount
        }), {
            headers: { "Content-Type": "application/json" },
            status: 200
        });
    } catch (err: any) {
        return new Response(JSON.stringify({ error: err.message }), {
            headers: { "Content-Type": "application/json" },
            status: 500
        });
    }
});
