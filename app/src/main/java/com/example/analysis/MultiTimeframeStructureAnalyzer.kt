package com.example.analysis

import com.example.model.Candle
import com.example.model.MarketStructureState
import com.example.model.MultiTimeframeStructureReport
import com.example.model.Timeframe
import com.example.model.TimeframeConflict
import com.example.model.TimeframeStructureDetail
import com.example.model.TimeframeTrendStatus
import com.example.model.TrendBias
import com.example.model.TrendlineBreak
import com.example.model.TrendlineDirection
import java.util.Locale
import kotlin.math.abs

/**
 * Layer 2: Multi-Timeframe Structure & Trendline Alignment Analyzer.
 * Evaluates Major -> Intermediate -> Setup (+ Optional Timing) structure,
 * causal trendline breaks across confirmed swing pivots, invalidation levels,
 * and explicit timeframe conflicts.
 */
object MultiTimeframeStructureAnalyzer {

    fun analyze(
        configuredStackLabel: String,
        majorTimeframe: Timeframe,
        intermediateTimeframe: Timeframe,
        setupTimeframe: Timeframe,
        timingTimeframe: Timeframe?,
        orderedTimeframes: List<Timeframe>,
        candlesByTimeframe: Map<Timeframe, List<Candle>>,
        statusesByTimeframe: Map<Timeframe, TimeframeTrendStatus>,
        structureByTimeframe: Map<Timeframe, MarketStructureEngine.CausalStructureResult>
    ): MultiTimeframeStructureReport {
        val details = mutableListOf<TimeframeStructureDetail>()
        val trendlineBreaks = mutableListOf<TrendlineBreak>()

        for (tf in orderedTimeframes) {
            val status = statusesByTimeframe[tf] ?: continue
            val structureRes = structureByTimeframe[tf] ?: continue
            val closedCandles = candlesByTimeframe[tf].orEmpty()
            val tlBreak = if (closedCandles.size >= 25) {
                detectCausalTrendlineBreak(
                    timeframe = tf,
                    candles = closedCandles,
                    pivotHighs = structureRes.pivotHighs,
                    pivotLows = structureRes.pivotLows,
                    atr = status.atr14
                )
            } else null
            if (tlBreak != null) {
                trendlineBreaks += tlBreak
            }

            val strength = computeStructuralStrength(status, structureRes)
            val bullInv = structureRes.analysis.externalSwingLow ?: structureRes.analysis.lastSwingLow
            val bearInv = structureRes.analysis.externalSwingHigh ?: structureRes.analysis.lastSwingHigh

            details += TimeframeStructureDetail(
                timeframe = tf,
                roleLabel = status.roleLabel,
                trendBias = status.trend,
                structureState = status.marketStructure,
                structuralStrengthScore = strength,
                lastSwingHigh = structureRes.analysis.lastSwingHigh,
                lastSwingLow = structureRes.analysis.lastSwingLow,
                bullishInvalidationLevel = bullInv,
                bearishInvalidationLevel = bearInv,
                lastStructureEvent = structureRes.analysis.lastEvent,
                trendlineBreak = tlBreak,
                ema20 = status.ema20,
                ema50 = status.ema50,
                ema200 = status.ema200,
                closedAtMillis = status.closedAtMillis
            )
        }

        val majorDetail = details.firstOrNull { it.timeframe == majorTimeframe }
        val interDetail = details.firstOrNull { it.timeframe == intermediateTimeframe }
        val setupDetail = details.firstOrNull { it.timeframe == setupTimeframe }
        val timingDetail = timingTimeframe?.let { tTf -> details.firstOrNull { it.timeframe == tTf } }

        val conflicts = mutableListOf<TimeframeConflict>()
        if (majorDetail != null && setupDetail != null) {
            detectPairConflict(majorDetail, setupDetail, "MAJOR")?.let { conflicts += it }
        }
        if (majorDetail != null && interDetail != null && interDetail.timeframe != majorDetail.timeframe) {
            detectPairConflict(majorDetail, interDetail, "MAJOR")?.let { conflicts += it }
        }
        if (interDetail != null && setupDetail != null && interDetail.timeframe != setupDetail.timeframe) {
            detectPairConflict(interDetail, setupDetail, "MODERATE")?.let { conflicts += it }
        }
        if (setupDetail != null && timingDetail != null && timingDetail.timeframe != setupDetail.timeframe) {
            detectPairConflict(setupDetail, timingDetail, "TIMING")?.let { conflicts += it }
        }

        val overallBias = resolveOverallBias(majorDetail, interDetail, setupDetail)
        val alignmentScore = computeAlignmentScore(details, overallBias, conflicts)
        val hasMajorConflict = conflicts.any { it.severity == "MAJOR" }

        val targetBull = overallBias.isBullish
        val alignedCount = if (overallBias == TrendBias.NEUTRAL) 0 else details.count {
            (targetBull && it.trendBias.isBullish) || (!targetBull && it.trendBias.isBearish)
        }
        val neutralCount = details.count { it.trendBias == TrendBias.NEUTRAL }
        val opposingCount = if (overallBias == TrendBias.NEUTRAL) 0 else details.count {
            (targetBull && it.trendBias.isBearish) || (!targetBull && it.trendBias.isBullish)
        }
        val missingCount = (orderedTimeframes.size - details.size).coerceAtLeast(0)

        val summary = buildString {
            append("${overallBias.label} bias ($alignmentScore% MTF align)")
            if (conflicts.isNotEmpty()) {
                append(" • ${conflicts.size} conflict(s)")
            } else {
                append(" • No HTF conflicts")
            }
            if (trendlineBreaks.isNotEmpty()) {
                append(" • ${trendlineBreaks.first().description}")
            }
        }

        return MultiTimeframeStructureReport(
            configuredStackLabel = configuredStackLabel,
            majorTimeframe = majorTimeframe,
            intermediateTimeframe = intermediateTimeframe,
            setupTimeframe = setupTimeframe,
            timingTimeframe = timingTimeframe,
            timeframeDetails = details,
            overallStructuralBias = overallBias,
            alignmentScore = alignmentScore,
            conflicts = conflicts,
            hasMajorConflict = hasMajorConflict,
            trendlineBreaks = trendlineBreaks,
            summary = summary,
            alignedCount = alignedCount,
            neutralCount = neutralCount,
            opposingCount = opposingCount,
            missingCount = missingCount
        )
    }

