package com.example

import com.example.data.BybitEnvironment
import com.example.data.BybitTradingApiClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BybitDemoAuthenticationTest {

    @Test
    fun testEnvironmentRoutingSeparation() {
        // BYBIT_DEMO must route strictly to api-demo.bybit.com
        val demoEnv = BybitEnvironment.fromExchangeType("BYBIT_DEMO")
        assertEquals(BybitEnvironment.DEMO, demoEnv)
        assertEquals("https://api-demo.bybit.com/", demoEnv.baseUrl)

        // BYBIT_TESTNET must route to api-testnet.bybit.com
        val testnetEnv = BybitEnvironment.fromExchangeType("BYBIT_TESTNET")
        assertEquals(BybitEnvironment.TESTNET, testnetEnv)
        assertEquals("https://api-testnet.bybit.com/", testnetEnv.baseUrl)

        // BYBIT_LIVE must route to api.bybit.com
        val liveEnv = BybitEnvironment.fromExchangeType("BYBIT_LIVE")
        assertEquals(BybitEnvironment.LIVE, liveEnv)
        assertEquals("https://api.bybit.com/", liveEnv.baseUrl)

        // Default or unconfigured must route safely to DEMO
        val defaultEnv = BybitEnvironment.fromExchangeType(null)
        assertEquals(BybitEnvironment.DEMO, defaultEnv)
    }

    @Test
    fun testBybitClientEnvironmentInitialization() {
        val demoClient = BybitTradingApiClient("demoKey", "demoSecret", "BYBIT_DEMO")
        assertEquals("https://api-demo.bybit.com/", demoClient.baseUrl)
        assertEquals(BybitEnvironment.DEMO, demoClient.environment)

        val liveClient = BybitTradingApiClient("liveKey", "liveSecret", "BYBIT_LIVE")
        assertEquals("https://api.bybit.com/", liveClient.baseUrl)
        assertEquals(BybitEnvironment.LIVE, liveClient.environment)

        val testnetClient = BybitTradingApiClient("testKey", "testSecret", "BYBIT_TESTNET")
        assertEquals("https://api-testnet.bybit.com/", testnetClient.baseUrl)
        assertEquals(BybitEnvironment.TESTNET, testnetClient.environment)
    }

    @Test
    fun testError10003DiagnosticMessage() {
        val demoEnv = BybitEnvironment.DEMO
        val diagnostic = BybitTradingApiClient.diagnoseBybitError(10003, "API key is invalid.", demoEnv)

        assertTrue("Diagnostic must mention error code 10003", diagnostic.contains("10003"))
        assertTrue("Diagnostic must mention Bybit Demo Trading", diagnostic.contains("Bybit Demo Trading"))
        assertTrue("Diagnostic must mention base URL", diagnostic.contains("https://api-demo.bybit.com/"))
        assertTrue("Diagnostic must mention BYBIT_DEMO", diagnostic.contains("BYBIT DEMO"))
    }

    @Test
    fun testError10004InvalidSignDiagnostic() {
        val diagnostic = BybitTradingApiClient.diagnoseBybitError(10004, "error sign!", BybitEnvironment.DEMO)
        assertTrue(diagnostic.contains("10004"))
        assertTrue(diagnostic.contains("Invalid sign"))
        assertTrue(diagnostic.contains("API Secret"))
    }

    @Test
    fun testError10002ExpiredTimestampDiagnostic() {
        val diagnostic = BybitTradingApiClient.diagnoseBybitError(10002, "time expired", BybitEnvironment.DEMO)
        assertTrue(diagnostic.contains("10002"))
        assertTrue(diagnostic.contains("time") || diagnostic.contains("timestamp") || diagnostic.contains("clock"))
    }

    @Test
    fun testError10005PermissionDeniedDiagnostic() {
        val diagnostic = BybitTradingApiClient.diagnoseBybitError(10005, "permission denied", BybitEnvironment.DEMO)
        assertTrue(diagnostic.contains("10005"))
        assertTrue(diagnostic.contains("Contract") || diagnostic.contains("permission"))
    }

    @Test
    fun testError10010IpRestrictionDiagnostic() {
        val diagnostic = BybitTradingApiClient.diagnoseBybitError(10010, "ip mismatch", BybitEnvironment.DEMO)
        assertTrue(diagnostic.contains("10010"))
        assertTrue(diagnostic.contains("IP"))
    }

    @Test
    fun testCode110043LeverageNotModifiedIsHandled() {
        val diagnostic = BybitTradingApiClient.diagnoseBybitError(110043, "leverage not modified", BybitEnvironment.DEMO)
        assertTrue(diagnostic.contains("Leverage not modified"))
    }
}
