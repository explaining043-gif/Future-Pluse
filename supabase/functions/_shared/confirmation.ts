import {
    MarketStructureState,
    StructureBreakType,
    StructureConfirmationState,
    type MarketStructureAnalysis
} from "./structure.ts";
import { AdaptiveStrategyType } from "./adaptiveModels.ts";
import type { LiquidityAnalysis } from "./zones.ts";
import {
    ConfirmationStatus,
    ModuleDataQuality,
    ModuleDirection,
    type OrderFlowAnalysis
} from "./orderFlow.ts";
import type { VwapAnalysis } from "./vwap.ts";
import { PriceOiRegime, type OpenInterestAnalysis } from "./openInterest.ts";

export interface ConfirmationWeights {
    marketStructureWeight: number;
    liquidityWeight: number;
    orderFlowWeight: number;
    vwapWeight: number;
    openInterestWeight: number;
    technicalMomentumWeight: number;
    mtfAlignmentWeight: number;
}

export const DEFAULT_CONFIRMATION_WEIGHTS: ConfirmationWeights = {
    marketStructureWeight: 0.20,
    liquidityWeight: 0.16,
    orderFlowWeight: 0.14,
    vwapWeight: 0.16,
    openInterestWeight: 0.12,
    technicalMomentumWeight: 0.14,
    mtfAlignmentWeight: 0.08
};

import { MarketRegime8 } from "./regime.ts";

export interface ModuleConfirmation {
    moduleId: string;
    moduleName: string;
    direction: ModuleDirection;
    technicalScore: number;
    weight: number;
    confirmationStatus: ConfirmationStatus;
    dataQuality: ModuleDataQuality;
    explanation: string;
    freshnessAgeMillis?: number;
    staleReason?: string | null;
}

export interface ConfirmationResult {
    modules: ModuleConfirmation[];
    weightedDirectionalScore: number;
    weightedAlignedScore: number;
    signalQualityFilterPassed: boolean;
    conflictReasons: string[];
    explanation: {
        headline: string;
        tradeVerdictReason: string;
        marketStructureSummary: string;
        liquiditySummary: string;
        orderFlowSummary: string;
        vwapSummary: string;
        openInterestSummary: string;
        confirmationSummary: string;
        conflictWarnings: string[];
    };
    confirmedOrSupportiveCount: number;
    neutralCount: number;
    opposingCount: number;
    unavailableCount: number;
    staleCount: number;
    activeModuleCount: number;
    minimumThreshold: number;
    thresholdPassed: boolean;
    freshnessSummary: string;
}

export function minimumWeightedThreshold(
    strategyType: AdaptiveStrategyType | null = null,
    regime: MarketRegime8 | null = null
): number {
    switch (strategyType) {
        case AdaptiveStrategyType.BULLISH_TREND_FOLLOWING:
        case AdaptiveStrategyType.BEARISH_TREND_FOLLOWING:
            if (regime === MarketRegime8.STRONG_BULLISH_TREND || regime === MarketRegime8.STRONG_BEARISH_TREND) return 48;
            if (regime === MarketRegime8.HIGH_VOLATILITY) return 44;
            return 42;
        case AdaptiveStrategyType.BULLISH_REVERSAL:
        case AdaptiveStrategyType.BEARISH_REVERSAL:
            return 36;
        case AdaptiveStrategyType.RANGE_MARKET:
            return 35;
        case AdaptiveStrategyType.VOLATILITY_COMPRESSION_BREAKOUT:
            return 38;
        case AdaptiveStrategyType.HIGH_VOLATILITY:
            return 42;
        default:
            return 42;
    }
}

export interface MtfTrendInput {
    trendBias: "BULLISH" | "BEARISH" | "NEUTRAL" | "STRONG_BULLISH" | "STRONG_BEARISH";
    rsi14: number;
    macdHist: number;
}

function isBreakBullish(t: StructureBreakType | undefined): boolean {
    return t === StructureBreakType.BOS_BULLISH || t === StructureBreakType.CHOCH_BULLISH;
}

