import { computeBollingerBands, computeSma, type AdxPoint, type Candle } from "./indicators.ts";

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

export const ALL_STRATEGY_PERMISSIONS: StrategyPermission[] = [
    StrategyPermission.TREND_FOLLOWING_PULLBACK,
    StrategyPermission.BREAKOUT_CONTINUATION,
    StrategyPermission.MEAN_REVERSION_SR,
    StrategyPermission.REVERSAL_CHOCH_SWEEP
];

export type RegimeDirectionalBias = "BULLISH" | "BEARISH" | "NEUTRAL";
export type RegimeVolatilityCondition = "COMPRESSED" | "LOW" | "NORMAL" | "EXPANDING" | "EXTREME";
export type RegimeLifecycleStageLike =
    | "EARLY_FORMATION"
    | "EARLY_EXPANSION"
    | "EARLY_TREND"
    | "TREND_EXPANSION"
    | "ACTIVE_TREND"
    | "MATURE_TREND"
    | "TREND_EXHAUSTION"
    | "EXHAUSTED_TREND"
    | "REVERSAL_CONFIRMED"
    | "REVERSAL_NEW_TREND";
export type RegimeReversalStateLike =
    | "NONE"
    | "EARLY_EXHAUSTION_WARNING"
    | "DEVELOPING_REVERSAL"
    | "CONFIRMED_STRUCTURAL_REVERSAL"
    | "FAILED_REVERSAL"
    | "NEW_TREND_ESTABLISHED";

export interface MarketRegimeReport {
    regime: MarketRegime8;
    confidenceScore: number;
    ema20SlopePct: number;
    ema50SlopePct: number;
    adx14: number;
    plusDi: number;
    minusDi: number;
    bbWidthPct: number;
    bbWidthPercentile: number;
    atrPct: number;
    rangeRatio: number;
    dominantPersistencePct: number;
    volumeRatio: number;
    permittedStrategies: StrategyPermission[];
    blockedStrategies: StrategyPermission[];
    directionalBias: RegimeDirectionalBias;
    volatilityCondition: RegimeVolatilityCondition;
    trendStrength: number;
    evidence: string[];
    classificationReason: string;
    hysteresisApplied: boolean;
    contextualStrategies: StrategyPermission[];
    summary: string;
}

function clamp(v: number, lo: number, hi: number): number {
    return Math.max(lo, Math.min(hi, v));
}

