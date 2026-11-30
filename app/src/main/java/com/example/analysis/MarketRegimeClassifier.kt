package com.example.analysis

import com.example.model.Candle
import com.example.model.IndicatorSeries
import com.example.model.MarketRegime8
import com.example.model.MarketRegimeReport
import com.example.model.StrategyPermission
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Layer 1: Multi-Factor Market Regime Classifier (8 explicit regimes).
 * Strictly causal: uses only closed bars up to [evalIndex].
 */
object MarketRegimeClassifier {

    fun classify(
        closedCandles: List<Candle>,
        series: IndicatorSeries,
        adxSeries: List<AdxPoint?>?,
        evalIndex: Int = closedCandles.lastIndex
    ): MarketRegimeReport {
        if (closedCandles.size < 35 || evalIndex < 34 || evalIndex > closedCandles.lastIndex) {
            return unclassifiedReport("Insufficient closed history (${closedCandles.size} bars < 35 minimum).")
        }

        val current = closedCandles[evalIndex]
        val close = current.close
        if (!close.isFinite() || close <= 0.0) {
            return unclassifiedReport("Invalid closing price at index $evalIndex.")
        }

        val ema20Series = series.ema20.ifEmpty { series.ema21 }
        val ema20 = ema20Series.getOrNull(evalIndex) ?: close
        val ema20LookbackIdx = max(0, evalIndex - 5)
        val ema20Prev = ema20Series.getOrNull(ema20LookbackIdx) ?: ema20
        val ema20SlopePct = if (ema20Prev > 0.0) ((ema20 - ema20Prev) / ema20Prev) * 100.0 else 0.0

        val ema50 = series.ema50.getOrNull(evalIndex) ?: ema20
        val ema50LookbackIdx = max(0, evalIndex - 8)
        val ema50Prev = series.ema50.getOrNull(ema50LookbackIdx) ?: ema50
        val ema50SlopePct = if (ema50Prev > 0.0) ((ema50 - ema50Prev) / ema50Prev) * 100.0 else 0.0

        val ema200 = series.ema200.getOrNull(evalIndex)

        val adxPt = adxSeries?.getOrNull(evalIndex)
        val adx14 = adxPt?.adx ?: 0.0
        val plusDi = adxPt?.plusDi ?: 0.0
        val minusDi = adxPt?.minusDi ?: 0.0

        val atr14 = (series.atr14.getOrNull(evalIndex) ?: (close * 0.01)).coerceAtLeast(close * 0.0005)
        val atrPct = (atr14 / close) * 100.0

        val bbWidthWindow = buildList {
            val start = max(0, evalIndex - 99)
            for (i in start..evalIndex) {
                val u = series.bbUpper.getOrNull(i)
                val m = series.bbMiddle.getOrNull(i)
                val l = series.bbLower.getOrNull(i)
                if (u != null && m != null && l != null && m > 0.0) {
                    add(((u - l) / m) * 100.0)
                }
            }
        }
        val bbWidthPct = bbWidthWindow.lastOrNull() ?: 0.0
        val bbWidthPercentile = if (bbWidthWindow.size >= 10) {
            val rankCount = bbWidthWindow.count { it <= bbWidthPct }
            (rankCount.toDouble() / bbWidthWindow.size) * 100.0
        } else {
            50.0
        }

        val rangeWindowStart = max(0, evalIndex - 19)
        var winHigh = Double.NEGATIVE_INFINITY
        var winLow = Double.POSITIVE_INFINITY
        var aboveEma20Count = 0
        var belowEma20Count = 0
        var windowBars = 0
        for (i in rangeWindowStart..evalIndex) {
            val c = closedCandles[i]
            winHigh = max(winHigh, c.high)
            winLow = min(winLow, c.low)
            val barEma20 = ema20Series.getOrNull(i) ?: ema20
            if (c.close >= barEma20) aboveEma20Count++ else belowEma20Count++
            windowBars++
        }
        val rangeRatio = if (atr14 > 0.0 && winHigh.isFinite() && winLow.isFinite()) {
            (winHigh - winLow) / atr14
        } else {
            0.0
        }
        val bullPersistence = (aboveEma20Count.toDouble() / windowBars.coerceAtLeast(1)) * 100.0
        val bearPersistence = (belowEma20Count.toDouble() / windowBars.coerceAtLeast(1)) * 100.0
        val dominantPersistence = max(bullPersistence, bearPersistence)

        val volSma = series.volumeSma20.getOrNull(evalIndex) ?: current.volume
        val volumeRatio = if (volSma > 0.0) current.volume / volSma else 1.0

        val isHighVol = atrPct >= 2.8 || bbWidthPct >= 10.5 || (bbWidthPercentile >= 92.0 && atrPct >= 1.6)
        val isCompression = !isHighVol &&
            bbWidthWindow.size >= 15 &&
            bbWidthPercentile <= 22.0 &&
            bbWidthPct <= 2.3 &&
            adx14 < 22.0 &&
            rangeRatio <= 4.8

        val strongBull = close > ema20 &&
            ema20 > ema50 &&
            ema20SlopePct > 0.035 &&
            (ema200 == null || close > ema200) &&
            adx14 >= 22.0 &&
            plusDi > minusDi &&
            bullPersistence >= 60.0

        val strongBear = close < ema20 &&
            ema20 < ema50 &&
            ema20SlopePct < -0.035 &&
            (ema200 == null || close < ema200) &&
            adx14 >= 22.0 &&
            minusDi > plusDi &&
            bearPersistence >= 60.0

        val emaCrossTransition =
            (ema20 > ema50 && ema20SlopePct < -0.03 && close < ema20) ||
                (ema20 < ema50 && ema20SlopePct > 0.03 && close > ema20) ||
                (abs(ema20 - ema50) / close < 0.0025 && adx14 in 15.0..26.0 && abs(ema20SlopePct) >= 0.03)

        val isRange = !isHighVol &&
            !isCompression &&
            adx14 < 18.0 &&
            abs(ema20SlopePct) < 0.07 &&
            rangeRatio <= 6.2 &&
            bbWidthPct < 5.5

        val regime = when {
            isHighVol -> MarketRegime8.HIGH_VOLATILITY
            isCompression -> MarketRegime8.VOLATILITY_COMPRESSION
            strongBull -> MarketRegime8.STRONG_BULLISH_TREND
            strongBear -> MarketRegime8.STRONG_BEARISH_TREND
            emaCrossTransition -> MarketRegime8.TREND_TRANSITION
            isRange -> MarketRegime8.RANGE_BOUND
            else -> MarketRegime8.WEAK_TREND
        }

        val (permitted, blocked) = strategyPermissionsFor(regime)
        val confidence = computeRegimeConfidence(
            regime = regime,
            adx14 = adx14,
            ema20SlopePct = ema20SlopePct,
            bbWidthPercentile = bbWidthPercentile,
            persistence = dominantPersistence
        )

        val summary = buildString {
            append(regime.label)
            append(" • ADX ${String.format(Locale.US, "%.1f", adx14)}")
            append(" • ATR ${String.format(Locale.US, "%.2f", atrPct)}%")
            append(" • BBW ${String.format(Locale.US, "%.2f", bbWidthPct)}% (P${String.format(Locale.US, "%.0f", bbWidthPercentile)})")
            append(" • EMA20 Slope ${if (ema20SlopePct >= 0) "+" else ""}${String.format(Locale.US, "%.2f", ema20SlopePct)}%")
        }

        return MarketRegimeReport(
            regime = regime,
            confidenceScore = confidence,
            ema20SlopePct = ema20SlopePct,
            ema50SlopePct = ema50SlopePct,
            adx14 = adx14,
            plusDi = plusDi,
            minusDi = minusDi,
            atrPct = atrPct,
            bbWidthPct = bbWidthPct,
            bbWidthPercentile = bbWidthPercentile,
            rangeRatio = rangeRatio,
            trendPersistencePct = dominantPersistence,
            volumeRatio = volumeRatio,
            permittedStrategies = permitted,
            blockedStrategies = blocked,
            summary = summary
        )
    }

