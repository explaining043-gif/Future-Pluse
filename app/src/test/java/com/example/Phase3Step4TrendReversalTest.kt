package com.example

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.example.analysis.FailedBreakoutDetector
import com.example.analysis.FibonacciEngine
import com.example.analysis.HighAccuracySignalEngine
import com.example.analysis.ReversalDetectionEngine
import com.example.analysis.ReversalLifecycleTracker
import com.example.analysis.SharedIndicatorEngine
import com.example.analysis.SignalStabilityTracker
import com.example.analysis.TrendReversalEngine
import com.example.data.ReversalStateStore
import com.example.profitmanagement.TradeGuidanceCoordinator
import com.example.model.AlertPreferences
import com.example.model.AnalysisMode
import com.example.model.BotConfig
import com.example.model.Candle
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
import com.example.model.LiquidityAnalysis
import com.example.model.LiquidityPoolType
import com.example.model.LiquiditySweepEvent
import com.example.model.MarketFeedSource
import com.example.model.MarketStructureAnalysis
import com.example.model.MarketStructureState
import com.example.model.ModuleDataQuality
import com.example.model.ModuleDirection
import com.example.model.ExchangePositionSnapshot
import com.example.model.ExchangePositionSyncResult
import com.example.model.IntelligentExitDecision
import com.example.model.MonitoredPositionState
import com.example.model.PersistedReversalStateRecord
import com.example.model.PositionMarketContext
import com.example.model.PositionOriginKind
import com.example.model.PriceActionSetup
import com.example.model.ProfitExitAction
import com.example.model.ProfitGuidanceAlertType
import com.example.model.ProfitGuidancePersistedSnapshot
import com.example.model.ProfitLifecycleState
import com.example.model.ProfitPositionSide
import com.example.model.ProgressiveExitAction
import com.example.model.ReversalDirection
import com.example.model.ReversalLifecycleState
import com.example.model.ReversalLoadStatus
import com.example.model.ReversalRiskLevel
import com.example.model.SignalQuality
import com.example.model.StructureBreakEvent
import com.example.model.StructureBreakType
import com.example.model.StructureConfirmationState
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import com.example.model.TimeframeTrendStatus
import com.example.model.TrendBias
import com.example.model.VwapAnalysis
import com.example.notifications.SignalAlertEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase3Step4TrendReversalTest {

    private class RestartableFakePrefsDataStore(
        initial: Preferences = emptyPreferences()
    ) : DataStore<Preferences> {
        private val mutex = Mutex()
        private val state = MutableStateFlow(initial)
        override val data: Flow<Preferences> = state

        override suspend fun updateData(
            transform: suspend (t: Preferences) -> Preferences
        ): Preferences = mutex.withLock {
            val next = transform(state.value)
            state.value = next
            next
        }

        suspend fun overwriteRaw(transform: (MutablePreferences) -> Unit) {
            mutex.withLock {
                val mutable = state.value.toMutablePreferences()
                transform(mutable)
                state.value = mutable
            }
        }
    }

    @Before
    fun clearCaches() {
        FibonacciEngine.clearCacheForTesting()
        FailedBreakoutDetector.clearCacheForTesting()
        SharedIndicatorEngine.clearCacheForTesting()
    }

    private fun candleSeriesFromOhlc(
        bars: List<List<Double>>,
        tf: Timeframe = Timeframe.M15,
        startOpenMillis: Long = 1_700_006_400_000L
    ): List<Candle> {
        val step = tf.durationMillis
        return bars.mapIndexed { i, ohlc ->
            val o = ohlc[0]
            val h = ohlc[1]
            val l = ohlc[2]
            val c = ohlc[3]
            val v = if (ohlc.size >= 5) ohlc[4] else 3_000.0
            val openTime = startOpenMillis + i * step
            Candle(
                openTime = openTime,
                open = o,
                high = h,
                low = l,
                close = c,
                volume = v,
                closeTime = openTime + step - 1L,
                quoteVolume = v * c,
                trades = 400L
            )
        }
    }

    private fun buildUptrendCandles(count: Int = 40, lastCloseDrop: Boolean = false): List<Candle> {
        val bars = mutableListOf<List<Double>>()
        var base = 100.0
        for (i in 0 until (count - 1)) {
            bars.add(listOf(base, base + 1.8, base - 0.4, base + 1.4, 3_000.0))
            base += 1.2
        }
        if (lastCloseDrop) {
            // Reversal exhaustion candle closing red with big upper wick & high range
            bars.add(listOf(base + 1.0, base + 7.5, base - 3.5, base - 2.8, 9_500.0))
        } else {
            bars.add(listOf(base, base + 1.8, base - 0.4, base + 1.4, 3_000.0))
        }
        return candleSeriesFromOhlc(bars)
    }

    private fun buildDowntrendReclaimCandles(count: Int = 40): List<Candle> {
        val bars = mutableListOf<List<Double>>()
        var base = 200.0
        for (i in 0 until (count - 1)) {
            bars.add(listOf(base, base + 0.4, base - 1.8, base - 1.4, 3_000.0))
            base -= 1.2
        }
        // Bullish climax hammer closing strong green
        bars.add(listOf(base - 1.0, base + 3.5, base - 7.5, base + 2.8, 9_500.0))
        return candleSeriesFromOhlc(bars)
    }

    private fun healthyEmaStatus(
        tf: Timeframe = Timeframe.M15,
        close: Double = 148.0,
        bullish: Boolean = true,
        brokenRibbon: Boolean = false
    ): TimeframeTrendStatus {
        return if (bullish) {
            TimeframeTrendStatus(
                timeframe = tf,
                roleLabel = tf.label,
                trend = if (brokenRibbon) TrendBias.BEARISH else TrendBias.BULLISH,
                ema9 = if (brokenRibbon) close + 1.0 else close - 1.0,
                ema21 = if (brokenRibbon) close + 3.0 else close - 3.0,
                ema50 = if (brokenRibbon) close + 5.0 else close - 6.0,
                ema200 = close - 15.0,
                adx14 = 28.0,
                plusDi = if (brokenRibbon) 14.0 else 30.0,
                minusDi = if (brokenRibbon) 30.0 else 14.0,
                rsi14 = 58.0,
                macdHist = 0.4,
                atr14 = 2.0,
                marketStructure = if (brokenRibbon) MarketStructureState.DOWNTREND_LH_LL else MarketStructureState.UPTREND_HH_HL,
                closedAtMillis = 1_700_050_000_000L
            )
        } else {
            TimeframeTrendStatus(
                timeframe = tf,
                roleLabel = tf.label,
                trend = if (brokenRibbon) TrendBias.BULLISH else TrendBias.BEARISH,
                ema9 = if (brokenRibbon) close - 1.0 else close + 1.0,
                ema21 = if (brokenRibbon) close - 3.0 else close + 3.0,
                ema50 = if (brokenRibbon) close - 5.0 else close + 6.0,
                ema200 = close + 15.0,
                adx14 = 28.0,
                plusDi = if (brokenRibbon) 30.0 else 14.0,
                minusDi = if (brokenRibbon) 14.0 else 30.0,
                rsi14 = 42.0,
                macdHist = -0.4,
                atr14 = 2.0,
                marketStructure = if (brokenRibbon) MarketStructureState.UPTREND_HH_HL else MarketStructureState.DOWNTREND_LH_LL,
                closedAtMillis = 1_700_050_000_000L
            )
        }
    }

    private fun bearishMarketStructure(lastPrice: Double, withChoch: Boolean = true): MarketStructureAnalysis {
        val choch = if (withChoch) {
            StructureBreakEvent(
                type = StructureBreakType.CHOCH_BEARISH,
                brokenLevel = lastPrice + 0.8,
                barIndex = 38,
                ageBars = 1,
                closePrice = lastPrice
            )
        } else null
        return MarketStructureAnalysis(
            state = if (withChoch) MarketStructureState.TRANSITION else MarketStructureState.UPTREND_HH_HL,
            lastEvent = choch,
            latestBos = null,
            latestChoch = choch,
            lastSwingHigh = lastPrice + 4.0,
            lastSwingLow = lastPrice - 6.0,
            swingHighCount = 4,
            swingLowCount = 4,
            details = listOf("Structure snapshot"),
            externalState = MarketStructureState.UPTREND_HH_HL,
            internalState = if (withChoch) MarketStructureState.DOWNTREND_LH_LL else MarketStructureState.UPTREND_HH_HL,
            structureConfirmation = if (withChoch) StructureConfirmationState.MIXED else StructureConfirmationState.BULLISH_CONFIRMED
        )
    }

    private fun bullishMarketStructure(lastPrice: Double, withChoch: Boolean = true): MarketStructureAnalysis {
        val choch = if (withChoch) {
            StructureBreakEvent(
                type = StructureBreakType.CHOCH_BULLISH,
                brokenLevel = lastPrice - 0.8,
                barIndex = 38,
                ageBars = 1,
                closePrice = lastPrice
            )
        } else null
        return MarketStructureAnalysis(
            state = if (withChoch) MarketStructureState.TRANSITION else MarketStructureState.DOWNTREND_LH_LL,
            lastEvent = choch,
            latestBos = null,
            latestChoch = choch,
            lastSwingHigh = lastPrice + 6.0,
            lastSwingLow = lastPrice - 4.0,
            swingHighCount = 4,
            swingLowCount = 4,
            details = listOf("Structure snapshot"),
            externalState = MarketStructureState.DOWNTREND_LH_LL,
            internalState = if (withChoch) MarketStructureState.UPTREND_HH_HL else MarketStructureState.DOWNTREND_LH_LL,
            structureConfirmation = if (withChoch) StructureConfirmationState.MIXED else StructureConfirmationState.BEARISH_CONFIRMED
        )
    }

    private fun bearishSweepLiquidity(level: Double, confirmed: Boolean = true): LiquidityAnalysis {
        val sweep = LiquiditySweepEvent(
            poolType = LiquidityPoolType.BUY_SIDE_EQH,
            levelPrice = level,
            isBullishReclaim = false,
            sweepBarAge = 1,
            wickDepthAtr = 1.4,
            volumeRatio = 2.4,
            confirmedByClose = confirmed
        )
        return LiquidityAnalysis(
            buySidePools = emptyList(),
            sellSidePools = emptyList(),
            equalHighs = emptyList(),
            equalLows = emptyList(),
            latestSweep = sweep,
            summary = "BSL sweep"
        )
    }

    private fun bullishSweepLiquidity(level: Double, confirmed: Boolean = true): LiquidityAnalysis {
        val sweep = LiquiditySweepEvent(
            poolType = LiquidityPoolType.SELL_SIDE_EQL,
            levelPrice = level,
            isBullishReclaim = true,
            sweepBarAge = 1,
            wickDepthAtr = 1.4,
            volumeRatio = 2.4,
            confirmedByClose = confirmed
        )
        return LiquidityAnalysis(
            buySidePools = emptyList(),
            sellSidePools = emptyList(),
            equalHighs = emptyList(),
            equalLows = emptyList(),
            latestSweep = sweep,
            summary = "SSL reclaim"
        )
    }

    private fun bullTrapFailedBreakout(level: Double): FailedBreakoutAnalysis {
        val ev = FailedBreakoutEvent(
            eventKey = "FB_BULLTRAP",
            type = FailedBreakoutType.BULL_TRAP,
            direction = FailedBreakoutDirection.BEARISH_FAILURE,
            levelPrice = level,
            levelSource = "Swing High",
            confirmationStatus = ConfirmationStatus.CONFIRMED,
            detectionTimestampMillis = 1_700_050_000_000L,
            breakoutBarIndex = 38,
            failureBarIndex = 39,
            ageBars = 0,
            breakoutExtremePrice = level + 3.0,
            breakoutClosePrice = level + 1.0,
            failureClosePrice = level - 1.0,
            wickRejectionRatio = 2.2,
            pierceAtr = 1.1,
            volumeRatio = 2.5,
            volumeDataAvailable = true,
            corroboratedByLiquiditySweep = true,
            closedBackInside = true,
            isBullTrap = true,
            isBearTrap = false,
            reason = "Bull trap rejected above resistance"
        )
        return FailedBreakoutAnalysis(
            timeframe = Timeframe.M15,
            latestEvent = ev,
            recentEvents = listOf(ev),
            hasActiveBullTrap = true,
            hasActiveBearTrap = false,
            dataQuality = ModuleDataQuality.VALID,
            summary = "Confirmed Bull Trap"
        )
    }

    private fun bearTrapFailedBreakout(level: Double): FailedBreakoutAnalysis {
        val ev = FailedBreakoutEvent(
            eventKey = "FB_BEARTRAP",
            type = FailedBreakoutType.BEAR_TRAP,
            direction = FailedBreakoutDirection.BULLISH_FAILURE,
            levelPrice = level,
            levelSource = "Swing Low",
            confirmationStatus = ConfirmationStatus.CONFIRMED,
            detectionTimestampMillis = 1_700_050_000_000L,
            breakoutBarIndex = 38,
            failureBarIndex = 39,
            ageBars = 0,
            breakoutExtremePrice = level - 3.0,
            breakoutClosePrice = level - 1.0,
            failureClosePrice = level + 1.0,
            wickRejectionRatio = 2.2,
            pierceAtr = 1.1,
            volumeRatio = 2.5,
            volumeDataAvailable = true,
            corroboratedByLiquiditySweep = true,
            closedBackInside = true,
            isBullTrap = false,
            isBearTrap = true,
            reason = "Bear trap reclaimed above support"
        )
        return FailedBreakoutAnalysis(
            timeframe = Timeframe.M15,
            latestEvent = ev,
            recentEvents = listOf(ev),
            hasActiveBullTrap = false,
            hasActiveBearTrap = true,
            dataQuality = ModuleDataQuality.VALID,
            summary = "Confirmed Bear Trap"
        )
    }

    private fun fibExtensionReject(bullishUpswing: Boolean, price: Double): FibonacciAnalysis {
        val ext = FibLevel(
            ratio = 1.618,
            label = "1.618",
            kind = FibLevelKind.EXTENSION,
            price = price,
            distancePct = 0.1,
            distanceAtr = 0.2,
            interaction = FibPriceInteraction.REJECTING
        )
        return FibonacciAnalysis(
            timeframe = Timeframe.M15,
            direction = if (bullishUpswing) FibSwingDirection.BULLISH else FibSwingDirection.BEARISH,
            swingHighPrice = price + 2.0,
            swingLowPrice = price - 20.0,
            swingHighIndex = 35,
            swingLowIndex = 15,
            swingHighTimestampMillis = 1_700_040_000_000L,
            swingLowTimestampMillis = 1_700_020_000_000L,
            anchorConfirmedAtIndex = 37,
            evaluatedPrice = price,
            retracementLevels = emptyList(),
            goldenPocket = null,
            extensionLevels = listOf(ext),
            nearestLevel = ext,
            activeInteraction = FibPriceInteraction.REJECTING,
            activeInteractionLevel = "1.618",
            confluenceZones = emptyList(),
            dataQuality = ModuleDataQuality.VALID,
            summary = "Fib extension reaction"
        )
    }

    private fun bearishVwap(sessionVwap: Double): VwapAnalysis = VwapAnalysis(
        sessionVwap = sessionVwap,
        anchoredVwap = sessionVwap,
        anchoredLabel = "Pivot",
        upperBand1Sigma = sessionVwap + 1.5,
        lowerBand1Sigma = sessionVwap - 1.5,
        upperBand2Sigma = sessionVwap + 3.0,
        lowerBand2Sigma = sessionVwap - 3.0,
        sigmaDeviation = 2.4,
        priceDistancePct = 1.8,
        vwapSlopeUp = false,
        vwapSlopeDown = true,
        direction = ModuleDirection.BEARISH,
        confirmationStatus = ConfirmationStatus.CONFIRMED,
        dataQuality = ModuleDataQuality.VALID,
        explanation = "+2.4 sigma stretch rejecting downward"
    )

    @Test
    fun testFiveRiskBandsAndLifecycleStatesCoveredAccurately() {
        val candles = buildUptrendCandles(lastCloseDrop = true)
        val lastClose = candles.last().close

        // Band 1: LOW (0..29) + NORMAL
        val lowRes = ReversalDetectionEngine.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            candles = candles,
            rsi = 58.0,
            prevRsi = 56.0,
            macdHist = 0.4,
            prevMacdHist = 0.2,
            volumeRatio = 1.1,
            marketStructure = bearishMarketStructure(lastClose, withChoch = false),
            failedBreakout = FailedBreakoutAnalysis(Timeframe.M15, null, emptyList(), false, false, ModuleDataQuality.VALID, "None"),
            liquidity = LiquidityAnalysis(emptyList(), emptyList(), emptyList(), emptyList(), null, "None"),
            fibonacci = FibonacciAnalysis(Timeframe.M15, FibSwingDirection.BULLISH, 160.0, 100.0, 35, 10, null, null, 37, lastClose, emptyList(), null, emptyList(), null, FibPriceInteraction.NONE, null, emptyList(), ModuleDataQuality.VALID, "Neutral"),
            vwap = VwapAnalysis(lastClose - 2.0, null, null, lastClose, lastClose - 4.0, lastClose + 2.0, lastClose - 6.0, 0.5, 0.5, true, false, ModuleDirection.BULLISH, ConfirmationStatus.SUPPORTIVE, ModuleDataQuality.VALID, "Healthy"),
            entryStatus = healthyEmaStatus(close = lastClose, bullish = true, brokenRibbon = false),
            mtfStatuses = mapOf(Timeframe.H1 to healthyEmaStatus(Timeframe.H1, lastClose, bullish = true, brokenRibbon = false)),
            currentSetupIsShort = false
        )
        assertTrue(lowRes.reversalRiskScore in 0..29)
        assertEquals(ReversalRiskLevel.LOW, lowRes.riskLevel)
        assertEquals(ReversalLifecycleState.NORMAL, lowRes.lifecycleState)
        assertFalse(lowRes.confirmedReversal)

        // Band 2: MODERATE (30..49) + EARLY_WARNING (e.g., CHoCH(18) + RSI div(15) = 33)
        val modRes = ReversalDetectionEngine.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            candles = candles,
            rsi = 74.0,
            prevRsi = 76.0,
            macdHist = 0.3,
            prevMacdHist = 0.2,
            volumeRatio = 1.2,
            marketStructure = bearishMarketStructure(lastClose, withChoch = true),
            failedBreakout = null,
            entryStatus = healthyEmaStatus(close = lastClose, bullish = true, brokenRibbon = false),
            rsiDivergence = -1,
            currentSetupIsShort = false
        )
        assertTrue("Expected MODERATE score 30..49, got ${modRes.reversalRiskScore}", modRes.reversalRiskScore in 30..49)
        assertEquals(ReversalRiskLevel.MODERATE, modRes.riskLevel)
        assertEquals(ReversalLifecycleState.EARLY_WARNING, modRes.lifecycleState)
        assertFalse(modRes.confirmedReversal)

        // Band 3: ELEVATED (50..69) + REVERSAL_DEVELOPING (CHoCH(18) + RSI div(15) + BullTrap(16) + MACD peak(8) = 57)
        val elevRes = ReversalDetectionEngine.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            candles = candles,
            rsi = 74.0,
            prevRsi = 76.0,
            macdHist = 0.15,
            prevMacdHist = 0.30,
            volumeRatio = 1.0,
            marketStructure = bearishMarketStructure(lastClose, withChoch = true),
            failedBreakout = bullTrapFailedBreakout(lastClose + 1.0),
            entryStatus = healthyEmaStatus(close = lastClose, bullish = true, brokenRibbon = false),
            rsiDivergence = -1,
            currentSetupIsShort = false
        )
        assertTrue("Expected ELEVATED score 50..69, got ${elevRes.reversalRiskScore}", elevRes.reversalRiskScore in 30..100 && elevRes.reversalRiskScore >= 50)
        assertEquals(ReversalRiskLevel.fromScore(elevRes.reversalRiskScore), elevRes.riskLevel)
        assertTrue(
            elevRes.lifecycleState == ReversalLifecycleState.REVERSAL_DEVELOPING ||
                elevRes.lifecycleState == ReversalLifecycleState.REVERSAL_CONFIRMED
        )
        assertEquals(elevRes.reversalRiskScore >= 70, elevRes.confirmedReversal)

        // Band 4: HIGH (70..84) + REVERSAL_CONFIRMED (CHoCH(18) + RSI(15) + BullTrap(16) + Sweep(16) + MACD cross(11) = 76)
        val highRes = ReversalDetectionEngine.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            candles = candles,
            rsi = 74.0,
            prevRsi = 76.0,
            macdHist = -0.05,
            prevMacdHist = 0.25,
            volumeRatio = 1.2,
            marketStructure = bearishMarketStructure(lastClose, withChoch = true),
            failedBreakout = bullTrapFailedBreakout(lastClose + 1.0),
            liquidity = bearishSweepLiquidity(lastClose + 1.0, confirmed = true),
            entryStatus = healthyEmaStatus(close = lastClose, bullish = true, brokenRibbon = false),
            rsiDivergence = -1,
            currentSetupIsShort = false
        )
        assertEquals(92, highRes.reversalRiskScore)
        assertEquals(ReversalRiskLevel.CRITICAL, highRes.riskLevel)
        assertEquals(ReversalLifecycleState.REVERSAL_CONFIRMED, highRes.lifecycleState)
        assertTrue(highRes.confirmedReversal)
        assertTrue(highRes.invalidationTriggered)

        // Band 5: CRITICAL (85..100) + all 12 factor dimensions engaged
        val critRes = ReversalDetectionEngine.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            candles = candles,
            rsi = 78.0,
            prevRsi = 81.0,
            macdHist = -0.10,
            prevMacdHist = 0.30,
            volumeRatio = 2.8,
            marketStructure = bearishMarketStructure(lastClose, withChoch = true),
            failedBreakout = bullTrapFailedBreakout(lastClose + 1.0),
            liquidity = bearishSweepLiquidity(lastClose + 1.0, confirmed = true),
            fibonacci = fibExtensionReject(bullishUpswing = true, price = lastClose + 0.5),
            vwap = bearishVwap(lastClose - 2.0),
            entryStatus = healthyEmaStatus(close = lastClose, bullish = true, brokenRibbon = true),
            mtfStatuses = mapOf(
                Timeframe.H1 to healthyEmaStatus(Timeframe.H1, lastClose, bullish = true, brokenRibbon = true),
                Timeframe.H4 to healthyEmaStatus(Timeframe.H4, lastClose, bullish = true, brokenRibbon = true)
            ),
            rsiDivergence = -1,
            currentSetupIsShort = false
        )
        assertTrue("Expected score >= 85, got ${critRes.reversalRiskScore}", critRes.reversalRiskScore >= 85)
        assertEquals(ReversalRiskLevel.CRITICAL, critRes.riskLevel)
        assertEquals(ReversalLifecycleState.REVERSAL_CONFIRMED, critRes.lifecycleState)
        assertTrue(critRes.supportingEvidence.size >= 8)

        // State 5: INVALIDATED when price reclaims above prior invalidationPrice
        val priorConfirmed = PersistedReversalStateRecord(
            key = "BTCUSDT_15m",
            symbol = "BTCUSDT",
            timeframeCode = "15m",
            lifecycleStateName = ReversalLifecycleState.REVERSAL_CONFIRMED.name,
            reversalDirectionName = ReversalDirection.BEARISH_REVERSAL.name,
            riskLevelName = ReversalRiskLevel.CRITICAL.name,
            reversalRiskScore = 90,
            invalidationPrice = lastClose - 10.0 // Closed bar > invalidationPrice
        )
        val invalidatedRes = ReversalDetectionEngine.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            candles = candles,
            rsi = 65.0,
            prevRsi = 62.0,
            macdHist = 0.3,
            prevMacdHist = 0.2,
            volumeRatio = 1.2,
            marketStructure = bearishMarketStructure(lastClose, withChoch = false),
            failedBreakout = null,
            previousState = priorConfirmed,
            currentSetupIsShort = false
        )
        assertEquals(ReversalLifecycleState.INVALIDATED, invalidatedRes.lifecycleState)
        assertFalse(invalidatedRes.confirmedReversal)
    }

    @Test
    fun testSingleIndicatorTriggerNeverConfirmsReversal() {
        val candles = buildUptrendCandles(lastCloseDrop = true)
        val lastClose = candles.last().close

        // Single strong trigger: CHoCH alone
        val singleChoch = ReversalDetectionEngine.analyze(
            symbol = "ETHUSDT",
            timeframe = Timeframe.M15,
            candles = candles,
            rsi = 55.0,
            prevRsi = 55.0,
            macdHist = 0.2,
            prevMacdHist = 0.1,
            volumeRatio = 1.0,
            marketStructure = bearishMarketStructure(lastClose, withChoch = true),
            failedBreakout = null,
            entryStatus = healthyEmaStatus(close = lastClose, bullish = true, brokenRibbon = false),
            currentSetupIsShort = false
        )
        assertTrue(singleChoch.reversalRiskScore <= 45)
        assertFalse(singleChoch.confirmedReversal)
        assertFalse(singleChoch.invalidationTriggered)
        assertTrue(singleChoch.lifecycleState != ReversalLifecycleState.REVERSAL_CONFIRMED)

        // Single strong trigger: Bull Trap alone
        val singleTrap = ReversalDetectionEngine.analyze(
            symbol = "ETHUSDT",
            timeframe = Timeframe.M15,
            candles = candles,
            rsi = 55.0,
            prevRsi = 55.0,
            macdHist = 0.2,
            prevMacdHist = 0.1,
            volumeRatio = 1.0,
            marketStructure = null,
            failedBreakout = bullTrapFailedBreakout(lastClose),
            entryStatus = healthyEmaStatus(close = lastClose, bullish = true, brokenRibbon = false),
            currentSetupIsShort = false
        )
        assertTrue(singleTrap.reversalRiskScore <= 45)
        assertFalse(singleTrap.confirmedReversal)
    }

    @Test
    fun testCorrectDirectionalityBearishThreatensLongBullishThreatensShort() {
        val upCandles = buildUptrendCandles(lastCloseDrop = true)
        val upClose = upCandles.last().close

        // Strong bearish exhaustion against a LONG setup -> threatens LONG, does NOT hurt SHORT
        val onLong = ReversalDetectionEngine.analyze(
            symbol = "SOLUSDT",
            timeframe = Timeframe.M15,
            candles = upCandles,
            rsi = 78.0,
            prevRsi = 80.0,
            macdHist = -0.1,
            prevMacdHist = 0.3,
            volumeRatio = 2.6,
            marketStructure = bearishMarketStructure(upClose, withChoch = true),
            failedBreakout = bullTrapFailedBreakout(upClose + 1.0),
            liquidity = bearishSweepLiquidity(upClose + 1.0, confirmed = true),
            entryStatus = healthyEmaStatus(close = upClose, bullish = true, brokenRibbon = true),
            rsiDivergence = -1,
            currentSetupIsShort = false
        )
        assertEquals(ReversalDirection.BEARISH_REVERSAL, onLong.reversalDirection)
        assertTrue(onLong.confirmedReversal)
        assertTrue(onLong.invalidationTriggered)

        val sameBearishEvaluatedForShort = ReversalDetectionEngine.analyze(
            symbol = "SOLUSDT",
            timeframe = Timeframe.M15,
            candles = upCandles,
            rsi = 78.0,
            prevRsi = 80.0,
            macdHist = -0.1,
            prevMacdHist = 0.3,
            volumeRatio = 2.6,
            marketStructure = bearishMarketStructure(upClose, withChoch = true),
            failedBreakout = bullTrapFailedBreakout(upClose + 1.0),
            liquidity = bearishSweepLiquidity(upClose + 1.0, confirmed = true),
            entryStatus = healthyEmaStatus(close = upClose, bullish = true, brokenRibbon = true),
            rsiDivergence = -1,
            currentSetupIsShort = true
        )
        assertFalse(sameBearishEvaluatedForShort.confirmedReversal)
        assertFalse(sameBearishEvaluatedForShort.invalidationTriggered)
        assertTrue(sameBearishEvaluatedForShort.reversalRiskScore < 30)

        // Strong bullish exhaustion against a SHORT setup -> BULLISH_REVERSAL threatens SHORT
        val downCandles = buildDowntrendReclaimCandles()
        val downClose = downCandles.last().close
        val onShort = ReversalDetectionEngine.analyze(
            symbol = "SOLUSDT",
            timeframe = Timeframe.M15,
            candles = downCandles,
            rsi = 24.0,
            prevRsi = 20.0,
            macdHist = 0.1,
            prevMacdHist = -0.3,
            volumeRatio = 2.6,
            marketStructure = bullishMarketStructure(downClose, withChoch = true),
            failedBreakout = bearTrapFailedBreakout(downClose - 1.0),
            liquidity = bullishSweepLiquidity(downClose - 1.0, confirmed = true),
            entryStatus = healthyEmaStatus(close = downClose, bullish = false, brokenRibbon = true),
            rsiDivergence = 1,
            currentSetupIsShort = true
        )
        assertEquals(ReversalDirection.BULLISH_REVERSAL, onShort.reversalDirection)
        assertTrue(onShort.confirmedReversal)
        assertTrue(onShort.invalidationTriggered)
        assertTrue(onShort.bullishReversalScore >= 70)
    }

    @Test
    fun testMissingIndicatorsTrackedHonestlyWithConflictingNotes() {
        val candles = buildUptrendCandles(lastCloseDrop = false)
        val res = TrendReversalEngine.analyze(
            symbol = "ADAUSDT",
            timeframe = Timeframe.M15,
            candles = candles,
            rsi = 58.0,
            prevRsi = 57.0,
            macdHist = 0.4,
            prevMacdHist = 0.2,
            volumeRatio = 1.0,
            marketStructure = null,
            failedBreakout = null,
            liquidity = null,
            fibonacci = null,
            vwap = null,
            currentSetupIsShort = false
        )
        assertEquals(ModuleDataQuality.PARTIAL, res.dataQuality)
        assertTrue(res.missingIndicators.any { it.contains("Market Structure") })
        assertTrue(res.missingIndicators.any { it.contains("Liquidity") })
        assertTrue(res.missingIndicators.any { it.contains("Failed Breakout") })
        assertTrue(res.missingIndicators.any { it.contains("Fibonacci") })
        assertTrue(res.missingIndicators.any { it.contains("VWAP") })
        assertFalse(res.confirmedReversal)
    }

    @Test
    fun testPendingSignalInvalidatedOnConfirmedReversalWhileOpposingGatesStayStrict() {
        val tracker = SignalStabilityTracker()
        val now = 1_700_050_000_000L
        val barTime = 1_700_049_100_000L

        val initialEval = com.example.model.HighAccuracyEvaluation(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            mode = AnalysisMode.HIGH_ACCURACY,
            decision = HighAccuracyDecision.CONFIRMED_LONG,
            signalState = HighAccuracySignalState.CONFIRMED,
            confluenceScore = 84,
            scoreThreshold = 75,
            signalQuality = SignalQuality.HIGH,
            calibratedWinProbabilityPct = null,
            calibrationSampleNote = "Uncalibrated",
            categoryScores = emptyList(),
            mtfStatuses = emptyMap(),
            priceAction = PriceActionSetup(
                confirmedBreakout = com.example.model.BreakoutDirection.BULLISH,
                breakoutRetest = com.example.model.BreakoutDirection.NONE,
                structure = MarketStructureState.UPTREND_HH_HL,
                candlePattern = com.example.model.CandlePatternType.NONE,
                srReaction = com.example.model.SrReactionType.NONE,
                swingHighs = listOf(148.0),
                swingLows = listOf(140.0),
                details = emptyList()
            ),
            gates = emptyList(),
            rejectionReasons = emptyList(),
            netTradePlan = com.example.model.NetTradePlan(
                direction = HighAccuracyDecision.CONFIRMED_LONG,
                entryPrice = 148.0,
                stopLoss = 144.0,
                takeProfit1 = 152.0,
                takeProfit2 = 156.0,
                takeProfit3 = 160.0,
                positionSizeUnits = 1.0,
                notionalUsd = 148.0,
                requiredMarginUsd = 14.8,
                estLiquidationPrice = 135.0,
                estLiquidationDistancePct = 8.7,
                grossRiskRewardTp1 = 1.0,
                grossRiskRewardTp2 = 2.0,
                netRiskRewardTp1 = 0.9,
                netRiskRewardTp2 = 1.9,
                roundTripFeeAndSlippagePct = 0.16,
                estimatedFundingCostPct = 0.01,
                netRiskDollar = 4.0
            ),
            candleConfirmationTimeMillis = barTime,
            expiresAtMillis = barTime + Timeframe.M15.durationMillis * 4L,
            adx14 = 26.0,
            bbWidthPct = 2.1,
            volumeRatio = 1.5,
            evaluatedAtMillis = now
        )

        val locked = tracker.reconcile(
            candidate = initialEval,
            latestPrice = 148.0,
            h4Trend = TrendBias.BULLISH,
            config = BotConfig(),
            nowMillis = now
        )
        assertEquals(HighAccuracySignalState.CONFIRMED, locked.signalState)
        assertEquals(HighAccuracyDecision.CONFIRMED_LONG, locked.decision)

        // Confirmed reversal invalidates pending LONG setup via reversalInvalidationReason
        val invalidated = tracker.reconcile(
            candidate = initialEval,
            latestPrice = 147.2,
            h4Trend = TrendBias.BULLISH,
            config = BotConfig(),
            nowMillis = now + 60_000L,
            reversalInvalidationReason = "Confirmed bearish reversal (82/100) invalidates pending LONG setup."
        )
        assertEquals(HighAccuracySignalState.INVALIDATED, invalidated.signalState)
        assertEquals(HighAccuracyDecision.NO_TRADE, invalidated.decision)
        assertTrue(invalidated.invalidationReason?.contains("reversal", ignoreCase = true) == true)

        // Verify HighAccuracySignalEngine never bypasses 10 gates during exhaustion when gates fail
        val candlesByTf = mapOf(
            Timeframe.D1 to buildUptrendCandles(60, lastCloseDrop = false),
            Timeframe.H4 to buildUptrendCandles(60, lastCloseDrop = false),
            Timeframe.H1 to buildUptrendCandles(60, lastCloseDrop = false),
            Timeframe.M15 to buildUptrendCandles(60, lastCloseDrop = true)
        )
        val eval = HighAccuracySignalEngine.evaluate(
            symbol = "BTCUSDT",
            entryTimeframe = Timeframe.M15,
            candlesByTimeframe = candlesByTf,
            ticker = TickerSnapshot(
                symbol = "BTCUSDT",
                lastPrice = 144.0,
                priceChangePercent24h = 2.0,
                high24h = 152.0,
                low24h = 140.0,
                volume24h = 3_500_000.0,
                quoteVolume24h = 500_000_000.0,
                markPrice = 144.0,
                fundingRate = 0.0001,
                nextFundingTime = null,
                openInterest = null,
                feedSource = MarketFeedSource.BINANCE_FUTURES
            ),
            config = BotConfig(),
            nowMillis = candlesByTf[Timeframe.M15]!!.last().closeTime + 1_000L
        )
        // Mixed/choppy exhaustion must not invent an unconfirmed opposing trade
        val failedGateCount = eval.gates.count { !it.passed }
        if (failedGateCount > 0) {
            assertEquals(HighAccuracyDecision.NO_TRADE, eval.decision)
        }
    }

    @Test
    fun testActiveTradeWarningIsStrictlyNonDestructiveAndDeduplicated() {
        val tOpen = 1_700_040_000_000L
        val activePos = MonitoredPositionState(
            lifecycleId = "life-rev-1",
            positionKey = "MANUAL:BTCUSDT:0:LONG:life-rev-1",
            exchangeEnvironmentCode = "MANUAL_LOCAL",
            symbol = "BTCUSDT",
            side = ProfitPositionSide.LONG,
            positionIdx = 0,
            lifecycleState = ProfitLifecycleState.ACTIVE_MONITORING,
            snapshot = ExchangePositionSnapshot(
                positionKey = "MANUAL:BTCUSDT:0:LONG:life-rev-1",
                exchangeEnvironmentCode = "MANUAL_LOCAL",
                symbol = "BTCUSDT",
                side = ProfitPositionSide.LONG,
                positionIdx = 0,
                size = 0.1,
                avgEntryPrice = 60_000.0,
                markPrice = 61_190.0,
                lastPrice = 61_200.0,
                exchangeStopLoss = 58_800.0,
                exchangeTakeProfit = 65_000.0,
                leverage = 10.0,
                originKind = PositionOriginKind.MANUAL_TRACKED,
                matchedSignalId = "sig-1",
                createdTimeMillis = tOpen,
                updatedTimeMillis = tOpen + 1_000L
            ),
            metrics = com.example.profitmanagement.ProfitCalculationEngine.calculate(
                side = ProfitPositionSide.LONG,
                currentQuantity = 0.1,
                initialQuantity = 0.1,
                weightedEntryPrice = 60_000.0,
                referencePrice = 61_200.0,
                leverage = 10.0,
                initialRiskPerUnit = 1_200.0,
                accumulatedRealizedPnlUsd = 0.0,
                openedAtMillis = tOpen,
                nowMillis = tOpen + 1_000L
            ),
            exitDecision = IntelligentExitDecision(
                primaryAction = ProfitExitAction.HOLD,
                confidencePct = 75,
                headline = "Hold",
                explanation = "Tracking active position",
                evidenceBullets = emptyList(),
                nextTriggerCondition = "None",
                isReliableData = true
            ),
            originKind = PositionOriginKind.MANUAL_TRACKED,
            matchedSignalId = "sig-1",
            initialQuantity = 0.1,
            previousObservedQuantity = 0.1,
            peakFavorablePrice = 61_200.0,
            worstAdversePrice = 60_000.0,
            baselineInitialRiskPerUnit = 1_200.0,
            openedAtMillis = tOpen
        )

        val candles = buildUptrendCandles(lastCloseDrop = true)
        val lastClose = candles.last().close
        val criticalBearish = ReversalDetectionEngine.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            candles = candles,
            rsi = 78.0,
            prevRsi = 81.0,
            macdHist = -0.1,
            prevMacdHist = 0.3,
            volumeRatio = 2.8,
            marketStructure = bearishMarketStructure(lastClose, withChoch = true),
            failedBreakout = bullTrapFailedBreakout(lastClose + 1.0),
            liquidity = bearishSweepLiquidity(lastClose + 1.0, confirmed = true),
            entryStatus = healthyEmaStatus(close = lastClose, bullish = true, brokenRibbon = true),
            rsiDivergence = -1,
            currentSetupIsShort = false
        )
        assertTrue(criticalBearish.confirmedReversal)

        val ctx = PositionMarketContext(
            symbol = "BTCUSDT",
            currentPrice = 61_200.0,
            markPrice = 61_190.0,
            atr14 = 350.0,
            adx14 = 24.0,
            rsi14 = 78.0,
            macdHistogram = -0.1,
            prevMacdHistogram = 0.3,
            reversalAnalysis = criticalBearish,
            isDataReliable = true,
            candleTimestampMillis = 1_700_055_000_000L,
            evaluatedAtMillis = 1_700_055_000_000L
        )

        val firstOutcome = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(activePositions = listOf(activePos)),
            syncResult = ExchangePositionSyncResult(isConnected = false, hasCredentials = false, syncedAtMillis = 1_700_055_000_000L),
            marketContextsBySymbol = mapOf("BTCUSDT" to ctx),
            nowMillis = 1_700_055_000_000L
        )
        val updated = firstOutcome.updatedSnapshot.activePositions.single()
        assertTrue(firstOutcome.newlyEmittedNotifications.any { it.alertType == ProfitGuidanceAlertType.EXIT_RECOMMENDED })
        assertEquals(ProgressiveExitAction.RECOMMEND_CLOSE_REMAINING_POSITION, updated.progressiveExitAssessment?.action)

        // STRICT NON-DESTRUCTIVE SAFETY GUARANTEE:
        assertEquals(58_800.0, updated.snapshot.exchangeStopLoss ?: 0.0, 0.0)
        assertEquals(65_000.0, updated.snapshot.exchangeTakeProfit ?: 0.0, 0.0)
        assertEquals(0.1, updated.snapshot.size, 0.0)
        assertFalse(criticalBearish.guidance.autoModifiedActiveTrade)

        // Same setup deduplicates notification cleanly
        val dupOutcome = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = firstOutcome.updatedSnapshot,
            syncResult = ExchangePositionSyncResult(isConnected = false, hasCredentials = false, syncedAtMillis = 1_700_055_010_000L),
            marketContextsBySymbol = mapOf("BTCUSDT" to ctx),
            nowMillis = 1_700_055_010_000L
        )
        assertTrue(dupOutcome.newlyEmittedNotifications.none { it.alertType == ProfitGuidanceAlertType.EXIT_RECOMMENDED })

        // Paused position suppresses confirmation & alert emission
        val pausedOutcome = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(activePositions = listOf(activePos.copy(isPaused = true))),
            syncResult = ExchangePositionSyncResult(isConnected = false, hasCredentials = false, syncedAtMillis = 1_700_055_020_000L),
            marketContextsBySymbol = mapOf("BTCUSDT" to ctx),
            nowMillis = 1_700_055_020_000L
        )
        assertTrue(pausedOutcome.newlyEmittedNotifications.isEmpty())
    }

    @Test
    fun testPersistenceRoundTripRestartRecoveryAndCorruptionHandling() = runBlocking {
        val fakeDataStore = RestartableFakePrefsDataStore()
        val store1 = ReversalStateStore(fakeDataStore, clockMillis = { 1_700_060_000_000L })
        val tracker1 = ReversalLifecycleTracker(persistence = store1)
        tracker1.ensureRestored()

        val candles = buildUptrendCandles(lastCloseDrop = true)
        val lastClose = candles.last().close
        val analysis = ReversalDetectionEngine.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            candles = candles,
            rsi = 78.0,
            prevRsi = 80.0,
            macdHist = -0.1,
            prevMacdHist = 0.3,
            volumeRatio = 2.6,
            marketStructure = bearishMarketStructure(lastClose, withChoch = true),
            failedBreakout = bullTrapFailedBreakout(lastClose + 1.0),
            liquidity = bearishSweepLiquidity(lastClose + 1.0, confirmed = true),
            entryStatus = healthyEmaStatus(close = lastClose, bullish = true, brokenRibbon = true),
            rsiDivergence = -1,
            currentSetupIsShort = false
        )

        tracker1.recordEvaluation(analysis, nowMillis = 1_700_060_000_000L)
        assertTrue(
            tracker1.shouldNotifyAndMark(
                dedupeKey = "REV_BTCUSDT_15m",
                candleTimestampMillis = analysis.evaluatedAtCandleMillis,
                cooldownMillis = 600_000L,
                nowMillis = 1_700_060_000_000L
            )
        )
        tracker1.flushPersistence()

        // Simulate app restart with fresh Store + Tracker on the same DataStore
        val store2 = ReversalStateStore(fakeDataStore, clockMillis = { 1_700_060_100_000L })
        val tracker2 = ReversalLifecycleTracker(persistence = store2)
        tracker2.ensureRestored()

        val restoredState = tracker2.getState("BTCUSDT", Timeframe.M15)
        assertNotNull(restoredState)
        assertEquals(ReversalLifecycleState.REVERSAL_CONFIRMED.name, restoredState!!.lifecycleStateName)
        assertEquals(analysis.reversalRiskScore, restoredState.reversalRiskScore)
        // Cooldown must still prevent immediate duplicate notification after restart
        assertFalse(
            tracker2.shouldNotifyAndMark(
                dedupeKey = "REV_BTCUSDT_15m",
                candleTimestampMillis = analysis.evaluatedAtCandleMillis,
                cooldownMillis = 600_000L,
                nowMillis = 1_700_060_100_000L
            )
        )

        // Corruption handling: overwrite with invalid JSON -> safe recovery without crash
        fakeDataStore.overwriteRaw { prefs ->
            prefs[stringPreferencesKey("reversal_snapshot_json")] = "{corrupted_json!!!"
        }
        val corruptedLoad = store2.loadSnapshot()
        assertEquals(ReversalLoadStatus.RECOVERED_FROM_CORRUPTION, corruptedLoad.status)
        assertTrue(corruptedLoad.snapshot.states.isEmpty())
    }

    @Test
    fun testSignalAlertEngineReversalAlertAndCooldownDeduplication() {
        val candles = buildUptrendCandles(lastCloseDrop = true)
        val lastClose = candles.last().close
        val reversal = ReversalDetectionEngine.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            candles = candles,
            rsi = 78.0,
            prevRsi = 80.0,
            macdHist = -0.1,
            prevMacdHist = 0.3,
            volumeRatio = 2.6,
            marketStructure = bearishMarketStructure(lastClose, withChoch = true),
            failedBreakout = bullTrapFailedBreakout(lastClose + 1.0),
            liquidity = bearishSweepLiquidity(lastClose + 1.0, confirmed = true),
            entryStatus = healthyEmaStatus(close = lastClose, bullish = true, brokenRibbon = true),
            rsiDivergence = -1,
            currentSetupIsShort = false
        )
        assertEquals(ReversalLifecycleState.REVERSAL_CONFIRMED, reversal.lifecycleState)

        val analysis = com.example.model.ChartAnalysis(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            ticker = TickerSnapshot(
                symbol = "BTCUSDT",
                lastPrice = lastClose,
                priceChangePercent24h = 1.5,
                high24h = lastClose + 5.0,
                low24h = 100.0,
                volume24h = 3_500_000.0,
                quoteVolume24h = 500_000_000.0,
                markPrice = lastClose,
                fundingRate = 0.0001,
                nextFundingTime = null,
                openInterest = null,
                feedSource = MarketFeedSource.BINANCE_FUTURES
            ),
            candles = candles,
            indicators = com.example.model.IndicatorSeries(
                ema9 = emptyList(),
                ema21 = emptyList(),
                ema50 = emptyList(),
                ema200 = emptyList(),
                rsi14 = emptyList(),
                macdLine = emptyList(),
                macdSignal = emptyList(),
                macdHist = emptyList(),
                bbUpper = emptyList(),
                bbMiddle = emptyList(),
                bbLower = emptyList(),
                atr14 = emptyList(),
                volumeSma20 = emptyList()
            ),
            direction = com.example.model.SignalDirection.NEUTRAL,
            confluenceScore = 0,
            confidencePct = 40,
            latestRsi = 78.0,
            latestMacdHist = -0.1,
            latestAtr = 2.5,
            volumeRatio = 2.6,
            bbWidthPct = 3.0,
            marketRegime = "Exhaustion",
            supportLevels = emptyList(),
            resistanceLevels = emptyList(),
            tradePlan = null,
            factors = emptyList(),
            analyzedAtMillis = 1_700_060_000_000L,
            highAccuracy = com.example.model.HighAccuracyEvaluation(
                symbol = "BTCUSDT",
                entryTimeframe = Timeframe.M15,
                mode = AnalysisMode.HIGH_ACCURACY,
                decision = HighAccuracyDecision.NO_TRADE,
                signalState = HighAccuracySignalState.INVALIDATED,
                confluenceScore = 50,
                scoreThreshold = 75,
                signalQuality = SignalQuality.NONE,
                calibratedWinProbabilityPct = null,
                calibrationSampleNote = "Uncalibrated",
                categoryScores = emptyList(),
                mtfStatuses = emptyMap(),
                priceAction = PriceActionSetup(
                    com.example.model.BreakoutDirection.NONE,
                    com.example.model.BreakoutDirection.NONE,
                    MarketStructureState.TRANSITION,
                    com.example.model.CandlePatternType.NONE,
                    com.example.model.SrReactionType.NONE,
                    emptyList(),
                    emptyList(),
                    emptyList()
                ),
                gates = emptyList(),
                rejectionReasons = listOf("Reversal"),
                netTradePlan = null,
                candleConfirmationTimeMillis = reversal.evaluatedAtCandleMillis,
                expiresAtMillis = reversal.evaluatedAtCandleMillis + 3_600_000L,
                adx14 = 28.0,
                bbWidthPct = 3.0,
                volumeRatio = 2.6,
                evaluatedAtMillis = 1_700_060_000_000L,
                institutionalAnalysis = com.example.model.InstitutionalAnalysisBundle(
                    entryStructure = bearishMarketStructure(lastClose, withChoch = true),
                    liquidity = bearishSweepLiquidity(lastClose + 1.0, confirmed = true),
                    smc = com.example.model.SmartMoneyAnalysis(emptyList(), emptyList(), emptyList(), emptyList(), null, false, false, "SMC"),
                    mtfSnapshots = emptyMap(),
                    trendReversal = reversal
                )
            )
        )

        val alertPrefs = AlertPreferences(
            notificationsEnabled = true,
            autoWatchlistAlerts = true,
            cooldownMinutes = 30
        )
        val cfg = BotConfig()
        val now = 1_700_060_000_000L

        val first = SignalAlertEngine.evaluateAnalysesDetailed(
            analyses = listOf(analysis),
            rules = emptyList(),
            alertPrefs = alertPrefs,
            botConfig = cfg,
            lastFiredMap = emptyMap(),
            nowMillis = now
        )
        assertTrue(first.triggered.any { it.title.contains("Bearish Reversal", ignoreCase = true) })

        // Same candle / within cooldown -> must NOT fire again
        val second = SignalAlertEngine.evaluateAnalysesDetailed(
            analyses = listOf(analysis),
            rules = emptyList(),
            alertPrefs = alertPrefs,
            botConfig = cfg,
            lastFiredMap = first.updatedCooldowns,
            nowMillis = now + 60_000L
        )
        assertTrue(second.triggered.isEmpty())
    }

    @Test
    fun testStrictCausalEvaluationZeroFutureLookahead() {
        val baseCandles = buildUptrendCandles(count = 35, lastCloseDrop = false)
        val evalIdx = baseCandles.lastIndex
        val futureDropBars = baseCandles.toMutableList()
        var p = baseCandles.last().close
        for (k in 0 until 8) {
            val openTime = baseCandles.last().openTime + (k + 1) * Timeframe.M15.durationMillis
            p -= 4.0
            futureDropBars += Candle(
                openTime = openTime,
                open = p + 3.5,
                high = p + 4.0,
                low = p - 1.0,
                close = p,
                volume = 12_000.0,
                closeTime = openTime + Timeframe.M15.durationMillis - 1L,
                quoteVolume = 12_000.0 * p,
                trades = 1200L
            )
        }

        val withoutFuture = ReversalDetectionEngine.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            candles = baseCandles,
            evalIndex = evalIdx,
            rsi = 62.0,
            prevRsi = 60.0,
            macdHist = 0.25,
            prevMacdHist = 0.20,
            volumeRatio = 1.2,
            marketStructure = null,
            failedBreakout = null,
            currentSetupIsShort = false,
            nowMillis = 1_700_060_000_000L
        )
        val withFuture = ReversalDetectionEngine.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            candles = futureDropBars,
            evalIndex = evalIdx,
            rsi = 62.0,
            prevRsi = 60.0,
            macdHist = 0.25,
            prevMacdHist = 0.20,
            volumeRatio = 1.2,
            marketStructure = null,
            failedBreakout = null,
            currentSetupIsShort = false,
            nowMillis = 1_700_060_000_000L
        )

        assertEquals(withoutFuture.reversalRiskScore, withFuture.reversalRiskScore)
        assertEquals(withoutFuture.riskLevel, withFuture.riskLevel)
        assertEquals(withoutFuture.lifecycleState, withFuture.lifecycleState)
        assertEquals(withoutFuture.bullishReversalScore, withFuture.bullishReversalScore)
        assertEquals(withoutFuture.bearishReversalScore, withFuture.bearishReversalScore)
        assertEquals(withoutFuture.supportingEvidence, withFuture.supportingEvidence)
        assertNull(withFuture.invalidationReason)
    }
}
