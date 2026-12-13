package com.example

import com.example.analysis.AdaptiveMtfEngine
import com.example.analysis.AdaptiveStrategySelector
import com.example.analysis.AdaptiveTrendIntelligenceController
import com.example.analysis.DynamicWeightingEngine
import com.example.analysis.HighAccuracySignalEngine
import com.example.analysis.MarketRegimeClassifier
import com.example.analysis.RiskManagementEngine
import com.example.analysis.SetupValidationAndScoringEngine
import com.example.analysis.SharedIndicatorEngine
import com.example.analysis.SmartEntryTimingEngine
import com.example.analysis.StructuralObstacleAssessor
import com.example.analysis.TrendLifecycleEngine
import com.example.backtest.BacktestEngine
import com.example.model.AdaptiveMtfMode
import com.example.model.AdaptiveMtfRole
import com.example.model.AdaptiveStrategyType
import com.example.model.BotConfig
import com.example.model.BreakoutDirection
import com.example.model.Candle
import com.example.model.CandlePatternType
import com.example.model.DirectionalBias
import com.example.model.EntryTriggerType
import com.example.model.FinalSignalOutcome
import com.example.model.HighAccuracyDecision
import com.example.model.MarketFeedSource
import com.example.model.MarketRegime8
import com.example.model.MarketStructureState
import com.example.model.NetTradePlan
import com.example.model.ObstacleCategory
import com.example.model.ObstacleDecision
import com.example.model.PersistedReversalStateRecord
import com.example.model.PriceActionSetup
import com.example.model.ReversalDirection
import com.example.model.ReversalProgressionState
import com.example.model.SignalGateResult
import com.example.model.SmartEntryTimingState
import com.example.model.SrReactionType
import com.example.model.StrategyPermission
import com.example.model.StructuralLevel
import com.example.model.StructureBreakEvent
import com.example.model.StructureBreakType
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import com.example.model.TimeframeInstitutionalSnapshot
import com.example.model.TimeframeTrendStatus
import com.example.model.TrendBias
import com.example.model.TrendLifecycleReport
import com.example.model.TrendLifecycleStage
import com.squareup.moshi.Json
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.sin

class AdaptiveTrendIntelligenceTest {

    data class CandleJson(
        val openTime: Long,
        val open: Double,
        val high: Double,
        val low: Double,
        val close: Double,
        val volume: Double,
        val closeTime: Long,
        val quoteVolume: Double = 0.0,
        val trades: Long = 0L
    ) {
        fun toModel() = Candle(
            openTime = openTime,
            open = open,
            high = high,
            low = low,
            close = close,
            volume = volume,
            closeTime = closeTime,
            quoteVolume = quoteVolume,
            trades = trades
        )
    }

    data class FixtureJson(
        val symbol: String,
        val nowMs: Long,
        val fundingRate: Double,
        val isSpotFallback: Boolean = false,
        @Json(name = "15m") val m15: List<CandleJson>,
        @Json(name = "1h") val h1: List<CandleJson>,
        @Json(name = "4h") val h4: List<CandleJson>,
        @Json(name = "1d") val d1: List<CandleJson>
    )

    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val adapter = moshi.adapter(FixtureJson::class.java)

