/**
 * PositionStateMachine — Persistent 14-state lifecycle for managed positions.
 */

import type {
    AdaptiveSlDecision,
    ProgressiveExitDecision,
    ReversalAssessment,
    RoiMetrics,
    SmartPositionState,
    SmartStateTransitionRecord
} from "./types.ts";

const MAX_HISTORY_ENTRIES = 30;

export function deriveNextSmartState(params: {
    previousState: SmartPositionState;
    isClosed: boolean;
    syncHealthy: boolean;
    hasExchangeSl: boolean;
    isDataReliable: boolean;
    protectionFailureReason: string | null;
    tp1Completed: boolean;
    breakEvenActive: boolean;
    profitLockActive: boolean;
    roi: RoiMetrics;
    reversal: ReversalAssessment;
    slDecision: AdaptiveSlDecision;
    exitDecision: ProgressiveExitDecision;
}): { state: SmartPositionState; reason: string } {
    if (params.isClosed) {
        return { state: "CLOSED", reason: "Exchange confirmed flat position." };
    }
    if (!params.syncHealthy) {
        return { state: "RECONCILIATION", reason: "Exchange sync unhealthy — reconciling state." };
    }
    if (params.protectionFailureReason !== null) {
        return { state: "PROTECTION_FAILURE", reason: params.protectionFailureReason };
    }
    if (!params.hasExchangeSl && !params.isDataReliable) {
        return { state: "PROTECTION_FAILURE", reason: "Unprotected position with unreliable market data." };
    }
    if (params.exitDecision.shouldExit && params.exitDecision.exitType === "FULL_EXIT") {
        return { state: "FULL_EXIT", reason: params.exitDecision.rationale };
    }
    if (params.exitDecision.shouldExit && params.exitDecision.exitType !== "NONE") {
        return { state: "PARTIAL_EXIT", reason: params.exitDecision.rationale };
    }
    if (!params.hasExchangeSl) {
        return { state: "INITIAL_PROTECTION", reason: "Installing initial exchange Stop-Loss." };
    }
    if (params.reversal.tier === "CONFIRMED_REVERSAL" || params.reversal.tier === "TREND_EXHAUSTION" || params.reversal.tier === "REVERSAL_WARNING") {
        return { state: "REVERSAL_WARNING", reason: params.reversal.rationale };
    }
    if (params.previousState === "PROTECTION_FAILURE" || params.previousState === "RECONCILIATION") {
        return { state: "RECOVERY", reason: "Exchange sync and SL protection restored." };
    }
    if (params.profitLockActive || params.slDecision.slMode === "PROFIT_LOCK") {
        return { state: "PROFIT_LOCK", reason: "Guaranteed profit floor locked via SL." };
    }
    if (params.slDecision.slMode === "TRAILING_ATR" || params.slDecision.slMode === "TRAILING_SWING" || params.slDecision.slMode === "TRAILING_HYBRID") {
        return { state: "ADAPTIVE_TRAILING", reason: "Adaptive trailing SL active." };
    }
    if (params.breakEvenActive || params.slDecision.slMode === "BREAK_EVEN") {
        return { state: "BREAK_EVEN", reason: "Fee-aware Break-Even active." };
    }
    if (params.tp1Completed || params.roi.currentRoiPct >= 20) {
        return { state: "PROFIT_PROTECTION", reason: "Profit protection active above +20% ROI or post-TP1." };
    }
    if (params.previousState === "POSITION_DETECTED") {
        return { state: "NORMAL_MANAGEMENT", reason: "Position verified with active protection." };
    }
    return { state: "NORMAL_MANAGEMENT", reason: "Normal adaptive monitoring." };
}

export function appendStateTransition(params: {
    history: SmartStateTransitionRecord[];
    from: SmartPositionState;
    to: SmartPositionState;
    reason: string;
    atMs: number;
}): SmartStateTransitionRecord[] {
    if (params.from === params.to) {
        return params.history;
    }
    const next = [
        ...params.history,
        { from: params.from, to: params.to, reason: params.reason, atMs: params.atMs }
    ];
    return next.length > MAX_HISTORY_ENTRIES ? next.slice(next.length - MAX_HISTORY_ENTRIES) : next;
}
