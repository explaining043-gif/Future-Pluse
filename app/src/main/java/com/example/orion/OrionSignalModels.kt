package com.example.orion

/**
 * Isolated ORION Engine Kotlin Models.
 * Strictly separate from ATLAS models — preserves engine_id & version provenance.
 */
enum class OrionExchangeId { BINANCE, BYBIT }

enum class OrionStatus {
    EARLY_SETUP,
    MONITORING,
    CONFIRMED,
    WAIT,
    REJECTED,
    DATA_PENDING;

    companion object {
        fun fromRaw(raw: String?): OrionStatus =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: DATA_PENDING
    }
}

enum class OrionConfidenceLevel {
    HIGH,
    MEDIUM,
    LOW;

    companion object {
        fun fromRaw(raw: String?): OrionConfidenceLevel =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: LOW
    }
}

data class OrionEnginePreferences(
    val activeEngine: String = "ATLAS",
    val orionShadowModeEnabled: Boolean = true,
    val orionProductionApproved: Boolean = false,
    val liveAutoTradingEnabled: Boolean = false,
    val configVersion: String = "orion-cfg-1.0.0",
    val selectionRevision: Long = 1L
)

data class OrionMtfRow(
    val timeframe: String,
    val role: String,
    val bias: String,
    val structure: String,
    val summary: String,
    val closed: Boolean,
    val stale: Boolean
)

data class OrionEvidenceEntry(
    val category: String,
    val label: String,
    val direction: String,
    val rawStrength: Int,
    val weightPct: Int,
    val weightedScore: Double,
    val correlatedDamped: Boolean,
    val detail: String
)

data class OrionAnnotationItem(
    val id: String,
    val type: String,
    val timeframe: String,
    val label: String,
    val priceLow: Double,
    val priceHigh: Double,
    val relevanceScore: Int,
    val direction: String
)

data class OrionDecisionUi(
    val signalId: String,
    val exchange: String,
    val symbol: String,
    val engineId: String,
    val engineVersion: String,
    val configurationVersion: String,
    val timeframe: String,
    val candleTimestamp: Long,
    val candleClosed: Boolean,
    val direction: String,
    val status: OrionStatus,
    val confidenceLevel: OrionConfidenceLevel,
    val confidenceScore: Int,
    val adaptiveThreshold: Int,
    val marketRegime: String,
    val trendLifecycle: String,
    val selectedStrategy: String,
    val entryTimingState: String,
    val reversalRiskLevel: String,
    val headlineEvidence: List<String>,
    val evidenceItems: List<OrionEvidenceEntry>,
    val mtfRows: List<OrionMtfRow>,
    val annotations: List<OrionAnnotationItem>,
    val entryPrice: Double?,
    val stopLoss: Double?,
    val takeProfitLevels: List<Double>,
    val netRiskReward: Double?,
    val estimatedCostPct: Double?,
    val invalidationReason: String?,
    val statusTransitionReason: String,
    val aiVisionStatus: String,
    val isShadowMode: Boolean,
    val decisionTimestamp: String
)

data class OrionShadowEvalUi(
    val signalId: String,
    val exchange: String,
    val symbol: String,
    val direction: String,
    val hypotheticalEntry: Double,
    val hypotheticalSl: Double,
    val hypotheticalTp1: Double,
    val outcomeStatus: String,
    val mfePct: Double,
    val maePct: Double,
    val netPnlPctAfterCosts: Double?,
    val wasLateEntry: Boolean,
    val wasFalseConfirmation: Boolean
)

data class OrionBacktestRunUi(
    val exchange: String,
    val symbol: String,
    val totalTrades: Int,
    val winRatePct: Double,
    val netProfitPctAfterCosts: Double,
    val profitFactor: Double,
    val maxDrawdownPct: Double,
    val avgNetRr: Double,
    val expectancyR: Double,
    val lateEntryCount: Int,
    val feePctRoundTrip: Double,
    val slippagePctRoundTrip: Double,
    val fundingPct: Double
)

data class OrionCloudDiscrepancy(
    val signalId: String,
    val cloudStatus: OrionStatus,
    val localAssessment: String,
    val note: String
)

data class OrionDashboardState(
    val isLoading: Boolean = false,
    val isAnalyzing: Boolean = false,
    val isBacktesting: Boolean = false,
    val errorMessage: String? = null,
    val statusBanner: String? = null,
    val preferences: OrionEnginePreferences = OrionEnginePreferences(),
    val decisions: List<OrionDecisionUi> = emptyList(),
    val shadowEvaluations: List<OrionShadowEvalUi> = emptyList(),
    val backtestRuns: List<OrionBacktestRunUi> = emptyList(),
    val discrepancies: List<OrionCloudDiscrepancy> = emptyList()
)
