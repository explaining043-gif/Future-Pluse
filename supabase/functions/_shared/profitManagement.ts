/**
 * Shared TypeScript Parity Engine for FuturePlus AI-Guided Profit Management (MODE A: Read-Only).
 * Follows Node --experimental-strip-types constraints strictly (no TypeScript enum syntax).
 */

export const ProfitPositionSide = {
    LONG: "LONG",
    SHORT: "SHORT"
} as const;
export type ProfitPositionSide = (typeof ProfitPositionSide)[keyof typeof ProfitPositionSide];

export const ReversalExitTier = {
    NORMAL_PULLBACK: "NORMAL_PULLBACK",
    MOMENTUM_WEAKENING: "MOMENTUM_WEAKENING",
    EARLY_REVERSAL_WARNING: "EARLY_REVERSAL_WARNING",
    REVERSAL_CONFIRMED: "REVERSAL_CONFIRMED",
    ORIGINAL_TRADE_THESIS_INVALIDATED: "ORIGINAL_TRADE_THESIS_INVALIDATED"
} as const;
export type ReversalExitTier = (typeof ReversalExitTier)[keyof typeof ReversalExitTier];

export const ProfitExitAction = {
    HOLD: "HOLD",
    HOLD_WITH_CAUTION: "HOLD_WITH_CAUTION",
    PREPARE_PARTIAL_PROFIT: "PREPARE_PARTIAL_PROFIT",
    BOOK_PARTIAL_PROFIT: "BOOK_PARTIAL_PROFIT",
    PROTECT_PROFIT: "PROTECT_PROFIT",
    CONSIDER_BREAK_EVEN: "CONSIDER_BREAK_EVEN",
    CONSIDER_TRAILING_STOP: "CONSIDER_TRAILING_STOP",
    REVERSAL_WARNING: "REVERSAL_WARNING",
    CONSIDER_EXIT: "CONSIDER_EXIT",
    EXIT_RECOMMENDED: "EXIT_RECOMMENDED",
    NO_GUIDANCE_DATA_UNAVAILABLE: "NO_GUIDANCE_DATA_UNAVAILABLE"
} as const;
export type ProfitExitAction = (typeof ProfitExitAction)[keyof typeof ProfitExitAction];

export const TargetExecutionStatus = {
    PENDING: "PENDING",
    APPROACHING: "APPROACHING",
    REACHED_UNCONFIRMED: "REACHED_UNCONFIRMED",
    PARTIALLY_BOOKED_CONFIRMED: "PARTIALLY_BOOKED_CONFIRMED",
    BYPASSED_OR_REPLACED: "BYPASSED_OR_REPLACED"
} as const;
export type TargetExecutionStatus = (typeof TargetExecutionStatus)[keyof typeof TargetExecutionStatus];

export interface ProfitMetricsResult {
    grossUnrealizedPnlUsd: number;
    estimatedEntryFeeUsd: number;
    estimatedExitFeeUsd: number;
    estimatedExitSlippageUsd: number;
    estimatedFundingCostUsd: number;
    estimatedNetUnrealizedPnlUsd: number;
    realizedPartialPnlUsd: number;
    combinedNetPnlUsd: number;
    netRoePct: number;
    currentRMultiple: number;
    roundTripFrictionPct: number;
}

export interface BreakEvenAdviceResult {
    rawEntryPrice: number;
    netBreakEvenPrice: number;
    isEligibleByProfit: boolean;
    isTriggered: boolean;
    isAlreadyProtectedAtBreakEven: boolean;
    totalCostPct: number;
}

export interface TrailingStopAdviceResult {
    currentExchangeSl: number | null;
    lastSuggestedSl: number | null;
    newSuggestedSl: number | null;
    shouldTightenExchangeSl: boolean;
    monotonicPreserved: boolean;
    slRiskWarning: string | null;
}

const EIGHT_HOURS_MS = 8 * 60 * 60 * 1000;

