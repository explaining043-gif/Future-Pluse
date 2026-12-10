package com.example.analysis

import com.example.model.BreakoutDirection
import com.example.model.Candle
import com.example.model.CandlePatternType
import com.example.model.CandlestickDirection
import com.example.model.CandlestickPatternState
import com.example.model.DetectedCandlestickPattern
import com.example.model.MarketStructureState
import com.example.model.PriceActionSetup
import com.example.model.SrReactionType
import com.example.model.StructuralLevel
import com.example.model.Timeframe
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

object PriceActionEngine {

    /**
     * Strictly causal Price Action analysis evaluated at [evalIndex] using ONLY
     * candles[0..evalIndex]. Swing pivots require [rightBars] closed confirmation candles
     * strictly <= evalIndex so future bars are never inspected.
     *
     * @param precomputedStructure Optional precomputed [MarketStructureEngine.CausalStructureResult]
     *   for the same [candles], [evalIndex], [leftBars], [rightBars], and ATR to avoid duplicate execution.
     */
    fun analyze(
        candles: List<Candle>,
        atrSeries: List<Double?>,
        volumeSma20: List<Double?>,
        evalIndex: Int = candles.lastIndex,
        leftBars: Int = 3,
        rightBars: Int = 2,
        timeframe: Timeframe = Timeframe.M15,
        precomputedStructure: MarketStructureEngine.CausalStructureResult? = null
    ): PriceActionSetup {
        if (candles.isEmpty() || evalIndex < 15 || evalIndex > candles.lastIndex) {
            return PriceActionSetup(
                confirmedBreakout = BreakoutDirection.NONE,
                breakoutRetest = BreakoutDirection.NONE,
                structure = MarketStructureState.RANGING,
                candlePattern = CandlePatternType.NONE,
                srReaction = SrReactionType.NONE,
                swingHighs = emptyList(),
                swingLows = emptyList(),
                details = listOf("Insufficient closed history for price action structure")
            )
        }

        val current = candles[evalIndex]
        val prev = candles[evalIndex - 1]
        val atr = (atrSeries.getOrNull(evalIndex) ?: (current.close * 0.01))
            .coerceAtLeast(current.close * 0.001)
        val volSma = volumeSma20.getOrNull(evalIndex) ?: current.volume
        val volRatio = if (volSma > 0.0) current.volume / volSma else 1.0

        val lookbackStart = (evalIndex - 120).coerceAtLeast(leftBars)
        val msResult = precomputedStructure ?: MarketStructureEngine.analyze(
            candles = candles,
            atr = atr,
            evalIndex = evalIndex,
            leftBars = leftBars,
            rightBars = rightBars,
            lookbackBars = 120
        )
        val pivotHighPoints = msResult.pivotHighs
        val pivotLowPoints = msResult.pivotLows
        val structure = msResult.analysis.state

        val tolerance = max(current.close * 0.004, atr * 0.35)
        val clusteredHighZones = clusterPivotZones(pivotHighPoints, tolerance)
        val clusteredLowZones = clusterPivotZones(pivotLowPoints, tolerance)

        val clusteredHighs = clusteredHighZones.map { it.first }
        val clusteredLows = clusteredLowZones.map { it.first }

        val resistances = clusteredHighs.filter { it > current.close }.sorted().take(3)
        val supports = clusteredLows.filter { it < current.close }.sortedDescending().take(3).sorted()

        val zoneTol = max(current.close * 0.0035, atr * 0.35)
        val richResistances = clusteredHighZones
            .filter { it.first > current.close }
            .sortedBy { it.first }
            .take(6)
            .map { (lvl, seedIndices) ->
                evaluateLevelTelemetry(
                    levelPrice = lvl,
                    isResistance = true,
                    seedPivotIndices = seedIndices,
                    candles = candles,
                    volumeSma20 = volumeSma20,
                    lookbackStart = lookbackStart,
                    evalIndex = evalIndex,
                    zoneTol = zoneTol,
                    timeframe = timeframe
                )
            }
        val richSupports = clusteredLowZones
            .filter { it.first < current.close }
            .sortedByDescending { it.first }
            .take(6)
            .map { (lvl, seedIndices) ->
                evaluateLevelTelemetry(
                    levelPrice = lvl,
                    isResistance = false,
                    seedPivotIndices = seedIndices,
                    candles = candles,
                    volumeSma20 = volumeSma20,
                    lookbackStart = lookbackStart,
                    evalIndex = evalIndex,
                    zoneTol = zoneTol,
                    timeframe = timeframe
                )
            }

        val details = mutableListOf<String>()
        details += "Structure: ${structure.label}"

        // 1. Confirmed Breakout on latest closed candle (break through prior confirmed swing level)
        val priorResistance = pivotHighPoints
            .filter { it.first < evalIndex - rightBars }
            .map { it.second }
            .lastOrNull()
        val priorSupport = pivotLowPoints
            .filter { it.first < evalIndex - rightBars }
            .map { it.second }
            .lastOrNull()

        var confirmedBreakout = BreakoutDirection.NONE
        val bodyRatio = if (current.high > current.low) {
            abs(current.close - current.open) / (current.high - current.low)
        } else 0.0

        val currStrictBull = current.close > current.open
        val currStrictBear = current.close < current.open

        if (priorResistance != null &&
            prev.close <= priorResistance + atr * 0.05 &&
            current.close > priorResistance + atr * 0.12 &&
            currStrictBull &&
            bodyRatio >= 0.45 &&
            volRatio >= 1.1
        ) {
            confirmedBreakout = BreakoutDirection.BULLISH
            details += "Confirmed bullish breakout close above prior swing high"
        } else if (priorSupport != null &&
            prev.close >= priorSupport - atr * 0.05 &&
            current.close < priorSupport - atr * 0.12 &&
            currStrictBear &&
            bodyRatio >= 0.45 &&
            volRatio >= 1.1
        ) {
            confirmedBreakout = BreakoutDirection.BEARISH
            details += "Confirmed bearish breakdown close below prior swing low"
        }

        // 2. Breakout Retest (recent breakout within 2..8 bars pulling back to retest flipped S&R)
        var breakoutRetest = BreakoutDirection.NONE
        if (confirmedBreakout == BreakoutDirection.NONE && evalIndex >= 10) {
            val retestLookback = (evalIndex - 8).coerceAtLeast(1)
            val olderRes = pivotHighPoints
                .filter { it.first < retestLookback }
                .map { it.second }
                .lastOrNull()
            if (olderRes != null) {
                val brokeEarlier = (retestLookback until evalIndex - 1).any { idx ->
                    candles[idx - 1].close <= olderRes && candles[idx].close > olderRes + atr * 0.1
                }
                val touchedFlipSupport = current.low <= olderRes + atr * 0.45 &&
                    current.low >= olderRes - atr * 0.35
                if (brokeEarlier && touchedFlipSupport && current.close > olderRes && currStrictBull) {
                    breakoutRetest = BreakoutDirection.BULLISH
                    details += "Bullish breakout-retest hold above flipped resistance"
                }
            }

            if (breakoutRetest == BreakoutDirection.NONE) {
                val olderSup = pivotLowPoints
                    .filter { it.first < retestLookback }
                    .map { it.second }
                    .lastOrNull()
                if (olderSup != null) {
                    val brokeEarlier = (retestLookback until evalIndex - 1).any { idx ->
                        candles[idx - 1].close >= olderSup && candles[idx].close < olderSup - atr * 0.1
                    }
                    val touchedFlipResistance = current.high >= olderSup - atr * 0.45 &&
                        current.high <= olderSup + atr * 0.35
                    if (brokeEarlier && touchedFlipResistance && current.close < olderSup && currStrictBear) {
                        breakoutRetest = BreakoutDirection.BEARISH
                        details += "Bearish breakdown-retest rejection below flipped support"
                    }
                }
            }
        }

        // 3. Support / Resistance Reaction on closed candle
        var srReaction = SrReactionType.NONE
        val nearestSup = supports.lastOrNull()
        val nearestRes = resistances.firstOrNull()
        if (nearestSup != null &&
            current.low <= nearestSup + atr * 0.45 &&
            current.close > nearestSup &&
            currStrictBull
        ) {
            srReaction = SrReactionType.SUPPORT_BOUNCE
            details += "Bullish bounce reaction off causal support zone"
        } else if (nearestRes != null &&
            current.high >= nearestRes - atr * 0.45 &&
            current.close < nearestRes &&
            currStrictBear
        ) {
            srReaction = SrReactionType.RESISTANCE_REJECTION
            details += "Bearish rejection off causal resistance zone"
        }

        // 4. Closed Candle Pattern Detection (with 3-state direction & completion)
        val detectedCandles = CandlestickPatternDetector.detect(
            candles = candles,
            atr = atr,
            volumeSma20 = volumeSma20,
            evalIndex = evalIndex
        )
        val primaryCandle = detectedCandles.firstOrNull {
            it.direction != CandlestickDirection.NEUTRAL && it.patternState == CandlestickPatternState.CONFIRMED_PATTERN
        } ?: detectedCandles.firstOrNull()
        val candlePattern = CandlePatternType.fromKind(primaryCandle?.kind)
        val candleDirection = primaryCandle?.direction ?: CandlestickDirection.NEUTRAL
        val candleState = primaryCandle?.patternState ?: CandlestickPatternState.INVALIDATED_PATTERN
        val candleScore = primaryCandle?.qualityScore ?: 0
        if (candlePattern != CandlePatternType.NONE) {
            details += "Candle Pattern: ${candlePattern.label} (${candleDirection.label}, ${candleState.label})"
        }

        return PriceActionSetup(
            confirmedBreakout = confirmedBreakout,
            breakoutRetest = breakoutRetest,
            structure = structure,
            candlePattern = candlePattern,
            srReaction = srReaction,
            swingHighs = resistances,
            swingLows = supports,
            details = details,
            resistanceLevels = richResistances,
            supportLevels = richSupports,
            candlePatternDirection = candleDirection,
            candlePatternState = candleState,
            candlePatternScore = candleScore
        )
    }

