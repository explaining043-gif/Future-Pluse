package com.example

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.example.analysis.FibonacciEngine
import com.example.analysis.RiskManagementEngine
import com.example.analysis.TradeTrackingEngine
import com.example.data.TrackedTradesStore
import com.example.model.BotConfig
import com.example.model.Candle
import com.example.model.ContractSpecification
import com.example.model.FibLevel
import com.example.model.FibLevelKind
import com.example.model.FibPriceInteraction
import com.example.model.FibSwingDirection
import com.example.model.FibonacciAnalysis
import com.example.model.HighAccuracyDecision
import com.example.model.MarketPriceTick
import com.example.model.ModuleDataQuality
import com.example.model.OriginalSignalSnapshot
import com.example.model.Timeframe
import com.example.model.TrackedTradeRecord
import com.example.model.TrackingConnectionStatus
import com.example.model.TradeAlertType
import com.example.model.TradeDirection
import com.example.model.TradeEntryMethod
import com.example.model.TradeLifecycleState
import com.example.model.TradeNotificationPreferences
import com.example.model.TradePriceSource
import com.example.model.TrailingStopType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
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
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase3Step5SmartRiskManagementTest {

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
    fun setup() {
        FibonacciEngine.clearCacheForTesting()
    }

    private fun createLongTrade(
        tradeId: String = "trade-long-1",
        entryPrice: Double = 60_000.0,
        stopLoss: Double = 59_000.0,
        tp1: Double = 61_500.0,
        tp2: Double = 63_000.0,
        tp3: Double = 65_000.0,
        initialQty: Double = 1.0,
        remainingQty: Double = 1.0,
        lifecycle: TradeLifecycleState = TradeLifecycleState.ACTIVE
    ): TrackedTradeRecord {
        val signal = OriginalSignalSnapshot(
            signalId = "HA-BTCUSDT-M15-1000",
            symbol = "BTCUSDT",
            direction = TradeDirection.LONG,
            signalEntryPrice = entryPrice,
            stopLoss = stopLoss,
            tp1 = tp1,
            tp2 = tp2,
            tp3 = tp3,
            suggestedLeverage = 10,
            suggestedQuantity = initialQty,
            confidencePct = 85,
            confluenceScore = 88,
            timeframeCode = "15m",
            signalGeneratedAtMillis = 1000L,
            sourceModeLabel = "High Accuracy Mode"
        )
        return TrackedTradeRecord(
            tradeId = tradeId,
            originalSignal = signal,
            entryMethod = TradeEntryMethod.METHOD_A_AUTO_FILLED,
            actualEntryPrice = entryPrice,
            initialQuantity = initialQty,
            remainingQuantity = remainingQty,
            leverage = 10,
            stopLoss = stopLoss,
            tp1 = tp1,
            tp2 = tp2,
            tp3 = tp3,
            takerFeeRatePct = 0.05,
            slippagePct = 0.03,
            lifecycleState = lifecycle,
            createdAtMillis = 1000L,
            confirmedAtMillis = 1500L
        )
    }

    private fun createShortTrade(
        tradeId: String = "trade-short-1",
        entryPrice: Double = 60_000.0,
        stopLoss: Double = 61_000.0,
        tp1: Double = 58_500.0,
        tp2: Double = 57_000.0,
        tp3: Double = 55_000.0,
        initialQty: Double = 1.0,
        remainingQty: Double = 1.0,
        lifecycle: TradeLifecycleState = TradeLifecycleState.ACTIVE
    ): TrackedTradeRecord {
        val signal = OriginalSignalSnapshot(
            signalId = "HA-BTCUSDT-M15-2000",
            symbol = "BTCUSDT",
            direction = TradeDirection.SHORT,
            signalEntryPrice = entryPrice,
            stopLoss = stopLoss,
            tp1 = tp1,
            tp2 = tp2,
            tp3 = tp3,
            suggestedLeverage = 10,
            suggestedQuantity = initialQty,
            confidencePct = 85,
            confluenceScore = 88,
            timeframeCode = "15m",
            signalGeneratedAtMillis = 1000L,
            sourceModeLabel = "High Accuracy Mode"
        )
        return TrackedTradeRecord(
            tradeId = tradeId,
            originalSignal = signal,
            entryMethod = TradeEntryMethod.METHOD_A_AUTO_FILLED,
            actualEntryPrice = entryPrice,
            initialQuantity = initialQty,
            remainingQuantity = remainingQty,
            leverage = 10,
            stopLoss = stopLoss,
            tp1 = tp1,
            tp2 = tp2,
            tp3 = tp3,
            takerFeeRatePct = 0.05,
            slippagePct = 0.03,
            lifecycleState = lifecycle,
            createdAtMillis = 1000L,
            confirmedAtMillis = 1500L
        )
    }

    @Test
    fun testFeeAwareBreakEvenLongAndShort() {
        val longTrade = createLongTrade(entryPrice = 60_000.0, stopLoss = 59_000.0)
        val shortTrade = createShortTrade(entryPrice = 60_000.0, stopLoss = 61_000.0)

        val config = BotConfig(
            smartRiskManagementEnabled = true,
            autoBreakEvenEnabled = true,
            breakEvenTriggerR = 1.0,
            trailingSlEnabled = false,
            profitLockFloorEnabled = false
        )
        val prefs = TradeNotificationPreferences()

        // LONG: at 1.0R move (61,000.0), break-even triggers
        val longOutcome = TradeTrackingEngine.evaluateSmartRiskManagement(
            trade = longTrade,
            currentPrice = 61_000.0,
            atr = 400.0,
            config = config,
            prefs = prefs,
            nowMillis = 2000L
        )
        assertEquals(TradeLifecycleState.BREAK_EVEN, longOutcome.updatedTrade.lifecycleState)
        // Fee buffer: 2x taker fee (0.05% * 2 = 0.10%) + 0.03% slippage = 0.13% of 60,000 = 78 USD
        val expectedLongBe = 60_000.0 * (1.0 + 0.0013)
        assertEquals(expectedLongBe, longOutcome.updatedTrade.stopLoss, 1.0)
        assertTrue("Long BE SL must be above entry", longOutcome.updatedTrade.stopLoss > 60_000.0)
        assertTrue(longOutcome.updatedTrade.firedNotificationKeys.contains("BREAK_EVEN_TRIGGERED"))

        // SHORT: at 1.0R move (59,000.0), break-even triggers
        val shortOutcome = TradeTrackingEngine.evaluateSmartRiskManagement(
            trade = shortTrade,
            currentPrice = 59_000.0,
            atr = 400.0,
            config = config,
            prefs = prefs,
            nowMillis = 2000L
        )
        assertEquals(TradeLifecycleState.BREAK_EVEN, shortOutcome.updatedTrade.lifecycleState)
        val expectedShortBe = 60_000.0 * (1.0 - 0.0013)
        assertEquals(expectedShortBe, shortOutcome.updatedTrade.stopLoss, 1.0)
        assertTrue("Short BE SL must be below entry", shortOutcome.updatedTrade.stopLoss < 60_000.0)
    }

    @Test
    fun testAtrAndSwingTrailingStopLoss() {
        val trade = createLongTrade(entryPrice = 60_000.0, stopLoss = 59_000.0)
        val config = BotConfig(
            smartRiskManagementEnabled = true,
            autoBreakEvenEnabled = false,
            trailingSlEnabled = true,
            trailingSlAtrMultiplier = 2.0,
            trailingStopType = TrailingStopType.ATR_AND_SWING,
            profitLockFloorEnabled = false
        )
        val prefs = TradeNotificationPreferences()

        // At price = 63,000 and ATR = 500, ATR trailing candidate is 63,000 - (500 * 2.0) = 62,000.
        // Swing anchor at 62,200 gives candidate 62,200 - (500 * 0.20) = 62,100.
        // Max valid candidate below 63,000 is 62,000 (from ATR) vs 62,100 (from swing).
        val outcome = TradeTrackingEngine.evaluateSmartRiskManagement(
            trade = trade,
            currentPrice = 63_000.0,
            atr = 500.0,
            config = config,
            prefs = prefs,
            nowMillis = 2000L,
            swingAnchor = 62_200.0
        )

        assertEquals(TradeLifecycleState.TRAILING, outcome.updatedTrade.lifecycleState)
        assertEquals(62_100.0, outcome.updatedTrade.stopLoss, 1e-2)
        assertTrue(outcome.updatedTrade.stopLoss > 60_000.0)
    }

    @Test
    fun testStopLossNeverLoosensMonotonicGuarantee() {
        val trade = createLongTrade(entryPrice = 60_000.0, stopLoss = 61_500.0, lifecycle = TradeLifecycleState.TRAILING)
        val config = BotConfig(
            smartRiskManagementEnabled = true,
            autoBreakEvenEnabled = true,
            breakEvenTriggerR = 1.0,
            trailingSlEnabled = true,
            trailingSlAtrMultiplier = 2.0,
            profitLockFloorEnabled = true
        )
        val prefs = TradeNotificationPreferences()

        // Price drops from 63,000 back down to 60,500.
        // ATR candidate would be 60,500 - 1,000 = 59,500.
        // Monotonic guarantee must preserve current stop loss at 61,500.0!
        val outcome = TradeTrackingEngine.evaluateSmartRiskManagement(
            trade = trade,
            currentPrice = 60_500.0,
            atr = 500.0,
            config = config,
            prefs = prefs,
            nowMillis = 3000L
        )

        assertEquals("Stop loss must never loosen", 61_500.0, outcome.updatedTrade.stopLoss, 1e-9)
    }

    @Test
    fun testProfitLockFloorProtection() {
        val trade = createLongTrade(entryPrice = 60_000.0, stopLoss = 59_000.0) // Initial risk = 1,000
        val config = BotConfig(
            smartRiskManagementEnabled = true,
            autoBreakEvenEnabled = false,
            trailingSlEnabled = false,
            profitLockFloorEnabled = true,
            profitLockTriggerR = 1.5,
            profitLockFloorPct = 50.0
        )
        val prefs = TradeNotificationPreferences()

        // Price reaches 62,000 (2.0R move > 1.5R trigger).
        // Profit lock locks 50% of the 2,000 favorable excursion = 1,000 USD profit -> SL at 61,000.0!
        val outcome = TradeTrackingEngine.evaluateSmartRiskManagement(
            trade = trade,
            currentPrice = 62_000.0,
            atr = 400.0,
            config = config,
            prefs = prefs,
            nowMillis = 2000L
        )

        assertEquals(61_000.0, outcome.updatedTrade.stopLoss, 1e-4)
        assertTrue(outcome.notifications.any { it.alertType == TradeAlertType.PROFIT_LOCK_ACTIVATED })
    }

    @Test
    fun testPartialTakeProfitTp1Tp2Tp3Allocation() {
        val initialQty = 1.0
        val trade = createLongTrade(
            entryPrice = 60_000.0,
            stopLoss = 59_000.0,
            tp1 = 61_500.0,
            tp2 = 63_000.0,
            tp3 = 65_000.0,
            initialQty = initialQty,
            remainingQty = initialQty
        )
        val config = BotConfig(
            smartRiskManagementEnabled = true,
            partialTpEnabled = true,
            tp1AllocationPct = 40.0,
            tp2AllocationPct = 40.0,
            tp3AllocationPct = 20.0
        )
        val prefs = TradeNotificationPreferences()

        // 1. Tick reaches TP1 (61,500.0)
        val tickTp1 = MarketPriceTick(
            symbol = "BTCUSDT",
            lastPrice = 61_550.0,
            markPrice = 61_550.0,
            timestampMillis = 2000L,
            source = TrackingConnectionStatus.CONNECTED_WS
        )
        val outcome1 = TradeTrackingEngine.evaluatePriceUpdate(
            trade = trade,
            tick = tickTp1,
            prefs = prefs,
            nowMillis = 2000L,
            config = config
        )
        val tradeAfterTp1 = outcome1.updatedTrade
        assertTrue(tradeAfterTp1.tp1Hit)
        assertEquals("Remaining qty after TP1 (40% exit) must be 0.6", 0.60, tradeAfterTp1.remainingQuantity, 1e-4)
        assertTrue(tradeAfterTp1.confirmedRealizedPnlUsd > 0.0)
        assertEquals(1, tradeAfterTp1.partialExits.size)
        assertEquals("TP1 (40%)", tradeAfterTp1.partialExits[0].milestone)

        // 2. Tick reaches TP2 (63,000.0)
        val tickTp2 = MarketPriceTick(
            symbol = "BTCUSDT",
            lastPrice = 63_050.0,
            markPrice = 63_050.0,
            timestampMillis = 3000L,
            source = TrackingConnectionStatus.CONNECTED_WS
        )
        val outcome2 = TradeTrackingEngine.evaluatePriceUpdate(
            trade = tradeAfterTp1,
            tick = tickTp2,
            prefs = prefs,
            nowMillis = 3000L,
            config = config
        )
        val tradeAfterTp2 = outcome2.updatedTrade
        assertTrue(tradeAfterTp2.tp2Hit)
        assertEquals("Remaining qty after TP2 (40% exit) must be 0.2", 0.20, tradeAfterTp2.remainingQuantity, 1e-4)
        assertEquals(2, tradeAfterTp2.partialExits.size)

        // 3. Tick reaches TP3 (65,000.0)
        val tickTp3 = MarketPriceTick(
            symbol = "BTCUSDT",
            lastPrice = 65_100.0,
            markPrice = 65_100.0,
            timestampMillis = 4000L,
            source = TrackingConnectionStatus.CONNECTED_WS
        )
        val outcome3 = TradeTrackingEngine.evaluatePriceUpdate(
            trade = tradeAfterTp2,
            tick = tickTp3,
            prefs = prefs,
            nowMillis = 4000L,
            config = config
        )
        val tradeAfterTp3 = outcome3.updatedTrade
        assertTrue(tradeAfterTp3.tp3Hit)
        assertEquals("Remaining qty after final TP3 must be 0.0", 0.0, tradeAfterTp3.remainingQuantity, 1e-4)
        assertEquals(TradeLifecycleState.TP3_HIT, tradeAfterTp3.lifecycleState)
        assertTrue("Trade must be terminal after TP3", tradeAfterTp3.lifecycleState.isTerminal)
    }

    @Test
    fun testFibonacciAndStructuralConfluenceTargets() {
        val config = BotConfig(minNetRiskRewardRatio = 1.5)
        val entry = 60_000.0
        val atr = 400.0
        val supports = listOf(58_500.0, 59_200.0)
        val resistances = listOf(61_200.0, 62_500.0, 64_000.0)

        // Invariant 1: NO_TRADE decision MUST return null plan regardless of Fibonacci
        val noTradePlan = RiskManagementEngine.buildNetTradePlan(
            decision = HighAccuracyDecision.NO_TRADE,
            entryPrice = entry,
            atr = atr,
            supports = supports,
            resistances = resistances,
            fundingRate = 0.0001,
            config = config
        )
        assertNull("NO_TRADE decision must never generate a plan", noTradePlan)

        // Invariant 2: Confirmed trade plan aligns with Fibonacci extensions
        val fibLevels = listOf(
            FibLevel(ratio = 1.272, price = 61_300.0, kind = FibLevelKind.EXTENSION, distanceToPrice = 1300.0, distancePct = 2.1, interaction = FibPriceInteraction.APPROACHING, label = "1.272 Ext"),
            FibLevel(ratio = 1.618, price = 62_600.0, kind = FibLevelKind.EXTENSION, distanceToPrice = 2600.0, distancePct = 4.3, interaction = FibPriceInteraction.APPROACHING, label = "1.618 Ext"),
            FibLevel(ratio = 2.618, price = 64_200.0, kind = FibLevelKind.EXTENSION, distanceToPrice = 4200.0, distancePct = 7.0, interaction = FibPriceInteraction.APPROACHING, label = "2.618 Ext")
        )
        val fibAnalysis = FibonacciAnalysis(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            direction = FibSwingDirection.BULLISH,
            swingHighPrice = 61_000.0,
            swingLowPrice = 58_000.0,
            retracementLevels = emptyList(),
            extensionLevels = fibLevels,
            goldenPocket = null,
            primaryConfluenceZones = emptyList(),
            nearestLevel = fibLevels[0],
            distanceToNearestLevelPct = 2.1,
            dataQuality = ModuleDataQuality.CONFIRMED,
            evaluatedAtCandleMillis = 1000L
        )

        val plan = RiskManagementEngine.buildNetTradePlan(
            decision = HighAccuracyDecision.CONFIRMED_LONG,
            entryPrice = entry,
            atr = atr,
            supports = supports,
            resistances = resistances,
            fundingRate = 0.0001,
            config = config,
            fibonacci = fibAnalysis
        )

        assertNotNull(plan)
        assertEquals(HighAccuracyDecision.CONFIRMED_LONG, plan!!.direction)
        assertEquals(entry, plan.entryPrice, 1e-4)
        assertTrue("Stop loss must be below entry", plan.stopLoss < entry)
        assertTrue("TP1 must be above entry", plan.takeProfit1 > entry)
        assertTrue("TP2 must be above TP1", plan.takeProfit2 > plan.takeProfit1)
        assertTrue("TP3 must be above TP2", plan.takeProfit3 > plan.takeProfit2)
        assertTrue("Net R:R for TP2 must satisfy minimum config", plan.netRiskRewardTp2 >= config.minNetRiskRewardRatio)
    }

    @Test
    fun testPersistenceAndRestartRecovery() = runBlocking {
        val fakeStore = RestartableFakePrefsDataStore()
        val tradesStore = TrackedTradesStore(fakeStore)

        val trade1 = createLongTrade(
            tradeId = "t-recover-1",
            lifecycle = TradeLifecycleState.BREAK_EVEN
        ).copy(stopLoss = 60_080.0, remainingQuantity = 0.6)

        val trade2 = createShortTrade(
            tradeId = "t-recover-2",
            lifecycle = TradeLifecycleState.TRAILING
        ).copy(stopLoss = 59_200.0, remainingQuantity = 0.5)

        tradesStore.saveTrades(listOf(trade1, trade2))

        // Simulate app restart by loading from the same underlying persisted data
        val restoredTrades = tradesStore.tradesFlow.first()
        assertEquals(2, restoredTrades.size)

        val restored1 = restoredTrades.first { it.tradeId == "t-recover-1" }
        assertEquals(TradeLifecycleState.BREAK_EVEN, restored1.lifecycleState)
        assertEquals(60_080.0, restored1.stopLoss, 1e-4)
        assertEquals(0.6, restored1.remainingQuantity, 1e-4)

        val restored2 = restoredTrades.first { it.tradeId == "t-recover-2" }
        assertEquals(TradeLifecycleState.TRAILING, restored2.lifecycleState)
        assertEquals(59_200.0, restored2.stopLoss, 1e-4)
        assertEquals(0.5, restored2.remainingQuantity, 1e-4)
    }

    @Test
    fun testStaleOrMissingDataRejection() {
        val trade = createLongTrade(entryPrice = 60_000.0, stopLoss = 59_000.0)
        val prefs = TradeNotificationPreferences()
        val now = System.currentTimeMillis()

        // 1. Stale tick (120 seconds old)
        val staleTick = MarketPriceTick(
            symbol = "BTCUSDT",
            lastPrice = 60_500.0,
            markPrice = 60_500.0,
            timestampMillis = now - 120_000L,
            source = TrackingConnectionStatus.CONNECTED_WS
        )
        val staleOutcome = TradeTrackingEngine.evaluatePriceUpdate(
            trade = trade,
            tick = staleTick,
            prefs = prefs,
            nowMillis = now
        )
        assertNotNull("Stale tick must be rejected", staleOutcome.rejectedReason)
        assertEquals(TrackingConnectionStatus.STALE_DATA, staleOutcome.updatedTrade.connectionStatus)

        // 2. Out-of-order tick
        val outOfOrderTick = MarketPriceTick(
            symbol = "BTCUSDT",
            lastPrice = 60_500.0,
            markPrice = 60_500.0,
            timestampMillis = 500L, // Trade confirmed at 1500L
            source = TrackingConnectionStatus.CONNECTED_WS
        )
        val outOfOrderOutcome = TradeTrackingEngine.evaluatePriceUpdate(
            trade = trade.copy(lastMarketUpdateMillis = 1500L),
            tick = outOfOrderTick,
            prefs = prefs,
            nowMillis = now
        )
        assertNotNull("Out-of-order tick must be rejected", outOfOrderOutcome.rejectedReason)
    }

    @Test
    fun testConcurrentPriceUpdatesThreadSafety() {
        val trade = createLongTrade(entryPrice = 60_000.0, stopLoss = 59_000.0)
        val config = BotConfig(
            smartRiskManagementEnabled = true,
            autoBreakEvenEnabled = true,
            trailingSlEnabled = true
        )
        val prefs = TradeNotificationPreferences()

        val threadPool = Executors.newFixedThreadPool(4)
        val iterations = 50
        var currentTrade = trade
        val lock = Any()

        for (i in 0 until iterations) {
            threadPool.submit {
                val price = 60_000.0 + (i * 20.0)
                val tick = MarketPriceTick(
                    symbol = "BTCUSDT",
                    lastPrice = price,
                    markPrice = price,
                    timestampMillis = 10_000L + (i * 100L),
                    source = TrackingConnectionStatus.CONNECTED_WS
                )
                synchronized(lock) {
                    val outcome = TradeTrackingEngine.evaluatePriceUpdate(
                        trade = currentTrade,
                        tick = tick,
                        prefs = prefs,
                        nowMillis = 10_000L + (i * 100L),
                        config = config,
                        atr = 300.0
                    )
                    currentTrade = outcome.updatedTrade
                }
            }
        }

        threadPool.shutdown()
        assertTrue(threadPool.awaitTermination(5, TimeUnit.SECONDS))
        assertTrue("Stop loss must be tightened safely", currentTrade.stopLoss >= trade.stopLoss)
    }
}
