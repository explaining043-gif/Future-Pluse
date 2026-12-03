package com.example.analysis.elliott

import com.example.model.Candle
import com.example.model.Timeframe
import com.example.model.WaveDegree
import com.example.model.WavePivot
import kotlin.math.abs
import kotlin.math.max

/**
 * Module 1 & Module 7:
 * Strictly causal ATR-filtered Wave Pivot Detector + Elliott Wave Degree Analyzer.
 *
 * Non-repainting guarantee:
 * - Only inspects closed candles [0..evalIndex].
 * - A pivot at index `p` is marked `isConfirmed = true` ONLY when `p + rightBars <= evalIndex`,
 *   with `confirmedAtIndex = p + rightBars`.
 * - Any single trailing extreme after the last confirmed pivot up to `evalIndex` is surfaced
 *   explicitly with `isConfirmed = false` (provisional forming wave leg).
 */
object WavePivotDetector {

    data class PivotDetectionResult(
        val pivots: List<WavePivot>,
        val confirmedCount: Int,
        val hasProvisionalPivot: Boolean,
        val effectiveMinSwingAtr: Double,
        val dataSufficient: Boolean
    )

    fun detectAdaptivePivots(
        candles: List<Candle>,
        atrSeries: List<Double?>,
        evalIndex: Int = candles.lastIndex,
        leftBars: Int = 3,
        rightBars: Int = 2,
        minSwingAtrMultiplier: Double = 1.15,
        lookbackBars: Int = 220
    ): PivotDetectionResult {
        if (candles.isEmpty() || evalIndex < 15 || evalIndex > candles.lastIndex) {
            return PivotDetectionResult(
                pivots = emptyList(),
                confirmedCount = 0,
                hasProvisionalPivot = false,
                effectiveMinSwingAtr = 0.0,
                dataSufficient = false
            )
        }

        val currentClose = candles[evalIndex].close.coerceAtLeast(1e-9)
        val latestAtr = (atrSeries.getOrNull(evalIndex) ?: estimateFallbackAtr(candles, evalIndex))
            .coerceAtLeast(currentClose * 0.0015)

        val startIdx = (evalIndex - lookbackBars).coerceAtLeast(leftBars)
        val maxConfirmedIdx = (evalIndex - rightBars).coerceAtLeast(startIdx)

        // Collect all strictly causal confirmed local swing highs/lows
        val rawCandidates = mutableListOf<WavePivot>()
        for (p in startIdx..maxConfirmedIdx) {
            val h = candles[p].high
            val l = candles[p].low
            val localAtr = (atrSeries.getOrNull(p) ?: latestAtr).coerceAtLeast(currentClose * 0.0012)

            val isHighLeft = (1..leftBars).all { h >= candles[p - it].high }
            val isHighRight = (1..rightBars).all { h > candles[p + it].high }
            if (isHighLeft && isHighRight) {
                val neighborLow = ((p - leftBars)..(p + rightBars)).minOf { candles[it].low }
                val promAtr = (h - neighborLow) / localAtr
                if (promAtr >= 0.45) {
                    rawCandidates += WavePivot(
                        index = p,
                        timestampMillis = candles[p].openTime,
                        price = h,
                        isHigh = true,
                        isConfirmed = true,
                        confirmedAtIndex = p + rightBars,
                        atrProminence = promAtr
                    )
                }
            }

            val isLowLeft = (1..leftBars).all { l <= candles[p - it].low }
            val isLowRight = (1..rightBars).all { l < candles[p + it].low }
            if (isLowLeft && isLowRight) {
                val neighborHigh = ((p - leftBars)..(p + rightBars)).maxOf { candles[it].high }
                val promAtr = (neighborHigh - l) / localAtr
                if (promAtr >= 0.45) {
                    rawCandidates += WavePivot(
                        index = p,
                        timestampMillis = candles[p].openTime,
                        price = l,
                        isHigh = false,
                        isConfirmed = true,
                        confirmedAtIndex = p + rightBars,
                        atrProminence = promAtr
                    )
                }
            }
        }

        // Order strictly by candle index (and prominence if both occurred on an outside bar)
        val ordered = rawCandidates.sortedWith(compareBy<WavePivot> { it.index }.thenByDescending { it.atrProminence })

        // Adaptive ATR ZigZag alternation filter (never look ahead beyond evalIndex)
        val minSwingPrice = latestAtr * minSwingAtrMultiplier.coerceIn(0.6, 2.5)
        val alternating = mutableListOf<WavePivot>()
        for (cand in ordered) {
            if (alternating.isEmpty()) {
                alternating += cand
                continue
            }
            val last = alternating.last()
            if (cand.isHigh == last.isHigh) {
                // Same polarity: extend if strictly more extreme
                val moreExtreme = if (cand.isHigh) cand.price > last.price else cand.price < last.price
                if (moreExtreme) {
                    alternating[alternating.lastIndex] = cand
                }
            } else {
                // Opposite polarity: require ATR-normalized swing amplitude
                val moveAtr = abs(cand.price - last.price) / latestAtr
                val movePct = abs(cand.price - last.price) / last.price.coerceAtLeast(1e-9)
                if (abs(cand.price - last.price) >= minSwingPrice || (moveAtr >= 0.85 && movePct >= 0.003)) {
                    alternating += cand
                }
            }
        }

        val confirmedCount = alternating.size

        // Check for a single provisional trailing extreme after the last confirmed pivot
        var hasProvisional = false
        val lastConfirmed = alternating.lastOrNull()
        val tailStart = ((lastConfirmed?.index ?: startIdx) + 1).coerceAtMost(evalIndex)
        if (lastConfirmed != null && tailStart <= evalIndex) {
            var bestIdx = -1
            var bestPrice = if (lastConfirmed.isHigh) Double.POSITIVE_INFINITY else Double.NEGATIVE_INFINITY
            for (i in tailStart..evalIndex) {
                if (lastConfirmed.isHigh) {
                    if (candles[i].low < bestPrice) {
                        bestPrice = candles[i].low
                        bestIdx = i
                    }
                } else {
                    if (candles[i].high > bestPrice) {
                        bestPrice = candles[i].high
                        bestIdx = i
                    }
                }
            }
            if (bestIdx >= 0) {
                val move = abs(bestPrice - lastConfirmed.price)
                if (move >= latestAtr * 0.70) {
                    alternating += WavePivot(
                        index = bestIdx,
                        timestampMillis = candles[bestIdx].openTime,
                        price = bestPrice,
                        isHigh = !lastConfirmed.isHigh,
                        isConfirmed = false,
                        confirmedAtIndex = evalIndex,
                        atrProminence = move / latestAtr
                    )
                    hasProvisional = true
                }
            }
        }

        return PivotDetectionResult(
            pivots = alternating,
            confirmedCount = confirmedCount,
            hasProvisionalPivot = hasProvisional,
            effectiveMinSwingAtr = minSwingAtrMultiplier,
            dataSufficient = confirmedCount >= 4
        )
    }

