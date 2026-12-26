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
    fun all13NotificationEventTypesMapCleanly() {
        assertEquals(13, AutoManagementEventType.entries.size)
        assertTrue(AutoManagementNotificationHelper.isHighSeverity(AutoManagementEventType.EMERGENCY_STOP_ACTIVATED))
        assertTrue(AutoManagementNotificationHelper.isHighSeverity(AutoManagementEventType.EXECUTION_FAILED))
        assertTrue(AutoManagementNotificationHelper.isHighSeverity(AutoManagementEventType.EXCHANGE_DISCONNECTED))
        assertFalse(AutoManagementNotificationHelper.isHighSeverity(AutoManagementEventType.POSITION_DETECTED))
        assertEquals(
            AutoManagementEventType.TP1_COMPLETED,
            AutoManagementEventType.fromRaw("tp1_completed")
        )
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
}