function isBreakBearish(t: StructureBreakType | undefined): boolean {
    return t === StructureBreakType.BOS_BEARISH || t === StructureBreakType.CHOCH_BEARISH;
}

function isTrendBullish(t: MtfTrendInput["trendBias"]): boolean {
    return t === "BULLISH" || t === "STRONG_BULLISH";
}

function isTrendBearish(t: MtfTrendInput["trendBias"]): boolean {
    return t === "BEARISH" || t === "STRONG_BEARISH";
}

function clamp(v: number, lo: number, hi: number): number {
    return Math.max(lo, Math.min(hi, v));
}

function buildMarketStructureModule(
    want: ModuleDirection,
    ms: MarketStructureAnalysis,
    weight: number,
    strategyType: AdaptiveStrategyType | null = null
): ModuleConfirmation {
    const extBull = ms.externalState === MarketStructureState.UPTREND_HH_HL;
    const extBear = ms.externalState === MarketStructureState.DOWNTREND_LH_LL;
    const intBull = ms.internalState === MarketStructureState.UPTREND_HH_HL;
    const intBear = ms.internalState === MarketStructureState.DOWNTREND_LH_LL;
    const recentEventBull = ms.lastEvent !== null && ms.lastEvent.ageBars <= 8 && isBreakBullish(ms.lastEvent.type);
    const recentEventBear = ms.lastEvent !== null && ms.lastEvent.ageBars <= 8 && isBreakBearish(ms.lastEvent.type);
    const isReversalStrategy = strategyType === AdaptiveStrategyType.BULLISH_REVERSAL ||
        strategyType === AdaptiveStrategyType.BEARISH_REVERSAL ||
        strategyType === AdaptiveStrategyType.RANGE_MARKET;
    const wantAlignedShift = (want === ModuleDirection.BULLISH && (intBull || recentEventBull)) ||
        (want === ModuleDirection.BEARISH && (intBear || recentEventBear));

    let dir: ModuleDirection;
    let rawScore: number;
    if (ms.structureConfirmation === StructureConfirmationState.MIXED) {
        if (isReversalStrategy && wantAlignedShift) {
            dir = want;
            rawScore = want === ModuleDirection.BULLISH ? 62 : -62;
        } else {
            dir = ModuleDirection.NEUTRAL;
            rawScore = 0;
        }
    } else if (ms.structureConfirmation === StructureConfirmationState.BULLISH_CONFIRMED) {
        dir = ModuleDirection.BULLISH;
        rawScore = recentEventBull ? 90 : 72;
    } else if (ms.structureConfirmation === StructureConfirmationState.BEARISH_CONFIRMED) {
        dir = ModuleDirection.BEARISH;
        rawScore = recentEventBear ? -90 : -72;
    } else if (extBull || intBull || recentEventBull) {
        dir = ModuleDirection.BULLISH;
        rawScore = 45;
    } else if (extBear || intBear || recentEventBear) {
        dir = ModuleDirection.BEARISH;
        rawScore = -45;
    } else {
        dir = ModuleDirection.NEUTRAL;
        rawScore = 0;
    }

    let status: ConfirmationStatus;
    if (ms.structureConfirmation === StructureConfirmationState.MIXED && isReversalStrategy && wantAlignedShift) {
        status = ConfirmationStatus.SUPPORTIVE;
    } else if (ms.structureConfirmation === StructureConfirmationState.MIXED) {
        status = ConfirmationStatus.CONFLICTING;
    } else if (dir === want && Math.abs(rawScore) >= 75) {
        status = ConfirmationStatus.CONFIRMED;
    } else if (dir === want) {
        status = ConfirmationStatus.SUPPORTIVE;
    } else if (dir === ModuleDirection.NEUTRAL) {
        status = ConfirmationStatus.NEUTRAL;
    } else if (isReversalStrategy && wantAlignedShift) {
        status = ConfirmationStatus.SUPPORTIVE;
    } else if ((want === ModuleDirection.BULLISH && extBear) || (want === ModuleDirection.BEARISH && extBull)) {
        status = ConfirmationStatus.REJECTED;
    } else {
        status = ConfirmationStatus.CONFLICTING;
    }

    return {
        moduleId: "A",
        moduleName: "Market Structure",
        direction: dir,
        technicalScore: rawScore,
        weight,
        confirmationStatus: status,
        dataQuality: ModuleDataQuality.VALID,
        explanation: ms.details.slice(0, 2).join(" • ")
    };
}