    private fun evaluateLevelTelemetry(
        levelPrice: Double,
        isResistance: Boolean,
        seedPivotIndices: List<Int>,
        candles: List<Candle>,
        volumeSma20: List<Double?>,
        lookbackStart: Int,
        evalIndex: Int,
        zoneTol: Double,
        timeframe: Timeframe
    ): StructuralLevel {
        val reactionIndices = mutableListOf<Int>()
        var lastTouchIdx = -100
        for (i in lookbackStart..evalIndex) {
            if (i - lastTouchIdx < 2) continue
            val c = candles[i]
            val touched = if (isResistance) {
                c.high >= levelPrice - zoneTol && c.close <= levelPrice + zoneTol * 0.25
            } else {
                c.low <= levelPrice + zoneTol && c.close >= levelPrice - zoneTol * 0.25
            }
            if (touched) {
                reactionIndices += i
                lastTouchIdx = i
            }
        }
        if (reactionIndices.isEmpty() && seedPivotIndices.isNotEmpty()) {
            reactionIndices += seedPivotIndices.distinct().sorted()
        }

        val lastReactionIdx = reactionIndices.lastOrNull() ?: lookbackStart
        val lastReactionAgeBars = (evalIndex - lastReactionIdx).coerceAtLeast(0)

        var invalidationCount = 0
        for (k in (lastReactionIdx + 1)..evalIndex) {
            val c = candles[k]
            val brokeThrough = if (isResistance) {
                c.close > levelPrice + zoneTol * 0.60
            } else {
                c.close < levelPrice - zoneTol * 0.60
            }
            if (brokeThrough) invalidationCount++
        }
        val isInvalidated = invalidationCount >= 2 && lastReactionAgeBars > 18

        var weightedSum = 0.0
        var weightedRejSum = 0.0
        var weightedVolSum = 0.0

        for (idx in reactionIndices) {
            val c = candles[idx]
            val age = (evalIndex - idx).coerceAtLeast(0)
            val w = exp(-age / 45.0)
            val range = (c.high - c.low).coerceAtLeast(1e-9)
            val wickRatio = if (isResistance) {
                ((c.high - max(c.open, c.close)) / range).coerceIn(0.0, 1.0)
            } else {
                ((min(c.open, c.close) - c.low) / range).coerceIn(0.0, 1.0)
            }
            val volSma = volumeSma20.getOrNull(idx) ?: c.volume
            val relVol = if (volSma > 0.0) (c.volume / volSma).coerceIn(0.1, 5.0) else 1.0

            weightedSum += w
            weightedRejSum += w * wickRatio
            weightedVolSum += w * relVol
        }

        val safeWeight = weightedSum.coerceAtLeast(1e-9)
        return StructuralLevel(
            price = levelPrice,
            isResistance = isResistance,
            reactionCount = reactionIndices.size,
            weightedReactions = weightedSum,
            lastReactionAgeBars = lastReactionAgeBars,
            invalidationCount = invalidationCount,
            isInvalidated = isInvalidated,
            rejectionStrength = (weightedRejSum / safeWeight).coerceIn(0.0, 1.0),
            volumeRatioAtLevel = (weightedVolSum / safeWeight).coerceAtLeast(0.0),
            sourceTimeframe = timeframe
        )
    }