export function calculatePositionProfit(params: {
    side: ProfitPositionSide;
    currentQuantity: number;
    weightedEntryPrice: number;
    referencePrice: number;
    leverage: number;
    initialRiskPerUnit: number;
    accumulatedRealizedPnlUsd?: number;
    openedAtMillis: number;
    nowMillis: number;
    takerFeeRatePct?: number;
    slippagePct?: number;
    fundingRatePer8hPct?: number;
}): ProfitMetricsResult {
    const safeQty = Math.max(0, params.currentQuantity);
    const safeEntry = Math.max(1e-9, params.weightedEntryPrice);
    const safeRef = Number.isFinite(params.referencePrice) && params.referencePrice > 0
        ? params.referencePrice
        : safeEntry;
    const safeLev = Math.max(1, params.leverage);
    const takerFeePct = Math.max(0, params.takerFeeRatePct ?? 0.055);
    const slippagePct = Math.max(0, params.slippagePct ?? 0.03);
    const fundingPct = Math.max(0, params.fundingRatePer8hPct ?? 0.01);
    const realizedPartial = params.accumulatedRealizedPnlUsd ?? 0;

    const isShort = params.side === ProfitPositionSide.SHORT;
    const priceDelta = isShort ? (safeEntry - safeRef) : (safeRef - safeEntry);
    const grossUnrealized = priceDelta * safeQty;

    const notionalUsd = safeQty * safeRef;
    const entryNotionalUsd = safeQty * safeEntry;
    const initialMarginUsd = entryNotionalUsd / safeLev;

    const feeRatio = takerFeePct / 100.0;
    const slipRatio = slippagePct / 100.0;
    const intervals = params.nowMillis > params.openedAtMillis && params.openedAtMillis > 0
        ? Math.min(90, Math.max(0, Math.floor((params.nowMillis - params.openedAtMillis) / EIGHT_HOURS_MS)))
        : 0;
    const fundingRatio = (fundingPct / 100.0) * intervals;

    const estimatedEntryFeeUsd = entryNotionalUsd * feeRatio;
    const estimatedExitFeeUsd = notionalUsd * feeRatio;
    const estimatedExitSlippageUsd = notionalUsd * slipRatio;
    const estimatedFundingCostUsd = notionalUsd * fundingRatio;

    const totalRemainingCostUsd =
        estimatedEntryFeeUsd + estimatedExitFeeUsd + estimatedExitSlippageUsd + estimatedFundingCostUsd;

    const estimatedNetUnrealizedPnlUsd = grossUnrealized - totalRemainingCostUsd;
    const combinedNetPnlUsd = estimatedNetUnrealizedPnlUsd + realizedPartial;
    const netRoePct = initialMarginUsd > 0 ? (estimatedNetUnrealizedPnlUsd / initialMarginUsd) * 100.0 : 0;

    const safeRisk = params.initialRiskPerUnit > 0 ? params.initialRiskPerUnit : safeEntry * 0.015;
    const netPerUnit = safeQty > 0 ? estimatedNetUnrealizedPnlUsd / safeQty : priceDelta;
    const currentRMultiple = safeRisk > 0 ? netPerUnit / safeRisk : 0;

    return {
        grossUnrealizedPnlUsd: grossUnrealized,
        estimatedEntryFeeUsd,
        estimatedExitFeeUsd,
        estimatedExitSlippageUsd,
        estimatedFundingCostUsd,
        estimatedNetUnrealizedPnlUsd,
        realizedPartialPnlUsd: realizedPartial,
        combinedNetPnlUsd,
        netRoePct,
        currentRMultiple,
        roundTripFrictionPct: (2.0 * takerFeePct) + slippagePct
    };
}

export function calculateFeeAwareBreakEvenPrice(params: {
    side: ProfitPositionSide;
    rawEntryPrice: number;
    referencePrice: number;
    currentRMultiple: number;
    netRoePct: number;
    currentExchangeSl: number | null;
    takerFeeRatePct?: number;
    slippagePct?: number;
    fundingRatePer8hPct?: number;
    elapsedFundingIntervals?: number;
    breakEvenTriggerR?: number;
}): BreakEvenAdviceResult {
    const isShort = params.side === ProfitPositionSide.SHORT;
    const takerFeePct = Math.max(0, params.takerFeeRatePct ?? 0.055);
    const slippagePct = Math.max(0, params.slippagePct ?? 0.03);
    const fundingPct = Math.max(0, params.fundingRatePer8hPct ?? 0.01);
    const intervals = Math.max(0, params.elapsedFundingIntervals ?? 0);

    const totalCostPct = (2.0 * takerFeePct) + slippagePct + (fundingPct * intervals);
    const minPositiveRatio = Math.max(totalCostPct / 100.0, 0.0002);

    const netBreakEvenPrice = isShort
        ? params.rawEntryPrice * (1.0 - minPositiveRatio)
        : params.rawEntryPrice * (1.0 + minPositiveRatio);

    const sl = params.currentExchangeSl;
    const alreadyProtected = sl !== null && sl > 0
        ? (isShort ? sl <= netBreakEvenPrice : sl >= netBreakEvenPrice)
        : false;

    const triggerR = params.breakEvenTriggerR ?? 1.0;
    const isEligibleByProfit = params.currentRMultiple >= triggerR;
    const marketSupportsStop = isShort
        ? params.referencePrice < netBreakEvenPrice
        : params.referencePrice > netBreakEvenPrice;

    return {
        rawEntryPrice: params.rawEntryPrice,
        netBreakEvenPrice,
        isEligibleByProfit,
        isTriggered: isEligibleByProfit && marketSupportsStop && !alreadyProtected,
        isAlreadyProtectedAtBreakEven: alreadyProtected,
        totalCostPct
    };
}

export function evaluateMonotonicTrailingStop(params: {
    side: ProfitPositionSide;
    currentPrice: number;
    atr14: number;
    currentExchangeSl: number | null;
    lastSuggestedSl: number | null;
    candidateStops: number[];
}): TrailingStopAdviceResult {
    const isShort = params.side === ProfitPositionSide.SHORT;
    const safeAtr = Math.max(params.atr14, params.currentPrice * 0.002);
    const validCandidates = params.candidateStops.filter(c =>
        Number.isFinite(c) && c > 0 && (isShort ? c > params.currentPrice + safeAtr * 0.15 : c < params.currentPrice - safeAtr * 0.15)
    );

    const bestCandidate = validCandidates.length === 0
        ? null
        : (isShort ? Math.min(...validCandidates) : Math.max(...validCandidates));

    let newSuggestedSl = params.lastSuggestedSl;
    if (bestCandidate !== null) {
        if (params.lastSuggestedSl === null) {
            newSuggestedSl = bestCandidate;
        } else if (!isShort && bestCandidate > params.lastSuggestedSl) {
            newSuggestedSl = bestCandidate;
        } else if (isShort && bestCandidate < params.lastSuggestedSl) {
            newSuggestedSl = bestCandidate;
        }
    }

    const exSl = params.currentExchangeSl;
    const shouldTightenExchangeSl = newSuggestedSl !== null && (
        exSl === null || (isShort ? newSuggestedSl < exSl - safeAtr * 0.05 : newSuggestedSl > exSl + safeAtr * 0.05)
    );

    let slRiskWarning: string | null = null;
    if (exSl === null || exSl <= 0) {
        slRiskWarning = "No Stop Loss detected on exchange.";
    } else if (newSuggestedSl !== null && (
        (!isShort && exSl < newSuggestedSl - safeAtr * 0.15) ||
        (isShort && exSl > newSuggestedSl + safeAtr * 0.15)
    )) {
        slRiskWarning = "Exchange SL is looser than AI protected level.";
    }

    return {
        currentExchangeSl: exSl,
        lastSuggestedSl: params.lastSuggestedSl,
        newSuggestedSl,
        shouldTightenExchangeSl,
        monotonicPreserved: true,
        slRiskWarning
    };
}

