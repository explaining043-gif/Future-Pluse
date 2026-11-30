package com.example.analysis

import com.example.model.Candle
import com.example.model.ChartPatternKind
import com.example.model.DetectedChartPattern
import com.example.model.PatternState
import com.example.model.Timeframe
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Layer 4b: Strictly Causal Classical Chart Pattern Detector evaluated at [evalIndex].
 * Uses ONLY confirmed swing pivots where (pivotIdx + rightBars <= evalIndex) and closed candles [0..evalIndex].
 * Detects Reversal Patterns (H&S, Inverse H&S, Double/Triple Top & Bottom, Rising/Falling Wedge,
 * Diamond Top/Bottom, Rounded Bottom/Top) and Continuation Patterns (Bull/Bear Flag, Bull/Bear Pennant,
 * Ascending/Descending/Symmetrical Triangle, Rectangle Consolidation, Cup & Handle).
 */
object ChartPatternDetector {

    private const val LEFT_BARS = 3
    private const val RIGHT_BARS = 2

    fun detect(
        candles: List<Candle>,
        timeframe: Timeframe,
        atr: Double,
        volumeSma20: List<Double?>,
        evalIndex: Int = candles.lastIndex
    ): List<DetectedChartPattern> {
        if (candles.size < 35 || evalIndex < 34 || evalIndex > candles.lastIndex) return emptyList()

        val safeAtr = atr.coerceAtLeast(candles[evalIndex].close * 0.001)
        val lookbackStart = max(LEFT_BARS, evalIndex - 110)
        val maxPivotIdx = max(lookbackStart, evalIndex - RIGHT_BARS)

        val pivotHighs = mutableListOf<Pair<Int, Double>>()
        val pivotLows = mutableListOf<Pair<Int, Double>>()
        for (p in lookbackStart..maxPivotIdx) {
            val h = candles[p].high
            val l = candles[p].low
            if ((1..LEFT_BARS).all { h >= candles[p - it].high } && (1..RIGHT_BARS).all { h > candles[p + it].high }) {
                pivotHighs += p to h
            }
            if ((1..LEFT_BARS).all { l <= candles[p - it].low } && (1..RIGHT_BARS).all { l < candles[p + it].low }) {
                pivotLows += p to l
            }
        }

        val patterns = mutableListOf<DetectedChartPattern>()
        val currentClose = candles[evalIndex].close
        val volSma = volumeSma20.getOrNull(evalIndex) ?: candles[evalIndex].volume
        val breakVolRatio = if (volSma > 0.0) candles[evalIndex].volume / volSma else 1.0

        fun buildPattern(
            kind: ChartPatternKind,
            isShort: Boolean,
            startIndex: Int,
            points: List<Pair<Int, Double>>,
            upperBound: Double,
            lowerBound: Double,
            breakoutLevel: Double,
            invalidationLevel: Double,
            height: Double,
            priorTrendOk: Boolean,
            rawQuality: Int
        ): DetectedChartPattern {
            val confirmedBreak = if (!isShort) {
                currentClose > breakoutLevel + safeAtr * 0.08
            } else {
                currentClose < breakoutLevel - safeAtr * 0.08
            }
            val invalidated = if (!isShort) {
                currentClose < invalidationLevel
            } else {
                currentClose > invalidationLevel
            }
            val state = when {
                invalidated -> PatternState.INVALIDATED
                confirmedBreak -> PatternState.CONFIRMED_BREAKOUT
                else -> PatternState.FORMING_UNCONFIRMED
            }
            val target = if (!isShort) {
                breakoutLevel + height.coerceAtLeast(safeAtr * 1.2)
            } else {
                (breakoutLevel - height.coerceAtLeast(safeAtr * 1.2)).coerceAtLeast(breakoutLevel * 0.2)
            }
            val volOk = breakVolRatio >= 1.15
            val q = (rawQuality +
                (if (priorTrendOk) 12 else -10) +
                (if (volOk && confirmedBreak) 10 else 0) +
                (if (confirmedBreak) 8 else 0)).coerceIn(25, 97)

            return DetectedChartPattern(
                kind = kind,
                directionIsShort = isShort,
                state = state,
                timeframe = timeframe,
                startIndex = startIndex.coerceAtLeast(0),
                endIndex = evalIndex,
                confirmedAtMillis = candles[evalIndex].closeTime,
                priorTrendVerified = priorTrendOk,
                structuralPoints = points,
                upperBoundary = upperBound,
                lowerBoundary = lowerBound,
                breakoutLevel = breakoutLevel,
                invalidationLevel = invalidationLevel,
                targetProjection = target,
                volumeConfirmed = volOk,
                qualityScore = q,
                summary = "${kind.label} (${state.label}, Q:$q/100)"
            )
        }

        // 1. Head & Shoulders / Triple Top / Double Top
        if (pivotHighs.size >= 3) {
            val h1 = pivotHighs[pivotHighs.size - 3]
            val h2 = pivotHighs[pivotHighs.size - 2]
            val h3 = pivotHighs.last()
            val tol = max(safeAtr * 0.6, h2.second * 0.008)
            val lBetween1 = pivotLows.filter { it.first in h1.first..h2.first }.minByOrNull { it.second }
            val lBetween2 = pivotLows.filter { it.first in h2.first..h3.first }.minByOrNull { it.second }
            val neckline = if (lBetween1 != null && lBetween2 != null) {
                (lBetween1.second + lBetween2.second) * 0.5
            } else {
                candles.subList(h1.first, h3.first + 1).minOf { it.low }
            }
            val priorUp = priorMovePct(candles, h1.first) > 0.008
            if (h2.second > h1.second + tol * 0.5 && h2.second > h3.second + tol * 0.5 && abs(h1.second - h3.second) <= tol * 2.2) {
                val height = (h2.second - neckline).coerceAtLeast(safeAtr)
                patterns += buildPattern(
                    kind = ChartPatternKind.HEAD_AND_SHOULDERS,
                    isShort = true,
                    startIndex = h1.first,
                    points = listOfNotNull(h1, lBetween1, h2, lBetween2, h3),
                    upperBound = h2.second,
                    lowerBound = neckline,
                    breakoutLevel = neckline,
                    invalidationLevel = h3.second + safeAtr * 0.25,
                    height = height,
                    priorTrendOk = priorUp,
                    rawQuality = 70
                )
            } else if (abs(h1.second - h2.second) <= tol && abs(h2.second - h3.second) <= tol && (max(h1.second, h3.second) - neckline) >= safeAtr * 1.2) {
                val topMax = maxOf(h1.second, h2.second, h3.second)
                patterns += buildPattern(
                    kind = ChartPatternKind.TRIPLE_TOP,
                    isShort = true,
                    startIndex = h1.first,
                    points = listOf(h1, h2, h3),
                    upperBound = topMax,
                    lowerBound = neckline,
                    breakoutLevel = neckline,
                    invalidationLevel = topMax + safeAtr * 0.25,
                    height = topMax - neckline,
                    priorTrendOk = priorUp,
                    rawQuality = 68
                )
            }
        }
        if (pivotHighs.size >= 2) {
            val h1 = pivotHighs[pivotHighs.size - 2]
            val h2 = pivotHighs.last()
            val tol = max(safeAtr * 0.5, h1.second * 0.006)
            if (h2.first - h1.first >= 5 && abs(h1.second - h2.second) <= tol) {
                val neckline = candles.subList(h1.first, h2.first + 1).minOf { it.low }
                val topMax = max(h1.second, h2.second)
                if (topMax - neckline >= safeAtr * 1.1) {
                    val priorUp = priorMovePct(candles, h1.first) > 0.006
                    patterns += buildPattern(
                        kind = ChartPatternKind.DOUBLE_TOP,
                        isShort = true,
                        startIndex = h1.first,
                        points = listOf(h1, h2),
                        upperBound = topMax,
                        lowerBound = neckline,
                        breakoutLevel = neckline,
                        invalidationLevel = topMax + safeAtr * 0.25,
                        height = topMax - neckline,
                        priorTrendOk = priorUp,
                        rawQuality = 66
                    )
                }
            }
        }

        // 2. Inverse Head & Shoulders / Triple Bottom / Double Bottom
        if (pivotLows.size >= 3) {
            val l1 = pivotLows[pivotLows.size - 3]
            val l2 = pivotLows[pivotLows.size - 2]
            val l3 = pivotLows.last()
            val tol = max(safeAtr * 0.6, l2.second * 0.008)
            val hBetween1 = pivotHighs.filter { it.first in l1.first..l2.first }.maxByOrNull { it.second }
            val hBetween2 = pivotHighs.filter { it.first in l2.first..l3.first }.maxByOrNull { it.second }
            val neckline = if (hBetween1 != null && hBetween2 != null) {
                (hBetween1.second + hBetween2.second) * 0.5
            } else {
                candles.subList(l1.first, l3.first + 1).maxOf { it.high }
            }
            val priorDown = priorMovePct(candles, l1.first) < -0.008
            if (l2.second < l1.second - tol * 0.5 && l2.second < l3.second - tol * 0.5 && abs(l1.second - l3.second) <= tol * 2.2) {
                val height = (neckline - l2.second).coerceAtLeast(safeAtr)
                patterns += buildPattern(
                    kind = ChartPatternKind.INVERSE_HEAD_AND_SHOULDERS,
                    isShort = false,
                    startIndex = l1.first,
                    points = listOfNotNull(l1, hBetween1, l2, hBetween2, l3),
                    upperBound = neckline,
                    lowerBound = l2.second,
                    breakoutLevel = neckline,
                    invalidationLevel = l3.second - safeAtr * 0.25,
                    height = height,
                    priorTrendOk = priorDown,
                    rawQuality = 70
                )
            } else if (abs(l1.second - l2.second) <= tol && abs(l2.second - l3.second) <= tol && (neckline - min(l1.second, l3.second)) >= safeAtr * 1.2) {
                val botMin = minOf(l1.second, l2.second, l3.second)
                patterns += buildPattern(
                    kind = ChartPatternKind.TRIPLE_BOTTOM,
                    isShort = false,
                    startIndex = l1.first,
                    points = listOf(l1, l2, l3),
                    upperBound = neckline,
                    lowerBound = botMin,
                    breakoutLevel = neckline,
                    invalidationLevel = botMin - safeAtr * 0.25,
                    height = neckline - botMin,
                    priorTrendOk = priorDown,
                    rawQuality = 68
                )
            }
        }
        if (pivotLows.size >= 2) {
            val l1 = pivotLows[pivotLows.size - 2]
            val l2 = pivotLows.last()
            val tol = max(safeAtr * 0.5, l1.second * 0.006)
            if (l2.first - l1.first >= 5 && abs(l1.second - l2.second) <= tol) {
                val neckline = candles.subList(l1.first, l2.first + 1).maxOf { it.high }
                val botMin = min(l1.second, l2.second)
                if (neckline - botMin >= safeAtr * 1.1) {
                    val priorDown = priorMovePct(candles, l1.first) < -0.006
                    patterns += buildPattern(
                        kind = ChartPatternKind.DOUBLE_BOTTOM,
                        isShort = false,
                        startIndex = l1.first,
                        points = listOf(l1, l2),
                        upperBound = neckline,
                        lowerBound = botMin,
                        breakoutLevel = neckline,
                        invalidationLevel = botMin - safeAtr * 0.25,
                        height = neckline - botMin,
                        priorTrendOk = priorDown,
                        rawQuality = 66
                    )
                }
            }
        }

        // 3. Triangles, Wedges, Rectangles & Diamonds from recent confirmed swing slopes
        if (pivotHighs.size >= 2 && pivotLows.size >= 2) {
            val h1 = pivotHighs[pivotHighs.size - 2]
            val h2 = pivotHighs.last()
            val l1 = pivotLows[pivotLows.size - 2]
            val l2 = pivotLows.last()
            val startIdx = min(h1.first, l1.first)
            val dxH = (h2.first - h1.first).coerceAtLeast(1)
            val dxL = (l2.first - l1.first).coerceAtLeast(1)

            val upperSlope = (h2.second - h1.second) / dxH.toDouble()
            val lowerSlope = (l2.second - l1.second) / dxL.toDouble()
            val upperNow = h2.second + upperSlope * (evalIndex - h2.first)
            val lowerNow = l2.second + lowerSlope * (evalIndex - l2.first)
            val flatThresh = (safeAtr * 0.08) / max(dxH, dxL).toDouble()
            val patternHeight = max(h1.second, h2.second) - min(l1.second, l2.second)

            if (patternHeight >= safeAtr * 0.9 && upperNow > lowerNow) {
                val upperFlat = abs(upperSlope) <= flatThresh
                val lowerFlat = abs(lowerSlope) <= flatThresh
                val upperUp = upperSlope > flatThresh
                val upperDown = upperSlope < -flatThresh
                val lowerUp = lowerSlope > flatThresh
                val lowerDown = lowerSlope < -flatThresh
                val priorMove = priorMovePct(candles, startIdx)

                when {
                    // Ascending Triangle (flat top, rising bottom)
                    upperFlat && lowerUp -> {
                        val res = max(h1.second, h2.second)
                        patterns += buildPattern(
                            kind = ChartPatternKind.ASCENDING_TRIANGLE,
                            isShort = false,
                            startIndex = startIdx,
                            points = listOf(h1, l1, h2, l2),
                            upperBound = res,
                            lowerBound = lowerNow,
                            breakoutLevel = res,
                            invalidationLevel = l2.second - safeAtr * 0.25,
                            height = patternHeight,
                            priorTrendOk = priorMove >= 0.0,
                            rawQuality = 70
                        )
                    }
                    // Descending Triangle (falling top, flat bottom)
                    upperDown && lowerFlat -> {
                        val sup = min(l1.second, l2.second)
                        patterns += buildPattern(
                            kind = ChartPatternKind.DESCENDING_TRIANGLE,
                            isShort = true,
                            startIndex = startIdx,
                            points = listOf(h1, l1, h2, l2),
                            upperBound = upperNow,
                            lowerBound = sup,
                            breakoutLevel = sup,
                            invalidationLevel = h2.second + safeAtr * 0.25,
                            height = patternHeight,
                            priorTrendOk = priorMove <= 0.0,
                            rawQuality = 70
                        )
                    }
                    // Rising Wedge (both rising, lower steeper -> bearish breakdown)
                    upperUp && lowerUp && lowerSlope > upperSlope * 1.15 -> {
                        patterns += buildPattern(
                            kind = ChartPatternKind.RISING_WEDGE,
                            isShort = true,
                            startIndex = startIdx,
                            points = listOf(h1, l1, h2, l2),
                            upperBound = upperNow,
                            lowerBound = lowerNow,
                            breakoutLevel = lowerNow,
                            invalidationLevel = max(h2.second, upperNow) + safeAtr * 0.2,
                            height = patternHeight,
                            priorTrendOk = priorMove > 0.005,
                            rawQuality = 67
                        )
                    }
                    // Falling Wedge (both falling, upper steeper -> bullish breakout)
                    upperDown && lowerDown && abs(upperSlope) > abs(lowerSlope) * 1.15 -> {
                        patterns += buildPattern(
                            kind = ChartPatternKind.FALLING_WEDGE,
                            isShort = false,
                            startIndex = startIdx,
                            points = listOf(h1, l1, h2, l2),
                            upperBound = upperNow,
                            lowerBound = lowerNow,
                            breakoutLevel = upperNow,
                            invalidationLevel = min(l2.second, lowerNow) - safeAtr * 0.2,
                            height = patternHeight,
                            priorTrendOk = priorMove < -0.005,
                            rawQuality = 67
                        )
                    }
                    // Symmetrical Triangle / Pennant
                    upperDown && lowerUp -> {
                        val bullBreak = currentClose > upperNow + safeAtr * 0.08
                        val bearBreak = currentClose < lowerNow - safeAtr * 0.08
                        val isShort = if (bullBreak) false else if (bearBreak) true else priorMove < 0.0
                        val spanBars = evalIndex - startIdx
                        val isPennant = spanBars <= 18 && abs(priorMove) >= 0.015
                        val kind = when {
                            isPennant && !isShort -> ChartPatternKind.BULL_PENNANT
                            isPennant && isShort -> ChartPatternKind.BEAR_PENNANT
                            else -> ChartPatternKind.SYMMETRICAL_TRIANGLE
                        }
                        patterns += buildPattern(
                            kind = kind,
                            isShort = isShort,
                            startIndex = startIdx,
                            points = listOf(h1, l1, h2, l2),
                            upperBound = upperNow,
                            lowerBound = lowerNow,
                            breakoutLevel = if (!isShort) upperNow else lowerNow,
                            invalidationLevel = if (!isShort) l2.second - safeAtr * 0.2 else h2.second + safeAtr * 0.2,
                            height = patternHeight,
                            priorTrendOk = abs(priorMove) > 0.004,
                            rawQuality = if (isPennant) 71 else 65
                        )
                    }
                    // Rectangle Consolidation (both flat)
                    upperFlat && lowerFlat -> {
                        val top = max(h1.second, h2.second)
                        val bot = min(l1.second, l2.second)
                        val isShort = currentClose < bot || (currentClose <= top && priorMove < 0.0)
                        patterns += buildPattern(
                            kind = ChartPatternKind.RECTANGLE_CONTINUATION,
                            isShort = isShort,
                            startIndex = startIdx,
                            points = listOf(h1, l1, h2, l2),
                            upperBound = top,
                            lowerBound = bot,
                            breakoutLevel = if (!isShort) top else bot,
                            invalidationLevel = if (!isShort) bot - safeAtr * 0.2 else top + safeAtr * 0.2,
                            height = top - bot,
                            priorTrendOk = abs(priorMove) > 0.004,
                            rawQuality = 64
                        )
                    }
                }
            }

            // Broadening -> contracting Diamond Top/Bottom (3 highs/lows widening then narrowing)
            if (pivotHighs.size >= 3 && pivotLows.size >= 3) {
                val ph = pivotHighs.takeLast(3)
                val pl = pivotLows.takeLast(3)
                val midWider = (ph[1].second - pl[1].second) > (ph[0].second - pl[0].second) * 1.15 &&
                    (ph[1].second - pl[1].second) > (ph[2].second - pl[2].second) * 1.15
                if (midWider) {
                    val priorMove = priorMovePct(candles, min(ph[0].first, pl[0].first))
                    val isTop = priorMove > 0.008
                    val top = ph[1].second
                    val bot = pl[1].second
                    patterns += buildPattern(
                        kind = if (isTop) ChartPatternKind.DIAMOND_TOP else ChartPatternKind.DIAMOND_BOTTOM,
                        isShort = isTop,
                        startIndex = min(ph[0].first, pl[0].first),
                        points = ph + pl,
                        upperBound = top,
                        lowerBound = bot,
                        breakoutLevel = if (isTop) pl[2].second else ph[2].second,
                        invalidationLevel = if (isTop) top + safeAtr * 0.2 else bot - safeAtr * 0.2,
                        height = top - bot,
                        priorTrendOk = abs(priorMove) > 0.008,
                        rawQuality = 62
                    )
                }
            }
        }

        // 4. Bull Flag & Bear Flag (strong impulse pole followed by tight counter-channel pullback)
        detectFlagPattern(candles, evalIndex, safeAtr)?.let { flag ->
            patterns += buildPattern(
                kind = if (flag.isShort) ChartPatternKind.BEAR_FLAG else ChartPatternKind.BULL_FLAG,
                isShort = flag.isShort,
                startIndex = flag.poleStart,
                points = listOf(flag.poleStart to flag.poleStartPrice, flag.polePeakIdx to flag.polePeakPrice, evalIndex to currentClose),
                upperBound = flag.upperBound,
                lowerBound = flag.lowerBound,
                breakoutLevel = if (flag.isShort) flag.lowerBound else flag.upperBound,
                invalidationLevel = if (flag.isShort) flag.upperBound + safeAtr * 0.2 else flag.lowerBound - safeAtr * 0.2,
                height = abs(flag.polePeakPrice - flag.poleStartPrice),
                priorTrendOk = true,
                rawQuality = 72
            )
        }

        // 5. Rounded Bottom / Rounded Top & Cup & Handle (U-shaped 24..60 bar saucer)
        detectSaucerOrCupPattern(candles, evalIndex, safeAtr)?.let { saucer ->
            patterns += buildPattern(
                kind = saucer.kind,
                isShort = saucer.isShort,
                startIndex = saucer.startIdx,
                points = listOf(saucer.startIdx to saucer.rimA, saucer.midIdx to saucer.midPrice, evalIndex to currentClose),
                upperBound = saucer.upperBound,
                lowerBound = saucer.lowerBound,
                breakoutLevel = saucer.breakoutLevel,
                invalidationLevel = saucer.invalidationLevel,
                height = abs(saucer.upperBound - saucer.lowerBound),
                priorTrendOk = true,
                rawQuality = 65
            )
        }

        return patterns
            .distinctBy { it.kind }
            .sortedWith(
                compareBy<DetectedChartPattern>(
                    { it.state == PatternState.INVALIDATED },
                    { it.state != PatternState.CONFIRMED_BREAKOUT && it.state != PatternState.RETESTING_BREAKOUT },
                    { -it.qualityScore }
                )
            )
    }

