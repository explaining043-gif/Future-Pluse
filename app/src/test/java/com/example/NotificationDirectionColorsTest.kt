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
import com.example.model.ExchangePositionSnapshot
import com.example.model.MonitoredPositionState
import com.example.model.PositionOriginKind
import com.example.model.ProfitExitAction
import com.example.model.ProfitGuidanceAlertPreferences
import com.example.model.ProfitGuidanceAlertType
import com.example.model.ProfitPositionSide
import com.example.model.SignalDirection
import com.example.model.TriggeredAlertEvent
import com.example.notifications.FuturesFirebaseMessagingService
import com.example.notifications.SignalNotificationHelper
import com.example.profitmanagement.TradeGuidanceNotificationManager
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
    fun `profit guidance alerts use FuturePlus Blue accent, inline coin badge, and directional badges`() {
        val sides = listOf(ProfitPositionSide.LONG to "LONG", ProfitPositionSide.SHORT to "SHORT")
        sides.forEach { (side, expectedBadge) ->
            val key = "MANUAL:BTCUSDT:0:${side.name}"
            val notif = com.example.model.ProfitGuidanceNotification(
                dedupKey = "BTCUSDT:${side.name}:MILESTONE_50",
                lifecycleId = "life-${side.name}",
                positionKey = key,
                symbol = "BTCUSDT",
                side = side,
                alertType = ProfitGuidanceAlertType.TP_REACHED,
                title = "50% Milestone • BTCUSDT ${side.name}",
                body = "Manual confirmation suggested to protect profit",
                triggerPrice = if (side == ProfitPositionSide.LONG) 93_000.0 else 89_000.0,
                createdAtMillis = 1_700_000_001_000L
            )
            notificationManager.cancelAll()
            TradeGuidanceNotificationManager.postSystemNotification(context, notif)
            val posted = Shadows.shadowOf(notificationManager).allNotifications.single()
            assertEquals(SignalNotificationHelper.COLOR_FUTUREPLUS_BLUE, posted.color)
            val badge = inflateCollapsedHeader(posted).findViewById<TextView>(R.id.notif_direction_badge)
            assertEquals(expectedBadge, badge.text.toString())
        }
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
        TradeGuidanceNotificationManager.ensureChannel(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ids = notificationManager.notificationChannels.map { it.id }
            assertEquals(ids.distinct().size, ids.size)
            assertEquals(7, ids.size)
            assertTrue(ids.contains(SignalNotificationHelper.CHANNEL_PRIORITY_HIGH))
            assertTrue(ids.contains(SignalNotificationHelper.CHANNEL_PRIORITY_MEDIUM))
            assertTrue(ids.contains(SignalNotificationHelper.CHANNEL_PRIORITY_LOW))
            assertTrue(ids.contains(TradeGuidanceNotificationManager.CHANNEL_PROFIT_GUIDANCE_ID))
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
