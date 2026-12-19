package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.analysis.FibonacciEngine
import com.example.analysis.RiskManagementEngine
import com.example.data.ProfitGuidanceStore
import com.example.model.BotConfig
import com.example.model.ConfirmationActionType
import com.example.model.ExchangePositionSnapshot
import com.example.model.ExchangePositionSyncResult
import com.example.model.FibLevel
import com.example.model.FibLevelKind
import com.example.model.FibPriceInteraction
import com.example.model.FibSwingDirection
import com.example.model.FibonacciAnalysis
import com.example.model.HighAccuracyDecision
import com.example.model.IntelligentExitDecision
import com.example.model.ManualPositionDraft
import com.example.model.ModuleDataQuality
import com.example.model.MonitoredPositionState
import com.example.model.PositionMarketContext
import com.example.model.PositionOriginKind
import com.example.model.ProfitExitAction
import com.example.model.ProfitGuidanceAlertType
import com.example.model.ProfitGuidancePersistedSnapshot
import com.example.model.ProfitLifecycleState
import com.example.model.ProfitPositionSide
import com.example.model.ProgressiveExitAction
import com.example.model.Timeframe
import com.example.profitmanagement.AdaptiveTrailingStopAdvisor
import com.example.profitmanagement.BreakEvenGuidanceEngine
import com.example.profitmanagement.ProfitCalculationEngine
import com.example.profitmanagement.StructuralProfitProtectionEngine
import com.example.profitmanagement.TradeGuidanceCoordinator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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

    @Before
    fun setup() {
        FibonacciEngine.clearCacheForTesting()
    }

    private fun sampleSnapshot(
        side: ProfitPositionSide = ProfitPositionSide.LONG,
        entryPrice: Double = 60_000.0,
        markPrice: Double = entryPrice,
        stopLoss: Double = if (side == ProfitPositionSide.LONG) 59_000.0 else 61_000.0,
        size: Double = 1.0
    ): ExchangePositionSnapshot {
        val key = "MANUAL:BTCUSDT:0:${side.name}"
        return ExchangePositionSnapshot(
            positionKey = key,
            exchangeEnvironmentCode = "MANUAL_LOCAL",
            symbol = "BTCUSDT",
            side = side,
            positionIdx = 0,
            size = size,
            avgEntryPrice = entryPrice,
            markPrice = markPrice,
            lastPrice = markPrice,
            positionValueUsd = size * markPrice,
            exchangeStopLoss = stopLoss,
            leverage = 10.0,
            originKind = PositionOriginKind.MANUAL_TRACKED,
            createdTimeMillis = 1_000L,
            updatedTimeMillis = 2_000L,
            fetchedAtMillis = 2_000L
        )
    }

    private fun idleDecision(reliable: Boolean = true) = IntelligentExitDecision(
        primaryAction = if (reliable) ProfitExitAction.HOLD else ProfitExitAction.NO_GUIDANCE_DATA_UNAVAILABLE,
        confidencePct = if (reliable) 75 else 0,
        headline = "Hold",
        explanation = "Test decision",
        evidenceBullets = emptyList(),
        nextTriggerCondition = "None",
        isReliableData = reliable
    )

    @Test
    fun testFeeAwareBreakEvenLongAndShort() {
        val longSnap = sampleSnapshot(ProfitPositionSide.LONG, 60_000.0, 61_000.0, 59_000.0)
        val longMetrics = ProfitCalculationEngine.calculate(
            side = ProfitPositionSide.LONG,
            currentQuantity = 1.0,
            initialQuantity = 1.0,
            weightedEntryPrice = 60_000.0,
            referencePrice = 61_000.0,
            leverage = 10.0,
            initialRiskPerUnit = 1_000.0,
            accumulatedRealizedPnlUsd = 0.0,
            openedAtMillis = 1_000L,
            nowMillis = 2_000L,
            takerFeeRatePct = 0.05,
            slippagePct = 0.03,
            fundingRatePer8hPct = 0.01
        )
        val longBe = BreakEvenGuidanceEngine.evaluate(
            position = longSnap,
            metrics = longMetrics,
            takerFeeRatePct = 0.05,
            slippagePct = 0.03,
            fundingRatePer8hPct = 0.01,
            elapsedFundingIntervals = 0,
            breakEvenTriggerR = 0.8,
            atr14 = 300.0
        )
        assertTrue(longBe.isTriggered)
        val expectedLongBe = 60_000.0 * (1.0 + 0.0013)
        assertEquals(expectedLongBe, longBe.netBreakEvenPrice, 1.0)
        assertTrue("Long BE SL must be above entry", longBe.proposedSlPrice > 60_000.0)

        val shortSnap = sampleSnapshot(ProfitPositionSide.SHORT, 60_000.0, 59_000.0, 61_000.0)
        val shortMetrics = ProfitCalculationEngine.calculate(
            side = ProfitPositionSide.SHORT,
            currentQuantity = 1.0,
            initialQuantity = 1.0,
            weightedEntryPrice = 60_000.0,
            referencePrice = 59_000.0,
            leverage = 10.0,
            initialRiskPerUnit = 1_000.0,
            accumulatedRealizedPnlUsd = 0.0,
            openedAtMillis = 1_000L,
            nowMillis = 2_000L,
            takerFeeRatePct = 0.05,
            slippagePct = 0.03,
            fundingRatePer8hPct = 0.01
        )
        val shortBe = BreakEvenGuidanceEngine.evaluate(
            position = shortSnap,
            metrics = shortMetrics,
            takerFeeRatePct = 0.05,
            slippagePct = 0.03,
            fundingRatePer8hPct = 0.01,
            elapsedFundingIntervals = 0,
            breakEvenTriggerR = 0.8,
            atr14 = 300.0
        )
        assertTrue(shortBe.isTriggered)
        val expectedShortBe = 60_000.0 * (1.0 - 0.0013)
        assertEquals(expectedShortBe, shortBe.netBreakEvenPrice, 1.0)
        assertTrue("Short BE SL must be below entry", shortBe.proposedSlPrice < 60_000.0)
    }

    @Test
    fun testAtrAndSwingTrailingStopLoss() {
        val snap = sampleSnapshot(ProfitPositionSide.LONG, 60_000.0, 63_000.0, 59_000.0)
        val metrics = ProfitCalculationEngine.calculate(
            side = ProfitPositionSide.LONG,
            currentQuantity = 1.0,
            initialQuantity = 1.0,
            weightedEntryPrice = 60_000.0,
            referencePrice = 63_000.0,
            leverage = 10.0,
            initialRiskPerUnit = 1_000.0,
            accumulatedRealizedPnlUsd = 0.0,
            openedAtMillis = 1_000L,
            nowMillis = 2_000L
        )
        val ctx = PositionMarketContext(
            symbol = "BTCUSDT",
            currentPrice = 63_000.0,
            markPrice = 63_000.0,
            atr14 = 500.0,
            adx14 = 28.0,
            rsi14 = 62.0,
            macdHistogram = 25.0,
            swingLows = listOf(62_200.0),
            supportLevels = listOf(62_200.0),
            isDataReliable = true
        )
        val be = BreakEvenGuidanceEngine.evaluate(snap, metrics, 0.05, 0.03, 0.01, 0, atr14 = 500.0)
        val struct = StructuralProfitProtectionEngine.assess(snap, ctx)
        val trail = AdaptiveTrailingStopAdvisor.evaluate(
            position = snap,
            context = ctx,
            metrics = metrics,
            breakEvenAdvice = be,
            structuralProtection = struct,
            lastSuggestedSl = null,
            peakFavorablePrice = 63_000.0,
            atrMultiplier = 2.0
        )

        assertTrue(trail.shouldTightenExchangeSl)
        assertNotNull(trail.newSuggestedSl)
        assertTrue(trail.newSuggestedSl!! > 60_000.0)
    }

    @Test
    fun testStopLossNeverLoosensMonotonicGuarantee() {
        val snap = sampleSnapshot(ProfitPositionSide.LONG, 60_000.0, 60_500.0, 61_500.0)
        val metrics = ProfitCalculationEngine.calculate(
            side = ProfitPositionSide.LONG,
            currentQuantity = 1.0,
            initialQuantity = 1.0,
            weightedEntryPrice = 60_000.0,
            referencePrice = 60_500.0,
            leverage = 10.0,
            initialRiskPerUnit = 1_000.0,
            accumulatedRealizedPnlUsd = 0.0,
            openedAtMillis = 1_000L,
            nowMillis = 3_000L
        )
        val ctx = PositionMarketContext(
            symbol = "BTCUSDT",
            currentPrice = 60_500.0,
            markPrice = 60_500.0,
            atr14 = 500.0,
            adx14 = 24.0,
            rsi14 = 54.0,
            macdHistogram = 10.0,
            isDataReliable = true
        )
        val be = BreakEvenGuidanceEngine.evaluate(snap, metrics, 0.05, 0.03, 0.01, 0, atr14 = 500.0)
        val struct = StructuralProfitProtectionEngine.assess(snap, ctx)
        val trail = AdaptiveTrailingStopAdvisor.evaluate(
            position = snap,
            context = ctx,
            metrics = metrics,
            breakEvenAdvice = be,
            structuralProtection = struct,
            lastSuggestedSl = 61_500.0,
            peakFavorablePrice = 63_000.0
        )

        assertEquals("Stop loss must never loosen", 61_500.0, trail.newSuggestedSl!!, 1e-9)
    }

    @Test
    fun testProfitLockFloorProtection() {
        val outcome = RiskManagementEngine.calculateProfitLockFloor(
            isShort = false,
            entryPrice = 60_000.0,
            currentStopLoss = 59_000.0,
            peakPrice = 62_000.0,
            initialRisk = 1_000.0,
            triggerR = 1.5,
            floorPct = 50.0
        )
        assertTrue(outcome.isTightened)
        assertEquals(61_000.0, outcome.newStopLoss, 1e-4)
    }

    @Test
    fun testPartialTakeProfitTp1Tp2Tp3Allocation() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = ProfitGuidanceStore(context)
        val coordinator = TradeGuidanceCoordinator()
        val now = 2_000L
        val created = coordinator.openManualPosition(
            context = context,
            store = store,
            repository = null,
            config = BotConfig(),
            draft = ManualPositionDraft(
                symbol = "BTCUSDT",
                side = ProfitPositionSide.LONG,
                entryPrice = 60_000.0,
                quantity = 1.0,
                leverage = 10.0,
                stopLoss = 59_000.0,
                takeProfit = 65_000.0
            ),
            nowMillis = now
        ).getOrThrow()

        // Book 40% of remaining 1.0 -> 0.6 left
        val c1 = coordinator.createManualConfirmation(
            store = store,
            positionKey = created.positionKey,
            actionType = ConfirmationActionType.RUNNER_PARTIAL_CLOSE,
            partialClosePct = 40.0,
            checkpointKey = "CHECKPOINT_50",
            nowMillis = now + 10_000L
        ).getOrThrow()
        val o1 = coordinator.confirmAction(context, store, BotConfig(), c1.confirmationId, nowMillis = now + 11_000L).getOrThrow()
        assertEquals(0.60, o1.verifiedPositionAfter!!.size, 1e-4)

        // Book 50% of remaining 0.60 -> 0.30 left
        val c2 = coordinator.createManualConfirmation(
            store = store,
            positionKey = created.positionKey,
            actionType = ConfirmationActionType.RUNNER_PARTIAL_CLOSE,
            partialClosePct = 50.0,
            checkpointKey = "CHECKPOINT_100",
            nowMillis = now + 20_000L
        ).getOrThrow()
        val o2 = coordinator.confirmAction(context, store, BotConfig(), c2.confirmationId, nowMillis = now + 21_000L).getOrThrow()
        assertEquals(0.30, o2.verifiedPositionAfter!!.size, 1e-4)

        // Full exit closes remaining 0.30 -> 0.0 left
        val c3 = coordinator.createManualConfirmation(
            store = store,
            positionKey = created.positionKey,
            actionType = ConfirmationActionType.FULL_POSITION_EXIT,
            nowMillis = now + 30_000L
        ).getOrThrow()
        val o3 = coordinator.confirmAction(context, store, BotConfig(), c3.confirmationId, nowMillis = now + 31_000L).getOrThrow()
        assertEquals(0.0, o3.verifiedPositionAfter!!.size, 1e-4)
        assertTrue(store.getSnapshot().activePositions.none { it.lifecycleId == created.lifecycleId })
    }

    @Test
    fun testFibonacciAndStructuralConfluenceTargets() {
        val config = BotConfig(minNetRiskRewardRatio = 1.5)
        val entry = 60_000.0
        val atr = 400.0
        val supports = listOf(58_500.0, 59_200.0)
        val resistances = listOf(61_200.0, 62_500.0, 64_000.0)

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

        val fibLevels = listOf(
            FibLevel(ratio = 1.272, label = "1.272 Ext", kind = FibLevelKind.EXTENSION, price = 61_300.0, distancePct = 2.1, distanceAtr = 1.3, interaction = FibPriceInteraction.APPROACHING),
            FibLevel(ratio = 1.618, label = "1.618 Ext", kind = FibLevelKind.EXTENSION, price = 62_600.0, distancePct = 4.3, distanceAtr = 2.6, interaction = FibPriceInteraction.APPROACHING),
            FibLevel(ratio = 2.618, label = "2.618 Ext", kind = FibLevelKind.EXTENSION, price = 64_200.0, distancePct = 7.0, distanceAtr = 4.2, interaction = FibPriceInteraction.APPROACHING)
        )
        val fibAnalysis = FibonacciAnalysis(
            timeframe = Timeframe.M15,
            direction = FibSwingDirection.BULLISH,
            swingHighPrice = 61_000.0,
            swingLowPrice = 58_000.0,
            swingHighIndex = 40,
            swingLowIndex = 20,
            swingHighTimestampMillis = 1_700_040_000_000L,
            swingLowTimestampMillis = 1_700_020_000_000L,
            anchorConfirmedAtIndex = 43,
            evaluatedPrice = entry,
            retracementLevels = emptyList(),
            goldenPocket = null,
            extensionLevels = fibLevels,
            nearestLevel = fibLevels[0],
            activeInteraction = FibPriceInteraction.APPROACHING,
            activeInteractionLevel = "1.272 Ext",
            confluenceZones = emptyList(),
            dataQuality = ModuleDataQuality.VALID,
            summary = "Fib analysis test"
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
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = ProfitGuidanceStore(context)

        val pos1 = MonitoredPositionState(
            lifecycleId = "t-recover-1",
            positionKey = "MANUAL:BTCUSDT:0:LONG:t-recover-1",
            exchangeEnvironmentCode = "MANUAL_LOCAL",
            symbol = "BTCUSDT",
            side = ProfitPositionSide.LONG,
            positionIdx = 0,
            snapshot = sampleSnapshot(ProfitPositionSide.LONG, 60_000.0, 61_000.0, 60_080.0, 0.6),
            metrics = ProfitCalculationEngine.calculate(ProfitPositionSide.LONG, 0.6, 1.0, 60_000.0, 61_000.0, 10.0, 1_000.0, 0.0, 1_000L, 2_000L),
            exitDecision = idleDecision(),
            lifecycleState = ProfitLifecycleState.BREAK_EVEN_EXECUTED,
            originKind = PositionOriginKind.MANUAL_TRACKED,
            initialQuantity = 1.0,
            previousObservedQuantity = 0.6,
            peakFavorablePrice = 61_000.0,
            worstAdversePrice = 60_000.0,
            baselineInitialRiskPerUnit = 1_000.0,
            openedAtMillis = 1_000L
        )
        val pos2 = MonitoredPositionState(
            lifecycleId = "t-recover-2",
            positionKey = "MANUAL:BTCUSDT:0:SHORT:t-recover-2",
            exchangeEnvironmentCode = "MANUAL_LOCAL",
            symbol = "BTCUSDT",
            side = ProfitPositionSide.SHORT,
            positionIdx = 0,
            snapshot = sampleSnapshot(ProfitPositionSide.SHORT, 60_000.0, 58_800.0, 59_200.0, 0.5),
            metrics = ProfitCalculationEngine.calculate(ProfitPositionSide.SHORT, 0.5, 1.0, 60_000.0, 58_800.0, 10.0, 1_000.0, 0.0, 1_000L, 2_000L),
            exitDecision = idleDecision(),
            lifecycleState = ProfitLifecycleState.PROFIT_PROTECTION,
            originKind = PositionOriginKind.MANUAL_TRACKED,
            initialQuantity = 1.0,
            previousObservedQuantity = 0.5,
            peakFavorablePrice = 58_800.0,
            worstAdversePrice = 60_000.0,
            baselineInitialRiskPerUnit = 1_000.0,
            openedAtMillis = 1_000L
        )
        store.saveSnapshot(ProfitGuidancePersistedSnapshot(activePositions = listOf(pos1, pos2)))

        val restored = ProfitGuidanceStore(context).getSnapshot().activePositions
        assertEquals(2, restored.size)
        val r1 = restored.first { it.lifecycleId == "t-recover-1" }
        assertEquals(ProfitLifecycleState.BREAK_EVEN_EXECUTED, r1.lifecycleState)
        assertEquals(60_080.0, r1.snapshot.exchangeStopLoss!!, 1e-4)
        assertEquals(0.6, r1.snapshot.size, 1e-4)

        val r2 = restored.first { it.lifecycleId == "t-recover-2" }
        assertEquals(ProfitLifecycleState.PROFIT_PROTECTION, r2.lifecycleState)
        assertEquals(59_200.0, r2.snapshot.exchangeStopLoss!!, 1e-4)
        assertEquals(0.5, r2.snapshot.size, 1e-4)
    }

    @Test
    fun testStaleOrMissingDataRejection() {
        val snap = sampleSnapshot(ProfitPositionSide.LONG, 60_000.0, 61_500.0, 59_000.0)
        val pos = MonitoredPositionState(
            lifecycleId = "stale-1",
            positionKey = snap.positionKey,
            exchangeEnvironmentCode = "MANUAL_LOCAL",
            symbol = "BTCUSDT",
            side = ProfitPositionSide.LONG,
            positionIdx = 0,
            lifecycleState = ProfitLifecycleState.ACTIVE_MONITORING,
            snapshot = snap,
            metrics = ProfitCalculationEngine.calculate(ProfitPositionSide.LONG, 1.0, 1.0, 60_000.0, 61_500.0, 10.0, 1_000.0, 0.0, 1_000L, 2_000L),
            exitDecision = idleDecision(reliable = true),
            originKind = PositionOriginKind.MANUAL_TRACKED,
            initialQuantity = 1.0,
            previousObservedQuantity = 1.0,
            peakFavorablePrice = 61_500.0,
            worstAdversePrice = 60_000.0,
            baselineInitialRiskPerUnit = 1_000.0,
            openedAtMillis = 1_000L
        )
        val staleCtx = PositionMarketContext(
            symbol = "BTCUSDT",
            currentPrice = 61_500.0,
            markPrice = 61_500.0,
            atr14 = 300.0,
            adx14 = 25.0,
            rsi14 = 55.0,
            macdHistogram = 10.0,
            isDataReliable = false,
            dataIssueReason = "Feed stale > 60s"
        )
        val outcome = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(activePositions = listOf(pos)),
            syncResult = ExchangePositionSyncResult(isConnected = false, hasCredentials = false, syncedAtMillis = 5_000L),
            marketContextsBySymbol = mapOf("BTCUSDT" to staleCtx),
            nowMillis = 5_000L
        )
        val updated = outcome.updatedSnapshot.activePositions.single()
        assertEquals(ProgressiveExitAction.WAIT_FOR_RELIABLE_DATA, updated.progressiveExitAssessment?.action)
        assertTrue(outcome.newlyEmittedNotifications.none {
            it.alertType == ProfitGuidanceAlertType.EXIT_RECOMMENDED
        })
    }

    @Test
    fun testConcurrentPriceUpdatesThreadSafety() {
        val threadPool = Executors.newFixedThreadPool(4)
        val iterations = 50
        var lastSl: Double? = null
        val lock = Any()

        for (i in 0 until iterations) {
            threadPool.submit {
                val price = 61_500.0 + (i * 40.0)
                val snap = sampleSnapshot(ProfitPositionSide.LONG, 60_000.0, price, lastSl ?: 59_000.0)
                val metrics = ProfitCalculationEngine.calculate(
                    side = ProfitPositionSide.LONG,
                    currentQuantity = 1.0,
                    initialQuantity = 1.0,
                    weightedEntryPrice = 60_000.0,
                    referencePrice = price,
                    leverage = 10.0,
                    initialRiskPerUnit = 1_000.0,
                    accumulatedRealizedPnlUsd = 0.0,
                    openedAtMillis = 1_000L,
                    nowMillis = 10_000L + (i * 100L)
                )
                val ctx = PositionMarketContext(
                    symbol = "BTCUSDT",
                    currentPrice = price,
                    markPrice = price,
                    atr14 = 300.0,
                    adx14 = 26.0,
                    rsi14 = 60.0,
                    macdHistogram = 15.0,
                    isDataReliable = true
                )
                val be = BreakEvenGuidanceEngine.evaluate(snap, metrics, 0.05, 0.03, 0.01, 0, atr14 = 300.0)
                val struct = StructuralProfitProtectionEngine.assess(snap, ctx)
                synchronized(lock) {
                    val trail = AdaptiveTrailingStopAdvisor.evaluate(
                        position = snap,
                        context = ctx,
                        metrics = metrics,
                        breakEvenAdvice = be,
                        structuralProtection = struct,
                        lastSuggestedSl = lastSl,
                        peakFavorablePrice = price
                    )
                    if (trail.newSuggestedSl != null) {
                        assertTrue((lastSl ?: Double.NEGATIVE_INFINITY) <= trail.newSuggestedSl!!)
                        lastSl = trail.newSuggestedSl
                    }
                }
            }
        }

        threadPool.shutdown()
        assertTrue(threadPool.awaitTermination(5, TimeUnit.SECONDS))
        assertTrue("Stop loss must be tightened safely", (lastSl ?: 0.0) >= 60_000.0)
    }
}
