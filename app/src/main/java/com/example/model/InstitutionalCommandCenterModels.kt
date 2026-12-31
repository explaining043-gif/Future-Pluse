package com.example.model

/**
 * Institutional AI Trading & Professional Trade Management UI models.
 *
 * Strictly additive: preserves all existing AutoManagement, ORION, ATLAS,
 * and TRITON models without altering their behavior.
 *
 * Default permission mode is ADVISORY_ONLY (all granular auto toggles false).
 */
data class GranularTradePermissions(
    val allowPartialTp: Boolean = false,
    val allowSlAdjustment: Boolean = false,
    val allowBreakEven: Boolean = false,
    val allowTrailingSl: Boolean = false,
    val allowFullExit: Boolean = false
) {
    val hasAnyAutoPermission: Boolean
        get() = allowPartialTp || allowSlAdjustment || allowBreakEven || allowTrailingSl || allowFullExit

    val modeLabel: String
        get() = when {
            !hasAnyAutoPermission -> "ADVISORY_ONLY"
            allowPartialTp && allowSlAdjustment && allowBreakEven && allowTrailingSl && allowFullExit -> "FULL_AUTO"
            else -> "PARTIAL_AUTO"
        }

    val modeDisplayName: String
        get() = when (modeLabel) {
            "FULL_AUTO" -> "FULL AUTO"
            "PARTIAL_AUTO" -> "PARTIAL AUTO"
            else -> "ADVISORY ONLY"
        }

    val enabledCount: Int
        get() = listOf(
            allowPartialTp,
            allowSlAdjustment,
            allowBreakEven,
            allowTrailingSl,
            allowFullExit
        ).count { it }

    companion object {
        val ADVISORY_ONLY = GranularTradePermissions()
    }
}

data class ExchangeAccountRiskUi(
    val exchange: AutoExchangeId,
    val environment: AutoExchangeEnvironment,
    val connected: Boolean,
    val openPositionsCount: Int,
    val longPositionsCount: Int,
    val shortPositionsCount: Int,
    val grossNotionalUsd: Double?,
    val accountEquityUsd: Double?, // Kept strictly separate per exchange
    val availableMarginUsd: Double?, // Kept strictly separate per exchange
    val usedMarginUsd: Double?,
    val avgLeverage: Double?,
    val maxPositionLeverage: Double?,
    val unrealizedPnlUsd: Double?,
    val estimatedDrawdownPct: Double?,
    val liquidationProximityWarning: Boolean
)

data class CorrelatedExposureGroupUi(
    val groupKey: String,
    val symbols: List<String>,
    val exchanges: List<String>,
    val direction: String,
    val positionCount: Int,
    val totalNotionalUsd: Double,
    val warning: String
)

data class PortfolioRiskUi(
    val accounts: List<ExchangeAccountRiskUi> = emptyList(),
    val totalOpenPositions: Int = 0,
    val aggregateLongCount: Int = 0,
    val aggregateShortCount: Int = 0,
    val netDirectionalBias: String = "FLAT",
    val aggregateNotionalUsd: Double = 0.0,
    val correlatedGroups: List<CorrelatedExposureGroupUi> = emptyList(),
    val riskLevel: String = "NORMAL",
    val blocksNewEntries: Boolean = false,
    val warnings: List<String> = emptyList(),
    val evaluatedAtMs: Long = 0L
)

data class MarketEmergencyUi(
    val level: String = "NORMAL",
    val activeTriggers: List<String> = emptyList(),
    val suspendNewEntries: Boolean = false,
    val elevateMonitoringPriority: Boolean = false,
    val preserveExistingSlTp: Boolean = true,
    val neverAutoCloseWithoutPermission: Boolean = true,
    val recommendedMonitoringIntervalSec: Int = 60,
    val summary: String = "Market conditions nominal. Existing SL/TP protection running normally.",
    val reasons: List<String> = emptyList(),
    val evaluatedAtMs: Long = 0L
) {
    val isAlertActive: Boolean
        get() = !level.equals("NORMAL", ignoreCase = true)
}

data class SystemHealthComponentUi(
    val id: String,
    val label: String,
    val status: String, // HEALTHY | DEGRADED | DOWN | NOT_CONFIGURED | UNKNOWN
    val latencyMs: Long? = null, // Null when unmeasured (never fabricated)
    val lastCheckedAtMs: Long? = null,
    val lastSuccessAtMs: Long? = null,
    val detail: String = "",
    val selfHealingHint: String? = null
)

data class SystemHealthUi(
    val overallStatus: String = "UNKNOWN",
    val components: List<SystemHealthComponentUi> = emptyList(),
    val degradedComponents: List<String> = emptyList(),
    val evaluatedAtMs: Long = 0L
)
