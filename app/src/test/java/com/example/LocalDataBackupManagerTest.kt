package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.data.BotPreferencesStore
import com.example.data.LocalDataBackupManager
import com.example.data.ReversalStateStore
import com.example.data.SignalStabilityStore
import com.example.data.TrackedTradesStore
import com.example.model.AlertPreferences
import com.example.model.AlertTriggerCondition
import com.example.model.AnalysisMode
import com.example.model.BotConfig
import com.example.model.ContractSpecification
import com.example.model.HighAccuracyDecision
import com.example.model.HighAccuracySignalState
import com.example.model.OriginalSignalSnapshot
import com.example.model.PartialExitRecord
import com.example.model.PersistedReversalSnapshot
import com.example.model.PersistedReversalStateRecord
import com.example.model.PersistedSignalRecord
import com.example.model.PersistedSignalStabilitySnapshot
import com.example.model.ReversalDirection
import com.example.model.ReversalLifecycleState
import com.example.model.ReversalRiskLevel
import com.example.model.ScannerUniverse
import com.example.model.SignalAlertRule
import com.example.model.SignalDirection
import com.example.model.SignalQuality
import com.example.model.Timeframe
import com.example.model.TrackedTradeRecord
import com.example.model.TradeAlertType
import com.example.model.TradeDirection
import com.example.model.TradeEntryMethod
import com.example.model.TradeEventRecord
import com.example.model.TradeLifecycleState
import com.example.model.TradeNotificationPreferences
import com.example.model.TradePriceSource
import com.example.model.TriggeredAlertEvent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocalDataBackupManagerTest {

    @Test
    fun exportAndRestoreRoundTripPreservesAllLocalStateAndExcludesCredentials() = runTest {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val prefsStore = BotPreferencesStore(context)
        val tradesStore = TrackedTradesStore(context)
        val reversalStore = ReversalStateStore(context)
        val stabilityStore = SignalStabilityStore(context)
        val manager = LocalDataBackupManager(
            context = context,
            prefsStore = prefsStore,
            tradesStore = tradesStore,
            reversalStore = reversalStore,
            stabilityStore = stabilityStore
        )

        val tCreated = 1_732_000_000_000L
        val tConfirmed = 1_732_000_060_000L
        val sampleTrade = TrackedTradeRecord(
            tradeId = "trade-btc-001",
            originalSignal = OriginalSignalSnapshot(
                signalId = "sig-btc-001",
                symbol = "BTCUSDT",
                direction = TradeDirection.LONG,
                signalEntryPrice = 91_200.0,
                stopLoss = 89_900.0,
                tp1 = 92_500.0,
                tp2 = 93_800.0,
                tp3 = 95_200.0,
                suggestedLeverage = 15,
                suggestedQuantity = 0.25,
                confidencePct = 86,
                confluenceScore = 88,
                timeframeCode = Timeframe.M15.code,
                signalGeneratedAtMillis = tCreated,
                sourceModeLabel = "HIGH ACCURACY"
            ),
            entryMethod = TradeEntryMethod.METHOD_B_ACTUAL_ENTRY,
            actualEntryPrice = 91_150.0,
            initialQuantity = 0.25,
            remainingQuantity = 0.15,
            leverage = 15,
            stopLoss = 91_210.0,
            tp1 = 92_500.0,
            tp2 = 93_800.0,
            tp3 = 95_200.0,
            contractSpec = ContractSpecification(tickSize = 0.1, stepSize = 0.001, minQty = 0.001),
            lifecycleState = TradeLifecycleState.BREAK_EVEN,
            isPaused = false,
            createdAtMillis = tCreated,
            confirmedAtMillis = tConfirmed,
            confirmedRealizedPnlUsd = 132.4,
            tp1Hit = true,
            partialExits = listOf(
                PartialExitRecord(
                    id = "pe-1",
                    milestone = "TP1",
                    exitedQty = 0.10,
                    exitPrice = 92_500.0,
                    priceSource = TradePriceSource.LAST_PRICE,
                    realizedNetPnlUsd = 132.4,
                    confirmedAtMillis = tConfirmed + 120_000L,
                    note = "Partial TP1 booked"
                )
            ),
            firedNotificationKeys = setOf("TRADE_ENTRY_CONFIRMED", "TP1_HIT", "BREAK_EVEN_TRIGGERED"),
            eventHistory = listOf(
                TradeEventRecord(
                    id = "ev-1",
                    eventType = TradeAlertType.BREAK_EVEN_TRIGGERED.name,
                    title = "Break-Even Activated",
                    detail = "SL moved to 91210.0",
                    price = 92_500.0,
                    priceSource = TradePriceSource.LAST_PRICE,
                    timestampMillis = tConfirmed + 130_000L
                )
            )
        )

        val tradeNotifPrefs = TradeNotificationPreferences(
            approachingThresholdPct = 12.5,
            useMarkPriceForStopLoss = true,
            targetPriceSource = TradePriceSource.MARK_PRICE,
            enabledAlertTypes = setOf(TradeAlertType.TP1_HIT.name, TradeAlertType.STOP_LOSS_HIT.name)
        )

        val customConfig = BotConfig(
            selectedSymbol = "ETHUSDT",
            timeframe = Timeframe.H1,
            analysisMode = AnalysisMode.HIGH_ACCURACY,
            scannerUniverse = ScannerUniverse.ALL_PERPS,
            autoScanEnabled = false,
            scanIntervalSeconds = 45,
            minConfidencePct = 72,
            highAccuracyScoreThreshold = 84,
            minNetRiskRewardRatio = 2.0,
            accountEquityUsd = 10_000.0,
            riskPerTradePct = 1.0,
            leverage = 20,
            watchlist = listOf("BTCUSDT", "ETHUSDT", "SOLUSDT"),
            smartRiskManagementEnabled = true,
            autoBreakEvenEnabled = true,
            breakEvenTriggerR = 1.2
        )

        val customAlertPrefs = AlertPreferences(
            notificationsEnabled = true,
            autoWatchlistAlerts = false,
            strongSignalsOnly = true,
            cooldownMinutes = 25,
            backgroundMonitorActive = true
        )

        val customRules = listOf(
            SignalAlertRule(
                id = "rule-eth-1",
                symbol = "ETHUSDT",
                timeframeCode = Timeframe.H1.code,
                conditionName = AlertTriggerCondition.STRONG_LONG.name,
                minConfidencePct = 75,
                enabled = true,
                createdAtMillis = tCreated
            )
        )

        val customAlerts = listOf(
            TriggeredAlertEvent(
                id = "alert-1",
                symbol = "ETHUSDT",
                timeframeCode = Timeframe.H1.code,
                title = "Strong Long Signal",
                message = "ETHUSDT 1H bullish breakout",
                directionName = SignalDirection.STRONG_LONG.name,
                triggerPrice = 3420.0,
                stopLoss = 3350.0,
                takeProfit1 = 3550.0,
                confidencePct = 85,
                triggeredAtMillis = tConfirmed
            )
        )

        val customCooldowns = mapOf("ETHUSDT_1h" to tConfirmed)

        val customReversal = PersistedReversalSnapshot(
            revision = 3L,
            states = mapOf(
                "BTCUSDT_15m" to PersistedReversalStateRecord(
                    key = "BTCUSDT_15m",
                    symbol = "BTCUSDT",
                    timeframeCode = "15m",
                    tradeId = "trade-btc-001",
                    lifecycleStateName = ReversalLifecycleState.EARLY_WARNING.name,
                    reversalDirectionName = ReversalDirection.BEARISH_REVERSAL.name,
                    riskLevelName = ReversalRiskLevel.HIGH.name,
                    reversalRiskScore = 72,
                    bearishReversalScore = 72,
                    updatedAtMillis = tConfirmed
                )
            ),
            alertCooldowns = mapOf("BTCUSDT_15m_BEARISH" to tConfirmed),
            updatedAtMillis = tConfirmed
        )

        val customStability = PersistedSignalStabilitySnapshot(
            revision = 4L,
            records = mapOf(
                "BTCUSDT_15m" to PersistedSignalRecord(
                    signalId = "sig-btc-001",
                    dedupeId = "dedupe-btc-001",
                    symbol = "BTCUSDT",
                    timeframeCode = "15m",
                    directionName = HighAccuracyDecision.CONFIRMED_LONG.name,
                    signalStateName = HighAccuracySignalState.CONFIRMED.name,
                    createdAtMillis = tCreated,
                    candleConfirmationTimeMillis = tCreated,
                    expiresAtMillis = tCreated + 3_600_000L,
                    lastEvaluatedAtMillis = tConfirmed,
                    entryPrice = 91_200.0,
                    stopLoss = 89_900.0,
                    takeProfit1 = 92_500.0,
                    takeProfit2 = 93_800.0,
                    takeProfit3 = 95_200.0,
                    confluenceScore = 88,
                    scoreThreshold = 80,
                    signalQualityName = SignalQuality.HIGH.name,
                    positionSizeUnits = 0.25,
                    notionalUsd = 22_800.0,
                    requiredMarginUsd = 1_520.0,
                    estLiquidationPrice = 85_500.0,
                    estLiquidationDistancePct = 6.2,
                    grossRiskRewardTp1 = 1.0,
                    grossRiskRewardTp2 = 2.0,
                    netRiskRewardTp1 = 0.95,
                    netRiskRewardTp2 = 1.9,
                    roundTripFeeAndSlippagePct = 0.16,
                    estimatedFundingCostPct = 0.01,
                    netRiskDollar = 325.0
                )
            ),
            updatedAtMillis = tConfirmed
        )

        tradesStore.restoreSnapshot(listOf(sampleTrade), tradeNotifPrefs)
        prefsStore.restoreSnapshot(customConfig, customAlertPrefs, customRules, customAlerts, customCooldowns)
        reversalStore.saveSnapshot(customReversal)
        stabilityStore.saveSnapshot(customStability)

        // Export JSON backup
        val exportedJson = manager.exportBackupJson(nowMillis = tConfirmed + 5_000L)

        // Security check: no credentials, passwords, tokens, or secret keys inside backup JSON
        assertFalse(exportedJson.contains("accessToken", ignoreCase = true))
        assertFalse(exportedJson.contains("refreshToken", ignoreCase = true))
        assertFalse(exportedJson.contains("fcmToken", ignoreCase = true))
        assertFalse(exportedJson.contains("sb_secret_"))
        assertFalse(exportedJson.contains("service_role"))
        assertFalse(exportedJson.contains("password", ignoreCase = true))

        // Wipe local stores (simulating fresh install after uninstalling old APK)
        tradesStore.restoreSnapshot(emptyList(), TradeNotificationPreferences())
        prefsStore.restoreSnapshot(BotConfig(), AlertPreferences(), emptyList(), emptyList(), emptyMap())
        reversalStore.clear()
        stabilityStore.clear()

        assertTrue(tradesStore.getTradesSnapshot().isEmpty())
        assertEquals("BTCUSDT", prefsStore.getConfigSnapshot().selectedSymbol)

        // Restore from JSON backup
        val result = manager.restoreFromJson(exportedJson)
        assertTrue(result.success)
        assertEquals(1, result.restoredTradesCount)
        assertEquals(1, result.restoredRulesCount)
        assertEquals(1, result.restoredTriggeredAlertsCount)
        assertEquals(1, result.restoredReversalStatesCount)
        assertEquals(1, result.restoredStabilityRecordsCount)

        // Verify restored data integrity (IDs, timestamps, management states, settings)
        val restoredTrades = tradesStore.getTradesSnapshot()
        assertEquals(1, restoredTrades.size)
        val restoredTrade = restoredTrades.first()
        assertEquals("trade-btc-001", restoredTrade.tradeId)
        assertEquals(tCreated, restoredTrade.createdAtMillis)
        assertEquals(tConfirmed, restoredTrade.confirmedAtMillis)
        assertEquals(TradeLifecycleState.BREAK_EVEN, restoredTrade.lifecycleState)
        assertEquals(91_210.0, restoredTrade.stopLoss, 0.001)
        assertTrue(restoredTrade.tp1Hit)
        assertEquals(1, restoredTrade.partialExits.size)
        assertEquals(1, restoredTrade.eventHistory.size)

        val restoredConfig = prefsStore.getConfigSnapshot()
        assertEquals("ETHUSDT", restoredConfig.selectedSymbol)
        assertEquals(Timeframe.H1, restoredConfig.timeframe)
        assertEquals(20, restoredConfig.leverage)
        assertEquals(1.2, restoredConfig.breakEvenTriggerR, 0.001)
        assertEquals(listOf("BTCUSDT", "ETHUSDT", "SOLUSDT"), restoredConfig.watchlist)

        assertEquals(customAlertPrefs, prefsStore.getAlertPreferencesSnapshot())
        assertEquals(customRules, prefsStore.getAlertRulesSnapshot())
        assertEquals(customAlerts, prefsStore.getTriggeredAlertsSnapshot())
        assertEquals(customCooldowns, prefsStore.getCooldownsSnapshot())
        assertEquals(tradeNotifPrefs, tradesStore.getNotificationPreferencesSnapshot())
        assertEquals(1, reversalStore.loadSnapshot().snapshot.states.size)
        assertEquals(1, stabilityStore.loadSnapshot().snapshot.records.size)
    }

    @Test
    fun corruptOrUnknownJsonIsRejectedWithoutModifyingExistingTrades() = runTest {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val prefsStore = BotPreferencesStore(context)
        val tradesStore = TrackedTradesStore(context)
        val reversalStore = ReversalStateStore(context)
        val stabilityStore = SignalStabilityStore(context)
        val manager = LocalDataBackupManager(context, prefsStore, tradesStore, reversalStore, stabilityStore)

        val existing = TrackedTradeRecord(
            tradeId = "keep-me-001",
            originalSignal = OriginalSignalSnapshot(
                signalId = "sig-keep",
                symbol = "SOLUSDT",
                direction = TradeDirection.SHORT,
                signalEntryPrice = 200.0,
                stopLoss = 210.0,
                tp1 = 190.0,
                tp2 = 180.0,
                tp3 = 170.0,
                suggestedLeverage = 5,
                suggestedQuantity = 2.0,
                confidencePct = 80,
                confluenceScore = 82,
                timeframeCode = Timeframe.M15.code,
                signalGeneratedAtMillis = 1_732_000_000_000L,
                sourceModeLabel = "STANDARD"
            ),
            entryMethod = TradeEntryMethod.METHOD_A_AUTO_FILLED,
            actualEntryPrice = 200.0,
            initialQuantity = 2.0,
            remainingQuantity = 2.0,
            leverage = 5,
            stopLoss = 210.0,
            tp1 = 190.0,
            tp2 = 180.0,
            tp3 = 170.0,
            createdAtMillis = 1_732_000_000_000L
        )
        tradesStore.saveTrades(listOf(existing))

        val badResult = manager.restoreFromJson("""{"hello":"world"}""")
        assertFalse(badResult.success)
        assertEquals(1, tradesStore.getTradesSnapshot().size)
        assertEquals("keep-me-001", tradesStore.getTradesSnapshot().first().tradeId)

        val emptyResult = manager.restoreFromJson("   ")
        assertFalse(emptyResult.success)
        assertEquals(1, tradesStore.getTradesSnapshot().size)
    }
}
