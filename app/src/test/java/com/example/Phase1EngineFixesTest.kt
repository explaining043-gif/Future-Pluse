package com.example

import com.example.analysis.HighAccuracySignalEngine
import com.example.analysis.MarketDataValidator
import com.example.analysis.RiskManagementEngine
import com.example.analysis.RsiDivergenceType
import com.example.analysis.TechnicalAnalyzer
import com.example.analysis.TradeTrackingEngine
import com.example.data.BinanceFuturesApi
import com.example.data.BinanceVisionMirrorApi
import com.example.data.ExchangeInfoDto
import com.example.data.FuturesRepository
import com.example.data.FuturesTicker24hDto
import com.example.data.OpenInterestDto
import com.example.data.PremiumIndexDto
import com.example.data.ServerTimeDto
import com.example.model.AlertPreferences
import com.example.model.AlertTriggerCondition
import com.example.model.AnalysisMode
import com.example.model.BotConfig
import com.example.model.CalibrationBucket
import com.example.model.Candle
import com.example.model.HighAccuracyDecision
import com.example.model.MarketFeedSource
import com.example.model.MtfProfile
import com.example.model.SignalAlertRule
import com.example.model.SignalDirection
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import com.example.notifications.SignalAlertEngine
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

class Phase1EngineFixesTest {

    private fun buildTrendCandles(
        count: Int,
        timeframe: Timeframe,
        nowMillis: Long,
        startPrice: Double,
        stepPerBar: Double,
        includeOpenTrailingCandle: Boolean = false
    ): List<Candle> {
        val tfMs = timeframe.durationMillis
        val closedCount = if (includeOpenTrailingCandle) count - 1 else count
        val firstOpen = nowMillis - closedCount * tfMs - 20_000L
        var price = startPrice
        val list = mutableListOf<Candle>()
        for (i in 0 until closedCount) {
            val openTime = firstOpen + i * tfMs
            val open = price
            val wave = when {
                i == closedCount - 1 -> stepPerBar * 1.5
                i % 3 == 2 -> -stepPerBar * 0.95
                else -> stepPerBar * 1.0
            }
            val close = (open + wave).coerceAtLeast(1.0)
            val high = maxOf(open, close) * 1.0035
            val low = minOf(open, close) * 0.9965
            val vol = if (i == closedCount - 1) 4500.0 else 1800.0
            list += Candle(
                openTime = openTime,
                open = open,
                high = high,
                low = low,
                close = close,
                volume = vol,
                closeTime = openTime + tfMs - 1L,
                quoteVolume = vol * close,
                trades = 350L
            )
            price = close
        }
        if (includeOpenTrailingCandle) {
            val openTime = firstOpen + closedCount * tfMs
            // Dramatic opposing spike on an unclosed candle whose closeTime > nowMillis
            val spikeClose = (price * 0.72).coerceAtLeast(1.0)
            list += Candle(
                openTime = openTime,
                open = price,
                high = price * 1.01,
                low = spikeClose * 0.98,
                close = spikeClose,
                volume = 95_000.0,
                closeTime = nowMillis + tfMs / 2L,
                quoteVolume = 95_000.0 * spikeClose,
                trades = 1200L
            )
        }
        return list
    }

