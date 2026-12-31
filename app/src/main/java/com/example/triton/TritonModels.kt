package com.example.triton

import com.example.model.AnalysisFactor
import com.example.model.Timeframe

enum class TritonExchange(val displayName: String, val marketType: String) {
    BINANCE("Binance USDⓈ-M", "BINANCE_FUTURES"),
    BYBIT("Bybit USDT Perp", "BYBIT_LINEAR");

    companion object {
        fun fromRaw(raw: String?): TritonExchange =
            if (raw?.trim()?.uppercase()?.contains("BYBIT") == true) BYBIT else BINANCE
    }
}

enum class TritonDirection {
    STRONG_LONG,
    LONG,
    SHORT,
    STRONG_SHORT,
    NEUTRAL;

    val isDirectional: Boolean
        get() = this != NEUTRAL

    val isLong: Boolean
        get() = this == LONG || this == STRONG_LONG

    val isShort: Boolean
        get() = this == SHORT || this == STRONG_SHORT

    val canonicalLabel: String
        get() = when (this) {
            STRONG_LONG, LONG -> "LONG"
            STRONG_SHORT, SHORT -> "SHORT"
            NEUTRAL -> "NEUTRAL"
        }
}

enum class TritonSignalStatus {
    CONFIRMED,
    WAIT,
    REJECTED_RISK_FIREWALL,
    REJECTED_DATA_INVALID,
    REJECTED_SPOT_FALLBACK
}

enum class TritonRsiDivergence {
    BULLISH,
    BEARISH,
    NONE
}

data class TritonIndicatorSnapshot(
    val signalPrice: Double,
    val latestEma9: Double,
    val latestEma21: Double,
    val latestEma50: Double,
    val latestEma200: Double?,
    val prevEma9: Double,
    val prevEma21: Double,
    val latestRsi: Double,
    val prevRsi: Double,
    val latestMacd: Double,
    val latestMacdSignal: Double,
    val latestMacdHist: Double,
    val prevMacdHist: Double,
    val bbUpper: Double,
    val bbMiddle: Double,
    val bbLower: Double,
    val bbWidthPct: Double,
    val latestAtr: Double,
    val volumeRatio: Double,
    val rsiDivergence: TritonRsiDivergence
)

data class TritonStructureSnapshot(
    val supports: List<Double>,
    val resistances: List<Double>,
    val marketRegime: String
)

data class TritonEntryGateResult(
    val allowed: Boolean,
    val rejectionStatus: TritonSignalStatus? = null,
    val reason: String? = null
)

data class TritonTradeLevels(
    val entryPrice: Double,
    val stopLoss: Double,
    val tp1: Double,
    val tp2: Double,
    val tp3: Double,
    val grossRiskRewardTp1: Double,
    val grossRiskRewardTp2: Double,
    val netRiskRewardTp1: Double,
    val netRiskRewardTp2: Double,
    val atrValue: Double,
    val notionalUsd: Double,
    val requiredMarginUsd: Double,
    val estLiquidationDistancePct: Double
)

data class TritonRiskEvaluation(
    val approved: Boolean,
    val levels: TritonTradeLevels?,
    val rejectionReason: String? = null
)

data class TritonDecision(
    val signalId: String,
    val engineId: String = TritonConfiguration.ENGINE_ID,
    val engineVersion: String = TritonConfiguration.ENGINE_VERSION,
    val configVersion: String = TritonConfiguration.CONFIG_VERSION,
    val exchange: TritonExchange,
    val symbol: String,
    val timeframe: Timeframe,
    val direction: TritonDirection,
    val status: TritonSignalStatus,
    val rawTechnicalScore: Int,
    val confidenceScore: Int,
    val marketRegime: String,
    val tradeLevels: TritonTradeLevels?,
    val factors: List<AnalysisFactor>,
    val supports: List<Double>,
    val resistances: List<Double>,
    val explanation: String,
    val rejectionReason: String? = null,
    val candleCloseTimeMs: Long,
    val createdAtMs: Long,
    val droppedUnclosedCandle: Boolean,
    val sourceArchiveStatus: String = TritonConfiguration.ARCHIVE_STATUS_PENDING,
    val calibratedWinProbabilityPct: Int? = null,
    val calibrationSampleCount: Int = 0,
    val calibrationStatus: String? = null
)

data class TritonRiskRejectionRecord(
    val id: String,
    val symbol: String,
    val exchange: TritonExchange,
    val timeframe: String,
    val direction: String,
    val rawTechnicalScore: Int,
    val reason: String,
    val timestampMs: Long
)

data class TritonBucketMetrics(
    val key: String,
    val total: Int = 0,
    val wins: Int = 0,
    val losses: Int = 0,
    val pnlPct: Double = 0.0
) {
    val winRatePct: Double?
        get() = if (wins + losses > 0) (wins.toDouble() / (wins + losses)) * 100.0 else null
}

/**
 * Isolated TRITON performance statistics.
 * Never reports unverified historical claims — initializes strictly to zero.
 */
data class TritonPerformanceSnapshot(
    val totalGenerated: Int = 0,
    val confirmedCount: Int = 0,
    val rejectedCount: Int = 0,
    val wins: Int = 0,
    val losses: Int = 0,
    val cumulativePnlPct: Double = 0.0,
    val peakPnlPct: Double = 0.0,
    val maxDrawdownPct: Double = 0.0,
    val avgRiskReward: Double? = null,
    val rrSampleCount: Int = 0,
    val byTimeframe: Map<String, TritonBucketMetrics> = emptyMap(),
    val byExchange: Map<String, TritonBucketMetrics> = emptyMap(),
    val evaluationMode: String = "LIVE_UNVERIFIED_BASELINE"
) {
    val winRatePct: Double?
        get() = if (wins + losses > 0) (wins.toDouble() / (wins + losses)) * 100.0 else null
}

data class TritonEngineDiagnostics(
    val engineId: String,
    val engineVersion: String,
    val configVersion: String,
    val sourceArchiveStatus: String,
    val archiveNote: String,
    val lastAnalyzedSymbol: String?,
    val lastAnalyzedAtMs: Long?,
    val lastError: String?,
    val recentRejectionCount: Int
)
