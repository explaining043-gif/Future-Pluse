package com.example.analysis

import com.example.model.Candle
import com.example.model.HistoricalCandlestickStats
import com.example.model.HistoricalReliabilityLevel
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

class HistoricalCandlestickIntelligenceEngine(private val horizonBars: Int = 16) {

    fun evaluatePattern(
        candles: List<Candle>,
        targetPattern: String = "BULLISH_ENGULFING"
    ): HistoricalCandlestickStats {
        val n = candles.size
        if (n < 45 || n <= 20 + horizonBars) return buildInsufficientStats(targetPattern)

        val volSma = TechnicalAnalyzer.computeSma(candles.map { it.volume }, 20)
        val atrs = TechnicalAnalyzer.computeAtr(candles, 14)

        var occurrences = 0
        var bullishWins = 0
        var bearishWins = 0
        var continuationCount = 0
        var reversalCount = 0
        var totalMfe = 0.0
        var totalMae = 0.0

        var volConfirmedCount = 0
        var volConfirmedWins = 0
        var volUnconfCount = 0
        var volUnconfWins = 0

        var structConfCount = 0
        var structConfWins = 0

        val isBullishPattern = isPatternBullish(targetPattern)
        val isBearishPattern = isPatternBearish(targetPattern)

        for (i in 20 until (n - horizonBars)) {
            val c = candles[i]
            if (c.close <= 0.0) continue
            val prev = candles[i - 1]
            val vSma = volSma.getOrNull(i) ?: c.volume
            val atr = atrs.getOrNull(i) ?: (c.high - c.low)

            if (!matchesPattern(candles, i, targetPattern)) continue

            occurrences++
            val hasVolConf = vSma > 0.0 && c.volume >= 1.25 * vSma

            var maxH = Double.NEGATIVE_INFINITY
            var minL = Double.POSITIVE_INFINITY
            for (k in (i + 1)..(i + horizonBars)) {
                if (candles[k].high > maxH) maxH = candles[k].high
                if (candles[k].low < minL) minL = candles[k].low
            }

            val endClose = candles[i + horizonBars].close
            val atrThresholdPct = 1.5 * ((atr / c.close) * 100.0)
            val mfePct: Double
            val maePct: Double
            val isWin: Boolean

            val effectiveBullish = when {
                isBullishPattern -> true
                isBearishPattern -> false
                else -> endClose >= c.close
            }

            if (effectiveBullish) {
                mfePct = ((maxH - c.close) / c.close) * 100.0
                maePct = ((c.close - minL) / c.close) * 100.0
                isWin = endClose > c.close && mfePct >= atrThresholdPct
                if (isWin) bullishWins++
            } else {
                mfePct = ((c.close - minL) / c.close) * 100.0
                maePct = ((maxH - c.close) / c.close) * 100.0
                isWin = endClose < c.close && mfePct >= atrThresholdPct
                if (isWin) bearishWins++
            }

            totalMfe += mfePct
            totalMae += maePct

            val priorTrendBull = prev.close > (candles.getOrNull(i - 8)?.close ?: prev.close)
            if (effectiveBullish) {
                if (priorTrendBull) continuationCount++ else reversalCount++
            } else {
                if (!priorTrendBull) continuationCount++ else reversalCount++
            }

            if (hasVolConf) {
                volConfirmedCount++
                if (isWin) volConfirmedWins++
            } else {
                volUnconfCount++
                if (isWin) volUnconfWins++
            }

            val refLow = candles.getOrNull(i - 5)?.low ?: c.low
            val isNearSwing = abs(c.low - refLow) / c.close < 0.005
            if (isNearSwing) {
                structConfCount++
                if (isWin) structConfWins++
            }
        }

        if (occurrences == 0) return buildInsufficientStats(targetPattern)

        val winCount = when {
            isBullishPattern -> bullishWins
            isBearishPattern -> bearishWins
            else -> max(bullishWins, bearishWins)
        }
        val winRate = (winCount.toDouble() / occurrences) * 100.0
        val contRate = (continuationCount.toDouble() / occurrences) * 100.0
        val revRate = (reversalCount.toDouble() / occurrences) * 100.0
        val avgMfe = totalMfe / occurrences
        val avgMae = totalMae / occurrences

        val volConfWinRate = if (volConfirmedCount > 0) (volConfirmedWins.toDouble() / volConfirmedCount) * 100.0 else winRate
        val volUnconfWinRate = if (volUnconfCount > 0) (volUnconfWins.toDouble() / volUnconfCount) * 100.0 else winRate
        val volAdvantage = max(0.0, volConfWinRate - volUnconfWinRate)

        val structWinRate = if (structConfCount > 0) (structConfWins.toDouble() / structConfCount) * 100.0 else winRate
        val structAdvantage = max(0.0, structWinRate - winRate)

        val reliability = when {
            occurrences >= 20 -> HistoricalReliabilityLevel.HIGH
            occurrences >= 8 -> HistoricalReliabilityLevel.MEDIUM
            else -> HistoricalReliabilityLevel.LOW
        }

        return HistoricalCandlestickStats(
            patternName = targetPattern,
            occurrencesCount = occurrences,
            bullishWinRatePct = ((bullishWins.toDouble() / occurrences) * 1000.0).roundToLong() / 10.0,
            bearishWinRatePct = ((bearishWins.toDouble() / occurrences) * 1000.0).roundToLong() / 10.0,
            continuationRatePct = (contRate * 10.0).roundToLong() / 10.0,
            reversalRatePct = (revRate * 10.0).roundToLong() / 10.0,
            avgMfePct = (avgMfe * 100.0).roundToLong() / 100.0,
            avgMaePct = (avgMae * 100.0).roundToLong() / 100.0,
            avgBarsHeld = horizonBars,
            volumeConfirmationAdvantagePct = (volAdvantage * 10.0).roundToLong() / 10.0,
            structuralConfluenceAdvantagePct = (structAdvantage * 10.0).roundToLong() / 10.0,
            reliability = reliability
        )
    }

