package com.example.analysis

import com.example.model.Candle
import com.example.model.LiquidityAnalysis
import com.example.model.LiquidityPool
import com.example.model.LiquidityPoolType
import com.example.model.LiquiditySweepEvent
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Strictly causal Liquidity Analysis Engine.
 * - Maps Buy-Side Liquidity (BSL / Equal Highs), Sell-Side Liquidity (SSL / Equal Lows),
 *   Previous UTC Day High/Low (PDH/PDL), and Previous 8h UTC Session High/Low (PSH/PSL).
 * - Detects stop-run liquidity sweeps / stop hunts + closed-candle reclaim confirmation without look-ahead bias.
 * - Sweeps alone are treated as liquidity events, never standalone trade signals.
 */
object LiquidityAnalysisEngine {

    private const val DAY_MS = 86_400_000L
    private const val SESSION_MS = 8 * 3_600_000L

    private data class PeriodExtremes(
        val high: Double,
        val low: Double,
        val endBarIdx: Int
    )

    fun analyze(
        candles: List<Candle>,
        pivotHighs: List<Pair<Int, Double>>,
        pivotLows: List<Pair<Int, Double>>,
        atr: Double,
        volumeSma20: List<Double?>,
        evalIndex: Int = candles.lastIndex,
        rightBars: Int = 2
    ): LiquidityAnalysis {
        if (candles.isEmpty() || evalIndex < 15 || evalIndex > candles.lastIndex) {
            return LiquidityAnalysis(
                buySidePools = emptyList(),
                sellSidePools = emptyList(),
                equalHighs = emptyList(),
                equalLows = emptyList(),
                latestSweep = null,
                summary = "Insufficient history for liquidity mapping"
            )
        }

        val current = candles[evalIndex]
        val safeAtr = atr.coerceAtLeast(current.close * 0.001)
        val eqTol = max(current.close * 0.0025, safeAtr * 0.28)
        val minPierce = max(current.close * 0.0005, safeAtr * 0.08)

        val highClusters = clusterEqualPivots(pivotHighs, eqTol)
        val lowClusters = clusterEqualPivots(pivotLows, eqTol)

        val buyPools = mutableListOf<LiquidityPool>()
        val sellPools = mutableListOf<LiquidityPool>()
        val recentSweeps = mutableListOf<LiquiditySweepEvent>()

        for (cluster in highClusters) {
            val isEq = cluster.size >= 2 && (cluster.maxOf { it.first } - cluster.minOf { it.first } >= 4)
            val poolType = if (isEq) LiquidityPoolType.BUY_SIDE_EQH else LiquidityPoolType.SWING_BSL
            val levelPrice = cluster.maxOf { it.second }
            val knownAt = (cluster.maxOf { it.first } + rightBars).coerceAtMost(evalIndex)

            val sweepCheck = evaluateSweepOnPool(
                candles = candles,
                volumeSma20 = volumeSma20,
                levelPrice = levelPrice,
                isBuySide = true,
                knownAt = knownAt,
                evalIndex = evalIndex,
                safeAtr = safeAtr,
                minPierce = minPierce,
                poolType = poolType
            )

            if (levelPrice > current.close || (sweepCheck.sweepEvent != null && sweepCheck.sweepEvent.sweepBarAge <= 4)) {
                buyPools += LiquidityPool(
                    type = poolType,
                    price = levelPrice,
                    touchCount = cluster.size,
                    isSwept = sweepCheck.wasBreachedOrSwept,
                    sweepAgeBars = sweepCheck.sweepEvent?.sweepBarAge,
                    sweepConfirmedByClose = sweepCheck.sweepEvent?.confirmedByClose == true
                )
            }
            if (sweepCheck.sweepEvent != null && sweepCheck.sweepEvent.sweepBarAge <= 4) {
                recentSweeps += sweepCheck.sweepEvent
            }
        }

        for (cluster in lowClusters) {
            val isEq = cluster.size >= 2 && (cluster.maxOf { it.first } - cluster.minOf { it.first } >= 4)
            val poolType = if (isEq) LiquidityPoolType.SELL_SIDE_EQL else LiquidityPoolType.SWING_SSL
            val levelPrice = cluster.minOf { it.second }
            val knownAt = (cluster.maxOf { it.first } + rightBars).coerceAtMost(evalIndex)

            val sweepCheck = evaluateSweepOnPool(
                candles = candles,
                volumeSma20 = volumeSma20,
                levelPrice = levelPrice,
                isBuySide = false,
                knownAt = knownAt,
                evalIndex = evalIndex,
                safeAtr = safeAtr,
                minPierce = minPierce,
                poolType = poolType
            )

            if (levelPrice < current.close || (sweepCheck.sweepEvent != null && sweepCheck.sweepEvent.sweepBarAge <= 4)) {
                sellPools += LiquidityPool(
                    type = poolType,
                    price = levelPrice,
                    touchCount = cluster.size,
                    isSwept = sweepCheck.wasBreachedOrSwept,
                    sweepAgeBars = sweepCheck.sweepEvent?.sweepBarAge,
                    sweepConfirmedByClose = sweepCheck.sweepEvent?.confirmedByClose == true
                )
            }
            if (sweepCheck.sweepEvent != null && sweepCheck.sweepEvent.sweepBarAge <= 4) {
                recentSweeps += sweepCheck.sweepEvent
            }
        }

        // Previous UTC Day High/Low (PDH/PDL) & Previous 8h UTC Session High/Low (PSH/PSL)
        val prevDay = extractPreviousBucketExtremes(candles, evalIndex, DAY_MS, minBarsInBucket = 2)
        val prevSession = extractPreviousBucketExtremes(candles, evalIndex, SESSION_MS, minBarsInBucket = 2)

        listOfNotNull(
            prevDay?.let { Triple(LiquidityPoolType.PREV_DAY_HIGH, it.high, it.endBarIdx) to true },
            prevDay?.let { Triple(LiquidityPoolType.PREV_DAY_LOW, it.low, it.endBarIdx) to false },
            prevSession?.let { Triple(LiquidityPoolType.PREV_SESSION_HIGH, it.high, it.endBarIdx) to true },
            prevSession?.let { Triple(LiquidityPoolType.PREV_SESSION_LOW, it.low, it.endBarIdx) to false }
        ).forEach { (meta, isBuySide) ->
            val (poolType, levelPrice, knownAt) = meta
            val sweepCheck = evaluateSweepOnPool(
                candles = candles,
                volumeSma20 = volumeSma20,
                levelPrice = levelPrice,
                isBuySide = isBuySide,
                knownAt = knownAt,
                evalIndex = evalIndex,
                safeAtr = safeAtr,
                minPierce = minPierce,
                poolType = poolType
            )
            val pool = LiquidityPool(
                type = poolType,
                price = levelPrice,
                touchCount = 1,
                isSwept = sweepCheck.wasBreachedOrSwept,
                sweepAgeBars = sweepCheck.sweepEvent?.sweepBarAge,
                sweepConfirmedByClose = sweepCheck.sweepEvent?.confirmedByClose == true
            )
            if (isBuySide) {
                if (levelPrice > current.close || (sweepCheck.sweepEvent != null && sweepCheck.sweepEvent.sweepBarAge <= 4)) {
                    buyPools += pool
                }
            } else {
                if (levelPrice < current.close || (sweepCheck.sweepEvent != null && sweepCheck.sweepEvent.sweepBarAge <= 4)) {
                    sellPools += pool
                }
            }
            if (sweepCheck.sweepEvent != null && sweepCheck.sweepEvent.sweepBarAge <= 4) {
                recentSweeps += sweepCheck.sweepEvent
            }
        }

        val sortedBuyPools = buyPools
            .sortedBy { abs(it.price - current.close) }
            .take(6)
        val sortedSellPools = sellPools
            .sortedBy { abs(current.close - it.price) }
            .take(6)
        val eqHighs = sortedBuyPools.filter { it.type == LiquidityPoolType.BUY_SIDE_EQH }
        val eqLows = sortedSellPools.filter { it.type == LiquidityPoolType.SELL_SIDE_EQL }

        val latestSweep = recentSweeps
            .sortedWith(compareBy<LiquiditySweepEvent>({ !it.confirmedByClose }, { it.sweepBarAge }, { -it.wickDepthAtr }))
            .firstOrNull()

        val stopHuntDetected = latestSweep != null
        val reclaimConfirmed = latestSweep?.confirmedByClose == true

        val summary = buildString {
            append("BSL: ${sortedBuyPools.size} (${eqHighs.size} EQH)")
            append(" • SSL: ${sortedSellPools.size} (${eqLows.size} EQL)")
            if (prevDay != null) {
                append(" • PDH/PDL mapped")
            }
            if (latestSweep != null) {
                val tag = if (latestSweep.isBullishReclaim) "Bullish SSL Sweep" else "Bearish BSL Sweep"
                val conf = if (latestSweep.confirmedByClose) "Reclaim Confirmed" else "Unconfirmed Stop Hunt"
                append(" • $tag ($conf, ${latestSweep.sweepBarAge}b)")
            }
        }

        return LiquidityAnalysis(
            buySidePools = sortedBuyPools,
            sellSidePools = sortedSellPools,
            equalHighs = eqHighs,
            equalLows = eqLows,
            latestSweep = latestSweep,
            summary = summary,
            previousDayHigh = prevDay?.high,
            previousDayLow = prevDay?.low,
            previousSessionHigh = prevSession?.high,
            previousSessionLow = prevSession?.low,
            stopHuntDetected = stopHuntDetected,
            reclaimConfirmed = reclaimConfirmed
        )
    }

