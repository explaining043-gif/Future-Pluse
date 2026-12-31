package com.example.model

enum class AutoExchangeId(val displayName: String) {
    BINANCE("Binance"),
    BYBIT("Bybit");

    companion object {
        fun fromRaw(raw: String?): AutoExchangeId =
            if (raw?.trim()?.uppercase() == "BINANCE") BINANCE else BYBIT
    }
}

enum class AutoExchangeEnvironment(val label: String) {
    DEMO("DEMO"),
    TESTNET("TESTNET"),
    LIVE("LIVE");

    companion object {
        fun fromRaw(raw: String?): AutoExchangeEnvironment =
            when (raw?.trim()?.uppercase()) {
                "LIVE" -> LIVE
                "DEMO", "BYBIT_DEMO" -> DEMO
                else -> TESTNET
            }
    }
}

enum class AutoManagementEventType(val defaultTitle: String) {
    POSITION_DETECTED("Position Detected"),
    AUTO_MANAGEMENT_ENABLED("Auto Management Enabled"),
    TP1_COMPLETED("TP1 Completed"),
    TP2_COMPLETED("TP2 Completed"),
    TP3_COMPLETED("TP3 Completed"),
    BREAK_EVEN_ACTIVATED("Break-Even Activated"),
    TRAILING_STOP_UPDATED("Trailing Stop Updated"),
    PARTIAL_CLOSE_COMPLETED("Partial Close Completed"),
    FINAL_POSITION_CLOSED("Final Position Closed"),
    STOP_LOSS_HIT("Stop Loss Hit"),
    EXECUTION_FAILED("Execution Failed"),
    EXCHANGE_DISCONNECTED("Exchange Disconnected"),
    AUTOMATION_SUSPENDED("Automation Suspended"),
    EMERGENCY_STOP_ACTIVATED("Emergency Stop Activated");

    companion object {
        fun fromRaw(raw: String?): AutoManagementEventType? =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
    }
}

/**
 * Default-OFF Auto Management Settings.
 * Every execution switch defaults strictly to false.
 */
data class AutoManagementSettings(
    val globalEnabled: Boolean = false,
    val binanceEnabled: Boolean = false,
    val bybitEnabled: Boolean = false,
    val emergencyStop: Boolean = false,
    val automationPauseLock: Boolean = false,
    val passiveTrackingEnabled: Boolean = true,
    val environment: AutoExchangeEnvironment = AutoExchangeEnvironment.TESTNET,
    val liveTradingAuthorized: Boolean = false,
    val testnetValidationPassed: Boolean = false,
    val tp1Pct: Double = 30.0,
    val tp2Pct: Double = 30.0,
    val tp3Pct: Double = 20.0,
    val runnerPct: Double = 20.0,
    val breakEvenTriggerR: Double = 1.0,
    val trailingMode: String = "HYBRID"
)

/**
 * Client-safe metadata for server-side encrypted exchange credentials.
 * Never contains plaintext API keys or secrets.
 */
data class ExchangeCredentialMetadata(
    val exchange: AutoExchangeId,
    val environment: AutoExchangeEnvironment,
    val apiKeyMasked: String,
    val connectionStatus: String,
    val positionMode: String? = null,
    val tradeOnlyConfirmed: Boolean = false,
    val withdrawalsDisabledConfirmed: Boolean = false,
    val lastVerifiedAt: String? = null,
    val lastError: String? = null,
    val migratedFromDevice: Boolean = false
)

/**
 * Lightweight descriptor of an exchange credential already saved in Bot Config so
 * Auto Management can offer a one-tap credential picker without forcing re-entry.
 */
data class SavedBotConfigCredential(
    val exchangeType: String,
    val exchange: AutoExchangeId,
    val environment: AutoExchangeEnvironment,
    val label: String,
    val maskedKey: String,
    val apiKey: String,
    val apiSecret: String
)

