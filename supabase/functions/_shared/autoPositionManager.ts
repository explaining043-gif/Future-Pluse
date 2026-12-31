/**
 * Unified Dual Exchange Full Auto Position Management Engine.
 *
 * Reuses existing FuturePlus `profitManagement.ts` math without replacing Adaptive Trend Intelligence.
 * Coordinates:
 *   1. Progressive Take Profit (default configurable 30% / 30% / 20% / 20% runner)
 *   2. Fee-, slippage-, and funding-aware Break-Even (LONG/SHORT directionally safe)
 *   3. Monotonic ATR/Swing/Hybrid trailing stops & profit-lock floor
 *   4. Adaptive Trend Intelligence + External Gemini AI advisory signals (advisory only!)
 *   5. Deterministic Execution Firewall + signed Binance/Bybit execution verification
 *   6. Clean OFF-switch halting (cancels unsubmitted queued actions, preserves exchange SL/TP)
 */

import { floorQtyToStep, roundPriceToTick } from "./cryptoSigning.ts";
import {
    evaluateExecutionFirewall,
    type AutomatedActionKind,
    type AutoManagementSettingsState
} from "./executionFirewall.ts";
import type {
    ExchangePosition,
    ExchangeSymbolRules,
    StopLossUpdateResult,
    TakeProfitUpdateResult,
    VerifiedOrderResult
} from "./exchangeTypes.ts";
import type { ExternalAiStructuredDecision } from "./externalAiAnalyst/contracts.ts";
import type { PendingPositionEvent, TrackedPositionRecord } from "./positionTracker.ts";
import { buildAutoPositionNotificationCopy, normalizeClosedPercent } from "./autoPositionNotifications.ts";
import {
    calculateFeeAwareBreakEvenPrice,
    calculatePositionProfit,
    classifyReversalExitTier,
    evaluateAdaptiveRunnerParity,
    evaluateAdaptiveTp1Parity,
    evaluateMonotonicTrailingStop,
    ProfitPositionSide,
    ReversalExitTier
} from "./profitManagement.ts";
import { evaluateSmartPositionBrain } from "./smartAdaptive/smartPositionBrain.ts";
import type { SmartBrainDecision, SmartPositionState, SmartScores } from "./smartAdaptive/types.ts";

export type PositionLifecycleStage =
    | "STAGE_A_INITIAL"
    | "STAGE_B_EARLY_MOVEMENT"
    | "STAGE_C_TP1_REACHED"
    | "STAGE_D_STRONG_CONTINUATION"
    | "STAGE_E_EXHAUSTION_WARNING"
    | "STAGE_F_REVERSAL_DETECTED"
    | "STAGE_G_COMPLETE";

export type SmartAiDecisionKind =
    | "HOLD"
    | "PARTIAL_TP"
    | "MOVE_TO_BREAKEVEN"
    | "UPDATE_TRAILING_SL"
    | "UPDATE_TP"
    | "REDUCE_POSITION"
    | "CLOSE_POSITION";

export interface SmartAiAdvisory {
    decision: SmartAiDecisionKind;
    confidencePct: number;
    recommendedStopLossPrice: number | null;
    recommendedTakeProfitPrice: number | null;
    recommendedPartialClosePct: number | null;
    rationale: string;
}

export interface ProgressiveTpAllocationPlan {
    tp1Qty: number;
    tp2Qty: number;
    tp3Qty: number;
    runnerQty: number;
    tp1Pct: number;
    tp2Pct: number;
    tp3Pct: number;
    runnerPct: number;
}

/**
 * Computes progressive TP quantities against `originalAuthorizedQty`, while strictly
 * capping every single executable quantity at `confirmedRemainingQty` and flooring to `qtyStep`.
 */
export function calculateProgressiveTpPlan(params: {
    originalAuthorizedQty: number;
    confirmedRemainingQty: number;
    rules: ExchangeSymbolRules;
    tp1Pct?: number;
    tp2Pct?: number;
    tp3Pct?: number;
    runnerPct?: number;
}): ProgressiveTpAllocationPlan {
    const raw1 = Math.max(0, params.tp1Pct ?? 30);
    const raw2 = Math.max(0, params.tp2Pct ?? 30);
    const raw3 = Math.max(0, params.tp3Pct ?? 20);
    const rawR = Math.max(0, params.runnerPct ?? 20);
    const total = raw1 + raw2 + raw3 + rawR;
    const scale = total > 100 ? 100 / total : 1;
    const tp1Pct = raw1 * scale;
    const tp2Pct = raw2 * scale;
    const tp3Pct = raw3 * scale;
    const runnerPct = rawR * scale;

    const orig = Math.max(0, params.originalAuthorizedQty);
    const rem = Math.max(0, params.confirmedRemainingQty);

    const tp1Qty = floorQtyToStep(Math.min(orig * (tp1Pct / 100), rem), params.rules.qtyStep);
    const tp2Qty = floorQtyToStep(Math.min(orig * (tp2Pct / 100), rem), params.rules.qtyStep);
    const tp3Qty = floorQtyToStep(Math.min(orig * (tp3Pct / 100), rem), params.rules.qtyStep);
    const runnerQty = floorQtyToStep(Math.min(orig * (runnerPct / 100), rem), params.rules.qtyStep);

    return { tp1Qty, tp2Qty, tp3Qty, runnerQty, tp1Pct, tp2Pct, tp3Pct, runnerPct };
}

export interface PositionMarketSignals {
    atr14: number;
    adx14: number;
    emaAligned: boolean;
    trendStrengthScore: number;
    reversalRiskScore: number;
    confirmedReversalAgainstPosition: boolean;
    earlyReversalWarningAgainstPosition: boolean;
    invalidationTriggeredByEngine: boolean;
    structuralInvalidationPrice: number | null;
    swingTrailingCandidate: number | null;
    hasStrongObstacleAhead: boolean;
    mtfAlignedCount: number;
    totalMtfCount: number;
    fundingRatePer8hPct: number;
    marketDataTimestampMs: number;
    tp1TargetPrice: number | null;
    tp2TargetPrice: number | null;
    tp3TargetPrice: number | null;
    recommendedInitialSl?: number | null;
    recommendedExchangeTp?: number | null;
    trendBias?: "BULLISH" | "BEARISH" | "RANGE";
    isDataReliable?: boolean;
    volatilityExpanding?: boolean;
    momentumSlope?: number;
    exhaustionProbabilityPct?: number;
    remainingMoveScore?: number;
    aiDecision: ExternalAiStructuredDecision | null;
    smartAiAdvisory?: SmartAiAdvisory | null;
}

export interface ProposedManagementAction {
    actionKind: AutomatedActionKind;
    idempotencyKey: string;
    reason: string;
    requestedQty?: number;
    proposedStopLoss?: number;
    proposedTakeProfit?: number;
    source: "ADAPTIVE_ENGINE" | "ADAPTIVE_PLUS_AI";
    smartPlanVersion?: number;
    lifecycleStage?: PositionLifecycleStage;
}

export interface ComputedPositionPlan {
    slTarget: number | null;
    tp1Target: number | null;
    tp2Target: number | null;
    tp3Target: number | null;
    exchangeTpTarget: number | null;
    trendBias: "BULLISH" | "BEARISH" | "RANGE";
    trendStrength: number;
    reversalRisk: number;
    smartPlanVersion: number;
    lifecycleStage: PositionLifecycleStage;
    profitLockFloorSl: number | null;
    peakFavorablePrice: number;
    adaptiveTp1Pct: number;
    smartSlSource: string;
    smartTpSource: string;
}

export interface EvaluationCycleOutput {
    proposedAction: ProposedManagementAction | null;
    netBreakEvenPrice: number;
    currentRMultiple: number;
    netRoePct: number;
    reversalTier: ReversalExitTier;
    runnerState: string;
    haltedReason: string | null;
    lifecycleStage: PositionLifecycleStage;
    plan: ComputedPositionPlan;
    smartDecision?: SmartBrainDecision;
    smartState?: SmartPositionState;
    scores?: SmartScores;
    protectionFailureReason?: string | null;
    triggeredRoiCheckpoint?: number | null;
}

/**
 * Pure deterministic evaluator deciding at most ONE highest-priority safe management action per cycle.
 * Returns `proposedAction: null` when Auto Management is OFF, Emergency Stop is ON, or no action is warranted.
 */