    /**
     * Detects closed-bar trendline breaks across the two most recent confirmed descending highs
     * or ascending lows (using only confirmed swing pivots with pivotIdx + rightBars <= lastIndex).
     */
    fun detectCausalTrendlineBreak(
        timeframe: Timeframe,
        candles: List<Candle>,
        pivotHighs: List<Pair<Int, Double>>,
        pivotLows: List<Pair<Int, Double>>,
        atr: Double,
        rightBars: Int = 2,
        evalIndex: Int = candles.lastIndex
    ): TrendlineBreak? {
        if (candles.isEmpty() || evalIndex < 20 || evalIndex > candles.lastIndex) return null
        val safeAtr = atr.coerceAtLeast(candles[evalIndex].close * 0.001)
        val confirmedHighs = pivotHighs.filter { it.first + rightBars <= evalIndex }
        val confirmedLows = pivotLows.filter { it.first + rightBars <= evalIndex }

        // 1. Descending resistance trendline broken above
        if (confirmedHighs.size >= 2) {
            val h1 = confirmedHighs[confirmedHighs.size - 2]
            val h2 = confirmedHighs.last()
            val dx = h2.first - h1.first
            if (dx >= 4 && h2.second < h1.second - safeAtr * 0.15) {
                val slope = (h2.second - h1.second) / dx.toDouble()
                val startScan = (evalIndex - 4).coerceAtLeast(h2.first + rightBars)
                for (bar in evalIndex downTo startScan) {
                    val lineAtBar = h2.second + slope * (bar - h2.first)
                    val linePrev = h2.second + slope * ((bar - 1) - h2.first)
                    if (lineAtBar > 0.0 &&
                        candles[bar - 1].close <= linePrev + safeAtr * 0.05 &&
                        candles[bar].close > lineAtBar + safeAtr * 0.10
                    ) {
                        val age = evalIndex - bar
                        return TrendlineBreak(
                            timeframe = timeframe,
                            direction = TrendlineDirection.DESCENDING_RESISTANCE,
                            brokenAbove = true,
                            trendlinePriceAtBreak = lineAtBar,
                            breakClosePrice = candles[bar].close,
                            barAge = age,
                            anchorIndices = h1.first to h2.first,
                            description = "${timeframe.label} descending resistance broken upward (${age}b ago)"
                        )
                    }
                }
            }
        }

        // 2. Ascending support trendline broken below
        if (confirmedLows.size >= 2) {
            val l1 = confirmedLows[confirmedLows.size - 2]
            val l2 = confirmedLows.last()
            val dx = l2.first - l1.first
            if (dx >= 4 && l2.second > l1.second + safeAtr * 0.15) {
                val slope = (l2.second - l1.second) / dx.toDouble()
                val startScan = (evalIndex - 4).coerceAtLeast(l2.first + rightBars)
                for (bar in evalIndex downTo startScan) {
                    val lineAtBar = l2.second + slope * (bar - l2.first)
                    val linePrev = l2.second + slope * ((bar - 1) - l2.first)
                    if (lineAtBar > 0.0 &&
                        candles[bar - 1].close >= linePrev - safeAtr * 0.05 &&
                        candles[bar].close < lineAtBar - safeAtr * 0.10
                    ) {
                        val age = evalIndex - bar
                        return TrendlineBreak(
                            timeframe = timeframe,
                            direction = TrendlineDirection.ASCENDING_SUPPORT,
                            brokenAbove = false,
                            trendlinePriceAtBreak = lineAtBar,
                            breakClosePrice = candles[bar].close,
                            barAge = age,
                            anchorIndices = l1.first to l2.first,
                            description = "${timeframe.label} ascending support broken downward (${age}b ago)"
                        )
                    }
                }
            }
        }
        return null
    }

