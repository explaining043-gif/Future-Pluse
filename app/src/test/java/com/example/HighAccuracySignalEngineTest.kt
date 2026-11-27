package com.example

import com.example.analysis.HighAccuracySignalEngine
import com.example.analysis.PriceActionEngine
import com.example.analysis.SignalStabilityTracker
import com.example.analysis.TechnicalAnalyzer
import com.example.model.BotConfig
import com.example.model.Candle
import com.example.model.HighAccuracyDecision
import com.example.model.HighAccuracySignalState
import com.example.model.MarketFeedSource
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import com.example.model.TrendBias
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HighAccuracySignalEngineTest {

    private fun buildSteadySeries(
        count: Int,
        timeframe: Timeframe,
        nowMillis: Long,
        startPrice: Double,
        stepPerBar: Double,
        withFinalBreakout: Boolean = false
    ): List<Candle> {
        val tfMs = timeframe.durationMillis
        val firstOpen = nowMillis - count * tfMs - 30_000L
        var price = startPrice
        return (0 until count).map { i ->
            val openTime = firstOpen + i * tfMs
            val open = price
            val delta = when {
                withFinalBreakout && i == count - 6 -> -stepPerBar * 2.5
                withFinalBreakout && i == count - 5 -> -stepPerBar * 2.0
                withFinalBreakout && i == count - 4 -> stepPerBar * 0.5
                withFinalBreakout && i == count - 3 -> stepPerBar * 0.5
                withFinalBreakout && i == count - 2 -> stepPerBar * 0.4
                withFinalBreakout && i == count - 1 -> stepPerBar * 6.0
                i % 6 == 3 -> -stepPerBar * 0.7
                else -> stepPerBar * 1.25
            }
            val close = (open + delta).coerceAtLeast(1.0)
            val high = maxOf(open, close) * (if (withFinalBreakout && i == count - 7) 1.006 else 1.002)
            val low = minOf(open, close) * 0.998
            val vol = if (withFinalBreakout && i == count - 1) 8000.0 else 1800.0
            price = close
            Candle(
                openTime = openTime,
                open = open,
                high = high,
                low = low,
                close = close,
                volume = vol,
                closeTime = openTime + tfMs - 1L,
                quoteVolume = vol * close,
                trades = 400L
            )
        }
    }

    private fun tickerFor(symbol: String, price: Double, funding: Double = 0.0001) = TickerSnapshot(
        symbol = symbol,
        lastPrice = price,
        priceChangePercent24h = 2.5,
        high24h = price * 1.02,
        low24h = price * 0.96,
        volume24h = 100_000.0,
        quoteVolume24h = 5_000_000_000.0,
        markPrice = price,
        fundingRate = funding,
        nextFundingTime = null,
        openInterest = 90_000.0,
        feedSource = MarketFeedSource.BINANCE_FUTURES
    )

    @Test
    fun conflictingHigherTimeframesAlwaysReturnNoTradeAndCannotBeOverriddenByThreshold() {
        val now = 1_700_000_000_000L
        val d1Bear = buildSteadySeries(90, Timeframe.D1, now, startPrice = 90_000.0, stepPerBar = -350.0)
        val h4Bear = buildSteadySeries(90, Timeframe.H4, now, startPrice = 70_000.0, stepPerBar = -180.0)
        val h1Bull = buildSteadySeries(90, Timeframe.H1, now, startPrice = 50_000.0, stepPerBar = 120.0)
        val m15Bull = buildSteadySeries(120, Timeframe.M15, now, startPrice = 55_000.0, stepPerBar = 70.0, withFinalBreakout = true)

        // Even with permissive threshold = 50, Gate 2 & Gate 3 must reject
        val eval = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(
                Timeframe.D1 to d1Bear,
                Timeframe.H4 to h4Bear,
                Timeframe.H1 to h1Bull,
                Timeframe.M15 to m15Bull
            ),
            ticker = tickerFor("BTCUSDT", m15Bull.last().close),
            config = BotConfig(highAccuracyScoreThreshold = 50),
            nowMillis = now
        )

        assertEquals(HighAccuracyDecision.NO_TRADE, eval.decision)
        assertNull(eval.netTradePlan)
        assertTrue(eval.gates.any { !it.passed })
        assertTrue(eval.rejectionReasons.isNotEmpty())
    }

    private fun buildHealthyUptrendWithPullbackBreakout(nowMillis: Long): List<Candle> {
        val tfMs = Timeframe.M15.durationMillis
        val count = 120
        val firstOpen = nowMillis - count * tfMs - 30_000L
        val candles = mutableListOf<Candle>()
        var price = 50_000.0

        // Bars 0..97: steady uptrend so EMA9 > EMA21 > EMA50 > EMA200
        for (i in 0..97) {
            val openTime = firstOpen + i * tfMs
            val open = price
            val pct = if (i % 2 == 0) 0.0030 else -0.0022
            val close = open * (1.0 + pct)
            val high = maxOf(open, close) * 1.0045
            val low = minOf(open, close) * 0.9955
            price = close
            candles += Candle(openTime, open, high, low, close, 1800.0, openTime + tfMs - 1L, 1800.0 * close, 350L)
        }

        // Bars 98..106: push up into swing high pivot at bar 106
        val pushMoves = listOf(0.002, 0.003, -0.0015, 0.003, 0.0035, -0.0015, 0.003, 0.003, 0.004)
        for ((idx, pct) in pushMoves.withIndex()) {
            val i = 98 + idx
            val openTime = firstOpen + i * tfMs
            val open = price
            val close = open * (1.0 + pct)
            val high = if (i == 106) close * 1.002 else maxOf(open, close) * 1.0015
            val low = minOf(open, close) * 0.996
            price = close
            candles += Candle(openTime, open, high, low, close, 2000.0, openTime + tfMs - 1L, 2000.0 * close, 380L)
        }
        val pivotResistance = candles[106].high

        // Bars 107..114: pullback (~1.1%) with natural bounces to cool RSI while keeping BBW > 1.3%
        val pullMoves = listOf(-0.0035, -0.0035, 0.0012, -0.0030, -0.0025, 0.0015, -0.0020, 0.0010)
        for ((idx, pct) in pullMoves.withIndex()) {
            val i = 107 + idx
            val openTime = firstOpen + i * tfMs
            val open = price
            val close = open * (1.0 + pct)
            val high = maxOf(open, close) * 1.002
            val low = minOf(open, close) * 0.996
            price = close
            candles += Candle(openTime, open, high, low, close, 1600.0, openTime + tfMs - 1L, 1600.0 * close, 300L)
        }

        // Bars 115..118: recovery bounce with a 1-bar pause keeping RSI < 66 while MACD Hist turns positive
        val accelMoves = listOf(0.0025, -0.0018, 0.0032, 0.0036)
        for ((idx, pct) in accelMoves.withIndex()) {
            val i = 115 + idx
            val openTime = firstOpen + i * tfMs
            val open = price
            val close = (open * (1.0 + pct)).coerceAtMost(pivotResistance * 0.998)
            val high = maxOf(open, close).coerceAtMost(pivotResistance * 0.999)
            val low = minOf(open, close) * 0.997
            price = close
            candles += Candle(openTime, open, high, low, close, 2100.0, openTime + tfMs - 1L, 2100.0 * close, 360L)
        }

        // Bar 119: crisp bullish breakout close above pivotResistance with volume surge
        val open119 = price
        val close119 = pivotResistance * 1.0016
        val openTime119 = firstOpen + 119 * tfMs
        candles += Candle(
            openTime = openTime119,
            open = open119,
            high = close119 * 1.0015,
            low = open119 * 0.9985,
            close = close119,
            volume = 5500.0,
            closeTime = openTime119 + tfMs - 1L,
            quoteVolume = 5500.0 * close119,
            trades = 800L
        )
        return candles
    }

    @Test
    fun mtfAlignedBullishBreakoutConfirmsLongWhenAll10GatesAndThresholdPass() {
        val now = 1_700_000_000_000L
        val d1Bull = buildSteadySeries(90, Timeframe.D1, now, startPrice = 40_000.0, stepPerBar = 280.0)
        val h4Bull = buildSteadySeries(90, Timeframe.H4, now, startPrice = 45_000.0, stepPerBar = 160.0)
        val h1Bull = buildSteadySeries(90, Timeframe.H1, now, startPrice = 52_000.0, stepPerBar = 95.0)
        val m15Entry = buildHealthyUptrendWithPullbackBreakout(now)

        val eval = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(
                Timeframe.D1 to d1Bull,
                Timeframe.H4 to h4Bull,
                Timeframe.H1 to h1Bull,
                Timeframe.M15 to m15Entry
            ),
            ticker = tickerFor("BTCUSDT", m15Entry.last().close),
            config = BotConfig(highAccuracyScoreThreshold = 75, minNetRiskRewardRatio = 1.5),
            nowMillis = now
        )

        assertTrue("Expected all 10 gates passed, failed: ${eval.gates.filter { !it.passed }}", eval.gates.all { it.passed })
        assertEquals(HighAccuracyDecision.CONFIRMED_LONG, eval.decision)
        assertEquals(HighAccuracySignalState.CONFIRMED, eval.signalState)
        assertNotNull(eval.netTradePlan)
        assertTrue(eval.confluenceScore >= 75)
    }

    @Test
    fun priceActionEngineIsStrictlyCausalAndIgnoresFutureCandles() {
        val now = 1_700_000_000_000L
        val full = buildSteadySeries(120, Timeframe.M15, now, startPrice = 100.0, stepPerBar = 1.5).toMutableList()
        val k = 80
        val truncated = full.take(k + 1)

        // Mutate bars strictly after k with extreme crash/spike
        for (i in (k + 1)..full.lastIndex) {
            full[i] = full[i].copy(open = 10.0, high = 500.0, low = 5.0, close = 450.0, volume = 999_999.0)
        }

        val atrTrunc = TechnicalAnalyzer.computeAtr(truncated, 14)
        val volTrunc = TechnicalAnalyzer.computeSma(truncated.map { it.volume }, 20)
        val atrFull = TechnicalAnalyzer.computeAtr(full, 14)
        val volFull = TechnicalAnalyzer.computeSma(full.map { it.volume }, 20)

        val paTrunc = PriceActionEngine.analyze(truncated, atrTrunc, volTrunc, evalIndex = k)
        val paFull = PriceActionEngine.analyze(full, atrFull, volFull, evalIndex = k)

        assertEquals(paTrunc, paFull)
    }

    @Test
    fun stabilityTrackerLifecycleCooldownImmutabilityAndSymbolIsolation() {
        val now = 1_700_000_000_000L
        val d1Bull = buildSteadySeries(90, Timeframe.D1, now, startPrice = 40_000.0, stepPerBar = 280.0)
        val h4Bull = buildSteadySeries(90, Timeframe.H4, now, startPrice = 45_000.0, stepPerBar = 160.0)
        val h1Bull = buildSteadySeries(90, Timeframe.H1, now, startPrice = 52_000.0, stepPerBar = 95.0)
        val m15Entry = buildHealthyUptrendWithPullbackBreakout(now)
        val tfMs = Timeframe.M15.durationMillis
        val breakoutClose = m15Entry.last().close

        val cfg = BotConfig(highAccuracyScoreThreshold = 75, signalCooldownMinutes = 30, signalExpirationBars = 4)
        val confirmedBtc = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(
                Timeframe.D1 to d1Bull,
                Timeframe.H4 to h4Bull,
                Timeframe.H1 to h1Bull,
                Timeframe.M15 to m15Entry
            ),
            ticker = tickerFor("BTCUSDT", breakoutClose),
            config = cfg,
            nowMillis = now
        )
        assertEquals(HighAccuracyDecision.CONFIRMED_LONG, confirmedBtc.decision)

        val tracker = SignalStabilityTracker()
        val first = tracker.reconcile(confirmedBtc, breakoutClose, TrendBias.STRONG_BULLISH, cfg, now)
        assertEquals(HighAccuracySignalState.CONFIRMED, first.signalState)

        // Same closed candle remains immutable even if a NO_TRADE candidate arrives
        val noTradeSameBar = confirmedBtc.copy(decision = HighAccuracyDecision.NO_TRADE, netTradePlan = null)
        val immutable = tracker.reconcile(noTradeSameBar, breakoutClose, TrendBias.STRONG_BULLISH, cfg, now + 5_000L)
        assertEquals(HighAccuracySignalState.CONFIRMED, immutable.signalState)
        assertEquals(HighAccuracyDecision.CONFIRMED_LONG, immutable.decision)

        // Contradictory opposite direction is blocked while LONG is active
        val oppositeCandidate = confirmedBtc.copy(
            decision = HighAccuracyDecision.CONFIRMED_SHORT,
            candleConfirmationTimeMillis = confirmedBtc.candleConfirmationTimeMillis + tfMs
        )
        val blockedFlip = tracker.reconcile(oppositeCandidate, breakoutClose, TrendBias.STRONG_BULLISH, cfg, now + 60_000L)
        assertEquals(HighAccuracyDecision.NO_TRADE, blockedFlip.decision)

        // Symbol isolation: ETHUSDT M15 can confirm immediately without being affected by BTCUSDT cooldown
        val ethCandidate = confirmedBtc.copy(symbol = "ETHUSDT")
        val ethConfirmed = tracker.reconcile(ethCandidate, breakoutClose, TrendBias.STRONG_BULLISH, cfg, now + 60_000L)
        assertEquals(HighAccuracySignalState.CONFIRMED, ethConfirmed.signalState)

        // Stop-loss breach invalidates BTCUSDT active signal
        val slPrice = first.netTradePlan!!.stopLoss - 1.0
        val invalidated = tracker.reconcile(noTradeSameBar.copy(candleConfirmationTimeMillis = confirmedBtc.candleConfirmationTimeMillis + tfMs), slPrice, TrendBias.STRONG_BULLISH, cfg, now + 120_000L)
        assertEquals(HighAccuracySignalState.INVALIDATED, invalidated.signalState)

        // Re-entry within 30m cooldown is rejected for BTCUSDT
        val reEntryAttempt = confirmedBtc.copy(candleConfirmationTimeMillis = confirmedBtc.candleConfirmationTimeMillis + 2 * tfMs)
        val cooled = tracker.reconcile(reEntryAttempt, breakoutClose, TrendBias.STRONG_BULLISH, cfg, now + 10 * 60_000L)
        assertEquals(HighAccuracyDecision.NO_TRADE, cooled.decision)
        assertTrue(cooled.rejectionReasons.any { it.contains("cooldown", ignoreCase = true) })

        // After expiration window, a separate symbol/timeframe expires cleanly
        val expiredCheck = tracker.reconcile(
            ethCandidate.copy(
                decision = HighAccuracyDecision.NO_TRADE,
                netTradePlan = null,
                candleConfirmationTimeMillis = ethConfirmed.candleConfirmationTimeMillis + 5 * tfMs
            ),
            breakoutClose,
            TrendBias.STRONG_BULLISH,
            cfg,
            ethConfirmed.expiresAtMillis + 1_000L
        )
        assertEquals(HighAccuracySignalState.EXPIRED, expiredCheck.signalState)
    }
}
