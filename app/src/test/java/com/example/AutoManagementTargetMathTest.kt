package com.example

import com.example.model.AiTargetBadgeKind
import com.example.model.AiTargetSnapshot
import com.example.model.AutoExchangeEnvironment
import com.example.model.AutoExchangeId
import com.example.model.AutoManagementDashboardState
import com.example.model.AutoManagementSettings
import com.example.model.AutoManagementTargetMath
import com.example.model.ManagedPositionItem
import com.example.model.PositionTargetTrackingState
import com.example.model.SmartSlStatus
import com.example.model.TrendStatusLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoManagementTargetMathTest {

    private fun basePos(
        side: String = "LONG",
        entry: Double = 100.0,
        mark: Double = 105.0,
        exSl: Double? = 95.0,
        exTp: Double? = 110.0,
        slConfirmed: Boolean = true,
        tpConfirmed: Boolean = true,
        suggestedSl: Double? = null,
        profitLock: Boolean = false,
        breakEven: Boolean = false,
        trailing: Double? = null,
        smartState: String? = null,
        failureReason: String? = null,
        trendBias: String? = "BULLISH",
        trendStrength: Double? = 75.0,
        reversalRisk: Double? = 20.0
    ) = ManagedPositionItem(
        positionKey = "BYBIT:DEMO:BTCUSDT:$side:0",
        exchange = AutoExchangeId.BYBIT,
        environment = AutoExchangeEnvironment.DEMO,
        symbol = "BTCUSDT",
        side = side,
        entryPrice = entry,
        markPrice = mark,
        confirmedRemainingQty = 1.0,
        originalAuthorizedQty = 1.0,
        exchangeStopLoss = exSl,
        exchangeTakeProfit = exTp,
        slConfirmed = slConfirmed,
        tpConfirmed = tpConfirmed,
        suggestedSl = suggestedSl,
        profitLockActive = profitLock,
        breakEvenActivated = breakEven,
        trailingStopPrice = trailing,
        smartState = smartState,
        protectionFailureReason = failureReason,
        trendBias = trendBias,
        trendStrength = trendStrength,
        reversalRisk = reversalRisk
    )

    @Test
    fun longProgressClampedBelow100UntilConfirmed() {
        val near = AutoManagementTargetMath.computeTargetProgress("LONG", 100.0, 112.0, 110.0, false)
        assertTrue(near.isValid)
        assertEquals(0.99f, near.progressFraction, 0.0001f)
        assertFalse(near.isCompleted)
        assertTrue(near.isTargetNear)

        val hit = AutoManagementTargetMath.computeTargetProgress("LONG", 100.0, 112.0, 110.0, true)
        assertEquals(1f, hit.progressFraction, 0.0001f)
        assertEquals(100.0, hit.progressPct, 0.001)
        assertTrue(hit.isCompleted)
        assertFalse(hit.isTargetNear)
    }

    @Test
    fun shortProgressMovesCorrectDirection() {
        val mid = AutoManagementTargetMath.computeTargetProgress("SHORT", 100.0, 95.0, 90.0, false)
        assertTrue(mid.isValid)
        assertEquals(0.5f, mid.progressFraction, 0.001f)
        assertEquals(5.0, mid.distanceRemaining, 0.001)
        assertFalse(mid.isTargetNear)

        val near = AutoManagementTargetMath.computeTargetProgress("SHORT", 100.0, 91.0, 90.0, false)
        assertEquals(0.9f, near.progressFraction, 0.001f)
        assertTrue(near.isTargetNear)
        assertFalse(near.isCompleted)
    }

    @Test
    fun targetProgressHandlesMissingOrInvalidTarget() {
        val missing = AutoManagementTargetMath.computeTargetProgress("LONG", 100.0, 102.0, null, false)
        assertFalse(missing.isValid)
        assertEquals(0f, missing.progressFraction, 0.0001f)
    }

    @Test
    fun classifyTargetChangeDetectsNewUpdatedAndSuppressesNoise() {
        val first = AutoManagementTargetMath.classifyTargetChange(null, 100.0, "Breakout", "AI", 1000L)
        assertEquals(AiTargetBadgeKind.NEW_TARGET, first?.badgeKind)
        assertNull(first?.previousPrice)

        // 0.02% diff -> noise suppressed
        val noise = AutoManagementTargetMath.classifyTargetChange(first, 100.02, "No change", "AI", 2000L)
        assertEquals(100.0, noise?.currentPrice ?: 0.0, 0.0001)
        assertEquals(AiTargetBadgeKind.NEW_TARGET, noise?.badgeKind)

        // 2% diff -> UPDATED_TARGET preserving previousPrice
        val updated = AutoManagementTargetMath.classifyTargetChange(first, 102.0, "Momentum expanded", "AI", 3000L)
        assertEquals(AiTargetBadgeKind.UPDATED_TARGET, updated?.badgeKind)
        assertEquals(100.0, updated?.previousPrice ?: 0.0, 0.0001)
        assertEquals(102.0, updated?.currentPrice ?: 0.0, 0.0001)
        assertFalse(updated?.acknowledged ?: true)
    }

    @Test
    fun aiTpMatchDoesNotConfuseUnmatchedRecommendation() {
        assertTrue(AutoManagementTargetMath.isAiTpMatchedOnExchange(110.0, 110.1))
        assertFalse(AutoManagementTargetMath.isAiTpMatchedOnExchange(115.0, 110.0))
        assertFalse(AutoManagementTargetMath.isAiTpMatchedOnExchange(110.0, null))
    }

    @Test
    fun classifySlStatusCoversAllSevenStates() {
        assertEquals(
            SmartSlStatus.SL_PROTECTION_ERROR,
            AutoManagementTargetMath.classifySlStatus(basePos(exSl = null, suggestedSl = null))
        )
        assertEquals(
            SmartSlStatus.SL_PROTECTION_ERROR,
            AutoManagementTargetMath.classifySlStatus(basePos(failureReason = "Bybit rejected SL"))
        )
        assertEquals(
            SmartSlStatus.SL_UPDATE_PENDING,
            AutoManagementTargetMath.classifySlStatus(basePos(exSl = null, suggestedSl = 96.0))
        )
        assertEquals(
            SmartSlStatus.PROFIT_LOCK_ACTIVE,
            AutoManagementTargetMath.classifySlStatus(basePos(profitLock = true))
        )
        assertEquals(
            SmartSlStatus.BREAK_EVEN_ACTIVE,
            AutoManagementTargetMath.classifySlStatus(basePos(breakEven = true))
        )
        assertEquals(
            SmartSlStatus.TRAILING_ACTIVE,
            AutoManagementTargetMath.classifySlStatus(basePos(trailing = 98.5))
        )
        assertEquals(
            SmartSlStatus.SL_CONFIRMED,
            AutoManagementTargetMath.classifySlStatus(basePos(slConfirmed = true))
        )
        assertEquals(
            SmartSlStatus.INITIAL_SL,
            AutoManagementTargetMath.classifySlStatus(basePos(slConfirmed = false))
        )
    }

    @Test
    fun plannedSlTighterDirectionSafeForLongAndShort() {
        assertTrue(AutoManagementTargetMath.isPlannedSlTighter(basePos(side = "LONG", exSl = 95.0, suggestedSl = 98.0)))
        assertFalse(AutoManagementTargetMath.isPlannedSlTighter(basePos(side = "LONG", exSl = 95.0, suggestedSl = 92.0)))

        assertTrue(AutoManagementTargetMath.isPlannedSlTighter(basePos(side = "SHORT", exSl = 105.0, suggestedSl = 102.0)))
        assertFalse(AutoManagementTargetMath.isPlannedSlTighter(basePos(side = "SHORT", exSl = 105.0, suggestedSl = 108.0)))
    }

    @Test
    fun trendStatusAndEngineStatusClassifiers() {
        assertEquals(TrendStatusLabel.STRONG, AutoManagementTargetMath.classifyTrendStatus(basePos(trendStrength = 80.0, reversalRisk = 15.0)))
        assertEquals(TrendStatusLabel.HEALTHY, AutoManagementTargetMath.classifyTrendStatus(basePos(trendStrength = 55.0, reversalRisk = 25.0)))
        assertEquals(TrendStatusLabel.WEAKENING, AutoManagementTargetMath.classifyTrendStatus(basePos(trendStrength = 35.0, reversalRisk = 30.0)))
        assertEquals(TrendStatusLabel.REVERSAL_WARNING, AutoManagementTargetMath.classifyTrendStatus(basePos(trendStrength = 70.0, reversalRisk = 65.0)))

        assertEquals("PAUSED", AutoManagementTargetMath.engineStatusLabel(AutoManagementSettings(globalEnabled = false), null))
        assertEquals("ARMED", AutoManagementTargetMath.engineStatusLabel(AutoManagementSettings(globalEnabled = true), null))
        assertEquals("ACTIVE", AutoManagementTargetMath.engineStatusLabel(AutoManagementSettings(globalEnabled = true, bybitEnabled = true), null))
        assertEquals("ERROR", AutoManagementTargetMath.engineStatusLabel(AutoManagementSettings(emergencyStop = true), null))
    }

    @Test
    fun targetTrackingIsIsolatedPerPositionKey() {
        val state = AutoManagementDashboardState(
            targetTrackingByPosition = mapOf(
                "KEY_A" to PositionTargetTrackingState(
                    positionKey = "KEY_A",
                    tp1 = AiTargetSnapshot("TP1", 110.0, badgeKind = AiTargetBadgeKind.NEW_TARGET, acknowledged = false)
                ),
                "KEY_B" to PositionTargetTrackingState(
                    positionKey = "KEY_B",
                    tp1 = AiTargetSnapshot("TP1", 220.0, badgeKind = AiTargetBadgeKind.UNCHANGED, acknowledged = true)
                )
            )
        )
        assertEquals(1, state.targetTrackingFor("KEY_A")?.unacknowledgedCount)
        assertEquals(0, state.targetTrackingFor("KEY_B")?.unacknowledgedCount)
        assertNull(state.targetTrackingFor("KEY_MISSING"))
    }
}
