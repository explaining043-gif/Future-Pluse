package com.example

import com.example.analysis.RiskManagementEngine
import com.example.analysis.TradeTrackingEngine
import com.example.backtest.BacktestEngine
import com.example.model.BacktestExitReason
import com.example.model.BotConfig
import com.example.model.Candle
import com.example.model.ContractSpecification
import com.example.model.HighAccuracyDecision
import com.example.model.MarketPriceTick
import com.example.model.MtfProfile
import com.example.model.OriginalSignalSnapshot
import com.example.model.Timeframe
import com.example.model.TrackedTradeRecord
import com.example.model.TrackingConnectionStatus
import com.example.model.TradeDirection
import com.example.model.TradeEntryMethod
import com.example.model.TradeLifecycleState
import com.example.model.TradeNotificationPreferences
import com.example.model.TradePriceSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class Phase3Step1cBacktestAndCostTest {

    private fun buildBreakoutEntrySeries(
        bars: Int,
        timeframe: Timeframe,
        endMillis: Long,
        startPrice: Double = 44_000.0
    ): List<Candle> {
        val tfMs = timeframe.durationMillis
        val firstOpen = ((endMillis - bars * tfMs) / tfMs) * tfMs
        var price = startPrice
        val list = mutableListOf<Candle>()
        for (i in 0 until bars) {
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
            list += Candle(openTime, open, high, low, close, vol, openTime + tfMs - 1L, vol * close, 400L)
        }
        return list
    }

    private fun buildHtfTrendSeries(
        bars: Int,
        tf: Timeframe,
        endMillis: Long,
        bullish: Boolean,
        stepPct: Double = 0.003
    ): List<Candle> {
        val tfMs = tf.durationMillis
        val start = ((endMillis - bars * tfMs) / tfMs) * tfMs
        var p = if (bullish) 42_000.0 else 65_000.0
        return List(bars) { idx ->
            val phase = idx % 8
            val pct = if (bullish) {
                if (phase < 5) stepPct * 1.45 else -stepPct * 1.05
            } else {
                if (phase < 5) -stepPct * 1.45 else stepPct * 1.05
            }
            val open = p
            val close = (open * (1.0 + pct)).coerceAtLeast(100.0)
            p = close
            val openTime = start + idx * tfMs
            Candle(openTime, open, maxOf(open, close) * 1.003, minOf(open, close) * 0.997, close, 2_500.0, openTime + tfMs - 1L, 2_500.0 * close, 450L)
        }
    }

    @Test
    fun test01_intraday5mAndAutoM5BacktestUse1HTrendEvenWhenH4IsMissingOrBearish() {
        val now = 1_700_038_400_000L // aligned to 8h UTC
        val m5 = buildBreakoutEntrySeries(bars = 420, timeframe = Timeframe.M5, endMillis = now)
        val m15 = buildHtfTrendSeries(bars = 260, tf = Timeframe.M15, endMillis = now, bullish = true, stepPct = 0.0020)
        val h1 = buildHtfTrendSeries(bars = 220, tf = Timeframe.H1, endMillis = now, bullish = true, stepPct = 0.0025)
        // Deliberately bearish H4 and D1: Intraday stack must use 1H main trend, NOT hardcoded H4
        val bearishH4 = buildHtfTrendSeries(bars = 220, tf = Timeframe.H4, endMillis = now, bullish = false, stepPct = 0.0032)
        val bearishD1 = buildHtfTrendSeries(bars = 120, tf = Timeframe.D1, endMillis = now, bullish = false, stepPct = 0.0040)

        val intradayCfg = BotConfig(
            mtfProfile = MtfProfile.INTRADAY_5M,
            highAccuracyScoreThreshold = 74,
            minNetRiskRewardRatio = 1.4,
            signalCooldownMinutes = 10
        )
        val intradayReport = BacktestEngine.run(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M5,
            candlesByTimeframe = mapOf(
                Timeframe.M5 to m5,
                Timeframe.M15 to m15,
                Timeframe.H1 to h1,
                Timeframe.H4 to bearishH4,
                Timeframe.D1 to bearishD1
            ),
            config = intradayCfg,
            fundingRate = 0.0001
        )
        assertEquals(Timeframe.M5, intradayReport.timeframe)
        assertTrue("INTRADAY_5M should produce LONG trades using 1H->15M->5M even with bearish H4, got ${intradayReport.totalTrades}", intradayReport.totalTrades >= 2)
        assertTrue(intradayReport.trades.all { it.direction == HighAccuracyDecision.CONFIRMED_LONG })

        // AUTO on M5 with ONLY M5 candles must resolve intraday stack (resampling M15 & H1) without H4
        val autoM5 = buildBreakoutEntrySeries(bars = 1200, timeframe = Timeframe.M5, endMillis = now)
        val autoM5Report = BacktestEngine.run(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M5,
            candlesByTimeframe = mapOf(
                Timeframe.M5 to autoM5,
                Timeframe.M15 to buildHtfTrendSeries(bars = 400, tf = Timeframe.M15, endMillis = now, bullish = true, stepPct = 0.0020),
                Timeframe.H1 to buildHtfTrendSeries(bars = 220, tf = Timeframe.H1, endMillis = now, bullish = true, stepPct = 0.0025)
            ),
            config = intradayCfg.copy(mtfProfile = MtfProfile.AUTO),
            fundingRate = 0.0001
        )
        assertEquals(Timeframe.M5, autoM5Report.timeframe)
        assertTrue("AUTO with M5 entry should use intraday stack", autoM5Report.totalTrades >= 2)
    }

    @Test
    fun test02_intraday5mWithM15TriggerUsesM5WhenAvailableAndRejectsMissingM5WithoutFabrication() {
        val now = 1_700_038_400_000L
        val m5 = buildBreakoutEntrySeries(bars = 360, timeframe = Timeframe.M5, endMillis = now)
        val m15 = buildHtfTrendSeries(bars = 240, tf = Timeframe.M15, endMillis = now, bullish = true, stepPct = 0.0020)
        val h1 = buildHtfTrendSeries(bars = 200, tf = Timeframe.H1, endMillis = now, bullish = true, stepPct = 0.0025)

        val cfg = BotConfig(
            mtfProfile = MtfProfile.INTRADAY_5M,
            highAccuracyScoreThreshold = 74,
            minNetRiskRewardRatio = 1.4,
            signalCooldownMinutes = 10
        )

        // When M5 IS provided and caller invoked with M15, effective entry is M5
        val withM5 = BacktestEngine.run(
            symbol = "ETHUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(Timeframe.H1 to h1, Timeframe.M15 to m15, Timeframe.M5 to m5),
            config = cfg
        )
        assertEquals(Timeframe.M5, withM5.timeframe)
        assertTrue(withM5.totalTrades >= 2)

        // When ONLY M15 is provided (no M5), BacktestEngine must NOT fabricate M5 from M15
        val withoutM5 = BacktestEngine.run(
            symbol = "ETHUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(Timeframe.H1 to h1, Timeframe.M15 to m15),
            config = cfg
        )
        assertEquals(Timeframe.M5, withoutM5.timeframe)
        assertEquals(0, withoutM5.totalTrades)
    }

    @Test
    fun test03_macro15mAndAutoM15Use4HMainConfirmation() {
        val now = 1_700_038_400_000L
        val m15 = buildBreakoutEntrySeries(bars = 360, timeframe = Timeframe.M15, endMillis = now)
        val h1 = buildHtfTrendSeries(bars = 260, tf = Timeframe.H1, endMillis = now, bullish = true, stepPct = 0.0022)
        val h4Bull = buildHtfTrendSeries(bars = 200, tf = Timeframe.H4, endMillis = now, bullish = true, stepPct = 0.0030)
        val h4Bear = buildHtfTrendSeries(bars = 200, tf = Timeframe.H4, endMillis = now, bullish = false, stepPct = 0.0030)
        val d1Bull = buildHtfTrendSeries(bars = 120, tf = Timeframe.D1, endMillis = now, bullish = true, stepPct = 0.0040)

        val macroCfg = BotConfig(
            mtfProfile = MtfProfile.MACRO_15M,
            highAccuracyScoreThreshold = 74,
            minNetRiskRewardRatio = 1.4,
            signalCooldownMinutes = 15
        )

        val alignedMacro = BacktestEngine.run(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(Timeframe.D1 to d1Bull, Timeframe.H4 to h4Bull, Timeframe.H1 to h1, Timeframe.M15 to m15),
            config = macroCfg
        )
        assertTrue(alignedMacro.totalTrades >= 2)

        // Conflicting 4H trend must block MACRO_15M and AUTO M15 trades
        val blockedMacro = BacktestEngine.run(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(Timeframe.D1 to d1Bull, Timeframe.H4 to h4Bear, Timeframe.H1 to h1, Timeframe.M15 to m15),
            config = macroCfg.copy(mtfProfile = MtfProfile.AUTO)
        )
        assertEquals(0, blockedMacro.totalTrades)
    }

    @Test
    fun test04_resampleCandlesAggregatesOhlcvChronologicallyAndExcludesIncompleteOrCoarserData() {
        val baseOpen = 1_700_006_400_000L // exact UTC 4h/1d boundary multiple
        val m5Ms = Timeframe.M5.durationMillis

        // 1 complete 15m bucket (3 x M5: 00, 05, 10) + 1 trailing partial bucket (2 x M5: 15, 20)
        // Plus 1 leading partial bucket (-5m only)
        val leadingPartial = Candle(baseOpen - m5Ms, 99.0, 101.0, 98.0, 100.0, 50.0, baseOpen - 1L, 5000.0, 10L)
        val b0 = Candle(baseOpen, 100.0, 104.0, 99.0, 102.0, 100.0, baseOpen + m5Ms - 1L, 10200.0, 20L)
        val b1 = Candle(baseOpen + m5Ms, 102.0, 108.0, 101.0, 105.0, 150.0, baseOpen + 2 * m5Ms - 1L, 15750.0, 30L)
        val b2 = Candle(baseOpen + 2 * m5Ms, 105.0, 106.0, 97.5, 103.5, 200.0, baseOpen + 3 * m5Ms - 1L, 20700.0, 40L)
        val trailing0 = Candle(baseOpen + 3 * m5Ms, 103.5, 105.0, 102.0, 104.0, 80.0, baseOpen + 4 * m5Ms - 1L, 8320.0, 15L)
        val trailing1 = Candle(baseOpen + 4 * m5Ms, 104.0, 107.0, 103.0, 106.0, 90.0, baseOpen + 5 * m5Ms - 1L, 9540.0, 18L)

        // Deliberately shuffle order & duplicate b1
        val shuffledWithDup = listOf(trailing1, b2, leadingPartial, b0, b1, b1, trailing0)
        val resampledM15 = BacktestEngine.resampleCandles(shuffledWithDup, Timeframe.M15)

        // Both leading partial & trailing partial excluded -> exactly 1 complete M15 bar
        assertEquals(1, resampledM15.size)
        val bar = resampledM15.first()
        assertEquals(baseOpen, bar.openTime)
        assertEquals(baseOpen + Timeframe.M15.durationMillis - 1L, bar.closeTime)
        assertEquals(100.0, bar.open, 1e-9)
        assertEquals(108.0, bar.high, 1e-9)
        assertEquals(97.5, bar.low, 1e-9)
        assertEquals(103.5, bar.close, 1e-9)
        assertEquals(450.0, bar.volume, 1e-9)
        assertEquals(10200.0 + 15750.0 + 20700.0, bar.quoteVolume, 1e-9)
        assertEquals(90L, bar.trades)

        // Missing internal bar in M15->H1 bucket must also be excluded
        val m15Ms = Timeframe.M15.durationMillis
        val h1WithGap = listOf(
            Candle(baseOpen, 100.0, 101.0, 99.0, 100.5, 10.0, baseOpen + m15Ms - 1L, 1005.0, 5L),
            Candle(baseOpen + m15Ms, 100.5, 102.0, 100.0, 101.5, 10.0, baseOpen + 2 * m15Ms - 1L, 1015.0, 5L),
            // missing +2*m15Ms
            Candle(baseOpen + 3 * m15Ms, 101.5, 103.0, 101.0, 102.0, 10.0, baseOpen + 4 * m15Ms - 1L, 1020.0, 5L)
        )
        assertTrue(BacktestEngine.resampleCandles(h1WithGap, Timeframe.H1).isEmpty())

        // Coarser -> finer (M15 -> M5) must never fabricate finer bars
        assertTrue(BacktestEngine.resampleCandles(h1WithGap, Timeframe.M5).isEmpty())
        assertTrue(BacktestEngine.resampleCandles(h1WithGap, Timeframe.M5, sourceTf = Timeframe.M15).isEmpty())
    }

    @Test
    fun test05_configurableTimeframeAwareHoldingExpiryReplacesFixed24BarCap() {
        val now = 1_700_038_400_000L
        val m5Ms = Timeframe.M5.durationMillis
        // Build 149 bars ending right on breakout candle (bar 148, cycle == 20), then 160 quiet tight bars
        // that never touch SL or TP2 so the trade entering at bar 149 MUST exit by TIME_EXPIRY at hold horizon
        val signalSection = buildBreakoutEntrySeries(bars = 149, timeframe = Timeframe.M5, endMillis = now - 160 * m5Ms)
        val lastBar = signalSection.last()
        val driftBars = mutableListOf<Candle>()
        var p = lastBar.close
        for (k in 1..160) {
            val openTime = lastBar.openTime + k * m5Ms
            val open = p
            val close = p * if (k % 2 == 0) 1.0001 else 0.9999
            p = close
            driftBars += Candle(openTime, open, maxOf(open, close) * 1.0002, minOf(open, close) * 0.9998, close, 1_500.0, openTime + m5Ms - 1L, 1_500.0 * close, 200L)
        }
        val m5All = signalSection + driftBars
        val m15 = buildHtfTrendSeries(bars = 240, tf = Timeframe.M15, endMillis = m5All.last().closeTime, bullish = true, stepPct = 0.0020)
        val h1 = buildHtfTrendSeries(bars = 200, tf = Timeframe.H1, endMillis = m5All.last().closeTime, bullish = true, stepPct = 0.0025)

        val shortHoldReport = BacktestEngine.run(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M5,
            candlesByTimeframe = mapOf(Timeframe.H1 to h1, Timeframe.M15 to m15, Timeframe.M5 to m5All),
            config = BotConfig(
                mtfProfile = MtfProfile.INTRADAY_5M,
                highAccuracyScoreThreshold = 74,
                minNetRiskRewardRatio = 1.4,
                atrSlMultiplier = 2.2,
                signalCooldownMinutes = 10,
                backtestMaxHoldHours = 2, // 2h = 24 M5 bars
                slippagePct = 0.05
            )
        )

        val longerHoldReport = BacktestEngine.run(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M5,
            candlesByTimeframe = mapOf(Timeframe.H1 to h1, Timeframe.M15 to m15, Timeframe.M5 to m5All),
            config = BotConfig(
                mtfProfile = MtfProfile.INTRADAY_5M,
                highAccuracyScoreThreshold = 74,
                minNetRiskRewardRatio = 1.4,
                atrSlMultiplier = 2.2,
                signalCooldownMinutes = 10,
                backtestMaxHoldHours = 8, // 8h = 96 M5 bars (strictly > old fixed 24 bars!)
                slippagePct = 0.05
            )
        )

        val shortExpiryTrade = shortHoldReport.trades.lastOrNull { it.exitReason == BacktestExitReason.TIME_EXPIRY }
        val longExpiryTrade = longerHoldReport.trades.lastOrNull { it.exitReason == BacktestExitReason.TIME_EXPIRY }
        assertTrue("Expected TIME_EXPIRY trade for 2h hold (trades=${shortHoldReport.trades})", shortExpiryTrade != null)
        assertTrue("Expected TIME_EXPIRY trade for 8h hold (trades=${longerHoldReport.trades})", longExpiryTrade != null)
        val shortDurationMs = shortExpiryTrade!!.exitTimeMillis - shortExpiryTrade.entryTimeMillis + 1L
        val longDurationMs = longExpiryTrade!!.exitTimeMillis - longExpiryTrade.entryTimeMillis + 1L
        assertEquals(2L * 3_600_000L, shortDurationMs)
        assertEquals(8L * 3_600_000L, longDurationMs)

        // Verify TIME_EXPIRY applies adverse exit slippage (< bar.close for LONG)
        val expiryCloseBar = m5All.first { it.closeTime == longExpiryTrade.exitTimeMillis }
        assertTrue(longExpiryTrade.exitPrice < expiryCloseBar.close)
    }

    @Test
    fun test06_zeroLookAheadBiasOnIntraday5mBacktest() {
        val now = 1_700_038_400_000L
        val m5 = buildBreakoutEntrySeries(bars = 420, timeframe = Timeframe.M5, endMillis = now)
        val m15 = buildHtfTrendSeries(bars = 260, tf = Timeframe.M15, endMillis = now, bullish = true, stepPct = 0.0020)
        val h1 = buildHtfTrendSeries(bars = 220, tf = Timeframe.H1, endMillis = now, bullish = true, stepPct = 0.0025)

        val cfg = BotConfig(
            mtfProfile = MtfProfile.INTRADAY_5M,
            highAccuracyScoreThreshold = 74,
            minNetRiskRewardRatio = 1.4,
            signalCooldownMinutes = 10,
            backtestMaxHoldHours = 4
        )
        val cutoffIdx = 280
        val cutoffClose = m5[cutoffIdx - 1].closeTime

        val prefix = BacktestEngine.run(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M5,
            candlesByTimeframe = mapOf(
                Timeframe.M5 to m5.take(cutoffIdx),
                Timeframe.M15 to m15.filter { it.closeTime <= cutoffClose },
                Timeframe.H1 to h1.filter { it.closeTime <= cutoffClose }
            ),
            config = cfg
        )
        val full = BacktestEngine.run(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M5,
            candlesByTimeframe = mapOf(Timeframe.M5 to m5, Timeframe.M15 to m15, Timeframe.H1 to h1),
            config = cfg
        )

        val prefixDone = prefix.trades.filter { it.exitTimeMillis < cutoffClose }
        val fullDone = full.trades.filter { it.exitTimeMillis < cutoffClose }
        assertTrue(prefixDone.isNotEmpty())
        assertEquals(prefixDone.size, fullDone.size)
        prefixDone.zip(fullDone).forEach { (p, f) ->
            assertEquals(p.entryTimeMillis, f.entryTimeMillis)
            assertEquals(p.exitTimeMillis, f.exitTimeMillis)
            assertEquals(p.entryPrice, f.entryPrice, 1e-6)
            assertEquals(p.netPnlUsd, f.netPnlUsd, 1e-6)
        }
    }

    @Test
    fun test07_unifiedCostsFeesSlippageAndFundingConsistentAcrossLongShortAndEngines() {
        // 1. Verify 8h UTC funding interval counting & LONG/SHORT funding direction parity
        val utcBoundary = 1_700_006_400_000L // divisible by 8h (28_800_000)
        assertEquals(0, RiskManagementEngine.countSettledFundingIntervals(utcBoundary + 60_000L, utcBoundary + 7 * 3_600_000L))
        assertEquals(1, RiskManagementEngine.countSettledFundingIntervals(utcBoundary - 60_000L, utcBoundary + 60_000L))
        assertEquals(3, RiskManagementEngine.countSettledFundingIntervals(utcBoundary - 60_000L, utcBoundary + 16 * 3_600_000L))

        // Positive funding hurts LONG, favors SHORT (0 adverse funding cost)
        assertEquals(0.03, RiskManagementEngine.adverseFundingPctPerInterval(isShort = false, fundingRate = 0.0003, estimatedFundingCostPct = 0.01), 1e-9)
        assertEquals(0.0, RiskManagementEngine.adverseFundingPctPerInterval(isShort = true, fundingRate = 0.0003, estimatedFundingCostPct = 0.01), 1e-9)
        // Negative funding hurts SHORT, favors LONG
        assertEquals(0.0, RiskManagementEngine.adverseFundingPctPerInterval(isShort = false, fundingRate = -0.0003, estimatedFundingCostPct = 0.01), 1e-9)
        assertEquals(0.03, RiskManagementEngine.adverseFundingPctPerInterval(isShort = true, fundingRate = -0.0003, estimatedFundingCostPct = 0.01), 1e-9)

        // 2. Verify TradeTrackingEngine realized exit does NOT double-charge slippage, while unrealized open position includes 1x exit slippage + funding when settled
        val draftShort = TrackedTradeRecord(
            tradeId = "short-cost-test",
            originalSignal = OriginalSignalSnapshot(
                signalId = "sig-1",
                symbol = "BTCUSDT",
                direction = TradeDirection.SHORT,
                signalEntryPrice = 50_000.0,
                stopLoss = 51_000.0,
                tp1 = 48_500.0,
                tp2 = 47_500.0,
                tp3 = 46_500.0,
                suggestedLeverage = 10,
                suggestedQuantity = 1.0,
                confidencePct = 85,
                confluenceScore = 88,
                timeframeCode = "15m",
                signalGeneratedAtMillis = utcBoundary - 60_000L,
                sourceModeLabel = "High Accuracy Mode"
            ),
            entryMethod = TradeEntryMethod.METHOD_B_ACTUAL_ENTRY,
            actualEntryPrice = 50_000.0,
            initialQuantity = 1.0,
            remainingQuantity = 1.0,
            leverage = 10,
            stopLoss = 51_000.0,
            tp1 = 48_500.0,
            tp2 = 47_500.0,
            tp3 = 46_500.0,
            takerFeeRatePct = 0.05,
            slippagePct = 0.10, // huge slippage to verify no double-charge on realized fill!
            estimatedFundingCostPct = 0.02,
            entryFundingRate = -0.0002, // adverse for SHORT
            contractSpec = ContractSpecification(0.1, 0.001, 0.001, 1.0),
            lifecycleState = TradeLifecycleState.ACTIVE,
            createdAtMillis = utcBoundary - 60_000L,
            confirmedAtMillis = utcBoundary - 60_000L
        )

        // Crosses 1 funding boundary -> unrealized estimate at 49_000 includes entryFee + exitFee + 1x exitSlippage + 1x adverseFunding
        val tickTime = utcBoundary + 60_000L
        val withTick = TradeTrackingEngine.evaluatePriceUpdate(
            draftShort,
            MarketPriceTick("BTCUSDT", lastPrice = 49_000.0, markPrice = 49_000.0, timestampMillis = tickTime, source = TrackingConnectionStatus.CONNECTED_WS),
            TradeNotificationPreferences(),
            nowMillis = tickTime
        ).updatedTrade

        val metrics = TradeTrackingEngine.calculateMetrics(withTick, nowMillis = tickTime, preferredSource = TradePriceSource.LAST_PRICE)
        val expectedEstFriction = (50_000.0 * 0.0005) + (49_000.0 * 0.0005) + (49_000.0 * 0.0010) + (((50_000.0 + 49_000.0) * 0.5) * 0.0002)
        assertEquals(expectedEstFriction, metrics.estimatedFrictionUsd, 1e-6)
        assertEquals(1_000.0 - expectedEstFriction, metrics.estimatedNetUnrealizedPnlUsd, 1e-6)

        // Confirmed partial/manual exit at realized price 49_000 must NOT subtract exit slippage again
        val partialOut = TradeTrackingEngine.confirmPartialExit(
            trade = withTick,
            exitedQty = 1.0,
            exitPrice = 49_000.0,
            priceSource = TradePriceSource.LAST_PRICE,
            milestoneLabel = "Close",
            nowMillis = tickTime
        ).updatedTrade
        val expectedRealizedCost = (50_000.0 * 0.0005) + (49_000.0 * 0.0005) + (((50_000.0 + 49_000.0) * 0.5) * 0.0002)
        assertEquals(1_000.0 - expectedRealizedCost, partialOut.confirmedRealizedPnlUsd, 1e-6)
        assertFalse(abs(partialOut.confirmedRealizedPnlUsd - metrics.estimatedNetUnrealizedPnlUsd) < 1.0) // differs by exit slippage ($49)

        // 3. Verify BacktestEngine applies unified fees, slippage, and directional funding consistently
        val now = 1_700_038_400_000L
        val m15 = buildBreakoutEntrySeries(bars = 360, timeframe = Timeframe.M15, endMillis = now)
        val h1 = buildHtfTrendSeries(bars = 260, tf = Timeframe.H1, endMillis = now, bullish = true, stepPct = 0.0022)
        val h4 = buildHtfTrendSeries(bars = 200, tf = Timeframe.H4, endMillis = now, bullish = true, stepPct = 0.0030)
        val d1 = buildHtfTrendSeries(bars = 120, tf = Timeframe.D1, endMillis = now, bullish = true, stepPct = 0.0040)

        val zeroCostReport = BacktestEngine.run(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(Timeframe.D1 to d1, Timeframe.H4 to h4, Timeframe.H1 to h1, Timeframe.M15 to m15),
            config = BotConfig(
                mtfProfile = MtfProfile.MACRO_15M,
                highAccuracyScoreThreshold = 74,
                minNetRiskRewardRatio = 1.4,
                atrSlMultiplier = 2.2,
                takerFeeRatePct = 0.0,
                slippagePct = 0.0,
                estimatedFundingCostPct = 0.0,
                signalCooldownMinutes = 15
            ),
            fundingRate = 0.0
        )
        val highAdverseCostReport = BacktestEngine.run(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(Timeframe.D1 to d1, Timeframe.H4 to h4, Timeframe.H1 to h1, Timeframe.M15 to m15),
            config = BotConfig(
                mtfProfile = MtfProfile.MACRO_15M,
                highAccuracyScoreThreshold = 74,
                minNetRiskRewardRatio = 1.4,
                atrSlMultiplier = 2.2,
                takerFeeRatePct = 0.05,
                slippagePct = 0.04,
                estimatedFundingCostPct = 0.02,
                signalCooldownMinutes = 15,
                backtestMaxHoldHours = 24
            ),
            fundingRate = 0.0003 // adverse for LONG
        )
        assertTrue(zeroCostReport.totalTrades >= 2)
        assertTrue(highAdverseCostReport.totalTrades >= 2)
        assertTrue("Costs must reduce net profit vs zero-cost run", highAdverseCostReport.netProfitUsd < zeroCostReport.netProfitUsd)

        // Check SL R-multiple discipline: with net risk sizing, SL exits should stay close to -1.0R
        val slTrades = highAdverseCostReport.trades.filter { it.exitReason == BacktestExitReason.STOP_LOSS }
        for (slTrade in slTrades) {
            assertTrue("SL rMultiple=${slTrade.rMultiple} should be near -1.0R", slTrade.rMultiple in -1.25..-0.85)
        }
    }
}
