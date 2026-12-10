package com.example.analysis

import com.example.model.Candle
import com.example.model.CandleMetrics
import com.example.model.CandlestickConfirmationState
import com.example.model.CandlestickPatternKind
import com.example.model.DetectedCandlestickPattern
import com.example.model.ZoneLiquidityReport
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Layer 4a: Unified AI Candlestick Intelligence Engine evaluated at [evalIndex].
 * Supports 28 single-candle and multi-candle patterns using ATR-normalized geometry,
 * prior directional context, volume expansion, and zone proximity.
 * Computes exact per-candle metrics and supports provisional vs confirmed pattern states.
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

        fun zoneNoteFor(isBullish: Boolean): String? = when {
            isBullish && nearSupport -> "At ${zoneReport?.nearestSupportZone?.type?.label}"
            !isBullish && nearResistance -> "At ${zoneReport?.nearestResistanceZone?.type?.label}"
            else -> null
        }

        fun score(base: Int, isBullish: Boolean): Int {
            var s = base
            if (volRatio >= 1.35) s += 8 else if (volRatio >= 1.10) s += 4
            if ((isBullish && nearSupport) || (!isBullish && nearResistance)) s += 10
            return s.coerceIn(40, 96)
        }

        val confirmationState = if (isProvisional) CandlestickConfirmationState.PROVISIONAL else CandlestickConfirmationState.CONFIRMED
        val detected = mutableListOf<DetectedCandlestickPattern>()

        fun addPattern(kind: CandlestickPatternKind, baseScore: Int, isBullish: Boolean) {
            detected += DetectedCandlestickPattern(
                kind = kind,
                barIndex = evalIndex,
                closedAtMillis = c.closeTime,
                contextZoneNote = zoneNoteFor(isBullish),
                volumeRatio = volRatio,
                qualityScore = score(baseScore, isBullish),
                confirmationState = confirmationState,
                metrics = metrics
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
            addPattern(CandlestickPatternKind.HAMMER, 74, true)
        }

        // 2. Inverted Hammer (bullish reversal attempt after down-move)
        if (hadDowntrend &&
            upperWick >= max(body * 2.0, safeAtr * 0.40) &&
            lowerWick <= range * 0.18 &&
            body > 0.0 &&
            (c.high - c.close) / range >= 0.55
        ) {
            addPattern(CandlestickPatternKind.INVERTED_HAMMER, 66, true)
        }

        // 3. Shooting Star (bearish reversal after up-move or at resistance)
        val atResistanceRejection = nearResistance && c.high > prev.high
        if ((hadUptrend || atResistanceRejection) &&
            upperWick >= max(body * 2.0, safeAtr * 0.40) &&
            lowerWick <= range * 0.20 &&
            body > 0.0 &&
            (c.high - c.close) / range >= 0.60
        ) {
            addPattern(CandlestickPatternKind.SHOOTING_STAR, 76, false)
        }

        // 4. Hanging Man (bearish exhaustion warning after up-move)
        if (hadUptrend &&
            lowerWick >= max(body * 2.0, safeAtr * 0.40) &&
            upperWick <= range * 0.18 &&
            body > 0.0
        ) {
            addPattern(CandlestickPatternKind.HANGING_MAN, 64, false)
        }

        // 5. Dragonfly Doji (bullish rejection pin at lows)
        if (bodyRatio <= 0.10 && upperWick <= range * 0.10 && lowerWick >= range * 0.65) {
            addPattern(CandlestickPatternKind.DRAGONFLY_DOJI, 72, true)
        }

        // 6. Gravestone Doji (bearish rejection pin at highs)
        if (bodyRatio <= 0.10 && lowerWick <= range * 0.10 && upperWick >= range * 0.65) {
            addPattern(CandlestickPatternKind.GRAVESTONE_DOJI, 72, false)
        }

        // 7. Standard Doji (indecision / exhaustion checkpoint)
        if (bodyRatio <= 0.08 && range >= safeAtr * 0.30 &&
            detected.none { it.kind == CandlestickPatternKind.DRAGONFLY_DOJI || it.kind == CandlestickPatternKind.GRAVESTONE_DOJI }
        ) {
            addPattern(CandlestickPatternKind.DOJI, 58, false)
        }

        // 8. Spinning Top
        if (bodyRatio in 0.10..0.35 &&
            metrics.upperWickRatio >= 0.25 &&
            metrics.lowerWickRatio >= 0.25 &&
            range >= safeAtr * 0.35
        ) {
            addPattern(CandlestickPatternKind.SPINNING_TOP, 56, metrics.isBullish)
        }

        // 9. Bullish / Bearish Pin Bar (even without multi-bar prior swing threshold)
        if (lowerWick >= max(body * 2.0, safeAtr * 0.45) &&
            upperWick <= range * 0.25 &&
            (c.close - c.low) / range >= 0.60 &&
            detected.none { it.kind == CandlestickPatternKind.HAMMER || it.kind == CandlestickPatternKind.DRAGONFLY_DOJI }
        ) {
            addPattern(CandlestickPatternKind.BULLISH_PIN_BAR, 70, true)
        }
        if (upperWick >= max(body * 2.0, safeAtr * 0.45) &&
            lowerWick <= range * 0.25 &&
            (c.high - c.close) / range >= 0.60 &&
            detected.none { it.kind == CandlestickPatternKind.SHOOTING_STAR || it.kind == CandlestickPatternKind.GRAVESTONE_DOJI }
        ) {
            addPattern(CandlestickPatternKind.BEARISH_PIN_BAR, 70, false)
        }

        // 10. Bullish / Bearish Marubozu Momentum Candle
        if (metrics.isBullish && bodyRatio >= 0.72 && body >= safeAtr * 0.85) {
            addPattern(CandlestickPatternKind.BULLISH_MARUBOZU, 75, true)
        } else if (!metrics.isBullish && bodyRatio >= 0.72 && body >= safeAtr * 0.85) {
            addPattern(CandlestickPatternKind.BEARISH_MARUBOZU, 75, false)
        }

        // ==================== MULTI-CANDLE PATTERNS ====================

        // 11. Bullish Engulfing
        if (metrics.isBullish && !prevMetrics.isBullish &&
            c.open <= prev.close * 1.001 &&
            c.close >= prev.open &&
            body > prevBody * 1.05 &&
            body >= safeAtr * 0.35
        ) {
            addPattern(CandlestickPatternKind.BULLISH_ENGULFING, 80, true)
        }

        // 12. Bearish Engulfing
        if (!metrics.isBullish && prevMetrics.isBullish &&
            c.open >= prev.close * 0.999 &&
            c.close <= prev.open &&
            body > prevBody * 1.05 &&
            body >= safeAtr * 0.35
        ) {
            addPattern(CandlestickPatternKind.BEARISH_ENGULFING, 80, false)
        }

        // 13. Piercing Pattern (Bullish 2-candle thrust into lower body)
        if (!prevMetrics.isBullish && metrics.isBullish &&
            prevBody >= safeAtr * 0.40 &&
            c.open <= prev.close * 1.001 &&
            c.close >= prev.close + prevBody * 0.50 &&
            c.close < prev.open &&
            detected.none { it.kind == CandlestickPatternKind.BULLISH_ENGULFING }
        ) {
            addPattern(CandlestickPatternKind.PIERCING_PATTERN, 74, true)
        }

        // 14. Dark Cloud Cover (Bearish 2-candle thrust into upper body)
        if (prevMetrics.isBullish && !metrics.isBullish &&
            prevBody >= safeAtr * 0.40 &&
            c.open >= prev.close * 0.999 &&
            c.close <= prev.close - prevBody * 0.50 &&
            c.close > prev.open &&
            detected.none { it.kind == CandlestickPatternKind.BEARISH_ENGULFING }
        ) {
            addPattern(CandlestickPatternKind.DARK_CLOUD_COVER, 74, false)
        }

        // 15. Tweezer Bottom
        if (abs(c.low - prev.low) <= safeAtr * 0.12 &&
            (metrics.isBullish || lowerWick >= range * 0.40) &&
            prevRange >= safeAtr * 0.35 && range >= safeAtr * 0.35
        ) {
            addPattern(CandlestickPatternKind.TWEEZER_BOTTOM, 72, true)
        }

        // 16. Tweezer Top
        if (abs(c.high - prev.high) <= safeAtr * 0.12 &&
            (!metrics.isBullish || upperWick >= range * 0.40) &&
            prevRange >= safeAtr * 0.35 && range >= safeAtr * 0.35
        ) {
            addPattern(CandlestickPatternKind.TWEEZER_TOP, 72, false)
        }

        // 17. Morning Star (3-candle bullish reversal)
        val b2 = abs(prev2.close - prev2.open)
        val r1 = prevRange
        val b1 = prevBody
        val prev2Mid = (prev2.open + prev2.close) * 0.5
        if (!prev2.isBullish && b2 >= safeAtr * 0.45 &&
            b1 <= b2 * 0.45 && (b1 / r1) <= 0.45 &&
            metrics.isBullish && body >= safeAtr * 0.40 && c.close >= prev2Mid
        ) {
            addPattern(CandlestickPatternKind.MORNING_STAR, 84, true)
        }

        // 18. Evening Star (3-candle bearish reversal)
        if (prev2.isBullish && b2 >= safeAtr * 0.45 &&
            b1 <= b2 * 0.45 && (b1 / r1) <= 0.45 &&
            !metrics.isBullish && body >= safeAtr * 0.40 && c.close <= prev2Mid
        ) {
            addPattern(CandlestickPatternKind.EVENING_STAR, 84, false)
        }

        // 19. Three White Soldiers
        if (prev2.isBullish && prev.isBullish && metrics.isBullish &&
            prev.close > prev2.close && c.close > prev.close &&
            prev.open >= prev2.open && c.open >= prev.open &&
            b2 >= safeAtr * 0.35 && prevBody >= safeAtr * 0.35 && body >= safeAtr * 0.35 &&
            upperWick <= range * 0.25
        ) {
            addPattern(CandlestickPatternKind.THREE_WHITE_SOLDIERS, 82, true)
        }

        // 20. Three Black Crows
        if (!prev2.isBullish && !prev.isBullish && !metrics.isBullish &&
            prev.close < prev2.close && c.close < prev.close &&
            prev.open <= prev2.open && c.open <= prev.open &&
            b2 >= safeAtr * 0.35 && prevBody >= safeAtr * 0.35 && body >= safeAtr * 0.35 &&
            lowerWick <= range * 0.25
        ) {
            addPattern(CandlestickPatternKind.THREE_BLACK_CROWS, 82, false)
        }

        // 21. Bullish Harami & Bullish Harami Cross
        if (!prevMetrics.isBullish && prevBody >= safeAtr * 0.40 &&
            c.open >= prev.close && c.close <= prev.open && body < prevBody * 0.65
        ) {
            if (bodyRatio <= 0.12) {
                addPattern(CandlestickPatternKind.BULLISH_HARAMI_CROSS, 76, true)
            } else if (metrics.isBullish) {
                addPattern(CandlestickPatternKind.BULLISH_HARAMI, 70, true)
            }
        }

        // 22. Bearish Harami & Bearish Harami Cross
        if (prevMetrics.isBullish && prevBody >= safeAtr * 0.40 &&
            c.open <= prev.close && c.close >= prev.open && body < prevBody * 0.65
        ) {
            if (bodyRatio <= 0.12) {
                addPattern(CandlestickPatternKind.BEARISH_HARAMI_CROSS, 76, false)
            } else if (!metrics.isBullish) {
                addPattern(CandlestickPatternKind.BEARISH_HARAMI, 70, false)
            }
        }

        // 23. Inside Bar (consolidation / compression)
        if (c.high <= prev.high * 1.0005 && c.low >= prev.low * 0.9995) {
            addPattern(CandlestickPatternKind.INSIDE_BAR, 60, false)
        }

        // 24. Outside Bar (expansion engulfing range)
        if (c.high >= prev.high && c.low <= prev.low && body >= safeAtr * 0.40) {
            addPattern(CandlestickPatternKind.OUTSIDE_BAR, 68, metrics.isBullish)
        }

        return detected.sortedByDescending { it.qualityScore }
    }
}
