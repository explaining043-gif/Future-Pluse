package com.example

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.BotPreferencesStore
import com.example.data.CloudScannerRepository
import com.example.model.AckNotificationOutboxRequestDto
import com.example.model.CloudScannerCycleDto
import com.example.model.CloudScannerHealthSummaryDto
import com.example.model.CloudScannerSymbolDto
import com.example.model.CloudTfSnapshotDto
import com.example.model.CloudTimeframeSummaryDto
import com.example.model.CloudTradingSignalDto
import com.example.model.SignalDirection
import com.example.model.SyncCloudSignalsCursorRequestDto
import com.example.model.TriggeredAlertEvent
import com.example.notifications.SignalNotificationHelper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import retrofit2.Response
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AutonomousCloudSyncTest {

    private fun sampleCloudSignal(
        idx: Int,
        symbol: String = "BTCUSDT",
        expiresAtMs: Long = System.currentTimeMillis() + 3_600_000L,
        outboxStatus: String? = "SENT"
    ): CloudTradingSignalDto {
        val now = System.currentTimeMillis()
        val createdIso = "2026-12-02T00:%02d:%02d.000Z".format(idx / 60, idx % 60)
        return CloudTradingSignalDto(
            signalId = "sig-$idx",
            symbol = symbol,
            direction = "CONFIRMED_LONG",
            entryTimeframe = "15m",
            entryPrice = 91_200.0 + idx,
            entryZoneLow = 91_050.0,
            entryZoneHigh = 91_350.0,
            stopLoss = 89_900.0,
            tp1 = 93_000.0,
            tp2 = 94_800.0,
            tp3 = 96_500.0,
            netRrTp1 = 1.45,
            netRrTp2 = 2.65,
            confidenceScore = 88,
            signalQuality = "HIGH",
            regime = "STRONG_BULLISH_TREND",
            engineVersion = "v2-parity",
            signalReason = "MTF bullish confluence with volume confirmation",
            invalidationCondition = "15m close below 89,900.00",
            scoreSummary = "88/100 (10/10 gates passed)",
            timeframeSummary = CloudTimeframeSummaryDto(
                summary = "1d BULLISH · 4h BULLISH · 1h BULLISH · 15m ENTRY",
                snapshots = mapOf(
                    "1d" to CloudTfSnapshotDto(timeframe = "1d", trendBias = "BULLISH", rsi14 = 61.2),
                    "4h" to CloudTfSnapshotDto(timeframe = "4h", trendBias = "BULLISH", rsi14 = 58.4),
                    "1h" to CloudTfSnapshotDto(timeframe = "1h", trendBias = "BULLISH", rsi14 = 55.9),
                    "15m" to CloudTfSnapshotDto(timeframe = "15m", trendBias = "BULLISH", rsi14 = 52.1)
                )
            ),
            candleConfirmationTimeMs = now - idx * 60_000L,
            expiresAtMs = expiresAtMs,
            createdAt = createdIso,
            outboxEventId = "evt-$idx",
            outboxStatus = outboxStatus
        )
    }

    private class FakeSupabaseScannerApi(
        private val cursorPages: List<CloudTradingSignalDto> = emptyList(),
        private val healthSummary: CloudScannerHealthSummaryDto? = null,
        private val latestCycle: CloudScannerCycleDto? = null
    ) : com.example.data.SupabaseScannerApi {
        val ackCalls = mutableListOf<AckNotificationOutboxRequestDto>()
        val cursorRequests = mutableListOf<SyncCloudSignalsCursorRequestDto>()
        var dispatcherCalls: Int = 0
        var failAckCalls: Boolean = false
        var failHealthCalls: Boolean = false
        var failFirstDispatcherCall: Boolean = false

        override suspend fun getLatestCycles(apiKey: String, authorization: String?, order: String, limit: Int) =
            listOfNotNull(latestCycle)

        override suspend fun getLatestCyclesLegacy(apiKey: String, authorization: String?, order: String, limit: Int) =
            getLatestCycles(apiKey, authorization, order, limit)

        override suspend fun getScannerSymbols(apiKey: String, authorization: String?, order: String, limit: Int) =
            emptyList<CloudScannerSymbolDto>()

        override suspend fun getTradingSignals(
            apiKey: String,
            authorization: String?,
            engineIdFilter: String?,
            order: String,
            limit: Int
        ): List<CloudTradingSignalDto> {
            val wantedEngine = engineIdFilter?.removePrefix("eq.")
            val filtered = if (wantedEngine.isNullOrBlank()) {
                cursorPages
            } else {
                cursorPages.filter { (it.engineId ?: "ATLAS").equals(wantedEngine, ignoreCase = true) }
            }
            return filtered.take(limit)
        }

        override suspend fun syncCloudSignalsCursor(
            apiKey: String,
            authorization: String?,
            body: SyncCloudSignalsCursorRequestDto
        ): List<CloudTradingSignalDto> {
            cursorRequests.add(body)
            val afterCreated = body.afterCreatedAt
            val afterId = body.afterSignalId
            val filtered = if (afterCreated == null) {
                cursorPages
            } else {
                cursorPages.filter { sig ->
                    sig.createdAt > afterCreated || (sig.createdAt == afterCreated && afterId != null && sig.signalId > afterId)
                }
            }
            return filtered.sortedWith(compareBy<CloudTradingSignalDto> { it.createdAt }.thenBy { it.signalId })
                .take(body.limit)
        }

        override suspend fun ackNotificationOutbox(
            apiKey: String,
            authorization: String?,
            body: AckNotificationOutboxRequestDto
        ): Response<Int> {
            if (failAckCalls) {
                return Response.error(
                    503,
                    "unavailable".toResponseBody("text/plain".toMediaType())
                )
            }
            ackCalls.add(body)
            return Response.success(body.eventIds.size)
        }

        override suspend fun getScannerHealthSummary(apiKey: String, authorization: String?): List<CloudScannerHealthSummaryDto> {
            if (failHealthCalls) throw IOException("offline")
            return listOfNotNull(healthSummary)
        }

        override suspend fun triggerScannerDispatcher(
            apiKey: String,
            authorization: String?,
            body: Map<String, Boolean>
        ): Response<Map<String, Any?>> {
            dispatcherCalls++
            if (failFirstDispatcherCall && dispatcherCalls == 1) {
                return Response.error(
                    500,
                    "{\"error\":\"acquire_scanner_cycle_or_recover RPC failed\"}"
                        .toResponseBody("application/json".toMediaType())
                )
            }
            return Response.success(mapOf("success" to true, "action" to "START_NEW"))
        }
    }

    @Test
    fun botPreferencesStore_retainsUnboundedAlertHistoryWithoutTake50Cap() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = BotPreferencesStore(context)
        store.clearTriggeredAlerts()

        val now = System.currentTimeMillis()
        val alerts = (1..75).map { i ->
            TriggeredAlertEvent(
                id = "alert-$i",
                symbol = "BTCUSDT",
                timeframeCode = "15m",
                title = "LONG • BTCUSDT #$i",
                message = "Gate 10/10 verified",
                directionName = SignalDirection.STRONG_LONG.name,
                triggerPrice = 90_000.0 + i,
                stopLoss = 88_500.0,
                takeProfit1 = 92_000.0,
                confidencePct = 88,
                triggeredAtMillis = now + i * 1_000L,
                signalId = "sig-$i"
            )
        }

        val added = store.appendTriggeredAlertsReturningAdded(alerts)
        assertEquals(75, added.size)

        val dupAdded = store.appendTriggeredAlertsReturningAdded(alerts.take(10))
        assertEquals(0, dupAdded.size)

        val stored = store.getTriggeredAlertsSnapshot()
        assertEquals(75, stored.size)
    }

    @Test
    fun cloudScannerRepository_syncsMultiPageCursorWithoutFabricatingTradesAndFlushesOfflineAcks() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = BotPreferencesStore(context)
        store.clearTriggeredAlerts()
        com.example.data.ProfitGuidanceStore(context).saveSnapshot(com.example.model.ProfitGuidancePersistedSnapshot())

        val signals = (1..155).map { idx -> sampleCloudSignal(idx = idx, symbol = if (idx % 2 == 0) "BTCUSDT" else "ETHUSDT") }
        val health = CloudScannerHealthSummaryDto(
            healthStatus = "RUNNING",
            latestCycleId = "cycle-42",
            totalSymbols = 420,
            completedSymbols = 210,
            totalBatches = 70,
            completedBatches = 35,
            activeSymbolCount = 420,
            activeDeviceCount = 2,
            outboxPendingCount = 3,
            outboxSentCount = 5,
            outboxDeliveredCount = 40
        )
        val fakeApi = FakeSupabaseScannerApi(cursorPages = signals, healthSummary = health)
        val repo = CloudScannerRepository(
            context = context,
            injectedApi = fakeApi,
            supabaseUrlOverride = "https://lfvwimnopnjprtexdsga.supabase.co",
            supabaseAnonKeyOverride = "sb_publishable_test_key_0123456789"
        )

        fakeApi.failAckCalls = true
        val initialAckCount = repo.ackOutboxEvent("evt-offline-1", "ACKNOWLEDGED")
        assertEquals(0, initialAckCount)
        assertEquals(1, store.getPendingOutboxAcksSnapshot().size)

        fakeApi.failAckCalls = false
        val outcome = repo.syncMissedAndNewSignals(recordSyncedAlerts = true, ackDelivered = true)
        assertNull(outcome.errorMessage)
        assertEquals(155, outcome.allCachedSignals.size)
        assertEquals(155, outcome.newlySyncedSignals.size)
        assertEquals(155, outcome.appendedAlerts.size)
        assertEquals(2, fakeApi.cursorRequests.size)
        assertTrue(store.getPendingOutboxAcksSnapshot().isEmpty())
        assertTrue(fakeApi.ackCalls.any { it.status == "ACKNOWLEDGED" && it.eventIds.contains("evt-offline-1") })
        assertTrue(fakeApi.ackCalls.any { it.status == "DELIVERED" && it.eventIds.size == 155 })

        val savedCursor = store.getCloudSyncCursor()
        assertNotNull(savedCursor)
        assertEquals("sig-155", savedCursor?.lastSignalId)

        val positions = com.example.data.ProfitGuidanceStore(context).getSnapshot().activePositions
        assertTrue(positions.isEmpty())

        val liveHealth = repo.fetchHealthSummary()
        assertEquals("RUNNING", liveHealth?.healthStatus)
        fakeApi.failHealthCalls = true
        val offlineCachedHealth = repo.fetchHealthSummary()
        assertEquals("RUNNING", offlineCachedHealth?.healthStatus)
        assertEquals(420, offlineCachedHealth?.activeSymbolCount)
    }

    @Test
    fun notificationHelper_parsesCanonicalFieldsAndPostsGroupedMissedRecoveryNotification() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        val payload = SignalNotificationHelper.parseFcmPayload(
            data = mapOf(
                "type" to "CLOUD_MTF_SIGNAL",
                "symbol" to "SOLUSDT",
                "timeframe" to "15m",
                "direction" to "CONFIRMED_LONG",
                "signal_id" to "sig-sol-9",
                "event_id" to "evt-sol-9",
                "entry_price" to "182.45",
                "entry_zone_low" to "181.90",
                "entry_zone_high" to "182.90",
                "stop_loss" to "178.00",
                "tp1" to "189.00",
                "tp2" to "194.50",
                "tp3" to "201.00",
                "confidence" to "91",
                "signal_reason" to "Golden pocket + CVD breakout"
            )
        )
        assertEquals("sig-sol-9", payload.signalId)
        assertEquals("evt-sol-9", payload.outboxEventId)
        assertEquals(181.90, payload.entryZoneLow ?: 0.0, 0.01)
        assertEquals(194.50, payload.tp2 ?: 0.0, 0.01)
        assertEquals(201.00, payload.tp3 ?: 0.0, 0.01)

        val missedSignals = listOf(
            sampleCloudSignal(1, symbol = "BTCUSDT"),
            sampleCloudSignal(2, symbol = "ETHUSDT"),
            sampleCloudSignal(3, symbol = "SOLUSDT")
        )
        val posted = SignalNotificationHelper.postMissedSignalsRecoveryNotification(context, missedSignals)
        assertTrue(posted)
        val shadowNm = Shadows.shadowOf(context.getSystemService(NotificationManager::class.java))
        assertTrue(shadowNm.allNotifications.any { it.extras.getString("android.title")?.contains("3 Missed Cloud Signals") == true })
    }

    @Test
    fun cloudScannerRepository_triggerCloudScanCallsDispatcherWithoutClientRecoverRpc() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fakeApi = FakeSupabaseScannerApi().apply {
            failFirstDispatcherCall = true
        }
        val repo = CloudScannerRepository(
            context = context,
            injectedApi = fakeApi,
            supabaseUrlOverride = "https://lfvwimnopnjprtexdsga.supabase.co",
            supabaseAnonKeyOverride = "sb_publishable_test_key_0123456789"
        )

        val firstAttempt = repo.triggerCloudScan(force = false)
        assertTrue(!firstAttempt)
        assertEquals(1, fakeApi.dispatcherCalls)

        val secondAttempt = repo.triggerCloudScan(force = true)
        assertTrue(secondAttempt)
        assertEquals(2, fakeApi.dispatcherCalls)
    }
}
