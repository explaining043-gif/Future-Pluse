package com.example.model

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

enum class NotificationEventPriority {
    HIGH,
    MEDIUM,
    LOW
}

enum class NotificationPreferenceCategory(
    val title: String,
    val subtitle: String,
    val isCritical: Boolean = false
) {
    SIGNAL_CONFIRMATIONS(
        title = "Signal Confirmations",
        subtitle = "Confirmed MTF signals, invalidations, reversals & high-conviction setups"
    ),
    ENTRY_EVENTS(
        title = "Entry Events",
        subtitle = "Entry orders placed, filled, partially filled, cancelled or missed",
        isCritical = true
    ),
    TAKE_PROFIT_EVENTS(
        title = "Take Profit Events",
        subtitle = "TP1 / TP2 / TP3 approaching, hits, and verified partial bookings"
    ),
    BREAK_EVEN_UPDATES(
        title = "Break-Even Updates",
        subtitle = "AI break-even suggestions and confirmed stop moves"
    ),
    PROFIT_LOCK_UPDATES(
        title = "Profit Lock Updates",
        subtitle = "Adaptive Profit Runner continuation and profit floor locks"
    ),
    TRAILING_STOP_UPDATES(
        title = "Trailing Stop Updates",
        subtitle = "Adaptive structural/ATR trailing stop tightening and protected exits"
    ),
    REVERSAL_WARNINGS(
        title = "Reversal Warnings",
        subtitle = "Elevated/critical counter-trend reversal warnings on live positions",
        isCritical = true
    ),
    STOP_LOSS_RISK_EVENTS(
        title = "Stop-Loss & Risk Events",
        subtitle = "Stop-loss approaching/hit, liquidation proximity, high volatility & feed instability",
        isCritical = true
    ),
    FINAL_TRADE_SUMMARIES(
        title = "Final Trade Summaries",
        subtitle = "Verified closed trade net realized PnL, fees, funding, ROI and duration"
    ),
    CLOUD_SCANNER_STATUS(
        title = "Cloud Scanner Status",
        subtitle = "Cloud MTF sync recovery, watch updates and feed reconnection status"
    )
}