export function classifyReversalExitTier(params: {
    side: ProfitPositionSide;
    currentPrice: number;
    structuralInvalidationPrice: number | null;
    invalidationTriggeredByEngine: boolean;
    confirmedReversalAgainstPosition: boolean;
    earlyReversalWarningAgainstPosition: boolean;
    reversalRiskScore: number;
    momentumWeakening: boolean;
    hasStructuralOrMultiFactorConfirmation?: boolean;
}): ReversalExitTier {
    const isShort = params.side === ProfitPositionSide.SHORT;
    const inv = params.structuralInvalidationPrice;
    const breached = inv !== null && inv > 0 && (isShort ? params.currentPrice >= inv : params.currentPrice <= inv);

    if (breached || params.invalidationTriggeredByEngine) {
        return ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED;
    }
    const structuralOk = params.hasStructuralOrMultiFactorConfirmation ?? true;
    // Never promote unconfirmed high reversalRiskScore (>= 78) to REVERSAL_CONFIRMED without structural/multi-factor confirmation
    if (params.confirmedReversalAgainstPosition && structuralOk) {
        return ReversalExitTier.REVERSAL_CONFIRMED;
    }
    if (params.earlyReversalWarningAgainstPosition || params.reversalRiskScore >= 55) {
        return ReversalExitTier.EARLY_REVERSAL_WARNING;
    }
    if (params.momentumWeakening || params.reversalRiskScore >= 35) {
        return ReversalExitTier.MOMENTUM_WEAKENING;
    }
    return ReversalExitTier.NORMAL_PULLBACK;
}

export function evaluatePartialProfitPlan(params: {
    remainingQty: number;
    initialQty: number;
    executedPartialQtyTotal: number;
    allocations: [number, number, number];
}): {
    tp1Pct: number;
    tp2Pct: number;
    tp3Pct: number;
    totalPct: number;
    tp1ConfirmedBooked: boolean;
    tp2ConfirmedBooked: boolean;
    tp3ConfirmedBooked: boolean;
} {
    const rawSum = params.allocations[0] + params.allocations[1] + params.allocations[2];
    const scale = rawSum > 100.0 ? 100.0 / rawSum : 1.0;
    const tp1Pct = params.allocations[0] * scale;
    const tp2Pct = params.allocations[1] * scale;
    const tp3Pct = params.allocations[2] * scale;

    // Never mark booked from price alone; require actual confirmed quantity reduction ratio
    const closedRatio = params.initialQty > 0 ? Math.min(1.0, Math.max(0.0, params.executedPartialQtyTotal / params.initialQty)) : 0.0;
    return {
        tp1Pct,
        tp2Pct,
        tp3Pct,
        totalPct: tp1Pct + tp2Pct + tp3Pct,
        tp1ConfirmedBooked: params.executedPartialQtyTotal > 0 && closedRatio >= (tp1Pct * 0.5) / 100.0,
        tp2ConfirmedBooked: params.executedPartialQtyTotal > 0 && closedRatio >= (tp1Pct + tp2Pct * 0.5) / 100.0,
        tp3ConfirmedBooked: params.executedPartialQtyTotal > 0 && closedRatio >= 0.90
    };
}

export function evaluateIntelligentExitDecision(params: {
    isDataReliable: boolean;
    reversalTier: ReversalExitTier;
    reversalRiskScore: number;
    hasReachedUnconfirmedTp: boolean;
    hasApproachingTp: boolean;
    breakEvenTriggered: boolean;
    shouldTightenTrailing: boolean;
    currentRMultiple: number;
    currentExchangeSl: number | null;
    trendStrengthScore: number;
}): ProfitExitAction {
    if (!params.isDataReliable) return ProfitExitAction.NO_GUIDANCE_DATA_UNAVAILABLE;
    if (
        params.reversalTier === ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED ||
        (params.reversalTier === ReversalExitTier.REVERSAL_CONFIRMED && params.reversalRiskScore >= 78)
    ) {
        return ProfitExitAction.EXIT_RECOMMENDED;
    }
    if (params.reversalTier === ReversalExitTier.REVERSAL_CONFIRMED) {
        return ProfitExitAction.CONSIDER_EXIT;
    }
    if (params.hasReachedUnconfirmedTp) {
        return ProfitExitAction.BOOK_PARTIAL_PROFIT;
    }
    if (params.reversalTier === ReversalExitTier.EARLY_REVERSAL_WARNING) {
        return ProfitExitAction.REVERSAL_WARNING;
    }
    if (params.shouldTightenTrailing && params.currentRMultiple >= 1.25 && !params.breakEvenTriggered) {
        return ProfitExitAction.CONSIDER_TRAILING_STOP;
    }
    if (params.breakEvenTriggered) {
        return ProfitExitAction.CONSIDER_BREAK_EVEN;
    }
    if (params.hasApproachingTp) {
        return ProfitExitAction.PREPARE_PARTIAL_PROFIT;
    }
    if (params.currentRMultiple >= 1.0 && params.currentExchangeSl === null) {
        return ProfitExitAction.PROTECT_PROFIT;
    }
    if (params.reversalTier === ReversalExitTier.MOMENTUM_WEAKENING || params.trendStrengthScore < 50 || params.currentExchangeSl === null) {
        return ProfitExitAction.HOLD_WITH_CAUTION;
    }
    return ProfitExitAction.HOLD;
}

