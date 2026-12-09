package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.model.ExchangeClosedPnlRecord
import com.example.model.ExchangePositionSnapshot
import com.example.model.ExchangePositionSyncResult
import com.example.model.PositionMarketContext
import com.example.model.PositionOriginKind
import com.example.model.ProfitExitAction
import com.example.model.ProfitGuidancePersistedSnapshot
import com.example.model.ProfitLifecycleState
import com.example.model.ProfitPositionSide
import com.example.model.ReversalDirection
import com.example.model.ReversalExitTier
import com.example.model.ReversalLifecycleState
import com.example.model.ReversalRiskLevel
import com.example.model.TargetExecutionStatus
import com.example.model.Timeframe
import com.example.model.TimeframeRoleCondition
import com.example.model.TrendLifecycleStage
import com.example.model.TrendReversalAnalysis
import com.example.profitmanagement.AdaptiveTrailingStopAdvisor
import com.example.profitmanagement.BreakEvenGuidanceEngine
import com.example.profitmanagement.DynamicProfitTargetAnalyzer
import com.example.profitmanagement.ProfitCalculationEngine
import com.example.profitmanagement.StructuralProfitProtectionEngine
import com.example.profitmanagement.TradeGuidanceCoordinator
import com.example.ui.components.ProfitManagementSection
import com.example.ui.theme.FuturesPulseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProfitManagementEngineTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun pos(
        symbol: String = "BTCUSDT",
        side: ProfitPositionSide = ProfitPositionSide.LONG,
        positionIdx: Int = 0,
        size: Double = 1.0,
        entry: Double = 50_000.0,
        mark: Double = 50_000.0,
        sl: Double? = 49_000.0,
        tp: Double? = null,
        leverage: Double = 10.0,
        updatedAt: Long = 1_700_000_000_000L
    ): ExchangePositionSnapshot {
        return ExchangePositionSnapshot(
            positionKey = "BYBIT_DEMO:$symbol:$positionIdx:${side.name}",
            exchangeEnvironmentCode = "BYBIT_DEMO",
            symbol = symbol,
            side = side,
            positionIdx = positionIdx,
            size = size,
            avgEntryPrice = entry,
            markPrice = mark,
            lastPrice = mark,
            positionValueUsd = size * mark,
            exchangeStopLoss = sl,
            exchangeTakeProfit = tp,
            leverage = leverage,
            createdTimeMillis = 1_699_990_000_000L,
            updatedTimeMillis = updatedAt,
            fetchedAtMillis = updatedAt
        )
    }

    private fun marketCtx(
        symbol: String = "BTCUSDT",
        side: ProfitPositionSide = ProfitPositionSide.LONG,
        price: Double = 50_000.0,
        atr: Double = 500.0,
        adx: Double = 28.0,
        rsi: Double = 56.0,
        macd: Double = 45.0,
        prevMacd: Double = 40.0,
        supports: List<Double> = listOf(49_200.0, 48_500.0),
        resistances: List<Double> = listOf(51_800.0, 53_200.0, 55_000.0),
        revScore: Int = 15,
        revConfirmed: Boolean = false,
        revInvalidated: Boolean = false,
        revLifecycle: ReversalLifecycleState = ReversalLifecycleState.NORMAL,
        stage: TrendLifecycleStage = TrendLifecycleStage.ACTIVE_TREND,
        reliable: Boolean = true,
        issue: String? = null
    ): PositionMarketContext {
        val aligned = true
        val revDir = if (!side.isShort) {
            if (revScore >= 40) ReversalDirection.BEARISH_REVERSAL else ReversalDirection.NONE
        } else {
            if (revScore >= 40) ReversalDirection.BULLISH_REVERSAL else ReversalDirection.NONE
        }
        val revAnalysis = TrendReversalAnalysis(
            timeframe = Timeframe.M15,
            isBullishExhaustion = !side.isShort && revScore >= 45,
            isBearishExhaustion = side.isShort && revScore >= 45,
            reversalRiskScore = revScore,
            riskLevel = ReversalRiskLevel.fromScore(revScore),
            confirmedReversal = revConfirmed,
            invalidationTriggered = revInvalidated,
            invalidationReason = if (revInvalidated) "Structural invalidation breached" else null,
            exhaustionFactors = emptyList(),
            opposingConfirmationReady = revConfirmed,
            summary = "Test reversal summary",
            symbol = symbol,
            lifecycleState = revLifecycle,
            reversalDirection = revDir,
            bullishReversalScore = if (side.isShort) revScore else 10,
            bearishReversalScore = if (!side.isShort) revScore else 10
        )
        return PositionMarketContext(
            symbol = symbol,
            currentPrice = price,
            markPrice = price,
            atr14 = atr,
            adx14 = adx,
            rsi14 = rsi,
            macdHistogram = macd,
            prevMacdHistogram = prevMacd,
            ema9 = if (!side.isShort) price - 100.0 else price + 100.0,
            ema21 = if (!side.isShort) price - 250.0 else price + 250.0,
            ema50 = if (!side.isShort) price - 500.0 else price + 500.0,
            supportLevels = supports,
            resistanceLevels = resistances,
            swingHighs = resistances,
            swingLows = supports,
            liquidityPoolWalls = resistances.take(1),
            fibExtensionTargets = listOf(if (!side.isShort) 54_500.0 else 45_500.0),
            trendLifecycleStage = stage,
            reversalAnalysis = revAnalysis,
            mtfConditions = listOf(
                TimeframeRoleCondition("15m", "Entry Execution", "Aligned", aligned, "15m aligned"),
                TimeframeRoleCondition("1h", "Short-Term Trend", "Aligned", aligned, "1h aligned"),
                TimeframeRoleCondition("4h", "Main Structure", "Aligned", aligned, "4h aligned"),
                TimeframeRoleCondition("1D", "Macro Context", "Aligned", aligned, "1D aligned")
            ),
            candleTimestampMillis = 1_700_000_000_000L,
            evaluatedAtMillis = 1_700_000_000_000L,
            isDataReliable = reliable,
            dataIssueReason = issue
        )
    }

    @Test
    fun test1_manualTradeDetectionLongAndShortWithoutFuturePlusSignal() {
        val longPos = pos(symbol = "ETHUSDT", side = ProfitPositionSide.LONG, entry = 3000.0, mark = 3030.0, sl = 2940.0)
        val shortPos = pos(symbol = "SOLUSDT", side = ProfitPositionSide.SHORT, entry = 150.0, mark = 148.0, sl = 154.0)

        val out = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(
                isConnected = true,
                hasCredentials = true,
                positions = listOf(longPos, shortPos)
            ),
            marketContextsBySymbol = mapOf(
                "ETHUSDT" to marketCtx("ETHUSDT", ProfitPositionSide.LONG, 3030.0, atr = 30.0, supports = listOf(2960.0), resistances = listOf(3120.0, 3220.0)),
                "SOLUSDT" to marketCtx("SOLUSDT", ProfitPositionSide.SHORT, 148.0, atr = 2.0, supports = listOf(140.0, 134.0), resistances = listOf(153.0))
            ),
            knownSignalRefs = emptyList()
        )

        assertEquals(2, out.updatedSnapshot.activePositions.size)
        assertTrue(out.updatedSnapshot.activePositions.all { it.originKind == PositionOriginKind.MANUAL_EXCHANGE })
        assertTrue(out.updatedSnapshot.activePositions.all { it.targets.size == 3 })
    }

    @Test
    fun test2_autoTradeDetectionMatchedWithoutMutatingSignals() {
        val longPos = pos(symbol = "BTCUSDT", side = ProfitPositionSide.LONG, entry = 50_000.0, mark = 50_200.0)
        val out = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(longPos)),
            marketContextsBySymbol = mapOf("BTCUSDT" to marketCtx("BTCUSDT", ProfitPositionSide.LONG, 50_200.0)),
            knownSignalRefs = listOf(Triple("BTCUSDT", ProfitPositionSide.LONG, "sig_123"))
        )

        val tracked = out.updatedSnapshot.activePositions.single()
        assertEquals(PositionOriginKind.FUTUREPLUS_AUTO_MATCHED, tracked.originKind)
        assertEquals("sig_123", tracked.matchedSignalId)
    }

    @Test
    fun test3_hedgeModeSimultaneousLongAndShortOnSameSymbol() {
        val hedgeLong = pos(symbol = "BTCUSDT", side = ProfitPositionSide.LONG, positionIdx = 1, entry = 50_000.0, mark = 50_300.0, sl = 49_200.0)
        val hedgeShort = pos(symbol = "BTCUSDT", side = ProfitPositionSide.SHORT, positionIdx = 2, entry = 50_800.0, mark = 50_300.0, sl = 51_400.0)

        val out = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(hedgeLong, hedgeShort)),
            marketContextsBySymbol = mapOf("BTCUSDT" to marketCtx("BTCUSDT", ProfitPositionSide.LONG, 50_300.0))
        )

        assertEquals(2, out.updatedSnapshot.activePositions.size)
        assertNotEquals(
            out.updatedSnapshot.activePositions[0].positionKey,
            out.updatedSnapshot.activePositions[1].positionKey
        )
    }

    @Test
    fun test4_unfavorableDrawdownNearStopLossTriggersHoldWithCaution() {
        val initial = pos(entry = 50_000.0, mark = 50_000.0, sl = 49_200.0)
        val first = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(initial)),
            marketContextsBySymbol = mapOf("BTCUSDT" to marketCtx(price = 50_000.0))
        )

        val nearSl = initial.copy(markPrice = 49_300.0, lastPrice = 49_300.0, unrealisedPnlUsd = -700.0)
        val second = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = first.updatedSnapshot,
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(nearSl)),
            marketContextsBySymbol = mapOf("BTCUSDT" to marketCtx(price = 49_300.0, supports = listOf(49_100.0), revScore = 25))
        )

        val state = second.updatedSnapshot.activePositions.single()
        assertEquals(ProfitLifecycleState.STOP_LOSS_APPROACHING, state.lifecycleState)
        assertEquals(ProfitExitAction.HOLD_WITH_CAUTION, state.exitDecision.primaryAction)
    }

    @Test
    fun test5_approachingTp1TriggersPreparePartialProfit() {
        val entry = pos(entry = 50_000.0, mark = 51_550.0, sl = 48_500.0)
        val out = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(entry)),
            marketContextsBySymbol = mapOf(
                "BTCUSDT" to marketCtx(
                    price = 51_550.0,
                    resistances = listOf(51_800.0, 53_500.0, 55_200.0),
                    supports = listOf(50_800.0, 49_500.0)
                )
            ),
            breakEvenTriggerR = 3.0 // isolate approaching-TP1 behavior
        )
        val state = out.updatedSnapshot.activePositions.single()
        assertEquals(TargetExecutionStatus.APPROACHING, state.targets.first().status)
        assertEquals(ProfitExitAction.PREPARE_PARTIAL_PROFIT, state.exitDecision.primaryAction)
    }

    @Test
    fun test6_strongTrendContinuationHoldsInsteadOfPrematureExit() {
        val entry = pos(entry = 50_000.0, mark = 50_400.0, sl = 49_200.0)
        val out = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(entry)),
            marketContextsBySymbol = mapOf(
                "BTCUSDT" to marketCtx(
                    price = 50_400.0,
                    adx = 34.0,
                    revScore = 10,
                    stage = TrendLifecycleStage.EARLY_TREND
                )
            )
        )
        val state = out.updatedSnapshot.activePositions.single()
        assertEquals(ProfitExitAction.HOLD, state.exitDecision.primaryAction)
    }

    @Test
    fun test7_normalPullbackHoldsWhileEarlyReversalWarns() {
        val p = pos(entry = 50_000.0, mark = 50_300.0, sl = 49_200.0)
        val pullbackOut = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(p)),
            marketContextsBySymbol = mapOf("BTCUSDT" to marketCtx(price = 50_300.0, revScore = 18))
        )
        assertEquals(
            ReversalExitTier.NORMAL_PULLBACK,
            pullbackOut.updatedSnapshot.activePositions.single().reversalAssessment?.tier
        )
        assertEquals(
            ProfitExitAction.HOLD,
            pullbackOut.updatedSnapshot.activePositions.single().exitDecision.primaryAction
        )

        val earlyRevOut = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = pullbackOut.updatedSnapshot,
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(p)),
            marketContextsBySymbol = mapOf(
                "BTCUSDT" to marketCtx(
                    price = 50_300.0,
                    revScore = 62,
                    revLifecycle = ReversalLifecycleState.EARLY_WARNING
                )
            )
        )
        val warnState = earlyRevOut.updatedSnapshot.activePositions.single()
        assertEquals(ReversalExitTier.EARLY_REVERSAL_WARNING, warnState.reversalAssessment?.tier)
        assertEquals(ProfitExitAction.REVERSAL_WARNING, warnState.exitDecision.primaryAction)
    }

    @Test
    fun test8_confirmedStrongReversalRecommendsExit() {
        val p = pos(entry = 50_000.0, mark = 50_200.0, sl = 49_200.0)
        val out = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(p)),
            marketContextsBySymbol = mapOf(
                "BTCUSDT" to marketCtx(
                    price = 50_200.0,
                    revScore = 84,
                    revConfirmed = true,
                    revLifecycle = ReversalLifecycleState.REVERSAL_CONFIRMED
                )
            )
        )
        val state = out.updatedSnapshot.activePositions.single()
        assertEquals(ReversalExitTier.REVERSAL_CONFIRMED, state.reversalAssessment?.tier)
        assertEquals(ProfitExitAction.EXIT_RECOMMENDED, state.exitDecision.primaryAction)
    }

    @Test
    fun test9_feeAwareBreakEvenStrictlyExceedsRawEntryForLongAndBelowForShort() {
        val longPos = pos(side = ProfitPositionSide.LONG, entry = 50_000.0, mark = 51_200.0, sl = 49_000.0)
        val longMetrics = ProfitCalculationEngine.calculate(
            side = ProfitPositionSide.LONG,
            currentQuantity = 1.0,
            initialQuantity = 1.0,
            weightedEntryPrice = 50_000.0,
            referencePrice = 51_200.0,
            leverage = 10.0,
            initialRiskPerUnit = 1_000.0,
            accumulatedRealizedPnlUsd = 0.0,
            openedAtMillis = 1_000L,
            nowMillis = 1_000L + 9L * 3600_000L
        )
        val beLong = BreakEvenGuidanceEngine.evaluate(
            position = longPos,
            metrics = longMetrics,
            takerFeeRatePct = 0.055,
            slippagePct = 0.03,
            fundingRatePer8hPct = 0.01,
            elapsedFundingIntervals = 1
        )
        assertTrue(beLong.netBreakEvenPrice > longPos.avgEntryPrice)
        assertTrue(beLong.isTriggered)

        val shortPos = pos(side = ProfitPositionSide.SHORT, entry = 50_000.0, mark = 48_800.0, sl = 51_000.0)
        val beShort = BreakEvenGuidanceEngine.evaluate(
            position = shortPos,
            metrics = longMetrics.copy(side = ProfitPositionSide.SHORT),
            takerFeeRatePct = 0.055,
            slippagePct = 0.03,
            fundingRatePer8hPct = 0.01,
            elapsedFundingIntervals = 1
        )
        assertTrue(beShort.netBreakEvenPrice < shortPos.avgEntryPrice)
        assertTrue(beShort.isTriggered)
    }

    @Test
    fun test10_monotonicTrailingStopNeverLoosensAndSeparatesExchangeVsSuggestedSl() {
        val longPos = pos(side = ProfitPositionSide.LONG, entry = 50_000.0, mark = 52_500.0, sl = 49_500.0)
        val ctx = marketCtx(price = 52_500.0, atr = 400.0, supports = listOf(51_600.0))
        val metrics = ProfitCalculationEngine.calculate(
            side = ProfitPositionSide.LONG,
            currentQuantity = 1.0,
            initialQuantity = 1.0,
            weightedEntryPrice = 50_000.0,
            referencePrice = 52_500.0,
            leverage = 10.0,
            initialRiskPerUnit = 1_000.0,
            accumulatedRealizedPnlUsd = 0.0,
            openedAtMillis = 1_000L,
            nowMillis = 2_000L
        )
        val be = BreakEvenGuidanceEngine.evaluate(longPos, metrics, 0.055, 0.03, 0.01, 0)
        val struct = StructuralProfitProtectionEngine.assess(longPos, ctx)

        val tightened = AdaptiveTrailingStopAdvisor.evaluate(
            position = longPos,
            context = ctx,
            metrics = metrics,
            breakEvenAdvice = be,
            structuralProtection = struct,
            lastSuggestedSl = 51_500.0,
            peakFavorablePrice = 52_800.0
        )
        assertEquals(49_500.0, tightened.currentExchangeSl!!, 1e-6)
        assertEquals(51_500.0, tightened.lastSuggestedSl!!, 1e-6)
        assertTrue((tightened.newSuggestedSl ?: 0.0) >= 51_500.0)
        assertNotNull(tightened.slRiskWarning) // Exchange SL is looser than AI protected level
        assertTrue(tightened.monotonicPreserved)

        // Ensure even if price dips & ATR suggests lower stop, LONG newSuggestedSl never drops below priorSuggestedSl
        val pullCtx = marketCtx(price = 51_800.0, atr = 800.0, supports = listOf(50_200.0))
        val afterDip = AdaptiveTrailingStopAdvisor.evaluate(
            position = longPos.copy(markPrice = 51_800.0, lastPrice = 51_800.0),
            context = pullCtx,
            metrics = metrics,
            breakEvenAdvice = be,
            structuralProtection = StructuralProfitProtectionEngine.assess(longPos, pullCtx),
            lastSuggestedSl = 51_600.0,
            peakFavorablePrice = 52_800.0
        )
        assertTrue((afterDip.newSuggestedSl ?: 0.0) >= 51_600.0)
    }

    @Test
    fun test11_partialCloseConfirmedOnlyWhenBybitQuantityDrops() {
        val p1 = pos(size = 1.0, entry = 50_000.0, mark = 52_000.0, sl = 49_000.0)
        // Price reached TP1, but Bybit size is STILL 1.0 -> must NOT be PARTIALLY_BOOKED_CONFIRMED
        val cycle1 = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(p1)),
            marketContextsBySymbol = mapOf(
                "BTCUSDT" to marketCtx(price = 52_000.0, resistances = listOf(51_500.0, 53_500.0, 55_500.0))
            )
        )
        val tp1BeforeDrop = cycle1.updatedSnapshot.activePositions.single().targets.first()
        assertEquals(TargetExecutionStatus.REACHED_UNCONFIRMED, tp1BeforeDrop.status)
        assertEquals(0.0, cycle1.updatedSnapshot.activePositions.single().executedPartialQtyTotal, 1e-9)

        // Now Bybit reduces qty to 0.6 -> TP1 becomes PARTIALLY_BOOKED_CONFIRMED & realized PnL updates
        val p2 = p1.copy(size = 0.6, updatedTimeMillis = 1_700_000_060_000L)
        val cycle2 = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = cycle1.updatedSnapshot,
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(p2)),
            marketContextsBySymbol = mapOf(
                "BTCUSDT" to marketCtx(price = 52_000.0, resistances = listOf(51_500.0, 53_500.0, 55_500.0))
            )
        )
        val afterDrop = cycle2.updatedSnapshot.activePositions.single()
        assertEquals(0.4, afterDrop.executedPartialQtyTotal, 1e-6)
        assertTrue(afterDrop.accumulatedRealizedPnlUsd > 0.0)
        assertEquals(TargetExecutionStatus.PARTIALLY_BOOKED_CONFIRMED, afterDrop.targets.first().status)
    }

    @Test
    fun test12_positionAddedOnExchangeUpdatesWeightedAvgEntrySafely() {
        val p1 = pos(size = 1.0, entry = 50_000.0, mark = 51_500.0, sl = 49_200.0)
        val c1 = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(p1)),
            marketContextsBySymbol = mapOf("BTCUSDT" to marketCtx(price = 51_500.0))
        )

        val pAdded = p1.copy(size = 2.0, avgEntryPrice = 50_750.0, markPrice = 51_600.0, updatedTimeMillis = 1_700_000_050_000L)
        val c2 = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = c1.updatedSnapshot,
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(pAdded)),
            marketContextsBySymbol = mapOf("BTCUSDT" to marketCtx(price = 51_600.0))
        )
        val updated = c2.updatedSnapshot.activePositions.single()
        assertEquals(2.0, updated.initialQuantity, 1e-6)
        assertEquals(50_750.0, updated.metrics.weightedEntryPrice, 1e-6)
        assertEquals(c1.updatedSnapshot.activePositions.single().lifecycleId, updated.lifecycleId)
    }

    @Test
    fun test13_manualSlTpChangedOnExchangeReflectedImmediately() {
        val p1 = pos(entry = 50_000.0, mark = 50_800.0, sl = 49_000.0, tp = 52_000.0)
        val c1 = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(p1)),
            marketContextsBySymbol = mapOf("BTCUSDT" to marketCtx(price = 50_800.0))
        )

        val pModified = p1.copy(exchangeStopLoss = 50_100.0, exchangeTakeProfit = 53_500.0, updatedTimeMillis = 1_700_000_090_000L)
        val c2 = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = c1.updatedSnapshot,
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(pModified)),
            marketContextsBySymbol = mapOf("BTCUSDT" to marketCtx(price = 50_800.0))
        )
        val updated = c2.updatedSnapshot.activePositions.single()
        assertEquals(50_100.0, updated.trailingStopAdvice?.currentExchangeSl!!, 1e-6)
        assertTrue(updated.guidanceHistory.any { it.reason.contains("Exchange SL updated") })
    }

    @Test
    fun test14_positionClosedOnExchangeMarksClosedAndSuppressesFurtherAlerts() {
        val p1 = pos(entry = 50_000.0, mark = 51_000.0, sl = 49_000.0)
        val c1 = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(p1)),
            marketContextsBySymbol = mapOf("BTCUSDT" to marketCtx(price = 51_000.0))
        )

        val c2 = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = c1.updatedSnapshot,
            syncResult = ExchangePositionSyncResult(
                isConnected = true,
                hasCredentials = true,
                positions = emptyList(),
                closedPnlRecords = listOf(
                    ExchangeClosedPnlRecord(
                        symbol = "BTCUSDT",
                        side = ProfitPositionSide.LONG,
                        qty = 1.0,
                        avgEntryPrice = 50_000.0,
                        avgExitPrice = 51_500.0,
                        closedPnlUsd = 1_445.0,
                        updatedTimeMillis = 1_700_000_200_000L
                    )
                )
            ),
            marketContextsBySymbol = emptyMap(),
            nowMillis = 1_700_000_200_000L
        )

        assertTrue(c2.updatedSnapshot.activePositions.isEmpty())
        assertEquals(1, c2.updatedSnapshot.closedPositions.size)
        val closed = c2.updatedSnapshot.closedPositions.single()
        assertEquals(ProfitLifecycleState.POSITION_CLOSED, closed.lifecycleState)
        assertEquals(1_445.0, closed.accumulatedRealizedPnlUsd, 1e-6)
        assertTrue(c2.newlyEmittedNotifications.any { it.alertType.name == "POSITION_CLOSED" })

        // Re-evaluating later does not re-emit alerts for already-closed position
        val c3 = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = c2.updatedSnapshot,
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = emptyList()),
            marketContextsBySymbol = emptyMap()
        )
        assertTrue(c3.newlyEmittedNotifications.isEmpty())
    }

    @Test
    fun test15_offlineDisconnectOrStaleCandlesDegradesWithoutFakeClosedOrFakeTargets() {
        val p1 = pos(entry = 50_000.0, mark = 50_400.0, sl = 49_200.0)
        val c1 = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(p1)),
            marketContextsBySymbol = mapOf("BTCUSDT" to marketCtx(price = 50_400.0))
        )

        // Exchange disconnect must NOT close active position
        val disconnected = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = c1.updatedSnapshot,
            syncResult = ExchangePositionSyncResult(
                isConnected = false,
                hasCredentials = true,
                errorMessage = "Network timeout"
            ),
            marketContextsBySymbol = emptyMap()
        )
        assertEquals(1, disconnected.updatedSnapshot.activePositions.size)
        assertFalse(disconnected.updatedSnapshot.activePositions.single().isExchangeConnected)
        assertEquals("Network timeout", disconnected.updatedSnapshot.lastExchangeError)

        // Connected exchange but missing/stale market candles -> NO_GUIDANCE_DATA_UNAVAILABLE
        val missingCandles = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(p1)),
            marketContextsBySymbol = mapOf(
                "BTCUSDT" to marketCtx(price = 50_400.0, reliable = false, issue = "Candle feed stale")
            )
        )
        val unavail = missingCandles.updatedSnapshot.activePositions.single()
        assertEquals(ProfitLifecycleState.DATA_UNAVAILABLE, unavail.lifecycleState)
        assertEquals(ProfitExitAction.NO_GUIDANCE_DATA_UNAVAILABLE, unavail.exitDecision.primaryAction)
        assertTrue(unavail.targets.isEmpty())
    }

    @Test
    fun composeUiRendersProfitManagementSectionCardsAndControls() {
        val p1 = pos(symbol = "ETHUSDT", entry = 3_000.0, mark = 3_080.0, sl = 2_920.0)
        val evaluated = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(p1)),
            marketContextsBySymbol = mapOf(
                "ETHUSDT" to marketCtx("ETHUSDT", ProfitPositionSide.LONG, 3_080.0, atr = 30.0, supports = listOf(2_960.0), resistances = listOf(3_150.0, 3_250.0, 3_350.0))
            )
        )
        var refreshed = false

        composeRule.setContent {
            FuturesPulseTheme {
                ProfitManagementSection(
                    activePositions = evaluated.updatedSnapshot.activePositions,
                    closedPositions = emptyList(),
                    alertPreferences = evaluated.updatedSnapshot.alertPreferences,
                    isRefreshing = false,
                    lastSyncMillis = 1_700_000_000_000L,
                    errorMessage = null,
                    hasExchangeCredentials = true,
                    onRefreshClick = { refreshed = true },
                    onToggleAlerts = {},
                    onOpenSymbolChart = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("profit_management_section").assertIsDisplayed()
        composeRule.onNodeWithTag("profit_guidance_card_ETHUSDT_0").assertIsDisplayed()
        composeRule.onNodeWithTag("profit_guidance_action_banner_ETHUSDT").assertIsDisplayed()
        composeRule.onNodeWithTag("profit_guidance_refresh_button").performClick()
        assertTrue(refreshed)
    }
}
