/**
 * Real-Time Quantitative Trend & Level Engine for Auto Position Management.
 *
 * Fetches authentic public perpetual klines (15m, 1h, 4h) and live funding rates from
 * Bybit V5 Linear / Binance USD-M Futures, and derives genuine:
 * - ATR(14), ADX(14), +DI / -DI
 * - Multi-timeframe EMA alignment (15m, 1h, 4h)
 * - Swing High/Low structure
 * - Initial protective Stop-Loss & Trend-Adaptive TP1/TP2/TP3 targets
 * - Reversal risk score & structural warnings
 */

import type { ExchangeId, PositionSide } from "./exchangeTypes.ts";
import type { PositionMarketSignals } from "./autoPositionManager.ts";

export interface OhlcBar {
    openTimeMs: number;
    open: number;
    high: number;
    low: number;
    close: number;
    volume: number;
}

export interface LiveTrendPositionContext {
    symbol: string;
    side: PositionSide;
    exchange: ExchangeId;
    entryPrice: number;
    markPrice: number;
    currentStopLoss: number | null;
    currentTakeProfit: number | null;
    leverage: number;
    nowMs: number;
    fetchFn?: typeof fetch;
}

export interface LivePositionSignalsBundle {
    signals: PositionMarketSignals;
    trendBias: "BULLISH" | "BEARISH" | "RANGE";
    dataSource: "BYBIT_PUBLIC" | "BINANCE_PUBLIC" | "FALLBACK_LOCAL";
    isDataReliable: boolean;
    adx14: number;
    atrPct: number;
    swingHigh15m: number | null;
    swingLow15m: number | null;
    dailyBias: string;
    fourHourBias: string;
    oneHourBias: string;
    fifteenMinBias: string;
    fibonacciLevels: {
        ret382: number;
        ret618: number;
        ext1272: number;
        ext1618: number;
        ext2618: number;
    };
    supportResistance: {
        nearestSupport: number | null;
        nearestResistance: number | null;
    };
    volumeIntelligence: {
        rvol: number;
        buyingPressurePct: number;
        isClimax: boolean;
        isDecelerating: boolean;
    };
    momentumSlope: number;
    remainingMoveScore: number;
    exhaustionProbabilityPct: number;
    volatilityExpanding: boolean;
}

const BYBIT_INTERVAL_MAP: Record<string, string> = {
    "15m": "15",
    "1h": "60",
    "4h": "240"
};

async function fetchBybitPublicKlines(
    symbol: string,
    interval: "15m" | "1h" | "4h",
    limit: number,
    fetchFn: typeof fetch
): Promise<OhlcBar[]> {
    const bybitInterval = BYBIT_INTERVAL_MAP[interval] ?? "15";
    const url = `https://api.bybit.com/v5/market/kline?category=linear&symbol=${encodeURIComponent(symbol)}&interval=${bybitInterval}&limit=${limit}`;
    const resp = await fetchFn(url, { signal: AbortSignal.timeout(7_000) });
    if (!resp.ok) throw new Error(`Bybit kline HTTP ${resp.status}`);
    const json = await resp.json() as { retCode?: number; result?: { list?: unknown[][] } };
    if (json?.retCode !== 0 || !Array.isArray(json?.result?.list)) {
        throw new Error(`Bybit kline invalid response (${json?.retCode ?? "null"})`);
    }
    // Bybit returns newest first; sort ascending by startTime
    const bars: OhlcBar[] = json.result.list
        .map((row) => ({
            openTimeMs: Number(row[0] ?? 0),
            open: Number(row[1] ?? 0),
            high: Number(row[2] ?? 0),
            low: Number(row[3] ?? 0),
            close: Number(row[4] ?? 0),
            volume: Number(row[5] ?? 0)
        }))
        .filter((b) => Number.isFinite(b.openTimeMs) && b.high > 0 && b.low > 0 && b.close > 0)
        .sort((a, b) => a.openTimeMs - b.openTimeMs);
    return bars;
}

