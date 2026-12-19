package com.example

import com.example.data.FcmTokenRepository
import com.example.data.SupabaseFcmTokenUpsertDto
import com.example.notifications.SignalNotificationHelper
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FcmAndSupabaseSyncTest {

    @Test
    fun parseFcmPayload_routesTradeLifecyclePayloadToTradeChannel() {
        val payload = SignalNotificationHelper.parseFcmPayload(
            data = mapOf(
                "type" to "TP1_HIT",
                "symbol" to " btcusdt ",
                "timeframe" to "15m",
                "trade_id" to "trade-901",
                "direction" to "long",
                "price" to "92500.5",
                "sl" to "90800.0",
                "tp1" to "92500.0"
            ),
            notificationTitle = null,
            notificationBody = "TP1 reached"
        )

        assertEquals(
            com.example.profitmanagement.TradeGuidanceNotificationManager.CHANNEL_PROFIT_GUIDANCE_ID,
            payload.channelId
        )
        assertEquals("BTCUSDT", payload.symbol)
        assertEquals("15m", payload.timeframeCode)
        assertEquals("TRADES", payload.destinationTab)
        assertEquals("trade-901", payload.tradeId)
        assertEquals("LONG", payload.directionName)
        assertEquals(92500.5, payload.triggerPrice ?: 0.0, 0.001)
        assertEquals(90800.0, payload.stopLoss ?: 0.0, 0.001)
        assertEquals(92500.0, payload.tp1 ?: 0.0, 0.001)
        assertEquals("BTCUSDT (15m) • LONG", payload.title)
        assertEquals("TP1 reached", payload.body)
    }

    @Test
    fun parseFcmPayload_routesSignalPayloadToSignalChannel() {
        val payload = SignalNotificationHelper.parseFcmPayload(
            data = mapOf(
                "type" to "SIGNAL_ALERT",
                "pair" to "ethusdt",
                "timeframeCode" to "1h",
                "direction" to "STRONG_SHORT",
                "title" to "Short Signal ETHUSDT",
                "message" to "Confluence 91/100 confirmed",
                "triggerPrice" to "3420.0",
                "stopLoss" to "3490.0",
                "takeProfit1" to "3310.0"
            )
        )

        assertEquals(SignalNotificationHelper.CHANNEL_SIGNALS_ID, payload.channelId)
        assertEquals("ETHUSDT", payload.symbol)
        assertEquals("1h", payload.timeframeCode)
        assertEquals("CHART", payload.destinationTab)
        assertNull(payload.tradeId)
        assertEquals("Short Signal ETHUSDT", payload.title)
        assertEquals("Confluence 91/100 confirmed", payload.body)
        assertEquals(3420.0, payload.triggerPrice ?: 0.0, 0.001)
    }

    @Test
    fun parseFcmPayload_routesGenericCloudPushToFcmChannelAndAlertsTab() {
        val payload = SignalNotificationHelper.parseFcmPayload(
            data = emptyMap(),
            notificationTitle = "Market Regime Update",
            notificationBody = "High volatility detected across BTC pairs"
        )

        assertEquals(SignalNotificationHelper.CHANNEL_FCM_PUSH_ID, payload.channelId)
        assertEquals("ALERTS", payload.destinationTab)
        assertNull(payload.symbol)
        assertEquals("Market Regime Update", payload.title)
        assertEquals("High volatility detected across BTC pairs", payload.body)
    }

    @Test
    fun parseFcmPayload_respectsExplicitTabOverride() {
        val payload = SignalNotificationHelper.parseFcmPayload(
            data = mapOf(
                "symbol" to "SOLUSDT",
                "tab" to "ALERTS"
            ),
            notificationTitle = "SOL Alert",
            notificationBody = "Open alerts log"
        )

        assertEquals("SOLUSDT", payload.symbol)
        assertEquals("ALERTS", payload.destinationTab)
    }

    @Test
    fun supabaseConfigValidation_rejectsPlaceholdersAndNonHttps() {
        assertFalse(
            FcmTokenRepository.isSupabaseConfigured(
                "YOUR_SUPABASE_PROJECT_URL",
                "YOUR_SUPABASE_ANON_KEY"
            )
        )
        assertFalse(
            FcmTokenRepository.isSupabaseConfigured(
                "http://insecure-example.supabase.co",
                "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.validlengthkey"
            )
        )
        assertFalse(
            FcmTokenRepository.isSupabaseConfigured(
                "https://abcdefg.supabase.co",
                "short"
            )
        )
        assertTrue(
            FcmTokenRepository.isSupabaseConfigured(
                "https://abcdefg.supabase.co",
                "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.example_valid_anon_key_123"
            )
        )
        assertTrue(
            FcmTokenRepository.isSupabaseConfigured(
                "https://abcdefg.supabase.co",
                "sb_publishable_dummy_test_key_0123456789"
            )
        )
        assertTrue(
            FcmTokenRepository.isSupabaseConfigured(
                "\"https://abcdefg.supabase.co\"",
                "\"sb_publishable_dummy_test_key_0123456789\""
            )
        )
        assertFalse(
            FcmTokenRepository.isSupabaseConfigured(
                "https://",
                "sb_publishable_dummy_test_key_0123456789"
            )
        )
        assertFalse(
            FcmTokenRepository.isSupabaseConfigured(
                "https://abcdefg.supabase.co",
                "sb_secret_dummy_test_key_0123456789"
            )
        )
        assertTrue(
            FcmTokenRepository.isServiceRoleKey(
                "eyJhbGciOiJIUzI1NiJ9.eyJyb2xlIjoic2VydmljZV9yb2xlIn0.sig"
            )
        )
        assertNull(
            FcmTokenRepository.configurationErrorMessage(
                url = "https://abcdefg.supabase.co",
                anonKey = "sb_publishable_dummy_test_key_0123456789",
                serviceRoleBlocked = false
            )
        )
        assertTrue(
            FcmTokenRepository.configurationErrorMessage(
                url = "https://abcdefg.supabase.co",
                anonKey = "",
                serviceRoleBlocked = true
            )?.contains("service-role", ignoreCase = true) == true
        )
        assertTrue(
            FcmTokenRepository.configurationErrorMessage(
                url = "YOUR_SUPABASE_PROJECT_URL",
                anonKey = "YOUR_SUPABASE_ANON_KEY",
                serviceRoleBlocked = false
            )?.contains("not configured yet", ignoreCase = true) == true
        )
    }

    @Test
    fun buildAuthorizationHeader_omitsBearerForPublishableKeyAndIncludesForJwt() {
        assertNull(
            FcmTokenRepository.buildAuthorizationHeader("sb_publishable_dummy_test_key_0123456789")
        )
        val dummyJwt = "eyJhbGciOiJIUzI1NiJ9.eyJyb2xlIjoiYW5vbiJ9.signature"
        assertEquals(
            "Bearer $dummyJwt",
            FcmTokenRepository.buildAuthorizationHeader(dummyJwt)
        )
    }

    @Test
    fun normalizeBaseUrlAndIsoTimestamp_formatCorrectly() {
        assertEquals(
            "https://abcdefg.supabase.co/",
            FcmTokenRepository.normalizeBaseUrl("https://abcdefg.supabase.co")
        )
        assertEquals(
            "https://abcdefg.supabase.co/",
            FcmTokenRepository.normalizeBaseUrl("https://abcdefg.supabase.co/")
        )
        assertEquals(
            "1970-01-01T00:00:00.000Z",
            FcmTokenRepository.formatIso8601Utc(0L)
        )
    }

    @Test
    fun supabaseDto_moshiSerializesExpectedSnakeCaseColumns() {
        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        val adapter = moshi.adapter(SupabaseFcmTokenUpsertDto::class.java)
        val dto = SupabaseFcmTokenUpsertDto(
            deviceId = "device-uuid-1",
            fcmToken = "fcm-token-abc",
            platform = "android",
            appId = "com.aistudio.futurespulse.kzxqmw",
            appVersion = "1.0",
            notificationsEnabled = true,
            updatedAtIso = "2026-11-24T12:00:00.000Z"
        )

        val json = adapter.toJson(dto)
        assertTrue(json.contains("\"device_id\":\"device-uuid-1\""))
        assertTrue(json.contains("\"fcm_token\":\"fcm-token-abc\""))
        assertTrue(json.contains("\"notifications_enabled\":true"))
        assertTrue(json.contains("\"updated_at\":\"2026-11-24T12:00:00.000Z\""))

        val roundTrip = adapter.fromJson(json)
        assertEquals(dto, roundTrip)
    }
}
