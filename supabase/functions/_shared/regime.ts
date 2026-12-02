import { computeBollingerBands, type AdxPoint, type Candle } from "./indicators.ts";

export const MarketRegime8 = {
    STRONG_BULLISH_TREND: "STRONG_BULLISH_TREND",
    STRONG_BEARISH_TREND: "STRONG_BEARISH_TREND",
    WEAK_TREND: "WEAK_TREND",
    RANGE_BOUND: "RANGE_BOUND",
    HIGH_VOLATILITY: "HIGH_VOLATILITY",
    VOLATILITY_COMPRESSION: "VOLATILITY_COMPRESSION",
    TREND_TRANSITION: "TREND_TRANSITION",
    UNCLASSIFIED_INSUFFICIENT_DATA: "UNCLASSIFIED_INSUFFICIENT_DATA"
} as const;
export type MarketRegime8 = (typeof MarketRegime8)[keyof typeof MarketRegime8];

export const StrategyPermission = {
    TREND_FOLLOWING_PULLBACK: "TREND_FOLLOWING_PULLBACK",
    BREAKOUT_CONTINUATION: "BREAKOUT_CONTINUATION",
    MEAN_REVERSION_SR: "MEAN_REVERSION_SR",
    REVERSAL_CHOCH_SWEEP: "REVERSAL_CHOCH_SWEEP"
} as const;
export type StrategyPermission = (typeof StrategyPermission)[keyof typeof StrategyPermission];

export interface MarketRegimeReport {
    regime: MarketRegime8;
    confidenceScore: number;
    adx14: number;
    plusDi: number;
    minusDi: number;
    bbWidthPct: number;
    atrPct: number;
    dominantPersistencePct: number;
    permittedStrategies: StrategyPermission[];
    summary: string;
}

export function strategyPermissionsFor(regime: MarketRegime8): StrategyPermission[] {
    switch (regime) {
        case MarketRegime8.STRONG_BULLISH_TREND:
        case MarketRegime8.STRONG_BEARISH_TREND:
            return [StrategyPermission.TREND_FOLLOWING_PULLBACK, StrategyPermission.BREAKOUT_CONTINUATION];
        case MarketRegime8.WEAK_TREND:
            return [StrategyPermission.TREND_FOLLOWING_PULLBACK, StrategyPermission.BREAKOUT_CONTINUATION, StrategyPermission.MEAN_REVERSION_SR];
        case MarketRegime8.RANGE_BOUND:
            return [StrategyPermission.MEAN_REVERSION_SR, StrategyPermission.REVERSAL_CHOCH_SWEEP];
        case MarketRegime8.HIGH_VOLATILITY:
            return [StrategyPermission.REVERSAL_CHOCH_SWEEP, StrategyPermission.TREND_FOLLOWING_PULLBACK];
        case MarketRegime8.VOLATILITY_COMPRESSION:
            return [StrategyPermission.BREAKOUT_CONTINUATION];
        case MarketRegime8.TREND_TRANSITION:
            return [StrategyPermission.REVERSAL_CHOCH_SWEEP, StrategyPermission.TREND_FOLLOWING_PULLBACK];
        case MarketRegime8.UNCLASSIFIED_INSUFFICIENT_DATA:
        default:
            return [];
    }
}

