import type { Candle } from "./indicators.ts";
import {
    MarketStructureState,
    type CausalStructureResult,
    type StructureBreakEvent
} from "./structure.ts";

export type TrendBiasLevel = "STRONG_BULLISH" | "BULLISH" | "NEUTRAL" | "BEARISH" | "STRONG_BEARISH";

export interface TrendlineBreak {
    timeframe: string;
    direction: "DESCENDING_RESISTANCE" | "ASCENDING_SUPPORT";
    brokenAbove: boolean;
    trendlinePriceAtBreak: number;
    breakClosePrice: number;
    barAge: number;
    description: string;
}

export interface TimeframeStructureDetail {
    timeframe: string;
    trendBias: TrendBiasLevel;
    structureState: MarketStructureState;
    structuralStrengthScore: number;
    lastSwingHigh: number | null;
    lastSwingLow: number | null;
    bullishInvalidationLevel: number | null;
    bearishInvalidationLevel: number | null;
    lastStructureEvent: StructureBreakEvent | null;
    trendlineBreak: TrendlineBreak | null;
}

export interface TimeframeConflict {
    higherTimeframe: string;
    lowerTimeframe: string;
    higherBias: TrendBiasLevel;
    lowerBias: TrendBiasLevel;
    severity: "MAJOR" | "MODERATE" | "TIMING";
    description: string;
}

export interface MultiTimeframeStructureReport {
    timeframeDetails: TimeframeStructureDetail[];
    overallStructuralBias: TrendBiasLevel;
    alignmentScore: number;
    conflicts: TimeframeConflict[];
    hasMajorConflict: boolean;
    hasModerateConflict: boolean;
    trendlineBreaks: TrendlineBreak[];
    summary: string;
    alignedCount?: number;
    neutralCount?: number;
    opposingCount?: number;
    missingCount?: number;
}

function isBullish(b: TrendBiasLevel): boolean {
    return b === "BULLISH" || b === "STRONG_BULLISH";
}

function isBearish(b: TrendBiasLevel): boolean {
    return b === "BEARISH" || b === "STRONG_BEARISH";
}

function biasScore(b: TrendBiasLevel): number {
    if (b === "STRONG_BULLISH") return 2;
    if (b === "BULLISH") return 1;
    if (b === "BEARISH") return -1;
    if (b === "STRONG_BEARISH") return -2;
    return 0;
}

export function detectCausalTrendlineBreak(
    timeframe: string,
    candles: Candle[],
    pivotHighs: [number, number][],
    pivotLows: [number, number][],
    atr: number,
    rightBars = 2,
    evalIndex = candles.length - 1
): TrendlineBreak | null {
    if (candles.length === 0 || evalIndex < 20 || evalIndex > candles.length - 1) return null;
    const safeAtr = Math.max(atr, candles[evalIndex].close * 0.001);
    const confirmedHighs = pivotHighs.filter((p) => p[0] + rightBars <= evalIndex);
    const confirmedLows = pivotLows.filter((p) => p[0] + rightBars <= evalIndex);

    if (confirmedHighs.length >= 2) {
        const h1 = confirmedHighs[confirmedHighs.length - 2];
        const h2 = confirmedHighs[confirmedHighs.length - 1];
        const dx = h2[0] - h1[0];
        if (dx >= 4 && h2[1] < h1[1] - safeAtr * 0.15) {
            const slope = (h2[1] - h1[1]) / dx;
            const startScan = Math.max(h2[0] + rightBars, evalIndex - 4);
            for (let bar = evalIndex; bar >= startScan; bar--) {
                const lineAtBar = h2[1] + slope * (bar - h2[0]);
                const linePrev = h2[1] + slope * ((bar - 1) - h2[0]);
                if (
                    lineAtBar > 0 &&
                    candles[bar - 1].close <= linePrev + safeAtr * 0.05 &&
                    candles[bar].close > lineAtBar + safeAtr * 0.10
                ) {
                    const age = evalIndex - bar;
                    return {
                        timeframe,
                        direction: "DESCENDING_RESISTANCE",
                        brokenAbove: true,
                        trendlinePriceAtBreak: lineAtBar,
                        breakClosePrice: candles[bar].close,
                        barAge: age,
                        description: `${timeframe} descending resistance broken upward (${age}b ago)`
                    };
                }
            }
        }
    }

    if (confirmedLows.length >= 2) {
        const l1 = confirmedLows[confirmedLows.length - 2];
        const l2 = confirmedLows[confirmedLows.length - 1];
        const dx = l2[0] - l1[0];
        if (dx >= 4 && l2[1] > l1[1] + safeAtr * 0.15) {
            const slope = (l2[1] - l1[1]) / dx;
            const startScan = Math.max(l2[0] + rightBars, evalIndex - 4);
            for (let bar = evalIndex; bar >= startScan; bar--) {
                const lineAtBar = l2[1] + slope * (bar - l2[0]);
                const linePrev = l2[1] + slope * ((bar - 1) - l2[0]);
                if (
                    lineAtBar > 0 &&
                    candles[bar - 1].close >= linePrev - safeAtr * 0.05 &&
                    candles[bar].close < lineAtBar - safeAtr * 0.10
                ) {
                    const age = evalIndex - bar;
                    return {
                        timeframe,
                        direction: "ASCENDING_SUPPORT",
                        brokenAbove: false,
                        trendlinePriceAtBreak: lineAtBar,
                        breakClosePrice: candles[bar].close,
                        barAge: age,
                        description: `${timeframe} ascending support broken downward (${age}b ago)`
                    };
                }
            }
        }
    }

    return null;
}

