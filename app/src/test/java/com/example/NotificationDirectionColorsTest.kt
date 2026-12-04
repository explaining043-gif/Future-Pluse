package com.example

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.example.model.SignalDirection
import com.example.model.TradeAlertType
import com.example.model.TradeDirection
import com.example.model.TradeNotificationEvent
import com.example.model.TradePriceSource
import com.example.model.TriggeredAlertEvent
import com.example.notifications.FuturesFirebaseMessagingService
import com.example.notifications.SignalNotificationHelper
import com.google.firebase.messaging.RemoteMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotificationDirectionColorsTest {

    private lateinit var context: Application
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = context.getSystemService(NotificationManager::class.java)
        notificationManager.cancelAll()
    }

    private fun extractLargeIconBitmap(notification: Notification): Bitmap? {
        val largeIcon = notification.getLargeIcon() ?: return null
        return Shadows.shadowOf(largeIcon).bitmap
    }

    @Test
    fun `signal notifications apply yellow app logo color on left and direction ringed coin badge on right`() {
        val cases = listOf(
            Triple("SIGLONGUSDT", SignalDirection.LONG.name, SignalNotificationHelper.COLOR_BULLISH_GREEN),
            Triple("SIGSLONGUSDT", SignalDirection.STRONG_LONG.name, SignalNotificationHelper.COLOR_BULLISH_GREEN),
            Triple("SIGSHORTUSDT", SignalDirection.SHORT.name, SignalNotificationHelper.COLOR_BEARISH_RED),
            Triple("SIGSSHORTUSDT", SignalDirection.STRONG_SHORT.name, SignalNotificationHelper.COLOR_BEARISH_RED),
            Triple("SIGNEUTRALUSDT", SignalDirection.NEUTRAL.name, SignalNotificationHelper.COLOR_NEUTRAL_GRAY),
            Triple("SIGBULLUSDT", "BULLISH_REVERSAL", SignalNotificationHelper.COLOR_BULLISH_GREEN),
            Triple("SIGBEARUSDT", "BEARISH_REVERSAL", SignalNotificationHelper.COLOR_BEARISH_RED)
        )

        cases.forEachIndexed { idx, (symbol, dirName, expectedColor) ->
            notificationManager.cancelAll()
            val event = TriggeredAlertEvent(
                id = "sig-$idx",
                symbol = symbol,
                timeframeCode = "15m",
                title = "$dirName • $symbol",
                message = "Direction color verification",
                directionName = dirName,
                triggerPrice = 90_000.0,
                stopLoss = 88_000.0,
                takeProfit1 = 93_000.0,
                confidencePct = 90,
                triggeredAtMillis = 1_700_000_000_000L + idx
            )
            assertTrue(SignalNotificationHelper.postSignalAlert(context, event))

            val posted = Shadows.shadowOf(notificationManager).allNotifications.single()
            assertEquals("Left small icon color must be app yellow", SignalNotificationHelper.COLOR_APP_YELLOW, posted.color)
            assertEquals(R.drawable.ic_notification, posted.smallIcon.resId)
            val bitmap = extractLargeIconBitmap(posted)
            assertNotNull("Large icon missing for $dirName", bitmap)
            assertEquals("Large icon direction ring mismatch for $dirName", expectedColor, bitmap!!.getPixel(6, 6))
        }

        val btcIcon = SignalNotificationHelper.createCoinLargeIcon(context, "BTCUSDT", SignalNotificationHelper.NotificationTone.BULLISH)
        val ethIcon = SignalNotificationHelper.createCoinLargeIcon(context, "ETHUSDT", SignalNotificationHelper.NotificationTone.BULLISH)
        assertNotNull(btcIcon)
        assertNotNull(ethIcon)
        assertTrue(
            "Different coins should render distinct coin icons",
            btcIcon!!.getPixel(32, 64) != ethIcon!!.getPixel(32, 64)
        )
    }

    @Test
    fun `trade lifecycle alerts use yellow app accent and direction aware coin icon ring`() {
        val directionalTypes = listOf(
            TradeAlertType.TRADE_ENTRY_CONFIRMED,
            TradeAlertType.TP1_HIT,
            TradeAlertType.TP2_HIT,
            TradeAlertType.TP3_HIT,
            TradeAlertType.STOP_LOSS_HIT,
            TradeAlertType.BREAK_EVEN_TRIGGERED,
            TradeAlertType.TRAILING_SL_UPDATED
        )

        directionalTypes.forEach { alertType ->
            val longEvent = TradeNotificationEvent(
                id = "long-${alertType.name}",
                tradeId = "trade-long",
                symbol = "BTCUSDT",
                timeframeCode = "15m",
                direction = TradeDirection.LONG,
                alertType = alertType,
                title = "${alertType.label} • BTCUSDT LONG",
                message = "Long trade event",
                triggerPrice = 91_000.0,
                priceSource = TradePriceSource.LAST_PRICE,
                stopLoss = 89_000.0,
                tp1 = 93_000.0,
                isEstimatedPnl = true,
                timestampMillis = 1_700_000_001_000L
            )
            notificationManager.cancelAll()
            assertTrue(SignalNotificationHelper.postTradeAlert(context, longEvent))
            val longPosted = Shadows.shadowOf(notificationManager).allNotifications.single()
            assertEquals(SignalNotificationHelper.COLOR_APP_YELLOW, longPosted.color)
            assertEquals(
                "LONG ${alertType.name} coin ring should be GREEN",
                SignalNotificationHelper.COLOR_BULLISH_GREEN,
                extractLargeIconBitmap(longPosted)?.getPixel(6, 6)
            )

            val shortEvent = longEvent.copy(
                id = "short-${alertType.name}",
                tradeId = "trade-short",
                direction = TradeDirection.SHORT,
                title = "${alertType.label} • BTCUSDT SHORT",
                message = "Short trade event"
            )
            notificationManager.cancelAll()
            assertTrue(SignalNotificationHelper.postTradeAlert(context, shortEvent))
            val shortPosted = Shadows.shadowOf(notificationManager).allNotifications.single()
            assertEquals(SignalNotificationHelper.COLOR_APP_YELLOW, shortPosted.color)
            assertEquals(
                "SHORT ${alertType.name} coin ring should be RED",
                SignalNotificationHelper.COLOR_BEARISH_RED,
                extractLargeIconBitmap(shortPosted)?.getPixel(6, 6)
            )
        }

        // Opposing reversal warnings invert toward the incoming reversal direction
        val bearishReversalAgainstLong = TradeNotificationEvent(
            id = "rev-long",
            tradeId = "trade-long",
            symbol = "ETHUSDT",
            timeframeCode = "15m",
            direction = TradeDirection.LONG,
            alertType = TradeAlertType.REVERSAL_WARNING,
            title = "REVERSAL WARNING • ETHUSDT LONG",
            message = "Bearish reversal risk detected",
            triggerPrice = 3_200.0,
            priceSource = TradePriceSource.LAST_PRICE,
            stopLoss = 3_100.0,
            tp1 = 3_400.0,
            isEstimatedPnl = true,
            timestampMillis = 1_700_000_002_000L
        )
        notificationManager.cancelAll()
        assertTrue(SignalNotificationHelper.postTradeAlert(context, bearishReversalAgainstLong))
        val revLongPosted = Shadows.shadowOf(notificationManager).allNotifications.single()
        assertEquals(SignalNotificationHelper.COLOR_APP_YELLOW, revLongPosted.color)
        assertEquals(
            SignalNotificationHelper.COLOR_BEARISH_RED,
            extractLargeIconBitmap(revLongPosted)?.getPixel(6, 6)
        )

        val bullishReversalAgainstShort = bearishReversalAgainstLong.copy(
            id = "rev-short",
            tradeId = "trade-short",
            direction = TradeDirection.SHORT,
            title = "REVERSAL WARNING • ETHUSDT SHORT",
            message = "Bullish reversal risk detected"
        )
        notificationManager.cancelAll()
        assertTrue(SignalNotificationHelper.postTradeAlert(context, bullishReversalAgainstShort))
        val revShortPosted = Shadows.shadowOf(notificationManager).allNotifications.single()
        assertEquals(SignalNotificationHelper.COLOR_APP_YELLOW, revShortPosted.color)
        assertEquals(
            SignalNotificationHelper.COLOR_BULLISH_GREEN,
            extractLargeIconBitmap(revShortPosted)?.getPixel(6, 6)
        )

        // Technical connection alerts stay NEUTRAL GRAY on coin ring
        val connLost = bearishReversalAgainstLong.copy(
            id = "conn-lost",
            alertType = TradeAlertType.CONNECTION_LOST,
            title = "CONNECTION LOST • ETHUSDT"
        )
        notificationManager.cancelAll()
        assertTrue(SignalNotificationHelper.postTradeAlert(context, connLost))
        val connLostPosted = Shadows.shadowOf(notificationManager).allNotifications.single()
        assertEquals(SignalNotificationHelper.COLOR_APP_YELLOW, connLostPosted.color)
        assertEquals(
            SignalNotificationHelper.COLOR_NEUTRAL_GRAY,
            extractLargeIconBitmap(connLostPosted)?.getPixel(6, 6)
        )
    }

    @Test
    fun `fcm notifications use yellow app icon color and coin large icon or yellow app fallback`() {
        // SHORT TP1 keeps RED ring on coin icon and yellow left app color
        val shortTpPayload = SignalNotificationHelper.parseFcmPayload(
            data = mapOf(
                "type" to "TP1_HIT",
                "symbol" to "SOLUSDT",
                "trade_id" to "t-short-1",
                "direction" to "SHORT",
                "title" to "TP1 Hit • SOLUSDT SHORT",
                "body" to "Target 1 reached for short position"
            )
        )
        assertTrue(SignalNotificationHelper.postFcmPushNotification(context, shortTpPayload))
        val shortTpNotif = Shadows.shadowOf(notificationManager).allNotifications.single()
        assertEquals(SignalNotificationHelper.COLOR_APP_YELLOW, shortTpNotif.color)
        assertEquals(
            SignalNotificationHelper.COLOR_BEARISH_RED,
            extractLargeIconBitmap(shortTpNotif)?.getPixel(6, 6)
        )

        // Notification without symbol falls back to yellow app logo on right too
        notificationManager.cancelAll()
        val neutralPayload = SignalNotificationHelper.parseFcmPayload(
            data = mapOf(
                "direction" to "NO_TRADE",
                "title" to "Monitor Stopped",
                "body" to "Background signal scan stopped"
            )
        )
        assertTrue(SignalNotificationHelper.postFcmPushNotification(context, neutralPayload))
        val neutralNotif = Shadows.shadowOf(notificationManager).allNotifications.single()
        assertEquals(SignalNotificationHelper.COLOR_APP_YELLOW, neutralNotif.color)
        assertEquals(
            SignalNotificationHelper.COLOR_APP_YELLOW,
            extractLargeIconBitmap(neutralNotif)?.getPixel(6, 6)
        )

        // FirebaseMessagingService.onMessageReceived handles live incoming FCM RemoteMessage
        notificationManager.cancelAll()
        val fcmService = Robolectric.buildService(FuturesFirebaseMessagingService::class.java)
            .create()
            .get()
        val bundle = Bundle().apply {
            putString("google.message_id", "fcm-msg-100")
            putString("symbol", "BTCUSDT")
            putString("direction", "STRONG_LONG")
            putString("title", "Strong Long • BTCUSDT")
            putString("body", "High accuracy bullish breakout")
        }
        fcmService.onMessageReceived(RemoteMessage(bundle))

        val fcmPosted = Shadows.shadowOf(notificationManager).allNotifications.single()
        assertEquals(SignalNotificationHelper.COLOR_APP_YELLOW, fcmPosted.color)
        assertEquals(R.drawable.ic_notification, fcmPosted.smallIcon.resId)
        assertEquals(
            SignalNotificationHelper.COLOR_BULLISH_GREEN,
            extractLargeIconBitmap(fcmPosted)?.getPixel(6, 6)
        )
    }

    @Test
    fun `monitor notification uses yellow app logo and ensureChannels does not create duplicates`() {
        SignalNotificationHelper.ensureChannels(context)
        SignalNotificationHelper.ensureChannels(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ids = notificationManager.notificationChannels.map { it.id }
            assertEquals(ids.distinct().size, ids.size)
            assertEquals(4, ids.size)
        }
        val monitor = SignalNotificationHelper.buildMonitorNotification(
            context = context,
            statusText = "LIVE WS • 1 live trade"
        )
        assertEquals(SignalNotificationHelper.COLOR_APP_YELLOW, monitor.color)
        assertEquals(R.drawable.ic_notification, monitor.smallIcon.resId)
        assertEquals(
            SignalNotificationHelper.COLOR_APP_YELLOW,
            extractLargeIconBitmap(monitor)?.getPixel(6, 6)
        )
    }
}
