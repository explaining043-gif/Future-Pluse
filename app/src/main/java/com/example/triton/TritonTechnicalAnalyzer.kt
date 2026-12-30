package com.example.triton

import com.example.model.Candle
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Independent classic technical indicator calculator for TRITON ENGINE.
 * Mirrors the exact classic indicator formulas (EMA 9/21/50/200, MACD 12/26/9, RSI 14,
 * non-overlapping swing RSI divergence, Bollinger Bands 20/2σ, ATR 14, Volume Ratio 20)
 * without coupling to ATLAS or ORION runtime state.
 */
object TritonTechnicalAnalyzer {

    fun computeSnapshot(
        closedCandles: List<Candle>,
        config: TritonConfiguration = TritonConfiguration.DEFAULT
    ): TritonIndicatorSnapshot {
        val closes = closedCandles.map { it.close }
        val lastIdx = closedCandles.lastIndex
        val prevIdx = (lastIdx - 1).coerceAtLeast(0)
        val signalPrice = closedCandles[lastIdx].close

        val ema9 = computeEma(closes, 9)
        val ema21 = computeEma(closes, 21)
        val ema50 = computeEma(closes, 50)
        val ema200 = computeEma(closes, 200)
        val rsi14 = computeRsi(closes, 14)
        val (macdLine, macdSig, macdHist) = computeMacd(closes, 12, 26, 9)
        val (bbUpper, bbMid, bbLower) = computeBollingerBands(closes, 20, 2.0)
        val atr14 = computeAtr(closedCandles, 14)

        val upper = bbUpper[lastIdx] ?: signalPrice
        val mid = bbMid[lastIdx] ?: signalPrice
        val lower = bbLower[lastIdx] ?: signalPrice
        val bbWidthPct = if (mid > 0.0) ((upper - lower) / mid) * 100.0 else 0.0

        val latestAtr = atr14[lastIdx]?.takeIf { it.isFinite() && it > 0.0 } ?: (signalPrice * 0.005)
        val volWindow = closedCandles.takeLast(21).dropLast(1)
        val avgVol = if (volWindow.isNotEmpty()) volWindow.map { it.volume }.average() else closedCandles[lastIdx].volume
        val volumeRatio = if (avgVol > 0.0) closedCandles[lastIdx].volume / avgVol else 1.0

        val divergence = detectSwingRsiDivergence(
            candles = closedCandles,
            rsi = rsi14,
            atr = atr14,
            pivotRadius = config.divergencePivotRadius,
            minCandles = config.divergenceMinCandles,
            minRsiDelta = config.divergenceMinRsiDelta
        )

        return TritonIndicatorSnapshot(
            signalPrice = signalPrice,
            latestEma9 = ema9[lastIdx] ?: signalPrice,
            latestEma21 = ema21[lastIdx] ?: signalPrice,
            latestEma50 = ema50[lastIdx] ?: signalPrice,
            latestEma200 = ema200[lastIdx],
            prevEma9 = ema9[prevIdx] ?: (ema9[lastIdx] ?: signalPrice),
            prevEma21 = ema21[prevIdx] ?: (ema21[lastIdx] ?: signalPrice),
            latestRsi = rsi14[lastIdx] ?: 50.0,
            prevRsi = rsi14[prevIdx] ?: (rsi14[lastIdx] ?: 50.0),
            latestMacd = macdLine[lastIdx] ?: 0.0,
            latestMacdSignal = macdSig[lastIdx] ?: 0.0,
            latestMacdHist = macdHist[lastIdx] ?: 0.0,
            prevMacdHist = macdHist[prevIdx] ?: (macdHist[lastIdx] ?: 0.0),
            bbUpper = upper,
            bbMiddle = mid,
            bbLower = lower,
            bbWidthPct = bbWidthPct,
            latestAtr = latestAtr,
            volumeRatio = volumeRatio,
            rsiDivergence = divergence
        )
    }

    fun computeEma(values: List<Double>, period: Int): List<Double?> {
        val result = MutableList<Double?>(values.size) { null }
        if (values.size < period || period <= 0) return result
        val k = 2.0 / (period + 1)
        var ema = values.subList(0, period).average()
        result[period - 1] = ema
        for (i in period until values.size) {
            ema = values[i] * k + ema * (1.0 - k)
            result[i] = ema
        }
        return result
    }

    fun computeRsi(closes: List<Double>, period: Int = 14): List<Double?> {
        val result = MutableList<Double?>(closes.size) { null }
        if (closes.size <= period) return result
        var gainSum = 0.0
        var lossSum = 0.0
        for (i in 1..period) {
            val diff = closes[i] - closes[i - 1]
            if (diff >= 0) gainSum += diff else lossSum += -diff
        }
        var avgGain = gainSum / period
        var avgLoss = lossSum / period
        result[period] = if (avgLoss == 0.0) 100.0 else 100.0 - (100.0 / (1.0 + avgGain / avgLoss))
        for (i in (period + 1) until closes.size) {
            val diff = closes[i] - closes[i - 1]
            val gain = if (diff > 0) diff else 0.0
            val loss = if (diff < 0) -diff else 0.0
            avgGain = (avgGain * (period - 1) + gain) / period
            avgLoss = (avgLoss * (period - 1) + loss) / period
            result[i] = if (avgLoss == 0.0) 100.0 else 100.0 - (100.0 / (1.0 + avgGain / avgLoss))
        }
        return result
    }

