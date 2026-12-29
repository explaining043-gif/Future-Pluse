/**
 * ORION Institutional Liquidity, Order-Book Depth, Volume Intelligence,
 * and Exchange-Isolated Open Interest + Funding Rate Intelligence.
 *
 * Strictly exchange-specific (Binance USDⓈ-M vs Bybit Linear USDT Perpetuals).
 * Never treats order-book snapshots or OI spikes as standalone entry triggers.
 */
import type { Candle } from "../indicators.ts";
import type {
    OrionExchange,
    OrionLiquidityVolumeReport,
    OrionOiFundingReport,
    OrionOrderBookSnapshot
} from "./orionTypes.ts";

function clamp(v: number, lo: number, hi: number): number {
    return Math.max(lo, Math.min(hi, v));
}

/**
 * Computes institutional order-book depth & concentration metrics cleanly.
 * Explicitly flags spoofing/liquidity-shift risk so order-book imbalances never act alone.
 */
export function analyzeOrionOrderBook(params: {
    exchange: OrionExchange;
    symbol: string;
    bids: Array<[number, number]>; // [price, qty]
    asks: Array<[number, number]>; // [price, qty]
    referencePrice: number;
}): OrionOrderBookSnapshot {
    const { exchange, symbol, bids, asks, referencePrice } = params;
    const validBids = bids.filter(([p, q]) => Number.isFinite(p) && Number.isFinite(q) && p > 0 && q > 0);
    const validAsks = asks.filter(([p, q]) => Number.isFinite(p) && Number.isFinite(q) && p > 0 && q > 0);

    if (validBids.length === 0 || validAsks.length === 0) {
        return {
            exchange,
            symbol,
            bidDepthUsd: 0,
            askDepthUsd: 0,
            totalTopDepthUsd: 0,
            spreadBps: null,
            bidAskImbalance: 0,
            liquidityConcentrationTop3Pct: 0,
            depthQuality: "UNAVAILABLE",
            spoofingRiskNote: "Order book snapshot unavailable; relying on verified OHLCV + volume behavior."
        };
    }

    const bestBid = validBids[0][0];
    const bestAsk = validAsks[0][0];
    const mid = bestBid > 0 && bestAsk >= bestBid ? (bestBid + bestAsk) / 2 : referencePrice;
    const spreadBps = mid > 0 && bestAsk >= bestBid
        ? Math.round(((bestAsk - bestBid) / mid) * 10_000 * 100) / 100
        : null;

    const bidDepthUsd = validBids.reduce((sum, [p, q]) => sum + p * q, 0);
    const askDepthUsd = validAsks.reduce((sum, [p, q]) => sum + p * q, 0);
    const totalTopDepthUsd = bidDepthUsd + askDepthUsd;
    const bidAskImbalance = totalTopDepthUsd > 0
        ? Math.round(((bidDepthUsd - askDepthUsd) / totalTopDepthUsd) * 1000) / 1000
        : 0;

    const top3BidUsd = validBids.slice(0, 3).reduce((sum, [p, q]) => sum + p * q, 0);
    const top3AskUsd = validAsks.slice(0, 3).reduce((sum, [p, q]) => sum + p * q, 0);
    const liquidityConcentrationTop3Pct = totalTopDepthUsd > 0
        ? Math.round(((top3BidUsd + top3AskUsd) / totalTopDepthUsd) * 1000) / 10
        : 0;

    const depthQuality: OrionOrderBookSnapshot["depthQuality"] =
        totalTopDepthUsd >= 250_000 ? "DEEP" :
        totalTopDepthUsd >= 50_000 ? "ADEQUATE" :
        "THIN";

    const highConcentration = liquidityConcentrationTop3Pct >= 75 || Math.abs(bidAskImbalance) >= 0.68;
    return {
        exchange,
        symbol,
        bidDepthUsd: Math.round(bidDepthUsd),
        askDepthUsd: Math.round(askDepthUsd),
        totalTopDepthUsd: Math.round(totalTopDepthUsd),
        spreadBps,
        bidAskImbalance,
        liquidityConcentrationTop3Pct,
        depthQuality,
        spoofingRiskNote: highConcentration
            ? "Highly concentrated/imbalanced resting book — treat cautiously for spoofing risk; require closed candle confirmation."
            : "Resting book depth balanced; supporting execution check only (not a directional signal)."
    };
}

