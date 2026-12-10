import type { Candle } from "./indicators.ts";
import { analyzeMarketStructure, type CausalStructureResult, MarketStructureState } from "./structure.ts";
import {
    CandlestickDirection,
    CandlestickPatternKind,
    CandlestickPatternState,
    detectCandlestickPatterns
} from "./patterns.ts";

export const BreakoutDirection = {
    BULLISH: "BULLISH",
    BEARISH: "BEARISH",
    NONE: "NONE"
} as const;
export type BreakoutDirection = (typeof BreakoutDirection)[keyof typeof BreakoutDirection];

export const CandlePatternType = {
    BULLISH_ENGULFING: "BULLISH_ENGULFING",
    BEARISH_ENGULFING: "BEARISH_ENGULFING",
    BULLISH_PIN_BAR: "BULLISH_PIN_BAR",
    BEARISH_PIN_BAR: "BEARISH_PIN_BAR",
    STRONG_BULL_MARUBOZU: "STRONG_BULL_MARUBOZU",
    STRONG_BEAR_MARUBOZU: "STRONG_BEAR_MARUBOZU",
    NONE: "NONE"
} as const;
export type CandlePatternType = (typeof CandlePatternType)[keyof typeof CandlePatternType];

export const SrReactionType = {
    SUPPORT_BOUNCE: "SUPPORT_BOUNCE",
    RESISTANCE_REJECTION: "RESISTANCE_REJECTION",
    NONE: "NONE"
} as const;
export type SrReactionType = (typeof SrReactionType)[keyof typeof SrReactionType];

export interface StructuralLevel {
    price: number;
    isResistance: boolean;
    reactionCount: number;
    weightedReactions: number;
    lastReactionAgeBars: number;
    invalidationCount: number;
    isInvalidated: boolean;
    rejectionStrength: number;
    volumeRatioAtLevel: number;
    sourceTimeframe: string;
}

export interface PriceActionSetup {
    confirmedBreakout: BreakoutDirection;
    breakoutRetest: BreakoutDirection;
    structure: MarketStructureState;
    candlePattern: CandlePatternType;
    srReaction: SrReactionType;
    swingHighs: number[];
    swingLows: number[];
    details: string[];
    resistanceLevels: StructuralLevel[];
    supportLevels: StructuralLevel[];
    candlePatternDirection?: CandlestickDirection;
    candlePatternState?: CandlestickPatternState;
    candlePatternScore?: number;
}

function clusterPivotZones(
    points: [number, number][],
    tolerance: number
): Array<[number, number[]]> {
    if (points.length === 0) return [];
    const sorted = [...points].sort((a, b) => a[1] - b[1]);
    const clusters: Array<Array<[number, number]>> = [];
    for (const pt of sorted) {
        const last = clusters[clusters.length - 1];
        if (last) {
            const avg = last.reduce((s, p) => s + p[1], 0) / last.length;
            if (Math.abs(pt[1] - avg) <= tolerance) {
                last.push(pt);
                continue;
            }
        }
        clusters.push([pt]);
    }
    return clusters.map((cluster) => {
        const avg = cluster.reduce((s, p) => s + p[1], 0) / cluster.length;
        return [avg, cluster.map((p) => p[0])];
    });
}

