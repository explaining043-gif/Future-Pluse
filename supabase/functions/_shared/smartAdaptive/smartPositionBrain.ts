/**
 * SmartPositionBrain — Unified coordinator for Smart Adaptive TP/SL Management.
 *
 * Combines:
 *   - RoiProtectionEngine (+20%, +30%, +50%, +100%, +150%+ ROI checkpoints)
 *   - ProfitGivebackEngine (peak ROI / peak PnL / trend delta giveback protection)
 *   - ReversalProtectionEngine (5 tiers; NO tp1Completed gate for risk reduction!)
 *   - ProgressiveExitEngine (default 25/25/50 configurable, remaining-size aware)
 *   - AdaptiveTpEngine & AdaptiveSlEngine (hysteresis, monotonic SL, no synthetic initial SL)
 *   - PositionStateMachine (all 14 persistent lifecycle states)
 *   - Four normalized 0..100 explainable scores:
 *       TrendStrengthScore, ReversalRiskScore, ProfitProtectionScore, DataConfidenceScore
 */

import type { ExchangeSymbolRules, PositionSide } from "../exchangeTypes.ts";
import { evaluateProfitGiveback, evaluateRoiProtection } from "./roiAndGiveback.ts";
import { assessReversalProtection, evaluateProgressiveExit } from "./reversalAndExit.ts";
import { appendStateTransition, deriveNextSmartState } from "./stateMachine.ts";
import { evaluateAdaptiveSl, evaluateAdaptiveTp } from "./tpAndSlEngines.ts";
import {
    clampScore,
    DEFAULT_SMART_ADAPTIVE_CONFIG,
    type SmartAdaptiveConfig,
    type SmartBrainDecision,
    type SmartPositionState,
    type SmartScores,
    type SmartStateTransitionRecord
} from "./types.ts";

export interface SmartBrainInput {
    side: PositionSide;
    entryPrice: number;
    markPrice: number;
    originalQty: number;
    remainingQty: number;
    leverage: number;
    exchangeUnrealizedPnlUsd?: number | null;
    currentExchangeSl: number | null;
    currentExchangeTp: number | null;
    desiredInitialSl: number | null;
    baseTargetTp: number;
    netBreakEvenPrice: number;
    breakEvenAlreadyActive: boolean;
    breakEvenTriggered: boolean;
    trailingMode: "ATR" | "SWING" | "HYBRID";
    swingTrailingCandidate: number | null;
    tp1Completed: boolean;
    tp2Completed: boolean;
    tp3Completed: boolean;
    tp1Reached: boolean;
    tp2Reached: boolean;
    tp3Reached: boolean;
    atr14: number;
    adx14: number;
    emaAligned: boolean;
    trendStrengthScore: number;
    reversalRiskScore: number;
    exhaustionProbabilityPct: number;
    momentumSlope: number;
    mtfAlignedCount: number;
    totalMtfCount: number;
    hasStrongObstacleAhead: boolean;
    structuralInvalidationPrice: number | null;
    invalidationTriggeredByEngine: boolean;
    confirmedReversalAgainstPosition: boolean;
    earlyReversalWarningAgainstPosition: boolean;
    fundingRatePer8hPct: number;
    marketDataTimestampMs: number;
    isDataReliable: boolean;
    syncHealthy: boolean;
    isClosed: boolean;
    openedAtMs: number;
    nowMs: number;
    previousPeakFavorablePrice: number | null;
    previousMaxRoiPct: number | null;
    previousMaxNetPnlUsd: number | null;
    previousPeakTrendStrength: number | null;
    previousState: SmartPositionState;
    stateHistory: SmartStateTransitionRecord[];
    bookedRoiCheckpoints: number[];
    protectionFailureReason: string | null;
    rules: ExchangeSymbolRules;
    configuredTp1Pct?: number;
    configuredTp2Pct?: number;
    configuredTp3Pct?: number;
    configuredRunnerPct?: number;
    config?: Partial<SmartAdaptiveConfig>;
}