/**
 * Analyzes relative volume, volume acceleration/contraction, aggressive delta,
 * abnormal spikes vs genuine participation, and volume divergence.
 */
export function analyzeOrionVolumeIntelligence(params: {
    exchange: OrionExchange;
    symbol: string;
    candles15m: Candle[];
    candles1h?: Candle[];
    orderBook?: OrionOrderBookSnapshot | null;
    spreadBps?: number | null;
    quoteVolume24h?: number | null;
}): OrionLiquidityVolumeReport {
    const { exchange, symbol, candles15m, candles1h, orderBook, spreadBps, quoteVolume24h } = params;
    const emptyOb: OrionOrderBookSnapshot = orderBook ?? {
        exchange,
        symbol,
        bidDepthUsd: 0,
        askDepthUsd: 0,
        totalTopDepthUsd: 0,
        spreadBps: spreadBps ?? null,
        bidAskImbalance: 0,
        liquidityConcentrationTop3Pct: 0,
        depthQuality: "UNAVAILABLE",
        spoofingRiskNote: "No live resting order-book snapshot attached"
    };

    if (candles15m.length < 25) {
        return {
            exchange,
            symbol,
            relativeVolume20: 1,
            volumeAccelerationRatio: 1,
            volumeState: "NORMAL",
            isAbnormalSpike: false,
            buyingPressurePct: 50,
            sellingPressurePct: 50,
            aggressiveDeltaRatio: 0,
            volumeDivergence: "NONE",
            volumeSupports: "NEUTRAL",
            liquidityScore: 50,
            volumeScore: 45,
            orderBook: emptyOb,
            summary: "Insufficient 15m bars for volume intelligence"
        };
    }

    const lastIdx = candles15m.length - 1;
    const last = candles15m[lastIdx];
    const prior20 = candles15m.slice(Math.max(0, lastIdx - 20), lastIdx);
    const avgVol20 = prior20.reduce((a, c) => a + Math.max(0, c.volume), 0) / Math.max(1, prior20.length);
    const relativeVolume20 = avgVol20 > 0 ? Math.round((last.volume / avgVol20) * 100) / 100 : 1;

    const recent4 = candles15m.slice(-4);
    const prev12 = candles15m.slice(Math.max(0, candles15m.length - 16), candles15m.length - 4);
    const avg4 = recent4.reduce((a, c) => a + Math.max(0, c.volume), 0) / Math.max(1, recent4.length);
    const avg12 = prev12.reduce((a, c) => a + Math.max(0, c.volume), 0) / Math.max(1, prev12.length);
    const volumeAccelerationRatio = avg12 > 0 ? Math.round((avg4 / avg12) * 100) / 100 : 1;

    // Buying vs selling pressure estimation across recent 6 closed bars using intra-bar close location & volume weight
    const tail6 = candles15m.slice(-6);
    let buyVol = 0;
    let sellVol = 0;
    for (const c of tail6) {
        const range = Math.max(1e-9, c.high - c.low);
        const buyShare = clamp((c.close - c.low) / range, 0.05, 0.95);
        const v = Math.max(1, c.volume);
        buyVol += v * buyShare;
        sellVol += v * (1 - buyShare);
    }
    const totalTailVol = Math.max(1, buyVol + sellVol);
    const buyingPressurePct = Math.round((buyVol / totalTailVol) * 100);
    const sellingPressurePct = 100 - buyingPressurePct;
    const aggressiveDeltaRatio = Math.round(((buyVol - sellVol) / totalTailVol) * 1000) / 1000;

    // Detect abnormal manipulated spike vs genuine sustained participation
    const lastRange = Math.max(1e-9, last.high - last.low);
    const lastBody = Math.abs(last.close - last.open);
    const bodyRatio = lastBody / lastRange;
    const isAbnormalSpike = relativeVolume20 >= 6.0 || (relativeVolume20 >= 4.2 && bodyRatio <= 0.22);

    const volumeState: OrionLiquidityVolumeReport["volumeState"] = isAbnormalSpike
        ? "ABNORMAL_SPIKE"
        : relativeVolume20 >= 1.30 || volumeAccelerationRatio >= 1.25
            ? "EXPANSION"
            : relativeVolume20 <= 0.72 && volumeAccelerationRatio <= 0.80
                ? "CONTRACTION"
                : "NORMAL";

    // Volume divergence vs price movement on 1H or 15m
    const refSet = candles1h && candles1h.length >= 20 ? candles1h : candles15m;
    const refRecent = refSet.slice(-6);
    const refEarlier = refSet.slice(-14, -6);
    const recHi = Math.max(...refRecent.map((c) => c.high));
    const earHi = Math.max(...refEarlier.map((c) => c.high));
    const recLo = Math.min(...refRecent.map((c) => c.low));
    const earLo = Math.min(...refEarlier.map((c) => c.low));
    const recAvgV = refRecent.reduce((a, c) => a + c.volume, 0) / Math.max(1, refRecent.length);
    const earAvgV = refEarlier.reduce((a, c) => a + c.volume, 0) / Math.max(1, refEarlier.length);

    let volumeDivergence: OrionLiquidityVolumeReport["volumeDivergence"] = "NONE";
    if (earAvgV > 0) {
        if (recHi > earHi && recAvgV < earAvgV * 0.78) volumeDivergence = "BEARISH";
        else if (recLo < earLo && recAvgV < earAvgV * 0.78) volumeDivergence = "BULLISH";
    }

    // Classify what volume actually supports
    const priceNetUp = last.close > tail6[0].open;
    const priceRangeNarrow = Math.abs(last.close - tail6[0].open) / Math.max(1e-9, tail6[0].open) < 0.004;
    let volumeSupports: OrionLiquidityVolumeReport["volumeSupports"] = "NEUTRAL";

    if (isAbnormalSpike || volumeDivergence !== "NONE" || (volumeState === "EXPANSION" && bodyRatio <= 0.28)) {
        volumeSupports = volumeDivergence !== "NONE" ? "EXHAUSTION" : "POTENTIAL_REVERSAL";
    } else if (priceRangeNarrow && volumeAccelerationRatio >= 1.15) {
        volumeSupports = aggressiveDeltaRatio >= 0.08 ? "ACCUMULATION" : aggressiveDeltaRatio <= -0.08 ? "DISTRIBUTION" : "NEUTRAL";
    } else if (!isAbnormalSpike && volumeState === "EXPANSION") {
        if (priceNetUp && aggressiveDeltaRatio >= 0.10) volumeSupports = "BULLISH_CONTINUATION";
        else if (!priceNetUp && aggressiveDeltaRatio <= -0.10) volumeSupports = "BEARISH_CONTINUATION";
    } else if (volumeState === "CONTRACTION" && volumeDivergence !== "NONE") {
        volumeSupports = "EXHAUSTION";
    }

    // Composite liquidity & volume scores
    let liquidityScore = 70;
    const effSpread = spreadBps ?? emptyOb.spreadBps;
    if (quoteVolume24h !== null && quoteVolume24h !== undefined) {
        liquidityScore = clamp(Math.round((Math.log10(Math.max(1, quoteVolume24h)) - 6.8) * 32), 10, 96);
    }
    if (effSpread !== null && effSpread !== undefined) {
        liquidityScore = clamp(liquidityScore - Math.round(Math.max(0, effSpread - 4) * 2.2), 5, 98);
    }
    if (emptyOb.depthQuality === "DEEP") liquidityScore = Math.min(99, liquidityScore + 6);
    else if (emptyOb.depthQuality === "THIN") liquidityScore = Math.max(15, liquidityScore - 22);

    let volumeScore = 52;
    if (isAbnormalSpike) volumeScore = 24;
    else if (volumeDivergence !== "NONE") volumeScore = 36;
    else if (volumeState === "EXPANSION" && Math.abs(aggressiveDeltaRatio) >= 0.10) volumeScore = clamp(Math.round(68 + relativeVolume20 * 10), 60, 94);
    else if (volumeState === "CONTRACTION") volumeScore = 44;
    else volumeScore = clamp(Math.round(52 + Math.abs(aggressiveDeltaRatio) * 30), 40, 82);

    return {
        exchange,
        symbol,
        relativeVolume20,
        volumeAccelerationRatio,
        volumeState,
        isAbnormalSpike,
        buyingPressurePct,
        sellingPressurePct,
        aggressiveDeltaRatio,
        volumeDivergence,
        volumeSupports,
        liquidityScore,
        volumeScore,
        orderBook: emptyOb,
        summary: `RVOL ${relativeVolume20}x • Accel ${volumeAccelerationRatio}x • Delta ${aggressiveDeltaRatio > 0 ? "+" : ""}${(aggressiveDeltaRatio * 100).toFixed(0)}% • ${volumeSupports} • Book ${emptyOb.depthQuality}`
    };
}