async function fetchBinancePublicKlines(
    symbol: string,
    interval: "15m" | "1h" | "4h",
    limit: number,
    fetchFn: typeof fetch
): Promise<OhlcBar[]> {
    const url = `https://fapi.binance.com/fapi/v1/klines?symbol=${encodeURIComponent(symbol)}&interval=${interval}&limit=${limit}`;
    const resp = await fetchFn(url, { signal: AbortSignal.timeout(7_000) });
    if (!resp.ok) throw new Error(`Binance kline HTTP ${resp.status}`);
    const raw = await resp.json() as unknown[][];
    if (!Array.isArray(raw)) throw new Error("Binance kline invalid response");
    return raw
        .map((row) => ({
            openTimeMs: Number(row[0] ?? 0),
            open: Number(row[1] ?? 0),
            high: Number(row[2] ?? 0),
            low: Number(row[3] ?? 0),
            close: Number(row[4] ?? 0),
            volume: Number(row[5] ?? 0)
        }))
        .filter((b) => Number.isFinite(b.openTimeMs) && b.high > 0 && b.low > 0 && b.close > 0)
        .sort((a, b) => a.openTimeMs - b.openTimeMs);
}

async function fetchLiveFundingRatePct(
    symbol: string,
    exchange: ExchangeId,
    fetchFn: typeof fetch
): Promise<number> {
    if (exchange === "BYBIT") {
        try {
            const resp = await fetchFn(
                `https://api.bybit.com/v5/market/tickers?category=linear&symbol=${encodeURIComponent(symbol)}`,
                { signal: AbortSignal.timeout(5_000) }
            );
            if (resp.ok) {
                const json = await resp.json() as { result?: { list?: Array<{ fundingRate?: string }> } };
                const fr = Number(json?.result?.list?.[0]?.fundingRate ?? 0);
                if (Number.isFinite(fr)) return Math.abs(fr * 100);
            }
        } catch {
            // Strictly stay isolated to BYBIT; return safe conservative default on transient failure
        }
        return 0.01;
    }
    try {
        const resp = await fetchFn(
            `https://fapi.binance.com/fapi/v1/premiumIndex?symbol=${encodeURIComponent(symbol)}`,
            { signal: AbortSignal.timeout(5_000) }
        );
        if (resp.ok) {
            const json = await resp.json() as { lastFundingRate?: string };
            const fr = Number(json?.lastFundingRate ?? 0);
            if (Number.isFinite(fr)) return Math.abs(fr * 100);
        }
    } catch {
        // Strictly stay isolated to BINANCE
    }
    return 0.01;
}

export function computeEmaSeries(values: number[], period: number): number[] {
    if (values.length === 0) return [];
    const k = 2 / (period + 1);
    const out: number[] = new Array(values.length);
    out[0] = values[0];
    for (let i = 1; i < values.length; i++) {
        out[i] = values[i] * k + out[i - 1] * (1 - k);
    }
    return out;
}

export function computeAtrAndAdx(bars: OhlcBar[], period = 14): {
    atr: number;
    adx: number;
    plusDi: number;
    minusDi: number;
} {
    if (bars.length < period + 2) {
        const last = bars[bars.length - 1];
        const fallbackAtr = last ? Math.max(last.high - last.low, last.close * 0.008) : 0;
        return { atr: fallbackAtr, adx: 20, plusDi: 20, minusDi: 20 };
    }

    const trs: number[] = [];
    const plusDms: number[] = [];
    const minusDms: number[] = [];

    for (let i = 1; i < bars.length; i++) {
        const cur = bars[i];
        const prev = bars[i - 1];
        const tr = Math.max(
            cur.high - cur.low,
            Math.abs(cur.high - prev.close),
            Math.abs(cur.low - prev.close)
        );
        const upMove = cur.high - prev.high;
        const downMove = prev.low - cur.low;
        const pDm = upMove > downMove && upMove > 0 ? upMove : 0;
        const mDm = downMove > upMove && downMove > 0 ? downMove : 0;
        trs.push(tr);
        plusDms.push(pDm);
        minusDms.push(mDm);
    }

    let smoothTr = trs.slice(0, period).reduce((a, b) => a + b, 0);
    let smoothPlus = plusDms.slice(0, period).reduce((a, b) => a + b, 0);
    let smoothMinus = minusDms.slice(0, period).reduce((a, b) => a + b, 0);

    const dxs: number[] = [];
    let lastPlusDi = 20;
    let lastMinusDi = 20;

    for (let i = period; i < trs.length; i++) {
        smoothTr = smoothTr - smoothTr / period + trs[i];
        smoothPlus = smoothPlus - smoothPlus / period + plusDms[i];
        smoothMinus = smoothMinus - smoothMinus / period + minusDms[i];

        const plusDi = smoothTr > 0 ? (smoothPlus / smoothTr) * 100 : 0;
        const minusDi = smoothTr > 0 ? (smoothMinus / smoothTr) * 100 : 0;
        lastPlusDi = plusDi;
        lastMinusDi = minusDi;
        const diSum = plusDi + minusDi;
        const dx = diSum > 0 ? (Math.abs(plusDi - minusDi) / diSum) * 100 : 0;
        dxs.push(dx);
    }

    let adx = dxs.length >= period
        ? dxs.slice(0, period).reduce((a, b) => a + b, 0) / period
        : (dxs.reduce((a, b) => a + b, 0) / Math.max(1, dxs.length));
    for (let i = period; i < dxs.length; i++) {
        adx = ((adx * (period - 1)) + dxs[i]) / period;
    }

    return {
        atr: smoothTr / period,
        adx: Number.isFinite(adx) ? adx : 20,
        plusDi: Number.isFinite(lastPlusDi) ? lastPlusDi : 20,
        minusDi: Number.isFinite(lastMinusDi) ? lastMinusDi : 20
    };
}

