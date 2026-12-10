package com.example.analysis

import com.example.model.Candle
import com.example.model.CandleMetrics
import com.example.model.CandlestickConfirmationState
import com.example.model.CandlestickDirection
import com.example.model.CandlestickPatternKind
import com.example.model.CandlestickPatternState
import com.example.model.DetectedCandlestickPattern
import com.example.model.ZoneLiquidityReport
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Layer 4a: Unified AI Candlestick Intelligence Engine evaluated at [evalIndex].
 * Supports 28 single-candle and multi-candle patterns using ATR-normalized geometry,
 * prior directional context, volume expansion, HTF/local S&R zone proximity,
 * explicit 3-state direction (BULLISH / BEARISH / NEUTRAL), and 3-state completion
 * (FORMING_PATTERN / CONFIRMED_PATTERN / INVALIDATED_PATTERN).
 */
object CandlestickPatternDetector {

    fun computeMetrics(
        candle: Candle,
        volumeSma: Double?
    ): CandleMetrics {
        val range = (candle.high - candle.low).coerceAtLeast(1e-9)
        val body = abs(candle.close - candle.open)
        val upperWick = candle.high - max(candle.open, candle.close)
        val lowerWick = min(candle.open, candle.close) - candle.low
        val volSma = volumeSma?.takeIf { it > 0.0 } ?: candle.volume
        val volRatio = if (volSma > 0.0) candle.volume / volSma else 1.0

        return CandleMetrics(
            open = candle.open,
            high = candle.high,
            low = candle.low,
            close = candle.close,
            body = body,
            upperWick = upperWick,
            lowerWick = lowerWick,
            range = range,
            bodyRatio = body / range,
            upperWickRatio = upperWick / range,
            lowerWickRatio = lowerWick / range,
            volumeRatio = volRatio,
            isBullish = candle.close >= candle.open
        )
    }

