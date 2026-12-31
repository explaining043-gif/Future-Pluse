package com.example

import com.example.model.AutoExchangeEnvironment
import com.example.model.AutoExchangeId
import com.example.model.AutoManagementDashboardState
import com.example.model.AutoManagementEventType
import com.example.model.AutoManagementSafetyMath
import com.example.model.AutoManagementSettings
import com.example.notifications.AutoManagementNotificationHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoManagementModelsAndSafetyTest {

    @Test
    fun defaultSettingsAreStrictlyOffAndTestnet() {
        val settings = AutoManagementSettings()
        assertFalse(settings.globalEnabled)
        assertFalse(settings.binanceEnabled)
        assertFalse(settings.bybitEnabled)
        assertFalse(settings.emergencyStop)
        assertFalse(settings.liveTradingAuthorized)
        assertEquals(AutoExchangeEnvironment.TESTNET, settings.environment)
        assertEquals(30.0, settings.tp1Pct, 0.001)
        assertEquals(30.0, settings.tp2Pct, 0.001)
        assertEquals(20.0, settings.tp3Pct, 0.001)
        assertEquals(20.0, settings.runnerPct, 0.001)
    }

    @Test
    fun tpRatiosNormalizeWhenSumExceeds100() {
        val ratios = AutoManagementSafetyMath.computeNormalizedTpRatios(50.0, 50.0, 50.0, 50.0)
        assertEquals(100.0, ratios.sum(), 0.001)
        assertEquals(25.0, ratios[0], 0.001)
    }

    @Test
    fun maskKeyPreviewNeverExposesFullKey() {
        assertEquals("****", AutoManagementSafetyMath.maskKeyPreview("12345"))
        val masked = AutoManagementSafetyMath.maskKeyPreview("abcd12345678wxyz")
        assertEquals("abcd...wxyz", masked)
        assertFalse(masked.contains("12345678"))
    }

    @Test
    fun dashboardStateDefaultsToPendingExternalAiAndNotConnected() {
        val state = AutoManagementDashboardState()
        assertEquals("NOT_CONNECTED", state.connectionStatusFor(AutoExchangeId.BINANCE))
        assertEquals("NOT_CONNECTED", state.connectionStatusFor(AutoExchangeId.BYBIT))
        assertNull(state.maskedKeyFor(AutoExchangeId.BINANCE))
        assertEquals("PENDING_EXTERNAL_SOURCE_IMPORT", state.externalAiStatus.importStatus)
        assertEquals(12, state.externalAiStatus.missingModulesCount)
    }

    @Test
    fun all14NotificationEventTypesMapCleanly() {
        assertEquals(14, AutoManagementEventType.entries.size)
        assertTrue(AutoManagementNotificationHelper.isHighSeverity(AutoManagementEventType.EMERGENCY_STOP_ACTIVATED))
        assertTrue(AutoManagementNotificationHelper.isHighSeverity(AutoManagementEventType.EXECUTION_FAILED))
        assertTrue(AutoManagementNotificationHelper.isHighSeverity(AutoManagementEventType.EXCHANGE_DISCONNECTED))
        assertTrue(AutoManagementNotificationHelper.isHighSeverity(AutoManagementEventType.STOP_LOSS_HIT))
        assertFalse(AutoManagementNotificationHelper.isHighSeverity(AutoManagementEventType.POSITION_DETECTED))
        assertEquals(
            AutoManagementEventType.TP1_COMPLETED,
            AutoManagementEventType.fromRaw("tp1_completed")
        )
        assertEquals(
            AutoManagementEventType.STOP_LOSS_HIT,
            AutoManagementEventType.fromRaw("stop_loss_hit")
        )
    }

    @Test
    fun requiredFiveNotificationsIncludeExactPairExchangeAndPercentOnlyNoUsd() {
        val (partialTitle, partialBody) = AutoManagementNotificationHelper.formatNotificationCopy(
            eventType = AutoManagementEventType.PARTIAL_CLOSE_COMPLETED,
            symbol = "BTCUSDT",
            exchange = AutoExchangeId.BYBIT,
            closedPct = 25.0
        )
        assertTrue(partialTitle.contains("BTCUSDT"))
        assertTrue(partialTitle.contains("25% Position Closed"))
        assertTrue(partialBody.contains("25%"))
        assertTrue(partialBody.contains("Bybit"))
        assertFalse(partialTitle.contains("$"))
        assertFalse(partialBody.contains("$"))
        assertFalse(partialBody.contains("USD", ignoreCase = true) && !partialBody.contains("BTCUSDT"))

        val (tp1Title, tp1Body) = AutoManagementNotificationHelper.formatNotificationCopy(
            eventType = AutoManagementEventType.TP1_COMPLETED,
            symbol = "SOLUSDT",
            exchange = AutoExchangeId.BINANCE,
            closedPct = 30.0
        )
        assertTrue(tp1Title.contains("SOLUSDT – TP1 Achieved"))
        assertTrue(tp1Body.contains("Binance"))
        assertTrue(tp1Body.contains("30%"))
        assertFalse(tp1Body.contains("$"))

        val (beTitle, beBody) = AutoManagementNotificationHelper.formatNotificationCopy(
            eventType = AutoManagementEventType.BREAK_EVEN_ACTIVATED,
            symbol = "ETHUSDT",
            exchange = AutoExchangeId.BYBIT
        )
        assertTrue(beTitle.contains("ETHUSDT – Stop Loss Moved to Entry"))
        assertTrue(beBody.contains("Bybit"))

        val (slTitle, slBody) = AutoManagementNotificationHelper.formatNotificationCopy(
            eventType = AutoManagementEventType.STOP_LOSS_HIT,
            symbol = "BNBUSDT",
            exchange = AutoExchangeId.BINANCE
        )
        assertTrue(slTitle.contains("BNBUSDT – Stop Loss Hit"))
        assertTrue(slBody.contains("BNBUSDT"))
        assertTrue(slBody.contains("Binance"))

        val (closeTitle, closeBody) = AutoManagementNotificationHelper.formatNotificationCopy(
            eventType = AutoManagementEventType.FINAL_POSITION_CLOSED,
            symbol = "SOLUSDT",
            exchange = AutoExchangeId.BYBIT
        )
        assertTrue(closeTitle.contains("SOLUSDT – Final Position Closed"))
        assertTrue(closeBody.contains("Bybit"))

        // Different symbols/exchanges produce distinct notification IDs (never collide or mix)
        val idSol = AutoManagementNotificationHelper.buildNotificationId("CLOSED:1", "SOLUSDT", "BYBIT")
        val idBtc = AutoManagementNotificationHelper.buildNotificationId("CLOSED:1", "BTCUSDT", "BYBIT")
        val idSolBin = AutoManagementNotificationHelper.buildNotificationId("CLOSED:1", "SOLUSDT", "BINANCE")
        assertTrue(idSol != idBtc)
        assertTrue(idSol != idSolBin)
    }

    @Test
    fun demoEnvironmentMapsCleanlyAndSurfacesConnectedKey() {
        assertEquals(AutoExchangeEnvironment.DEMO, AutoExchangeEnvironment.fromRaw("DEMO"))
        assertEquals(AutoExchangeEnvironment.DEMO, AutoExchangeEnvironment.fromRaw("BYBIT_DEMO"))
        assertEquals(AutoExchangeEnvironment.LIVE, AutoExchangeEnvironment.fromRaw("live"))
        assertEquals(AutoExchangeEnvironment.TESTNET, AutoExchangeEnvironment.fromRaw(null))

        val state = AutoManagementDashboardState(
            settings = AutoManagementSettings(environment = AutoExchangeEnvironment.TESTNET),
            credentials = listOf(
                com.example.model.ExchangeCredentialMetadata(
                    exchange = AutoExchangeId.BYBIT,
                    environment = AutoExchangeEnvironment.DEMO,
                    apiKeyMasked = "abcd...wxyz",
                    connectionStatus = "CONNECTED"
                )
            )
        )
        assertEquals("CONNECTED [DEMO]", state.connectionStatusFor(AutoExchangeId.BYBIT))
        assertEquals("abcd...wxyz", state.maskedKeyFor(AutoExchangeId.BYBIT))
        assertEquals("NOT_CONNECTED", state.connectionStatusFor(AutoExchangeId.BINANCE))
    }

    @Test
    fun openAndClosedPositionsSeparateCleanlyAndPreservePlanFields() {
        val openPos = com.example.model.ManagedPositionItem(
            positionKey = "BYBIT:DEMO:RPLUSDT:SHORT:0",
            exchange = AutoExchangeId.BYBIT,
            environment = AutoExchangeEnvironment.DEMO,
            symbol = "RPLUSDT",
            side = "SHORT",
            lifecycleStatus = "ACTIVE",
            originalAuthorizedQty = 102.88,
            confirmedRemainingQty = 102.88,
            entryPrice = 0.971,
            markPrice = 0.965,
            suggestedSl = 0.989,
            suggestedTp1 = 0.945,
            suggestedTp2 = 0.922,
            suggestedTp3 = 0.895,
            trendBias = "BEARISH",
            trendStrength = 74.0,
            reversalRisk = 18.0
        )
        val closedZeroQty = com.example.model.ManagedPositionItem(
            positionKey = "BYBIT:DEMO:FIDAUSDT:SHORT:0",
            exchange = AutoExchangeId.BYBIT,
            environment = AutoExchangeEnvironment.DEMO,
            symbol = "FIDAUSDT",
            side = "SHORT",
            lifecycleStatus = "ACTIVE",
            originalAuthorizedQty = 9699.0,
            confirmedRemainingQty = 0.0
        )
        val closedStatus = com.example.model.ManagedPositionItem(
            positionKey = "BYBIT:DEMO:RAREUSDT:SHORT:0",
            exchange = AutoExchangeId.BYBIT,
            environment = AutoExchangeEnvironment.DEMO,
            symbol = "RAREUSDT",
            side = "SHORT",
            lifecycleStatus = "CLOSED",
            originalAuthorizedQty = 6126.0,
            confirmedRemainingQty = 0.0
        )

        val state = AutoManagementDashboardState(positions = listOf(openPos, closedZeroQty, closedStatus))
        assertEquals(listOf("RPLUSDT"), state.openPositions.map { it.symbol })
        assertEquals(listOf("FIDAUSDT", "RAREUSDT"), state.closedPositions.map { it.symbol })
        assertTrue(openPos.isOpen)
        assertFalse(closedZeroQty.isOpen)
        assertFalse(closedStatus.isOpen)
        assertEquals("BEARISH", openPos.trendBias)
        assertEquals(0.989, openPos.suggestedSl ?: 0.0, 0.0001)
    }

    @Test
    fun liveEnvironmentNeverFallsBackToDemoOrTestnetCredential() {
        val state = AutoManagementDashboardState(
            settings = AutoManagementSettings(environment = AutoExchangeEnvironment.LIVE),
            credentials = listOf(
                com.example.model.ExchangeCredentialMetadata(
                    exchange = AutoExchangeId.BYBIT,
                    environment = AutoExchangeEnvironment.DEMO,
                    apiKeyMasked = "demo...1234",
                    connectionStatus = "CONNECTED"
                )
            )
        )
        assertEquals("NOT_CONNECTED", state.connectionStatusFor(AutoExchangeId.BYBIT))
        assertNull(state.maskedKeyFor(AutoExchangeId.BYBIT))
    }

    @Test
    fun smartAdaptiveFieldsDefaultSafelyAndPreserveTelemetry() {
        val pos = com.example.model.ManagedPositionItem(
            positionKey = "BYBIT:DEMO:BTCUSDT:LONG:0",
            exchange = AutoExchangeId.BYBIT,
            environment = AutoExchangeEnvironment.DEMO,
            symbol = "BTCUSDT",
            side = "LONG",
            lifecycleStatus = "ACTIVE",
            originalAuthorizedQty = 0.2,
            confirmedRemainingQty = 0.2,
            smartState = "PROFIT_LOCK",
            currentRoiPct = 28.4,
            maxAchievedRoiPct = 33.1,
            givebackRoiPct = 4.7,
            profitProtectionScore = 82.0,
            dataConfidenceScore = 95.0,
            slConfirmed = true,
            tpConfirmed = true,
            profitLockActive = true
        )
        assertEquals("PROFIT_LOCK", pos.smartState)
        assertTrue(pos.slConfirmed)
        assertTrue(pos.profitLockActive)
        assertEquals(33.1, pos.maxAchievedRoiPct ?: 0.0, 0.001)
    }

    @Test
    fun expandedAutoManagementNotificationsCoverSlTpAndSafetyEvents() {
        val required = AutoManagementNotificationHelper.REQUIRED_PUSH_EVENT_TYPES
        assertTrue(AutoManagementEventType.TRAILING_STOP_UPDATED in required)
        assertTrue(AutoManagementEventType.TP2_COMPLETED in required)
        assertTrue(AutoManagementEventType.TP3_COMPLETED in required)
        assertTrue(AutoManagementEventType.EXECUTION_FAILED in required)
        assertTrue(AutoManagementEventType.AUTO_MANAGEMENT_ENABLED in required)
        assertTrue(AutoManagementEventType.EMERGENCY_STOP_ACTIVATED in required)

        val (tp2Title, tp2Body) = AutoManagementNotificationHelper.formatNotificationCopy(
            eventType = AutoManagementEventType.TP2_COMPLETED,
            symbol = "SOLUSDT",
            exchange = AutoExchangeId.BYBIT,
            closedPct = 30.0
        )
        assertTrue(tp2Title.contains("SOLUSDT – TP2 Achieved"))
        assertTrue(tp2Body.contains("Bybit"))
        assertTrue(tp2Body.contains("30%"))
        assertFalse(tp2Body.contains("$"))

        val (estopTitle, estopBody) = AutoManagementNotificationHelper.formatNotificationCopy(
            eventType = AutoManagementEventType.EMERGENCY_STOP_ACTIVATED,
            symbol = "GLOBAL",
            exchange = AutoExchangeId.BYBIT
        )
        assertTrue(estopTitle.contains("Emergency Stop"))
        assertTrue(estopBody.contains("halted", ignoreCase = true))

        assertTrue(AutoManagementNotificationHelper.buildNotificationId("K1", "SOLUSDT", "BYBIT") > 0)
        assertTrue(AutoManagementNotificationHelper.buildNotificationId("K2", "GLOBAL", "BYBIT") > 0)
    }
}
