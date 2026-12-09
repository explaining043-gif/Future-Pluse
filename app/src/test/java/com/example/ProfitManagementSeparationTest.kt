package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.analysis.TradeTrackingEngine
import com.example.data.ProfitGuidanceStore
import com.example.data.TrackedTradesStore
import com.example.model.ContractSpecification
import com.example.model.ExchangePositionSnapshot
import com.example.model.ExchangePositionSyncResult
import com.example.model.MarketPriceTick
import com.example.model.OriginalSignalSnapshot
import com.example.model.PositionMarketContext
import com.example.model.ProfitGuidancePersistedSnapshot
import com.example.model.ProfitPositionSide
import com.example.model.TrackedTradeRecord
import com.example.model.TrackingConnectionStatus
import com.example.model.TradeDirection
import com.example.model.TradeEntryMethod
import com.example.model.TradeLifecycleState
import com.example.model.TradeNotificationPreferences
import com.example.profitmanagement.BybitReadOnlyApi
import com.example.profitmanagement.BybitReadOnlyPositionClient
import com.example.profitmanagement.TradeGuidanceCoordinator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProfitManagementSeparationTest {

    private fun sampleTrackedTrade(id: String = "tr_1", symbol: String = "BTCUSDT"): TrackedTradeRecord {
        return TrackedTradeRecord(
            tradeId = id,
            originalSignal = OriginalSignalSnapshot(
                signalId = "sig_1",
                symbol = symbol,
                direction = TradeDirection.LONG,
                signalEntryPrice = 50_000.0,
                stopLoss = 49_000.0,
                tp1 = 51_500.0,
                tp2 = 53_000.0,
                tp3 = 54_500.0,
                suggestedLeverage = 10,
                suggestedQuantity = 1.0,
                confidencePct = 88,
                confluenceScore = 90,
                timeframeCode = "15m",
                signalGeneratedAtMillis = 1_700_000_000_000L,
                sourceModeLabel = "Adaptive Bullish"
            ),
            entryMethod = TradeEntryMethod.METHOD_A_AUTO_FILLED,
            actualEntryPrice = 50_000.0,
            initialQuantity = 1.0,
            remainingQuantity = 1.0,
            leverage = 10,
            stopLoss = 49_000.0,
            tp1 = 51_500.0,
            tp2 = 53_000.0,
            tp3 = 54_500.0,
            contractSpec = ContractSpecification(0.1, 0.001, 0.001, 1.0),
            lifecycleState = TradeLifecycleState.ACTIVE,
            createdAtMillis = 1_700_000_000_000L,
            confirmedAtMillis = 1_700_000_001_000L,
            lastMarkPrice = 50_200.0,
            lastTradedPrice = 50_250.0,
            lastMarketUpdateMillis = 1_700_000_010_000L,
            connectionStatus = TrackingConnectionStatus.CONNECTED_WS
        )
    }

    @Test
    fun proof1And2And3_existingTrackedTradesAndStoreAreUntouchedAcrossAutoAndManualProfitCycles() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val trackedStore = TrackedTradesStore(context)
        val guidanceStore = ProfitGuidanceStore(context)

        val autoTrade = sampleTrackedTrade(id = "auto_1", symbol = "BTCUSDT")
        val manualTrade = sampleTrackedTrade(id = "manual_1", symbol = "ETHUSDT")
        trackedStore.saveTrades(listOf(autoTrade, manualTrade))

        val beforeTrades = trackedStore.getTradesSnapshot()

        val liveAutoPos = ExchangePositionSnapshot(
            positionKey = "BYBIT_DEMO:BTCUSDT:0:LONG",
            exchangeEnvironmentCode = "BYBIT_DEMO",
            symbol = "BTCUSDT",
            side = ProfitPositionSide.LONG,
            positionIdx = 0,
            size = 1.0,
            avgEntryPrice = 50_000.0,
            markPrice = 52_000.0,
            lastPrice = 52_000.0,
            exchangeStopLoss = 49_000.0,
            leverage = 10.0,
            createdTimeMillis = 1_700_000_000_000L,
            updatedTimeMillis = 1_700_000_100_000L,
            fetchedAtMillis = 1_700_000_100_000L
        )
        val liveManualPos = liveAutoPos.copy(
            positionKey = "BYBIT_DEMO:SOLUSDT:0:SHORT",
            symbol = "SOLUSDT",
            side = ProfitPositionSide.SHORT,
            avgEntryPrice = 150.0,
            markPrice = 144.0,
            lastPrice = 144.0,
            exchangeStopLoss = 155.0
        )

        val evaluated = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = guidanceStore.getSnapshot(),
            syncResult = ExchangePositionSyncResult(
                isConnected = true,
                hasCredentials = true,
                positions = listOf(liveAutoPos, liveManualPos)
            ),
            marketContextsBySymbol = mapOf(
                "BTCUSDT" to PositionMarketContext("BTCUSDT", 52_000.0, 52_000.0, 400.0, 28.0, 62.0, 25.0),
                "SOLUSDT" to PositionMarketContext("SOLUSDT", 144.0, 144.0, 2.0, 30.0, 38.0, -1.5)
            ),
            knownSignalRefs = listOf(Triple("BTCUSDT", ProfitPositionSide.LONG, "sig_1"))
        )
        guidanceStore.saveSnapshot(evaluated.updatedSnapshot)

        val afterTrades = trackedStore.getTradesSnapshot()
        assertEquals(beforeTrades, afterTrades)
        assertEquals(2, guidanceStore.getSnapshot().activePositions.size)
    }

    @Test
    fun proof4_tradeTrackingEngineEvaluatesAndNotifiesIndependently() {
        val trade = sampleTrackedTrade(symbol = "BTCUSDT")
        val trackingOutcome = TradeTrackingEngine.evaluatePriceUpdate(
            trade = trade,
            tick = MarketPriceTick(
                symbol = "BTCUSDT",
                lastPrice = 51_600.0,
                markPrice = 51_600.0,
                timestampMillis = 1_700_000_050_000L,
                source = TrackingConnectionStatus.CONNECTED_WS
            ),
            prefs = TradeNotificationPreferences(),
            nowMillis = 1_700_000_050_000L
        )
        assertTrue(trackingOutcome.updatedTrade.tp1Hit)
        assertTrue(trackingOutcome.notifications.isNotEmpty())
    }

    @Test
    fun proof5_bybitReadOnlyApiHasZeroWriteEndpointsViaReflection() {
        val methods = BybitReadOnlyApi::class.java.declaredMethods
            .filter { !it.isSynthetic && !it.name.contains("$") }
        assertEquals(4, methods.size)
        for (m in methods) {
            assertTrue("Expected @GET on ${m.name}", m.isAnnotationPresent(GET::class.java))
            assertFalse("Forbidden @POST on ${m.name}", m.isAnnotationPresent(POST::class.java))
            assertFalse("Forbidden @PUT on ${m.name}", m.isAnnotationPresent(PUT::class.java))
            assertFalse("Forbidden @DELETE on ${m.name}", m.isAnnotationPresent(DELETE::class.java))
            assertFalse("Forbidden @PATCH on ${m.name}", m.isAnnotationPresent(PATCH::class.java))
        }
        val fields = BybitReadOnlyPositionClient::class.java.declaredFields
        assertTrue(fields.none { it.type.simpleName.contains("BybitTradingApiClient") })
    }

    @Test
    fun proof6And7_closingBybitPositionDoesNotDeleteTrackedTradeAndViceVersa() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val trackedStore = TrackedTradesStore(context)
        val openTracked = sampleTrackedTrade(id = "keep_me", symbol = "BTCUSDT")
        trackedStore.saveTrades(listOf(openTracked))

        val openExchangePos = ExchangePositionSnapshot(
            positionKey = "BYBIT_DEMO:BTCUSDT:0:LONG",
            exchangeEnvironmentCode = "BYBIT_DEMO",
            symbol = "BTCUSDT",
            side = ProfitPositionSide.LONG,
            positionIdx = 0,
            size = 1.0,
            avgEntryPrice = 50_000.0,
            markPrice = 50_500.0,
            lastPrice = 50_500.0,
            exchangeStopLoss = 49_000.0
        )

        val c1 = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(openExchangePos)),
            marketContextsBySymbol = mapOf("BTCUSDT" to PositionMarketContext("BTCUSDT", 50_500.0, 50_500.0, 400.0, 25.0, 55.0, 10.0))
        )
        // Close on Bybit -> TrackedTradeRecord remains completely intact
        val c2 = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = c1.updatedSnapshot,
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = emptyList()),
            marketContextsBySymbol = emptyMap()
        )
        assertTrue(c2.updatedSnapshot.activePositions.isEmpty())
        assertEquals(listOf(openTracked), trackedStore.getTradesSnapshot())

        // Manually close TrackedTradeRecord -> Open exchange position remains monitored by Profit Management
        trackedStore.saveTrades(listOf(openTracked.copy(lifecycleState = TradeLifecycleState.MANUALLY_CLOSED)))
        val c3 = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(openExchangePos)),
            marketContextsBySymbol = mapOf("BTCUSDT" to PositionMarketContext("BTCUSDT", 50_500.0, 50_500.0, 400.0, 25.0, 55.0, 10.0))
        )
        assertEquals(1, c3.updatedSnapshot.activePositions.size)
    }

    @Test
    fun proof8_persistedProfitGuidanceRestoresIndependentlyAndResolvesFreshnessConflict() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val guidanceStore = ProfitGuidanceStore(context)
        val trackedStore = TrackedTradesStore(context)
        trackedStore.saveTrades(emptyList())

        val pos = ExchangePositionSnapshot(
            positionKey = "BYBIT_DEMO:ETHUSDT:0:LONG",
            exchangeEnvironmentCode = "BYBIT_DEMO",
            symbol = "ETHUSDT",
            side = ProfitPositionSide.LONG,
            positionIdx = 0,
            size = 2.0,
            avgEntryPrice = 3_000.0,
            markPrice = 3_120.0,
            lastPrice = 3_120.0,
            exchangeStopLoss = 2_900.0,
            updatedTimeMillis = 1_700_000_000_000L
        )
        val evaluated = TradeGuidanceCoordinator.evaluateCycle(
            currentSnapshot = ProfitGuidancePersistedSnapshot(),
            syncResult = ExchangePositionSyncResult(isConnected = true, hasCredentials = true, positions = listOf(pos)),
            marketContextsBySymbol = mapOf("ETHUSDT" to PositionMarketContext("ETHUSDT", 3_120.0, 3_120.0, 30.0, 28.0, 60.0, 8.0)),
            nowMillis = 1_700_000_000_000L
        )
        guidanceStore.saveSnapshot(evaluated.updatedSnapshot)

        val reloaded = guidanceStore.getSnapshot()
        assertEquals(1, reloaded.activePositions.size)
        assertEquals("ETHUSDT", reloaded.activePositions.single().symbol)
        assertTrue(trackedStore.getTradesSnapshot().isEmpty())

        val localState = reloaded.activePositions.single()
        assertEquals(
            "REMOTE_NEWER",
            TradeGuidanceCoordinator.resolveFreshnessConflict(localState, 1_700_000_050_000L, 1_700_000_000_000L)
        )
        assertEquals(
            "LOCAL_NEWER",
            TradeGuidanceCoordinator.resolveFreshnessConflict(localState, 1_699_999_999_000L, 1_700_000_050_000L)
        )
    }
}