    fun computeMacd(
        closes: List<Double>,
        fast: Int = 12,
        slow: Int = 26,
        signalPeriod: Int = 9
    ): Triple<List<Double?>, List<Double?>, List<Double?>> {
        val emaFast = computeEma(closes, fast)
        val emaSlow = computeEma(closes, slow)
        val macdLine = MutableList<Double?>(closes.size) { null }
        val validValues = mutableListOf<Double>()
        val validIndices = mutableListOf<Int>()
        for (i in closes.indices) {
            val f = emaFast[i]
            val s = emaSlow[i]
            if (f != null && s != null) {
                val m = f - s
                macdLine[i] = m
                validValues += m
                validIndices += i
            }
        }
        val sigLine = MutableList<Double?>(closes.size) { null }
        val histLine = MutableList<Double?>(closes.size) { null }
        val sigEma = computeEma(validValues, signalPeriod)
        for (j in validIndices.indices) {
            val idx = validIndices[j]
            val sig = sigEma[j]
            val m = macdLine[idx]
            if (sig != null && m != null) {
                sigLine[idx] = sig
                histLine[idx] = m - sig
            }
        }
        return Triple(macdLine, sigLine, histLine)
    }

    fun computeBollingerBands(
        closes: List<Double>,
        period: Int = 20,
        stdDevMult: Double = 2.0
    ): Triple<List<Double?>, List<Double?>, List<Double?>> {
        val upper = MutableList<Double?>(closes.size) { null }
        val mid = MutableList<Double?>(closes.size) { null }
        val lower = MutableList<Double?>(closes.size) { null }
        if (closes.size < period) return Triple(upper, mid, lower)
        for (i in (period - 1) until closes.size) {
            val slice = closes.subList(i - period + 1, i + 1)
            val mean = slice.average()
            val variance = slice.sumOf { (it - mean) * (it - mean) } / period
            val stdDev = sqrt(variance)
            mid[i] = mean
            upper[i] = mean + stdDevMult * stdDev
            lower[i] = mean - stdDevMult * stdDev
        }
        return Triple(upper, mid, lower)
    }

    fun computeAtr(candles: List<Candle>, period: Int = 14): List<Double?> {
        val result = MutableList<Double?>(candles.size) { null }
        if (candles.size <= period) return result
        val tr = DoubleArray(candles.size)
        tr[0] = candles[0].high - candles[0].low
        for (i in 1 until candles.size) {
            val c = candles[i]
            val pc = candles[i - 1].close
            tr[i] = max(c.high - c.low, max(abs(c.high - pc), abs(c.low - pc)))
        }
        var atr = (1..period).sumOf { tr[it] } / period
        result[period] = atr
        for (i in (period + 1) until candles.size) {
            atr = (atr * (period - 1) + tr[i]) / period
            result[i] = atr
        }
        return result
    }

    fun detectSwingRsiDivergence(
        candles: List<Candle>,
        rsi: List<Double?>,
        atr: List<Double?>,
        pivotRadius: Int = 3,
        minCandles: Int = 45,
        minRsiDelta: Double = 4.0
    ): TritonRsiDivergence {
        if (candles.size < minCandles || rsi.size != candles.size) return TritonRsiDivergence.NONE
        val pivotLows = mutableListOf<Int>()
        val pivotHighs = mutableListOf<Int>()
        val startIdx = 14.coerceAtMost(candles.size - pivotRadius - 1)
        val endIdx = candles.size - pivotRadius - 1
        for (i in startIdx..endIdx) {
            if (rsi[i] == null) continue
            val low = candles[i].low
            val high = candles[i].high
            val isLow = (1..pivotRadius).all { low <= candles[i - it].low && low < candles[i + it].low }
            val isHigh = (1..pivotRadius).all { high >= candles[i - it].high && high > candles[i + it].high }
            if (isLow) pivotLows += i
            if (isHigh) pivotHighs += i
        }
        val recentCutoff = candles.size - 32
        var bull = false
        if (pivotLows.size >= 2) {
            val recent = pivotLows.last()
            val older = pivotLows.dropLast(1).lastOrNull { recent - it >= 5 }
            if (older != null && recent >= recentCutoff) {
                val rRecent = rsi[recent]
                val rOlder = rsi[older]
                val refAtr = atr.getOrNull(recent) ?: (candles[older].low * 0.005)
                val minDelta = max(refAtr * 0.25, candles[older].low * 0.0025)
                if (rRecent != null && rOlder != null &&
                    (candles[older].low - candles[recent].low) >= minDelta &&
                    (rRecent - rOlder) >= minRsiDelta
                ) bull = true
            }
        }
        var bear = false
        if (pivotHighs.size >= 2) {
            val recent = pivotHighs.last()
            val older = pivotHighs.dropLast(1).lastOrNull { recent - it >= 5 }
            if (older != null && recent >= recentCutoff) {
                val rRecent = rsi[recent]
                val rOlder = rsi[older]
                val refAtr = atr.getOrNull(recent) ?: (candles[older].high * 0.005)
                val minDelta = max(refAtr * 0.25, candles[older].high * 0.0025)
                if (rRecent != null && rOlder != null &&
                    (candles[recent].high - candles[older].high) >= minDelta &&
                    (rOlder - rRecent) >= minRsiDelta
                ) bear = true
            }
        }
        return when {
            bull && !bear -> TritonRsiDivergence.BULLISH
            bear && !bull -> TritonRsiDivergence.BEARISH
            else -> TritonRsiDivergence.NONE
        }
    }
}
