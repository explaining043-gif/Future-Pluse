package com.example

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import com.example.analysis.SignalStabilityTracker
import com.example.analysis.TradeTrackingEngine
import com.example.model.CloudTradingSignalDto
import com.example.model.ContractSpecification
import com.example.model.HighAccuracyDecision
import com.example.model.HighAccuracyEvaluation
import com.example.model.HighAccuracySignalState
import com.example.model.NotificationEventPriority
import com.example.model.NotificationPreferenceCategory
import com.example.model.OriginalSignalSnapshot
import com.example.model.SignalDirection
import com.example.model.Timeframe
import com.example.model.TrackedTradeRecord
import com.example.model.TradeAlertType
import com.example.model.TradeDirection
import com.example.model.TradeEntryMethod
import com.example.model.TradeLifecycleState
import com.example.model.TradeNotificationEvent
import com.example.model.TradeNotificationPreferences
import com.example.model.TradePriceSource
import com.example.model.TriggeredAlertEvent
import com.example.model.VerifiedFinalTradeSummary
import com.example.notifications.FuturesCoinLogoMapper
import com.example.notifications.SignalNotificationHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Comprehensive verification suite covering Categories A through E of the
 * FuturePlus Branding & Notification System upgrade.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FuturePlusBrandingAndNotificationsTest {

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

    // ---------------------------------------------------------
    // Category A — App Icon, Adaptive Monochrome & FuturePlus Blue Identity
    // ---------------------------------------------------------

    @Test
    fun categoryA_futurePlusBlueBrandResourcesAndLauncherIconsPresent() {
        assertEquals(0xFF135BEC.toInt(), SignalNotificationHelper.COLOR_FUTUREPLUS_BLUE)
        assertEquals(
            0xFF135BEC.toInt(),
            ContextCompat.getColor(context, R.color.notification_futureplus_blue)
        )
        assertNotNull(ContextCompat.getDrawable(context, R.drawable.ic_notification))
        assertNotNull(ContextCompat.getDrawable(context, R.drawable.ic_launcher_background))
        assertNotNull(ContextCompat.getDrawable(context, R.drawable.ic_launcher_foreground))
        assertNotNull(ContextCompat.getDrawable(context, R.drawable.ic_launcher_monochrome))

        val appLogoBmp = SignalNotificationHelper.createAppLogoLargeIcon(context)
        assertNotNull(appLogoBmp)
        // Top-center band inside 4..124 card lies strictly above white candlestick inset (~20px)
        val interiorPixel = appLogoBmp!!.getPixel(64, 10)
        assertTrue("Expected FuturePlus Blue dominant channel in logo background", Color.blue(interiorPixel) > Color.red(interiorPixel))

        assertNotNull("Custom FuturePlus adaptive launcher icon must load", ContextCompat.getDrawable(context, R.mipmap.ic_launcher))
        assertNotNull("Custom FuturePlus round launcher icon must load", ContextCompat.getDrawable(context, R.mipmap.ic_launcher_round))
        val customArtBmp = BitmapFactory.decodeResource(context.resources, R.drawable.ic_launcher_custom_art)
        assertNotNull("Custom uploaded launcher artwork PNG should decode cleanly", customArtBmp)
        val fgBmp = BitmapFactory.decodeResource(context.resources, R.drawable.ic_launcher_logo_foreground)
        assertNotNull("Custom FuturePlus foreground PNG bitmap should decode", fgBmp)
    }

    // ---------------------------------------------------------
    // Category B — Custom Notification Layout, Light/Dark Colors & Ellipsis Safety
    // ---------------------------------------------------------

    @Test
    fun categoryB_customExpandedAndCollapsedLayoutsSupportLightDarkAndLongText() {
        val event = TriggeredAlertEvent(
            id = "cat-b-1",
            signalId = "sig-cat-b-1",
            symbol = "1000000MOGUSDT",
            timeframeCode = "15m",
            title = "LONG 1000000MOGUSDT (15m) Ultra High Momentum Continuation Breakout",
            message = "Confirmed institutional trend alignment with clean volume confirmation and adaptive ATR stops.",
            directionName = SignalDirection.STRONG_LONG.name,
            triggerPrice = 0.0000245,
            stopLoss = 0.0000210,
            takeProfit1 = 0.0000310,
            confidencePct = 92,
            triggeredAtMillis = 1_700_000_010_000L
        )
        assertTrue(SignalNotificationHelper.postSignalAlert(context, event))
        val posted = Shadows.shadowOf(notificationManager).allNotifications.single()
        assertEquals(SignalNotificationHelper.COLOR_FUTUREPLUS_BLUE, posted.color)
        assertNotNull(posted.contentView)
        assertNotNull(posted.bigContentView)

        val expandedRoot = posted.bigContentView!!.apply(context, FrameLayout(context))
        val badge = expandedRoot.findViewById<TextView>(R.id.notif_direction_badge)
        val statusBadge = expandedRoot.findViewById<TextView>(R.id.notif_status_badge)
        val metricLeft = expandedRoot.findViewById<TextView>(R.id.notif_metric_left)
        val coinIcon = expandedRoot.findViewById<ImageView>(R.id.notif_coin_icon)

        assertEquals("LONG", badge.text.toString())
        assertEquals(View.VISIBLE, statusBadge.visibility)
        assertTrue(metricLeft.text.toString().startsWith("Entry"))
        assertEquals(View.VISIBLE, coinIcon.visibility)

        // Verify night resource qualifier provides light high-contrast text on dark shade
        val nightConfig = Configuration(context.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
        }
        val nightCtx = context.createConfigurationContext(nightConfig)
        val lightPrimary = ContextCompat.getColor(context, R.color.notification_text_primary)
        val darkPrimary = ContextCompat.getColor(nightCtx, R.color.notification_text_primary)
        assertNotEquals("Night shade text primary must differ from Day shade", lightPrimary, darkPrimary)
        assertTrue("Dark shade text must be bright for readability", Color.red(darkPrimary) > 200)
    }

    // ---------------------------------------------------------
    // Category C — Full Lifecycle Coverage & Verified Final Trade Summary
    // ---------------------------------------------------------

    @Test
    fun categoryC_verifiedFinalTradeSummaryAndLifecycleEventsGateProperly() {
        val summary = VerifiedFinalTradeSummary(
            summaryId = "sum-1",
            tradeId = "trade-sum-1",
            signalId = "sig-sum-1",
            symbol = "ETHUSDT",
            direction = TradeDirection.SHORT,
            timeframeCode = "15m",
            entryPrice = 3400.0,
            averageExitPrice = 3260.0,
            closedQuantity = 2.0,
            leverage = 10,
            grossPnlUsd = 280.0,
            feesUsd = 6.66,
            fundingUsd = 1.34,
            netRealizedPnlUsd = 272.0,
            roiPct = 40.0,
            durationMillis = 3_900_000L, // 1h 5m
            exitReason = "TP2 Protected Trail",
            finalStatus = "VERIFIED CLOSED",
            isExchangeVerified = true,
            closedAtMillis = 1_700_005_000_000L
        )

        assertTrue(SignalNotificationHelper.postVerifiedFinalTradeSummary(context, summary))
        val posted = Shadows.shadowOf(notificationManager).allNotifications.single()
        val expanded = posted.bigContentView!!.apply(context, FrameLayout(context))

        val titleText = expanded.findViewById<TextView>(R.id.notif_title).text.toString()
        val bodyText = expanded.findViewById<TextView>(R.id.notif_body).text.toString()
        val metricLeft = expanded.findViewById<TextView>(R.id.notif_metric_left).text.toString()
        val metricCenter = expanded.findViewById<TextView>(R.id.notif_metric_center).text.toString()
        val metricRight = expanded.findViewById<TextView>(R.id.notif_metric_right).text.toString()
        val footerText = expanded.findViewById<TextView>(R.id.notif_footer).text.toString()
        val badgeText = expanded.findViewById<TextView>(R.id.notif_direction_badge).text.toString()

        assertTrue(titleText.contains("ETHUSDT Closed"))
        assertTrue(titleText.contains("+$272.00"))
        assertTrue(bodyText.contains("TP2 Protected Trail"))
        assertEquals("SHORT", badgeText)
        assertTrue(metricLeft.contains("+$272.00"))
        assertTrue(metricCenter.contains("+40.00%"))
        assertEquals("1h 5m", metricRight)
        assertTrue(footerText.contains("Gross +$280.00"))
        assertTrue(footerText.contains("Fees -$6.66"))
        assertTrue(footerText.contains("VERIFIED CLOSED"))

        // TradeTrackingEngine emits FINAL_TRADE_SUMMARY only when closing to zero remaining quantity
        val activeTrade = TrackedTradeRecord(
            tradeId = "trade-sl-1",
            originalSignal = OriginalSignalSnapshot(
                signalId = "sig-sl-1",
                symbol = "SOLUSDT",
                direction = TradeDirection.LONG,
                signalEntryPrice = 150.0,
                stopLoss = 145.0,
                tp1 = 156.0,
                tp2 = 162.0,
                tp3 = 170.0,
                suggestedLeverage = 5,
                suggestedQuantity = 10.0,
                confidencePct = 85,
                confluenceScore = 88,
                timeframeCode = "15m",
                signalGeneratedAtMillis = 1_700_000_000_000L,
                sourceModeLabel = "Institutional"
            ),
            entryMethod = TradeEntryMethod.METHOD_A_AUTO_FILLED,
            actualEntryPrice = 150.0,
            initialQuantity = 10.0,
            remainingQuantity = 10.0,
            leverage = 5,
            stopLoss = 145.0,
            tp1 = 156.0,
            tp2 = 162.0,
            tp3 = 170.0,
            contractSpec = ContractSpecification(),
            lifecycleState = TradeLifecycleState.ACTIVE,
            createdAtMillis = 1_700_000_000_000L,
            confirmedAtMillis = 1_700_000_000_000L
        )
        val outcome = TradeTrackingEngine.closeManuallyWithOutcome(
            trade = activeTrade,
            closePrice = 160.0,
            prefs = TradeNotificationPreferences(),
            isExchangeVerified = true,
            nowMillis = 1_700_001_800_000L
        )
        assertEquals(TradeLifecycleState.MANUALLY_CLOSED, outcome.updatedTrade.lifecycleState)
        assertEquals(0.0, outcome.updatedTrade.remainingQuantity, 0.0001)
        val finalNotif = outcome.notifications.single { it.alertType == TradeAlertType.FINAL_TRADE_SUMMARY }
        assertNotNull(finalNotif.finalSummary)
        assertTrue(finalNotif.finalSummary!!.isExchangeVerified)
    }

    // ---------------------------------------------------------
    // Category D — Exchange Coin Symbol Mapping & Transparent Neutral Fallbacks
    // ---------------------------------------------------------

    @Test
    fun categoryD_exchangeSymbolMappingAndNeutralFallbackTransparency() {
        assertEquals("BTC", FuturesCoinLogoMapper.extractBaseCoinSymbol("BTCUSDT"))
        assertEquals("PEPE", FuturesCoinLogoMapper.extractBaseCoinSymbol("1000PEPEUSDT"))
        assertEquals("MOG", FuturesCoinLogoMapper.extractBaseCoinSymbol("1000000MOGUSDT"))
        assertEquals("1INCH", FuturesCoinLogoMapper.extractBaseCoinSymbol("1INCHUSDT"))
        assertEquals("BTC", FuturesCoinLogoMapper.extractBaseCoinSymbol("XBT-PERP"))
        assertEquals("NEIRO", FuturesCoinLogoMapper.extractBaseCoinSymbol("NEIROETHUSDT"))
        assertEquals("RAY", FuturesCoinLogoMapper.extractBaseCoinSymbol("RAYSOLUSDT"))
        assertEquals("LUNA", FuturesCoinLogoMapper.extractBaseCoinSymbol("LUNA2USDC"))
        assertEquals("RON", FuturesCoinLogoMapper.extractBaseCoinSymbol("RONINUSDT"))

        val fallbackA = FuturesCoinLogoMapper.createNeutralCoinFallbackBitmap("ZZZALPHA", 96)
        val fallbackB = FuturesCoinLogoMapper.createNeutralCoinFallbackBitmap("ZZZBETA", 96)
        assertEquals(0, Color.alpha(fallbackA.getPixel(0, 0)))
        assertEquals(0, Color.alpha(fallbackB.getPixel(0, 0)))
        // Center backdrop must remain neutral slate — never vivid green or red
        val centerA = fallbackA.getPixel(48, 18)
        assertTrue(Color.red(centerA) < 120 && Color.green(centerA) < 120)
    }

    // ---------------------------------------------------------
    // Category E — Deduplication, Lifecycle Labels, Tap Payloads & Preference Categories
    // ---------------------------------------------------------

    @Test
    fun categoryE_compositeDedupeDeterministicIdsTapExtrasAndPreferenceCategories() {
        val keyV1 = SignalNotificationHelper.computeDedupeKey("sig-99", "TP1_HIT", 1)
        val keyV2 = SignalNotificationHelper.computeDedupeKey("sig-99", "TP1_HIT", 2)
        val keyTp2 = SignalNotificationHelper.computeDedupeKey("sig-99", "TP2_HIT", 1)
        assertEquals("sig-99:TP1_HIT:1", keyV1)
        assertNotEquals(keyV1, keyV2)
        assertNotEquals(keyV1, keyTp2)

        assertTrue(SignalNotificationHelper.shouldPostDeduplicated(keyV1, nowMillis = 10_000L))
        assertFalse("Duplicate composite event must be suppressed", SignalNotificationHelper.shouldPostDeduplicated(keyV1, nowMillis = 20_000L))
        assertTrue("New event version must be allowed", SignalNotificationHelper.shouldPostDeduplicated(keyV2, nowMillis = 20_000L))

        // Deterministic SignalStabilityTracker IDs
        val id1 = SignalStabilityTracker.buildDefaultSignalId("BTCUSDT", Timeframe.M15, HighAccuracyDecision.CONFIRMED_LONG, 1_700_000_000_000L)
        val id2 = SignalStabilityTracker.buildDefaultSignalId("btcusdt", Timeframe.M15, HighAccuracyDecision.CONFIRMED_LONG, 1_700_000_000_000L)
        assertEquals("Signal IDs for identical setup must be deterministic", id1, id2)

        // CloudTradingSignalDto never mislabels terminal states as EXPIRED
        val baseSignal = CloudTradingSignalDto(
            signalId = "sig-life-1",
            symbol = "BTCUSDT",
            direction = "CONFIRMED_LONG",
            entryTimeframe = "15m",
            entryPrice = 95_000.0,
            stopLoss = 93_500.0,
            tp1 = 96_500.0,
            tp2 = 98_000.0,
            tp3 = 100_000.0,
            confidenceScore = 88,
            signalQuality = "A+",
            candleConfirmationTimeMs = 1_700_000_000_000L,
            expiresAtMs = 1_700_010_000_000L,
            lifecycleStatus = "TP3_HIT",
            createdAt = "2026-12-01T00:00:00Z"
        )
        assertEquals("TP3 HIT", baseSignal.resolvedLifecycleLabel(1_700_999_000_000L))
        assertEquals("STOPPED", baseSignal.copy(lifecycleStatus = "STOPPED").resolvedLifecycleLabel(1_700_999_000_000L))
        assertEquals("INVALIDATED", baseSignal.copy(lifecycleStatus = "INVALIDATED").resolvedLifecycleLabel(1_700_999_000_000L))
        assertEquals("ACTIVE", baseSignal.copy(lifecycleStatus = "CONFIRMED").resolvedLifecycleLabel(1_700_001_000_000L))
        assertEquals("EXPIRED", baseSignal.copy(lifecycleStatus = "CONFIRMED").resolvedLifecycleLabel(1_700_020_000_000L))

        // Immutable tap extras preserve signalId across PendingIntent extraction
        val tapEvent = TriggeredAlertEvent(
            id = "cloud_sig-tap-1",
            signalId = "sig-tap-1",
            symbol = "AVAXUSDT",
            timeframeCode = "15m",
            title = "LONG AVAXUSDT (15m)",
            message = "Confirmed setup",
            directionName = SignalDirection.STRONG_LONG.name,
            triggerPrice = 42.5,
            stopLoss = 40.0,
            takeProfit1 = 45.0,
            takeProfit2 = 47.5,
            takeProfit3 = 50.0,
            confidencePct = 91,
            triggeredAtMillis = 1_700_000_000_000L,
            expiresAtMillis = 1_700_050_000_000L
        )
        assertTrue(SignalNotificationHelper.postSignalAlert(context, tapEvent))
        val notif = Shadows.shadowOf(notificationManager).allNotifications.single()
        val piShadow = Shadows.shadowOf(notif.contentIntent)
        val savedIntent: Intent = piShadow.savedIntent
        assertEquals("sig-tap-1", savedIntent.getStringExtra(SignalNotificationHelper.EXTRA_NAVIGATE_SIGNAL_ID))
        assertEquals("AVAXUSDT", savedIntent.getStringExtra(SignalNotificationHelper.EXTRA_NAVIGATE_SYMBOL))
        assertEquals(42.5, savedIntent.getDoubleExtra(SignalNotificationHelper.EXTRA_ENTRY_PRICE, 0.0), 0.0001)
        assertEquals(1_700_050_000_000L, savedIntent.getLongExtra(SignalNotificationHelper.EXTRA_EXPIRES_AT_MS, 0L))

        // Phase 9 all 10 categories toggle cleanly
        assertEquals(10, NotificationPreferenceCategory.entries.size)
        var prefs = TradeNotificationPreferences()
        assertTrue(prefs.isEnabled(TradeAlertType.REVERSAL_WARNING))
        prefs = prefs.withCategoryEnabled(NotificationPreferenceCategory.REVERSAL_WARNINGS, false)
        assertFalse(prefs.isCategoryEnabled(NotificationPreferenceCategory.REVERSAL_WARNINGS))
        assertFalse(prefs.isEnabled(TradeAlertType.REVERSAL_WARNING))
        // Other critical categories remain untouched
        assertTrue(prefs.isCategoryEnabled(NotificationPreferenceCategory.STOP_LOSS_RISK_EVENTS))
    }
}