function detectPairConflict(
    higher: TimeframeStructureDetail,
    lower: TimeframeStructureDetail,
    severity: "MAJOR" | "MODERATE" | "TIMING"
): TimeframeConflict | null {
    const hBull = isBullish(higher.trendBias) || higher.structureState === MarketStructureState.UPTREND_HH_HL;
    const hBear = isBearish(higher.trendBias) || higher.structureState === MarketStructureState.DOWNTREND_LH_LL;
    const lBull = isBullish(lower.trendBias) || lower.structureState === MarketStructureState.UPTREND_HH_HL;
    const lBear = isBearish(lower.trendBias) || lower.structureState === MarketStructureState.DOWNTREND_LH_LL;

    const strictlyOpposing =
        (isBullish(higher.trendBias) && isBearish(lower.trendBias)) ||
        (isBearish(higher.trendBias) && isBullish(lower.trendBias)) ||
        (hBull && !hBear && lower.structureState === MarketStructureState.DOWNTREND_LH_LL && !lBull) ||
        (hBear && !hBull && lower.structureState === MarketStructureState.UPTREND_HH_HL && !lBear);

    if (!strictlyOpposing) return null;
    return {
        higherTimeframe: higher.timeframe,
        lowerTimeframe: lower.timeframe,
        higherBias: higher.trendBias,
        lowerBias: lower.trendBias,
        severity,
        description: `${higher.timeframe} (${higher.trendBias} / ${higher.structureState}) opposes ${lower.timeframe} (${lower.trendBias} / ${lower.structureState})`
    };
}