    private fun estimateFallbackAtr(candles: List<Candle>, evalIndex: Int): Double {
        val from = (evalIndex - 14).coerceAtLeast(1)
        var sumTr = 0.0
        var count = 0
        for (i in from..evalIndex) {
            val c = candles[i]
            val prevClose = candles[i - 1].close
            val tr = max(c.high - c.low, max(abs(c.high - prevClose), abs(c.low - prevClose)))
            sumTr += tr
            count++
        }
        return if (count > 0) sumTr / count else (candles[evalIndex].high - candles[evalIndex].low)
    }
}

object WaveDegreeAnalyzer {
    fun classifyDegree(timeframe: Timeframe, pivots: List<WavePivot>): WaveDegree {
        val barSpan = if (pivots.size >= 2) (pivots.last().index - pivots.first().index) else 0
        return when (timeframe) {
            Timeframe.D1 -> if (barSpan >= 90) WaveDegree.PRIMARY else WaveDegree.INTERMEDIATE
            Timeframe.H4 -> if (barSpan >= 100) WaveDegree.INTERMEDIATE else WaveDegree.MINOR
            Timeframe.H1 -> if (barSpan >= 110) WaveDegree.MINOR else WaveDegree.MINUTE
            Timeframe.M15 -> if (barSpan >= 120) WaveDegree.MINUTE else WaveDegree.MINUETTE
            Timeframe.M5, Timeframe.M1 -> WaveDegree.SUBMINUETTE
        }
    }
}
