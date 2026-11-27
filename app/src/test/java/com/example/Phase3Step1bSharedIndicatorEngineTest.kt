package com.example

import com.example.analysis.HighAccuracySignalEngine
import com.example.analysis.MarketIndicators
import com.example.analysis.SharedIndicatorEngine
import com.example.analysis.TechnicalAnalyzer
import com.example.model.BotConfig
import com.example.model.Candle
import com.example.model.MarketFeedSource
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class Phase3Step1bSharedIndicatorEngineTest {

    private fun buildTrendCandles(
        count: Int,
        tf: Timeframe = Timeframe.M15,
        nowMillis: Long = 1_700_000_000_000L,
        startPrice: Double = 50_000.0,
        step: Double = 45.0,
        amplitude: Double = 140.0
    ): List<Candle> {
        val tfMs = tf.durationMillis
        val firstOpen = nowMillis - count * tfMs - 30_000L
        var prevClose = startPrice
        return List(count) { i ->
            val target = startPrice + i * step + sin(i * 0.65) * amplitude
            val open = prevClose
            val close = target.coerceAtLeast(1.0)
            val high = maxOf(open, close) * 1.0035
            val low = minOf(open, close) * 0.9965
            val volume = 1_800.0 + (i % 7) * 250.0
            prevClose = close
            val openTime = firstOpen + i * tfMs
            Candle(
                openTime = openTime,
                open = open,
                high = high,
                low = low,
                close = close,
                volume = volume,
                closeTime = openTime + tfMs - 1L,
                quoteVolume = volume * close,
                trades = 350L
            )
        }
    }

    private fun ticker(symbol: String, price: Double) = TickerSnapshot(
        symbol = symbol,
        lastPrice = price,
        priceChangePercent24h = 2.0,
        high24h = price * 1.02,
        low24h = price * 0.98,
        volume24h = 120_000.0,
        quoteVolume24h = 4_000_000_000.0,
        markPrice = price,
        fundingRate = 0.0001,
        nextFundingTime = null,
        openInterest = 90_000.0,
        feedSource = MarketFeedSource.BINANCE_FUTURES
    )

    private fun assertNullableDoubleListEquals(
        expected: List<Double?>,
        actual: List<Double?>,
        tol: Double = 1e-12
    ) {
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) {
            val e = expected[i]
            val a = actual[i]
            if (e == null || a == null) {
                assertEquals("Mismatch at index $i", e, a)
            } else {
                assertEquals("Mismatch at index $i", e, a, tol)
            }
        }
    }

    @Test
    fun sharedCalculationsMatchOriginalFormulasExactlyAcrossAllIndicators() {
        val candles = buildTrendCandles(count = 240, startPrice = 42_000.0, step = 28.0, amplitude = 210.0)
        val closes = candles.map { it.close }
        val volumes = candles.map { it.volume }

        val origEma9 = TechnicalAnalyzer.computeEma(closes, 9)
        val origEma21 = TechnicalAnalyzer.computeEma(closes, 21)
        val origEma50 = TechnicalAnalyzer.computeEma(closes, 50)
        val origEma200 = TechnicalAnalyzer.computeEma(closes, 200)
        val origRsi = TechnicalAnalyzer.computeRsi(closes, 14)
        val (origMacdLine, origMacdSig, origMacdHist) = TechnicalAnalyzer.computeMacd(closes, 12, 26, 9)
        val (origBbUp, origBbMid, origBbLow) = TechnicalAnalyzer.computeBollingerBands(closes, 20, 2.0)
        val origAtr = TechnicalAnalyzer.computeAtr(candles, 14)
        val origVolSma = TechnicalAnalyzer.computeSma(volumes, 20)
        val origAdx = MarketIndicators.computeAdx(candles, 14)
        val origDiv = TechnicalAnalyzer.detectSwingRsiDivergence(candles, origRsi, origAtr)

        val lastIdx = candles.lastIndex
        val lastClose = closes[lastIdx]
        val expectedBbWidth = ((origBbUp[lastIdx]!! - origBbLow[lastIdx]!!) / origBbMid[lastIdx]!!) * 100.0
        val expectedVolRatio = volumes[lastIdx] / origVolSma[lastIdx]!!
        val expectedLatestAtr = (origAtr[lastIdx] ?: (lastClose * 0.01)).coerceAtLeast(lastClose * 0.001)

        val bundle = SharedIndicatorEngine.compute(candles, includeAdx = true)

        assertNullableDoubleListEquals(origEma9, bundle.series.ema9)
        assertNullableDoubleListEquals(origEma21, bundle.series.ema21)
        assertNullableDoubleListEquals(origEma50, bundle.series.ema50)
        assertNullableDoubleListEquals(origEma200, bundle.series.ema200)
        assertNullableDoubleListEquals(origRsi, bundle.series.rsi14)
        assertNullableDoubleListEquals(origMacdLine, bundle.series.macdLine)
        assertNullableDoubleListEquals(origMacdSig, bundle.series.macdSignal)
        assertNullableDoubleListEquals(origMacdHist, bundle.series.macdHist)
        assertNullableDoubleListEquals(origBbUp, bundle.series.bbUpper)
        assertNullableDoubleListEquals(origBbMid, bundle.series.bbMiddle)
        assertNullableDoubleListEquals(origBbLow, bundle.series.bbLower)
        assertNullableDoubleListEquals(origAtr, bundle.series.atr14)
        assertNullableDoubleListEquals(origVolSma, bundle.series.volumeSma20)
        assertEquals(origAdx, bundle.adx14)
        assertEquals(expectedBbWidth, bundle.bbWidthPct, 1e-12)
        assertEquals(expectedVolRatio, bundle.volumeRatio, 1e-12)
        assertEquals(expectedLatestAtr, bundle.latestAtr, 1e-12)
        assertEquals(origDiv, bundle.rsiDivergence)
    }

    @Test
    fun technicalAnalyzerAndHighAccuracyShareEntryIndicatorsAndReuseUnchangedHtfCache() {
        SharedIndicatorEngine.clearCacheForTesting()
        val now = 1_700_000_000_000L
        val d1 = buildTrendCandles(90, Timeframe.D1, now, startPrice = 40_000.0, step = 160.0)
        val h4 = buildTrendCandles(90, Timeframe.H4, now, startPrice = 46_000.0, step = 95.0)
        val h1 = buildTrendCandles(90, Timeframe.H1, now, startPrice = 51_000.0, step = 55.0)
        val m15 = buildTrendCandles(120, Timeframe.M15, now, startPrice = 54_000.0, step = 28.0)

        val coreStart = SharedIndicatorEngine.coreComputationCount.get()
        val adxStart = SharedIndicatorEngine.adxComputationCount.get()
        val hitsStart = SharedIndicatorEngine.cacheHitCount.get()

        // 1. Standard/base analysis on M15 computes M15 core once (without ADX)
        val chart = TechnicalAnalyzer.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            ticker = ticker("BTCUSDT", m15.last().close),
            candles = m15,
            config = BotConfig(),
            nowMillis = now
        )
        assertEquals(1L, SharedIndicatorEngine.coreComputationCount.get() - coreStart)
        assertEquals(0L, SharedIndicatorEngine.adxComputationCount.get() - adxStart)

        // 2. High Accuracy on M15 + 3 HTFs reuses M15 core (0 extra M15 core runs) & computes 1D/4H/1H once
        val eval = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(
                Timeframe.D1 to d1,
                Timeframe.H4 to h4,
                Timeframe.H1 to h1,
                Timeframe.M15 to m15
            ),
            ticker = ticker("BTCUSDT", m15.last().close),
            config = BotConfig(),
            nowMillis = now
        )
        assertEquals(4L, SharedIndicatorEngine.coreComputationCount.get() - coreStart) // 1 (M15) + 3 (HTFs)
        assertEquals(4L, SharedIndicatorEngine.adxComputationCount.get() - adxStart)  // 4 TFs ADX
        assertTrue((SharedIndicatorEngine.cacheHitCount.get() - hitsStart) >= 1L)     // M15 hit!

        // Entry indicator values must match identically across Standard & High Accuracy
        val entryStatus = eval.mtfStatuses[Timeframe.M15]!!
        assertEquals(chart.latestRsi, entryStatus.rsi14, 1e-12)
        assertEquals(chart.latestMacdHist, entryStatus.macdHist, 1e-12)
        assertEquals(chart.latestAtr, entryStatus.atr14, 1e-12)
        assertEquals(chart.bbWidthPct, eval.bbWidthPct, 1e-12)
        assertEquals(chart.volumeRatio, eval.volumeRatio, 1e-12)

        // 3. Repeat scan/refresh on unchanged candles performs 0 core & 0 ADX recomputations
        val coreBeforeRepeat = SharedIndicatorEngine.coreComputationCount.get()
        val adxBeforeRepeat = SharedIndicatorEngine.adxComputationCount.get()
        TechnicalAnalyzer.analyze("BTCUSDT", Timeframe.M15, ticker("BTCUSDT", m15.last().close), m15, BotConfig(), now)
        HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(Timeframe.D1 to d1, Timeframe.H4 to h4, Timeframe.H1 to h1, Timeframe.M15 to m15),
            ticker = ticker("BTCUSDT", m15.last().close),
            config = BotConfig(),
            nowMillis = now
        )
        assertEquals(0L, SharedIndicatorEngine.coreComputationCount.get() - coreBeforeRepeat)
        assertEquals(0L, SharedIndicatorEngine.adxComputationCount.get() - adxBeforeRepeat)
    }

    @Test
    fun cacheInvalidatesOnNewCandleInPlaceMutationAndSeparatesTimeframesAndLiveBars() {
        SharedIndicatorEngine.clearCacheForTesting()
        val now = 1_700_000_000_000L
        val m15 = buildTrendCandles(80, Timeframe.M15, now, startPrice = 100.0, step = 0.6, amplitude = 1.5).toMutableList()

        val baseAnalysis = TechnicalAnalyzer.analyze("SOLUSDT", Timeframe.M15, ticker("SOLUSDT", m15.last().close), m15, BotConfig(), now)

        // Appending an UNCLOSED live bar must still evaluate strictly on closed candles & hit same cache
        val unclosedBar = Candle(
            openTime = m15.last().closeTime + 1L,
            open = 150.0,
            high = 300.0,
            low = 10.0,
            close = 250.0,
            volume = 999_999.0,
            closeTime = now + 300_000L,
            quoteVolume = 250_000_000.0,
            trades = 9000L
        )
        val coreBeforeUnclosed = SharedIndicatorEngine.coreComputationCount.get()
        val withUnclosed = TechnicalAnalyzer.analyze(
            "SOLUSDT",
            Timeframe.M15,
            ticker("SOLUSDT", unclosedBar.close),
            m15 + unclosedBar,
            BotConfig(),
            nowMillis = now
        )
        assertEquals(0L, SharedIndicatorEngine.coreComputationCount.get() - coreBeforeUnclosed)
        assertEquals(baseAnalysis.latestRsi, withUnclosed.latestRsi, 1e-12)
        assertEquals(baseAnalysis.latestAtr, withUnclosed.latestAtr, 1e-12)

        // Once that bar closes (now advances past closeTime), cache MUST invalidate & recompute
        val afterCloseAnalysis = TechnicalAnalyzer.analyze(
            "SOLUSDT",
            Timeframe.M15,
            ticker("SOLUSDT", unclosedBar.close),
            m15 + unclosedBar,
            BotConfig(),
            nowMillis = unclosedBar.closeTime + 1_000L
        )
        assertNotEquals(baseAnalysis.latestAtr, afterCloseAnalysis.latestAtr, 1e-6)
        assertEquals(unclosedBar.closeTime, afterCloseAnalysis.confirmedClosedCandleTimeMillis)

        // In-place mutation of an existing candle in the caller's MutableList MUST invalidate cache
        val beforeMutate = TechnicalAnalyzer.analyze("SOLUSDT", Timeframe.M15, ticker("SOLUSDT", m15.last().close), m15, BotConfig(), now)
        m15[m15.lastIndex] = m15.last().copy(close = m15.last().close * 1.15, high = m15.last().high * 1.16)
        val afterMutate = TechnicalAnalyzer.analyze("SOLUSDT", Timeframe.M15, ticker("SOLUSDT", m15.last().close), m15, BotConfig(), now)
        assertNotEquals(beforeMutate.latestRsi, afterMutate.latestRsi, 1e-6)

        // Different timeframes on the same symbol never share/overwrite each other
        val h1Candles = buildTrendCandles(80, Timeframe.H1, now, startPrice = 200.0, step = -0.8, amplitude = 2.0)
        val h1Analysis = TechnicalAnalyzer.analyze("SOLUSDT", Timeframe.H1, ticker("SOLUSDT", h1Candles.last().close), h1Candles, BotConfig(), now)
        val m15Again = TechnicalAnalyzer.analyze("SOLUSDT", Timeframe.M15, ticker("SOLUSDT", m15.last().close), m15, BotConfig(), now)
        assertNotEquals(h1Analysis.latestAtr, m15Again.latestAtr, 1e-6)
        assertEquals(afterMutate.latestRsi, m15Again.latestRsi, 1e-12)
    }

    @Test
    fun concurrentMultiSymbolAndMultiTimeframeAnalysisNeverMixesResults() = runBlocking<Unit> {
        SharedIndicatorEngine.clearCacheForTesting()
        val now = 1_700_000_000_000L
        val symbols = listOf(
            "BTCUSDT" to 60_000.0,
            "ETHUSDT" to 3_200.0,
            "SOLUSDT" to 160.0,
            "BNBUSDT" to 610.0,
            "XRPUSDT" to 1.25,
            "AVAXUSDT" to 38.0
        )

        val expectedByKey = symbols.associate { (sym, basePrice) ->
            val m15 = buildTrendCandles(110, Timeframe.M15, now, startPrice = basePrice, step = basePrice * 0.0005, amplitude = basePrice * 0.002)
            val h1 = buildTrendCandles(90, Timeframe.H1, now, startPrice = basePrice * 0.96, step = basePrice * 0.0008, amplitude = basePrice * 0.003)
            val h4 = buildTrendCandles(90, Timeframe.H4, now, startPrice = basePrice * 0.90, step = basePrice * 0.0012, amplitude = basePrice * 0.004)
            val d1 = buildTrendCandles(90, Timeframe.D1, now, startPrice = basePrice * 0.80, step = basePrice * 0.0020, amplitude = basePrice * 0.005)
            val mtf = mapOf(Timeframe.D1 to d1, Timeframe.H4 to h4, Timeframe.H1 to h1, Timeframe.M15 to m15)
            val expectedChart = TechnicalAnalyzer.analyze(sym, Timeframe.M15, ticker(sym, m15.last().close), m15, BotConfig(), now)
            val expectedHa = HighAccuracySignalEngine.evaluate(sym, Timeframe.M15, mtf, ticker(sym, m15.last().close), BotConfig(), nowMillis = now)
            sym to Triple(mtf, expectedChart, expectedHa)
        }

        // Run 48 concurrent evaluations across threads/symbols/timeframes
        val jobs = (0 until 48).map { idx ->
            async(Dispatchers.Default) {
                val (sym, _) = symbols[idx % symbols.size]
                val (mtf, expectedChart, expectedHa) = expectedByKey[sym]!!
                val m15 = mtf[Timeframe.M15]!!
                val actualChart = TechnicalAnalyzer.analyze(sym, Timeframe.M15, ticker(sym, m15.last().close), m15, BotConfig(), now)
                val actualHa = HighAccuracySignalEngine.evaluate(sym, Timeframe.M15, mtf, ticker(sym, m15.last().close), BotConfig(), nowMillis = now)
                assertEquals(expectedChart.symbol, actualChart.symbol)
                assertEquals(expectedChart.latestAtr, actualChart.latestAtr, 1e-12)
                assertEquals(expectedChart.latestRsi, actualChart.latestRsi, 1e-12)
                assertEquals(expectedChart.confluenceScore, actualChart.confluenceScore)
                assertEquals(expectedHa.symbol, actualHa.symbol)
                assertEquals(expectedHa.decision, actualHa.decision)
                assertEquals(expectedHa.confluenceScore, actualHa.confluenceScore)
                assertEquals(expectedHa.adx14, actualHa.adx14, 1e-12)
                assertEquals(expectedHa.bbWidthPct, actualHa.bbWidthPct, 1e-12)
                assertEquals(expectedHa.volumeRatio, actualHa.volumeRatio, 1e-12)
                assertEquals(expectedHa.priceAction.structure, actualHa.priceAction.structure)
            }
        }
        jobs.awaitAll()
    }
}
