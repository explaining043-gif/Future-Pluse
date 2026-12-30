package com.example.triton

import com.example.model.Candle
import kotlin.math.abs
import kotlin.math.min

/**
 * Classic pivot-based Support & Resistance clustering and market regime classifier for TRITON.
 */
object TritonMarketStructureAnalyzer {

    fun analyze(
        closedCandles: List<Candle>,
        indicators: TritonIndicatorSnapshot,
        config: TritonConfiguration = TritonConfiguration.DEFAULT
    ): TritonStructureSnapshot {
        val (supports, resistances) = detectSupportResistance(closedCandles, indicators.signalPrice)
        val regime = when {
            indicators.bbWidthPct < config.bbSqueezeWidthPctThreshold -> "Volatility Squeeze"
            indicators.latestEma9 > indicators.latestEma21 && indicators.latestEma21 > indicators.latestEma50 -> "Bullish Expansion"
            indicators.latestEma9 < indicators.latestEma21 && indicators.latestEma21 < indicators.latestEma50 -> "Bearish Trend"
            else -> "Range Consolidation"
        }
        return TritonStructureSnapshot(
            supports = supports,
            resistances = resistances,
            marketRegime = regime
        )
    }

    fun detectSupportResistance(
        candles: List<Candle>,
        currentPrice: Double
    ): Pair<List<Double>, List<Double>> {
        val window = candles.takeLast(min(candles.size, 120))
        val swingHighs = mutableListOf<Double>()
        val swingLows = mutableListOf<Double>()
        for (i in 3 until window.size - 3) {
            val h = window[i].high
            val l = window[i].low
            val isPivotHigh = (1..3).all { h >= window[i - it].high && h >= window[i + it].high }
            val isPivotLow = (1..3).all { l <= window[i - it].low && l <= window[i + it].low }
            if (isPivotHigh) swingHighs += h
            if (isPivotLow) swingLows += l
        }
        val tolerance = currentPrice * 0.004
        val supports = clusterLevels(swingLows.filter { it < currentPrice }, tolerance)
            .sortedDescending()
            .take(2)
            .sorted()
        val resistances = clusterLevels(swingHighs.filter { it > currentPrice }, tolerance)
            .sorted()
            .take(2)
        return supports to resistances
    }

    private fun clusterLevels(levels: List<Double>, tolerance: Double): List<Double> {
        if (levels.isEmpty()) return emptyList()
        val sorted = levels.sorted()
        val clusters = mutableListOf<MutableList<Double>>()
        for (lvl in sorted) {
            val last = clusters.lastOrNull()
            if (last != null && abs(lvl - last.average()) <= tolerance) {
                last += lvl
            } else {
                clusters += mutableListOf(lvl)
            }
        }
        return clusters.sortedByDescending { it.size }.map { it.average() }
    }
}