    fun detect(
        candles: List<Candle>,
        atr: Double,
        volumeSma20: List<Double?>,
        evalIndex: Int = candles.lastIndex,
        zoneReport: ZoneLiquidityReport? = null,
        isProvisional: Boolean = false
    ): List<DetectedCandlestickPattern> {
        if (candles.size < 12 || evalIndex < 10 || evalIndex > candles.lastIndex) return emptyList()

        val c = candles[evalIndex]
        val prev = candles[evalIndex - 1]
        val prev2 = candles[evalIndex - 2]
        val nextClosed = candles.getOrNull(evalIndex + 1)
        val safeAtr = atr.coerceAtLeast(c.close * 0.001)
        val volSma = volumeSma20.getOrNull(evalIndex) ?: c.volume
        val volRatio = if (volSma > 0.0) c.volume / volSma else 1.0

        val metrics = computeMetrics(c, volSma)
        val range = metrics.range
        val body = metrics.body
        val bodyRatio = metrics.bodyRatio
        val upperWick = metrics.upperWick
        val lowerWick = metrics.lowerWick

        val prevRange = (prev.high - prev.low).coerceAtLeast(1e-9)
        val prevBody = abs(prev.close - prev.open)
        val prevMetrics = computeMetrics(prev, volumeSma20.getOrNull(evalIndex - 1))

        val priorStart = max(0, evalIndex - 8)
        val priorDelta = prev.close - candles[priorStart].open
        val hadDowntrend = priorDelta <= -safeAtr * 0.55
        val hadUptrend = priorDelta >= safeAtr * 0.55

        val nearSupport = zoneReport?.nearestSupportZone?.let { it.distanceAtr <= 1.1 } == true
        val nearResistance = zoneReport?.nearestResistanceZone?.let { it.distanceAtr <= 1.1 } == true

        fun zoneNoteFor(direction: CandlestickDirection): String? = when {
            direction == CandlestickDirection.BULLISH && nearSupport ->
                "At ${zoneReport?.nearestSupportZone?.type?.label}"
            direction == CandlestickDirection.BEARISH && nearResistance ->
                "At ${zoneReport?.nearestResistanceZone?.type?.label}"
            else -> null
        }

        fun resolvePriorAlignment(direction: CandlestickDirection, isContinuation: Boolean): Boolean = when (direction) {
            CandlestickDirection.BULLISH -> if (isContinuation) hadUptrend else hadDowntrend || nearSupport
            CandlestickDirection.BEARISH -> if (isContinuation) hadDowntrend else hadUptrend || nearResistance
            CandlestickDirection.NEUTRAL -> false
        }

        fun resolvePatternState(direction: CandlestickDirection): CandlestickPatternState {
            if (isProvisional) return CandlestickPatternState.FORMING_PATTERN
            if (nextClosed != null) {
                if (direction == CandlestickDirection.BULLISH && nextClosed.close < c.low - safeAtr * 0.05) {
                    return CandlestickPatternState.INVALIDATED_PATTERN
                }
                if (direction == CandlestickDirection.BEARISH && nextClosed.close > c.high + safeAtr * 0.05) {
                    return CandlestickPatternState.INVALIDATED_PATTERN
                }
            }
            return CandlestickPatternState.CONFIRMED_PATTERN
        }

        fun resolveConfirmationState(patternState: CandlestickPatternState): CandlestickConfirmationState = when (patternState) {
            CandlestickPatternState.CONFIRMED_PATTERN -> CandlestickConfirmationState.CONFIRMED
            CandlestickPatternState.FORMING_PATTERN -> CandlestickConfirmationState.PROVISIONAL
            CandlestickPatternState.INVALIDATED_PATTERN -> CandlestickConfirmationState.INVALIDATED
        }

        fun score(
            base: Int,
            direction: CandlestickDirection,
            priorAligned: Boolean,
            atKeyZone: Boolean,
            patternState: CandlestickPatternState
        ): Int {
            if (direction == CandlestickDirection.NEUTRAL) {
                var neutralScore = (base - 10).coerceIn(30, 55)
                if (volRatio >= 1.35) neutralScore += 4
                return neutralScore.coerceIn(30, 60)
            }
            if (patternState == CandlestickPatternState.INVALIDATED_PATTERN) {
                return 25
            }
            var s = base
            if (priorAligned) s += 5
            if (volRatio >= 1.35) s += 8 else if (volRatio >= 1.10) s += 4 else if (volRatio < 0.70) s -= 8
            if (atKeyZone) s += 10
            if (patternState == CandlestickPatternState.FORMING_PATTERN) s -= 12
            return s.coerceIn(35, 96)
        }

        val detected = mutableListOf<DetectedCandlestickPattern>()

        fun addPattern(
            kind: CandlestickPatternKind,
            baseScore: Int,
            direction: CandlestickDirection = kind.direction,
            isContinuation: Boolean = false
        ) {
            val zNote = zoneNoteFor(direction)
            val atKeyZone = zNote != null
            val priorAligned = resolvePriorAlignment(direction, isContinuation)
            val pState = resolvePatternState(direction)
            val cState = resolveConfirmationState(pState)
            detected += DetectedCandlestickPattern(
                kind = kind,
                barIndex = evalIndex,
                closedAtMillis = c.closeTime,
                contextZoneNote = zNote,
                volumeRatio = volRatio,
                qualityScore = score(baseScore, direction, priorAligned, atKeyZone, pState),
                confirmationState = cState,
                metrics = metrics,
                direction = direction,
                patternState = pState,
                priorTrendAligned = priorAligned,
                atKeyZone = atKeyZone
            )
        }

        // ==================== SINGLE-CANDLE PATTERNS ====================

        // 1. Hammer (bullish reversal after down-move)
        if (hadDowntrend &&
            lowerWick >= max(body * 2.0, safeAtr * 0.40) &&
            upperWick <= range * 0.18 &&
            body > 0.0 &&
            (c.close - c.low) / range >= 0.62
        ) {
            addPattern(CandlestickPatternKind.HAMMER, 74, CandlestickDirection.BULLISH)
        }

        // 2. Inverted Hammer (bullish reversal attempt after down-move)
        if (hadDowntrend &&
            upperWick >= max(body * 2.0, safeAtr * 0.40) &&
            lowerWick <= range * 0.18 &&
            body > 0.0 &&
            (c.high - c.close) / range >= 0.55
        ) {
            addPattern(CandlestickPatternKind.INVERTED_HAMMER, 66, CandlestickDirection.BULLISH)
        }

        // 3. Shooting Star (bearish reversal after up-move or at resistance)
        val atResistanceRejection = nearResistance && c.high > prev.high
        if ((hadUptrend || atResistanceRejection) &&
            upperWick >= max(body * 2.0, safeAtr * 0.40) &&
            lowerWick <= range * 0.20 &&
            body > 0.0 &&
            (c.high - c.close) / range >= 0.60
        ) {
            addPattern(CandlestickPatternKind.SHOOTING_STAR, 76, CandlestickDirection.BEARISH)
        }

        // 4. Hanging Man (bearish exhaustion warning after up-move)
        if (hadUptrend &&
            lowerWick >= max(body * 2.0, safeAtr * 0.40) &&
            upperWick <= range * 0.18 &&
            body > 0.0
        ) {
            addPattern(CandlestickPatternKind.HANGING_MAN, 64, CandlestickDirection.BEARISH)
        }

        // 5. Dragonfly Doji (bullish rejection pin at lows)
        if (bodyRatio <= 0.10 && upperWick <= range * 0.10 && lowerWick >= range * 0.65 && (hadDowntrend || nearSupport)) {
            addPattern(CandlestickPatternKind.DRAGONFLY_DOJI, 72, CandlestickDirection.BULLISH)
        }

        // 6. Gravestone Doji (bearish rejection pin at highs)
        if (bodyRatio <= 0.10 && lowerWick <= range * 0.10 && upperWick >= range * 0.65 && (hadUptrend || nearResistance)) {
            addPattern(CandlestickPatternKind.GRAVESTONE_DOJI, 72, CandlestickDirection.BEARISH)
        }

        // 7. Standard Doji (STRICTLY NEUTRAL indecision checkpoint)
        if (bodyRatio <= 0.08 && range >= safeAtr * 0.30 &&
            detected.none { it.kind == CandlestickPatternKind.DRAGONFLY_DOJI || it.kind == CandlestickPatternKind.GRAVESTONE_DOJI }
        ) {
            addPattern(CandlestickPatternKind.DOJI, 54, CandlestickDirection.NEUTRAL)
        }

        // 8. Spinning Top (STRICTLY NEUTRAL indecision candle)
        if (bodyRatio in 0.10..0.35 &&
            metrics.upperWickRatio >= 0.25 &&
            metrics.lowerWickRatio >= 0.25 &&
            range >= safeAtr * 0.35
        ) {
            addPattern(CandlestickPatternKind.SPINNING_TOP, 52, CandlestickDirection.NEUTRAL)
        }

        // 9. Bullish / Bearish Pin Bar (even without multi-bar prior swing threshold)
        if (lowerWick >= max(body * 2.0, safeAtr * 0.45) &&
            upperWick <= range * 0.25 &&
            (c.close - c.low) / range >= 0.60 &&
            detected.none { it.kind == CandlestickPatternKind.HAMMER || it.kind == CandlestickPatternKind.DRAGONFLY_DOJI }
        ) {
            addPattern(CandlestickPatternKind.BULLISH_PIN_BAR, 70, CandlestickDirection.BULLISH)
        }
        if (upperWick >= max(body * 2.0, safeAtr * 0.45) &&
            lowerWick <= range * 0.25 &&
            (c.high - c.close) / range >= 0.60 &&
            detected.none { it.kind == CandlestickPatternKind.SHOOTING_STAR || it.kind == CandlestickPatternKind.GRAVESTONE_DOJI }
        ) {
            addPattern(CandlestickPatternKind.BEARISH_PIN_BAR, 70, CandlestickDirection.BEARISH)
        }

        // 10. Bullish / Bearish Marubozu Momentum Candle
        if (c.close > c.open && bodyRatio >= 0.72 && body >= safeAtr * 0.85) {
            addPattern(CandlestickPatternKind.BULLISH_MARUBOZU, 75, CandlestickDirection.BULLISH, isContinuation = true)
        } else if (c.close < c.open && bodyRatio >= 0.72 && body >= safeAtr * 0.85) {
            addPattern(CandlestickPatternKind.BEARISH_MARUBOZU, 75, CandlestickDirection.BEARISH, isContinuation = true)
        }

        // ==================== MULTI-CANDLE PATTERNS ====================

        // 11. Bullish Engulfing
        if (c.close > c.open && prev.close < prev.open &&
            c.open <= prev.close * 1.001 &&
            c.close >= prev.open &&
            body > prevBody * 1.05 &&
            body >= safeAtr * 0.35
        ) {
            addPattern(CandlestickPatternKind.BULLISH_ENGULFING, 80, CandlestickDirection.BULLISH)
        }

        // 12. Bearish Engulfing
        if (c.close < c.open && prev.close > prev.open &&
            c.open >= prev.close * 0.999 &&
            c.close <= prev.open &&
            body > prevBody * 1.05 &&
            body >= safeAtr * 0.35
        ) {
            addPattern(CandlestickPatternKind.BEARISH_ENGULFING, 80, CandlestickDirection.BEARISH)
        }

        // 13. Piercing Pattern (Bullish 2-candle thrust into lower body)
        if (prev.close < prev.open && c.close > c.open &&
            prevBody >= safeAtr * 0.40 &&
            c.open <= prev.close * 1.001 &&
            c.close >= prev.close + prevBody * 0.50 &&
            c.close < prev.open &&
            detected.none { it.kind == CandlestickPatternKind.BULLISH_ENGULFING }
        ) {
            addPattern(CandlestickPatternKind.PIERCING_PATTERN, 74, CandlestickDirection.BULLISH)
        }

        // 14. Dark Cloud Cover (Bearish 2-candle thrust into upper body)
        if (prev.close > prev.open && c.close < c.open &&
            prevBody >= safeAtr * 0.40 &&
            c.open >= prev.close * 0.999 &&
            c.close <= prev.close - prevBody * 0.50 &&
            c.close > prev.open &&
            detected.none { it.kind == CandlestickPatternKind.BEARISH_ENGULFING }
        ) {
            addPattern(CandlestickPatternKind.DARK_CLOUD_COVER, 74, CandlestickDirection.BEARISH)
        }

        // 15. Tweezer Bottom
        if (abs(c.low - prev.low) <= safeAtr * 0.12 &&
            (c.close > c.open || lowerWick >= range * 0.40) &&
            prevRange >= safeAtr * 0.35 && range >= safeAtr * 0.35 &&
            (hadDowntrend || nearSupport)
        ) {
            addPattern(CandlestickPatternKind.TWEEZER_BOTTOM, 72, CandlestickDirection.BULLISH)
        }

        // 16. Tweezer Top
        if (abs(c.high - prev.high) <= safeAtr * 0.12 &&
            (c.close < c.open || upperWick >= range * 0.40) &&
            prevRange >= safeAtr * 0.35 && range >= safeAtr * 0.35 &&
            (hadUptrend || nearResistance)
        ) {
            addPattern(CandlestickPatternKind.TWEEZER_TOP, 72, CandlestickDirection.BEARISH)
        }

        // 17. Morning Star (3-candle bullish reversal)
        val b2 = abs(prev2.close - prev2.open)
        val r1 = prevRange
        val b1 = prevBody
        val prev2Mid = (prev2.open + prev2.close) * 0.5
        if (prev2.close < prev2.open && b2 >= safeAtr * 0.45 &&
            b1 <= b2 * 0.45 && (b1 / r1) <= 0.45 &&
            c.close > c.open && body >= safeAtr * 0.40 && c.close >= prev2Mid
        ) {
            addPattern(CandlestickPatternKind.MORNING_STAR, 84, CandlestickDirection.BULLISH)
        }

        // 18. Evening Star (3-candle bearish reversal)
        if (prev2.close > prev2.open && b2 >= safeAtr * 0.45 &&
            b1 <= b2 * 0.45 && (b1 / r1) <= 0.45 &&
            c.close < c.open && body >= safeAtr * 0.40 && c.close <= prev2Mid
        ) {
            addPattern(CandlestickPatternKind.EVENING_STAR, 84, CandlestickDirection.BEARISH)
        }

        // 19. Three White Soldiers
        if (prev2.close > prev2.open && prev.close > prev.open && c.close > c.open &&
            prev.close > prev2.close && c.close > prev.close &&
            prev.open >= prev2.open && c.open >= prev.open &&
            b2 >= safeAtr * 0.35 && prevBody >= safeAtr * 0.35 && body >= safeAtr * 0.35 &&
            upperWick <= range * 0.25
        ) {
            addPattern(CandlestickPatternKind.THREE_WHITE_SOLDIERS, 82, CandlestickDirection.BULLISH, isContinuation = true)
        }

        // 20. Three Black Crows
        if (prev2.close < prev2.open && prev.close < prev.open && c.close < c.open &&
            prev.close < prev2.close && c.close < prev.close &&
            prev.open <= prev2.open && c.open <= prev.open &&
            b2 >= safeAtr * 0.35 && prevBody >= safeAtr * 0.35 && body >= safeAtr * 0.35 &&
            lowerWick <= range * 0.25
        ) {
            addPattern(CandlestickPatternKind.THREE_BLACK_CROWS, 82, CandlestickDirection.BEARISH, isContinuation = true)
        }

        // 21. Bullish Harami & Bullish Harami Cross
        if (!prevMetrics.isBullish && prevBody >= safeAtr * 0.40 &&
            c.open >= prev.close && c.close <= prev.open && body < prevBody * 0.65 &&
            (hadDowntrend || nearSupport)
        ) {
            if (bodyRatio <= 0.12) {
                addPattern(CandlestickPatternKind.BULLISH_HARAMI_CROSS, 74, CandlestickDirection.BULLISH)
            } else if (c.close > c.open) {
                addPattern(CandlestickPatternKind.BULLISH_HARAMI, 68, CandlestickDirection.BULLISH)
            }
        }

        // 22. Bearish Harami & Bearish Harami Cross
        if (prevMetrics.isBullish && prevBody >= safeAtr * 0.40 &&
            c.open <= prev.close && c.close >= prev.open && body < prevBody * 0.65 &&
            (hadUptrend || nearResistance)
        ) {
            if (bodyRatio <= 0.12) {
                addPattern(CandlestickPatternKind.BEARISH_HARAMI_CROSS, 74, CandlestickDirection.BEARISH)
            } else if (c.close < c.open) {
                addPattern(CandlestickPatternKind.BEARISH_HARAMI, 68, CandlestickDirection.BEARISH)
            }
        }

        // 23. Inside Bar (STRICTLY NEUTRAL non-breakout compression)
        if (c.high <= prev.high * 1.0005 && c.low >= prev.low * 0.9995) {
            addPattern(CandlestickPatternKind.INSIDE_BAR, 54, CandlestickDirection.NEUTRAL)
        }

        // 24. Outside Bar (context-neutral expansion unless strong close at key S/R + directional confirmation)
        if (c.high >= prev.high && c.low <= prev.low && body >= safeAtr * 0.40) {
            val bullOutsideContext = c.close > c.open &&
                (c.close - c.low) / range >= 0.70 &&
                c.close > prev.high &&
                (nearSupport || hadDowntrend) &&
                volRatio >= 1.15
            val bearOutsideContext = c.close < c.open &&
                (c.high - c.close) / range >= 0.70 &&
                c.close < prev.low &&
                (nearResistance || hadUptrend) &&
                volRatio >= 1.15
            val outsideDir = when {
                bullOutsideContext -> CandlestickDirection.BULLISH
                bearOutsideContext -> CandlestickDirection.BEARISH
                else -> CandlestickDirection.NEUTRAL
            }
            addPattern(CandlestickPatternKind.OUTSIDE_BAR, 66, outsideDir)
        }

        return detected.sortedByDescending { it.qualityScore }
    }
}
