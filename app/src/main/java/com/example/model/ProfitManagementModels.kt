package com.example.model

/**
 * Isolated domain models for the FuturePlus AI-Guided Profit Management Engine.
 * MODE A (Strict Read-Only Guidance): Never stores or triggers exchange order mutations,
 * and never references or mutates TradeTrackingModels / TrackedTradeRecord.
 */

enum class ProfitPositionSide(val label: String) {
    LONG("LONG"),
    SHORT("SHORT");

    val isShort: Boolean get() = this == SHORT
}

enum class PositionOriginKind(val label: String) {
    FUTUREPLUS_AUTO_MATCHED("FuturePlus Auto-Matched"),
    MANUAL_EXCHANGE("Manual Exchange"),
    UNKNOWN_EXTERNAL("External Exchange")
}

enum class ProfitLifecycleState(val label: String) {
    POSITION_OPEN("Position Open"),
    POSITION_ANALYZING("Position Analyzing"),
    POSITION_DETECTED("Position Detected"),
    TRADE_INITIALIZED("Trade Initialized"),
    ACTIVE_MONITORING("Active Monitoring"),
    PROFIT_ZONE_APPROACHING("Profit Zone Approaching"),
    TP1_APPROACHING("TP1 Approaching"),
    TP1_REACHED("TP1 Reached"),
    TP1_RECOMMENDED("TP1 Recommended"),
    TP1_AWAITING_CONFIRMATION("TP1 Awaiting Confirmation"),
    TP1_EXECUTED("TP1 Executed"),
    RUNNER_ACTIVE("Runner Active"),
    TP2_APPROACHING("TP2 Approaching"),
    TP2_REACHED("TP2 Reached"),
    TP3_APPROACHING("TP3 Approaching"),
    TP3_REACHED("TP3 Reached"),
    PROFIT_PROTECTION("Profit Protection"),
    BREAK_EVEN_SUGGESTED("Break-Even Suggested"),
    BREAK_EVEN_RECOMMENDED("Break-Even Recommended"),
    BREAK_EVEN_AWAITING_CONFIRMATION("Break-Even Awaiting Confirmation"),
    BREAK_EVEN_EXECUTED("Break-Even Executed"),
    TRAILING_PROTECTION_SUGGESTED("Trailing Protection Suggested"),
    TRAILING_UPDATE_RECOMMENDED("Trailing Update Recommended"),
    TRAILING_AWAITING_CONFIRMATION("Trailing Awaiting Confirmation"),
    REVERSAL_WARNING("Reversal Warning"),
    EXIT_RECOMMENDED("Exit Recommended"),
    FINAL_EXIT_RECOMMENDED("Final Exit Recommended"),
    EXIT_AWAITING_CONFIRMATION("Exit Awaiting Confirmation"),
    STOP_LOSS_APPROACHING("Stop Loss Approaching"),
    POSITION_PARTIALLY_CLOSED("Partially Closed"),
    POSITION_CLOSED("Position Closed"),
    DATA_UNAVAILABLE("Data Unavailable");

    val isTerminal: Boolean get() = this == POSITION_CLOSED
}

enum class AdaptiveTp1Decision(val label: String) {
    HOLD_FOR_EXPANSION("Hold — Strong Trend Runway"),
    TAKE_PARTIAL_TP1("Take Adaptive Partial TP1"),
    HOLD_AND_MOVE_SL_INSTEAD("Too Small to Split — Protect via SL"),
    FULL_EXIT_SMALL_POSITION("Too Small to Split — Full Exit"),
    COMPLETED_LOCKED("TP1 Already Executed")
}

enum class AdaptiveRunnerState(val label: String, val uiStatusTitle: String) {
    STRONG_CONTINUATION("Strong Continuation", "STRONG TREND — HOLD RUNNER"),
    HEALTHY_CONTINUATION("Healthy Continuation", "HEALTHY TREND — CONTINUE MONITORING"),
    MOMENTUM_WEAKENING("Momentum Weakening", "MOMENTUM WEAKENING — PROTECTION REVIEW"),
    REVERSAL_WARNING("Reversal Warning", "REVERSAL WARNING — REVIEW EXIT"),
    CONFIRMED_STRUCTURAL_REVERSAL("Confirmed Structural Reversal", "STRUCTURE INVALIDATED — EXIT RECOMMENDED"),
    TRADE_THESIS_INVALIDATED("Trade Thesis Invalidated", "STRUCTURE INVALIDATED — EXIT RECOMMENDED")
}

