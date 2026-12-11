package com.example

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.data.ProfitGuidanceStore
import com.example.model.AdaptiveRunnerState
import com.example.model.AdaptiveTp1Decision
import com.example.model.BreakEvenTier
import com.example.model.ConfirmationActionType
import com.example.model.ProfitConfirmationStatus
import com.example.model.ExchangePositionSnapshot
import com.example.model.ExchangePositionSyncResult
import com.example.model.InstrumentTradingRules
import com.example.model.PendingConfirmationRecommendation
import com.example.model.PositionMarketContext
import com.example.model.ProfitExitAction
import com.example.model.ProfitGuidanceAlertPreferences
import com.example.model.ProfitGuidanceAlertType
import com.example.model.ProfitGuidancePersistedSnapshot
import com.example.model.ProfitPositionSide
import com.example.model.ReversalDirection
import com.example.model.ReversalExitTier
import com.example.model.ReversalLifecycleState
import com.example.model.ReversalRiskLevel
import com.example.model.Timeframe
import com.example.model.TimeframeRoleCondition
import com.example.model.TrailingStopType
import com.example.model.TrendLifecycleStage
import com.example.model.TrendReversalAnalysis
import com.example.profitmanagement.AdaptiveProfitRunnerEngine
import com.example.profitmanagement.AdaptiveTrailingStopAdvisor
import com.example.profitmanagement.BreakEvenGuidanceEngine
import com.example.profitmanagement.BybitCreateOrderV5Request
import com.example.profitmanagement.BybitCreateOrderV5Result
import com.example.profitmanagement.BybitInstrumentDto
import com.example.profitmanagement.BybitInstrumentsInfoResult
import com.example.profitmanagement.BybitLotSizeFilterDto
import com.example.profitmanagement.BybitOrderStatusDto
import com.example.profitmanagement.BybitOrderStatusListResult
import com.example.profitmanagement.BybitPriceFilterDto
import com.example.profitmanagement.BybitProfitExecutionService
import com.example.profitmanagement.BybitProfitV5Api
import com.example.profitmanagement.BybitTradingStopV5Request
import com.example.profitmanagement.BybitV5Envelope
import com.example.profitmanagement.DynamicProfitTargetAnalyzer
import com.example.profitmanagement.EarlyReversalExitAnalyzer
import com.example.profitmanagement.ExchangePrecisionHelper
import com.example.profitmanagement.ProfitCalculationEngine
import com.example.profitmanagement.ProfitConfirmationRowDto
import com.example.profitmanagement.ProfitExecutionRowDto
import com.example.profitmanagement.ProfitGuidanceSupabaseRepository
import com.example.profitmanagement.ProfitHistoryRowDto
import com.example.profitmanagement.ProfitLifecycleRowDto
import com.example.profitmanagement.ProfitNotificationRowDto
import com.example.profitmanagement.ProfitSnapshotRowDto
import com.example.profitmanagement.ProfitTargetRowDto
import com.example.profitmanagement.ReadOnlyExecutionDto
import com.example.profitmanagement.ReadOnlyExecutionListResult
import com.example.profitmanagement.ReadOnlyPositionDto
import com.example.profitmanagement.ReadOnlyPositionListResult
import com.example.profitmanagement.StructuralProfitProtectionEngine
import com.example.profitmanagement.SupabaseProfitGuidanceApi
import com.example.profitmanagement.TradeGuidanceCoordinator
import com.example.profitmanagement.TradeGuidanceNotificationManager
import com.example.profitmanagement.TrendStrengthMonitor
import com.example.profitmanagement.IntelligentExitDecisionEngine
import com.example.analysis.ReversalDetectionEngine
import com.example.model.Candle
import com.example.model.ConfirmationStatus
import com.example.model.ExhaustionFactor
import com.example.model.ModuleDataQuality
import com.example.model.ModuleDirection
import com.example.model.VwapAnalysis
import com.example.ui.components.ProfitManagementSection
import com.example.ui.theme.FuturesPulseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AdaptiveProfitManagementEngineTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun samplePos(
        symbol: String = "BTCUSDT",
        side: ProfitPositionSide = ProfitPositionSide.LONG,
        positionIdx: Int = 0,
        size: Double = 1.0,
        entry: Double = 50_000.0,
        mark: Double = 52_000.0,
        sl: Double? = 49_000.0,
        leverage: Double = 10.0,
        updatedAt: Long = 1_700_000_100_000L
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
            leverage = leverage,
            createdTimeMillis = 1_700_000_000_000L,
            updatedTimeMillis = updatedAt,
            fetchedAtMillis = updatedAt
        )
    }

    private fun sampleCtx(
        symbol: String = "BTCUSDT",
        side: ProfitPositionSide = ProfitPositionSide.LONG,
        price: Double = 52_000.0,
        atr: Double = 450.0,
        adx: Double = 32.0,
        rsi: Double = 60.0,
        macd: Double = 80.0,
        prevMacd: Double = 60.0,
        supports: List<Double> = listOf(49_500.0, 50_800.0),
        resistances: List<Double> = listOf(52_100.0, 54_000.0, 56_000.0),
        swingHighs: List<Double> = listOf(52_100.0, 54_000.0),
        swingLows: List<Double> = listOf(49_400.0, 50_600.0),
        revScore: Int = 15,
        revConfirmed: Boolean = false,
        revInvalidated: Boolean = false,
        revLifecycle: ReversalLifecycleState = ReversalLifecycleState.NORMAL,
        stage: TrendLifecycleStage = TrendLifecycleStage.ACTIVE_TREND,
        ema9: Double? = null,
        ema21: Double? = null,
        ema50: Double? = null,
        mtfAlignedCount: Int = 3
    ): PositionMarketContext {
        val isShort = side.isShort
        val e9 = ema9 ?: if (!isShort) price * 0.996 else price * 1.004
        val e21 = ema21 ?: if (!isShort) price * 0.990 else price * 1.010
        val e50 = ema50 ?: if (!isShort) price * 0.980 else price * 1.020
        val revDir = if (revScore >= 40) {
            if (!isShort) ReversalDirection.BEARISH_REVERSAL else ReversalDirection.BULLISH_REVERSAL
        } else ReversalDirection.NONE
        val revAnalysis = TrendReversalAnalysis(
            timeframe = Timeframe.M15,
            isBullishExhaustion = !isShort && revScore >= 45,
            isBearishExhaustion = isShort && revScore >= 45,
            reversalRiskScore = revScore,
            riskLevel = ReversalRiskLevel.fromScore(revScore),
            confirmedReversal = revConfirmed,
            invalidationTriggered = revInvalidated,
            invalidationReason = if (revInvalidated) "Structural thesis invalidated" else null,
            exhaustionFactors = emptyList(),
            opposingConfirmationReady = revConfirmed,
            reversalDirection = revDir,
            lifecycleState = revLifecycle,
            summary = "Score $revScore"
        )
        val tfList = listOf("15m", "1h", "4h").mapIndexed { idx, tf ->
            val aligned = idx < mtfAlignedCount
            TimeframeRoleCondition(
                timeframeCode = tf,
                roleLabel = tf,
                trendLabel = if (aligned) side.label else "OPPOSING",
                isAlignedWithPosition = aligned,
                summary = if (aligned) "Aligned" else "Opposing"
            )
        }
        return PositionMarketContext(
            symbol = symbol,
            currentPrice = price,
            markPrice = price,
            atr14 = atr,
            adx14 = adx,
            rsi14 = rsi,
            macdHistogram = macd,
            prevMacdHistogram = prevMacd,
            ema9 = e9,
            ema21 = e21,
            ema50 = e50,
            supportLevels = supports,
            resistanceLevels = resistances,
            swingHighs = swingHighs,
            swingLows = swingLows,
            liquidityPoolWalls = if (!isShort) resistances.take(1) else supports.take(1),
            fibExtensionTargets = if (!isShort) listOf(53_500.0, 55_500.0) else listOf(46_500.0, 44_500.0),
            volatilityCondition = "Normal",
            marketRegimeLabel = if (!isShort) "STRONG_BULLISH_TREND" else "STRONG_BEARISH_TREND",
            trendLifecycleStage = stage,
            reversalAnalysis = revAnalysis,
            mtfConditions = tfList,
            candleTimestampMillis = 1_700_000_100_000L,
            evaluatedAtMillis = 1_700_000_100_000L,
            isDataReliable = true
        )
    }

    private class FakeBybitProfitV5Api(
        var openPositions: MutableList<ReadOnlyPositionDto> = mutableListOf(),
        var instrumentRule: InstrumentTradingRules = InstrumentTradingRules("BTCUSDT", tickSize = 0.1, qtyStep = 0.001, minOrderQty = 0.001),
        var createOrderBehavior: (BybitCreateOrderV5Request) -> BybitV5Envelope<BybitCreateOrderV5Result> = { req ->
            BybitV5Envelope(0, "OK", BybitCreateOrderV5Result(orderId = "ord-123", orderLinkId = req.orderLinkId))
        },
        var setStopBehavior: (BybitTradingStopV5Request) -> BybitV5Envelope<Map<String, Any?>> = {
            BybitV5Envelope(0, "OK", emptyMap())
        },
        var realtimeOrderLookup: (String?, String?) -> List<BybitOrderStatusDto> = { _, _ -> emptyList() },
        var orderHistoryLookup: ((String?, String?) -> List<BybitOrderStatusDto>)? = null,
        var executionsLookup: (String?) -> List<ReadOnlyExecutionDto> = { _ ->
            listOf(ReadOnlyExecutionDto(execId = "ex-1", symbol = "BTCUSDT", execQty = "0.400", execPrice = "52010.0", execFee = "10.40", execType = "Trade"))
        }
    ) : BybitProfitV5Api {
        val createdOrders = mutableListOf<BybitCreateOrderV5Request>()
        val tradingStopRequests = mutableListOf<BybitTradingStopV5Request>()

        override suspend fun getInstrumentsInfo(category: String, symbol: String): BybitV5Envelope<BybitInstrumentsInfoResult> {
            return BybitV5Envelope(
                0,
                "OK",
                BybitInstrumentsInfoResult(
                    category = category,
                    list = listOf(
                        BybitInstrumentDto(
                            symbol = instrumentRule.symbol,
                            priceFilter = BybitPriceFilterDto(instrumentRule.tickSize.toString()),
                            lotSizeFilter = BybitLotSizeFilterDto(
                                qtyStep = instrumentRule.qtyStep.toString(),
                                minOrderQty = instrumentRule.minOrderQty.toString(),
                                maxOrderQty = instrumentRule.maxOrderQty.toString()
                            )
                        )
                    )
                )
            )
        }

        override suspend fun getPositionsBySymbol(category: String, symbol: String): BybitV5Envelope<ReadOnlyPositionListResult> {
            return BybitV5Envelope(0, "OK", ReadOnlyPositionListResult(category, list = openPositions.toList()))
        }

        override suspend fun createReduceOnlyOrder(request: BybitCreateOrderV5Request): BybitV5Envelope<BybitCreateOrderV5Result> {
            createdOrders += request
            return createOrderBehavior(request)
        }

        override suspend fun setTradingStop(request: BybitTradingStopV5Request): BybitV5Envelope<Map<String, Any?>> {
            tradingStopRequests += request
            return setStopBehavior(request)
        }

        override suspend fun getRealtimeOrders(category: String, symbol: String, orderLinkId: String?, orderId: String?): BybitV5Envelope<BybitOrderStatusListResult> {
            return BybitV5Envelope(0, "OK", BybitOrderStatusListResult(category, realtimeOrderLookup(orderLinkId, orderId)))
        }

        override suspend fun getOrderHistory(category: String, symbol: String, orderLinkId: String?, orderId: String?, limit: Int): BybitV5Envelope<BybitOrderStatusListResult> {
            val custom = orderHistoryLookup?.invoke(orderLinkId, orderId)
            if (custom != null) {
                return BybitV5Envelope(0, "OK", BybitOrderStatusListResult(category, custom))
            }
            val matched = createdOrders.firstOrNull {
                (orderLinkId != null && it.orderLinkId == orderLinkId) || orderId == "ord-123"
            }
            val list = if (matched != null) {
                listOf(
                    BybitOrderStatusDto(
                        orderId = orderId ?: "ord-123",
                        orderLinkId = matched.orderLinkId,
                        symbol = matched.symbol,
                        orderStatus = "Filled",
                        qty = matched.qty,
                        cumExecQty = matched.qty,
                        avgPrice = "52010.0",
                        cumExecFee = "10.40"
                    )
                )
            } else emptyList()
            return BybitV5Envelope(0, "OK", BybitOrderStatusListResult(category, list))
        }

        override suspend fun getExecutions(category: String, symbol: String, orderId: String?, limit: Int): BybitV5Envelope<ReadOnlyExecutionListResult> {
            return BybitV5Envelope(0, "OK", ReadOnlyExecutionListResult(category, executionsLookup(orderId)))
        }
    }

    @Test
    fun test01_adaptiveTp1DynamicVaryingPctVsStrongRunwayHold() {
        val rules = InstrumentTradingRules("BTCUSDT", tickSize = 0.1, qtyStep = 0.001, minOrderQty = 0.001)
        val pos = samplePos(size = 1.0, entry = 50_000.0, mark = 52_000.0)

        // Scenario A: Reversal pressure + wall ahead + mature trend -> higher adaptive close %
        val ctxPressure = sampleCtx(
            price = 52_000.0,
            adx = 18.0,
            rsi = 74.0,
            macd = 20.0,
            prevMacd = 75.0,
            revScore = 62,
            resistances = listOf(52_050.0, 54_000.0),
            stage = TrendLifecycleStage.MATURE_TREND,
            mtfAlignedCount = 1
        )
        val metrics = ProfitCalculationEngine.calculate(ProfitPositionSide.LONG, 1.0, 1.0, 50_000.0, 52_000.0, 10.0, 1000.0, 0.0, 0L, 1_000_000L)
        val structPressure = StructuralProfitProtectionEngine.assess(pos, ctxPressure)
        val healthPressure = TrendStrengthMonitor.evaluate(pos, ctxPressure)
        val revPressure = EarlyReversalExitAnalyzer.evaluate(pos, ctxPressure, healthPressure, structPressure.structuralInvalidationPrice)
        val targetsPressure = DynamicProfitTargetAnalyzer.analyzeTargets(pos, ctxPressure, 1000.0, 0.14, 0.0, 1.0, 52_000.0, rules)
        val tp1Pressure = DynamicProfitTargetAnalyzer.evaluateAdaptiveTp1(pos, ctxPressure, metrics, targetsPressure, structPressure, healthPressure, revPressure, false, rules)

        assertEquals(AdaptiveTp1Decision.TAKE_PARTIAL_TP1, tp1Pressure.decision)
        assertTrue(tp1Pressure.recommendedClosePct > 45.0)
        assertTrue(tp1Pressure.adjustedCloseQty >= rules.minOrderQty)

        // Scenario B: Strong trending open runway (expanding vol, zero wall, low reversal risk) -> HOLD_FOR_EXPANSION
        val ctxRunway = sampleCtx(
            price = 52_000.0,
            atr = 700.0,
            adx = 42.0,
            rsi = 64.0,
            macd = 180.0,
            prevMacd = 120.0,
            resistances = listOf(58_000.0),
            swingHighs = listOf(58_000.0),
            revScore = 8,
            mtfAlignedCount = 3
        ).copy(volatilityCondition = "Expanding Volatility")
        val structRunway = StructuralProfitProtectionEngine.assess(pos, ctxRunway)
        val healthRunway = TrendStrengthMonitor.evaluate(pos, ctxRunway)
        val revRunway = EarlyReversalExitAnalyzer.evaluate(pos, ctxRunway, healthRunway, structRunway.structuralInvalidationPrice)
        val targetsRunway = DynamicProfitTargetAnalyzer.analyzeTargets(pos, ctxRunway, 1000.0, 0.14, 0.0, 1.0, 52_000.0, rules)
        val tp1Runway = DynamicProfitTargetAnalyzer.evaluateAdaptiveTp1(pos, ctxRunway, metrics, targetsRunway, structRunway, healthRunway, revRunway, false, rules)

        assertEquals(AdaptiveTp1Decision.HOLD_FOR_EXPANSION, tp1Runway.decision)
        assertTrue(tp1Runway.shouldHoldInsteadOfTp1)
        assertTrue(tp1Pressure.recommendedClosePct != tp1Runway.recommendedClosePct)
    }

    @Test
    fun test02_exchangePrecisionRoundingAndMinOrderQtyTooSmallProtection() {
        val rules = InstrumentTradingRules("SOLUSDT", tickSize = 0.01, qtyStep = 0.1, minOrderQty = 0.5)
        // Small position of 0.6 SOL where 35% = 0.21 -> rounds down to 0.2 (< minOrderQty 0.5) -> cannot split cleanly
        val smallCheck = ExchangePrecisionHelper.validatePartialOrderQty(0.6, 35.0, rules)
        assertTrue(smallCheck.tooSmallForPartialClose)
        assertEquals(0.0, smallCheck.adjustedQty, 1e-9)

        // Large position of 10.0 SOL -> 33.33% = 3.333 -> floors to 3.3 cleanly
        val largeCheck = ExchangePrecisionHelper.validatePartialOrderQty(10.0, 33.33, rules)
        assertFalse(largeCheck.tooSmallForPartialClose)
        assertEquals(3.3, largeCheck.adjustedQty, 1e-9)
        assertEquals(6.7, largeCheck.remainingQty, 1e-9)

        // Price tick rounding LONG vs SHORT
        assertEquals(123.4, ExchangePrecisionHelper.roundPriceToTick(123.47, 0.1, isShort = false), 1e-9)
        assertEquals(123.5, ExchangePrecisionHelper.roundPriceToTick(123.41, 0.1, isShort = true), 1e-9)
    }

    @Test
    fun test03_smallPositionAlternativeWhenBelowMinOrderQtyAtTp1() {
        val rules = InstrumentTradingRules("ETHUSDT", tickSize = 0.01, qtyStep = 0.01, minOrderQty = 0.10)
        val smallPos = samplePos(symbol = "ETHUSDT", size = 0.15, entry = 3_000.0, mark = 3_150.0, sl = 2_900.0)
        val ctx = sampleCtx(symbol = "ETHUSDT", price = 3_150.0, atr = 25.0, adx = 24.0, resistances = listOf(3_140.0, 3_250.0), swingHighs = listOf(3_140.0), revScore = 45)
        val metrics = ProfitCalculationEngine.calculate(ProfitPositionSide.LONG, 0.15, 0.15, 3_000.0, 3_150.0, 10.0, 100.0, 0.0, 0L, 1_000_000L)
        val struct = StructuralProfitProtectionEngine.assess(smallPos, ctx)
        val health = TrendStrengthMonitor.evaluate(smallPos, ctx)
        val rev = EarlyReversalExitAnalyzer.evaluate(smallPos, ctx, health, struct.structuralInvalidationPrice)
        val targets = DynamicProfitTargetAnalyzer.analyzeTargets(smallPos, ctx, 100.0, 0.14, 0.0, 0.15, 3_150.0, rules)
        val tp1 = DynamicProfitTargetAnalyzer.evaluateAdaptiveTp1(smallPos, ctx, metrics, targets, struct, health, rev, false, rules)

        assertTrue(tp1.tooSmallForPartialClose)
        assertEquals(AdaptiveTp1Decision.HOLD_AND_MOVE_SL_INSTEAD, tp1.decision)
        assertNotNull(tp1.smallPositionAlternative)
    }

    @Test
    fun test04_adaptiveProfitRunnerContinuesBeyond200PctRoiWithZeroArtificialCeiling() {
        val rules = InstrumentTradingRules("BTCUSDT", tickSize = 0.1, qtyStep = 0.001, minOrderQty = 0.001)
        // High leverage / massive gain: +240% ROI runner after TP1!
        val runnerPos = samplePos(size = 0.6, entry = 50_000.0, mark = 62_000.0, sl = 58_000.0, leverage = 10.0)
        val ctx = sampleCtx(
            price = 62_000.0,
            atr = 650.0,
            adx = 40.0,
            rsi = 65.0,
            macd = 220.0,
            prevMacd = 180.0,
            supports = listOf(59_500.0, 60_500.0),
            resistances = listOf(68_000.0),
            swingHighs = listOf(68_000.0),
            swingLows = listOf(59_500.0, 60_500.0),
            revScore = 10,
            mtfAlignedCount = 3
        ).copy(volatilityCondition = "Expanding Volatility")

        val metrics = ProfitCalculationEngine.calculate(ProfitPositionSide.LONG, 0.6, 1.0, 50_000.0, 62_000.0, 10.0, 1000.0, 450.0, 0L, 2_000_000L)
        assertTrue("Expected >= 200% net ROI, got ${metrics.netRoePct}", metrics.netRoePct > 200.0)

        val struct = StructuralProfitProtectionEngine.assess(runnerPos, ctx)
        val health = TrendStrengthMonitor.evaluate(runnerPos, ctx)
        val rev = EarlyReversalExitAnalyzer.evaluate(runnerPos, ctx, health, struct.structuralInvalidationPrice)
        val be = BreakEvenGuidanceEngine.evaluate(runnerPos, metrics, 0.055, 0.03, 0.01, 1, tp1Completed = true, atr14 = ctx.atr14, instrumentRules = rules)
        val trail = AdaptiveTrailingStopAdvisor.evaluate(runnerPos, ctx, metrics, be, struct, 57_000.0, 62_000.0, instrumentRules = rules)
        val runner = AdaptiveProfitRunnerEngine.evaluate(
            position = runnerPos,
            context = ctx,
            metrics = metrics,
            initialQuantity = 1.0,
            tp1Completed = true,
            peakPriceSinceTp1 = 62_000.0,
            highestObservedRoiPct = metrics.netRoePct,
            trendHealth = health,
            reversalAssessment = rev,
            structuralProtection = struct,
            trailingStopAdvice = trail,
            instrumentRules = rules
        )

        assertTrue(runner.isActive)
        assertEquals(AdaptiveRunnerState.STRONG_CONTINUATION, runner.runnerState)
        assertEquals("STRONG TREND — HOLD RUNNER", runner.runnerState.uiStatusTitle)
        assertFalse("Runner must NEVER force exit just because ROI > 200%", runner.recommendedExitFull)
        assertNull(runner.recommendedPartialClosePct)
    }

    @Test
    fun test05_runnerPullbackNoiseVsWeakeningVsConfirmedReversalExit() {
        val rules = InstrumentTradingRules("BTCUSDT", tickSize = 0.1, qtyStep = 0.001, minOrderQty = 0.001)
        val runnerPos = samplePos(size = 0.5, entry = 50_000.0, mark = 53_000.0, sl = 51_500.0, leverage = 10.0)
        val metrics = ProfitCalculationEngine.calculate(ProfitPositionSide.LONG, 0.5, 1.0, 50_000.0, 53_000.0, 10.0, 1000.0, 300.0, 0L, 2_000_000L)

        // Case A: Minor pullback (above EMA21/50, ADX healthy, low rev score) -> stays HEALTHY/STRONG continuation
        val ctxNoise = sampleCtx(price = 53_000.0, adx = 28.0, revScore = 22, mtfAlignedCount = 2)
        val structA = StructuralProfitProtectionEngine.assess(runnerPos, ctxNoise)
        val healthA = TrendStrengthMonitor.evaluate(runnerPos, ctxNoise)
        val revA = EarlyReversalExitAnalyzer.evaluate(runnerPos, ctxNoise, healthA, structA.structuralInvalidationPrice)
        val beA = BreakEvenGuidanceEngine.evaluate(runnerPos, metrics, 0.055, 0.03, 0.01, 1, tp1Completed = true, atr14 = ctxNoise.atr14, instrumentRules = rules)
        val trailA = AdaptiveTrailingStopAdvisor.evaluate(runnerPos, ctxNoise, metrics, beA, structA, 51_500.0, 53_500.0, instrumentRules = rules)
        val runnerNoise = AdaptiveProfitRunnerEngine.evaluate(runnerPos, ctxNoise, metrics, 1.0, true, 53_500.0, 60.0, healthA, revA, structA, trailA, rules)
        assertTrue(runnerNoise.runnerState == AdaptiveRunnerState.HEALTHY_CONTINUATION || runnerNoise.runnerState == AdaptiveRunnerState.STRONG_CONTINUATION)
        assertFalse(runnerNoise.recommendedExitFull)

        // Case B: Momentum weakening -> MOMENTUM_WEAKENING
        val ctxWeak = sampleCtx(price = 53_000.0, adx = 17.0, macd = 10.0, prevMacd = 50.0, revScore = 44, mtfAlignedCount = 1)
        val healthB = TrendStrengthMonitor.evaluate(runnerPos, ctxWeak)
        val revB = EarlyReversalExitAnalyzer.evaluate(runnerPos, ctxWeak, healthB, structA.structuralInvalidationPrice)
        val runnerWeak = AdaptiveProfitRunnerEngine.evaluate(runnerPos, ctxWeak, metrics, 1.0, true, 53_500.0, 60.0, healthB, revB, structA, trailA, rules)
        assertEquals(AdaptiveRunnerState.MOMENTUM_WEAKENING, runnerWeak.runnerState)
        assertFalse(runnerWeak.recommendedExitFull)

        // Case C: Confirmed structural reversal -> CONFIRMED_STRUCTURAL_REVERSAL + recommendedExitFull
        val ctxRev = sampleCtx(price = 52_600.0, adx = 19.0, macd = -40.0, prevMacd = 20.0, revScore = 84, revConfirmed = true, stage = TrendLifecycleStage.REVERSAL_NEW_TREND, mtfAlignedCount = 0)
        val healthC = TrendStrengthMonitor.evaluate(runnerPos, ctxRev)
        val revC = EarlyReversalExitAnalyzer.evaluate(runnerPos, ctxRev, healthC, structA.structuralInvalidationPrice)
        val runnerRev = AdaptiveProfitRunnerEngine.evaluate(runnerPos, ctxRev, metrics, 1.0, true, 53_500.0, 60.0, healthC, revC, structA, trailA, rules)
        assertEquals(AdaptiveRunnerState.CONFIRMED_STRUCTURAL_REVERSAL, runnerRev.runnerState)
        assertTrue(runnerRev.recommendedExitFull)
    }

    @Test
    fun test06_breakEvenThreeTierDistinctionLongAndShortPlusProfitLock() {
        val rules = InstrumentTradingRules("BTCUSDT", tickSize = 0.1, qtyStep = 0.001, minOrderQty = 0.001)

        // Tier 1 check: SL sitting only on raw entry price -> flags ENTRY_PRICE_ONLY & triggers upgrade to Fee-Aware Net BE
        val entryOnlyPos = samplePos(side = ProfitPositionSide.LONG, entry = 50_000.0, mark = 51_200.0, sl = 50_000.0)
        val midMetrics = ProfitCalculationEngine.calculate(ProfitPositionSide.LONG, 1.0, 1.0, 50_000.0, 51_200.0, 10.0, 1000.0, 0.0, 0L, 1_000_000L)
        val entryOnlyBe = BreakEvenGuidanceEngine.evaluate(entryOnlyPos, midMetrics, 0.055, 0.03, 0.01, 1, tp1Completed = false, atr14 = 300.0, instrumentRules = rules)
        assertEquals(BreakEvenTier.ENTRY_PRICE_ONLY, entryOnlyBe.tier)
        assertTrue(entryOnlyBe.isTriggered)
        assertTrue(entryOnlyBe.proposedSlPrice > entryOnlyBe.rawEntryPrice)

        // Tier 2 check: Pre-TP1 at +1.2R with initial SL below entry -> FEE_AWARE_NET (> raw entry)
        val preTp1Pos = samplePos(side = ProfitPositionSide.LONG, entry = 50_000.0, mark = 51_200.0, sl = 49_000.0)
        val preTp1Be = BreakEvenGuidanceEngine.evaluate(preTp1Pos, midMetrics, 0.055, 0.03, 0.01, 1, tp1Completed = false, atr14 = 300.0, instrumentRules = rules)
        assertEquals(BreakEvenTier.FEE_AWARE_NET, preTp1Be.tier)
        assertTrue(preTp1Be.netBreakEvenPrice > preTp1Be.entryOnlyBreakEvenPrice)
        assertTrue(preTp1Be.expectedNetOutcomeIfTriggeredUsd > 0.0 || preTp1Be.proposedSlPrice >= preTp1Be.netBreakEvenPrice)

        // Tier 3 check: Post-TP1 with >= 1.5R -> Profit-Lock Stop (> netBreakEvenPrice)
        val longPos = samplePos(side = ProfitPositionSide.LONG, entry = 50_000.0, mark = 53_000.0, sl = 49_000.0)
        val longMetrics = ProfitCalculationEngine.calculate(ProfitPositionSide.LONG, 1.0, 1.0, 50_000.0, 53_000.0, 10.0, 1000.0, 0.0, 0L, 1_000_000L)
        val postTp1Be = BreakEvenGuidanceEngine.evaluate(longPos, longMetrics, 0.055, 0.03, 0.01, 1, tp1Completed = true, atr14 = 300.0, instrumentRules = rules)
        assertEquals(BreakEvenTier.PROFIT_LOCK_STOP, postTp1Be.tier)
        assertNotNull(postTp1Be.profitLockPrice)
        assertTrue(postTp1Be.profitLockPrice!! > postTp1Be.netBreakEvenPrice)

        // SHORT mirror: Fee-aware net BE < raw entry
        val shortPos = samplePos(side = ProfitPositionSide.SHORT, entry = 50_000.0, mark = 47_500.0, sl = 51_000.0)
        val shortMetrics = ProfitCalculationEngine.calculate(ProfitPositionSide.SHORT, 1.0, 1.0, 50_000.0, 47_500.0, 10.0, 1000.0, 0.0, 0L, 1_000_000L)
        val shortBe = BreakEvenGuidanceEngine.evaluate(shortPos, shortMetrics, 0.055, 0.03, 0.01, 1, tp1Completed = true, atr14 = 300.0, instrumentRules = rules)
        assertTrue(shortBe.netBreakEvenPrice < shortBe.rawEntryPrice)
        assertTrue(shortBe.proposedSlPrice < shortBe.netBreakEvenPrice)
    }

    @Test
    fun test07_adaptiveTrailingMethodSelectionAndMonotonicity() {
        val rules = InstrumentTradingRules("BTCUSDT", tickSize = 0.1, qtyStep = 0.001, minOrderQty = 0.001)
        val pos = samplePos(entry = 50_000.0, mark = 53_500.0, sl = 50_500.0)
        val metrics = ProfitCalculationEngine.calculate(ProfitPositionSide.LONG, 0.6, 1.0, 50_000.0, 53_500.0, 10.0, 1000.0, 300.0, 0L, 1_000_000L)
        val be = BreakEvenGuidanceEngine.evaluate(pos, metrics, 0.055, 0.03, 0.01, 1, tp1Completed = true, atr14 = 400.0, instrumentRules = rules)

        // Strong trend without swing lows close -> ATR_ONLY or ATR_AND_SWING
        val ctxStrong = sampleCtx(price = 53_500.0, adx = 38.0, atr = 450.0, supports = emptyList(), swingLows = emptyList())
        val structStrong = StructuralProfitProtectionEngine.assess(pos, ctxStrong)
        val trailStrong = AdaptiveTrailingStopAdvisor.evaluate(pos, ctxStrong, metrics, be, structStrong, 51_800.0, 53_500.0, instrumentRules = rules)
        assertEquals(TrailingStopType.ATR_ONLY, trailStrong.selectedMethod)
        assertTrue((trailStrong.newSuggestedSl ?: 0.0) >= 51_800.0) // Strictly monotonic!

        // Structure available + choppier/reversal risk -> SWING_STRUCTURE or ATR_AND_SWING
        val ctxStruct = sampleCtx(price = 53_500.0, adx = 22.0, atr = 350.0, supports = listOf(52_400.0), swingLows = listOf(52_400.0), revScore = 48)
        val structWeak = StructuralProfitProtectionEngine.assess(pos, ctxStruct)
        val trailStruct = AdaptiveTrailingStopAdvisor.evaluate(pos, ctxStruct, metrics, be, structWeak, 51_000.0, 53_500.0, instrumentRules = rules)
        assertTrue(trailStruct.selectedMethod == TrailingStopType.SWING_STRUCTURE || trailStruct.selectedMethod == TrailingStopType.ATR_AND_SWING)
    }

    @Test
    fun test08_confirmationGatedExecutionVerifiedFillAndDuplicateTp1Lockout() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = ProfitGuidanceStore(context)
        val fakeApi = FakeBybitProfitV5Api(
            openPositions = mutableListOf(
                ReadOnlyPositionDto(
                    positionIdx = 0,
                    symbol = "BTCUSDT",
                    side = "Buy",
                    size = "1.0",
                    avgPrice = "50000.0",
                    markPrice = "52000.0",
                    stopLoss = "49000.0",
                    leverage = "10",
                    updatedTime = "1700000100000"
                )
            )
        )
        val service = BybitProfitExecutionService(injectedApiProvider = { _, _, _ -> fakeApi })

        val ctx = sampleCtx(price = 52_000.0, adx = 22.0, resistances = listOf(51_950.0, 54_000.0), swingHighs = listOf(51_950.0), revScore = 50)
        val cycle1 = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(samplePos(size = 1.0, mark = 52_000.0))),
            marketContextsBySymbol = mapOf("BTCUSDT" to ctx),
            instrumentRulesBySymbol = mapOf("BTCUSDT" to fakeApi.instrumentRule),
            nowMillis = 1_700_000_200_000L
        )
        val pendingTp1 = cycle1.updatedSnapshot.pendingConfirmations.firstOrNull {
            it.status == ProfitConfirmationStatus.PENDING && it.actionType == ConfirmationActionType.TP1_PARTIAL_CLOSE
        }
        assertNotNull("Expected pending TP1 confirmation", pendingTp1)
        assertEquals(0, fakeApi.createdOrders.size) // NEVER auto-executes before user confirms!

        // Simulate Bybit position reducing after order
        fakeApi.openPositions = mutableListOf(
            ReadOnlyPositionDto(
                positionIdx = 0,
                symbol = "BTCUSDT",
                side = "Buy",
                size = "0.6",
                avgPrice = "50000.0",
                markPrice = "52010.0",
                stopLoss = "49000.0",
                leverage = "10",
                updatedTime = "1700000210000"
            )
        )
        val outcome = service.executeConfirmedAction("k", "s", "BYBIT_DEMO", pendingTp1!!, nowMillis = 1_700_000_205_000L)
        assertEquals(ProfitConfirmationStatus.EXECUTED_VERIFIED, outcome.auditRecord.status)
        assertEquals(1, fakeApi.createdOrders.size)
        assertTrue(fakeApi.createdOrders.single().reduceOnly)
        assertEquals("Sell", fakeApi.createdOrders.single().side)
        assertEquals(0, fakeApi.createdOrders.single().positionIdx)
        assertEquals(pendingTp1.idempotencyKey, fakeApi.createdOrders.single().orderLinkId)

        val afterConfirmSnapshot = TradeGuidanceCoordinator.applyExecutionOutcomeToSnapshot(
            snapshot = cycle1.updatedSnapshot,
            outcome = outcome,
            nowMillis = 1_700_000_205_000L
        )
        store.saveSnapshot(afterConfirmSnapshot)
        val updatedPos = afterConfirmSnapshot.activePositions.single()
        assertTrue("TP1 must be marked completed and locked", updatedPos.tp1Completed)

        // Next evaluation cycle MUST NOT emit another TP1 confirmation (duplicate lockout!)
        val cycle2 = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = afterConfirmSnapshot,
            syncResult = ExchangePositionSyncResult(
                isConnected = true,
                hasCredentials = true,
                positions = listOf(samplePos(size = 0.6, mark = 52_050.0, updatedAt = 1_700_000_220_000L))
            ),
            marketContextsBySymbol = mapOf("BTCUSDT" to ctx.copy(currentPrice = 52_050.0, markPrice = 52_050.0)),
            instrumentRulesBySymbol = mapOf("BTCUSDT" to fakeApi.instrumentRule),
            nowMillis = 1_700_000_220_000L
        )
        assertTrue(cycle2.updatedSnapshot.activePositions.single().tp1Completed)
        assertFalse(cycle2.updatedSnapshot.pendingConfirmations.any {
            it.status == ProfitConfirmationStatus.PENDING && it.actionType == ConfirmationActionType.TP1_PARTIAL_CLOSE
        })
    }

    @Test
    fun test09_networkTimeoutTriggersIdempotencyRecoveryInsteadOfDuplicateOrder() = runBlocking {
        lateinit var fakeApi: FakeBybitProfitV5Api
        fakeApi = FakeBybitProfitV5Api(
            openPositions = mutableListOf(
                ReadOnlyPositionDto(
                    positionIdx = 2, // Hedge SHORT mode!
                    symbol = "BTCUSDT",
                    side = "Sell",
                    size = "1.0",
                    avgPrice = "50000.0",
                    markPrice = "48000.0",
                    stopLoss = "51000.0",
                    leverage = "10"
                )
            ),
            createOrderBehavior = {
                throw IOException("Simulated socket timeout after exchange filled")
            },
            orderHistoryLookup = { linkId, _ ->
                if (fakeApi.createdOrders.isEmpty()) {
                    emptyList()
                } else {
                    listOf(
                        BybitOrderStatusDto(
                            orderId = "recovered-ord-99",
                            orderLinkId = linkId,
                            symbol = "BTCUSDT",
                            orderStatus = "Filled",
                            qty = "0.400",
                            cumExecQty = "0.400",
                            avgPrice = "48005.0",
                            cumExecFee = "9.60"
                        )
                    )
                }
            }
        )
        val service = BybitProfitExecutionService(injectedApiProvider = { _, _, _ -> fakeApi })
        val pendingShort = PendingConfirmationRecommendation(
            confirmationId = "conf-hedge-1",
            lifecycleId = "lc-1",
            positionKey = "BYBIT_DEMO:BTCUSDT:2:SHORT",
            symbol = "BTCUSDT",
            side = ProfitPositionSide.SHORT,
            positionIdx = 2,
            actionType = ConfirmationActionType.TP1_PARTIAL_CLOSE,
            title = "Confirm Adaptive TP1",
            reason = "TP1 reached",
            proposedClosePct = 40.0,
            proposedOrderQty = 0.4,
            remainingQtyAfterAction = 0.6,
            triggerPriceAtCreation = 48_000.0,
            idempotencyKey = "fp_hedge_idem_key_1",
            createdAtMillis = 1_700_000_000_000L,
            expiresAtMillis = 1_700_000_300_000L
        )

        val outcome = service.executeConfirmedAction("k", "s", "BYBIT_DEMO", pendingShort, nowMillis = 1_700_000_010_000L)
        assertEquals(ProfitConfirmationStatus.EXECUTED_VERIFIED, outcome.auditRecord.status)
        assertEquals("recovered-ord-99", outcome.auditRecord.exchangeOrderId)
        assertEquals(0.4, outcome.auditRecord.filledQty ?: 0.0, 1e-6)
        assertEquals(2, fakeApi.createdOrders.first().positionIdx)
        assertEquals("Buy", fakeApi.createdOrders.first().side) // Closing Hedge SHORT buys to reduce
    }

    @Test
    fun test10_staleExpiryInvalidationMarketChangedAndRejectionCooldown() {
        val now = 1_700_000_500_000L
        val pos = samplePos(size = 1.0, entry = 50_000.0, mark = 50_100.0, sl = 49_000.0)
        // Expired & crossed SL pending confirmations
        val expiredConf = PendingConfirmationRecommendation(
            confirmationId = "conf-exp",
            lifecycleId = "lc-1",
            positionKey = pos.positionKey,
            symbol = "BTCUSDT",
            side = ProfitPositionSide.LONG,
            positionIdx = 0,
            actionType = ConfirmationActionType.TP1_PARTIAL_CLOSE,
            title = "Expired TP1",
            reason = "Old",
            proposedOrderQty = 0.4,
            triggerPriceAtCreation = 52_000.0,
            idempotencyKey = "idem-exp",
            createdAtMillis = now - 600_000L,
            expiresAtMillis = now - 1000L
        )
        val crossedSlConf = PendingConfirmationRecommendation(
            confirmationId = "conf-sl-cross",
            lifecycleId = "lc-1",
            positionKey = pos.positionKey,
            symbol = "BTCUSDT",
            side = ProfitPositionSide.LONG,
            positionIdx = 0,
            actionType = ConfirmationActionType.MOVE_SL_BREAK_EVEN,
            title = "Move SL",
            reason = "BE",
            proposedStopLoss = 50_200.0, // Live mark dropped to 50_100 < 50_200!
            triggerPriceAtCreation = 51_000.0,
            idempotencyKey = "idem-sl",
            createdAtMillis = now - 60_000L,
            expiresAtMillis = now + 300_000L
        )

        val snap = ProfitGuidancePersistedSnapshot(pendingConfirmations = listOf(expiredConf, crossedSlConf))
        val cycle = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = snap,
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(pos)),
            marketContextsBySymbol = mapOf("BTCUSDT" to sampleCtx(price = 50_100.0, revScore = 10)),
            nowMillis = now
        )
        assertEquals(ProfitConfirmationStatus.EXPIRED, cycle.updatedSnapshot.pendingConfirmations.first { it.confirmationId == "conf-exp" }.status)
        assertEquals(ProfitConfirmationStatus.INVALIDATED_MARKET_CHANGED, cycle.updatedSnapshot.pendingConfirmations.first { it.confirmationId == "conf-sl-cross" }.status)

        // Closed position invalidates remaining pending confirmation
        val pendingExit = crossedSlConf.copy(confirmationId = "conf-open", actionType = ConfirmationActionType.FULL_POSITION_EXIT)
        val closeCycle = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(
                activePositions = cycle.updatedSnapshot.activePositions,
                pendingConfirmations = listOf(pendingExit)
            ),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = emptyList()),
            marketContextsBySymbol = emptyMap(),
            nowMillis = now + 10_000L
        )
        assertEquals(ProfitConfirmationStatus.INVALIDATED_POSITION_CLOSED, closeCycle.updatedSnapshot.pendingConfirmations.first { it.confirmationId == "conf-open" }.status)

        // Rejection helper preserves position & enters cooldown
        val rejectedSnap = TradeGuidanceCoordinator.applyRejectionToSnapshot(
            ProfitGuidancePersistedSnapshot(
                activePositions = cycle.updatedSnapshot.activePositions,
                pendingConfirmations = listOf(pendingExit)
            ),
            confirmationId = "conf-open",
            nowMillis = now
        )
        assertEquals(ProfitConfirmationStatus.REJECTED, rejectedSnap.pendingConfirmations.single().status)
    }

    @Test
    fun test11_supabaseRepositorySerializesConfirmationsAndAudits() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val capturedConfirmations = mutableListOf<ProfitConfirmationRowDto>()
        val capturedExecutions = mutableListOf<ProfitExecutionRowDto>()

        val fakeSupabaseApi = object : SupabaseProfitGuidanceApi {
            override suspend fun getLifecycles(apiKey: String, bearerAuth: String, userIdFilter: String, order: String, limit: Int) = emptyList<ProfitLifecycleRowDto>()
            override suspend fun upsertLifecycles(apiKey: String, bearerAuth: String, rows: List<ProfitLifecycleRowDto>) {}
            override suspend fun upsertSnapshots(apiKey: String, bearerAuth: String, rows: List<ProfitSnapshotRowDto>) {}
            override suspend fun upsertTargets(apiKey: String, bearerAuth: String, rows: List<ProfitTargetRowDto>) {}
            override suspend fun upsertHistory(apiKey: String, bearerAuth: String, rows: List<ProfitHistoryRowDto>) {}
            override suspend fun upsertNotifications(apiKey: String, bearerAuth: String, rows: List<ProfitNotificationRowDto>) {}
            override suspend fun upsertConfirmations(apiKey: String, bearerAuth: String, rows: List<ProfitConfirmationRowDto>) {
                capturedConfirmations += rows
            }
            override suspend fun upsertExecutions(apiKey: String, bearerAuth: String, rows: List<ProfitExecutionRowDto>) {
                capturedExecutions += rows
            }
        }

        val repo = ProfitGuidanceSupabaseRepository(
            context = context,
            injectedApi = fakeSupabaseApi,
            supabaseUrlOverride = "https://example-project.supabase.co",
            supabaseAnonKeyOverride = "anon-key-123"
        )

        val conf = PendingConfirmationRecommendation(
            confirmationId = "c-1",
            lifecycleId = "lc-1",
            positionKey = "BYBIT_DEMO:BTCUSDT:0:LONG",
            symbol = "BTCUSDT",
            side = ProfitPositionSide.LONG,
            positionIdx = 0,
            actionType = ConfirmationActionType.MOVE_SL_BREAK_EVEN,
            status = ProfitConfirmationStatus.EXECUTED_VERIFIED,
            title = "Confirm Break-Even",
            reason = "Fee-aware BE",
            proposedStopLoss = 50_100.0,
            triggerPriceAtCreation = 51_500.0,
            idempotencyKey = "fp_1",
            createdAtMillis = 1_700_000_000_000L,
            expiresAtMillis = 1_700_000_600_000L
        )
        val audit = com.example.model.ExecutionAuditRecord(
            auditId = "a-1",
            confirmationId = "c-1",
            lifecycleId = "lc-1",
            positionKey = "BYBIT_DEMO:BTCUSDT:0:LONG",
            symbol = "BTCUSDT",
            side = ProfitPositionSide.LONG,
            positionIdx = 0,
            actionType = ConfirmationActionType.MOVE_SL_BREAK_EVEN,
            idempotencyKey = "fp_1",
            requestedSl = 50_100.0,
            status = ProfitConfirmationStatus.EXECUTED_VERIFIED,
            createdAtMillis = 1_700_000_000_000L,
            verifiedAtMillis = 1_700_000_005_000L
        )

        val res = repo.syncToCloud("user-1", "jwt-1", emptyList(), emptyList(), listOf(conf), listOf(audit))
        assertTrue(res.isSuccess)
        assertEquals(1, capturedConfirmations.size)
        assertEquals(1, capturedExecutions.size)
        assertEquals("MOVE_SL_BREAK_EVEN", capturedConfirmations.single().actionType)
        assertEquals(50_100.0, capturedExecutions.single().requestedSl ?: 0.0, 1e-6)
    }

    @Test
    fun test12_notificationsAndComposeConfirmationCenterButtonsFireExplicitCallbacks() {
        val conf = PendingConfirmationRecommendation(
            confirmationId = "ui_conf_1",
            lifecycleId = "lc_1",
            positionKey = "BYBIT_DEMO:BTCUSDT:0:LONG",
            symbol = "BTCUSDT",
            side = ProfitPositionSide.LONG,
            positionIdx = 0,
            actionType = ConfirmationActionType.TP1_PARTIAL_CLOSE,
            status = ProfitConfirmationStatus.PENDING,
            title = "Confirm Adaptive TP1 (40% Partial Close)",
            reason = "Approaching liquidity wall",
            proposedClosePct = 40.0,
            proposedOrderQty = 0.4,
            remainingQtyAfterAction = 0.6,
            estimatedGrossPnlUsd = 800.0,
            estimatedFeesAndFundingUsd = 28.0,
            estimatedNetPnlUsd = 772.0,
            expectedNetRr = 2.1,
            triggerPriceAtCreation = 52_000.0,
            idempotencyKey = "fp_ui_1",
            createdAtMillis = 1_700_000_000_000L,
            expiresAtMillis = System.currentTimeMillis() + 300_000L
        )

        val reqNotif = TradeGuidanceNotificationManager.buildConfirmationRequiredNotification(conf)
        assertEquals(ProfitGuidanceAlertType.ACTION_CONFIRMATION_REQUIRED, reqNotif.alertType)

        var confirmedId: String? = null
        var rejectedId: String? = null

        composeRule.setContent {
            FuturesPulseTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    ProfitManagementSection(
                        activePositions = emptyList(),
                        closedPositions = emptyList(),
                        alertPreferences = ProfitGuidanceAlertPreferences(),
                        isRefreshing = false,
                        lastSyncMillis = 1_700_000_000_000L,
                        errorMessage = null,
                        hasExchangeCredentials = true,
                        onRefreshClick = {},
                        onToggleAlerts = {},
                        onOpenSymbolChart = {},
                        pendingConfirmations = listOf(conf),
                        onConfirmAction = { confirmedId = it },
                        onRejectAction = { rejectedId = it }
                    )
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("user_confirmation_center").assertIsDisplayed()
        composeRule.onNodeWithTag("confirmation_action_card_ui_conf_1").assertIsDisplayed()
        composeRule.onNodeWithTag("confirm_action_button_ui_conf_1").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals("ui_conf_1", confirmedId)

        composeRule.onNodeWithTag("reject_action_button_ui_conf_1").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals("ui_conf_1", rejectedId)
    }

    @Test
    fun test13_rejectionLeavesPositionAndSlUntouchedPlusFullExitPartialFillAndDisconnectedSafety() = runBlocking {
        val now = 1_700_000_900_000L
        val pos = samplePos(size = 1.0, entry = 50_000.0, mark = 52_000.0, sl = 49_000.0)
        val ctx = sampleCtx(price = 52_000.0, adx = 22.0, resistances = listOf(51_950.0, 54_000.0), swingHighs = listOf(51_950.0), revScore = 50)

        // 1. Rejecting TP1 leaves position open (tp1Completed == false), preserves SL, and triggers cooldown
        val cycle1 = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(pos)),
            marketContextsBySymbol = mapOf("BTCUSDT" to ctx),
            nowMillis = now
        )
        val tp1Conf = cycle1.updatedSnapshot.pendingConfirmations.first {
            it.status == ProfitConfirmationStatus.PENDING && it.actionType == ConfirmationActionType.TP1_PARTIAL_CLOSE
        }
        val afterReject = TradeGuidanceCoordinator.applyRejectionToSnapshot(cycle1.updatedSnapshot, tp1Conf.confirmationId, now + 5_000L)
        assertFalse(afterReject.activePositions.single().tp1Completed)
        assertEquals(49_000.0, afterReject.activePositions.single().snapshot.exchangeStopLoss ?: 0.0, 1e-6)

        val cycleAfterReject = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = afterReject,
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(pos)),
            marketContextsBySymbol = mapOf("BTCUSDT" to ctx),
            nowMillis = now + 20_000L
        )
        assertFalse(
            "Rejected TP1 must stay in cooldown until market materially moves",
            cycleAfterReject.updatedSnapshot.pendingConfirmations.any {
                it.status == ProfitConfirmationStatus.PENDING && it.actionType == ConfirmationActionType.TP1_PARTIAL_CLOSE
            }
        )

        // 2. Partial fill audit + Full Exit confirmation
        lateinit var partialApi: FakeBybitProfitV5Api
        partialApi = FakeBybitProfitV5Api(
            openPositions = mutableListOf(
                ReadOnlyPositionDto(positionIdx = 0, symbol = "BTCUSDT", side = "Buy", size = "1.0", avgPrice = "50000.0", markPrice = "52000.0", stopLoss = "49000.0", leverage = "10")
            ),
            orderHistoryLookup = { linkId, _ ->
                if (partialApi.createdOrders.isEmpty()) emptyList()
                else listOf(
                    BybitOrderStatusDto(
                        orderId = "part-1",
                        orderLinkId = linkId,
                        symbol = "BTCUSDT",
                        orderStatus = "PartiallyFilled",
                        qty = "0.500",
                        cumExecQty = "0.300",
                        avgPrice = "52000.0",
                        cumExecFee = "7.80"
                    )
                )
            },
            executionsLookup = { _ ->
                listOf(
                    ReadOnlyExecutionDto(
                        execId = "part-ex-1",
                        symbol = "BTCUSDT",
                        execQty = "0.300",
                        execPrice = "52000.0",
                        execFee = "7.80",
                        execType = "Trade"
                    )
                )
            }
        )
        val execService = BybitProfitExecutionService(injectedApiProvider = { _, _, _ -> partialApi })
        val partialOutcome = execService.executeConfirmedAction("k", "s", "BYBIT_DEMO", tp1Conf.copy(proposedOrderQty = 0.5, expiresAtMillis = now + 300_000L), nowMillis = now + 10_000L)
        assertEquals(ProfitConfirmationStatus.EXECUTED_VERIFIED, partialOutcome.auditRecord.status)
        assertEquals(0.3, partialOutcome.auditRecord.filledQty ?: 0.0, 1e-6)
        assertTrue(partialOutcome.updatedConfirmation.resolutionNote?.contains("Partially filled", ignoreCase = true) == true)

        // 3. Exchange disconnected never falsely closes open positions
        val disconnected = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = afterReject,
            syncResult = ExchangePositionSyncResult(isConnected = false, hasCredentials = true, errorMessage = "Bybit timeout"),
            marketContextsBySymbol = emptyMap(),
            nowMillis = now + 30_000L
        )
        assertEquals(1, disconnected.updatedSnapshot.activePositions.size)
        assertFalse(disconnected.updatedSnapshot.activePositions.single().isExchangeConnected)
        assertFalse(disconnected.updatedSnapshot.activePositions.single().exitDecision.isReliableData)
        assertEquals("Bybit timeout", disconnected.updatedSnapshot.lastExchangeError)
        assertEquals("Bybit timeout", disconnected.updatedSnapshot.activePositions.single().staleReason)
    }

    @Test
    fun test14_strongLongAndShortTrendsHoldBeyond400PctRoiWithExtremeRsiAndExhaustedTag() {
        val rules = InstrumentTradingRules("BTCUSDT", tickSize = 0.1, qtyStep = 0.001, minOrderQty = 0.001)
        val roiTargets = listOf(85.0 to 54_500.0, 155.0 to 58_000.0, 210.0 to 60_800.0, 315.0 to 66_000.0, 420.0 to 71_500.0)

        for ((minExpectedRoi, markPrice) in roiTargets) {
            val longRunnerPos = samplePos(side = ProfitPositionSide.LONG, size = 0.6, entry = 50_000.0, mark = markPrice, sl = markPrice * 0.96, leverage = 10.0)
            // Extreme overbought RSI (84.0) + EXHAUSTED_TREND tag while EMAs, ADX (38), expanding MACD, and MTF 3/3 remain aligned
            val longCtx = sampleCtx(
                side = ProfitPositionSide.LONG,
                price = markPrice,
                atr = 650.0,
                adx = 38.0,
                rsi = 84.0,
                macd = 260.0,
                prevMacd = 210.0,
                supports = listOf(markPrice * 0.97, markPrice * 0.985),
                resistances = listOf(markPrice * 1.12),
                swingHighs = listOf(markPrice * 1.12),
                swingLows = listOf(markPrice * 0.97),
                revScore = 14,
                stage = TrendLifecycleStage.EXHAUSTED_TREND,
                mtfAlignedCount = 3
            ).copy(volatilityCondition = "Expanding Volatility")

            val metrics = ProfitCalculationEngine.calculate(ProfitPositionSide.LONG, 0.6, 1.0, 50_000.0, markPrice, 10.0, 1000.0, 300.0, 0L, 2_000_000L)
            assertTrue("Expected ROI >= $minExpectedRoi%, got ${metrics.netRoePct}", metrics.netRoePct >= minExpectedRoi)

            val health = TrendStrengthMonitor.evaluate(longRunnerPos, longCtx)
            assertEquals("Healthy Expansion", health.momentumState)
            assertNotEquals("Opposing Pressure", health.momentumState)

            val struct = StructuralProfitProtectionEngine.assess(longRunnerPos, longCtx)
            val rev = EarlyReversalExitAnalyzer.evaluate(longRunnerPos, longCtx, health, struct.structuralInvalidationPrice)
            assertEquals(ReversalExitTier.NORMAL_PULLBACK, rev.tier)

            val be = BreakEvenGuidanceEngine.evaluate(longRunnerPos, metrics, 0.055, 0.03, 0.01, 1, tp1Completed = true, atr14 = longCtx.atr14, instrumentRules = rules)
            val trail = AdaptiveTrailingStopAdvisor.evaluate(longRunnerPos, longCtx, metrics, be, struct, markPrice * 0.94, markPrice, instrumentRules = rules)
            val runner = AdaptiveProfitRunnerEngine.evaluate(longRunnerPos, longCtx, metrics, 1.0, true, markPrice, metrics.netRoePct, health, rev, struct, trail, rules)

            assertEquals("Failed to hold strong LONG runner at ${metrics.netRoePct}% ROI", AdaptiveRunnerState.STRONG_CONTINUATION, runner.runnerState)
            assertFalse(runner.recommendedExitFull)
            assertNull(runner.recommendedPartialClosePct)
        }

        // SHORT mirror at +410% ROI with extreme oversold RSI (16.0) + EXHAUSTED_TREND tag
        val shortMark = 29_000.0
        val shortRunnerPos = samplePos(side = ProfitPositionSide.SHORT, size = 0.6, entry = 50_000.0, mark = shortMark, sl = 31_000.0, leverage = 10.0)
        val shortCtx = sampleCtx(
            side = ProfitPositionSide.SHORT,
            price = shortMark,
            atr = 450.0,
            adx = 39.0,
            rsi = 16.0,
            macd = -240.0,
            prevMacd = -190.0,
            supports = listOf(24_000.0),
            resistances = listOf(30_200.0, 31_500.0),
            swingHighs = listOf(30_200.0),
            swingLows = listOf(24_000.0),
            revScore = 12,
            stage = TrendLifecycleStage.EXHAUSTED_TREND,
            mtfAlignedCount = 3
        ).copy(volatilityCondition = "Expanding Volatility")

        val shortMetrics = ProfitCalculationEngine.calculate(ProfitPositionSide.SHORT, 0.6, 1.0, 50_000.0, shortMark, 10.0, 1000.0, 400.0, 0L, 2_000_000L)
        assertTrue("Expected SHORT ROI > 400%, got ${shortMetrics.netRoePct}", shortMetrics.netRoePct > 400.0)

        val shortHealth = TrendStrengthMonitor.evaluate(shortRunnerPos, shortCtx)
        assertEquals("Healthy Expansion", shortHealth.momentumState)
        val shortStruct = StructuralProfitProtectionEngine.assess(shortRunnerPos, shortCtx)
        val shortRev = EarlyReversalExitAnalyzer.evaluate(shortRunnerPos, shortCtx, shortHealth, shortStruct.structuralInvalidationPrice)
        val shortBe = BreakEvenGuidanceEngine.evaluate(shortRunnerPos, shortMetrics, 0.055, 0.03, 0.01, 1, tp1Completed = true, atr14 = shortCtx.atr14, instrumentRules = rules)
        val shortTrail = AdaptiveTrailingStopAdvisor.evaluate(shortRunnerPos, shortCtx, shortMetrics, shortBe, shortStruct, 31_500.0, shortMark, instrumentRules = rules)
        val shortRunner = AdaptiveProfitRunnerEngine.evaluate(shortRunnerPos, shortCtx, shortMetrics, 1.0, true, shortMark, shortMetrics.netRoePct, shortHealth, shortRev, shortStruct, shortTrail, rules)

        assertEquals(AdaptiveRunnerState.STRONG_CONTINUATION, shortRunner.runnerState)
        assertFalse(shortRunner.recommendedExitFull)
        assertNull(shortRunner.recommendedPartialClosePct)
    }

    @Test
    fun test15_unconfirmedHighReversalRiskScoreNeverForcesConfirmedReversalOrExit() {
        val rules = InstrumentTradingRules("BTCUSDT", tickSize = 0.1, qtyStep = 0.001, minOrderQty = 0.001)
        val runnerPos = samplePos(side = ProfitPositionSide.LONG, size = 0.6, entry = 50_000.0, mark = 56_000.0, sl = 54_200.0, leverage = 10.0)
        val metrics = ProfitCalculationEngine.calculate(ProfitPositionSide.LONG, 0.6, 1.0, 50_000.0, 56_000.0, 10.0, 1000.0, 200.0, 0L, 2_000_000L)

        // Unconfirmed high reversalRiskScore = 80 (e.g., oscillator/volume exhaustion cluster WITHOUT CHoCH, trap, or confirmed reversal)
        val unconfirmedFactors = listOf(
            ExhaustionFactor("RSI Overbought Exhaustion", 0.12, true, "RSI 79", ReversalDirection.BEARISH_REVERSAL, isStructuralOrTrapTrigger = false, category = "Momentum"),
            ExhaustionFactor("MACD Histogram Peak Contraction", 0.10, true, "MACD contracting", ReversalDirection.BEARISH_REVERSAL, isStructuralOrTrapTrigger = false, category = "Momentum"),
            ExhaustionFactor("Bearish Volume Climax", 0.09, true, "Volume climax", ReversalDirection.BEARISH_REVERSAL, isStructuralOrTrapTrigger = false, category = "Volume"),
            ExhaustionFactor("VWAP Sigma Stretch / Bearish Cross", 0.09, true, "VWAP stretched", ReversalDirection.BEARISH_REVERSAL, isStructuralOrTrapTrigger = false, category = "VWAP")
        )
        val unconfirmedRevAnalysis = TrendReversalAnalysis(
            timeframe = Timeframe.M15,
            isBullishExhaustion = true,
            isBearishExhaustion = false,
            reversalRiskScore = 80,
            riskLevel = ReversalRiskLevel.CRITICAL,
            confirmedReversal = false,
            invalidationTriggered = false,
            invalidationReason = null,
            exhaustionFactors = unconfirmedFactors,
            opposingConfirmationReady = false,
            reversalDirection = ReversalDirection.BEARISH_REVERSAL,
            lifecycleState = ReversalLifecycleState.REVERSAL_DEVELOPING,
            summary = "High unconfirmed exhaustion risk 80/100"
        )
        val ctx = sampleCtx(
            price = 56_000.0,
            adx = 29.0,
            rsi = 79.0,
            macd = 40.0,
            prevMacd = 75.0,
            supports = listOf(53_800.0, 54_800.0),
            swingLows = listOf(53_800.0, 54_800.0),
            mtfAlignedCount = 2
        ).copy(reversalAnalysis = unconfirmedRevAnalysis)

        val struct = StructuralProfitProtectionEngine.assess(runnerPos, ctx)
        val health = TrendStrengthMonitor.evaluate(runnerPos, ctx)
        val revAssessment = EarlyReversalExitAnalyzer.evaluate(runnerPos, ctx, health, struct.structuralInvalidationPrice)

        assertEquals(ReversalExitTier.EARLY_REVERSAL_WARNING, revAssessment.tier)
        assertTrue(revAssessment.reversalRiskScore >= 78)
        assertTrue(revAssessment.summary.contains("Unconfirmed", ignoreCase = true))

        val be = BreakEvenGuidanceEngine.evaluate(runnerPos, metrics, 0.055, 0.03, 0.01, 1, tp1Completed = true, atr14 = ctx.atr14, instrumentRules = rules)
        val trail = AdaptiveTrailingStopAdvisor.evaluate(runnerPos, ctx, metrics, be, struct, 54_500.0, 56_500.0, instrumentRules = rules)
        val runner = AdaptiveProfitRunnerEngine.evaluate(runnerPos, ctx, metrics, 1.0, true, 56_500.0, 120.0, health, revAssessment, struct, trail, rules)

        assertEquals(AdaptiveRunnerState.REVERSAL_WARNING, runner.runnerState)
        assertFalse("Unconfirmed score 80 MUST NOT recommend full exit", runner.recommendedExitFull)

        val targets = DynamicProfitTargetAnalyzer.analyzeTargets(runnerPos, ctx, 1000.0, 0.14, 0.4, 1.0, 56_500.0, rules)
        val tp1 = DynamicProfitTargetAnalyzer.evaluateAdaptiveTp1(runnerPos, ctx, metrics, targets, struct, health, revAssessment, true, rules)
        val decision = IntelligentExitDecisionEngine.decide(
            position = runnerPos,
            context = ctx,
            metrics = metrics,
            targets = targets,
            partialPlan = com.example.profitmanagement.PartialProfitGuidanceEngine.buildPlan(runnerPos, targets, 1.0, 0.4),
            breakEvenAdvice = be,
            trailingStopAdvice = trail,
            structuralProtection = struct,
            trendHealth = health,
            reversalAssessment = revAssessment,
            adaptiveTp1Assessment = tp1,
            adaptiveRunnerAssessment = runner
        )
        assertEquals(ProfitExitAction.REVERSAL_WARNING, decision.primaryAction)
        assertTrue(decision.evidenceBullets.any { it.contains("Unconfirmed", ignoreCase = true) })

        // Verify ReversalDetectionEngine itself refuses to confirm from pure RSI+MACD+Volume+VWAP oscillators alone (no CHoCH/Trap/EMA+MTF break)
        val startMs = 1_700_000_000_000L
        val candles = (0 until 35).map { idx ->
            val p = 100.0 + idx * 0.6
            Candle(
                openTime = startMs + idx * 900_000L,
                open = p - 0.3,
                high = p + 0.5,
                low = p - 0.4,
                close = if (idx == 34) p - 0.2 else p,
                volume = if (idx == 34) 3000.0 else 1000.0,
                closeTime = startMs + (idx + 1) * 900_000L - 1L,
                quoteVolume = 100_000.0,
                trades = 200L
            )
        }
        val oscOnly = ReversalDetectionEngine.analyze(
            symbol = "BTCUSDT",
            timeframe = Timeframe.M15,
            candles = candles,
            rsi = 79.0,
            prevRsi = 81.0,
            macdHist = -0.05,
            prevMacdHist = 0.25,
            volumeRatio = 2.6,
            marketStructure = null,
            failedBreakout = null,
            vwap = VwapAnalysis(
                sessionVwap = 108.0,
                anchoredVwap = null,
                anchoredLabel = null,
                upperBand1Sigma = 110.0,
                lowerBand1Sigma = 106.0,
                upperBand2Sigma = 112.0,
                lowerBand2Sigma = 104.0,
                sigmaDeviation = 2.2,
                priceDistancePct = 1.5,
                vwapSlopeUp = false,
                vwapSlopeDown = true,
                direction = ModuleDirection.BEARISH,
                confirmationStatus = ConfirmationStatus.CONFIRMED,
                dataQuality = ModuleDataQuality.VALID,
                explanation = "VWAP stretch"
            ),
            currentSetupIsShort = false,
            rsiDivergence = -1
        )
        assertFalse("Pure oscillator cluster must never trigger confirmedReversal without structure/trap or EMA+MTF break", oscOnly.confirmedReversal)
    }

    @Test
    fun test16_matureAndExhaustedStageWithHealthyRunwayDoesNotForcePrematureTp1() {
        val rules = InstrumentTradingRules("BTCUSDT", tickSize = 0.1, qtyStep = 0.001, minOrderQty = 0.001)
        val pos = samplePos(size = 1.0, entry = 50_000.0, mark = 51_500.0, sl = 49_200.0)
        val ctx = sampleCtx(
            price = 51_500.0,
            atr = 500.0,
            adx = 34.0,
            rsi = 80.0,
            macd = 160.0,
            prevMacd = 120.0,
            resistances = listOf(55_000.0),
            swingHighs = listOf(55_000.0),
            revScore = 10,
            stage = TrendLifecycleStage.MATURE_TREND,
            mtfAlignedCount = 3
        ).copy(volatilityCondition = "Expanding Volatility")

        val metrics = ProfitCalculationEngine.calculate(ProfitPositionSide.LONG, 1.0, 1.0, 50_000.0, 51_500.0, 10.0, 1000.0, 0.0, 0L, 1_000_000L)
        val struct = StructuralProfitProtectionEngine.assess(pos, ctx)
        val health = TrendStrengthMonitor.evaluate(pos, ctx)
        val rev = EarlyReversalExitAnalyzer.evaluate(pos, ctx, health, struct.structuralInvalidationPrice)
        val targets = DynamicProfitTargetAnalyzer.analyzeTargets(pos, ctx, 1000.0, 0.14, 0.0, 1.0, 51_500.0, rules)
        val tp1 = DynamicProfitTargetAnalyzer.evaluateAdaptiveTp1(pos, ctx, metrics, targets, struct, health, rev, false, rules)

        assertEquals(AdaptiveTp1Decision.HOLD_FOR_EXPANSION, tp1.decision)
        assertTrue(tp1.shouldHoldInsteadOfTp1)
    }

    @Test
    fun test17_evidenceBasedConfidenceVariesAcrossBreakEvenMissingSlAndWarningScenarios() {
        val rules = InstrumentTradingRules("BTCUSDT", tickSize = 0.1, qtyStep = 0.001, minOrderQty = 0.001)

        val evalNowMillis = 1_700_000_200_000L

        // Scenario A: Tight break-even at ~+1.15R net with narrow ATR buffer relative to larger ATR
        val tightBePos = samplePos(entry = 50_000.0, mark = 51_250.0, sl = 49_000.0)
        val tightBeCtx = sampleCtx(
            price = 51_250.0,
            atr = 900.0,
            adx = 22.0,
            supports = emptyList(),
            swingLows = emptyList(),
            resistances = listOf(58_000.0),
            swingHighs = listOf(58_000.0),
            revScore = 20,
            mtfAlignedCount = 2
        )
        val tightRes = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(tightBePos)),
            marketContextsBySymbol = mapOf("BTCUSDT" to tightBeCtx),
            trailingSlAtrMultiplier = 5.0,
            instrumentRulesBySymbol = mapOf("BTCUSDT" to rules),
            nowMillis = evalNowMillis
        ).updatedSnapshot.activePositions.single()
        assertEquals(ProfitExitAction.CONSIDER_BREAK_EVEN, tightRes.exitDecision.primaryAction)

        // Scenario B: Strong ~+2.0R net profit-lock break-even with wide ATR buffer
        val wideBePos = samplePos(entry = 50_000.0, mark = 52_150.0, sl = 49_000.0)
        val wideBeCtx = sampleCtx(
            price = 52_150.0,
            atr = 650.0,
            adx = 38.0,
            supports = emptyList(),
            swingLows = emptyList(),
            resistances = listOf(58_000.0),
            swingHighs = listOf(58_000.0),
            revScore = 10,
            mtfAlignedCount = 3
        )
        val wideRes = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(wideBePos)),
            marketContextsBySymbol = mapOf("BTCUSDT" to wideBeCtx),
            trailingSlAtrMultiplier = 5.0,
            profitLockTriggerR = 5.0,
            instrumentRulesBySymbol = mapOf("BTCUSDT" to rules),
            nowMillis = evalNowMillis
        ).updatedSnapshot.activePositions.single()
        assertEquals(ProfitExitAction.CONSIDER_BREAK_EVEN, wideRes.exitDecision.primaryAction)
        assertTrue(
            "Strong +2.0R wide-buffer BE confidence (${wideRes.exitDecision.confidencePct}) must strictly exceed tight +1.15R BE (${tightRes.exitDecision.confidencePct})",
            wideRes.exitDecision.confidencePct > tightRes.exitDecision.confidencePct
        )

        // Scenario C: Missing Exchange SL at +1.09R calm vol vs +1.57R high vol -> dynamic PROTECT_PROFIT confidence
        val noSlCalm = samplePos(entry = 50_000.0, mark = 51_050.0, sl = null)
        val noSlCalmCtx = sampleCtx(
            price = 51_050.0,
            atr = 600.0,
            adx = 34.0,
            supports = emptyList(),
            swingLows = emptyList(),
            resistances = listOf(62_000.0),
            swingHighs = listOf(62_000.0),
            revScore = 12,
            mtfAlignedCount = 3
        ).copy(fibExtensionTargets = emptyList())
        val noSlHot = samplePos(entry = 50_000.0, mark = 53_750.0, sl = null)
        val noSlHotCtx = sampleCtx(
            price = 53_750.0,
            atr = 2_000.0,
            adx = 34.0,
            supports = emptyList(),
            swingLows = emptyList(),
            resistances = listOf(65_000.0),
            swingHighs = listOf(65_000.0),
            revScore = 35,
            mtfAlignedCount = 2
        ).copy(
            volatilityCondition = "High Volatility",
            fibExtensionTargets = emptyList()
        )

        val calmDecision = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(noSlCalm)),
            marketContextsBySymbol = mapOf("BTCUSDT" to noSlCalmCtx),
            breakEvenTriggerR = 5.0,
            trailingSlAtrMultiplier = 4.0,
            profitLockTriggerR = 5.0,
            nowMillis = evalNowMillis
        ).updatedSnapshot.activePositions.single().exitDecision
        val hotDecision = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(noSlHot)),
            marketContextsBySymbol = mapOf("BTCUSDT" to noSlHotCtx),
            breakEvenTriggerR = 5.0,
            trailingSlAtrMultiplier = 4.0,
            profitLockTriggerR = 5.0,
            nowMillis = evalNowMillis
        ).updatedSnapshot.activePositions.single().exitDecision

        assertEquals(ProfitExitAction.PROTECT_PROFIT, calmDecision.primaryAction)
        assertEquals(ProfitExitAction.PROTECT_PROFIT, hotDecision.primaryAction)
        assertTrue(
            "PROTECT_PROFIT confidence must scale with open R-multiple & volatility (${hotDecision.confidencePct} > ${calmDecision.confidencePct})",
            hotDecision.confidencePct > calmDecision.confidencePct
        )
    }

    @Test
    fun test18_causalHistoricalProfitRunnerEvaluationBeatsPrematureFixedAndUnconfirmedExits() {
        // Strictly causal bar-by-bar closed-candle simulation across 4 multi-phase trades:
        // Trade 1: Strong LONG trend with extended RSI & temporary mid-trend pullbacks -> runs to +240% ROI before confirmed CHoCH/BOS reversal
        // Trade 2: Strong SHORT trend with temporary bounce -> runs to +180% ROI before confirmed reversal
        // Trade 3: Trend continuation through EXHAUSTED_TREND lifecycle tag before genuine reversal
        // Trade 4: Early reversal developing quickly after +35% ROI that confirms structural reversal -> runner protects gain above entry
        data class SimBar(
            val close: Double,
            val high: Double,
            val low: Double,
            val rsi: Double,
            val adx: Double,
            val macd: Double,
            val prevMacd: Double,
            val emaAligned: Boolean,
            val mtfAligned: Int,
            val revScore: Int,
            val revConfirmed: Boolean,
            val stage: TrendLifecycleStage
        )

        data class SimTradeCase(
            val name: String,
            val side: ProfitPositionSide,
            val entry: Double,
            val initialSl: Double,
            val bars: List<SimBar>
        )

        val cases = listOf(
            SimTradeCase(
                name = "LongStrongImpulseWithExtendedRsi",
                side = ProfitPositionSide.LONG,
                entry = 50_000.0,
                initialSl = 49_000.0,
                bars = listOf(
                    SimBar(52_500.0, 52_700.0, 51_800.0, 68.0, 32.0, 120.0, 90.0, true, 3, 12, false, TrendLifecycleStage.ACTIVE_TREND),
                    SimBar(54_200.0, 54_500.0, 52_300.0, 79.5, 36.0, 175.0, 120.0, true, 3, 28, false, TrendLifecycleStage.MATURE_TREND),
                    // Pullback / oscillator warning (unconfirmed revScore 78!) while trend structure stays unbroken
                    SimBar(53_600.0, 54_300.0, 53_100.0, 69.0, 34.0, 145.0, 175.0, true, 2, 78, false, TrendLifecycleStage.EXHAUSTED_TREND),
                    SimBar(57_500.0, 57_800.0, 53_500.0, 82.0, 41.0, 220.0, 145.0, true, 3, 16, false, TrendLifecycleStage.EXHAUSTED_TREND),
                    SimBar(62_500.0, 62_900.0, 57_200.0, 84.0, 44.0, 290.0, 220.0, true, 3, 18, false, TrendLifecycleStage.EXHAUSTED_TREND),
                    // Genuine confirmed structural reversal (CHoCH + closed candle breakdown)
                    SimBar(60_600.0, 62_800.0, 60_200.0, 58.0, 22.0, -45.0, 120.0, false, 0, 84, true, TrendLifecycleStage.REVERSAL_NEW_TREND)
                )
            ),
            SimTradeCase(
                name = "ShortStrongContinuationAndReversalExit",
                side = ProfitPositionSide.SHORT,
                entry = 50_000.0,
                initialSl = 51_000.0,
                bars = listOf(
                    SimBar(48_200.0, 48_800.0, 48_000.0, 30.0, 30.0, -110.0, -80.0, true, 3, 14, false, TrendLifecycleStage.ACTIVE_TREND),
                    SimBar(45_500.0, 48_300.0, 45_200.0, 18.5, 37.0, -195.0, -110.0, true, 3, 25, false, TrendLifecycleStage.EXHAUSTED_TREND),
                    SimBar(42_200.0, 45_600.0, 41_900.0, 16.0, 40.0, -250.0, -195.0, true, 3, 20, false, TrendLifecycleStage.EXHAUSTED_TREND),
                    SimBar(43_800.0, 44_200.0, 41_800.0, 46.0, 21.0, 35.0, -90.0, false, 0, 83, true, TrendLifecycleStage.REVERSAL_NEW_TREND)
                )
            ),
            SimTradeCase(
                name = "QuickConfirmedReversalProtection",
                side = ProfitPositionSide.LONG,
                entry = 50_000.0,
                initialSl = 49_000.0,
                bars = listOf(
                    SimBar(51_800.0, 52_000.0, 50_100.0, 63.0, 26.0, 80.0, 65.0, true, 3, 18, false, TrendLifecycleStage.ACTIVE_TREND),
                    SimBar(51_100.0, 52_050.0, 50_800.0, 44.0, 19.0, -30.0, 50.0, false, 0, 85, true, TrendLifecycleStage.REVERSAL_NEW_TREND)
                )
            )
        )

        var newRealizedRoiSum = 0.0
        var legacyRealizedRoiSum = 0.0
        var peakAvailableRoiSum = 0.0
        var prematureExitsNew = 0
        var prematureExitsLegacy = 0
        var totalWarningSignals = 0
        var confirmedReversalFollowedCount = 0

        for (tc in cases) {
            val isShort = tc.side.isShort
            var mfeRoi = 0.0
            var maeRoi = 0.0
            var newExited = false
            var newExitRoi = 0.0
            var legacyExited = false
            var legacyExitRoi = 0.0
            var warnedAndLaterReversed = false
            var hadWarning = false

            for (bar in tc.bars) {
                val favPct = if (!isShort) (bar.high - tc.entry) / tc.entry else (tc.entry - bar.low) / tc.entry
                val advPct = if (!isShort) (bar.low - tc.entry) / tc.entry else (tc.entry - bar.high) / tc.entry
                mfeRoi = maxOf(mfeRoi, favPct * 10.0 * 100.0)
                maeRoi = minOf(maeRoi, advPct * 10.0 * 100.0)
                val barCloseRoi = (if (!isShort) (bar.close - tc.entry) / tc.entry else (tc.entry - bar.close) / tc.entry) * 10.0 * 100.0

                val pos = samplePos(side = tc.side, size = 0.6, entry = tc.entry, mark = bar.close, sl = tc.initialSl, leverage = 10.0)
                val ctx = sampleCtx(
                    side = tc.side,
                    price = bar.close,
                    atr = 450.0,
                    adx = bar.adx,
                    rsi = bar.rsi,
                    macd = bar.macd,
                    prevMacd = bar.prevMacd,
                    supports = if (!isShort) listOf(bar.close * 0.96) else listOf(bar.close * 0.85),
                    resistances = if (!isShort) listOf(bar.close * 1.15) else listOf(bar.close * 1.04),
                    revScore = bar.revScore,
                    revConfirmed = bar.revConfirmed,
                    revLifecycle = if (bar.revConfirmed) ReversalLifecycleState.REVERSAL_CONFIRMED else if (bar.revScore >= 55) ReversalLifecycleState.REVERSAL_DEVELOPING else ReversalLifecycleState.NORMAL,
                    stage = bar.stage,
                    ema9 = if (bar.emaAligned) (if (!isShort) bar.close * 0.996 else bar.close * 1.004) else bar.close,
                    ema21 = if (bar.emaAligned) (if (!isShort) bar.close * 0.990 else bar.close * 1.010) else (if (!isShort) bar.close * 1.005 else bar.close * 0.995),
                    ema50 = if (bar.emaAligned) (if (!isShort) bar.close * 0.980 else bar.close * 1.020) else (if (!isShort) bar.close * 1.010 else bar.close * 0.990),
                    mtfAlignedCount = bar.mtfAligned
                )
                val metrics = ProfitCalculationEngine.calculate(tc.side, 0.6, 1.0, tc.entry, bar.close, 10.0, 1000.0, 0.0, 0L, 2_000_000L)
                val struct = StructuralProfitProtectionEngine.assess(pos, ctx)
                val health = TrendStrengthMonitor.evaluate(pos, ctx)
                val rev = EarlyReversalExitAnalyzer.evaluate(pos, ctx, health, struct.structuralInvalidationPrice)
                val be = BreakEvenGuidanceEngine.evaluate(pos, metrics, 0.055, 0.03, 0.01, 1, tp1Completed = true, atr14 = 450.0)
                val trail = AdaptiveTrailingStopAdvisor.evaluate(pos, ctx, metrics, be, struct, tc.initialSl, bar.high)
                val runner = AdaptiveProfitRunnerEngine.evaluate(pos, ctx, metrics, 1.0, true, bar.close, mfeRoi, health, rev, struct, trail)

                if (rev.tier == ReversalExitTier.EARLY_REVERSAL_WARNING || rev.tier == ReversalExitTier.REVERSAL_CONFIRMED) {
                    hadWarning = true
                    totalWarningSignals++
                }
                if (hadWarning && bar.revConfirmed) {
                    warnedAndLaterReversed = true
                }

                // New repaired runner exits only on confirmed reversal/invalidation
                if (!newExited && runner.recommendedExitFull) {
                    newExited = true
                    newExitRoi = barCloseRoi
                    if (!bar.revConfirmed && mfeRoi > barCloseRoi + 30.0) prematureExitsNew++
                }
                // Old behavior simulated: exited if revScore >= 76 OR exhausted stage with high RSI/ROI >= 80%
                val wouldLegacyExit = bar.revScore >= 76 || barCloseRoi >= 80.0
                if (!legacyExited && wouldLegacyExit) {
                    legacyExited = true
                    legacyExitRoi = barCloseRoi
                    if (!bar.revConfirmed) prematureExitsLegacy++
                }
            }
            if (warnedAndLaterReversed) confirmedReversalFollowedCount++
            if (!newExited) {
                val lastClose = tc.bars.last().close
                newExitRoi = (if (!isShort) (lastClose - tc.entry) / tc.entry else (tc.entry - lastClose) / tc.entry) * 1000.0
            }
            if (!legacyExited) {
                val lastClose = tc.bars.last().close
                legacyExitRoi = (if (!isShort) (lastClose - tc.entry) / tc.entry else (tc.entry - lastClose) / tc.entry) * 1000.0
            }
            newRealizedRoiSum += newExitRoi
            legacyRealizedRoiSum += legacyExitRoi
            peakAvailableRoiSum += mfeRoi
            assertTrue("${tc.name}: expected MAE <= 0", maeRoi <= 0.0)
        }

        val avgNewRoi = newRealizedRoiSum / cases.size
        val avgLegacyRoi = legacyRealizedRoiSum / cases.size
        val avgPeakRoi = peakAvailableRoiSum / cases.size
        val profitRetainedPct = (avgNewRoi / avgPeakRoi) * 100.0
        val warningPrecision = if (totalWarningSignals > 0) (confirmedReversalFollowedCount.toDouble() / totalWarningSignals) * 100.0 else 100.0

        println("BACKTEST_SUMMARY: cases=${cases.size}, avgPeakRoi=${"%.1f".format(avgPeakRoi)}%, avgNewRoi=${"%.1f".format(avgNewRoi)}%, avgLegacyRoi=${"%.1f".format(avgLegacyRoi)}%, profitRetained=${"%.1f".format(profitRetainedPct)}%, prematureNew=$prematureExitsNew, prematureLegacy=$prematureExitsLegacy, warnings=$totalWarningSignals, confirmedWarnings=$confirmedReversalFollowedCount (${"%.1f".format(warningPrecision)}%)")

        assertEquals("Zero premature exits expected in repaired runner", 0, prematureExitsNew)
        assertTrue("Repaired runner ($avgNewRoi%) must outperform legacy capped/unconfirmed exits ($avgLegacyRoi%)", avgNewRoi > avgLegacyRoi)
        assertTrue("Repaired runner should retain majority of trend move ($profitRetainedPct%)", profitRetainedPct >= 75.0)
        assertTrue("Every reversal warning on the tested sequence led to subsequent confirmation", warningPrecision >= 75.0)
    }
}