function buildLiquidityModule(
    want: ModuleDirection,
    liq: LiquidityAnalysis,
    ms: MarketStructureAnalysis,
    weight: number
): ModuleConfirmation {
    const sweep = liq.latestSweep;
    const hasRecentFollowThrough = ms.lastEvent !== null && ms.lastEvent.ageBars <= 5 && (
        (want === ModuleDirection.BULLISH && isBreakBullish(ms.lastEvent.type)) ||
        (want === ModuleDirection.BEARISH && isBreakBearish(ms.lastEvent.type))
    );

    if (sweep === null) {
        return {
            moduleId: "B",
            moduleName: "Liquidity & Sweeps",
            direction: ModuleDirection.NEUTRAL,
            technicalScore: 0,
            weight,
            confirmationStatus: ConfirmationStatus.NEUTRAL,
            dataQuality: ModuleDataQuality.VALID,
            explanation: liq.summary ?? "No recent liquidity sweeps"
        };
    }

    const sweepDir: ModuleDirection = sweep.isBullishReclaim ? ModuleDirection.BULLISH : ModuleDirection.BEARISH;
    const confirmedWithStructure = sweep.confirmedByClose && (sweep.sweepBarAge <= 2 || hasRecentFollowThrough);
    let rawScore = 0;
    if (sweep.confirmedByClose && confirmedWithStructure) {
        rawScore = sweepDir === ModuleDirection.BULLISH ? 80 : -80;
    }

    let status: ConfirmationStatus;
    if (!sweep.confirmedByClose) {
        status = ConfirmationStatus.NEUTRAL;
    } else if (sweepDir === want && confirmedWithStructure) {
        status = ConfirmationStatus.CONFIRMED;
    } else if (sweepDir !== want && sweep.confirmedByClose && sweep.sweepBarAge <= 2) {
        status = ConfirmationStatus.REJECTED;
    } else if (sweepDir !== want && sweep.confirmedByClose) {
        status = ConfirmationStatus.CONFLICTING;
    } else {
        status = ConfirmationStatus.NEUTRAL;
    }

    return {
        moduleId: "B",
        moduleName: "Liquidity & Sweeps",
        direction: sweep.confirmedByClose ? sweepDir : ModuleDirection.NEUTRAL,
        technicalScore: rawScore,
        weight,
        confirmationStatus: status,
        dataQuality: ModuleDataQuality.VALID,
        explanation: liq.summary ?? `${sweep.poolType} @ ${sweep.levelPrice}`
    };
}

function buildOrderFlowModule(
    want: ModuleDirection,
    of: OrderFlowAnalysis,
    weight: number
): ModuleConfirmation {
    if (of.dataQuality === ModuleDataQuality.UNAVAILABLE || of.dataQuality === ModuleDataQuality.STALE) {
        return {
            moduleId: "C",
            moduleName: "Order Flow",
            direction: ModuleDirection.NEUTRAL,
            technicalScore: 0,
            weight,
            confirmationStatus: ConfirmationStatus.UNAVAILABLE,
            dataQuality: of.dataQuality,
            explanation: of.explanation
        };
    }

    const tape = of.executedDeltaRatio ?? 0;
    const obi = of.orderBookImbalance ?? 0;
    const mag =
        of.executedDeltaRatio !== null && of.orderBookImbalance !== null
            ? Math.abs(tape) * 0.65 + Math.abs(obi) * 0.35
        : of.executedDeltaRatio !== null
            ? Math.abs(tape)
            : Math.abs(obi) * 0.65;

    const signedScore =
        of.direction === ModuleDirection.BULLISH ? clamp(Math.round(mag * 100), 25, 95)
        : of.direction === ModuleDirection.BEARISH ? -clamp(Math.round(mag * 100), 25, 95)
        : 0;

    const status: ConfirmationStatus =
        of.direction === ModuleDirection.NEUTRAL ? ConfirmationStatus.NEUTRAL
        : of.direction === want && Math.abs(signedScore) >= 55 ? ConfirmationStatus.CONFIRMED
        : of.direction === want ? ConfirmationStatus.SUPPORTIVE
        : Math.abs(signedScore) >= 65 ? ConfirmationStatus.REJECTED
        : ConfirmationStatus.CONFLICTING;

    return {
        moduleId: "C",
        moduleName: "Order Flow",
        direction: of.direction,
        technicalScore: signedScore,
        weight,
        confirmationStatus: status,
        dataQuality: of.dataQuality,
        explanation: of.explanation
    };
}

