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
}): ReversalExitTier {
    const isShort = params.side === ProfitPositionSide.SHORT;
    const inv = params.structuralInvalidationPrice;
    const breached = inv !== null && inv > 0 && (isShort ? params.currentPrice >= inv : params.currentPrice <= inv);

    if (breached || params.invalidationTriggeredByEngine) {
        return ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED;
    }
    if (params.confirmedReversalAgainstPosition || params.reversalRiskScore >= 78) {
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