/**
 * Exchange-isolated Open Interest & Funding Rate Relationship Analyzer.
 */
export function analyzeOrionOpenInterestAndFunding(params: {
    exchange: OrionExchange;
    symbol: string;
    oiHistoryUsd?: number[] | null;
    currentOiUsd?: number | null;
    candles15m: Candle[];
    fundingRate8h: number;
}): OrionOiFundingReport {
    const { exchange, symbol, oiHistoryUsd, currentOiUsd, candles15m, fundingRate8h } = params;
    const recent = candles15m.slice(-8);
    const priceChangePct = recent.length >= 2 && recent[0].open > 0
        ? Math.round(((recent[recent.length - 1].close - recent[0].open) / recent[0].open) * 10000) / 100
        : 0;

    let openInterestUsd: number | null = currentOiUsd ?? null;
    let oiChangePct: number | null = null;
    if (Array.isArray(oiHistoryUsd) && oiHistoryUsd.length >= 2) {
        const firstOi = oiHistoryUsd[0];
        const lastOi = oiHistoryUsd[oiHistoryUsd.length - 1];
        if (firstOi > 0 && lastOi > 0) {
            openInterestUsd = openInterestUsd ?? lastOi;
            oiChangePct = Math.round(((lastOi - firstOi) / firstOi) * 10000) / 100;
        }
    }

    let oiPriceRegime: OrionOiFundingReport["oiPriceRegime"] = "FLAT_OR_UNAVAILABLE";
    if (oiChangePct !== null && Math.abs(priceChangePct) >= 0.15 && Math.abs(oiChangePct) >= 0.25) {
        if (priceChangePct > 0 && oiChangePct > 0) oiPriceRegime = "PRICE_UP_OI_UP";
        else if (priceChangePct > 0 && oiChangePct < 0) oiPriceRegime = "PRICE_UP_OI_DOWN";
        else if (priceChangePct < 0 && oiChangePct > 0) oiPriceRegime = "PRICE_DOWN_OI_UP";
        else oiPriceRegime = "PRICE_DOWN_OI_DOWN";
    }

    const fund = Number(fundingRate8h || 0);
    const crowdingState: OrionOiFundingReport["crowdingState"] =
        fund >= 0.0005 ? "LONG_CROWDED_FLUSH_RISK" :
        fund <= -0.0005 ? "SHORT_CROWDED_SQUEEZE_RISK" :
        "BALANCED";

    let supportingForLong = oiPriceRegime === "PRICE_UP_OI_UP" && crowdingState !== "LONG_CROWDED_FLUSH_RISK";
    let supportingForShort = oiPriceRegime === "PRICE_DOWN_OI_UP" && crowdingState !== "SHORT_CROWDED_SQUEEZE_RISK";

    let score = 55;
    let participationNote = `Funding ${(fund * 100).toFixed(3)}% (${crowdingState})`;
    if (oiPriceRegime === "PRICE_UP_OI_UP") {
        score = crowdingState === "LONG_CROWDED_FLUSH_RISK" ? 48 : 78;
        participationNote = `Price +${priceChangePct}% & OI +${oiChangePct}% (fresh longs entering)`;
    } else if (oiPriceRegime === "PRICE_UP_OI_DOWN") {
        score = 45;
        participationNote = `Price +${priceChangePct}% on falling OI (${oiChangePct}%) — short covering rally, watch for fade`;
    } else if (oiPriceRegime === "PRICE_DOWN_OI_UP") {
        score = crowdingState === "SHORT_CROWDED_SQUEEZE_RISK" ? 48 : 78;
        participationNote = `Price ${priceChangePct}% & OI +${oiChangePct}% (fresh shorts pressing)`;
    } else if (oiPriceRegime === "PRICE_DOWN_OI_DOWN") {
        score = 42;
        participationNote = `Price ${priceChangePct}% on falling OI (${oiChangePct}%) — long liquidation / potential selling exhaustion`;
    }

    if (crowdingState === "LONG_CROWDED_FLUSH_RISK" && priceChangePct <= 0) {
        supportingForLong = false;
    }
    if (crowdingState === "SHORT_CROWDED_SQUEEZE_RISK" && priceChangePct >= 0) {
        supportingForShort = false;
    }

    return {
        exchange,
        symbol,
        openInterestUsd,
        oiChangePct,
        priceChangePct,
        fundingRate8h: fund,
        oiPriceRegime,
        crowdingState,
        participationNote,
        supportingForLong,
        supportingForShort,
        score
    };
}

