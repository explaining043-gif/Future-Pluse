package com.example.analysis

import com.example.model.Candle
import com.example.model.HistoricalElliottWaveStats
import com.example.model.HistoricalReliabilityLevel
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

class HistoricalElliottWaveIntelligenceEngine {

    fun evaluateElliottStats(
        candles: List<Candle>,
        currentWaveLabel: String = "Trend Wave Cycle"
    ): HistoricalElliottWaveStats {
        val n = candles.size
        if (n < 60) return buildInsufficientStats(currentWaveLabel)

        val atrs = TechnicalAnalyzer.computeAtr(candles, 14)
        val p = 3
        data class Pivot(val index: Int, val price: Double, val isHigh: Boolean, val atr: Double)
        val pivots = mutableListOf<Pivot>()

        for (i in p until (n - p)) {
            val c = candles[i]
            var isHigh = true
            var isLow = true
            for (j in 1..p) {
                if (candles[i - j].high >= c.high || candles[i + j].high > c.high) isHigh = false
                if (candles[i - j].low <= c.low || candles[i + j].low < c.low) isLow = false
            }
            val atr = atrs.getOrNull(i) ?: (c.high - c.low)
            if (isHigh) pivots.add(Pivot(i, c.high, true, atr))
            else if (isLow) pivots.add(Pivot(i, c.low, false, atr))
        }

        if (pivots.size < 5) return buildInsufficientStats(currentWaveLabel)

        var completedWaves = 0
        var invalidatedWaves = 0
        var totalExtensionRatio = 0.0
        var totalRetracementFib = 0.0
        var sampleCount = 0

        for (i in 0 until (pivots.size - 4)) {
            val p0 = pivots[i]
            val p1 = pivots[i + 1]
            val p2 = pivots[i + 2]
            val p3 = pivots[i + 3]

            val isBullishSetup = !p0.isHigh && p1.isHigh && !p2.isHigh && p3.isHigh
            val isBearishSetup = p0.isHigh && !p1.isHigh && p2.isHigh && !p3.isHigh

            if (isBullishSetup) {
                val wave1 = p1.price - p0.price
                if (wave1 <= 0.0) continue
                sampleCount++
                val wave2Retracement = (p1.price - p2.price) / wave1
                val wave3 = p3.price - p2.price
                val wave3Extension = wave3 / wave1

                val isWave2Valid = p2.price > p0.price
                val isWave3Strong = wave3 > wave1

                if (isWave2Valid && isWave3Strong) {
                    completedWaves++
                    totalExtensionRatio += wave3Extension
                    totalRetracementFib += wave2Retracement
                } else {
                    invalidatedWaves++
                }
            } else if (isBearishSetup) {
                val wave1 = p0.price - p1.price
                if (wave1 <= 0.0) continue
                sampleCount++
                val wave2Retracement = (p2.price - p1.price) / wave1
                val wave3 = p2.price - p3.price
                val wave3Extension = wave3 / wave1

                val isWave2Valid = p2.price < p0.price
                val isWave3Strong = wave3 > wave1

                if (isWave2Valid && isWave3Strong) {
                    completedWaves++
                    totalExtensionRatio += wave3Extension
                    totalRetracementFib += wave2Retracement
                } else {
                    invalidatedWaves++
                }
            }
        }

        if (sampleCount == 0) return buildInsufficientStats(currentWaveLabel)

        val completionRate = (completedWaves.toDouble() / sampleCount) * 100.0
        val invalidationRate = (invalidatedWaves.toDouble() / sampleCount) * 100.0
        val avgExtension = if (completedWaves > 0) totalExtensionRatio / completedWaves else 0.0
        val avgRetracement = if (completedWaves > 0) totalRetracementFib / completedWaves else 0.0
        val structuralConfidence = if (completedWaves > 0) {
            min(95, max(10, (completionRate * 0.9).roundToInt()))
        } else {
            0
        }
        val reliability = when {
            sampleCount >= 8 -> HistoricalReliabilityLevel.HIGH
            sampleCount >= 3 -> HistoricalReliabilityLevel.MEDIUM
            else -> HistoricalReliabilityLevel.LOW
        }

        return HistoricalElliottWaveStats(
            currentWaveLabel = currentWaveLabel,
            historicalCompletionRatePct = (completionRate * 10.0).roundToLong() / 10.0,
            avgExtensionRatio = (avgExtension * 100.0).roundToLong() / 100.0,
            invalidationRatePct = (invalidationRate * 10.0).roundToLong() / 10.0,
            typicalRetracementFib = (avgRetracement * 1000.0).roundToLong() / 1000.0,
            sampleCount = sampleCount,
            structuralConfidencePct = structuralConfidence,
            reliability = reliability
        )
    }

    private fun buildInsufficientStats(label: String): HistoricalElliottWaveStats {
        return HistoricalElliottWaveStats(
            currentWaveLabel = label,
            historicalCompletionRatePct = 0.0,
            avgExtensionRatio = 0.0,
            invalidationRatePct = 0.0,
            typicalRetracementFib = 0.0,
            sampleCount = 0,
            structuralConfidencePct = 0,
            reliability = HistoricalReliabilityLevel.INSUFFICIENT_DATA
        )
    }
}
