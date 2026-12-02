import type { Candle } from "./indicators.ts";

export const ModuleDirection = {
    BULLISH: "BULLISH",
    BEARISH: "BEARISH",
    NEUTRAL: "NEUTRAL"
} as const;
export type ModuleDirection = (typeof ModuleDirection)[keyof typeof ModuleDirection];

export const ConfirmationStatus = {
    CONFIRMED: "CONFIRMED",
    SUPPORTIVE: "SUPPORTIVE",
    NEUTRAL: "NEUTRAL",
    CONFLICTING: "CONFLICTING",
    REJECTED: "REJECTED",
    UNAVAILABLE: "UNAVAILABLE"
} as const;
export type ConfirmationStatus = (typeof ConfirmationStatus)[keyof typeof ConfirmationStatus];

export const ModuleDataQuality = {
    VALID: "VALID",
    PARTIAL: "PARTIAL",
    STALE: "STALE",
    UNAVAILABLE: "UNAVAILABLE"
} as const;
export type ModuleDataQuality = (typeof ModuleDataQuality)[keyof typeof ModuleDataQuality];

export interface OrderBookLevel {
    price: number;
    quantity: number;
}

export interface OrderBookSnapshot {
    bids: OrderBookLevel[];
    asks: OrderBookLevel[];
    receivedAtMillis: number;
    eventTimeMillis: number;
}

export interface ExecutedTrade {
    price: number;
    quantity: number;
    quoteQty?: number;
    isBuyerMaker: boolean;
    timestampMillis: number;
}

export interface OrderFlowInput {
    orderBook?: OrderBookSnapshot | null;
    previousOrderBook?: OrderBookSnapshot | null;
    recentTrades?: ExecutedTrade[];
}

export interface OrderFlowAnalysis {
    orderBookImbalance: number | null;
    bidVolumeTopLevels: number;
    askVolumeTopLevels: number;
    bidDepthUsd: number;
    askDepthUsd: number;
    spreadPct: number | null;
    restingLiquidityDeltaPct: number | null;
    aggressiveBuyVolume: number | null;
    aggressiveSellVolume: number | null;
    executedDeltaRatio: number | null;
    volumeAnomalyRatio: number;
    volumeAnomalyDetected: boolean;
    direction: ModuleDirection;
    confirmationStatus: ConfirmationStatus;
    dataQuality: ModuleDataQuality;
    staleReason: string | null;
    explanation: string;
}

const MAX_ORDER_BOOK_AGE_MS = 15_000;
const MAX_EVENT_LAG_MS = 30_000;
const MAX_TRADES_AGE_MS = 30_000;
const DEPTH_LEVELS = 10;

function formatUsdCompact(usd: number): string {
    if (usd >= 1_000_000) return `${(usd / 1_000_000).toFixed(2)}M`;
    if (usd >= 1_000) return `${(usd / 1_000).toFixed(1)}K`;
    return usd.toFixed(0);
}