enum class BreakEvenTier(val label: String) {
    NONE("Not Eligible"),
    ENTRY_PRICE_ONLY("Entry-Price Break-Even"),
    FEE_AWARE_NET("Fee-Aware Net Break-Even"),
    PROFIT_LOCK_STOP("Profit-Lock Stop")
}

enum class ConfirmationActionType(val label: String) {
    TP1_PARTIAL_CLOSE("TP1 Partial Close"),
    RUNNER_PARTIAL_CLOSE("Runner Partial Close"),
    MOVE_SL_BREAK_EVEN("Move SL to Break-Even"),
    UPDATE_TRAILING_SL("Update Trailing Stop"),
    FULL_POSITION_EXIT("Full Position Exit")
}

enum class ProfitConfirmationStatus(val label: String) {
    PENDING("Awaiting User Confirmation"),
    CONFIRMED_EXECUTING("Submitting to Bybit..."),
    EXECUTED_VERIFIED("Executed & Verified"),
    REJECTED("Rejected by User"),
    EXPIRED("Expired"),
    INVALIDATED_MARKET_CHANGED("Invalidated (Market Changed)"),
    INVALIDATED_POSITION_CLOSED("Invalidated (Position Closed)"),
    FAILED("Execution Failed");

    val isTerminal: Boolean
        get() = this != PENDING && this != CONFIRMED_EXECUTING
}

enum class ReversalExitTier(val label: String, val severityRank: Int) {
    NORMAL_PULLBACK("Normal Pullback", 1),
    MOMENTUM_WEAKENING("Momentum Weakening", 2),
    EARLY_REVERSAL_WARNING("Early Reversal Warning", 3),
    REVERSAL_CONFIRMED("Reversal Confirmed", 4),
    ORIGINAL_TRADE_THESIS_INVALIDATED("Thesis Invalidated", 5)
}

enum class ProfitExitAction(val label: String) {
    HOLD("HOLD"),
    HOLD_WITH_CAUTION("HOLD WITH CAUTION"),
    PREPARE_PARTIAL_PROFIT("PREPARE PARTIAL PROFIT"),
    BOOK_PARTIAL_PROFIT("BOOK PARTIAL PROFIT"),
    PROTECT_PROFIT("PROTECT PROFIT"),
    CONSIDER_BREAK_EVEN("CONSIDER BREAK-EVEN"),
    CONSIDER_TRAILING_STOP("CONSIDER TRAILING STOP"),
    REVERSAL_WARNING("REVERSAL WARNING"),
    CONSIDER_EXIT("CONSIDER EXIT"),
    EXIT_RECOMMENDED("EXIT RECOMMENDED"),
    NO_GUIDANCE_DATA_UNAVAILABLE("NO RELIABLE GUIDANCE")
}

enum class TargetExecutionStatus(val label: String) {
    PENDING("Pending"),
    APPROACHING("Approaching"),
    REACHED_UNCONFIRMED("Reached (Verify Qty)"),
    PARTIALLY_BOOKED_CONFIRMED("Booked Confirmed"),
    BYPASSED_OR_REPLACED("Manual Override")
}

enum class ProfitGuidanceAlertType(val label: String) {
    POSITION_DETECTED("New Position Detected"),
    TP_APPROACHING("Profit Target Approaching"),
    TP_REACHED("Profit Target Reached"),
    ACTION_CONFIRMATION_REQUIRED("Confirmation Required"),
    RUNNER_CONTINUATION("Profit Runner Active"),
    EXECUTION_VERIFIED("Exchange Action Verified"),
    EXECUTION_FAILED("Exchange Action Failed"),
    BREAK_EVEN_SUGGESTED("Break-Even Protection Suggested"),
    TRAILING_TIGHTENED("Trailing Stop Tightened"),
    REVERSAL_WARNING("Reversal Exit Warning"),
    EXIT_RECOMMENDED("Exit Recommended"),
    STOP_LOSS_APPROACHING("Stop Loss Approaching"),
    POSITION_PARTIALLY_CLOSED("Partial Close Confirmed"),
    POSITION_CLOSED("Position Closed"),
    DATA_UNAVAILABLE("Guidance Data Unavailable")
}