    private fun buildIntradayBreakoutCandles(
        timeframe: Timeframe,
        nowMillis: Long,
        count: Int = 120
    ): List<Candle> {
        val tfMs = timeframe.durationMillis
        val firstOpen = nowMillis - count * tfMs - 20_000L
        val candles = mutableListOf<Candle>()
        var price = 50_000.0

        for (i in 0..(count - 23)) {
            val openTime = firstOpen + i * tfMs
            val open = price
            val pct = if (i % 2 == 0) 0.0030 else -0.0022
            val close = open * (1.0 + pct)
            val high = maxOf(open, close) * 1.0045
            val low = minOf(open, close) * 0.9955
            price = close
            candles += Candle(openTime, open, high, low, close, 1800.0, openTime + tfMs - 1L, 1800.0 * close, 350L)
        }

        val pushMoves = listOf(0.002, 0.003, -0.0015, 0.003, 0.0035, -0.0015, 0.003, 0.003, 0.004)
        for (pct in pushMoves) {
            val i = candles.size
            val openTime = firstOpen + i * tfMs
            val open = price
            val close = open * (1.0 + pct)
            val high = if (pct == 0.004) close * 1.002 else maxOf(open, close) * 1.0015
            val low = minOf(open, close) * 0.996
            price = close
            candles += Candle(openTime, open, high, low, close, 2000.0, openTime + tfMs - 1L, 2000.0 * close, 380L)
        }
        val pivotResistance = candles.last().high

        val pullMoves = listOf(-0.0035, -0.0035, 0.0012, -0.0030, -0.0025, 0.0015, -0.0020, 0.0010)
        for (pct in pullMoves) {
            val i = candles.size
            val openTime = firstOpen + i * tfMs
            val open = price
            val close = open * (1.0 + pct)
            price = close
            candles += Candle(openTime, open, maxOf(open, close) * 1.002, minOf(open, close) * 0.996, close, 1600.0, openTime + tfMs - 1L, 1600.0 * close, 300L)
        }

        val accelMoves = listOf(0.0025, -0.0018, 0.0032, 0.0036)
        for (pct in accelMoves) {
            val i = candles.size
            val openTime = firstOpen + i * tfMs
            val open = price
            val close = (open * (1.0 + pct)).coerceAtMost(pivotResistance * 0.998)
            val high = maxOf(open, close).coerceAtMost(pivotResistance * 0.999)
            price = close
            candles += Candle(openTime, open, high, minOf(open, close) * 0.997, close, 2100.0, openTime + tfMs - 1L, 2100.0 * close, 360L)
        }

        val openLast = price
        val closeLast = pivotResistance * 1.0016
        val openTimeLast = firstOpen + candles.size * tfMs
        candles += Candle(
            openTime = openTimeLast,
            open = openLast,
            high = closeLast * 1.0015,
            low = openLast * 0.9985,
            close = closeLast,
            volume = 5500.0,
            closeTime = openTimeLast + tfMs - 1L,
            quoteVolume = 5500.0 * closeLast,
            trades = 800L
        )
        return candles
    }

    private fun makeTicker(
        symbol: String,
        lastPrice: Double,
        feedSource: MarketFeedSource = MarketFeedSource.BINANCE_FUTURES
    ) = TickerSnapshot(
        symbol = symbol,
        lastPrice = lastPrice,
        priceChangePercent24h = 2.4,
        high24h = lastPrice * 1.02,
        low24h = lastPrice * 0.97,
        volume24h = 100_000.0,
        quoteVolume24h = 4_000_000_000.0,
        markPrice = if (feedSource == MarketFeedSource.BINANCE_FUTURES) lastPrice else null,
        fundingRate = if (feedSource == MarketFeedSource.BINANCE_FUTURES) 0.0001 else null,
        nextFundingTime = null,
        openInterest = if (feedSource == MarketFeedSource.BINANCE_FUTURES) 80_000.0 else null,
        feedSource = feedSource
    )

    private fun buildFromCloses(closes: List<Double>, tf: Timeframe = Timeframe.M15, now: Long = 1_700_000_000_000L): List<Candle> {
        val tfMs = tf.durationMillis
        val start = now - closes.size * tfMs - 20_000L
        return closes.mapIndexed { idx, close ->
            val open = if (idx == 0) close else closes[idx - 1]
            val openTime = start + idx * tfMs
            Candle(
                openTime = openTime,
                open = open,
                high = maxOf(open, close) * 1.002,
                low = minOf(open, close) * 0.998,
                close = close,
                volume = 2000.0,
                closeTime = openTime + tfMs - 1L,
                quoteVolume = 2000.0 * close,
                trades = 250L
            )
        }
    }

