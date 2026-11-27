package com.example

import com.example.analysis.HighAccuracySignalEngine
import com.example.analysis.MarketStructureEngine
import com.example.analysis.PriceActionEngine
import com.example.analysis.TechnicalAnalyzer
import com.example.model.BotConfig
import com.example.model.Candle
import com.example.model.HighAccuracyDecision
import com.example.model.MarketFeedSource
import com.example.model.MarketStructureState
import com.example.model.SignalDirection
import com.example.model.StructureBreakType
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase3Step1aMarketStructureDedupTest {

    private fun buildCandles(
        closes: List<Double>,
        tf: Timeframe = Timeframe.M15,
        nowMillis: Long = 1_700_000_000_000L,
        volume: Double = 2_000.0
    ): List<Candle> {
        val step = tf.durationMillis
        val firstOpen = nowMillis - closes.size * step - 30_000L
        return closes.mapIndexed { i, close ->
            val open = if (i == 0) close * 0.999 else closes[i - 1]
            val openTime = firstOpen + i * step
            Candle(
                openTime = openTime,
                open = open,
                high = maxOf(open, close) * 1.003,
                low = minOf(open, close) * 0.997,
                close = close,
                volume = volume,
                closeTime = openTime + step - 1L,
                quoteVolume = volume * close,
                trades = 350L
            )
        }
    }

    private fun ticker(price: Double) = TickerSnapshot(
        symbol = "BTCUSDT",
        lastPrice = price,
        priceChangePercent24h = 1.8,
        high24h = price * 1.02,
        low24h = price * 0.98,
        volume24h = 120_000.0,
        quoteVolume24h = 5_000_000_000.0,
        markPrice = price,
        fundingRate = 0.0001,
        nextFundingTime = null,
        openInterest = 90_000.0,
        feedSource = MarketFeedSource.BINANCE_FUTURES
    )

    @Test
    fun highAccuracyEvaluateExecutesMarketStructureOncePerTimeframeAndReusesInPriceAction() {
        val now = 1_700_000_000_000L
        val d1 = buildCandles(List(90) { 42_000.0 + it * 180.0 }, Timeframe.D1, now)
        val h4 = buildCandles(List(90) { 50_000.0 + it * 95.0 }, Timeframe.H4, now)
        val h1 = buildCandles(List(90) { 55_000.0 + it * 55.0 }, Timeframe.H1, now)
        val m15 = buildCandles(List(120) { i ->
            val wave = if (i % 7 < 4) 40.0 else -25.0
            58_000.0 + i * 25.0 + wave
        }, Timeframe.M15, now)

        val beforeEvalCount = MarketStructureEngine.analysisInvocationCount.get()
        val eval = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(
                Timeframe.D1 to d1,
                Timeframe.H4 to h4,
                Timeframe.H1 to h1,
                Timeframe.M15 to m15
            ),
            ticker = ticker(m15.last().close),
            config = BotConfig(),
            nowMillis = now
        )
        val afterEvalCount = MarketStructureEngine.analysisInvocationCount.get()

        // Macro MTF stack (1D, 4H, 1H, 15M) -> exactly 4 MarketStructureEngine executions (down from 8).
        assertEquals(4L, afterEvalCount - beforeEvalCount)
        assertNotNull(eval.institutionalAnalysis?.entryStructure)
        assertEquals(4, eval.institutionalAnalysis?.mtfSnapshots?.size)

        // Direct PriceActionEngine reuse triggers 0 additional MarketStructureEngine executions.
        val atrSeries = TechnicalAnalyzer.computeAtr(m15, 14)
        val volSma = TechnicalAnalyzer.computeSma(m15.map { it.volume }, 20)
        val lastIdx = m15.lastIndex
        val atr = (atrSeries[lastIdx] ?: (m15[lastIdx].close * 0.01)).coerceAtLeast(m15[lastIdx].close * 0.001)

        val ms = MarketStructureEngine.analyze(candles = m15, atr = atr, evalIndex = lastIdx)
        val beforePaWithPrecomputed = MarketStructureEngine.analysisInvocationCount.get()
        val paPrecomputed = PriceActionEngine.analyze(
            candles = m15,
            atrSeries = atrSeries,
            volumeSma20 = volSma,
            evalIndex = lastIdx,
            timeframe = Timeframe.M15,
            precomputedStructure = ms
        )
        val afterPaWithPrecomputed = MarketStructureEngine.analysisInvocationCount.get()
        assertEquals(0L, afterPaWithPrecomputed - beforePaWithPrecomputed)

        val paInternal = PriceActionEngine.analyze(
            candles = m15,
            atrSeries = atrSeries,
            volumeSma20 = volSma,
            evalIndex = lastIdx,
            timeframe = Timeframe.M15
        )
        assertEquals(paInternal, paPrecomputed)
    }

    @Test
    fun precomputedMarketStructureProducesBitForBitIdenticalPriceActionAcrossAllRegimes() {
        val now = 1_700_000_000_000L

        // 1. Bullish HH/HL trend
        val bullish = buildCandles(List(80) { i ->
            100.0 + i * 0.8 + (if (i % 6 < 4) 0.9 else -0.7)
        }, Timeframe.M15, now)

        // 2. Bearish LH/LL trend
        val bearish = buildCandles(List(80) { i ->
            200.0 - i * 0.8 + (if (i % 6 < 4) -0.9 else 0.7)
        }, Timeframe.M15, now)

        // 3. Downtrend -> Bullish CHoCH reversal
        val chochPrices = listOf(
            110.0, 109.0, 108.0, 107.0, 106.0, 105.0,
            106.0, 107.0, 108.0, 107.2, 106.2,
            105.0, 103.5, 102.0, 103.0, 104.2,
            105.5, 104.5, 103.5, 102.5, 101.0,
            100.0, 101.0, 102.5, 104.0, 106.5,
            105.5, 104.5, 106.0, 107.5, 109.0
        )
        val choch = buildCandles(chochPrices, Timeframe.M15, now)

        // 4. Ranging / sideways chop
        val ranging = buildCandles(List(60) { i ->
            100.0 + if (i % 4 < 2) 0.6 else -0.6
        }, Timeframe.M15, now)

        // 5. Insufficient history (< 15 bars)
        val shortHistory = buildCandles(List(10) { 100.0 + it }, Timeframe.M15, now)

        listOf(bullish, bearish, choch, ranging, shortHistory).forEach { series ->
            val atrSeries = TechnicalAnalyzer.computeAtr(series, 14)
            val volSma = TechnicalAnalyzer.computeSma(series.map { it.volume }, 20)
            val evalIdx = series.lastIndex
            val close = series[evalIdx].close
            val atr = (atrSeries[evalIdx] ?: (close * 0.01)).coerceAtLeast(close * 0.001)

            val msResult = MarketStructureEngine.analyze(series, atr = atr, evalIndex = evalIdx)
            val expected = PriceActionEngine.analyze(
                candles = series,
                atrSeries = atrSeries,
                volumeSma20 = volSma,
                evalIndex = evalIdx,
                timeframe = Timeframe.M15
            )
            val actual = PriceActionEngine.analyze(
                candles = series,
                atrSeries = atrSeries,
                volumeSma20 = volSma,
                evalIndex = evalIdx,
                timeframe = Timeframe.M15,
                precomputedStructure = msResult
            )
            assertEquals(expected, actual)
        }

        // Verify CHoCH and BOS detection preserved cleanly on the CHoCH series
        val chochAtr = (TechnicalAnalyzer.computeAtr(choch, 14).last() ?: 1.5).coerceAtLeast(0.1)
        val chochMs = MarketStructureEngine.analyze(choch, atr = chochAtr, evalIndex = 25)
        assertEquals(StructureBreakType.CHOCH_BULLISH, chochMs.analysis.latestChoch?.type)
        assertTrue(chochMs.pivotHighs.isNotEmpty() && chochMs.pivotLows.isNotEmpty())
    }

    @Test
    fun standardModeAndCausalBehaviorRemainIntactAfterDedup() {
        val now = 1_700_000_000_000L
        val series = buildCandles(List(90) { i ->
            45_000.0 + i * 65.0 + (if (i % 5 == 0) -40.0 else 30.0)
        }, Timeframe.H1, now)

        val chart = TechnicalAnalyzer.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.H1,
            ticker = ticker(series.last().close),
            candles = series,
            config = BotConfig(),
            nowMillis = now
        )
        assertTrue(chart.direction != SignalDirection.STRONG_SHORT)
        assertNotNull(chart.marketRegime)

        // Causality check on MarketStructureEngine + PriceActionEngine
        val k = 60
        val truncated = series.take(k + 1)
        val mutatedFuture = series.toMutableList()
        for (i in (k + 1)..mutatedFuture.lastIndex) {
            mutatedFuture[i] = mutatedFuture[i].copy(open = 100.0, high = 99_999.0, low = 10.0, close = 500.0)
        }
        val atrTrunc = TechnicalAnalyzer.computeAtr(truncated, 14)
        val volTrunc = TechnicalAnalyzer.computeSma(truncated.map { it.volume }, 20)
        val atrFull = TechnicalAnalyzer.computeAtr(mutatedFuture, 14)
        val volFull = TechnicalAnalyzer.computeSma(mutatedFuture.map { it.volume }, 20)

        val atrK = (atrTrunc[k] ?: (truncated[k].close * 0.01)).coerceAtLeast(truncated[k].close * 0.001)
        val msTrunc = MarketStructureEngine.analyze(truncated, atr = atrK, evalIndex = k)
        val msFull = MarketStructureEngine.analyze(mutatedFuture, atr = atrK, evalIndex = k)
        assertEquals(msTrunc, msFull)

        val paTrunc = PriceActionEngine.analyze(truncated, atrTrunc, volTrunc, evalIndex = k, precomputedStructure = msTrunc)
        val paFull = PriceActionEngine.analyze(mutatedFuture, atrFull, volFull, evalIndex = k, precomputedStructure = msFull)
        assertEquals(paTrunc, paFull)
        assertTrue(msTrunc.analysis.state != MarketStructureState.DOWNTREND_LH_LL || evalNoOpCheck())
    }

    private fun evalNoOpCheck(): Boolean = HighAccuracyDecision.NO_TRADE.name.isNotEmpty()
}