    private fun strategyPermissionsFor(
        regime: MarketRegime8
    ): Pair<Set<StrategyPermission>, Set<StrategyPermission>> {
        val all = StrategyPermission.entries.toSet()
        val permitted = when (regime) {
            MarketRegime8.STRONG_BULLISH_TREND,
            MarketRegime8.STRONG_BEARISH_TREND -> setOf(
                StrategyPermission.TREND_FOLLOWING_PULLBACK,
                StrategyPermission.BREAKOUT_CONTINUATION
            )
            MarketRegime8.WEAK_TREND -> setOf(
                StrategyPermission.TREND_FOLLOWING_PULLBACK,
                StrategyPermission.BREAKOUT_CONTINUATION,
                StrategyPermission.MEAN_REVERSION_SR
            )
            MarketRegime8.RANGE_BOUND -> setOf(
                StrategyPermission.MEAN_REVERSION_SR,
                StrategyPermission.REVERSAL_CHOCH_SWEEP
            )
            MarketRegime8.HIGH_VOLATILITY -> setOf(
                StrategyPermission.REVERSAL_CHOCH_SWEEP,
                StrategyPermission.TREND_FOLLOWING_PULLBACK
            )
            MarketRegime8.VOLATILITY_COMPRESSION -> setOf(
                StrategyPermission.BREAKOUT_CONTINUATION
            )
            MarketRegime8.TREND_TRANSITION -> setOf(
                StrategyPermission.REVERSAL_CHOCH_SWEEP,
                StrategyPermission.TREND_FOLLOWING_PULLBACK
            )
            MarketRegime8.UNCLASSIFIED_INSUFFICIENT_DATA -> emptySet()
        }
        return permitted to (all - permitted)
    }