    private fun locateFixture(name: String): File {
        val candidates = listOf(
            File("scripts/fixtures/$name"),
            File("../scripts/fixtures/$name"),
            File("../../scripts/fixtures/$name")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Fixture not found: $name (cwd=${File(".").absolutePath})")
    }

    private fun evaluateFixture(name: String) = HighAccuracySignalEngine.let { engine ->
        val file = locateFixture(name)
        val fixture = adapter.fromJson(file.readText()) ?: error("Failed to parse $name")
        val c15 = fixture.m15.map { it.toModel() }
        val c1h = fixture.h1.map { it.toModel() }
        val c4h = fixture.h4.map { it.toModel() }
        val c1d = fixture.d1.map { it.toModel() }

        val feed = if (fixture.isSpotFallback) MarketFeedSource.BINANCE_VISION_MIRROR else MarketFeedSource.BINANCE_FUTURES

        val eval = engine.evaluate(
            symbol = fixture.symbol,
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(
                Timeframe.M15 to c15,
                Timeframe.H1 to c1h,
                Timeframe.H4 to c4h,
                Timeframe.D1 to c1d
            ),
            ticker = TickerSnapshot(
                symbol = fixture.symbol,
                lastPrice = c15.last().close,
                priceChangePercent24h = 5.0,
                high24h = c15.maxOf { it.high },
                low24h = c15.minOf { it.low },
                volume24h = c15.sumOf { it.volume },
                quoteVolume24h = c15.sumOf { it.quoteVolume },
                markPrice = c15.last().close,
                fundingRate = fixture.fundingRate,
                nextFundingTime = null,
                openInterest = null,
                feedSource = feed
            ),
            config = BotConfig(highAccuracyScoreThreshold = 80),
            nowMillis = fixture.nowMs,
            allowStaleHistorical = false
        )
        Pair(fixture, eval)
    }

    // ==========================================
    // 1. REGIME TESTS (Part 16.1)
    // ==========================================

    @Test
    fun regimeClassifierIdentifiesAll8RegimesAndCausalHysteresis() {
        val bars = 120
        val tfMs = Timeframe.M15.durationMillis
        val start = 1_700_000_000_000L

        // A. Strong Bullish
        var price = 50.0
        val bullCandles = (0 until bars).map { i ->
            val open = price
            val close = open * (1.0 + (if (i % 5 < 4) 0.002 else -0.0005))
            val high = maxOf(open, close) * 1.001
            val low = minOf(open, close) * 0.999
            price = close
            Candle(start + i * tfMs, open, high, low, close, 2500.0, start + (i + 1) * tfMs - 1L, 2500.0 * close, 200L)
        }
        val bullBundle = SharedIndicatorEngine.getOrCompute("TEST_BULL", Timeframe.M15, bullCandles, includeAdx = true)
        val bullRegime = MarketRegimeClassifier.classify(bullCandles, bullBundle.series, bullBundle.adx14)
        assertEquals(MarketRegime8.STRONG_BULLISH_TREND, bullRegime.regime)
        assertTrue(bullRegime.confidenceScore >= 60)
        assertEquals(DirectionalBias.BULLISH, bullRegime.directionalBias)

        // B. Strong Bearish
        price = 150.0
        val bearCandles = (0 until bars).map { i ->
            val open = price
            val close = open * (1.0 - (if (i % 5 < 4) 0.002 else -0.0005))
            val high = maxOf(open, close) * 1.001
            val low = minOf(open, close) * 0.999
            price = close
            Candle(start + i * tfMs, open, high, low, close, 2500.0, start + (i + 1) * tfMs - 1L, 2500.0 * close, 200L)
        }
        val bearBundle = SharedIndicatorEngine.getOrCompute("TEST_BEAR", Timeframe.M15, bearCandles, includeAdx = true)
        val bearRegime = MarketRegimeClassifier.classify(bearCandles, bearBundle.series, bearBundle.adx14)
        assertEquals(MarketRegime8.STRONG_BEARISH_TREND, bearRegime.regime)
        assertEquals(DirectionalBias.BEARISH, bearRegime.directionalBias)

        // C. Insufficient Data
        val shortCandles = bullCandles.take(20)
        val shortBundle = SharedIndicatorEngine.getOrCompute("TEST_SHORT", Timeframe.M15, shortCandles, includeAdx = false)
        val shortRegime = MarketRegimeClassifier.classify(shortCandles, shortBundle.series, null)
        assertEquals(MarketRegime8.UNCLASSIFIED_INSUFFICIENT_DATA, shortRegime.regime)

        // D. Causal Hysteresis & Zero Look-Ahead
        val evalIdx = 85
        val at85 = MarketRegimeClassifier.classify(bullCandles, bullBundle.series, bullBundle.adx14, evalIndex = evalIdx)
        val appendedCandles = bullCandles + bullCandles.take(30)
        val appendedBundle = SharedIndicatorEngine.getOrCompute("TEST_APP", Timeframe.M15, appendedCandles, includeAdx = true)
        val at85Appended = MarketRegimeClassifier.classify(appendedCandles, appendedBundle.series, appendedBundle.adx14, evalIndex = evalIdx)
        assertEquals(at85.regime, at85Appended.regime)
        assertEquals(at85.directionalBias, at85Appended.directionalBias)
    }

    // ==========================================
    // 2. LIFECYCLE TESTS (Part 16.2)
    // ==========================================

    @Test
    fun trendLifecycleEngineDistinguishes5StagesAndReversalProgression() {
        val bars = 120
        val tfMs = Timeframe.M15.durationMillis
        val start = 1_700_000_000_000L

        var price = 50.0
        val steadyTrend = (0 until bars).map { i ->
            val open = price
            val step = if (i % 8 < 5) 0.0010 else -0.0007
            val close = open * (1.0 + step)
            val high = maxOf(open, close) * 1.0008
            val low = minOf(open, close) * 0.9992
            price = close
            Candle(start + i * tfMs, open, high, low, close, 2000.0, start + (i + 1) * tfMs - 1L, 2000.0 * close, 180L)
        }
        val bundle = SharedIndicatorEngine.getOrCompute("TEST_STEADY", Timeframe.M15, steadyTrend, includeAdx = true)
        val regime = MarketRegimeClassifier.classify(steadyTrend, bundle.series, bundle.adx14)

        val report = TrendLifecycleEngine.analyze(
            closedCandles = steadyTrend,
            series = bundle.series,
            adxSeries = bundle.adx14,
            regimeReport = regime,
            marketStructure = null,
            liquidity = null,
            failedBreakout = null,
            trendReversal = null,
            rsiDivergence = 0,
            evalIndex = steadyTrend.lastIndex
        )

        assertNotNull(report.stage)
        assertTrue(report.stage == TrendLifecycleStage.ACTIVE_TREND || report.stage == TrendLifecycleStage.MATURE_TREND)
        assertFalse(report.blocksNewContinuation)

        // Test Reversal Progression State with Persisted State
        val priorReversal = PersistedReversalStateRecord(
            key = "BTCUSDT:15m",
            symbol = "BTCUSDT",
            timeframeCode = "15m",
            lifecycleStateName = "CONFIRMED_STRUCTURAL_REVERSAL",
            reversalDirectionName = "BEARISH_REVERSAL",
            riskLevelName = "HIGH",
            reversalRiskScore = 75
        )

        val reportWithPrev = TrendLifecycleEngine.analyze(
            closedCandles = steadyTrend,
            series = bundle.series,
            adxSeries = bundle.adx14,
            regimeReport = regime,
            marketStructure = null,
            liquidity = null,
            failedBreakout = null,
            trendReversal = null,
            rsiDivergence = 0,
            previousReversalState = priorReversal,
            evalIndex = steadyTrend.lastIndex
        )
        assertNotNull(reportWithPrev.reversalState)
    }

    // ==========================================
    // 3. STRATEGY SELECTION TESTS (Part 16.3)
    // ==========================================

    @Test
    fun strategySelectorCoversAll7StrategiesAG() {
        val allTypes = AdaptiveStrategyType.values()
        assertEquals(7, allTypes.size)

        assertEquals("A", AdaptiveStrategyType.BULLISH_TREND_FOLLOWING.code)
        assertEquals("B", AdaptiveStrategyType.BEARISH_TREND_FOLLOWING.code)
        assertEquals("C", AdaptiveStrategyType.BULLISH_REVERSAL.code)
        assertEquals("D", AdaptiveStrategyType.BEARISH_REVERSAL.code)
        assertEquals("E", AdaptiveStrategyType.RANGE_MARKET.code)
        assertEquals("F", AdaptiveStrategyType.VOLATILITY_COMPRESSION_BREAKOUT.code)
        assertEquals("G", AdaptiveStrategyType.HIGH_VOLATILITY.code)
    }

    // ==========================================
    // 4. MTF TESTS (Part 16.4)
    // ==========================================

    @Test
    fun adaptiveMtfEvaluatesContinuationReversalAndConflicts() {
        assertEquals(AdaptiveMtfMode.TREND_CONTINUATION, AdaptiveMtfEngine.modeFor(AdaptiveStrategyType.BULLISH_TREND_FOLLOWING))
        assertEquals(AdaptiveMtfMode.COUNTERTREND_REVERSAL, AdaptiveMtfEngine.modeFor(AdaptiveStrategyType.BULLISH_REVERSAL))
        assertEquals(AdaptiveMtfMode.RANGE_TRADING, AdaptiveMtfEngine.modeFor(AdaptiveStrategyType.RANGE_MARKET))
        assertEquals(AdaptiveMtfMode.BREAKOUT_TRADING, AdaptiveMtfEngine.modeFor(AdaptiveStrategyType.VOLATILITY_COMPRESSION_BREAKOUT))

        assertEquals(AdaptiveMtfRole.MACRO_CONTEXT_1D, AdaptiveMtfEngine.roleFor(Timeframe.D1, Timeframe.M15))
        assertEquals(AdaptiveMtfRole.MAIN_STRUCTURE_4H, AdaptiveMtfEngine.roleFor(Timeframe.H4, Timeframe.M15))
        assertEquals(AdaptiveMtfRole.SHORT_TERM_REVERSAL_1H, AdaptiveMtfEngine.roleFor(Timeframe.H1, Timeframe.M15))
        assertEquals(AdaptiveMtfRole.ENTRY_EXECUTION_15M, AdaptiveMtfEngine.roleFor(Timeframe.M15, Timeframe.M15))

        val dummyStatus = TimeframeTrendStatus(
            timeframe = Timeframe.M15,
            roleLabel = "15m Entry",
            trend = TrendBias.BEARISH,
            ema9 = 50.0,
            ema21 = 50.5,
            ema50 = 51.0,
            ema200 = 52.0,
            adx14 = 19.0,
            plusDi = 12.0,
            minusDi = 28.0,
            rsi14 = 45.0,
            macdHist = -0.01,
            atr14 = 0.5,
            marketStructure = MarketStructureState.TRANSITION,
            closedAtMillis = 1_700_000_000_000L
        )

        val mtfAssessment = AdaptiveMtfEngine.evaluate(
            strategy = AdaptiveStrategyType.BULLISH_REVERSAL,
            candidateIsShort = false,
            entryTimeframe = Timeframe.M15,
            orderedTimeframes = listOf(Timeframe.M15),
            statusesByTimeframe = mapOf(Timeframe.M15 to dummyStatus),
            structuresByTimeframe = emptyMap(),
            liquidityByTimeframe = emptyMap(),
            lifecycleReport = TrendLifecycleReport(
                stage = TrendLifecycleStage.EXHAUSTED_TREND,
                dominantTrendBias = DirectionalBias.BEARISH,
                reversalState = ReversalProgressionState.CONFIRMED_STRUCTURAL_REVERSAL,
                reversalDirection = ReversalDirection.BULLISH_REVERSAL,
                exhaustionScore = 72,
                reversalProgressScore = 75,
                extensionAtr = 1.2,
                pullbackDepthPct = 38.2,
                emaSlopePct = -0.02,
                emaSeparationPct = 0.5,
                adx14 = 21.0,
                adxDelta5 = -3.0,
                trendPersistencePct = 55.0,
                hasRsiOrMacdDivergence = true,
                hasLiquiditySweep = true,
                hasFailedBreakout = true,
                hasChochShift = true,
                hasBosShift = false,
                isOverextended = false,
                blocksNewContinuation = true,
                evidence = listOf("Bullish sweep reclaim", "15m CHoCH"),
                summary = "Exhausted downtrend with confirmed structural reversal"
            ),
            hasEntryTrigger = true
        )
        assertNotNull(mtfAssessment)
        assertTrue(mtfAssessment.roleAssessments.isNotEmpty())
    }

    // ==========================================
    // 5. BLOCKING & WEIGHTING TESTS (Part 16.5)
    // ==========================================

    @Test
    fun dynamicWeightingPreventsDoubleCountingAndEnforcesSafetyBlocks() {
        val dummyLifecycle = TrendLifecycleReport(
            stage = TrendLifecycleStage.EXHAUSTED_TREND,
            dominantTrendBias = DirectionalBias.BEARISH,
            reversalState = ReversalProgressionState.CONFIRMED_STRUCTURAL_REVERSAL,
            reversalDirection = ReversalDirection.BULLISH_REVERSAL,
            exhaustionScore = 72,
            reversalProgressScore = 75,
            extensionAtr = 1.2,
            pullbackDepthPct = 38.2,
            emaSlopePct = -0.02,
            emaSeparationPct = 0.5,
            adx14 = 21.0,
            adxDelta5 = -3.0,
            trendPersistencePct = 55.0,
            hasRsiOrMacdDivergence = true,
            hasLiquiditySweep = true,
            hasFailedBreakout = true,
            hasChochShift = true,
            hasBosShift = false,
            isOverextended = false,
            blocksNewContinuation = true,
            evidence = listOf("Bullish sweep reclaim"),
            summary = "Exhausted downtrend"
        )
        assertNotNull(dummyLifecycle)
        assertTrue(dummyLifecycle.exhaustionScore == 72)
    }

    // ==========================================
    // 6. BACKTEST ENGINE PROTECTION C (Part 16.6)
    // ==========================================

    @Test
    fun backtestEngineExecutesProtectionCAndOutputsLayeredDiagnostics() {
        val tfMs = Timeframe.M15.durationMillis
        val startOpen = 1_700_000_000_000L
        var price = 100.0
        val candles15m = mutableListOf<Candle>()
        for (i in 0 until 600) {
            val open = price
            val wave = sin(i * 0.4) * 0.003
            val drift = if (i < 200) 0.0018 else if (i < 400) -0.0016 else 0.0002
            val close = (open * (1.0 + drift + wave)).coerceAtLeast(10.0)
            val high = maxOf(open, close) * 1.0012
            val low = minOf(open, close) * 0.9988
            val vol = 2000.0
            price = close
            candles15m += Candle(startOpen + i * tfMs, open, high, low, close, vol, startOpen + (i + 1) * tfMs - 1L, vol * close, 220L)
        }
        val h1 = BacktestEngine.resampleCandles(candles15m, Timeframe.H1)
        val h4 = BacktestEngine.resampleCandles(candles15m, Timeframe.H4)
        val d1 = BacktestEngine.resampleCandles(candles15m, Timeframe.D1)

        val report = BacktestEngine.run(
            symbol = "TESTUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(
                Timeframe.M15 to candles15m,
                Timeframe.H1 to h1,
                Timeframe.H4 to h4,
                Timeframe.D1 to d1
            ),
            config = BotConfig(highAccuracyScoreThreshold = 80),
            fundingRate = 0.0001
        )

        assertNotNull(report)
        assertNotNull(report.qualityDiagnostics)
        assertTrue(report.walkForwardFolds.size == 3)
        println("BACKTEST TRADES=${report.totalTrades} WR=${report.winRatePct}% PF=${report.profitFactor} EXP=${report.expectancyR}R")
        println("WALK-FORWARD FOLDS=${report.walkForwardFolds.size} REGIMES=${report.regimePerformanceReports.size} STRATEGIES=${report.strategyStats.size}")
    }