export function analyzeMultiTimeframeStructure(params: {
    majorTimeframe: string;
    intermediateTimeframe: string;
    setupTimeframe: string;
    orderedTimeframes: string[];
    candlesByTimeframe: Record<string, Candle[]>;
    statusesByTimeframe: Record<string, { trendBias: TrendBiasLevel; marketStructure: MarketStructureState; atr14: number; adx14: number }>;
    structureByTimeframe: Record<string, CausalStructureResult>;
}): MultiTimeframeStructureReport {
    const {
        majorTimeframe,
        intermediateTimeframe,
        setupTimeframe,
        orderedTimeframes,
        candlesByTimeframe,
        statusesByTimeframe,
        structureByTimeframe
    } = params;

    const details: TimeframeStructureDetail[] = [];
    const trendlineBreaks: TrendlineBreak[] = [];

    for (const tf of orderedTimeframes) {
        const status = statusesByTimeframe[tf];
        const structRes = structureByTimeframe[tf];
        if (!status || !structRes) continue;

        const closedCandles = candlesByTimeframe[tf] ?? [];
        const tlBreak = closedCandles.length >= 25
            ? detectCausalTrendlineBreak(
                tf,
                closedCandles,
                structRes.pivotHighs,
                structRes.pivotLows,
                status.atr14
            )
            : null;
        if (tlBreak) trendlineBreaks.push(tlBreak);

        let strength = 40;
        if (status.marketStructure === MarketStructureState.UPTREND_HH_HL || status.marketStructure === MarketStructureState.DOWNTREND_LH_LL) {
            strength += 25;
        } else if (status.marketStructure === MarketStructureState.TRANSITION) {
            strength += 10;
        }
        if (status.trendBias === "STRONG_BULLISH" || status.trendBias === "STRONG_BEARISH") strength += 20;
        else if (status.trendBias !== "NEUTRAL") strength += 12;
        if (structRes.analysis.lastEvent && structRes.analysis.lastEvent.ageBars <= 6) strength += 10;
        if (status.adx14 >= 22.0) strength += 5;

        details.push({
            timeframe: tf,
            trendBias: status.trendBias,
            structureState: status.marketStructure,
            structuralStrengthScore: Math.max(0, Math.min(100, strength)),
            lastSwingHigh: structRes.analysis.lastSwingHigh,
            lastSwingLow: structRes.analysis.lastSwingLow,
            bullishInvalidationLevel: structRes.analysis.externalSwingLow ?? structRes.analysis.lastSwingLow,
            bearishInvalidationLevel: structRes.analysis.externalSwingHigh ?? structRes.analysis.lastSwingHigh,
            lastStructureEvent: structRes.analysis.lastEvent,
            trendlineBreak: tlBreak
        });
    }

    const majorDetail = details.find((d) => d.timeframe === majorTimeframe) ?? null;
    const interDetail = details.find((d) => d.timeframe === intermediateTimeframe) ?? null;
    const setupDetail = details.find((d) => d.timeframe === setupTimeframe) ?? null;

    const conflicts: TimeframeConflict[] = [];
    if (majorDetail && setupDetail) {
        const c = detectPairConflict(majorDetail, setupDetail, "MAJOR");
        if (c) conflicts.push(c);
    }
    if (majorDetail && interDetail && interDetail.timeframe !== majorDetail.timeframe) {
        const c = detectPairConflict(majorDetail, interDetail, "MAJOR");
        if (c) conflicts.push(c);
    }
    if (interDetail && setupDetail && interDetail.timeframe !== setupDetail.timeframe) {
        const c = detectPairConflict(interDetail, setupDetail, "MODERATE");
        if (c) conflicts.push(c);
    }

    const biasWeighted =
        (majorDetail ? biasScore(majorDetail.trendBias) * 3 : 0) +
        (interDetail ? biasScore(interDetail.trendBias) * 2 : 0) +
        (setupDetail ? biasScore(setupDetail.trendBias) : 0);

    const overallStructuralBias: TrendBiasLevel =
        biasWeighted >= 6 ? "STRONG_BULLISH"
        : biasWeighted >= 2 ? "BULLISH"
        : biasWeighted <= -6 ? "STRONG_BEARISH"
        : biasWeighted <= -2 ? "BEARISH"
        : "NEUTRAL";

    let alignmentScore = 35;
    let alignedCount = 0;
    let opposingCount = 0;
    const neutralCount = details.filter((d) => d.trendBias === "NEUTRAL").length;
    const missingCount = orderedTimeframes.filter((tf) => !statusesByTimeframe[tf] || !structureByTimeframe[tf]).length;

    if (details.length > 0 && overallStructuralBias !== "NEUTRAL") {
        const targetBull = isBullish(overallStructuralBias);
        alignedCount = details.filter((d) => (targetBull && isBullish(d.trendBias)) || (!targetBull && isBearish(d.trendBias))).length;
        opposingCount = details.filter((d) => (targetBull && isBearish(d.trendBias)) || (!targetBull && isBullish(d.trendBias))).length;
        const base = Math.floor((alignedCount / details.length) * 100);
        const penalty = conflicts.reduce((s, c) => s + (c.severity === "MAJOR" ? 22 : 10), 0);
        alignmentScore = Math.max(0, Math.min(100, base - penalty));
    }

    const hasMajorConflict = conflicts.some((c) => c.severity === "MAJOR");
    const hasModerateConflict = conflicts.some((c) => c.severity === "MODERATE");

    let summary = `${overallStructuralBias} bias (${alignmentScore}% MTF align • ${alignedCount}A/${neutralCount}N/${opposingCount}O/${missingCount}M)`;
    if (conflicts.length > 0) summary += ` • ${conflicts.length} conflict(s)`;
    else summary += " • No HTF conflicts";
    if (trendlineBreaks.length > 0) summary += ` • ${trendlineBreaks[0].description}`;

    return {
        timeframeDetails: details,
        overallStructuralBias,
        alignmentScore,
        conflicts,
        hasMajorConflict,
        hasModerateConflict,
        trendlineBreaks,
        summary,
        alignedCount,
        neutralCount,
        opposingCount,
        missingCount
    };
}