async function fetchJsonQuiet<T>(url: string, timeoutMs = 5000): Promise<T | null> {
    try {
        const res = await fetch(url, { signal: AbortSignal.timeout(timeoutMs) });
        if (!res.ok) return null;
        return await res.json() as T;
    } catch {
        return null;
    }
}

/**
 * Exchange-isolated Binance order-book + OI history fetcher (fapi.binance.com only).
 */
export async function fetchBinanceOrderBookAndOi(symbol: string, refPrice: number): Promise<{
    orderBook: OrionOrderBookSnapshot;
    oiHistoryUsd: number[];
}> {
    const clean = symbol.trim().toUpperCase();
    const [depthJson, oiHistJson] = await Promise.all([
        fetchJsonQuiet<any>(`https://fapi.binance.com/fapi/v1/depth?symbol=${encodeURIComponent(clean)}&limit=20`),
        fetchJsonQuiet<any[]>(`https://fapi.binance.com/futures/data/openInterestHist?symbol=${encodeURIComponent(clean)}&period=15m&limit=10`)
    ]);

    const bids: Array<[number, number]> = Array.isArray(depthJson?.bids)
        ? depthJson.bids.map((row: any) => [parseFloat(row[0]), parseFloat(row[1])])
        : [];
    const asks: Array<[number, number]> = Array.isArray(depthJson?.asks)
        ? depthJson.asks.map((row: any) => [parseFloat(row[0]), parseFloat(row[1])])
        : [];
    const orderBook = analyzeOrionOrderBook({
        exchange: "BINANCE",
        symbol: clean,
        bids,
        asks,
        referencePrice: refPrice
    });

    const oiHistoryUsd = Array.isArray(oiHistJson)
        ? oiHistJson
            .map((row: any) => parseFloat(row?.sumOpenInterestValue ?? "0"))
            .filter((n: number) => Number.isFinite(n) && n > 0)
        : [];

    return { orderBook, oiHistoryUsd };
}