export function computeRsi(closes: number[], period = 14): number {
    if (closes.length <= period) return 50;
    let gains = 0;
    let losses = 0;
    for (let i = 1; i <= period; i++) {
        const diff = closes[i] - closes[i - 1];
        if (diff >= 0) gains += diff;
        else losses += Math.abs(diff);
    }
    let avgGain = gains / period;
    let avgLoss = losses / period;
    for (let i = period + 1; i < closes.length; i++) {
        const diff = closes[i] - closes[i - 1];
        avgGain = (avgGain * (period - 1) + (diff > 0 ? diff : 0)) / period;
        avgLoss = (avgLoss * (period - 1) + (diff < 0 ? Math.abs(diff) : 0)) / period;
    }
    if (avgLoss <= 1e-12) return 90;
    const rs = avgGain / avgLoss;
    return 100 - 100 / (1 + rs);
}

function classifyTfBias(bars: OhlcBar[]): "BULLISH" | "BEARISH" | "RANGE" {
    if (bars.length < 25) return "RANGE";
    const closes = bars.map((b) => b.close);
    const ema9 = computeEmaSeries(closes, 9);
    const ema21 = computeEmaSeries(closes, 21);
    const ema50 = computeEmaSeries(closes, Math.min(50, closes.length));
    const lastClose = closes[closes.length - 1];
    const e9 = ema9[ema9.length - 1];
    const e21 = ema21[ema21.length - 1];
    const e50 = ema50[ema50.length - 1];
    const e21Prev = ema21[Math.max(0, ema21.length - 4)];

    if (e9 > e21 && lastClose >= e21 && (e21 >= e50 * 0.996 || e21 > e21Prev)) {
        return "BULLISH";
    }
    if (e9 < e21 && lastClose <= e21 && (e21 <= e50 * 1.004 || e21 < e21Prev)) {
        return "BEARISH";
    }
    return "RANGE";
}