data class InstrumentTradingRules(
    val symbol: String,
    val tickSize: Double = 0.01,
    val qtyStep: Double = 0.001,
    val minOrderQty: Double = 0.001,
    val maxOrderQty: Double = 100_000.0,
    val fetchedAtMillis: Long = 0L
)

data class ExchangePositionSnapshot(
    val positionKey: String,
    val exchangeEnvironmentCode: String,
    val symbol: String,
    val side: ProfitPositionSide,
    val positionIdx: Int, // 0 = One-Way, 1 = Hedge Buy/Long, 2 = Hedge Sell/Short
    val size: Double,
    val avgEntryPrice: Double,
    val markPrice: Double,
    val lastPrice: Double? = null,
    val liqPrice: Double? = null,
    val positionValueUsd: Double = 0.0,
    val unrealisedPnlUsd: Double = 0.0,
    val exchangeCurRealisedPnlUsd: Double = 0.0,
    val exchangeCumRealisedPnlUsd: Double = 0.0,
    val exchangeStopLoss: Double? = null,
    val exchangeTakeProfit: Double? = null,
    val exchangeTrailingStop: Double? = null,
    val leverage: Double = 1.0,
    val tradeMode: Int = 0, // 0 cross, 1 isolated
    val positionStatus: String = "Normal",
    val createdTimeMillis: Long = 0L,
    val updatedTimeMillis: Long = 0L,
    val fetchedAtMillis: Long = 0L,
    val originKind: PositionOriginKind = PositionOriginKind.MANUAL_EXCHANGE,
    val matchedSignalId: String? = null
) {
    val effectiveMarketPrice: Double
        get() = lastPrice?.takeIf { it.isFinite() && it > 0.0 }
            ?: markPrice.takeIf { it.isFinite() && it > 0.0 }
            ?: avgEntryPrice
}

data class ExchangeClosedPnlRecord(
    val symbol: String,
    val side: ProfitPositionSide,
    val qty: Double,
    val avgEntryPrice: Double,
    val avgExitPrice: Double,
    val closedPnlUsd: Double,
    val updatedTimeMillis: Long
)

data class ExchangeExecutionRecord(
    val execId: String,
    val symbol: String,
    val side: String,
    val execQty: Double,
    val execPrice: Double,
    val execFeeUsd: Double,
    val isReduceOnly: Boolean,
    val execTimeMillis: Long
)

data class ExchangePositionSyncResult(
    val isConnected: Boolean,
    val hasCredentials: Boolean,
    val positions: List<ExchangePositionSnapshot> = emptyList(),
    val closedPnlRecords: List<ExchangeClosedPnlRecord> = emptyList(),
    val feeRateTakerPct: Double? = null,
    val errorMessage: String? = null,
    val syncedAtMillis: Long = System.currentTimeMillis()
)

data class ProfitMetricsBreakdown(
    val side: ProfitPositionSide,
    val quantity: Double,
    val initialQuantity: Double,
    val weightedEntryPrice: Double,
    val referencePrice: Double,
    val positionNotionalUsd: Double,
    val leverage: Double,
    val initialMarginUsd: Double,
    val grossUnrealizedPnlUsd: Double,
    val estimatedEntryFeeUsd: Double,
    val estimatedExitFeeUsd: Double,
    val estimatedExitSlippageUsd: Double,
    val estimatedFundingCostUsd: Double,
    val estimatedNetUnrealizedPnlUsd: Double,
    val realizedPartialPnlUsd: Double,
    val combinedNetPnlUsd: Double,
    val netRoePct: Double,
    val currentRMultiple: Double,
    val initialRiskPerUnit: Double,
    val feeFrictionPctRoundTrip: Double
)

data class DynamicProfitTarget(
    val tpIndex: Int, // 1, 2, or 3
    val targetPrice: Double,
    val rationale: String,
    val netRiskReward: Double,
    val suggestedBookPct: Double,
    val suggestedBookQty: Double,
    val estNetProfitAtTargetUsd: Double,
    val confidencePct: Int,
    val status: TargetExecutionStatus,
    val distancePct: Double,
    val progressRatio: Double
)

