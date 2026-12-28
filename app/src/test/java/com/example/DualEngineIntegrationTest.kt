package com.example

import com.example.analysis.TechnicalAnalyzer
import com.example.engine.AndroidEngineRouter
import com.example.engine.EngineCloudTransport
import com.example.engine.EngineConfigurationRepository
import com.example.engine.EngineConstants
import com.example.engine.EngineId
import com.example.engine.EngineActivationStatus
import com.example.engine.EngineSelectionLocalStore
import com.example.engine.EngineSelectionManager
import com.example.engine.EngineSwitchResult
import com.example.engine.VerifiedEngineSelection
import com.example.model.AlertPreferences
import com.example.model.AlertTriggerCondition
import com.example.model.BotConfig
import com.example.model.Candle
import com.example.model.CloudTradingSignalDto
import com.example.model.MarketFeedSource
import com.example.model.SignalAlertRule
import com.example.model.SignalDirection
import com.example.model.TickerSnapshot
import com.example.model.Timeframe
import com.example.notifications.SignalAlertEngine
import com.example.orion.OrionConfidenceLevel
import com.example.orion.OrionDecisionUi
import com.example.orion.OrionStatus
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DualEngineIntegrationTest {

    private class InMemoryLocalStore(
        initial: VerifiedEngineSelection = VerifiedEngineSelection()
    ) : EngineSelectionLocalStore {
        var stored: VerifiedEngineSelection = initial
        override fun load(): VerifiedEngineSelection = stored
        override fun save(selection: VerifiedEngineSelection) {
            stored = selection
        }
    }

    private class FakeCloudTransport(
        var authenticated: Boolean = true,
        var serverSelection: VerifiedEngineSelection = VerifiedEngineSelection(cloudVerified = true),
        var switchHandler: suspend (EngineId, Long?, Boolean) -> Result<VerifiedEngineSelection> = { target, expectedRev, _ ->
            Result.success(
                VerifiedEngineSelection(
                    userId = "u-1",
                    activeEngineId = target,
                    engineVersion = EngineConstants.defaultEngineVersion(target),
                    configurationVersion = EngineConstants.defaultConfigVersion(target),
                    selectionRevision = (expectedRev ?: 1L) + 1L,
                    activationStatus = EngineActivationStatus.ACTIVE,
                    orionProductionApproved = target == EngineId.ORION,
                    orionShadowModeEnabled = true,
                    cloudVerified = true
                )
            )
        }
    ) : EngineCloudTransport {
        override suspend fun hasAuthenticatedSession(): Boolean = authenticated
        override suspend fun fetchServerSelection(): Result<VerifiedEngineSelection> = Result.success(serverSelection)
        override suspend fun submitEngineSwitch(
            targetEngine: EngineId,
            expectedRevision: Long?,
            explicitUserApproval: Boolean
        ): Result<VerifiedEngineSelection> = switchHandler(targetEngine, expectedRevision, explicitUserApproval)

        override suspend fun updateShadowMode(enabled: Boolean): Result<VerifiedEngineSelection> =
            Result.success(serverSelection.copy(orionShadowModeEnabled = enabled))
    }

    private fun buildSampleChart(symbol: String = "BTCUSDT") = run {
        val list = mutableListOf<Candle>()
        var price = 60000.0
        val baseTime = 1_700_000_000_000L
        for (i in 0 until 80) {
            val open = price
            val close = open + if (i % 3 == 0) 120.0 else -40.0
            list += Candle(
                openTime = baseTime + i * 900_000L,
                open = open,
                high = maxOf(open, close) * 1.003,
                low = minOf(open, close) * 0.997,
                close = close,
                volume = 1200.0,
                closeTime = baseTime + (i + 1) * 900_000L - 1,
                quoteVolume = 1200.0 * close,
                trades = 150L
            )
            price = close
        }
        val ticker = TickerSnapshot(
            symbol = symbol,
            lastPrice = price,
            priceChangePercent24h = 2.1,
            high24h = price * 1.01,
            low24h = 59000.0,
            volume24h = 50000.0,
            quoteVolume24h = 3_000_000_000.0,
            markPrice = price,
            fundingRate = 0.0001,
            nextFundingTime = null,
            openInterest = 40000.0,
            feedSource = MarketFeedSource.BINANCE_FUTURES
        )
        TechnicalAnalyzer.analyze(symbol, Timeframe.M15, ticker, list, BotConfig())
    }

    private fun sampleOrionDecision(
        engineId: String = "ORION",
        status: OrionStatus = OrionStatus.CONFIRMED,
        isShadow: Boolean = false
    ) = OrionDecisionUi(
        signalId = "orion_sig_1",
        exchange = "BINANCE",
        symbol = "BTCUSDT",
        engineId = engineId,
        engineVersion = EngineConstants.ORION_ENGINE_VERSION,
        configurationVersion = EngineConstants.ORION_CONFIG_VERSION,
        timeframe = "15m",
        candleTimestamp = 1_700_000_000_000L,
        candleClosed = true,
        direction = "LONG",
        status = status,
        confidenceLevel = OrionConfidenceLevel.HIGH,
        confidenceScore = 84,
        adaptiveThreshold = 68,
        marketRegime = "STRONG_BULLISH_TREND",
        trendLifecycle = "EARLY_TREND",
        selectedStrategy = "TREND_CONTINUATION",
        entryTimingState = "OPTIMAL_EARLY",
        reversalRiskLevel = "LOW",
        headlineEvidence = listOf("1D LONG"),
        evidenceItems = emptyList(),
        mtfRows = emptyList(),
        annotations = emptyList(),
        entryPrice = 61000.0,
        stopLoss = 59800.0,
        takeProfitLevels = listOf(63200.0, 65000.0, 67000.0),
        netRiskReward = 1.8,
        estimatedCostPct = 0.14,
        invalidationReason = null,
        statusTransitionReason = "Confirmed",
        aiVisionStatus = "NOT_NEEDED",
        isShadowMode = isShadow,
        decisionTimestamp = "2026-12-28T00:00:00Z"
    )

    @Test
    fun switchToOrionRequiresCloudAcknowledgementAndPersistsAcrossRestart() = runBlocking {
        val store = InMemoryLocalStore()
        val transport = FakeCloudTransport()
        val manager = EngineSelectionManager(EngineConfigurationRepository(store, transport))

        assertEquals(EngineId.ATLAS, manager.currentSelection.activeEngineId)

        val result = manager.switchEngine(EngineId.ORION, explicitUserApproval = true)
        assertTrue(result is EngineSwitchResult.Activated)
        assertEquals(EngineId.ORION, manager.currentSelection.activeEngineId)
        assertEquals(EngineActivationStatus.ACTIVE, manager.currentSelection.activationStatus)
        assertTrue(manager.currentSelection.cloudVerified)
        assertEquals(2L, manager.currentSelection.selectionRevision)

        // Simulate app restart reading from persisted local store
        val restarted = EngineSelectionManager(EngineConfigurationRepository(store, transport))
        assertEquals(EngineId.ORION, restarted.currentSelection.activeEngineId)
        assertEquals(2L, restarted.currentSelection.selectionRevision)
    }

    @Test
    fun switchFailureRetainsLastVerifiedEngineWithoutOptimisticActivation() = runBlocking {
        val store = InMemoryLocalStore(
            VerifiedEngineSelection(
                activeEngineId = EngineId.ATLAS,
                selectionRevision = 3L,
                cloudVerified = true
            )
        )
        val transport = FakeCloudTransport(
            switchHandler = { _, _, _ -> Result.failure(IllegalStateException("Network offline")) }
        )
        val manager = EngineSelectionManager(EngineConfigurationRepository(store, transport))

        val res = manager.switchEngine(EngineId.ORION, explicitUserApproval = true)
        assertTrue(res is EngineSwitchResult.Failed)
        assertEquals(EngineId.ATLAS, manager.currentSelection.activeEngineId)
        assertEquals(EngineActivationStatus.SWITCH_FAILED, manager.currentSelection.activationStatus)
        assertEquals(EngineId.ATLAS, store.load().activeEngineId)
    }

    @Test
    fun versionMismatchAndStaleRevisionAckAreRejected() = runBlocking {
        val store = InMemoryLocalStore(
            VerifiedEngineSelection(
                activeEngineId = EngineId.ATLAS,
                selectionRevision = 5L,
                cloudVerified = true
            )
        )
        val mismatchTransport = FakeCloudTransport(
            switchHandler = { target, _, _ ->
                Result.success(
                    VerifiedEngineSelection(
                        activeEngineId = target,
                        engineVersion = "orion-99.0.0-incompatible",
                        selectionRevision = 6L,
                        orionProductionApproved = true,
                        cloudVerified = true
                    )
                )
            }
        )
        val manager1 = EngineSelectionManager(EngineConfigurationRepository(store, mismatchTransport))
        val res1 = manager1.switchEngine(EngineId.ORION, explicitUserApproval = true)
        assertTrue(res1 is EngineSwitchResult.VersionMismatch)
        assertEquals(EngineId.ATLAS, manager1.currentSelection.activeEngineId)
        assertEquals(EngineActivationStatus.VERSION_MISMATCH, manager1.currentSelection.activationStatus)

        val staleTransport = FakeCloudTransport(
            switchHandler = { target, _, _ ->
                Result.success(
                    VerifiedEngineSelection(
                        activeEngineId = target,
                        engineVersion = EngineConstants.ORION_ENGINE_VERSION,
                        selectionRevision = 4L, // older than current 5L
                        orionProductionApproved = true,
                        cloudVerified = true
                    )
                )
            }
        )
        val manager2 = EngineSelectionManager(EngineConfigurationRepository(store, staleTransport))
        val res2 = manager2.switchEngine(EngineId.ORION, explicitUserApproval = true)
        assertTrue(res2 is EngineSwitchResult.Failed)
        assertEquals(EngineId.ATLAS, manager2.currentSelection.activeEngineId)
    }

    @Test
    fun concurrentSwitchAttemptsAreBlockedByMutex() = runBlocking {
        val store = InMemoryLocalStore()
        val transport = FakeCloudTransport(
            switchHandler = { target, expectedRev, _ ->
                delay(120)
                Result.success(
                    VerifiedEngineSelection(
                        activeEngineId = target,
                        engineVersion = EngineConstants.defaultEngineVersion(target),
                        selectionRevision = (expectedRev ?: 1L) + 1L,
                        orionProductionApproved = true,
                        cloudVerified = true
                    )
                )
            }
        )
        val manager = EngineSelectionManager(EngineConfigurationRepository(store, transport))

        val first = async { manager.switchEngine(EngineId.ORION, explicitUserApproval = true) }
        delay(20)
        // While first is in flight, state must be SWITCH_PENDING and still show ATLAS as verified engine
        assertEquals(EngineActivationStatus.SWITCH_PENDING, manager.currentSelection.activationStatus)
        assertEquals(EngineId.ATLAS, manager.currentSelection.activeEngineId)
        val second = manager.switchEngine(EngineId.ATLAS, explicitUserApproval = true)
        assertTrue(second is EngineSwitchResult.Busy)
        assertTrue(first.await() is EngineSwitchResult.Activated)
    }

    @Test
    fun routerNeverSubstitutesAtlasWhenOrionCloudFailsAndPreservesCloudFirstConfirmed() = runBlocking {
        val base = buildSampleChart()
        var atlasInvoked = false
        val orionSel = VerifiedEngineSelection(
            activeEngineId = EngineId.ORION,
            engineVersion = EngineConstants.ORION_ENGINE_VERSION,
            configurationVersion = EngineConstants.ORION_CONFIG_VERSION,
            selectionRevision = 4L,
            orionProductionApproved = true,
            cloudVerified = true
        )

        // 1. ORION Cloud failure -> explicit DATA_PENDING, ATLAS lambda NOT invoked
        val failedChart = AndroidEngineRouter.routeAnalysis(
            selection = orionSel,
            baseAnalysisProvider = { base.copy(direction = SignalDirection.NEUTRAL) },
            atlasAnalyzer = {
                atlasInvoked = true
                base.copy(direction = SignalDirection.STRONG_LONG)
            },
            orionCloudAnalyzer = { Result.failure(IllegalStateException("timeout")) }
        )
        assertFalse(atlasInvoked)
        assertEquals("ORION", failedChart.engineId)
        assertTrue(failedChart.isDataPending)
        assertEquals(SignalDirection.NEUTRAL, failedChart.direction)
        assertNull(failedChart.tradePlan)

        // 2. ORION Cloud CONFIRMED while local says NEUTRAL -> preserve Cloud CONFIRMED & record discrepancy
        val confirmedChart = AndroidEngineRouter.routeAnalysis(
            selection = orionSel,
            baseAnalysisProvider = { base.copy(direction = SignalDirection.NEUTRAL) },
            atlasAnalyzer = { error("ATLAS must not run when ORION is active") },
            orionCloudAnalyzer = { Result.success(sampleOrionDecision("ORION", OrionStatus.CONFIRMED, isShadow = false)) }
        )
        assertEquals("ORION", confirmedChart.engineId)
        assertEquals(SignalDirection.LONG, confirmedChart.direction)
        assertFalse(confirmedChart.isDataPending)
        assertNotNull(confirmedChart.tradePlan)
        assertNotNull(confirmedChart.cloudDiscrepancyNote)
    }

    @Test
    fun cloudSignalDtoAndSignalAlertEnginePreserveEngineIdentityAndBlockShadowAlerts() {
        val dto = CloudTradingSignalDto(
            signalId = "sig-orion-42",
            symbol = "BTCUSDT",
            direction = "CONFIRMED_LONG",
            entryTimeframe = "15m",
            entryPrice = 61000.0,
            stopLoss = 59800.0,
            tp1 = 63200.0,
            tp2 = 65000.0,
            tp3 = 67000.0,
            confidenceScore = 86,
            signalQuality = "ELITE",
            engineId = "ORION",
            engineVersion = EngineConstants.ORION_ENGINE_VERSION,
            configurationVersion = EngineConstants.ORION_CONFIG_VERSION,
            selectionRevision = 8L,
            createdAt = "2026-12-28T00:00:00Z"
        )
        val alert = dto.toTriggeredAlertEvent()
        assertTrue(alert.title.startsWith("[ORION] "))
        assertEquals("ORION", alert.engineId)
        assertEquals(EngineConstants.ORION_ENGINE_VERSION, alert.engineVersion)
        assertEquals(EngineConstants.ORION_CONFIG_VERSION, alert.configurationVersion)
        assertEquals(8L, alert.selectionRevision)

        // Shadow mode / DATA_PENDING must never fire production SignalAlertEngine alerts
        val shadowAnalysis = buildSampleChart("BTCUSDT").copy(
            engineId = "ORION",
            isShadowMode = true
        )
        val rule = SignalAlertRule(
            id = "r-shadow",
            symbol = "BTCUSDT",
            timeframeCode = "15m",
            conditionName = AlertTriggerCondition.PRICE_ABOVE.name,
            targetPrice = 1000.0
        )
        val (shadowAlerts, _) = SignalAlertEngine.evaluateAnalyses(
            analyses = listOf(shadowAnalysis),
            rules = listOf(rule),
            alertPrefs = AlertPreferences(notificationsEnabled = true, autoWatchlistAlerts = true),
            botConfig = BotConfig(watchlist = listOf("BTCUSDT")),
            lastFiredMap = emptyMap()
        )
        assertTrue(shadowAlerts.isEmpty())
    }
}
