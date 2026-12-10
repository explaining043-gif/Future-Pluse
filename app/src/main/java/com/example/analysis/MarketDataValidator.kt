package com.example.analysis

import com.example.model.Candle
import com.example.model.DataValidationResult
import com.example.model.MarketFeedSource
import com.example.model.Timeframe

object MarketDataValidator {

    private const val MIN_CLOSED_CANDLES = 60
    private const val CRITICAL_RECENT_WINDOW = 30

    /**
     * Validates OHLCV integrity, closed-candle status, monotonic timestamps,
     * missing-bar gaps, and feed staleness before any confirmed signal can be generated.
     */
    fun validate(
        symbol: String,
        timeframe: Timeframe,
        rawCandles: List<Candle>,
        feedSource: MarketFeedSource = MarketFeedSource.BINANCE_FUTURES,
        nowMillis: Long = System.currentTimeMillis(),
        allowStaleHistorical: Boolean = false,
        isOptional: Boolean = false
    ): DataValidationResult {
        val issues = mutableListOf<String>()
        val cleanSymbol = symbol.trim().uppercase()

        if (cleanSymbol.isBlank()) {
            issues += "Empty symbol identifier"
        }
        if (rawCandles.isEmpty()) {
            return DataValidationResult(
                isValid = false,
                symbol = cleanSymbol,
                timeframe = timeframe,
                closedCandles = emptyList(),
                latestClosedCandleTimeMillis = null,
                issues = issues + "No candle data received for ${timeframe.label}",
                droppedUnclosedCandle = false,
                isMirrorFallback = feedSource == MarketFeedSource.BINANCE_VISION_MIRROR,
                isOptional = isOptional,
                isStale = true
            )
        }

        val sorted = rawCandles.sortedBy { it.openTime }
        val closedCandles = if (allowStaleHistorical) {
            sorted
        } else {
            sorted.filter { it.closeTime <= nowMillis }
        }
        val droppedCount = sorted.size - closedCandles.size
        val droppedUnclosed = droppedCount > 0

        // Ensure no already-included earlier bar sits ahead of the first stripped bar
        if (!allowStaleHistorical && droppedUnclosed && closedCandles.isNotEmpty()) {
            val maxClosedOpen = closedCandles.last().openTime
            val earlierUnclosed = sorted.any { it.openTime < maxClosedOpen && it.closeTime > nowMillis }
            if (earlierUnclosed) {
                issues += "${timeframe.label} contains unclosed intermediate candles"
            }
        }

        if (closedCandles.size < MIN_CLOSED_CANDLES) {
            issues += "Insufficient closed ${timeframe.label} history (${closedCandles.size}/$MIN_CLOSED_CANDLES)"
        }

        var duplicateCount = 0
        var criticalGapCount = 0
        var invalidOhlcCount = 0
        val expectedStep = timeframe.durationMillis
        val gapToleranceMs = 2_000L
        val criticalStartIdx = (closedCandles.size - CRITICAL_RECENT_WINDOW).coerceAtLeast(1)

        for (i in closedCandles.indices) {
            val c = closedCandles[i]
            if (!c.open.isFinite() || !c.high.isFinite() || !c.low.isFinite() ||
                !c.close.isFinite() || !c.volume.isFinite() ||
                c.open <= 0.0 || c.close <= 0.0 || c.volume < 0.0 ||
                c.closeTime < c.openTime ||
                c.high < maxOf(c.open, c.close) || c.low > minOf(c.open, c.close)
            ) {
                invalidOhlcCount++
            }
            if (i > 0) {
                val prev = closedCandles[i - 1]
                val delta = c.openTime - prev.openTime
                if (delta <= 0L) {
                    duplicateCount++
                } else if (i >= criticalStartIdx && kotlin.math.abs(delta - expectedStep) > gapToleranceMs) {
                    criticalGapCount++
                }
            }
        }

        if (duplicateCount > 0) {
            issues += "Detected $duplicateCount duplicate/non-monotonic timestamps on ${timeframe.label}"
        }
        if (criticalGapCount > 0) {
            issues += "Detected $criticalGapCount missing-candle gap(s) in recent ${timeframe.label} window"
        }
        if (invalidOhlcCount > 0) {
            issues += "Detected $invalidOhlcCount malformed OHLCV bars on ${timeframe.label}"
        }

        var isStale = false
        val latestClosed = closedCandles.lastOrNull()
        if (!allowStaleHistorical && latestClosed != null) {
            val ageMillis = nowMillis - latestClosed.closeTime
            val maxAllowedAge = expectedStep * 2L + 120_000L
            if (ageMillis > maxAllowedAge) {
                isStale = true
                val ageMins = ageMillis / 60_000L
                issues += "Stale ${timeframe.label} feed (${ageMins}m since last candle close)"
            }
        }

        return DataValidationResult(
            isValid = issues.isEmpty(),
            symbol = cleanSymbol,
            timeframe = timeframe,
            closedCandles = closedCandles,
            latestClosedCandleTimeMillis = latestClosed?.closeTime,
            issues = issues,
            droppedUnclosedCandle = droppedUnclosed,
            isMirrorFallback = feedSource == MarketFeedSource.BINANCE_VISION_MIRROR,
            isOptional = isOptional,
            isStale = isStale
        )
    }
}