data class PartialProfitAllocationPlan(
    val remainingQty: Double,
    val confirmedClosedQty: Double,
    val tp1Pct: Double,
    val tp2Pct: Double,
    val tp3Pct: Double,
    val runnerReservePct: Double,
    val nextRecommendedTpIndex: Int?,
    val nextRecommendedQty: Double,
    val note: String
)

data class BreakEvenAdvice(
    val rawEntryPrice: Double,
    val netBreakEvenPrice: Double,
    val isEligibleByProfit: Boolean,
    val isTriggered: Boolean,
    val currentExchangeSl: Double?,
    val isAlreadyProtectedAtBreakEven: Boolean,
    val totalRoundTripCostPct: Double,
    val fundingBufferPct: Double,
    val rationale: String,
    val tier: BreakEvenTier = BreakEvenTier.FEE_AWARE_NET,
    val entryOnlyBreakEvenPrice: Double = rawEntryPrice,
    val profitLockPrice: Double? = null,
    val proposedSlPrice: Double = netBreakEvenPrice,
    val estimatedFeesAndFundingUsd: Double = 0.0,
    val expectedNetOutcomeIfTriggeredUsd: Double = 0.0
)

data class TrailingStopAdvice(
    val currentExchangeSl: Double?,
    val lastSuggestedSl: Double?,
    val newSuggestedSl: Double?,
    val effectiveStopFloor: Double?,
    val shouldTightenExchangeSl: Boolean,
    val monotonicPreserved: Boolean,
    val structuralAnchorLabel: String,
    val estProtectedNetProfitUsd: Double?,
    val slRiskWarning: String?,
    val rationale: String,
    val selectedMethod: TrailingStopType = TrailingStopType.ATR_AND_SWING,
    val tickAdjustedSuggestedSl: Double? = newSuggestedSl,
    val volatilityBufferPrice: Double = 0.0
)

data class AdaptiveTp1Assessment(
    val tp1Price: Double,
    val tp1Completed: Boolean = false,
    val decision: AdaptiveTp1Decision,
    val recommendedClosePct: Double,
    val rawRecommendedQty: Double,
    val adjustedCloseQty: Double,
    val remainingQtyAfterTp1: Double,
    val estimatedGrossPnlUsd: Double,
    val estimatedNetPnlUsd: Double,
    val estimatedFeesAndFundingUsd: Double,
    val expectedNetRrAtTp1: Double,
    val shouldHoldInsteadOfTp1: Boolean,
    val tooSmallForPartialClose: Boolean = false,
    val smallPositionAlternative: String? = null,
    val rationale: String,
    val supportingSignals: List<String> = emptyList()
)

data class AdaptiveRunnerAssessment(
    val isActive: Boolean,
    val runnerState: AdaptiveRunnerState,
    val uiStatusHeadline: String,
    val remainingQty: Double,
    val remainingRatioPct: Double,
    val currentRoiPct: Double,
    val highestObservedRoiPct: Double,
    val peakPriceSinceTp1: Double,
    val runnerNetUnrealizedPnlUsd: Double,
    val recommendedPartialClosePct: Double? = null,
    val recommendedExitFull: Boolean = false,
    val holdReasons: List<String> = emptyList(),
    val riskSignals: List<String> = emptyList(),
    val trailingGuidanceSummary: String,
    val rationale: String
)

data class PendingConfirmationRecommendation(
    val confirmationId: String,
    val lifecycleId: String,
    val positionKey: String,
    val symbol: String,
    val side: ProfitPositionSide,
    val positionIdx: Int,
    val actionType: ConfirmationActionType,
    val status: ProfitConfirmationStatus = ProfitConfirmationStatus.PENDING,
    val title: String,
    val reason: String,
    val proposedClosePct: Double? = null,
    val proposedOrderQty: Double? = null,
    val remainingQtyAfterAction: Double? = null,
    val proposedStopLoss: Double? = null,
    val currentExchangeStopLoss: Double? = null,
    val netBreakEvenPrice: Double? = null,
    val triggerPriceAtCreation: Double,
    val estimatedGrossPnlUsd: Double? = null,
    val estimatedFeesAndFundingUsd: Double? = null,
    val estimatedNetPnlUsd: Double? = null,
    val expectedNetRr: Double? = null,
    val idempotencyKey: String,
    val createdAtMillis: Long,
    val expiresAtMillis: Long,
    val resolvedAtMillis: Long? = null,
    val resolutionNote: String? = null,
    val exchangeOrderId: String? = null,
    val verifiedFillQty: Double? = null,
    val verifiedFillPrice: Double? = null
)

