package com.example

import com.example.orion.OrionCloudFirstAuthority
import com.example.orion.OrionConfidenceLevel
import com.example.orion.OrionDecisionUi
import com.example.orion.OrionEnginePreferences
import com.example.orion.OrionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrionEngineIsolationTest {

    private fun sampleDecision(engineId: String = "ORION", status: OrionStatus = OrionStatus.CONFIRMED): OrionDecisionUi =
        OrionDecisionUi(
            signalId = "orion_test_btc_1",
            exchange = "BINANCE",
            symbol = "BTCUSDT",
            engineId = engineId,
            engineVersion = "orion-1.0.0",
            configurationVersion = "orion-cfg-1.0.0",
            timeframe = "15m",
            candleTimestamp = 1_700_000_000_000L,
            candleClosed = true,
            direction = "LONG",
            status = status,
            confidenceLevel = OrionConfidenceLevel.HIGH,
            confidenceScore = 84,
            adaptiveThreshold = 68,
            marketRegime = "STRONG_BULLISH_TREND",
            trendLifecycle = "EARLY_TREND",
            selectedStrategy = "TREND_CONTINUATION",
            entryTimingState = "OPTIMAL_EARLY",
            reversalRiskLevel = "LOW",
            headlineEvidence = listOf("1D Macro: LONG"),
            evidenceItems = emptyList(),
            mtfRows = emptyList(),
            annotations = emptyList(),
            entryPrice = 100.0,
            stopLoss = 98.0,
            takeProfitLevels = listOf(104.0),
            netRiskReward = 1.9,
            estimatedCostPct = 0.16,
            invalidationReason = null,
            statusTransitionReason = "Confirmed",
            aiVisionStatus = "NOT_NEEDED",
            isShadowMode = true,
            decisionTimestamp = "2026-12-28T00:00:00Z"
        )

    @Test
    fun cloudFirstPreservesConfirmedDecisionAndRecordsDiscrepancy() {
        val (status, discrepancy) = OrionCloudFirstAuthority.resolveDisplayStatus(
            cloudDecision = sampleDecision("ORION", OrionStatus.CONFIRMED),
            hasLocalData = true,
            localSaysNoTrade = true
        )
        assertEquals(OrionStatus.CONFIRMED, status)
        assertNotNull(discrepancy)
        assertEquals("LOCAL_NO_TRADE", discrepancy?.localAssessment)
    }

    @Test
    fun rejectsNonOrionDecisionFromOrionView() {
        val (status, discrepancy) = OrionCloudFirstAuthority.resolveDisplayStatus(
            cloudDecision = sampleDecision("ATLAS", OrionStatus.CONFIRMED),
            hasLocalData = true,
            localSaysNoTrade = false
        )
        assertEquals(OrionStatus.REJECTED, status)
        assertEquals("ENGINE_ISOLATION_VIOLATION", discrepancy?.localAssessment)
    }

    @Test
    fun returnsDataPendingWhenCloudDecisionMissing() {
        val (status, discrepancy) = OrionCloudFirstAuthority.resolveDisplayStatus(
            cloudDecision = null,
            hasLocalData = false,
            localSaysNoTrade = false
        )
        assertEquals(OrionStatus.DATA_PENDING, status)
        assertNull(discrepancy)
    }

    @Test
    fun defaultPreferencesKeepAtlasActiveAndShadowSafe() {
        val prefs = OrionEnginePreferences()
        assertEquals("ATLAS", prefs.activeEngine)
        assertTrue(prefs.orionShadowModeEnabled)
        assertFalse(prefs.orionProductionApproved)
        assertFalse(prefs.liveAutoTradingEnabled)
        assertTrue(OrionCloudFirstAuthority.isShadowModeSafe(prefs))

        val unapprovedProd = prefs.copy(activeEngine = "ORION", orionProductionApproved = false)
        assertFalse(OrionCloudFirstAuthority.isShadowModeSafe(unapprovedProd))
    }
}
