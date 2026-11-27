package com.example.model

import com.squareup.moshi.JsonClass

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

@JsonClass(generateAdapter = true)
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

@JsonClass(generateAdapter = true)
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
    val triggeredAtMillis: Long
) {
    val direction: SignalDirection
        get() = SignalDirection.entries.firstOrNull { it.name == directionName } ?: SignalDirection.NEUTRAL
}

@JsonClass(generateAdapter = true)
data class AlertPreferences(
    val notificationsEnabled: Boolean = true,
    val autoWatchlistAlerts: Boolean = true,
    val strongSignalsOnly: Boolean = false,
    val cooldownMinutes: Int = 15,
    val backgroundMonitorActive: Boolean = false
)
