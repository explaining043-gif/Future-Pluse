package com.example

import com.example.analysis.HighAccuracySignalEngine
import com.example.analysis.StructuralObstacleAssessor
import com.example.model.AdaptiveStrategyType
import com.example.model.BotConfig
import com.example.model.BreakoutDirection
import com.example.model.Candle
import com.example.model.CandlePatternType
import com.example.model.HighAccuracyDecision
import com.example.model.MarketFeedSource
import com.example.model.MarketRegime8
import com.example.model.MarketStructureState
import com.example.model.NetTradePlan
import com.example.model.ObstacleCategory
import com.example.model.ObstacleDecision
import com.example.model.PriceActionSetup
import com.example.model.SrReactionType
import com.example.model.StructuralLevel
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import com.example.model.TrendLifecycleStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StructuralObstacleAssessorTest {

    private fun tickerFor(symbol: String, price: Double) = TickerSnapshot(
        symbol = symbol,
        lastPrice = price,
        priceChangePercent24h = 2.8,
        high24h = price * 1.03,
        low24h = price * 0.96,
        volume24h = 150_000.0,
        quoteVolume24h = 8_000_000_000.0,
        markPrice = price,
        fundingRate = 0.0001,
        nextFundingTime = null,
        openInterest = 120_000.0,
        feedSource = MarketFeedSource.BINANCE_FUTURES
    )

    private fun buildSteadyUptrend(
        count: Int,
        timeframe: Timeframe,
        nowMillis: Long,
        startPrice: Double,
        stepPct: Double,
        peakTargetAboveFinalClose: Double? = null
    ): List<Candle> {
        val tfMs = timeframe.durationMillis
        val firstOpen = nowMillis - count * tfMs - 30_000L
        var price = startPrice
        val list = mutableListOf<Candle>()
        // 8-bar HH/HL swing wave so leftBars=3, rightBars=2 detects UPTREND_HH_HL + STRONG_BULLISH (ADX >= 20)
        for (i in 0 until count) {
            val openTime = firstOpen + i * tfMs
            val open = price
            val phase = i % 8
            val pct = if (phase < 5) stepPct * 1.45 else -stepPct * 1.05
            val close = open * (1.0 + pct)
            val high = maxOf(open, close) * 1.003
            val low = minOf(open, close) * 0.997
            price = close
            list += Candle(openTime, open, high, low, close, 2000.0, openTime + tfMs - 1L, 2000.0 * close, 400L)
        }
        // Optionally place multi-touch upper-wick HTF resistance rejections earlier than final 2 rising pivots
        // without crashing EMA/DI trend strength or breaking the final HH/HL swing pair
        if (peakTargetAboveFinalClose != null && list.size >= 48) {
            for (idx in listOf(list.size - 40, list.size - 32, list.size - 24)) {
                val base = list[idx]
                list[idx] = base.copy(
                    high = maxOf(base.high, peakTargetAboveFinalClose),
                    volume = 5200.0
                )
                for (adj in (idx - 3)..(idx + 2)) {
                    if (adj != idx && adj in list.indices && list[adj].high >= peakTargetAboveFinalClose) {
                        list[adj] = list[adj].copy(high = peakTargetAboveFinalClose * 0.994)
                    }
                }
            }
        }
        return list
    }

    /**
     * Builds an aligned 15m bullish breakout ending near ~63,500 with Confluence >= 90, optionally placing either:
     * - [weakAgedWall] = true: a single minor 1-touch low-volume pivot ~85 bars back sitting ~0.48x ATR above close119
     * - [strongMultiTouchWall] = true: 3 strong upper-wick high-volume rejections sitting ~0.56x ATR above close119
     */
    private fun buildM15SetupWithCustomWall(
        nowMillis: Long,
        weakAgedWall: Boolean = false,
        strongMultiTouchWall: Boolean = false
    ): List<Candle> {
        val tfMs = Timeframe.M15.durationMillis
        val count = 120
        val firstOpen = nowMillis - count * tfMs - 30_000L
        val candles = mutableListOf<Candle>()
        var price = 58_000.0

        // Bars 0..71: mild directional drift so EMAs stack bullish (ADX warm, RSI ~54)
        for (i in 0..71) {
            val openTime = firstOpen + i * tfMs
            val open = price
            val pct = if (i % 3 != 2) 0.0018 else -0.0016
            val close = open * (1.0 + pct)
            val high = maxOf(open, close) * 1.0014
            val low = minOf(open, close) * 0.9986
            price = close
            candles += Candle(openTime, open, high, low, close, 1800.0, openTime + tfMs - 1L, 1800.0 * close, 350L)
        }

        // Bars 72..99: clear HH/HL trend waves with moderate dips so +DI >> -DI (ADX >= 24) & BBW >= 2.0%
        val waveMoves = listOf(
            // 72..76 shallow pullback to low1
            0.0015, -0.0022, -0.0024, -0.0022, -0.0018,
            // 77..82 strong up-leg to high1
            0.0038, 0.0038, 0.0038, 0.0038, 0.0038, 0.0040,
            // 83..86 shallow pullback to low2 (> low1)
            -0.0020, -0.0022, -0.0020, -0.0016,
            // 87..92 up-leg to high2 (> high1, RSI kept ~60)
            0.0032, 0.0032, 0.0032, 0.0032, 0.0032, 0.0034,
            // 93..98 pullback to low3 (> low2)
            -0.0020, -0.0022, -0.0022, -0.0020, -0.0018, -0.0015,
            // 99 climb
            0.0028
        )
        for ((idx, pct) in waveMoves.withIndex()) {
            val i = 72 + idx
            val openTime = firstOpen + i * tfMs
            val open = price
            val close = open * (1.0 + pct)
            val high = maxOf(open, close) * 1.0012
            val low = minOf(open, close) * 0.9988
            price = close
            candles += Candle(openTime, open, high, low, close, 1800.0, openTime + tfMs - 1L, 1800.0 * close, 350L)
        }

        // Bars 100..106: sustained directional push above bar 92 so ADX >= 24 and bar 106 is Higher High (HH)
        val pushMoves = listOf(0.0034, 0.0036, 0.0036, 0.0038, 0.0038, 0.0040, 0.0040)
        for ((idx, pct) in pushMoves.withIndex()) {
            val i = 100 + idx
            val openTime = firstOpen + i * tfMs
            val open = price
            val close = open * (1.0 + pct)
            val high = if (i == 106) close * 1.0012 else maxOf(open, close) * 1.0008
            val low = minOf(open, close) * 0.9990
            price = close
            candles += Candle(openTime, open, high, low, close, 2000.0, openTime + tfMs - 1L, 2000.0 * close, 380L)
        }
        val pivotResistance = candles[106].high

        // Bars 107..114: 8-bar Higher Low cooling pullback (cools RSI & resets MACD Hist < 0)
        val pullMoves = listOf(-0.0045, -0.0045, -0.0042, -0.0040, -0.0038, -0.0034, -0.0020, 0.0012)
        for ((idx, pct) in pullMoves.withIndex()) {
            val i = 107 + idx
            val openTime = firstOpen + i * tfMs
            val open = price
            val close = open * (1.0 + pct)
            val high = maxOf(open, close) * 1.0008
            val low = minOf(open, close) * 0.9988
            price = close
            candles += Candle(openTime, open, high, low, close, 1600.0, openTime + tfMs - 1L, 1600.0 * close, 300L)
        }

        // Bars 115..118: recovery turning MACD Hist > 0 while keeping RSI cleanly below 70.0
        val accelMoves = listOf(0.0060, 0.0065, -0.0020, 0.0060)
        for ((idx, pct) in accelMoves.withIndex()) {
            val i = 115 + idx
            val openTime = firstOpen + i * tfMs
            val open = price
            val close = (open * (1.0 + pct)).coerceAtMost(pivotResistance * 0.9985)
            val high = maxOf(open, close).coerceAtMost(pivotResistance * 0.9992)
            val low = minOf(open, close) * 0.9990
            price = close
            candles += Candle(openTime, open, high, low, close, 2100.0, openTime + tfMs - 1L, 2100.0 * close, 360L)
        }

        // Bar 119: breakout close above pivotResistance with strong volume surge
        val open119 = price
        val close119 = pivotResistance * 1.0018
        val openTime119 = firstOpen + 119 * tfMs
        candles += Candle(
            openTime = openTime119,
            open = open119,
            high = close119 * 1.0012,
            low = open119 * 0.9990,
            close = close119,
            volume = 5500.0,
            closeTime = openTime119 + tfMs - 1L,
            quoteVolume = 5500.0 * close119,
            trades = 800L
        )

        // Approximate ATR around bar 119 is ~0.90% of price
        val estAtr = close119 * 0.0090

        if (weakAgedWall) {
            // Single minor aged wick at bar 34 (85 bars old), low volume (850 vs ~1800 SMA), weak upper wick, ~0.54x actual ATR above close119
            val targetHigh = close119 + estAtr * 0.36
            val old = candles[34]
            val bodyLow = targetHigh * 0.9975
            val bodyTop = targetHigh * 0.9995
            candles[34] = old.copy(
                open = bodyLow,
                close = bodyTop,
                high = targetHigh,
                low = bodyLow * 0.992,
                volume = 850.0
            )
        }

        if (strongMultiTouchWall) {
            // 3 distinct high-volume strong-rejection peaks earlier in history [46, 56, 66]
            // so recent pivots [82, 92, 106] remain cleanly UPTREND_HH_HL while M15 + H1 + H4 share this strong wall
            val wallPrice = close119 + estAtr * 0.56
            for (idx in listOf(46, 56, 66)) {
                val orig = candles[idx]
                val bodyTop = wallPrice * 0.991
                val bodyBottom = wallPrice * 0.986
                candles[idx] = orig.copy(
                    open = bodyTop,
                    close = bodyBottom,
                    high = wallPrice,
                    low = bodyBottom * 0.998,
                    volume = 4800.0
                )
                for (adj in (idx - 3)..(idx + 2)) {
                    if (adj != idx && adj in candles.indices && candles[adj].high >= wallPrice) {
                        candles[adj] = candles[adj].copy(high = wallPrice * 0.994)
                    }
                }
            }
        }

        return candles
    }

    @Test
    fun weakAgedMinorResistanceWithin065AtrPassesGate10On90PlusSetup() {
        val now = 1_700_000_000_000L
        val m15 = buildM15SetupWithCustomWall(now, weakAgedWall = true)
        val close119 = m15.last().close

        val d1Bull = buildSteadyUptrend(90, Timeframe.D1, now, startPrice = 42_000.0, stepPct = 0.005)
        val h4Bull = buildSteadyUptrend(90, Timeframe.H4, now, startPrice = 48_000.0, stepPct = 0.0035)
        val h1Bull = buildSteadyUptrend(90, Timeframe.H1, now, startPrice = 54_000.0, stepPct = 0.0022)

        val eval = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(
                Timeframe.D1 to d1Bull,
                Timeframe.H4 to h4Bull,
                Timeframe.H1 to h1Bull,
                Timeframe.M15 to m15
            ),
            ticker = tickerFor("BTCUSDT", close119),
            config = BotConfig(highAccuracyScoreThreshold = 80, minNetRiskRewardRatio = 1.5),
            nowMillis = now
        )

        val assessment = eval.obstacleAssessment
        assertNotNull(assessment)
        assertTrue("Expected Confluence Score >= 90, got ${eval.confluenceScore} (${eval.categoryScores})", eval.confluenceScore >= 90)
        assertEquals(ObstacleCategory.WEAK_OBSTACLE, assessment!!.category)
        assertNotNull(assessment.distanceAtr)
        // Confirm the obstacle is genuinely inside the old 0.65x ATR cutoff
        assertTrue("Expected obstacle < 0.65x ATR (was ${assessment.distanceAtr})", assessment.distanceAtr!! < 0.65)
        assertTrue("Gate 10 should pass weak/aged wall: ${assessment.reason}", assessment.passed)
        assertTrue("Expected all 10 gates passed, failed: ${eval.gates.filter { !it.passed }}", eval.gates.all { it.passed })
        assertEquals("Expected CONFIRMED_LONG, rejectionReasons=${eval.rejectionReasons}", HighAccuracyDecision.CONFIRMED_LONG, eval.decision)
    }

    @Test
    fun strongMultiTouchHtfResistanceRejectsEvenWhenScoreExceeds90() {
        val now = 1_700_000_000_000L
        val m15 = buildM15SetupWithCustomWall(now, strongMultiTouchWall = true)
        val close119 = m15.last().close
        val strongHtfWall = close119 * 1.0052 // matches ~0.56x ATR M15 wall

        val d1Bull = buildSteadyUptrend(90, Timeframe.D1, now, startPrice = close119 * 0.78, stepPct = 0.005)
        val h4Bull = buildSteadyUptrend(
            90,
            Timeframe.H4,
            now,
            startPrice = close119 * 0.848,
            stepPct = 0.0035,
            peakTargetAboveFinalClose = strongHtfWall
        )
        val h1Bull = buildSteadyUptrend(
            90,
            Timeframe.H1,
            now,
            startPrice = close119 * 0.901,
            stepPct = 0.0022,
            peakTargetAboveFinalClose = strongHtfWall
        )

        val eval = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(
                Timeframe.D1 to d1Bull,
                Timeframe.H4 to h4Bull,
                Timeframe.H1 to h1Bull,
                Timeframe.M15 to m15
            ),
            ticker = tickerFor("BTCUSDT", close119),
            config = BotConfig(highAccuracyScoreThreshold = 80, minNetRiskRewardRatio = 1.5),
            nowMillis = now
        )

        val assessment = eval.obstacleAssessment
        assertNotNull(assessment)
        assertTrue("Expected Confluence Score >= 90 to test non-override, got ${eval.confluenceScore} (${eval.categoryScores})", eval.confluenceScore >= 90)
        assertEquals(ObstacleCategory.STRONG_OBSTACLE, assessment!!.category)
        assertFalse("Strong HTF multi-touch wall blocking TP1 must fail Gate 10", assessment.passed)
        assertEquals(HighAccuracyDecision.NO_TRADE, eval.decision)
        assertNull(eval.netTradePlan)
        assertTrue(eval.rejectionReasons.any { it.contains("STRONG OBSTACLE") })
    }

    @Test
    fun moderateObstacleRejectsWhenChokedAndAllowsWithAdequateTp1Runway() {
        val entryPrice = 10_000.0
        val atr = 100.0
        val plan = NetTradePlan(
            direction = HighAccuracyDecision.CONFIRMED_LONG,
            entryPrice = entryPrice,
            stopLoss = 9_850.0, // risk 150
            takeProfit1 = 10_225.0, // +225 (+2.25 ATR)
            takeProfit2 = 10_375.0,
            takeProfit3 = 10_525.0,
            positionSizeUnits = 1.0,
            notionalUsd = 10_000.0,
            requiredMarginUsd = 1_000.0,
            estLiquidationPrice = 9_050.0,
            estLiquidationDistancePct = 9.5,
            grossRiskRewardTp1 = 1.5,
            grossRiskRewardTp2 = 2.5,
            netRiskRewardTp1 = 1.38,
            netRiskRewardTp2 = 2.30,
            roundTripFeeAndSlippagePct = 0.16,
            estimatedFundingCostPct = 0.01,
            netRiskDollar = 167.0
        )

        // Moderate level: 2 reactions, moderate rejection (0.35), 1.3x volume -> wallStrengthScore ~50 -> MODERATE
        val chokedLevel = StructuralLevel(
            price = 10_060.0, // 0.60x ATR, only 26.7% TP1 space, ~0.26R net
            isResistance = true,
            reactionCount = 2,
            weightedReactions = 1.9,
            lastReactionAgeBars = 5,
            invalidationCount = 0,
            isInvalidated = false,
            rejectionStrength = 0.35,
            volumeRatioAtLevel = 1.3,
            sourceTimeframe = Timeframe.M15
        )
        val emptyPa = PriceActionSetup(
            confirmedBreakout = BreakoutDirection.NONE,
            breakoutRetest = BreakoutDirection.NONE,
            structure = MarketStructureState.UPTREND_HH_HL,
            candlePattern = CandlePatternType.NONE,
            srReaction = SrReactionType.NONE,
            swingHighs = listOf(chokedLevel.price),
            swingLows = emptyList(),
            details = emptyList(),
            resistanceLevels = listOf(chokedLevel)
        )

        val chokedResult = StructuralObstacleAssessor.assess(
            isShort = false,
            entryTimeframe = Timeframe.M15,
            entryClosePrice = entryPrice,
            atr14 = atr,
            entryVolumeRatio = 1.2,
            candidatePlan = plan,
            entryPa = emptyPa,
            tfPriceActionMap = emptyMap(),
            config = BotConfig()
        )
        assertEquals(ObstacleCategory.MODERATE_OBSTACLE, chokedResult.category)
        assertFalse("Choked moderate obstacle (<1.05R net) must reject", chokedResult.passed)

        // Moderate level with clear TP1 runway and > 1.05R net: price = 10_210 (2.10x ATR, 93% TP1, 1.15R net)
        val clearedLevel = chokedLevel.copy(price = 10_210.0)
        val clearedResult = StructuralObstacleAssessor.assess(
            isShort = false,
            entryTimeframe = Timeframe.M15,
            entryClosePrice = entryPrice,
            atr14 = atr,
            entryVolumeRatio = 1.2,
            candidatePlan = plan,
            entryPa = emptyPa.copy(swingHighs = listOf(clearedLevel.price), resistanceLevels = listOf(clearedLevel)),
            tfPriceActionMap = emptyMap(),
            config = BotConfig()
        )
        assertEquals(ObstacleCategory.MODERATE_OBSTACLE, clearedResult.category)
        assertTrue("Moderate obstacle with 93% TP1 space and >=1.05R net must pass", clearedResult.passed)
    }

    @Test
    fun invalidatedBrokenLevelsAreExcludedFromObstacleRejection() {
        val entryPrice = 10_000.0
        val atr = 100.0
        val brokenLevel = StructuralLevel(
            price = 10_040.0, // only 0.40x ATR, would block if active
            isResistance = true,
            reactionCount = 1,
            weightedReactions = 0.2,
            lastReactionAgeBars = 40,
            invalidationCount = 3,
            isInvalidated = true,
            rejectionStrength = 0.5,
            volumeRatioAtLevel = 1.5,
            sourceTimeframe = Timeframe.M15
        )
        val pa = PriceActionSetup(
            confirmedBreakout = BreakoutDirection.BULLISH,
            breakoutRetest = BreakoutDirection.NONE,
            structure = MarketStructureState.UPTREND_HH_HL,
            candlePattern = CandlePatternType.NONE,
            srReaction = SrReactionType.NONE,
            swingHighs = listOf(10_040.0),
            swingLows = emptyList(),
            details = emptyList(),
            resistanceLevels = listOf(brokenLevel)
        )

        val result = StructuralObstacleAssessor.assess(
            isShort = false,
            entryTimeframe = Timeframe.M15,
            entryClosePrice = entryPrice,
            atr14 = atr,
            entryVolumeRatio = 1.4,
            candidatePlan = null,
            entryPa = pa,
            tfPriceActionMap = emptyMap(),
            config = BotConfig()
        )
        assertEquals(ObstacleCategory.NO_SIGNIFICANT_OBSTACLE, result.category)
        assertEquals(ObstacleDecision.PASS, result.decision)
        assertTrue(result.passed)
    }

    @Test
    fun strategyAwareThreeStateObstacleProducesWaitForBreakoutOrPullbackAndRejectForImmediateChoke() {
        val entryPrice = 10_000.0
        val atr = 100.0
        val plan = NetTradePlan(
            direction = HighAccuracyDecision.CONFIRMED_LONG,
            entryPrice = entryPrice,
            stopLoss = 9_850.0,
            takeProfit1 = 10_225.0,
            takeProfit2 = 10_375.0,
            takeProfit3 = 10_525.0,
            positionSizeUnits = 1.0,
            notionalUsd = 10_000.0,
            requiredMarginUsd = 1_000.0,
            estLiquidationPrice = 9_050.0,
            estLiquidationDistancePct = 9.5,
            grossRiskRewardTp1 = 1.5,
            grossRiskRewardTp2 = 2.5,
            netRiskRewardTp1 = 1.38,
            netRiskRewardTp2 = 2.30,
            roundTripFeeAndSlippagePct = 0.16,
            estimatedFundingCostPct = 0.01,
            netRiskDollar = 167.0
        )

        // Moderate wall at +125 (+1.25x ATR, ~55% TP1, ~0.65R net): not cleared immediately, not severe immediate choke -> WAIT under Adaptive Strategy
        val waitModerateLevel = StructuralLevel(
            price = 10_125.0,
            isResistance = true,
            reactionCount = 2,
            weightedReactions = 1.9,
            lastReactionAgeBars = 6,
            invalidationCount = 0,
            isInvalidated = false,
            rejectionStrength = 0.35,
            volumeRatioAtLevel = 1.3,
            sourceTimeframe = Timeframe.M15
        )
        val paWait = PriceActionSetup(
            confirmedBreakout = BreakoutDirection.NONE,
            breakoutRetest = BreakoutDirection.NONE,
            structure = MarketStructureState.UPTREND_HH_HL,
            candlePattern = CandlePatternType.NONE,
            srReaction = SrReactionType.NONE,
            swingHighs = listOf(waitModerateLevel.price),
            swingLows = emptyList(),
            details = emptyList(),
            resistanceLevels = listOf(waitModerateLevel)
        )

        val waitResult = StructuralObstacleAssessor.assess(
            isShort = false,
            entryTimeframe = Timeframe.M15,
            entryClosePrice = entryPrice,
            atr14 = atr,
            entryVolumeRatio = 1.2,
            candidatePlan = plan,
            entryPa = paWait,
            tfPriceActionMap = emptyMap(),
            config = BotConfig(),
            selectedStrategy = AdaptiveStrategyType.BULLISH_TREND_FOLLOWING,
            regime = MarketRegime8.STRONG_BULLISH_TREND,
            lifecycleStage = TrendLifecycleStage.ACTIVE_TREND
        )
        assertEquals(ObstacleCategory.MODERATE_OBSTACLE, waitResult.category)
        assertEquals(ObstacleDecision.WAIT, waitResult.decision)
        assertFalse(waitResult.passed)
        assertTrue(waitResult.reason.startsWith("WAIT:"))

        // Reversal strategy tolerates moderate obstacle at 0.72+ TP1 / 1.05+R net
        val reversalFriendlyModerate = waitModerateLevel.copy(price = 10_190.0) // +1.90x ATR, ~84% TP1, ~1.04R? wait: (190-17)/167 = 1.036 -> use 10_195 -> (195-17)/167 = 1.066R >= 1.05R
        val reversalPass = StructuralObstacleAssessor.assess(
            isShort = false,
            entryTimeframe = Timeframe.M15,
            entryClosePrice = entryPrice,
            atr14 = atr,
            entryVolumeRatio = 1.2,
            candidatePlan = plan,
            entryPa = paWait.copy(
                swingHighs = listOf(reversalFriendlyModerate.copy(price = 10_195.0).price),
                resistanceLevels = listOf(reversalFriendlyModerate.copy(price = 10_195.0))
            ),
            tfPriceActionMap = emptyMap(),
            config = BotConfig(),
            selectedStrategy = AdaptiveStrategyType.BULLISH_REVERSAL,
            regime = MarketRegime8.TREND_TRANSITION,
            lifecycleStage = TrendLifecycleStage.REVERSAL_NEW_TREND
        )
        assertEquals(ObstacleCategory.MODERATE_OBSTACLE, reversalPass.category)
        assertEquals(ObstacleDecision.PASS, reversalPass.decision)
        assertTrue(reversalPass.passed)

        // Direct strong HTF obstacle very close (< 0.75x ATR, < 0.90R) -> REJECT
        val directStrongWall = StructuralLevel(
            price = 10_045.0,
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
        val rejectResult = StructuralObstacleAssessor.assess(
            isShort = false,
            entryTimeframe = Timeframe.M15,
            entryClosePrice = entryPrice,
            atr14 = atr,
            entryVolumeRatio = 1.2,
            candidatePlan = plan,
            entryPa = paWait.copy(swingHighs = listOf(directStrongWall.price), resistanceLevels = listOf(directStrongWall)),
            tfPriceActionMap = mapOf(
                Timeframe.H4 to paWait.copy(swingHighs = listOf(directStrongWall.price), resistanceLevels = listOf(directStrongWall))
            ),
            config = BotConfig(),
            selectedStrategy = AdaptiveStrategyType.BULLISH_TREND_FOLLOWING,
            regime = MarketRegime8.STRONG_BULLISH_TREND,
            lifecycleStage = TrendLifecycleStage.ACTIVE_TREND
        )
        assertEquals(ObstacleCategory.STRONG_OBSTACLE, rejectResult.category)
        assertEquals(ObstacleDecision.REJECT, rejectResult.decision)
        assertFalse(rejectResult.passed)
    }
}