enum class TradeAlertType(
    val label: String,
    val description: String,
    val category: NotificationPreferenceCategory = NotificationPreferenceCategory.TAKE_PROFIT_EVENTS,
    val defaultPriority: NotificationEventPriority = NotificationEventPriority.HIGH
) {
    TRADE_ENTRY_CONFIRMED(
        "Trade Entry Confirmed",
        "Fires when you confirm and start tracking a trade",
        NotificationPreferenceCategory.ENTRY_EVENTS,
        NotificationEventPriority.HIGH
    ),
    TP1_APPROACHING(
        "TP1 Approaching",
        "Fires when price enters approaching threshold of TP1",
        NotificationPreferenceCategory.TAKE_PROFIT_EVENTS,
        NotificationEventPriority.MEDIUM
    ),
    TP1_HIT(
        "TP1 Hit",
        "Fires when TP1 target is reached",
        NotificationPreferenceCategory.TAKE_PROFIT_EVENTS,
        NotificationEventPriority.HIGH
    ),
    TP2_APPROACHING(
        "TP2 Approaching",
        "Fires when price enters approaching threshold of TP2",
        NotificationPreferenceCategory.TAKE_PROFIT_EVENTS,
        NotificationEventPriority.MEDIUM
    ),
    TP2_HIT(
        "TP2 Hit",
        "Fires when TP2 target is reached",
        NotificationPreferenceCategory.TAKE_PROFIT_EVENTS,
        NotificationEventPriority.HIGH
    ),
    TP3_APPROACHING(
        "TP3 Approaching",
        "Fires when price enters approaching threshold of TP3",
        NotificationPreferenceCategory.TAKE_PROFIT_EVENTS,
        NotificationEventPriority.MEDIUM
    ),
    TP3_HIT(
        "TP3 Hit",
        "Fires when TP3 target is reached",
        NotificationPreferenceCategory.TAKE_PROFIT_EVENTS,
        NotificationEventPriority.HIGH
    ),
    STOP_LOSS_APPROACHING(
        "Stop Loss Approaching",
        "Fires when price approaches your Stop Loss",
        NotificationPreferenceCategory.STOP_LOSS_RISK_EVENTS,
        NotificationEventPriority.HIGH
    ),
    STOP_LOSS_HIT(
        "Stop Loss Hit",
        "Fires when Stop Loss is breached",
        NotificationPreferenceCategory.STOP_LOSS_RISK_EVENTS,
        NotificationEventPriority.HIGH
    ),
    REVERSAL_WARNING(
        "Reversal Risk Warning",
        "Non-destructive warning when elevated/critical reversal signals oppose an active trade",
        NotificationPreferenceCategory.REVERSAL_WARNINGS,
        NotificationEventPriority.HIGH
    ),
    BREAK_EVEN_TRIGGERED(
        "Break-Even Triggered",
        "Fires when Stop Loss is moved to break-even plus fee buffer",
        NotificationPreferenceCategory.BREAK_EVEN_UPDATES,
        NotificationEventPriority.MEDIUM
    ),
    TRAILING_SL_UPDATED(
        "Trailing SL Updated",
        "Fires when trailing stop loss tightens monotonically",
        NotificationPreferenceCategory.TRAILING_STOP_UPDATES,
        NotificationEventPriority.MEDIUM
    ),
    PROFIT_LOCK_ACTIVATED(
        "Profit Lock Activated",
        "Fires when a profit floor lock is engaged",
        NotificationPreferenceCategory.PROFIT_LOCK_UPDATES,
        NotificationEventPriority.MEDIUM
    ),
    PARTIAL_EXIT_CONFIRMED(
        "Partial Exit Confirmed",
        "Fires when a partial profit-taking milestone is confirmed",
        NotificationPreferenceCategory.TAKE_PROFIT_EVENTS,
        NotificationEventPriority.HIGH
    ),
    CONNECTION_LOST(
        "Connection Lost",
        "Fires when live stream/feed disconnects or turns stale",
        NotificationPreferenceCategory.STOP_LOSS_RISK_EVENTS,
        NotificationEventPriority.HIGH
    ),
    TRACKING_RESTORED(
        "Tracking Restored",
        "Fires when live market feed reconnects cleanly",
        NotificationPreferenceCategory.CLOUD_SCANNER_STATUS,
        NotificationEventPriority.LOW
    ),
    // Extended Phase 3 Lifecycle & Verified Summary Event Types
    SIGNAL_CONFIRMED(
        "Signal Confirmed",
        "Fires when a directional LONG or SHORT setup is confirmed",
        NotificationPreferenceCategory.SIGNAL_CONFIRMATIONS,
        NotificationEventPriority.HIGH
    ),
    ENTRY_ORDER_PLACED(
        "Entry Order Placed",
        "Fires when an entry order is placed on exchange",
        NotificationPreferenceCategory.ENTRY_EVENTS,
        NotificationEventPriority.MEDIUM
    ),
    ENTRY_PARTIALLY_FILLED(
        "Entry Partially Filled",
        "Fires when an entry order receives a partial fill",
        NotificationPreferenceCategory.ENTRY_EVENTS,
        NotificationEventPriority.MEDIUM
    ),
    ENTRY_ORDER_CANCELLED(
        "Entry Order Cancelled",
        "Fires when an unfilled entry order is cancelled",
        NotificationPreferenceCategory.ENTRY_EVENTS,
        NotificationEventPriority.MEDIUM
    ),
    ENTRY_ZONE_MISSED(
        "Entry Zone Missed",
        "Fires when price runs past entry without filling",
        NotificationPreferenceCategory.ENTRY_EVENTS,
        NotificationEventPriority.LOW
    ),
    TP1_PARTIALLY_BOOKED(
        "TP1 Partially Booked",
        "Fires only after verified partial close execution at TP1",
        NotificationPreferenceCategory.TAKE_PROFIT_EVENTS,
        NotificationEventPriority.HIGH
    ),
    TP2_PARTIALLY_BOOKED(
        "TP2 Partially Booked",
        "Fires only after verified partial close execution at TP2",
        NotificationPreferenceCategory.TAKE_PROFIT_EVENTS,
        NotificationEventPriority.HIGH
    ),
    BREAK_EVEN_RECOMMENDED(
        "Break-Even Recommended",
        "AI recommendation to confirm fee-aware Break-Even SL move",
        NotificationPreferenceCategory.BREAK_EVEN_UPDATES,
        NotificationEventPriority.MEDIUM
    ),
    RUNNER_CONTINUATION(
        "Profit Runner Continuation",
        "Adaptive Profit Runner active after verified TP1 booking",
        NotificationPreferenceCategory.PROFIT_LOCK_UPDATES,
        NotificationEventPriority.MEDIUM
    ),
    PROFIT_PROTECTED_EXIT(
        "Profit-Protected Exit",
        "Fires when protected trailing or profit floor exit closes position",
        NotificationPreferenceCategory.TRAILING_STOP_UPDATES,
        NotificationEventPriority.HIGH
    ),
    LIQUIDATION_PROXIMITY_WARNING(
        "Liquidation Proximity Warning",
        "Critical alert when price approaches estimated liquidation buffer",
        NotificationPreferenceCategory.STOP_LOSS_RISK_EVENTS,
        NotificationEventPriority.HIGH
    ),
    HIGH_VOLATILITY_RISK_ALERT(
        "High Volatility Risk",
        "Alert when extreme volatility spikes threaten open risk",
        NotificationPreferenceCategory.STOP_LOSS_RISK_EVENTS,
        NotificationEventPriority.HIGH
    ),
    POSITION_SCALED_IN(
        "Position Scaled In",
        "Fires when verified position size increases",
        NotificationPreferenceCategory.ENTRY_EVENTS,
        NotificationEventPriority.MEDIUM
    ),
    POSITION_REDUCED(
        "Position Reduced",
        "Fires when exchange position size decreases",
        NotificationPreferenceCategory.TAKE_PROFIT_EVENTS,
        NotificationEventPriority.MEDIUM
    ),
    POSITION_CLOSED(
        "Position Closed",
        "Fires when position reaches verified zero remaining quantity",
        NotificationPreferenceCategory.FINAL_TRADE_SUMMARIES,
        NotificationEventPriority.HIGH
    ),
    FINAL_TRADE_SUMMARY(
        "Verified Final Trade Summary",
        "Displays verified entry, avg exit, gross PnL, fees, funding, net realized PnL, ROI & duration",
        NotificationPreferenceCategory.FINAL_TRADE_SUMMARIES,
        NotificationEventPriority.HIGH
    ),
    CLOUD_SCANNER_STATUS(
        "Cloud Scanner Status",
        "Quiet status notifications for Cloud Scanner syncs",
        NotificationPreferenceCategory.CLOUD_SCANNER_STATUS,
        NotificationEventPriority.LOW
    )
}

