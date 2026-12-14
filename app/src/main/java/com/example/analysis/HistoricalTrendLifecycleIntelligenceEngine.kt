package com.example.analysis

import com.example.model.Candle
import com.example.model.HistoricalReliabilityLevel
import com.example.model.HistoricalTrendLifecycleStats
import com.example.model.TrendLifecycleStage
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

class HistoricalTrendLifecycleIntelligenceEngine {

    fun evaluateLifecycleStats(
        candles: List<Candle>,
        currentStage: TrendLifecycleStage = TrendLifecycleStage.ACTIVE_TREND
    ): HistoricalTrendLifecycleStats {
        val n = candles.size
        if (n < 60) return buildInsufficientStats(currentStage)

        val closes = candles.map { it.close }
        val ema20 = TechnicalAnalyzer.computeEma(closes, 20)
        val ema50 = TechnicalAnalyzer.computeEma(closes, 50)
        val rsis = TechnicalAnalyzer.computeRsi(closes, 14)
        val atrs = TechnicalAnalyzer.computeAtr(candles, 14)

        val stageDurations = mutableListOf<Int>()
        var totalExhaustions = 0
        var totalContinuations = 0
        var chochFollowthroughCount = 0
        var chochTotal = 0
        var totalAtrExtensions = 0.0
        var sampleCount = 0

        var currentSegmentLength = 0
        var inTrend = false

        for (i in 25 until n) {
            val e20 = ema20.getOrNull(i) ?: continue
            val e50 = ema50.getOrNull(i) ?: continue
            val rsi = rsis.getOrNull(i) ?: continue
            val atr = atrs.getOrNull(i) ?: 1.0
            val c = candles[i]
            if (c.close <= 0.0) continue

            val isTrend = abs(e20 - e50) / c.close > 0.005

            if (isTrend) {
                if (!inTrend) {
                    inTrend = true
                    currentSegmentLength = 1
                } else {
                    currentSegmentLength++
                }

                val extFromEma = if (atr > 0.0) abs(c.close - e50) / atr else 0.0
                val isExhausted = rsi > 78.0 || rsi < 22.0 || extFromEma > 3.5

                if (isExhausted) {
                    totalExhaustions++
                    totalAtrExtensions += extFromEma
                } else {
                    totalContinuations++
                }
            } else {
                if (inTrend) {
                    inTrend = false
                    stageDurations.add(currentSegmentLength)
                    sampleCount++
                    currentSegmentLength = 0
                }

                val prev = candles[i - 1]
                if (abs(c.close - prev.close) > 1.2 * atr && i + 1 < n) {
                    chochTotal++
                    val nextBars = candles.subList(i + 1, min(n, i + 6))
                    val followedThrough = nextBars.any { b ->
                        if (c.close > prev.close) b.close > c.close else b.close < c.close
                    }
                    if (followedThrough) chochFollowthroughCount++
                }
            }
        }

        if (inTrend && currentSegmentLength >= 4) {
            stageDurations.add(currentSegmentLength)
            sampleCount++
        }

        if (sampleCount == 0 || stageDurations.isEmpty()) return buildInsufficientStats(currentStage)

        val avgDuration = stageDurations.sum().toDouble() / stageDurations.size
        val totalEvaluated = totalExhaustions + totalContinuations
        val exhaustProb = if (totalEvaluated > 0) (totalExhaustions.toDouble() / totalEvaluated) * 100.0 else 0.0
        val contProb = if (totalEvaluated > 0) 100.0 - exhaustProb else 0.0
        val avgExt = if (totalExhaustions > 0) totalAtrExtensions / totalExhaustions else 0.0
        val chochRate = if (chochTotal > 0) (chochFollowthroughCount.toDouble() / chochTotal) * 100.0 else 0.0
        val reliability = when {
            sampleCount >= 10 -> HistoricalReliabilityLevel.HIGH
            sampleCount >= 4 -> HistoricalReliabilityLevel.MEDIUM
            else -> HistoricalReliabilityLevel.LOW
        }

        return HistoricalTrendLifecycleStats(
            currentStage = currentStage,
            avgStageDurationBars = avgDuration.roundToInt().coerceAtLeast(1),
            exhaustionProgressionProbabilityPct = (exhaustProb * 10.0).roundToLong() / 10.0,
            freshContinuationProbabilityPct = (contProb * 10.0).roundToLong() / 10.0,
            typicalAtrExtensionAtExhaustion = (avgExt * 10.0).roundToLong() / 10.0,
            historicalChochFollowthroughPct = (chochRate * 10.0).roundToLong() / 10.0,
            historicalSampleCount = sampleCount,
            reliability = reliability
        )
    }

    private fun buildInsufficientStats(stage: TrendLifecycleStage): HistoricalTrendLifecycleStats {
        return HistoricalTrendLifecycleStats(
            currentStage = stage,
            avgStageDurationBars = 0,
            exhaustionProgressionProbabilityPct = 0.0,
            freshContinuationProbabilityPct = 0.0,
            typicalAtrExtensionAtExhaustion = 0.0,
            historicalChochFollowthroughPct = 0.0,
            historicalSampleCount = 0,
            reliability = HistoricalReliabilityLevel.INSUFFICIENT_DATA
        )
    }
}