export function derivePositionSignalsFromKlines(params: {
    side: PositionSide;
    entryPrice: number;
    markPrice: number;
    currentStopLoss: number | null;
    currentTakeProfit: number | null;
    leverage: number;
    bars15m: OhlcBar[];
    bars1h: OhlcBar[];
    bars4h: OhlcBar[];
    fundingRatePer8hPct: number;
    nowMs: number;
    dataSource: "BYBIT_PUBLIC" | "BINANCE_PUBLIC" | "FALLBACK_LOCAL";
}): LivePositionSignalsBundle {
    const isShort = params.side === "SHORT";
    const safeMark = params.markPrice > 0 ? params.markPrice : params.entryPrice;
    const safeEntry = params.entryPrice > 0 ? params.entryPrice : safeMark;

    const latestBarTs = params.bars15m.length > 0
        ? params.bars15m[params.bars15m.length - 1].openTimeMs + 15 * 60_000
        : 0;
    const effectiveTs = params.dataSource === "FALLBACK_LOCAL"
        ? 0
        : Math.min(params.nowMs, latestBarTs);

    const { atr: rawAtr15m, adx: adx15m, plusDi, minusDi } = computeAtrAndAdx(params.bars15m, 14);
    const atr14 = Math.max(rawAtr15m, safeMark * 0.0025);
    const atrPct = safeMark > 0 ? (atr14 / safeMark) * 100 : 1.0;

    const closes15m = params.bars15m.map((b) => b.close);
    const rsi15m = computeRsi(closes15m, 14);
    const ema9_15m = computeEmaSeries(closes15m, 9);
    const ema21_15m = computeEmaSeries(closes15m, 21);
    const lastEma9 = ema9_15m[ema9_15m.length - 1] ?? safeMark;
    const lastEma21 = ema21_15m[ema21_15m.length - 1] ?? safeMark;

    const bias15m = classifyTfBias(params.bars15m);
    const bias1h = classifyTfBias(params.bars1h);
    const bias4h = classifyTfBias(params.bars4h);

    const desiredTfBias = isShort ? "BEARISH" : "BULLISH";
    const opposingTfBias = isShort ? "BULLISH" : "BEARISH";
    const biases = [bias15m, bias1h, bias4h];
    const mtfAlignedCount = biases.filter((b) => b === desiredTfBias).length;
    const mtfOpposingCount = biases.filter((b) => b === opposingTfBias).length;

    const emaAligned15m = isShort ? (lastEma9 <= lastEma21 && safeMark <= lastEma21 * 1.003) : (lastEma9 >= lastEma21 && safeMark >= lastEma21 * 0.997);
    const emaAligned = emaAligned15m && mtfOpposingCount <= 1;

    // Overall market trend bias (neutral view of the pair)
    const bullVotes = biases.filter((b) => b === "BULLISH").length;
    const bearVotes = biases.filter((b) => b === "BEARISH").length;
    const trendBias: "BULLISH" | "BEARISH" | "RANGE" =
        bullVotes > bearVotes ? "BULLISH" : (bearVotes > bullVotes ? "BEARISH" : "RANGE");

    // Recent closed bars swing structure (exclude current unclosed candle if available)
    const closed15m = params.bars15m.length > 2 ? params.bars15m.slice(0, -1) : params.bars15m;
    const swingWindow = closed15m.slice(-18);
    const swingHigh15m = swingWindow.length > 0 ? Math.max(...swingWindow.map((b) => b.high)) : null;
    const swingLow15m = swingWindow.length > 0 ? Math.min(...swingWindow.map((b) => b.low)) : null;

    // Volume intelligence: RVOL, buying/selling pressure, climax & deceleration
    const volWindow = closed15m.slice(-20);
    const avgVol = volWindow.length > 0
        ? volWindow.reduce((sum, b) => sum + Math.max(0, b.volume), 0) / volWindow.length
        : 0;
    const recent3 = closed15m.slice(-3);
    const recentVol = recent3.length > 0
        ? recent3.reduce((sum, b) => sum + Math.max(0, b.volume), 0) / recent3.length
        : 0;
    const lastVol = closed15m.length > 0 ? Math.max(0, closed15m[closed15m.length - 1].volume) : 0;
    const rvol = avgVol > 1e-9 ? Number((recentVol / avgVol).toFixed(2)) : 1.0;
    let buyVolSum = 0;
    let totalRecentVol = 0;
    for (const b of closed15m.slice(-6)) {
        const range = Math.max(b.high - b.low, 1e-12);
        const buyFrac = Math.max(0, Math.min(1, (b.close - b.low) / range));
        buyVolSum += Math.max(0, b.volume) * buyFrac;
        totalRecentVol += Math.max(0, b.volume);
    }
    const buyingPressurePct = totalRecentVol > 1e-9 ? Math.round((buyVolSum / totalRecentVol) * 100) : 50;
    const isClimax = avgVol > 1e-9 && lastVol >= avgVol * 2.25;
    const prev3 = closed15m.slice(-6, -3);
    const prev3Vol = prev3.length > 0
        ? prev3.reduce((sum, b) => sum + Math.max(0, b.volume), 0) / prev3.length
        : avgVol;
    const isDecelerating = prev3Vol > 1e-9 && recentVol < prev3Vol * 0.72;

    // Volatility expansion check (compare recent 6-bar true range vs ATR14)
    const recentRanges = closed15m.slice(-6).map((b) => Math.max(b.high - b.low, 0));
    const avgRecentRange = recentRanges.length > 0
        ? recentRanges.reduce((a, b) => a + b, 0) / recentRanges.length
        : atr14;
    const volatilityExpanding = avgRecentRange >= atr14 * 1.08;

    // Momentum slope (RSI 14 current vs 4 bars prior)
    const rsiPrev = closes15m.length > 18 ? computeRsi(closes15m.slice(0, -4), 14) : rsi15m;
    const rawRsiSlope = rsi15m - rsiPrev;
    const momentumSlope = Number((isShort ? -rawRsiSlope : rawRsiSlope).toFixed(1));

    // Pivot Support & Resistance clusters (use 15m + 1h closed bars)
    const srBars = [...(params.bars1h.length > 4 ? params.bars1h.slice(0, -1).slice(-40) : []), ...closed15m.slice(-60)];
    const pivotHighs: number[] = [];
    const pivotLows: number[] = [];
    for (let i = 2; i < srBars.length - 2; i++) {
        const b = srBars[i];
        if (b.high >= srBars[i - 1].high && b.high >= srBars[i + 1].high && b.high >= srBars[i - 2].high && b.high >= srBars[i + 2].high) {
            pivotHighs.push(b.high);
        }
        if (b.low <= srBars[i - 1].low && b.low <= srBars[i + 1].low && b.low <= srBars[i - 2].low && b.low <= srBars[i + 2].low) {
            pivotLows.push(b.low);
        }
    }
    const aboveMark = pivotHighs.filter((p) => p > safeMark + atr14 * 0.25).sort((a, b) => a - b);
    const belowMark = pivotLows.filter((p) => p < safeMark - atr14 * 0.25).sort((a, b) => b - a);
    const nearestResistance = aboveMark.length > 0 ? aboveMark[0] : (swingHigh15m && swingHigh15m > safeMark ? swingHigh15m : null);
    const nearestSupport = belowMark.length > 0 ? belowMark[0] : (swingLow15m && swingLow15m < safeMark ? swingLow15m : null);

    // Fibonacci retracements & extensions anchored to recent swing structure
    const fibSpan = swingHigh15m !== null && swingLow15m !== null && swingHigh15m > swingLow15m
        ? (swingHigh15m - swingLow15m)
        : Math.max(atr14 * 3, safeEntry * 0.02);
    const fibBase = isShort ? (swingHigh15m ?? safeEntry + fibSpan * 0.5) : (swingLow15m ?? safeEntry - fibSpan * 0.5);
    const fibonacciLevels = isShort
        ? {
            ret382: fibBase - fibSpan * 0.382,
            ret618: fibBase - fibSpan * 0.618,
            ext1272: Math.max(safeEntry * 0.05, fibBase - fibSpan * 1.272),
            ext1618: Math.max(safeEntry * 0.05, fibBase - fibSpan * 1.618),
            ext2618: Math.max(safeEntry * 0.05, fibBase - fibSpan * 2.618)
        }
        : {
            ret382: fibBase + fibSpan * 0.382,
            ret618: fibBase + fibSpan * 0.618,
            ext1272: fibBase + fibSpan * 1.272,
            ext1618: fibBase + fibSpan * 1.618,
            ext2618: fibBase + fibSpan * 2.618
        };

    // Structural obstacle directly ahead of position?
    const obstacleAhead = isShort
        ? (nearestSupport !== null && safeMark - nearestSupport > 0 && safeMark - nearestSupport <= atr14 * 1.25)
        : (nearestResistance !== null && nearestResistance - safeMark > 0 && nearestResistance - safeMark <= atr14 * 1.25);

    // Position-aligned directional strength & reversal risk scores (0..100)
    const diFavorable = isShort ? minusDi > plusDi : plusDi > minusDi;
    let trendStrengthScore = 40;
    trendStrengthScore += mtfAlignedCount * 15;
    if (emaAligned15m) trendStrengthScore += 10;
    if (adx15m >= 25) trendStrengthScore += 10;
    else if (adx15m < 17) trendStrengthScore -= 10;
    if (diFavorable) trendStrengthScore += 6;
    if (momentumSlope >= 2.5) trendStrengthScore += 5;
    if (rvol >= 1.25 && ((isShort && buyingPressurePct <= 45) || (!isShort && buyingPressurePct >= 55))) {
        trendStrengthScore += 4;
    }
    trendStrengthScore -= mtfOpposingCount * 12;
    trendStrengthScore = Math.max(10, Math.min(96, Math.round(trendStrengthScore)));

    let reversalRiskScore = 15;
    reversalRiskScore += mtfOpposingCount * 18;
    if (!emaAligned15m) reversalRiskScore += 16;
    if (!diFavorable && adx15m >= 20) reversalRiskScore += 14;
    if (isShort && rsi15m <= 28) reversalRiskScore += 10; // oversold bounce risk on short
    if (!isShort && rsi15m >= 72) reversalRiskScore += 10; // overbought pullback risk on long
    if (momentumSlope <= -5) reversalRiskScore += 8;
    if (isClimax && ((isShort && buyingPressurePct >= 58) || (!isShort && buyingPressurePct <= 42))) {
        reversalRiskScore += 10;
    }
    if (isShort && swingHigh15m && safeMark > swingHigh15m) reversalRiskScore += 18;
    if (!isShort && swingLow15m && safeMark < swingLow15m) reversalRiskScore += 18;
    reversalRiskScore = Math.max(5, Math.min(95, Math.round(reversalRiskScore)));

    const exhaustionProbabilityPct = Math.max(
        5,
        Math.min(
            98,
            Math.round(
                reversalRiskScore * 0.6 +
                (isClimax ? 16 : 0) +
                (isDecelerating ? 10 : 0) +
                (momentumSlope <= -4 ? 12 : 0) +
                (isShort ? (rsi15m < 26 ? 12 : 0) : (rsi15m > 74 ? 12 : 0))
            )
        )
    );
    const remainingMoveScore = Math.max(
        5,
        Math.min(
            98,
            Math.round(
                trendStrengthScore * 0.55 +
                (100 - exhaustionProbabilityPct) * 0.35 +
                (volatilityExpanding ? 10 : 0) -
                (obstacleAhead ? 12 : 0)
            )
        )
    );

    const earlyReversalWarningAgainstPosition = reversalRiskScore >= 55 || (!emaAligned15m && mtfOpposingCount >= 2);
    const confirmedReversalAgainstPosition = reversalRiskScore >= 76 && !emaAligned15m && mtfOpposingCount >= 2 && !diFavorable;
    const structuralInvalidationPrice = isShort
        ? (swingHigh15m !== null ? swingHigh15m + atr14 * 0.35 : null)
        : (swingLow15m !== null ? swingLow15m - atr14 * 0.35 : null);
    const invalidationTriggeredByEngine =
        confirmedReversalAgainstPosition &&
        structuralInvalidationPrice !== null &&
        (isShort ? safeMark >= structuralInvalidationPrice : safeMark <= structuralInvalidationPrice);

    // Trailing swing candidate tightly hugging valid structure
    const swingTrailingCandidate = isShort
        ? (swingHigh15m !== null ? swingHigh15m + atr14 * 0.25 : null)
        : (swingLow15m !== null ? swingLow15m - atr14 * 0.25 : null);

    // Recommended Initial Protective SL when exchange SL is absent
    const minStopDist = Math.max(atr14 * 1.35, safeMark * 0.008);
    const maxStopDist = safeEntry * (params.leverage >= 20 ? 0.035 : 0.065);
    const slMultiplier = reversalRiskScore >= 50 ? 1.35 : (trendStrengthScore >= 70 ? 1.9 : 1.6);
    const atrStopDist = Math.max(minStopDist, Math.min(maxStopDist, atr14 * slMultiplier));

    let recommendedInitialSl: number;
    if (isShort) {
        const anchorHigh = Math.max(safeEntry, safeMark);
        const structCandidate = swingHigh15m !== null && swingHigh15m > safeMark + atr14 * 0.6
            ? swingHigh15m + atr14 * 0.3
            : anchorHigh + atrStopDist;
        const bounded = Math.max(safeMark + minStopDist, Math.min(anchorHigh + maxStopDist, structCandidate));
        recommendedInitialSl = bounded;
    } else {
        const anchorLow = Math.min(safeEntry, safeMark);
        const structCandidate = swingLow15m !== null && swingLow15m < safeMark - atr14 * 0.6
            ? swingLow15m - atr14 * 0.3
            : anchorLow - atrStopDist;
        const bounded = Math.min(safeMark - minStopDist, Math.max(anchorLow - maxStopDist, structCandidate));
        recommendedInitialSl = Math.max(safeEntry * 0.5, bounded);
    }

    // Dynamic Trend-Adaptive TP1, TP2, TP3 Targets incorporating Fibonacci extensions & S/R barriers
    const existingSl = params.currentStopLoss !== null && params.currentStopLoss > 0
        ? params.currentStopLoss
        : recommendedInitialSl;
    const baseRiskUnit = Math.max(
        Math.abs(safeEntry - existingSl),
        atr14 * 1.35,
        safeEntry * 0.008
    );

    const strongTrend = trendStrengthScore >= 68 && emaAligned && reversalRiskScore < 35;
    const weakTrend = reversalRiskScore >= 48 || !emaAligned || adx15m < 18 || exhaustionProbabilityPct >= 62;
    const [m1, m2, m3] = strongTrend
        ? [1.5, 2.75, 4.25]
        : (weakTrend ? [0.95, 1.65, 2.35] : [1.25, 2.25, 3.25]);

    let rawTp1 = isShort ? safeEntry - baseRiskUnit * m1 : safeEntry + baseRiskUnit * m1;
    let rawTp2 = isShort ? safeEntry - baseRiskUnit * m2 : safeEntry + baseRiskUnit * m2;
    let rawTp3 = isShort ? safeEntry - baseRiskUnit * m3 : safeEntry + baseRiskUnit * m3;

    // Blend toward nearest strong structural S/R or Fibonacci extension if it lies reasonably ahead
    if (isShort) {
        if (nearestSupport !== null && nearestSupport < safeEntry - atr14 * 0.8 && nearestSupport > rawTp1) {
            rawTp1 = (rawTp1 * 0.4) + (nearestSupport * 0.6);
        }
        if (fibonacciLevels.ext1618 < rawTp1 && fibonacciLevels.ext1618 > rawTp3 * 0.9) {
            rawTp2 = strongTrend ? Math.min(rawTp2, fibonacciLevels.ext1618) : (rawTp2 * 0.5 + fibonacciLevels.ext1618 * 0.5);
        }
        if (strongTrend && fibonacciLevels.ext2618 < rawTp2) {
            rawTp3 = Math.min(rawTp3, fibonacciLevels.ext2618);
        }
    } else {
        if (nearestResistance !== null && nearestResistance > safeEntry + atr14 * 0.8 && nearestResistance < rawTp1) {
            rawTp1 = (rawTp1 * 0.4) + (nearestResistance * 0.6);
        }
        if (fibonacciLevels.ext1618 > rawTp1 && fibonacciLevels.ext1618 < rawTp3 * 1.1) {
            rawTp2 = strongTrend ? Math.max(rawTp2, fibonacciLevels.ext1618) : (rawTp2 * 0.5 + fibonacciLevels.ext1618 * 0.5);
        }
        if (strongTrend && fibonacciLevels.ext2618 > rawTp2) {
            rawTp3 = Math.max(rawTp3, fibonacciLevels.ext2618);
        }
    }

    const tp1TargetPrice = Math.max(safeEntry * 0.05, rawTp1);
    const tp2TargetPrice = Math.max(safeEntry * 0.05, isShort ? Math.min(tp1TargetPrice - atr14 * 0.4, rawTp2) : Math.max(tp1TargetPrice + atr14 * 0.4, rawTp2));
    const tp3TargetPrice = Math.max(safeEntry * 0.05, isShort ? Math.min(tp2TargetPrice - atr14 * 0.5, rawTp3) : Math.max(tp2TargetPrice + atr14 * 0.5, rawTp3));

    // Pick the active runner/next protective TP target on the profitable side of current markPrice
    const minTpGap = Math.max(atr14 * 0.35, safeMark * 0.0025);
    const candidates = [
        tp1TargetPrice,
        tp2TargetPrice,
        tp3TargetPrice,
        isShort ? safeEntry - baseRiskUnit * (m3 + 1.0) : safeEntry + baseRiskUnit * (m3 + 1.0)
    ];
    const validFutureTp = candidates.find((c) =>
        isShort ? c < safeMark - minTpGap : c > safeMark + minTpGap
    ) ?? (isShort ? Math.max(safeMark * 0.1, safeMark - Math.max(minTpGap * 1.5, baseRiskUnit)) : safeMark + Math.max(minTpGap * 1.5, baseRiskUnit));

    const isDataReliable = params.dataSource !== "FALLBACK_LOCAL" && params.bars15m.length >= 20;

    const signals: PositionMarketSignals = {
        atr14,
        adx14: Number(adx15m.toFixed(1)),
        emaAligned,
        trendStrengthScore,
        reversalRiskScore,
        confirmedReversalAgainstPosition,
        earlyReversalWarningAgainstPosition,
        invalidationTriggeredByEngine,
        structuralInvalidationPrice,
        swingTrailingCandidate,
        hasStrongObstacleAhead: obstacleAhead || (weakTrend && mtfOpposingCount >= 2),
        mtfAlignedCount,
        totalMtfCount: 3,
        fundingRatePer8hPct: params.fundingRatePer8hPct,
        marketDataTimestampMs: effectiveTs,
        tp1TargetPrice,
        tp2TargetPrice,
        tp3TargetPrice,
        recommendedInitialSl,
        recommendedExchangeTp: validFutureTp,
        trendBias,
        isDataReliable,
        volatilityExpanding,
        momentumSlope,
        exhaustionProbabilityPct,
        remainingMoveScore,
        aiDecision: null
    };

    return {
        signals,
        trendBias,
        dataSource: params.dataSource,
        isDataReliable,
        adx14: Number(adx15m.toFixed(1)),
        atrPct: Number(atrPct.toFixed(2)),
        swingHigh15m,
        swingLow15m,
        dailyBias: bias4h,
        fourHourBias: bias4h,
        oneHourBias: bias1h,
        fifteenMinBias: bias15m,
        fibonacciLevels,
        supportResistance: { nearestSupport, nearestResistance },
        volumeIntelligence: { rvol, buyingPressurePct, isClimax, isDecelerating },
        momentumSlope,
        remainingMoveScore,
        exhaustionProbabilityPct,
        volatilityExpanding
    };
}