export function strategyPermissionsFor(regime: MarketRegime8): StrategyPermission[] {
    switch (regime) {
        case MarketRegime8.STRONG_BULLISH_TREND:
        case MarketRegime8.STRONG_BEARISH_TREND:
            return [StrategyPermission.TREND_FOLLOWING_PULLBACK, StrategyPermission.BREAKOUT_CONTINUATION];
        case MarketRegime8.WEAK_TREND:
            return [
                StrategyPermission.TREND_FOLLOWING_PULLBACK,
                StrategyPermission.BREAKOUT_CONTINUATION,
                StrategyPermission.MEAN_REVERSION_SR
            ];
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

export function contextualPermissionsFor(
    regime: MarketRegime8,
    lifecycleStage: RegimeLifecycleStageLike,
    reversalState: RegimeReversalStateLike
): StrategyPermission[] {
    const base = new Set<StrategyPermission>(strategyPermissionsFor(regime));
    const hasReversalContext =
        lifecycleStage === "TREND_EXHAUSTION" ||
        lifecycleStage === "EXHAUSTED_TREND" ||
        lifecycleStage === "REVERSAL_CONFIRMED" ||
        lifecycleStage === "REVERSAL_NEW_TREND" ||
        (lifecycleStage === "MATURE_TREND" &&
            (reversalState === "DEVELOPING_REVERSAL" ||
                reversalState === "CONFIRMED_STRUCTURAL_REVERSAL" ||
                reversalState === "NEW_TREND_ESTABLISHED"));
    if (hasReversalContext && regime !== MarketRegime8.UNCLASSIFIED_INSUFFICIENT_DATA) {
        base.add(StrategyPermission.REVERSAL_CHOCH_SWEEP);
    }
    if (regime === MarketRegime8.VOLATILITY_COMPRESSION) {
        base.add(StrategyPermission.TREND_FOLLOWING_PULLBACK);
    }
    return Array.from(base);
}

function computeRegimeConfidence(
    regime: MarketRegime8,
    adx14: number,
    ema20SlopePct: number,
    bbWidthPercentile: number,
    persistence: number
): number {
    switch (regime) {
        case MarketRegime8.STRONG_BULLISH_TREND:
        case MarketRegime8.STRONG_BEARISH_TREND:
            return clamp(
                60 + clamp(Math.trunc((adx14 - 22.0) * 1.2), 0, 20) + clamp(Math.trunc((persistence - 60.0) * 0.5), 0, 20),
                60,
                98
            );
        case MarketRegime8.VOLATILITY_COMPRESSION:
            return clamp(72 + clamp(Math.trunc((22.0 - bbWidthPercentile) * 1.1), 0, 24), 65, 96);
        case MarketRegime8.HIGH_VOLATILITY:
            return clamp(70 + clamp(Math.trunc((bbWidthPercentile - 80.0) * 1.2), 0, 25), 65, 96);
        case MarketRegime8.RANGE_BOUND:
            return clamp(65 + clamp(Math.trunc((18.5 - adx14) * 1.5), 0, 25), 60, 92);
        case MarketRegime8.TREND_TRANSITION:
            return 64;
        case MarketRegime8.WEAK_TREND:
            return clamp(55 + clamp(Math.trunc(Math.abs(ema20SlopePct) * 80.0), 0, 20), 50, 78);
        case MarketRegime8.UNCLASSIFIED_INSUFFICIENT_DATA:
        default:
            return 0;
    }
}

function unclassifiedReport(reason: string): MarketRegimeReport {
    return {
        regime: MarketRegime8.UNCLASSIFIED_INSUFFICIENT_DATA,
        confidenceScore: 0,
        ema20SlopePct: 0,
        ema50SlopePct: 0,
        adx14: 0,
        plusDi: 0,
        minusDi: 0,
        bbWidthPct: 0,
        bbWidthPercentile: 0,
        atrPct: 0,
        rangeRatio: 0,
        dominantPersistencePct: 0,
        volumeRatio: 1.0,
        permittedStrategies: [],
        blockedStrategies: [...ALL_STRATEGY_PERMISSIONS],
        directionalBias: "NEUTRAL",
        volatilityCondition: "NORMAL",
        trendStrength: 0,
        evidence: [reason],
        classificationReason: reason,
        hysteresisApplied: false,
        contextualStrategies: [],
        summary: reason
    };
}

export function classifyMarketRegime(
    closedCandles: Candle[],
    ema20: (number | null)[],
    ema50: (number | null)[],
    ema200: (number | null)[],
    atr14: (number | null)[],
    adxSeries: (AdxPoint | null)[],
    evalIndex = closedCandles.length - 1,
    previousRegime: MarketRegime8 | null = null,
    volumeSma20?: (number | null)[] | null
): MarketRegimeReport {
    if (closedCandles.length < 35 || evalIndex < 34 || evalIndex > closedCandles.length - 1) {
        return unclassifiedReport(`Insufficient closed history (${closedCandles.length} bars < 35 minimum).`);
    }

    const current = closedCandles[evalIndex];
    const close = current.close;
    if (!Number.isFinite(close) || close <= 0) {
        return unclassifiedReport(`Invalid closing price at index ${evalIndex}.`);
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
    const prevAdx = adxSeries[Math.max(0, evalIndex - 3)]?.adx ?? adx;
    const adxSlope = adx - prevAdx;

    const curAtr = Math.max(atr14[evalIndex] ?? close * 0.01, close * 0.0005);
    const atrPct = (curAtr / close) * 100;

    // Bollinger Band width
    const closes = closedCandles.map((c) => c.close);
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
        ? (bbWidthWindow.filter((v) => v <= bbWidthPct).length / bbWidthWindow.length) * 100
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

    const volSmaSeries = volumeSma20 ?? computeSma(closedCandles.map((c) => c.volume), 20);
    const volSma = volSmaSeries[evalIndex] ?? current.volume;
    const volumeRatio = volSma > 0 ? current.volume / volSma : 1.0;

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

    let rawRegime: MarketRegime8 = MarketRegime8.WEAK_TREND;
    if (isHighVol) rawRegime = MarketRegime8.HIGH_VOLATILITY;
    else if (isCompression) rawRegime = MarketRegime8.VOLATILITY_COMPRESSION;
    else if (strongBull) rawRegime = MarketRegime8.STRONG_BULLISH_TREND;
    else if (strongBear) rawRegime = MarketRegime8.STRONG_BEARISH_TREND;
    else if (emaCrossTransition) rawRegime = MarketRegime8.TREND_TRANSITION;
    else if (isRange) rawRegime = MarketRegime8.RANGE_BOUND;

    // Causal Hysteresis: dampen minor borderline oscillation if previousRegime already holds edge
    let hysteresisApplied = false;
    let regime: MarketRegime8 = rawRegime;
    if (previousRegime && previousRegime !== rawRegime) {
        if (
            previousRegime === MarketRegime8.STRONG_BULLISH_TREND &&
            rawRegime === MarketRegime8.WEAK_TREND &&
            close > curEma50 &&
            curEma20 > curEma50 &&
            adx >= 19.5 &&
            plusDi > minusDi
        ) {
            hysteresisApplied = true;
            regime = MarketRegime8.STRONG_BULLISH_TREND;
        } else if (
            previousRegime === MarketRegime8.STRONG_BEARISH_TREND &&
            rawRegime === MarketRegime8.WEAK_TREND &&
            close < curEma50 &&
            curEma20 < curEma50 &&
            adx >= 19.5 &&
            minusDi > plusDi
        ) {
            hysteresisApplied = true;
            regime = MarketRegime8.STRONG_BEARISH_TREND;
        } else if (
            previousRegime === MarketRegime8.RANGE_BOUND &&
            rawRegime === MarketRegime8.WEAK_TREND &&
            adx < 20.0 &&
            Math.abs(ema20SlopePct) < 0.09
        ) {
            hysteresisApplied = true;
            regime = MarketRegime8.RANGE_BOUND;
        } else if (
            previousRegime === MarketRegime8.VOLATILITY_COMPRESSION &&
            rawRegime === MarketRegime8.RANGE_BOUND &&
            bbWidthPercentile <= 28.0 &&
            adx < 20.0
        ) {
            hysteresisApplied = true;
            regime = MarketRegime8.VOLATILITY_COMPRESSION;
        }
    }

    const permitted = strategyPermissionsFor(regime);
    const blocked = ALL_STRATEGY_PERMISSIONS.filter((p) => !permitted.includes(p));
    const confidenceScore = computeRegimeConfidence(regime, adx, ema20SlopePct, bbWidthPercentile, dominantPersistence);

    let directionalBias: RegimeDirectionalBias = "NEUTRAL";
    if (regime === MarketRegime8.STRONG_BULLISH_TREND) directionalBias = "BULLISH";
    else if (regime === MarketRegime8.STRONG_BEARISH_TREND) directionalBias = "BEARISH";
    else if (close > curEma20 && curEma20 > curEma50 && plusDi > minusDi) directionalBias = "BULLISH";
    else if (close < curEma20 && curEma20 < curEma50 && minusDi > plusDi) directionalBias = "BEARISH";

    let volatilityCondition: RegimeVolatilityCondition = "NORMAL";
    if (atrPct >= 3.2 || bbWidthPct >= 11.5) volatilityCondition = "EXTREME";
    else if (isHighVol) volatilityCondition = "EXPANDING";
    else if (isCompression) volatilityCondition = "COMPRESSED";
    else if (atrPct < 0.35 && bbWidthPercentile <= 35.0) volatilityCondition = "LOW";

    const trendStrength = clamp(
        Math.trunc(
            clamp(adx * 1.4, 0, 48) +
            clamp(Math.abs(ema20SlopePct) * 60.0, 0, 22) +
            clamp(Math.max(0, dominantPersistence - 50.0) * 0.6, 0, 30)
        ),
        0,
        100
    );

    const evidence: string[] = [
        `EMA20/50 stack: ${curEma20 >= curEma50 ? "Bullish" : "Bearish"} (EMA20 slope ${ema20SlopePct >= 0 ? "+" : ""}${ema20SlopePct.toFixed(2)}%)`,
        `ADX14 ${adx.toFixed(1)} (${adxSlope >= 0 ? "+" : ""}${adxSlope.toFixed(1)} /3b) • +DI ${plusDi.toFixed(1)} vs -DI ${minusDi.toFixed(1)}`,
        `ATR ${atrPct.toFixed(2)}% • BBW ${bbWidthPct.toFixed(2)}% (P${bbWidthPercentile.toFixed(0)})`,
        `20-bar EMA persistence: Bull ${bullPersistence.toFixed(0)}% / Bear ${bearPersistence.toFixed(0)}% • Range ratio ${rangeRatio.toFixed(1)}x ATR`,
        `Volume ${volumeRatio.toFixed(2)}x SMA20`
    ];
    if (hysteresisApplied) {
        evidence.push(`Regime hysteresis preserved ${regime} across borderline noise`);
    }

    let classificationReason = "Insufficient or invalid candle history.";
    if (regime === MarketRegime8.STRONG_BULLISH_TREND) {
        classificationReason = "EMA20>EMA50 (+slope), price above EMAs, +DI>-DI, ADX>=22, and >=60% bull persistence.";
    } else if (regime === MarketRegime8.STRONG_BEARISH_TREND) {
        classificationReason = "EMA20<EMA50 (-slope), price below EMAs, -DI>+DI, ADX>=22, and >=60% bear persistence.";
    } else if (regime === MarketRegime8.HIGH_VOLATILITY) {
        classificationReason = `Elevated ATR/BBW expansion (${atrPct.toFixed(2)}% ATR / P${bbWidthPercentile.toFixed(0)} BBW).`;
    } else if (regime === MarketRegime8.VOLATILITY_COMPRESSION) {
        classificationReason = `Tight Bollinger squeeze (P${bbWidthPercentile.toFixed(0)}) with low ADX and contained range.`;
    } else if (regime === MarketRegime8.TREND_TRANSITION) {
        classificationReason = "Slope/momentum divergence against prevailing EMA stack indicates transition watch.";
    } else if (regime === MarketRegime8.RANGE_BOUND) {
        classificationReason = "Low ADX (<18), flat EMA20 slope, and contained oscillation range.";
    } else if (regime === MarketRegime8.WEAK_TREND) {
        classificationReason = "Directional lean present without full strong-trend persistence or ADX threshold.";
    }

    const summary = `${regime} • ADX ${adx.toFixed(1)} • ATR ${atrPct.toFixed(2)}% • BBW ${bbWidthPct.toFixed(2)}% (P${bbWidthPercentile.toFixed(0)}) • EMA20 Slope ${ema20SlopePct >= 0 ? "+" : ""}${ema20SlopePct.toFixed(2)}%`;

    return {
        regime,
        confidenceScore,
        ema20SlopePct,
        ema50SlopePct,
        adx14: adx,
        plusDi,
        minusDi,
        bbWidthPct,
        bbWidthPercentile,
        atrPct,
        rangeRatio,
        dominantPersistencePct: dominantPersistence,
        volumeRatio,
        permittedStrategies: permitted,
        blockedStrategies: blocked,
        directionalBias,
        volatilityCondition,
        trendStrength,
        evidence,
        classificationReason,
        hysteresisApplied,
        contextualStrategies: [...permitted],
        summary
    };
}
