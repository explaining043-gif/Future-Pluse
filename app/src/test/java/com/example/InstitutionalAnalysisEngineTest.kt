package com.example

import com.example.analysis.HighAccuracySignalEngine
import com.example.analysis.LiquidityAnalysisEngine
import com.example.analysis.MarketStructureEngine
import com.example.analysis.SmartMoneyEngine
import com.example.analysis.TechnicalAnalyzer
import com.example.backtest.BacktestEngine
import com.example.model.BotConfig
import com.example.model.Candle
import com.example.model.DealingRangePosition
import com.example.model.HighAccuracyDecision
import com.example.model.MarketFeedSource
import com.example.model.MarketStructureState
import com.example.model.StructureBreakType
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import com.example.model.ZoneDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class InstitutionalAnalysisEngineTest {

    private fun makeSeries(
        prices: List<Double>,
        tf: Timeframe = Timeframe.M15,
        nowMillis: Long = 1_700_000_000_000L,
        vol: Double = 2_000.0
    ): List<Candle> {
        val tfMs = tf.durationMillis
        val firstOpen = nowMillis - prices.size * tfMs - 30_000L
        return prices.mapIndexed { i, close ->
            val open = if (i == 0) close * 0.999 else prices[i - 1]
            val high = maxOf(open, close) * 1.0025
            val low = minOf(open, close) * 0.9975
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
                trades = 300L
            )
        }
    }

    @Test
    fun marketStructureDetectsCausalBosAndChochWithoutLookAheadBias() {
        // Construct clear downtrend swings followed by a Bullish CHoCH break above recent LH, then continuation Bullish BOS
        val prices = listOf(
            110.0, 109.0, 108.0, 107.0, 106.0, 105.0, // 0..5 drop
            106.0, 107.0, 108.0, 107.2, 106.2, // 6..10 lower high peak @ idx 8 (~108.27)
            105.0, 103.5, 102.0, 103.0, 104.2, // 11..15 lower low @ idx 13 (~101.74)
            105.5, 104.5, 103.5, 102.5, 101.0, // 16..20 lower high @ idx 16 (~105.76) -> Bearish BOS @ idx 20
            100.0, 101.0, 102.5, 104.0, 106.5, // 21..25 rallies cleanly above idx 16 high (~105.76) -> Bullish CHoCH
            105.5, 104.5, 106.0, 107.5, 109.0  // 26..30 pullback then rallies above idx 25 peak -> Bullish BOS
        )
        val base = makeSeries(prices).toMutableList()
        // Sharp up/down pivot anchors so rightBars=2 detects clean pivots
        val evalAt25 = MarketStructureEngine.analyze(base, atr = 1.5, evalIndex = 25)
        assertNotNull("Expected CHoCH or BOS by bar 25", evalAt25.analysis.lastEvent)
        assertEquals(StructureBreakType.CHOCH_BULLISH, evalAt25.analysis.latestChoch?.type)

        // Mutate future bars (26..30) dramatically and verify bar-25 analysis is bit-for-bit identical (zero look-ahead)
        for (k in 26 until base.size) {
            base[k] = base[k].copy(open = 50.0, high = 52.0, low = 48.0, close = 49.0)
        }
        val evalAt25AfterFutureMutation = MarketStructureEngine.analyze(base, atr = 1.5, evalIndex = 25)
        assertEquals(evalAt25.analysis, evalAt25AfterFutureMutation.analysis)
    }

    @Test
    fun liquidityEngineDetectsEqualLowsAndConfirmedBullishSweepReclaim() {
        val basePrices = MutableList(36) { idx -> 100.0 + idx * 0.25 }
        val candles = makeSeries(basePrices, vol = 1_500.0).toMutableList()
        val floor = 99.0

        // Equal Low 1 at bar 10, Equal Low 2 at bar 20 (same ~99.0 floor, >= 4 bars apart)
        candles[10] = candles[10].copy(open = 100.2, high = 100.6, low = floor, close = 100.4)
        candles[20] = candles[20].copy(open = 100.3, high = 100.7, low = floor * 1.0005, close = 100.5)
        // Ensure bars around 10 and 20 have lows strictly higher so 10 and 20 qualify as left=3, right=2 swing lows
        for (adj in listOf(7, 8, 9, 11, 12, 17, 18, 19, 21, 22)) {
            candles[adj] = candles[adj].copy(low = 100.2, close = 100.6, open = 100.4)
        }
        // Recent sweep candle at bar 34: wicks strictly below 99.0 (down to 97.6) and closes strongly back above (100.6) with 2.4x volume
        candles[34] = candles[34].copy(
            open = 99.5,
            high = 100.8,
            low = 97.6,
            close = 100.6,
            volume = 3_600.0
        )
        candles[35] = candles[35].copy(open = 100.6, high = 101.4, low = 100.4, close = 101.2, volume = 2_400.0)

        val ms = MarketStructureEngine.analyze(candles, atr = 1.2, evalIndex = 35)
        val volSma = TechnicalAnalyzer.computeSma(candles.map { it.volume }, 20)
        val liq = LiquidityAnalysisEngine.analyze(
            candles = candles,
            pivotHighs = ms.pivotHighs,
            pivotLows = ms.pivotLows,
            atr = 1.2,
            volumeSma20 = volSma,
            evalIndex = 35
        )

        assertTrue("Expected Equal Lows cluster near floor, found: ${liq.equalLows}", liq.equalLows.isNotEmpty())
        val sweep = liq.latestSweep
        assertNotNull("Expected confirmed sweep event", sweep)
        assertTrue(sweep!!.isBullishReclaim)
        assertTrue(sweep.confirmedByClose)
        assertEquals(1, sweep.sweepBarAge)
    }

    @Test
    fun smartMoneyEngineDetectsUnmitigatedFvgOrderBlockAndDiscountZone() {
        val basePrices = MutableList(45) { idx ->
            when {
                idx < 15 -> 100.0 + idx * 0.4
                idx < 25 -> 106.0 - (idx - 15) * 0.6 // down to ~100.0 (Discount)
                else -> 100.0 + (idx - 25) * 0.8
            }
        }
        val candles = makeSeries(basePrices, vol = 2_000.0).toMutableList()

        // Create an institutional Bullish Order Block at bar 25 (bearish base) followed by a big impulsive rally + FVG at bar 27
        candles[25] = candles[25].copy(open = 101.0, high = 101.2, low = 99.8, close = 100.0)
        candles[26] = candles[26].copy(open = 100.1, high = 104.2, low = 100.0, close = 104.0) // strong displacement > 0.85 * ATR
        candles[27] = candles[27].copy(open = 104.0, high = 105.6, low = 103.5, close = 105.3) // Bullish FVG [101.2 .. 103.5]

        // Later candles retrace gently to 102.8 (above OB low & without closing below FVG bottom 101.2), staying in Discount below equilibrium
        for (k in 28..44) {
            val c = candles[k]
            candles[k] = c.copy(open = 103.2, high = 103.9, low = 102.6, close = 103.0)
        }
        // Make high anchor so 103.0 sits in lower 45% (Discount) of dealing range
        candles[14] = candles[14].copy(high = 115.0, close = 114.0)

        val ms = MarketStructureEngine.analyze(candles, atr = 1.4, evalIndex = 44)
        val smc = SmartMoneyEngine.analyze(
            candles = candles,
            pivotHighs = ms.pivotHighs,
            pivotLows = ms.pivotLows,
            atr = 1.4,
            evalIndex = 44
        )

        assertTrue("Expected active Bullish FVG", smc.activeFvgs.any { it.direction == ZoneDirection.BULLISH })
        assertTrue("Expected active Bullish Order Block", smc.activeOrderBlocks.any { it.direction == ZoneDirection.BULLISH })
        assertTrue("Expected Demand Zones", smc.demandZones.isNotEmpty())
        assertEquals(DealingRangePosition.DISCOUNT, smc.premiumDiscount?.zone)
    }

    @Test
    fun highAccuracyEngineDetectsOpposingSweepTrapInGate10AndAvoidsDoubleCounting() {
        val now = 1_700_000_000_000L
        val m15 = makeSeries(List(120) { 60_000.0 + it * 45.0 }, Timeframe.M15, now, 2_200.0).toMutableList()
        // Construct Equal Highs at bars 70 and 86 at 65,600 then spike sweep above and close BELOW on bar 119
        val ceiling = 65_600.0
        for (idx in listOf(70, 86)) {
            m15[idx] = m15[idx].copy(open = 65_200.0, high = ceiling, low = 65_000.0, close = 65_100.0)
            for (adj in (idx - 3)..(idx + 2)) {
                if (adj != idx) m15[adj] = m15[adj].copy(high = 65_150.0, close = 65_050.0, open = 65_000.0)
            }
        }
        // Bar 119: wicks sharply above 65,600 (Buy-Side Liquidity EQH) to 66,400, closes back below at 65,300 with high volume
        m15[119] = m15[119].copy(
            open = 65_450.0,
            high = 66_400.0,
            low = 65_200.0,
            close = 65_300.0,
            volume = 5_000.0
        )

        val d1 = makeSeries(List(90) { 45_000.0 + it * 220.0 }, Timeframe.D1, now)
        val h4 = makeSeries(List(90) { 52_000.0 + it * 145.0 }, Timeframe.H4, now)
        val h1 = makeSeries(List(90) { 57_000.0 + it * 90.0 }, Timeframe.H1, now)

        val eval = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(
                Timeframe.D1 to d1,
                Timeframe.H4 to h4,
                Timeframe.H1 to h1,
                Timeframe.M15 to m15
            ),
            ticker = TickerSnapshot(
                symbol = "BTCUSDT",
                lastPrice = 65_300.0,
                priceChangePercent24h = 2.0,
                high24h = 66_400.0,
                low24h = 60_000.0,
                volume24h = 100_000.0,
                quoteVolume24h = 6_000_000_000.0,
                markPrice = 65_300.0,
                fundingRate = 0.0001,
                nextFundingTime = null,
                openInterest = 90_000.0,
                feedSource = MarketFeedSource.BINANCE_FUTURES
            ),
            config = BotConfig(),
            nowMillis = now
        )

        assertNotNull(eval.institutionalAnalysis)
        assertTrue(eval.institutionalAnalysis!!.mtfSnapshots.size == 4)
        // 8 weighted categories totaling 100 maxScore without double-counting, plus penalty-adjusted finalScore
        assertEquals(8, eval.categoryScores.size)
        assertEquals(100, eval.categoryScores.sumOf { it.maxScore })
        val srCat = eval.categoryScores.first { it.category == "S&R & Liquidity Quality" }
        assertTrue(srCat.score <= 15)
        val report = eval.explainableReport!!
        assertEquals(
            (report.scoreBreakdown.rawScore - report.scoreBreakdown.totalPenalty).coerceIn(0, 100),
            eval.confluenceScore
        )

        val gate10 = eval.gates.first { it.gateNumber == 10 }
        assertFalse("Opposing Bearish BSL Sweep trap should fail Gate 10 for LONG setup", gate10.passed)
        assertTrue("Gate 10 reason should report sweep trap: ${gate10.reason}", gate10.reason.contains("sweep trap"))
        assertEquals(HighAccuracyDecision.NO_TRADE, eval.decision)
    }

    @Test
    fun historicalMultiRegimeBacktestProducesCausalSegmentedStatistics() {
        val now = 1_700_000_000_000L
        val m15Ms = Timeframe.M15.durationMillis
        val m15Bars = 960 // 10 days of 15m entry bars
        val firstM15Open = now - m15Bars * m15Ms - 30_000L

        // Build full 1D (140 bars), 4H (400 bars), 1H (600 bars) HTF histories with 8-bar HH/HL waves (ADX >= 20)
        fun buildHtfUptrend(bars: Int, tf: Timeframe, stepPct: Double): List<Candle> {
            val tfMs = tf.durationMillis
            val start = now - bars * tfMs - 30_000L
            var p = 42_000.0
            return List(bars) { idx ->
                val phase = idx % 8
                val pct = if (phase < 5) stepPct * 1.45 else -stepPct * 1.05
                val open = p
                val close = open * (1.0 + pct)
                p = close
                val openTime = start + idx * tfMs
                Candle(openTime, open, maxOf(open, close) * 1.003, minOf(open, close) * 0.997, close, 2_500.0, openTime + tfMs - 1L, 2_500.0 * close, 450L)
            }
        }

        // Build M15 bars combining:
        // - Bars 0..719: 24-bar bullish swing/pullback/breakout cycles (Training + Validation)
        // - Bars 720..779: sideways tight chop (filtered out -> NO_TRADE discipline)
        // - Bars 780..959: OOS continuation bullish breakout cycles (Out-of-Sample)
        var price = 44_000.0
        val m15 = mutableListOf<Candle>()
        for (i in 0 until m15Bars) {
            val openTime = firstM15Open + i * m15Ms
            val open = price
            if (i in 720..779) {
                // Tight sideways chop: should be filtered out by BBW/ADX/PA gates
                val pct = if (i % 2 == 0) 0.0012 else -0.0012
                val close = open * (1.0 + pct)
                price = close
                m15 += Candle(openTime, open, maxOf(open, close) * 1.0015, minOf(open, close) * 0.9985, close, 1_300.0, openTime + m15Ms - 1L, 1_300.0 * close, 220L)
                continue
            }

            val cycle = if (i < 72) i % 3 else (i - 72) % 28
            val pct = if (i < 72) {
                if (cycle != 2) 0.0018 else -0.0016
            } else {
                when {
                    // 0..6: climb to swing high (+1.45%)
                    cycle in 0..6 -> if (cycle == 3) -0.0012 else 0.0026
                    // 7..15: deep-enough cooling pullback (-1.85%) -> cools RSI to ~44 & resets MACD Hist < 0
                    cycle in 7..15 -> when (cycle) {
                        11 -> 0.0008
                        else -> -0.0024
                    }
                    // 16..19: directional recovery right below swing high (+1.35%) -> MACD flips > 0
                    cycle in 16..19 -> 0.0034
                    // 20: high-volume breakout close strictly above cycle==6 high (+0.65%)
                    cycle == 20 -> 0.0065
                    // 21..27: post-breakout continuation followed by mild mean-reversion so EMA200 & RSI stay healthy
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
            m15 += Candle(openTime, open, high, low, close, vol, openTime + m15Ms - 1L, vol * close, 400L)
        }

        val d1 = buildHtfUptrend(bars = 140, tf = Timeframe.D1, stepPct = 0.0045)
        val h4 = buildHtfUptrend(bars = 400, tf = Timeframe.H4, stepPct = 0.0032)
        val h1 = buildHtfUptrend(bars = 600, tf = Timeframe.H1, stepPct = 0.0022)

        val report = BacktestEngine.run(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(
                Timeframe.D1 to d1,
                Timeframe.H4 to h4,
                Timeframe.H1 to h1,
                Timeframe.M15 to m15
            ),
            config = BotConfig(
                highAccuracyScoreThreshold = 75,
                minNetRiskRewardRatio = 1.4,
                signalCooldownMinutes = 15
            ),
            fundingRate = 0.0001
        )

        assertEquals(m15Bars, report.barsTested)
        assertEquals(3, report.splitStats.size) // Train, Validation, Out-of-Sample
        assertEquals(5, report.regimeStats.size)
        assertTrue("Expected >= 4 executed trades in MTF backtest, got ${report.totalTrades}", report.totalTrades >= 4)
        assertTrue(report.maxDrawdownPct >= 0.0)
        println(
            "BACKTEST_SUMMARY symbol=${report.symbol} bars=${report.barsTested} trades=${report.totalTrades} " +
                "winRate=${String.format("%.1f", report.winRatePct)}% pf=${String.format("%.2f", report.profitFactor)} " +
                "netPct=${String.format("%.2f", report.netProfitPct)}% expR=${String.format("%.2f", report.expectancyR)}R " +
                "maxDD=${String.format("%.2f", report.maxDrawdownPct)}% " +
                "splits=${report.splitStats.joinToString { "${it.label}:${it.trades}t/${String.format("%.0f", it.winRatePct)}%" }} " +
                "regimes=${report.regimeStats.joinToString { "${it.label}:${it.trades}t/${String.format("%.0f", it.winRatePct)}%" }}"
        )
    }
}