data class ExecutionAuditRecord(
    val auditId: String,
    val confirmationId: String,
    val lifecycleId: String,
    val positionKey: String,
    val symbol: String,
    val side: ProfitPositionSide,
    val positionIdx: Int,
    val actionType: ConfirmationActionType,
    val idempotencyKey: String,
    val requestedQty: Double? = null,
    val requestedSl: Double? = null,
    val status: ProfitConfirmationStatus,
    val exchangeOrderId: String? = null,
    val filledQty: Double? = null,
    val avgFillPrice: Double? = null,
    val realizedPnlUsd: Double? = null,
    val feeUsd: Double? = null,
    val failureReason: String? = null,
    val createdAtMillis: Long,
    val verifiedAtMillis: Long? = null
)

data class StructuralProtectionAssessment(
    val structuralInvalidationPrice: Double?,
    val structuralInvalidationReason: String?,
    val nearestOpposingLiquidityWall: Double?,
    val structuralSupportFloor: Double?,
    val structuralResistanceCeiling: Double?,
    val safeStopAnchor: Double?,
    val riskSummary: String
)

data class TimeframeRoleCondition(
    val timeframeCode: String,
    val roleLabel: String,
    val trendLabel: String,
    val isAlignedWithPosition: Boolean,
    val summary: String
)

data class TrendHealthSnapshot(
    val trendStrengthScore: Int, // 0..100
    val adx14: Double,
    val emaAlignmentAligned: Boolean,
    val momentumState: String,
    val volatilityRegime: String,
    val timeframeConditions: List<TimeframeRoleCondition>,
    val summary: String
)

data class ReversalExitAssessment(
    val tier: ReversalExitTier,
    val reversalRiskScore: Int, // 0..100
    val againstPosition: Boolean,
    val signalsDetected: List<String>,
    val invalidationPrice: Double?,
    val summary: String
)

data class IntelligentExitDecision(
    val primaryAction: ProfitExitAction,
    val confidencePct: Int, // 0..100
    val headline: String,
    val explanation: String,
    val evidenceBullets: List<String>,
    val nextTriggerCondition: String,
    val isReliableData: Boolean,
    val staleReason: String? = null
)

data class GuidanceHistoryItem(
    val id: String,
    val timestampMillis: Long,
    val lifecycleState: ProfitLifecycleState,
    val previousAction: ProfitExitAction?,
    val newAction: ProfitExitAction,
    val triggerPrice: Double,
    val reason: String
)

data class ProfitGuidanceNotification(
    val dedupKey: String,
    val lifecycleId: String,
    val positionKey: String,
    val symbol: String,
    val side: ProfitPositionSide,
    val alertType: ProfitGuidanceAlertType,
    val title: String,
    val body: String,
    val triggerPrice: Double,
    val createdAtMillis: Long,
    val acknowledged: Boolean = false
)

data class ProfitGuidanceAlertPreferences(
    val enabled: Boolean = true,
    val alertOnNewPosition: Boolean = true,
    val alertOnTpApproaching: Boolean = true,
    val alertOnTpReached: Boolean = true,
    val alertOnBreakEven: Boolean = true,
    val alertOnTrailingTighten: Boolean = true,
    val alertOnReversalWarning: Boolean = true,
    val alertOnExitRecommended: Boolean = true,
    val alertOnSlApproaching: Boolean = true,
    val alertOnPartialOrClosed: Boolean = true,
    val alertOnDataUnavailable: Boolean = false,
    val alertOnConfirmationRequired: Boolean = true,
    val alertOnExecutionOutcome: Boolean = true
)

