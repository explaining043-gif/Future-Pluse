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
    evaluateMonotonicTrailingStop,
    ProfitPositionSide,
    ReversalExitTier
} from "./profitManagement.ts";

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
    aiDecision: ExternalAiStructuredDecision | null;
}

export interface ProposedManagementAction {
    actionKind: AutomatedActionKind;
    idempotencyKey: string;
    reason: string;
    requestedQty?: number;
    proposedStopLoss?: number;
    proposedTakeProfit?: number;
    source: "ADAPTIVE_ENGINE" | "ADAPTIVE_PLUS_AI";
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
}

export interface EvaluationCycleOutput {
    proposedAction: ProposedManagementAction | null;
    netBreakEvenPrice: number;
    currentRMultiple: number;
    netRoePct: number;
    reversalTier: ReversalExitTier;
    runnerState: string;
    haltedReason: string | null;
    plan: ComputedPositionPlan;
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

    const initialRiskPerUnit = livePosition.stopLoss !== null && livePosition.stopLoss > 0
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

    const plan: ComputedPositionPlan = {
        slTarget: livePosition.stopLoss !== null && livePosition.stopLoss > 0 ? livePosition.stopLoss : desiredInitialSl,
        tp1Target: tp1PlanTarget,
        tp2Target: tp2PlanTarget,
        tp3Target: tp3PlanTarget,
        exchangeTpTarget: desiredExchangeTp,
        trendBias: computedTrendBias,
        trendStrength: signals.trendStrengthScore,
        reversalRisk: signals.reversalRiskScore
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
            plan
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
            plan
        };
    }

    const ai = signals.aiDecision;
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
                source: ai?.action === "CLOSE_REMAINING_POSITION" ? "ADAPTIVE_PLUS_AI" : "ADAPTIVE_ENGINE"
            },
            netBreakEvenPrice: be.netBreakEvenPrice,
            currentRMultiple: profit.currentRMultiple,
            netRoePct: profit.netRoePct,
            reversalTier,
            runnerState: runner.runnerState,
            haltedReason: null,
            plan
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
                source: "ADAPTIVE_ENGINE"
            },
            netBreakEvenPrice: be.netBreakEvenPrice,
            currentRMultiple: profit.currentRMultiple,
            netRoePct: profit.netRoePct,
            reversalTier,
            runnerState: runner.runnerState,
            haltedReason: null,
            plan: { ...plan, slTarget: safeInitialSl }
        };
    }

    // Priority 3: Progressive Take Profit (TP1 -> TP2 -> TP3), idempotent and capped to remaining qty
    if (!record.tp1Completed && (targetReached(tp1PlanTarget) || profit.currentRMultiple >= 1.25)) {
        if (tpPlan.tp1Qty >= rules.minQty) {
            return {
                proposedAction: {
                    actionKind: "PARTIAL_TP1",
                    idempotencyKey: `TP1_${record.positionKey}_${record.openedAtMs}`,
                    reason: `TP1 (${tpPlan.tp1Pct.toFixed(0)}%) target reached at ${livePosition.markPrice}`,
                    requestedQty: tpPlan.tp1Qty,
                    source: ai?.action === "PARTIAL_TAKE_PROFIT" ? "ADAPTIVE_PLUS_AI" : "ADAPTIVE_ENGINE"
                },
                netBreakEvenPrice: be.netBreakEvenPrice,
                currentRMultiple: profit.currentRMultiple,
                netRoePct: profit.netRoePct,
                reversalTier,
                runnerState: runner.runnerState,
                haltedReason: null,
                plan
            };
        }
    }

    if (record.tp1Completed && !record.tp2Completed && (targetReached(tp2PlanTarget) || profit.currentRMultiple >= 2.25)) {
        if (tpPlan.tp2Qty >= rules.minQty) {
            return {
                proposedAction: {
                    actionKind: "PARTIAL_TP2",
                    idempotencyKey: `TP2_${record.positionKey}_${record.openedAtMs}`,
                    reason: `TP2 (${tpPlan.tp2Pct.toFixed(0)}%) target reached at ${livePosition.markPrice}`,
                    requestedQty: tpPlan.tp2Qty,
                    source: ai?.action === "PARTIAL_TAKE_PROFIT" ? "ADAPTIVE_PLUS_AI" : "ADAPTIVE_ENGINE"
                },
                netBreakEvenPrice: be.netBreakEvenPrice,
                currentRMultiple: profit.currentRMultiple,
                netRoePct: profit.netRoePct,
                reversalTier,
                runnerState: runner.runnerState,
                haltedReason: null,
                plan
            };
        }
    }

    if (record.tp2Completed && !record.tp3Completed && (targetReached(tp3PlanTarget) || profit.currentRMultiple >= 3.25)) {
        if (tpPlan.tp3Qty >= rules.minQty) {
            return {
                proposedAction: {
                    actionKind: "PARTIAL_TP3",
                    idempotencyKey: `TP3_${record.positionKey}_${record.openedAtMs}`,
                    reason: `TP3 (${tpPlan.tp3Pct.toFixed(0)}%) target reached at ${livePosition.markPrice}`,
                    requestedQty: tpPlan.tp3Qty,
                    source: ai?.action === "PARTIAL_TAKE_PROFIT" ? "ADAPTIVE_PLUS_AI" : "ADAPTIVE_ENGINE"
                },
                netBreakEvenPrice: be.netBreakEvenPrice,
                currentRMultiple: profit.currentRMultiple,
                netRoePct: profit.netRoePct,
                reversalTier,
                runnerState: runner.runnerState,
                haltedReason: null,
                plan
            };
        }
    }

    // Priority 4: Fee-aware Break-Even (monotonic, never loosens stop)
    if (!record.breakEvenActivated && (be.isTriggered || (record.tp1Completed && !be.isAlreadyProtectedAtBreakEven))) {
        const roundedBe = roundPriceToTick(be.netBreakEvenPrice, rules.tickSize, isShort ? "FLOOR" : "CEIL");
        const onSafeSide = isShort ? livePosition.markPrice < roundedBe : livePosition.markPrice > roundedBe;
        if (onSafeSide) {
            return {
                proposedAction: {
                    actionKind: "MOVE_BREAK_EVEN",
                    idempotencyKey: `BE_${record.positionKey}_${record.openedAtMs}`,
                    reason: `Fee-aware break-even activated (covers ${be.totalCostPct.toFixed(3)}% round-trip friction)`,
                    proposedStopLoss: roundedBe,
                    source: ai?.action === "MOVE_STOP_LOSS_TO_BREAK_EVEN" ? "ADAPTIVE_PLUS_AI" : "ADAPTIVE_ENGINE"
                },
                netBreakEvenPrice: roundedBe,
                currentRMultiple: profit.currentRMultiple,
                netRoePct: profit.netRoePct,
                reversalTier,
                runnerState: runner.runnerState,
                haltedReason: null,
                plan
            };
        }
    }

    // Priority 5: Monotonic ATR / Swing / Hybrid trend-responsive trailing stop
    const weaknessTightenEligible = profit.currentRMultiple >= 0.75 && (signals.reversalRiskScore >= 45 || !signals.emaAligned);
    if (record.breakEvenActivated || profit.currentRMultiple >= 1.25 || weaknessTightenEligible) {
        const atrMult = signals.reversalRiskScore >= 50 || !signals.emaAligned
            ? 1.1
            : (signals.trendStrengthScore >= 72 ? 1.85 : 1.5);
        const atrCandidate = isShort
            ? livePosition.markPrice + signals.atr14 * atrMult
            : livePosition.markPrice - signals.atr14 * atrMult;

        const candidates: number[] = [];
        if (settings.trailingMode === "ATR" || settings.trailingMode === "HYBRID") {
            candidates.push(atrCandidate);
        }
        if ((settings.trailingMode === "SWING" || settings.trailingMode === "HYBRID") &&
            signals.swingTrailingCandidate !== null && signals.swingTrailingCandidate > 0) {
            candidates.push(signals.swingTrailingCandidate);
        }
        if (ai?.action === "UPDATE_TRAILING_STOP" && ai.recommendedStopLossPrice !== null) {
            candidates.push(ai.recommendedStopLossPrice);
        }

        const trailing = evaluateMonotonicTrailingStop({
            side: profitSide,
            currentPrice: livePosition.markPrice,
            atr14: signals.atr14,
            currentExchangeSl: livePosition.stopLoss,
            lastSuggestedSl: record.trailingStopPrice,
            candidateStops: candidates
        });

        if (trailing.shouldTightenExchangeSl && trailing.newSuggestedSl !== null) {
            const roundedTrail = roundPriceToTick(trailing.newSuggestedSl, rules.tickSize, isShort ? "CEIL" : "FLOOR");
            const stepBucket = Math.round(roundedTrail / Math.max(rules.tickSize, 1e-8));
            return {
                proposedAction: {
                    actionKind: "UPDATE_TRAILING_SL",
                    idempotencyKey: `TRL_${record.positionKey}_${stepBucket}`,
                    reason: `${settings.trailingMode} trend-adaptive SL tightened (${computedTrendBias}, revRisk=${signals.reversalRiskScore}%)`,
                    proposedStopLoss: roundedTrail,
                    source: ai?.action === "UPDATE_TRAILING_STOP" ? "ADAPTIVE_PLUS_AI" : "ADAPTIVE_ENGINE"
                },
                netBreakEvenPrice: be.netBreakEvenPrice,
                currentRMultiple: profit.currentRMultiple,
                netRoePct: profit.netRoePct,
                reversalTier,
                runnerState: runner.runnerState,
                haltedReason: null,
                plan: { ...plan, slTarget: roundedTrail }
            };
        }
    }

    // Priority 6: Initial Exchange Take-Profit placement OR Trend-Adaptive TP adjustment
    const currentTp = livePosition.takeProfit;
    const tpMissing = currentTp === null || currentTp <= 0;
    const minTrendTpShift = Math.max(rules.tickSize * 3, signals.atr14 * 0.35, livePosition.markPrice * 0.0025);
    const tpShiftedWithTrend = currentTp !== null && currentTp > 0 && Math.abs(desiredExchangeTp - currentTp) >= minTrendTpShift;
    const tpOnProfitSide = isShort ? desiredExchangeTp < livePosition.markPrice - minTpGap : desiredExchangeTp > livePosition.markPrice + minTpGap;

    if (tpOnProfitSide && (tpMissing || tpShiftedWithTrend)) {
        const tpBucket = Math.round(desiredExchangeTp / Math.max(rules.tickSize, 1e-8));
        return {
            proposedAction: {
                actionKind: "UPDATE_TP",
                idempotencyKey: `TPSET_${record.positionKey}_${tpBucket}`,
                reason: tpMissing
                    ? `Auto TP set from ${computedTrendBias} trend (str=${signals.trendStrengthScore})`
                    : `Trend-adaptive TP adjusted (${computedTrendBias}, revRisk=${signals.reversalRiskScore}%)`,
                proposedTakeProfit: desiredExchangeTp,
                source: "ADAPTIVE_ENGINE"
            },
            netBreakEvenPrice: be.netBreakEvenPrice,
            currentRMultiple: profit.currentRMultiple,
            netRoePct: profit.netRoePct,
            reversalTier,
            runnerState: runner.runnerState,
            haltedReason: null,
            plan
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
        plan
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
            currentStopLoss: params.record.exchangeStopLoss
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
        hasExecutionLock: params.hasExecutionLock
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
            trailingStopPrice: (!isBe && !isInit) ? slRes.appliedStopLoss : params.record.trailingStopPrice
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
            exchangeTakeProfit: tpRes.appliedTakeProfit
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
        autoManageEnabled: isFullClose ? false : params.record.autoManageEnabled,
        closedAtMs: isFullClose ? params.nowMs : params.record.closedAtMs
    };

    const eventType: PendingPositionEvent["eventType"] =
        isFullClose ? "FINAL_POSITION_CLOSED"
            : isPartialFill ? "PARTIAL_CLOSE_COMPLETED"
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
                filledQty: ordRes.filledQty,
                avgFillPrice: ordRes.avgFillPrice,
                closedPct,
                exchange: params.record.exchange
            }
        },
        orderId: ordRes.orderId,
        filledQty: ordRes.filledQty,
        appliedStopLoss: null,
        message: `Confirmed ${ordRes.status} qty=${ordRes.filledQty}`
    };
}
