/**
 * Core types for the Smart Adaptive TP/SL Management System.
 * Preserves full compatibility with existing Binance USD-M and Bybit V5 adapters.
 */

import type { PositionSide } from "../exchangeTypes.ts";

export type SmartPositionState =
    | "POSITION_DETECTED"
    | "INITIAL_PROTECTION"
    | "NORMAL_MANAGEMENT"
    | "PROFIT_PROTECTION"
    | "BREAK_EVEN"
    | "PROFIT_LOCK"
    | "ADAPTIVE_TRAILING"
    | "REVERSAL_WARNING"
    | "PARTIAL_EXIT"
    | "FULL_EXIT"
    | "PROTECTION_FAILURE"
    | "RECOVERY"
    | "RECONCILIATION"
    | "CLOSED";

export type ReversalSeverityTier =
    | "HEALTHY_PULLBACK"
    | "EARLY_WEAKENING"
    | "REVERSAL_WARNING"
    | "CONFIRMED_REVERSAL"
    | "TREND_EXHAUSTION";

export type IdempotencyLifecycleState =
    | "CLAIMED"
    | "SUBMITTED"
    | "CONFIRMED"
    | "FAILED"
    | "UNKNOWN";

export interface SmartScores {
    trendStrengthScore: number;     // 0..100
    reversalRiskScore: number;      // 0..100
    profitProtectionScore: number;  // 0..100
    dataConfidenceScore: number;    // 0..100
}

export interface SmartStateTransitionRecord {
    from: SmartPositionState;
    to: SmartPositionState;
    reason: string;
    atMs: number;
}

export interface SmartAdaptiveConfig {
    roiCheckpointsPct: number[];
    defaultTp1Pct: number;
    defaultTp2Pct: number;
    defaultRunnerPct: number;
    /** Minimum estimated fees+slippage round-trip % used for fee-aware BE/ROI net calculations. */
    roundTripCostPct: number;
    /** Minimum ROI% move above checkpoint to trigger hysteresis-safe profit locking. */
    tpHysteresisAtrMult: number;
    slHysteresisAtrMult: number;
    maxDataStalenessMs: number;
    /** Peak ROI % at which profit giveback monitoring actively protects unrealized gains. */
    givebackActivationRoiPct: number;
    /** Maximum allowed giveback % during healthy strong trend. */
    givebackStrongTrendMaxPct: number;
    /** Maximum allowed giveback % when momentum weakens. */
    givebackWeakTrendMaxPct: number;
    /** Maximum allowed giveback % on reversal warning / exhaustion. */
    givebackReversalMaxPct: number;
    /** Minimum profit % locked above/below fee-aware BE when Profit Lock activates. */
    profitLockMinGainPctOfPeak: number;
}

export const DEFAULT_SMART_ADAPTIVE_CONFIG: SmartAdaptiveConfig = {
    roiCheckpointsPct: [20, 30, 50, 100, 150],
    defaultTp1Pct: 25,
    defaultTp2Pct: 25,
    defaultRunnerPct: 50,
    roundTripCostPct: 0.14,
    tpHysteresisAtrMult: 0.30,
    slHysteresisAtrMult: 0.18,
    maxDataStalenessMs: 180_000,
    givebackActivationRoiPct: 20,
    givebackStrongTrendMaxPct: 55,
    givebackWeakTrendMaxPct: 35,
    givebackReversalMaxPct: 22,
    profitLockMinGainPctOfPeak: 0.40
};

export interface RoiMetrics {
    leverage: number;
    side: PositionSide;
    initialMarginUsd: number;
    grossUnrealizedPnlUsd: number;
    estimatedCostUsd: number;
    netUnrealizedPnlUsd: number;
    grossRoePct: number;
    netRoePct: number;
    /** Alias matching UI/audit terminology. Equal to netRoePct. */
    currentRoiPct: number;
    priceMovePct: number;
    reachedCheckpoints: number[];
    newlyTriggeredCheckpoint: number | null;
    highestReachedCheckpoint: number | null;
    roiSource: "EXCHANGE_PNL" | "MARK_PRICE_DERIVED";
}

export interface ProfitGivebackSnapshot {
    maxAchievedRoiPct: number;
    maxAchievedNetPnlUsd: number;
    peakTrendStrength: number;
    currentRoiPct: number;
    currentNetPnlUsd: number;
    currentTrendStrength: number;
    givebackRoiPct: number;
    givebackUsd: number;
    givebackRatioPct: number;
    allowedGivebackPct: number;
    isGivebackExceeded: boolean;
    trendStrengthDelta: number;
    response: "NONE" | "TIGHTEN_SL" | "LOCK_PROFIT" | "RECOMMEND_PARTIAL_PROTECT";
    rationale: string;
}

export interface ReversalAssessment {
    tier: ReversalSeverityTier;
    confidencePct: number;
    shouldTightenSl: boolean;
    shouldTightenTp: boolean;
    shouldPartialReduce: boolean;
    shouldFullExit: boolean;
    recommendedReducePct: number;
    rationale: string;
}

export interface ProgressiveExitDecision {
    shouldExit: boolean;
    exitType: "NONE" | "ROI_CHECKPOINT" | "TP1" | "TP2" | "TP3" | "REVERSAL_PARTIAL" | "GIVEBACK_PARTIAL" | "FULL_EXIT";
    targetClosePctOfRemaining: number;
    targetClosePctOfOriginal: number;
    requestedQty: number;
    remainingAfterQty: number;
    tooSmallToSplit: boolean;
    fallbackAction: "NONE" | "TIGHTEN_SL" | "FULL_EXIT";
    rationale: string;
}

export interface AdaptiveTpDecision {
    shouldUpdateExchangeTp: boolean;
    targetTp: number | null;
    tpMode: "HOLD" | "EXPAND" | "TIGHTEN" | "INITIAL_SET";
    rationale: string;
}

export interface AdaptiveSlDecision {
    shouldUpdateExchangeSl: boolean;
    targetSl: number | null;
    slMode: "NONE" | "INITIAL_SL" | "BREAK_EVEN" | "PROFIT_LOCK" | "TRAILING_ATR" | "TRAILING_SWING" | "TRAILING_HYBRID" | "REVERSAL_TIGHTEN";
    profitLockActive: boolean;
    rationale: string;
}

export interface SmartBrainDecision {
    nextState: SmartPositionState;
    previousState: SmartPositionState;
    stateHistory: SmartStateTransitionRecord[];
    scores: SmartScores;
    roi: RoiMetrics;
    giveback: ProfitGivebackSnapshot;
    reversal: ReversalAssessment;
    tpDecision: AdaptiveTpDecision;
    slDecision: AdaptiveSlDecision;
    exitDecision: ProgressiveExitDecision;
    recommendedAction:
        | "NONE"
        | "SET_INITIAL_SL"
        | "MOVE_BREAK_EVEN"
        | "PROFIT_LOCK_SL"
        | "UPDATE_TRAILING_SL"
        | "UPDATE_TP"
        | "PARTIAL_TP1"
        | "PARTIAL_TP2"
        | "PARTIAL_TP3"
        | "REDUCE_POSITION"
        | "CLOSE_REMAINING";
    recommendedReason: string;
    recommendedStopLoss: number | null;
    recommendedTakeProfit: number | null;
    recommendedCloseQty: number | null;
    triggeredRoiCheckpoint: number | null;
    protectionFailureReason: string | null;
}

export function clampScore(value: number): number {
    if (!Number.isFinite(value)) return 0;
    return Math.round(Math.max(0, Math.min(100, value)));
}