    private fun computeRegimeConfidence(
        regime: MarketRegime8,
        adx14: Double,
        ema20SlopePct: Double,
        bbWidthPercentile: Double,
        persistence: Double
    ): Int = when (regime) {
        MarketRegime8.STRONG_BULLISH_TREND,
        MarketRegime8.STRONG_BEARISH_TREND -> {
            (60 + ((adx14 - 22.0) * 1.2).toInt().coerceIn(0, 20) +
                ((persistence - 60.0) * 0.5).toInt().coerceIn(0, 20)).coerceIn(60, 98)
        }
        MarketRegime8.VOLATILITY_COMPRESSION -> {
            (72 + ((22.0 - bbWidthPercentile) * 1.1).toInt().coerceIn(0, 24)).coerceIn(65, 96)
        }
        MarketRegime8.HIGH_VOLATILITY -> {
            (70 + ((bbWidthPercentile - 80.0) * 1.2).toInt().coerceIn(0, 25)).coerceIn(65, 96)
        }
        MarketRegime8.RANGE_BOUND -> {
            (65 + ((18.5 - adx14) * 1.5).toInt().coerceIn(0, 25)).coerceIn(60, 92)
        }
        MarketRegime8.TREND_TRANSITION -> 64
        MarketRegime8.WEAK_TREND -> {
            (55 + (abs(ema20SlopePct) * 80.0).toInt().coerceIn(0, 20)).coerceIn(50, 78)
        }
        MarketRegime8.UNCLASSIFIED_INSUFFICIENT_DATA -> 0
    }

    private fun unclassifiedReport(reason: String): MarketRegimeReport = MarketRegimeReport(
        regime = MarketRegime8.UNCLASSIFIED_INSUFFICIENT_DATA,
        confidenceScore = 0,
        ema20SlopePct = 0.0,
        ema50SlopePct = 0.0,
        adx14 = 0.0,
        plusDi = 0.0,
        minusDi = 0.0,
        atrPct = 0.0,
        bbWidthPct = 0.0,
        bbWidthPercentile = 0.0,
        rangeRatio = 0.0,
        trendPersistencePct = 0.0,
        volumeRatio = 1.0,
        permittedStrategies = emptySet(),
        blockedStrategies = StrategyPermission.entries.toSet(),
        summary = reason
    )
}