    private fun priorMovePct(candles: List<Candle>, anchorIdx: Int): Double {
        val lookback = max(0, anchorIdx - 14)
        val base = candles[lookback].close
        if (base <= 0.0 || anchorIdx <= lookback) return 0.0
        return (candles[anchorIdx].close - base) / base
    }

    private data class FlagCandidate(
        val isShort: Boolean,
        val poleStart: Int,
        val poleStartPrice: Double,
        val polePeakIdx: Int,
        val polePeakPrice: Double,
        val upperBound: Double,
        val lowerBound: Double
    )

    private fun detectFlagPattern(candles: List<Candle>, evalIndex: Int, safeAtr: Double): FlagCandidate? {
        if (evalIndex < 16) return null
        val flagBars = 6
        val poleLen = 6
        val flagStart = evalIndex - flagBars
        val poleStart = max(0, flagStart - poleLen)
        val poleSlice = candles.subList(poleStart, flagStart + 1)
        val flagSlice = candles.subList(flagStart, evalIndex + 1)

        val poleLow = poleSlice.minOf { it.low }
        val poleHigh = poleSlice.maxOf { it.high }
        val poleSpan = poleHigh - poleLow
        if (poleSpan < safeAtr * 2.2) return null

        val flagHigh = flagSlice.dropLast(1).maxOf { it.high }
        val flagLow = flagSlice.dropLast(1).minOf { it.low }
        val flagSpan = flagHigh - flagLow
        if (flagSpan > poleSpan * 0.55) return null

        val isBullPole = candles[flagStart].close > candles[poleStart].open + safeAtr * 1.6 &&
            flagLow >= poleLow + poleSpan * 0.45
        val isBearPole = candles[flagStart].close < candles[poleStart].open - safeAtr * 1.6 &&
            flagHigh <= poleHigh - poleSpan * 0.45

        return when {
            isBullPole -> FlagCandidate(
                isShort = false,
                poleStart = poleStart,
                poleStartPrice = poleLow,
                polePeakIdx = flagStart,
                polePeakPrice = poleHigh,
                upperBound = flagHigh,
                lowerBound = flagLow
            )
            isBearPole -> FlagCandidate(
                isShort = true,
                poleStart = poleStart,
                poleStartPrice = poleHigh,
                polePeakIdx = flagStart,
                polePeakPrice = poleLow,
                upperBound = flagHigh,
                lowerBound = flagLow
            )
            else -> null
        }
    }

