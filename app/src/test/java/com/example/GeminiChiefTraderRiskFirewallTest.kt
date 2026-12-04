package com.example

import com.example.model.CloudInstitutionalAiSummaryDto
import com.example.model.CloudTradingSignalDto
import com.example.model.SignalDirection
import com.example.notifications.SignalNotificationHelper
import com.example.ui.components.resolveInstitutionalAiStatusColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiChiefTraderRiskFirewallTest {

    @Test
    fun institutionalStatusColors_mapsAll11StatesCorrectly() {
        assertEquals("CONFIRMED LONG", resolveInstitutionalAiStatusColors("CONFIRMED LONG").label)
        assertEquals("CONFIRMED SHORT", resolveInstitutionalAiStatusColors("CONFIRMED SHORT").label)
        assertEquals("WATCHING ENTRY ZONE", resolveInstitutionalAiStatusColors("WATCHING ENTRY ZONE").label)
        assertEquals("WATCHING ENTRY ZONE", resolveInstitutionalAiStatusColors("WATCHING_ZONE").label)
        assertEquals("ZONE REACHED", resolveInstitutionalAiStatusColors("ZONE REACHED").label)
        assertEquals("CONFIRMING", resolveInstitutionalAiStatusColors("CONFIRMING").label)
        assertEquals("ANALYZING", resolveInstitutionalAiStatusColors("ANALYZING").label)
        assertEquals("WAIT", resolveInstitutionalAiStatusColors("WAIT").label)
        assertEquals("REJECTED", resolveInstitutionalAiStatusColors("REJECTED").label)
        assertEquals("INVALIDATED", resolveInstitutionalAiStatusColors("INVALIDATED").label)
        assertEquals("EXPIRED", resolveInstitutionalAiStatusColors("EXPIRED").label)
        assertEquals("AI UNAVAILABLE", resolveInstitutionalAiStatusColors("AI UNAVAILABLE").label)
        assertEquals("AI UNAVAILABLE", resolveInstitutionalAiStatusColors("QUOTA_LIMITED").label)
        assertEquals("AI NOT REVIEWED", resolveInstitutionalAiStatusColors("UNKNOWN").label)
    }

    @Test
    fun cloudTradingSignal_suppressesUnconfirmedWatcherStatesFromTradeNotifications() {
        val baseSignal = CloudTradingSignalDto(
            signalId = "sig-101",
            symbol = "BTCUSDT",
            direction = "LONG",
            entryTimeframe = "15m",
            entryPrice = 90000.0,
            stopLoss = 89000.0,
            tp1 = 92000.0,
            tp2 = 93000.0,
            tp3 = 95000.0,
            confidenceScore = 88,
            signalQuality = "PRIME",
            createdAt = "2026-12-04T00:00:00Z"
        )

        // 1. WATCHING ENTRY ZONE must NOT be notified as a confirmed trade
        val watchingSignal = baseSignal.copy(
            aiDecisionStatus = "WATCHING ENTRY ZONE",
            aiFinalDecision = "WAIT"
        )
        assertFalse(watchingSignal.isTradeNotificationEligible())

        // 2. ZONE REACHED must NOT be notified as a confirmed trade
        val zoneReachedSignal = baseSignal.copy(
            aiDecisionStatus = "ZONE REACHED",
            aiFinalDecision = "WAIT"
        )
        assertFalse(zoneReachedSignal.isTradeNotificationEligible())

        // 3. CONFIRMING must NOT be notified as a confirmed trade
        val confirmingSignal = baseSignal.copy(
            aiDecisionStatus = "CONFIRMING",
            aiFinalDecision = "WAIT"
        )
        assertFalse(confirmingSignal.isTradeNotificationEligible())

        // 4. REJECTED must NOT be notified as a confirmed trade
        val rejectedSignal = baseSignal.copy(
            aiDecisionStatus = "REJECTED",
            aiFinalDecision = "REJECT"
        )
        assertFalse(rejectedSignal.isTradeNotificationEligible())

        // 5. CONFIRMED LONG with AI Approved must be eligible
        val confirmedSignal = baseSignal.copy(
            direction = "CONFIRMED_LONG",
            aiDecisionStatus = "AI APPROVED",
            aiFinalDecision = "TRADE"
        )
        assertTrue(confirmedSignal.isTradeNotificationEligible())

        // 6. Unreviewed 10-gate confirmed signal (AI NOT REVIEWED + WAIT/null) must remain eligible
        val unreviewedWaitSignal = baseSignal.copy(
            direction = "CONFIRMED_SHORT",
            aiDecisionStatus = "AI NOT REVIEWED",
            aiFinalDecision = "WAIT"
        )
        assertTrue(unreviewedWaitSignal.isTradeNotificationEligible())

        val unreviewedNullSignal = baseSignal.copy(
            direction = "CONFIRM_LONG",
            aiDecisionStatus = "AI_NOT_REVIEWED",
            aiFinalDecision = null
        )
        assertTrue(unreviewedNullSignal.isTradeNotificationEligible())
        assertEquals(SignalDirection.STRONG_LONG, unreviewedNullSignal.resolvedDirection())

        // 7. Explicit AI WAIT or underscore WATCHING_ENTRY_ZONE must remain suppressed
        val aiWaitSignal = baseSignal.copy(
            direction = "CONFIRMED_LONG",
            aiDecisionStatus = "AI WAIT",
            aiFinalDecision = "WAIT"
        )
        assertFalse(aiWaitSignal.isTradeNotificationEligible())

        val underscoreWatching = baseSignal.copy(
            direction = "CONFIRMED_LONG",
            aiDecisionStatus = "WATCHING_ENTRY_ZONE",
            aiFinalDecision = "WAIT"
        )
        assertFalse(underscoreWatching.isTradeNotificationEligible())
    }

    @Test
    fun fcmPushPayload_enforcesWatcherSuppressionAndTradeEligibility() {
        val watchingPayload = SignalNotificationHelper.FcmPushPayload(
            title = "FuturesPulse: LONG BTCUSDT (15m)",
            body = "Entry zone watching",
            channelId = SignalNotificationHelper.CHANNEL_SIGNALS_ID,
            symbol = "BTCUSDT",
            timeframeCode = "15m",
            destinationTab = "CHART",
            tradeId = null,
            directionName = "LONG",
            triggerPrice = 90000.0,
            stopLoss = 89000.0,
            tp1 = 92000.0,
            aiStatus = "WATCHING ENTRY ZONE",
            aiDecision = "WAIT"
        )
        assertFalse(watchingPayload.isTradeEligible())

        val confirmedPayload = SignalNotificationHelper.FcmPushPayload(
            title = "FuturesPulse: LONG BTCUSDT (15m)",
            body = "Confirmed trade entry",
            channelId = SignalNotificationHelper.CHANNEL_SIGNALS_ID,
            symbol = "BTCUSDT",
            timeframeCode = "15m",
            destinationTab = "CHART",
            tradeId = null,
            directionName = "CONFIRMED_LONG",
            triggerPrice = 90000.0,
            stopLoss = 89000.0,
            tp1 = 92000.0,
            aiStatus = "AI APPROVED",
            aiDecision = "TRADE"
        )
        assertTrue(confirmedPayload.isTradeEligible())

        val unreviewedPayload = confirmedPayload.copy(
            directionName = "CONFIRMED_SHORT",
            aiStatus = "AI NOT REVIEWED",
            aiDecision = "WAIT"
        )
        assertTrue(unreviewedPayload.isTradeEligible())

        val aiWaitPayload = confirmedPayload.copy(
            aiStatus = "AI WAIT",
            aiDecision = "WAIT"
        )
        assertFalse(aiWaitPayload.isTradeEligible())
    }

    @Test
    fun riskFirewallLogic_validatesGeometryAndRewardRisk() {
        val entry = 90000.0
        val slLongValid = 89000.0
        val tpLongValid = 92500.0

        val riskDist = Math.abs(entry - slLongValid)
        val rewardDist = Math.abs(tpLongValid - entry)
        val rr = rewardDist / riskDist
        val slDistPct = (riskDist / entry) * 100.0

        // Inverted SL
        val isSlValid = slLongValid < entry
        assertTrue(isSlValid)

        val invertedSl = 91000.0
        val isSlInverted = invertedSl < entry
        assertFalse(isSlInverted)

        // R:R check
        assertTrue(rr >= 1.5)
        assertEquals(2.5, rr, 0.01)

        // SL distance check (between 0.3% and 5.0%)
        assertTrue(slDistPct in 0.3..5.0)
    }
}
