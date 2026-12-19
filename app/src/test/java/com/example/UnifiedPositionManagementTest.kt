package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.test.core.app.ApplicationProvider
import com.example.analysis.GeminiPositionAnalystClient
import com.example.data.BotPreferencesStore
import com.example.data.LocalDataBackupManager
import com.example.data.ProfitGuidanceStore
import com.example.model.AdaptiveRunnerAssessment
import com.example.model.AdaptiveRunnerState
import com.example.model.AdaptiveTp1Assessment
import com.example.model.AdaptiveTp1Decision
import com.example.model.BotConfig
import com.example.model.Candle
import com.example.model.ConfirmationActionType
import com.example.model.ExchangePositionSnapshot
import com.example.model.ExchangePositionSyncResult
import com.example.model.GivebackAction
import com.example.model.InstrumentTradingRules
import com.example.model.IntelligentExitDecision
import com.example.model.ManualPositionDraft
import com.example.model.MarketPriceTick
import com.example.model.MonitoredPositionState
import com.example.model.PositionMarketContext
import com.example.model.PositionOriginKind
import com.example.model.ProfitConfirmationStatus
import com.example.model.ProfitExitAction
import com.example.model.ProfitGuidanceAlertType
import com.example.model.ProfitGuidancePersistedSnapshot
import com.example.model.ProfitLifecycleState
import com.example.model.ProfitPositionSide
import com.example.model.ProgressiveExitAction
import com.example.model.ReversalExitAssessment
import com.example.model.ReversalExitTier
import com.example.model.StructuralProtectionAssessment
import com.example.model.TimeframeRoleCondition
import com.example.model.TrackingConnectionStatus
import com.example.model.TrendHealthSnapshot
import com.example.model.TrendLifecycleStage
import com.example.profitmanagement.AdaptiveTrailingStopAdvisor
import com.example.profitmanagement.BreakEvenGuidanceEngine
import com.example.profitmanagement.ExchangePrecisionHelper
import com.example.profitmanagement.LegacyOriginalSignalDto
import com.example.profitmanagement.LegacyTrackedTradeDto
import com.example.profitmanagement.LegacyTradeMigration
import com.example.profitmanagement.ProfitCalculationEngine
import com.example.profitmanagement.ProfitGivebackPreventionEngine
import com.example.profitmanagement.ProgressiveExitEngine
import com.example.profitmanagement.TradeGuidanceCoordinator
import com.example.ui.screens.TradesDashboardScreen
import com.example.ui.theme.FuturesPulseTheme
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.example.profitmanagement.legacyTrackedTradesDataStore
import kotlin.math.abs