/**
 * Exchange-isolated Bybit order-book + OI history fetcher (api.bybit.com only).
 */
export async function fetchBybitOrderBookAndOi(symbol: string, refPrice: number): Promise<{
    orderBook: OrionOrderBookSnapshot;
    oiHistoryUsd: number[];
}> {
    const clean = symbol.trim().toUpperCase();
    const [bookJson, oiJson] = await Promise.all([
        fetchJsonQuiet<any>(`https://api.bybit.com/v5/market/orderbook?category=linear&symbol=${encodeURIComponent(clean)}&limit=25`),
        fetchJsonQuiet<any>(`https://api.bybit.com/v5/market/open-interest?category=linear&symbol=${encodeURIComponent(clean)}&intervalTime=15min&limit=10`)
    ]);

    const bids: Array<[number, number]> = Array.isArray(bookJson?.result?.b)
        ? bookJson.result.b.map((row: any) => [parseFloat(row[0]), parseFloat(row[1])])
        : [];
    const asks: Array<[number, number]> = Array.isArray(bookJson?.result?.a)
        ? bookJson.result.a.map((row: any) => [parseFloat(row[0]), parseFloat(row[1])])
        : [];
    const orderBook = analyzeOrionOrderBook({
        exchange: "BYBIT",
        symbol: clean,
        bids,
        asks,
        referencePrice: refPrice
    });

    // Bybit returns open-interest newest first; reverse for chronological order
    const rawList: any[] = Array.isArray(oiJson?.result?.list) ? [...oiJson.result.list].reverse() : [];
    const oiHistoryUsd = rawList
        .map((row: any) => parseFloat(row?.openInterest ?? "0") * (refPrice > 0 ? refPrice : 1))
        .filter((n: number) => Number.isFinite(n) && n > 0);

    return { orderBook, oiHistoryUsd };
}
