package com.example.model

data class PersistedSignalRecord(
    val signalId: String,
    val dedupeId: String,
    val symbol: String,
    val timeframeCode: String,
    val directionName: String,
    val signalStateName: String,
    val createdAtMillis: Long,
    val candleConfirmationTimeMillis: Long,
    val expiresAtMillis: Long,
    val lastEvaluatedAtMillis: Long,
    val entryPrice: Double,
    val stopLoss: Double,
    val takeProfit1: Double,
    val takeProfit2: Double,
    val takeProfit3: Double,
    val confluenceScore: Int,
    val scoreThreshold: Int,
    val signalQualityName: String,
    val positionSizeUnits: Double,
    val notionalUsd: Double,
    val requiredMarginUsd: Double,
    val estLiquidationPrice: Double,
    val estLiquidationDistancePct: Double,
    val grossRiskRewardTp1: Double,
    val grossRiskRewardTp2: Double,
    val netRiskRewardTp1: Double,
    val netRiskRewardTp2: Double,
    val roundTripFeeAndSlippagePct: Double,
    val estimatedFundingCostPct: Double,
    val netRiskDollar: Double,
    val calibratedWinProbabilityPct: Int? = null,
    val calibrationSampleCount: Int = 0,
    val calibrationSampleNote: String = "",
    val invalidationReason: String? = null,
    val invalidatedAtMillis: Long? = null,
    val modeName: String = AnalysisMode.HIGH_ACCURACY.name,
    val signalVersion: Int = 1,
    val lifecycleDecisionName: String = SignalLifecycleDecision.CONFIRMED.name,
    val marketCategory: String = "Futures Perpetual"
)

data class PersistedSignalCooldown(
    val key: String,
    val symbol: String,
    val timeframeCode: String,
    val lastSignalId: String,
    val lastConfirmedAtMillis: Long,
    val cooldownExpiresAtMillis: Long,
    val isCooldownActive: Boolean = true
)

data class PersistedSignalStabilitySnapshot(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val revision: Long = 0L,
    val records: Map<String, PersistedSignalRecord> = emptyMap(),
    val cooldowns: Map<String, PersistedSignalCooldown> = emptyMap(),
    val history: List<PersistedSignalRecord> = emptyList(),
    val processedDedupeIds: List<String> = emptyList(),
    val updatedAtMillis: Long = 0L
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

enum class SignalStabilityLoadStatus {
    EMPTY,
    LOADED,
    MIGRATED,
    RECOVERED_FROM_CORRUPTION
}

data class SignalStabilityLoadResult(
    val snapshot: PersistedSignalStabilitySnapshot,
    val status: SignalStabilityLoadStatus,
    val droppedInvalidRecords: Int = 0
)

data class SignalStabilityRestoreStatus(
    val restored: Boolean,
    val activeConfirmedCount: Int = 0,
    val expiredOnRestoreCount: Int = 0,
    val terminalHistoryCount: Int = 0,
    val restoredCooldownCount: Int = 0,
    val loadStatus: SignalStabilityLoadStatus = SignalStabilityLoadStatus.EMPTY,
    val droppedInvalidRecords: Int = 0,
    val needsPersistenceCleanup: Boolean = false
)