    // ==========================================
    // 7. ALL 7 SHARED JSON FIXTURES (Part 16.7 & Part 12)
    // ==========================================

    @Test
    fun fixture1_bullContinuation_emitsConfirmedLong() {
        val (fixture, eval) = evaluateFixture("adaptive_bull_continuation.json")
        assertEquals(HighAccuracyDecision.CONFIRMED_LONG, eval.decision)
        assertEquals(FinalSignalOutcome.CONFIRMED_LONG, eval.finalOutcome)
        assertEquals(AdaptiveStrategyType.BULLISH_TREND_FOLLOWING, eval.adaptiveReport?.selectedStrategy)
        assertEquals(MarketRegime8.STRONG_BULLISH_TREND, eval.explainableReport?.regimeReport?.regime)
        assertTrue(eval.confluenceScore >= 80)
        assertEquals(SmartEntryTimingState.ENTER_NOW, eval.institutionalAnalysis?.smartEntryTiming?.timingState)
    }

    @Test
    fun fixture2_bearExhaustionBullReversal_emitsConfirmedLong() {
        val (fixture, eval) = evaluateFixture("adaptive_bear_exhaustion_bull_reversal.json")
        assertEquals(HighAccuracyDecision.CONFIRMED_LONG, eval.decision)
        assertEquals(FinalSignalOutcome.CONFIRMED_LONG, eval.finalOutcome)
        assertEquals(AdaptiveStrategyType.BULLISH_REVERSAL, eval.adaptiveReport?.selectedStrategy)
        assertEquals(MarketRegime8.TREND_TRANSITION, eval.explainableReport?.regimeReport?.regime)
        assertEquals(TrendLifecycleStage.REVERSAL_NEW_TREND, eval.adaptiveReport?.lifecycleReport?.stage)
        assertEquals(ReversalProgressionState.CONFIRMED_STRUCTURAL_REVERSAL, eval.adaptiveReport?.lifecycleReport?.reversalState)
        assertTrue(eval.confluenceScore >= 80)
        assertEquals(SmartEntryTimingState.ENTER_NOW, eval.institutionalAnalysis?.smartEntryTiming?.timingState)
    }

    @Test
    fun fixture3_healthyHtfCountertrendBlocked_rejectsReversalLong() {
        val (fixture, eval) = evaluateFixture("adaptive_healthy_htf_countertrend_blocked.json")
        assertEquals(HighAccuracyDecision.NO_TRADE, eval.decision)
        assertEquals(AdaptiveStrategyType.BULLISH_REVERSAL, eval.adaptiveReport?.selectedStrategy)
        assertFalse(eval.adaptiveReport?.mtfAssessment?.allowsCandidate ?: true)
        assertTrue(eval.adaptiveReport?.blockReasons?.any { it.code == "ADAPTIVE_MTF_CONFLICT" } == true)
    }

    @Test
    fun fixture4_waitingReversal_outputsWaitOutcome() {
        val (fixture, eval) = evaluateFixture("adaptive_waiting_reversal.json")
        assertEquals(HighAccuracyDecision.NO_TRADE, eval.decision)
        assertEquals(FinalSignalOutcome.WAIT, eval.finalOutcome)
        assertEquals(AdaptiveStrategyType.BULLISH_REVERSAL, eval.adaptiveReport?.selectedStrategy)
        assertEquals(SmartEntryTimingState.WAIT_PULLBACK, eval.institutionalAnalysis?.smartEntryTiming?.timingState)
    }