    private data class SaucerCandidate(
        val kind: ChartPatternKind,
        val isShort: Boolean,
        val startIdx: Int,
        val midIdx: Int,
        val midPrice: Double,
        val rimA: Double,
        val upperBound: Double,
        val lowerBound: Double,
        val breakoutLevel: Double,
        val invalidationLevel: Double
    )

    private fun detectSaucerOrCupPattern(candles: List<Candle>, evalIndex: Int, safeAtr: Double): SaucerCandidate? {
        if (evalIndex < 30) return null
        val start = max(0, evalIndex - 32)
        val slice = candles.subList(start, evalIndex + 1)
        val q1 = slice.take(8)
        val mid = slice.subList(8, slice.size - 8)
        val q3 = slice.takeLast(8)
        if (mid.isEmpty()) return null

        val rimLeftHigh = q1.maxOf { it.high }
        val rimRightHigh = q3.dropLast(1).maxOf { it.high }
        val midLow = mid.minOf { it.low }
        val tol = safeAtr * 0.85

        // Rounded Bottom / Cup & Handle
        if (abs(rimLeftHigh - rimRightHigh) <= tol &&
            min(rimLeftHigh, rimRightHigh) - midLow >= safeAtr * 1.8 &&
            candles[evalIndex].close >= rimRightHigh * 0.992
        ) {
            val rim = max(rimLeftHigh, rimRightHigh)
            val hasHandle = q3.dropLast(1).minOf { it.low } < rim - safeAtr * 0.35 &&
                q3.dropLast(1).minOf { it.low } > midLow + (rim - midLow) * 0.45
            return SaucerCandidate(
                kind = if (hasHandle) ChartPatternKind.CUP_AND_HANDLE else ChartPatternKind.ROUNDED_BOTTOM,
                isShort = false,
                startIdx = start,
                midIdx = start + 16,
                midPrice = midLow,
                rimA = rimLeftHigh,
                upperBound = rim,
                lowerBound = midLow,
                breakoutLevel = rim,
                invalidationLevel = if (hasHandle) q3.dropLast(1).minOf { it.low } - safeAtr * 0.2 else midLow
            )
        }

        val rimLeftLow = q1.minOf { it.low }
        val rimRightLow = q3.dropLast(1).minOf { it.low }
        val midHigh = mid.maxOf { it.high }
        if (abs(rimLeftLow - rimRightLow) <= tol &&
            midHigh - max(rimLeftLow, rimRightLow) >= safeAtr * 1.8 &&
            candles[evalIndex].close <= rimRightLow * 1.008
        ) {
            val rim = min(rimLeftLow, rimRightLow)
            return SaucerCandidate(
                kind = ChartPatternKind.ROUNDED_TOP,
                isShort = true,
                startIdx = start,
                midIdx = start + 16,
                midPrice = midHigh,
                rimA = rimLeftLow,
                upperBound = midHigh,
                lowerBound = rim,
                breakoutLevel = rim,
                invalidationLevel = midHigh
            )
        }
        return null
    }
}
