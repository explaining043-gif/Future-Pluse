package com.example.model

enum class AlertTriggerCondition(val label: String, val requiresTargetPrice: Boolean = false) {
    STRONG_LONG("Strong Long Signal"),
    STRONG_SHORT("Strong Short Signal"),
    ANY_DIRECTIONAL("Any Long / Short Signal"),
    RSI_OVERSOLD("RSI Oversold (< 30)"),
    RSI_OVERBOUGHT("RSI Overbought (> 70)"),
    PRICE_ABOVE("Price Crosses Above", requiresTargetPrice = true),
    PRICE_BELOW("Price Crosses Below", requiresTargetPrice = true);

    companion object {
        fun fromName(name: String?): AlertTriggerCondition =
            entries.firstOrNull { it.name == name } ?: ANY_DIRECTIONAL
    }
}

data class SignalAlertRule(
    val id: String,
    val symbol: String,
    val timeframeCode: String,
    val conditionName: String,
    val targetPrice: Double? = null,
    val minConfidencePct: Int = 55,
    val enabled: Boolean = true,
    val createdAtMillis: Long = System.currentTimeMillis()
) {
    val condition: AlertTriggerCondition
        get() = AlertTriggerCondition.fromName(conditionName)

    val timeframe: Timeframe
        get() = Timeframe.fromCode(timeframeCode)
}

enum class SignalAlertCategory(val label: String) {
    NORMAL_SIGNAL_UPDATE("Signal Update"),
    ENTRY_SIGNAL("Entry Signal"),
    CONFIRMED_REVERSAL("Confirmed Reversal"),
    POSITION_INVALIDATION("Position Invalidation"),
    EMERGENCY_RISK_WARNING("Emergency Risk Warning")
}

data class TriggeredAlertEvent(
    val id: String,
    val symbol: String,
    val timeframeCode: String,
    val title: String,
    val message: String,
    val directionName: String,
    val triggerPrice: Double,
    val stopLoss: Double,
    val takeProfit1: Double,
    val confidencePct: Int,
    val triggeredAtMillis: Long,
    val signalId: String? = null,
    val outboxEventId: String? = null,
    val entryZoneLow: Double? = null,
    val entryZoneHigh: Double? = null,
    val takeProfit2: Double? = null,
    val takeProfit3: Double? = null,
    val signalReason: String? = null,
    val invalidationCondition: String? = null,
    val scoreSummary: String? = null,
    val timeframeSummaryText: String? = null,
    val expiresAtMillis: Long? = null,
    val isMissedSync: Boolean = false,
    val alertCategory: SignalAlertCategory = SignalAlertCategory.NORMAL_SIGNAL_UPDATE,
    val signalVersion: Int = 1,
    val marketCategory: String = "Futures Perpetual",
    val eventType: String? = null,
    val eventVersion: Int = 1,
    val exchange: String = "Bybit",
    val coinImageUrl: String? = null,
    val engineId: String = "ATLAS",
    val engineVersion: String = "v4-adaptive-persistence",
    val configurationVersion: String = "atlas-cfg-1.0.0",
    val selectionRevision: Long = 1L
) {
    val direction: SignalDirection
        get() = SignalDirection.entries.firstOrNull { it.name == directionName } ?: SignalDirection.NEUTRAL
}

data class AlertPreferences(
    val notificationsEnabled: Boolean = true,
    val autoWatchlistAlerts: Boolean = true,
    val strongSignalsOnly: Boolean = false,
    val cooldownMinutes: Int = 15,
    val backgroundMonitorActive: Boolean = false
)