export function resolveFreshnessConflict(
    localExchangeUpdatedAtMs: number,
    localAnalysisAtMs: number,
    remoteExchangeUpdatedAtMs: number,
    remoteAnalysisAtMs: number
): "LOCAL_NEWER" | "REMOTE_NEWER" {
    if (remoteExchangeUpdatedAtMs > localExchangeUpdatedAtMs) return "REMOTE_NEWER";
    if (remoteExchangeUpdatedAtMs < localExchangeUpdatedAtMs) return "LOCAL_NEWER";
    if (remoteAnalysisAtMs > localAnalysisAtMs) return "REMOTE_NEWER";
    return "LOCAL_NEWER";
}

export const AdaptiveTp1DecisionTs = {
    HOLD_FOR_EXPANSION: "HOLD_FOR_EXPANSION",
    TAKE_PARTIAL_TP1: "TAKE_PARTIAL_TP1",
    HOLD_AND_MOVE_SL_INSTEAD: "HOLD_AND_MOVE_SL_INSTEAD",
    FULL_EXIT_SMALL_POSITION: "FULL_EXIT_SMALL_POSITION",
    COMPLETED_LOCKED: "COMPLETED_LOCKED"
} as const;
export type AdaptiveTp1DecisionTs = (typeof AdaptiveTp1DecisionTs)[keyof typeof AdaptiveTp1DecisionTs];

export const AdaptiveRunnerStateTs = {
    STRONG_CONTINUATION: "STRONG_CONTINUATION",
    HEALTHY_CONTINUATION: "HEALTHY_CONTINUATION",
    MOMENTUM_WEAKENING: "MOMENTUM_WEAKENING",
    REVERSAL_WARNING: "REVERSAL_WARNING",
    CONFIRMED_STRUCTURAL_REVERSAL: "CONFIRMED_STRUCTURAL_REVERSAL",
    TRADE_THESIS_INVALIDATED: "TRADE_THESIS_INVALIDATED"
} as const;
export type AdaptiveRunnerStateTs = (typeof AdaptiveRunnerStateTs)[keyof typeof AdaptiveRunnerStateTs];

export const BreakEvenTierTs = {
    NONE: "NONE",
    ENTRY_PRICE_ONLY: "ENTRY_PRICE_ONLY",
    FEE_AWARE_NET: "FEE_AWARE_NET",
    PROFIT_LOCK_STOP: "PROFIT_LOCK_STOP"
} as const;
export type BreakEvenTierTs = (typeof BreakEvenTierTs)[keyof typeof BreakEvenTierTs];

export function floorToQtyStep(rawQty: number, qtyStep: number): number {
    if (!Number.isFinite(rawQty) || rawQty <= 0) return 0;
    if (!Number.isFinite(qtyStep) || qtyStep <= 0) return rawQty;
    const steps = Math.floor((rawQty + 1e-12) / qtyStep);
    return Number((steps * qtyStep).toFixed(8));
}

export function evaluateAdaptiveTp1Parity(params: {
    positionQty: number;
    minOrderQty: number;
    qtyStep: number;
    tp1Completed: boolean;
    tp1Reached: boolean;
    trendStrengthScore: number;
    reversalRiskScore: number;
    hasStrongStructuralObstacleAhead: boolean;
    volatilityExpanding: boolean;
    momentumStrong: boolean;
    matureOrExhaustedStage?: boolean;
    momentumFading?: boolean;
}): {
    decision: AdaptiveTp1DecisionTs;
    recommendedClosePct: number;
    adjustedQty: number;
    tooSmallToSplit: boolean;
} {
    if (params.tp1Completed) {
        return {
            decision: AdaptiveTp1DecisionTs.COMPLETED_LOCKED,
            recommendedClosePct: 0,
            adjustedQty: 0,
            tooSmallToSplit: false
        };
    }

    const healthyLateStageAllowed = !params.matureOrExhaustedStage || (params.momentumStrong && !params.momentumFading && params.reversalRiskScore < 30);

    const strongOpenRunway =
        params.trendStrengthScore >= 72 &&
        params.reversalRiskScore < 28 &&
        !params.hasStrongStructuralObstacleAhead &&
        params.volatilityExpanding &&
        params.momentumStrong &&
        healthyLateStageAllowed;

    if (strongOpenRunway) {
        return {
            decision: AdaptiveTp1DecisionTs.HOLD_FOR_EXPANSION,
            recommendedClosePct: 0,
            adjustedQty: 0,
            tooSmallToSplit: false
        };
    }

    // Dynamic adaptive percentage (never a universal fixed constant)
    let closePct = 35;
    if (params.reversalRiskScore >= 55) closePct += 20;
    else if (params.reversalRiskScore >= 38) closePct += 10;
    if (params.hasStrongStructuralObstacleAhead) closePct += 15;
    if (params.trendStrengthScore >= 70 && !params.hasStrongStructuralObstacleAhead) closePct -= 15;
    closePct = Math.max(15, Math.min(75, closePct));

    if (!params.tp1Reached && params.reversalRiskScore < 40) {
        return {
            decision: AdaptiveTp1DecisionTs.HOLD_FOR_EXPANSION,
            recommendedClosePct: closePct,
            adjustedQty: 0,
            tooSmallToSplit: false
        };
    }

    const rawClose = params.positionQty * (closePct / 100.0);
    const adjusted = floorToQtyStep(rawClose, params.qtyStep);
    const remaining = Math.max(0, params.positionQty - adjusted);

    if (adjusted < params.minOrderQty || remaining < params.minOrderQty) {
        return {
            decision: params.reversalRiskScore >= 60
                ? AdaptiveTp1DecisionTs.FULL_EXIT_SMALL_POSITION
                : AdaptiveTp1DecisionTs.HOLD_AND_MOVE_SL_INSTEAD,
            recommendedClosePct: closePct,
            adjustedQty: 0,
            tooSmallToSplit: true
        };
    }

    return {
        decision: AdaptiveTp1DecisionTs.TAKE_PARTIAL_TP1,
        recommendedClosePct: closePct,
        adjustedQty: adjusted,
        tooSmallToSplit: false
    };
}

