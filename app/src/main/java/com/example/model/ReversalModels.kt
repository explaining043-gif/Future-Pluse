package com.example.model

import com.squareup.moshi.JsonClass

enum class ReversalRiskLevel(
    val label: String,
    val severityRank: Int,
    val minScore: Int,
    val maxScore: Int
) {
    LOW("Low Reversal Risk", 1, 0, 29),
    MODERATE("Moderate Reversal Risk", 2, 30, 49),
    ELEVATED("Elevated Reversal Risk", 3, 50, 69),
    HIGH("High Reversal Risk", 4, 70, 84),
    CRITICAL("Critical Reversal Risk", 5, 85, 100);

    companion object {
        fun fromScore(score: Int): ReversalRiskLevel {
            val s = score.coerceIn(0, 100)
            return when {
                s >= 85 -> CRITICAL
                s >= 70 -> HIGH
                s >= 50 -> ELEVATED
                s >= 30 -> MODERATE
                else -> LOW
            }
        }
    }
}

enum class ReversalLifecycleState(val label: String) {
    NORMAL("Normal"),
    EARLY_WARNING("Early Warning"),
    REVERSAL_DEVELOPING("Reversal Developing"),
    REVERSAL_CONFIRMED("Reversal Confirmed"),
    INVALIDATED("Invalidated")
}

enum class ReversalDirection(val label: String) {
    BEARISH_REVERSAL("Bearish Reversal"),
    BULLISH_REVERSAL("Bullish Reversal"),
    NONE("No Reversal Bias")
}

data class ExhaustionFactor(
    val factorName: String,
    val weightPct: Double,
    val isTriggered: Boolean,
    val description: String,
    val direction: ReversalDirection = ReversalDirection.NONE,
    val isStructuralOrTrapTrigger: Boolean = false,
    val category: String = "Momentum"
)

data class ReversalGuidance(
    val pendingSetupAction: String,
    val activeTradeGuidance: String,
    val autoModifiedActiveTrade: Boolean = false
)

data class TrendReversalAnalysis(
    val timeframe: Timeframe,
    val isBullishExhaustion: Boolean, // Bullish trend exhausting -> bearish reversal risk (threatens LONG)
    val isBearishExhaustion: Boolean, // Bearish trend exhausting -> bullish reversal risk (threatens SHORT)
    val reversalRiskScore: Int, // 0..100
    val riskLevel: ReversalRiskLevel,
    val confirmedReversal: Boolean,
    val invalidationTriggered: Boolean,
    val invalidationReason: String?,
    val exhaustionFactors: List<ExhaustionFactor>,
    val opposingConfirmationReady: Boolean,
    val summary: String,
    val symbol: String = "",
    val lifecycleState: ReversalLifecycleState = ReversalLifecycleState.NORMAL,
    val reversalDirection: ReversalDirection = ReversalDirection.NONE,
    val bullishReversalScore: Int = 0, // Downtrend exhausting -> bullish reversal pressure (0..100)
    val bearishReversalScore: Int = 0, // Uptrend exhausting -> bearish reversal pressure (0..100)
    val supportingEvidence: List<String> = emptyList(),
    val conflictingFactors: List<String> = emptyList(),
    val missingIndicators: List<String> = emptyList(),
    val confirmationTimeframe: Timeframe = timeframe,
    val invalidationPrice: Double? = null,
    val invalidationCondition: String? = null,
    val evaluatedAtCandleMillis: Long = 0L,
    val evaluatedAtMillis: Long = 0L,
    val dataQuality: ModuleDataQuality = ModuleDataQuality.VALID,
    val pendingSetupAction: String = "No pending setup reversal impact.",
    val activeTradeWarning: String? = null,
    val guidance: ReversalGuidance = ReversalGuidance(
        pendingSetupAction = "No pending setup reversal impact.",
        activeTradeGuidance = "Tracking Only — no active reversal warning.",
        autoModifiedActiveTrade = false
    )
)

@JsonClass(generateAdapter = true)
data class PersistedReversalStateRecord(
    val key: String,
    val symbol: String,
    val timeframeCode: String,
    val tradeId: String? = null,
    val lifecycleStateName: String,
    val reversalDirectionName: String,
    val riskLevelName: String,
    val reversalRiskScore: Int,
    val bullishReversalScore: Int = 0,
    val bearishReversalScore: Int = 0,
    val confirmedReversal: Boolean = false,
    val invalidationTriggered: Boolean = false,
    val invalidationReason: String? = null,
    val invalidationPrice: Double? = null,
    val invalidationCondition: String? = null,
    val evaluatedAtCandleMillis: Long = 0L,
    val updatedAtMillis: Long = 0L,
    val lastNotifiedAtMillis: Long = 0L,
    val lastNotifiedStateKey: String? = null,
    val supportingEvidence: List<String> = emptyList()
)

@JsonClass(generateAdapter = true)
data class PersistedReversalSnapshot(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val revision: Long = 0L,
    val states: Map<String, PersistedReversalStateRecord> = emptyMap(),
    val alertCooldowns: Map<String, Long> = emptyMap(),
    val updatedAtMillis: Long = 0L
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

enum class ReversalLoadStatus {
    EMPTY,
    LOADED,
    RECOVERED_FROM_CORRUPTION
}

data class ReversalLoadResult(
    val snapshot: PersistedReversalSnapshot,
    val status: ReversalLoadStatus,
    val droppedInvalidRecords: Int = 0
)
