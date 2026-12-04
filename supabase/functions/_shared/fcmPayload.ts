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
    if (dir !== "CONFIRMED_LONG" && dir !== "CONFIRMED_SHORT" && dir !== "CONFIRM_LONG" && dir !== "CONFIRM_SHORT") {
        return { eligible: false, suppressStatus: "FAILED", reason: `Non-trade direction suppressed (${dir || "EMPTY"})` };
    }
    const aiFinal = String(sig.ai_final_decision ?? sig.institutional_ai_summary?.final_decision ?? "").trim().toUpperCase();
    const aiStatus = String(sig.ai_decision_status ?? sig.institutional_ai_summary?.ai_display_status ?? "")
        .trim()
        .toUpperCase()
        .replace(/_/g, " ");
    if (
        (aiFinal === "WAIT" || aiFinal === "REJECT" || aiFinal === "INSUFFICIENT_DATA") &&
        aiStatus !== "" &&
        aiStatus !== "AI UNAVAILABLE" &&
        aiStatus !== "AI NOT REVIEWED"
    ) {
        return { eligible: false, suppressStatus: "FAILED", reason: `AI ${aiFinal} decision must not create trade notification` };
    }
    if (
        aiStatus === "WATCHING ENTRY ZONE" ||
        aiStatus === "ZONE REACHED" ||
        aiStatus === "CONFIRMING" ||
        aiStatus === "ANALYZING" ||
        aiStatus === "REJECTED" ||
        aiStatus === "INVALIDATED" ||
        aiStatus === "EXPIRED"
    ) {
        return { eligible: false, suppressStatus: "FAILED", reason: `Non-confirmed AI status suppressed (${aiStatus})` };
    }
    const expiresAtMs = Number(sig.expires_at_ms ?? 0);
    if (Number.isFinite(expiresAtMs) && expiresAtMs > 0 && expiresAtMs <= nowMs) {
        return { eligible: false, suppressStatus: "EXPIRED", reason: "Signal expired before FCM dispatch" };
    }
    return { eligible: true };
}

const NUMERIC_PREFIX_REGEX = /^(1000000|100000|10000|1000)/;

export function extractBaseCoinSymbol(pairSymbol: unknown): string {
    let coin = asFcmStr(pairSymbol).trim().toUpperCase();
    for (const quote of ["USDT", "USDC", "BUSD"]) {
        if (coin.endsWith(quote) && coin.length > quote.length) {
            coin = coin.slice(0, coin.length - quote.length);
            break;
        }
    }
    coin = coin.replace(/[/\-_\s]+$/g, "");
    const stripped = coin.replace(NUMERIC_PREFIX_REGEX, "");
    return stripped.length > 0 ? stripped : coin;
}

export function buildCoinNotificationImageUrl(pairSymbol: unknown): string | undefined {
    const baseCoin = extractBaseCoinSymbol(pairSymbol);
    if (!baseCoin) return undefined;
    return `https://bin.bnbstatic.com/static/assets/logos/${encodeURIComponent(baseCoin)}.png`;
}

function formatSignalNotificationText(sig: any, aiStatus: string): { title: string; body: string; color: string; image?: string } {
    const dirUpper = String(sig?.direction ?? "").trim().toUpperCase();
    const isLong = dirUpper.includes("LONG");
    const dirLabel = isLong ? "LONG" : "SHORT";
    const symbol = asFcmStr(sig?.symbol, "MARKET");
    const tf = asFcmStr(sig?.entry_timeframe, "15m");
    const aiTag = aiStatus.toUpperCase() === "AI APPROVED" ? " • AI" : "";
    const title = `FuturesPulse: ${dirLabel} ${symbol} (${tf})${aiTag}`;

    const parts: string[] = [];
    const entry = Number(sig?.entry_price);
    const score = Number(sig?.confidence_score);
    const tp1 = Number(sig?.tp1);
    const sl = Number(sig?.stop_loss);
    if (Number.isFinite(entry) && entry > 0) parts.push(`Entry ${entry}`);
    if (Number.isFinite(score) && score > 0) parts.push(`Score ${score}/100`);
    if (Number.isFinite(tp1) && tp1 > 0) parts.push(`TP1 ${tp1}`);
    if (Number.isFinite(sl) && sl > 0) parts.push(`SL ${sl}`);
    const reason = asFcmStr(sig?.signal_reason).trim().slice(0, 90);
    const body = parts.length > 0
        ? (reason ? `${parts.join(" • ")} | ${reason}` : parts.join(" • "))
        : "Confirmed cloud signal ready. Tap to view setup.";

    return {
        title,
        body,
        color: "#F0B90B",
        image: buildCoinNotificationImageUrl(sig?.symbol)
    };
}

/**
 * Builds an Android high-priority FCM v1 payload with both system-tray `notification`
 * (ensuring guaranteed delivery when the app is force-closed or OEM background-restricted)
 * and structured `data` (parsed by `FuturesFirebaseMessagingService` in foreground and
 * passed as Intent extras when tapped from closed/background state).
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
    const notif = formatSignalNotificationText(sig, aiStatus);

    return {
        message: {
            token,
            notification: {
                title: notif.title,
                body: notif.body,
                ...(notif.image ? { image: notif.image } : {})
            },
            android: {
                priority: "high",
                ttl: "3600s",
                notification: {
                    channel_id: "futures_trading_signals",
                    icon: "ic_notification",
                    color: notif.color,
                    ...(notif.image ? { image: notif.image } : {}),
                    tag: asFcmStr(sig?.signal_id || eventId),
                    default_sound: true,
                    default_vibrate_timings: true,
                    notification_priority: "PRIORITY_HIGH",
                    visibility: "PUBLIC"
                }
            },
            data: {
                type: "SIGNAL_ALERT",
                tab: "CHART",
                title: notif.title,
                body: notif.body,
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