    private fun extractPreviousBucketExtremes(
        candles: List<Candle>,
        evalIndex: Int,
        bucketDurationMs: Long,
        minBarsInBucket: Int
    ): PeriodExtremes? {
        val currentBucket = candles[evalIndex].openTime / bucketDurationMs
        var targetBucket: Long? = null
        var high = Double.NEGATIVE_INFINITY
        var low = Double.POSITIVE_INFINITY
        var endBarIdx = -1
        var count = 0

        for (i in evalIndex - 1 downTo 0) {
            val b = candles[i].openTime / bucketDurationMs
            if (b < currentBucket) {
                if (targetBucket == null) {
                    targetBucket = b
                }
                if (b == targetBucket) {
                    high = max(high, candles[i].high)
                    low = min(low, candles[i].low)
                    if (endBarIdx < 0) endBarIdx = i
                    count++
                } else {
                    break
                }
            }
        }
        return if (targetBucket != null && count >= minBarsInBucket && endBarIdx >= 0) {
            PeriodExtremes(high = high, low = low, endBarIdx = endBarIdx)
        } else {
            null
        }
    }

    private data class PoolSweepOutcome(
        val wasBreachedOrSwept: Boolean,
        val sweepEvent: LiquiditySweepEvent?
    )

    private fun evaluateSweepOnPool(
        candles: List<Candle>,
        volumeSma20: List<Double?>,
        levelPrice: Double,
        isBuySide: Boolean,
        knownAt: Int,
        evalIndex: Int,
        safeAtr: Double,
        minPierce: Double,
        poolType: LiquidityPoolType
    ): PoolSweepOutcome {
        var breached = false
        var latestSweep: LiquiditySweepEvent? = null

        for (k in (knownAt + 1)..evalIndex) {
            val c = candles[k]
            val range = (c.high - c.low).coerceAtLeast(1e-9)
            val volSma = volumeSma20.getOrNull(k) ?: c.volume
            val volRatio = if (volSma > 0.0) c.volume / volSma else 1.0

            if (isBuySide) {
                if (c.close > levelPrice + minPierce) {
                    breached = true
                } else if (c.high > levelPrice + minPierce && c.close < levelPrice) {
                    breached = true
                    val wickAtr = (c.high - levelPrice) / safeAtr
                    val upperWickRatio = (c.high - max(c.open, c.close)) / range
                    val closePos = (c.close - c.low) / range
                    val confirmed = wickAtr >= 0.10 &&
                        (upperWickRatio >= 0.30 || (!c.isBullish && closePos <= 0.45)) &&
                        volRatio >= 0.85
                    latestSweep = LiquiditySweepEvent(
                        poolType = poolType,
                        levelPrice = levelPrice,
                        isBullishReclaim = false,
                        sweepBarAge = evalIndex - k,
                        wickDepthAtr = wickAtr,
                        volumeRatio = volRatio,
                        confirmedByClose = confirmed
                    )
                }
            } else {
                if (c.close < levelPrice - minPierce) {
                    breached = true
                } else if (c.low < levelPrice - minPierce && c.close > levelPrice) {
                    breached = true
                    val wickAtr = (levelPrice - c.low) / safeAtr
                    val lowerWickRatio = (min(c.open, c.close) - c.low) / range
                    val closePos = (c.close - c.low) / range
                    val confirmed = wickAtr >= 0.10 &&
                        (lowerWickRatio >= 0.30 || (c.isBullish && closePos >= 0.55)) &&
                        volRatio >= 0.85
                    latestSweep = LiquiditySweepEvent(
                        poolType = poolType,
                        levelPrice = levelPrice,
                        isBullishReclaim = true,
                        sweepBarAge = evalIndex - k,
                        wickDepthAtr = wickAtr,
                        volumeRatio = volRatio,
                        confirmedByClose = confirmed
                    )
                }
            }
        }
        return PoolSweepOutcome(wasBreachedOrSwept = breached, sweepEvent = latestSweep)
    }

    private fun clusterEqualPivots(
        pivots: List<Pair<Int, Double>>,
        tolerance: Double
    ): List<List<Pair<Int, Double>>> {
        if (pivots.isEmpty()) return emptyList()
        val sorted = pivots.sortedBy { it.second }
        val clusters = mutableListOf<MutableList<Pair<Int, Double>>>()
        for (p in sorted) {
            val existing = clusters.lastOrNull()
            if (existing != null && abs(p.second - existing.map { it.second }.average()) <= tolerance) {
                existing += p
            } else {
                clusters += mutableListOf(p)
            }
        }
        return clusters
    }
}
