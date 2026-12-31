package com.example

import com.example.analysis.HighAccuracySignalEngine
import com.example.analysis.TechnicalAnalyzer
import com.example.engine.AndroidEngineRouter
import com.example.engine.EngineActivationStatus
import com.example.engine.EngineCloudTransport
import com.example.engine.EngineConfigurationRepository
import com.example.engine.EngineConstants
import com.example.engine.EngineId
import com.example.engine.EngineSelectionLocalStore
import com.example.engine.EngineSelectionManager
import com.example.engine.EngineSwitchResult
import com.example.engine.VerifiedEngineSelection
import com.example.model.BotConfig
import com.example.model.CalibrationBucket
import com.example.model.Candle
import com.example.model.FinalSignalOutcome
import com.example.model.HighAccuracyDecision
import com.example.model.HighAccuracySignalState
import com.example.model.MarketFeedSource
import com.example.model.SignalDirection
import com.example.model.SignalQuality
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import com.example.orion.OrionConfidenceLevel
import com.example.orion.OrionDecisionUi
import com.example.orion.OrionStatus
import com.example.triton.TritonConfiguration
import com.example.triton.TritonDirection
import com.example.triton.TritonEngine
import com.example.triton.TritonExchange
import com.example.triton.TritonPerformanceTracker
import com.example.triton.TritonSignalStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TritonEngineAndIsolationTest {

    private class InMemoryStore(
        var value: VerifiedEngineSelection = VerifiedEngineSelection()
    ) : EngineSelectionLocalStore {
        override fun load(): VerifiedEngineSelection = value
        override fun save(selection: VerifiedEngineSelection) {
            value = selection
        }
    }

    private class FakeTransport(
        var auth: Boolean = true
    ) : EngineCloudTransport {
        override suspend fun hasAuthenticatedSession(): Boolean = auth
        override suspend fun fetchServerSelection(): Result<VerifiedEngineSelection> =
            Result.success(VerifiedEngineSelection(cloudVerified = true))

        override suspend fun submitEngineSwitch(
            targetEngine: EngineId,
            expectedRevision: Long?,
            explicitUserApproval: Boolean
        ): Result<VerifiedEngineSelection> = Result.success(
            VerifiedEngineSelection(
                userId = "u1",
                activeEngineId = targetEngine,
                engineVersion = EngineConstants.defaultEngineVersion(targetEngine),
                configurationVersion = EngineConstants.defaultConfigVersion(targetEngine),
                selectionRevision = (expectedRevision ?: 1L) + 1L,
                activationStatus = EngineActivationStatus.ACTIVE,
                orionProductionApproved = targetEngine == EngineId.ORION,
                tritonProductionApproved = targetEngine == EngineId.TRITON,
                cloudVerified = true
            )
        )

        override suspend fun updateShadowMode(enabled: Boolean): Result<VerifiedEngineSelection> =
            Result.success(VerifiedEngineSelection(orionShadowModeEnabled = enabled))
    }

    private fun buildCandles(
        count: Int = 80,
        trend: String = "UP",
        startPrice: Double = 50_000.0,
        endTimeMs: Long = 1_767_096_000_000L
    ): List<Candle> {
        val step = 900_000L
        val firstOpen = endTimeMs - count * step
        var price = startPrice
        val out = mutableListOf<Candle>()
        for (i in 0 until count) {
            val openTime = firstOpen + i * step
            val closeTime = openTime + step - 1
            val delta = when (trend) {
                "UP" -> if (i < count - 6) (if (i % 4 == 0) -45.0 else 95.0) else 260.0
                "DOWN" -> if (i < count - 6) (if (i % 4 == 0) 45.0 else -95.0) else -260.0
                else -> if (i % 2 == 0) 12.0 else -12.0
            }
            val open = price
            val close = maxOf(1.0, open + delta)
            val high = maxOf(open, close) * 1.002
            val low = minOf(open, close) * 0.998
            val vol = if (i >= count - 3 && trend != "FLAT") 2800.0 else 1000.0
            out += Candle(
                openTime = openTime,
                open = open,
                high = high,
                low = low,
                close = close,
                volume = vol,
                closeTime = closeTime,
                quoteVolume = vol * close,
                trades = 200L
            )
            price = close
        }
        return out
    }

    private fun buildTicker(
        symbol: String,
        price: Double,
        feedSource: MarketFeedSource = MarketFeedSource.BINANCE_FUTURES,
        fundingRate: Double = 0.0001
    ) = TickerSnapshot(
        symbol = symbol,
        lastPrice = price,
        priceChangePercent24h = 2.0,
        high24h = price * 1.02,
        low24h = price * 0.98,
        volume24h = 50_000.0,
        quoteVolume24h = 2_500_000_000.0,
        markPrice = price,
        fundingRate = fundingRate,
        nextFundingTime = null,
        openInterest = 40_000.0,
        feedSource = feedSource
    )

    @Test
    fun triton_generates_bullish_and_bearish_classic_signals_with_bounded_confidence() {
        val nowMs = 1_767_096_500_000L
        val engine = TritonEngine()
        val upCandles = buildCandles(80, "UP", 50_000.0, nowMs - 10_000L)
        val upDecision = engine.analyze(
            exchange = TritonExchange.BINANCE,
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            ticker = buildTicker("BTCUSDT", upCandles.last().close),
            candles = upCandles,
            botConfig = BotConfig(),
            nowMillis = nowMs
        )
        assertEquals(TritonConfiguration.ENGINE_ID, upDecision.engineId)
        assertEquals(TritonConfiguration.ARCHIVE_STATUS_PENDING, upDecision.sourceArchiveStatus)
        assertTrue("Expected bullish raw score, got ${upDecision.rawTechnicalScore}", upDecision.rawTechnicalScore > 18)
        assertTrue(upDecision.confidenceScore in 12..86)
        if (upDecision.status == TritonSignalStatus.CONFIRMED) {
            assertTrue(upDecision.direction.isLong)
            assertNotNull(upDecision.tradeLevels)
            assertTrue(upDecision.tradeLevels!!.tp1 > upDecision.tradeLevels!!.entryPrice)
            assertTrue(upDecision.tradeLevels!!.stopLoss < upDecision.tradeLevels!!.entryPrice)
        }

        val downCandles = buildCandles(80, "DOWN", 50_000.0, nowMs - 10_000L)
        val downDecision = engine.analyze(
            exchange = TritonExchange.BYBIT,
            symbol = "ETHUSDT",
            timeframe = Timeframe.M15,
            ticker = buildTicker("ETHUSDT", downCandles.last().close, MarketFeedSource.BINANCE_FUTURES, 0.0008),
            candles = downCandles,
            botConfig = BotConfig(),
            nowMillis = nowMs
        )
        assertEquals(TritonExchange.BYBIT, downDecision.exchange)
        assertTrue("Expected bearish raw score, got ${downDecision.rawTechnicalScore}", downDecision.rawTechnicalScore < -18)
        assertTrue(downDecision.confidenceScore in 12..86)
        if (downDecision.status == TritonSignalStatus.CONFIRMED) {
            assertTrue(downDecision.direction.isShort)
            assertNotNull(downDecision.tradeLevels)
            assertTrue(downDecision.tradeLevels!!.tp1 < downDecision.tradeLevels!!.entryPrice)
            assertTrue(downDecision.tradeLevels!!.stopLoss > downDecision.tradeLevels!!.entryPrice)
        }
    }

    @Test
    fun triton_matches_in_repo_classic_technical_analyzer_score() {
        val nowMs = 1_767_096_500_000L
        val candles = buildCandles(80, "UP", 50_000.0, nowMs - 10_000L)
        val ticker = buildTicker("SOLUSDT", candles.last().close)
        val config = BotConfig()
        val classic = TechnicalAnalyzer.analyze("SOLUSDT", Timeframe.M15, ticker, candles, config)
        val triton = TritonEngine().analyze(
            exchange = TritonExchange.BINANCE,
            symbol = "SOLUSDT",
            timeframe = Timeframe.M15,
            ticker = ticker,
            candles = candles,
            botConfig = config,
            nowMillis = nowMs
        )
        assertEquals(classic.confluenceScore, triton.rawTechnicalScore)
        assertEquals(classic.confidencePct, triton.confidenceScore)
    }

    @Test
    fun triton_rejects_insufficient_and_spot_fallback_data() {
        val nowMs = 1_767_096_500_000L
        val engine = TritonEngine()
        val shortCandles = buildCandles(12, "UP", 50_000.0, nowMs - 10_000L)
        val insufficient = engine.analyze(
            exchange = TritonExchange.BINANCE,
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            ticker = buildTicker("BTCUSDT", shortCandles.last().close),
            candles = shortCandles,
            botConfig = BotConfig(),
            nowMillis = nowMs
        )
        assertEquals(TritonSignalStatus.REJECTED_DATA_INVALID, insufficient.status)
        assertEquals(TritonDirection.NEUTRAL, insufficient.direction)
        assertNull(insufficient.tradeLevels)

        val validCandles = buildCandles(80, "UP", 50_000.0, nowMs - 10_000L)
        val spot = engine.analyze(
            exchange = TritonExchange.BINANCE,
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            ticker = buildTicker("BTCUSDT", validCandles.last().close, MarketFeedSource.BINANCE_VISION_MIRROR),
            candles = validCandles,
            botConfig = BotConfig(),
            nowMillis = nowMs
        )
        assertEquals(TritonSignalStatus.REJECTED_SPOT_FALLBACK, spot.status)
        assertEquals(TritonDirection.NEUTRAL, spot.direction)
    }

    @Test
    fun triton_exchange_fees_affect_bybit_vs_binance_net_rr_without_changing_raw_score() {
        val nowMs = 1_767_096_500_000L
        val candles = buildCandles(80, "UP", 50_000.0, nowMs - 10_000L)
        val botCfg = BotConfig()
        val binance = TritonEngine().analyze(
            exchange = TritonExchange.BINANCE,
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            ticker = buildTicker("BTCUSDT", candles.last().close, MarketFeedSource.BINANCE_FUTURES),
            candles = candles,
            botConfig = botCfg,
            nowMillis = nowMs
        )
        val bybit = TritonEngine().analyze(
            exchange = TritonExchange.BYBIT,
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            ticker = buildTicker("BTCUSDT", candles.last().close, MarketFeedSource.BINANCE_FUTURES),
            candles = candles,
            botConfig = botCfg,
            nowMillis = nowMs
        )
        assertEquals(binance.rawTechnicalScore, bybit.rawTechnicalScore)
        if (binance.tradeLevels != null && bybit.tradeLevels != null) {
            assertTrue(binance.tradeLevels!!.netRiskRewardTp1 >= bybit.tradeLevels!!.netRiskRewardTp1)
        }
    }

    @Test
    fun android_engine_router_strictly_isolates_triton_from_atlas_and_orion() = runBlocking {
        val nowMs = 1_767_096_500_000L
        val candles = buildCandles(80, "UP", 50_000.0, nowMs - 10_000L)
        val baseChart = TechnicalAnalyzer.analyze(
            "BTCUSDT",
            Timeframe.M15,
            buildTicker("BTCUSDT", candles.last().close),
            candles,
            BotConfig()
        )
        val selection = VerifiedEngineSelection(
            userId = "u1",
            activeEngineId = EngineId.TRITON,
            engineVersion = EngineConstants.TRITON_ENGINE_VERSION,
            configurationVersion = EngineConstants.TRITON_CONFIG_VERSION,
            selectionRevision = 3L,
            activationStatus = EngineActivationStatus.ACTIVE,
            tritonProductionApproved = true,
            cloudVerified = true
        )

        var atlasCalled = false
        var orionCalled = false
        val tritonResult = AndroidEngineRouter.routeAnalysis(
            selection = selection,
            baseAnalysisProvider = { baseChart },
            atlasAnalyzer = {
                atlasCalled = true
                baseChart
            },
            orionCloudAnalyzer = {
                orionCalled = true
                Result.success(
                    OrionDecisionUi(
                        signalId = "o1",
                        exchange = "BINANCE",
                        symbol = "BTCUSDT",
                        engineId = "ORION",
                        engineVersion = EngineConstants.ORION_ENGINE_VERSION,
                        configurationVersion = EngineConstants.ORION_CONFIG_VERSION,
                        timeframe = "15m",
                        candleTimestamp = nowMs,
                        candleClosed = true,
                        direction = "LONG",
                        status = OrionStatus.CONFIRMED,
                        confidenceLevel = OrionConfidenceLevel.HIGH,
                        confidenceScore = 80,
                        adaptiveThreshold = 68,
                        marketRegime = "BULL",
                        trendLifecycle = "EARLY",
                        selectedStrategy = "TREND",
                        entryTimingState = "EARLY",
                        reversalRiskLevel = "LOW",
                        headlineEvidence = emptyList(),
                        evidenceItems = emptyList(),
                        mtfRows = emptyList(),
                        annotations = emptyList(),
                        entryPrice = 50_000.0,
                        stopLoss = 49_000.0,
                        takeProfitLevels = listOf(51_500.0),
                        netRiskReward = 1.4,
                        estimatedCostPct = 0.14,
                        invalidationReason = null,
                        statusTransitionReason = "Confirmed",
                        aiVisionStatus = "NOT_NEEDED",
                        isShadowMode = false,
                        decisionTimestamp = "2026-12-30T00:00:00Z"
                    )
                )
            },
            tritonAnalyzer = {
                baseChart.copy(
                    engineId = EngineId.TRITON.name,
                    engineVersion = EngineConstants.TRITON_ENGINE_VERSION,
                    configurationVersion = EngineConstants.TRITON_CONFIG_VERSION
                )
            }
        )
        assertFalse(atlasCalled)
        assertFalse(orionCalled)
        assertEquals("TRITON", tritonResult.engineId)

        // Mislabeled ATLAS result must be blocked from entering TRITON pipeline
        val blocked = AndroidEngineRouter.routeAnalysis(
            selection = selection,
            baseAnalysisProvider = { baseChart },
            atlasAnalyzer = { baseChart },
            orionCloudAnalyzer = { Result.failure(IllegalStateException("unused")) },
            tritonAnalyzer = { baseChart.copy(engineId = EngineId.ATLAS.name) }
        )
        assertEquals("TRITON", blocked.engineId)
        assertEquals(SignalDirection.NEUTRAL, blocked.direction)
        assertTrue(blocked.isDataPending)
        assertNull(blocked.tradePlan)
    }

    @Test
    fun engine_selection_manager_requires_explicit_approval_for_triton() = runBlocking {
        val repo = EngineConfigurationRepository(InMemoryStore(), FakeTransport())
        val manager = EngineSelectionManager(repo)

        val denied = manager.switchEngine(EngineId.TRITON, explicitUserApproval = false)
        assertTrue(denied is EngineSwitchResult.Failed)
        assertEquals(EngineId.ATLAS, manager.currentSelection.activeEngineId)

        val approved = manager.switchEngine(EngineId.TRITON, explicitUserApproval = true)
        assertTrue(approved is EngineSwitchResult.Activated)
        assertEquals(EngineId.TRITON, manager.currentSelection.activeEngineId)
        assertTrue(manager.currentSelection.isTritonProductionActive())
    }

    @Test
    fun triton_performance_tracker_starts_at_zero_and_tracks_outcomes_in_isolation() {
        val tracker = TritonPerformanceTracker()
        val initial = tracker.snapshot()
        assertEquals(0, initial.totalGenerated)
        assertEquals(0, initial.wins)
        assertEquals(0, initial.losses)
        assertNull(initial.winRatePct)

        tracker.recordOutcome("15m", TritonExchange.BINANCE, won = true, pnlPct = 4.0)
        tracker.recordOutcome("15m", TritonExchange.BYBIT, won = false, pnlPct = -1.5)
        val after = tracker.snapshot()
        assertEquals(1, after.wins)
        assertEquals(1, after.losses)
        assertEquals(50.0, after.winRatePct ?: -1.0, 0.001)
        assertEquals(2.5, after.cumulativePnlPct, 0.001)
        assertEquals(1.5, after.maxDrawdownPct, 0.001)
        assertEquals(1, after.byExchange["BINANCE"]?.wins)
        assertEquals(1, after.byExchange["BYBIT"]?.losses)
        assertEquals(1, after.byTimeframe["15m"]?.wins)
        assertEquals(1, after.byTimeframe["15m"]?.losses)
    }

    @Test
    fun triton_only_confirms_signals_with_confidence_above_75() {
        val nowMs = 1_767_096_500_000L
        val candles = buildCandles(80, "UP", 50_000.0, nowMs - 10_000L)
        val ticker = buildTicker("BTCUSDT", candles.last().close)
        val decision = TritonEngine().analyze(
            exchange = TritonExchange.BINANCE,
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            ticker = ticker,
            candles = candles,
            botConfig = BotConfig(),
            nowMillis = nowMs
        )
        assertEquals(75, TritonConfiguration.DEFAULT.minConfirmedConfidenceExclusive)
        if (decision.confidenceScore <= 75) {
            assertEquals(TritonSignalStatus.WAIT, decision.status)
            assertEquals(TritonDirection.NEUTRAL, decision.direction)
            assertNull(decision.tradeLevels)
        } else {
            assertEquals(TritonSignalStatus.CONFIRMED, decision.status)
        }

        // Raising exclusive threshold to 99 forces WAIT even with strong raw technical score
        val blockedAt99 = TritonEngine(
            config = TritonConfiguration.DEFAULT.copy(minConfirmedConfidenceExclusive = 99)
        ).analyze(
            exchange = TritonExchange.BINANCE,
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            ticker = ticker,
            candles = candles,
            botConfig = BotConfig(),
            nowMillis = nowMs
        )
        assertEquals(decision.rawTechnicalScore, blockedAt99.rawTechnicalScore)
        assertEquals(TritonSignalStatus.WAIT, blockedAt99.status)
        assertEquals(TritonDirection.NEUTRAL, blockedAt99.direction)
        assertNull(blockedAt99.tradeLevels)
    }

    @Test
    fun triton_attaches_full_dec13_mtf_analysis_without_historical_intelligence_and_enforces_75_gate() {
        val nowMs = 1_767_096_500_000L
        val candles15m = buildCandles(90, "UP", 50_000.0, nowMs - 10_000L)
        val candles1h = buildCandles(90, "UP", 48_000.0, nowMs - 10_000L)
        val candles4h = buildCandles(90, "UP", 45_000.0, nowMs - 10_000L)
        val candles1d = buildCandles(60, "UP", 40_000.0, nowMs - 10_000L)
        val ticker = buildTicker("BTCUSDT", candles15m.last().close)
        val config = BotConfig()
        val buckets = listOf(
            CalibrationBucket(minScore = 0, maxScore = 100, totalTrades = 25, wins = 18, calibratedProbabilityPct = 72)
        )
        val baseChart = TechnicalAnalyzer.analyze(
            "BTCUSDT", Timeframe.M15, ticker, candles15m, config, nowMillis = nowMs, calibrationBuckets = buckets
        )
        val ha = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(
                Timeframe.M15 to candles15m,
                Timeframe.H1 to candles1h,
                Timeframe.H4 to candles4h,
                Timeframe.D1 to candles1d
            ),
            ticker = ticker,
            config = config,
            calibrationBuckets = buckets,
            nowMillis = nowMs,
            includeHistoricalIntelligence = false
        )
        assertNull("Dec. 13 TRITON must run pre-HistoricalIntelligence", ha.historicalIntelligence)

        val tritonEngine = TritonEngine()
        val decision = tritonEngine.analyze(
            exchange = TritonExchange.BINANCE,
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            ticker = ticker,
            candles = candles15m,
            botConfig = config,
            nowMillis = nowMs,
            calibrationBuckets = buckets
        )
        assertEquals(72, decision.calibratedWinProbabilityPct)

        val selection = VerifiedEngineSelection(
            userId = "u1",
            activeEngineId = EngineId.TRITON,
            engineVersion = EngineConstants.TRITON_ENGINE_VERSION,
            configurationVersion = EngineConstants.TRITON_CONFIG_VERSION,
            selectionRevision = 10L,
            activationStatus = EngineActivationStatus.ACTIVE,
            tritonProductionApproved = true,
            cloudVerified = true
        )

        // Confirmed MTF signal with score 75 MUST be downgraded to WAIT
        val blockedAt75 = tritonEngine.toChartAnalysis(
            baseChart = baseChart,
            decision = decision,
            selection = selection,
            highAccuracy = ha.copy(
                decision = HighAccuracyDecision.CONFIRMED_LONG,
                signalState = HighAccuracySignalState.CONFIRMED,
                confluenceScore = 75,
                finalOutcome = FinalSignalOutcome.CONFIRMED_LONG
            )
        )
        assertEquals("TRITON", blockedAt75.engineId)
        assertNotNull(blockedAt75.highAccuracy)
        assertEquals(SignalDirection.NEUTRAL, blockedAt75.direction)
        assertNull(blockedAt75.tradePlan)
        assertEquals(HighAccuracyDecision.NO_TRADE, blockedAt75.highAccuracy?.decision)
        assertEquals(FinalSignalOutcome.WAIT, blockedAt75.highAccuracy?.finalOutcome)
        assertEquals(72, blockedAt75.calibratedWinProbabilityPct)

        // Confirmed MTF signal with score 76 MUST pass and stay TRITON-tagged
        val passedAt76 = tritonEngine.toChartAnalysis(
            baseChart = baseChart,
            decision = decision,
            selection = selection,
            highAccuracy = ha.copy(
                decision = HighAccuracyDecision.CONFIRMED_LONG,
                signalState = HighAccuracySignalState.CONFIRMED,
                confluenceScore = 76,
                signalQuality = SignalQuality.MODERATE,
                finalOutcome = FinalSignalOutcome.CONFIRMED_LONG
            )
        )
        assertEquals("TRITON", passedAt76.engineId)
        assertEquals(SignalDirection.LONG, passedAt76.direction)
        assertEquals(76, passedAt76.confidencePct)
        assertNotNull(passedAt76.highAccuracy)
    }
}