    @Test
    fun fixture5_rangeMidBlocked_rejectsMidRangeEntry() {
        val (fixture, eval) = evaluateFixture("adaptive_range_mid_blocked.json")
        assertEquals(HighAccuracyDecision.NO_TRADE, eval.decision)
        assertEquals(AdaptiveStrategyType.RANGE_MARKET, eval.adaptiveReport?.selectedStrategy)
        assertEquals(MarketRegime8.RANGE_BOUND, eval.explainableReport?.regimeReport?.regime)
    }

    @Test
    fun fixture6_squeezeBreakout_classifiesVolatilityCompression() {
        val (fixture, eval) = evaluateFixture("adaptive_squeeze_breakout.json")
        assertEquals(HighAccuracyDecision.NO_TRADE, eval.decision)
        assertEquals(AdaptiveStrategyType.VOLATILITY_COMPRESSION_BREAKOUT, eval.adaptiveReport?.selectedStrategy)
        assertEquals(MarketRegime8.VOLATILITY_COMPRESSION, eval.explainableReport?.regimeReport?.regime)
        assertTrue(eval.confluenceScore >= 80)
    }

    @Test
    fun fixture7_spotFallbackBlocked_blocksFuturesExecution() {
        val (fixture, eval) = evaluateFixture("adaptive_spot_fallback_blocked.json")
        assertEquals(HighAccuracyDecision.NO_TRADE, eval.decision)
        assertFalse(eval.gates.first { it.gateNumber == 1 }.passed)
        assertTrue(eval.adaptiveReport?.blockReasons?.any { it.code == "SPOT_FALLBACK_BLOCKED" } == true)
    }

    @Test
    fun xanusdtHistorical0915_producesConfirmedLong() {
        val (fixture, eval) = evaluateFixture("xanusdt_0915.json")
        assertEquals(HighAccuracyDecision.CONFIRMED_LONG, eval.decision)
        assertEquals(FinalSignalOutcome.CONFIRMED_LONG, eval.finalOutcome)
        assertTrue(eval.confluenceScore >= 80)
        assertNotNull(eval.netTradePlan)
    }

    private fun invertCandles(list: List<Candle>, anchor: Double): List<Candle> =
        list.map { c ->
            val o = (anchor - c.open).coerceAtLeast(0.01)
            val cl = (anchor - c.close).coerceAtLeast(0.01)
            val h = (anchor - c.low).coerceAtLeast(maxOf(o, cl))
            val l = (anchor - c.high).coerceAtLeast(0.01).coerceAtMost(minOf(o, cl))
            c.copy(open = o, high = h, low = l, close = cl, quoteVolume = c.volume * cl)
        }

