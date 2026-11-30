package com.example.analysis

import com.example.model.Candle
import com.example.model.CandlestickPatternKind
import com.example.model.DetectedCandlestickPattern
import com.example.model.ZoneLiquidityReport
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Layer 4a: Strictly Causal Candlestick Pattern Detector evaluated at [evalIndex].
 * Detects 14 classical and price-action candlestick patterns using ATR-normalized geometry,
 * prior directional context (e.g. Hammer only after down-swing; Shooting Star only after up-swing),
 * zone proximity, and relative volume.
 */
object CandlestickPatternDetector {

    fun detect(
        candles: List<Candle>,
        atr: Double,
        volumeSma20: List<Double?>,
        evalIndex: Int = candles.lastIndex,
        zoneReport: ZoneLiquidityReport? = null
    ): List<DetectedCandlestickPattern> {
        if (candles.size < 12 || evalIndex < 10 || evalIndex > candles.lastIndex) return emptyList()

        val c = candles[evalIndex]
        val prev = candles[evalIndex - 1]
        val prev2 = candles[evalIndex - 2]
        val safeAtr = atr.coerceAtLeast(c.close * 0.001)
        val volSma = volumeSma20.getOrNull(evalIndex) ?: c.volume
        val volRatio = if (volSma > 0.0) c.volume / volSma else 1.0

        val priorStart = max(0, evalIndex - 8)
        val priorDelta = prev.close - candles[priorStart].open
        val hadDowntrend = priorDelta <= -safeAtr * 0.6
        val hadUptrend = priorDelta >= safeAtr * 0.6

        val range = (c.high - c.low).coerceAtLeast(1e-9)
        val body = abs(c.close - c.open)
        val bodyRatio = body / range
        val upperWick = c.high - max(c.open, c.close)
        val lowerWick = min(c.open, c.close) - c.low

        val nearSupport = zoneReport?.nearestSupportZone?.let { it.distanceAtr <= 1.0 } == true
        val nearResistance = zoneReport?.nearestResistanceZone?.let { it.distanceAtr <= 1.0 } == true

        fun zoneNoteFor(isBullish: Boolean): String? = when {
            isBullish && nearSupport -> "At ${zoneReport?.nearestSupportZone?.type?.label}"
            !isBullish && nearResistance -> "At ${zoneReport?.nearestResistanceZone?.type?.label}"
            else -> null
        }

        fun score(base: Int, isBullish: Boolean): Int {
            var s = base
            if (volRatio >= 1.3) s += 8 else if (volRatio >= 1.1) s += 4
            if ((isBullish && nearSupport) || (!isBullish && nearResistance)) s += 10
            return s.coerceIn(40, 96)
        }

        val detected = mutableListOf<DetectedCandlestickPattern>()

        // 1. Hammer (bullish reversal after down-move)
        if (hadDowntrend &&
            lowerWick >= max(body * 2.0, safeAtr * 0.40) &&
            upperWick <= range * 0.18 &&
            body > 0.0 &&
            (c.close - c.low) / range >= 0.62
        ) {
            detected += DetectedCandlestickPattern(
                kind = CandlestickPatternKind.HAMMER,
                barIndex = evalIndex,
                closedAtMillis = c.closeTime,
                contextZoneNote = zoneNoteFor(true),
                volumeRatio = volRatio,
                qualityScore = score(72, true)
            )
        }

        // 2. Inverted Hammer (bullish reversal attempt after down-move)
        if (hadDowntrend &&
            upperWick >= max(body * 2.0, safeAtr * 0.40) &&
            lowerWick <= range * 0.18 &&
            body > 0.0 &&
            (c.high - c.close) / range >= 0.55
        ) {
            detected += DetectedCandlestickPattern(
                kind = CandlestickPatternKind.INVERTED_HAMMER,
                barIndex = evalIndex,
                closedAtMillis = c.closeTime,
                contextZoneNote = zoneNoteFor(true),
                volumeRatio = volRatio,
                qualityScore = score(64, true)
            )
        }

        // 3. Shooting Star (bearish reversal after up-move)
        if (hadUptrend &&
            upperWick >= max(body * 2.0, safeAtr * 0.40) &&
            lowerWick <= range * 0.18 &&
            body > 0.0 &&
            (c.high - c.close) / range >= 0.62
        ) {
            detected += DetectedCandlestickPattern(
                kind = CandlestickPatternKind.SHOOTING_STAR,
                barIndex = evalIndex,
                closedAtMillis = c.closeTime,
                contextZoneNote = zoneNoteFor(false),
                volumeRatio = volRatio,
                qualityScore = score(72, false)
            )
        }

        // 4. Hanging Man (bearish exhaustion warning after up-move)
        if (hadUptrend &&
            lowerWick >= max(body * 2.0, safeAtr * 0.40) &&
            upperWick <= range * 0.18 &&
            body > 0.0
        ) {
            detected += DetectedCandlestickPattern(
                kind = CandlestickPatternKind.HANGING_MAN,
                barIndex = evalIndex,
                closedAtMillis = c.closeTime,
                contextZoneNote = zoneNoteFor(false),
                volumeRatio = volRatio,
                qualityScore = score(62, false)
            )
        }

        // 5. Bullish Engulfing
        val prevBody = abs(prev.close - prev.open)
        if (c.isBullish && !prev.isBullish &&
            c.open <= prev.close * 1.001 &&
            c.close >= prev.open &&
            body > prevBody * 1.05 &&
            body >= safeAtr * 0.35
        ) {
            detected += DetectedCandlestickPattern(
                kind = CandlestickPatternKind.BULLISH_ENGULFING,
                barIndex = evalIndex,
                closedAtMillis = c.closeTime,
                contextZoneNote = zoneNoteFor(true),
                volumeRatio = volRatio,
                qualityScore = score(78, true)
            )
        }

        // 6. Bearish Engulfing
        if (!c.isBullish && prev.isBullish &&
            c.open >= prev.close * 0.999 &&
            c.close <= prev.open &&
            body > prevBody * 1.05 &&
            body >= safeAtr * 0.35
        ) {
            detected += DetectedCandlestickPattern(
                kind = CandlestickPatternKind.BEARISH_ENGULFING,
                barIndex = evalIndex,
                closedAtMillis = c.closeTime,
                contextZoneNote = zoneNoteFor(false),
                volumeRatio = volRatio,
                qualityScore = score(78, false)
            )
        }

        // 7. Morning Star (3-candle bullish reversal)
        val b2 = abs(prev2.close - prev2.open)
        val r1 = (prev.high - prev.low).coerceAtLeast(1e-9)
        val b1 = abs(prev.close - prev.open)
        val prev2Mid = (prev2.open + prev2.close) * 0.5
        if (!prev2.isBullish && b2 >= safeAtr * 0.45 &&
            b1 <= b2 * 0.45 && (b1 / r1) <= 0.45 &&
            c.isBullish && body >= safeAtr * 0.40 && c.close >= prev2Mid
        ) {
            detected += DetectedCandlestickPattern(
                kind = CandlestickPatternKind.MORNING_STAR,
                barIndex = evalIndex,
                closedAtMillis = c.closeTime,
                contextZoneNote = zoneNoteFor(true),
                volumeRatio = volRatio,
                qualityScore = score(82, true)
            )
        }

        // 8. Evening Star (3-candle bearish reversal)
        if (prev2.isBullish && b2 >= safeAtr * 0.45 &&
            b1 <= b2 * 0.45 && (b1 / r1) <= 0.45 &&
            !c.isBullish && body >= safeAtr * 0.40 && c.close <= prev2Mid
        ) {
            detected += DetectedCandlestickPattern(
                kind = CandlestickPatternKind.EVENING_STAR,
                barIndex = evalIndex,
                closedAtMillis = c.closeTime,
                contextZoneNote = zoneNoteFor(false),
                volumeRatio = volRatio,
                qualityScore = score(82, false)
            )
        }

        // 9. Three White Soldiers
        if (prev2.isBullish && prev.isBullish && c.isBullish &&
            prev.close > prev2.close && c.close > prev.close &&
            prev.open >= prev2.open && c.open >= prev.open &&
            b2 >= safeAtr * 0.35 && prevBody >= safeAtr * 0.35 && body >= safeAtr * 0.35 &&
            upperWick <= range * 0.25
        ) {
            detected += DetectedCandlestickPattern(
                kind = CandlestickPatternKind.THREE_WHITE_SOLDIERS,
                barIndex = evalIndex,
                closedAtMillis = c.closeTime,
                contextZoneNote = zoneNoteFor(true),
                volumeRatio = volRatio,
                qualityScore = score(80, true)
            )
        }

        // 10. Three Black Crows
        if (!prev2.isBullish && !prev.isBullish && !c.isBullish &&
            prev.close < prev2.close && c.close < prev.close &&
            prev.open <= prev2.open && c.open <= prev.open &&
            b2 >= safeAtr * 0.35 && prevBody >= safeAtr * 0.35 && body >= safeAtr * 0.35 &&
            lowerWick <= range * 0.25
        ) {
            detected += DetectedCandlestickPattern(
                kind = CandlestickPatternKind.THREE_BLACK_CROWS,
                barIndex = evalIndex,
                closedAtMillis = c.closeTime,
                contextZoneNote = zoneNoteFor(false),
                volumeRatio = volRatio,
                qualityScore = score(80, false)
            )
        }

        // 11. Bullish / Bearish Pin Bar (even without multi-bar prior swing threshold)
        if (lowerWick >= max(body * 2.0, safeAtr * 0.45) &&
            upperWick <= range * 0.25 &&
            (c.close - c.low) / range >= 0.60 &&
            detected.none { it.kind == CandlestickPatternKind.HAMMER }
        ) {
            detected += DetectedCandlestickPattern(
                kind = CandlestickPatternKind.BULLISH_PIN_BAR,
                barIndex = evalIndex,
                closedAtMillis = c.closeTime,
                contextZoneNote = zoneNoteFor(true),
                volumeRatio = volRatio,
                qualityScore = score(70, true)
            )
        }
        if (upperWick >= max(body * 2.0, safeAtr * 0.45) &&
            lowerWick <= range * 0.25 &&
            (c.high - c.close) / range >= 0.60 &&
            detected.none { it.kind == CandlestickPatternKind.SHOOTING_STAR }
        ) {
            detected += DetectedCandlestickPattern(
                kind = CandlestickPatternKind.BEARISH_PIN_BAR,
                barIndex = evalIndex,
                closedAtMillis = c.closeTime,
                contextZoneNote = zoneNoteFor(false),
                volumeRatio = volRatio,
                qualityScore = score(70, false)
            )
        }

        // 12. Bullish / Bearish Marubozu Momentum Candle
        if (c.isBullish && bodyRatio >= 0.72 && body >= safeAtr * 0.85) {
            detected += DetectedCandlestickPattern(
                kind = CandlestickPatternKind.BULLISH_MARUBOZU,
                barIndex = evalIndex,
                closedAtMillis = c.closeTime,
                contextZoneNote = zoneNoteFor(true),
                volumeRatio = volRatio,
                qualityScore = score(74, true)
            )
        } else if (!c.isBullish && bodyRatio >= 0.72 && body >= safeAtr * 0.85) {
            detected += DetectedCandlestickPattern(
                kind = CandlestickPatternKind.BEARISH_MARUBOZU,
                barIndex = evalIndex,
                closedAtMillis = c.closeTime,
                contextZoneNote = zoneNoteFor(false),
                volumeRatio = volRatio,
                qualityScore = score(74, false)
            )
        }

        return detected.sortedByDescending { it.qualityScore }
    }
}