data class ContractSpecification(
    val tickSize: Double = 0.01,
    val stepSize: Double = 0.001,
    val minQty: Double = 0.001,
    val contractMultiplier: Double = 1.0
)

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

data class TradeEventRecord(
    val id: String,
    val eventType: String,
    val title: String,
    val detail: String,
    val price: Double?,
    val priceSource: TradePriceSource?,
    val timestampMillis: Long
)

data class VerifiedFinalTradeSummary(
    val summaryId: String,
    val tradeId: String,
    val signalId: String? = null,
    val symbol: String,
    val direction: TradeDirection,
    val timeframeCode: String,
    val entryPrice: Double,
    val averageExitPrice: Double,
    val closedQuantity: Double,
    val leverage: Int,
    val grossPnlUsd: Double,
    val feesUsd: Double,
    val fundingUsd: Double,
    val netRealizedPnlUsd: Double,
    val roiPct: Double,
    val durationMillis: Long,
    val exitReason: String,
    val finalStatus: String = "VERIFIED CLOSED",
    val isExchangeVerified: Boolean = false,
    val closedAtMillis: Long
)

data class TradeNotificationPreferences(
    val approachingThresholdPct: Double = 10.0,
    val useMarkPriceForStopLoss: Boolean = true,
    val targetPriceSource: TradePriceSource = TradePriceSource.LAST_PRICE,
    val enabledAlertTypes: Set<String> = TradeAlertType.entries.map { it.name }.toSet(),
    val signalConfirmationsEnabled: Boolean = true,
    val entryEventsEnabled: Boolean = true,
    val takeProfitEventsEnabled: Boolean = true,
    val breakEvenUpdatesEnabled: Boolean = true,
    val profitLockUpdatesEnabled: Boolean = true,
    val trailingStopUpdatesEnabled: Boolean = true,
    val reversalWarningsEnabled: Boolean = true,
    val stopLossRiskEventsEnabled: Boolean = true,
    val finalTradeSummariesEnabled: Boolean = true,
    val cloudScannerStatusEnabled: Boolean = true,
    val migratedV2Categories: Boolean = true
) {
    fun isCategoryEnabled(category: NotificationPreferenceCategory): Boolean = when (category) {
        NotificationPreferenceCategory.SIGNAL_CONFIRMATIONS -> signalConfirmationsEnabled
        NotificationPreferenceCategory.ENTRY_EVENTS -> entryEventsEnabled
        NotificationPreferenceCategory.TAKE_PROFIT_EVENTS -> takeProfitEventsEnabled
        NotificationPreferenceCategory.BREAK_EVEN_UPDATES -> breakEvenUpdatesEnabled
        NotificationPreferenceCategory.PROFIT_LOCK_UPDATES -> profitLockUpdatesEnabled
        NotificationPreferenceCategory.TRAILING_STOP_UPDATES -> trailingStopUpdatesEnabled
        NotificationPreferenceCategory.REVERSAL_WARNINGS -> reversalWarningsEnabled
        NotificationPreferenceCategory.STOP_LOSS_RISK_EVENTS -> stopLossRiskEventsEnabled
        NotificationPreferenceCategory.FINAL_TRADE_SUMMARIES -> finalTradeSummariesEnabled
        NotificationPreferenceCategory.CLOUD_SCANNER_STATUS -> cloudScannerStatusEnabled
    }

    fun isEnabled(type: TradeAlertType): Boolean {
        if (!isCategoryEnabled(type.category)) return false
        return type.name in enabledAlertTypes
    }

    fun withCategoryEnabled(
        category: NotificationPreferenceCategory,
        enabled: Boolean
    ): TradeNotificationPreferences {
        val categoryTypes = TradeAlertType.entries
            .filter { it.category == category }
            .map { it.name }
            .toSet()
        val updatedSet = if (enabled) {
            enabledAlertTypes + categoryTypes
        } else {
            enabledAlertTypes - categoryTypes
        }
        return when (category) {
            NotificationPreferenceCategory.SIGNAL_CONFIRMATIONS -> copy(signalConfirmationsEnabled = enabled, enabledAlertTypes = updatedSet, migratedV2Categories = true)
            NotificationPreferenceCategory.ENTRY_EVENTS -> copy(entryEventsEnabled = enabled, enabledAlertTypes = updatedSet, migratedV2Categories = true)
            NotificationPreferenceCategory.TAKE_PROFIT_EVENTS -> copy(takeProfitEventsEnabled = enabled, enabledAlertTypes = updatedSet, migratedV2Categories = true)
            NotificationPreferenceCategory.BREAK_EVEN_UPDATES -> copy(breakEvenUpdatesEnabled = enabled, enabledAlertTypes = updatedSet, migratedV2Categories = true)
            NotificationPreferenceCategory.PROFIT_LOCK_UPDATES -> copy(profitLockUpdatesEnabled = enabled, enabledAlertTypes = updatedSet, migratedV2Categories = true)
            NotificationPreferenceCategory.TRAILING_STOP_UPDATES -> copy(trailingStopUpdatesEnabled = enabled, enabledAlertTypes = updatedSet, migratedV2Categories = true)
            NotificationPreferenceCategory.REVERSAL_WARNINGS -> copy(reversalWarningsEnabled = enabled, enabledAlertTypes = updatedSet, migratedV2Categories = true)
            NotificationPreferenceCategory.STOP_LOSS_RISK_EVENTS -> copy(stopLossRiskEventsEnabled = enabled, enabledAlertTypes = updatedSet, migratedV2Categories = true)
            NotificationPreferenceCategory.FINAL_TRADE_SUMMARIES -> copy(finalTradeSummariesEnabled = enabled, enabledAlertTypes = updatedSet, migratedV2Categories = true)
            NotificationPreferenceCategory.CLOUD_SCANNER_STATUS -> copy(cloudScannerStatusEnabled = enabled, enabledAlertTypes = updatedSet, migratedV2Categories = true)
        }
    }
}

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
    val timestampMillis: Long,
    val priority: NotificationEventPriority = alertType.defaultPriority,
    val eventVersion: Int = 1,
    val finalSummary: VerifiedFinalTradeSummary? = null
)

data class TradeEvaluationOutcome(
    val updatedTrade: TrackedTradeRecord,
    val notifications: List<TradeNotificationEvent>,
    val rejectedReason: String? = null
)