export function evaluateAdaptiveRunnerParity(params: {
    tp1Completed: boolean;
    currentRoiPct: number;
    trendStrengthScore: number;
    adx14: number;
    emaAligned: boolean;
    mtfAlignedCount: number;
    totalMtfCount?: number;
    reversalTier: ReversalExitTier;
    reversalRiskScore: number;
    hasStrongObstacleAhead: boolean;
    exhaustedTrendStage?: boolean;
    momentumSlowing?: boolean;
}): {
    isActive: boolean;
    runnerState: AdaptiveRunnerStateTs;
    recommendedExitFull: boolean;
    recommendedPartialClosePct: number | null;
} {
    if (!params.tp1Completed) {
        return {
            isActive: false,
            runnerState: AdaptiveRunnerStateTs.HEALTHY_CONTINUATION,
            recommendedExitFull: false,
            recommendedPartialClosePct: null
        };
    }

    if (params.reversalTier === ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED) {
        return {
            isActive: true,
            runnerState: AdaptiveRunnerStateTs.TRADE_THESIS_INVALIDATED,
            recommendedExitFull: true,
            recommendedPartialClosePct: null
        };
    }
    // Strict gate parity with Android: raw reversalRiskScore >= 76 alone NEVER forces CONFIRMED_STRUCTURAL_REVERSAL
    if (params.reversalTier === ReversalExitTier.REVERSAL_CONFIRMED) {
        return {
            isActive: true,
            runnerState: AdaptiveRunnerStateTs.CONFIRMED_STRUCTURAL_REVERSAL,
            recommendedExitFull: true,
            recommendedPartialClosePct: null
        };
    }
    if (params.reversalTier === ReversalExitTier.EARLY_REVERSAL_WARNING || params.reversalRiskScore >= 55) {
        return {
            isActive: true,
            runnerState: AdaptiveRunnerStateTs.REVERSAL_WARNING,
            recommendedExitFull: false,
            recommendedPartialClosePct: params.reversalRiskScore >= 65 ? 50 : 35
        };
    }

    const totalMtf = Math.max(1, params.totalMtfCount ?? 3);
    const exhaustedWithRealWeakness = Boolean(params.exhaustedTrendStage) && (
        !params.emaAligned ||
        Boolean(params.momentumSlowing) ||
        params.adx14 < 20 ||
        params.mtfAlignedCount <= Math.floor(totalMtf / 2) ||
        params.hasStrongObstacleAhead ||
        params.reversalRiskScore >= 35
    );

    if (
        params.reversalTier === ReversalExitTier.MOMENTUM_WEAKENING ||
        params.reversalRiskScore >= 35 ||
        (params.hasStrongObstacleAhead && Boolean(params.momentumSlowing)) ||
        exhaustedWithRealWeakness
    ) {
        return {
            isActive: true,
            runnerState: AdaptiveRunnerStateTs.MOMENTUM_WEAKENING,
            recommendedExitFull: false,
            recommendedPartialClosePct: params.hasStrongObstacleAhead ? 30 : null
        };
    }

    // Notice: Zero ROI ceiling! Even at 200%+ / 400%+ ROI, healthy/strong trend holds the runner.
    if (
        params.trendStrengthScore >= 72 &&
        params.adx14 >= 24 &&
        params.emaAligned &&
        params.mtfAlignedCount >= Math.max(1, totalMtf - 1) &&
        params.reversalRiskScore < 35
    ) {
        return {
            isActive: true,
            runnerState: AdaptiveRunnerStateTs.STRONG_CONTINUATION,
            recommendedExitFull: false,
            recommendedPartialClosePct: null
        };
    }

    return {
        isActive: true,
        runnerState: AdaptiveRunnerStateTs.HEALTHY_CONTINUATION,
        recommendedExitFull: false,
        recommendedPartialClosePct: null
    };
}

