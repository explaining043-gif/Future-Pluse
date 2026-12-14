package com.example.analysis

import com.example.model.Candle
import com.example.model.DirectionalBias
import com.example.model.HistoricalIntelligenceReport
import com.example.model.HistoricalReliabilityLevel
import com.example.model.HistoricalSimilarityReport
import com.example.model.TrendLifecycleStage
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class HistoricalIntelligenceCoordinator {
    private val integrityEngine = HistoricalDataIntegrityEngine()
    private val structureEngine = HistoricalMarketStructureEngine(3)
    private val similarityEngine = HistoricalPatternSimilarityEngine(24, 5)
    private val candleEngine = HistoricalCandlestickIntelligenceEngine(16)
    private val elliottEngine = HistoricalElliottWaveIntelligenceEngine()
    private val lifecycleEngine = HistoricalTrendLifecycleIntelligenceEngine()
    private val outcomeEngine = HistoricalOutcomeValidationEngine()

    fun analyze(
        symbol: String,
        timeframe: String,
        rawCandles: List<Candle>,
        currentBias: DirectionalBias = DirectionalBias.BULLISH,
        currentStage: TrendLifecycleStage = TrendLifecycleStage.ACTIVE_TREND,
        currentPatternName: String? = null,
        nowMillis: Long = System.currentTimeMillis(),
        provenance: String = "LIVE_BINANCE_FUTURES",
        currentWaveLabel: String? = null
    ): HistoricalIntelligenceReport {
        val validation = integrityEngine.validateAndSanitize(
            symbol = symbol,
            timeframe = timeframe,
            rawCandles = rawCandles,
            nowMillis = nowMillis,
            provenance = provenance
        )
        val sanitizedCandles = validation.sanitizedCandles
        val integrityReport = validation.report
        val earliestMs = integrityReport.earliestCandleTime
        val latestMs = integrityReport.latestCandleTime
        val coverageDays = if (earliestMs != null && latestMs != null && latestMs > earliestMs) {
            ((latestMs - earliestMs) / 86400000.0).roundToInt().coerceAtLeast(0)
        } else {
            0
        }

        if (sanitizedCandles.size < 50) {
            return buildInsufficientReport(
                symbol = symbol,
                timeframe = timeframe,
                integrityReport = integrityReport,
                coverageDays = coverageDays,
                bias = currentBias
            )
        }

        val structureReport = structureEngine.analyzeStructure(symbol, timeframe, sanitizedCandles)
        val featureVectors = similarityEngine.extractFeatureVectors(symbol, timeframe, sanitizedCandles)
        val queryVector = featureVectors.lastOrNull()

        val similarityReport = if (queryVector != null) {
            similarityEngine.findSimilarSituations(queryVector, featureVectors, currentBias)
        } else {
            buildEmptySimilarityReport(symbol, timeframe, sanitizedCandles.lastOrNull()?.openTime ?: nowMillis)
        }

        val resolvedPattern = currentPatternName ?: inferRecentCandlePattern(sanitizedCandles)
        val candleStats = if (resolvedPattern != "NONE") {
            candleEngine.evaluatePattern(sanitizedCandles, resolvedPattern)
        } else {
            null
        }
        val elliottStats = elliottEngine.evaluateElliottStats(sanitizedCandles, currentWaveLabel ?: "Trend Wave Cycle")
        val lifecycleStats = lifecycleEngine.evaluateLifecycleStats(sanitizedCandles, currentStage)
        val outcomeStats = outcomeEngine.backtestHistoricalOutcomes(sanitizedCandles, timeframe)

        val noUsableEvidence = sanitizedCandles.size < 60 ||
            (similarityReport.insufficientData && outcomeStats.insufficientData)

        val reliability = when {
            noUsableEvidence -> HistoricalReliabilityLevel.INSUFFICIENT_DATA
            sanitizedCandles.size >= 500 &&
                integrityReport.dataQualityPct >= 95.0 &&
                !outcomeStats.insufficientData &&
                similarityReport.evidenceReliability != HistoricalReliabilityLevel.LOW &&
                similarityReport.evidenceReliability != HistoricalReliabilityLevel.INSUFFICIENT_DATA ->
                HistoricalReliabilityLevel.HIGH
            sanitizedCandles.size >= 180 &&
                integrityReport.dataQualityPct >= 80.0 &&
                (!outcomeStats.insufficientData || !similarityReport.insufficientData) ->
                HistoricalReliabilityLevel.MEDIUM
            else ->
                HistoricalReliabilityLevel.LOW
        }

        val summary = buildString {
            append(
                String.format(
                    Locale.US,
                    "Historical Intelligence [%s]: %d validated candles (%d d span, %.1f%% completeness, %d gap(s)). ",
                    integrityReport.provenance,
                    sanitizedCandles.size,
                    coverageDays,
                    integrityReport.dataQualityPct,
                    integrityReport.gapsDetectedCount
                )
            )
            if (similarityReport.insufficientData) {
                append("Pattern similarity: insufficient comparable matches (${similarityReport.matchesFoundCount}). ")
            } else {
                append(
                    String.format(
                        Locale.US,
                        "%d similar situations (%.0f%% avg similarity). ",
                        similarityReport.matchesFoundCount,
                        similarityReport.avgSimilarityScore * 100.0
                    )
                )
            }
            if (outcomeStats.insufficientData) {
                append("Walk-forward outcomes: insufficient trade sample (<80).")
            } else {
                append(
                    String.format(
                        Locale.US,
                        "Net historical win rate: %.1f%%, Expectancy: %+.2fR (n=%d).",
                        outcomeStats.winRatePct,
                        outcomeStats.expectancyR,
                        outcomeStats.totalTradesAnalyzed
                    )
                )
            }
        }

        val influenceSummary = buildString {
            if (similarityReport.insufficientData) {
                append("Empirical continuation unavailable (insufficient similarity matches). ")
            } else {
                val contPct = if (currentBias == DirectionalBias.BEARISH) {
                    similarityReport.bearishContinuationProbabilityPct
                } else {
                    similarityReport.bullishContinuationProbabilityPct
                }
                append(String.format(Locale.US, "Empirical Evidence: %.1f%% continuation probability. ", contPct))
            }
            append(
                "S/R Confluence: ${structureReport.unmitigatedOrderBlocks.size} active order blocks, " +
                    "${structureReport.unfilledFvgs.size} unfilled FVGs."
            )
        }

        return HistoricalIntelligenceReport(
            symbol = symbol,
            timeframe = timeframe,
            earliestDataAvailableMs = earliestMs,
            latestSynchronizedAtMs = latestMs,
            totalHistoricalCandles = sanitizedCandles.size,
            coverageDays = coverageDays,
            dataCompletenessPct = integrityReport.dataQualityPct,
            trendContext = currentBias,
            patternSimilarity = similarityReport,
            candlestickIntelligence = candleStats,
            elliottWaveIntelligence = elliottStats,
            trendLifecycleIntelligence = lifecycleStats,
            outcomeValidation = outcomeStats,
            evidenceReliability = reliability,
            summary = summary,
            signalInfluenceSummary = influenceSummary,
            evidenceVersion = "hist-v2.0",
            dataProvenance = integrityReport.provenance,
            corruptCandlesFiltered = integrityReport.corruptCandlesCount,
            unclosedCandlesDropped = integrityReport.unclosedDroppedCount,
            duplicatesRemoved = integrityReport.duplicatesRemovedCount,
            gapsDetectedCount = integrityReport.gapsDetectedCount,
            missingCandlesCount = integrityReport.missingCandlesCount,
            detectedGaps = validation.detectedGaps
        )
    }

    private fun inferRecentCandlePattern(candles: List<Candle>): String {
        if (candles.size < 3) return "NONE"
        val c = candles.last()
        val prev = candles[candles.size - 2]
        val range = c.high - c.low
        if (range <= 0.0) return "NONE"
        val body = abs(c.close - c.open)
        val lowerWick = min(c.open, c.close) - c.low
        val upperWick = c.high - max(c.open, c.close)

        if (prev.close < prev.open && c.close > c.open && c.close >= prev.open && c.open <= prev.close) {
            return "BULLISH_ENGULFING"
        }
        if (prev.close > prev.open && c.close < c.open && c.close <= prev.open && c.open >= prev.close) {
            return "BEARISH_ENGULFING"
        }
        if (lowerWick >= 2.0 * max(body, 1e-9) && upperWick <= 0.25 * range) {
            return "BULLISH_REJECTION"
        }
        if (upperWick >= 2.0 * max(body, 1e-9) && lowerWick <= 0.25 * range) {
            return "BEARISH_REJECTION"
        }
        if (c.high <= prev.high * 1.0005 && c.low >= prev.low * 0.9995) {
            return "INSIDE_BAR"
        }
        if (c.high >= prev.high && c.low <= prev.low && body >= 0.35 * range) {
            return "OUTSIDE_BAR"
        }
        return "NONE"
    }

    private fun buildInsufficientReport(
        symbol: String,
        timeframe: String,
        integrityReport: com.example.model.HistoricalDataIntegrityReport,
        coverageDays: Int,
        bias: DirectionalBias
    ): HistoricalIntelligenceReport {
        val count = integrityReport.validCandlesCount
        return HistoricalIntelligenceReport(
            symbol = symbol,
            timeframe = timeframe,
            earliestDataAvailableMs = integrityReport.earliestCandleTime,
            latestSynchronizedAtMs = integrityReport.latestCandleTime,
            totalHistoricalCandles = count,
            coverageDays = coverageDays,
            dataCompletenessPct = integrityReport.dataQualityPct,
            trendContext = bias,
            patternSimilarity = buildEmptySimilarityReport(
                symbol = symbol,
                timeframe = timeframe,
                queryTime = integrityReport.latestCandleTime ?: 0L
            ),
            candlestickIntelligence = null,
            elliottWaveIntelligence = null,
            trendLifecycleIntelligence = null,
            outcomeValidation = null,
            evidenceReliability = HistoricalReliabilityLevel.INSUFFICIENT_DATA,
            summary = "Insufficient historical data ($count/50 valid closed candles, ${integrityReport.gapsDetectedCount} gap(s)).",
            signalInfluenceSummary = "No historical evidence adjustments applied due to insufficient history.",
            evidenceVersion = "hist-v2.0",
            dataProvenance = integrityReport.provenance,
            corruptCandlesFiltered = integrityReport.corruptCandlesCount,
            unclosedCandlesDropped = integrityReport.unclosedDroppedCount,
            duplicatesRemoved = integrityReport.duplicatesRemovedCount,
            gapsDetectedCount = integrityReport.gapsDetectedCount,
            missingCandlesCount = integrityReport.missingCandlesCount,
            detectedGaps = integrityReport.detectedGaps
        )
    }

    private fun buildEmptySimilarityReport(symbol: String, timeframe: String, queryTime: Long): HistoricalSimilarityReport {
        return HistoricalSimilarityReport(
            symbol = symbol,
            timeframe = timeframe,
            queryCandleTime = queryTime,
            matchesFoundCount = 0,
            avgSimilarityScore = 0.0,
            bullishContinuationProbabilityPct = 0.0,
            bearishContinuationProbabilityPct = 0.0,
            reversalProbabilityPct = 0.0,
            avgMfePct = 0.0,
            avgMaePct = 0.0,
            expectedRewardToRisk = 0.0,
            tp1HitRatePct = 0.0,
            tp2HitRatePct = 0.0,
            slHitRatePct = 0.0,
            medianBarsToOutcome = 0,
            sampleSize = 0,
            confidenceIntervalMarginPct = 0.0,
            evidenceReliability = HistoricalReliabilityLevel.INSUFFICIENT_DATA,
            summary = "Insufficient historical matches found.",
            topMatches = emptyList(),
            insufficientData = true
        )
    }
}
