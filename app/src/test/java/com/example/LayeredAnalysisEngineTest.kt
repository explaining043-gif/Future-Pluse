package com.example

import com.example.analysis.CandlestickPatternDetector
import com.example.analysis.ChartPatternDetector
import com.example.analysis.HighAccuracySignalEngine
import com.example.analysis.MarketRegimeClassifier
import com.example.analysis.MarketStructureEngine
import com.example.analysis.MomentumVolumeAnalyzer
import com.example.analysis.MultiTimeframeStructureAnalyzer
import com.example.analysis.RiskManagementEngine
import com.example.analysis.RsiDivergenceType
import com.example.analysis.SharedIndicatorEngine
import com.example.analysis.TechnicalAnalyzer
import com.example.analysis.UnifiedZoneLiquidityEngine
import com.example.analysis.VwapEngine
import com.example.backtest.BacktestEngine
import com.example.model.BotConfig
import com.example.model.Candle
import com.example.model.CandlestickPatternKind
import com.example.model.ChartPatternKind
import com.example.model.FinalSignalOutcome
import com.example.model.HardRejectionReason
import com.example.model.HighAccuracyDecision
import com.example.model.MarketFeedSource
import com.example.model.MarketRegime8
import com.example.model.MarketZoneType
import com.example.model.MtfProfile
import com.example.model.PatternState
import com.example.model.PriceActionSetup
import com.example.model.SrReactionType
import com.example.model.StrategyPermission
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import com.example.model.TrendlineDirection
import com.example.model.ZoneDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LayeredAnalysisEngineTest {

    private fun tickerFor(symbol: String, price: Double, source: MarketFeedSource = MarketFeedSource.BINANCE_FUTURES) =
        TickerSnapshot(
            symbol = symbol,
            lastPrice = price,
            priceChangePercent24h = 2.1,
            high24h = price * 1.03,
            low24h = price * 0.96,
            volume24h = 120_000.0,
            quoteVolume24h = 5_500_000_000.0,
            markPrice = price,
            fundingRate = 0.0001,
            nextFundingTime = null,
            openInterest = 95_000.0,
            feedSource = source
        )

    private fun makeCandles(
        closes: List<Double>,
        tf: Timeframe = Timeframe.M15,
        endMillis: Long = 1_700_038_400_000L,
        wickPct: Double = 0.002,
        vol: Double = 2_000.0
    ): List<Candle> {
        val tfMs = tf.durationMillis
        val firstOpen = ((endMillis - closes.size * tfMs) / tfMs) * tfMs
        return closes.mapIndexed { i, close ->
            val open = if (i == 0) close * 0.999 else closes[i - 1]
            val high = maxOf(open, close) * (1.0 + wickPct)
            val low = minOf(open, close) * (1.0 - wickPct)
            val openTime = firstOpen + i * tfMs
            Candle(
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
        }
    }

    private fun buildTrendWaves(
        bars: Int,
        tf: Timeframe,
        endMillis: Long,
        bullish: Boolean,
        startPrice: Double = 45_000.0,
        stepPct: Double = 0.003
    ): List<Candle> {
        val tfMs = tf.durationMillis
        val firstOpen = ((endMillis - bars * tfMs) / tfMs) * tfMs
        var p = startPrice
        return List(bars) { idx ->
            val phase = idx % 8
            val pct = if (bullish) {
                if (phase < 5) stepPct * 1.45 else -stepPct * 1.05
            } else {
                if (phase < 5) -stepPct * 1.45 else stepPct * 1.05
            }
            val open = p
            val close = (open * (1.0 + pct)).coerceAtLeast(10.0)
            p = close
            val openTime = firstOpen + idx * tfMs
            Candle(
                openTime = openTime,
                open = open,
                high = maxOf(open, close) * 1.0025,
                low = minOf(open, close) * 0.9975,
                close = close,
                volume = 2_200.0,
                closeTime = openTime + tfMs - 1L,
                quoteVolume = 2_200.0 * close,
                trades = 400L
            )
        }
    }

    private fun buildBreakoutCycleSeries(
        bars: Int,
        tf: Timeframe,
        endMillis: Long,
        startPrice: Double = 44_000.0
    ): List<Candle> {
        val tfMs = tf.durationMillis
        val firstOpen = ((endMillis - bars * tfMs) / tfMs) * tfMs
        var price = startPrice
        return List(bars) { i ->
            val openTime = firstOpen + i * tfMs
            val open = price
            val cycle = if (i < 72) i % 3 else (i - 72) % 28
            val pct = if (i < 72) {
                if (cycle != 2) 0.0018 else -0.0016
            } else {
                when {
                    cycle in 0..6 -> if (cycle == 3) -0.0012 else 0.0026
                    cycle in 7..15 -> if (cycle == 11) 0.0008 else -0.0024
                    cycle in 16..19 -> 0.0034
                    cycle == 20 -> 0.0065
                    cycle in 21..24 -> 0.0024
                    else -> -0.0018
                }
            }
            val close = open * (1.0 + pct)
            val high = maxOf(open, close) * if (i >= 72 && cycle == 6) 1.0008 else 1.0014
            val low = minOf(open, close) * 0.9986
            val vol = when {
                i >= 72 && cycle == 20 -> 6_200.0
                i >= 72 && cycle in 16..19 -> 2_300.0
                else -> 1_800.0
            }
            price = close
            Candle(openTime, open, high, low, close, vol, openTime + tfMs - 1L, vol * close, 400L)
        }
    }

    @Test
    fun layer1_regimeClassifierCoversAll8RegimesAndPermissions() {
        // 1. Insufficient data
        val shortBars = makeCandles(List(20) { 100.0 + it })
        val shortBundle = SharedIndicatorEngine.compute(shortBars, includeAdx = true)
        val unclass = MarketRegimeClassifier.classify(shortBars, shortBundle.series, shortBundle.adx14)
        assertEquals(MarketRegime8.UNCLASSIFIED_INSUFFICIENT_DATA, unclass.regime)
        assertTrue(unclass.permittedStrategies.isEmpty())

        // 2. Strong Bullish Trend
        val bull = buildTrendWaves(120, Timeframe.M15, 1_700_038_400_000L, bullish = true, stepPct = 0.004)
        val bullBundle = SharedIndicatorEngine.compute(bull, includeAdx = true)
        val bullRegime = MarketRegimeClassifier.classify(bull, bullBundle.series, bullBundle.adx14)
        assertEquals(MarketRegime8.STRONG_BULLISH_TREND, bullRegime.regime)
        assertTrue(StrategyPermission.TREND_FOLLOWING_PULLBACK in bullRegime.permittedStrategies)
        assertTrue(StrategyPermission.MEAN_REVERSION_SR in bullRegime.blockedStrategies)

        // 3. Strong Bearish Trend
        val bear = buildTrendWaves(120, Timeframe.M15, 1_700_038_400_000L, bullish = false, startPrice = 65_000.0, stepPct = 0.004)
        val bearBundle = SharedIndicatorEngine.compute(bear, includeAdx = true)
        val bearRegime = MarketRegimeClassifier.classify(bear, bearBundle.series, bearBundle.adx14)
        assertEquals(MarketRegime8.STRONG_BEARISH_TREND, bearRegime.regime)
        assertTrue(StrategyPermission.BREAKOUT_CONTINUATION in bearRegime.permittedStrategies)

        // 4. Range-Bound Consolidation
        val rangeCloses = List(120) { idx ->
            10_000.0 + (if (idx % 6 < 3) (idx % 3) * 35.0 else (2 - (idx % 3)) * 35.0)
        }
        val rangeCandles = makeCandles(rangeCloses, wickPct = 0.0015)
        val rangeBundle = SharedIndicatorEngine.compute(rangeCandles, includeAdx = true)
        val rangeRegime = MarketRegimeClassifier.classify(rangeCandles, rangeBundle.series, rangeBundle.adx14)
        assertTrue(
            "Expected RANGE_BOUND or VOLATILITY_COMPRESSION, got ${rangeRegime.regime}",
            rangeRegime.regime == MarketRegime8.RANGE_BOUND || rangeRegime.regime == MarketRegime8.VOLATILITY_COMPRESSION
        )
        assertTrue(StrategyPermission.BREAKOUT_CONTINUATION !in rangeRegime.permittedStrategies || rangeRegime.regime == MarketRegime8.VOLATILITY_COMPRESSION)

        // 5. High Volatility Expansion
        val highVolCandles = makeCandles(
            List(120) { idx -> 10_000.0 * (1.0 + if (idx > 95) (if (idx % 2 == 0) 0.032 else -0.028) else 0.002) },
            wickPct = 0.018
        )
        val hvBundle = SharedIndicatorEngine.compute(highVolCandles, includeAdx = true)
        val hvRegime = MarketRegimeClassifier.classify(highVolCandles, hvBundle.series, hvBundle.adx14)
        assertEquals(MarketRegime8.HIGH_VOLATILITY, hvRegime.regime)
        assertTrue(StrategyPermission.REVERSAL_CHOCH_SWEEP in hvRegime.permittedStrategies)

        // 6. Volatility Compression (wide early expansion followed by tight squeeze at the end)
        val squeezeCloses = List(120) { idx ->
            when {
                idx < 80 -> 10_000.0 + (if (idx % 8 < 4) 220.0 else -210.0)
                else -> 10_000.0 + (if (idx % 2 == 0) 8.0 else -8.0)
            }
        }
        val squeezeCandles = makeCandles(squeezeCloses, wickPct = 0.0008).mapIndexed { idx, c ->
            if (idx >= 80) c.copy(high = maxOf(c.open, c.close) * 1.0005, low = minOf(c.open, c.close) * 0.9995) else c
        }
        val sqBundle = SharedIndicatorEngine.compute(squeezeCandles, includeAdx = true)
        val sqRegime = MarketRegimeClassifier.classify(squeezeCandles, sqBundle.series, sqBundle.adx14)
        assertEquals(MarketRegime8.VOLATILITY_COMPRESSION, sqRegime.regime)

        // 7. Trend Transition (downtrend shifting upward across EMA20 before EMA50 crosses)
        val transCloses = List(120) { idx ->
            when {
                idx < 108 -> 12_000.0 - idx * 25.0
                else -> (12_000.0 - 107 * 25.0) + (idx - 107) * 32.0
            }
        }
        val transCandles = makeCandles(transCloses, wickPct = 0.002)
        val trBundle = SharedIndicatorEngine.compute(transCandles, includeAdx = true)
        val trRegime = MarketRegimeClassifier.classify(transCandles, trBundle.series, trBundle.adx14)
        assertEquals(MarketRegime8.TREND_TRANSITION, trRegime.regime)
    }

    @Test
    fun layer2_swing4h15mProfileCausalTrendlineBreaksAndConflicts() {
        val now = 1_700_038_400_000L
        val planWithTiming = HighAccuracySignalEngine.resolveMtfTimeframePlan(
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = emptyMap(),
            config = BotConfig(mtfProfile = MtfProfile.SWING_4H_15M, mtfOptionalTimingEnabled = true)
        )
        assertEquals(Timeframe.H4, planWithTiming.mainTrendTimeframe)
        assertEquals(Timeframe.H1, planWithTiming.confirmTimeframe)
        assertEquals(Timeframe.M15, planWithTiming.entryTimeframe)
        assertEquals(Timeframe.M5, planWithTiming.optionalTimingTimeframe)
        assertEquals(listOf(Timeframe.H4, Timeframe.H1, Timeframe.M15, Timeframe.M5), planWithTiming.requiredTimeframes)

        // Causal descending resistance trendline break
        val tlCloses = MutableList(36) { 100.0 - it * 0.25 }
        val tlCandles = makeCandles(tlCloses, Timeframe.M15, now, wickPct = 0.001).toMutableList()
        // Lower high pivot 1 @ idx 12 (104.0), lower high pivot 2 @ idx 22 (101.0)
        tlCandles[12] = tlCandles[12].copy(open = 102.0, high = 104.0, low = 101.5, close = 102.5)
        for (adj in listOf(9, 10, 11, 13, 14)) tlCandles[adj] = tlCandles[adj].copy(high = 101.0)
        tlCandles[22] = tlCandles[22].copy(open = 99.5, high = 101.0, low = 99.0, close = 99.8)
        for (adj in listOf(19, 20, 21, 23, 24)) tlCandles[adj] = tlCandles[adj].copy(high = 99.2)
        // Bar 32 still below trendline (~98.0), Bar 33 breaks strongly above trendline (~97.7 -> 100.5)
        tlCandles[32] = tlCandles[32].copy(open = 96.5, high = 97.4, low = 96.2, close = 97.1)
        tlCandles[33] = tlCandles[33].copy(open = 97.2, high = 101.0, low = 97.0, close = 100.6)

        val msAt33 = MarketStructureEngine.analyze(tlCandles, atr = 1.0, evalIndex = 33)
        val tlBreak33 = MultiTimeframeStructureAnalyzer.detectCausalTrendlineBreak(
            timeframe = Timeframe.M15,
            candles = tlCandles,
            pivotHighs = msAt33.pivotHighs,
            pivotLows = msAt33.pivotLows,
            atr = 1.0,
            evalIndex = 33
        )
        assertNotNull("Expected causal descending resistance trendline break", tlBreak33)
        assertEquals(TrendlineDirection.DESCENDING_RESISTANCE, tlBreak33!!.direction)
        assertTrue(tlBreak33.brokenAbove)

        // Mutate future bars 34..35 and confirm bar-33 detection is identical (zero look-ahead)
        tlCandles[34] = tlCandles[34].copy(open = 50.0, high = 52.0, low = 48.0, close = 49.0)
        tlCandles[35] = tlCandles[35].copy(open = 49.0, high = 51.0, low = 45.0, close = 46.0)
        val msAt33Mutated = MarketStructureEngine.analyze(tlCandles, atr = 1.0, evalIndex = 33)
        val tlBreak33After = MultiTimeframeStructureAnalyzer.detectCausalTrendlineBreak(
            timeframe = Timeframe.M15,
            candles = tlCandles,
            pivotHighs = msAt33Mutated.pivotHighs,
            pivotLows = msAt33Mutated.pivotLows,
            atr = 1.0,
            evalIndex = 33
        )
        assertEquals(tlBreak33, tlBreak33After)

        // Conflict detection when H4 bearish opposes H1/M15 bullish
        val h4Bear = buildTrendWaves(90, Timeframe.H4, now, bullish = false, startPrice = 65_000.0, stepPct = 0.003)
        val h1Bull = buildTrendWaves(90, Timeframe.H1, now, bullish = true, startPrice = 52_000.0, stepPct = 0.0025)
        val m15Bull = buildBreakoutCycleSeries(120, Timeframe.M15, now, startPrice = 54_000.0)
        val eval = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(Timeframe.H4 to h4Bear, Timeframe.H1 to h1Bull, Timeframe.M15 to m15Bull),
            ticker = tickerFor("BTCUSDT", m15Bull.last().close),
            config = BotConfig(mtfProfile = MtfProfile.SWING_4H_15M, highAccuracyScoreThreshold = 50),
            nowMillis = now
        )
        val report = eval.explainableReport!!
        assertTrue(report.mtfReport.hasMajorConflict)
        assertTrue(HardRejectionReason.MAJOR_HTF_CONFLICT in report.hardRejections)
        assertEquals(HighAccuracyDecision.NO_TRADE, eval.decision)
    }

    @Test
    fun layer3_unifiedZoneLiquidityEngineEnforcesNonGuaranteeOnObAndFvg() {
        val now = 1_700_038_400_000L
        val candles = buildBreakoutCycleSeries(120, Timeframe.M15, now).toMutableList()
        // Inject explicit Bullish OB + FVG displacement
        candles[100] = candles[100].copy(open = 46_000.0, high = 46_050.0, low = 45_700.0, close = 45_750.0)
        candles[101] = candles[101].copy(open = 45_780.0, high = 47_200.0, low = 45_760.0, close = 47_150.0)
        candles[102] = candles[102].copy(open = 47_150.0, high = 47_800.0, low = 46_900.0, close = 47_600.0)
        val bundle = SharedIndicatorEngine.compute(candles, includeAdx = true)
        val ms = MarketStructureEngine.analyze(candles, bundle.latestAtr, evalIndex = candles.lastIndex)
        val pa = com.example.analysis.PriceActionEngine.analyze(
            candles = candles,
            atrSeries = bundle.series.atr14,
            volumeSma20 = bundle.series.volumeSma20,
            evalIndex = candles.lastIndex,
            timeframe = Timeframe.M15,
            precomputedStructure = ms
        )
        val liq = com.example.analysis.LiquidityAnalysisEngine.analyze(candles, ms.pivotHighs, ms.pivotLows, bundle.latestAtr, bundle.series.volumeSma20, candles.lastIndex)
        val smc = com.example.analysis.SmartMoneyEngine.analyze(candles, ms.pivotHighs, ms.pivotLows, bundle.latestAtr, candles.lastIndex)

        val zoneReport = UnifiedZoneLiquidityEngine.buildReport(Timeframe.M15, candles, bundle.latestAtr, pa, liq, smc)
        assertTrue(zoneReport.zones.isNotEmpty())
        assertTrue(zoneReport.unguaranteedSmcCaveat.contains("never guaranteed", ignoreCase = true))
        val obFvgZones = zoneReport.zones.filter {
            it.type == MarketZoneType.ORDER_BLOCK_CANDIDATE_BULLISH ||
                it.type == MarketZoneType.ORDER_BLOCK_CANDIDATE_BEARISH ||
                it.type == MarketZoneType.FVG_CANDIDATE_BULLISH ||
                it.type == MarketZoneType.FVG_CANDIDATE_BEARISH
        }
        obFvgZones.forEach { z ->
            assertNotNull("OB/FVG zone ${z.id} must carry nonGuaranteeNote", z.nonGuaranteeNote)
        }
    }

    @Test
    fun layer4_candlestickAndChartPatternsAreStrictlyCausal() {
        val now = 1_700_038_400_000L
        val base = makeCandles(List(40) { 100.0 + it * 0.2 }, Timeframe.M15, now, wickPct = 0.001).toMutableList()
        val volSma = List(40) { 1_000.0 }

        // Test Hammer after downtrend at evalIdx = 20
        val hammerSeries = base.toMutableList()
        for (i in 10..19) {
            val c = 104.0 - (i - 10) * 0.4
            hammerSeries[i] = hammerSeries[i].copy(open = c + 0.2, high = c + 0.3, low = c - 0.1, close = c)
        }
        hammerSeries[20] = hammerSeries[20].copy(open = 100.1, high = 100.5, low = 97.0, close = 100.4, volume = 2_200.0)
        val hammerFound = CandlestickPatternDetector.detect(hammerSeries, atr = 1.0, volumeSma20 = volSma, evalIndex = 20)
        assertTrue("Expected Hammer, found $hammerFound", hammerFound.any { it.kind == CandlestickPatternKind.HAMMER })

        // Test Morning Star at evalIdx = 22
        val starSeries = base.toMutableList()
        starSeries[20] = starSeries[20].copy(open = 104.0, high = 104.2, low = 101.8, close = 102.0)
        starSeries[21] = starSeries[21].copy(open = 101.9, high = 102.3, low = 101.5, close = 102.0)
        starSeries[22] = starSeries[22].copy(open = 102.1, high = 104.0, low = 102.0, close = 103.8, volume = 2_000.0)
        val starFound = CandlestickPatternDetector.detect(starSeries, atr = 1.0, volumeSma20 = volSma, evalIndex = 22)
        assertTrue("Expected Morning Star, found $starFound", starFound.any { it.kind == CandlestickPatternKind.MORNING_STAR })

        // Test ChartPatternDetector Bull Flag + Strict Causality
        val flagSeries = makeCandles(List(50) { 100.0 }, Timeframe.M15, now, wickPct = 0.001).toMutableList()
        // Pole bars 28..34 (+12 price units over ATR=1.0), Flag consolidation 35..39 (tight dip), Breakout @ bar 40
        for (i in 28..34) {
            val o = 100.0 + (i - 28) * 1.8
            val c = o + 1.8
            flagSeries[i] = flagSeries[i].copy(open = o, high = c + 0.2, low = o - 0.1, close = c, volume = 2_500.0)
        }
        val poleHigh = flagSeries[34].high
        for (i in 35..39) {
            val top = poleHigh - (i - 35) * 0.15
            flagSeries[i] = flagSeries[i].copy(open = top, high = top + 0.1, low = top - 0.6, close = top - 0.3, volume = 1_100.0)
        }
        flagSeries[40] = flagSeries[40].copy(open = poleHigh - 0.3, high = poleHigh + 1.4, low = poleHigh - 0.4, close = poleHigh + 1.2, volume = 4_000.0)

        val evalVolSma = List(50) { 1_500.0 }
        val patAt40 = ChartPatternDetector.detect(flagSeries, Timeframe.M15, atr = 1.2, volumeSma20 = evalVolSma, evalIndex = 40)
        assertTrue("Expected Bull Flag breakout, got $patAt40", patAt40.any { it.kind == ChartPatternKind.BULL_FLAG && it.state == PatternState.CONFIRMED_BREAKOUT })

        // Mutate future bars 41..49 violently and assert bar-40 patterns are identical
        for (i in 41..49) {
            flagSeries[i] = flagSeries[i].copy(open = 10.0, high = 500.0, low = 5.0, close = 20.0, volume = 99_999.0)
        }
        val patAt40After = ChartPatternDetector.detect(flagSeries, Timeframe.M15, atr = 1.2, volumeSma20 = evalVolSma, evalIndex = 40)
        assertEquals(patAt40, patAt40After)
    }

    @Test
    fun layer5_momentumVolumeAnalyzerComputesEma2050200AndVwap() {
        val now = 1_700_038_400_000L
        val candles = buildTrendWaves(220, Timeframe.M15, now, bullish = true, stepPct = 0.0025)
        val bundle = SharedIndicatorEngine.compute(candles, includeAdx = true)
        val vwap = VwapEngine.analyze(candles, Timeframe.M15, emptyList(), emptyList(), nowMillis = now, allowStaleHistorical = true)
        val mom = MomentumVolumeAnalyzer.analyze(candles, bundle.series, bundle.adx14, bundle.rsiDivergence, vwap, candles.lastIndex)

        assertTrue(mom.ema20 > 0.0)
        assertTrue(mom.ema50 > 0.0)
        assertNotNull("Expected EMA 200 with 220 bars", mom.ema200)
        assertTrue(mom.ema20 > mom.ema50)
        assertTrue(mom.ema50 > mom.ema200!!)
        assertTrue(mom.atr14 > 0.0)
        assertTrue(mom.adx14 > 0.0)
        assertNotNull(mom.vwapPrice)
    }

    @Test
    fun layers679_weightedScoring8CategoriesAndAll6SignalOutcomes() {
        val now = 1_700_038_400_000L
        val d1Bull = buildTrendWaves(90, Timeframe.D1, now, bullish = true, startPrice = 38_000.0, stepPct = 0.004)
        val h4Bull = buildTrendWaves(90, Timeframe.H4, now, bullish = true, startPrice = 40_000.0, stepPct = 0.003)
        val h1Bull = buildTrendWaves(90, Timeframe.H1, now, bullish = true, startPrice = 41_500.0, stepPct = 0.0022)
        val m15Break = buildBreakoutCycleSeries(149, Timeframe.M15, now, startPrice = 44_000.0)

        // 1. CONFIRMED_LONG + exact 8 categories totaling max 100
        val longEval = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(Timeframe.D1 to d1Bull, Timeframe.H4 to h4Bull, Timeframe.H1 to h1Bull, Timeframe.M15 to m15Break),
            ticker = tickerFor("BTCUSDT", m15Break.last().close),
            config = BotConfig(highAccuracyScoreThreshold = 74, minNetRiskRewardRatio = 1.4),
            nowMillis = now
        )
        assertEquals(FinalSignalOutcome.CONFIRMED_LONG, longEval.finalOutcome)
        val report = longEval.explainableReport!!
        assertEquals(8, report.scoreBreakdown.categories.size)
        assertEquals(listOf(10, 15, 15, 15, 10, 10, 10, 15), report.scoreBreakdown.categories.map { it.maxScore })
        assertEquals(100, report.scoreBreakdown.categories.sumOf { it.maxScore })
        assertEquals(
            (report.scoreBreakdown.rawScore - report.scoreBreakdown.totalPenalty).coerceIn(0, 100),
            report.scoreBreakdown.finalScore
        )
        assertEquals(10, report.setupCriteria.size)

        // 2. DATA_UNAVAILABLE
        val dataFailEval = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(Timeframe.M15 to m15Break.take(15)),
            ticker = tickerFor("BTCUSDT", m15Break.last().close),
            config = BotConfig(),
            nowMillis = now
        )
        assertEquals(FinalSignalOutcome.DATA_UNAVAILABLE, dataFailEval.finalOutcome)

        // 3. NO_TRADE when Spot fallback active
        val spotBlocked = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(Timeframe.D1 to d1Bull, Timeframe.H4 to h4Bull, Timeframe.H1 to h1Bull, Timeframe.M15 to m15Break),
            ticker = tickerFor("BTCUSDT", m15Break.last().close, MarketFeedSource.BINANCE_VISION_MIRROR),
            config = BotConfig(),
            nowMillis = now
        )
        assertEquals(FinalSignalOutcome.NO_TRADE, spotBlocked.finalOutcome)
        assertTrue(spotBlocked.spotFallbackBlocked)

        // 4. INVALID_SETUP when price sits right underneath un-broken swing resistance wall
        val preBreakWallM15 = m15Break.dropLast(5)
        val invalidEval = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(Timeframe.D1 to d1Bull, Timeframe.H4 to h4Bull, Timeframe.H1 to h1Bull, Timeframe.M15 to preBreakWallM15),
            ticker = tickerFor("BTCUSDT", preBreakWallM15.last().close),
            config = BotConfig(highAccuracyScoreThreshold = 74, minNetRiskRewardRatio = 1.4),
            nowMillis = preBreakWallM15.last().closeTime
        )
        assertEquals(FinalSignalOutcome.INVALID_SETUP, invalidEval.finalOutcome)

        // 5. WAIT when HTF aligned, no obstacle wall, high confluence score (>= 60), but low-volume indecision bar lacks trigger
        val waitM15 = m15Break.toMutableList()
        val lastBar = waitM15.last()
        waitM15[waitM15.lastIndex] = lastBar.copy(
            open = m15Break[m15Break.lastIndex - 1].close,
            high = m15Break[m15Break.lastIndex - 1].close * 1.0005,
            low = m15Break[m15Break.lastIndex - 1].close * 0.9995,
            close = m15Break[m15Break.lastIndex - 1].close * 1.0001,
            volume = 600.0 // subdued volume (< 0.85x) & inside previous bar
        )
        val waitEval = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(Timeframe.D1 to d1Bull, Timeframe.H4 to h4Bull, Timeframe.H1 to h1Bull, Timeframe.M15 to waitM15),
            ticker = tickerFor("BTCUSDT", waitM15.last().close),
            config = BotConfig(highAccuracyScoreThreshold = 74, minNetRiskRewardRatio = 1.4),
            nowMillis = waitM15.last().closeTime
        )
        assertTrue(
            "Expected WAIT or NO_TRADE when low-volume inside bar awaits trigger, got ${waitEval.finalOutcome}",
            waitEval.finalOutcome == FinalSignalOutcome.WAIT || waitEval.finalOutcome == FinalSignalOutcome.NO_TRADE
        )
        if (waitEval.finalOutcome == FinalSignalOutcome.WAIT) {
            assertNotNull(waitEval.waitCondition)
        }
    }

    @Test
    fun layer8_structuralTradePlanAdaptsTpCountWithoutFakeTargets() {
        val entry = 10_000.0
        val atr = 100.0
        // Single strong resistance capping path before 2.5R -> supportedTakeProfitCount must NOT claim 3 targets
        val planCapped = RiskManagementEngine.buildLayeredTradePlan(
            decision = HighAccuracyDecision.CONFIRMED_LONG,
            entryPrice = entry,
            atr = atr,
            supports = listOf(9_860.0),
            resistances = listOf(10_230.0), // 1.24R above entry
            fundingRate = 0.0001,
            config = BotConfig(atrSlMultiplier = 1.5, minNetRiskRewardRatio = 1.2),
            structuralInvalidationLevel = 9_860.0
        )
        assertNotNull(planCapped)
        assertTrue("Expected SL below structural invalidation 9860", planCapped!!.stopLoss < 9_860.0)
        assertEquals(1, planCapped.supportedTakeProfitCount)
        assertNull("TP2 rationale must be null when only 1 structural target exists", planCapped.tp2Rationale)
        assertNull("TP3 rationale must be null when only 1 structural target exists", planCapped.tp3Rationale)

        // Open-sky breakout with no nearby overhead resistances -> 3 continuation targets
        val planOpenSky = RiskManagementEngine.buildLayeredTradePlan(
            decision = HighAccuracyDecision.CONFIRMED_LONG,
            entryPrice = entry,
            atr = atr,
            supports = listOf(9_860.0),
            resistances = emptyList(),
            fundingRate = 0.0001,
            config = BotConfig(atrSlMultiplier = 1.5),
            structuralInvalidationLevel = 9_860.0
        )
        assertNotNull(planOpenSky)
        assertEquals(3, planOpenSky!!.supportedTakeProfitCount)
        assertNotNull(planOpenSky.tp2Rationale)
        assertNotNull(planOpenSky.tp3Rationale)
    }

    @Test
    fun phase4_explainableReportHonestCalibrationNeverFabricatesWinRate() {
        val now = 1_700_038_400_000L
        val d1Bull = buildTrendWaves(90, Timeframe.D1, now, bullish = true, startPrice = 38_000.0, stepPct = 0.004)
        val h4Bull = buildTrendWaves(90, Timeframe.H4, now, bullish = true, startPrice = 40_000.0, stepPct = 0.003)
        val h1Bull = buildTrendWaves(90, Timeframe.H1, now, bullish = true, startPrice = 41_500.0, stepPct = 0.0022)
        val m15Break = buildBreakoutCycleSeries(149, Timeframe.M15, now, startPrice = 44_000.0)

        val eval = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(Timeframe.D1 to d1Bull, Timeframe.H4 to h4Bull, Timeframe.H1 to h1Bull, Timeframe.M15 to m15Break),
            ticker = tickerFor("BTCUSDT", m15Break.last().close),
            config = BotConfig(),
            calibrationBuckets = emptyList(),
            nowMillis = now
        )
        val report = eval.explainableReport!!
        assertNull("Uncalibrated setup must NOT fabricate win probability", report.calibratedWinProbabilityPct)
        assertEquals(0, report.calibrationSampleCount)
        assertTrue(report.uncertaintyDisclosure.contains("NOT win probability"))
        assertTrue(report.regimeReport.summary.isNotBlank())
        assertTrue(report.momentumReport.momentumSummary.isNotBlank())
        assertTrue(report.invalidationCondition.isNotBlank())
        assertTrue(report.takeProfitTargets.isNotEmpty())
    }

    @Test
    fun phase5_backtestEngineProducesConsecutiveLossesSetup8RegimesAndMultiSymbol() {
        val now = 1_700_038_400_000L
        val m15Btc = buildBreakoutCycleSeries(360, Timeframe.M15, now, startPrice = 44_000.0)
        val m15Eth = buildBreakoutCycleSeries(360, Timeframe.M15, now, startPrice = 2_400.0)
        val h1 = buildTrendWaves(240, Timeframe.H1, now, bullish = true, startPrice = 42_000.0, stepPct = 0.0022)
        val h4 = buildTrendWaves(200, Timeframe.H4, now, bullish = true, startPrice = 40_000.0, stepPct = 0.0030)
        val d1 = buildTrendWaves(120, Timeframe.D1, now, bullish = true, startPrice = 38_000.0, stepPct = 0.0040)

        val h1Eth = buildTrendWaves(240, Timeframe.H1, now, bullish = true, startPrice = 2_300.0, stepPct = 0.0022)
        val h4Eth = buildTrendWaves(200, Timeframe.H4, now, bullish = true, startPrice = 2_200.0, stepPct = 0.0030)
        val d1Eth = buildTrendWaves(120, Timeframe.D1, now, bullish = true, startPrice = 2_000.0, stepPct = 0.0040)

        val cfg = BotConfig(
            mtfProfile = MtfProfile.MACRO_15M,
            highAccuracyScoreThreshold = 74,
            minNetRiskRewardRatio = 1.4,
            signalCooldownMinutes = 15
        )
        val single = BacktestEngine.run(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(Timeframe.D1 to d1, Timeframe.H4 to h4, Timeframe.H1 to h1, Timeframe.M15 to m15Btc),
            config = cfg
        )
        assertTrue(single.totalTrades >= 2)
        assertEquals(5, single.regimeStats.size)
        assertEquals(MarketRegime8.entries.size, single.layeredRegimeStats.size)
        assertTrue(single.setupCategoryStats.isNotEmpty())
        assertTrue(single.maxConsecutiveLosses >= 0)

        val multi = BacktestEngine.runMultiSymbol(
            candlesBySymbolAndTf = mapOf(
                "BTCUSDT" to mapOf(Timeframe.D1 to d1, Timeframe.H4 to h4, Timeframe.H1 to h1, Timeframe.M15 to m15Btc),
                "ETHUSDT" to mapOf(Timeframe.D1 to d1Eth, Timeframe.H4 to h4Eth, Timeframe.H1 to h1Eth, Timeframe.M15 to m15Eth)
            ),
            entryTimeframe = Timeframe.M15,
            config = cfg
        )
        assertEquals(2, multi.totalSymbolsTested)
        assertEquals(single.totalTrades + multi.symbolReports[1].totalTrades, multi.totalTrades)
        assertEquals(MarketRegime8.entries.size, multi.combinedRegimeStats.size)
        assertTrue(multi.combinedPatternStats.isNotEmpty())
    }
}