export function classifyMarketRegime(
    closedCandles: Candle[],
    ema20: (number | null)[],
    ema50: (number | null)[],
    ema200: (number | null)[],
    atr14: (number | null)[],
    adxSeries: (AdxPoint | null)[],
    evalIndex = closedCandles.length - 1
): MarketRegimeReport {
    if (closedCandles.length < 35 || evalIndex < 34 || evalIndex > closedCandles.length - 1) {
        return {
            regime: MarketRegime8.UNCLASSIFIED_INSUFFICIENT_DATA,
            confidenceScore: 0,
            adx14: 0,
            plusDi: 0,
            minusDi: 0,
            bbWidthPct: 0,
            atrPct: 0,
            dominantPersistencePct: 0,
            permittedStrategies: [],
            summary: "Insufficient closed history (< 35 bars)"
        };
    }

    const current = closedCandles[evalIndex];
    const close = current.close;
    if (!Number.isFinite(close) || close <= 0) {
        return {
            regime: MarketRegime8.UNCLASSIFIED_INSUFFICIENT_DATA,
            confidenceScore: 0,
            adx14: 0,
            plusDi: 0,
            minusDi: 0,
            bbWidthPct: 0,
            atrPct: 0,
            dominantPersistencePct: 0,
            permittedStrategies: [],
            summary: "Invalid close price"
        };
    }

    const curEma20 = ema20[evalIndex] ?? close;
    const lookback5 = Math.max(0, evalIndex - 5);
    const prevEma20 = ema20[lookback5] ?? curEma20;
    const ema20SlopePct = prevEma20 > 0 ? ((curEma20 - prevEma20) / prevEma20) * 100 : 0;

    const curEma50 = ema50[evalIndex] ?? curEma20;
    const lookback8 = Math.max(0, evalIndex - 8);
    const prevEma50 = ema50[lookback8] ?? curEma50;
    const ema50SlopePct = prevEma50 > 0 ? ((curEma50 - prevEma50) / prevEma50) * 100 : 0;

    const curEma200 = ema200[evalIndex];

    const adxPt = adxSeries[evalIndex];
    const adx = adxPt?.adx ?? 0;
    const plusDi = adxPt?.plusDi ?? 0;
    const minusDi = adxPt?.minusDi ?? 0;

    const curAtr = Math.max(atr14[evalIndex] ?? (close * 0.01), close * 0.0005);
    const atrPct = (curAtr / close) * 100;

    // Bollinger Band width
    const closes = closedCandles.map(c => c.close);
    const bb = computeBollingerBands(closes, 20, 2.0);
    const bbWidthWindow: number[] = [];
    const bbStart = Math.max(0, evalIndex - 99);
    for (let i = bbStart; i <= evalIndex; i++) {
        const u = bb.upper[i];
        const m = bb.middle[i];
        const l = bb.lower[i];
        if (u !== null && m !== null && l !== null && m > 0) {
            bbWidthWindow.push(((u - l) / m) * 100);
        }
    }
    const bbWidthPct = bbWidthWindow.length > 0 ? bbWidthWindow[bbWidthWindow.length - 1] : 0;
    const bbWidthPercentile = bbWidthWindow.length >= 10
        ? (bbWidthWindow.filter(v => v <= bbWidthPct).length / bbWidthWindow.length) * 100
        : 50;

    // Range ratio and persistence over last 20 bars
    const rangeWindowStart = Math.max(0, evalIndex - 19);
    let winHigh = -Infinity;
    let winLow = Infinity;
    let aboveEma20Count = 0;
    let belowEma20Count = 0;
    let windowBars = 0;

    for (let i = rangeWindowStart; i <= evalIndex; i++) {
        const c = closedCandles[i];
        if (c.high > winHigh) winHigh = c.high;
        if (c.low < winLow) winLow = c.low;
        const bEma20 = ema20[i] ?? curEma20;
        if (c.close >= bEma20) aboveEma20Count++;
        else belowEma20Count++;
        windowBars++;
    }

    const rangeRatio = curAtr > 0 && Number.isFinite(winHigh) && Number.isFinite(winLow)
        ? (winHigh - winLow) / curAtr
        : 0;
    const bullPersistence = (aboveEma20Count / Math.max(1, windowBars)) * 100;
    const bearPersistence = (belowEma20Count / Math.max(1, windowBars)) * 100;
    const dominantPersistence = Math.max(bullPersistence, bearPersistence);

    const isHighVol = atrPct >= 2.8 || bbWidthPct >= 10.5 || (bbWidthPercentile >= 92.0 && atrPct >= 1.6);
    const isCompression = !isHighVol &&
        bbWidthWindow.length >= 15 &&
        bbWidthPercentile <= 22.0 &&
        bbWidthPct <= 2.3 &&
        adx < 22.0 &&
        rangeRatio <= 4.8;

    const strongBull = close > curEma20 &&
        curEma20 > curEma50 &&
        ema20SlopePct > 0.035 &&
        (curEma200 === null || curEma200 === undefined || close > curEma200) &&
        adx >= 22.0 &&
        plusDi > minusDi &&
        bullPersistence >= 60.0;

    const strongBear = close < curEma20 &&
        curEma20 < curEma50 &&
        ema20SlopePct < -0.035 &&
        (curEma200 === null || curEma200 === undefined || close < curEma200) &&
        adx >= 22.0 &&
        minusDi > plusDi &&
        bearPersistence >= 60.0;

    const emaCrossTransition =
        (curEma20 > curEma50 && ema20SlopePct < -0.03 && close < curEma20) ||
        (curEma20 < curEma50 && ema20SlopePct > 0.03 && close > curEma20) ||
        (Math.abs(curEma20 - curEma50) / close < 0.0025 && adx >= 15.0 && adx <= 26.0 && Math.abs(ema20SlopePct) >= 0.03);

    const isRange = !isHighVol &&
        !isCompression &&
        adx < 18.0 &&
        Math.abs(ema20SlopePct) < 0.07 &&
        rangeRatio <= 6.2 &&
        bbWidthPct < 5.5;

    let regime = MarketRegime8.WEAK_TREND;
    if (isHighVol) regime = MarketRegime8.HIGH_VOLATILITY;
    else if (isCompression) regime = MarketRegime8.VOLATILITY_COMPRESSION;
    else if (strongBull) regime = MarketRegime8.STRONG_BULLISH_TREND;
    else if (strongBear) regime = MarketRegime8.STRONG_BEARISH_TREND;
    else if (emaCrossTransition) regime = MarketRegime8.TREND_TRANSITION;
    else if (isRange) regime = MarketRegime8.RANGE_BOUND;

    let confidenceScore = 60;
    if (regime === MarketRegime8.STRONG_BULLISH_TREND || regime === MarketRegime8.STRONG_BEARISH_TREND) {
        confidenceScore = Math.min(95, Math.round(50 + adx * 1.2 + dominantPersistence * 0.2));
    } else if (regime === MarketRegime8.VOLATILITY_COMPRESSION) {
        confidenceScore = 80;
    } else if (regime === MarketRegime8.RANGE_BOUND) {
        confidenceScore = 75;
    }

    return {
        regime,
        confidenceScore,
        adx14: adx,
        plusDi,
        minusDi,
        bbWidthPct,
        atrPct,
        dominantPersistencePct: dominantPersistence,
        permittedStrategies: strategyPermissionsFor(regime),
        summary: `${regime} (ADX: ${adx.toFixed(1)}, BBW: ${bbWidthPct.toFixed(1)}%)`
    };
}