export function evaluatePositionManagementCycle(params: {
    record: TrackedPositionRecord;
    livePosition: ExchangePosition;
    settings: AutoManagementSettingsState;
    rules: ExchangeSymbolRules;
    signals: PositionMarketSignals;
    nowMs: number;
}): EvaluationCycleOutput {
    const { record, livePosition, settings, rules, signals, nowMs } = params;
    const isShort = record.side === "SHORT";
    const profitSide = isShort ? ProfitPositionSide.SHORT : ProfitPositionSide.LONG;

    // Never shrink initialRiskPerUnit when SL has moved to Break-Even or into profit (prevents fake 5R-10R spikes triggering TP2/TP3 early!)
    const slOnLossSideOfEntry = livePosition.stopLoss !== null && livePosition.stopLoss > 0 && (
        isShort ? livePosition.stopLoss > livePosition.entryPrice : livePosition.stopLoss < livePosition.entryPrice
    );
    const initialRiskPerUnit = (!record.breakEvenActivated && slOnLossSideOfEntry && livePosition.stopLoss !== null)
        ? Math.max(Math.abs(livePosition.entryPrice - livePosition.stopLoss), livePosition.entryPrice * 0.004)
        : Math.max(signals.atr14 * 1.5, livePosition.entryPrice * 0.015);

    const profit = calculatePositionProfit({
        side: profitSide,
        currentQuantity: livePosition.quantity,
        weightedEntryPrice: livePosition.entryPrice,
        referencePrice: livePosition.markPrice,
        leverage: livePosition.leverage,
        initialRiskPerUnit,
        accumulatedRealizedPnlUsd: record.realizedPnlUsd,
        openedAtMillis: record.openedAtMs,
        nowMillis: nowMs,
        fundingRatePer8hPct: signals.fundingRatePer8hPct
    });

    const elapsedFundingIntervals = nowMs > record.openedAtMs && record.openedAtMs > 0
        ? Math.min(90, Math.floor((nowMs - record.openedAtMs) / (8 * 60 * 60 * 1000)))
        : 0;

    const be = calculateFeeAwareBreakEvenPrice({
        side: profitSide,
        rawEntryPrice: livePosition.entryPrice,
        referencePrice: livePosition.markPrice,
        currentRMultiple: profit.currentRMultiple,
        netRoePct: profit.netRoePct,
        currentExchangeSl: livePosition.stopLoss,
        fundingRatePer8hPct: signals.fundingRatePer8hPct,
        elapsedFundingIntervals,
        breakEvenTriggerR: settings.breakEvenTriggerR
    });

    const reversalTier = classifyReversalExitTier({
        side: profitSide,
        currentPrice: livePosition.markPrice,
        structuralInvalidationPrice: signals.structuralInvalidationPrice,
        invalidationTriggeredByEngine: signals.invalidationTriggeredByEngine,
        confirmedReversalAgainstPosition: signals.confirmedReversalAgainstPosition,
        earlyReversalWarningAgainstPosition: signals.earlyReversalWarningAgainstPosition,
        reversalRiskScore: signals.reversalRiskScore,
        momentumWeakening: signals.adx14 < 20 || !signals.emaAligned,
        hasStructuralOrMultiFactorConfirmation: signals.confirmedReversalAgainstPosition || signals.invalidationTriggeredByEngine
    });

    const runner = evaluateAdaptiveRunnerParity({
        tp1Completed: record.tp1Completed,
        currentRoiPct: profit.netRoePct,
        trendStrengthScore: signals.trendStrengthScore,
        adx14: signals.adx14,
        emaAligned: signals.emaAligned,
        mtfAlignedCount: signals.mtfAlignedCount,
        totalMtfCount: signals.totalMtfCount,
        reversalTier,
        reversalRiskScore: signals.reversalRiskScore,
        hasStrongObstacleAhead: signals.hasStrongObstacleAhead
    });

    const computedTrendBias: "BULLISH" | "BEARISH" | "RANGE" =
        signals.trendBias ?? (signals.emaAligned ? (isShort ? "BEARISH" : "BULLISH") : "RANGE");

    const fallbackSl = isShort
        ? Math.max(livePosition.markPrice + signals.atr14 * 1.4, livePosition.entryPrice + initialRiskPerUnit)
        : Math.max(livePosition.entryPrice * 0.5, Math.min(livePosition.markPrice - signals.atr14 * 1.4, livePosition.entryPrice - initialRiskPerUnit));
    const desiredInitialSl = roundPriceToTick(
        signals.recommendedInitialSl !== undefined && signals.recommendedInitialSl !== null && signals.recommendedInitialSl > 0
            ? signals.recommendedInitialSl
            : fallbackSl,
        rules.tickSize,
        isShort ? "CEIL" : "FLOOR"
    );

    const tp1PlanTarget = signals.tp1TargetPrice !== null && signals.tp1TargetPrice > 0
        ? roundPriceToTick(signals.tp1TargetPrice, rules.tickSize, isShort ? "CEIL" : "FLOOR")
        : roundPriceToTick(
            Math.max(livePosition.entryPrice * 0.05, isShort ? livePosition.entryPrice - initialRiskPerUnit * 1.25 : livePosition.entryPrice + initialRiskPerUnit * 1.25),
            rules.tickSize,
            isShort ? "CEIL" : "FLOOR"
        );
    const tp2PlanTarget = signals.tp2TargetPrice !== null && signals.tp2TargetPrice > 0
        ? roundPriceToTick(signals.tp2TargetPrice, rules.tickSize, isShort ? "CEIL" : "FLOOR")
        : roundPriceToTick(
            Math.max(livePosition.entryPrice * 0.05, isShort ? livePosition.entryPrice - initialRiskPerUnit * 2.25 : livePosition.entryPrice + initialRiskPerUnit * 2.25),
            rules.tickSize,
            isShort ? "CEIL" : "FLOOR"
        );
    const tp3PlanTarget = signals.tp3TargetPrice !== null && signals.tp3TargetPrice > 0
        ? roundPriceToTick(signals.tp3TargetPrice, rules.tickSize, isShort ? "CEIL" : "FLOOR")
        : roundPriceToTick(
            Math.max(livePosition.entryPrice * 0.05, isShort ? livePosition.entryPrice - initialRiskPerUnit * 3.25 : livePosition.entryPrice + initialRiskPerUnit * 3.25),
            rules.tickSize,
            isShort ? "CEIL" : "FLOOR"
        );

    const minTpGap = Math.max(rules.tickSize * 3, signals.atr14 * 0.3, livePosition.markPrice * 0.002);
    const nextUnfilledTarget = !record.tp1Completed
        ? tp1PlanTarget
        : (!record.tp2Completed ? tp2PlanTarget : tp3PlanTarget);
    const activeTpCandidate =
        signals.recommendedExchangeTp !== undefined && signals.recommendedExchangeTp !== null && signals.recommendedExchangeTp > 0
            ? roundPriceToTick(signals.recommendedExchangeTp, rules.tickSize, isShort ? "CEIL" : "FLOOR")
            : nextUnfilledTarget;
    const desiredExchangeTp = (isShort ? activeTpCandidate < livePosition.markPrice - minTpGap : activeTpCandidate > livePosition.markPrice + minTpGap)
        ? activeTpCandidate
        : roundPriceToTick(
            Math.max(
                livePosition.markPrice * 0.05,
                isShort ? livePosition.markPrice - Math.max(minTpGap * 1.5, initialRiskPerUnit) : livePosition.markPrice + Math.max(minTpGap * 1.5, initialRiskPerUnit)
            ),
            rules.tickSize,
            isShort ? "CEIL" : "FLOOR"
        );

    // Peak favorable price tracking (highest for LONG, lowest for SHORT)
    const existingPeak = record.peakFavorablePrice && record.peakFavorablePrice > 0
        ? record.peakFavorablePrice
        : livePosition.entryPrice;
    const peakFavorablePrice = isShort
        ? Math.min(existingPeak, livePosition.markPrice, livePosition.entryPrice)
        : Math.max(existingPeak, livePosition.markPrice, livePosition.entryPrice);
    const peakFavorableMove = Math.max(0, isShort ? (livePosition.entryPrice - peakFavorablePrice) : (peakFavorablePrice - livePosition.entryPrice));
    const peakRMultiple = initialRiskPerUnit > 0 ? peakFavorableMove / initialRiskPerUnit : 0;

    // Smart Stage A–G lifecycle classification
    const exhaustionProb = signals.exhaustionProbabilityPct ?? signals.reversalRiskScore;
    const lifecycleStage: PositionLifecycleStage =
        record.lifecycleStatus === "CLOSED" || livePosition.quantity <= 0
            ? "STAGE_G_COMPLETE"
            : (reversalTier === ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED ||
                reversalTier === ReversalExitTier.REVERSAL_CONFIRMED)
                ? "STAGE_F_REVERSAL_DETECTED"
                : (reversalTier === ReversalExitTier.EARLY_REVERSAL_WARNING || exhaustionProb >= 62)
                    ? "STAGE_E_EXHAUSTION_WARNING"
                    : (record.tp1Completed && signals.trendStrengthScore >= 68 && signals.emaAligned && signals.reversalRiskScore < 35)
                        ? "STAGE_D_STRONG_CONTINUATION"
                        : (record.tp1Completed || profit.currentRMultiple >= 1.25)
                            ? "STAGE_C_TP1_REACHED"
                            : (profit.currentRMultiple >= 0.45)
                                ? "STAGE_B_EARLY_MOVEMENT"
                                : "STAGE_A_INITIAL";

    // Adaptive Profit-Lock Floor based on peak favorable excursion
    let profitLockFloorSl: number | null = null;
    if (peakFavorableMove > 0 && (record.tp1Completed || peakRMultiple >= 1.4)) {
        const lockRatio =
            lifecycleStage === "STAGE_E_EXHAUSTION_WARNING" || lifecycleStage === "STAGE_F_REVERSAL_DETECTED"
                ? 0.72
                : (signals.trendStrengthScore >= 72 && signals.emaAligned ? 0.38 : 0.55);
        const rawFloor = isShort
            ? livePosition.entryPrice - peakFavorableMove * lockRatio
            : livePosition.entryPrice + peakFavorableMove * lockRatio;
        const safeSide = isShort
            ? rawFloor > livePosition.markPrice + rules.tickSize * 2
            : rawFloor < livePosition.markPrice - rules.tickSize * 2;
        if (safeSide) {
            profitLockFloorSl = roundPriceToTick(rawFloor, rules.tickSize, isShort ? "CEIL" : "FLOOR");
        }
    }

    // Compute best validated Smart SL candidate (ATR + Swing + Profit Lock + AI advisory)
    const atrTrailMult =
        lifecycleStage === "STAGE_E_EXHAUSTION_WARNING" || signals.reversalRiskScore >= 50 || !signals.emaAligned
            ? 1.05
            : (signals.trendStrengthScore >= 72 ? 1.85 : 1.5);
    const atrTrailCandidate = isShort
        ? livePosition.markPrice + signals.atr14 * atrTrailMult
        : livePosition.markPrice - signals.atr14 * atrTrailMult;
    const preCandidates: number[] = [];
    if (settings.trailingMode === "ATR" || settings.trailingMode === "HYBRID") {
        preCandidates.push(atrTrailCandidate);
    }
    if ((settings.trailingMode === "SWING" || settings.trailingMode === "HYBRID") &&
        signals.swingTrailingCandidate !== null && signals.swingTrailingCandidate > 0) {
        preCandidates.push(signals.swingTrailingCandidate);
    }
    if (profitLockFloorSl !== null) {
        preCandidates.push(profitLockFloorSl);
    }
    const ai = signals.aiDecision;
    const smartAi = signals.smartAiAdvisory ?? null;
    if (ai?.action === "UPDATE_TRAILING_STOP" && ai.recommendedStopLossPrice !== null) {
        preCandidates.push(ai.recommendedStopLossPrice);
    }
    if (smartAi?.decision === "UPDATE_TRAILING_SL" && smartAi.recommendedStopLossPrice !== null && smartAi.confidencePct >= 55) {
        preCandidates.push(smartAi.recommendedStopLossPrice);
    }
    const preTrailing = evaluateMonotonicTrailingStop({
        side: profitSide,
        currentPrice: livePosition.markPrice,
        atr14: signals.atr14,
        currentExchangeSl: livePosition.stopLoss,
        lastSuggestedSl: record.trailingStopPrice,
        candidateStops: preCandidates
    });

    // Expose validated Smart SL target (tighter than old exchange SL when eligible, never loosening)
    const smartSlCandidate = (() => {
        if (livePosition.stopLoss === null || livePosition.stopLoss <= 0) {
            return desiredInitialSl;
        }
        if ((record.breakEvenActivated || profit.currentRMultiple >= 1.25 || (profit.currentRMultiple >= 0.75 && signals.reversalRiskScore >= 45)) &&
            preTrailing.newSuggestedSl !== null && preTrailing.shouldTightenExchangeSl) {
            return roundPriceToTick(preTrailing.newSuggestedSl, rules.tickSize, isShort ? "CEIL" : "FLOOR");
        }
        if (!record.breakEvenActivated && (be.isTriggered || (record.tp1Completed && !be.isAlreadyProtectedAtBreakEven))) {
            const roundedBe = roundPriceToTick(be.netBreakEvenPrice, rules.tickSize, isShort ? "FLOOR" : "CEIL");
            const onSafeSide = isShort ? livePosition.markPrice < roundedBe : livePosition.markPrice > roundedBe;
            if (onSafeSide) return roundedBe;
        }
        return livePosition.stopLoss;
    })();

    // Adaptive TP1 percentage & eligibility (never fixed universal % in all conditions)
    const adaptiveTp1 = evaluateAdaptiveTp1Parity({
        positionQty: livePosition.quantity,
        minOrderQty: rules.minQty,
        qtyStep: rules.qtyStep,
        tp1Completed: record.tp1Completed,
        tp1Reached: (isShort ? livePosition.markPrice <= tp1PlanTarget : livePosition.markPrice >= tp1PlanTarget) || profit.currentRMultiple >= 1.25,
        trendStrengthScore: signals.trendStrengthScore,
        reversalRiskScore: signals.reversalRiskScore,
        hasStrongStructuralObstacleAhead: signals.hasStrongObstacleAhead,
        volatilityExpanding: signals.volatilityExpanding ?? signals.adx14 >= 22,
        momentumStrong: (signals.momentumSlope ?? 0) >= 0 && signals.emaAligned,
        matureOrExhaustedStage: lifecycleStage === "STAGE_E_EXHAUSTION_WARNING" || exhaustionProb >= 60,
        momentumFading: (signals.momentumSlope ?? 0) < -3 || !signals.emaAligned
    });

    // Honor Smart AI TP proposal only if on profitable side of markPrice
    const aiTpValid = smartAi?.decision === "UPDATE_TP" &&
        smartAi.recommendedTakeProfitPrice !== null &&
        smartAi.confidencePct >= 60 &&
        (isShort
            ? smartAi.recommendedTakeProfitPrice < livePosition.markPrice - minTpGap
            : smartAi.recommendedTakeProfitPrice > livePosition.markPrice + minTpGap);
    const effectiveExchangeTp = aiTpValid
        ? roundPriceToTick(smartAi!.recommendedTakeProfitPrice!, rules.tickSize, isShort ? "CEIL" : "FLOOR")
        : desiredExchangeTp;

    const currentPlanVersion = record.smartPlanVersion ?? 0;
    const nextPlanVersion = currentPlanVersion + 1;
    const smartSlSource = livePosition.stopLoss === null || livePosition.stopLoss <= 0
        ? "INITIAL_PROTECTIVE_ATR"
        : (profitLockFloorSl !== null && Math.abs(smartSlCandidate - profitLockFloorSl) <= rules.tickSize * 2
            ? "PEAK_PROFIT_LOCK_FLOOR"
            : (smartAi?.decision === "UPDATE_TRAILING_SL" ? "SMART_AI_PLUS_QUANT" : `${settings.trailingMode}_TREND_ADAPTIVE`));
    const smartTpSource = aiTpValid
        ? "SMART_AI_PLUS_QUANT"
        : (lifecycleStage === "STAGE_D_STRONG_CONTINUATION"
            ? "TREND_EXPANSION_FIB"
            : (lifecycleStage === "STAGE_E_EXHAUSTION_WARNING" ? "EXHAUSTION_TIGHTENED" : "ADAPTIVE_QUANT_SR"));

    // Run unified SmartPositionBrain for ROI checkpoints (+20/+30/+50/+100/+150%), giveback, 5-tier reversal, Profit Lock & 4 scores
    const smartDecision = evaluateSmartPositionBrain({
        side: record.side,
        entryPrice: livePosition.entryPrice,
        markPrice: livePosition.markPrice,
        originalQty: record.originalAuthorizedQty,
        remainingQty: livePosition.quantity,
        leverage: livePosition.leverage,
        exchangeUnrealizedPnlUsd: livePosition.unrealizedPnlUsd,
        currentExchangeSl: livePosition.stopLoss,
        currentExchangeTp: livePosition.takeProfit,
        desiredInitialSl: signals.isDataReliable === false ? null : desiredInitialSl,
        baseTargetTp: effectiveExchangeTp,
        netBreakEvenPrice: be.netBreakEvenPrice,
        breakEvenAlreadyActive: record.breakEvenActivated,
        breakEvenTriggered: be.isTriggered,
        trailingMode: settings.trailingMode,
        swingTrailingCandidate: signals.swingTrailingCandidate,
        tp1Completed: record.tp1Completed,
        tp2Completed: record.tp2Completed,
        tp3Completed: record.tp3Completed,
        tp1Reached: (isShort ? livePosition.markPrice <= tp1PlanTarget : livePosition.markPrice >= tp1PlanTarget) || profit.currentRMultiple >= 1.25,
        tp2Reached: (isShort ? livePosition.markPrice <= tp2PlanTarget : livePosition.markPrice >= tp2PlanTarget) || profit.currentRMultiple >= 2.25,
        tp3Reached: (isShort ? livePosition.markPrice <= tp3PlanTarget : livePosition.markPrice >= tp3PlanTarget) || profit.currentRMultiple >= 3.25,
        atr14: signals.atr14,
        adx14: signals.adx14,
        emaAligned: signals.emaAligned,
        trendStrengthScore: signals.trendStrengthScore,
        reversalRiskScore: signals.reversalRiskScore,
        exhaustionProbabilityPct: exhaustionProb,
        momentumSlope: signals.momentumSlope ?? 0,
        mtfAlignedCount: signals.mtfAlignedCount,
        totalMtfCount: signals.totalMtfCount,
        hasStrongObstacleAhead: signals.hasStrongObstacleAhead,
        structuralInvalidationPrice: signals.structuralInvalidationPrice,
        invalidationTriggeredByEngine: signals.invalidationTriggeredByEngine,
        confirmedReversalAgainstPosition: signals.confirmedReversalAgainstPosition,
        earlyReversalWarningAgainstPosition: signals.earlyReversalWarningAgainstPosition,
        fundingRatePer8hPct: signals.fundingRatePer8hPct,
        marketDataTimestampMs: signals.marketDataTimestampMs,
        isDataReliable: signals.isDataReliable !== false,
        syncHealthy: record.syncStatus === "VERIFIED",
        isClosed: record.lifecycleStatus === "CLOSED" || livePosition.quantity <= 0,
        openedAtMs: record.openedAtMs,
        nowMs,
        previousPeakFavorablePrice: record.peakFavorablePrice ?? null,
        previousMaxRoiPct: record.maxAchievedRoiPct ?? null,
        previousMaxNetPnlUsd: record.maxAchievedNetPnlUsd ?? null,
        previousPeakTrendStrength: record.peakTrendStrength ?? null,
        previousState: (record.smartState as SmartPositionState) || "POSITION_DETECTED",
        stateHistory: (record.smartStateHistory ?? []) as SmartBrainDecision["stateHistory"],
        bookedRoiCheckpoints: record.bookedRoiCheckpoints ?? [],
        protectionFailureReason: record.protectionFailureReason ?? null,
        rules,
        configuredTp1Pct: settings.tp1Pct,
        configuredTp2Pct: settings.tp2Pct,
        configuredTp3Pct: settings.tp3Pct,
        configuredRunnerPct: settings.runnerPct
    });

    const plan: ComputedPositionPlan = {
        slTarget: smartSlCandidate,
        tp1Target: tp1PlanTarget,
        tp2Target: tp2PlanTarget,
        tp3Target: tp3PlanTarget,
        exchangeTpTarget: effectiveExchangeTp,
        trendBias: computedTrendBias,
        trendStrength: smartDecision.scores.trendStrengthScore,
        reversalRisk: smartDecision.scores.reversalRiskScore,
        smartPlanVersion: currentPlanVersion,
        lifecycleStage,
        profitLockFloorSl,
        peakFavorablePrice,
        adaptiveTp1Pct: adaptiveTp1.recommendedClosePct || settings.tp1Pct,
        smartSlSource,
        smartTpSource
    };

    const smartMeta = {
        smartDecision,
        smartState: smartDecision.nextState,
        scores: smartDecision.scores,
        protectionFailureReason: smartDecision.protectionFailureReason,
        triggeredRoiCheckpoint: smartDecision.triggeredRoiCheckpoint
    };

    // Strict OFF-switch & safety halt check (never creates new queued orders)
    if (settings.emergencyStop || settings.automationPauseLock) {
        return {
            proposedAction: null,
            netBreakEvenPrice: be.netBreakEvenPrice,
            currentRMultiple: profit.currentRMultiple,
            netRoePct: profit.netRoePct,
            reversalTier,
            runnerState: runner.runnerState,
            haltedReason: settings.emergencyStop ? "EMERGENCY_STOP_ACTIVE" : "AUTOMATION_PAUSE_LOCK",
            lifecycleStage,
            plan,
            ...smartMeta
        };
    }
    if (!settings.globalEnabled || !record.autoManageEnabled ||
        (record.exchange === "BINANCE" && !settings.binanceEnabled) ||
        (record.exchange === "BYBIT" && !settings.bybitEnabled)) {
        return {
            proposedAction: null,
            netBreakEvenPrice: be.netBreakEvenPrice,
            currentRMultiple: profit.currentRMultiple,
            netRoePct: profit.netRoePct,
            reversalTier,
            runnerState: runner.runnerState,
            haltedReason: "AUTO_MANAGEMENT_OFF",
            lifecycleStage,
            plan,
            ...smartMeta
        };
    }

    // Hold safely when exchange-specific market data is unreliable (NEVER fabricate initial SL from synthetic candles!)
    if (signals.isDataReliable === false) {
        const hasSl = livePosition.stopLoss !== null && livePosition.stopLoss > 0;
        return {
            proposedAction: null,
            netBreakEvenPrice: be.netBreakEvenPrice,
            currentRMultiple: profit.currentRMultiple,
            netRoePct: profit.netRoePct,
            reversalTier,
            runnerState: runner.runnerState,
            haltedReason: hasSl ? "DATA_UNAVAILABLE_SAFE_HOLD" : "DATA_UNAVAILABLE_UNPROTECTED",
            lifecycleStage,
            plan,
            ...smartMeta,
            smartState: hasSl ? smartDecision.nextState : "PROTECTION_FAILURE",
            protectionFailureReason: hasSl ? smartDecision.protectionFailureReason : "UNPROTECTED_NO_RELIABLE_MARKET_DATA"
        };
    }
    const tpPlan = calculateProgressiveTpPlan({
        originalAuthorizedQty: record.originalAuthorizedQty,
        confirmedRemainingQty: livePosition.quantity,
        rules,
        tp1Pct: settings.tp1Pct,
        tp2Pct: settings.tp2Pct,
        tp3Pct: settings.tp3Pct,
        runnerPct: settings.runnerPct
    });

    const targetReached = (targetPrice: number | null): boolean =>
        targetPrice !== null && targetPrice > 0 && (isShort ? livePosition.markPrice <= targetPrice : livePosition.markPrice >= targetPrice);

    // Priority 1: Confirmed thesis invalidation or structural reversal exit (never AI alone)
    if (runner.recommendedExitFull || reversalTier === ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED) {
        return {
            proposedAction: {
                actionKind: "CLOSE_REMAINING",
                idempotencyKey: `CLOSE_${record.positionKey}_${record.openedAtMs}`,
                reason: reversalTier === ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED
                    ? "Original trade thesis invalidated — confirmed reduce-only exit"
                    : "Confirmed structural reversal — closing remaining position",
                requestedQty: floorQtyToStep(livePosition.quantity, rules.qtyStep),
                source: (ai?.action === "CLOSE_REMAINING_POSITION" || smartAi?.decision === "CLOSE_POSITION") ? "ADAPTIVE_PLUS_AI" : "ADAPTIVE_ENGINE",
                smartPlanVersion: nextPlanVersion,
                lifecycleStage
            },
            netBreakEvenPrice: be.netBreakEvenPrice,
            currentRMultiple: profit.currentRMultiple,
            netRoePct: profit.netRoePct,
            reversalTier,
            runnerState: runner.runnerState,
            haltedReason: null,
            lifecycleStage,
            plan: { ...plan, smartPlanVersion: nextPlanVersion }
        };
    }

    // Priority 2: Automatic Initial Protective Stop-Loss when naked position has no SL on exchange
    if (livePosition.stopLoss === null || livePosition.stopLoss <= 0) {
        const minSafeSlGap = Math.max(rules.tickSize * 3, signals.atr14 * 0.45, livePosition.markPrice * 0.003);
        const slSafeSide = isShort
            ? desiredInitialSl >= livePosition.markPrice + minSafeSlGap
            : desiredInitialSl <= livePosition.markPrice - minSafeSlGap;
        const safeInitialSl = slSafeSide
            ? desiredInitialSl
            : roundPriceToTick(
                isShort
                    ? livePosition.markPrice + Math.max(minSafeSlGap, signals.atr14 * 1.4)
                    : Math.max(livePosition.markPrice * 0.5, livePosition.markPrice - Math.max(minSafeSlGap, signals.atr14 * 1.4)),
                rules.tickSize,
                isShort ? "CEIL" : "FLOOR"
            );
        return {
            proposedAction: {
                actionKind: "SET_INITIAL_SL",
                idempotencyKey: `INITSL_${record.positionKey}_${record.openedAtMs}`,
                reason: `Auto protective SL calculated from ${computedTrendBias} trend (ATR ${signals.atr14.toPrecision(4)})`,
                proposedStopLoss: safeInitialSl,
                source: "ADAPTIVE_ENGINE",
                smartPlanVersion: nextPlanVersion,
                lifecycleStage
            },
            netBreakEvenPrice: be.netBreakEvenPrice,
            currentRMultiple: profit.currentRMultiple,
            netRoePct: profit.netRoePct,
            reversalTier,
            runnerState: runner.runnerState,
            haltedReason: null,
            lifecycleStage,
            plan: { ...plan, slTarget: safeInitialSl, smartPlanVersion: nextPlanVersion }
        };
    }

    // Priority 3: Fee-aware Break-Even immediately after CONFIRMED TP1 fill (never on price touch alone!)
    if (record.tp1Completed && !record.breakEvenActivated && !be.isAlreadyProtectedAtBreakEven) {
        const roundedBe = roundPriceToTick(be.netBreakEvenPrice, rules.tickSize, isShort ? "FLOOR" : "CEIL");
        const onSafeSide = isShort ? livePosition.markPrice < roundedBe : livePosition.markPrice > roundedBe;
        if (onSafeSide) {
            return {
                proposedAction: {
                    actionKind: "MOVE_BREAK_EVEN",
                    idempotencyKey: `BE_${record.positionKey}_${record.openedAtMs}`,
                    reason: `Fee-aware break-even after confirmed TP1 (covers ${be.totalCostPct.toFixed(3)}% round-trip friction)`,
                    proposedStopLoss: roundedBe,
                    source: (ai?.action === "MOVE_STOP_LOSS_TO_BREAK_EVEN" || smartAi?.decision === "MOVE_TO_BREAKEVEN") ? "ADAPTIVE_PLUS_AI" : "ADAPTIVE_ENGINE",
                    smartPlanVersion: nextPlanVersion,
                    lifecycleStage
                },
                netBreakEvenPrice: roundedBe,
                currentRMultiple: profit.currentRMultiple,
                netRoePct: profit.netRoePct,
                reversalTier,
                runnerState: runner.runnerState,
                haltedReason: null,
                lifecycleStage,
                plan: { ...plan, slTarget: roundedBe, smartPlanVersion: nextPlanVersion }
            };
        }
    }

    // Priority 4: Adaptive Progressive Take Profit (TP1 -> TP2 -> TP3), dynamic sizing bounded by exchange rules
    const tp1Hit = targetReached(tp1PlanTarget) || profit.currentRMultiple >= 1.25;
    if (!record.tp1Completed && tp1Hit) {
        const canHoldForStrongExpansion =
            adaptiveTp1.decision === "HOLD_FOR_EXPANSION" &&
            profit.currentRMultiple < 2.1 &&
            smartDecision.roi.currentRoiPct < 30 &&
            !smartDecision.giveback.isGivebackExceeded &&
            signals.reversalRiskScore < 28 &&
            !signals.hasStrongObstacleAhead;
        if (!canHoldForStrongExpansion) {
            const dynamicQty = adaptiveTp1.adjustedQty >= rules.minQty
                ? adaptiveTp1.adjustedQty
                : tpPlan.tp1Qty;
            const safeDynamicQty = floorQtyToStep(Math.min(dynamicQty, livePosition.quantity), rules.qtyStep);
            const notionalOk = rules.minNotionalUsd <= 0 || safeDynamicQty * livePosition.markPrice >= rules.minNotionalUsd;
            const pctLabel = Math.round((safeDynamicQty / Math.max(record.originalAuthorizedQty, livePosition.quantity)) * 100);
            if (safeDynamicQty >= rules.minQty && notionalOk && !adaptiveTp1.tooSmallToSplit) {
                return {
                    proposedAction: {
                        actionKind: "PARTIAL_TP1",
                        idempotencyKey: `TP1_${record.positionKey}_${record.openedAtMs}`,
                        reason: `Adaptive TP1 (${pctLabel}%) booked at ${livePosition.markPrice} (${lifecycleStage})`,
                        requestedQty: safeDynamicQty,
                        source: (ai?.action === "PARTIAL_TAKE_PROFIT" || smartAi?.decision === "PARTIAL_TP") ? "ADAPTIVE_PLUS_AI" : "ADAPTIVE_ENGINE",
                        smartPlanVersion: nextPlanVersion,
                        lifecycleStage
                    },
                    netBreakEvenPrice: be.netBreakEvenPrice,
                    currentRMultiple: profit.currentRMultiple,
                    netRoePct: profit.netRoePct,
                    reversalTier,
                    runnerState: runner.runnerState,
                    haltedReason: null,
                    lifecycleStage,
                    plan: { ...plan, adaptiveTp1Pct: pctLabel, smartPlanVersion: nextPlanVersion }
                };
            }
        }
    }

    if (record.tp1Completed && !record.tp2Completed && (targetReached(tp2PlanTarget) || profit.currentRMultiple >= 2.25)) {
        const notionalOk = rules.minNotionalUsd <= 0 || tpPlan.tp2Qty * livePosition.markPrice >= rules.minNotionalUsd;
        if (tpPlan.tp2Qty >= rules.minQty && notionalOk) {
            return {
                proposedAction: {
                    actionKind: "PARTIAL_TP2",
                    idempotencyKey: `TP2_${record.positionKey}_${record.openedAtMs}`,
                    reason: `TP2 (${tpPlan.tp2Pct.toFixed(0)}%) target reached at ${livePosition.markPrice}`,
                    requestedQty: tpPlan.tp2Qty,
                    source: (ai?.action === "PARTIAL_TAKE_PROFIT" || smartAi?.decision === "PARTIAL_TP") ? "ADAPTIVE_PLUS_AI" : "ADAPTIVE_ENGINE",
                    smartPlanVersion: nextPlanVersion,
                    lifecycleStage
                },
                netBreakEvenPrice: be.netBreakEvenPrice,
                currentRMultiple: profit.currentRMultiple,
                netRoePct: profit.netRoePct,
                reversalTier,
                runnerState: runner.runnerState,
                haltedReason: null,
                lifecycleStage,
                plan: { ...plan, smartPlanVersion: nextPlanVersion }
            };
        }
    }

    if (record.tp2Completed && !record.tp3Completed && (targetReached(tp3PlanTarget) || profit.currentRMultiple >= 3.25)) {
        const notionalOk = rules.minNotionalUsd <= 0 || tpPlan.tp3Qty * livePosition.markPrice >= rules.minNotionalUsd;
        if (tpPlan.tp3Qty >= rules.minQty && notionalOk) {
            return {
                proposedAction: {
                    actionKind: "PARTIAL_TP3",
                    idempotencyKey: `TP3_${record.positionKey}_${record.openedAtMs}`,
                    reason: `TP3 (${tpPlan.tp3Pct.toFixed(0)}%) target reached at ${livePosition.markPrice}`,
                    requestedQty: tpPlan.tp3Qty,
                    source: (ai?.action === "PARTIAL_TAKE_PROFIT" || smartAi?.decision === "PARTIAL_TP") ? "ADAPTIVE_PLUS_AI" : "ADAPTIVE_ENGINE",
                    smartPlanVersion: nextPlanVersion,
                    lifecycleStage
                },
                netBreakEvenPrice: be.netBreakEvenPrice,
                currentRMultiple: profit.currentRMultiple,
                netRoePct: profit.netRoePct,
                reversalTier,
                runnerState: runner.runnerState,
                haltedReason: null,
                lifecycleStage,
                plan: { ...plan, smartPlanVersion: nextPlanVersion }
            };
        }
    }

    // Priority 4b: Smart Risk Reduction on Early Reversal Warning / Exhaustion / Profit Giveback (NO tp1Completed gate!)
    const exhaustionReduceEligible =
        (lifecycleStage === "STAGE_E_EXHAUSTION_WARNING" && (profit.currentRMultiple >= 0.85 || smartDecision.roi.currentRoiPct >= 18) && signals.reversalRiskScore >= 58) ||
        (smartDecision.recommendedAction === "REDUCE_POSITION" && (smartDecision.recommendedCloseQty ?? 0) >= rules.minQty) ||
        (smartAi?.decision === "REDUCE_POSITION" && smartAi.confidencePct >= 68 && signals.reversalRiskScore >= 48 && (profit.currentRMultiple >= 0.5 || smartDecision.roi.currentRoiPct >= 15));
    if (exhaustionReduceEligible) {
        const reducePct = Math.max(
            20,
            Math.min(50, smartAi?.decision === "REDUCE_POSITION" && smartAi.recommendedPartialClosePct
                ? smartAi.recommendedPartialClosePct
                : (smartDecision.exitDecision.targetClosePctOfRemaining || runner.recommendedPartialClosePct || 35))
        );
        const rawReduceQty = smartDecision.recommendedAction === "REDUCE_POSITION" && smartDecision.recommendedCloseQty
            ? smartDecision.recommendedCloseQty
            : livePosition.quantity * (reducePct / 100);
        const reduceQty = floorQtyToStep(rawReduceQty, rules.qtyStep);
        const remainingAfterReduce = livePosition.quantity - reduceQty;
        const notionalOk = rules.minNotionalUsd <= 0 || reduceQty * livePosition.markPrice >= rules.minNotionalUsd;
        const bucket = Math.floor(nowMs / (30 * 60_000));
        if (reduceQty >= rules.minQty && remainingAfterReduce >= rules.minQty && notionalOk) {
            return {
                proposedAction: {
                    actionKind: "REDUCE_POSITION",
                    idempotencyKey: `REDUCE_${record.positionKey}_${bucket}`,
                    reason: smartDecision.recommendedAction === "REDUCE_POSITION"
                        ? smartDecision.recommendedReason
                        : `Exhaustion/reversal warning (${exhaustionProb}%) — reducing ${Math.round(reducePct)}% to protect realized gains`,
                    requestedQty: reduceQty,
                    source: smartAi?.decision === "REDUCE_POSITION" ? "ADAPTIVE_PLUS_AI" : "ADAPTIVE_ENGINE",
                    smartPlanVersion: nextPlanVersion,
                    lifecycleStage
                },
                netBreakEvenPrice: be.netBreakEvenPrice,
                currentRMultiple: profit.currentRMultiple,
                netRoePct: profit.netRoePct,
                reversalTier,
                runnerState: runner.runnerState,
                haltedReason: null,
                lifecycleStage,
                plan: { ...plan, smartPlanVersion: nextPlanVersion },
                ...smartMeta
            };
        }
    }

    // Priority 4c: ROI Checkpoint Profit Protection (+30% when trend isn't strongly unobstructed, or +50%/+100%/+150%+)
    if (smartDecision.exitDecision.shouldExit && smartDecision.exitDecision.exitType === "ROI_CHECKPOINT" && smartDecision.triggeredRoiCheckpoint !== null) {
        const cp = smartDecision.triggeredRoiCheckpoint;
        const cpQty = floorQtyToStep(Math.min(smartDecision.exitDecision.requestedQty, livePosition.quantity), rules.qtyStep);
        const notionalOk = rules.minNotionalUsd <= 0 || cpQty * livePosition.markPrice >= rules.minNotionalUsd;
        if (cpQty >= rules.minQty && notionalOk) {
            const actionKind = !record.tp1Completed ? "PARTIAL_TP1" : (!record.tp2Completed ? "PARTIAL_TP2" : "REDUCE_POSITION");
            return {
                proposedAction: {
                    actionKind,
                    idempotencyKey: `ROICP${cp}_${record.positionKey}_${record.openedAtMs}`,
                    reason: smartDecision.exitDecision.rationale,
                    requestedQty: cpQty,
                    source: "ADAPTIVE_ENGINE",
                    smartPlanVersion: nextPlanVersion,
                    lifecycleStage
                },
                netBreakEvenPrice: be.netBreakEvenPrice,
                currentRMultiple: profit.currentRMultiple,
                netRoePct: profit.netRoePct,
                reversalTier,
                runnerState: runner.runnerState,
                haltedReason: null,
                lifecycleStage,
                plan: { ...plan, smartPlanVersion: nextPlanVersion },
                ...smartMeta
            };
        }
    }

    // Priority 5: Fee-aware Break-Even (triggers on R-multiple OR >= +20% net ROI!) & Profit-Lock SL (>= +30% ROI)
    if (smartDecision.recommendedAction === "PROFIT_LOCK_SL" && smartDecision.recommendedStopLoss !== null) {
        const stepBucket = Math.round(smartDecision.recommendedStopLoss / Math.max(rules.tickSize, 1e-8));
        return {
            proposedAction: {
                actionKind: "UPDATE_TRAILING_SL",
                idempotencyKey: `PLOCK_${record.positionKey}_${stepBucket}`,
                reason: smartDecision.recommendedReason,
                proposedStopLoss: smartDecision.recommendedStopLoss,
                source: "ADAPTIVE_ENGINE",
                smartPlanVersion: nextPlanVersion,
                lifecycleStage
            },
            netBreakEvenPrice: be.netBreakEvenPrice,
            currentRMultiple: profit.currentRMultiple,
            netRoePct: profit.netRoePct,
            reversalTier,
            runnerState: runner.runnerState,
            haltedReason: null,
            lifecycleStage,
            plan: { ...plan, slTarget: smartDecision.recommendedStopLoss, smartPlanVersion: nextPlanVersion },
            ...smartMeta
        };
    }
    if (!record.breakEvenActivated && (be.isTriggered || smartDecision.recommendedAction === "MOVE_BREAK_EVEN")) {
        const beTarget = smartDecision.recommendedAction === "MOVE_BREAK_EVEN" && smartDecision.recommendedStopLoss !== null
            ? smartDecision.recommendedStopLoss
            : be.netBreakEvenPrice;
        const roundedBe = roundPriceToTick(beTarget, rules.tickSize, isShort ? "FLOOR" : "CEIL");
        const onSafeSide = isShort ? livePosition.markPrice < roundedBe : livePosition.markPrice > roundedBe;
        if (onSafeSide) {
            return {
                proposedAction: {
                    actionKind: "MOVE_BREAK_EVEN",
                    idempotencyKey: `BE_${record.positionKey}_${record.openedAtMs}`,
                    reason: smartDecision.recommendedAction === "MOVE_BREAK_EVEN"
                        ? smartDecision.recommendedReason
                        : `Fee-aware break-even activated (covers ${be.totalCostPct.toFixed(3)}% round-trip friction)`,
                    proposedStopLoss: roundedBe,
                    source: (ai?.action === "MOVE_STOP_LOSS_TO_BREAK_EVEN" || smartAi?.decision === "MOVE_TO_BREAKEVEN") ? "ADAPTIVE_PLUS_AI" : "ADAPTIVE_ENGINE",
                    smartPlanVersion: nextPlanVersion,
                    lifecycleStage
                },
                netBreakEvenPrice: roundedBe,
                currentRMultiple: profit.currentRMultiple,
                netRoePct: profit.netRoePct,
                reversalTier,
                runnerState: runner.runnerState,
                haltedReason: null,
                lifecycleStage,
                plan: { ...plan, slTarget: roundedBe, smartPlanVersion: nextPlanVersion },
                ...smartMeta
            };
        }
    }

    // Priority 6: Monotonic ATR / Swing / Hybrid + Peak-Profit-Lock Floor trailing stop
    const weaknessTightenEligible = profit.currentRMultiple >= 0.75 && (signals.reversalRiskScore >= 45 || !signals.emaAligned);
    if (record.breakEvenActivated || profit.currentRMultiple >= 1.25 || weaknessTightenEligible) {
        if (preTrailing.shouldTightenExchangeSl && preTrailing.newSuggestedSl !== null) {
            const roundedTrail = roundPriceToTick(preTrailing.newSuggestedSl, rules.tickSize, isShort ? "CEIL" : "FLOOR");
            const stepBucket = Math.round(roundedTrail / Math.max(rules.tickSize, 1e-8));
            return {
                proposedAction: {
                    actionKind: "UPDATE_TRAILING_SL",
                    idempotencyKey: `TRL_${record.positionKey}_${stepBucket}`,
                    reason: `${smartSlSource} SL tightened (${computedTrendBias}, revRisk=${signals.reversalRiskScore}%, ${lifecycleStage})`,
                    proposedStopLoss: roundedTrail,
                    source: (ai?.action === "UPDATE_TRAILING_STOP" || smartAi?.decision === "UPDATE_TRAILING_SL") ? "ADAPTIVE_PLUS_AI" : "ADAPTIVE_ENGINE",
                    smartPlanVersion: nextPlanVersion,
                    lifecycleStage
                },
                netBreakEvenPrice: be.netBreakEvenPrice,
                currentRMultiple: profit.currentRMultiple,
                netRoePct: profit.netRoePct,
                reversalTier,
                runnerState: runner.runnerState,
                haltedReason: null,
                lifecycleStage,
                plan: { ...plan, slTarget: roundedTrail, smartPlanVersion: nextPlanVersion }
            };
        }
    }

    // Priority 7: Initial Exchange Take-Profit placement OR Smart Adaptive TP replacement
    const currentTp = livePosition.takeProfit;
    const tpMissing = currentTp === null || currentTp <= 0;
    const minTrendTpShift = Math.max(rules.tickSize * 3, signals.atr14 * 0.3, livePosition.markPrice * 0.002);
    const tpShiftedWithTrend = currentTp !== null && currentTp > 0 && Math.abs(effectiveExchangeTp - currentTp) >= minTrendTpShift;
    const tpOnProfitSide = isShort ? effectiveExchangeTp < livePosition.markPrice - minTpGap : effectiveExchangeTp > livePosition.markPrice + minTpGap;

    if (tpOnProfitSide && (tpMissing || tpShiftedWithTrend)) {
        const tpBucket = Math.round(effectiveExchangeTp / Math.max(rules.tickSize, 1e-8));
        return {
            proposedAction: {
                actionKind: "UPDATE_TP",
                idempotencyKey: `TPSET_${record.positionKey}_${tpBucket}`,
                reason: tpMissing
                    ? `Auto Smart TP set from ${computedTrendBias} trend (${smartTpSource}, str=${signals.trendStrengthScore})`
                    : `Smart TP replaced old target (${currentTp} -> ${effectiveExchangeTp}, ${smartTpSource})`,
                proposedTakeProfit: effectiveExchangeTp,
                source: aiTpValid ? "ADAPTIVE_PLUS_AI" : "ADAPTIVE_ENGINE",
                smartPlanVersion: nextPlanVersion,
                lifecycleStage
            },
            netBreakEvenPrice: be.netBreakEvenPrice,
            currentRMultiple: profit.currentRMultiple,
            netRoePct: profit.netRoePct,
            reversalTier,
            runnerState: runner.runnerState,
            haltedReason: null,
            lifecycleStage,
            plan: { ...plan, exchangeTpTarget: effectiveExchangeTp, smartPlanVersion: nextPlanVersion }
        };
    }

    return {
        proposedAction: null,
        netBreakEvenPrice: be.netBreakEvenPrice,
        currentRMultiple: profit.currentRMultiple,
        netRoePct: profit.netRoePct,
        reversalTier,
        runnerState: runner.runnerState,
        haltedReason: null,
        lifecycleStage,
        plan,
        ...smartMeta
    };
}

