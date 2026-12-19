package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.data.BotPreferencesStore
import com.example.data.LocalDataBackupManager
import com.example.data.ProfitGuidanceStore
import com.example.data.ReversalStateStore
import com.example.data.SignalStabilityStore
import com.example.model.AlertPreferences
import com.example.model.AlertTriggerCondition
import com.example.model.AnalysisMode
import com.example.model.BotConfig
import com.example.model.ExchangePositionSnapshot
import com.example.model.HighAccuracyDecision
import com.example.model.HighAccuracySignalState
import com.example.model.IntelligentExitDecision
import com.example.model.MonitoredPositionState
import com.example.model.PersistedReversalSnapshot
import com.example.model.PersistedReversalStateRecord
import com.example.model.PersistedSignalRecord
import com.example.model.PersistedSignalStabilitySnapshot
import com.example.model.PositionOriginKind
import com.example.model.ProfitExitAction
import com.example.model.ProfitGuidancePersistedSnapshot
import com.example.model.ProfitLifecycleState
import com.example.model.ProfitPositionSide
import com.example.profitmanagement.ProfitCalculationEngine
import com.example.model.ReversalDirection
import com.example.model.ReversalLifecycleState
import com.example.model.ReversalRiskLevel
import com.example.model.ScannerUniverse
import com.example.model.SignalAlertRule
import com.example.model.SignalDirection
import com.example.model.SignalQuality
import com.example.model.Timeframe
import com.example.model.TradeAlertType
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
        val profitStore = ProfitGuidanceStore(context)
        val reversalStore = ReversalStateStore(context)
        val stabilityStore = SignalStabilityStore(context)
        val manager = LocalDataBackupManager(
            context = context,
            prefsStore = prefsStore,
            profitStore = profitStore,
            reversalStore = reversalStore,
            stabilityStore = stabilityStore
        )

        val tCreated = 1_732_000_000_000L
        val tConfirmed = 1_732_000_060_000L
        val samplePosition = MonitoredPositionState(
            lifecycleId = "life-btc-001",
            positionKey = "MANUAL:BTCUSDT:0:LONG:life-btc-001",
            exchangeEnvironmentCode = "MANUAL_LOCAL",
            symbol = "BTCUSDT",
            side = ProfitPositionSide.LONG,
            positionIdx = 0,
            snapshot = ExchangePositionSnapshot(
                positionKey = "MANUAL:BTCUSDT:0:LONG:life-btc-001",
                exchangeEnvironmentCode = "MANUAL_LOCAL",
                symbol = "BTCUSDT",
                side = ProfitPositionSide.LONG,
                positionIdx = 0,
                size = 0.15,
                avgEntryPrice = 91_150.0,
                markPrice = 92_500.0,
                lastPrice = 92_500.0,
                positionValueUsd = 0.15 * 92_500.0,
                exchangeStopLoss = 91_210.0,
                exchangeTakeProfit = 95_200.0,
                leverage = 15.0,
                originKind = PositionOriginKind.MANUAL_TRACKED,
                matchedSignalId = "sig-btc-001",
                createdTimeMillis = tCreated,
                updatedTimeMillis = tConfirmed,
                fetchedAtMillis = tConfirmed
            ),
            metrics = ProfitCalculationEngine.calculate(
                side = ProfitPositionSide.LONG,
                currentQuantity = 0.15,
                initialQuantity = 0.25,
                weightedEntryPrice = 91_150.0,
                referencePrice = 92_500.0,
                leverage = 15.0,
                initialRiskPerUnit = 1_250.0,
                accumulatedRealizedPnlUsd = 132.4,
                openedAtMillis = tCreated,
                nowMillis = tConfirmed
            ),
            exitDecision = IntelligentExitDecision(
                primaryAction = ProfitExitAction.HOLD,
                confidencePct = 80,
                headline = "Hold",
                explanation = "Backup test position",
                evidenceBullets = emptyList(),
                nextTriggerCondition = "None",
                isReliableData = true
            ),
            lifecycleState = ProfitLifecycleState.BREAK_EVEN_EXECUTED,
            originKind = PositionOriginKind.MANUAL_TRACKED,
            matchedSignalId = "sig-btc-001",
            initialQuantity = 0.25,
            previousObservedQuantity = 0.15,
            peakFavorablePrice = 92_600.0,
            worstAdversePrice = 91_000.0,
            baselineInitialRiskPerUnit = 1_250.0,
            accumulatedRealizedPnlUsd = 132.4,
            bookedCheckpointKeys = listOf("CHECKPOINT_20"),
            openedAtMillis = tCreated,
            lastAnalysisTimestampMillis = tConfirmed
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
                    tradeId = "life-btc-001",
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

        profitStore.saveSnapshot(
            ProfitGuidancePersistedSnapshot(
                activePositions = listOf(samplePosition),
                legacyMigrationCompleted = true
            )
        )
        prefsStore.restoreTradeNotificationPreferences(tradeNotifPrefs)
        prefsStore.restoreSnapshot(customConfig, customAlertPrefs, customRules, customAlerts, customCooldowns)
        reversalStore.saveSnapshot(customReversal)
        stabilityStore.saveSnapshot(customStability)

        val exportedJson = manager.exportBackupJson(nowMillis = tConfirmed + 5_000L)

        // Security check: no credentials, passwords, tokens, or secret keys inside backup JSON
        assertFalse(exportedJson.contains("accessToken", ignoreCase = true))
        assertFalse(exportedJson.contains("refreshToken", ignoreCase = true))
        assertFalse(exportedJson.contains("fcmToken", ignoreCase = true))
        assertFalse(exportedJson.contains("sb_secret_"))
        assertFalse(exportedJson.contains("service_role"))
        assertFalse(exportedJson.contains("password", ignoreCase = true))

        // Wipe local stores
        profitStore.saveSnapshot(ProfitGuidancePersistedSnapshot())
        prefsStore.restoreTradeNotificationPreferences(TradeNotificationPreferences())
        prefsStore.restoreSnapshot(BotConfig(), AlertPreferences(), emptyList(), emptyList(), emptyMap())
        reversalStore.clear()
        stabilityStore.clear()

        assertTrue(profitStore.getSnapshot().activePositions.isEmpty())
        assertEquals("BTCUSDT", prefsStore.getConfigSnapshot().selectedSymbol)

        val result = manager.restoreFromJson(exportedJson)
        assertTrue(result.success)
        assertEquals(1, result.restoredTradesCount)
        assertEquals(1, result.restoredRulesCount)
        assertEquals(1, result.restoredTriggeredAlertsCount)
        assertEquals(1, result.restoredReversalStatesCount)
        assertEquals(1, result.restoredStabilityRecordsCount)

        val restoredPositions = profitStore.getSnapshot().activePositions
        assertEquals(1, restoredPositions.size)
        val restored = restoredPositions.first()
        assertEquals("life-btc-001", restored.lifecycleId)
        assertEquals(ProfitLifecycleState.BREAK_EVEN_EXECUTED, restored.lifecycleState)
        assertEquals(91_210.0, restored.snapshot.exchangeStopLoss ?: 0.0, 0.001)
        assertEquals(132.4, restored.accumulatedRealizedPnlUsd, 0.001)
        assertTrue("CHECKPOINT_20" in restored.bookedCheckpointKeys)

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
        assertEquals(tradeNotifPrefs, prefsStore.getTradeNotificationPreferencesSnapshot())
        assertEquals(1, reversalStore.loadSnapshot().snapshot.states.size)
        assertEquals(1, stabilityStore.loadSnapshot().snapshot.records.size)
    }

    @Test
    fun corruptOrUnknownJsonIsRejectedWithoutModifyingExistingPositions() = runTest {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val prefsStore = BotPreferencesStore(context)
        val profitStore = ProfitGuidanceStore(context)
        val reversalStore = ReversalStateStore(context)
        val stabilityStore = SignalStabilityStore(context)
        val manager = LocalDataBackupManager(context, prefsStore, profitStore, reversalStore, stabilityStore)

        val existing = MonitoredPositionState(
            lifecycleId = "keep-me-001",
            positionKey = "MANUAL:SOLUSDT:0:SHORT:keep-me-001",
            exchangeEnvironmentCode = "MANUAL_LOCAL",
            symbol = "SOLUSDT",
            side = ProfitPositionSide.SHORT,
            positionIdx = 0,
            lifecycleState = ProfitLifecycleState.ACTIVE_MONITORING,
            snapshot = ExchangePositionSnapshot(
                positionKey = "MANUAL:SOLUSDT:0:SHORT:keep-me-001",
                exchangeEnvironmentCode = "MANUAL_LOCAL",
                symbol = "SOLUSDT",
                side = ProfitPositionSide.SHORT,
                positionIdx = 0,
                size = 2.0,
                avgEntryPrice = 200.0,
                markPrice = 200.0,
                lastPrice = 200.0,
                leverage = 5.0,
                originKind = PositionOriginKind.MANUAL_TRACKED
            ),
            metrics = ProfitCalculationEngine.calculate(
                side = ProfitPositionSide.SHORT,
                currentQuantity = 2.0,
                initialQuantity = 2.0,
                weightedEntryPrice = 200.0,
                referencePrice = 200.0,
                leverage = 5.0,
                initialRiskPerUnit = 5.0,
                accumulatedRealizedPnlUsd = 0.0,
                openedAtMillis = 1_000L,
                nowMillis = 1_000L
            ),
            exitDecision = IntelligentExitDecision(
                primaryAction = ProfitExitAction.HOLD,
                confidencePct = 70,
                headline = "Hold",
                explanation = "Keep me",
                evidenceBullets = emptyList(),
                nextTriggerCondition = "None",
                isReliableData = true
            ),
            originKind = PositionOriginKind.MANUAL_TRACKED,
            initialQuantity = 2.0,
            previousObservedQuantity = 2.0,
            peakFavorablePrice = 200.0,
            worstAdversePrice = 200.0,
            baselineInitialRiskPerUnit = 5.0,
            openedAtMillis = 1_000L
        )
        profitStore.saveSnapshot(ProfitGuidancePersistedSnapshot(activePositions = listOf(existing)))

        val badResult = manager.restoreFromJson("""{"hello":"world"}""")
        assertFalse(badResult.success)
        assertEquals(1, profitStore.getSnapshot().activePositions.size)
        assertEquals("keep-me-001", profitStore.getSnapshot().activePositions.first().lifecycleId)

        val emptyResult = manager.restoreFromJson("   ")
        assertFalse(emptyResult.success)
        assertEquals(1, profitStore.getSnapshot().activePositions.size)
    }
}