data class MonitoredPositionState(
    val lifecycleId: String,
    val positionKey: String,
    val exchangeEnvironmentCode: String,
    val symbol: String,
    val side: ProfitPositionSide,
    val positionIdx: Int,
    val originKind: PositionOriginKind,
    val matchedSignalId: String? = null,
    val lifecycleState: ProfitLifecycleState,
    val snapshot: ExchangePositionSnapshot,
    val initialQuantity: Double,
    val previousObservedQuantity: Double,
    val executedPartialQtyTotal: Double = 0.0,
    val accumulatedRealizedPnlUsd: Double = 0.0,
    val peakFavorablePrice: Double,
    val worstAdversePrice: Double,
    val baselineInitialRiskPerUnit: Double,
    val metrics: ProfitMetricsBreakdown,
    val targets: List<DynamicProfitTarget> = emptyList(),
    val partialPlan: PartialProfitAllocationPlan? = null,
    val breakEvenAdvice: BreakEvenAdvice? = null,
    val trailingStopAdvice: TrailingStopAdvice? = null,
    val structuralProtection: StructuralProtectionAssessment? = null,
    val trendHealth: TrendHealthSnapshot? = null,
    val reversalAssessment: ReversalExitAssessment? = null,
    val exitDecision: IntelligentExitDecision,
    val lastSuggestedSl: Double? = null,
    val guidanceHistory: List<GuidanceHistoryItem> = emptyList(),
    val firedNotificationKeys: List<String> = emptyList(),
    val openedAtMillis: Long,
    val closedAtMillis: Long? = null,
    val exchangeUpdatedTimeMillis: Long = 0L,
    val marketCandleTimestampMillis: Long = 0L,
    val lastAnalysisTimestampMillis: Long = 0L,
    val isExchangeConnected: Boolean = true,
    val staleReason: String? = null,
    val tp1Completed: Boolean = false,
    val tp1CompletedAtMillis: Long? = null,
    val tp1ExecutedQty: Double = 0.0,
    val adaptiveTp1Assessment: AdaptiveTp1Assessment? = null,
    val adaptiveRunnerAssessment: AdaptiveRunnerAssessment? = null,
    val highestObservedRoiPct: Double = 0.0,
    val peakPriceSinceTp1: Double? = null,
    val instrumentRules: InstrumentTradingRules? = null
)

data class ProfitGuidancePersistedSnapshot(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val activePositions: List<MonitoredPositionState> = emptyList(),
    val closedPositions: List<MonitoredPositionState> = emptyList(),
    val notifications: List<ProfitGuidanceNotification> = emptyList(),
    val alertPreferences: ProfitGuidanceAlertPreferences = ProfitGuidanceAlertPreferences(),
    val lastExchangeSyncMillis: Long = 0L,
    val lastExchangeError: String? = null,
    val pendingConfirmations: List<PendingConfirmationRecommendation> = emptyList(),
    val executionAudits: List<ExecutionAuditRecord> = emptyList()
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 2
    }
}

/**
 * Pure read-only market intelligence snapshot fed into the Profit Management Engine.
 * Derived cleanly from ChartAnalysis / MTF data without leaking Android dependencies.
 */
data class PositionMarketContext(
    val symbol: String,
    val currentPrice: Double,
    val markPrice: Double,
    val atr14: Double,
    val adx14: Double,
    val rsi14: Double,
    val macdHistogram: Double,
    val prevMacdHistogram: Double? = null,
    val ema9: Double? = null,
    val ema21: Double? = null,
    val ema50: Double? = null,
    val supportLevels: List<Double> = emptyList(),
    val resistanceLevels: List<Double> = emptyList(),
    val swingHighs: List<Double> = emptyList(),
    val swingLows: List<Double> = emptyList(),
    val liquidityPoolWalls: List<Double> = emptyList(),
    val fibExtensionTargets: List<Double> = emptyList(),
    val volatilityCondition: String = "Normal Volatility",
    val marketRegimeLabel: String = "Unknown",
    val trendLifecycleStage: TrendLifecycleStage? = null,
    val reversalAnalysis: TrendReversalAnalysis? = null,
    val adaptiveReport: AdaptiveDecisionReport? = null,
    val mtfConditions: List<TimeframeRoleCondition> = emptyList(),
    val candleTimestampMillis: Long = 0L,
    val evaluatedAtMillis: Long = 0L,
    val isDataReliable: Boolean = true,
    val dataIssueReason: String? = null
)