function buildVwapModule(
    want: ModuleDirection,
    vwap: VwapAnalysis,
    weight: number
): ModuleConfirmation {
    if (!vwap.valid) {
        return {
            moduleId: "D",
            moduleName: "Institutional VWAP",
            direction: ModuleDirection.NEUTRAL,
            technicalScore: 0,
            weight,
            confirmationStatus: ConfirmationStatus.UNAVAILABLE,
            dataQuality: ModuleDataQuality.UNAVAILABLE,
            explanation: vwap.explanation
        };
    }

    const signedScore =
        vwap.direction === "BULLISH" ? (vwap.vwapSlopeUp ? 82 : 55)
        : vwap.direction === "BEARISH" ? (vwap.vwapSlopeDown ? -82 : -55)
        : 0;

    let status: ConfirmationStatus;
    if (
        vwap.direction === want &&
        ((want === ModuleDirection.BULLISH && vwap.vwapSlopeUp) || (want === ModuleDirection.BEARISH && vwap.vwapSlopeDown))
    ) {
        status = ConfirmationStatus.CONFIRMED;
    } else if (vwap.direction === want) {
        status = ConfirmationStatus.SUPPORTIVE;
    } else if (vwap.direction === "NEUTRAL") {
        status = ConfirmationStatus.NEUTRAL;
    } else if (
        (want === ModuleDirection.BULLISH && vwap.vwapSlopeDown && vwap.sigmaDeviation < -0.5) ||
        (want === ModuleDirection.BEARISH && vwap.vwapSlopeUp && vwap.sigmaDeviation > 0.5)
    ) {
        status = ConfirmationStatus.REJECTED;
    } else {
        status = ConfirmationStatus.CONFLICTING;
    }

    return {
        moduleId: "D",
        moduleName: "Institutional VWAP",
        direction: vwap.direction,
        technicalScore: signedScore,
        weight,
        confirmationStatus: status,
        dataQuality: ModuleDataQuality.VALID,
        explanation: vwap.explanation
    };
}

function buildOpenInterestModule(
    want: ModuleDirection,
    oi: OpenInterestAnalysis,
    weight: number
): ModuleConfirmation {
    if (
        oi.dataQuality === ModuleDataQuality.UNAVAILABLE ||
        (oi.regime === PriceOiRegime.UNAVAILABLE && oi.direction === ModuleDirection.NEUTRAL)
    ) {
        return {
            moduleId: "E",
            moduleName: "Open Interest",
            direction: ModuleDirection.NEUTRAL,
            technicalScore: 0,
            weight,
            confirmationStatus: ConfirmationStatus.UNAVAILABLE,
            dataQuality: oi.dataQuality,
            explanation: oi.explanation
        };
    }

    const signedScore =
        oi.direction === ModuleDirection.BULLISH ? (oi.confirmationStatus === ConfirmationStatus.CONFIRMED ? 78 : 50)
        : oi.direction === ModuleDirection.BEARISH ? (oi.confirmationStatus === ConfirmationStatus.CONFIRMED ? -78 : -50)
        : 0;

    const status: ConfirmationStatus =
        oi.direction === ModuleDirection.NEUTRAL ? ConfirmationStatus.NEUTRAL
        : oi.direction === want && oi.confirmationStatus === ConfirmationStatus.CONFIRMED ? ConfirmationStatus.CONFIRMED
        : oi.direction === want ? ConfirmationStatus.SUPPORTIVE
        : Math.abs(signedScore) >= 65 ? ConfirmationStatus.REJECTED
        : ConfirmationStatus.CONFLICTING;

    return {
        moduleId: "E",
        moduleName: "Open Interest",
        direction: oi.direction,
        technicalScore: signedScore,
        weight,
        confirmationStatus: status,
        dataQuality: oi.dataQuality,
        explanation: oi.explanation
    };
}