export function computeExitDecisionConfidenceParity(params: {
    action: ProfitExitAction;
    reversalTier: ReversalExitTier;
    reversalRiskScore: number;
    trendStrengthScore: number;
    adx14: number;
    emaAligned: boolean;
    mtfAlignedCount: number;
    totalMtfCount: number;
    currentRMultiple: number;
    distinctReversalCategories: number;
    wallDistanceAtr?: number;
    breakEvenTier?: BreakEvenTierTs;
    stopBufferAtr?: number;
    highVolatility?: boolean;
}): number {
    const clamp = (v: number, min: number, max: number) => Math.max(min, Math.min(max, Math.round(v)));
    const totalMtf = Math.max(1, params.totalMtfCount);
    const alignedRatio = Math.max(0, Math.min(1, params.mtfAlignedCount / totalMtf));
    const opposingRatio = 1 - alignedRatio;
    const wallDistAtr = params.wallDistanceAtr ?? Infinity;

    switch (params.action) {
        case ProfitExitAction.EXIT_RECOMMENDED: {
            const tierBonus = params.reversalTier === ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED ? 14 : 8;
            const scorePart = params.reversalRiskScore * 0.42;
            const mtfPart = opposingRatio * 14;
            const breadthPart = Math.min(16, params.distinctReversalCategories * 4);
            const emaBonus = !params.emaAligned ? 6 : 0;
            return clamp(26 + tierBonus + scorePart + mtfPart + breadthPart + emaBonus, 62, 96);
        }
        case ProfitExitAction.CONSIDER_EXIT: {
            const scorePart = params.reversalRiskScore * 0.35;
            const mtfPart = opposingRatio * 12;
            const breadthPart = Math.min(12, params.distinctReversalCategories * 3);
            const emaBonus = !params.emaAligned ? 6 : 0;
            return clamp(38 + scorePart + mtfPart + breadthPart + emaBonus, 58, 91);
        }
        case ProfitExitAction.REVERSAL_WARNING: {
            const scorePart = params.reversalRiskScore * 0.42;
            const mtfPart = opposingRatio * 14;
            const breadthPart = Math.min(14, params.distinctReversalCategories * 4);
            const wallBonus = wallDistAtr <= 0.8 ? 7 : 0;
            return clamp(22 + scorePart + mtfPart + breadthPart + wallBonus, 52, 89);
        }
        case ProfitExitAction.CONSIDER_BREAK_EVEN: {
            const rPart = Math.max(0.75, Math.min(3.0, params.currentRMultiple)) * 14;
            const bufferAtr = Math.max(0.15, Math.min(2.5, params.stopBufferAtr ?? 0.5));
            const bufferPart = bufferAtr * 10;
            const tierPart =
                params.breakEvenTier === BreakEvenTierTs.PROFIT_LOCK_STOP ? 10
                : params.breakEvenTier === BreakEvenTierTs.ENTRY_PRICE_ONLY ? 8
                : params.breakEvenTier === BreakEvenTierTs.FEE_AWARE_NET ? 5
                : 0;
            const healthPart = params.trendStrengthScore * 0.20;
            return clamp(34 + rPart + bufferPart + tierPart + healthPart, 58, 94);
        }
        case ProfitExitAction.PROTECT_PROFIT: {
            const rPart = Math.max(1.0, Math.min(5.0, params.currentRMultiple)) * 7;
            const volUrgency = params.highVolatility || params.reversalRiskScore >= 35 ? 10 : 4;
            const mtfPart = alignedRatio * 6;
            return clamp(56 + rPart + volUrgency + mtfPart, 68, 95);
        }
        case ProfitExitAction.CONSIDER_TRAILING_STOP: {
            const healthPart = params.trendStrengthScore * 0.40;
            const rPart = Math.max(1.0, Math.min(4.0, params.currentRMultiple)) * 6;
            const bufPart = Math.max(0.25, Math.min(2.5, params.stopBufferAtr ?? 1.0)) * 4;
            const adxBonus = params.adx14 >= 26 ? 6 : 2;
            return clamp(24 + healthPart + rPart + bufPart + adxBonus, 60, 93);
        }
        case ProfitExitAction.HOLD: {
            const healthPart = params.trendStrengthScore * 0.55;
            const mtfPart = alignedRatio * 16;
            const emaBonus = params.emaAligned ? 9 : 0;
            const adxBonus = params.adx14 >= 25 ? 7 : 2;
            const riskPenalty = params.reversalRiskScore * 0.20;
            return clamp(14 + healthPart + mtfPart + emaBonus + adxBonus - riskPenalty, 56, 95);
        }
        case ProfitExitAction.NO_GUIDANCE_DATA_UNAVAILABLE:
            return 0;
        default: {
            const healthPart = params.trendStrengthScore * 0.55;
            const mtfPart = alignedRatio * 12;
            const riskPenalty = params.reversalRiskScore * 0.15;
            return clamp(22 + healthPart + mtfPart - riskPenalty, 45, 90);
        }
    }
}

export function classifyBreakEvenTierParity(params: {
    tp1Completed: boolean;
    currentRMultiple: number;
    profitLockTriggerR?: number;
    breakEvenTriggerR?: number;
}): BreakEvenTierTs {
    const beR = params.breakEvenTriggerR ?? 1.0;
    const lockR = params.profitLockTriggerR ?? 1.5;
    if (params.tp1Completed && params.currentRMultiple >= lockR) {
        return BreakEvenTierTs.PROFIT_LOCK_STOP;
    }
    if (params.tp1Completed || params.currentRMultiple >= beR) {
        return BreakEvenTierTs.FEE_AWARE_NET;
    }
    return BreakEvenTierTs.NONE;
}