    // 1. Closed candle confirmation & live tick isolation
    @Test
    fun test01_closedCandleConfirmationIsolatesSignalsFromLiveTickerTicks() {
        val now = 1_700_000_000_000L
        val candles = buildTrendCandles(100, Timeframe.M15, now, startPrice = 50_000.0, stepPerBar = 140.0)
        val closedClose = candles.last().close

        val a1 = TechnicalAnalyzer.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            ticker = makeTicker("BTCUSDT", lastPrice = closedClose * 1.06),
            candles = candles,
            config = BotConfig(),
            nowMillis = now
        )
        val a2 = TechnicalAnalyzer.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            ticker = makeTicker("BTCUSDT", lastPrice = closedClose * 0.94),
            candles = candles,
            config = BotConfig(),
            nowMillis = now
        )

        assertEquals(candles.last().closeTime, a1.confirmedClosedCandleTimeMillis)
        assertEquals(a1.direction, a2.direction)
        assertEquals(a1.confluenceScore, a2.confluenceScore)
        assertEquals(a1.confidencePct, a2.confidencePct)
        assertEquals(a1.tradePlan, a2.tradePlan)
        assertEquals(closedClose, a1.tradePlan!!.entryPrice, 1e-6)
        assertNotEquals(a1.ticker.lastPrice, a2.ticker.lastPrice, 1e-3)
    }

    // 2. Open candle exclusion
    @Test
    fun test02_openCandleIsExcludedFromBothAnalyzers() {
        val now = 1_700_000_000_000L
        val withOpen = buildTrendCandles(
            count = 101,
            timeframe = Timeframe.M15,
            nowMillis = now,
            startPrice = 50_000.0,
            stepPerBar = 140.0,
            includeOpenTrailingCandle = true
        )
        val closedOnly = withOpen.dropLast(1)

        val resWithOpen = TechnicalAnalyzer.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            ticker = makeTicker("BTCUSDT", withOpen.last().close),
            candles = withOpen,
            config = BotConfig(),
            nowMillis = now
        )
        val resClosedOnly = TechnicalAnalyzer.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            ticker = makeTicker("BTCUSDT", withOpen.last().close),
            candles = closedOnly,
            config = BotConfig(),
            nowMillis = now
        )

        assertTrue(resWithOpen.droppedUnclosedCandle)
        assertFalse(resClosedOnly.droppedUnclosedCandle)
        assertEquals(closedOnly.size, resWithOpen.candles.size)
        assertEquals(closedOnly.last().closeTime, resWithOpen.confirmedClosedCandleTimeMillis)
        assertEquals(resClosedOnly.confluenceScore, resWithOpen.confluenceScore)
        assertEquals(resClosedOnly.direction, resWithOpen.direction)
        assertEquals(resClosedOnly.tradePlan, resWithOpen.tradePlan)

        val validation = MarketDataValidator.validate(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            rawCandles = withOpen,
            feedSource = MarketFeedSource.BINANCE_FUTURES,
            nowMillis = now
        )
        assertTrue(validation.isValid)
        assertTrue(validation.droppedUnclosedCandle)
        assertEquals(closedOnly.size, validation.closedCandles.size)
        assertEquals(closedOnly.last().closeTime, validation.latestClosedCandleTimeMillis)
    }

    // 3. Multi-timeframe confirmation (1H -> 15M -> 5M + optional 1M)
    @Test
    fun test03_intradayMtfConfirmationRequiresAlignedStackAndOptional1mTiming() {
        val now = 1_700_000_000_000L
        val h1Bull = buildTrendCandles(90, Timeframe.H1, now, startPrice = 44_000.0, stepPerBar = 110.0)
        val m15Bull = buildTrendCandles(90, Timeframe.M15, now, startPrice = 50_000.0, stepPerBar = 60.0)
        val m5Entry = buildIntradayBreakoutCandles(Timeframe.M5, now, count = 120)
        val m1Bear = buildTrendCandles(90, Timeframe.M1, now, startPrice = 56_000.0, stepPerBar = -45.0)
        val m1Bull = buildTrendCandles(90, Timeframe.M1, now, startPrice = 54_000.0, stepPerBar = 25.0)
        val h1Bear = buildTrendCandles(90, Timeframe.H1, now, startPrice = 65_000.0, stepPerBar = -150.0)

        val alignedEval = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M5,
            candlesByTimeframe = mapOf(
                Timeframe.H1 to h1Bull,
                Timeframe.M15 to m15Bull,
                Timeframe.M5 to m5Entry
            ),
            ticker = makeTicker("BTCUSDT", m5Entry.last().close),
            config = BotConfig(
                timeframe = Timeframe.M5,
                mtfProfile = MtfProfile.INTRADAY_5M,
                highAccuracyScoreThreshold = 75,
                minNetRiskRewardRatio = 1.5
            ),
            nowMillis = now
        )
        assertEquals(HighAccuracyDecision.CONFIRMED_LONG, alignedEval.decision)
        assertTrue(alignedEval.mtfStatuses.containsKey(Timeframe.H1))
        assertTrue(alignedEval.mtfStatuses.containsKey(Timeframe.M15))
        assertTrue(alignedEval.mtfStatuses.containsKey(Timeframe.M5))

        // Conflicting 1H trend blocks confirmation even with low threshold
        val conflicting1hEval = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M5,
            candlesByTimeframe = mapOf(
                Timeframe.H1 to h1Bear,
                Timeframe.M15 to m15Bull,
                Timeframe.M5 to m5Entry
            ),
            ticker = makeTicker("BTCUSDT", m5Entry.last().close),
            config = BotConfig(
                timeframe = Timeframe.M5,
                mtfProfile = MtfProfile.INTRADAY_5M,
                highAccuracyScoreThreshold = 45
            ),
            nowMillis = now
        )
        assertEquals(HighAccuracyDecision.NO_TRADE, conflicting1hEval.decision)
        assertNull(conflicting1hEval.netTradePlan)

        // Optional 1M timing enabled: opposing 1M blocks, aligned 1M allows
        val blockedBy1m = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M5,
            candlesByTimeframe = mapOf(
                Timeframe.H1 to h1Bull,
                Timeframe.M15 to m15Bull,
                Timeframe.M5 to m5Entry,
                Timeframe.M1 to m1Bear
            ),
            ticker = makeTicker("BTCUSDT", m5Entry.last().close),
            config = BotConfig(
                timeframe = Timeframe.M5,
                mtfProfile = MtfProfile.INTRADAY_5M,
                mtfOptionalTimingEnabled = true,
                highAccuracyScoreThreshold = 75,
                minNetRiskRewardRatio = 1.5
            ),
            nowMillis = now
        )
        assertEquals(HighAccuracyDecision.NO_TRADE, blockedBy1m.decision)

        val alignedWith1m = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M5,
            candlesByTimeframe = mapOf(
                Timeframe.H1 to h1Bull,
                Timeframe.M15 to m15Bull,
                Timeframe.M5 to m5Entry,
                Timeframe.M1 to m1Bull
            ),
            ticker = makeTicker("BTCUSDT", m5Entry.last().close),
            config = BotConfig(
                timeframe = Timeframe.M5,
                mtfProfile = MtfProfile.INTRADAY_5M,
                mtfOptionalTimingEnabled = true,
                highAccuracyScoreThreshold = 75,
                minNetRiskRewardRatio = 1.5
            ),
            nowMillis = now
        )
        assertEquals(HighAccuracyDecision.CONFIRMED_LONG, alignedWith1m.decision)
    }

    // 4. NEUTRAL signal returns NO TRADE (null TradePlan)
    @Test
    fun test04_neutralSignalReturnsNullTradePlanAndCannotDraftTrackedTrade() {
        val now = 1_700_000_000_000L
        // Balanced wide chop ending with mixed EMAs & RSI ~ 50 -> strictly NEUTRAL (-17..+17)
        val closes = List(86) { idx ->
            50_000.0 + if (idx % 2 == 0) 750.0 else -750.0
        } + listOf(49_900.0, 50_150.0, 50_020.0, 50_030.0)
        val flatCandles = buildFromCloses(closes, Timeframe.M15, now)
        val analysis = TechnicalAnalyzer.analyze(
            symbol = "ETHUSDT",
            timeframe = Timeframe.M15,
            ticker = makeTicker("ETHUSDT", flatCandles.last().close),
            candles = flatCandles,
            config = BotConfig(),
            nowMillis = now
        )

        assertEquals(SignalDirection.NEUTRAL, analysis.direction)
        assertNull(analysis.tradePlan)
        assertNull(TradeTrackingEngine.createDraftFromStandard(analysis, null, BotConfig()))
    }

    // 5. Bullish RSI divergence (non-overlapping swing pivots)
    @Test
    fun test05_bullishSwingRsiDivergenceDetectedWithNonOverlappingPivots() {
        val closes = mutableListOf<Double>()
        // Warmup downtrend so RSI drops low on Swing Low 1
        var p = 120.0
        repeat(20) {
            p -= 0.4
            closes += p
        }
        // Sharp drop into Swing Low 1 (~102)
        listOf(110.0, 107.0, 104.5, 103.0, 102.0, 103.5, 105.5, 107.5, 109.0, 110.5).forEach { closes += it }
        // Mid rally & cool-off back down to deeper price Low 2 (~98.5) with gentler slope so RSI stays higher
        listOf(
            111.5, 110.8, 110.0, 109.2, 108.4, 107.6, 106.8, 106.0, 105.0,
            104.0, 103.0, 102.0, 101.2, 100.4, 99.6, 98.8, 98.5,
            99.4, 100.6, 101.8, 103.0, 104.2
        ).forEach { closes += it }

        val candles = buildFromCloses(closes)
        val rsi = TechnicalAnalyzer.computeRsi(closes, 14)
        val atr = TechnicalAnalyzer.computeAtr(candles, 14)
        val div = TechnicalAnalyzer.detectSwingRsiDivergence(candles, rsi, atr)

        assertEquals(RsiDivergenceType.BULLISH, div)
    }

    // 6. Bearish RSI divergence (non-overlapping swing pivots)
    @Test
    fun test06_bearishSwingRsiDivergenceDetectedWithNonOverlappingPivots() {
        val closes = mutableListOf<Double>()
        // Warmup uptrend
        var p = 80.0
        repeat(20) {
            p += 0.4
            closes += p
        }
        // Sharp surge into Swing High 1 (~104)
        listOf(90.0, 94.0, 98.0, 101.5, 104.0, 101.5, 99.5, 97.5, 96.0, 95.0).forEach { closes += it }
        // Measured grind upward to higher Swing High 2 (~107.5) with weaker momentum -> lower RSI
        listOf(
            96.0, 97.0, 98.0, 99.0, 100.0, 101.0, 102.0, 103.0, 104.0,
            104.8, 105.5, 106.1, 106.6, 107.0, 107.3, 107.5,
            106.4, 105.2, 104.0, 103.0, 102.0
        ).forEach { closes += it }

        val candles = buildFromCloses(closes)
        val rsi = TechnicalAnalyzer.computeRsi(closes, 14)
        val atr = TechnicalAnalyzer.computeAtr(candles, 14)
        val div = TechnicalAnalyzer.detectSwingRsiDivergence(candles, rsi, atr)

        assertEquals(RsiDivergenceType.BEARISH, div)
    }

    // 7. Divergence suppression edge cases (short history & micro noise)
    @Test
    fun test07_divergenceSuppressesShortHistoryAndNoise() {
        val shortCloses = List(35) { 100.0 + (it % 5) }
        val shortCandles = buildFromCloses(shortCloses)
        val shortRsi = TechnicalAnalyzer.computeRsi(shortCloses, 14)
        val shortAtr = TechnicalAnalyzer.computeAtr(shortCandles, 14)
        assertEquals(RsiDivergenceType.NONE, TechnicalAnalyzer.detectSwingRsiDivergence(shortCandles, shortRsi, shortAtr))

        // Tiny < 0.1% oscillation over 60 bars -> never triggers spurious divergence
        val noisyCloses = List(60) { idx -> 100.0 + if (idx % 6 == 0) -0.04 else 0.03 }
        val noisyCandles = buildFromCloses(noisyCloses)
        val noisyRsi = TechnicalAnalyzer.computeRsi(noisyCloses, 14)
        val noisyAtr = TechnicalAnalyzer.computeAtr(noisyCandles, 14)
        assertEquals(RsiDivergenceType.NONE, TechnicalAnalyzer.detectSwingRsiDivergence(noisyCandles, noisyRsi, noisyAtr))
    }

    // 8. Dynamic LONG risk/reward calculation & invalid geometry rejection
    @Test
    fun test08_dynamicLongRiskRewardAccountsForFrictionAndRejectsInvalidGeometry() {
        val now = 1_700_000_000_000L
        val candles = buildTrendCandles(110, Timeframe.M15, now, startPrice = 50_000.0, stepPerBar = 140.0)
        val ticker = makeTicker("BTCUSDT", candles.last().close)

        val lowFee = TechnicalAnalyzer.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            ticker = ticker,
            candles = candles,
            config = BotConfig(takerFeeRatePct = 0.02, slippagePct = 0.01, estimatedFundingCostPct = 0.0),
            nowMillis = now
        )
        val highFee = TechnicalAnalyzer.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            ticker = ticker,
            candles = candles,
            config = BotConfig(takerFeeRatePct = 0.20, slippagePct = 0.20, estimatedFundingCostPct = 0.08),
            nowMillis = now
        )

        val planLow = lowFee.tradePlan!!
        val planHigh = highFee.tradePlan!!
        assertTrue(planLow.riskRewardRatio < planLow.grossRiskRewardRatio)
        assertTrue(planHigh.riskRewardRatio < planLow.riskRewardRatio)

        // Geometric validation rejects SL >= entry and absurd friction
        assertFalse(
            RiskManagementEngine.validateGeometricLevels(
                isShort = false,
                entryPrice = 100.0,
                stopLoss = 100.5,
                tp1 = 102.0,
                tp2 = 104.0,
                tp3 = 106.0
            )
        )
        val wipedOut = RiskManagementEngine.calculateFrictionMetrics(
            isShort = false,
            entryPrice = 100.0,
            stopLoss = 99.9,
            tp1 = 100.12,
            tp2 = 100.15,
            tp3 = 100.30,
            fundingRate = 0.0005,
            config = BotConfig(takerFeeRatePct = 0.10, slippagePct = 0.05, estimatedFundingCostPct = 0.05)
        )
        assertNull(wipedOut)
    }

    // 9. Dynamic SHORT risk/reward calculation & strict SHORT geometry enforcement
    @Test
    fun test09_dynamicShortRiskRewardEnforcesValidGeometryWithoutClamping() {
        val validShort = RiskManagementEngine.buildNetTradePlan(
            decision = HighAccuracyDecision.CONFIRMED_SHORT,
            entryPrice = 100.0,
            atr = 1.2,
            supports = emptyList(),
            resistances = emptyList(),
            fundingRate = -0.0002,
            config = BotConfig(takerFeeRatePct = 0.05, slippagePct = 0.03)
        )
        assertNotNull(validShort)
        validShort!!
        assertTrue(validShort.stopLoss > validShort.entryPrice)
        assertTrue(validShort.takeProfit1 < validShort.entryPrice)
        assertTrue(validShort.takeProfit2 < validShort.takeProfit1)
        assertTrue(validShort.takeProfit3 < validShort.takeProfit2)
        assertTrue(validShort.takeProfit3 > 0.0)
        assertTrue(validShort.netRiskRewardTp2 < validShort.grossRiskRewardTp2)

        // Huge ATR causing TP targets to fall <= 0 must reject with null (not clamp TP1=TP2=TP3 or violate order)
        val invalidShort = RiskManagementEngine.buildNetTradePlan(
            decision = HighAccuracyDecision.CONFIRMED_SHORT,
            entryPrice = 100.0,
            atr = 80.0,
            supports = emptyList(),
            resistances = emptyList(),
            fundingRate = 0.0,
            config = BotConfig()
        )
        assertNull(invalidShort)
    }

    // 10. Custom alert timeframe matching, missing-TF diagnostics & Spot fallback blocking
    @Test
    fun test10_alertEngineReportsMissingTimeframeDiagnosticsAndBlocksSpotFallbackFuturesAlerts() {
        val now = 1_700_000_000_000L
        val m15Candles = buildTrendCandles(110, Timeframe.M15, now, startPrice = 50_000.0, stepPerBar = 140.0)
        val m15Futures = TechnicalAnalyzer.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            ticker = makeTicker("BTCUSDT", m15Candles.last().close, MarketFeedSource.BINANCE_FUTURES),
            candles = m15Candles,
            config = BotConfig(),
            nowMillis = now
        )
        val m15Spot = m15Futures.copy(
            ticker = makeTicker("BTCUSDT", m15Candles.last().close, MarketFeedSource.BINANCE_VISION_MIRROR)
        )

        val h1Rule = SignalAlertRule(
            id = "rule_h1",
            symbol = "BTCUSDT",
            timeframeCode = Timeframe.H1.code,
            conditionName = AlertTriggerCondition.STRONG_LONG.name,
            minConfidencePct = 40
        )
        val m15Rule = SignalAlertRule(
            id = "rule_m15",
            symbol = "BTCUSDT",
            timeframeCode = Timeframe.M15.code,
            conditionName = AlertTriggerCondition.ANY_DIRECTIONAL.name,
            minConfidencePct = 40
        )

        val missingOutcome = SignalAlertEngine.evaluateAnalysesDetailed(
            analyses = listOf(m15Futures),
            rules = listOf(h1Rule),
            alertPrefs = AlertPreferences(notificationsEnabled = true, autoWatchlistAlerts = false),
            botConfig = BotConfig(),
            lastFiredMap = emptyMap(),
            nowMillis = now
        )
        assertTrue(missingOutcome.triggered.isEmpty())
        assertEquals(1, missingOutcome.missingDataReports.size)
        assertEquals("1h", missingOutcome.missingDataReports.first().timeframeCode)

        val spotOutcome = SignalAlertEngine.evaluateAnalysesDetailed(
            analyses = listOf(m15Spot),
            rules = listOf(m15Rule),
            alertPrefs = AlertPreferences(notificationsEnabled = true, autoWatchlistAlerts = true),
            botConfig = BotConfig(watchlist = listOf("BTCUSDT")),
            lastFiredMap = emptyMap(),
            nowMillis = now
        )
        assertTrue("Spot fallback must block Futures alerts", spotOutcome.triggered.isEmpty())
        assertTrue(spotOutcome.missingDataReports.any { it.reason.contains("Spot mirror fallback", ignoreCase = true) })
    }

    // 11. Spot fallback safety & automatic Futures cooldown recovery in FuturesRepository
    @Test
    fun test11_spotFallbackBlocksSignalsAndRecoversToFuturesAfterCooldown() = runBlocking {
        val baseNow = 1_700_000_000_000L
        var fakeClock = baseNow
        var blockFutures = true

        val closedFuturesCandles = buildTrendCandles(110, Timeframe.M15, baseNow, startPrice = 50_000.0, stepPerBar = 140.0)
        val rawKlines: List<List<Any>> = closedFuturesCandles.map { c ->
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
        val tickerDto = FuturesTicker24hDto(
            symbol = "BTCUSDT",
            priceChangePercent = "3.1",
            lastPrice = closedFuturesCandles.last().close.toString(),
            highPrice = (closedFuturesCandles.last().close * 1.02).toString(),
            lowPrice = "49500.0",
            volume = "120000.0",
            quoteVolume = "6000000000.0"
        )

        val fakeFuturesApi = object : BinanceFuturesApi {
            private fun http451(): HttpException = HttpException(
                Response.error<Any>(451, "Geo-blocked".toResponseBody("text/plain".toMediaType()))
            )

            override suspend fun getServerTime(): ServerTimeDto =
                if (blockFutures) throw http451() else ServerTimeDto(fakeClock - 5_000L)

            override suspend fun getKlines(symbol: String, interval: String, limit: Int, endTime: Long?): List<List<Any>> =
                if (blockFutures) throw http451() else rawKlines

            override suspend fun getTicker24hr(symbol: String): FuturesTicker24hDto =
                if (blockFutures) throw http451() else tickerDto

            override suspend fun getAllTickers24hr(): List<FuturesTicker24hDto> =
                if (blockFutures) throw http451() else listOf(tickerDto)

            override suspend fun getPremiumIndex(symbol: String): PremiumIndexDto =
                if (blockFutures) throw http451() else PremiumIndexDto(
                    symbol = symbol,
                    markPrice = closedFuturesCandles.last().close.toString(),
                    indexPrice = closedFuturesCandles.last().close.toString(),
                    lastFundingRate = "0.0001",
                    nextFundingTime = fakeClock + 3_600_000L
                )

            override suspend fun getAllPremiumIndices(): List<PremiumIndexDto> =
                if (blockFutures) throw http451() else listOf(getPremiumIndex("BTCUSDT"))

            override suspend fun getOpenInterest(symbol: String): OpenInterestDto =
                if (blockFutures) throw http451() else OpenInterestDto("BTCUSDT", "90000.0")

            override suspend fun getExchangeInfo(): ExchangeInfoDto = ExchangeInfoDto(emptyList())
        }

        val fakeMirrorApi = object : BinanceVisionMirrorApi {
            override suspend fun getServerTime(): ServerTimeDto = ServerTimeDto(fakeClock - 5_000L)
            override suspend fun getKlines(symbol: String, interval: String, limit: Int, endTime: Long?): List<List<Any>> = rawKlines
            override suspend fun getTicker24hr(symbol: String): FuturesTicker24hDto = tickerDto
            override suspend fun getAllTickers24hr(): List<FuturesTicker24hDto> = listOf(tickerDto)
            override suspend fun getExchangeInfo(): ExchangeInfoDto = ExchangeInfoDto(emptyList())
        }

        val repo = FuturesRepository(
            futuresApi = fakeFuturesApi,
            mirrorApi = fakeMirrorApi,
            localClockMillis = { fakeClock },
            mirrorRecoveryCooldownMillis = 60_000L
        )

        // Futures HTTP 451 -> drops into Spot fallback safely
        val spotResult = repo.analyzeSymbol("BTCUSDT", Timeframe.M15, BotConfig(analysisMode = AnalysisMode.STANDARD))
        assertTrue(repo.isUsingSpotFallback())
        assertEquals(MarketFeedSource.BINANCE_VISION_MIRROR, spotResult.ticker.feedSource)
        assertEquals(SignalDirection.NEUTRAL, spotResult.direction)
        assertNull(spotResult.tradePlan)
        assertNotNull(spotResult.feedWarning)

        // Futures unblocked, advance clock past 60s cooldown -> recovers back to BINANCE_FUTURES + syncs server time
        blockFutures = false
        fakeClock += 65_000L
        val recovered = repo.analyzeSymbol("BTCUSDT", Timeframe.M15, BotConfig(analysisMode = AnalysisMode.STANDARD))
        assertFalse(repo.isUsingSpotFallback())
        assertEquals(MarketFeedSource.BINANCE_FUTURES, recovered.ticker.feedSource)
        assertNull(recovered.feedWarning)
        assertNotNull(recovered.tradePlan)
        assertTrue(recovered.direction == SignalDirection.LONG || recovered.direction == SignalDirection.STRONG_LONG)
    }

    // 12. Corrupted/stale data rejection + Score vs Confidence vs OOS Calibration separation
    @Test
    fun test12_corruptedDataRejectionAndCalibrationThresholdSeparation() {
        val now = 1_700_000_000_000L
        val staleCandles = buildTrendCandles(60, Timeframe.M15, now - 48 * 3_600_000L, startPrice = 50_000.0, stepPerBar = 100.0)
        val staleValidation = MarketDataValidator.validate(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            rawCandles = staleCandles,
            feedSource = MarketFeedSource.BINANCE_FUTURES,
            nowMillis = now
        )
        assertFalse(staleValidation.isValid)
        assertTrue(staleValidation.issues.any { it.contains("stale", ignoreCase = true) })

        val badTimestamps = listOf(
            Candle(1000L, 100.0, 101.0, 99.0, 100.5, 10.0, closeTime = 500L, quoteVolume = 1005.0, trades = 10L)
        )
        val malformedValidation = MarketDataValidator.validate("BTCUSDT", Timeframe.M15, badTimestamps, MarketFeedSource.BINANCE_FUTURES, now)
        assertFalse(malformedValidation.isValid)

        // Score vs Confidence vs OOS calibration (< 10 samples => null, >= 10 samples => calibrated estimate)
        val freshCandles = buildTrendCandles(110, Timeframe.M15, now, startPrice = 50_000.0, stepPerBar = 140.0)
        val smallSampleBuckets = listOf(
            CalibrationBucket(minScore = 0, maxScore = 100, totalTrades = 7, wins = 5, calibratedProbabilityPct = 71)
        )
        val sufficientSampleBuckets = listOf(
            CalibrationBucket(minScore = 0, maxScore = 100, totalTrades = 24, wins = 15, calibratedProbabilityPct = 62)
        )

        val uncalibrated = TechnicalAnalyzer.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            ticker = makeTicker("BTCUSDT", freshCandles.last().close),
            candles = freshCandles,
            config = BotConfig(),
            nowMillis = now,
            calibrationBuckets = smallSampleBuckets
        )
        assertNull(uncalibrated.calibratedWinProbabilityPct)
        assertTrue(uncalibrated.calibrationStatus.contains("Uncalibrated", ignoreCase = true))
        assertTrue(uncalibrated.confidencePct in 10..86)

        val calibrated = TechnicalAnalyzer.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            ticker = makeTicker("BTCUSDT", freshCandles.last().close),
            candles = freshCandles,
            config = BotConfig(),
            nowMillis = now,
            calibrationBuckets = sufficientSampleBuckets
        )
        assertEquals(62, calibrated.calibratedWinProbabilityPct)
        assertEquals(24, calibrated.calibrationSampleCount)
    }
}