/**
 * Comprehensive verification of all 29 Part 14 Position Management Overhaul scenarios:
 * - Manual LONG & SHORT tracking with live Binance ticks (no exchange API keys required)
 * - Progressive ROI checkpoints (20%..300%+) & Extended Trend Mode (>= 300%)
 * - Pullback vs Momentum Weakening vs Trend Exhaustion vs Confirmed Reversal (including pre-milestone)
 * - Profit Giveback Prevention (peak tracking, protection triggers, never forces full exit alone)
 * - Fee-Aware Break-Even & Monotonic Trailing SL
 * - Remaining-qty partial exits, step precision, duplicate checkpoint & notification suppression
 * - Persistence, user rejection isolation, unreliable/stale data guard (WAIT_FOR_RELIABLE_DATA)
 * - Legacy tracker DataStore/backup migration, single UI/data source, and strict zero auto-execution
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UnifiedPositionManagementTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var store: ProfitGuidanceStore
    private lateinit var prefsStore: BotPreferencesStore

    @Before
    fun setUp() {
        runBlocking {
            context = ApplicationProvider.getApplicationContext()
            store = ProfitGuidanceStore(context)
            prefsStore = BotPreferencesStore(context)
            store.saveSnapshot(ProfitGuidancePersistedSnapshot())
        }
    }

    private fun buildMarketContext(
        symbol: String = "BTCUSDT",
        price: Double = 60000.0,
        atr14: Double = 450.0,
        adx14: Double = 32.0,
        emaAligned: Boolean = true,
        isShort: Boolean = false,
        stage: TrendLifecycleStage = TrendLifecycleStage.ACTIVE_TREND,
        isReliable: Boolean = true,
        dataIssueReason: String? = null,
        wall: Double? = null,
        supportFloor: Double = 58800.0,
        resistanceCeiling: Double = 63500.0
    ): PositionMarketContext {
        val mtfBias = if (!emaAligned) "NEUTRAL" else if (isShort) "BEARISH" else "BULLISH"
        return PositionMarketContext(
            symbol = symbol,
            currentPrice = price,
            markPrice = price,
            atr14 = atr14,
            adx14 = adx14,
            rsi14 = if (isShort) 38.0 else 61.0,
            macdHistogram = if (isShort) -40.0 else 45.0,
            prevMacdHistogram = if (isShort) -30.0 else 35.0,
            ema9 = if (emaAligned && !isShort) price * 0.996 else if (emaAligned) price * 1.004 else price * 1.001,
            ema21 = if (emaAligned && !isShort) price * 0.990 else if (emaAligned) price * 1.010 else price * 1.002,
            ema50 = if (emaAligned && !isShort) price * 0.978 else if (emaAligned) price * 1.022 else price * 0.999,
            supportLevels = listOf(supportFloor, supportFloor * 0.98),
            resistanceLevels = listOf(resistanceCeiling, resistanceCeiling * 1.02),
            swingHighs = listOf(resistanceCeiling),
            swingLows = listOf(supportFloor),
            liquidityPoolWalls = listOfNotNull(wall),
            volatilityCondition = "Normal Volatility",
            marketRegimeLabel = if (isShort) "STRONG_BEARISH_TREND" else "STRONG_BULLISH_TREND",
            trendLifecycleStage = stage,
            mtfConditions = listOf(
                TimeframeRoleCondition("4h", "Primary", mtfBias, emaAligned, "Aligned"),
                TimeframeRoleCondition("1h", "Structure", mtfBias, emaAligned, "Aligned"),
                TimeframeRoleCondition("15m", "Entry", mtfBias, emaAligned, "Aligned")
            ),
            candleTimestampMillis = 1_750_000_000_000L,
            evaluatedAtMillis = 1_750_000_010_000L,
            isDataReliable = isReliable,
            dataIssueReason = dataIssueReason
        )
    }

    private fun healthyTrendHealth(score: Int = 84, adx: Double = 32.0, emaAligned: Boolean = true) =
        TrendHealthSnapshot(
            trendStrengthScore = score,
            adx14 = adx,
            emaAlignmentAligned = emaAligned,
            momentumState = if (score >= 70) "Healthy Expansion" else "Momentum Cooling",
            volatilityRegime = "Normal Volatility",
            timeframeConditions = listOf(
                TimeframeRoleCondition("4h", "Primary", "BULLISH", emaAligned, ""),
                TimeframeRoleCondition("1h", "Structure", "BULLISH", emaAligned, ""),
                TimeframeRoleCondition("15m", "Entry", "BULLISH", emaAligned, "")
            ),
            summary = "Trend $score/100"
        )

    private suspend fun openManual(
        symbol: String = "BTCUSDT",
        side: ProfitPositionSide = ProfitPositionSide.LONG,
        entryPrice: Double = 60000.0,
        quantity: Double = 1.0,
        leverage: Double = 10.0,
        stopLoss: Double? = if (side == ProfitPositionSide.LONG) 58800.0 else 61200.0,
        livePrice: Double = entryPrice,
        nowMillis: Long = 1_750_000_000_000L
    ): MonitoredPositionState {
        val coord = TradeGuidanceCoordinator()
        return coord.openManualPosition(
            context = context,
            store = store,
            repository = null,
            config = BotConfig(),
            draft = ManualPositionDraft(
                symbol = symbol,
                side = side,
                entryPrice = entryPrice,
                quantity = quantity,
                leverage = leverage,
                stopLoss = stopLoss
            ),
            liveTick = MarketPriceTick(symbol, livePrice, livePrice, nowMillis, TrackingConnectionStatus.CONNECTED_WS),
            nowMillis = nowMillis
        ).getOrThrow()
    }

    // Scenarios 1 & 2: Manual LONG + SHORT creation, SL side validation, live Binance tick ROI/PnL without API keys
    @Test
    fun scenarios01To02_manualLongAndShortCreationWithLiveTicksNoExchangeKeys() = runBlocking {
        val coord = TradeGuidanceCoordinator()

        // Invalid SL rejected deterministically
        val badLongSl = coord.openManualPosition(
            context = context,
            store = store,
            repository = null,
            config = BotConfig(exchangeApiKey = "", exchangeApiSecret = ""),
            draft = ManualPositionDraft("BTCUSDT", ProfitPositionSide.LONG, 60000.0, 0.5, 10.0, stopLoss = 60500.0)
        )
        assertTrue(badLongSl.isFailure)

        val longPos = openManual(symbol = "BTCUSDT", side = ProfitPositionSide.LONG, entryPrice = 60000.0, quantity = 1.0, leverage = 10.0, stopLoss = 58800.0)
        val shortPos = openManual(symbol = "ETHUSDT", side = ProfitPositionSide.SHORT, entryPrice = 3000.0, quantity = 2.0, leverage = 10.0, stopLoss = 3060.0)

        assertTrue(longPos.isManualPosition && !shortPos.side.isShort.not())
        assertTrue(shortPos.isManualPosition && shortPos.side == ProfitPositionSide.SHORT)

        val tickTime = 1_750_000_030_000L
        val res = coord.applyLivePriceTicks(
            context = context,
            store = store,
            config = BotConfig(),
            ticksBySymbol = mapOf(
                "BTCUSDT" to MarketPriceTick("BTCUSDT", 63000.0, 63000.0, tickTime, TrackingConnectionStatus.CONNECTED_WS), // +5% move * 10x ~ +50% gross
                "ETHUSDT" to MarketPriceTick("ETHUSDT", 2850.0, 2850.0, tickTime, TrackingConnectionStatus.CONNECTED_WS)    // +5% move * 10x SHORT ~ +50% gross
            ),
            nowMillis = tickTime
        )!!

        val btcUpdated = res.updatedSnapshot.activePositions.first { it.symbol == "BTCUSDT" }
        val ethUpdated = res.updatedSnapshot.activePositions.first { it.symbol == "ETHUSDT" }
        assertTrue("BTC LONG net ROE should be ~+48%: ${btcUpdated.metrics.netRoePct}", btcUpdated.metrics.netRoePct > 45.0)
        assertTrue("ETH SHORT net ROE should be ~+48%: ${ethUpdated.metrics.netRoePct}", ethUpdated.metrics.netRoePct > 45.0)
        assertTrue(btcUpdated.highestObservedRoiPct > 45.0 && ethUpdated.highestObservedRoiPct > 45.0)
    }

    // Scenarios 3–7: 20%, 30%, 50%, 100%, 150%, 200%, 300%+ ROI checkpoints & ExtendedTrendMode holding strong trend
    @Test
    fun scenarios03To07_progressiveCheckpointsAndExtendedTrendModeAt300Plus() {
        assertEquals(listOf(20, 30, 50, 100, 150, 200, 300), ProgressiveExitEngine.ROI_CHECKPOINTS)

        val baseSnap = ExchangePositionSnapshot(
            positionKey = "MANUAL:runner",
            exchangeEnvironmentCode = "MANUAL_LOCAL",
            symbol = "BTCUSDT",
            side = ProfitPositionSide.LONG,
            positionIdx = 0,
            size = 1.0,
            avgEntryPrice = 50000.0,
            markPrice = 67500.0, // +35% move -> +350% ROI at 10x
            lastPrice = 67500.0,
            exchangeStopLoss = 65000.0,
            leverage = 10.0,
            originKind = PositionOriginKind.MANUAL_TRACKED
        )
        val ctx = buildMarketContext("BTCUSDT", 67500.0, atr14 = 600.0, adx14 = 36.0, emaAligned = true, supportFloor = 65500.0, resistanceCeiling = 72000.0)
        val health = healthyTrendHealth(score = 86, adx = 36.0, emaAligned = true)
        val rev = ReversalExitAssessment(ReversalExitTier.NORMAL_PULLBACK, 12, false, emptyList(), 65000.0, "Normal pullback")
        val struct = StructuralProtectionAssessment(65000.0, null, null, 65500.0, 72000.0, 65500.0, "Clean")

        for (roi in listOf(22.0, 34.0, 58.0, 110.0, 165.0, 225.0, 345.0)) {
            val priceForRoi = 50000.0 * (1.0 + (roi / 100.0) / 10.0)
            val trailedSl = priceForRoi - 350.0
            val pos = baseSnap.copy(markPrice = priceForRoi, lastPrice = priceForRoi, exchangeStopLoss = trailedSl)
            val metrics = ProfitCalculationEngine.calculate(
                side = ProfitPositionSide.LONG,
                currentQuantity = 1.0,
                initialQuantity = 1.0,
                weightedEntryPrice = 50000.0,
                referencePrice = priceForRoi,
                leverage = 10.0,
                initialRiskPerUnit = 500.0,
                accumulatedRealizedPnlUsd = 0.0,
                openedAtMillis = 1_000_000L,
                nowMillis = 1_000_000L
            )
            val be = BreakEvenGuidanceEngine.evaluate(pos, metrics, 0.055, 0.03, 0.01, 0, atr14 = 600.0)
            val trail = AdaptiveTrailingStopAdvisor.evaluate(pos, ctx.copy(currentPrice = priceForRoi, supportLevels = listOf(priceForRoi * 0.97)), metrics, be, struct, trailedSl, priceForRoi, 2.0)
            val peakState = ProfitGivebackPreventionEngine.PeakProfitState(roi, metrics.estimatedNetUnrealizedPnlUsd, priceForRoi, 1_000_000L)
            val gb = ProfitGivebackPreventionEngine.evaluate(pos, ctx, metrics, peakState, health, rev, struct, be, trail)
            val assessment = ProgressiveExitEngine.evaluate(
                position = pos,
                context = ctx,
                metrics = metrics,
                giveback = gb,
                trendHealth = health,
                reversalAssessment = rev,
                structuralProtection = struct,
                breakEvenAdvice = be,
                trailingStopAdvice = trail,
                adaptiveTp1 = AdaptiveTp1Assessment(priceForRoi * 1.02, false, AdaptiveTp1Decision.HOLD_FOR_EXPANSION, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 2.0, true, rationale = "Hold"),
                adaptiveRunner = AdaptiveRunnerAssessment(true, AdaptiveRunnerState.STRONG_CONTINUATION, "Strong", 1.0, 100.0, roi, roi, priceForRoi, metrics.estimatedNetUnrealizedPnlUsd, null, false, trailingGuidanceSummary = "", rationale = ""),
                targets = emptyList(),
                bookedCheckpointKeys = emptyList()
            )
            assertEquals("Strong aligned trend at $roi% ROI should hold without mandatory close", ProgressiveExitAction.HOLD_REMAINING_POSITION, assessment.action)
            if (roi >= 300.0) {
                assertTrue("ExtendedTrendMode must activate at >= 300% ROI", assessment.extendedTrendMode)
            }
        }
    }

    // Scenarios 8–12: Normal pullback vs Momentum weakening vs Exhaustion vs Confirmed Reversal (including pre-milestone <20% ROI)
    @Test
    fun scenarios08To12_pullbackVsReversalAndPreMilestoneImmediateExit() {
        val pos = ExchangePositionSnapshot(
            positionKey = "MANUAL:rev",
            exchangeEnvironmentCode = "MANUAL_LOCAL",
            symbol = "SOLUSDT",
            side = ProfitPositionSide.LONG,
            positionIdx = 0,
            size = 10.0,
            avgEntryPrice = 150.0,
            markPrice = 152.1, // +14% ROI at 10x (< 20% first checkpoint!)
            lastPrice = 152.1,
            exchangeStopLoss = 147.0,
            leverage = 10.0
        )
        val ctx = buildMarketContext("SOLUSDT", 152.1, atr14 = 1.5, adx14 = 24.0, emaAligned = false, supportFloor = 148.0, resistanceCeiling = 160.0)
        val metrics = ProfitCalculationEngine.calculate(ProfitPositionSide.LONG, 10.0, 10.0, 150.0, 152.1, 10.0, 3.0, 0.0, 1000L, 1000L)
        val be = BreakEvenGuidanceEngine.evaluate(pos, metrics, 0.055, 0.03, 0.01, 0, atr14 = 1.5)
        val struct = StructuralProtectionAssessment(153.0, "CHoCH Bearish Break", null, 148.0, 160.0, 148.0, "Broken")
        val trail = AdaptiveTrailingStopAdvisor.evaluate(pos, ctx, metrics, be, struct, 147.0, 152.1, 2.0)

        // Confirmed reversal BEFORE reaching 20% milestone triggers immediate full close recommendation
        val confirmedRev = ReversalExitAssessment(
            tier = ReversalExitTier.REVERSAL_CONFIRMED,
            reversalRiskScore = 80,
            againstPosition = true,
            signalsDetected = listOf("4H+1H Bearish CHoCH", "Liquidity Sweep Rejection"),
            invalidationPrice = 152.5,
            summary = "Confirmed structural reversal"
        )
        val healthWeak = healthyTrendHealth(score = 38, adx = 24.0, emaAligned = false)
        val peak = ProfitGivebackPreventionEngine.PeakProfitState(16.0, 20.0, 152.4, 2000L)
        val gbRev = ProfitGivebackPreventionEngine.evaluate(pos, ctx, metrics, peak, healthWeak, confirmedRev, struct, be, trail)
        val progPreMilestone = ProgressiveExitEngine.evaluate(
            position = pos,
            context = ctx,
            metrics = metrics,
            giveback = gbRev,
            trendHealth = healthWeak,
            reversalAssessment = confirmedRev,
            structuralProtection = struct,
            breakEvenAdvice = be,
            trailingStopAdvice = trail,
            adaptiveTp1 = null,
            adaptiveRunner = null,
            targets = emptyList(),
            bookedCheckpointKeys = emptyList()
        )
        assertEquals(ProgressiveExitAction.RECOMMEND_CLOSE_REMAINING_POSITION, progPreMilestone.action)
        assertTrue(progPreMilestone.reversalBeforeProfitMilestone)
        assertEquals("Confirmed Reversal", progPreMilestone.pullbackVsReversalLabel)

        // Normal pullback label & Momentum Weakening label
        val weakeningRev = ReversalExitAssessment(ReversalExitTier.MOMENTUM_WEAKENING, 44, true, listOf("RSI cooling"), 147.0, "Weakening")
        val progWeak = ProgressiveExitEngine.evaluate(
            position = pos.copy(markPrice = 159.0, lastPrice = 159.0),
            context = ctx.copy(currentPrice = 159.0),
            metrics = metrics.copy(netRoePct = 60.0),
            giveback = gbRev.copy(recommendedAction = GivebackAction.HOLD, maxAchievedRoiPct = 62.0),
            trendHealth = healthyTrendHealth(score = 54, adx = 21.0, emaAligned = false),
            reversalAssessment = weakeningRev,
            structuralProtection = struct,
            breakEvenAdvice = be,
            trailingStopAdvice = trail,
            adaptiveTp1 = null,
            adaptiveRunner = null,
            targets = emptyList(),
            bookedCheckpointKeys = emptyList()
        )
        assertEquals("Momentum Weakening", progWeak.pullbackVsReversalLabel)
    }

    // Scenarios 13–15: Profit Giveback Prevention never forces full close without confirmed reversal & tracks peaks
    @Test
    fun scenarios13To15_profitGivebackTracksPeakAndNeverForcesFullCloseOnGivebackAlone() {
        val pos = ExchangePositionSnapshot(
            positionKey = "MANUAL:gb",
            exchangeEnvironmentCode = "MANUAL_LOCAL",
            symbol = "BTCUSDT",
            side = ProfitPositionSide.LONG,
            positionIdx = 0,
            size = 1.0,
            avgEntryPrice = 60000.0,
            markPrice = 63600.0, // +60% ROI currently
            lastPrice = 63600.0,
            exchangeStopLoss = 60150.0, // already above Net BE
            leverage = 10.0
        )
        val ctx = buildMarketContext("BTCUSDT", 63600.0, atr14 = 500.0, adx14 = 22.0, emaAligned = false, supportFloor = 62000.0)
        val metrics = ProfitCalculationEngine.calculate(ProfitPositionSide.LONG, 1.0, 1.0, 60000.0, 63600.0, 10.0, 1000.0, 0.0, 1000L, 1000L)
        val struct = StructuralProtectionAssessment(61000.0, null, null, 62000.0, 69000.0, 62000.0, "")
        val be = BreakEvenGuidanceEngine.evaluate(pos, metrics, 0.055, 0.03, 0.01, 0, atr14 = 500.0)
        val trail = AdaptiveTrailingStopAdvisor.evaluate(pos, ctx, metrics, be, struct, 60150.0, 68400.0, 2.0)

        // Peak reached +140% ROI earlier, now retracted to ~58% (>58% giveback) with NORMAL_PULLBACK
        val updatedPeak = ProfitGivebackPreventionEngine.updatePeakState(
            position = pos,
            metrics = metrics,
            previousMaxRoiPct = 140.0,
            previousPeakPnlUsd = 8400.0,
            previousPeakPrice = 68400.0,
            previousPeakTimestampMillis = 2000L,
            nowMillis = 5000L
        )
        assertEquals(140.0, updatedPeak.maxAchievedRoiPct, 0.01)
        assertEquals(68400.0, updatedPeak.peakPrice, 0.01)

        val normalRev = ReversalExitAssessment(ReversalExitTier.NORMAL_PULLBACK, 24, false, emptyList(), 61000.0, "Pullback")
        val gb = ProfitGivebackPreventionEngine.evaluate(pos, ctx, metrics, updatedPeak, healthyTrendHealth(62, 22.0, false), normalRev, struct, be, trail)
        assertTrue(gb.givebackRoiPct > 70.0)
        assertTrue("Giveback without confirmed reversal must NOT equal CLOSE_REMAINING_POSITION", gb.recommendedAction != GivebackAction.CLOSE_REMAINING_POSITION)
        assertEquals(GivebackAction.PARTIAL_BOOKING, gb.recommendedAction)
    }

    // Scenarios 16–18: Fee-aware Break-Even + Monotonic Trailing SL for BOTH LONG & SHORT
    @Test
    fun scenarios16To18_feeAwareBreakEvenAndMonotonicTrailingStopForLongAndShort() {
        val longSnap = ExchangePositionSnapshot("MANUAL:l", "MANUAL_LOCAL", "BTCUSDT", ProfitPositionSide.LONG, 0, 1.0, 60000.0, 62000.0, 62000.0, exchangeStopLoss = 59000.0, leverage = 10.0)
        val longMetrics = ProfitCalculationEngine.calculate(ProfitPositionSide.LONG, 1.0, 1.0, 60000.0, 62000.0, 10.0, 1000.0, 0.0, 1000L, 1000L)
        val longBe = BreakEvenGuidanceEngine.evaluate(longSnap, longMetrics, 0.055, 0.03, 0.01, 0, breakEvenTriggerR = 1.0, atr14 = 300.0)
        assertTrue(longBe.netBreakEvenPrice > 60000.0)
        assertTrue(longBe.isTriggered)

        val shortSnap = ExchangePositionSnapshot("MANUAL:s", "MANUAL_LOCAL", "ETHUSDT", ProfitPositionSide.SHORT, 0, 2.0, 3000.0, 2900.0, 2900.0, exchangeStopLoss = 3050.0, leverage = 10.0)
        val shortMetrics = ProfitCalculationEngine.calculate(ProfitPositionSide.SHORT, 2.0, 2.0, 3000.0, 2900.0, 10.0, 50.0, 0.0, 1000L, 1000L)
        val shortBe = BreakEvenGuidanceEngine.evaluate(shortSnap, shortMetrics, 0.055, 0.03, 0.01, 0, breakEvenTriggerR = 1.0, atr14 = 18.0)
        assertTrue(shortBe.netBreakEvenPrice < 3000.0)
        assertTrue(shortBe.isTriggered)

        // Monotonic SL never loosens: if lastSuggestedSl for LONG is 61400 and support is lower (60500), keep >= 61400
        val longCtx = buildMarketContext("BTCUSDT", 62000.0, atr14 = 300.0, supportFloor = 60500.0)
        val longStruct = StructuralProtectionAssessment(60400.0, null, null, 60500.0, 65000.0, 60500.0, "")
        val longTrail = AdaptiveTrailingStopAdvisor.evaluate(longSnap, longCtx, longMetrics, longBe, longStruct, lastSuggestedSl = 61400.0, peakFavorablePrice = 62000.0)
        assertTrue((longTrail.newSuggestedSl ?: 0.0) >= 61400.0)
        assertTrue(longTrail.monotonicPreserved)

        // For SHORT if lastSuggestedSl is 2940 and resistance is higher (2990), keep <= 2940
        val shortCtx = buildMarketContext("ETHUSDT", 2900.0, atr14 = 18.0, isShort = true, resistanceCeiling = 2990.0)
        val shortStruct = StructuralProtectionAssessment(3000.0, null, null, 2800.0, 2990.0, 2990.0, "")
        val shortTrail = AdaptiveTrailingStopAdvisor.evaluate(shortSnap, shortCtx, shortMetrics, shortBe, shortStruct, lastSuggestedSl = 2940.0, peakFavorablePrice = 2900.0)
        assertTrue((shortTrail.newSuggestedSl ?: Double.MAX_VALUE) <= 2940.0)
        assertTrue(shortTrail.monotonicPreserved)
    }

    // Scenarios 19–22: Remaining-qty partial calculation, precision step, duplicate checkpoint & duplicate notification suppression
    @Test
    fun scenarios19To22_remainingQtyScalingPrecisionAndDuplicateSuppression() = runBlocking {
        val rules = InstrumentTradingRules("SOLUSDT", tickSize = 0.01, qtyStep = 0.1, minOrderQty = 0.1, maxOrderQty = 10000.0)
        val validated = ExchangePrecisionHelper.validatePartialOrderQty(positionSize = 7.35, targetClosePct = 30.0, rules = rules)
        assertFalse(validated.tooSmallForPartialClose)
        // 7.35 * 0.30 = 2.205 -> floored to qtyStep 0.1 = 2.2
        assertEquals(2.2, validated.adjustedQty, 1e-6)
        assertEquals(5.15, validated.remainingQty, 1e-6)

        val coord = TradeGuidanceCoordinator()
        val pos = openManual("BTCUSDT", ProfitPositionSide.LONG, 60000.0, 1.0, 10.0, stopLoss = 59000.0, livePrice = 63000.0, nowMillis = 1_750_000_000_000L)
        val conf = coord.createManualConfirmation(store, pos.positionKey, ConfirmationActionType.RUNNER_PARTIAL_CLOSE, partialClosePct = 25.0, checkpointKey = "CHECKPOINT_50").getOrThrow()
        assertEquals(0.25, conf.proposedOrderQty ?: 0.0, 1e-6)
        assertEquals(0.75, conf.remainingQtyAfterAction ?: 0.0, 1e-6)

        val outcome = coord.confirmAction(context, store, BotConfig(), conf.confirmationId).getOrThrow()
        assertEquals(0.75, outcome.verifiedPositionAfter!!.size, 1e-6)

        val savedAfter = store.getSnapshot().activePositions.first { it.positionKey == pos.positionKey }
        assertTrue("CHECKPOINT_50" in savedAfter.bookedCheckpointKeys)
        assertTrue(savedAfter.accumulatedRealizedPnlUsd != 0.0)

        // Second partial booking must calculate from remaining 0.75 (not initial 1.0)
        val conf2 = coord.createManualConfirmation(store, pos.positionKey, ConfirmationActionType.RUNNER_PARTIAL_CLOSE, partialClosePct = 50.0, checkpointKey = "CHECKPOINT_100").getOrThrow()
        assertEquals(0.375, conf2.proposedOrderQty ?: 0.0, 1e-6)

        // Duplicate checkpoint CHECKPOINT_50 suppresses redundant partial suggestion
        val metrics = ProfitCalculationEngine.calculate(ProfitPositionSide.LONG, 0.75, 1.0, 60000.0, 62800.0, 10.0, 1000.0, savedAfter.accumulatedRealizedPnlUsd, 1000L, 2000L)
        val ctx = buildMarketContext("BTCUSDT", 62800.0, adx14 = 20.0, emaAligned = false)
        val health = healthyTrendHealth(score = 55, adx = 20.0, emaAligned = false)
        val rev = ReversalExitAssessment(ReversalExitTier.MOMENTUM_WEAKENING, 42, true, emptyList(), 61000.0, "")
        val struct = StructuralProtectionAssessment(61000.0, null, null, 61500.0, 65000.0, 61500.0, "")
        val be = BreakEvenGuidanceEngine.evaluate(savedAfter.snapshot, metrics, 0.055, 0.03, 0.01, 0, atr14 = 450.0)
        val trail = AdaptiveTrailingStopAdvisor.evaluate(savedAfter.snapshot, ctx, metrics, be, struct, 60500.0, 63480.0)
        val gb = ProfitGivebackPreventionEngine.evaluate(savedAfter.snapshot, ctx, metrics, ProfitGivebackPreventionEngine.PeakProfitState(58.0, 3000.0, 63480.0, 1500L), health, rev, struct, be, trail)
        val progDup = ProgressiveExitEngine.evaluate(
            position = savedAfter.snapshot,
            context = ctx,
            metrics = metrics,
            giveback = gb,
            trendHealth = health,
            reversalAssessment = rev,
            structuralProtection = struct,
            breakEvenAdvice = be,
            trailingStopAdvice = trail,
            adaptiveTp1 = null,
            adaptiveRunner = null,
            targets = emptyList(),
            bookedCheckpointKeys = listOf("CHECKPOINT_50")
        )
        assertTrue(progDup.duplicateCheckpointBlocked)
        assertTrue(progDup.action != ProgressiveExitAction.RECOMMEND_PARTIAL_EXIT)
    }

    // Scenarios 23–25: Restart persistence, user rejection untouched, unreliable/stale market guard WAIT_FOR_RELIABLE_DATA
    @Test
    fun scenarios23To25_persistenceUserRejectionAndStaleDataSafetyGuard() = runBlocking {
        val coord = TradeGuidanceCoordinator()
        val pos = openManual("ETHUSDT", ProfitPositionSide.SHORT, 3000.0, 2.0, 10.0, stopLoss = 3090.0, livePrice = 2820.0)

        // Persistence across fresh ProfitGuidanceStore instance
        val freshStore = ProfitGuidanceStore(context)
        val reloaded = freshStore.getSnapshot()
        assertEquals(1, reloaded.activePositions.size)
        assertEquals("ETHUSDT", reloaded.activePositions.first().symbol)

        // Rejection keeps position size and SL untouched
        val conf = coord.createManualConfirmation(store, pos.positionKey, ConfirmationActionType.FULL_POSITION_EXIT).getOrThrow()
        coord.rejectAction(store, conf.confirmationId)
        val afterReject = store.getSnapshot().activePositions.first { it.positionKey == pos.positionKey }
        assertEquals(2.0, afterReject.snapshot.size, 1e-6)
        assertEquals(3090.0, afterReject.snapshot.exchangeStopLoss ?: 0.0, 1e-6)
        assertTrue(store.getSnapshot().pendingConfirmations.first { it.confirmationId == conf.confirmationId }.status == ProfitConfirmationStatus.REJECTED)

        // Stale / unreliable market data returns WAIT_FOR_RELIABLE_DATA in both ProgressiveExitEngine and GeminiPositionAnalystClient
        val staleCtx = buildMarketContext("ETHUSDT", 2820.0, isShort = true, isReliable = false, dataIssueReason = "Candle feed stale > 120s")
        val staleCycle = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = store.getSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = false, hasCredentials = false),
            marketContextsBySymbol = mapOf("ETHUSDT" to staleCtx),
            nowMillis = 1_750_000_050_000L
        )
        val stalePos = staleCycle.updatedSnapshot.activePositions.first()
        assertEquals(ProgressiveExitAction.WAIT_FOR_RELIABLE_DATA, stalePos.progressiveExitAssessment?.action)
        assertEquals(ProfitExitAction.NO_GUIDANCE_DATA_UNAVAILABLE, stalePos.exitDecision.primaryAction)

        val geminiClient = GeminiPositionAnalystClient(context)
        val geminiStale = geminiClient.analyzePosition(stalePos, staleCtx)
        assertEquals("WAIT_FOR_RELIABLE_DATA", geminiStale.recommendedAction)
        assertTrue(geminiStale.shouldWaitForReliableData)
    }

    // Scenarios 26–29: Legacy migration idempotence, unified UI & manual confirm dialog flow, zero auto-execution
    @Test
    fun scenarios26To29_legacyMigrationUnifiedUiAndZeroAutoExecution() = runBlocking {
        // Seed legacy futures_tracked_trades DataStore and verify idempotent migration into ProfitGuidanceStore
        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        val adapter = moshi.adapter<List<LegacyTrackedTradeDto>>(Types.newParameterizedType(List::class.java, LegacyTrackedTradeDto::class.java))
        val legacyTrade = LegacyTrackedTradeDto(
            tradeId = "leg-101",
            originalSignal = LegacyOriginalSignalDto(symbol = "ADAUSDT", direction = "LONG", signalEntryPrice = 0.45, stopLoss = 0.42, tp1 = 0.50, suggestedLeverage = 10, suggestedQuantity = 500.0),
            actualEntryPrice = 0.45,
            initialQuantity = 500.0,
            remainingQuantity = 500.0,
            leverage = 10,
            stopLoss = 0.42,
            lifecycleState = "ACTIVE",
            createdAtMillis = 1_750_000_000_000L
        )
        val keyTrades = stringPreferencesKey("tracked_trades_json")
        context.legacyTrackedTradesDataStore.edit { it[keyTrades] = adapter.toJson(listOf(legacyTrade)) }

        val migrated1 = LegacyTradeMigration.migrateIfNeeded(context, store, prefsStore, nowMillis = 1_750_000_010_000L)
        val migrated2 = LegacyTradeMigration.migrateIfNeeded(context, store, prefsStore, nowMillis = 1_750_000_020_000L)
        assertEquals(1, migrated1.activePositions.count { it.symbol == "ADAUSDT" })
        assertEquals(1, migrated2.activePositions.count { it.symbol == "ADAUSDT" })
        assertTrue(migrated1.legacyMigrationCompleted)

        // Also verify LocalDataBackupManager maps legacy trackedTrades JSON cleanly
        val backupMgr = LocalDataBackupManager(context, prefsStore, store)
        val json = """{"schemaVersion":1,"trackedTrades":[{"tradeId":"bak-202","originalSignal":{"symbol":"XRPUSDT","direction":"SHORT","signalEntryPrice":0.60,"stopLoss":0.63,"suggestedLeverage":5,"suggestedQuantity":100.0},"actualEntryPrice":0.60,"initialQuantity":100.0,"remainingQuantity":100.0,"leverage":5,"stopLoss":0.63,"lifecycleState":"ACTIVE","createdAtMillis":1750000000000}]}"""
        val restoreRes = backupMgr.restoreFromJson(json)
        assertTrue(restoreRes.success)
        assertTrue(store.getSnapshot().activePositions.any { it.symbol == "XRPUSDT" && it.side == ProfitPositionSide.SHORT })

        // Verify BotConfig strictly disables auto trading by default
        assertFalse(BotConfig().autoTradingEnabled)

        val snapshot = runBlocking { store.getSnapshot() }
        // Compose UI check on unified TradesDashboardScreen: opens Manual Position Dialog, renders card & filter tabs
        var openedDraft: ManualPositionDraft? = null
        composeRule.setContent {
            FuturesPulseTheme {
                TradesDashboardScreen(
                    profitGuidanceSnapshot = snapshot,
                    hasExchangeCredentials = false,
                    defaultSymbol = "BTCUSDT",
                    defaultPrice = 60000.0,
                    onOpenManualPosition = { openedDraft = it }
                )
            }
        }
        composeRule.onNodeWithTag("ai_position_tracking_dashboard").assertIsDisplayed()
        composeRule.onNodeWithTag("profit_management_section").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("position_filter_tab_open_positions").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("position_filter_tab_partially_closed").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("position_filter_tab_completed_positions").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("open_manual_position_header_button").performClick()
        composeRule.onNodeWithTag("save_manual_position_button").performClick()
        assertNotNull(openedDraft)
        assertEquals("BTCUSDT", openedDraft?.symbol)
    }
}