data class ManagedPositionItem(
    val positionKey: String,
    val exchange: AutoExchangeId,
    val environment: AutoExchangeEnvironment,
    val symbol: String,
    val side: String,
    val positionIdx: Int = 0,
    val positionMode: String = "ONE_WAY",
    val autoManageEnabled: Boolean = false,
    val lifecycleStatus: String = "DETECTED",
    val syncStatus: String = "VERIFIED",
    val originalAuthorizedQty: Double = 0.0,
    val confirmedRemainingQty: Double = 0.0,
    val executedPartialQty: Double = 0.0,
    val entryPrice: Double = 0.0,
    val markPrice: Double = 0.0,
    val leverage: Double = 1.0,
    val unrealizedPnlUsd: Double = 0.0,
    val realizedPnlUsd: Double = 0.0,
    val exchangeStopLoss: Double? = null,
    val exchangeTakeProfit: Double? = null,
    val liquidationPrice: Double? = null,
    val tp1Completed: Boolean = false,
    val tp2Completed: Boolean = false,
    val tp3Completed: Boolean = false,
    val breakEvenActivated: Boolean = false,
    val netBreakEvenPrice: Double? = null,
    val trailingStopPrice: Double? = null,
    val trailingMode: String = "HYBRID",
    val lastAiAction: String? = null,
    val lastAiConfidencePct: Double? = null,
    val lastAiStatus: String? = null,
    val lastAiSummary: String? = null,
    val lastExecutionStatus: String? = null,
    val lastExecutionMessage: String? = null,
    val suggestedSl: Double? = null,
    val suggestedTp1: Double? = null,
    val suggestedTp2: Double? = null,
    val suggestedTp3: Double? = null,
    val trendBias: String? = null,
    val trendStrength: Double? = null,
    val reversalRisk: Double? = null,
    val trendSummary: String? = null,
    val closedAtMs: Long? = null,
    val smartState: String? = null,
    val currentRoiPct: Double? = null,
    val maxAchievedRoiPct: Double? = null,
    val givebackRoiPct: Double? = null,
    val givebackUsd: Double? = null,
    val profitProtectionScore: Double? = null,
    val dataConfidenceScore: Double? = null,
    val slConfirmed: Boolean = false,
    val tpConfirmed: Boolean = false,
    val profitLockActive: Boolean = false,
    val protectionFailureReason: String? = null,
    val lastReconciledAtMs: Long? = null,
    val smartPlanVersion: Int = 0,
    val lastSmartUpdateAtMs: Long? = null,
    val smartTpSource: String? = null,
    val smartSlSource: String? = null,
    val lastAiEvaluatedAtMs: Long? = null,
    val lastExecutionAtMs: Long? = null,
    val tp1ExecutedQty: Double = 0.0,
    val tp2ExecutedQty: Double = 0.0,
    val tp3ExecutedQty: Double = 0.0,
    val permissions: GranularTradePermissions = GranularTradePermissions.ADVISORY_ONLY,
    val tradePriority: String? = null,
    val reversalState: String? = null,
    val activeScenario: String? = null
) {
    val isOpen: Boolean
        get() = !lifecycleStatus.equals("CLOSED", ignoreCase = true) && confirmedRemainingQty > 0.0
}

enum class AiTargetBadgeKind(val label: String) {
    NONE(""),
    NEW_TARGET("AI NEW TARGET"),
    UPDATED_TARGET("AI UPDATED TARGET"),
    UNCHANGED("ACTIVE")
}

enum class SmartSlStatus(val label: String) {
    INITIAL_SL("INITIAL SL"),
    BREAK_EVEN_ACTIVE("BREAK-EVEN ACTIVE"),
    PROFIT_LOCK_ACTIVE("PROFIT LOCK ACTIVE"),
    TRAILING_ACTIVE("TRAILING ACTIVE"),
    SL_UPDATE_PENDING("SL UPDATE PENDING"),
    SL_CONFIRMED("SL CONFIRMED"),
    SL_PROTECTION_ERROR("SL PROTECTION ERROR")
}

enum class TrendStatusLabel(val label: String) {
    STRONG("STRONG"),
    HEALTHY("HEALTHY"),
    WEAKENING("WEAKENING"),
    REVERSAL_WARNING("REVERSAL WARNING")
}

enum class TimelineEntryCategory(val label: String) {
    AI_DECISION("AI DECISION"),
    ORDER_SUBMITTED("ORDER SUBMITTED"),
    EXCHANGE_CONFIRMED("EXCHANGE CONFIRMED"),
    EXECUTION_FAILED("EXECUTION FAILED")
}

data class AiTargetSnapshot(
    val stage: String, // "TP1", "TP2", "TP3", "SL"
    val currentPrice: Double,
    val previousPrice: Double? = null,
    val badgeKind: AiTargetBadgeKind = AiTargetBadgeKind.NEW_TARGET,
    val reason: String? = null,
    val source: String? = null,
    val updatedAtMs: Long = 0L,
    val acknowledged: Boolean = false
)

data class AiTargetChangeRecord(
    val id: String,
    val positionKey: String,
    val symbol: String,
    val stage: String,
    val previousPrice: Double?,
    val newPrice: Double,
    val badgeKind: AiTargetBadgeKind,
    val reason: String?,
    val source: String?,
    val updatedAtMs: Long,
    val exchangeConfirmed: Boolean = false
)

data class PositionTargetTrackingState(
    val positionKey: String,
    val tp1: AiTargetSnapshot? = null,
    val tp2: AiTargetSnapshot? = null,
    val tp3: AiTargetSnapshot? = null,
    val sl: AiTargetSnapshot? = null,
    val lastSeenPlanVersion: Int = 0,
    val history: List<AiTargetChangeRecord> = emptyList()
) {
    val unacknowledgedCount: Int
        get() = listOfNotNull(tp1, tp2, tp3, sl).count {
            !it.acknowledged && (it.badgeKind == AiTargetBadgeKind.NEW_TARGET || it.badgeKind == AiTargetBadgeKind.UPDATED_TARGET)
        }

    fun snapshotFor(stage: String): AiTargetSnapshot? = when (stage.uppercase()) {
        "TP1" -> tp1
        "TP2" -> tp2
        "TP3" -> tp3
        "SL" -> sl
        else -> null
    }
}

