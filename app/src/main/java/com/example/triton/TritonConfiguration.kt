package com.example.triton

/**
 * Independent configuration for TRITON ENGINE (Verified Dec. 13 FuturePlus Engine).
 *
 * Source verified directly against the user-uploaded Dec. 13/14 source files:
 *   - TechnicalAnalyzer.kt (exact Android indicator, scoring, confidence, S/R & TradePlan parity)
 *   - mtfEngine.ts (exact pre-HistoricalIntelligence 4-TF cloud engine)
 *   - scanner-worker/index.ts (30m cooldown, 1h signal expiry)
 */
data class TritonConfiguration(
    val engineId: String = ENGINE_ID,
    val engineVersion: String = ENGINE_VERSION,
    val configVersion: String = CONFIG_VERSION,
    val sourceArchiveStatus: String = ARCHIVE_STATUS_PENDING,
    val minClosedCandles: Int = 30,
    val maxCandleAgeMs: Long = 24L * 60L * 60L * 1000L, // freshness guard when not in historical backtest
    val divergencePivotRadius: Int = 3,
    val divergenceMinCandles: Int = 45,
    val divergenceMinRsiDelta: Double = 4.0,
    val directionalScoreThreshold: Int = 18,
    val strongDirectionalScoreThreshold: Int = 50,
    val minConfirmedConfidenceExclusive: Int = 75,
    val volumeSurgeRatioThreshold: Double = 1.5,
    val bbSqueezeWidthPctThreshold: Double = 2.2,
    val crowdedLongFundingThreshold: Double = 0.0005,
    val negativeFundingThreshold: Double = -0.0003,
    val tp1RMultiple: Double = 1.5,
    val tp2RMultiple: Double = 2.5,
    val tp3RMultiple: Double = 3.5,
    val minNetRrTp1: Double = 1.15,
    val defaultAtrSlMultiplier: Double = 1.5,
    val binanceMakerFeePct: Double = 0.02,
    val binanceTakerFeePct: Double = 0.05,
    val bybitMakerFeePct: Double = 0.02,
    val bybitTakerFeePct: Double = 0.055,
    val defaultSlippagePct: Double = 0.03
) {
    companion object {
        const val ENGINE_ID = "TRITON"
        const val ENGINE_VERSION = "triton-dec13-verified-1.0.0"
        const val CONFIG_VERSION = "triton-cfg-1.0.0"
        const val ARCHIVE_STATUS_PENDING = "VERIFIED_DEC13_SOURCE"
        const val ARCHIVE_NOTE =
            "Verified directly against uploaded Dec. 13 TechnicalAnalyzer.kt, mtfEngine.ts (pre-HistoricalIntelligence), and scanner-worker/index.ts."

        val DEFAULT = TritonConfiguration()
    }
}