    private fun matchesPattern(candles: List<Candle>, i: Int, pattern: String): Boolean {
        val p = pattern.uppercase()
        if (p == "NONE" || p.isBlank()) return false
        val c = candles[i]
        val prev = candles[i - 1]
        val body = abs(c.close - c.open)
        val range = c.high - c.low
        if (range <= 0.0) return false
        val prevRange = prev.high - prev.low
        val prevBody = abs(prev.close - prev.open)
        val lowerWick = min(c.open, c.close) - c.low
        val upperWick = c.high - max(c.open, c.close)

        return when {
            p == "INSIDE_BAR" -> c.high <= prev.high * 1.0005 && c.low >= prev.low * 0.9995
            p == "OUTSIDE_BAR" -> c.high >= prev.high && c.low <= prev.low && body >= 0.35 * range
            p == "BULLISH_REJECTION" || p == "HAMMER" || p == "BULLISH_PIN_BAR" || p == "INVERTED_HAMMER" -> {
                lowerWick >= 2.0 * max(body, 1e-9) && upperWick <= 0.25 * range
            }
            p == "BEARISH_REJECTION" || p == "SHOOTING_STAR" || p == "BEARISH_PIN_BAR" || p == "HANGING_MAN" -> {
                upperWick >= 2.0 * max(body, 1e-9) && lowerWick <= 0.25 * range
            }
            p.contains("ENGULFING") -> {
                if (isPatternBullish(p)) {
                    prev.close < prev.open && c.close > c.open && c.close >= prev.open && c.open <= prev.close
                } else {
                    prev.close > prev.open && c.close < c.open && c.close <= prev.open && c.open >= prev.close
                }
            }
            p == "MORNING_STAR" -> {
                if (i < 2) false else {
                    val bar0 = candles[i - 2]
                    val r0 = max(1e-9, bar0.high - bar0.low)
                    bar0.close < bar0.open && prevBody < 0.35 * r0 && c.close > c.open && c.close > (bar0.open + bar0.close) / 2.0
                }
            }
            p == "EVENING_STAR" -> {
                if (i < 2) false else {
                    val bar0 = candles[i - 2]
                    val r0 = max(1e-9, bar0.high - bar0.low)
                    bar0.close > bar0.open && prevBody < 0.35 * r0 && c.close < c.open && c.close < (bar0.open + bar0.close) / 2.0
                }
            }
            p == "PIERCING_PATTERN" -> {
                prev.close < prev.open && c.close > c.open && c.open <= prev.close * 1.001 && c.close >= prev.close + prevBody * 0.5 && c.close < prev.open
            }
            p == "DARK_CLOUD_COVER" -> {
                prev.close > prev.open && c.close < c.open && c.open >= prev.close * 0.999 && c.close <= prev.close - prevBody * 0.5 && c.close > prev.open
            }
            p.contains("MARUBOZU") -> {
                val isBull = isPatternBullish(p)
                (if (isBull) c.close > c.open else c.close < c.open) && body / range >= 0.72
            }
            p.contains("HARAMI") -> {
                prevRange > 0.0 && c.open <= max(prev.open, prev.close) && c.close <= max(prev.open, prev.close) &&
                    c.open >= min(prev.open, prev.close) && c.close >= min(prev.open, prev.close) && body < prevBody * 0.65
            }
            p.contains("TWEEZER_BOTTOM") -> abs(c.low - prev.low) <= 0.15 * range && c.close >= c.open
            p.contains("TWEEZER_TOP") -> abs(c.high - prev.high) <= 0.15 * range && c.close <= c.open
            p.contains("DOJI") -> body <= 0.10 * range
            p.contains("SPINNING_TOP") -> body / range in 0.10..0.35 && upperWick >= 0.25 * range && lowerWick >= 0.25 * range
            isPatternBullish(p) -> c.close > c.open && body >= 0.45 * range
            isPatternBearish(p) -> c.close < c.open && body >= 0.45 * range
            else -> false
        }
    }

    private fun isPatternBullish(pattern: String): Boolean {
        val p = pattern.uppercase()
        if (p.contains("BEARISH")) return false
        return p.contains("BULLISH") || p.contains("HAMMER") || p.contains("MORNING") ||
            p.contains("WHITE") || p.contains("PIERCING") || p.contains("TWEEZER_BOTTOM") || p.contains("DRAGONFLY")
    }

    private fun isPatternBearish(pattern: String): Boolean {
        val p = pattern.uppercase()
        if (p.contains("BULLISH")) return false
        return p.contains("BEARISH") || p.contains("SHOOTING") || p.contains("EVENING") ||
            p.contains("CROWS") || p.contains("DARK") || p.contains("HANGING") ||
            p.contains("TWEEZER_TOP") || p.contains("GRAVESTONE")
    }

    private fun buildInsufficientStats(pattern: String): HistoricalCandlestickStats {
        return HistoricalCandlestickStats(
            patternName = pattern,
            occurrencesCount = 0,
            bullishWinRatePct = 0.0,
            bearishWinRatePct = 0.0,
            continuationRatePct = 0.0,
            reversalRatePct = 0.0,
            avgMfePct = 0.0,
            avgMaePct = 0.0,
            avgBarsHeld = 0,
            volumeConfirmationAdvantagePct = 0.0,
            structuralConfluenceAdvantagePct = 0.0,
            reliability = HistoricalReliabilityLevel.INSUFFICIENT_DATA
        )
    }
}