function buildMomentumModule(
    want: ModuleDirection,
    entry: MtfTrendInput,
    prevMacdHist: number,
    rsiDivergence: number,
    weight: number
): ModuleConfirmation {
    const macdBull = entry.macdHist > 0;
    const macdBear = entry.macdHist < 0;
    const divOpposes =
        (want === ModuleDirection.BULLISH && rsiDivergence < 0) ||
        (want === ModuleDirection.BEARISH && rsiDivergence > 0);

    const dir: ModuleDirection =
        macdBull && entry.rsi14 >= 48.0 ? ModuleDirection.BULLISH
        : macdBear && entry.rsi14 <= 52.0 ? ModuleDirection.BEARISH
        : ModuleDirection.NEUTRAL;

    const rawScore =
        dir === ModuleDirection.BULLISH
            ? (entry.macdHist > prevMacdHist && entry.rsi14 >= 48 && entry.rsi14 <= 68 ? 80 : 55)
        : dir === ModuleDirection.BEARISH
            ? (entry.macdHist < prevMacdHist && entry.rsi14 >= 32 && entry.rsi14 <= 52 ? -80 : -55)
        : 0;

    const status: ConfirmationStatus =
        divOpposes ? ConfirmationStatus.REJECTED
        : dir === want && Math.abs(rawScore) >= 75 ? ConfirmationStatus.CONFIRMED
        : dir === want ? ConfirmationStatus.SUPPORTIVE
        : dir === ModuleDirection.NEUTRAL ? ConfirmationStatus.NEUTRAL
        : ConfirmationStatus.CONFLICTING;

    const histSign = entry.macdHist >= 0 ? "+" : "";
    return {
        moduleId: "F",
        moduleName: "Momentum (RSI/MACD)",
        direction: dir,
        technicalScore: divOpposes ? (want === ModuleDirection.BULLISH ? -70 : 70) : rawScore,
        weight,
        confirmationStatus: status,
        dataQuality: ModuleDataQuality.VALID,
        explanation: `RSI ${entry.rsi14.toFixed(1)} • MACD Hist ${histSign}${entry.macdHist.toFixed(4)}${divOpposes ? " • Opposing Swing RSI Divergence" : ""}`
    };
}

function buildMtfModule(
    want: ModuleDirection,
    hasMtfConsensus: boolean,
    mtfStatuses: Record<string, MtfTrendInput>,
    weight: number,
    allowContextualCountertrend = false
): ModuleConfirmation {
    const vals = Object.values(mtfStatuses);
    const bullCount = vals.filter((s) => isTrendBullish(s.trendBias)).length;
    const bearCount = vals.filter((s) => isTrendBearish(s.trendBias)).length;
    const total = Math.max(1, vals.length);

    const dir: ModuleDirection =
        bullCount > bearCount ? ModuleDirection.BULLISH
        : bearCount > bullCount ? ModuleDirection.BEARISH
        : ModuleDirection.NEUTRAL;

    const rawScore =
        dir === ModuleDirection.BULLISH ? Math.round((bullCount / total) * 100)
        : dir === ModuleDirection.BEARISH ? -Math.round((bearCount / total) * 100)
        : 0;

    const status: ConfirmationStatus =
        hasMtfConsensus && dir === want ? ConfirmationStatus.CONFIRMED
        : dir === want ? ConfirmationStatus.SUPPORTIVE
        : allowContextualCountertrend ? ConfirmationStatus.NEUTRAL
        : !hasMtfConsensus ? ConfirmationStatus.CONFLICTING
        : ConfirmationStatus.REJECTED;

    return {
        moduleId: "G",
        moduleName: "MTF Alignment",
        direction: dir,
        technicalScore: rawScore,
        weight,
        confirmationStatus: status,
        dataQuality: ModuleDataQuality.VALID,
        explanation: `${bullCount}/${vals.length} Bullish vs ${bearCount}/${vals.length} Bearish across TFs`
    };
}