export const GivebackActionTs = {
    HOLD: "HOLD",
    PROTECT_PROFIT: "PROTECT_PROFIT",
    PARTIAL_BOOKING: "PARTIAL_BOOKING",
    MOVE_TO_BREAK_EVEN: "MOVE_TO_BREAK_EVEN",
    TIGHTEN_TRAILING_STOP: "TIGHTEN_TRAILING_STOP",
    CLOSE_REMAINING_POSITION: "CLOSE_REMAINING_POSITION"
} as const;
export type GivebackActionTs = (typeof GivebackActionTs)[keyof typeof GivebackActionTs];

export const ProgressiveExitActionTs = {
    HOLD_REMAINING_POSITION: "HOLD_REMAINING_POSITION",
    RECOMMEND_PARTIAL_EXIT: "RECOMMEND_PARTIAL_EXIT",
    RECOMMEND_PROFIT_PROTECTION: "RECOMMEND_PROFIT_PROTECTION",
    RECOMMEND_BREAK_EVEN: "RECOMMEND_BREAK_EVEN",
    RECOMMEND_TRAILING_ADJUSTMENT: "RECOMMEND_TRAILING_ADJUSTMENT",
    RECOMMEND_CLOSE_REMAINING_POSITION: "RECOMMEND_CLOSE_REMAINING_POSITION",
    WAIT_FOR_RELIABLE_DATA: "WAIT_FOR_RELIABLE_DATA"
} as const;
export type ProgressiveExitActionTs = (typeof ProgressiveExitActionTs)[keyof typeof ProgressiveExitActionTs];

export const ROI_MILESTONE_CHECKPOINTS = [20, 30, 50, 100, 150, 200, 300] as const;

export function calculateProfitGivebackParity(params: {
    maxAchievedRoiPct: number;
    currentRoiPct: number;
    trendStrengthScore: number;
    emaAligned: boolean;
    adx14: number;
    atrPct: number;
    leverage: number;
    reversalTier: ReversalExitTier;
    reversalRiskScore: number;
    alreadyProtectedAtBreakEven: boolean;
    breakEvenEligible: boolean;
    shouldTightenTrailing: boolean;
    hasExchangeSl: boolean;
    matureOrExhaustedStage?: boolean;
}): {
    maxAchievedRoiPct: number;
    givebackRoiPct: number;
    givebackRatioPct: number;
    adaptiveToleranceRatioPct: number;
    recommendedAction: GivebackActionTs;
} {
    const maxRoi = Math.max(0, params.maxAchievedRoiPct, params.currentRoiPct);
    const givebackRoi = maxRoi > params.currentRoiPct ? Math.max(0, maxRoi - params.currentRoiPct) : 0;
    const givebackRatioPct = maxRoi > 0 ? Math.min(200, Math.max(0, (givebackRoi / maxRoi) * 100)) : 0;

    let toleranceRatioPct = 28;
    if (params.trendStrengthScore >= 72 && params.emaAligned) toleranceRatioPct += 8;
    else if (params.trendStrengthScore < 50) toleranceRatioPct -= 6;
    if (params.atrPct >= 1.5) toleranceRatioPct += 5;
    if (params.adx14 >= 28) toleranceRatioPct += 4;
    else if (params.adx14 < 18) toleranceRatioPct -= 4;
    if (params.matureOrExhaustedStage) toleranceRatioPct -= 5;
    if (params.reversalTier !== ReversalExitTier.NORMAL_PULLBACK) toleranceRatioPct -= 5;
    if (maxRoi >= 150) toleranceRatioPct -= 4;
    else if (maxRoi >= 80) toleranceRatioPct -= 2;
    toleranceRatioPct = Math.max(16, Math.min(42, toleranceRatioPct));

    const leveragedAtrRoi = params.atrPct * Math.max(1, params.leverage);
    const toleranceRoiPct = Math.max(
        maxRoi * (toleranceRatioPct / 100),
        Math.max(6, Math.min(40, leveragedAtrRoi * 1.15))
    );
    const isEarlyProfit = maxRoi < 15;
    const givebackExceeded = !isEarlyProfit && (givebackRatioPct >= toleranceRatioPct || givebackRoi >= toleranceRoiPct);

    const strongConfirmedReversal =
        params.reversalTier === ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED ||
        (params.reversalTier === ReversalExitTier.REVERSAL_CONFIRMED && (params.reversalRiskScore >= 72 || givebackExceeded));

    let action: GivebackActionTs = GivebackActionTs.HOLD;
    if (strongConfirmedReversal) {
        // Never from ROI giveback alone; requires confirmed structural reversal/invalidation
        action = GivebackActionTs.CLOSE_REMAINING_POSITION;
    } else if (isEarlyProfit) {
        action = !params.hasExchangeSl && params.currentRoiPct >= 10
            ? GivebackActionTs.PROTECT_PROFIT
            : GivebackActionTs.HOLD;
    } else if (givebackExceeded && !params.alreadyProtectedAtBreakEven && params.breakEvenEligible) {
        action = GivebackActionTs.MOVE_TO_BREAK_EVEN;
    } else if (
        givebackExceeded &&
        params.currentRoiPct > 0 &&
        maxRoi >= 30 &&
        (params.reversalTier !== ReversalExitTier.NORMAL_PULLBACK || !params.emaAligned || givebackRatioPct >= toleranceRatioPct * 1.25)
    ) {
        action = GivebackActionTs.PARTIAL_BOOKING;
    } else if (givebackExceeded && params.shouldTightenTrailing) {
        action = GivebackActionTs.TIGHTEN_TRAILING_STOP;
    } else if (givebackExceeded) {
        action = GivebackActionTs.PROTECT_PROFIT;
    }

    return {
        maxAchievedRoiPct: maxRoi,
        givebackRoiPct: givebackRoi,
        givebackRatioPct,
        adaptiveToleranceRatioPct: toleranceRatioPct,
        recommendedAction: action
    };
}

