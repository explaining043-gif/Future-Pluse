package com.example

import com.example.analysis.MarketDataValidator
import com.example.analysis.MarketIndicators
import com.example.model.Candle
import com.example.model.MarketFeedSource
import com.example.model.Timeframe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class MarketIndicatorsAndValidationTest {

    private fun buildClosedCandles(
        count: Int,
        timeframe: Timeframe,
        nowMillis: Long,
        startPrice: Double = 100.0,
        step: Double = 1.0,
        oscillate: Boolean = false
    ): List<Candle> {
        val tfMs = timeframe.durationMillis
        val firstOpen = nowMillis - (count * tfMs) - 60_000L
        var price = startPrice
        return (0 until count).map { i ->
            val openTime = firstOpen + i * tfMs
            val open = price
            val delta = if (oscillate) sin(i * 1.3) * 1.5 else step
            val close = (open + delta).coerceAtLeast(1.0)
            val high = maxOf(open, close) + 0.6
            val low = minOf(open, close) - 0.5
            price = close
            Candle(
                openTime = openTime,
                open = open,
                high = high,
                low = low,
                close = close,
                volume = 1000.0 + i * 5.0,
                closeTime = openTime + tfMs - 1L,
                quoteVolume = (1000.0 + i * 5.0) * close,
                trades = 120L
            )
        }
    }

    @Test
    fun adxIdentifiesStrongTrendVsSidewaysRange() {
        val now = 1_700_000_000_000L
        val trending = buildClosedCandles(80, Timeframe.M15, now, startPrice = 100.0, step = 1.2, oscillate = false)
        val adxTrend = MarketIndicators.computeAdx(trending, 14)

        assertNull(adxTrend[26])
        val lastTrend = adxTrend.last()!!
        assertTrue("Expected strong trend ADX >= 25, was ${lastTrend.adx}", lastTrend.adx >= 25.0)
        assertTrue("Expected +DI > -DI in uptrend", lastTrend.plusDi > lastTrend.minusDi)

        val ranging = buildClosedCandles(80, Timeframe.M15, now, startPrice = 100.0, step = 0.0, oscillate = true)
        val adxRange = MarketIndicators.computeAdx(ranging, 14).last()!!
        assertTrue(
            "Expected ranging ADX (${adxRange.adx}) < trending ADX (${lastTrend.adx})",
            adxRange.adx < lastTrend.adx
        )
    }

    @Test
    fun validatorDropsOpenCandleAndRejectsGapsDuplicatesAndStaleness() {
        val tf = Timeframe.M15
        val now = 1_700_000_000_000L
        val validClosed = buildClosedCandles(70, tf, now)

        // Append an open (in-progress) candle whose closeTime > now
        val lastClosed = validClosed.last()
        val withOpen = validClosed + Candle(
            openTime = lastClosed.closeTime + 1L,
            open = lastClosed.close,
            high = lastClosed.close + 1.0,
            low = lastClosed.close - 0.5,
            close = lastClosed.close + 0.4,
            volume = 200.0,
            closeTime = lastClosed.closeTime + tf.durationMillis,
            quoteVolume = 200.0 * lastClosed.close,
            trades = 20L
        )
        val okResult = MarketDataValidator.validate("BTCUSDT", tf, withOpen, MarketFeedSource.BINANCE_FUTURES, now)
        assertTrue("Expected valid closed data after stripping open candle: ${okResult.issues}", okResult.isValid)
        assertTrue(okResult.droppedUnclosedCandle)
        assertEquals(70, okResult.closedCandles.size)

        // Duplicate timestamp
        val duped = validClosed.toMutableList().apply {
            this[60] = this[59].copy(close = this[59].close + 0.1)
        }
        val dupRes = MarketDataValidator.validate("BTCUSDT", tf, duped, MarketFeedSource.BINANCE_FUTURES, now)
        assertFalse(dupRes.isValid)
        assertTrue(dupRes.issues.any { it.contains("duplicate", ignoreCase = true) })

        // Missing-candle gap in recent 30 bars
        val gapped = validClosed.toMutableList().apply { removeAt(62) }
        val gapRes = MarketDataValidator.validate("BTCUSDT", tf, gapped, MarketFeedSource.BINANCE_FUTURES, now)
        assertFalse(gapRes.isValid)
        assertTrue(gapRes.issues.any { it.contains("missing-candle", ignoreCase = true) })

        // Stale feed (now is 2 hours after last 15m close)
        val staleNow = lastClosed.closeTime + 2 * 60 * 60_000L
        val staleRes = MarketDataValidator.validate("BTCUSDT", tf, validClosed, MarketFeedSource.BINANCE_FUTURES, staleNow)
        assertFalse(staleRes.isValid)
        assertTrue(staleRes.issues.any { it.contains("Stale", ignoreCase = true) })

        // Insufficient history (< 60)
        val shortRes = MarketDataValidator.validate("BTCUSDT", tf, validClosed.takeLast(40), MarketFeedSource.BINANCE_FUTURES, now)
        assertFalse(shortRes.isValid)
    }
}
