package com.example

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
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
import org.junit.Assert.assertNotEquals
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
        SignalNotificationHelper.clearDedupeCacheForTesting()
    }

    private fun extractLargeIconBitmap(notification: Notification): Bitmap? {
        val largeIcon = notification.getLargeIcon() ?: return null
        return Shadows.shadowOf(largeIcon).bitmap
    }

    private fun inflateCollapsedHeader(notification: Notification): View {
        val remoteViews = notification.contentView
        assertNotNull("Expected collapsed RemoteViews for DecoratedCustomViewStyle", remoteViews)
        val parent = FrameLayout(context)
        return remoteViews!!.apply(context, parent)
    }

    @Test
    fun `signal notifications apply FuturePlus Blue accent, inline transparent coin icon, and direction badge`() {
        val cases = listOf(
            Triple("SIGLONGUSDT", SignalDirection.LONG.name, "LONG"),
            Triple("SIGSLONGUSDT", SignalDirection.STRONG_LONG.name, "LONG"),
            Triple("SIGSHORTUSDT", SignalDirection.SHORT.name, "SHORT"),
            Triple("SIGSSHORTUSDT", SignalDirection.STRONG_SHORT.name, "SHORT"),
            Triple("SIGNEUTRALUSDT", SignalDirection.NEUTRAL.name, "NEUTRAL"),
            Triple("SIGBULLUSDT", "BULLISH_REVERSAL", "LONG"),
            Triple("SIGBEARUSDT", "BEARISH_REVERSAL", "SHORT")
        )

        cases.forEachIndexed { idx, (symbol, dirName, expectedBadge) ->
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
            assertEquals("Left small icon color must be FuturePlus Blue", SignalNotificationHelper.COLOR_FUTUREPLUS_BLUE, posted.color)
            assertEquals(R.drawable.ic_notification, posted.smallIcon.resId)

            val inflated = inflateCollapsedHeader(posted)
            val badgeView = inflated.findViewById<TextView>(R.id.notif_direction_badge)
            val titleView = inflated.findViewById<TextView>(R.id.notif_title)
            val coinView = inflated.findViewById<ImageView>(R.id.notif_coin_icon)
            assertEquals(expectedBadge, badgeView.text.toString())
            assertEquals("$dirName • $symbol", titleView.text.toString())
            assertEquals(View.VISIBLE, coinView.visibility)

            val largeIcon = extractLargeIconBitmap(posted)
            assertNotNull("App logo large icon expected", largeIcon)
        }

        val btcIcon = SignalNotificationHelper.createCoinLargeIcon(context, "BTCUSDT", SignalNotificationHelper.NotificationTone.BULLISH)
        val ethIcon = SignalNotificationHelper.createCoinLargeIcon(context, "ETHUSDT", SignalNotificationHelper.NotificationTone.BULLISH)
        assertNotNull(btcIcon)
        assertNotNull(ethIcon)
        // Corners outside the round coin glyph MUST remain transparent (alpha == 0) — never a green/red square box
        assertEquals(0, Color.alpha(btcIcon!!.getPixel(0, 0)))
        assertEquals(0, Color.alpha(ethIcon!!.getPixel(0, 0)))
        assertTrue("Different coins should render distinct fallback/emblem bitmaps", !btcIcon.sameAs(ethIcon))
    }

    @Test
    fun `trade lifecycle alerts use FuturePlus Blue accent, inline coin badge, and correct directional badges`() {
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
                tradeId = "trade-long-${alertType.name}",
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
            assertEquals(SignalNotificationHelper.COLOR_FUTUREPLUS_BLUE, longPosted.color)
            val longBadge = inflateCollapsedHeader(longPosted).findViewById<TextView>(R.id.notif_direction_badge)
            assertEquals("LONG", longBadge.text.toString())

            val shortEvent = longEvent.copy(
                id = "short-${alertType.name}",
                tradeId = "trade-short-${alertType.name}",
                direction = TradeDirection.SHORT,
                title = "${alertType.label} • BTCUSDT SHORT",
                message = "Short trade event"
            )
            notificationManager.cancelAll()
            assertTrue(SignalNotificationHelper.postTradeAlert(context, shortEvent))
            val shortPosted = Shadows.shadowOf(notificationManager).allNotifications.single()
            assertEquals(SignalNotificationHelper.COLOR_FUTUREPLUS_BLUE, shortPosted.color)
            val shortBadge = inflateCollapsedHeader(shortPosted).findViewById<TextView>(R.id.notif_direction_badge)
            assertEquals("SHORT", shortBadge.text.toString())
        }

        val bearishReversalAgainstLong = TradeNotificationEvent(
            id = "rev-long",
            tradeId = "trade-long-rev",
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
        assertEquals(SignalNotificationHelper.COLOR_FUTUREPLUS_BLUE, revLongPosted.color)
        assertEquals(
            SignalNotificationHelper.NotificationTone.BEARISH,
            SignalNotificationHelper.resolveToneForTradeEvent(bearishReversalAgainstLong)
        )

        val connLost = bearishReversalAgainstLong.copy(
            id = "conn-lost",
            tradeId = "trade-conn-lost",
            alertType = TradeAlertType.CONNECTION_LOST,
            title = "CONNECTION LOST • ETHUSDT"
        )
        notificationManager.cancelAll()
        assertTrue(SignalNotificationHelper.postTradeAlert(context, connLost))
        val connLostPosted = Shadows.shadowOf(notificationManager).allNotifications.single()
        assertEquals(SignalNotificationHelper.COLOR_FUTUREPLUS_BLUE, connLostPosted.color)
        assertEquals(
            "FEED LOST",
            inflateCollapsedHeader(connLostPosted).findViewById<TextView>(R.id.notif_direction_badge).text.toString()
        )
    }

    @Test
    fun `fcm notifications apply FuturePlus Blue branding and RemoteViews rendering`() {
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
        assertEquals(SignalNotificationHelper.COLOR_FUTUREPLUS_BLUE, shortTpNotif.color)
        assertEquals(
            "SHORT",
            inflateCollapsedHeader(shortTpNotif).findViewById<TextView>(R.id.notif_direction_badge).text.toString()
        )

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
        assertEquals(SignalNotificationHelper.COLOR_FUTUREPLUS_BLUE, neutralNotif.color)
        assertNotNull(extractLargeIconBitmap(neutralNotif))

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
        assertEquals(SignalNotificationHelper.COLOR_FUTUREPLUS_BLUE, fcmPosted.color)
        assertEquals(R.drawable.ic_notification, fcmPosted.smallIcon.resId)
        assertEquals(
            "LONG",
            inflateCollapsedHeader(fcmPosted).findViewById<TextView>(R.id.notif_direction_badge).text.toString()
        )
    }

    @Test
    fun `monitor notification uses FuturePlus Blue app logo and ensureChannels provisions 7 unique channels`() {
        SignalNotificationHelper.ensureChannels(context)
        SignalNotificationHelper.ensureChannels(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ids = notificationManager.notificationChannels.map { it.id }
            assertEquals(ids.distinct().size, ids.size)
            assertEquals(7, ids.size)
            assertTrue(ids.contains(SignalNotificationHelper.CHANNEL_PRIORITY_HIGH))
            assertTrue(ids.contains(SignalNotificationHelper.CHANNEL_PRIORITY_MEDIUM))
            assertTrue(ids.contains(SignalNotificationHelper.CHANNEL_PRIORITY_LOW))
        }
        val monitor = SignalNotificationHelper.buildMonitorNotification(
            context = context,
            statusText = "LIVE WS • 1 live trade"
        )
        assertEquals(SignalNotificationHelper.COLOR_FUTUREPLUS_BLUE, monitor.color)
        assertEquals(R.drawable.ic_notification, monitor.smallIcon.resId)
        assertNotNull(extractLargeIconBitmap(monitor))
        assertEquals(
            SignalNotificationHelper.COLOR_FUTUREPLUS_BLUE,
            ContextCompat.getColor(context, R.color.notification_futureplus_blue)
        )
    }
}
