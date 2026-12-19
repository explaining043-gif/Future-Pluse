package com.example

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import com.example.data.AuthOperationResult
import com.example.data.FuturesLiveCoordinator
import com.example.data.ProfitGuidanceStore
import com.example.data.SupabaseAuthIdentityDto
import com.example.data.SupabaseAuthRepository
import com.example.data.SupabaseAuthSessionResponseDto
import com.example.model.BotConfig
import com.example.model.ExchangePositionSnapshot
import com.example.model.IntelligentExitDecision
import com.example.model.ManualPositionDraft
import com.example.model.MarketPriceTick
import com.example.model.MonitoredPositionState
import com.example.model.PositionOriginKind
import com.example.model.ProfitExitAction
import com.example.model.ProfitGuidancePersistedSnapshot
import com.example.model.ProfitLifecycleState
import com.example.model.ProfitPositionSide
import com.example.model.SignalDirection
import com.example.model.Timeframe
import com.example.model.TrackingConnectionStatus
import com.example.model.TriggeredAlertEvent
import com.example.notifications.SignalNotificationHelper
import com.example.profitmanagement.ProfitCalculationEngine
import com.example.profitmanagement.TradeGuidanceCoordinator
import com.example.profitmanagement.TradeGuidanceNotificationManager
import com.example.ui.screens.TradesDashboardScreen
import com.example.ui.theme.FuturesPulseTheme
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    private fun samplePosition(symbol: String = "ETHUSDT"): MonitoredPositionState {
        val now = System.currentTimeMillis()
        val key = "MANUAL:$symbol:0:LONG:master-$symbol"
        return MonitoredPositionState(
            lifecycleId = "master-$symbol",
            positionKey = key,
            exchangeEnvironmentCode = "MANUAL_LOCAL",
            symbol = symbol,
            side = ProfitPositionSide.LONG,
            positionIdx = 0,
            lifecycleState = ProfitLifecycleState.ACTIVE_MONITORING,
            snapshot = ExchangePositionSnapshot(
                positionKey = key,
                exchangeEnvironmentCode = "MANUAL_LOCAL",
                symbol = symbol,
                side = ProfitPositionSide.LONG,
                positionIdx = 0,
                size = 1.0,
                avgEntryPrice = 3_000.0,
                markPrice = 3_120.0,
                lastPrice = 3_125.0,
                positionValueUsd = 3_125.0,
                exchangeStopLoss = 2_900.0,
                exchangeTakeProfit = 3_300.0,
                leverage = 10.0,
                originKind = PositionOriginKind.MANUAL_TRACKED,
                createdTimeMillis = now - 60_000L,
                updatedTimeMillis = now,
                fetchedAtMillis = now
            ),
            metrics = ProfitCalculationEngine.calculate(
                side = ProfitPositionSide.LONG,
                currentQuantity = 1.0,
                initialQuantity = 1.0,
                weightedEntryPrice = 3_000.0,
                referencePrice = 3_125.0,
                leverage = 10.0,
                initialRiskPerUnit = 100.0,
                accumulatedRealizedPnlUsd = 0.0,
                openedAtMillis = now - 60_000L,
                nowMillis = now
            ),
            exitDecision = IntelligentExitDecision(
                primaryAction = ProfitExitAction.HOLD,
                confidencePct = 78,
                headline = "Hold Position",
                explanation = "Uptrend intact",
                evidenceBullets = emptyList(),
                nextTriggerCondition = "None",
                isReliableData = true
            ),
            originKind = PositionOriginKind.MANUAL_TRACKED,
            initialQuantity = 1.0,
            previousObservedQuantity = 1.0,
            peakFavorablePrice = 3_125.0,
            worstAdversePrice = 3_000.0,
            baselineInitialRiskPerUnit = 100.0,
            openedAtMillis = now - 60_000L,
            lastAnalysisTimestampMillis = now
        )
    }

    @Test
    fun notificationHelper_usesMonochromeVectorIconAndPostsSignalAlerts() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        SignalNotificationHelper.ensureChannels(context)
        TradeGuidanceNotificationManager.ensureChannel(context)
        val monitorNotif = SignalNotificationHelper.buildMonitorNotification(
            context = context,
            statusText = "LIVE WS • 1 active position"
        )
        assertEquals(R.drawable.ic_notification, monitorNotif.smallIcon.resId)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(NotificationManager::class.java)
            assertNotNull(nm?.getNotificationChannel(SignalNotificationHelper.CHANNEL_SIGNALS_ID))
            assertNotNull(nm?.getNotificationChannel(TradeGuidanceNotificationManager.CHANNEL_PROFIT_GUIDANCE_ID))
            assertNotNull(nm?.getNotificationChannel(SignalNotificationHelper.CHANNEL_MONITOR_ID))
            assertNull("Legacy trade tracker channel must be removed", nm?.getNotificationChannel("futures_trade_tracker"))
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
    fun futuresLiveCoordinator_evaluatesManualPositionTicksAndPreservesBackgroundStream() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = ProfitGuidanceStore(context)
        val coordinator = TradeGuidanceCoordinator()
        val now = System.currentTimeMillis()
        val created = coordinator.openManualPosition(
            context = context,
            store = store,
            repository = null,
            config = BotConfig(),
            draft = ManualPositionDraft(
                symbol = "SOLUSDT",
                side = ProfitPositionSide.LONG,
                entryPrice = 150.0,
                quantity = 10.0,
                leverage = 10.0,
                stopLoss = 145.0,
                takeProfit = 175.0
            ),
            nowMillis = now
        ).getOrThrow()

        FuturesLiveCoordinator.attachUi("BTCUSDT", Timeframe.M15, listOf(created))
        FuturesLiveCoordinator.setServiceRunning(true, listOf(created))
        FuturesLiveCoordinator.detachUi(listOf(created))

        val tick = MarketPriceTick(
            symbol = "SOLUSDT",
            lastPrice = 158.0,
            markPrice = 158.0,
            timestampMillis = now + 10_000L,
            source = TrackingConnectionStatus.CONNECTED_WS
        )
        coordinator.applyLivePriceTicks(
            context = context,
            store = store,
            config = BotConfig(),
            ticksBySymbol = mapOf("SOLUSDT" to tick),
            nowMillis = now + 10_000L
        )
        val active = store.getSnapshot().activePositions.first { it.lifecycleId == created.lifecycleId }
        assertEquals(158.0, active.snapshot.effectiveMarketPrice, 0.01)
        assertTrue(active.metrics.netRoePct > 45.0)
        FuturesLiveCoordinator.setServiceRunning(false)
        FuturesLiveCoordinator.streamClient.disconnect()
    }

    @Test
    fun botDestinationContainsTradesAndTradesDashboardScreenRendersUnifiedPortfolioAndCards() {
        assertTrue(BotDestination.entries.contains(BotDestination.TRADES))

        val position = samplePosition("ETHUSDT")
        composeRule.setContent {
            FuturesPulseTheme {
                TradesDashboardScreen(
                    profitGuidanceSnapshot = ProfitGuidancePersistedSnapshot(activePositions = listOf(position)),
                    streamConnectionStatus = TrackingConnectionStatus.CONNECTED_WS,
                    hasExchangeCredentials = false
                )
            }
        }

        composeRule.onNodeWithTag("ai_position_tracking_dashboard").assertIsDisplayed()
        composeRule.onNodeWithTag("profit_management_section").assertIsDisplayed()
    }
}