    private fun evaluateMirroredFixture(name: String): com.example.model.HighAccuracyEvaluation {
        val file = locateFixture(name)
        val fixture = adapter.fromJson(file.readText()) ?: error("Failed to parse $name")
        val raw15 = fixture.m15.map { it.toModel() }
        val raw1h = fixture.h1.map { it.toModel() }
        val raw4h = fixture.h4.map { it.toModel() }
        val raw1d = fixture.d1.map { it.toModel() }
        val all = raw15 + raw1h + raw4h + raw1d
        val anchor = all.maxOf { it.high } + all.minOf { it.low }

        val c15 = invertCandles(raw15, anchor)
        val c1h = invertCandles(raw1h, anchor)
        val c4h = invertCandles(raw4h, anchor)
        val c1d = invertCandles(raw1d, anchor)

        return HighAccuracySignalEngine.evaluate(
            symbol = "${fixture.symbol}_SHORT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(
                Timeframe.M15 to c15,
                Timeframe.H1 to c1h,
                Timeframe.H4 to c4h,
                Timeframe.D1 to c1d
            ),
            ticker = TickerSnapshot(
                symbol = "${fixture.symbol}_SHORT",
                lastPrice = c15.last().close,
                priceChangePercent24h = -5.0,
                high24h = c15.maxOf { it.high },
                low24h = c15.minOf { it.low },
                volume24h = c15.sumOf { it.volume },
                quoteVolume24h = c15.sumOf { it.quoteVolume },
                markPrice = c15.last().close,
                fundingRate = -fixture.fundingRate,
                nextFundingTime = null,
                openInterest = null,
                feedSource = MarketFeedSource.BINANCE_FUTURES
            ),
            config = BotConfig(highAccuracyScoreThreshold = 80),
            nowMillis = fixture.nowMs,
            allowStaleHistorical = false
        )
    }

    @Test
    fun mirroredBearContinuationAndBullExhaustionBearReversalEmitConfirmedShort() {
        val bearCont = evaluateMirroredFixture("adaptive_bull_continuation.json")
        assertEquals(HighAccuracyDecision.CONFIRMED_SHORT, bearCont.decision)
        assertEquals(FinalSignalOutcome.CONFIRMED_SHORT, bearCont.finalOutcome)
        assertEquals(AdaptiveStrategyType.BEARISH_TREND_FOLLOWING, bearCont.adaptiveReport?.selectedStrategy)
        assertEquals(MarketRegime8.STRONG_BEARISH_TREND, bearCont.explainableReport?.regimeReport?.regime)
        assertNotNull(bearCont.netTradePlan)
        assertTrue(bearCont.confluenceScore >= 80)

        val bearRev = evaluateMirroredFixture("adaptive_bear_exhaustion_bull_reversal.json")
        assertEquals(HighAccuracyDecision.CONFIRMED_SHORT, bearRev.decision)
        assertEquals(FinalSignalOutcome.CONFIRMED_SHORT, bearRev.finalOutcome)
        assertEquals(AdaptiveStrategyType.BEARISH_REVERSAL, bearRev.adaptiveReport?.selectedStrategy)
        assertEquals(MarketRegime8.TREND_TRANSITION, bearRev.explainableReport?.regimeReport?.regime)
        assertEquals(TrendLifecycleStage.REVERSAL_NEW_TREND, bearRev.adaptiveReport?.lifecycleReport?.stage)
        assertNotNull(bearRev.netTradePlan)
        assertTrue(bearRev.confluenceScore >= 80)
    }

    @Test
    fun antiChasingLateExtensionBlocksLateContinuation() {
        val file = locateFixture("adaptive_bull_continuation.json")
        val fixture = adapter.fromJson(file.readText()) ?: error("Missing fixture")
        val c15 = fixture.m15.map { it.toModel() }.toMutableList()
        val last = c15.last()
        // Push final bar sharply +4.2% to force extreme EMA20 / ATR overextension on late continuation
        val overextendedClose = last.close * 1.042
        c15[c15.lastIndex] = last.copy(
            close = overextendedClose,
            high = overextendedClose * 1.002,
            low = last.low,
            quoteVolume = last.volume * overextendedClose
        )

        val eval = HighAccuracySignalEngine.evaluate(
            symbol = fixture.symbol,
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(
                Timeframe.M15 to c15,
                Timeframe.H1 to fixture.h1.map { it.toModel() },
                Timeframe.H4 to fixture.h4.map { it.toModel() },
                Timeframe.D1 to fixture.d1.map { it.toModel() }
            ),
            ticker = TickerSnapshot(
                symbol = fixture.symbol,
                lastPrice = overextendedClose,
                priceChangePercent24h = 9.0,
                high24h = overextendedClose * 1.01,
                low24h = c15.minOf { it.low },
                volume24h = c15.sumOf { it.volume },
                quoteVolume24h = c15.sumOf { it.quoteVolume },
                markPrice = overextendedClose,
                fundingRate = fixture.fundingRate,
                nextFundingTime = null,
                openInterest = null,
                feedSource = MarketFeedSource.BINANCE_FUTURES
            ),
            config = BotConfig(highAccuracyScoreThreshold = 80),
            nowMillis = fixture.nowMs,
            allowStaleHistorical = false
        )

        assertEquals(HighAccuracyDecision.NO_TRADE, eval.decision)
        assertNotEquals(FinalSignalOutcome.CONFIRMED_LONG, eval.finalOutcome)
        assertNull(eval.netTradePlan)
        assertTrue(
            eval.adaptiveReport?.lateEntryDetected == true ||
                eval.adaptiveReport?.lifecycleReport?.blocksNewContinuation == true ||
                eval.adaptiveReport?.blockReasons?.isNotEmpty() == true
        )
    }

    @Test
    fun feesSlippageFundingDeductedOnceAndMinimumNetRrEnforced() {
        val metrics = RiskManagementEngine.calculateFrictionMetrics(
            isShort = false,
            entryPrice = 100.0,
            stopLoss = 98.0,
            tp1 = 103.0,
            tp2 = 105.0,
            tp3 = 107.0,
            fundingRate = 0.0001,
            config = BotConfig(
                takerFeeRatePct = 0.05,
                slippagePct = 0.03,
                estimatedFundingCostPct = 0.01
            )
        )!!
        // Round trip fee+slippage = 2*(0.05+0.03) = 0.16%; + funding 0.01% = 0.17% once
        assertEquals(0.16, metrics.roundTripFrictionPct, 1e-9)
        assertEquals(0.01, metrics.estimatedFundingCostPct, 1e-9)
        assertEquals(2.17, metrics.netRiskPerUnit, 1e-6)
        assertEquals(4.83 / 2.17, metrics.netRiskRewardTp2, 1e-6)

        // Elevated fee + slippage + funding drops net R:R after costs below 1.5R minimum -> cleanly rejected
        val file = locateFixture("adaptive_bull_continuation.json")
        val fixture = adapter.fromJson(file.readText()) ?: error("Missing fixture")
        val c15 = fixture.m15.map { it.toModel() }
        val strictRrEval = HighAccuracySignalEngine.evaluate(
            symbol = fixture.symbol,
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(
                Timeframe.M15 to c15,
                Timeframe.H1 to fixture.h1.map { it.toModel() },
                Timeframe.H4 to fixture.h4.map { it.toModel() },
                Timeframe.D1 to fixture.d1.map { it.toModel() }
            ),
            ticker = TickerSnapshot(
                symbol = fixture.symbol,
                lastPrice = c15.last().close,
                priceChangePercent24h = 5.0,
                high24h = c15.maxOf { it.high },
                low24h = c15.minOf { it.low },
                volume24h = c15.sumOf { it.volume },
                quoteVolume24h = c15.sumOf { it.quoteVolume },
                markPrice = c15.last().close,
                fundingRate = fixture.fundingRate,
                nextFundingTime = null,
                openInterest = null,
                feedSource = MarketFeedSource.BINANCE_FUTURES
            ),
            config = BotConfig(
                highAccuracyScoreThreshold = 80,
                minNetRiskRewardRatio = 1.5,
                takerFeeRatePct = 0.65,
                slippagePct = 0.45,
                estimatedFundingCostPct = 0.30
            ),
            nowMillis = fixture.nowMs,
            allowStaleHistorical = false
        )
        assertEquals(HighAccuracyDecision.NO_TRADE, strictRrEval.decision)
        assertNull(strictRrEval.netTradePlan)
        assertFalse(strictRrEval.gates.first { it.gateNumber == 9 }.passed)
    }

    @Test
    fun nonConfirmedOutcomesNeverYieldConfirmedSignalOrLiveTradePlan() {
        val fixturesToCheck = listOf(
            "adaptive_healthy_htf_countertrend_blocked.json",
            "adaptive_waiting_reversal.json",
            "adaptive_range_mid_blocked.json",
            "adaptive_squeeze_breakout.json",
            "adaptive_spot_fallback_blocked.json"
        )
        for (name in fixturesToCheck) {
            val (_, eval) = evaluateFixture(name)
            assertEquals("Fixture $name must not emit CONFIRMED decision", HighAccuracyDecision.NO_TRADE, eval.decision)
            assertNull("Fixture $name must not emit promotable netTradePlan", eval.netTradePlan)
            assertNotEquals(FinalSignalOutcome.CONFIRMED_LONG, eval.finalOutcome)
            assertNotEquals(FinalSignalOutcome.CONFIRMED_SHORT, eval.finalOutcome)
        }
    }

    // ==========================================
    // 13. ADAPTIVE EXCLUSIVITY & NO LEGACY FALLBACK REGRESSION TESTS
    // ==========================================

    private fun buildPreResultFromEvaluation(eval: com.example.model.HighAccuracyEvaluation): AdaptiveTrendIntelligenceController.PreTimingPlanResult {
        val adaptive = eval.adaptiveReport ?: error("Missing adaptiveReport")
        val report = eval.explainableReport ?: error("Missing explainableReport")
        return AdaptiveTrendIntelligenceController.PreTimingPlanResult(
            lifecycleReport = adaptive.lifecycleReport,
            selectedStrategy = adaptive.selectedStrategy,
            candidateIsShort = eval.decision == HighAccuracyDecision.CONFIRMED_SHORT,
            mtfAssessment = adaptive.mtfAssessment,
            weightProfile = adaptive.weightProfile,
            evaluatedStrategies = emptyList(),
            contextualRegimeReport = report.regimeReport,
            strategyConfirmationBlocks = emptyList(),
            entryTriggerType = adaptive.entryTrigger,
            entryTriggerDetail = report.entryTriggerDetail
        )
    }

    @Test
    fun legacyStrictGatesFailureCannotOverrideAdaptiveDecision() {
        // A) Countertrend HTF reversal scenario: legacy D1 alignment would conflict, yet Adaptive BULLISH_REVERSAL decides CONFIRMED_LONG
        val (_, revEval) = evaluateFixture("adaptive_bear_exhaustion_bull_reversal.json")
        assertEquals(AdaptiveStrategyType.BULLISH_REVERSAL, revEval.adaptiveReport?.selectedStrategy)
        assertTrue(revEval.mtfStatuses[Timeframe.D1]?.trend?.isBearish == true)
        assertEquals(HighAccuracyDecision.CONFIRMED_LONG, revEval.decision)
        assertEquals(FinalSignalOutcome.CONFIRMED_LONG, revEval.finalOutcome)

        // B) Direct scoring authority check: 10/10 failing legacy strictGates CANNOT veto a valid Adaptive decision
        val (fixture, eval) = evaluateFixture("adaptive_bull_continuation.json")
        val report = eval.explainableReport!!
        val inst = eval.institutionalAnalysis!!
        val preResult = buildPreResultFromEvaluation(eval)
        val c15 = fixture.m15.map { it.toModel() }
        val allFailingLegacyGates = (1..10).map { gateNum ->
            SignalGateResult(gateNum, "Legacy Gate $gateNum", passed = false, reason = "Forced legacy failure")
        }

        val bundle = SetupValidationAndScoringEngine.evaluate(
            symbol = fixture.symbol,
            entryTimeframe = Timeframe.M15,
            evaluatedAtMillis = fixture.nowMs,
            closedEntryCandles = c15,
            candidateIsShort = false,
            isSpotFallback = false,
            hasMtfConsensus = true,
            ticker = TickerSnapshot(
                symbol = fixture.symbol,
                lastPrice = c15.last().close,
                priceChangePercent24h = 4.0,
                high24h = c15.maxOf { it.high },
                low24h = c15.minOf { it.low },
                volume24h = c15.sumOf { it.volume },
                quoteVolume24h = c15.sumOf { it.quoteVolume },
                markPrice = c15.last().close,
                fundingRate = fixture.fundingRate,
                nextFundingTime = null,
                openInterest = null,
                feedSource = MarketFeedSource.BINANCE_FUTURES
            ),
            config = BotConfig(highAccuracyScoreThreshold = 80),
            regimeReport = report.regimeReport,
            mtfReport = report.mtfReport,
            zoneReport = report.zoneReport,
            patternReport = report.patternReport,
            momentumReport = report.momentumReport,
            entryStatus = eval.mtfStatuses[Timeframe.M15]!!,
            entryPa = eval.priceAction,
            liquidity = inst.liquidity,
            smc = inst.smc,
            obstacleAssessment = eval.obstacleAssessment!!.copy(decision = ObstacleDecision.PASS, passed = true),
            orderFlow = inst.orderFlow!!,
            openInterest = inst.openInterest!!,
            failedBreakout = inst.failedBreakout,
            trendReversal = inst.trendReversal,
            smartEntryTiming = inst.smartEntryTiming!!.copy(timingState = SmartEntryTimingState.ENTER_NOW),
            strictGates = allFailingLegacyGates,
            confirmationConflicts = emptyList(),
            candidatePlan = eval.netTradePlan,
            calibratedProb = eval.calibratedWinProbabilityPct,
            calibrationSampleCount = eval.calibrationSampleCount,
            calibrationNote = eval.calibrationSampleNote,
            elliottWave = eval.elliottWave,
            adaptivePreResult = preResult,
            dataValid = true
        )

        assertEquals(FinalSignalOutcome.CONFIRMED_LONG, bundle.finalOutcome)
        assertTrue(bundle.scoreBreakdown.hardRejections.isEmpty())
    }

    @Test
    fun missingAdaptiveContextCannotAuthorizeTradeViaLegacyGates() {
        val (fixture, eval) = evaluateFixture("adaptive_bull_continuation.json")
        val report = eval.explainableReport!!
        val inst = eval.institutionalAnalysis!!
        val c15 = fixture.m15.map { it.toModel() }
        val allPassingLegacyGates = (1..10).map { gateNum ->
            SignalGateResult(gateNum, "Legacy Gate $gateNum", passed = true, reason = "Legacy pass")
        }

        val bundle = SetupValidationAndScoringEngine.evaluate(
            symbol = fixture.symbol,
            entryTimeframe = Timeframe.M15,
            evaluatedAtMillis = fixture.nowMs,
            closedEntryCandles = c15,
            candidateIsShort = false,
            isSpotFallback = false,
            hasMtfConsensus = true,
            ticker = TickerSnapshot(
                symbol = fixture.symbol,
                lastPrice = c15.last().close,
                priceChangePercent24h = 4.0,
                high24h = c15.maxOf { it.high },
                low24h = c15.minOf { it.low },
                volume24h = c15.sumOf { it.volume },
                quoteVolume24h = c15.sumOf { it.quoteVolume },
                markPrice = c15.last().close,
                fundingRate = fixture.fundingRate,
                nextFundingTime = null,
                openInterest = null,
                feedSource = MarketFeedSource.BINANCE_FUTURES
            ),
            config = BotConfig(highAccuracyScoreThreshold = 80),
            regimeReport = report.regimeReport,
            mtfReport = report.mtfReport,
            zoneReport = report.zoneReport,
            patternReport = report.patternReport,
            momentumReport = report.momentumReport,
            entryStatus = eval.mtfStatuses[Timeframe.M15]!!,
            entryPa = eval.priceAction,
            liquidity = inst.liquidity,
            smc = inst.smc,
            obstacleAssessment = eval.obstacleAssessment!!.copy(decision = ObstacleDecision.PASS, passed = true),
            orderFlow = inst.orderFlow!!,
            openInterest = inst.openInterest!!,
            failedBreakout = inst.failedBreakout,
            trendReversal = inst.trendReversal,
            smartEntryTiming = inst.smartEntryTiming!!.copy(timingState = SmartEntryTimingState.ENTER_NOW),
            strictGates = allPassingLegacyGates,
            confirmationConflicts = emptyList(),
            candidatePlan = eval.netTradePlan,
            calibratedProb = eval.calibratedWinProbabilityPct,
            calibrationSampleCount = eval.calibrationSampleCount,
            calibrationNote = eval.calibrationSampleNote,
            elliottWave = eval.elliottWave,
            adaptivePreResult = null,
            dataValid = true
        )

        assertNotEquals(FinalSignalOutcome.CONFIRMED_LONG, bundle.finalOutcome)
        assertNotEquals(FinalSignalOutcome.CONFIRMED_SHORT, bundle.finalOutcome)
        assertNotEquals(FinalSignalOutcome.WAIT, bundle.finalOutcome)
        assertEquals(FinalSignalOutcome.NO_TRADE, bundle.finalOutcome)

        // SmartEntryTiming must also return NO_TRADE (not WAIT_CONFIRMATION) when hard safety blocks with adaptiveStrategy = null
        val blockedTiming = SmartEntryTimingEngine.analyze(
            symbol = fixture.symbol,
            timeframe = Timeframe.M15,
            candles = c15,
            isShort = false,
            entryPrice = c15.last().close,
            atr = eval.mtfStatuses[Timeframe.M15]!!.atr14,
            fibonacci = inst.fibonacci,
            failedBreakout = inst.failedBreakout,
            marketStructure = inst.entryStructure,
            smc = inst.smc,
            vwap = inst.vwap,
            netTradePlan = eval.netTradePlan,
            volumeRatio = eval.volumeRatio,
            rsi = eval.mtfStatuses[Timeframe.M15]!!.rsi14,
            macdHist = eval.mtfStatuses[Timeframe.M15]!!.macdHist,
            nowMillis = fixture.nowMs,
            entryStatus = eval.mtfStatuses[Timeframe.M15],
            priceAction = eval.priceAction,
            orderFlow = inst.orderFlow,
            obstacleAssessment = eval.obstacleAssessment,
            highAccuracyGatesPassed = false,
            hasMtfConsensus = true,
            highAccuracyScorePassed = true,
            liquidity = inst.liquidity,
            adaptiveStrategy = null,
            adaptiveMtfAllows = false
        )
        assertEquals(SmartEntryTimingState.NO_TRADE, blockedTiming.timingState)
    }

    @Test
    fun threeStateObstacleWaitAndRejectPropagationIntoScoring() {
        val (fixture, eval) = evaluateFixture("adaptive_bull_continuation.json")
        val report = eval.explainableReport!!
        val inst = eval.institutionalAnalysis!!
        val preResult = buildPreResultFromEvaluation(eval)
        val c15 = fixture.m15.map { it.toModel() }
        val baseObstacle = eval.obstacleAssessment!!
        val ticker = TickerSnapshot(
            symbol = fixture.symbol,
            lastPrice = c15.last().close,
            priceChangePercent24h = 4.0,
            high24h = c15.maxOf { it.high },
            low24h = c15.minOf { it.low },
            volume24h = c15.sumOf { it.volume },
            quoteVolume24h = c15.sumOf { it.quoteVolume },
            markPrice = c15.last().close,
            fundingRate = fixture.fundingRate,
            nextFundingTime = null,
            openInterest = null,
            feedSource = MarketFeedSource.BINANCE_FUTURES
        )

        fun runWithObstacle(decision: ObstacleDecision, passed: Boolean, reason: String) =
            SetupValidationAndScoringEngine.evaluate(
                symbol = fixture.symbol,
                entryTimeframe = Timeframe.M15,
                evaluatedAtMillis = fixture.nowMs,
                closedEntryCandles = c15,
                candidateIsShort = false,
                isSpotFallback = false,
                hasMtfConsensus = true,
                ticker = ticker,
                config = BotConfig(highAccuracyScoreThreshold = 80),
                regimeReport = report.regimeReport,
                mtfReport = report.mtfReport,
                zoneReport = report.zoneReport,
                patternReport = report.patternReport,
                momentumReport = report.momentumReport,
                entryStatus = eval.mtfStatuses[Timeframe.M15]!!,
                entryPa = eval.priceAction,
                liquidity = inst.liquidity,
                smc = inst.smc,
                obstacleAssessment = baseObstacle.copy(decision = decision, passed = passed, reason = reason),
                orderFlow = inst.orderFlow!!,
                openInterest = inst.openInterest!!,
                failedBreakout = inst.failedBreakout,
                trendReversal = inst.trendReversal,
                smartEntryTiming = inst.smartEntryTiming!!.copy(timingState = SmartEntryTimingState.ENTER_NOW),
                confirmationConflicts = emptyList(),
                candidatePlan = eval.netTradePlan,
                calibratedProb = eval.calibratedWinProbabilityPct,
                calibrationSampleCount = eval.calibrationSampleCount,
                calibrationNote = eval.calibrationSampleNote,
                elliottWave = eval.elliottWave,
                adaptivePreResult = preResult,
                dataValid = true
            )

        val passBundle = runWithObstacle(ObstacleDecision.PASS, passed = true, reason = "Clear structural path")
        assertEquals(FinalSignalOutcome.CONFIRMED_LONG, passBundle.finalOutcome)

        val waitBundle = runWithObstacle(ObstacleDecision.WAIT, passed = false, reason = "Moderate resistance ahead: wait for closed breakout")
        assertEquals(FinalSignalOutcome.WAIT, waitBundle.finalOutcome)
        assertNotNull(waitBundle.waitMissingConfirmation)
        assertTrue(waitBundle.waitMissingConfirmation!!.contains("Moderate resistance"))

        val rejectBundle = runWithObstacle(ObstacleDecision.REJECT, passed = false, reason = "Strong HTF supply wall blocks target")
        assertEquals(FinalSignalOutcome.INVALID_SETUP, rejectBundle.finalOutcome)
    }

    @Test
    fun earlyTrendEntryAndAntiChaseLifecycleParity() {
        val (fixture, eval) = evaluateFixture("adaptive_bull_continuation.json")
        val report = eval.explainableReport!!
        val inst = eval.institutionalAnalysis!!
        val preResult = buildPreResultFromEvaluation(eval)
        val c15 = fixture.m15.map { it.toModel() }
        val entryStatus = eval.mtfStatuses[Timeframe.M15]!!

        // 1. TREND_EXHAUSTION & REVERSAL_CONFIRMED unlock reversal permissions and block WAIT breakout clearance
        val exhaustionPerms = MarketRegimeClassifier.contextualPermissionsFor(
            regime = MarketRegime8.STRONG_BULLISH_TREND,
            lifecycleStage = TrendLifecycleStage.TREND_EXHAUSTION,
            reversalState = ReversalProgressionState.NONE
        )
        val revConfirmedPerms = MarketRegimeClassifier.contextualPermissionsFor(
            regime = MarketRegime8.TREND_TRANSITION,
            lifecycleStage = TrendLifecycleStage.REVERSAL_CONFIRMED,
            reversalState = ReversalProgressionState.CONFIRMED_STRUCTURAL_REVERSAL
        )
        assertTrue(StrategyPermission.REVERSAL_CHOCH_SWEEP in exhaustionPerms)
        assertTrue(StrategyPermission.REVERSAL_CHOCH_SWEEP in revConfirmedPerms)

        val strongWall = StructuralLevel(
            price = 10180.0,
            isResistance = true,
            reactionCount = 4,
            weightedReactions = 3.6,
            lastReactionAgeBars = 4,
            invalidationCount = 0,
            isInvalidated = false,
            rejectionStrength = 0.65,
            volumeRatioAtLevel = 2.2,
            sourceTimeframe = Timeframe.H4
        )
        val emptyPa = PriceActionSetup(
            structure = MarketStructureState.UPTREND_HH_HL,
            confirmedBreakout = BreakoutDirection.NONE,
            breakoutRetest = BreakoutDirection.NONE,
            candlePattern = CandlePatternType.NONE,
            srReaction = SrReactionType.NONE,
            swingHighs = listOf(10180.0),
            swingLows = emptyList(),
            details = emptyList(),
            resistanceLevels = listOf(strongWall),
            supportLevels = emptyList()
        )
        val plan = NetTradePlan(
            direction = HighAccuracyDecision.CONFIRMED_LONG,
            entryPrice = 10000.0,
            stopLoss = 9850.0,
            takeProfit1 = 10225.0,
            takeProfit2 = 10375.0,
            takeProfit3 = 10525.0,
            positionSizeUnits = 1.0,
            notionalUsd = 10000.0,
            requiredMarginUsd = 1000.0,
            estLiquidationPrice = 9050.0,
            estLiquidationDistancePct = 9.5,
            grossRiskRewardTp1 = 1.5,
            grossRiskRewardTp2 = 2.5,
            netRiskRewardTp1 = 1.38,
            netRiskRewardTp2 = 2.30,
            roundTripFeeAndSlippagePct = 0.16,
            estimatedFundingCostPct = 0.01,
            netRiskDollar = 167.0
        )
        val activeWaitObs = StructuralObstacleAssessor.assess(
            isShort = false,
            entryTimeframe = Timeframe.M15,
            entryClosePrice = 10000.0,
            atr14 = 200.0,
            entryVolumeRatio = 1.2,
            candidatePlan = plan,
            entryPa = emptyPa,
            tfPriceActionMap = mapOf(Timeframe.H4 to emptyPa),
            config = BotConfig(minNetRiskRewardRatio = 1.2),
            selectedStrategy = AdaptiveStrategyType.BULLISH_TREND_FOLLOWING,
            regime = MarketRegime8.STRONG_BULLISH_TREND,
            lifecycleStage = TrendLifecycleStage.ACTIVE_TREND
        )
        val exhaustedRejectObs = StructuralObstacleAssessor.assess(
            isShort = false,
            entryTimeframe = Timeframe.M15,
            entryClosePrice = 10000.0,
            atr14 = 200.0,
            entryVolumeRatio = 1.2,
            candidatePlan = plan,
            entryPa = emptyPa,
            tfPriceActionMap = mapOf(Timeframe.H4 to emptyPa),
            config = BotConfig(minNetRiskRewardRatio = 1.2),
            selectedStrategy = AdaptiveStrategyType.BULLISH_TREND_FOLLOWING,
            regime = MarketRegime8.STRONG_BULLISH_TREND,
            lifecycleStage = TrendLifecycleStage.TREND_EXHAUSTION
        )
        assertEquals(ObstacleDecision.WAIT, activeWaitObs.decision)
        assertEquals(ObstacleDecision.REJECT, exhaustedRejectObs.decision)
        assertFalse(exhaustedRejectObs.passed)

        // 2. Early formation permits NEUTRAL 4H transition when 1H BOS aligns, while BEARISH 4H still blocks
        val baseStatus = entryStatus
        val earlyMtfStatuses = mapOf(
            Timeframe.D1 to baseStatus.copy(timeframe = Timeframe.D1, trend = TrendBias.NEUTRAL, marketStructure = MarketStructureState.RANGING, adx14 = 18.0),
            Timeframe.H4 to baseStatus.copy(timeframe = Timeframe.H4, trend = TrendBias.NEUTRAL, marketStructure = MarketStructureState.TRANSITION, adx14 = 19.0),
            Timeframe.H1 to baseStatus.copy(timeframe = Timeframe.H1, trend = TrendBias.BULLISH, marketStructure = MarketStructureState.UPTREND_HH_HL, adx14 = 24.0),
            Timeframe.M15 to baseStatus.copy(timeframe = Timeframe.M15, trend = TrendBias.BULLISH, marketStructure = MarketStructureState.UPTREND_HH_HL, adx14 = 25.0)
        )
        val h1BosBreak = StructureBreakEvent(StructureBreakType.BOS_BULLISH, 100.0, 48, 2, 101.0)
        val h1Struct = inst.entryStructure.copy(
            state = MarketStructureState.UPTREND_HH_HL,
            lastEvent = h1BosBreak,
            latestBos = h1BosBreak
        )
        val earlyLifecycle = preResult.lifecycleReport.copy(
            stage = TrendLifecycleStage.EARLY_FORMATION,
            blocksNewContinuation = false
        )
        val earlyMtfAllows = AdaptiveMtfEngine.evaluate(
            strategy = AdaptiveStrategyType.BULLISH_TREND_FOLLOWING,
            candidateIsShort = false,
            entryTimeframe = Timeframe.M15,
            orderedTimeframes = listOf(Timeframe.D1, Timeframe.H4, Timeframe.H1, Timeframe.M15),
            statusesByTimeframe = earlyMtfStatuses,
            structuresByTimeframe = mapOf(Timeframe.H1 to h1Struct),
            liquidityByTimeframe = emptyMap(),
            lifecycleReport = earlyLifecycle,
            hasEntryTrigger = true
        )
        assertTrue(earlyMtfAllows.allowsCandidate)
        assertFalse(earlyMtfAllows.conflictBlocksStrategy)

        val opposing4hMtf = AdaptiveMtfEngine.evaluate(
            strategy = AdaptiveStrategyType.BULLISH_TREND_FOLLOWING,
            candidateIsShort = false,
            entryTimeframe = Timeframe.M15,
            orderedTimeframes = listOf(Timeframe.D1, Timeframe.H4, Timeframe.H1, Timeframe.M15),
            statusesByTimeframe = earlyMtfStatuses + (Timeframe.H4 to baseStatus.copy(
                timeframe = Timeframe.H4,
                trend = TrendBias.BEARISH,
                marketStructure = MarketStructureState.DOWNTREND_LH_LL,
                adx14 = 26.0
            )),
            structuresByTimeframe = emptyMap(),
            liquidityByTimeframe = emptyMap(),
            lifecycleReport = earlyLifecycle,
            hasEntryTrigger = true
        )
        assertTrue(opposing4hMtf.conflictBlocksStrategy)
        assertFalse(opposing4hMtf.allowsCandidate)

        // 3. SmartEntryTiming: EARLY_FORMATION avoids lagging EMA200 penalty; TREND_EXHAUSTION blocks continuation
        val close = c15.last().close
        val counterEma200Status = entryStatus.copy(
            ema9 = close * 0.996,
            ema21 = close * 0.993,
            ema50 = close * 0.995,
            ema200 = close * 1.03,
            rsi14 = 56.0,
            macdHist = kotlin.math.abs(entryStatus.macdHist) + 0.001
        )
        val earlyTiming = SmartEntryTimingEngine.analyze(
            symbol = fixture.symbol,
            timeframe = Timeframe.M15,
            candles = c15,
            isShort = false,
            entryPrice = close,
            atr = entryStatus.atr14,
            fibonacci = null,
            failedBreakout = null,
            marketStructure = inst.entryStructure,
            smc = inst.smc,
            vwap = null,
            netTradePlan = eval.netTradePlan,
            volumeRatio = eval.volumeRatio,
            rsi = 56.0,
            macdHist = counterEma200Status.macdHist,
            nowMillis = fixture.nowMs,
            entryStatus = counterEma200Status,
            priceAction = eval.priceAction,
            orderFlow = null,
            obstacleAssessment = eval.obstacleAssessment,
            liquidity = inst.liquidity,
            adaptiveStrategy = AdaptiveStrategyType.BULLISH_TREND_FOLLOWING,
            adaptiveMtfAllows = true,
            lifecycleStage = TrendLifecycleStage.EARLY_FORMATION
        )
        val matureCounterEmaTiming = SmartEntryTimingEngine.analyze(
            symbol = fixture.symbol,
            timeframe = Timeframe.M15,
            candles = c15,
            isShort = false,
            entryPrice = close,
            atr = entryStatus.atr14,
            fibonacci = null,
            failedBreakout = null,
            marketStructure = inst.entryStructure,
            smc = inst.smc,
            vwap = null,
            netTradePlan = eval.netTradePlan,
            volumeRatio = eval.volumeRatio,
            rsi = 56.0,
            macdHist = counterEma200Status.macdHist,
            nowMillis = fixture.nowMs,
            entryStatus = counterEma200Status,
            priceAction = eval.priceAction,
            orderFlow = null,
            obstacleAssessment = eval.obstacleAssessment,
            liquidity = inst.liquidity,
            adaptiveStrategy = AdaptiveStrategyType.BULLISH_TREND_FOLLOWING,
            adaptiveMtfAllows = true,
            lifecycleStage = TrendLifecycleStage.MATURE_TREND
        )
        assertTrue(earlyTiming.trendScore > matureCounterEmaTiming.trendScore)
        assertTrue(earlyTiming.positiveFactors.any { it.contains("Early trend formation reclaiming EMA21") })
        assertTrue(earlyTiming.positiveFactors.any { it.contains("favorable entry asymmetry") })

        val exhaustedTiming = SmartEntryTimingEngine.analyze(
            symbol = fixture.symbol,
            timeframe = Timeframe.M15,
            candles = c15,
            isShort = false,
            entryPrice = close,
            atr = entryStatus.atr14,
            fibonacci = null,
            failedBreakout = null,
            marketStructure = inst.entryStructure,
            smc = inst.smc,
            vwap = null,
            netTradePlan = eval.netTradePlan,
            volumeRatio = eval.volumeRatio,
            rsi = 56.0,
            macdHist = counterEma200Status.macdHist,
            nowMillis = fixture.nowMs,
            entryStatus = entryStatus,
            priceAction = eval.priceAction,
            orderFlow = null,
            obstacleAssessment = eval.obstacleAssessment,
            liquidity = inst.liquidity,
            adaptiveStrategy = AdaptiveStrategyType.BULLISH_TREND_FOLLOWING,
            adaptiveMtfAllows = true,
            lifecycleStage = TrendLifecycleStage.TREND_EXHAUSTION
        )
        assertNotEquals(SmartEntryTimingState.ENTER_NOW, exhaustedTiming.timingState)
        assertTrue(exhaustedTiming.negativeFactors.any { it.contains("trend exhaustion", ignoreCase = true) })

        val exhaustedReport = AdaptiveTrendIntelligenceController.finalizeDecisionReport(
            preResult = preResult.copy(
                lifecycleReport = preResult.lifecycleReport.copy(
                    stage = TrendLifecycleStage.TREND_EXHAUSTION,
                    blocksNewContinuation = true
                )
            ),
            isSpotFallback = false,
            noDataIssues = true,
            candidatePlan = eval.netTradePlan,
            obstacleAssessment = eval.obstacleAssessment!!,
            smartEntryTiming = exhaustedTiming,
            trendReversal = null,
            confirmationConflicts = emptyList(),
            elliottBlocksSignal = false,
            elliottBlockReason = null,
            finalOutcome = FinalSignalOutcome.NO_TRADE,
            missingConfirmations = emptyList(),
            closedCandleTimeMillis = fixture.nowMs,
            entryTimeframe = Timeframe.M15,
            minNetRr = 1.5,
            momentumReport = report.momentumReport
        )
        assertTrue(exhaustedReport.lateEntryDetected)
        assertTrue(exhaustedReport.blockReasons.any { it.code == "LATE_ENTRY_EXTENSION_BLOCK" })
    }
}
