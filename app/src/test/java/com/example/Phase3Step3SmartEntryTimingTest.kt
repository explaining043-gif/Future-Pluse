package com.example

import com.example.analysis.FailedBreakoutDetector
import com.example.analysis.FibonacciEngine
import com.example.analysis.HighAccuracySignalEngine
import com.example.analysis.SharedIndicatorEngine
import com.example.analysis.SmartEntryTimingEngine
import com.example.analysis.TechnicalAnalyzer
import com.example.model.BotConfig
import com.example.model.BreakoutDirection
import com.example.model.Candle
import com.example.model.CandlePatternType
import com.example.model.ConfirmationStatus
import com.example.model.FailedBreakoutAnalysis
import com.example.model.FailedBreakoutDirection
import com.example.model.FailedBreakoutEvent
import com.example.model.FailedBreakoutType
import com.example.model.FibGoldenPocket
import com.example.model.FibLevel
import com.example.model.FibLevelKind
import com.example.model.FibPriceInteraction
import com.example.model.FibSwingDirection
import com.example.model.FibonacciAnalysis
import com.example.model.HighAccuracyDecision
import com.example.model.HighAccuracySignalState
import com.example.model.MarketFeedSource
import com.example.model.MarketStructureAnalysis
import com.example.model.MarketStructureState
import com.example.model.ModuleDataQuality
import com.example.model.ModuleDirection
import com.example.model.NetTradePlan
import com.example.model.ObstacleCategory
import com.example.model.OrderFlowAnalysis
import com.example.model.PriceActionSetup
import com.example.model.SmartEntryTimingState
import com.example.model.SrReactionType
import com.example.model.StructureConfirmationState
import com.example.model.StructuralObstacleAssessment
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import com.example.model.TimeframeTrendStatus
import com.example.model.TrendBias
import com.example.model.VwapAnalysis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class Phase3Step3SmartEntryTimingTest {

    @Before
    fun clearCaches() {
        FibonacciEngine.clearCacheForTesting()
        FailedBreakoutDetector.clearCacheForTesting()
        SharedIndicatorEngine.clearCacheForTesting()
    }

    private fun buildDetailedTestCandles(
        isShort: Boolean = false,
        overextended: Boolean = false,
        count: Int = 60
    ): List<Candle> {
        val step = Timeframe.M15.durationMillis
        val startOpenMillis = 1_700_006_400_000L
        var price = 100.0
        return (0 until count).map { i ->
            val openTime = startOpenMillis + i * step
            val delta = when {
                !isShort && overextended && i >= count - 6 -> 1.85
                !isShort && i < count - 8 -> 0.35
                !isShort && i >= count - 8 && i < count - 2 -> -0.25
                !isShort -> 0.25
                isShort && overextended && i >= count - 6 -> -1.85
                isShort && i < count - 8 -> -0.35
                isShort && i >= count - 8 && i < count - 2 -> 0.25
                else -> -0.25
            }
            val open = price
            val close = (open + delta).coerceAtLeast(10.0)
            val high = maxOf(open, close) + 0.4
            val low = minOf(open, close) - 0.4
            price = close
            Candle(
                openTime = openTime,
                open = open,
                high = high,
                low = low,
                close = close,
                volume = 2_500.0,
                closeTime = openTime + step - 1L,
                quoteVolume = 2_500.0 * close,
                trades = 350L
            )
        }
    }

    private fun statusFor(price: Double, isShort: Boolean): TimeframeTrendStatus = TimeframeTrendStatus(
        timeframe = Timeframe.M15,
        roleLabel = "Entry",
        trend = if (!isShort) TrendBias.STRONG_BULLISH else TrendBias.STRONG_BEARISH,
        ema9 = if (!isShort) price - 0.3 else price + 0.3,
        ema21 = if (!isShort) price - 0.8 else price + 0.8,
        ema50 = if (!isShort) price - 2.0 else price + 2.0,
        ema200 = if (!isShort) price - 5.0 else price + 5.0,
        adx14 = 28.0,
        plusDi = if (!isShort) 28.0 else 12.0,
        minusDi = if (!isShort) 12.0 else 28.0,
        rsi14 = if (!isShort) 56.0 else 44.0,
        macdHist = if (!isShort) 0.45 else -0.45,
        atr14 = 1.2,
        marketStructure = if (!isShort) MarketStructureState.UPTREND_HH_HL else MarketStructureState.DOWNTREND_LH_LL,
        closedAtMillis = 1_700_050_000_000L
    )

    private fun fibFor(entryPrice: Double, isShort: Boolean, distanceAtr: Double, insideGp: Boolean): FibonacciAnalysis {
        val gpLow = if (insideGp) entryPrice - 0.5 else if (!isShort) entryPrice - distanceAtr * 1.2 - 1.0 else entryPrice + distanceAtr * 1.2
        val gpHigh = if (insideGp) entryPrice + 0.5 else gpLow + 0.8
        val gpMid = (gpLow + gpHigh) * 0.5
        val sLow = if (!isShort) gpLow - 4.0 else gpLow - 6.0
        val sHigh = if (!isShort) gpHigh + 6.0 else gpHigh + 4.0
        return FibonacciAnalysis(
            timeframe = Timeframe.M15,
            direction = if (!isShort) FibSwingDirection.BULLISH else FibSwingDirection.BEARISH,
            swingHighPrice = sHigh,
            swingLowPrice = sLow,
            swingHighIndex = 40,
            swingLowIndex = 20,
            swingHighTimestampMillis = 1_700_040_000_000L,
            swingLowTimestampMillis = 1_700_020_000_000L,
            anchorConfirmedAtIndex = 43,
            evaluatedPrice = entryPrice,
            retracementLevels = listOf(
                FibLevel(0.618, "0.618", FibLevelKind.RETRACEMENT, gpHigh, 0.2, distanceAtr, FibPriceInteraction.TOUCHING)
            ),
            goldenPocket = FibGoldenPocket(
                lowerPrice = gpLow,
                upperPrice = gpHigh,
                midpoint = gpMid,
                distancePct = 0.2,
                distanceAtr = distanceAtr,
                isPriceInside = insideGp,
                interaction = if (insideGp) FibPriceInteraction.REJECTING else FibPriceInteraction.NONE
            ),
            extensionLevels = emptyList(),
            nearestLevel = null,
            activeInteraction = if (insideGp) FibPriceInteraction.REJECTING else FibPriceInteraction.NONE,
            activeInteractionLevel = if (insideGp) "Golden Pocket" else null,
            confluenceZones = emptyList(),
            dataQuality = ModuleDataQuality.VALID,
            summary = "Test Fib"
        )
    }

    private fun planFor(entryPrice: Double, isShort: Boolean, rrTp2: Double = 2.4): NetTradePlan {
        val sl = if (!isShort) entryPrice - 1.5 else entryPrice + 1.5
        val tp1 = if (!isShort) entryPrice + 2.2 else entryPrice - 2.2
        val tp2 = if (!isShort) entryPrice + 3.8 else entryPrice - 3.8
        val tp3 = if (!isShort) entryPrice + 5.2 else entryPrice - 5.2
        return NetTradePlan(
            direction = if (!isShort) HighAccuracyDecision.CONFIRMED_LONG else HighAccuracyDecision.CONFIRMED_SHORT,
            entryPrice = entryPrice,
            stopLoss = sl,
            takeProfit1 = tp1,
            takeProfit2 = tp2,
            takeProfit3 = tp3,
            positionSizeUnits = 10.0,
            notionalUsd = entryPrice * 10.0,
            requiredMarginUsd = entryPrice,
            estLiquidationPrice = if (!isShort) entryPrice * 0.9 else entryPrice * 1.1,
            estLiquidationDistancePct = 10.0,
            grossRiskRewardTp1 = 1.5,
            grossRiskRewardTp2 = rrTp2 + 0.1,
            netRiskRewardTp1 = 1.35,
            netRiskRewardTp2 = rrTp2,
            roundTripFeeAndSlippagePct = 0.16,
            estimatedFundingCostPct = 0.01,
            netRiskDollar = 25.0
        )
    }

    private fun clearObstacle(): StructuralObstacleAssessment = StructuralObstacleAssessment(
        category = ObstacleCategory.NO_SIGNIFICANT_OBSTACLE,
        obstaclePrice = null,
        distanceAtr = null,
        distancePct = null,
        wallStrengthScore = 0,
        threatIndex = 0,
        reactionCount = 0,
        lastReactionAgeBars = null,
        rejectionStrengthPct = 0,
        volumeRatioAtLevel = 1.0,
        htfConfluence = emptyList(),
        tp1SpacePct = 100.0,
        obstacleNetRr = null,
        passed = true,
        reason = "Clear runway"
    )

    private fun vwapFor(entryPrice: Double, isShort: Boolean, sigma: Double = if (!isShort) 0.5 else -0.5) = VwapAnalysis(
        sessionVwap = if (!isShort) entryPrice - 0.5 else entryPrice + 0.5,
        anchoredVwap = entryPrice,
        anchoredLabel = "Swing",
        upperBand1Sigma = entryPrice + 1.0,
        lowerBand1Sigma = entryPrice - 1.0,
        upperBand2Sigma = entryPrice + 2.0,
        lowerBand2Sigma = entryPrice - 2.0,
        sigmaDeviation = sigma,
        priceDistancePct = 0.3,
        vwapSlopeUp = !isShort,
        vwapSlopeDown = isShort,
        direction = if (!isShort) ModuleDirection.BULLISH else ModuleDirection.BEARISH,
        confirmationStatus = ConfirmationStatus.CONFIRMED,
        dataQuality = ModuleDataQuality.VALID,
        explanation = "Aligned VWAP"
    )

    private fun structureFor(isShort: Boolean) = MarketStructureAnalysis(
        state = if (!isShort) MarketStructureState.UPTREND_HH_HL else MarketStructureState.DOWNTREND_LH_LL,
        lastEvent = null,
        latestBos = null,
        latestChoch = null,
        lastSwingHigh = 122.0,
        lastSwingLow = 108.0,
        swingHighCount = 4,
        swingLowCount = 4,
        details = listOf("Structural alignment verified"),
        externalState = if (!isShort) MarketStructureState.UPTREND_HH_HL else MarketStructureState.DOWNTREND_LH_LL,
        internalState = if (!isShort) MarketStructureState.UPTREND_HH_HL else MarketStructureState.DOWNTREND_LH_LL,
        structureConfirmation = if (!isShort) StructureConfirmationState.BULLISH_CONFIRMED else StructureConfirmationState.BEARISH_CONFIRMED,
        externalSwingHigh = 123.0,
        externalSwingLow = 107.0
    )

    private fun paFor(isShort: Boolean) = PriceActionSetup(
        confirmedBreakout = if (!isShort) BreakoutDirection.BULLISH else BreakoutDirection.BEARISH,
        breakoutRetest = if (!isShort) BreakoutDirection.BULLISH else BreakoutDirection.BEARISH,
        structure = if (!isShort) MarketStructureState.UPTREND_HH_HL else MarketStructureState.DOWNTREND_LH_LL,
        candlePattern = if (!isShort) CandlePatternType.BULLISH_ENGULFING else CandlePatternType.BEARISH_ENGULFING,
        srReaction = if (!isShort) SrReactionType.SUPPORT_BOUNCE else SrReactionType.RESISTANCE_REJECTION,
        swingHighs = listOf(122.0),
        swingLows = listOf(108.0),
        details = listOf("Retest confirmed")
    )

    private fun cleanFailedBreakout() = FailedBreakoutAnalysis(
        timeframe = Timeframe.M15,
        latestEvent = null,
        recentEvents = emptyList(),
        hasActiveBullTrap = false,
        hasActiveBearTrap = false,
        dataQuality = ModuleDataQuality.VALID,
        summary = "No traps"
    )

    @Test
    fun test01_strongGoldenPocketLongAndShortReturnEnterNowWithFullPopulatedBreakdowns() {
        for (isShort in listOf(false, true)) {
            val candles = buildDetailedTestCandles(isShort = isShort, overextended = false)
            val price = candles.last().close
            val res = SmartEntryTimingEngine.analyze(
                symbol = "BTCUSDT",
                timeframe = Timeframe.M15,
                candles = candles,
                isShort = isShort,
                entryPrice = price,
                atr = 1.2,
                fibonacci = fibFor(price, isShort, distanceAtr = 0.1, insideGp = true),
                failedBreakout = cleanFailedBreakout(),
                marketStructure = structureFor(isShort),
                smc = null,
                vwap = vwapFor(price, isShort),
                netTradePlan = planFor(price, isShort, rrTp2 = 2.4),
                volumeRatio = 1.65,
                rsi = if (!isShort) 55.0 else 45.0,
                macdHist = if (!isShort) 0.45 else -0.45,
                entryStatus = statusFor(price, isShort),
                priceAction = paFor(isShort),
                obstacleAssessment = clearObstacle()
            )
            assertEquals("Expected ENTER_NOW for isShort=$isShort, got ${res.timingState}: ${res.summary}", SmartEntryTimingState.ENTER_NOW, res.timingState)
            assertTrue("Expected score >= 75, got ${res.entryQualityScore}", res.entryQualityScore >= 75)
            assertTrue("Category breakdowns must contain non-empty factors", res.categoryBreakdowns.all { it.factors.isNotEmpty() })
            assertEquals(res.entryQualityScore, res.categoryBreakdowns.sumOf { it.score })
            assertEquals(res.trendScore + res.marketStructureScore + res.confluenceScore + res.riskRewardScore, res.entryQualityScore)
            assertTrue("Missing live orderFlow must be recorded cleanly", res.missingFactors.any { it.contains("Order Flow", ignoreCase = true) })
        }
    }

    @Test
    fun test02_overextendedLongAndShortTriggerWaitPullbackAntiChase() {
        for (isShort in listOf(false, true)) {
            val candles = buildDetailedTestCandles(isShort = isShort, overextended = true)
            val price = candles.last().close
            val res = SmartEntryTimingEngine.analyze(
                symbol = "ETHUSDT",
                timeframe = Timeframe.M15,
                candles = candles,
                isShort = isShort,
                entryPrice = price,
                atr = 1.0,
                fibonacci = fibFor(price, isShort, distanceAtr = 2.6, insideGp = false),
                failedBreakout = cleanFailedBreakout(),
                marketStructure = structureFor(isShort),
                smc = null,
                vwap = vwapFor(price, isShort, sigma = if (!isShort) 2.7 else -2.7),
                netTradePlan = planFor(price, isShort, rrTp2 = 2.2),
                volumeRatio = 1.4,
                rsi = if (!isShort) 75.5 else 24.5,
                macdHist = if (!isShort) 0.35 else -0.35,
                entryStatus = statusFor(
                    price = if (!isShort) price - 3.5 else price + 3.5, // EMA21 lags far behind price -> > 2 ATR stretched
                    isShort = isShort
                ),
                priceAction = paFor(isShort).copy(confirmedBreakout = BreakoutDirection.NONE, breakoutRetest = BreakoutDirection.NONE),
                obstacleAssessment = clearObstacle()
            )
            assertEquals(SmartEntryTimingState.WAIT_PULLBACK, res.timingState)
            assertTrue(res.isOverextended)
            assertNotNull(res.suggestedEntryZoneLower)
            assertNotNull(res.suggestedEntryZoneUpper)
        }
    }

    @Test
    fun test03_weakMomentumOrLowVolumeTriggersWaitConfirmation() {
        val candles = buildDetailedTestCandles(isShort = false, overextended = false)
        val price = candles.last().close
        val res = SmartEntryTimingEngine.analyze(
            symbol = "SOLUSDT",
            timeframe = Timeframe.M15,
            candles = candles,
            isShort = false,
            entryPrice = price,
            atr = 1.2,
            fibonacci = fibFor(price, false, distanceAtr = 0.2, insideGp = true),
            failedBreakout = cleanFailedBreakout(),
            marketStructure = structureFor(false),
            smc = null,
            vwap = vwapFor(price, false),
            netTradePlan = planFor(price, false),
            volumeRatio = 0.65, // subdued volume
            rsi = 52.0,
            macdHist = -0.1, // momentum not yet confirmed
            entryStatus = statusFor(price, false),
            priceAction = paFor(false),
            obstacleAssessment = clearObstacle()
        )
        assertEquals(SmartEntryTimingState.WAIT_CONFIRMATION, res.timingState)
    }

    @Test
    fun test04_missingDataDoesNotCountAsPositiveConfirmation() {
        val candles = buildDetailedTestCandles(isShort = false)
        val price = candles.last().close
        val withMissing = SmartEntryTimingEngine.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            candles = candles,
            isShort = false,
            entryPrice = price,
            atr = 1.2,
            fibonacci = null,
            failedBreakout = null,
            marketStructure = null,
            smc = null,
            vwap = null,
            netTradePlan = null,
            volumeRatio = 1.3,
            rsi = 54.0,
            macdHist = 0.45
        )
        assertTrue(withMissing.missingFactors.size >= 4)
        assertEquals(0, withMissing.riskRewardScore)
        val fibFactor = withMissing.categoryBreakdowns
            .flatMap { it.factors }
            .first { it.factorName.contains("Fibonacci") }
        assertEquals(0, fibFactor.score)
        assertTrue(fibFactor.missingOrUnavailable.isNotEmpty())
        assertEquals(SmartEntryTimingState.NO_TRADE, withMissing.timingState)
    }

    @Test
    fun test05_opposingFailedBreakoutTrapAndWideSpreadBlockEnterNow() {
        val candles = buildDetailedTestCandles(isShort = false)
        val price = candles.last().close
        val bullTrapEvent = FailedBreakoutEvent(
            eventKey = "k",
            type = FailedBreakoutType.BULL_TRAP,
            direction = FailedBreakoutDirection.BEARISH_FAILURE,
            levelPrice = price + 0.5,
            levelSource = "Swing High",
            confirmationStatus = ConfirmationStatus.CONFIRMED,
            detectionTimestampMillis = candles.last().closeTime,
            breakoutBarIndex = candles.lastIndex - 1,
            failureBarIndex = candles.lastIndex,
            ageBars = 0,
            breakoutExtremePrice = price + 1.5,
            breakoutClosePrice = price + 0.8,
            failureClosePrice = price,
            wickRejectionRatio = 0.55,
            pierceAtr = 0.8,
            volumeRatio = 1.9,
            volumeDataAvailable = true,
            corroboratedByLiquiditySweep = true,
            closedBackInside = true,
            isBullTrap = true,
            isBearTrap = false,
            reason = "Confirmed bull trap"
        )
        val trapped = SmartEntryTimingEngine.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            candles = candles,
            isShort = false,
            entryPrice = price,
            atr = 1.2,
            fibonacci = fibFor(price, false, 0.1, true),
            failedBreakout = FailedBreakoutAnalysis(
                Timeframe.M15, bullTrapEvent, listOf(bullTrapEvent), true, false, ModuleDataQuality.VALID, "Trap"
            ),
            marketStructure = structureFor(false),
            smc = null,
            vwap = vwapFor(price, false),
            netTradePlan = planFor(price, false),
            volumeRatio = 1.6,
            rsi = 55.0,
            macdHist = 0.45,
            entryStatus = statusFor(price, false),
            priceAction = paFor(false),
            obstacleAssessment = clearObstacle()
        )
        assertEquals(SmartEntryTimingState.NO_TRADE, trapped.timingState)
        assertNotNull(trapped.activeTrapWarning)

        val wideSpreadOrderFlow = OrderFlowAnalysis(
            orderBookImbalance = 0.3,
            bidVolumeTopLevels = 10.0,
            askVolumeTopLevels = 6.0,
            bidDepthUsd = 50_000.0,
            askDepthUsd = 30_000.0,
            spreadPct = 0.25, // wide spread > 0.18%
            restingLiquidityDeltaPct = 10.0,
            aggressiveBuyVolume = 20_000.0,
            aggressiveSellVolume = 10_000.0,
            executedDeltaRatio = 0.3,
            volumeAnomalyRatio = 1.5,
            volumeAnomalyDetected = false,
            direction = ModuleDirection.BULLISH,
            confirmationStatus = ConfirmationStatus.CONFIRMED,
            dataQuality = ModuleDataQuality.VALID,
            explanation = "Wide spread"
        )
        val spreadBlocked = SmartEntryTimingEngine.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            candles = candles,
            isShort = false,
            entryPrice = price,
            atr = 1.2,
            fibonacci = fibFor(price, false, 0.1, true),
            failedBreakout = cleanFailedBreakout(),
            marketStructure = structureFor(false),
            smc = null,
            vwap = vwapFor(price, false),
            netTradePlan = planFor(price, false),
            volumeRatio = 1.6,
            rsi = 55.0,
            macdHist = 0.45,
            entryStatus = statusFor(price, false),
            priceAction = paFor(false),
            orderFlow = wideSpreadOrderFlow,
            obstacleAssessment = clearObstacle()
        )
        assertEquals(SmartEntryTimingState.NO_TRADE, spreadBlocked.timingState)
    }

    @Test
    fun test06_failedHighAccuracyGatesCanNeverBeOverriddenByHighEntryScore() {
        val candles = buildDetailedTestCandles(isShort = false)
        val price = candles.last().close
        val gatedOut = SmartEntryTimingEngine.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            candles = candles,
            isShort = false,
            entryPrice = price,
            atr = 1.2,
            fibonacci = fibFor(price, false, 0.1, true),
            failedBreakout = cleanFailedBreakout(),
            marketStructure = structureFor(false),
            smc = null,
            vwap = vwapFor(price, false),
            netTradePlan = planFor(price, false, rrTp2 = 2.6),
            volumeRatio = 1.8,
            rsi = 55.0,
            macdHist = 0.45,
            entryStatus = statusFor(price, false),
            priceAction = paFor(false),
            obstacleAssessment = clearObstacle(),
            hasMtfConsensus = false,
            highAccuracyGatesPassed = false,
            highAccuracyScorePassed = false
        )
        assertNotEquals(SmartEntryTimingState.ENTER_NOW, gatedOut.timingState)
        assertEquals(SmartEntryTimingState.NO_TRADE, gatedOut.timingState)
    }

    @Test
    fun test07_insufficientCandlesAndHighAccuracyIntegrationAndStandardIsolation() {
        // 1. Insufficient candles -> NO_TRADE
        val tiny = SmartEntryTimingEngine.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            candles = buildDetailedTestCandles(count = 10),
            isShort = false,
            entryPrice = 100.0,
            atr = 1.0,
            fibonacci = null,
            failedBreakout = null,
            marketStructure = null,
            smc = null,
            vwap = null,
            netTradePlan = null,
            volumeRatio = 1.0,
            rsi = 50.0,
            macdHist = 0.0
        )
        assertEquals(SmartEntryTimingState.NO_TRADE, tiny.timingState)

        // 2. HighAccuracySignalEngine enforces WAIT_PULLBACK -> NO_TRADE & null netTradePlan when chasing
        val now = 1_700_100_000_000L
        fun trendSeries(tf: Timeframe, n: Int, start: Double, stepPct: Double, spikeEnd: Boolean = false): List<Candle> {
            val ms = tf.durationMillis
            val first = now - n * ms - 10_000L
            var p = start
            return List(n) { i ->
                val pct = if (spikeEnd && i >= n - 6) 0.022 else if (i % 3 == 2) -stepPct * 0.4 else stepPct
                val o = p
                val c = o * (1.0 + pct)
                p = c
                Candle(first + i * ms, o, maxOf(o, c) * 1.002, minOf(o, c) * 0.998, c, 2_400.0, first + (i + 1) * ms - 1L, 2_400.0 * c, 300L)
            }
        }
        val d1 = trendSeries(Timeframe.D1, 90, 40_000.0, 0.004)
        val h4 = trendSeries(Timeframe.H4, 90, 45_000.0, 0.003)
        val h1 = trendSeries(Timeframe.H1, 90, 48_000.0, 0.0025)
        val m15Overextended = trendSeries(Timeframe.M15, 110, 50_000.0, 0.002, spikeEnd = true)

        val ticker = TickerSnapshot(
            symbol = "BTCUSDT",
            lastPrice = m15Overextended.last().close,
            priceChangePercent24h = 4.0,
            high24h = m15Overextended.last().close * 1.02,
            low24h = m15Overextended.last().close * 0.96,
            volume24h = 50_000.0,
            quoteVolume24h = 2_500_000.0,
            markPrice = m15Overextended.last().close,
            fundingRate = 0.0001,
            nextFundingTime = now + 3_600_000L,
            openInterest = 12_000.0,
            feedSource = MarketFeedSource.BINANCE_FUTURES
        )

        val eval = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = mapOf(
                Timeframe.D1 to d1,
                Timeframe.H4 to h4,
                Timeframe.H1 to h1,
                Timeframe.M15 to m15Overextended
            ),
            ticker = ticker,
            config = BotConfig(highAccuracyScoreThreshold = 60, mtfProfile = com.example.model.MtfProfile.MACRO_15M),
            nowMillis = now
        )

        val timing = eval.institutionalAnalysis?.smartEntryTiming
        assertNotNull(timing)
        assertNotEquals(SmartEntryTimingState.ENTER_NOW, timing!!.timingState)
        assertEquals(HighAccuracyDecision.NO_TRADE, eval.decision)
        assertEquals(HighAccuracySignalState.PENDING, eval.signalState)
        assertNull(eval.netTradePlan)

        // 3. Standard mode isolation: TechnicalAnalyzer produces ChartAnalysis without HighAccuracyEvaluation
        val stdAnalysis = TechnicalAnalyzer.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            ticker = ticker,
            candles = m15Overextended,
            config = BotConfig(analysisMode = com.example.model.AnalysisMode.STANDARD),
            nowMillis = now
        )
        assertNull(stdAnalysis.highAccuracy)
    }
}