export function evaluateProgressiveExitParity(params: {
    isDataReliable: boolean;
    maxAchievedRoiPct: number;
    currentRoiPct: number;
    trendStrengthScore: number;
    emaAligned: boolean;
    adx14: number;
    reversalTier: ReversalExitTier;
    reversalRiskScore: number;
    givebackAction: GivebackActionTs;
    breakEvenTriggered: boolean;
    shouldTightenTrailing: boolean;
    bookedCheckpointKeys: string[];
}): {
    action: ProgressiveExitActionTs;
    extendedTrendMode: boolean;
    reversalBeforeProfitMilestone: boolean;
    duplicateCheckpointBlocked: boolean;
    activeCheckpointRoiPct: number | null;
} {
    const peakRoi = Math.max(0, params.maxAchievedRoiPct, params.currentRoiPct);
    const extendedTrendMode = peakRoi >= 300 || params.currentRoiPct >= 300;
    const reached = ROI_MILESTONE_CHECKPOINTS.filter(c => peakRoi >= c);
    const activeCheckpoint = reached.length > 0 ? reached[reached.length - 1] : null;
    const checkpointKey = activeCheckpoint !== null ? `CHECKPOINT_${activeCheckpoint}` : null;
    const alreadyBooked = checkpointKey !== null && params.bookedCheckpointKeys.includes(checkpointKey);

    if (!params.isDataReliable) {
        return {
            action: ProgressiveExitActionTs.WAIT_FOR_RELIABLE_DATA,
            extendedTrendMode,
            reversalBeforeProfitMilestone: false,
            duplicateCheckpointBlocked: false,
            activeCheckpointRoiPct: activeCheckpoint
        };
    }

    if (
        params.reversalTier === ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED ||
        (params.reversalTier === ReversalExitTier.REVERSAL_CONFIRMED && params.reversalRiskScore >= 70) ||
        params.givebackAction === GivebackActionTs.CLOSE_REMAINING_POSITION
    ) {
        return {
            action: ProgressiveExitActionTs.RECOMMEND_CLOSE_REMAINING_POSITION,
            extendedTrendMode,
            reversalBeforeProfitMilestone: peakRoi < 50,
            duplicateCheckpointBlocked: false,
            activeCheckpointRoiPct: activeCheckpoint
        };
    }

    const strongTrendIntact =
        params.trendStrengthScore >= 70 &&
        params.emaAligned &&
        params.adx14 >= 24 &&
        params.reversalTier === ReversalExitTier.NORMAL_PULLBACK &&
        params.givebackAction === GivebackActionTs.HOLD;

    const wantsPartial =
        !alreadyBooked &&
        (params.givebackAction === GivebackActionTs.PARTIAL_BOOKING ||
            (activeCheckpoint !== null && !strongTrendIntact && params.reversalTier !== ReversalExitTier.NORMAL_PULLBACK));

    if (wantsPartial) {
        return {
            action: ProgressiveExitActionTs.RECOMMEND_PARTIAL_EXIT,
            extendedTrendMode,
            reversalBeforeProfitMilestone: false,
            duplicateCheckpointBlocked: false,
            activeCheckpointRoiPct: activeCheckpoint
        };
    }

    const duplicateBlocked =
        alreadyBooked &&
        (params.givebackAction === GivebackActionTs.PARTIAL_BOOKING || params.reversalTier !== ReversalExitTier.NORMAL_PULLBACK);

    if (params.breakEvenTriggered || params.givebackAction === GivebackActionTs.MOVE_TO_BREAK_EVEN) {
        return {
            action: ProgressiveExitActionTs.RECOMMEND_BREAK_EVEN,
            extendedTrendMode,
            reversalBeforeProfitMilestone: false,
            duplicateCheckpointBlocked: duplicateBlocked,
            activeCheckpointRoiPct: activeCheckpoint
        };
    }

    if (params.shouldTightenTrailing || params.givebackAction === GivebackActionTs.TIGHTEN_TRAILING_STOP) {
        return {
            action: ProgressiveExitActionTs.RECOMMEND_TRAILING_ADJUSTMENT,
            extendedTrendMode,
            reversalBeforeProfitMilestone: false,
            duplicateCheckpointBlocked: duplicateBlocked,
            activeCheckpointRoiPct: activeCheckpoint
        };
    }

    if (params.givebackAction === GivebackActionTs.PROTECT_PROFIT) {
        return {
            action: ProgressiveExitActionTs.RECOMMEND_PROFIT_PROTECTION,
            extendedTrendMode,
            reversalBeforeProfitMilestone: false,
            duplicateCheckpointBlocked: duplicateBlocked,
            activeCheckpointRoiPct: activeCheckpoint
        };
    }

    return {
        action: ProgressiveExitActionTs.HOLD_REMAINING_POSITION,
        extendedTrendMode,
        reversalBeforeProfitMilestone: false,
        duplicateCheckpointBlocked: duplicateBlocked,
        activeCheckpointRoiPct: activeCheckpoint
    };
}


