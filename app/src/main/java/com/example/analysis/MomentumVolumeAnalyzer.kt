package com.example.analysis

import com.example.model.Candle
import com.example.model.IndicatorSeries
import com.example.model.MomentumVolumeReport
import com.example.model.TrendBias
import com.example.model.VwapAnalysis
import java.util.Locale

/**
 * Layer 5: Indicators, Momentum, Volume & Volatility Summarizer.
 * Uses EMA 20 / 50 / 200, RSI(14) + non-overlapping swing divergence,
 * MACD(12,26,9), ATR(14), ADX(14), Volume state, and VWAP.
 * Keeps correlated buckets explicitly separated to prevent double-counting.
 */
object MomentumVolumeAnalyzer {

    fun analyze(
        closedCandles: List<Candle>,
        series: IndicatorSeries,
        adxSeries: List<AdxPoint?>?,
        rsiDivergence: RsiDivergenceType,
        vwap: VwapAnalysis?,
        evalIndex: Int = closedCandles.lastIndex
    ): MomentumVolumeReport {
        val current = closedCandles.getOrNull(evalIndex) ?: closedCandles.last()
        val prevIdx = (evalIndex - 1).coerceAtLeast(0)
        val close = current.close.coerceAtLeast(1e-9)

        val ema20 = (series.ema20.ifEmpty { series.ema21 }).getOrNull(evalIndex) ?: close
        val ema50 = series.ema50.getOrNull(evalIndex) ?: ema20
        val ema200 = series.ema200.getOrNull(evalIndex)

        val vs20 = ((close - ema20) / ema20.coerceAtLeast(1e-9)) * 100.0
        val vs50 = ((close - ema50) / ema50.coerceAtLeast(1e-9)) * 100.0
        val vs200 = ema200?.let { ((close - it) / it.coerceAtLeast(1e-9)) * 100.0 }

        val rsi14 = series.rsi14.getOrNull(evalIndex) ?: 50.0
        val prevRsi14 = series.rsi14.getOrNull(prevIdx) ?: rsi14

        val macdLine = series.macdLine.getOrNull(evalIndex) ?: 0.0
        val macdSignal = series.macdSignal.getOrNull(evalIndex) ?: 0.0
        val macdHist = series.macdHist.getOrNull(evalIndex) ?: 0.0
        val prevMacdHist = series.macdHist.getOrNull(prevIdx) ?: macdHist

        val atr14 = (series.atr14.getOrNull(evalIndex) ?: (close * 0.01)).coerceAtLeast(close * 0.0005)
        val atrPct = (atr14 / close) * 100.0

        val adxPt = adxSeries?.getOrNull(evalIndex)
        val adx14 = adxPt?.adx ?: 0.0
        val plusDi = adxPt?.plusDi ?: 0.0
        val minusDi = adxPt?.minusDi ?: 0.0

        val volSma = series.volumeSma20.getOrNull(evalIndex) ?: current.volume
        val volumeRatio = if (volSma > 0.0) current.volume / volSma else 1.0
        val volumeState = when {
            volumeRatio >= 1.8 -> "Breakout Volume Surge (${String.format(Locale.US, "%.2f", volumeRatio)}x)"
            volumeRatio >= 1.2 -> "Volume Expansion (${String.format(Locale.US, "%.2f", volumeRatio)}x)"
            volumeRatio >= 0.8 -> "Normal Volume (${String.format(Locale.US, "%.2f", volumeRatio)}x)"
            else -> "Low Volume Contraction (${String.format(Locale.US, "%.2f", volumeRatio)}x)"
        }

        val emaStackBias = when {
            close > ema20 && ema20 > ema50 && (ema200 == null || ema50 > ema200) && adx14 >= 20.0 -> TrendBias.STRONG_BULLISH
            close > ema20 && ema20 >= ema50 -> TrendBias.BULLISH
            close < ema20 && ema20 < ema50 && (ema200 == null || ema50 < ema200) && adx14 >= 20.0 -> TrendBias.STRONG_BEARISH
            close < ema20 && ema20 <= ema50 -> TrendBias.BEARISH
            else -> TrendBias.NEUTRAL
        }

        val divLabel = when (rsiDivergence) {
            RsiDivergenceType.BULLISH -> "Bullish Swing Divergence"
            RsiDivergenceType.BEARISH -> "Bearish Swing Divergence"
            RsiDivergenceType.NONE -> "None"
        }

        val vwapPrice = vwap?.sessionVwap
        val vwapDistPct = vwap?.priceDistancePct

        val summary = buildString {
            append("EMA20/50 ${emaStackBias.label}")
            append(" • RSI ${String.format(Locale.US, "%.1f", rsi14)}")
            if (rsiDivergence != RsiDivergenceType.NONE) append(" ($divLabel)")
            append(" • MACD Hist ${if (macdHist >= 0) "+" else ""}${String.format(Locale.US, "%.4f", macdHist)}")
            append(" • $volumeState")
        }

        return MomentumVolumeReport(
            ema20 = ema20,
            ema50 = ema50,
            ema200 = ema200,
            priceVsEma20Pct = vs20,
            priceVsEma50Pct = vs50,
            priceVsEma200Pct = vs200,
            emaStackBias = emaStackBias,
            rsi14 = rsi14,
            prevRsi14 = prevRsi14,
            rsiDivergence = divLabel,
            macdLine = macdLine,
            macdSignal = macdSignal,
            macdHist = macdHist,
            prevMacdHist = prevMacdHist,
            atr14 = atr14,
            atrPct = atrPct,
            adx14 = adx14,
            plusDi = plusDi,
            minusDi = minusDi,
            volumeRatio = volumeRatio,
            volumeState = volumeState,
            vwapPrice = vwapPrice,
            vwapDistancePct = vwapDistPct,
            momentumSummary = summary
        )
    }
}