    private fun detectPairConflict(
        higher: TimeframeStructureDetail,
        lower: TimeframeStructureDetail,
        severity: String
    ): TimeframeConflict? {
        val hBull = higher.trendBias.isBullish || higher.structureState == MarketStructureState.UPTREND_HH_HL
        val hBear = higher.trendBias.isBearish || higher.structureState == MarketStructureState.DOWNTREND_LH_LL
        val lBull = lower.trendBias.isBullish || lower.structureState == MarketStructureState.UPTREND_HH_HL
        val lBear = lower.trendBias.isBearish || lower.structureState == MarketStructureState.DOWNTREND_LH_LL

        val strictlyOpposing = (higher.trendBias.isBullish && lower.trendBias.isBearish) ||
            (higher.trendBias.isBearish && lower.trendBias.isBullish) ||
            (hBull && !hBear && lower.structureState == MarketStructureState.DOWNTREND_LH_LL && !lBull) ||
            (hBear && !hBull && lower.structureState == MarketStructureState.UPTREND_HH_HL && !lBear)

        if (!strictlyOpposing) return null
        return TimeframeConflict(
            higherTimeframe = higher.timeframe,
            lowerTimeframe = lower.timeframe,
            higherBias = higher.trendBias,
            lowerBias = lower.trendBias,
            severity = severity,
            description = "${higher.timeframe.label} (${higher.trendBias.label} / ${higher.structureState.label}) opposes ${lower.timeframe.label} (${lower.trendBias.label} / ${lower.structureState.label})"
        )
    }

    private fun resolveOverallBias(
        major: TimeframeStructureDetail?,
        inter: TimeframeStructureDetail?,
        setup: TimeframeStructureDetail?
    ): TrendBias {
        val score = listOfNotNull(
            major?.let { biasScore(it.trendBias) * 3 },
            inter?.let { biasScore(it.trendBias) * 2 },
            setup?.let { biasScore(it.trendBias) }
        ).sum()
        return when {
            score >= 6 -> TrendBias.STRONG_BULLISH
            score >= 2 -> TrendBias.BULLISH
            score <= -6 -> TrendBias.STRONG_BEARISH
            score <= -2 -> TrendBias.BEARISH
            else -> TrendBias.NEUTRAL
        }
    }

    private fun biasScore(bias: TrendBias): Int = when (bias) {
        TrendBias.STRONG_BULLISH -> 2
        TrendBias.BULLISH -> 1
        TrendBias.NEUTRAL -> 0
        TrendBias.BEARISH -> -1
        TrendBias.STRONG_BEARISH -> -2
    }

    private fun computeStructuralStrength(
        status: TimeframeTrendStatus,
        structureRes: MarketStructureEngine.CausalStructureResult
    ): Int {
        var score = 40
        if (status.marketStructure == MarketStructureState.UPTREND_HH_HL ||
            status.marketStructure == MarketStructureState.DOWNTREND_LH_LL
        ) {
            score += 25
        } else if (status.marketStructure == MarketStructureState.TRANSITION) {
            score += 10
        }
        if (status.trend == TrendBias.STRONG_BULLISH || status.trend == TrendBias.STRONG_BEARISH) {
            score += 20
        } else if (status.trend != TrendBias.NEUTRAL) {
            score += 12
        }
        val evt = structureRes.analysis.lastEvent
        if (evt != null && evt.ageBars <= 6) {
            score += 10
        }
        if (status.adx14 >= 22.0) score += 5
        return score.coerceIn(0, 100)
    }

    private fun computeAlignmentScore(
        details: List<TimeframeStructureDetail>,
        overallBias: TrendBias,
        conflicts: List<TimeframeConflict>
    ): Int {
        if (details.isEmpty() || overallBias == TrendBias.NEUTRAL) return 35
        val targetBull = overallBias.isBullish
        val alignedCount = details.count {
            (targetBull && it.trendBias.isBullish) || (!targetBull && it.trendBias.isBearish)
        }
        val base = ((alignedCount.toDouble() / details.size) * 100.0).toInt()
        val penalty = conflicts.sumOf { if (it.severity == "MAJOR") 22 else 10 }
        return (base - penalty).coerceIn(0, 100)
    }
}