export async function computeLivePositionMarketSignals(
    ctx: LiveTrendPositionContext
): Promise<LivePositionSignalsBundle> {
    const fetchFn = ctx.fetchFn ?? fetch;
    const cleanSym = ctx.symbol.trim().toUpperCase();

    const trySource = async (source: "BYBIT" | "BINANCE") => {
        const fetcher = source === "BYBIT" ? fetchBybitPublicKlines : fetchBinancePublicKlines;
        const [bars15m, bars1h, bars4h] = await Promise.all([
            fetcher(cleanSym, "15m", 120, fetchFn),
            fetcher(cleanSym, "1h", 80, fetchFn),
            fetcher(cleanSym, "4h", 60, fetchFn)
        ]);
        if (bars15m.length < 20) throw new Error(`Insufficient 15m bars from ${source}`);
        return { bars15m, bars1h, bars4h, source };
    };

    const primary: "BYBIT" | "BINANCE" = ctx.exchange === "BYBIT" ? "BYBIT" : "BINANCE";

    let bars15m: OhlcBar[] = [];
    let bars1h: OhlcBar[] = [];
    let bars4h: OhlcBar[] = [];
    let dataSource: "BYBIT_PUBLIC" | "BINANCE_PUBLIC" | "FALLBACK_LOCAL" = "FALLBACK_LOCAL";

    try {
        const res = await trySource(primary);
        bars15m = res.bars15m;
        bars1h = res.bars1h;
        bars4h = res.bars4h;
        dataSource = primary === "BYBIT" ? "BYBIT_PUBLIC" : "BINANCE_PUBLIC";
    } catch {
        // Strict exchange isolation: never silently mix Binance/Bybit prices for execution decisions.
        // Mark FALLBACK_LOCAL so isDataReliable=false prevents destructive exits while keeping existing SL intact.
        const p = ctx.markPrice > 0 ? ctx.markPrice : ctx.entryPrice;
        const syntheticBars: OhlcBar[] = Array.from({ length: 30 }, (_, idx) => ({
            openTimeMs: ctx.nowMs - (30 - idx) * 15 * 60_000,
            open: p,
            high: p * 1.005,
            low: p * 0.995,
            close: p,
            volume: 0
        }));
        bars15m = syntheticBars;
        bars1h = syntheticBars;
        bars4h = syntheticBars;
        dataSource = "FALLBACK_LOCAL";
    }

    const fundingRatePer8hPct = await fetchLiveFundingRatePct(cleanSym, ctx.exchange, fetchFn);
    return derivePositionSignalsFromKlines({
        side: ctx.side,
        entryPrice: ctx.entryPrice,
        markPrice: ctx.markPrice,
        currentStopLoss: ctx.currentStopLoss,
        currentTakeProfit: ctx.currentTakeProfit,
        leverage: ctx.leverage,
        bars15m,
        bars1h,
        bars4h,
        fundingRatePer8hPct,
        nowMs: ctx.nowMs,
        dataSource
    });
}
