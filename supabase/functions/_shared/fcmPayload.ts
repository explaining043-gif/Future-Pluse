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

export const FUTUREPLUS_BLUE_HEX = "#135BEC";

const NUMERIC_PREFIX_REGEX = /^(1000000|100000|10000|1000)/;
const SUFFIX_TAGS = ["-PERP", "_PERP", "PERP", ".P", "-SWAP", "_SWAP"];
const QUOTE_ASSETS = ["USDT", "USDC", "BUSD", "FDUSD", "TUSD", "USD", "DAI", "EUR"];
const TOKEN_ALIASES: Record<string, string> = {
    XBT: "BTC",
    NEIROETH: "NEIRO",
    RAYSOL: "RAY",
    LUNA2: "LUNA",
    RONIN: "RON",
    BTCDOM: "BTC",
    BCHABC: "BCH",
    USDTS: "USDT"
};

export function extractBaseCoinSymbol(pairSymbol: unknown): string {
    let coin = asFcmStr(pairSymbol).trim().toUpperCase();
    if (!coin) return "";

    for (const tag of SUFFIX_TAGS) {
        if (coin.endsWith(tag) && coin.length > tag.length) {
            coin = coin.slice(0, coin.length - tag.length);
            break;
        }
    }
    coin = coin.replace(/[/\-_\s]+$/g, "");

    for (const quote of QUOTE_ASSETS) {
        if (coin.endsWith(quote) && coin.length > quote.length) {
            const candidate = coin.slice(0, coin.length - quote.length).replace(/[/\-_\s]+$/g, "");
            if (candidate.length > 0) {
                coin = candidate;
                break;
            }
        }
    }
    coin = coin.replace(/[/\-_\s]+$/g, "");
    const stripped = coin.replace(NUMERIC_PREFIX_REGEX, "");
    if (stripped.length > 0) {
        coin = stripped;
    }
    return TOKEN_ALIASES[coin] ?? coin;
}

export function buildCoinNotificationImageUrl(pairSymbol: unknown): string | undefined {
    const baseCoin = extractBaseCoinSymbol(pairSymbol);
    if (!baseCoin) return undefined;
    return `https://bin.bnbstatic.com/static/assets/logos/${encodeURIComponent(baseCoin)}.png`;
}

function formatSignalNotificationText(
    sig: any,
    aiStatus: string,
    eventType: string = "SIGNAL_CONFIRMED"
): { title: string; body: string; color: string; image?: string } {
    const dirUpper = String(sig?.direction ?? "").trim().toUpperCase();
    const isLong = dirUpper.includes("LONG");
    const dirLabel = isLong ? "LONG" : "SHORT";
    const symbol = asFcmStr(sig?.symbol, "MARKET");
    const tf = asFcmStr(sig?.entry_timeframe, "15m");
    const rawEngine = asFcmStr(sig?.engine_id, "ATLAS").trim().toUpperCase();
    const engineId = rawEngine === "ORION" ? "ORION" : rawEngine === "TRITON" ? "TRITON" : "ATLAS";
    const aiTag = aiStatus.toUpperCase() === "AI APPROVED" ? " • AI" : "";
    const normEvt = String(eventType || "SIGNAL_CONFIRMED").toUpperCase();
    const prefix =
        normEvt === "TP1_HIT" ? "TP1 HIT • "
        : normEvt === "TP2_HIT" ? "TP2 HIT • "
        : normEvt === "TP3_HIT" ? "TP3 TARGET HIT • "
        : normEvt === "SIGNAL_STOPPED" ? "STOPPED • "
        : normEvt === "SIGNAL_INVALIDATED" ? "INVALIDATED • "
        : normEvt === "SIGNAL_WARNING" ? "WARNING • "
        : "";
    const title = `[${engineId}] ${prefix}${dirLabel} ${symbol} (${tf})${aiTag}`;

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
        color: FUTUREPLUS_BLUE_HEX,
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
    eventType?: string;
    eventVersion?: number;
    priority?: "HIGH" | "MEDIUM" | "LOW";
}) {
    const {
        token,
        eventId,
        sig,
        eventType = "SIGNAL_CONFIRMED",
        eventVersion = 1,
        priority = "HIGH"
    } = params;
    const aiSummary = sig?.institutional_ai_summary ?? {};
    const aiDecision = asFcmStr(
        sig?.ai_final_decision || aiSummary?.final_decision || aiSummary?.gemini_decision,
        ""
    );
    const aiStatus = asFcmStr(
        sig?.ai_decision_status || aiSummary?.ai_display_status,
        "AI NOT REVIEWED"
    );
    const notif = formatSignalNotificationText(sig, aiStatus, eventType);
    const normalizedPriority = String(priority).toUpperCase();
    const channelId = normalizedPriority === "LOW"
        ? "futures_priority_low"
        : normalizedPriority === "MEDIUM"
            ? "futures_priority_medium"
            : "futures_trading_signals";
    const androidNotifPriority = normalizedPriority === "LOW"
        ? "PRIORITY_LOW"
        : normalizedPriority === "MEDIUM"
            ? "PRIORITY_DEFAULT"
            : "PRIORITY_HIGH";
    const exchangeName = asFcmStr(sig?.exchange, "Bybit");
    const marketCategory = asFcmStr(sig?.market_category, "Futures Perpetual");
    const lifecycleStatus = asFcmStr(sig?.lifecycle_status, "CONFIRMED");

    return {
        message: {
            token,
            notification: {
                title: notif.title,
                body: notif.body,
                ...(notif.image ? { image: notif.image } : {})
            },
            android: {
                priority: normalizedPriority === "LOW" ? "normal" : "high",
                ttl: "3600s",
                notification: {
                    channel_id: channelId,
                    icon: "ic_notification",
                    color: notif.color,
                    ...(notif.image ? { image: notif.image } : {}),
                    tag: `${asFcmStr(sig?.signal_id || eventId)}:${eventType}:${Math.max(1, Number(eventVersion) || 1)}`,
                    default_sound: normalizedPriority !== "LOW",
                    default_vibrate_timings: normalizedPriority === "HIGH",
                    notification_priority: androidNotifPriority,
                    visibility: "PUBLIC"
                }
            },
            data: {
                type: eventType === "SIGNAL_CONFIRMED" ? "SIGNAL_ALERT" : eventType,
                event_type: eventType,
                event_version: String(Math.max(1, Number(eventVersion) || 1)),
                priority: normalizedPriority,
                exchange: exchangeName,
                market_category: marketCategory,
                lifecycle_status: lifecycleStatus,
                coin_image_url: notif.image ?? "",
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
                expires_at_ms: asFcmStr(sig.expires_at_ms),
                engine_id: (() => {
                    const rawEngine = asFcmStr(sig?.engine_id, "ATLAS").trim().toUpperCase();
                    return rawEngine === "ORION" ? "ORION" : rawEngine === "TRITON" ? "TRITON" : "ATLAS";
                })(),
                engine_version: asFcmStr(sig?.engine_version, "v4-adaptive-persistence"),
                configuration_version: asFcmStr(sig?.configuration_version, "atlas-cfg-1.0.0"),
                selection_revision: asFcmStr(sig?.selection_revision, "1")
            }
        }
    };
}
