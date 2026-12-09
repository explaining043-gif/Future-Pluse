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
    POSITION_DETECTED("Position Detected"),
    TRADE_INITIALIZED("Trade Initialized"),
    ACTIVE_MONITORING("Active Monitoring"),
    PROFIT_ZONE_APPROACHING("Profit Zone Approaching"),
    TP1_APPROACHING("TP1 Approaching"),
    TP1_REACHED("TP1 Reached"),
    TP2_APPROACHING("TP2 Approaching"),
    TP2_REACHED("TP2 Reached"),
    TP3_APPROACHING("TP3 Approaching"),
    TP3_REACHED("TP3 Reached"),
    PROFIT_PROTECTION("Profit Protection"),
    BREAK_EVEN_SUGGESTED("Break-Even Suggested"),
    TRAILING_PROTECTION_SUGGESTED("Trailing Protection Suggested"),
    REVERSAL_WARNING("Reversal Warning"),
    EXIT_RECOMMENDED("Exit Recommended"),
    STOP_LOSS_APPROACHING("Stop Loss Approaching"),
    POSITION_PARTIALLY_CLOSED("Partially Closed"),
    POSITION_CLOSED("Position Closed"),
    DATA_UNAVAILABLE("Data Unavailable");

    val isTerminal: Boolean get() = this == POSITION_CLOSED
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
    BREAK_EVEN_SUGGESTED("Break-Even Protection Suggested"),
    TRAILING_TIGHTENED("Trailing Stop Tightened"),
    REVERSAL_WARNING("Reversal Exit Warning"),
    EXIT_RECOMMENDED("Exit Recommended"),
    STOP_LOSS_APPROACHING("Stop Loss Approaching"),
    POSITION_PARTIALLY_CLOSED("Partial Close Confirmed"),
    POSITION_CLOSED("Position Closed"),
    DATA_UNAVAILABLE("Guidance Data Unavailable")
}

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
    val rationale: String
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
    val rationale: String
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
    val alertOnDataUnavailable: Boolean = false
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
    val staleReason: String? = null
)

data class ProfitGuidancePersistedSnapshot(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val activePositions: List<MonitoredPositionState> = emptyList(),
    val closedPositions: List<MonitoredPositionState> = emptyList(),
    val notifications: List<ProfitGuidanceNotification> = emptyList(),
    val alertPreferences: ProfitGuidanceAlertPreferences = ProfitGuidanceAlertPreferences(),
    val lastExchangeSyncMillis: Long = 0L,
    val lastExchangeError: String? = null
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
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
