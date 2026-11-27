package com.example

import com.example.analysis.AdvancedConfirmationEngine
import com.example.analysis.HighAccuracySignalEngine
import com.example.analysis.LiquidityAnalysisEngine
import com.example.analysis.MarketStructureEngine
import com.example.analysis.OpenInterestEngine
import com.example.analysis.OrderFlowEngine
import com.example.analysis.TechnicalAnalyzer
import com.example.analysis.VwapEngine
import com.example.data.BinanceFuturesApi
import com.example.data.BinanceFuturesStreamClient
import com.example.data.BinanceVisionMirrorApi
import com.example.data.DepthSnapshotDto
import com.example.data.ExchangeInfoDto
import com.example.data.FuturesRepository
import com.example.data.FuturesTicker24hDto
import com.example.data.FuturesTradeDto
import com.example.data.LongShortRatioDto
import com.example.data.OpenInterestDto
import com.example.data.OpenInterestHistDto
import com.example.data.PremiumIndexDto
import com.example.data.ServerTimeDto
import com.example.model.BotConfig
import com.example.model.Candle
import com.example.model.ConfirmationStatus
import com.example.model.ConfirmationWeights
import com.example.model.ExecutedTrade
import com.example.model.HighAccuracyDecision
import com.example.model.LongShortRatioPoint
import com.example.model.MarketFeedSource
import com.example.model.MarketStructureState
import com.example.model.ModuleDataQuality
import com.example.model.ModuleDirection
import com.example.model.OpenInterestPoint
import com.example.model.OrderBookLevel
import com.example.model.OrderBookSnapshot
import com.example.model.PriceOiRegime
import com.example.model.StructureBreakType
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class Phase2InstitutionalEngineTest {

    private fun buildClosedSeries(
        closes: List<Double>,
        tf: Timeframe = Timeframe.M15,
        startOpenMillis: Long = 1_700_006_400_000L, // aligned to 00:00 UTC day boundary near 2023-11-14
        volume: Double = 2_000.0
    ): List<Candle> {
        val step = tf.durationMillis
        return closes.mapIndexed { i, close ->
            val open = if (i == 0) close * 0.999 else closes[i - 1]
            val openTime = startOpenMillis + i * step
            Candle(
                openTime = openTime,
                open = open,
                high = maxOf(open, close) * 1.002,
                low = minOf(open, close) * 0.998,
                close = close,
                volume = volume,
                closeTime = openTime + step - 1L,
                quoteVolume = volume * close,
                trades = 300L
            )
        }
    }

    private fun makeTicker(
        symbol: String = "BTCUSDT",
        lastPrice: Double,
        fundingRate: Double? = 0.0001,
        openInterest: Double? = 85_000.0,
        feedSource: MarketFeedSource = MarketFeedSource.BINANCE_FUTURES
    ) = TickerSnapshot(
        symbol = symbol,
        lastPrice = lastPrice,
        priceChangePercent24h = 2.1,
        high24h = lastPrice * 1.03,
        low24h = lastPrice * 0.97,
        volume24h = 120_000.0,
        quoteVolume24h = 5_000_000_000.0,
        markPrice = if (feedSource == MarketFeedSource.BINANCE_FUTURES) lastPrice else null,
        fundingRate = if (feedSource == MarketFeedSource.BINANCE_FUTURES) fundingRate else null,
        nextFundingTime = null,
        openInterest = if (feedSource == MarketFeedSource.BINANCE_FUTURES) openInterest else null,
        feedSource = feedSource
    )

    @Test
    fun marketStructureSeparatesInternalAndExternalAndFiltersSmallNoiseBreaks() {
        val base = buildClosedSeries(List(40) { 100.0 }).toMutableList()
        // Sharp internal swing high at idx 15 (104.0), surrounding lows ~99.8
        base[15] = base[15].copy(open = 101.0, high = 104.0, low = 100.8, close = 103.5)
        for (adj in listOf(12, 13, 14, 16, 17)) {
            base[adj] = base[adj].copy(open = 100.0, high = 101.0, low = 99.8, close = 100.2)
        }
        // Bar 25 closes only 0.01 above 104.0 (0.01 < minInternalBuffer = max(2.0*0.05, 104*0.0003) = 0.10): noise must NOT trigger BOS
        base[25] = base[25].copy(open = 103.5, high = 104.05, low = 103.2, close = 104.01)

        val noiseCheck = MarketStructureEngine.analyze(base, atr = 2.0, evalIndex = 26)
        assertNull("Micro close 0.01 above swing high should be suppressed as noise", noiseCheck.analysis.latestBos)

        // Bar 27 closes decisively at 105.2 (well beyond buffer): genuine Bullish BOS must trigger
        base[27] = base[27].copy(open = 103.8, high = 105.5, low = 103.6, close = 105.2)
        val breakCheck = MarketStructureEngine.analyze(base, atr = 2.0, evalIndex = 27)
        assertEquals(StructureBreakType.BOS_BULLISH, breakCheck.analysis.latestBos?.type)
        assertNotNull(breakCheck.analysis.internalState)
        assertNotNull(breakCheck.analysis.externalState)
    }

    @Test
    fun liquidityEngineDetectsPdhPdlPshPslAndDistinguishesStopHuntFromReclaim() {
        // Build 32 hours of 1H candles spanning Previous UTC Day + Multiple 8h UTC sessions
        val dayStart = 1_700_006_400_000L // 2023-11-15 00:00:00 UTC approx multiple of 86_400_000L
        val closes = List(36) { idx ->
            when {
                idx < 24 -> 100.0 + (idx % 6) * 0.6 // Prev UTC day: highs up to ~103.2, lows ~99.8
                else -> 101.0 + (idx - 24) * 0.25
            }
        }
        val candles = buildClosedSeries(closes, Timeframe.H1, startOpenMillis = dayStart, volume = 2_000.0).toMutableList()
        // Previous UTC Day High at bar 10 (106.0) & Previous UTC Day Low at bar 4 (96.0)
        candles[10] = candles[10].copy(high = 106.0, close = 104.0)
        candles[4] = candles[4].copy(low = 96.0, close = 97.5)
        // Previous completed 8h UTC session (bars 24..31, 00:00..08:00 UTC Day 1) peak at bar 28 (104.8) & trough at bar 26 (98.2)
        candles[28] = candles[28].copy(high = 104.8, close = 103.4)
        candles[26] = candles[26].copy(low = 98.2, close = 99.4)

        // Bar 34 (10:00 UTC Day 1) sweeps Previous Session Low (98.2) weakly with poor volume and bearish close (unconfirmed stop hunt)
        candles[34] = candles[34].copy(open = 99.2, high = 99.4, low = 97.8, close = 98.3, volume = 900.0)
        val ms1 = MarketStructureEngine.analyze(candles, atr = 1.5, evalIndex = 34)
        val volSma1 = TechnicalAnalyzer.computeSma(candles.map { it.volume }, 20)
        val liqUnconfirmed = LiquidityAnalysisEngine.analyze(candles, ms1.pivotHighs, ms1.pivotLows, 1.5, volSma1, evalIndex = 34)

        assertEquals(106.0, liqUnconfirmed.previousDayHigh!!, 1e-6)
        assertEquals(96.0, liqUnconfirmed.previousDayLow!!, 1e-6)
        assertEquals(104.8, liqUnconfirmed.previousSessionHigh!!, 1e-6)
        assertEquals(98.2, liqUnconfirmed.previousSessionLow!!, 1e-6)
        assertTrue(liqUnconfirmed.stopHuntDetected)
        assertFalse("Weak low-volume sweep should remain unconfirmed", liqUnconfirmed.reclaimConfirmed)

        // Bar 35 performs strong high-volume sweep + reclaim close above Previous Session Low (98.2)
        candles[35] = candles[35].copy(open = 98.5, high = 100.8, low = 97.4, close = 100.6, volume = 5_000.0)
        val ms2 = MarketStructureEngine.analyze(candles, atr = 1.5, evalIndex = 35)
        val volSma2 = TechnicalAnalyzer.computeSma(candles.map { it.volume }, 20)
        val liqConfirmed = LiquidityAnalysisEngine.analyze(candles, ms2.pivotHighs, ms2.pivotLows, 1.5, volSma2, evalIndex = 35)
        assertTrue(liqConfirmed.reclaimConfirmed)
        assertTrue(liqConfirmed.latestSweep?.isBullishReclaim == true)
    }

    @Test
    fun vwapEngineComputesSessionAnchoredBandsAndIgnoresUnclosedTrailingCandle() {
        val dayStart = 1_700_006_400_000L
        val closes = List(24) { idx -> 100.0 + idx * 0.8 }
        val candles = buildClosedSeries(closes, Timeframe.M15, startOpenMillis = dayStart, volume = 2_500.0).toMutableList()
        val now = candles.last().closeTime + 1_000L

        val cleanVwap = VwapEngine.analyze(
            candles = candles,
            timeframe = Timeframe.M15,
            pivotHighs = listOf(10 to 108.0),
            pivotLows = listOf(14 to 111.0),
            nowMillis = now,
            allowStaleHistorical = false
        )
        assertEquals(ModuleDataQuality.VALID, cleanVwap.dataQuality)
        assertTrue(cleanVwap.sessionVwap > 100.0 && cleanVwap.sessionVwap < candles.last().close)
        assertTrue(cleanVwap.upperBand1Sigma > cleanVwap.sessionVwap)
        assertTrue(cleanVwap.lowerBand1Sigma < cleanVwap.sessionVwap)
        assertTrue(cleanVwap.upperBand2Sigma > cleanVwap.upperBand1Sigma)
        assertTrue(cleanVwap.sigmaDeviation > 0.0)
        assertTrue(cleanVwap.priceDistancePct > 0.0)
        assertTrue(cleanVwap.vwapSlopeUp)
        assertNotNull(cleanVwap.anchoredVwap)

        // Append an unclosed future candle with massive crash price and volume
        val openFuture = candles.last().closeTime + 1L
        val withOpen = candles + Candle(
            openTime = openFuture,
            open = 118.0,
            high = 119.0,
            low = 40.0,
            close = 42.0,
            volume = 999_999.0,
            closeTime = now + 600_000L,
            quoteVolume = 42_000_000.0,
            trades = 5000L
        )
        val vwapWithOpen = VwapEngine.analyze(
            candles = withOpen,
            timeframe = Timeframe.M15,
            pivotHighs = listOf(10 to 108.0),
            pivotLows = listOf(14 to 111.0),
            nowMillis = now,
            allowStaleHistorical = false
        )
        assertEquals(cleanVwap.sessionVwap, vwapWithOpen.sessionVwap, 1e-9)
        assertEquals(cleanVwap.sigmaDeviation, vwapWithOpen.sigmaDeviation, 1e-9)
    }

    @Test
    fun orderFlowEngineSeparatesRestingBookFromExecutedTradesAndRejectsStaleData() {
        val now = 1_700_000_000_000L
        val candles = buildClosedSeries(List(25) { 50_000.0 }, volume = 1_000.0).toMutableList()
        candles[candles.lastIndex] = candles.last().copy(volume = 2_400.0) // 2.4x anomaly

        val prevOb = OrderBookSnapshot(
            symbol = "BTCUSDT",
            bids = listOf(OrderBookLevel(49_990.0, 5.0), OrderBookLevel(49_980.0, 5.0)),
            asks = listOf(OrderBookLevel(50_010.0, 5.0), OrderBookLevel(50_020.0, 5.0)),
            eventTimeMillis = now - 2_000L,
            receivedAtMillis = now - 2_000L,
            source = "WS"
        )
        val freshOb = OrderBookSnapshot(
            symbol = "BTCUSDT",
            bids = listOf(OrderBookLevel(49_995.0, 18.0), OrderBookLevel(49_990.0, 12.0)),
            asks = listOf(OrderBookLevel(50_005.0, 4.0), OrderBookLevel(50_010.0, 4.0)),
            eventTimeMillis = now - 500L,
            receivedAtMillis = now - 400L,
            source = "WS"
        )
        val aggressiveBuyTrades = listOf(
            ExecutedTrade(50_005.0, 3.0, 150_015.0, now - 1_500L, isBuyerMaker = false), // Buyer aggressor
            ExecutedTrade(50_006.0, 2.0, 100_012.0, now - 800L, isBuyerMaker = false),  // Buyer aggressor
            ExecutedTrade(50_000.0, 1.0, 50_000.0, now - 400L, isBuyerMaker = true)      // Seller aggressor
        )

        val liveOf = OrderFlowEngine.analyze(
            symbol = "BTCUSDT",
            input = OrderFlowEngine.OrderFlowInput(freshOb, prevOb, aggressiveBuyTrades),
            candles = candles,
            volumeSma20 = 1_000.0,
            feedSource = MarketFeedSource.BINANCE_FUTURES,
            nowMillis = now
        )
        assertEquals(ModuleDataQuality.VALID, liveOf.dataQuality)
        assertEquals(ModuleDirection.BULLISH, liveOf.direction)
        assertTrue(liveOf.orderBookImbalance!! > 0.5)
        assertTrue(liveOf.executedDeltaRatio!! > 0.6)
        assertTrue(liveOf.volumeAnomalyDetected)
        assertTrue(liveOf.restingLiquidityDeltaPct!! > 50.0)

        // Stale Order Book (> 15s old) + missing trades MUST return STALE / UNAVAILABLE without fake values
        val staleOb = freshOb.copy(receivedAtMillis = now - 25_000L, eventTimeMillis = now - 26_000L)
        val staleResult = OrderFlowEngine.analyze(
            symbol = "BTCUSDT",
            input = OrderFlowEngine.OrderFlowInput(staleOb, null, emptyList()),
            candles = candles,
            volumeSma20 = 1_000.0,
            feedSource = MarketFeedSource.BINANCE_FUTURES,
            nowMillis = now
        )
        assertEquals(ModuleDataQuality.STALE, staleResult.dataQuality)
        assertEquals(ConfirmationStatus.UNAVAILABLE, staleResult.confirmationStatus)
        assertNull(staleResult.orderBookImbalance)
        assertNull(staleResult.executedDeltaRatio)

        // Spot mirror fallback MUST disable Futures order flow cleanly
        val spotResult = OrderFlowEngine.analyze(
            symbol = "BTCUSDT",
            input = OrderFlowEngine.OrderFlowInput(freshOb, prevOb, aggressiveBuyTrades),
            candles = candles,
            volumeSma20 = 1_000.0,
            feedSource = MarketFeedSource.BINANCE_VISION_MIRROR,
            nowMillis = now
        )
        assertEquals(ModuleDataQuality.UNAVAILABLE, spotResult.dataQuality)
        assertEquals(ModuleDirection.NEUTRAL, spotResult.direction)

        // Verify combined WebSocket parser handles depth20 & aggTrade frames
        val depthJson = """{"stream":"btcusdt@depth20@500ms","data":{"e":"depthUpdate","E":1700000000100,"s":"BTCUSDT","b":[["50000.0","2.5"]],"a":[["50001.0","1.2"]]}}"""
        val aggJson = """{"stream":"btcusdt@aggTrade","data":{"e":"aggTrade","E":1700000000200,"s":"BTCUSDT","p":"50001.0","q":"0.75","T":1700000000190,"m":false}}"""
        assertNotNull(BinanceFuturesStreamClient.parseOrderFlowStreamMessage(depthJson, now))
        assertNotNull(BinanceFuturesStreamClient.parseOrderFlowStreamMessage(aggJson, now))
    }

    @Test
    fun openInterestEngineClassifiesFourRegimesIncludesCaveatAndHandlesMissingData() {
        val baseTs = 1_700_000_000_000L
        val step = 15 * 60_000L

        fun oiList(values: List<Double>) = values.mapIndexed { idx, v ->
            OpenInterestPoint("BTCUSDT", v, v * 50_000.0, baseTs + idx * step)
        }

        val upCandles = buildClosedSeries(listOf(50_000.0, 50_300.0, 50_600.0, 51_000.0, 51_500.0), Timeframe.M15, baseTs)
        val downCandles = buildClosedSeries(listOf(51_500.0, 51_000.0, 50_600.0, 50_200.0, 49_800.0), Timeframe.M15, baseTs)
        val lsNeutral = listOf(LongShortRatioPoint("BTCUSDT", 1.15, 0.535, 0.465, baseTs + 4 * step))

        val r1 = OpenInterestEngine.analyze(
            OpenInterestEngine.OpenInterestInput(oiList(listOf(80_000.0, 81_000.0, 82_000.0, 83_000.0, 84_500.0)), lsNeutral),
            84_500.0, 0.0001, upCandles, 1.35, MarketFeedSource.BINANCE_FUTURES
        )
        assertEquals(PriceOiRegime.PRICE_UP_OI_UP, r1.regime)
        assertEquals(ModuleDirection.BULLISH, r1.direction)
        assertTrue(r1.nonAssumptionCaveat.contains("not assumed", ignoreCase = true))

        val r2 = OpenInterestEngine.analyze(
            OpenInterestEngine.OpenInterestInput(oiList(listOf(84_500.0, 83_500.0, 82_500.0, 81_000.0, 80_000.0)), lsNeutral),
            80_000.0, 0.0001, upCandles, 1.1, MarketFeedSource.BINANCE_FUTURES
        )
        assertEquals(PriceOiRegime.PRICE_UP_OI_DOWN, r2.regime)

        val r3 = OpenInterestEngine.analyze(
            OpenInterestEngine.OpenInterestInput(oiList(listOf(80_000.0, 81_500.0, 82_500.0, 83_500.0, 85_000.0)), lsNeutral),
            85_000.0, -0.0001, downCandles, 1.35, MarketFeedSource.BINANCE_FUTURES
        )
        assertEquals(PriceOiRegime.PRICE_DOWN_OI_UP, r3.regime)
        assertEquals(ModuleDirection.BEARISH, r3.direction)

        val r4 = OpenInterestEngine.analyze(
            OpenInterestEngine.OpenInterestInput(oiList(listOf(85_000.0, 83_500.0, 82_000.0, 81_000.0, 79_500.0)), lsNeutral),
            79_500.0, 0.0, downCandles, 1.1, MarketFeedSource.BINANCE_FUTURES
        )
        assertEquals(PriceOiRegime.PRICE_DOWN_OI_DOWN, r4.regime)

        // Missing OI history degrades cleanly without fabricating a directional regime
        val missingOi = OpenInterestEngine.analyze(
            null, null, null, upCandles, 1.0, MarketFeedSource.BINANCE_FUTURES
        )
        assertEquals(PriceOiRegime.UNAVAILABLE, missingOi.regime)
        assertEquals(ConfirmationStatus.UNAVAILABLE, missingOi.confirmationStatus)
        assertEquals(ModuleDataQuality.UNAVAILABLE, missingOi.dataQuality)
    }

    @Test
    fun highAccuracySignalQualityFilterBlocksTradeWhenConflictingOrderFlowAndVwapOrStructureDisagree() {
        val now = 1_700_006_400_000L + 24 * 3_600_000L
        fun trendSeries(tf: Timeframe, count: Int, startPrice: Double, stepPct: Double): List<Candle> {
            val stepMs = tf.durationMillis
            val firstOpen = now - count * stepMs - 10_000L
            var p = startPrice
            return List(count) { i ->
                val pct = when {
                    i >= count - 6 -> stepPct * 1.4
                    i % 4 == 3 -> -stepPct * 0.7
                    else -> stepPct * 1.1
                }
                val open = p
                val close = open * (1.0 + pct)
                p = close
                Candle(firstOpen + i * stepMs, open, maxOf(open, close) * 1.002, minOf(open, close) * 0.998, close, 2_400.0, firstOpen + (i + 1) * stepMs - 1L, 2_400.0 * close, 400L)
            }
        }

        val d1 = trendSeries(Timeframe.D1, 90, 35_000.0, 0.005)
        val h4 = trendSeries(Timeframe.H4, 90, 42_000.0, 0.0035)
        val h1 = trendSeries(Timeframe.H1, 90, 46_000.0, 0.0025)
        val m15 = trendSeries(Timeframe.M15, 110, 48_000.0, 0.0018).toMutableList()
        // Drop the last bar's high-volume close? No—keep OHLCV uptrending, then inject strong bearish Order Flow + Bearish OI expansion
        val lastPrice = m15.last().close
        val evalClean = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(Timeframe.D1 to d1, Timeframe.H4 to h4, Timeframe.H1 to h1, Timeframe.M15 to m15),
            ticker = makeTicker("BTCUSDT", lastPrice),
            config = BotConfig(highAccuracyScoreThreshold = 70),
            nowMillis = now
        )
        assertNotNull(evalClean.institutionalAnalysis?.explanation)
        // Missing feeds should remain UNAVAILABLE (never bias against valid OHLCV trend)
        assertEquals(ModuleDataQuality.UNAVAILABLE, evalClean.institutionalAnalysis?.orderFlow?.dataQuality)
        assertEquals(
            ConfirmationStatus.UNAVAILABLE,
            evalClean.institutionalAnalysis?.moduleConfirmations?.first { it.moduleId == "C" }?.confirmationStatus
        )

        // Now inject strongly bearish Order Flow AND bearish OI/crowding against the candidate LONG
        val bearOb = OrderBookSnapshot(
            symbol = "BTCUSDT",
            bids = listOf(OrderBookLevel(lastPrice - 10.0, 2.0)),
            asks = listOf(OrderBookLevel(lastPrice + 10.0, 40.0)),
            eventTimeMillis = now - 500L,
            receivedAtMillis = now - 400L,
            source = "WS"
        )
        val bearTrades = List(10) {
            ExecutedTrade(lastPrice, 4.0, lastPrice * 4.0, now - 500L, isBuyerMaker = true) // heavy seller aggressors
        }
        val crowdedOiInput = OpenInterestEngine.OpenInterestInput(
            openInterestHistory = listOf(
                OpenInterestPoint("BTCUSDT", 80_000.0, 4_000_000_000.0, m15[m15.lastIndex - 4].closeTime),
                OpenInterestPoint("BTCUSDT", 84_000.0, 4_200_000_000.0, m15.last().closeTime)
            ),
            longShortHistory = listOf(
                LongShortRatioPoint("BTCUSDT", 2.8, 0.74, 0.26, m15.last().closeTime)
            )
        )
        val evalConflicted = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(Timeframe.D1 to d1, Timeframe.H4 to h4, Timeframe.H1 to h1, Timeframe.M15 to m15),
            ticker = makeTicker("BTCUSDT", lastPrice, fundingRate = 0.0009), // crowded long funding -> bearish risk
            config = BotConfig(highAccuracyScoreThreshold = 70),
            nowMillis = now,
            orderFlowInput = OrderFlowEngine.OrderFlowInput(bearOb, null, bearTrades),
            openInterestInput = crowdedOiInput
        )

        assertEquals(HighAccuracyDecision.NO_TRADE, evalConflicted.decision)
        val inst = evalConflicted.institutionalAnalysis!!
        assertFalse(inst.signalQualityFilterPassed)
        assertTrue(inst.explanation!!.conflictWarnings.isNotEmpty())
        assertTrue(evalConflicted.rejectionReasons.isNotEmpty())
    }

    @Test
    fun futuresRepositoryCachesMicrostructureAndDegradesGracefullyWhenOptionalEndpointsFail() = runBlocking {
        val now = 1_700_006_400_000L
        val depthCalls = AtomicInteger(0)
        val oiCalls = AtomicInteger(0)

        val fakeFutures = object : BinanceFuturesApi {
            override suspend fun getKlines(symbol: String, interval: String, limit: Int, endTime: Long?): List<List<Any>> {
                val tf = Timeframe.fromCode(interval)
                return buildClosedSeries(List(100) { i -> 50_000.0 + i * 25.0 }, tf, startOpenMillis = now - 101 * tf.durationMillis).map { c ->
                    listOf<Any>(c.openTime, c.open, c.high, c.low, c.close, c.volume, c.closeTime, c.quoteVolume, c.trades)
                }
            }

            override suspend fun getTicker24hr(symbol: String) =
                FuturesTicker24hDto(symbol, "2.5", "52475.0", "52800.0", "49900.0", "100000", "5000000000")

            override suspend fun getAllTickers24hr(): List<FuturesTicker24hDto> = listOf(getTicker24hr("BTCUSDT"))
            override suspend fun getPremiumIndex(symbol: String) = PremiumIndexDto(symbol, "52475.0", "52470.0", "0.0001", now + 3600_000L)
            override suspend fun getAllPremiumIndices(): List<PremiumIndexDto> = listOf(getPremiumIndex("BTCUSDT"))
            override suspend fun getOpenInterest(symbol: String) = OpenInterestDto(symbol, "90000.0")
            override suspend fun getExchangeInfo() = ExchangeInfoDto(emptyList())
            override suspend fun getServerTime() = ServerTimeDto(now)

            override suspend fun getDepth(symbol: String, limit: Int): DepthSnapshotDto {
                depthCalls.incrementAndGet()
                return DepthSnapshotDto(
                    lastUpdateId = 1L,
                    eventTime = now - 300L,
                    bids = listOf(listOf("52470.0", "10.0")),
                    asks = listOf(listOf("52480.0", "5.0"))
                )
            }

            override suspend fun getRecentTrades(symbol: String, limit: Int): List<FuturesTradeDto> =
                listOf(FuturesTradeDto(1L, "52475.0", "2.0", "104950.0", now - 500L, isBuyerMaker = false))

            override suspend fun getOpenInterestHist(symbol: String, period: String, limit: Int): List<OpenInterestHistDto> {
                oiCalls.incrementAndGet()
                throw IllegalStateException("Simulated OI hist endpoint failure")
            }

            override suspend fun getGlobalLongShortRatio(symbol: String, period: String, limit: Int): List<LongShortRatioDto> =
                emptyList()
        }

        val fakeMirror = object : BinanceVisionMirrorApi {
            override suspend fun getKlines(symbol: String, interval: String, limit: Int, endTime: Long?) = emptyList<List<Any>>()
            override suspend fun getTicker24hr(symbol: String) = FuturesTicker24hDto("BTCUSDT", "0", "0", "0", "0", "0", "0")
            override suspend fun getAllTickers24hr() = emptyList<FuturesTicker24hDto>()
            override suspend fun getExchangeInfo() = ExchangeInfoDto(emptyList())
            override suspend fun getServerTime() = ServerTimeDto(now)
        }

        val repo = FuturesRepository(
            futuresApi = fakeFutures,
            mirrorApi = fakeMirror,
            localClockMillis = { now }
        )

        // Scanner call (includeMicrostructure = false) must NOT hit depth or OI endpoints
        repo.analyzeSymbol("BTCUSDT", Timeframe.M15, BotConfig(), includeMicrostructure = false)
        assertEquals(0, depthCalls.get())
        assertEquals(0, oiCalls.get())

        // Active chart calls within TTL hit depth once and gracefully degrade failed OI hist without crashing
        val res1 = repo.analyzeSymbol("BTCUSDT", Timeframe.M15, BotConfig(), includeMicrostructure = true)
        val res2 = repo.analyzeSymbol("BTCUSDT", Timeframe.M15, BotConfig(), includeMicrostructure = true)
        assertEquals("Depth cache should prevent duplicate REST call within 10s TTL", 1, depthCalls.get())
        assertEquals(ModuleDataQuality.VALID, res1.highAccuracy?.institutionalAnalysis?.orderFlow?.dataQuality)
        assertEquals(PriceOiRegime.UNAVAILABLE, res2.highAccuracy?.institutionalAnalysis?.openInterest?.regime)
    }

    @Test
    fun confirmationWeightsNormalizeOverActiveModulesOnly() {
        val base = buildClosedSeries(List(25) { 100.0 + it * 0.5 }, Timeframe.M15)
        val ms = MarketStructureEngine.analyze(base, atr = 1.0).analysis
        val liq = LiquidityAnalysisEngine.analyze(base, emptyList(), emptyList(), 1.0, List(25) { 2000.0 })
        val vwap = VwapEngine.analyze(base, Timeframe.M15)
        val unavailableOf = OrderFlowEngine.analyze("BTCUSDT", null, base, 2000.0, MarketFeedSource.BINANCE_FUTURES)
        val unavailableOi = OpenInterestEngine.analyze(null, null, null, base, 1.0, MarketFeedSource.BINANCE_FUTURES)
        val status = com.example.model.TimeframeTrendStatus(
            timeframe = Timeframe.M15,
            roleLabel = "Entry",
            trend = com.example.model.TrendBias.BULLISH,
            ema9 = 112.0, ema21 = 110.0, ema50 = 107.0, ema200 = 100.0,
            adx14 = 25.0, plusDi = 28.0, minusDi = 14.0,
            rsi14 = 58.0, macdHist = 0.25, atr14 = 1.0,
            marketStructure = MarketStructureState.UPTREND_HH_HL,
            closedAtMillis = base.last().closeTime
        )

        val result = AdvancedConfirmationEngine.evaluate(
            candidateIsShort = false,
            hasMtfConsensus = true,
            entryTimeframe = Timeframe.M15,
            structure = ms,
            liquidity = liq,
            orderFlow = unavailableOf,
            vwap = vwap,
            openInterest = unavailableOi,
            entryStatus = status,
            prevMacdHist = 0.15,
            rsiDivergence = 0,
            mtfStatuses = mapOf(Timeframe.M15 to status),
            weights = ConfirmationWeights()
        )
        assertEquals(7, result.modules.size)
        assertEquals(ConfirmationStatus.UNAVAILABLE, result.modules.first { it.moduleId == "C" }.confirmationStatus)
        assertEquals(ConfirmationStatus.UNAVAILABLE, result.modules.first { it.moduleId == "E" }.confirmationStatus)
        assertTrue(result.signalQualityFilterPassed)
    }
}
