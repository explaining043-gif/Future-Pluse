package com.example

import com.example.analysis.RiskManagementEngine
import com.example.model.BotConfig
import com.example.model.HighAccuracyDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RiskManagementEngineTest {

    @Test
    fun noTradeReturnsNullPlan() {
        val plan = RiskManagementEngine.buildNetTradePlan(
            decision = HighAccuracyDecision.NO_TRADE,
            entryPrice = 60000.0,
            atr = 300.0,
            supports = listOf(59200.0),
            resistances = listOf(61200.0),
            fundingRate = 0.0001,
            config = BotConfig()
        )
        assertNull(plan)
    }

    @Test
    fun longAndShortNetPlansComputeStructuralStopsTargetsPositionSizeAndFriction() {
        val cfg = BotConfig(
            accountEquityUsd = 10_000.0,
            riskPerTradePct = 1.0,
            leverage = 10,
            atrSlMultiplier = 1.5,
            takerFeeRatePct = 0.05,
            slippagePct = 0.03,
            estimatedFundingCostPct = 0.01
        )

        val longPlan = RiskManagementEngine.buildNetTradePlan(
            decision = HighAccuracyDecision.CONFIRMED_LONG,
            entryPrice = 50_000.0,
            atr = 400.0,
            supports = listOf(49_400.0),
            resistances = listOf(51_500.0),
            fundingRate = 0.0002,
            config = cfg
        )
        assertNotNull(longPlan)
        longPlan!!
        assertTrue(longPlan.stopLoss < longPlan.entryPrice)
        assertTrue(longPlan.takeProfit1 > longPlan.entryPrice)
        assertTrue(longPlan.takeProfit2 > longPlan.takeProfit1)
        assertTrue(longPlan.takeProfit3 > longPlan.takeProfit2)
        assertEquals(1.5, longPlan.grossRiskRewardTp1, 0.01)
        assertEquals(2.5, longPlan.grossRiskRewardTp2, 0.01)
        assertTrue("Net R:R must be < gross R:R due to fees/slippage/funding", longPlan.netRiskRewardTp2 < longPlan.grossRiskRewardTp2)
        assertTrue(longPlan.notionalUsd <= cfg.accountEquityUsd * cfg.leverage + 1e-6)
        assertTrue(longPlan.positionSizeUnits > 0.0)
        assertTrue(longPlan.requiredMarginUsd > 0.0)
        assertTrue(longPlan.estLiquidationPrice < longPlan.entryPrice)

        val shortPlan = RiskManagementEngine.buildNetTradePlan(
            decision = HighAccuracyDecision.CONFIRMED_SHORT,
            entryPrice = 50_000.0,
            atr = 400.0,
            supports = listOf(48_500.0),
            resistances = listOf(50_650.0),
            fundingRate = -0.0002,
            config = cfg
        )
        assertNotNull(shortPlan)
        shortPlan!!
        assertTrue(shortPlan.stopLoss > shortPlan.entryPrice)
        assertTrue(shortPlan.takeProfit1 < shortPlan.entryPrice)
        assertTrue(shortPlan.takeProfit2 < shortPlan.takeProfit1)
        assertTrue(shortPlan.takeProfit3 < shortPlan.takeProfit2)
        assertTrue(shortPlan.estLiquidationPrice > shortPlan.entryPrice)
    }

    @Test
    fun highFrictionDegradesNetRiskRewardBelowThreshold() {
        val lowFee = RiskManagementEngine.buildNetTradePlan(
            decision = HighAccuracyDecision.CONFIRMED_LONG,
            entryPrice = 100.0,
            atr = 0.8,
            supports = emptyList(),
            resistances = emptyList(),
            fundingRate = 0.0001,
            config = BotConfig(takerFeeRatePct = 0.02, slippagePct = 0.01)
        )!!
        val highFee = RiskManagementEngine.buildNetTradePlan(
            decision = HighAccuracyDecision.CONFIRMED_LONG,
            entryPrice = 100.0,
            atr = 0.8,
            supports = emptyList(),
            resistances = emptyList(),
            fundingRate = 0.003,
            config = BotConfig(takerFeeRatePct = 0.20, slippagePct = 0.25)
        )!!

        assertTrue(highFee.netRiskRewardTp2 < lowFee.netRiskRewardTp2)
        assertTrue(highFee.netRiskRewardTp2 < 1.5)
    }
}
