package com.example.model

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
        subtitle = "Tracked positions opened, confirmed, scaled or synced",
        isCritical = true
    ),
    TAKE_PROFIT_EVENTS(
        title = "Take Profit & Progressive Exits",
        subtitle = "Profit milestones, runner checkpoints & confirmed partial bookings"
    ),
    BREAK_EVEN_UPDATES(
        title = "Break-Even Updates",
        subtitle = "Fee-aware net break-even suggestions and confirmed stop moves"
    ),
    PROFIT_LOCK_UPDATES(
        title = "Profit Lock & Giveback Protection",
        subtitle = "Adaptive Profit Runner continuation, extended trend & giveback protection"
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
        subtitle = "Verified closed position net realized PnL, fees, funding & ROI"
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
        "Position Tracking Started",
        "Fires when a tracked position opens or is confirmed",
        NotificationPreferenceCategory.ENTRY_EVENTS,
        NotificationEventPriority.HIGH
    ),
    TP1_APPROACHING(
        "Profit Zone Approaching",
        "Fires when price enters approaching threshold of next profit target",
        NotificationPreferenceCategory.TAKE_PROFIT_EVENTS,
        NotificationEventPriority.MEDIUM
    ),
    TP1_HIT(
        "Profit Milestone Reached",
        "Fires when an adaptive profit checkpoint is reached",
        NotificationPreferenceCategory.TAKE_PROFIT_EVENTS,
        NotificationEventPriority.HIGH
    ),
    TP2_APPROACHING(
        "TP2 Approaching",
        "Fires when price approaches TP2",
        NotificationPreferenceCategory.TAKE_PROFIT_EVENTS,
        NotificationEventPriority.MEDIUM
    ),
    TP2_HIT(
        "TP2 Reached",
        "Fires when TP2 target is reached",
        NotificationPreferenceCategory.TAKE_PROFIT_EVENTS,
        NotificationEventPriority.HIGH
    ),
    TP3_APPROACHING(
        "TP3 Approaching",
        "Fires when price approaches TP3",
        NotificationPreferenceCategory.TAKE_PROFIT_EVENTS,
        NotificationEventPriority.MEDIUM
    ),
    TP3_HIT(
        "TP3 Reached",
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
        "Stop Loss Reached",
        "Fires when Stop Loss is breached",
        NotificationPreferenceCategory.STOP_LOSS_RISK_EVENTS,
        NotificationEventPriority.HIGH
    ),
    REVERSAL_WARNING(
        "Reversal Risk Warning",
        "Alert when elevated/critical reversal signals oppose an open position",
        NotificationPreferenceCategory.REVERSAL_WARNINGS,
        NotificationEventPriority.HIGH
    ),
    BREAK_EVEN_TRIGGERED(
        "Break-Even Confirmed",
        "Fires when Stop Loss moves to fee-aware break-even",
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
        "Fires when profit giveback protection or profit lock triggers",
        NotificationPreferenceCategory.PROFIT_LOCK_UPDATES,
        NotificationEventPriority.MEDIUM
    ),
    PARTIAL_EXIT_CONFIRMED(
        "Partial Exit Confirmed",
        "Fires when user confirms a partial profit booking",
        NotificationPreferenceCategory.TAKE_PROFIT_EVENTS,
        NotificationEventPriority.HIGH
    ),
    CONNECTION_LOST(
        "Connection Lost",
        "Fires when live market feed disconnects or turns stale",
        NotificationPreferenceCategory.STOP_LOSS_RISK_EVENTS,
        NotificationEventPriority.HIGH
    ),
    TRACKING_RESTORED(
        "Tracking Restored",
        "Fires when live market feed reconnects cleanly",
        NotificationPreferenceCategory.CLOUD_SCANNER_STATUS,
        NotificationEventPriority.LOW
    ),
    SIGNAL_CONFIRMED(
        "Signal Confirmed",
        "Fires when a directional LONG or SHORT setup is confirmed",
        NotificationPreferenceCategory.SIGNAL_CONFIRMATIONS,
        NotificationEventPriority.HIGH
    ),
    ENTRY_ORDER_PLACED(
        "Position Action Pending",
        "Fires when a position action awaits confirmation",
        NotificationPreferenceCategory.ENTRY_EVENTS,
        NotificationEventPriority.MEDIUM
    ),
    ENTRY_PARTIALLY_FILLED(
        "Position Partially Updated",
        "Fires when an execution fills partially",
        NotificationPreferenceCategory.ENTRY_EVENTS,
        NotificationEventPriority.MEDIUM
    ),
    ENTRY_ORDER_CANCELLED(
        "Action Cancelled",
        "Fires when a pending confirmation is cancelled",
        NotificationPreferenceCategory.ENTRY_EVENTS,
        NotificationEventPriority.MEDIUM
    ),
    ENTRY_ZONE_MISSED(
        "Entry Zone Missed",
        "Fires when price runs past setup zone",
        NotificationPreferenceCategory.ENTRY_EVENTS,
        NotificationEventPriority.LOW
    ),
    TP1_PARTIALLY_BOOKED(
        "TP1 Partially Booked",
        "Fires after confirmed partial close at TP1",
        NotificationPreferenceCategory.TAKE_PROFIT_EVENTS,
        NotificationEventPriority.HIGH
    ),
    TP2_PARTIALLY_BOOKED(
        "TP2 Partially Booked",
        "Fires after confirmed partial close at TP2",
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
        "Adaptive Profit Runner active after partial booking",
        NotificationPreferenceCategory.PROFIT_LOCK_UPDATES,
        NotificationEventPriority.MEDIUM
    ),
    PROFIT_PROTECTED_EXIT(
        "Profit-Protected Exit",
        "Fires when protected trailing or reversal exit closes position",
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
        "Fires when tracked position size increases",
        NotificationPreferenceCategory.ENTRY_EVENTS,
        NotificationEventPriority.MEDIUM
    ),
    POSITION_REDUCED(
        "Position Reduced",
        "Fires when remaining position size decreases",
        NotificationPreferenceCategory.TAKE_PROFIT_EVENTS,
        NotificationEventPriority.MEDIUM
    ),
    POSITION_CLOSED(
        "Position Closed",
        "Fires when position reaches zero remaining quantity",
        NotificationPreferenceCategory.FINAL_TRADE_SUMMARIES,
        NotificationEventPriority.HIGH
    ),
    FINAL_TRADE_SUMMARY(
        "Final Trade Summary",
        "Displays verified entry, avg exit, gross PnL, fees, funding & net realized PnL",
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

data class MarketPriceTick(
    val symbol: String,
    val lastPrice: Double?,
    val markPrice: Double?,
    val timestampMillis: Long,
    val source: TrackingConnectionStatus
)