data class TargetProgressMetrics(
    val isValid: Boolean,
    val progressFraction: Float,
    val progressPct: Double,
    val distanceRemaining: Double,
    val distancePct: Double,
    val isTargetNear: Boolean,
    val isCompleted: Boolean
)

data class ManagementAuditLogEntry(
    val id: String,
    val exchange: String?,
    val environment: String?,
    val symbol: String?,
    val side: String?,
    val actionType: String,
    val outcome: String,
    val reason: String,
    val filledQty: Double? = null,
    val avgFillPrice: Double? = null,
    val createdAt: String = ""
)

data class ExternalAiBrainStatusUi(
    val integrationVersion: String = "ext-ai-brain-v1.0.0",
    val importStatus: String = "PENDING_EXTERNAL_SOURCE_IMPORT",
    val missingModulesCount: Int = 12,
    val notes: String = "Pending authentic export from your separate Google AI Studio project.",
    val geminiKeyConfigured: Boolean = false,
    val geminiKeySource: String = "NONE"
)

data class AutoPositionEventItem(
    val id: String,
    val positionKey: String,
    val dedupKey: String,
    val eventType: AutoManagementEventType,
    val exchange: AutoExchangeId,
    val symbol: String,
    val title: String,
    val body: String,
    val closedPct: Double? = null,
    val occurredAtMs: Long = 0L
)

data class AutoManagementDashboardState(
    val isLoading: Boolean = false,
    val isMutating: Boolean = false,
    val isReconciling: Boolean = false,
    val settings: AutoManagementSettings = AutoManagementSettings(),
    val credentials: List<ExchangeCredentialMetadata> = emptyList(),
    val positions: List<ManagedPositionItem> = emptyList(),
    val auditLogs: List<ManagementAuditLogEntry> = emptyList(),
    val events: List<AutoPositionEventItem> = emptyList(),
    val externalAiStatus: ExternalAiBrainStatusUi = ExternalAiBrainStatusUi(),
    val hostingMode: String = "SCHEDULED_REST_RECONCILIATION_FREE_TIER",
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val targetTrackingByPosition: Map<String, PositionTargetTrackingState> = emptyMap(),
    val portfolioRisk: PortfolioRiskUi? = null,
    val marketEmergency: MarketEmergencyUi? = null,
    val systemHealth: SystemHealthUi? = null
) {
    val openPositions: List<ManagedPositionItem>
        get() = positions.filter { it.isOpen }

    val closedPositions: List<ManagedPositionItem>
        get() = positions.filter { !it.isOpen }

    fun targetTrackingFor(positionKey: String): PositionTargetTrackingState? =
        targetTrackingByPosition[positionKey]

    fun connectionStatusFor(exchange: AutoExchangeId): String {
        val exact = credentials.firstOrNull {
            it.exchange == exchange && it.environment == settings.environment
        }
        if (exact != null) return exact.connectionStatus
        // Strict LIVE isolation: never fall back across LIVE <-> DEMO/TESTNET boundaries.
        val isLive = settings.environment == AutoExchangeEnvironment.LIVE
        val fallback = credentials.firstOrNull {
            it.exchange == exchange && (it.environment == AutoExchangeEnvironment.LIVE) == isLive
        }
        return if (fallback != null) "${fallback.connectionStatus} [${fallback.environment.label}]" else "NOT_CONNECTED"
    }

    fun maskedKeyFor(exchange: AutoExchangeId): String? {
        val exact = credentials.firstOrNull {
            it.exchange == exchange && it.environment == settings.environment
        }
        if (exact != null) return exact.apiKeyMasked
        val isLive = settings.environment == AutoExchangeEnvironment.LIVE
        return credentials.firstOrNull {
            it.exchange == exchange && (it.environment == AutoExchangeEnvironment.LIVE) == isLive
        }?.apiKeyMasked
    }
}

object AutoManagementSafetyMath {
    fun computeNormalizedTpRatios(
        tp1Pct: Double,
        tp2Pct: Double,
        tp3Pct: Double,
        runnerPct: Double
    ): List<Double> {
        val raw = listOf(tp1Pct, tp2Pct, tp3Pct, runnerPct).map { it.coerceAtLeast(0.0) }
        val sum = raw.sum()
        if (sum <= 0.0) return listOf(30.0, 30.0, 20.0, 20.0)
        return if (sum > 100.0) raw.map { (it / sum) * 100.0 } else raw
    }

    fun maskKeyPreview(rawKey: String): String {
        val clean = rawKey.trim()
        if (clean.length <= 6) return "****"
        return "${clean.take(4)}...${clean.takeLast(4)}"
    }
}