export function evaluateAdvancedConfirmation(params: {
    candidateIsShort: boolean;
    hasMtfConsensus: boolean;
    entryTimeframe: string;
    structure: MarketStructureAnalysis;
    liquidity: LiquidityAnalysis;
    orderFlow: OrderFlowAnalysis;
    vwap: VwapAnalysis;
    openInterest: OpenInterestAnalysis;
    entryStatus: MtfTrendInput;
    prevMacdHist: number;
    rsiDivergence: number;
    mtfStatuses: Record<string, MtfTrendInput>;
    weights?: ConfirmationWeights;
    strategyType?: AdaptiveStrategyType | null;
    allowContextualCountertrend?: boolean;
    regime?: MarketRegime8 | null;
}): ConfirmationResult {
    const {
        candidateIsShort,
        hasMtfConsensus,
        entryTimeframe,
        structure,
        liquidity,
        orderFlow,
        vwap,
        openInterest,
        entryStatus,
        prevMacdHist,
        rsiDivergence,
        mtfStatuses,
        weights = DEFAULT_CONFIRMATION_WEIGHTS,
        strategyType = null,
        allowContextualCountertrend = false,
        regime = null
    } = params;

    const want = candidateIsShort ? ModuleDirection.BEARISH : ModuleDirection.BULLISH;
    const modA = buildMarketStructureModule(want, structure, weights.marketStructureWeight, strategyType);
    const modB = buildLiquidityModule(want, liquidity, structure, weights.liquidityWeight);
    const modC = buildOrderFlowModule(want, orderFlow, weights.orderFlowWeight);
    const modD = buildVwapModule(want, vwap, weights.vwapWeight);
    const modE = buildOpenInterestModule(want, openInterest, weights.openInterestWeight);
    const modF = buildMomentumModule(want, entryStatus, prevMacdHist, rsiDivergence, weights.technicalMomentumWeight);
    const modG = buildMtfModule(want, hasMtfConsensus, mtfStatuses, weights.mtfAlignmentWeight, allowContextualCountertrend);

    const allModules = [modA, modB, modC, modD, modE, modF, modG];
    const activeModules = allModules.filter(
        (m) => m.dataQuality !== ModuleDataQuality.UNAVAILABLE && m.dataQuality !== ModuleDataQuality.STALE && m.weight > 0
    );
    const activeWeightSum = activeModules.reduce((s, m) => s + m.weight, 0);
    const signedWeighted = activeWeightSum > 0
        ? clamp(Math.round(activeModules.reduce((s, m) => s + m.technicalScore * (m.weight / activeWeightSum), 0)), -100, 100)
        : 0;
    const alignedWeighted = candidateIsShort ? clamp(-signedWeighted, 0, 100) : clamp(signedWeighted, 0, 100);

    const conflicts: string[] = [];
    if (modG.confirmationStatus === ConfirmationStatus.CONFLICTING || modG.confirmationStatus === ConfirmationStatus.REJECTED) {
        conflicts.push(`Multi-Timeframe alignment conflict: ${modG.explanation}`);
    }

    const activeCoreOrInst = [modA, modB, modC, modD, modE, modF].filter(
        (m) => m.dataQuality !== ModuleDataQuality.UNAVAILABLE && m.dataQuality !== ModuleDataQuality.STALE
    );
    const conflictingOrRejected = activeCoreOrInst.filter(
        (m) => m.confirmationStatus === ConfirmationStatus.CONFLICTING || m.confirmationStatus === ConfirmationStatus.REJECTED
    );
    const strongRejection = activeCoreOrInst.filter(
        (m) => m.confirmationStatus === ConfirmationStatus.REJECTED && Math.abs(m.technicalScore) >= 65
    );

    if (strongRejection.length > 0 || conflictingOrRejected.length >= 2) {
        if (structure.structureConfirmation === StructureConfirmationState.MIXED) {
            conflicts.push(
                `Internal vs External Market Structure conflict (${structure.internalState} vs ${structure.externalState})`
            );
        }
        const seen = new Set<string>();
        for (const m of [...strongRejection, ...conflictingOrRejected]) {
            if (!seen.has(m.moduleId)) {
                seen.add(m.moduleId);
                conflicts.push(`${m.moduleName} (${m.confirmationStatus}): ${m.explanation}`);
            }
        }
    }

    const distinctConflicts = Array.from(new Set(conflicts));
    const confirmedOrSupportiveCount = allModules.filter(
        (m) => m.confirmationStatus === ConfirmationStatus.CONFIRMED || m.confirmationStatus === ConfirmationStatus.SUPPORTIVE
    ).length;
    const neutralCount = allModules.filter((m) => m.confirmationStatus === ConfirmationStatus.NEUTRAL).length;
    const opposingCount = allModules.filter(
        (m) => m.confirmationStatus === ConfirmationStatus.CONFLICTING || m.confirmationStatus === ConfirmationStatus.REJECTED
    ).length;
    const staleCount = allModules.filter((m) => m.dataQuality === ModuleDataQuality.STALE).length;
    const unavailableCount = allModules.filter(
        (m) => m.confirmationStatus === ConfirmationStatus.UNAVAILABLE && m.dataQuality !== ModuleDataQuality.STALE
    ).length;
    const staleModules = allModules.filter((m) => m.dataQuality === ModuleDataQuality.STALE).map((m) => m.moduleName);
    const freshnessSummary = staleModules.length === 0
        ? `${activeModules.length}/7 active modules fresh (${unavailableCount} unavailable)`
        : `${activeModules.length}/7 active • Stale: ${staleModules.join(", ")} • Unavailable: ${unavailableCount}`;

    const minThreshold = minimumWeightedThreshold(strategyType, regime);
    const thresholdPassed = activeModules.length >= 2 && alignedWeighted >= minThreshold;
    const filterPassed = distinctConflicts.length === 0 && thresholdPassed;
    const allFilterReasons = !thresholdPassed
        ? Array.from(new Set([
            ...distinctConflicts,
            `Institutional weighted confirmation ${alignedWeighted}/100 below ${strategyType ?? "strategy"} minimum (${minThreshold}/100)`
        ]))
        : distinctConflicts;

    const headline = `${filterPassed ? want : "NO TRADE (Confirm Filter)"} • ${entryTimeframe} • Weighted Confirm ${alignedWeighted}/100 (Min ${minThreshold})`;
    const verdictReason = filterPassed
        ? `${confirmedOrSupportiveCount}/${activeModules.length} active modules align (${want}), ${neutralCount} neutral, ${opposingCount} opposing, ${unavailableCount} unavailable, ${staleCount} stale.`
        : `Confirmation filter blocked: ${allFilterReasons[0]}`;

    return {
        modules: allModules,
        weightedDirectionalScore: signedWeighted,
        weightedAlignedScore: alignedWeighted,
        signalQualityFilterPassed: filterPassed,
        conflictReasons: allFilterReasons,
        explanation: {
            headline,
            tradeVerdictReason: verdictReason,
            marketStructureSummary: `${structure.internalState} (Int) / ${structure.externalState} (Ext) • ${structure.structureConfirmation}`,
            liquiditySummary: liquidity.summary ?? "Liquidity Pools",
            orderFlowSummary: orderFlow.explanation,
            vwapSummary: vwap.explanation,
            openInterestSummary: openInterest.explanation,
            confirmationSummary: activeModules.map((m) => `${m.moduleName}: ${m.confirmationStatus}`).join(" | "),
            conflictWarnings: allFilterReasons
        },
        confirmedOrSupportiveCount,
        neutralCount,
        opposingCount,
        unavailableCount,
        staleCount,
        activeModuleCount: activeModules.length,
        minimumThreshold: minThreshold,
        thresholdPassed,
        freshnessSummary
    };
}