/**
 * Applies a firewall check + executes an action through a verified exchange adapter callback.
 * Never updates TP/BE/trailing state until the exchange confirms the order/stop update!
 */
export async function executeGuardedManagementAction(params: {
    actorUserId: string;
    credentialOwnerUserId: string;
    settings: AutoManagementSettingsState;
    record: TrackedPositionRecord;
    livePosition: ExchangePosition;
    rules: ExchangeSymbolRules;
    action: ProposedManagementAction;
    alreadyExecutedKeys: Set<string>;
    marketDataTimestampMs: number;
    hasExecutionLock: boolean;
    nowMs: number;
    isDataReliable?: boolean;
    executeClose: (adjustedQty: number, idempotencyKey: string) => Promise<VerifiedOrderResult>;
    executeStopLossUpdate: (stopLoss: number, idempotencyKey: string) => Promise<StopLossUpdateResult>;
    executeTakeProfitUpdate?: (takeProfit: number, idempotencyKey: string) => Promise<TakeProfitUpdateResult>;
}): Promise<{
    allowed: boolean;
    executed: boolean;
    vetoReasons: string[];
    updatedRecord: TrackedPositionRecord;
    event: PendingPositionEvent | null;
    orderId: string | null;
    filledQty: number;
    appliedStopLoss: number | null;
    appliedTakeProfit?: number | null;
    message: string;
}> {
    const fw = evaluateExecutionFirewall({
        actorUserId: params.actorUserId,
        credentialOwnerUserId: params.credentialOwnerUserId,
        settings: params.settings,
        managedPosition: {
            userId: params.record.userId,
            positionKey: params.record.positionKey,
            exchange: params.record.exchange,
            environment: params.record.environment,
            symbol: params.record.symbol,
            side: params.record.side,
            positionIdx: params.record.positionIdx,
            positionMode: params.record.positionMode,
            autoManageEnabled: params.record.autoManageEnabled,
            lifecycleStatus: params.record.lifecycleStatus,
            syncStatus: params.record.syncStatus,
            originalAuthorizedQty: params.record.originalAuthorizedQty,
            confirmedRemainingQty: params.record.confirmedRemainingQty,
            tp1Completed: params.record.tp1Completed,
            tp2Completed: params.record.tp2Completed,
            tp3Completed: params.record.tp3Completed,
            currentStopLoss: params.record.exchangeStopLoss,
            permissions: params.record.permissions
        },
        liveExchangePosition: params.livePosition,
        actionKind: params.action.actionKind,
        requestedQty: params.action.requestedQty,
        proposedStopLoss: params.action.proposedStopLoss,
        proposedTakeProfit: params.action.proposedTakeProfit,
        rules: params.rules,
        idempotencyKey: params.action.idempotencyKey,
        alreadyExecutedKeys: params.alreadyExecutedKeys,
        marketDataTimestampMs: params.marketDataTimestampMs,
        nowMs: params.nowMs,
        hasExecutionLock: params.hasExecutionLock,
        isDataReliable: params.isDataReliable,
        currentSmartPlanVersion: params.record.smartPlanVersion ?? 0,
        incomingSmartPlanVersion: params.action.smartPlanVersion
    });

    if (!fw.allowed) {
        const msg = fw.vetoReasons.join("; ");
        const event: PendingPositionEvent | null = fw.requiresPauseAutomation ? {
            userId: params.record.userId,
            positionKey: params.record.positionKey,
            dedupKey: `SUSP_${params.record.positionKey}_${Math.floor(params.nowMs / 600_000)}`,
            eventType: "AUTOMATION_SUSPENDED",
            severity: "WARNING",
            exchange: params.record.exchange,
            symbol: params.record.symbol,
            title: `Automation Suspended · ${params.record.symbol}`,
            body: msg,
            occurredAtMs: params.nowMs,
            payload: { reasons: fw.vetoReasons }
        } : null;

        return {
            allowed: false,
            executed: false,
            vetoReasons: fw.vetoReasons,
            updatedRecord: params.record,
            event,
            orderId: null,
            filledQty: 0,
            appliedStopLoss: null,
            message: `Vetoed: ${msg}`
        };
    }

    // Execute initial protective Stop-Loss or SL modification (Break-Even or Trailing)
    if (
        params.action.actionKind === "SET_INITIAL_SL" ||
        params.action.actionKind === "MOVE_BREAK_EVEN" ||
        params.action.actionKind === "UPDATE_TRAILING_SL"
    ) {
        const slRes = await params.executeStopLossUpdate(params.action.proposedStopLoss!, params.action.idempotencyKey);
        if (!slRes.success || slRes.appliedStopLoss === null) {
            return {
                allowed: true,
                executed: false,
                vetoReasons: [],
                updatedRecord: params.record,
                event: {
                    userId: params.record.userId,
                    positionKey: params.record.positionKey,
                    dedupKey: `FAIL_${params.action.idempotencyKey}`,
                    eventType: "EXECUTION_FAILED",
                    severity: "CRITICAL",
                    exchange: params.record.exchange,
                    symbol: params.record.symbol,
                    title: `SL Update Failed · ${params.record.symbol}`,
                    body: slRes.error ?? "Exchange rejected stop-loss update",
                    occurredAtMs: params.nowMs,
                    payload: { actionKind: params.action.actionKind }
                },
                orderId: slRes.orderId,
                filledQty: 0,
                appliedStopLoss: null,
                appliedTakeProfit: null,
                message: slRes.error ?? "Stop-loss update failed"
            };
        }

        const isInit = params.action.actionKind === "SET_INITIAL_SL";
        const isBe = params.action.actionKind === "MOVE_BREAK_EVEN";
        const updatedRecord: TrackedPositionRecord = {
            ...params.record,
            exchangeStopLoss: slRes.appliedStopLoss,
            breakEvenActivated: isBe ? true : params.record.breakEvenActivated,
            netBreakEvenPrice: isBe ? slRes.appliedStopLoss : params.record.netBreakEvenPrice,
            trailingStopPrice: (!isBe && !isInit) ? slRes.appliedStopLoss : params.record.trailingStopPrice,
            smartPlanVersion: Math.max(params.record.smartPlanVersion ?? 0, params.action.smartPlanVersion ?? 0),
            lastSmartUpdateAtMs: params.nowMs,
            smartSlOrderId: slRes.orderId ?? params.record.smartSlOrderId ?? null,
            smartSlSource: params.action.source,
            lifecycleStage: params.action.lifecycleStage ?? params.record.lifecycleStage
        };
        const eventType: PendingPositionEvent["eventType"] = isBe
            ? "BREAK_EVEN_ACTIVATED"
            : "TRAILING_STOP_UPDATED";
        const slCopy = isBe
            ? buildAutoPositionNotificationCopy({
                eventType: "BREAK_EVEN_ACTIVATED",
                symbol: params.record.symbol,
                exchange: params.record.exchange
            })
            : {
                title: isInit
                    ? `Protective SL Set · ${params.record.symbol}`
                    : `Trailing SL Updated · ${params.record.symbol}`,
                body: `Verified stop-loss set at ${slRes.appliedStopLoss} on ${params.record.exchange}.`
            };
        return {
            allowed: true,
            executed: true,
            vetoReasons: [],
            updatedRecord,
            event: {
                userId: params.record.userId,
                positionKey: params.record.positionKey,
                dedupKey: `OK_${params.action.idempotencyKey}`,
                eventType,
                severity: "INFO",
                exchange: params.record.exchange,
                symbol: params.record.symbol,
                title: slCopy.title,
                body: slCopy.body,
                occurredAtMs: params.nowMs,
                payload: { stopLoss: slRes.appliedStopLoss, exchange: params.record.exchange }
            },
            orderId: slRes.orderId,
            filledQty: 0,
            appliedStopLoss: slRes.appliedStopLoss,
            appliedTakeProfit: null,
            message: isInit ? `Auto SL set at ${slRes.appliedStopLoss}` : `Verified SL ${slRes.appliedStopLoss}`
        };
    }

    // Execute exchange-side Take-Profit setup or trend-adaptive update
    if (params.action.actionKind === "UPDATE_TP") {
        if (!params.executeTakeProfitUpdate) {
            return {
                allowed: true,
                executed: false,
                vetoReasons: [],
                updatedRecord: params.record,
                event: null,
                orderId: null,
                filledQty: 0,
                appliedStopLoss: null,
                appliedTakeProfit: null,
                message: "Take-profit executor unavailable"
            };
        }
        const tpRes = await params.executeTakeProfitUpdate(params.action.proposedTakeProfit!, params.action.idempotencyKey);
        if (!tpRes.success || tpRes.appliedTakeProfit === null) {
            return {
                allowed: true,
                executed: false,
                vetoReasons: [],
                updatedRecord: params.record,
                event: {
                    userId: params.record.userId,
                    positionKey: params.record.positionKey,
                    dedupKey: `FAIL_${params.action.idempotencyKey}`,
                    eventType: "EXECUTION_FAILED",
                    severity: "WARNING",
                    exchange: params.record.exchange,
                    symbol: params.record.symbol,
                    title: `TP Update Failed · ${params.record.symbol}`,
                    body: tpRes.error ?? "Exchange rejected take-profit update",
                    occurredAtMs: params.nowMs,
                    payload: { actionKind: params.action.actionKind }
                },
                orderId: tpRes.orderId,
                filledQty: 0,
                appliedStopLoss: null,
                appliedTakeProfit: null,
                message: tpRes.error ?? "Take-profit update failed"
            };
        }
        const updatedRecord: TrackedPositionRecord = {
            ...params.record,
            exchangeTakeProfit: tpRes.appliedTakeProfit,
            smartPlanVersion: Math.max(params.record.smartPlanVersion ?? 0, params.action.smartPlanVersion ?? 0),
            lastSmartUpdateAtMs: params.nowMs,
            smartTpOrderId: tpRes.orderId ?? params.record.smartTpOrderId ?? null,
            smartTpSource: params.action.source,
            lifecycleStage: params.action.lifecycleStage ?? params.record.lifecycleStage
        };
        return {
            allowed: true,
            executed: true,
            vetoReasons: [],
            updatedRecord,
            event: null, // Push notifications for TP stay strictly on confirmed TP fills (TP1/partial/final)
            orderId: tpRes.orderId,
            filledQty: 0,
            appliedStopLoss: null,
            appliedTakeProfit: tpRes.appliedTakeProfit,
            message: `Auto TP synced at ${tpRes.appliedTakeProfit}`
        };
    }

    // Execute reduce-only close order (TP1, TP2, TP3, or Close Remaining)
    const ordRes = await params.executeClose(fw.adjustedQty, params.action.idempotencyKey);
    if (!ordRes.success || ordRes.filledQty <= 0) {
        return {
            allowed: true,
            executed: false,
            vetoReasons: [],
            updatedRecord: params.record,
            event: {
                userId: params.record.userId,
                positionKey: params.record.positionKey,
                dedupKey: `FAIL_${params.action.idempotencyKey}`,
                eventType: "EXECUTION_FAILED",
                severity: "CRITICAL",
                exchange: params.record.exchange,
                symbol: params.record.symbol,
                title: `Execution Failed · ${params.record.symbol}`,
                body: ordRes.error ?? `Order status: ${ordRes.status}`,
                occurredAtMs: params.nowMs,
                payload: { actionKind: params.action.actionKind, status: ordRes.status }
            },
            orderId: ordRes.orderId,
            filledQty: ordRes.filledQty,
            appliedStopLoss: null,
            message: ordRes.error ?? `Order not filled (${ordRes.status})`
        };
    }

    // Only mark TP completed on CONFIRMED exchange fill!
    const remainingAfter = Math.max(0, params.record.confirmedRemainingQty - ordRes.filledQty);
    const isFullClose = params.action.actionKind === "CLOSE_REMAINING" || remainingAfter <= params.rules.minQty * 0.5;
    const isPartialFill = ordRes.status === "PARTIALLY_FILLED" || ordRes.filledQty < fw.adjustedQty * 0.98;

    const updatedRecord: TrackedPositionRecord = {
        ...params.record,
        confirmedRemainingQty: remainingAfter,
        executedPartialQty: params.record.executedPartialQty + ordRes.filledQty,
        realizedPnlUsd: params.record.realizedPnlUsd + (ordRes.realizedPnlUsd ?? 0),
        tp1Completed: params.action.actionKind === "PARTIAL_TP1" && !isPartialFill ? true : params.record.tp1Completed,
        tp2Completed: params.action.actionKind === "PARTIAL_TP2" && !isPartialFill ? true : params.record.tp2Completed,
        tp3Completed: params.action.actionKind === "PARTIAL_TP3" && !isPartialFill ? true : params.record.tp3Completed,
        tp1ExecutedQty: params.action.actionKind === "PARTIAL_TP1" ? params.record.tp1ExecutedQty + ordRes.filledQty : params.record.tp1ExecutedQty,
        tp2ExecutedQty: params.action.actionKind === "PARTIAL_TP2" ? params.record.tp2ExecutedQty + ordRes.filledQty : params.record.tp2ExecutedQty,
        tp3ExecutedQty: params.action.actionKind === "PARTIAL_TP3" ? params.record.tp3ExecutedQty + ordRes.filledQty : params.record.tp3ExecutedQty,
        lifecycleStatus: isFullClose ? "CLOSED" : params.record.lifecycleStatus,
        lifecycleStage: isFullClose ? "STAGE_G_COMPLETE" : (params.action.lifecycleStage ?? params.record.lifecycleStage),
        smartPlanVersion: Math.max(params.record.smartPlanVersion ?? 0, params.action.smartPlanVersion ?? 0),
        lastSmartUpdateAtMs: params.nowMs,
        autoManageEnabled: isFullClose ? false : params.record.autoManageEnabled,
        closedAtMs: isFullClose ? params.nowMs : params.record.closedAtMs
    };

    const eventType: PendingPositionEvent["eventType"] =
        isFullClose ? "FINAL_POSITION_CLOSED"
            : (isPartialFill || params.action.actionKind === "REDUCE_POSITION") ? "PARTIAL_CLOSE_COMPLETED"
                : params.action.actionKind === "PARTIAL_TP1" ? "TP1_COMPLETED"
                    : params.action.actionKind === "PARTIAL_TP2" ? "TP2_COMPLETED"
                        : "TP3_COMPLETED";

    const baseQty = params.record.originalAuthorizedQty > 0
        ? params.record.originalAuthorizedQty
        : params.record.confirmedRemainingQty;
    const closedPct = normalizeClosedPercent(ordRes.filledQty, baseQty);
    const notifCopy = buildAutoPositionNotificationCopy({
        eventType,
        symbol: params.record.symbol,
        exchange: params.record.exchange,
        closedPct
    });

    return {
        allowed: true,
        executed: true,
        vetoReasons: [],
        updatedRecord,
        event: {
            userId: params.record.userId,
            positionKey: params.record.positionKey,
            dedupKey: `OK_${params.action.idempotencyKey}_${ordRes.filledQty}`,
            eventType,
            severity: "INFO",
            exchange: params.record.exchange,
            symbol: params.record.symbol,
            title: notifCopy.title,
            body: notifCopy.body,
            occurredAtMs: params.nowMs,
            payload: {
                orderId: ordRes.orderId,
                executedQty: ordRes.filledQty,
                filledQty: ordRes.filledQty,
                remainingQty: remainingAfter,
                avgFillPrice: ordRes.avgFillPrice,
                realizedPnlUsd: ordRes.realizedPnlUsd,
                closedPct,
                exchange: params.record.exchange,
                symbol: params.record.symbol,
                side: params.record.side
            }
        },
        orderId: ordRes.orderId,
        filledQty: ordRes.filledQty,
        appliedStopLoss: null,
        message: `Confirmed ${ordRes.status} qty=${ordRes.filledQty}`
    };
}
