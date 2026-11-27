package com.example.model

import com.squareup.moshi.JsonClass

enum class TradeDirection(val label: String) {
    LONG("LONG"),
    SHORT("SHORT")
}

enum class TradeEntryMethod(val label: String, val description: String) {
    METHOD_A_AUTO_FILLED(
        label = "Method A • Auto-Filled Entry",
        description = "Use signal's suggested entry, SL, TP1–TP3, and position sizing"
    ),
    METHOD_B_ACTUAL_ENTRY(
        label = "Method B • Actual Entry Price",
        description = "Enter your real execution price, quantity, leverage, and adjusted levels"
    )
}

enum class TradeLifecycleState(val label: String) {
    PENDING_CONFIRMATION("PENDING CONFIRMATION"),
    ACTIVE("ACTIVE"),
    BREAK_EVEN("BREAK EVEN"),
    TRAILING("TRAILING SL"),
    PARTIALLY_CLOSED("PARTIALLY CLOSED"),
    TP1_HIT("TP1 HIT"),
    TP2_HIT("TP2 HIT"),
    TP3_HIT("TP3 HIT"),
    STOP_LOSS_HIT("STOP LOSS HIT"),
    MANUALLY_CLOSED("MANUALLY CLOSED"),
    CANCELLED("CANCELLED");

    val isTerminal: Boolean
        get() = this == STOP_LOSS_HIT || this == MANUALLY_CLOSED || this == CANCELLED || this == TP3_HIT

    val isLiveTrackable: Boolean
        get() = this == ACTIVE || this == BREAK_EVEN || this == TRAILING || this == PARTIALLY_CLOSED || this == TP1_HIT || this == TP2_HIT
}

enum class TrackingConnectionStatus(val label: String) {
    CONNECTED_WS("LIVE WS"),
    CONNECTED_REST_FALLBACK("LIVE REST"),
    RECONNECTING("RECONNECTING"),
    DISCONNECTED("DISCONNECTED"),
    STALE_DATA("STALE DATA"),
    PAUSED("PAUSED")
}

enum class TradePriceSource(val label: String) {
    MARK_PRICE("Mark Price"),
    LAST_PRICE("Last Traded Price")
}

enum class TradeAlertType(val label: String, val description: String) {
    TRADE_ENTRY_CONFIRMED("Trade Entry Confirmed", "Fires when you confirm and start tracking a trade"),
    TP1_APPROACHING("TP1 Approaching", "Fires when price enters approaching threshold of TP1"),
    TP1_HIT("TP1 Hit", "Fires when TP1 target is reached"),
    TP2_APPROACHING("TP2 Approaching", "Fires when price enters approaching threshold of TP2"),
    TP2_HIT("TP2 Hit", "Fires when TP2 target is reached"),
    TP3_APPROACHING("TP3 Approaching", "Fires when price enters approaching threshold of TP3"),
    TP3_HIT("TP3 Hit", "Fires when TP3 target is reached"),
    STOP_LOSS_APPROACHING("Stop Loss Approaching", "Fires when price approaches your Stop Loss"),
    STOP_LOSS_HIT("Stop Loss Hit", "Fires when Stop Loss is breached"),
    REVERSAL_WARNING("Reversal Risk Warning", "Non-destructive warning when elevated/critical reversal signals oppose an active trade"),
    BREAK_EVEN_TRIGGERED("Break-Even Triggered", "Fires when Stop Loss is moved to break-even plus fee buffer"),
    TRAILING_SL_UPDATED("Trailing SL Updated", "Fires when trailing stop loss tightens monotonically"),
    PROFIT_LOCK_ACTIVATED("Profit Lock Activated", "Fires when a profit floor lock is engaged"),
    PARTIAL_EXIT_CONFIRMED("Partial Exit Confirmed", "Fires when a partial profit-taking milestone is confirmed"),
    CONNECTION_LOST("Connection Lost", "Fires when live stream/feed disconnects or turns stale"),
    TRACKING_RESTORED("Tracking Restored", "Fires when live market feed reconnects cleanly")
}

@JsonClass(generateAdapter = true)
data class ContractSpecification(
    val tickSize: Double = 0.01,
    val stepSize: Double = 0.001,
    val minQty: Double = 0.001,
    val contractMultiplier: Double = 1.0
)

@JsonClass(generateAdapter = true)
data class OriginalSignalSnapshot(
    val signalId: String,
    val symbol: String,
    val direction: TradeDirection,
    val signalEntryPrice: Double,
    val stopLoss: Double,
    val tp1: Double,
    val tp2: Double,
    val tp3: Double,
    val suggestedLeverage: Int,
    val suggestedQuantity: Double,
    val confidencePct: Int,
    val confluenceScore: Int,
    val timeframeCode: String,
    val signalGeneratedAtMillis: Long,
    val sourceModeLabel: String
)