    private fun detectCandlePattern(
        candles: List<Candle>,
        volumeSma20: List<Double?>,
        evalIndex: Int,
        atr: Double
    ): CandlePatternType {
        val patterns = CandlestickPatternDetector.detect(
            candles = candles,
            atr = atr,
            volumeSma20 = volumeSma20,
            evalIndex = evalIndex
        )
        val best = patterns.firstOrNull {
            it.direction != CandlestickDirection.NEUTRAL && it.patternState == CandlestickPatternState.CONFIRMED_PATTERN
        } ?: patterns.firstOrNull() ?: return CandlePatternType.NONE
        return CandlePatternType.fromKind(best.kind)
    }

    private fun clusterPivotZones(
        points: List<Pair<Int, Double>>,
        tolerance: Double
    ): List<Pair<Double, List<Int>>> {
        if (points.isEmpty()) return emptyList()
        val sorted = points.sortedBy { it.second }
        val clusters = mutableListOf<MutableList<Pair<Int, Double>>>()
        for (pt in sorted) {
            val last = clusters.lastOrNull()
            if (last != null && abs(pt.second - last.map { it.second }.average()) <= tolerance) {
                last += pt
            } else {
                clusters += mutableListOf(pt)
            }
        }
        return clusters.map { cluster ->
            cluster.map { it.second }.average() to cluster.map { it.first }
        }
    }
}
