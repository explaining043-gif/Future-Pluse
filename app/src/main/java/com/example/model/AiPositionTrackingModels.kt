package com.example.model

enum class AiPositionDecisionState(val label: String, val description: String) {
    HEALTHY(
        label = "HEALTHY",
        description = "Trend and market structure fully support the position"
    ),
    PROFIT_PROTECTION(
        label = "PROFIT PROTECTION",
        description = "Protect accumulated profits with break-even or trailing stops"
    ),
    CAUTION(
        label = "CAUTION",
        description = "Position conditions are weakening; monitor closely"
    ),
    REVERSAL_WARNING(
        label = "REVERSAL WARNING",
        description = "Evidence of possible directional reversal detected"
    ),
    EXIT_RECOMMENDED(
        label = "EXIT RECOMMENDED",
        description = "Existing position thesis is invalidated by market structure"
    ),
    CRITICAL_RISK(
        label = "CRITICAL RISK",
        description = "Immediate significant risk or liquidation proximity detected"
    );

    val isUrgent: Boolean
        get() = this == REVERSAL_WARNING || this == EXIT_RECOMMENDED || this == CRITICAL_RISK
}

data class AiPositionEvaluation(
    val positionKey: String,
    val symbol: String,
    val side: ProfitPositionSide,
    val size: Double,
    val avgEntryPrice: Double,
    val markPrice: Double,
    val leverage: Double,
    val unrealisedPnlUsd: Double,
    val roiPct: Double,
    val liqPrice: Double?,
    val stopLoss: Double?,
    val takeProfit: Double?,
    val decisionState: AiPositionDecisionState,
    val trendHealth: String,
    val reversalRiskLevel: ReversalRiskLevel,
    val profitProtectionAdvice: String,
    val riskLevel: String,
    val explanation: String,
    val supportingEvidence: List<String>,
    val relevantTimeframe: String,
    val recommendedAction: String,
    val analyzedAtMillis: Long,
    val marketCategory: String = "Futures Perpetual",
    val positionId: String = "${symbol}_${side.name}_0",
    val signalId: String? = null,
    val timeframe: String = relevantTimeframe
)