export function analyzeOrderFlow(params: {
    symbol: string;
    input?: OrderFlowInput | null;
    candles: Candle[];
    volumeSma20: number | null;
    feedSource?: "BINANCE_FUTURES" | "BINANCE_VISION_MIRROR";
    nowMillis?: number;
}): OrderFlowAnalysis {
    const {
        symbol,
        input = null,
        candles,
        volumeSma20,
        feedSource = "BINANCE_FUTURES",
        nowMillis = Date.now()
    } = params;

    const latestCandle = candles.length > 0 ? candles[candles.length - 1] : null;
    const volRatio = latestCandle !== null && volumeSma20 !== null && volumeSma20 > 0
        ? latestCandle.volume / volumeSma20
        : 1.0;
    const volAnomaly = volRatio >= 1.8;

    if (feedSource === "BINANCE_VISION_MIRROR") {
        return {
            orderBookImbalance: null,
            bidVolumeTopLevels: 0,
            askVolumeTopLevels: 0,
            bidDepthUsd: 0,
            askDepthUsd: 0,
            spreadPct: null,
            restingLiquidityDeltaPct: null,
            aggressiveBuyVolume: null,
            aggressiveSellVolume: null,
            executedDeltaRatio: null,
            volumeAnomalyRatio: volRatio,
            volumeAnomalyDetected: volAnomaly,
            direction: ModuleDirection.NEUTRAL,
            confirmationStatus: ConfirmationStatus.UNAVAILABLE,
            dataQuality: ModuleDataQuality.UNAVAILABLE,
            staleReason: "Spot fallback active — USD-M Futures order flow unavailable",
            explanation: "Order flow disabled on Spot mirror fallback (no directional bias applied)."
        };
    }

    if (input === null) {
        return {
            orderBookImbalance: null,
            bidVolumeTopLevels: 0,
            askVolumeTopLevels: 0,
            bidDepthUsd: 0,
            askDepthUsd: 0,
            spreadPct: null,
            restingLiquidityDeltaPct: null,
            aggressiveBuyVolume: null,
            aggressiveSellVolume: null,
            executedDeltaRatio: null,
            volumeAnomalyRatio: volRatio,
            volumeAnomalyDetected: volAnomaly,
            direction: ModuleDirection.NEUTRAL,
            confirmationStatus: ConfirmationStatus.UNAVAILABLE,
            dataQuality: ModuleDataQuality.UNAVAILABLE,
            staleReason: `No live order book or trade feed supplied for ${symbol}`,
            explanation: "Live Futures order book & executed trades unavailable (neutral/unweighted)."
        };
    }

    const ob = input.orderBook ?? null;
    const obPresent = ob !== null && ob.bids.length > 0 && ob.asks.length > 0;
    const obReceivedAge = ob !== null ? nowMillis - ob.receivedAtMillis : Number.MAX_SAFE_INTEGER;
    const obEventAge = ob !== null && ob.eventTimeMillis > 0 ? nowMillis - ob.eventTimeMillis : 0;
    const obFresh = obPresent && obReceivedAge >= 0 && obReceivedAge <= MAX_ORDER_BOOK_AGE_MS && obEventAge <= MAX_EVENT_LAG_MS;
    const obStale = obPresent && !obFresh;

    let bidVol = 0;
    let askVol = 0;
    let bidUsd = 0;
    let askUsd = 0;
    let obi: number | null = null;
    let spreadPct: number | null = null;
    let liquidityDeltaPct: number | null = null;

    if (obFresh && ob !== null) {
        const topBids = [...ob.bids].sort((a, b) => b.price - a.price).slice(0, DEPTH_LEVELS);
        const topAsks = [...ob.asks].sort((a, b) => a.price - b.price).slice(0, DEPTH_LEVELS);
        bidVol = topBids.reduce((s, x) => s + Math.max(0, x.quantity), 0);
        askVol = topAsks.reduce((s, x) => s + Math.max(0, x.quantity), 0);
        bidUsd = topBids.reduce((s, x) => s + x.price * Math.max(0, x.quantity), 0);
        askUsd = topAsks.reduce((s, x) => s + x.price * Math.max(0, x.quantity), 0);
        const totalDepth = bidVol + askVol;
        if (totalDepth > 0) {
            obi = Math.max(-1, Math.min(1, (bidVol - askVol) / totalDepth));
        }
        const bestBid = topBids[0]?.price ?? 0;
        const bestAsk = topAsks[0]?.price ?? 0;
        const mid = (bestBid + bestAsk) / 2.0;
        if (bestBid > 0 && bestAsk >= bestBid && mid > 0) {
            spreadPct = ((bestAsk - bestBid) / mid) * 100.0;
        }
        const prev = input.previousOrderBook ?? null;
        if (prev !== null && prev.bids.length > 0 && prev.asks.length > 0) {
            const prevTotal =
                prev.bids.slice(0, DEPTH_LEVELS).reduce((s, x) => s + x.quantity, 0) +
                prev.asks.slice(0, DEPTH_LEVELS).reduce((s, x) => s + x.quantity, 0);
            if (prevTotal > 0) {
                liquidityDeltaPct = ((totalDepth - prevTotal) / prevTotal) * 100.0;
            }
        }
    }

    const validTrades = (input.recentTrades ?? []).filter(
        (t) => Number.isFinite(t.price) && t.price > 0 && Number.isFinite(t.quantity) && t.quantity > 0
    );
    const latestTradeTime = validTrades.length > 0 ? Math.max(...validTrades.map((t) => t.timestampMillis)) : null;
    const tradesFresh = latestTradeTime !== null && (nowMillis - latestTradeTime) <= MAX_TRADES_AGE_MS;
    const tradesStale = validTrades.length > 0 && !tradesFresh;

    let aggBuy: number | null = null;
    let aggSell: number | null = null;
    let executedDeltaRatio: number | null = null;

    if (tradesFresh) {
        const buySum = validTrades
            .filter((t) => !t.isBuyerMaker)
            .reduce((s, t) => s + (t.quoteQty && t.quoteQty > 0 ? t.quoteQty : t.price * t.quantity), 0);
        const sellSum = validTrades
            .filter((t) => t.isBuyerMaker)
            .reduce((s, t) => s + (t.quoteQty && t.quoteQty > 0 ? t.quoteQty : t.price * t.quantity), 0);
        aggBuy = buySum;
        aggSell = sellSum;
        const totalExec = buySum + sellSum;
        if (totalExec > 0) {
            executedDeltaRatio = Math.max(-1, Math.min(1, (buySum - sellSum) / totalExec));
        }
    }

    const reasons: string[] = [];
    if (obStale) reasons.push(`Order book stale (${Math.max(1, Math.floor(obReceivedAge / 1000))}s old)`);
    else if (!obPresent) reasons.push("Order book missing");
    if (tradesStale) reasons.push("Executed trade stream stale");
    else if (validTrades.length === 0) reasons.push("Executed trade feed unavailable");
    const staleReason = reasons.length > 0 && (!obFresh || !tradesFresh) ? reasons.join("; ") : null;

    const dataQuality: ModuleDataQuality =
        obFresh && tradesFresh ? ModuleDataQuality.VALID
        : obFresh || tradesFresh ? ModuleDataQuality.PARTIAL
        : obStale || tradesStale ? ModuleDataQuality.STALE
        : ModuleDataQuality.UNAVAILABLE;

    if (dataQuality === ModuleDataQuality.UNAVAILABLE || dataQuality === ModuleDataQuality.STALE) {
        return {
            orderBookImbalance: null,
            bidVolumeTopLevels: 0,
            askVolumeTopLevels: 0,
            bidDepthUsd: 0,
            askDepthUsd: 0,
            spreadPct: null,
            restingLiquidityDeltaPct: null,
            aggressiveBuyVolume: null,
            aggressiveSellVolume: null,
            executedDeltaRatio: null,
            volumeAnomalyRatio: volRatio,
            volumeAnomalyDetected: volAnomaly,
            direction: ModuleDirection.NEUTRAL,
            confirmationStatus: ConfirmationStatus.UNAVAILABLE,
            dataQuality,
            staleReason: staleReason ?? "Order flow stream unavailable",
            explanation: `${dataQuality}: ${staleReason ?? "No fresh order book or trade data"}; excluded from directional bias.`
        };
    }

    const weightedSignal =
        obi !== null && executedDeltaRatio !== null ? (executedDeltaRatio * 0.62) + (obi * 0.38)
        : executedDeltaRatio !== null ? executedDeltaRatio
        : obi !== null ? obi * 0.70
        : 0.0;

    const obiOpposesTape =
        obi !== null &&
        executedDeltaRatio !== null &&
        Math.abs(obi) >= 0.25 &&
        Math.abs(executedDeltaRatio) >= 0.20 &&
        obi * executedDeltaRatio < 0;

    const direction: ModuleDirection =
        obiOpposesTape && Math.abs(executedDeltaRatio ?? 0) < 0.35 ? ModuleDirection.NEUTRAL
        : weightedSignal >= 0.14 ? ModuleDirection.BULLISH
        : weightedSignal <= -0.14 ? ModuleDirection.BEARISH
        : ModuleDirection.NEUTRAL;

    const status: ConfirmationStatus =
        direction === ModuleDirection.NEUTRAL ? ConfirmationStatus.NEUTRAL
        : dataQuality === ModuleDataQuality.VALID && Math.abs(weightedSignal) >= 0.28 && !obiOpposesTape
            ? ConfirmationStatus.CONFIRMED
            : ConfirmationStatus.SUPPORTIVE;

    const parts: string[] = [];
    if (obi !== null) {
        const sign = obi >= 0 ? "+" : "";
        parts.push(`Resting OBI ${sign}${(obi * 100).toFixed(0)}% (Bid $${formatUsdCompact(bidUsd)} vs Ask $${formatUsdCompact(askUsd)})`);
    } else {
        parts.push("Resting OBI unavailable");
    }
    if (executedDeltaRatio !== null) {
        const sign = executedDeltaRatio >= 0 ? "+" : "";
        parts.push(`Executed Delta ${sign}${(executedDeltaRatio * 100).toFixed(0)}%`);
    } else {
        parts.push("Executed trades unavailable");
    }
    let explanation = parts.join(" | ");
    if (volAnomaly) explanation += ` • Vol Anomaly ${volRatio.toFixed(2)}x`;
    if (obiOpposesTape) explanation += " • Divergence: resting wall opposes executed tape";

    return {
        orderBookImbalance: obi,
        bidVolumeTopLevels: bidVol,
        askVolumeTopLevels: askVol,
        bidDepthUsd: bidUsd,
        askDepthUsd: askUsd,
        spreadPct,
        restingLiquidityDeltaPct: liquidityDeltaPct,
        aggressiveBuyVolume: aggBuy,
        aggressiveSellVolume: aggSell,
        executedDeltaRatio,
        volumeAnomalyRatio: volRatio,
        volumeAnomalyDetected: volAnomaly,
        direction,
        confirmationStatus: status,
        dataQuality,
        staleReason,
        explanation
    };
}
