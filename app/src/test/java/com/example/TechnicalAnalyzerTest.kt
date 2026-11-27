package com.example

import com.example.analysis.TechnicalAnalyzer
import com.example.model.BotConfig
import com.example.model.Candle
import com.example.model.MarketFeedSource
import com.example.model.SignalDirection
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TechnicalAnalyzerTest {

    private fun buildTrendCandles(
        count: Int,
        startPrice: Double,
        stepPerCandle: Double
    ): List<Candle> {
        val list = mutableListOf<Candle>()
        var price = startPrice
        val baseTime = 1_700_000_000_000L
        for (i in 0 until count) {
            val open = price
            val waveStep = when {
                i == count - 1 -> stepPerCandle * 2.2
                i % 4 == 2 -> -stepPerCandle * 0.65
                else -> stepPerCandle * 1.15
            }
            val close = (price + waveStep).coerceAtLeast(1.0)
            val high = maxOf(open, close) * 1.004
            val low = minOf(open, close) * 0.996
            val vol = if (i == count - 1) 4500.0 else 1500.0
            list += Candle(
                openTime = baseTime + i * 900_000L,
                open = open,
                high = high,
                low = low,
                close = close,
                volume = vol,
                closeTime = baseTime + (i + 1) * 900_000L - 1,
                quoteVolume = vol * close,
                trades = 250L
            )
            price = close
        }
        return list
    }

    @Test
    fun uptrendGeneratesBullishBiasAndValidLongTradePlan() {
        val candles = buildTrendCandles(count = 120, startPrice = 50000.0, stepPerCandle = 120.0)
        val lastClose = candles.last().close
        val ticker = TickerSnapshot(
            symbol = "BTCUSDT",
            lastPrice = lastClose,
            priceChangePercent24h = 4.2,
            high24h = lastClose * 1.01,
            low24h = 50000.0,
            volume24h = 120000.0,
            quoteVolume24h = 6_000_000_000.0,
            markPrice = lastClose,
            fundingRate = 0.0001,
            nextFundingTime = null,
            openInterest = 85000.0,
            feedSource = MarketFeedSource.BINANCE_FUTURES
        )

        val result = TechnicalAnalyzer.analyze("BTCUSDT", Timeframe.M15, ticker, candles, BotConfig())

        assertTrue(
            "Expected LONG or STRONG_LONG, got ${result.direction}",
            result.direction == SignalDirection.LONG || result.direction == SignalDirection.STRONG_LONG
        )
        assertTrue(result.latestRsi in 0.0..100.0)
        assertTrue(result.latestAtr > 0.0)
        val longPlan = result.tradePlan
        assertNotNull(longPlan)
        longPlan!!
        assertTrue(longPlan.stopLoss < longPlan.entryPrice)
        assertTrue(longPlan.takeProfit1 > longPlan.entryPrice)
        assertTrue(longPlan.takeProfit2 > longPlan.takeProfit1)
        assertTrue(longPlan.takeProfit3 > longPlan.takeProfit2)
        assertEquals("BTCUSDT", result.symbol)
    }

    @Test
    fun downtrendGeneratesBearishBiasAndValidShortTradePlan() {
        val candles = buildTrendCandles(count = 120, startPrice = 90000.0, stepPerCandle = -180.0)
        val lastClose = candles.last().close
        val ticker = TickerSnapshot(
            symbol = "BTCUSDT",
            lastPrice = lastClose,
            priceChangePercent24h = -5.1,
            high24h = 90000.0,
            low24h = lastClose * 0.99,
            volume24h = 150000.0,
            quoteVolume24h = 9_000_000_000.0,
            markPrice = lastClose,
            fundingRate = -0.0001,
            nextFundingTime = null,
            openInterest = 85000.0,
            feedSource = MarketFeedSource.BINANCE_FUTURES
        )

        val result = TechnicalAnalyzer.analyze("BTCUSDT", Timeframe.H1, ticker, candles, BotConfig())

        assertTrue(
            "Expected SHORT or STRONG_SHORT, got ${result.direction}",
            result.direction == SignalDirection.SHORT || result.direction == SignalDirection.STRONG_SHORT
        )
        val shortPlan = result.tradePlan
        assertNotNull(shortPlan)
        shortPlan!!
        assertTrue(shortPlan.stopLoss > shortPlan.entryPrice)
        assertTrue(shortPlan.takeProfit1 < shortPlan.entryPrice)
        assertTrue(shortPlan.takeProfit2 < shortPlan.takeProfit1)
        assertTrue(shortPlan.takeProfit3 < shortPlan.takeProfit2)
    }
}