@JsonClass(generateAdapter = true)
data class PartialExitRecord(
    val id: String,
    val milestone: String,
    val exitedQty: Double,
    val exitPrice: Double,
    val priceSource: TradePriceSource,
    val realizedNetPnlUsd: Double,
    val confirmedAtMillis: Long,
    val note: String
)

@JsonClass(generateAdapter = true)
data class TradeEventRecord(
    val id: String,
    val eventType: String,
    val title: String,
    val detail: String,
    val price: Double?,
    val priceSource: TradePriceSource?,
    val timestampMillis: Long
)

@JsonClass(generateAdapter = true)
data class TradeNotificationPreferences(
    val approachingThresholdPct: Double = 10.0,
    val useMarkPriceForStopLoss: Boolean = true,
    val targetPriceSource: TradePriceSource = TradePriceSource.LAST_PRICE,
    val enabledAlertTypes: Set<String> = TradeAlertType.entries.map { it.name }.toSet()
) {
    fun isEnabled(type: TradeAlertType): Boolean = type.name in enabledAlertTypes
}

@JsonClass(generateAdapter = true)
data class TrackedTradeRecord(
    val tradeId: String,
    val originalSignal: OriginalSignalSnapshot,
    val entryMethod: TradeEntryMethod,
    val actualEntryPrice: Double,
    val initialQuantity: Double,
    val remainingQuantity: Double,
    val leverage: Int,
    val stopLoss: Double,
    val tp1: Double,
    val tp2: Double,
    val tp3: Double,
    val takerFeeRatePct: Double = 0.05,
    val slippagePct: Double = 0.03,
    val estimatedFundingCostPct: Double = 0.01,
    val entryFundingRate: Double? = null,
    val contractSpec: ContractSpecification = ContractSpecification(),
    val lifecycleState: TradeLifecycleState = TradeLifecycleState.PENDING_CONFIRMATION,
    val isPaused: Boolean = false,
    val createdAtMillis: Long,
    val confirmedAtMillis: Long? = null,
    val closedAtMillis: Long? = null,
    val confirmedRealizedPnlUsd: Double = 0.0,
    val lastMarkPrice: Double? = null,
    val lastTradedPrice: Double? = null,
    val lastMarketUpdateMillis: Long? = null,
    val connectionStatus: TrackingConnectionStatus = TrackingConnectionStatus.DISCONNECTED,
    val tp1Hit: Boolean = false,
    val tp2Hit: Boolean = false,
    val tp3Hit: Boolean = false,
    val stopLossHit: Boolean = false,
    val partialExits: List<PartialExitRecord> = emptyList(),
    val firedNotificationKeys: Set<String> = emptySet(),
    val connectionOutageCount: Int = 0,
    val eventHistory: List<TradeEventRecord> = emptyList()
)

data class MarketPriceTick(
    val symbol: String,
    val lastPrice: Double?,
    val markPrice: Double?,
    val timestampMillis: Long,
    val source: TrackingConnectionStatus
)

data class EntryDeviation(
    val deltaPrice: Double,
    val deltaPct: Double,
    val isFavorableSlippage: Boolean
)

data class TradeMetricsSnapshot(
    val evaluationPrice: Double,
    val evaluationPriceSource: TradePriceSource,
    val entryDeviation: EntryDeviation,
    val estimatedGrossUnrealizedPnlUsd: Double,
    val estimatedFrictionUsd: Double,
    val estimatedNetUnrealizedPnlUsd: Double,
    val estimatedUnrealizedPnlPctOnMargin: Double,
    val confirmedRealizedPnlUsd: Double,
    val initialMarginUsd: Double,
    val notionalUsd: Double,
    val slDistancePct: Double,
    val tp1DistancePct: Double,
    val tp2DistancePct: Double,
    val tp3DistancePct: Double,
    val riskRewardTp2: Double,
    val targetProgress0to1: Float,
    val durationMillis: Long
)

data class TradeNotificationEvent(
    val id: String,
    val tradeId: String,
    val symbol: String,
    val timeframeCode: String,
    val direction: TradeDirection,
    val alertType: TradeAlertType,
    val title: String,
    val message: String,
    val triggerPrice: Double,
    val priceSource: TradePriceSource?,
    val stopLoss: Double,
    val tp1: Double,
    val isEstimatedPnl: Boolean,
    val timestampMillis: Long
)

data class TradeEvaluationOutcome(
    val updatedTrade: TrackedTradeRecord,
    val notifications: List<TradeNotificationEvent>,
    val rejectedReason: String? = null
)
