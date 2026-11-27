package com.example

import com.example.data.BinanceFuturesApi
import com.example.data.BinanceFuturesStreamClient
import com.example.data.BinanceVisionMirrorApi
import com.example.data.ExchangeInfoDto
import com.example.data.ExchangeSymbolDto
import com.example.data.FuturesRepository
import com.example.data.FuturesTicker24hDto
import com.example.data.OpenInterestDto
import com.example.data.PremiumIndexDto
import com.example.data.ServerTimeDto
import com.example.model.AnalysisMode
import com.example.model.BotConfig
import com.example.model.Candle
import com.example.model.FuturesDataOrigin
import com.example.model.HighAccuracyDecision
import com.example.model.MarketFeedSource
import com.example.model.SignalDirection
import com.example.model.Timeframe
import com.example.model.TrackingConnectionStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response as OkHttpResponse
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class FuturesFeedReliabilityTest {

    private fun buildClosedTrendCandles(
        count: Int,
        timeframe: Timeframe,
        nowMillis: Long,
        startPrice: Double = 60_000.0,
        stepPerBar: Double = 120.0
    ): List<Candle> {
        val tfMs = timeframe.durationMillis
        val firstOpen = nowMillis - count * tfMs - 20_000L
        var price = startPrice
        val list = mutableListOf<Candle>()
        for (i in 0 until count) {
            val openTime = firstOpen + i * tfMs
            val open = price
            val delta = when {
                i == count - 1 -> stepPerBar * 1.4
                i % 3 == 2 -> -stepPerBar * 0.9
                else -> stepPerBar
            }
            val close = (open + delta).coerceAtLeast(1.0)
            val high = maxOf(open, close) * 1.003
            val low = minOf(open, close) * 0.997
            val vol = if (i == count - 1) 4200.0 else 1900.0
            list += Candle(
                openTime = openTime,
                open = open,
                high = high,
                low = low,
                close = close,
                volume = vol,
                closeTime = openTime + tfMs - 1L,
                quoteVolume = vol * close,
                trades = 320L
            )
            price = close
        }
        return list
    }

    private fun toRawKlines(candles: List<Candle>): List<List<Any>> = candles.map { c ->
        listOf(
            c.openTime,
            c.open.toString(),
            c.high.toString(),
            c.low.toString(),
            c.close.toString(),
            c.volume.toString(),
            c.closeTime,
            c.quoteVolume.toString(),
            c.trades
        )
    }

    private fun httpException(code: Int, message: String, retryAfterSec: String? = null): HttpException {
        val errorBody = """{"code":-$code,"msg":"$message"}""".toResponseBody("application/json".toMediaType())
        val rawResponse = if (retryAfterSec != null) {
            Response.error<Any>(
                errorBody,
                okhttp3.Response.Builder()
                    .code(code)
                    .message(message)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .request(Request.Builder().url("https://fapi.binance.com/fapi/v1/klines").build())
                    .header("Retry-After", retryAfterSec)
                    .build()
            )
        } else {
            Response.error<Any>(code, errorBody)
        }
        return HttpException(rawResponse)
    }

    // 1. Live Futures REST API connectivity (fapi.binance.com + www.binance.com failover)
    @Test
    fun test01_liveFuturesRestConnectivityAndExchangeInfo() = runBlocking {
        val primaryApi = FuturesRepository.createFuturesApi("https://fapi.binance.com/")
        val secondaryApi = FuturesRepository.createFuturesApi("https://www.binance.com/")

        val timePrimary = primaryApi.getServerTime()
        val timeSecondary = secondaryApi.getServerTime()
        assertTrue("Primary fapi/v1/time must return valid epoch ms", timePrimary.serverTime > 1_700_000_000_000L)
        assertTrue("Secondary www.binance.com/fapi/v1/time must return valid epoch ms", timeSecondary.serverTime > 1_700_000_000_000L)

        val exchangeInfo = primaryApi.getExchangeInfo()
        val usdtPerps = exchangeInfo.symbols.filter {
            it.status == "TRADING" && it.contractType == "PERPETUAL" && it.quoteAsset == "USDT"
        }
        assertTrue("Expected >100 active USD-M PERPETUAL USDT contracts, found ${usdtPerps.size}", usdtPerps.size > 100)
        assertTrue("BTCUSDT perpetual must be present", usdtPerps.any { it.symbol == "BTCUSDT" })
    }

    // 2. Live BTCUSDT 15m Futures Kline retrieval
    @Test
    fun test02_liveBtcusdt15mFuturesKlines() = runBlocking {
        val api = FuturesRepository.createFuturesApi("https://fapi.binance.com/")
        val raw = api.getKlines("BTCUSDT", "15m", limit = 30)
        assertTrue("Expected at least 20 klines, got ${raw.size}", raw.size >= 20)

        var prevOpenTime = 0L
        for (row in raw) {
            assertTrue("Kline row must have >= 9 fields", row.size >= 9)
            val openTime = (row[0] as Number).toLong()
            val open = row[1].toString().toDouble()
            val high = row[2].toString().toDouble()
            val low = row[3].toString().toDouble()
            val close = row[4].toString().toDouble()
            val volume = row[5].toString().toDouble()
            val closeTime = (row[6] as Number).toLong()
            assertTrue(openTime > prevOpenTime)
            assertTrue(closeTime > openTime)
            assertTrue(open > 0.0 && high >= low && close > 0.0)
            assertTrue(high >= open && high >= close)
            assertTrue(low <= open && low <= close)
            assertTrue(volume >= 0.0)
            prevOpenTime = openTime
        }
    }

    // 3. Live Futures Mark Price retrieval
    @Test
    fun test03_liveFuturesMarkPriceRetrieval() = runBlocking {
        val api = FuturesRepository.createFuturesApi("https://fapi.binance.com/")
        val premium = api.getPremiumIndex("BTCUSDT")
        assertEquals("BTCUSDT", premium.symbol)
        val markPrice = premium.markPrice?.toDoubleOrNull()
        val indexPrice = premium.indexPrice?.toDoubleOrNull()
        assertNotNull("Mark price must be present", markPrice)
        assertNotNull("Index price must be present", indexPrice)
        assertTrue("Mark price must be finite and positive, got $markPrice", markPrice!! > 1000.0 && markPrice.isFinite())
        assertTrue("Index price must be finite and positive, got $indexPrice", indexPrice!! > 1000.0 && indexPrice.isFinite())
    }

    // 4. Live Open Interest retrieval
    @Test
    fun test04_liveFuturesOpenInterestRetrieval() = runBlocking {
        val api = FuturesRepository.createFuturesApi("https://fapi.binance.com/")
        val oi = api.getOpenInterest("BTCUSDT")
        assertEquals("BTCUSDT", oi.symbol)
        val openInterest = oi.openInterest?.toDoubleOrNull()
        assertNotNull("Open interest must be present", openInterest)
        assertTrue("Open interest must be finite and positive, got $openInterest", openInterest!! > 0.0 && openInterest.isFinite())
    }

    // 5. Live Funding Rate retrieval
    @Test
    fun test05_liveFuturesFundingRateRetrieval() = runBlocking {
        val api = FuturesRepository.createFuturesApi("https://fapi.binance.com/")
        val premium = api.getPremiumIndex("BTCUSDT")
        val fundingRate = premium.lastFundingRate?.toDoubleOrNull()
        assertNotNull("Funding rate must be present on USD-M premiumIndex", fundingRate)
        assertTrue("Funding rate must be finite and bounded, got $fundingRate", fundingRate!!.isFinite() && fundingRate in -0.05..0.05)
        assertNotNull("nextFundingTime must be populated", premium.nextFundingTime)
    }

    // 6. Live WebSocket stream test (wss://fstream.binance.com) + kline/orderflow/markPrice parsing
    @Test
    fun test06_liveWebSocketStreamReceivesRealTimeFramesAndParsesPayloads() = runBlocking {
        val client = OkHttpClient.Builder()
            .pingInterval(20, TimeUnit.SECONDS)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
        val streamClient = BinanceFuturesStreamClient(client = client)
        try {
            streamClient.setActiveChartStream("BTCUSDT", Timeframe.M15)
            withTimeout(20_000L) {
                while (streamClient.diagnostics.value.lastMessageReceivedLocalMillis == null) {
                    delay(100L)
                }
            }
            val diag = streamClient.diagnostics.value
            assertEquals(TrackingConnectionStatus.CONNECTED_WS, diag.connectionStatus)
            assertTrue(diag.endpointUrl.orEmpty().contains("btcusdt@kline_15m"))
            assertTrue(diag.endpointUrl.orEmpty().contains("btcusdt@markPrice@1s"))
            assertNotNull(diag.lastMessageReceivedLocalMillis)
            assertNull(diag.lastErrorMessage)
            assertFalse(diag.isStale(System.currentTimeMillis(), maxSilenceMs = 20_000L))
        } finally {
            streamClient.disconnect()
        }

        // Verify live single kline stream connection handshake + parser formats
        val klineJson = """{"stream":"btcusdt@kline_15m","data":{"e":"kline","E":1700000010000,"s":"BTCUSDT","k":{"t":1700000000000,"T":1700000899999,"s":"BTCUSDT","i":"15m","o":"65000.0","c":"65125.5","h":"65200.0","l":"64950.0","v":"412.5","q":"26850000.0","n":120,"x":true}}}"""
        val parsedKline = BinanceFuturesStreamClient.parseKlineStreamMessage(klineJson)
        assertNotNull(parsedKline)
        assertEquals("BTCUSDT", parsedKline!!.symbol)
        assertEquals("15m", parsedKline.timeframeCode)
        assertTrue(parsedKline.isClosed)
        assertEquals(65125.5, parsedKline.candle.close, 1e-6)

        val markJson = """{"stream":"btcusdt@markPrice@1s","data":{"e":"markPriceUpdate","E":1700000010000,"s":"BTCUSDT","p":"65130.25"}}"""
        val parsedMark = BinanceFuturesStreamClient.parseCombinedStreamMessage(markJson)
        assertNotNull(parsedMark)
        assertEquals(65130.25, parsedMark!!.markPrice!!, 1e-6)
    }

    // 7. WebSocket disconnect & automatic reconnection behavior
    @Test
    fun test07_webSocketDisconnectTriggersAutomaticReconnection() = runBlocking {
        val connectionCount = AtomicInteger(0)
        val firstOpenedLatch = CountDownLatch(1)
        val secondOpenedLatch = CountDownLatch(1)
        val currentListener = java.util.concurrent.atomic.AtomicReference<WebSocketListener?>(null)

        val mockableSocket = object : WebSocket {
            override fun request(): Request = Request.Builder().url("wss://fstream.binance.com/stream?streams=btcusdt@markPrice@1s").build()
            override fun queueSize(): Long = 0L
            override fun send(text: String): Boolean = true
            override fun send(bytes: ByteString): Boolean = true
            override fun close(code: Int, reason: String?): Boolean = true
            override fun cancel() {}
        }

        val fakeOkHttp = object : OkHttpClient() {
            override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
                currentListener.set(listener)
                val count = connectionCount.incrementAndGet()
                val okHttpResp = OkHttpResponse.Builder()
                    .request(request)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(101)
                    .message("Switching Protocols")
                    .build()
                listener.onOpen(mockableSocket, okHttpResp)
                if (count == 1) firstOpenedLatch.countDown()
                if (count >= 2) secondOpenedLatch.countDown()
                return mockableSocket
            }
        }

        val streamClient = BinanceFuturesStreamClient(client = fakeOkHttp)
        try {
            streamClient.setActiveChartStream("BTCUSDT", Timeframe.M15)
            assertTrue("Initial WebSocket must open", firstOpenedLatch.await(3, TimeUnit.SECONDS))
            assertEquals(TrackingConnectionStatus.CONNECTED_WS, streamClient.connectionState.value)

            // Simulate sudden network drop
            currentListener.get()?.onFailure(mockableSocket, java.io.IOException("Simulated TCP reset"), null)
            assertEquals(TrackingConnectionStatus.RECONNECTING, streamClient.connectionState.value)
            assertTrue(streamClient.diagnostics.value.reconnectAttempts >= 1)
            assertTrue(streamClient.diagnostics.value.lastErrorMessage.orEmpty().contains("Simulated TCP reset"))

            // Auto-reconnect fires after 2s base backoff
            assertTrue("WebSocket must reconnect automatically", secondOpenedLatch.await(5, TimeUnit.SECONDS))
            assertEquals(TrackingConnectionStatus.CONNECTED_WS, streamClient.connectionState.value)
            assertEquals(0, streamClient.diagnostics.value.reconnectAttempts)
            assertNull(streamClient.diagnostics.value.lastErrorMessage)
            assertTrue(connectionCount.get() >= 2)
        } finally {
            streamClient.disconnect()
        }
    }

    // 8. Gateway failover (403/451 primary -> secondary), 429 exponential backoff + structured logs, and Spot fallback safety
    @Test
    fun test08_gatewayFailoverRateLimitRetryAndStrictSpotFallbackSafety() = runBlocking {
        val now = 1_700_000_000_000L
        val candles = buildClosedTrendCandles(110, Timeframe.M15, now, startPrice = 60_000.0, stepPerBar = 130.0)
        val rawKlines = toRawKlines(candles)
        val tickerDto = FuturesTicker24hDto(
            symbol = "BTCUSDT",
            priceChangePercent = "2.5",
            lastPrice = candles.last().close.toString(),
            highPrice = (candles.last().close * 1.02).toString(),
            lowPrice = "59000.0",
            volume = "100000.0",
            quoteVolume = "6000000000.0"
        )

        val primaryAttempts = AtomicInteger(0)
        val secondaryKlineAttempts = AtomicInteger(0)
        val recordedDelays = mutableListOf<Long>()

        val primary403Api = object : BinanceFuturesApi {
            override suspend fun getServerTime(): ServerTimeDto {
                primaryAttempts.incrementAndGet()
                throw httpException(403, "WAF blocked")
            }
            override suspend fun getKlines(symbol: String, interval: String, limit: Int, endTime: Long?): List<List<Any>> =
                throw httpException(403, "WAF blocked")
            override suspend fun getTicker24hr(symbol: String): FuturesTicker24hDto = throw httpException(403, "WAF blocked")
            override suspend fun getAllTickers24hr(): List<FuturesTicker24hDto> = throw httpException(403, "WAF blocked")
            override suspend fun getPremiumIndex(symbol: String): PremiumIndexDto = throw httpException(403, "WAF blocked")
            override suspend fun getAllPremiumIndices(): List<PremiumIndexDto> = throw httpException(403, "WAF blocked")
            override suspend fun getOpenInterest(symbol: String): OpenInterestDto = throw httpException(403, "WAF blocked")
            override suspend fun getExchangeInfo(): ExchangeInfoDto = throw httpException(403, "WAF blocked")
        }

        val secondaryFlakyThenHealthyApi = object : BinanceFuturesApi {
            override suspend fun getServerTime(): ServerTimeDto = ServerTimeDto(now)
            override suspend fun getKlines(symbol: String, interval: String, limit: Int, endTime: Long?): List<List<Any>> {
                val n = secondaryKlineAttempts.incrementAndGet()
                if (n == 1) throw httpException(429, "Too many requests", retryAfterSec = "1")
                return rawKlines
            }
            override suspend fun getTicker24hr(symbol: String): FuturesTicker24hDto = tickerDto
            override suspend fun getAllTickers24hr(): List<FuturesTicker24hDto> = listOf(tickerDto)
            override suspend fun getPremiumIndex(symbol: String): PremiumIndexDto =
                PremiumIndexDto("BTCUSDT", candles.last().close.toString(), candles.last().close.toString(), "0.00012", now + 3_600_000L)
            override suspend fun getAllPremiumIndices(): List<PremiumIndexDto> = listOf(getPremiumIndex("BTCUSDT"))
            override suspend fun getOpenInterest(symbol: String): OpenInterestDto = OpenInterestDto("BTCUSDT", "85000.0")
            override suspend fun getExchangeInfo(): ExchangeInfoDto =
                ExchangeInfoDto(listOf(ExchangeSymbolDto("BTCUSDT", "TRADING", "BTC", "USDT", "PERPETUAL")))
        }

        val mirrorApi = object : BinanceVisionMirrorApi {
            override suspend fun getServerTime(): ServerTimeDto = ServerTimeDto(now)
            override suspend fun getKlines(symbol: String, interval: String, limit: Int, endTime: Long?): List<List<Any>> = rawKlines
            override suspend fun getTicker24hr(symbol: String): FuturesTicker24hDto = tickerDto
            override suspend fun getAllTickers24hr(): List<FuturesTicker24hDto> = listOf(tickerDto)
            override suspend fun getExchangeInfo(): ExchangeInfoDto = ExchangeInfoDto(emptyList())
        }

        // Part A: Primary 403 -> Secondary 429 retry backoff -> Succeeds with BINANCE_FUTURES_FAILOVER
        val failoverRepo = FuturesRepository(
            futuresApi = primary403Api,
            mirrorApi = mirrorApi,
            localClockMillis = { now },
            secondaryFuturesApi = secondaryFlakyThenHealthyApi,
            retryDelayMillis = { ms -> recordedDelays += ms }
        )

        val failoverAnalysis = failoverRepo.analyzeSymbol("BTCUSDT", Timeframe.M15, BotConfig(analysisMode = AnalysisMode.HIGH_ACCURACY))
        assertFalse("Secondary Futures gateway must keep app in Futures mode", failoverRepo.isUsingSpotFallback())
        assertEquals(MarketFeedSource.BINANCE_FUTURES, failoverAnalysis.ticker.feedSource)
        assertEquals(FuturesDataOrigin.BINANCE_FUTURES_FAILOVER, failoverRepo.diagnostics.value.activeOrigin)
        assertTrue("429 Retry-After=1 must trigger backoff delay", recordedDelays.contains(1000L))

        val logs = failoverRepo.diagnostics.value.recentLogs
        assertTrue("Telemetry must capture primary 403", logs.any { it.httpStatusCode == 403 && it.dataSource == FuturesDataOrigin.BINANCE_FUTURES_PRIMARY && !it.succeeded })
        assertTrue("Telemetry must capture secondary 429", logs.any { it.httpStatusCode == 429 && it.dataSource == FuturesDataOrigin.BINANCE_FUTURES_FAILOVER && !it.succeeded })
        assertTrue("Telemetry must capture secondary 200 retry success", logs.any { it.httpStatusCode == 200 && it.dataSource == FuturesDataOrigin.BINANCE_FUTURES_FAILOVER && it.succeeded })

        // Part B: Both Futures gateways blocked with 451 -> Spot fallback activates and strictly disables execution trade plans
        val blockedBothRepo = FuturesRepository(
            futuresApi = primary403Api,
            mirrorApi = mirrorApi,
            localClockMillis = { now },
            secondaryFuturesApi = object : BinanceFuturesApi by primary403Api {
                override suspend fun getServerTime(): ServerTimeDto = throw httpException(451, "Unavailable For Legal Reasons")
                override suspend fun getKlines(symbol: String, interval: String, limit: Int, endTime: Long?): List<List<Any>> =
                    throw httpException(451, "Unavailable For Legal Reasons")
            }
        )
        val spotOnly = blockedBothRepo.analyzeSymbol("BTCUSDT", Timeframe.M15, BotConfig(analysisMode = AnalysisMode.HIGH_ACCURACY))
        assertTrue(blockedBothRepo.isUsingSpotFallback())
        assertEquals(MarketFeedSource.BINANCE_VISION_MIRROR, spotOnly.ticker.feedSource)
        assertNull(spotOnly.ticker.markPrice)
        assertNull(spotOnly.ticker.fundingRate)
        assertNull(spotOnly.ticker.openInterest)
        assertNull("Execution trade plan must be null in Spot fallback", spotOnly.tradePlan)
        assertEquals(SignalDirection.NEUTRAL, spotOnly.direction)
        assertNotNull(spotOnly.highAccuracy)
        assertTrue(spotOnly.highAccuracy!!.spotFallbackBlocked)
        assertEquals(HighAccuracyDecision.NO_TRADE, spotOnly.highAccuracy!!.decision)
        assertNull(spotOnly.highAccuracy!!.netTradePlan)
    }

    // 9. Automatic Futures recovery (probe & cooldown) + Cache isolation + Server time drift sync
    @Test
    fun test09_automaticFuturesRecoveryClearsSpotCacheAndSyncsClockSkew() = runBlocking {
        // Simulate local device clock skewed +10 minutes ahead of Binance server time!
        val realExchangeNow = 1_700_000_000_000L
        var localClockSkewed = realExchangeNow + 10 * 60_000L
        var futuresBlocked = true

        // Futures candles were built relative to REAL exchange time
        val futuresCandles = buildClosedTrendCandles(110, Timeframe.M15, realExchangeNow, startPrice = 70_000.0, stepPerBar = 140.0)
        // Distinct Spot candle close so we verify cache invalidation actually happens on recovery
        val spotCandles = buildClosedTrendCandles(110, Timeframe.M15, realExchangeNow, startPrice = 10_000.0, stepPerBar = 10.0)

        val spotRaw = toRawKlines(spotCandles)
        val futuresRaw = toRawKlines(futuresCandles)

        val fakeFuturesApi = object : BinanceFuturesApi {
            override suspend fun getServerTime(): ServerTimeDto =
                if (futuresBlocked) throw httpException(451, "Blocked") else ServerTimeDto(realExchangeNow)
            override suspend fun getKlines(symbol: String, interval: String, limit: Int, endTime: Long?): List<List<Any>> =
                if (futuresBlocked) throw httpException(451, "Blocked") else futuresRaw
            override suspend fun getTicker24hr(symbol: String): FuturesTicker24hDto =
                if (futuresBlocked) throw httpException(451, "Blocked") else FuturesTicker24hDto(
                    symbol, "2.2", futuresCandles.last().close.toString(), "90000.0", "68000.0", "50000.0", "3500000000.0"
                )
            override suspend fun getAllTickers24hr(): List<FuturesTicker24hDto> = listOf(getTicker24hr("BTCUSDT"))
            override suspend fun getPremiumIndex(symbol: String): PremiumIndexDto =
                if (futuresBlocked) throw httpException(451, "Blocked") else PremiumIndexDto(
                    symbol, futuresCandles.last().close.toString(), futuresCandles.last().close.toString(), "0.00015", realExchangeNow + 3_600_000L
                )
            override suspend fun getAllPremiumIndices(): List<PremiumIndexDto> = listOf(getPremiumIndex("BTCUSDT"))
            override suspend fun getOpenInterest(symbol: String): OpenInterestDto =
                if (futuresBlocked) throw httpException(451, "Blocked") else OpenInterestDto("BTCUSDT", "92000.0")
            override suspend fun getExchangeInfo(): ExchangeInfoDto = ExchangeInfoDto(emptyList())
        }

        val fakeMirrorApi = object : BinanceVisionMirrorApi {
            override suspend fun getServerTime(): ServerTimeDto = ServerTimeDto(realExchangeNow)
            override suspend fun getKlines(symbol: String, interval: String, limit: Int, endTime: Long?): List<List<Any>> = spotRaw
            override suspend fun getTicker24hr(symbol: String): FuturesTicker24hDto =
                FuturesTicker24hDto("BTCUSDT", "0.5", spotCandles.last().close.toString(), "12000.0", "9000.0", "1000.0", "10000000.0")
            override suspend fun getAllTickers24hr(): List<FuturesTicker24hDto> = listOf(getTicker24hr("BTCUSDT"))
            override suspend fun getExchangeInfo(): ExchangeInfoDto = ExchangeInfoDto(emptyList())
        }

        val repo = FuturesRepository(
            futuresApi = fakeFuturesApi,
            mirrorApi = fakeMirrorApi,
            localClockMillis = { localClockSkewed },
            mirrorRecoveryCooldownMillis = 60_000L
        )

        // Step 1: Futures blocked -> Spot fallback active
        val spotAnalysis = repo.analyzeSymbol("BTCUSDT", Timeframe.M15, BotConfig(analysisMode = AnalysisMode.HIGH_ACCURACY))
        assertTrue(repo.isUsingSpotFallback())
        assertEquals(MarketFeedSource.BINANCE_VISION_MIRROR, spotAnalysis.ticker.feedSource)
        assertTrue(spotAnalysis.ticker.lastPrice < 20_000.0)

        // Step 2: Futures restored BEFORE cooldown -> forceFuturesProbe = true immediately clears Spot cache and recovers
        futuresBlocked = false
        localClockSkewed += 5_000L
        val recoveredImmediate = repo.analyzeSymbol(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            config = BotConfig(analysisMode = AnalysisMode.HIGH_ACCURACY),
            forceFuturesProbe = true
        )
        assertFalse(repo.isUsingSpotFallback())
        assertEquals(MarketFeedSource.BINANCE_FUTURES, recoveredImmediate.ticker.feedSource)
        assertEquals(FuturesDataOrigin.BINANCE_FUTURES_PRIMARY, repo.diagnostics.value.activeOrigin)
        assertTrue("Recovered Futures analysis must flush Spot cache and use 70k+ Futures price", recoveredImmediate.ticker.lastPrice > 70_000.0)
        // Time offset must correct the +10m local clock skew cleanly
        val offset = repo.diagnostics.value.serverTimeOffsetMillis
        assertTrue("Expected negative offset ~ -605s, got $offset", offset in -615_000L..-595_000L)
        assertEquals(futuresCandles.last().closeTime, recoveredImmediate.confirmedClosedCandleTimeMillis)
    }

    // 10. Full Signal Engine integration on live Binance Futures feed
    @Test
    fun test10_signalEngineGeneratesFullFuturesAnalysisFromLiveFeed() = runBlocking {
        val repo = FuturesRepository()
        val analysis = repo.analyzeSymbol(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            config = BotConfig(analysisMode = AnalysisMode.HIGH_ACCURACY),
            includeMicrostructure = true,
            forceFuturesProbe = true
        )

        assertFalse("Live Futures feed must be active (not Spot fallback): ${repo.diagnostics.value.lastErrorMessage}", repo.isUsingSpotFallback())
        assertEquals(MarketFeedSource.BINANCE_FUTURES, analysis.ticker.feedSource)
        assertNull("No Spot fallback warning should be shown on live Futures feed", analysis.feedWarning)
        assertTrue("Live BTCUSDT price must be positive", analysis.ticker.lastPrice > 1000.0)
        assertNotNull("Mark price must be populated", analysis.ticker.markPrice)
        assertNotNull("Funding rate must be populated", analysis.ticker.fundingRate)
        assertNotNull("Open interest must be populated", analysis.ticker.openInterest)
        assertNotNull("Confirmed closed candle timestamp must be set", analysis.confirmedClosedCandleTimeMillis)
        assertNotNull("High Accuracy assessment must be generated", analysis.highAccuracy)
        assertFalse("High Accuracy spotFallbackBlocked must be false", analysis.highAccuracy!!.spotFallbackBlocked)
        assertTrue("Diagnostics must record successful Futures requests", repo.diagnostics.value.recentLogs.any { it.succeeded && it.dataSource != FuturesDataOrigin.BINANCE_VISION_MIRROR })
    }
}