function evaluateLevelTelemetry(
    levelPrice: number,
    isResistance: boolean,
    seedPivotIndices: number[],
    candles: Candle[],
    volumeSma20: (number | null)[],
    lookbackStart: number,
    evalIndex: number,
    zoneTol: number,
    timeframe: string
): StructuralLevel {
    const reactionIndices: number[] = [];
    let lastTouchIdx = -100;
    for (let i = lookbackStart; i <= evalIndex; i++) {
        if (i - lastTouchIdx < 2) continue;
        const c = candles[i];
        const touched = isResistance
            ? (c.high >= levelPrice - zoneTol && c.close <= levelPrice + zoneTol * 0.25)
            : (c.low <= levelPrice + zoneTol && c.close >= levelPrice - zoneTol * 0.25);
        if (touched) {
            reactionIndices.push(i);
            lastTouchIdx = i;
        }
    }
    if (reactionIndices.length === 0 && seedPivotIndices.length > 0) {
        const unique = Array.from(new Set(seedPivotIndices)).sort((a, b) => a - b);
        reactionIndices.push(...unique);
    }

    const lastReactionIdx = reactionIndices.length > 0 ? reactionIndices[reactionIndices.length - 1] : lookbackStart;
    const lastReactionAgeBars = Math.max(0, evalIndex - lastReactionIdx);

    let invalidationCount = 0;
    for (let k = lastReactionIdx + 1; k <= evalIndex; k++) {
        const c = candles[k];
        const brokeThrough = isResistance
            ? c.close > levelPrice + zoneTol * 0.60
            : c.close < levelPrice - zoneTol * 0.60;
        if (brokeThrough) invalidationCount++;
    }
    const isInvalidated = invalidationCount >= 2 && lastReactionAgeBars > 18;

    let weightedSum = 0.0;
    let weightedRejSum = 0.0;
    let weightedVolSum = 0.0;

    for (const idx of reactionIndices) {
        const c = candles[idx];
        const age = Math.max(0, evalIndex - idx);
        const w = Math.exp(-age / 45.0);
        const range = Math.max(1e-9, c.high - c.low);
        const wickRatio = isResistance
            ? Math.max(0, Math.min(1, (c.high - Math.max(c.open, c.close)) / range))
            : Math.max(0, Math.min(1, (Math.min(c.open, c.close) - c.low) / range));
        const volSma = volumeSma20[idx] ?? c.volume;
        const relVol = volSma > 0 ? Math.max(0.1, Math.min(5.0, c.volume / volSma)) : 1.0;

        weightedSum += w;
        weightedRejSum += w * wickRatio;
        weightedVolSum += w * relVol;
    }

    const safeWeight = Math.max(1e-9, weightedSum);
    return {
        price: levelPrice,
        isResistance,
        reactionCount: reactionIndices.length,
        weightedReactions: weightedSum,
        lastReactionAgeBars,
        invalidationCount,
        isInvalidated,
        rejectionStrength: Math.max(0, Math.min(1, weightedRejSum / safeWeight)),
        volumeRatioAtLevel: Math.max(0, weightedVolSum / safeWeight),
        sourceTimeframe: timeframe
    };
}

function detectPaCandlePattern(curr: Candle, prev: Candle, atr: number): CandlePatternType {
    const range = Math.max(1e-9, curr.high - curr.low);
    const body = Math.abs(curr.close - curr.open);
    const upperWick = curr.high - Math.max(curr.open, curr.close);
    const lowerWick = Math.min(curr.open, curr.close) - curr.low;
    const prevBody = Math.abs(prev.close - prev.open);
    const currBull = curr.close > curr.open;
    const currBear = curr.close < curr.open;
    const prevBull = prev.close > prev.open;
    const prevBear = prev.close < prev.open;

    const bullishEngulfing = currBull && prevBear &&
        curr.open <= prev.close * 1.001 &&
        curr.close >= prev.open &&
        body > prevBody * 1.05 &&
        body >= atr * 0.35;
    if (bullishEngulfing) return CandlePatternType.BULLISH_ENGULFING;

    const bearishEngulfing = currBear && prevBull &&
        curr.open >= prev.close * 0.999 &&
        curr.close <= prev.open &&
        body > prevBody * 1.05 &&
        body >= atr * 0.35;
    if (bearishEngulfing) return CandlePatternType.BEARISH_ENGULFING;

    const bullishPin = lowerWick >= Math.max(body * 2.0, atr * 0.45) &&
        upperWick <= range * 0.25 &&
        (curr.close - curr.low) / range >= 0.60;
    if (bullishPin) return CandlePatternType.BULLISH_PIN_BAR;

    const bearishPin = upperWick >= Math.max(body * 2.0, atr * 0.45) &&
        lowerWick <= range * 0.25 &&
        (curr.high - curr.close) / range >= 0.60;
    if (bearishPin) return CandlePatternType.BEARISH_PIN_BAR;

    if (currBull && body / range >= 0.72 && body >= atr * 0.85) {
        return CandlePatternType.STRONG_BULL_MARUBOZU;
    }
    if (currBear && body / range >= 0.72 && body >= atr * 0.85) {
        return CandlePatternType.STRONG_BEAR_MARUBOZU;
    }
    return CandlePatternType.NONE;
}