export function evaluateSmartPositionBrain(input: SmartBrainInput): SmartBrainDecision {
    const cfg = { ...DEFAULT_SMART_ADAPTIVE_CONFIG, ...(input.config ?? {}) };
    const isShort = input.side === "SHORT";

    const roi = evaluateRoiProtection({
        side: input.side,
        entryPrice: input.entryPrice,
        markPrice: input.markPrice,
        quantity: input.remainingQty,
        leverage: input.leverage,
        exchangeUnrealizedPnlUsd: input.exchangeUnrealizedPnlUsd,
        fundingRatePer8hPct: input.fundingRatePer8hPct,
        openedAtMs: input.openedAtMs,
        nowMs: input.nowMs,
        bookedCheckpoints: input.bookedRoiCheckpoints,
        config: cfg
    });

    const reversal = assessReversalProtection({
        side: input.side,
        markPrice: input.markPrice,
        structuralInvalidationPrice: input.structuralInvalidationPrice,
        invalidationTriggeredByEngine: input.invalidationTriggeredByEngine,
        confirmedReversalAgainstPosition: input.confirmedReversalAgainstPosition,
        earlyReversalWarningAgainstPosition: input.earlyReversalWarningAgainstPosition,
        reversalRiskScore: input.reversalRiskScore,
        trendStrengthScore: input.trendStrengthScore,
        exhaustionProbabilityPct: input.exhaustionProbabilityPct,
        adx14: input.adx14,
        emaAligned: input.emaAligned,
        mtfAlignedCount: input.mtfAlignedCount,
        totalMtfCount: input.totalMtfCount,
        currentRoiPct: roi.currentRoiPct,
        momentumSlope: input.momentumSlope
    });

    const giveback = evaluateProfitGiveback({
        currentRoiPct: roi.currentRoiPct,
        currentNetPnlUsd: roi.netUnrealizedPnlUsd,
        currentTrendStrength: input.trendStrengthScore,
        previousMaxRoiPct: input.previousMaxRoiPct,
        previousMaxNetPnlUsd: input.previousMaxNetPnlUsd,
        previousPeakTrendStrength: input.previousPeakTrendStrength,
        reversalTier: reversal.tier,
        reversalRiskScore: input.reversalRiskScore,
        emaAligned: input.emaAligned,
        config: cfg
    });

    const prevPeak = input.previousPeakFavorablePrice && input.previousPeakFavorablePrice > 0
        ? input.previousPeakFavorablePrice
        : input.entryPrice;
    const peakFavorablePrice = isShort
        ? Math.min(prevPeak, input.markPrice, input.entryPrice)
        : Math.max(prevPeak, input.markPrice, input.entryPrice);

    const tpDecision = evaluateAdaptiveTp({
        side: input.side,
        entryPrice: input.entryPrice,
        markPrice: input.markPrice,
        currentExchangeTp: input.currentExchangeTp,
        baseTargetTp: input.baseTargetTp,
        atr14: input.atr14,
        trendStrengthScore: input.trendStrengthScore,
        emaAligned: input.emaAligned,
        hasStrongObstacleAhead: input.hasStrongObstacleAhead,
        reversal,
        rules: input.rules,
        config: cfg
    });

    const slDecision = evaluateAdaptiveSl({
        side: input.side,
        entryPrice: input.entryPrice,
        markPrice: input.markPrice,
        currentExchangeSl: input.currentExchangeSl,
        desiredInitialSl: input.desiredInitialSl,
        netBreakEvenPrice: input.netBreakEvenPrice,
        breakEvenAlreadyActive: input.breakEvenAlreadyActive,
        breakEvenTriggered: input.breakEvenTriggered,
        trailingMode: input.trailingMode,
        atr14: input.atr14,
        swingTrailingCandidate: input.swingTrailingCandidate,
        peakFavorablePrice,
        roi,
        giveback,
        reversal,
        trendStrengthScore: input.trendStrengthScore,
        emaAligned: input.emaAligned,
        isDataReliable: input.isDataReliable,
        rules: input.rules,
        config: cfg
    });

    const exitDecision = evaluateProgressiveExit({
        originalQty: input.originalQty,
        remainingQty: input.remainingQty,
        markPrice: input.markPrice,
        rules: input.rules,
        tp1Completed: input.tp1Completed,
        tp2Completed: input.tp2Completed,
        tp3Completed: input.tp3Completed,
        tp1Reached: input.tp1Reached,
        tp2Reached: input.tp2Reached,
        tp3Reached: input.tp3Reached,
        roi,
        giveback,
        reversal,
        trendStrengthScore: input.trendStrengthScore,
        hasStrongObstacleAhead: input.hasStrongObstacleAhead,
        configuredTp1Pct: input.configuredTp1Pct,
        configuredTp2Pct: input.configuredTp2Pct,
        configuredTp3Pct: input.configuredTp3Pct,
        configuredRunnerPct: input.configuredRunnerPct,
        config: cfg
    });

    // Data confidence score (penalizes stale data, unreliable fallback bars, missing sync)
    const ageMs = Math.max(0, input.nowMs - input.marketDataTimestampMs);
    const freshnessFactor = ageMs <= 60_000 ? 100 : (ageMs <= cfg.maxDataStalenessMs ? 75 : 20);
    const reliabilityBase = input.isDataReliable ? freshnessFactor : 15;
    const syncBonus = input.syncHealthy ? 0 : -40;
    const dataConfidenceScore = clampScore(reliabilityBase + syncBonus);

    // Profit protection score (measures how protected unrealized gains are right now)
    const slExists = input.currentExchangeSl !== null && input.currentExchangeSl > 0;
    const slScore = slExists ? (slDecision.profitLockActive ? 45 : (input.breakEvenAlreadyActive ? 35 : 20)) : 0;
    const tpScore = (input.tp1Completed ? 20 : 0) + (input.tp2Completed ? 10 : 0) + (input.currentExchangeTp ? 10 : 0);
    const givebackPenalty = giveback.isGivebackExceeded ? 25 : (giveback.givebackRatioPct >= 30 ? 10 : 0);
    const roiUrgency = roi.currentRoiPct >= 30 && !slDecision.profitLockActive ? 15 : 0;
    const profitProtectionScore = clampScore(slScore + tpScore + 15 - givebackPenalty - roiUrgency);

    const scores: SmartScores = {
        trendStrengthScore: clampScore(input.trendStrengthScore),
        reversalRiskScore: clampScore(input.reversalRiskScore),
        profitProtectionScore,
        dataConfidenceScore
    };

    // Determine single highest-priority safe recommendation
    let recommendedAction: SmartBrainDecision["recommendedAction"] = "NONE";
    let recommendedReason = "Holding position under active Smart Adaptive supervision.";
    let recommendedStopLoss: number | null = null;
    let recommendedTakeProfit: number | null = null;
    let recommendedCloseQty: number | null = null;
    let triggeredRoiCheckpoint: number | null = null;

    if (exitDecision.shouldExit && exitDecision.exitType === "FULL_EXIT") {
        recommendedAction = "CLOSE_REMAINING";
        recommendedCloseQty = exitDecision.requestedQty;
        recommendedReason = exitDecision.rationale;
    } else if (!slExists && slDecision.shouldUpdateExchangeSl && slDecision.targetSl !== null) {
        recommendedAction = "SET_INITIAL_SL";
        recommendedStopLoss = slDecision.targetSl;
        recommendedReason = slDecision.rationale;
    } else if (exitDecision.shouldExit && (exitDecision.exitType === "GIVEBACK_PARTIAL" || exitDecision.exitType === "REVERSAL_PARTIAL")) {
        recommendedAction = "REDUCE_POSITION";
        recommendedCloseQty = exitDecision.requestedQty;
        recommendedReason = exitDecision.rationale;
    } else if (exitDecision.shouldExit && exitDecision.exitType === "ROI_CHECKPOINT") {
        recommendedAction = input.tp1Completed ? (input.tp2Completed ? "PARTIAL_TP3" : "PARTIAL_TP2") : "PARTIAL_TP1";
        recommendedCloseQty = exitDecision.requestedQty;
        triggeredRoiCheckpoint = roi.newlyTriggeredCheckpoint;
        recommendedReason = exitDecision.rationale;
    } else if (slDecision.shouldUpdateExchangeSl && slDecision.slMode === "PROFIT_LOCK" && slDecision.targetSl !== null) {
        recommendedAction = "PROFIT_LOCK_SL";
        recommendedStopLoss = slDecision.targetSl;
        recommendedReason = slDecision.rationale;
    } else if (slDecision.shouldUpdateExchangeSl && slDecision.slMode === "BREAK_EVEN" && slDecision.targetSl !== null) {
        recommendedAction = "MOVE_BREAK_EVEN";
        recommendedStopLoss = slDecision.targetSl;
        recommendedReason = slDecision.rationale;
    } else if (exitDecision.shouldExit && (exitDecision.exitType === "TP1" || exitDecision.exitType === "TP2" || exitDecision.exitType === "TP3")) {
        recommendedAction = exitDecision.exitType === "TP1" ? "PARTIAL_TP1" : (exitDecision.exitType === "TP2" ? "PARTIAL_TP2" : "PARTIAL_TP3");
        recommendedCloseQty = exitDecision.requestedQty;
        recommendedReason = exitDecision.rationale;
    } else if (slDecision.shouldUpdateExchangeSl && slDecision.targetSl !== null) {
        recommendedAction = "UPDATE_TRAILING_SL";
        recommendedStopLoss = slDecision.targetSl;
        recommendedReason = slDecision.rationale;
    } else if (tpDecision.shouldUpdateExchangeTp && tpDecision.targetTp !== null) {
        recommendedAction = "UPDATE_TP";
        recommendedTakeProfit = tpDecision.targetTp;
        recommendedReason = tpDecision.rationale;
    }

    const derivedFailureReason = !slExists && !input.isDataReliable
        ? "UNPROTECTED_NO_RELIABLE_MARKET_DATA"
        : input.protectionFailureReason;

    const { state: nextState, reason: stateReason } = deriveNextSmartState({
        previousState: input.previousState,
        isClosed: input.isClosed,
        syncHealthy: input.syncHealthy,
        hasExchangeSl: slExists,
        isDataReliable: input.isDataReliable,
        protectionFailureReason: derivedFailureReason,
        tp1Completed: input.tp1Completed,
        breakEvenActive: input.breakEvenAlreadyActive,
        profitLockActive: slDecision.profitLockActive,
        roi,
        reversal,
        slDecision,
        exitDecision
    });

    const stateHistory = appendStateTransition({
        history: input.stateHistory,
        from: input.previousState,
        to: nextState,
        reason: stateReason,
        atMs: input.nowMs
    });

    return {
        nextState,
        previousState: input.previousState,
        stateHistory,
        scores,
        roi,
        giveback,
        reversal,
        tpDecision,
        slDecision,
        exitDecision,
        recommendedAction,
        recommendedReason,
        recommendedStopLoss,
        recommendedTakeProfit,
        recommendedCloseQty,
        triggeredRoiCheckpoint,
        protectionFailureReason: derivedFailureReason
    };
}
