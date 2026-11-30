package com.example

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.example.data.AuthOperationResult
import com.example.data.FuturesLiveCoordinator
import com.example.data.FuturesRepository
import com.example.data.SupabaseAuthIdentityDto
import com.example.data.SupabaseAuthRepository
import com.example.data.SupabaseAuthSessionResponseDto
import com.example.data.TrackedTradesStore
import com.example.model.BotConfig
import com.example.model.ContractSpecification
import com.example.model.MarketPriceTick
import com.example.model.OriginalSignalSnapshot
import com.example.model.SignalDirection
import com.example.model.Timeframe
import com.example.model.TrackedTradeRecord
import com.example.model.TrackingConnectionStatus
import com.example.model.TradeDirection
import com.example.model.TradeEntryMethod
import com.example.model.TradeLifecycleState
import com.example.model.TradeNotificationPreferences
import com.example.model.TriggeredAlertEvent
import com.example.notifications.SignalNotificationHelper
import com.example.ui.screens.TradesDashboardScreen
import com.example.ui.theme.FuturesPulseTheme
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MasterRepairRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleTrade(symbol: String = "BTCUSDT"): TrackedTradeRecord {
        val now = System.currentTimeMillis()
        return TrackedTradeRecord(
            tradeId = "trade-$symbol",
            originalSignal = OriginalSignalSnapshot(
                signalId = "sig-$symbol",
                symbol = symbol,
                direction = TradeDirection.LONG,
                signalEntryPrice = 90_000.0,
                stopLoss = 88_000.0,
                tp1 = 93_000.0,
                tp2 = 95_000.0,
                tp3 = 97_000.0,
                suggestedLeverage = 10,
                suggestedQuantity = 0.1,
                confidencePct = 88,
                confluenceScore = 90,
                timeframeCode = "15m",
                signalGeneratedAtMillis = now - 60_000L,
                sourceModeLabel = "High Accuracy Mode"
            ),
            entryMethod = TradeEntryMethod.METHOD_A_AUTO_FILLED,
            actualEntryPrice = 90_000.0,
            initialQuantity = 0.1,
            remainingQuantity = 0.1,
            leverage = 10,
            stopLoss = 88_000.0,
            tp1 = 93_000.0,
            tp2 = 95_000.0,
            tp3 = 97_000.0,
            contractSpec = ContractSpecification(0.1, 0.001, 0.001, 1.0),
            lifecycleState = TradeLifecycleState.ACTIVE,
            createdAtMillis = now - 60_000L,
            confirmedAtMillis = now - 59_000L,
            lastMarkPrice = 91_200.0,
            lastTradedPrice = 91_250.0,
            lastMarketUpdateMillis = now,
            connectionStatus = TrackingConnectionStatus.CONNECTED_WS
        )
    }

    @Test
    fun notificationHelper_usesMonochromeVectorIconAndPostsSignalAlerts() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val monitorNotif = SignalNotificationHelper.buildMonitorNotification(
            context = context,
            statusText = "LIVE WS • 1 live trade"
        )
        assertEquals(R.drawable.ic_notification, monitorNotif.smallIcon.resId)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(NotificationManager::class.java)
            assertNotNull(nm?.getNotificationChannel(SignalNotificationHelper.CHANNEL_SIGNALS_ID))
            assertNotNull(nm?.getNotificationChannel(SignalNotificationHelper.CHANNEL_TRADE_TRACKER_ID))
            assertNotNull(nm?.getNotificationChannel(SignalNotificationHelper.CHANNEL_MONITOR_ID))
        }

        val event = TriggeredAlertEvent(
            id = "evt-1",
            symbol = "BTCUSDT",
            timeframeCode = "15m",
            title = "LONG • BTCUSDT (15m) • 88%",
            message = "Confirmed institutional signal",
            directionName = SignalDirection.LONG.name,
            triggerPrice = 90_000.0,
            stopLoss = 88_000.0,
            takeProfit1 = 93_000.0,
            confidencePct = 88,
            triggeredAtMillis = System.currentTimeMillis()
        )
        val posted = SignalNotificationHelper.postSignalAlert(context, event)
        assertTrue(posted)
        val shadowNm = Shadows.shadowOf(context.getSystemService(NotificationManager::class.java))
        assertTrue(shadowNm.allNotifications.isNotEmpty())
        assertTrue(shadowNm.allNotifications.any { it.smallIcon.resId == R.drawable.ic_notification })
    }

    @Test
    fun supabaseAuthRepository_classifiesTopLevelPendingAndDuplicateSignupResponses() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = SupabaseAuthRepository(context)

        val pendingResult = repo.classifySignUpSuccess(
            body = SupabaseAuthSessionResponseDto(
                id = "uid-100",
                email = "trader@example.com",
                confirmationSentAt = "2026-11-29T10:00:00Z",
                identities = listOf(SupabaseAuthIdentityDto(id = "ident-1"))
            ),
            cleanEmail = "trader@example.com"
        )
        assertTrue(pendingResult is AuthOperationResult.PendingConfirmation)

        val duplicateResult = repo.classifySignUpSuccess(
            body = SupabaseAuthSessionResponseDto(
                id = "uid-100",
                email = "trader@example.com",
                identities = emptyList()
            ),
            cleanEmail = "trader@example.com"
        )
        assertTrue(duplicateResult is AuthOperationResult.Error)
    }

    @Test
    fun futuresLiveCoordinator_evaluatesTickAtomicallyAndPreservesBackgroundStream() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = TrackedTradesStore(context)
        val trade = sampleTrade("SOLUSDT")
        store.saveTrades(listOf(trade))

        FuturesLiveCoordinator.attachUi("BTCUSDT", Timeframe.M15, listOf(trade))
        FuturesLiveCoordinator.setServiceRunning(true, listOf(trade))
        FuturesLiveCoordinator.detachUi(listOf(trade))

        val now = System.currentTimeMillis()
        val tick = MarketPriceTick(
            symbol = "SOLUSDT",
            lastPrice = 93_200.0,
            markPrice = 93_150.0,
            timestampMillis = now,
            source = TrackingConnectionStatus.CONNECTED_WS
        )
        val (updatedList, emitted) = FuturesLiveCoordinator.evaluateTickAtomically(
            tick = tick,
            tradesStore = store,
            prefs = TradeNotificationPreferences(),
            config = BotConfig(),
            repository = FuturesRepository.obtainShared(FuturesLiveCoordinator.streamClient, context),
            nowMillis = now
        )
        assertEquals(1, updatedList.size)
        assertTrue(updatedList.first().tp1Hit)
        assertTrue(emitted.isNotEmpty())
        FuturesLiveCoordinator.setServiceRunning(false)
        FuturesLiveCoordinator.streamClient.disconnect()
    }

    @Test
    fun botDestinationContainsTradesAndTradesDashboardScreenRendersPortfolioAndCards() {
        assertTrue(BotDestination.entries.contains(BotDestination.TRADES))

        val trade = sampleTrade("ETHUSDT")
        composeRule.setContent {
            FuturesPulseTheme {
                TradesDashboardScreen(
                    trackedTrades = listOf(trade),
                    streamConnectionStatus = TrackingConnectionStatus.CONNECTED_WS,
                    backgroundServiceActive = true,
                    tradeNotifPrefs = TradeNotificationPreferences(),
                    reversalBySymbol = emptyMap(),
                    onOpenTradeDetails = {},
                    onTogglePauseTrackedTrade = {},
                    onCloseTrackedTradeManually = { _, _ -> },
                    onDeleteTrackedTrade = {},
                    onOpenSymbolChart = { _, _ -> },
                    onEnsureBackgroundTracking = {},
                    onGoToChart = {}
                )
            }
        }

        composeRule.onNodeWithTag("trades_dashboard_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("trades_portfolio_summary").assertIsDisplayed()
        composeRule.onNodeWithTag("trades_lazy_list")
            .performScrollToNode(hasTestTag("dashboard_trade_card_ETHUSDT"))
        composeRule.onNodeWithTag("dashboard_trade_card_ETHUSDT").assertIsDisplayed()
    }
}