export function analyzePriceAction(
    candles: Candle[],
    atrSeries: (number | null)[],
    volumeSma20: (number | null)[],
    evalIndex = candles.length - 1,
    leftBars = 3,
    rightBars = 2,
    timeframe = "15m",
    precomputedStructure?: CausalStructureResult
): PriceActionSetup {
    if (candles.length === 0 || evalIndex < 15 || evalIndex > candles.length - 1) {
        return {
            confirmedBreakout: BreakoutDirection.NONE,
            breakoutRetest: BreakoutDirection.NONE,
            structure: MarketStructureState.RANGING,
            candlePattern: CandlePatternType.NONE,
            srReaction: SrReactionType.NONE,
            swingHighs: [],
            swingLows: [],
            details: ["Insufficient closed history for price action structure"],
            resistanceLevels: [],
            supportLevels: [],
            candlePatternDirection: CandlestickDirection.NEUTRAL,
            candlePatternState: CandlestickPatternState.INVALIDATED_PATTERN,
            candlePatternScore: 0
        };
    }

    const current = candles[evalIndex];
    const prev = candles[evalIndex - 1];
    const atr = Math.max(atrSeries[evalIndex] ?? current.close * 0.01, current.close * 0.001);
    const volSma = volumeSma20[evalIndex] ?? current.volume;
    const volRatio = volSma > 0 ? current.volume / volSma : 1.0;

    const lookbackStart = Math.max(leftBars, evalIndex - 120);
    const msResult = precomputedStructure ?? analyzeMarketStructure(candles, atr, evalIndex, leftBars, rightBars, 120);
    const pivotHighPoints = msResult.pivotHighs;
    const pivotLowPoints = msResult.pivotLows;
    const structure = msResult.analysis.state;

    const tolerance = Math.max(current.close * 0.004, atr * 0.35);
    const clusteredHighZones = clusterPivotZones(pivotHighPoints, tolerance);
    const clusteredLowZones = clusterPivotZones(pivotLowPoints, tolerance);

    const resistances = clusteredHighZones.map((z) => z[0]).filter((p) => p > current.close).sort((a, b) => a - b).slice(0, 3);
    const supports = clusteredLowZones.map((z) => z[0]).filter((p) => p < current.close).sort((a, b) => b - a).slice(0, 3).sort((a, b) => a - b);

    const zoneTol = Math.max(current.close * 0.0035, atr * 0.35);
    const richResistances = clusteredHighZones
        .filter((z) => z[0] > current.close)
        .sort((a, b) => a[0] - b[0])
        .slice(0, 6)
        .map(([lvl, seedIndices]) =>
            evaluateLevelTelemetry(lvl, true, seedIndices, candles, volumeSma20, lookbackStart, evalIndex, zoneTol, timeframe)
        );
    const richSupports = clusteredLowZones
        .filter((z) => z[0] < current.close)
        .sort((a, b) => b[0] - a[0])
        .slice(0, 6)
        .map(([lvl, seedIndices]) =>
            evaluateLevelTelemetry(lvl, false, seedIndices, candles, volumeSma20, lookbackStart, evalIndex, zoneTol, timeframe)
        );

    const details: string[] = [`Structure: ${structure}`];

    const priorResList = pivotHighPoints.filter((p) => p[0] < evalIndex - rightBars).map((p) => p[1]);
    const priorResistance = priorResList.length > 0 ? priorResList[priorResList.length - 1] : null;
    const priorSupList = pivotLowPoints.filter((p) => p[0] < evalIndex - rightBars).map((p) => p[1]);
    const priorSupport = priorSupList.length > 0 ? priorSupList[priorSupList.length - 1] : null;

    let confirmedBreakout: BreakoutDirection = BreakoutDirection.NONE;
    const bodyRatio = current.high > current.low ? Math.abs(current.close - current.open) / (current.high - current.low) : 0;
    const currStrictBull = current.close > current.open;
    const currStrictBear = current.close < current.open;

    if (
        priorResistance !== null &&
        prev.close <= priorResistance + atr * 0.05 &&
        current.close > priorResistance + atr * 0.12 &&
        currStrictBull &&
        bodyRatio >= 0.45 &&
        volRatio >= 1.1
    ) {
        confirmedBreakout = BreakoutDirection.BULLISH;
        details.push("Confirmed bullish breakout close above prior swing high");
    } else if (
        priorSupport !== null &&
        prev.close >= priorSupport - atr * 0.05 &&
        current.close < priorSupport - atr * 0.12 &&
        currStrictBear &&
        bodyRatio >= 0.45 &&
        volRatio >= 1.1
    ) {
        confirmedBreakout = BreakoutDirection.BEARISH;
        details.push("Confirmed bearish breakdown close below prior swing low");
    }

    let breakoutRetest: BreakoutDirection = BreakoutDirection.NONE;
    if (confirmedBreakout === BreakoutDirection.NONE && evalIndex >= 10) {
        const retestLookback = Math.max(1, evalIndex - 8);
        const olderResList = pivotHighPoints.filter((p) => p[0] < retestLookback).map((p) => p[1]);
        const olderRes = olderResList.length > 0 ? olderResList[olderResList.length - 1] : null;
        if (olderRes !== null) {
            let brokeEarlier = false;
            for (let idx = retestLookback; idx < evalIndex - 1; idx++) {
                if (candles[idx - 1].close <= olderRes && candles[idx].close > olderRes + atr * 0.1) {
                    brokeEarlier = true;
                    break;
                }
            }
            const touchedFlipSupport = current.low <= olderRes + atr * 0.45 && current.low >= olderRes - atr * 0.35;
            if (brokeEarlier && touchedFlipSupport && current.close > olderRes && currStrictBull) {
                breakoutRetest = BreakoutDirection.BULLISH;
                details.push("Bullish breakout-retest hold above flipped resistance");
            }
        }

        if (breakoutRetest === BreakoutDirection.NONE) {
            const olderSupList = pivotLowPoints.filter((p) => p[0] < retestLookback).map((p) => p[1]);
            const olderSup = olderSupList.length > 0 ? olderSupList[olderSupList.length - 1] : null;
            if (olderSup !== null) {
                let brokeEarlier = false;
                for (let idx = retestLookback; idx < evalIndex - 1; idx++) {
                    if (candles[idx - 1].close >= olderSup && candles[idx].close < olderSup - atr * 0.1) {
                        brokeEarlier = true;
                        break;
                    }
                }
                const touchedFlipRes = current.high >= olderSup - atr * 0.45 && current.high <= olderSup + atr * 0.35;
                if (brokeEarlier && touchedFlipRes && current.close < olderSup && currStrictBear) {
                    breakoutRetest = BreakoutDirection.BEARISH;
                    details.push("Bearish breakdown-retest rejection below flipped support");
                }
            }
        }
    }

    let srReaction: SrReactionType = SrReactionType.NONE;
    const nearestSup = supports.length > 0 ? supports[supports.length - 1] : null;
    const nearestRes = resistances.length > 0 ? resistances[0] : null;
    if (nearestSup !== null && current.low <= nearestSup + atr * 0.45 && current.close > nearestSup && currStrictBull) {
        srReaction = SrReactionType.SUPPORT_BOUNCE;
        details.push("Bullish bounce reaction off causal support zone");
    } else if (nearestRes !== null && current.high >= nearestRes - atr * 0.45 && current.close < nearestRes && currStrictBear) {
        srReaction = SrReactionType.RESISTANCE_REJECTION;
        details.push("Bearish rejection off causal resistance zone");
    }

    const detectedCandles = detectCandlestickPatterns(candles, atr, volumeSma20, evalIndex);
    const primaryCandle =
        detectedCandles.find(
            (p) => p.direction !== CandlestickDirection.NEUTRAL && p.patternState === CandlestickPatternState.CONFIRMED_PATTERN
        ) ??
        detectedCandles[0] ??
        null;

    function toCandlePatternType(kind: CandlestickPatternKind | undefined): CandlePatternType {
        switch (kind) {
            case CandlestickPatternKind.BULLISH_ENGULFING:
                return CandlePatternType.BULLISH_ENGULFING;
            case CandlestickPatternKind.BEARISH_ENGULFING:
                return CandlePatternType.BEARISH_ENGULFING;
            case CandlestickPatternKind.BULLISH_PIN_BAR:
            case CandlestickPatternKind.HAMMER:
            case CandlestickPatternKind.DRAGONFLY_DOJI:
            case CandlestickPatternKind.MORNING_STAR:
            case CandlestickPatternKind.PIERCING_PATTERN:
            case CandlestickPatternKind.TWEEZER_BOTTOM:
                return CandlePatternType.BULLISH_PIN_BAR;
            case CandlestickPatternKind.BEARISH_PIN_BAR:
            case CandlestickPatternKind.SHOOTING_STAR:
            case CandlestickPatternKind.GRAVESTONE_DOJI:
            case CandlestickPatternKind.EVENING_STAR:
            case CandlestickPatternKind.DARK_CLOUD_COVER:
            case CandlestickPatternKind.TWEEZER_TOP:
                return CandlePatternType.BEARISH_PIN_BAR;
            case CandlestickPatternKind.BULLISH_MARUBOZU:
            case CandlestickPatternKind.THREE_WHITE_SOLDIERS:
                return CandlePatternType.STRONG_BULL_MARUBOZU;
            case CandlestickPatternKind.BEARISH_MARUBOZU:
            case CandlestickPatternKind.THREE_BLACK_CROWS:
                return CandlePatternType.STRONG_BEAR_MARUBOZU;
            default:
                return detectPaCandlePattern(current, prev, atr);
        }
    }

    const candlePattern = primaryCandle ? toCandlePatternType(primaryCandle.kind) : detectPaCandlePattern(current, prev, atr);
    const candlePatternDirection: CandlestickDirection = primaryCandle
        ? primaryCandle.direction
        : candlePattern === CandlePatternType.BULLISH_ENGULFING ||
          candlePattern === CandlePatternType.BULLISH_PIN_BAR ||
          candlePattern === CandlePatternType.STRONG_BULL_MARUBOZU
        ? CandlestickDirection.BULLISH
        : candlePattern === CandlePatternType.BEARISH_ENGULFING ||
          candlePattern === CandlePatternType.BEARISH_PIN_BAR ||
          candlePattern === CandlePatternType.STRONG_BEAR_MARUBOZU
        ? CandlestickDirection.BEARISH
        : CandlestickDirection.NEUTRAL;
    const candlePatternState: CandlestickPatternState = primaryCandle
        ? primaryCandle.patternState
        : candlePattern !== CandlePatternType.NONE
        ? CandlestickPatternState.CONFIRMED_PATTERN
        : CandlestickPatternState.INVALIDATED_PATTERN;
    const candlePatternScore = primaryCandle ? primaryCandle.qualityScore : candlePattern !== CandlePatternType.NONE ? 70 : 0;

    if (candlePattern !== CandlePatternType.NONE) {
        details.push(`Candle Pattern: ${candlePattern} (${candlePatternDirection}, ${candlePatternState})`);
    }

    return {
        confirmedBreakout,
        breakoutRetest,
        structure,
        candlePattern,
        srReaction,
        swingHighs: resistances,
        swingLows: supports,
        details,
        resistanceLevels: richResistances,
        supportLevels: richSupports,
        candlePatternDirection,
        candlePatternState,
        candlePatternScore
    };
}
