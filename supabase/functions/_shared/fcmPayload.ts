export function asFcmStr(v: unknown, fallback = ""): string {
    if (v === null || v === undefined) return fallback;
    return String(v);
}

export interface FcmSignalEligibility {
    eligible: boolean;
    suppressStatus?: "EXPIRED" | "FAILED";
    reason?: string;
}

export function checkFcmSignalEligibility(sig: any, nowMs = Date.now()): FcmSignalEligibility {
    if (!sig) {
        return { eligible: false, suppressStatus: "FAILED", reason: "Missing canonical trading_signal" };
    }
    const dir = String(sig.direction ?? "").trim().toUpperCase();
    if (dir !== "CONFIRMED_LONG" && dir !== "CONFIRMED_SHORT") {
        return { eligible: false, suppressStatus: "FAILED", reason: `Non-trade direction suppressed (${dir || "EMPTY"})` };
    }
    const aiFinal = String(sig.ai_final_decision ?? "").trim().toUpperCase();
    if (aiFinal === "WAIT" || aiFinal === "REJECT" || aiFinal === "INSUFFICIENT_DATA") {
        return { eligible: false, suppressStatus: "FAILED", reason: `AI ${aiFinal} decision must not create trade notification` };
    }
    const expiresAtMs = Number(sig.expires_at_ms ?? 0);
    if (Number.isFinite(expiresAtMs) && expiresAtMs > 0 && expiresAtMs <= nowMs) {
        return { eligible: false, suppressStatus: "EXPIRED", reason: "Signal expired before FCM dispatch" };
    }
    return { eligible: true };
}

/**
 * Builds an Android high-priority DATA-ONLY FCM v1 payload.
 * Intentionally omits the top-level `notification` object so Android always invokes
 * `FirebaseMessagingService.onMessageReceived()` when the app is backgrounded or closed.
 */
export function buildHighPriorityDataFcmPayload(params: {
    token: string;
    eventId: string;
    sig: any;
}) {
    const { token, eventId, sig } = params;
    const aiSummary = sig?.institutional_ai_summary ?? {};
    const aiDecision = asFcmStr(
        sig?.ai_final_decision || aiSummary?.final_decision || aiSummary?.gemini_decision,
        ""
    );
    const aiStatus = asFcmStr(
        sig?.ai_decision_status || aiSummary?.ai_display_status,
        "AI NOT REVIEWED"
    );

    return {
        message: {
            token,
            android: {
                priority: "high",
                ttl: "3600s"
            },
            data: {
                type: "SIGNAL_ALERT",
                event_id: asFcmStr(eventId),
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
                ai_decision: aiDecision,
                ai_status: aiStatus,
                ai_entry_timing: asFcmStr(aiSummary?.entry_timing),
                ai_trend_maturity: asFcmStr(aiSummary?.trend_maturity),
                ai_reversal_risk: asFcmStr(aiSummary?.reversal_risk),
                signal_reason: asFcmStr(sig.signal_reason).slice(0, 320),
                invalidation_condition: asFcmStr(sig.invalidation_condition).slice(0, 260),
                score_summary: asFcmStr(sig.score_summary).slice(0, 220),
                candle_confirmation_time_ms: asFcmStr(sig.candle_confirmation_time_ms),
                expires_at_ms: asFcmStr(sig.expires_at_ms)
            }
        }
    };
}
