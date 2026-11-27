package com.example.analysis

import com.example.model.Candle
import kotlin.math.abs
import kotlin.math.max

data class AdxPoint(
    val adx: Double,
    val plusDi: Double,
    val minusDi: Double
)

object MarketIndicators {

    /**
     * Wilder's ADX(14), +DI(14), -DI(14).
     * Requires at least (2 * period + 1) candles for the first valid ADX value.
     */
    fun computeAdx(candles: List<Candle>, period: Int = 14): List<AdxPoint?> {
        val result = MutableList<AdxPoint?>(candles.size) { null }
        if (candles.size < period * 2) return result

        val tr = DoubleArray(candles.size)
        val plusDm = DoubleArray(candles.size)
        val minusDm = DoubleArray(candles.size)

        for (i in 1 until candles.size) {
            val curr = candles[i]
            val prev = candles[i - 1]
            tr[i] = max(
                curr.high - curr.low,
                max(abs(curr.high - prev.close), abs(curr.low - prev.close))
            )
            val upMove = curr.high - prev.high
            val downMove = prev.low - curr.low
            plusDm[i] = if (upMove > downMove && upMove > 0.0) upMove else 0.0
            minusDm[i] = if (downMove > upMove && downMove > 0.0) downMove else 0.0
        }

        var smoothTr = (1..period).sumOf { tr[it] }
        var smoothPlusDm = (1..period).sumOf { plusDm[it] }
        var smoothMinusDm = (1..period).sumOf { minusDm[it] }

        val dxValues = DoubleArray(candles.size)
        val plusDiArr = DoubleArray(candles.size)
        val minusDiArr = DoubleArray(candles.size)

        for (i in period until candles.size) {
            if (i > period) {
                smoothTr = smoothTr - (smoothTr / period) + tr[i]
                smoothPlusDm = smoothPlusDm - (smoothPlusDm / period) + plusDm[i]
                smoothMinusDm = smoothMinusDm - (smoothMinusDm / period) + minusDm[i]
            }
            val pDi = if (smoothTr > 0.0) (smoothPlusDm / smoothTr) * 100.0 else 0.0
            val mDi = if (smoothTr > 0.0) (smoothMinusDm / smoothTr) * 100.0 else 0.0
            plusDiArr[i] = pDi
            minusDiArr[i] = mDi
            val diSum = pDi + mDi
            dxValues[i] = if (diSum > 0.0) (abs(pDi - mDi) / diSum) * 100.0 else 0.0
        }

        val firstAdxIdx = period * 2 - 1
        var adx = (period..firstAdxIdx).sumOf { dxValues[it] } / period
        result[firstAdxIdx] = AdxPoint(
            adx = adx,
            plusDi = plusDiArr[firstAdxIdx],
            minusDi = minusDiArr[firstAdxIdx]
        )

        for (i in (firstAdxIdx + 1) until candles.size) {
            adx = ((adx * (period - 1)) + dxValues[i]) / period
            result[i] = AdxPoint(
                adx = adx,
                plusDi = plusDiArr[i],
                minusDi = minusDiArr[i]
            )
        }
        return result
    }
}
