package com.example

import com.example.model.AutoExchangeEnvironment
import com.example.model.AutoExchangeId
import com.example.model.ExchangeAccountRiskUi
import com.example.model.GranularTradePermissions
import com.example.model.MarketEmergencyUi
import com.example.model.PortfolioRiskUi
import com.example.model.SystemHealthComponentUi
import com.example.model.SystemHealthUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstitutionalCommandCenterTest {

    @Test
    fun `default granular permissions are strictly Advisory Only`() {
        val perms = GranularTradePermissions.ADVISORY_ONLY
        assertFalse(perms.allowPartialTp)
        assertFalse(perms.allowSlAdjustment)
        assertFalse(perms.allowBreakEven)
        assertFalse(perms.allowTrailingSl)
        assertFalse(perms.allowFullExit)
        assertFalse(perms.hasAnyAutoPermission)
        assertEquals(0, perms.enabledCount)
        assertEquals("ADVISORY_ONLY", perms.modeLabel)
        assertEquals("ADVISORY ONLY", perms.modeDisplayName)
    }

    @Test
    fun `partial and full auto permission modes resolve accurately`() {
        val partial = GranularTradePermissions(allowBreakEven = true, allowTrailingSl = true)
        assertTrue(partial.hasAnyAutoPermission)
        assertEquals(2, partial.enabledCount)
        assertEquals("PARTIAL_AUTO", partial.modeLabel)

        val full = GranularTradePermissions(
            allowPartialTp = true,
            allowSlAdjustment = true,
            allowBreakEven = true,
            allowTrailingSl = true,
            allowFullExit = true
        )
        assertEquals(5, full.enabledCount)
        assertEquals("FULL_AUTO", full.modeLabel)
    }

    @Test
    fun `portfolio risk keeps Binance and Bybit account summaries strictly separate`() {
        val binance = ExchangeAccountRiskUi(
            exchange = AutoExchangeId.BINANCE,
            environment = AutoExchangeEnvironment.TESTNET,
            connected = true,
            openPositionsCount = 1,
            longPositionsCount = 1,
            shortPositionsCount = 0,
            grossNotionalUsd = 1000.0,
            accountEquityUsd = 5000.0,
            availableMarginUsd = 4000.0,
            usedMarginUsd = 1000.0,
            avgLeverage = 10.0,
            maxPositionLeverage = 10.0,
            unrealizedPnlUsd = 50.0,
            estimatedDrawdownPct = null,
            liquidationProximityWarning = false
        )
        val bybit = ExchangeAccountRiskUi(
            exchange = AutoExchangeId.BYBIT,
            environment = AutoExchangeEnvironment.DEMO,
            connected = true,
            openPositionsCount = 1,
            longPositionsCount = 0,
            shortPositionsCount = 1,
            grossNotionalUsd = 2000.0,
            accountEquityUsd = 8000.0,
            availableMarginUsd = 6000.0,
            usedMarginUsd = 2000.0,
            avgLeverage = 20.0,
            maxPositionLeverage = 20.0,
            unrealizedPnlUsd = -30.0,
            estimatedDrawdownPct = 0.37,
            liquidationProximityWarning = false
        )
        val pr = PortfolioRiskUi(accounts = listOf(binance, bybit), totalOpenPositions = 2)
        assertEquals(2, pr.accounts.size)
        assertEquals(5000.0, pr.accounts[0].accountEquityUsd!!, 0.01)
        assertEquals(8000.0, pr.accounts[1].accountEquityUsd!!, 0.01)
    }

    @Test
    fun `emergency model enforces SL preservation invariants`() {
        val em = MarketEmergencyUi(level = "EMERGENCY", suspendNewEntries = true)
        assertTrue(em.isAlertActive)
        assertTrue(em.preserveExistingSlTp)
        assertTrue(em.neverAutoCloseWithoutPermission)
    }

    @Test
    fun `system health keeps unmeasured latency null`() {
        val comp = SystemHealthComponentUi(
            id = "BINANCE_API",
            label = "Binance API",
            status = "HEALTHY",
            latencyMs = null
        )
        val health = SystemHealthUi(overallStatus = "HEALTHY", components = listOf(comp))
        assertNull(health.components.first().latencyMs)
    }
}
