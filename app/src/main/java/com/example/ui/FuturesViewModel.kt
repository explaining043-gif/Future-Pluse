package com.example.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.analysis.GeminiAiUiState
import com.example.analysis.GeminiInstitutionalAiClient
import com.example.analysis.GeminiPositionAnalystClient
import com.example.analysis.LiveGeminiAiBriefing
import com.example.data.AuthOperationResult
import com.example.data.AutoManagementRepository
import com.example.data.BotPreferencesStore
import com.example.data.BybitTradingApiClient
import com.example.data.CloudSignalSyncWorker
import com.example.data.FcmSyncState
import com.example.data.FcmTokenRepository
import com.example.data.FuturesLiveCoordinator
import com.example.data.FuturesRepository
import com.example.data.LocalDataBackupManager
import com.example.data.NetworkConnectivityObserver
import com.example.data.ProfitGuidanceStore
import com.example.data.SupabaseAuthRepository
import com.example.data.SupabaseAuthState
import com.example.model.AlertPreferences
import com.example.model.AlertTriggerCondition
import com.example.model.BacktestReport
import com.example.model.BotConfig
import com.example.model.ChartAnalysis
import com.example.model.CloudTradingSignalDto
import com.example.model.ConfirmationActionType
import com.example.model.FeedDiagnosticsState
import com.example.model.HighAccuracyDecision
import com.example.model.LiveKlineUpdate
import com.example.model.ManualPositionDraft
import com.example.model.MarketFeedSource
import com.example.model.MarketPriceTick
import com.example.model.MonitoredPositionState
import com.example.model.OscillatorType
import com.example.model.PerpContractInfo
import com.example.model.ProfitGuidancePersistedSnapshot
import com.example.model.ProfitPositionSide
import com.example.model.ScannerFilter
import com.example.model.ScannerSort
import com.example.model.ScannerUniverse
import com.example.model.SignalAlertRule
import com.example.model.SignalDirection
import com.example.model.Timeframe
import com.example.model.TrackingConnectionStatus
import com.example.model.TradeNotificationPreferences
import com.example.model.TriggeredAlertEvent
import com.example.notifications.FuturesMonitorService
import com.example.notifications.SignalAlertEngine
import com.example.notifications.SignalNotificationHelper
import com.example.profitmanagement.PositionMarketContextFactory
import com.example.profitmanagement.ProfitGuidanceSupabaseRepository
import com.example.profitmanagement.TradeGuidanceNotificationManager
import com.example.ui.components.formatPrice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

sealed interface ChartUiState {
    data object Loading : ChartUiState
    data class Success(val analysis: ChartAnalysis) : ChartUiState
    data class Error(val message: String) : ChartUiState
}

sealed interface BacktestUiState {
    data object Idle : BacktestUiState
    data class Running(val symbol: String) : BacktestUiState
    data class Result(val report: BacktestReport) : BacktestUiState
    data class Error(val message: String) : BacktestUiState
}

data class ScannerUiState(
    val isScanning: Boolean = false,
    val progressDone: Int = 0,
    val progressTotal: Int = 0,
    val results: List<ChartAnalysis> = emptyList(),
    val filter: ScannerFilter = ScannerFilter.ALL,
    val sort: ScannerSort = ScannerSort.CONFIDENCE,
    val errorMessage: String? = null,
    val lastScanMillis: Long? = null
) {
    val filteredResults: List<ChartAnalysis>
        get() {
            val filtered = when (filter) {
                ScannerFilter.ALL -> results
                ScannerFilter.LONGS -> results.filter { item ->
                    val ha = item.highAccuracy
                    if (ha != null) ha.decision == HighAccuracyDecision.CONFIRMED_LONG
                    else item.direction == SignalDirection.LONG || item.direction == SignalDirection.STRONG_LONG
                }
                ScannerFilter.SHORTS -> results.filter { item ->
                    val ha = item.highAccuracy
                    if (ha != null) ha.decision == HighAccuracyDecision.CONFIRMED_SHORT
                    else item.direction == SignalDirection.SHORT || item.direction == SignalDirection.STRONG_SHORT
                }
                ScannerFilter.HIGH_CONF -> results.filter { item ->
                    val ha = item.highAccuracy
                    if (ha != null) ha.decision != HighAccuracyDecision.NO_TRADE || ha.confluenceScore >= 80
                    else item.confidencePct >= 60
                }
            }
            return when (sort) {
                ScannerSort.CONFIDENCE -> filtered.sortedByDescending { item ->
                    val ha = item.highAccuracy
                    if (ha != null) {
                        val confirmedBonus = if (ha.decision != HighAccuracyDecision.NO_TRADE) 1000 else 0
                        confirmedBonus + ha.confluenceScore
                    } else {
                        abs(item.confluenceScore)
                    }
                }
                ScannerSort.CHANGE_24H -> filtered.sortedByDescending { abs(it.ticker.priceChangePercent24h) }
                ScannerSort.VOLUME -> filtered.sortedByDescending { it.ticker.quoteVolume24h }
            }
        }
}

class FuturesViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val prefsStore = BotPreferencesStore(application)
    private val profitGuidanceStore = ProfitGuidanceStore(application)
    private val fcmTokenRepo = FcmTokenRepository(application)
    private val authRepo = SupabaseAuthRepository(application)
    private val streamClient = FuturesLiveCoordinator.streamClient
    private val repository = FuturesRepository.obtainShared(
        streamClient = streamClient,
        context = application.applicationContext
    )
    private val backupManager = LocalDataBackupManager(
        context = application.applicationContext,
        prefsStore = prefsStore,
        profitStore = profitGuidanceStore,
        onStateRestored = {
            repository.reloadPersistedStates()
            ensureBackgroundMonitorSynced(
                positions = profitGuidanceStore.getSnapshot().activePositions,
                signalMonitorActive = prefsStore.getAlertPreferencesSnapshot().backgroundMonitorActive
            )
        }
    )
    private val alertEvaluationMutex = Mutex()
    private val lastWsPositionTickMs = ConcurrentHashMap<String, Long>()

    private val _config = MutableStateFlow(BotConfig())
    val config: StateFlow<BotConfig> = _config.asStateFlow()

    private val _alertPreferences = MutableStateFlow(AlertPreferences())
    val alertPreferences: StateFlow<AlertPreferences> = _alertPreferences.asStateFlow()

    private val _alertRules = MutableStateFlow<List<SignalAlertRule>>(emptyList())
    val alertRules: StateFlow<List<SignalAlertRule>> = _alertRules.asStateFlow()

    private val _triggeredAlerts = MutableStateFlow<List<TriggeredAlertEvent>>(emptyList())
    val triggeredAlerts: StateFlow<List<TriggeredAlertEvent>> = _triggeredAlerts.asStateFlow()

    private val _unreadAlertCount = MutableStateFlow(0)
    val unreadAlertCount: StateFlow<Int> = _unreadAlertCount.asStateFlow()

    private val _alertDiagnostics = MutableStateFlow<List<String>>(emptyList())
    val alertDiagnostics: StateFlow<List<String>> = _alertDiagnostics.asStateFlow()

    private val _inAppAlertBanner = MutableSharedFlow<TriggeredAlertEvent>(extraBufferCapacity = 8)
    val inAppAlertBanner: SharedFlow<TriggeredAlertEvent> = _inAppAlertBanner.asSharedFlow()

    private val _chartState = MutableStateFlow<ChartUiState>(ChartUiState.Loading)
    val chartState: StateFlow<ChartUiState> = _chartState.asStateFlow()

    private val _backtestState = MutableStateFlow<BacktestUiState>(BacktestUiState.Idle)
    val backtestState: StateFlow<BacktestUiState> = _backtestState.asStateFlow()

    private val _scannerState = MutableStateFlow(ScannerUiState())
    val scannerState: StateFlow<ScannerUiState> = _scannerState.asStateFlow()

    private val _secondsUntilNextRefresh = MutableStateFlow(20)
    val secondsUntilNextRefresh: StateFlow<Int> = _secondsUntilNextRefresh.asStateFlow()

    private val _oscillatorType = MutableStateFlow(OscillatorType.RSI)
    val oscillatorType: StateFlow<OscillatorType> = _oscillatorType.asStateFlow()

    private val _visibleCandlesCount = MutableStateFlow(80)
    val visibleCandlesCount: StateFlow<Int> = _visibleCandlesCount.asStateFlow()

    private val _tradeNotifPrefs = MutableStateFlow(TradeNotificationPreferences())
    val tradeNotifPrefs: StateFlow<TradeNotificationPreferences> = _tradeNotifPrefs.asStateFlow()

    private val _fcmSyncState = MutableStateFlow(FcmSyncState())
    val fcmSyncState: StateFlow<FcmSyncState> = _fcmSyncState.asStateFlow()

    private val _authState = MutableStateFlow(SupabaseAuthState())
    val authState: StateFlow<SupabaseAuthState> = _authState.asStateFlow()

    private val _backupStatusMessage = MutableStateFlow<String?>(null)
    val backupStatusMessage: StateFlow<String?> = _backupStatusMessage.asStateFlow()

    private val engineManager = com.example.engine.EngineSelectionManager.getInstance(application)
    val verifiedEngineSelection: StateFlow<com.example.engine.VerifiedEngineSelection> = engineManager.selection
    private val orionCloudRepo = com.example.orion.OrionCloudRepository(authRepo)
    private val orionSymbolAnalyzer: suspend (String) -> Result<com.example.orion.OrionDecisionUi> = { sym ->
        kotlinx.coroutines.withTimeoutOrNull(22_000L) {
            orionCloudRepo.analyzeSymbol(com.example.orion.OrionExchangeId.BINANCE, sym)
        } ?: Result.failure(java.util.concurrent.TimeoutException("ORION Cloud analysis timed out after 22s."))
    }

    private val cloudScannerRepo = com.example.data.CloudScannerRepository(
        context = application,
        activeEngineIdProvider = { engineManager.currentSelection.activeEngineId.name }
    )
    private val autoManagementRepo = AutoManagementRepository(authRepo)
    private val autoTargetHistoryStore = com.example.data.AutoTargetHistoryStore(application)
    private val _autoManagementState = MutableStateFlow(com.example.model.AutoManagementDashboardState())
    val autoManagementState: StateFlow<com.example.model.AutoManagementDashboardState> = _autoManagementState.asStateFlow()
    private val connectivityObserver = NetworkConnectivityObserver(application)
    private var lastCloudSyncAttemptMs = 0L

    private val _latestCloudCycle = MutableStateFlow<com.example.model.CloudScannerCycleDto?>(null)
    val latestCloudCycle: StateFlow<com.example.model.CloudScannerCycleDto?> = _latestCloudCycle.asStateFlow()

    private val _cloudSymbols = MutableStateFlow<List<com.example.model.CloudScannerSymbolDto>>(emptyList())
    val cloudSymbols: StateFlow<List<com.example.model.CloudScannerSymbolDto>> = _cloudSymbols.asStateFlow()

    private val _cloudSignals = MutableStateFlow<List<com.example.model.CloudTradingSignalDto>>(emptyList())
    val cloudSignals: StateFlow<List<com.example.model.CloudTradingSignalDto>> = _cloudSignals.asStateFlow()

    private val _cloudHealthSummary = MutableStateFlow<com.example.model.CloudScannerHealthSummaryDto?>(null)
    val cloudHealthSummary: StateFlow<com.example.model.CloudScannerHealthSummaryDto?> = _cloudHealthSummary.asStateFlow()

    val savedBotConfigCredentials: StateFlow<List<com.example.model.SavedBotConfigCredential>> =
        prefsStore.savedExchangeCredentialsFlow.stateIn(
            scope = viewModelScope,
            started = kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList()
        )

    private val _selectedCloudSignalId = MutableStateFlow<String?>(null)
    val selectedCloudSignalId: StateFlow<String?> = _selectedCloudSignalId.asStateFlow()

    private val _isCloudScannerLoading = MutableStateFlow(false)
    val isCloudScannerLoading: StateFlow<Boolean> = _isCloudScannerLoading.asStateFlow()

    private val _cloudScannerError = MutableStateFlow<String?>(cloudScannerRepo.currentConfigurationError())
    val cloudScannerError: StateFlow<String?> = _cloudScannerError.asStateFlow()

    private val _notificationTabRequests = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val notificationTabRequests: SharedFlow<String> = _notificationTabRequests.asSharedFlow()

    val streamConnectionStatus: StateFlow<TrackingConnectionStatus> = streamClient.connectionState
    val feedDiagnostics: StateFlow<FeedDiagnosticsState> = repository.diagnostics
    val backgroundServiceActive: StateFlow<Boolean> = FuturesLiveCoordinator.serviceActive

    private val _allPerpContracts = MutableStateFlow<List<PerpContractInfo>>(
        BotConfig.DEFAULT_WATCHLIST.map {
            PerpContractInfo(
                symbol = it,
                baseAsset = it.removeSuffix("USDT"),
                quoteAsset = "USDT"
            )
        }
    )
    val allPerpContracts: StateFlow<List<PerpContractInfo>> = _allPerpContracts.asStateFlow()

    private val geminiAiClient by lazy { GeminiInstitutionalAiClient(appContext) }
    private val geminiPositionClient by lazy { GeminiPositionAnalystClient(appContext) }
    private val _geminiAiState = MutableStateFlow<GeminiAiUiState>(GeminiAiUiState.Idle)
    val geminiAiState: StateFlow<GeminiAiUiState> = _geminiAiState.asStateFlow()
    private val geminiAiCache = LinkedHashMap<String, LiveGeminiAiBriefing>()
    private var activeAiJob: Job? = null
    private var inFlightAiKey: String? = null

    // Unified AI Position Tracking & Profit Management (User-Confirmed Execution Only)
    private val profitGuidanceSupabaseRepo = ProfitGuidanceSupabaseRepository(application)
    private val profitGuidanceCoordinator = FuturesLiveCoordinator.sharedGuidanceCoordinator
    private val _profitGuidanceSnapshot = MutableStateFlow(ProfitGuidancePersistedSnapshot())
    val profitGuidanceSnapshot: StateFlow<ProfitGuidancePersistedSnapshot> = _profitGuidanceSnapshot.asStateFlow()
    private val _profitGuidanceChartAnalyses = MutableStateFlow<Map<String, ChartAnalysis>>(emptyMap())
    val profitGuidanceChartAnalyses: StateFlow<Map<String, ChartAnalysis>> = _profitGuidanceChartAnalyses.asStateFlow()
    private val _isProfitGuidanceRefreshing = MutableStateFlow(false)
    val isProfitGuidanceRefreshing: StateFlow<Boolean> = _isProfitGuidanceRefreshing.asStateFlow()
    private val _isProfitActionExecuting = MutableStateFlow(false)
    val isProfitActionExecuting: StateFlow<Boolean> = _isProfitActionExecuting.asStateFlow()
    private val _profitGuidanceError = MutableStateFlow<String?>(null)
    val profitGuidanceError: StateFlow<String?> = _profitGuidanceError.asStateFlow()

    // Chart Bot In-Place Live Trade Lifecycle (persistent across restarts, never places entry orders)
    private val chartTradeLifecycleStore = com.example.data.ChartTradeLifecycleStore(application)
    private val _chartTradeLifecycleState = MutableStateFlow(com.example.model.ChartTradeLifecycleSnapshot())
    val chartTradeLifecycleState: StateFlow<com.example.model.ChartTradeLifecycleSnapshot> = _chartTradeLifecycleState.asStateFlow()
    private val syncingChartSymbols = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val _isChartTradeSyncing = MutableStateFlow(false)
    val isChartTradeSyncing: StateFlow<Boolean> = _isChartTradeSyncing.asStateFlow()

    private fun updateChartTradeSyncingUiState() {
        val activeSym = _config.value.selectedSymbol.trim().uppercase()
        _isChartTradeSyncing.value = syncingChartSymbols.contains(activeSym)
    }

    private var cooldownsCache: Map<String, Long> = emptyMap()
    private var activeChartJob: Job? = null
    private var activeScannerJob: Job? = null
    private var autoLoopJob: Job? = null
    private var activeBacktestJob: Job? = null
    @Volatile
    private var chartRequestSeq: Long = 0L
    @Volatile
    private var aiRequestSeq: Long = 0L

    init {
        SignalNotificationHelper.ensureChannels(appContext)
        com.example.notifications.AutoManagementNotificationHelper.ensureChannel(appContext)
        CloudSignalSyncWorker.schedulePeriodicSync(appContext)
        connectivityObserver.start()

        // React to verified active engine changes (single source of truth across entire app)
        viewModelScope.launch {
            var lastSeenEngine = engineManager.currentSelection.activeEngineId
            var lastSeenRevision = engineManager.currentSelection.selectionRevision
            engineManager.selection.collect { sel ->
                if (sel.activeEngineId != lastSeenEngine ||
                    (sel.cloudVerified && sel.selectionRevision != lastSeenRevision && sel.activationStatus == com.example.engine.EngineActivationStatus.ACTIVE)
                ) {
                    val engineChanged = sel.activeEngineId != lastSeenEngine
                    lastSeenEngine = sel.activeEngineId
                    lastSeenRevision = sel.selectionRevision
                    if (engineChanged && sel.activationStatus == com.example.engine.EngineActivationStatus.ACTIVE) {
                        val targetName = sel.activeEngineId.name
                        _cloudSignals.value = prefsStore.getCloudSignalsCacheSnapshot()
                            .filter { (it.engineId ?: "ATLAS").equals(targetName, ignoreCase = true) }
                        _triggeredAlerts.value = prefsStore.triggeredAlertsFlow.first()
                            .filter { it.engineId.equals(targetName, ignoreCase = true) }
                        _unreadAlertCount.value = 0
                        refreshActiveChart(showLoading = true, forceFuturesProbe = false)
                        launchCloudScannerSync(force = false)
                    }
                }
            }
        }

        viewModelScope.launch {
            val initialConfig = prefsStore.configFlow.first()
            _config.value = initialConfig
            val initialAlertPrefs = prefsStore.alertPreferencesFlow.first()
            _alertPreferences.value = initialAlertPrefs
            _alertRules.value = prefsStore.alertRulesFlow.first()
            val activeEngineName = engineManager.currentSelection.activeEngineId.name
            _triggeredAlerts.value = prefsStore.triggeredAlertsFlow.first()
                .filter { it.engineId.equals(activeEngineName, ignoreCase = true) }
            _cloudSignals.value = prefsStore.getCloudSignalsCacheSnapshot()
                .filter { (it.engineId ?: "ATLAS").equals(activeEngineName, ignoreCase = true) }
            _cloudHealthSummary.value = prefsStore.getCloudHealthCacheSnapshot()
            cooldownsCache = prefsStore.cooldownsFlow.first()
            _tradeNotifPrefs.value = prefsStore.getTradeNotificationPreferencesSnapshot()
            _secondsUntilNextRefresh.value = initialConfig.scanIntervalSeconds

            TradeGuidanceNotificationManager.ensureChannel(appContext)
            val migratedSnapshot = profitGuidanceCoordinator.ensureLegacyMigration(
                context = appContext,
                store = profitGuidanceStore,
                prefsStore = prefsStore
            )
            _profitGuidanceSnapshot.value = migratedSnapshot

            FuturesLiveCoordinator.attachUi(
                chartSymbol = initialConfig.selectedSymbol,
                chartTimeframe = initialConfig.timeframe,
                positions = migratedSnapshot.activePositions
            )
            ensureBackgroundMonitorSynced(
                positions = migratedSnapshot.activePositions,
                signalMonitorActive = initialAlertPrefs.backgroundMonitorActive
            )

            _allPerpContracts.value = repository.getAllPerpContracts()

            repository.ensureStabilityRestored()
            refreshActiveChart(showLoading = true)
            scanCurrentUniverse()
            launchCloudScannerSync(force = false)
            startAutoRefreshLoop()
            startProfitGuidanceLoop()

            launch {
                profitGuidanceStore.snapshotFlow.collect { snap ->
                    _profitGuidanceSnapshot.value = snap
                    FuturesLiveCoordinator.syncPositionSubscriptions(snap.activePositions)
                    ensureBackgroundMonitorSynced(snap.activePositions)
                }
            }
            launch {
                chartTradeLifecycleStore.snapshotFlow.collect { life ->
                    _chartTradeLifecycleState.value = life
                }
            }
            launch {
                val restored = chartTradeLifecycleStore.getSnapshot()
                _chartTradeLifecycleState.value = restored
                restored.allActiveTrades().filter { it.isLiveOpen }.forEachIndexed { idx, trade ->
                    syncActiveChartTradeLifecycle(symbol = trade.symbol, allowReconcileCall = idx == 0)
                }
            }

            launch {
                connectivityObserver.reconnectedEvents.collect {
                    CloudSignalSyncWorker.enqueueReconnectSync(appContext, "connectivity_restored")
                    syncFcmToken()
                    launchCloudScannerSync(force = false)
                    _chartTradeLifecycleState.value.allActiveTrades().forEachIndexed { idx, trade ->
                        if (trade.isLiveOpen) {
                            syncActiveChartTradeLifecycle(symbol = trade.symbol, allowReconcileCall = idx == 0)
                        }
                    }
                }
            }
            launch {
                prefsStore.cloudSignalsCacheFlow.collect { cached ->
                    val targetName = engineManager.currentSelection.activeEngineId.name
                    val filtered = cached.filter { (it.engineId ?: "ATLAS").equals(targetName, ignoreCase = true) }
                    if (filtered != _cloudSignals.value) {
                        _cloudSignals.value = filtered
                    }
                }
            }

            launch {
                prefsStore.configFlow.collect { _config.value = it }
            }
            launch {
                prefsStore.alertPreferencesFlow.collect { _alertPreferences.value = it }
            }
            launch {
                prefsStore.alertRulesFlow.collect { _alertRules.value = it }
            }
            launch {
                prefsStore.triggeredAlertsFlow.collect { allAlerts ->
                    val targetName = engineManager.currentSelection.activeEngineId.name
                    _triggeredAlerts.value = allAlerts.filter { it.engineId.equals(targetName, ignoreCase = true) }
                }
            }
            launch {
                prefsStore.cooldownsFlow.collect { latest ->
                    alertEvaluationMutex.withLock {
                        cooldownsCache = latest
                    }
                }
            }
            launch {
                prefsStore.tradeNotificationPrefsFlow.collect { _tradeNotifPrefs.value = it }
            }
            launch {
                streamClient.ticks.collect { tick ->
                    processIncomingPositionTick(tick)
                    applyLiveTickToActiveChart(tick)
                }
            }
            launch {
                streamClient.klineUpdates.collect { klineUpdate ->
                    applyLiveKlineToActiveChart(klineUpdate)
                }
            }
            launch {
                fcmTokenRepo.syncStateFlow.collect { state ->
                    _fcmSyncState.value = state
                }
            }
            launch {
                authRepo.authStateFlow.collect { state ->
                    _authState.update { prev ->
                        state.copy(
                            isLoading = prev.isLoading,
                            pendingConfirmationEmail = if (state.isSignedIn) null else prev.pendingConfirmationEmail,
                            statusMessage = prev.statusMessage,
                            errorMessage = prev.errorMessage
                        )
                    }
                }
            }
            launch {
                val auth = authRepo.authStateFlow.first()
                val token = authRepo.getValidAccessToken()
                fcmTokenRepo.fetchAndSyncCurrentToken(
                    userId = auth.userId,
                    userAccessToken = token
                )
                if (auth.isSignedIn) {
                    launchCloudScannerSync(force = false)
                }
            }
        }
    }

    private fun ensureBackgroundMonitorSynced(
        positions: List<MonitoredPositionState>,
        signalMonitorActive: Boolean = _alertPreferences.value.backgroundMonitorActive
    ) {
        val hasActivePositions = positions.any { !it.isPaused && !it.lifecycleState.isTerminal && it.snapshot.size > 0.0 }
        if (signalMonitorActive || hasActivePositions) {
            FuturesMonitorService.startSafely(appContext)
        } else {
            FuturesMonitorService.stopSafely(appContext, signalScanOnly = false)
        }
    }

    private suspend fun processIncomingPositionTick(tick: MarketPriceTick) {
        if (FuturesLiveCoordinator.serviceActive.value) return
        val symbolKey = tick.symbol.trim().uppercase(Locale.US)
        val hasLiveManual = _profitGuidanceSnapshot.value.activePositions.any {
            it.isManualPosition && !it.isPaused && !it.lifecycleState.isTerminal && it.symbol.equals(symbolKey, ignoreCase = true)
        }
        if (!hasLiveManual) return

        val now = System.currentTimeMillis()
        val prev = lastWsPositionTickMs[symbolKey] ?: 0L
        if (now - prev < 1_000L) return
        lastWsPositionTickMs[symbolKey] = now

        val output = profitGuidanceCoordinator.applyLivePriceTicks(
            context = appContext,
            store = profitGuidanceStore,
            config = _config.value,
            ticksBySymbol = mapOf(symbolKey to tick),
            nowMillis = now
        )
        if (output != null) {
            _profitGuidanceSnapshot.value = output.updatedSnapshot
        }
    }

    private fun startAutoRefreshLoop() {
        autoLoopJob?.cancel()
        autoLoopJob = viewModelScope.launch {
            while (isActive) {
                val cfg = _config.value
                if (cfg.autoScanEnabled) {
                    val remaining = _secondsUntilNextRefresh.value
                    if (remaining <= 1) {
                        _secondsUntilNextRefresh.value = cfg.scanIntervalSeconds
                        if (activeChartJob?.isActive != true) {
                            refreshActiveChart(showLoading = false)
                        }
                        if (!_scannerState.value.isScanning && cfg.scannerUniverse != ScannerUniverse.ALL_PERPS) {
                            scanCurrentUniverse()
                        }
                    } else {
                        _secondsUntilNextRefresh.value = remaining - 1
                    }
                }
                delay(1000L)
            }
        }
    }

    private fun applyLiveTickToActiveChart(tick: MarketPriceTick) {
        val current = _chartState.value as? ChartUiState.Success ?: return
        val analysis = current.analysis
        // Never overwrite Spot fallback chart metrics with Futures WS ticks
        if (analysis.ticker.feedSource != MarketFeedSource.BINANCE_FUTURES) return
        if (analysis.symbol != tick.symbol) return

        val nextLast = tick.lastPrice?.takeIf { it > 0.0 } ?: analysis.ticker.lastPrice
        val nextMark = tick.markPrice?.takeIf { it > 0.0 } ?: analysis.ticker.markPrice
        if (nextLast == analysis.ticker.lastPrice && nextMark == analysis.ticker.markPrice) return

        _chartState.value = ChartUiState.Success(
            analysis.copy(
                ticker = analysis.ticker.copy(
                    lastPrice = nextLast,
                    markPrice = nextMark
                )
            )
        )
    }

    private fun applyLiveKlineToActiveChart(update: LiveKlineUpdate) {
        val current = _chartState.value as? ChartUiState.Success ?: return
        val analysis = current.analysis
        if (analysis.ticker.feedSource != MarketFeedSource.BINANCE_FUTURES) return
        if (analysis.symbol != update.symbol || analysis.timeframe.code != update.timeframeCode) return

        val candles = analysis.candles
        if (candles.isEmpty()) return
        val updatedCandles = if (candles.last().openTime == update.candle.openTime) {
            candles.dropLast(1) + update.candle
        } else if (update.candle.openTime > candles.last().openTime) {
            candles + update.candle
        } else {
            candles
        }
        _chartState.value = ChartUiState.Success(
            analysis.copy(
                candles = updatedCandles,
                ticker = analysis.ticker.copy(lastPrice = update.candle.close)
            )
        )
        if (update.isClosed) {
            refreshActiveChart(showLoading = false, forceFuturesProbe = false)
        }
    }

    fun refreshActiveChart(
        showLoading: Boolean = true,
        forceFuturesProbe: Boolean = showLoading
    ) {
        activeChartJob?.cancel()
        val mySeq = ++chartRequestSeq
        val cfgSnapshot = _config.value
        val targetSymbol = cfgSnapshot.selectedSymbol.trim().uppercase()
        val targetTf = cfgSnapshot.timeframe
        activeChartJob = viewModelScope.launch {
            streamClient.setActiveChartStream(targetSymbol, targetTf)
            if (showLoading) {
                _chartState.value = ChartUiState.Loading
            }
            try {
                val analysis = repository.analyzeSymbol(
                    symbol = targetSymbol,
                    timeframe = targetTf,
                    config = cfgSnapshot,
                    includeMicrostructure = true,
                    forceFuturesProbe = forceFuturesProbe,
                    engineSelection = engineManager.currentSelection,
                    orionCloudAnalyzer = orionSymbolAnalyzer
                )
                val activeCfg = _config.value
                val stillCurrent = isActive &&
                    mySeq == chartRequestSeq &&
                    activeCfg.selectedSymbol.trim().equals(targetSymbol, ignoreCase = true) &&
                    activeCfg.timeframe == targetTf
                if (!stillCurrent) {
                    return@launch
                }
                _chartState.value = ChartUiState.Success(analysis)
                evaluateSignalsAndNotify(listOf(analysis))
                triggerGeminiAnalysisIfNeeded(analysis, forceRefresh = false)
                enrichActiveChartTradeFromAnalysis(analysis)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val activeCfg = _config.value
                val stillCurrent = isActive &&
                    mySeq == chartRequestSeq &&
                    activeCfg.selectedSymbol.trim().equals(targetSymbol, ignoreCase = true) &&
                    activeCfg.timeframe == targetTf
                if (stillCurrent && (_chartState.value !is ChartUiState.Success || showLoading)) {
                    _chartState.value = ChartUiState.Error(
                        e.localizedMessage ?: "Unable to fetch live Binance market feed."
                    )
                }
            }
        }
    }

    fun analyzeActiveChartWithGeminiAi(forceRefresh: Boolean = true) {
        val analysis = (_chartState.value as? ChartUiState.Success)?.analysis ?: return
        val activeCfg = _config.value
        if (!analysis.symbol.trim().equals(activeCfg.selectedSymbol.trim(), ignoreCase = true) ||
            analysis.timeframe != activeCfg.timeframe
        ) {
            return
        }
        triggerGeminiAnalysisIfNeeded(analysis, forceRefresh = forceRefresh)
    }

    private fun triggerGeminiAnalysisIfNeeded(
        analysis: ChartAnalysis,
        forceRefresh: Boolean
    ) {
        val targetSymbol = analysis.symbol.trim().uppercase()
        val targetTf = analysis.timeframe
        val activeCfg = _config.value
        if (!activeCfg.selectedSymbol.trim().equals(targetSymbol, ignoreCase = true) ||
            activeCfg.timeframe != targetTf
        ) {
            return
        }
        val isOrionAnalysis = analysis.engineId.equals("ORION", ignoreCase = true)
        val enginePrefix = when {
            isOrionAnalysis -> "ORION"
            analysis.engineId.equals("TRITON", ignoreCase = true) -> "TRITON"
            else -> "ATLAS"
        }
        val key = "${enginePrefix}_${targetSymbol}_${targetTf.code}_${analysis.confirmedClosedCandleTimeMillis}"
        if (!forceRefresh) {
            geminiAiCache[key]?.let { cached ->
                if (_config.value.selectedSymbol.trim().equals(targetSymbol, ignoreCase = true) &&
                    _config.value.timeframe == targetTf
                ) {
                    _geminiAiState.value = GeminiAiUiState.Success(cached)
                }
                return
            }
            if (inFlightAiKey == key && activeAiJob?.isActive == true) {
                return
            }
        }

        activeAiJob?.cancel()
        val myAiSeq = ++aiRequestSeq
        inFlightAiKey = key
        fun isAiContextCurrent(): Boolean {
            val latestCfg = _config.value
            return myAiSeq == aiRequestSeq &&
                latestCfg.selectedSymbol.trim().equals(targetSymbol, ignoreCase = true) &&
                latestCfg.timeframe == targetTf
        }
        activeAiJob = viewModelScope.launch {
            if (!isAiContextCurrent()) return@launch
            _geminiAiState.value = GeminiAiUiState.Loading(targetSymbol, targetTf)
            try {
                val briefing = if (isOrionAnalysis) {
                    val res = kotlinx.coroutines.withTimeout(22_000L) {
                        orionCloudRepo.requestAiBriefing(
                            exchange = com.example.orion.OrionExchangeId.BINANCE,
                            analysis = analysis
                        )
                    }
                    res.getOrElse { throw it }
                } else {
                    geminiAiClient.analyzeChart(analysis) { charsReceived ->
                        if (isAiContextCurrent()) {
                            _geminiAiState.value = GeminiAiUiState.Streaming(
                                symbol = targetSymbol,
                                timeframe = targetTf,
                                charsReceived = charsReceived
                            )
                        }
                    }
                }
                if (geminiAiCache.size >= 24) {
                    val oldestKey = geminiAiCache.entries.firstOrNull()?.key
                    if (oldestKey != null) geminiAiCache.remove(oldestKey)
                }
                geminiAiCache[key] = briefing
                if (isActive && isAiContextCurrent()) {
                    _geminiAiState.value = GeminiAiUiState.Success(briefing)
                }
            } catch (e: TimeoutCancellationException) {
                Log.w("FuturesViewModel", "$enginePrefix AI timed out for $targetSymbol; using quantitative fallback.", e)
                val fallback = geminiAiClient.generateLocalFallbackBriefing(analysis, e)
                geminiAiCache[key] = fallback
                if (isActive && isAiContextCurrent()) {
                    _geminiAiState.value = GeminiAiUiState.Success(fallback)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(
                    "FuturesViewModel",
                    "$enginePrefix AI unavailable for $targetSymbol (${GeminiInstitutionalAiClient.collectCauseChainMessages(e)}); using quantitative fallback.",
                    e
                )
                val fallback = geminiAiClient.generateLocalFallbackBriefing(analysis, e)
                geminiAiCache[key] = fallback
                if (isActive && isAiContextCurrent()) {
                    _geminiAiState.value = GeminiAiUiState.Success(fallback)
                }
            } finally {
                if (inFlightAiKey == key) {
                    inFlightAiKey = null
                }
            }
        }
    }

    fun onAppResumed() {
        val now = System.currentTimeMillis()
        if (now - lastCloudSyncAttemptMs < 5_000L) return
        launchCloudScannerSync(force = false)
        refreshProfitGuidance(forceMarketRefresh = false)
    }

    private fun startProfitGuidanceLoop() {
        viewModelScope.launch {
            val initialCfg = prefsStore.getConfigSnapshot()
            val hasCreds = initialCfg.exchangeApiKey.isNotBlank() && initialCfg.exchangeApiSecret.isNotBlank()
            if (hasCreds || _profitGuidanceSnapshot.value.activePositions.isNotEmpty()) {
                refreshProfitGuidance(forceMarketRefresh = false)
            }
            while (isActive) {
                delay(20_000L)
                val latestCfg = prefsStore.getConfigSnapshot()
                val creds = latestCfg.exchangeApiKey.isNotBlank() && latestCfg.exchangeApiSecret.isNotBlank()
                if (creds || _profitGuidanceSnapshot.value.activePositions.isNotEmpty()) {
                    refreshProfitGuidance(forceMarketRefresh = false)
                }
            }
        }
    }

    fun refreshProfitGuidance(forceMarketRefresh: Boolean = true) {
        if (_isProfitGuidanceRefreshing.value) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val cfg = prefsStore.getConfigSnapshot()
            val hasCredentials = cfg.exchangeApiKey.isNotBlank() && cfg.exchangeApiSecret.isNotBlank()
            val hasActivePositions = _profitGuidanceSnapshot.value.activePositions.isNotEmpty()
            if (!hasCredentials && !hasActivePositions) {
                _profitGuidanceError.value = null
                return@launch
            }
            _isProfitGuidanceRefreshing.value = true
            try {
                val knownRefs = buildList {
                    _cloudSignals.value.forEach { cs ->
                        val dirUpper = cs.direction.uppercase(Locale.US)
                        val side = when {
                            dirUpper.contains("LONG") || dirUpper.contains("BUY") -> ProfitPositionSide.LONG
                            dirUpper.contains("SHORT") || dirUpper.contains("SELL") -> ProfitPositionSide.SHORT
                            else -> null
                        }
                        if (side != null) {
                            add(Triple(cs.symbol, side, cs.signalId))
                        }
                    }
                }
                val now = System.currentTimeMillis()
                val bulkTickers = if (hasActivePositions) {
                    runCatching { repository.fetchBulkTickersForTracking() }.getOrDefault(emptyMap())
                } else {
                    emptyMap()
                }
                val liveTicks = buildMap<String, MarketPriceTick> {
                    bulkTickers.forEach { (sym, snap) ->
                        if (snap.lastPrice > 0.0 || (snap.markPrice ?: 0.0) > 0.0) {
                            put(
                                sym.trim().uppercase(Locale.US),
                                MarketPriceTick(
                                    symbol = sym,
                                    lastPrice = snap.lastPrice.takeIf { it > 0.0 },
                                    markPrice = snap.markPrice?.takeIf { it > 0.0 },
                                    timestampMillis = now,
                                    source = TrackingConnectionStatus.CONNECTED_REST_FALLBACK
                                )
                            )
                        }
                    }
                }

                val auth = authRepo.authStateFlow.first()
                val token = authRepo.getValidAccessToken()
                val result = profitGuidanceCoordinator.refreshAndEvaluate(
                    context = appContext,
                    store = profitGuidanceStore,
                    repository = repository,
                    config = cfg,
                    knownSignalRefs = knownRefs,
                    livePricesBySymbol = liveTicks,
                    supabaseRepo = profitGuidanceSupabaseRepo,
                    supabaseUserId = auth.userId,
                    supabaseAccessToken = token,
                    forceMarketRefresh = forceMarketRefresh,
                    nowMillis = now
                )
                _profitGuidanceSnapshot.value = result.updatedSnapshot
                _profitGuidanceError.value = result.updatedSnapshot.lastExchangeError
                val analysesMap = mutableMapOf<String, ChartAnalysis>()
                result.updatedSnapshot.activePositions.forEach { pos ->
                    profitGuidanceCoordinator.latestChartAnalysisForSymbol(pos.symbol)?.let { analysis ->
                        analysesMap[pos.symbol] = analysis
                    }
                }
                _profitGuidanceChartAnalyses.value = analysesMap
                _chartTradeLifecycleState.value.allActiveTrades()
                    .filter { it.isLiveOpen }
                    .forEach { trade ->
                        syncActiveChartTradeLifecycle(symbol = trade.symbol, allowReconcileCall = false)
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _profitGuidanceError.value = e.localizedMessage ?: "Unable to refresh live positions"
            } finally {
                _isProfitGuidanceRefreshing.value = false
            }
        }
    }

    fun openManualPosition(
        draft: ManualPositionDraft,
        onError: (String) -> Unit = {},
        onSuccess: () -> Unit = {}
    ) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val cfg = prefsStore.getConfigSnapshot()
            val auth = authRepo.authStateFlow.first()
            val token = authRepo.getValidAccessToken()
            val activeChartAnalysis = (_chartState.value as? ChartUiState.Success)
                ?.analysis
                ?.takeIf { it.symbol.equals(draft.symbol.trim(), ignoreCase = true) }

            val result = profitGuidanceCoordinator.openManualPosition(
                context = appContext,
                store = profitGuidanceStore,
                repository = repository,
                config = cfg,
                draft = draft,
                explicitAnalysis = activeChartAnalysis,
                supabaseRepo = profitGuidanceSupabaseRepo,
                supabaseUserId = auth.userId,
                supabaseAccessToken = token
            )
            result.onSuccess { created ->
                val snap = profitGuidanceStore.getSnapshot()
                _profitGuidanceSnapshot.value = snap
                _profitGuidanceError.value = null
                FuturesLiveCoordinator.syncPositionSubscriptions(snap.activePositions)
                ensureBackgroundMonitorSynced(snap.activePositions)
                analyzePositionWithGemini(created.positionKey, forceRefresh = false)
                onSuccess()
            }.onFailure { err ->
                val msg = err.localizedMessage ?: "Unable to save manual position"
                _profitGuidanceError.value = msg
                onError(msg)
            }
        }
    }

    fun executeManualPositionAction(
        positionKey: String,
        actionType: ConfirmationActionType,
        partialClosePct: Double? = null,
        proposedStopLoss: Double? = null,
        checkpointKey: String? = null
    ) {
        if (_isProfitActionExecuting.value) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _isProfitActionExecuting.value = true
            _profitGuidanceError.value = null
            try {
                val created = profitGuidanceCoordinator.createManualConfirmation(
                    store = profitGuidanceStore,
                    positionKey = positionKey,
                    actionType = actionType,
                    partialClosePct = partialClosePct,
                    proposedStopLoss = proposedStopLoss,
                    checkpointKey = checkpointKey
                )
                created.onFailure { err ->
                    _profitGuidanceError.value = err.localizedMessage ?: "Unable to prepare manual action"
                }.onSuccess { rec ->
                    val cfg = prefsStore.getConfigSnapshot()
                    val auth = authRepo.authStateFlow.first()
                    val token = authRepo.getValidAccessToken()
                    val outcomeResult = profitGuidanceCoordinator.confirmAction(
                        context = appContext,
                        store = profitGuidanceStore,
                        config = cfg,
                        confirmationId = rec.confirmationId,
                        supabaseRepo = profitGuidanceSupabaseRepo,
                        supabaseUserId = auth.userId,
                        supabaseAccessToken = token
                    )
                    _profitGuidanceSnapshot.value = profitGuidanceStore.getSnapshot()
                    outcomeResult.onFailure { err ->
                        _profitGuidanceError.value = err.localizedMessage ?: "Unable to apply confirmed action"
                    }.onSuccess { outcome ->
                        if (outcome.auditRecord.status != com.example.model.ProfitConfirmationStatus.EXECUTED_VERIFIED) {
                            _profitGuidanceError.value = outcome.auditRecord.failureReason
                                ?: outcome.updatedConfirmation.resolutionNote
                                ?: "Action not applied (${outcome.auditRecord.status.label})"
                        } else {
                            refreshProfitGuidance(forceMarketRefresh = false)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _profitGuidanceError.value = e.localizedMessage ?: "Error applying position action"
            } finally {
                _isProfitActionExecuting.value = false
            }
        }
    }

    fun togglePausePosition(positionKey: String) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val updated = profitGuidanceCoordinator.togglePausePosition(profitGuidanceStore, positionKey)
            _profitGuidanceSnapshot.value = updated
            FuturesLiveCoordinator.syncPositionSubscriptions(updated.activePositions)
            ensureBackgroundMonitorSynced(updated.activePositions)
        }
    }

    fun removeClosedPosition(lifecycleId: String) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            profitGuidanceCoordinator.removeClosedPosition(profitGuidanceStore, lifecycleId)
            _profitGuidanceSnapshot.value = profitGuidanceStore.getSnapshot()
        }
    }

    fun analyzePositionWithGemini(positionKey: String, forceRefresh: Boolean = true) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val snap = profitGuidanceStore.getSnapshot()
            val pos = snap.activePositions.firstOrNull { it.positionKey == positionKey } ?: return@launch
            val cfg = prefsStore.getConfigSnapshot()
            val tf = pos.timeframeCode?.let { Timeframe.fromCode(it) } ?: cfg.timeframe
            val analysis = _profitGuidanceChartAnalyses.value[pos.symbol]
                ?: profitGuidanceCoordinator.latestChartAnalysisForSymbol(pos.symbol)
                ?: (_chartState.value as? ChartUiState.Success)?.analysis?.takeIf { it.symbol == pos.symbol }
                ?: runCatching {
                    repository.analyzeSymbol(
                        symbol = pos.symbol,
                        timeframe = tf,
                        config = cfg,
                        engineSelection = engineManager.currentSelection,
                        orionCloudAnalyzer = orionSymbolAnalyzer
                    )
                }.getOrNull()

            val marketCtx = analysis?.let {
                PositionMarketContextFactory.fromChartAnalysis(
                    analysis = it,
                    side = pos.side,
                    nowMillis = System.currentTimeMillis()
                )
            }
            val aiResult = geminiPositionClient.analyzePosition(
                position = pos,
                marketContext = marketCtx,
                forceRefresh = forceRefresh
            )
            profitGuidanceCoordinator.updatePositionGeminiAnalysis(
                store = profitGuidanceStore,
                positionKey = positionKey,
                analysis = aiResult
            )
            _profitGuidanceSnapshot.value = profitGuidanceStore.getSnapshot()
        }
    }

    fun confirmProfitAction(confirmationId: String) {
        if (_isProfitActionExecuting.value) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _isProfitActionExecuting.value = true
            _profitGuidanceError.value = null
            try {
                val cfg = prefsStore.getConfigSnapshot()
                val auth = authRepo.authStateFlow.first()
                val token = authRepo.getValidAccessToken()
                val outcomeResult = profitGuidanceCoordinator.confirmAction(
                    context = appContext,
                    store = profitGuidanceStore,
                    config = cfg,
                    confirmationId = confirmationId,
                    supabaseRepo = profitGuidanceSupabaseRepo,
                    supabaseUserId = auth.userId,
                    supabaseAccessToken = token
                )
                _profitGuidanceSnapshot.value = profitGuidanceStore.getSnapshot()
                outcomeResult.onFailure { err ->
                    _profitGuidanceError.value = err.localizedMessage ?: "Unable to execute confirmed action"
                }
                outcomeResult.onSuccess { outcome ->
                    if (outcome.auditRecord.status != com.example.model.ProfitConfirmationStatus.EXECUTED_VERIFIED) {
                        _profitGuidanceError.value = outcome.auditRecord.failureReason
                            ?: outcome.updatedConfirmation.resolutionNote
                            ?: "Action not executed (${outcome.auditRecord.status.label})"
                    } else {
                        refreshProfitGuidance(forceMarketRefresh = false)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _profitGuidanceError.value = e.localizedMessage ?: "Error confirming action"
            } finally {
                _isProfitActionExecuting.value = false
            }
        }
    }

    fun rejectProfitAction(confirmationId: String) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val auth = authRepo.authStateFlow.first()
                val token = authRepo.getValidAccessToken()
                val updated = profitGuidanceCoordinator.rejectAction(
                    store = profitGuidanceStore,
                    confirmationId = confirmationId,
                    supabaseRepo = profitGuidanceSupabaseRepo,
                    supabaseUserId = auth.userId,
                    supabaseAccessToken = token
                )
                _profitGuidanceSnapshot.value = updated
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _profitGuidanceError.value = e.localizedMessage ?: "Unable to reject recommendation"
            }
        }
    }

    fun toggleProfitGuidanceAlerts() {
        viewModelScope.launch {
            val updated = profitGuidanceStore.updateAlertPreferences { prefs ->
                prefs.copy(enabled = !prefs.enabled)
            }
            _profitGuidanceSnapshot.value = updated
        }
    }

    fun syncEngineSelectionFromCloud() {
        viewModelScope.launch {
            engineManager.syncWithCloud()
        }
    }

    fun switchActiveEngine(targetEngine: String, explicitUserApproval: Boolean = true) {
        viewModelScope.launch {
            engineManager.switchEngine(
                targetEngine = com.example.engine.EngineId.fromRaw(targetEngine),
                explicitUserApproval = explicitUserApproval
            )
        }
    }

    fun refreshCloudScanner() {
        cloudScannerRepo.resetRpcAvailability()
        launchCloudScannerSync(force = true)
    }

    private fun launchCloudScannerSync(force: Boolean) {
        lastCloudSyncAttemptMs = System.currentTimeMillis()
        viewModelScope.launch {
            _isCloudScannerLoading.value = true
            syncFcmToken()
            val triggerErr = cloudScannerRepo.triggerCloudScanDetailed(force = force)
            val result = cloudScannerRepo.fetchAllCloudState(
                syncMissedSignals = true,
                recordSyncedAlerts = true
            )
            _latestCloudCycle.value = result.latestCycle
            _cloudSymbols.value = result.symbols
            if (result.signals.isNotEmpty() || result.errorMessage == null) {
                val targetName = engineManager.currentSelection.activeEngineId.name
                val filteredSignals = result.signals.filter { (it.engineId ?: "ATLAS").equals(targetName, ignoreCase = true) }
                _cloudSignals.value = filteredSignals
                val signalSymbols = filteredSignals.map { it.symbol }.distinct()
                if (signalSymbols.isNotEmpty()) {
                    prefsStore.updateConfig { cfg ->
                        val missing = signalSymbols.filter { it !in cfg.watchlist }
                        if (missing.isEmpty()) cfg else cfg.copy(watchlist = cfg.watchlist + missing)
                    }
                }
            }
            if (result.healthSummary != null || result.errorMessage == null) {
                _cloudHealthSummary.value = result.healthSummary
            }
            if (result.newlySyncedSignals.isNotEmpty()) {
                prefsStore.markSignalsNotified(result.newlySyncedSignals.map { it.signalId })
                prefsStore.markSignalEventsNotified(
                    result.newlySyncedSignals.map { sig ->
                        SignalNotificationHelper.computeDedupeKey(
                            entityId = sig.signalId,
                            eventType = sig.outboxEventType ?: "SIGNAL_CONFIRMED",
                            eventVersion = 1
                        )
                    }
                )
                val targetName = engineManager.currentSelection.activeEngineId.name
                val matchingNew = result.newlySyncedSignals.count {
                    (it.engineId ?: "ATLAS").equals(targetName, ignoreCase = true)
                }
                if (matchingNew > 0) {
                    _unreadAlertCount.update { it + matchingNew }
                }
            }
            _cloudScannerError.value = result.errorMessage ?: triggerErr
            _isCloudScannerLoading.value = false
        }
    }

    fun scanCurrentUniverse() {
        activeScannerJob?.cancel()
        activeScannerJob = viewModelScope.launch {
            val cfg = _config.value
            if (_allPerpContracts.value.size <= BotConfig.DEFAULT_WATCHLIST.size) {
                _allPerpContracts.value = repository.getAllPerpContracts()
            }

            val allSymbols = _allPerpContracts.value.map { it.symbol }
            val symbolsToScan = when (cfg.scannerUniverse) {
                ScannerUniverse.WATCHLIST -> cfg.watchlist
                ScannerUniverse.TOP_30 -> allSymbols.take(30)
                ScannerUniverse.ALL_PERPS -> allSymbols
            }

            _scannerState.update {
                it.copy(
                    isScanning = true,
                    progressDone = 0,
                    progressTotal = symbolsToScan.size,
                    errorMessage = null
                )
            }

            try {
                val results = repository.scanWatchlist(
                    symbols = symbolsToScan,
                    timeframe = cfg.timeframe,
                    config = cfg,
                    engineSelection = engineManager.currentSelection,
                    orionCloudAnalyzer = orionSymbolAnalyzer
                ) { done, total, partialResults ->
                    _scannerState.update {
                        it.copy(
                            progressDone = done,
                            progressTotal = total,
                            results = partialResults
                        )
                    }
                }

                _scannerState.update {
                    it.copy(
                        isScanning = false,
                        results = results,
                        lastScanMillis = System.currentTimeMillis(),
                        errorMessage = if (results.isEmpty()) {
                            "No market data received from Binance feed. Check connectivity and retry."
                        } else null
                    )
                }

                evaluateSignalsAndNotify(results)
            } catch (e: CancellationException) {
                _scannerState.update { it.copy(isScanning = false) }
                throw e
            } catch (e: Exception) {
                _scannerState.update {
                    it.copy(
                        isScanning = false,
                        errorMessage = e.localizedMessage ?: "Watchlist scan failed."
                    )
                }
            }
        }
    }

    private suspend fun evaluateSignalsAndNotify(analyses: List<ChartAnalysis>) {
        val latestAlertPrefs = _alertPreferences.value
        val latestRules = _alertRules.value
        val latestConfig = _config.value

        val existingKeys = analyses.map { "${it.symbol.trim().uppercase()}_${it.timeframe.code}" }.toHashSet()
        val fetchErrors = mutableListOf<String>()
        val extraRuleAnalyses = if (latestAlertPrefs.notificationsEnabled) {
            latestRules
                .filter { it.enabled }
                .map { it.symbol.trim().uppercase() to it.timeframe }
                .distinct()
                .filter { (sym, tf) -> "${sym}_${tf.code}" !in existingKeys }
                .mapNotNull { (sym, tf) ->
                    runCatching {
                        repository.analyzeSymbol(
                            symbol = sym,
                            timeframe = tf,
                            config = latestConfig,
                            engineSelection = engineManager.currentSelection,
                            orionCloudAnalyzer = orionSymbolAnalyzer
                        )
                    }
                        .onFailure { err ->
                            fetchErrors += "Rule fetch failed for $sym (${tf.code}): ${err.message ?: "network error"}"
                        }
                        .getOrNull()
                }
        } else {
            emptyList()
        }

        val combinedAnalyses = (analyses + extraRuleAnalyses)
            .distinctBy { "${it.symbol.trim().uppercase()}_${it.timeframe.code}" }
        if (combinedAnalyses.isEmpty() && fetchErrors.isEmpty()) return

        // Strict Policy (Part 13): Signals are advisory only; AI NEVER auto-opens or executes orders.
        alertEvaluationMutex.withLock {
            val outcome = SignalAlertEngine.evaluateAnalysesDetailed(
                analyses = combinedAnalyses,
                rules = latestRules,
                alertPrefs = latestAlertPrefs,
                botConfig = latestConfig,
                lastFiredMap = cooldownsCache,
                nowMillis = repository.exchangeNowMillis()
            )

            _alertDiagnostics.value = (fetchErrors + outcome.missingDataReports.map { it.reason }).distinct()

            if (outcome.updatedCooldowns != cooldownsCache) {
                cooldownsCache = outcome.updatedCooldowns
                prefsStore.saveCooldowns(outcome.updatedCooldowns)
            }

            if (outcome.triggered.isNotEmpty()) {
                outcome.triggered.forEach { event ->
                    SignalNotificationHelper.prefetchCoinIcon(appContext, event.symbol)
                    SignalNotificationHelper.postSignalAlert(appContext, event)
                    _inAppAlertBanner.tryEmit(event)
                }
                prefsStore.appendTriggeredAlerts(outcome.triggered)
                val targetName = engineManager.currentSelection.activeEngineId.name
                val matchingTriggered = outcome.triggered.count {
                    it.engineId.equals(targetName, ignoreCase = true)
                }
                if (matchingTriggered > 0) {
                    _unreadAlertCount.update { it + matchingTriggered }
                }
            }
        }
    }

    fun sendLiveTestNotification() {
        viewModelScope.launch {
            val notificationsAllowed = SignalNotificationHelper.areNotificationsAllowed(appContext)
            val cfg = _config.value
            val currentSuccess = (_chartState.value as? ChartUiState.Success)?.analysis
            val analysis = currentSuccess ?: runCatching {
                repository.analyzeSymbol(
                    symbol = cfg.selectedSymbol,
                    timeframe = cfg.timeframe,
                    config = cfg,
                    engineSelection = engineManager.currentSelection,
                    orionCloudAnalyzer = orionSymbolAnalyzer
                )
            }.getOrNull()

            val event = if (analysis != null) {
                val haDecision = analysis.highAccuracy?.decision
                val plan = analysis.tradePlan
                val effectiveDirection = when {
                    haDecision == com.example.model.HighAccuracyDecision.CONFIRMED_LONG -> SignalDirection.STRONG_LONG
                    haDecision == com.example.model.HighAccuracyDecision.CONFIRMED_SHORT -> SignalDirection.STRONG_SHORT
                    haDecision == com.example.model.HighAccuracyDecision.NO_TRADE -> SignalDirection.NEUTRAL
                    plan == null -> SignalDirection.NEUTRAL
                    else -> analysis.direction
                }
                val dirLabel = if (effectiveDirection == SignalDirection.NEUTRAL) {
                    "NO TRADE"
                } else {
                    effectiveDirection.label
                }
                TriggeredAlertEvent(
                    id = UUID.randomUUID().toString(),
                    symbol = analysis.symbol,
                    timeframeCode = analysis.timeframe.code,
                    title = "[${analysis.engineId}] $dirLabel • ${analysis.symbol} (${analysis.timeframe.label}) • ${analysis.confidencePct}%",
                    message = "Live signal check at ${formatPrice(analysis.ticker.lastPrice)} — ${analysis.factors.firstOrNull()?.title ?: analysis.marketRegime}",
                    directionName = effectiveDirection.name,
                    triggerPrice = plan?.entryPrice ?: analysis.candles.lastOrNull()?.close ?: analysis.ticker.lastPrice,
                    stopLoss = plan?.stopLoss ?: 0.0,
                    takeProfit1 = plan?.takeProfit1 ?: 0.0,
                    confidencePct = analysis.confidencePct,
                    triggeredAtMillis = System.currentTimeMillis(),
                    engineId = analysis.engineId,
                    engineVersion = analysis.engineVersion,
                    configurationVersion = analysis.configurationVersion,
                    selectionRevision = analysis.selectionRevision
                )
            } else {
                TriggeredAlertEvent(
                    id = UUID.randomUUID().toString(),
                    symbol = cfg.selectedSymbol,
                    timeframeCode = cfg.timeframe.code,
                    title = "TEST ALERT • ${cfg.selectedSymbol} (${cfg.timeframe.label})",
                    message = "FuturesPulse local Android notification check delivered.",
                    directionName = SignalDirection.NEUTRAL.name,
                    triggerPrice = 0.0,
                    stopLoss = 0.0,
                    takeProfit1 = 0.0,
                    confidencePct = 100,
                    triggeredAtMillis = System.currentTimeMillis(),
                    engineId = engineManager.currentSelection.activeEngineId.name,
                    engineVersion = engineManager.currentSelection.engineVersion,
                    configurationVersion = engineManager.currentSelection.configurationVersion,
                    selectionRevision = engineManager.currentSelection.selectionRevision
                )
            }

            SignalNotificationHelper.prefetchCoinIcon(appContext, event.symbol)
            val posted = SignalNotificationHelper.postSignalAlert(appContext, event)
            if (!notificationsAllowed || !posted) {
                _alertDiagnostics.update { prev ->
                    (prev + "System notification blocked by Android settings or permission. Enable notifications for FuturesPulse in App Info.").distinct()
                }
            }
            prefsStore.appendTriggeredAlerts(listOf(event))
            _inAppAlertBanner.tryEmit(event)
        }
    }

    fun toggleBackgroundMonitor(enable: Boolean) {
        viewModelScope.launch {
            prefsStore.updateAlertPreferences { it.copy(backgroundMonitorActive = enable) }
            _alertPreferences.update { it.copy(backgroundMonitorActive = enable) }

            if (enable) {
                FuturesMonitorService.startSafely(appContext)
            } else {
                val hasActivePositions = _profitGuidanceSnapshot.value.activePositions
                    .any { !it.isPaused && !it.lifecycleState.isTerminal && it.snapshot.size > 0.0 }
                FuturesMonitorService.stopSafely(appContext, signalScanOnly = hasActivePositions)
            }
        }
    }

    fun updateAlertPreferences(transform: (AlertPreferences) -> AlertPreferences) {
        viewModelScope.launch {
            prefsStore.updateAlertPreferences(transform)
        }
    }

    fun createAlertRule(
        symbol: String,
        timeframe: Timeframe,
        condition: AlertTriggerCondition,
        targetPrice: Double?
    ) {
        val cleanSymbol = symbol.trim().uppercase()
        if (cleanSymbol.isBlank()) return
        viewModelScope.launch {
            val newRule = SignalAlertRule(
                id = UUID.randomUUID().toString(),
                symbol = cleanSymbol,
                timeframeCode = timeframe.code,
                conditionName = condition.name,
                targetPrice = targetPrice,
                minConfidencePct = _config.value.minConfidencePct,
                enabled = true
            )
            prefsStore.updateAlertRules { list -> listOf(newRule) + list }
            // Also ensure asset is in watchlist so background/foreground monitor tracks it
            if (cleanSymbol !in _config.value.watchlist) {
                prefsStore.updateConfig { cfg -> cfg.copy(watchlist = cfg.watchlist + cleanSymbol) }
            }
            // Immediately evaluate against live feed for instant feedback
            runCatching {
                val analysis = repository.analyzeSymbol(
                    symbol = cleanSymbol,
                    timeframe = timeframe,
                    config = _config.value,
                    engineSelection = engineManager.currentSelection,
                    orionCloudAnalyzer = orionSymbolAnalyzer
                )
                evaluateSignalsAndNotify(listOf(analysis))
            }.onFailure { err ->
                _alertDiagnostics.update { prev ->
                    (prev + "Immediate rule check failed for $cleanSymbol (${timeframe.code}): ${err.message ?: "network error"}").distinct()
                }
            }
        }
    }

    fun toggleAlertRuleEnabled(ruleId: String) {
        viewModelScope.launch {
            prefsStore.updateAlertRules { list ->
                list.map { if (it.id == ruleId) it.copy(enabled = !it.enabled) else it }
            }
        }
    }

    fun deleteAlertRule(ruleId: String) {
        viewModelScope.launch {
            prefsStore.updateAlertRules { list -> list.filterNot { it.id == ruleId } }
        }
    }

    fun clearAlertHistory() {
        viewModelScope.launch {
            prefsStore.clearTriggeredAlerts()
            _unreadAlertCount.value = 0
        }
    }

    fun markAlertsRead() {
        _unreadAlertCount.value = 0
    }

    fun stopScan() {
        activeScannerJob?.cancel()
        _scannerState.update { it.copy(isScanning = false) }
    }

    fun setScannerUniverse(universe: ScannerUniverse) {
        viewModelScope.launch {
            prefsStore.updateConfig { it.copy(scannerUniverse = universe) }
            _config.update { it.copy(scannerUniverse = universe) }
            scanCurrentUniverse()
        }
    }

    fun selectSymbol(symbol: String, timeframe: Timeframe? = null, cloudSignalId: String? = null) {
        val clean = symbol.trim().uppercase()
        if (clean.isBlank()) return
        val nextTf = timeframe ?: _config.value.timeframe

        // Cancel stale symbol/AI/backtest jobs immediately and clear active cards before switching context
        chartRequestSeq++
        aiRequestSeq++
        activeChartJob?.cancel()
        activeAiJob?.cancel()
        activeBacktestJob?.cancel()
        inFlightAiKey = null
        _backtestState.value = BacktestUiState.Idle
        _selectedCloudSignalId.value = cloudSignalId
        _config.update { cfg ->
            val updatedWatchlist = if (clean in cfg.watchlist) cfg.watchlist else cfg.watchlist + clean
            cfg.copy(
                selectedSymbol = clean,
                timeframe = nextTf,
                watchlist = updatedWatchlist
            )
        }
        _chartState.value = ChartUiState.Loading
        _geminiAiState.value = GeminiAiUiState.Loading(clean, nextTf)
        _secondsUntilNextRefresh.value = _config.value.scanIntervalSeconds
        updateChartTradeSyncingUiState()

        viewModelScope.launch {
            prefsStore.updateConfig { cfg ->
                val updatedWatchlist = if (clean in cfg.watchlist) cfg.watchlist else cfg.watchlist + clean
                cfg.copy(
                    selectedSymbol = clean,
                    timeframe = timeframe ?: cfg.timeframe,
                    watchlist = updatedWatchlist
                )
            }
            if (_config.value.selectedSymbol.trim().equals(clean, ignoreCase = true) &&
                _config.value.timeframe == nextTf
            ) {
                refreshActiveChart(showLoading = true)
            }
        }
    }

    fun selectTimeframe(timeframe: Timeframe) {
        val activeSymbol = _config.value.selectedSymbol.trim().uppercase()
        chartRequestSeq++
        aiRequestSeq++
        activeChartJob?.cancel()
        activeAiJob?.cancel()
        inFlightAiKey = null
        _config.update { it.copy(timeframe = timeframe) }
        _chartState.value = ChartUiState.Loading
        _geminiAiState.value = GeminiAiUiState.Loading(activeSymbol, timeframe)
        _secondsUntilNextRefresh.value = _config.value.scanIntervalSeconds

        viewModelScope.launch {
            prefsStore.updateConfig { it.copy(timeframe = timeframe) }
            if (_config.value.selectedSymbol.trim().equals(activeSymbol, ignoreCase = true) &&
                _config.value.timeframe == timeframe
            ) {
                refreshActiveChart(showLoading = true)
                scanCurrentUniverse()
            }
        }
    }

    fun toggleAutoScan() {
        viewModelScope.launch {
            prefsStore.updateConfig { cfg ->
                val next = !cfg.autoScanEnabled
                if (next) _secondsUntilNextRefresh.value = cfg.scanIntervalSeconds
                cfg.copy(autoScanEnabled = next)
            }
        }
    }

    fun setOscillatorType(type: OscillatorType) {
        _oscillatorType.value = type
    }

    fun cycleVisibleCandlesCount() {
        _visibleCandlesCount.value = when (_visibleCandlesCount.value) {
            50 -> 80
            80 -> 130
            else -> 50
        }
    }

    fun setScannerFilter(filter: ScannerFilter) {
        _scannerState.update { it.copy(filter = filter) }
    }

    fun setScannerSort(sort: ScannerSort) {
        _scannerState.update { it.copy(sort = sort) }
    }

    fun addSymbolToWatchlist(symbol: String) {
        val clean = symbol.trim().uppercase()
        if (clean.isBlank()) return
        viewModelScope.launch {
            prefsStore.updateConfig { cfg ->
                if (clean in cfg.watchlist) cfg else cfg.copy(watchlist = cfg.watchlist + clean)
            }
            if (_config.value.scannerUniverse == ScannerUniverse.WATCHLIST) {
                scanCurrentUniverse()
            }
        }
    }

    fun addAllPerpsToWatchlist() {
        viewModelScope.launch {
            val allSymbols = _allPerpContracts.value.map { it.symbol }
            if (allSymbols.isNotEmpty()) {
                prefsStore.updateConfig { cfg ->
                    cfg.copy(
                        watchlist = (cfg.watchlist + allSymbols).distinct(),
                        scannerUniverse = ScannerUniverse.ALL_PERPS
                    )
                }
                scanCurrentUniverse()
            }
        }
    }

    fun removeSymbolFromWatchlist(symbol: String) {
        viewModelScope.launch {
            prefsStore.updateConfig { cfg ->
                val filtered = cfg.watchlist.filterNot { it == symbol }
                if (filtered.isEmpty()) cfg else cfg.copy(watchlist = filtered)
            }
            _scannerState.update { state ->
                state.copy(results = state.results.filterNot { it.symbol == symbol })
            }
        }
    }

    fun runBacktestForSelectedSymbol() {
        activeBacktestJob?.cancel()
        val cfg = _config.value
        val symbol = cfg.selectedSymbol
        val tf = cfg.timeframe
        activeBacktestJob = viewModelScope.launch {
            _backtestState.value = BacktestUiState.Running(symbol)
            try {
                val report = repository.runHistoricalBacktest(symbol, tf, cfg)
                _backtestState.value = BacktestUiState.Result(report)
                // Re-evaluate active chart so any freshly computed OOS calibration buckets appear immediately
                refreshActiveChart(showLoading = false)
            } catch (e: CancellationException) {
                _backtestState.value = BacktestUiState.Idle
                throw e
            } catch (e: Exception) {
                _backtestState.value = BacktestUiState.Error(
                    e.localizedMessage ?: "Historical backtest failed."
                )
            }
        }
    }

    fun dismissBacktest() {
        activeBacktestJob?.cancel()
        _backtestState.value = BacktestUiState.Idle
    }

    fun updateBotSettings(transform: (BotConfig) -> BotConfig) {
        viewModelScope.launch {
            val prevMode = _config.value.analysisMode
            val updated = transform(_config.value)
            _config.value = updated
            prefsStore.updateConfig(transform)
            _secondsUntilNextRefresh.value = updated.scanIntervalSeconds
            refreshActiveChart(showLoading = false)
            if (updated.analysisMode != prevMode) {
                scanCurrentUniverse()
            }
        }
    }

    fun updateTradeNotificationPreferences(
        transform: (TradeNotificationPreferences) -> TradeNotificationPreferences
    ) {
        viewModelScope.launch {
            prefsStore.updateTradeNotificationPreferences(transform)
        }
    }

    fun syncFcmToken(
        notificationsEnabled: Boolean = SignalNotificationHelper.areNotificationsAllowed(appContext)
    ) {
        viewModelScope.launch {
            val auth = _authState.value
            val token = authRepo.getValidAccessToken()
            fcmTokenRepo.fetchAndSyncCurrentToken(
                notificationsEnabled = notificationsEnabled,
                userId = auth.userId,
                userAccessToken = token
            )
        }
    }

    fun onNotificationPermissionResult(granted: Boolean) {
        viewModelScope.launch {
            val auth = _authState.value
            val token = authRepo.getValidAccessToken()
            fcmTokenRepo.fetchAndSyncCurrentToken(
                notificationsEnabled = granted,
                userId = auth.userId,
                userAccessToken = token
            )
        }
    }

    fun signInWithSupabase(email: String, password: String) {
        val cleanEmail = email.trim().lowercase(Locale.US)
        viewModelScope.launch {
            _authState.update { it.copy(isLoading = true, errorMessage = null, statusMessage = null) }
            when (val result = authRepo.signIn(cleanEmail, password)) {
                is AuthOperationResult.Success -> {
                    _authState.value = result.state.copy(
                        isLoading = false,
                        pendingConfirmationEmail = null,
                        statusMessage = "Signed in as ${result.state.email}"
                    )
                    syncFcmToken()
                    launchCloudScannerSync(force = false)
                }
                is AuthOperationResult.PendingConfirmation -> {
                    _authState.update {
                        it.copy(
                            isLoading = false,
                            pendingConfirmationEmail = result.email.ifBlank { cleanEmail },
                            statusMessage = result.message,
                            errorMessage = null
                        )
                    }
                }
                is AuthOperationResult.Error -> {
                    _authState.update {
                        it.copy(
                            isLoading = false,
                            pendingConfirmationEmail = if (result.isUnconfirmedEmail) cleanEmail else it.pendingConfirmationEmail,
                            errorMessage = result.message,
                            statusMessage = null
                        )
                    }
                }
            }
        }
    }

    fun signUpWithSupabase(email: String, password: String) {
        val cleanEmail = email.trim().lowercase(Locale.US)
        viewModelScope.launch {
            _authState.update { it.copy(isLoading = true, errorMessage = null, statusMessage = null) }
            when (val result = authRepo.signUp(cleanEmail, password)) {
                is AuthOperationResult.Success -> {
                    _authState.value = result.state.copy(
                        isLoading = false,
                        pendingConfirmationEmail = null,
                        statusMessage = "Account created & signed in as ${result.state.email}"
                    )
                    syncFcmToken()
                    launchCloudScannerSync(force = false)
                }
                is AuthOperationResult.PendingConfirmation -> {
                    _authState.update {
                        it.copy(
                            isLoading = false,
                            pendingConfirmationEmail = result.email.ifBlank { cleanEmail },
                            statusMessage = result.message,
                            errorMessage = null
                        )
                    }
                }
                is AuthOperationResult.Error -> {
                    _authState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = result.message,
                            statusMessage = null
                        )
                    }
                }
            }
        }
    }

    fun resendSupabaseConfirmation(email: String) {
        val targetEmail = email.trim().lowercase(Locale.US)
            .ifBlank { _authState.value.pendingConfirmationEmail.orEmpty() }
        viewModelScope.launch {
            _authState.update { it.copy(isLoading = true, errorMessage = null, statusMessage = null) }
            when (val result = authRepo.resendConfirmation(targetEmail)) {
                is AuthOperationResult.PendingConfirmation -> {
                    _authState.update {
                        it.copy(
                            isLoading = false,
                            pendingConfirmationEmail = result.email.ifBlank { targetEmail },
                            statusMessage = result.message,
                            errorMessage = null
                        )
                    }
                }
                is AuthOperationResult.Success -> {
                    _authState.value = result.state.copy(isLoading = false, pendingConfirmationEmail = null)
                }
                is AuthOperationResult.Error -> {
                    _authState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = result.message,
                            statusMessage = null
                        )
                    }
                }
            }
        }
    }

    fun signOutFromSupabase() {
        viewModelScope.launch {
            _authState.update { it.copy(isLoading = true, errorMessage = null, statusMessage = null) }
            authRepo.signOut()
            _authState.update {
                it.copy(
                    isLoading = false,
                    isSignedIn = false,
                    userId = null,
                    email = null,
                    accessToken = null,
                    refreshToken = null,
                    pendingConfirmationEmail = null,
                    statusMessage = "Signed out of cloud account"
                )
            }
            syncFcmToken()
        }
    }

    fun clearAuthFeedback() {
        _authState.update { it.copy(errorMessage = null, statusMessage = null) }
    }

    fun suggestBackupFileName(): String = LocalDataBackupManager.suggestBackupFileName()

    fun clearBackupStatusMessage() {
        _backupStatusMessage.value = null
    }

    fun exportLocalBackupToUri(uri: Uri) {
        viewModelScope.launch {
            val result = backupManager.writeBackupToUri(uri)
            _backupStatusMessage.value = result.fold(
                onSuccess = { tradeCount ->
                    "Backup exported ($tradeCount trades, rules, alerts & bot config)."
                },
                onFailure = { err ->
                    "Backup export failed: ${err.localizedMessage ?: "unable to write file"}"
                }
            )
        }
    }

    fun restoreLocalBackupFromUri(uri: Uri) {
        viewModelScope.launch {
            val outcome = backupManager.restoreFromUri(uri)
            _backupStatusMessage.value = outcome.summaryMessage()
            if (outcome.success) {
                refreshActiveChart(showLoading = false)
            }
        }
    }

    fun handleNotificationNavigation(
        symbol: String?,
        timeframeCode: String?,
        destinationTab: String?,
        tradeId: String?,
        signalId: String? = null,
        outboxEventId: String? = null,
        direction: String? = null,
        entryPrice: Double? = null,
        stopLoss: Double? = null,
        tp1: Double? = null,
        tp2: Double? = null,
        tp3: Double? = null,
        expiresAtMs: Long? = null,
        candleConfirmationMs: Long? = null,
        confidencePct: Int? = null,
        lifecycleStatus: String? = null,
        eventType: String? = null,
        eventVersion: Int? = null
    ) {
        val cleanSymbol = symbol?.trim()?.uppercase()?.takeIf { it.isNotBlank() }
        val cleanTradeId = tradeId?.trim()?.takeIf { it.isNotBlank() }
        val cleanSignalId = signalId?.trim()?.takeIf { it.isNotBlank() }
        val cleanOutboxId = outboxEventId?.trim()?.takeIf { it.isNotBlank() }
        val tf = timeframeCode?.trim()?.takeIf { it.isNotBlank() }?.let { Timeframe.fromCode(it) }

        if (cleanOutboxId != null) {
            viewModelScope.launch {
                cloudScannerRepo.ackOutboxEvent(cleanOutboxId, "ACKNOWLEDGED")
            }
        }
        if (cleanSignalId != null) {
            val nowMs = System.currentTimeMillis()
            val compositeKey = SignalNotificationHelper.computeDedupeKey(
                entityId = cleanSignalId,
                eventType = eventType ?: "SIGNAL_CONFIRMED",
                eventVersion = eventVersion ?: 1
            )
            viewModelScope.launch {
                prefsStore.markSignalsNotified(listOf(cleanSignalId))
                prefsStore.markSignalEventsNotified(listOf(compositeKey))
            }
            if (_cloudSignals.value.none { it.signalId == cleanSignalId }) {
                // Rehydrate immediate canonical snapshot from immutable tap extras so tapped notifications
                // never fall back to an older expired signal during cold start or cache miss.
                if (cleanSymbol != null && entryPrice != null && entryPrice > 0.0 && stopLoss != null && tp1 != null) {
                    val synthesized = CloudTradingSignalDto(
                        signalId = cleanSignalId,
                        symbol = cleanSymbol,
                        direction = direction ?: "CONFIRMED_LONG",
                        entryTimeframe = tf?.code ?: "15m",
                        entryPrice = entryPrice,
                        stopLoss = stopLoss,
                        tp1 = tp1,
                        tp2 = tp2 ?: tp1,
                        tp3 = tp3 ?: tp2 ?: tp1,
                        confidenceScore = confidencePct ?: 85,
                        signalQuality = "HIGH",
                        candleConfirmationTimeMs = candleConfirmationMs ?: nowMs,
                        expiresAtMs = expiresAtMs ?: (nowMs + 3_600_000L),
                        lifecycleStatus = lifecycleStatus?.takeIf { it.isNotBlank() } ?: "CONFIRMED",
                        createdAt = FcmTokenRepository.formatIso8601Utc(nowMs),
                        outboxEventId = cleanOutboxId,
                        outboxStatus = "ACKNOWLEDGED",
                        outboxEventType = eventType,
                        engineId = engineManager.currentSelection.activeEngineId.name,
                        engineVersion = engineManager.currentSelection.engineVersion,
                        configurationVersion = engineManager.currentSelection.configurationVersion,
                        selectionRevision = engineManager.currentSelection.selectionRevision
                    )
                    val targetName = engineManager.currentSelection.activeEngineId.name
                    if ((synthesized.engineId ?: "ATLAS").equals(targetName, ignoreCase = true)) {
                        _cloudSignals.update { current ->
                            if (current.any { it.signalId == cleanSignalId }) current
                            else listOf(synthesized) + current
                        }
                    }
                    viewModelScope.launch {
                        prefsStore.mergeAndSaveCloudSignalsCache(listOf(synthesized))
                    }
                }
                launchCloudScannerSync(force = false)
            }
        }
        if (cleanSymbol != null && destinationTab?.trim()?.uppercase() != "TRADES") {
            selectSymbol(cleanSymbol, tf, cloudSignalId = cleanSignalId)
        } else if (cleanSignalId != null) {
            _selectedCloudSignalId.value = cleanSignalId
        }

        val normalizedTab = destinationTab?.trim()?.uppercase()
        when {
            normalizedTab == "TRADES" -> _notificationTabRequests.tryEmit("TRADES")
            normalizedTab == "ALERTS" -> {
                markAlertsRead()
                _notificationTabRequests.tryEmit("ALERTS")
            }
            normalizedTab == "SCANNER" -> _notificationTabRequests.tryEmit("SCANNER")
            normalizedTab == "CONFIG" -> _notificationTabRequests.tryEmit("CONFIG")
            cleanTradeId != null -> _notificationTabRequests.tryEmit("TRADES")
            normalizedTab == "CHART" || cleanSymbol != null -> {
                _notificationTabRequests.tryEmit("CHART")
            }
        }
    }

    private val _bybitTestStatus = MutableStateFlow<Pair<Boolean, String>?>(null)
    val bybitTestStatus: StateFlow<Pair<Boolean, String>?> = _bybitTestStatus.asStateFlow()

    private val _isTestingBybit = MutableStateFlow(false)
    val isTestingBybit: StateFlow<Boolean> = _isTestingBybit.asStateFlow()

    fun testBybitConnection() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val cfg = prefsStore.getConfigSnapshot()
            val cleanKey = cfg.exchangeApiKey.trim()
            val cleanSecret = cfg.exchangeApiSecret.trim()

            if (cleanKey.isBlank() || cleanSecret.isBlank()) {
                _bybitTestStatus.value = false to "Error: API Key and API Secret are required to test connection."
                return@launch
            }
            _isTestingBybit.value = true
            _bybitTestStatus.value = null

            if (cfg.exchangeType.trim().uppercase(java.util.Locale.US).startsWith("BINANCE")) {
                val binanceEnv = com.example.profitmanagement.ReadOnlyBinanceEnvironment.fromExchangeType(cfg.exchangeType)
                val reader = com.example.profitmanagement.BinanceReadOnlyPositionClient()
                val sync = reader.fetchLivePositions(cleanKey, cleanSecret, cfg.exchangeType)
                if (sync.isConnected) {
                    _bybitTestStatus.value = true to "✓ ${binanceEnv.displayName} connected (${binanceEnv.baseUrl}). Open positions synced: ${sync.positions.size}."
                    refreshProfitGuidance(forceMarketRefresh = false)
                } else {
                    _bybitTestStatus.value = false to (sync.errorMessage ?: "Failed to connect to ${binanceEnv.displayName}.")
                }
            } else {
                val env = com.example.data.BybitEnvironment.fromExchangeType(cfg.exchangeType)
                val client = BybitTradingApiClient(cleanKey, cleanSecret, env)
                val res = client.testConnection(cfg.leverage)
                res.onSuccess { report ->
                    _bybitTestStatus.value = report.isSuccess to report.diagnosticSummary
                }.onFailure { err ->
                    _bybitTestStatus.value = false to (err.message ?: "Connection diagnostic failed.")
                }
            }
            _isTestingBybit.value = false
        }
    }

    fun placeBybitTestOrder() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val cfg = prefsStore.getConfigSnapshot()
            if (cfg.exchangeType.trim().uppercase(java.util.Locale.US).startsWith("BINANCE")) {
                _bybitTestStatus.value = false to "Test order button is Bybit-only. Binance Demo positions are tracked automatically in read-only mode."
                return@launch
            }
            val cleanKey = cfg.exchangeApiKey.trim()
            val cleanSecret = cfg.exchangeApiSecret.trim()
            val env = com.example.data.BybitEnvironment.fromExchangeType(cfg.exchangeType)

            if (cleanKey.isBlank() || cleanSecret.isBlank()) {
                _bybitTestStatus.value = false to "Error: API Key and API Secret are required to place a test order."
                return@launch
            }
            _isTestingBybit.value = true
            _bybitTestStatus.value = null

            val client = BybitTradingApiClient(cleanKey, cleanSecret, env)
            val res = client.executeOrder(
                symbol = "BTCUSDT",
                isLong = true,
                qty = "0.001",
                leverage = cfg.leverage,
                stopLoss = null,
                takeProfit = null
            )
            res.onSuccess { msg ->
                _bybitTestStatus.value = true to "✓ Demo Test Order Succeeded!\n$msg"
            }.onFailure { err ->
                _bybitTestStatus.value = false to (err.message ?: "Order execution failed.")
            }
            _isTestingBybit.value = false
        }
    }

    fun clearExchangeCredentials() {
        viewModelScope.launch {
            val cfg = prefsStore.getConfigSnapshot()
            prefsStore.clearExchangeCredentials(cfg.exchangeType)
            _bybitTestStatus.value = null
        }
    }

    fun clearBybitTestStatus() {
        _bybitTestStatus.value = null
    }

    // ---- Dual Exchange Full Auto Position Management (Server-Backed, Default OFF) ----

    private var autoReconcileAttemptedForCredKey: String? = null

    fun refreshAutoManagement(triggerPassiveSyncIfEmpty: Boolean = false) {
        if (!authState.value.isSignedIn) {
            _autoManagementState.update { it.copy(isLoading = false, errorMessage = null) }
            return
        }
        viewModelScope.launch {
            _autoManagementState.update { it.copy(isLoading = true, errorMessage = null) }
            val result = autoManagementRepo.fetchDashboard()
            result.onSuccess { snapshot ->
                val prev = _autoManagementState.value
                val userScope = authState.value.userId?.takeIf { it.isNotBlank() } ?: "default"
                val tracking = autoTargetHistoryStore.reconcilePositions(
                    userScope = userScope,
                    positions = snapshot.positions,
                    nowMs = System.currentTimeMillis()
                )
                _autoManagementState.value = snapshot.copy(
                    isLoading = false,
                    isReconciling = prev.isReconciling,
                    statusMessage = prev.statusMessage,
                    targetTrackingByPosition = tracking
                )
                if (snapshot.events.isNotEmpty()) {
                    com.example.notifications.AutoManagementNotificationHelper.dispatchConfirmedEvents(
                        context = appContext,
                        events = snapshot.events
                    )
                }
                if (triggerPassiveSyncIfEmpty && snapshot.openPositions.isEmpty() && !prev.isReconciling) {
                    val connectedCred = snapshot.credentials.firstOrNull {
                        it.connectionStatus.equals("CONNECTED", ignoreCase = true)
                    }
                    if (connectedCred != null) {
                        val credKey = "${connectedCred.exchange.name}:${connectedCred.environment.name}:${connectedCred.apiKeyMasked}"
                        if (autoReconcileAttemptedForCredKey != credKey) {
                            autoReconcileAttemptedForCredKey = credKey
                            reconcileAutoManagementNow(preserveStatusPrefix = null)
                        }
                    }
                }
            }.onFailure { err ->
                _autoManagementState.update {
                    it.copy(isLoading = false, errorMessage = err.message ?: "Unable to load Auto Management")
                }
            }
        }
    }

    fun reconcileAutoManagementNow(preserveStatusPrefix: String? = null) {
        viewModelScope.launch {
            _autoManagementState.update {
                it.copy(
                    isReconciling = true,
                    errorMessage = null,
                    statusMessage = preserveStatusPrefix ?: it.statusMessage
                )
            }
            autoManagementRepo.reconcileNow().onSuccess { msg ->
                val combined = if (!preserveStatusPrefix.isNullOrBlank()) {
                    "$preserveStatusPrefix\n$msg"
                } else {
                    msg
                }
                _autoManagementState.update { it.copy(isReconciling = false, statusMessage = combined) }
                refreshAutoManagement(triggerPassiveSyncIfEmpty = false)
            }.onFailure { err ->
                _autoManagementState.update { it.copy(isReconciling = false, errorMessage = err.message) }
            }
        }
    }

    fun updateAutoManagementGlobal(enabled: Boolean) = updateAutoManagementToggle {
        autoManagementRepo.updateSettings(globalEnabled = enabled)
    }

    fun updateAutoManagementBinance(enabled: Boolean) = updateAutoManagementToggle {
        autoManagementRepo.updateSettings(binanceEnabled = enabled)
    }

    fun updateAutoManagementBybit(enabled: Boolean) = updateAutoManagementToggle {
        autoManagementRepo.updateSettings(bybitEnabled = enabled)
    }

    fun updateAutoManagementTrailingMode(trailingMode: String) = updateAutoManagementToggle {
        autoManagementRepo.updateSettings(trailingMode = trailingMode)
    }

    fun toggleManagedPosition(positionKey: String, enabled: Boolean) = updateAutoManagementToggle {
        autoManagementRepo.togglePosition(positionKey, enabled)
    }

    fun updatePositionPermissions(
        positionKey: String,
        permissions: com.example.model.GranularTradePermissions
    ) = updateAutoManagementToggle {
        autoManagementRepo.updatePositionPermissions(positionKey, permissions)
    }

    fun acknowledgeAutoManagementTargets(positionKey: String) {
        val userScope = authState.value.userId?.takeIf { it.isNotBlank() } ?: "default"
        val updated = autoTargetHistoryStore.acknowledgePositionTargets(userScope, positionKey)
        _autoManagementState.update { it.copy(targetTrackingByPosition = updated) }
    }

    // ---- Chart Bot In-Place Live Trade Lifecycle (No Entry Orders Placed!) ----

    fun enterTradeFromChartSignal(draft: ManualPositionDraft) {
        val cleanSym = draft.symbol.trim().uppercase()
        if (cleanSym.isBlank() || syncingChartSymbols.contains(cleanSym)) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val nowMs = System.currentTimeMillis()
            val cfg = prefsStore.getConfigSnapshot()
            val preferredExchange = if (cfg.exchangeType.contains("BINANCE", ignoreCase = true)) "BINANCE" else "BYBIT"
            val envLabel = _autoManagementState.value.settings.environment.label
            val current = _chartTradeLifecycleState.value.tradeForSymbol(cleanSym)

            val liveAnalysis = (_chartState.value as? ChartUiState.Success)
                ?.analysis
                ?.takeIf { it.symbol.equals(cleanSym, ignoreCase = true) }
            val plan = liveAnalysis?.tradePlan
            val tpTargets = liveAnalysis?.highAccuracy?.explainableReport?.takeProfitTargets.orEmpty()
            val tp1 = tpTargets.getOrNull(0)?.price ?: plan?.takeProfit1 ?: draft.takeProfit
            val tp2 = tpTargets.getOrNull(1)?.price ?: plan?.takeProfit2
            val tp3 = tpTargets.getOrNull(2)?.price ?: plan?.takeProfit3

            val beginResult = com.example.model.ChartTradeLifecycleMachine.beginEnterTrade(
                current = current,
                lifecycleId = java.util.UUID.randomUUID().toString(),
                symbol = cleanSym,
                side = draft.side.name,
                exchange = preferredExchange,
                environment = envLabel,
                timeframeCode = draft.timeframeCode ?: cfg.timeframe.code,
                matchedSignalId = draft.matchedSignalId,
                plannedEntryPrice = draft.entryPrice,
                stopLoss = draft.stopLoss,
                tp1 = tp1,
                tp2 = tp2,
                tp3 = tp3,
                nowMs = nowMs
            )
            val pendingRecord = beginResult.getOrElse { err ->
                _profitGuidanceError.value = err.message
                return@launch
            }
            _chartTradeLifecycleState.value = chartTradeLifecycleStore.updateSnapshot {
                it.withTradeForSymbol(pendingRecord, nowMs)
            }
            syncActiveChartTradeLifecycle(symbol = cleanSym, allowReconcileCall = true)
        }
    }

    private fun enrichActiveChartTradeFromAnalysis(analysis: ChartAnalysis) {
        val cleanSym = analysis.symbol.trim().uppercase()
        val existing = _chartTradeLifecycleState.value.tradeForSymbol(cleanSym) ?: return
        if (!existing.isLiveOpen) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val monitoredPos = com.example.profitmanagement.ChartTradeLifecycleCoordinator.matchMonitoredPosition(
                symbol = existing.symbol,
                side = existing.side,
                activePositions = _profitGuidanceSnapshot.value.activePositions,
                closedPositions = _profitGuidanceSnapshot.value.closedPositions,
                positionKey = existing.positionKey
            )
            val enriched = com.example.profitmanagement.ChartTradeLifecycleCoordinator.enrichWithContinuousChartAnalysis(
                record = existing,
                analysis = analysis,
                monitored = monitoredPos
            )
            if (enriched != existing) {
                val nowMs = System.currentTimeMillis()
                _chartTradeLifecycleState.value = chartTradeLifecycleStore.updateSnapshot {
                    it.withTradeForSymbol(enriched, nowMs)
                }
            }
        }
    }

    fun syncActiveChartTradeLifecycle(
        symbol: String = _config.value.selectedSymbol,
        allowReconcileCall: Boolean = true
    ) {
        val targetSym = symbol.trim().uppercase()
        if (targetSym.isBlank()) return
        val active = _chartTradeLifecycleState.value.tradeForSymbol(targetSym) ?: return
        if (!syncingChartSymbols.add(targetSym)) return
        updateChartTradeSyncingUiState()
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val nowMs = System.currentTimeMillis()
                val cfg = prefsStore.getConfigSnapshot()
                if (allowReconcileCall && authState.value.isSignedIn) {
                    autoManagementRepo.reconcileNow()
                    autoManagementRepo.fetchDashboard().onSuccess { dash ->
                        val userScope = authState.value.userId?.takeIf { it.isNotBlank() } ?: "default"
                        val tracking = autoTargetHistoryStore.reconcilePositions(userScope, dash.positions, nowMs)
                        _autoManagementState.value = dash.copy(targetTrackingByPosition = tracking)
                    }
                }
                val dash = _autoManagementState.value
                val cloudPos = com.example.profitmanagement.ChartTradeLifecycleCoordinator.matchCloudPosition(
                    symbol = active.symbol,
                    side = active.side,
                    preferredExchange = active.exchange,
                    openPositions = dash.openPositions,
                    allPositions = dash.positions,
                    positionKey = active.positionKey
                )
                val pgSnap = _profitGuidanceSnapshot.value
                val monitoredPos = com.example.profitmanagement.ChartTradeLifecycleCoordinator.matchMonitoredPosition(
                    symbol = active.symbol,
                    side = active.side,
                    activePositions = pgSnap.activePositions,
                    closedPositions = pgSnap.closedPositions,
                    positionKey = active.positionKey
                )
                val verifiedSnapshot = when {
                    cloudPos != null -> com.example.profitmanagement.ChartTradeLifecycleCoordinator.fromCloudManagedPosition(
                        item = cloudPos,
                        monitored = monitoredPos,
                        nowMs = nowMs
                    )
                    monitoredPos != null && !monitoredPos.isManualPosition -> com.example.profitmanagement.ChartTradeLifecycleCoordinator.fromMonitoredExchangePosition(
                        pos = monitoredPos,
                        exchangeLabel = active.exchange,
                        environmentLabel = active.environment,
                        nowMs = nowMs
                    )
                    else -> null
                }

                val chartAnalysis = (_chartState.value as? ChartUiState.Success)
                    ?.analysis
                    ?.takeIf { it.symbol.equals(active.symbol, ignoreCase = true) }
                    ?: _profitGuidanceChartAnalyses.value[active.symbol]

                val updated = if (verifiedSnapshot != null) {
                    val synced = com.example.model.ChartTradeLifecycleMachine.applyVerifiedExchangeSync(
                        current = active,
                        exchangePos = verifiedSnapshot,
                        nowMs = nowMs
                    )
                    com.example.profitmanagement.ChartTradeLifecycleCoordinator.enrichWithContinuousChartAnalysis(
                        record = synced,
                        analysis = chartAnalysis,
                        monitored = monitoredPos
                    )
                } else {
                    val reason = if (!authState.value.isSignedIn) {
                        "Sign in and connect Binance or Bybit credentials in Auto Management to verify your real ${active.symbol} position."
                    } else {
                        "No open ${active.symbol} ${active.side} position verified on ${active.exchange} (${active.environment}). Open it on the exchange first, then tap RETRY SYNC."
                    }
                    com.example.model.ChartTradeLifecycleMachine.markSyncError(active, reason, nowMs)
                }

                _chartTradeLifecycleState.value = chartTradeLifecycleStore.updateSnapshot {
                    it.withTradeForSymbol(updated, nowMs)
                }
                if (updated.isLiveOpen && cfg.selectedSymbol.equals(updated.symbol, ignoreCase = true)) {
                    ensureBackgroundMonitorSynced(_profitGuidanceSnapshot.value.activePositions)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val nowMs = System.currentTimeMillis()
                val errRec = com.example.model.ChartTradeLifecycleMachine.markSyncError(
                    current = active,
                    message = e.localizedMessage ?: "Exchange synchronization failed.",
                    nowMs = nowMs
                )
                _chartTradeLifecycleState.value = chartTradeLifecycleStore.updateSnapshot {
                    it.withTradeForSymbol(errRec, nowMs)
                }
            } finally {
                syncingChartSymbols.remove(targetSym)
                updateChartTradeSyncingUiState()
            }
        }
    }

    fun requestExitChartTrade(symbol: String = _config.value.selectedSymbol) {
        val targetSym = symbol.trim().uppercase()
        if (targetSym.isBlank()) return
        val active = _chartTradeLifecycleState.value.tradeForSymbol(targetSym) ?: return
        if (!syncingChartSymbols.add(targetSym)) return
        updateChartTradeSyncingUiState()
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val nowMs = System.currentTimeMillis()
                if (authState.value.isSignedIn) {
                    autoManagementRepo.reconcileNow()
                    autoManagementRepo.fetchDashboard().onSuccess { dash ->
                        val userScope = authState.value.userId?.takeIf { it.isNotBlank() } ?: "default"
                        val tracking = autoTargetHistoryStore.reconcilePositions(userScope, dash.positions, nowMs)
                        _autoManagementState.value = dash.copy(targetTrackingByPosition = tracking)
                    }
                }
                val dash = _autoManagementState.value
                val cloudPos = com.example.profitmanagement.ChartTradeLifecycleCoordinator.matchCloudPosition(
                    symbol = active.symbol,
                    side = active.side,
                    preferredExchange = active.exchange,
                    openPositions = dash.openPositions,
                    allPositions = dash.positions,
                    positionKey = active.positionKey
                )
                val latestSnapshot = cloudPos?.let {
                    com.example.profitmanagement.ChartTradeLifecycleCoordinator.fromCloudManagedPosition(it, null, nowMs)
                }
                val checked = com.example.model.ChartTradeLifecycleMachine.requestExitCheck(
                    current = active,
                    latestExchangePos = latestSnapshot,
                    nowMs = nowMs
                )
                val currentSnap = chartTradeLifecycleStore.getSnapshot().withTradeForSymbol(checked, nowMs)
                val finalSnap = if (checked.state == com.example.model.ChartTradeLifecycleState.EXCHANGE_POSITION_CLOSED) {
                    com.example.model.ChartTradeLifecycleMachine.finalizeAndArchiveForSymbol(currentSnap, targetSym, nowMs)
                        .getOrDefault(currentSnap)
                } else {
                    currentSnap
                }
                chartTradeLifecycleStore.saveSnapshot(finalSnap)
                _chartTradeLifecycleState.value = finalSnap
            } finally {
                syncingChartSymbols.remove(targetSym)
                updateChartTradeSyncingUiState()
            }
        }
    }

    fun keepMonitoringActiveChartTrade(symbol: String = _config.value.selectedSymbol) {
        val targetSym = symbol.trim().uppercase()
        val active = _chartTradeLifecycleState.value.tradeForSymbol(targetSym) ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val nowMs = System.currentTimeMillis()
            val targetState = if (active.hasAnyTpFill) {
                com.example.model.ChartTradeLifecycleState.TP_PARTIAL
            } else {
                com.example.model.ChartTradeLifecycleState.ACTIVE_MONITORING
            }
            val updated = active.copy(state = targetState, residualPositionWarning = null, lastSyncedAtMs = nowMs)
            _chartTradeLifecycleState.value = chartTradeLifecycleStore.updateSnapshot {
                it.withTradeForSymbol(updated, nowMs)
            }
        }
    }

    fun closeResidualChartTradeAuthorized(symbol: String = _config.value.selectedSymbol) {
        val targetSym = symbol.trim().uppercase()
        val active = _chartTradeLifecycleState.value.tradeForSymbol(targetSym) ?: return
        val key = active.positionKey
        if (key.isNullOrBlank()) {
            requestExitChartTrade(targetSym)
            return
        }
        val monitoredMatch = _profitGuidanceSnapshot.value.activePositions.firstOrNull { it.positionKey == key }
        if (monitoredMatch != null) {
            executeManualPositionAction(
                positionKey = key,
                actionType = ConfirmationActionType.FULL_POSITION_EXIT
            )
        } else {
            // Re-check cloud position & guide user transparently instead of sending blind orders
            requestExitChartTrade(targetSym)
            _profitGuidanceError.value = "Close the remaining ${active.remainingQuantity} ${active.symbol} on ${active.exchange} (or authorize Full Exit in Auto Management), then tap Re-Check Exchange."
        }
    }

    fun dismissUnverifiedChartTradeError(symbol: String = _config.value.selectedSymbol) {
        val targetSym = symbol.trim().uppercase()
        val active = _chartTradeLifecycleState.value.tradeForSymbol(targetSym) ?: return
        if (!com.example.model.ChartTradeLifecycleMachine.isResetAllowed(active)) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _chartTradeLifecycleState.value = chartTradeLifecycleStore.updateSnapshot {
                it.withoutSymbol(targetSym, System.currentTimeMillis())
            }
        }
    }

    fun triggerAutoManagementEmergencyStop() {
        viewModelScope.launch {
            _autoManagementState.update { it.copy(isMutating = true, errorMessage = null, statusMessage = null) }
            autoManagementRepo.triggerEmergencyStop().onSuccess {
                _autoManagementState.update {
                    it.copy(
                        isMutating = false,
                        statusMessage = "Emergency Stop activated. All switches forced OFF; exchange SL/TP preserved."
                    )
                }
                refreshAutoManagement()
            }.onFailure { err ->
                _autoManagementState.update { it.copy(isMutating = false, errorMessage = err.message) }
            }
        }
    }

    fun resetAutoManagementEmergencyStop() = updateAutoManagementToggle {
        autoManagementRepo.resetEmergencyStop()
    }

    fun saveServerExchangeCredentials(
        exchange: com.example.model.AutoExchangeId,
        environment: com.example.model.AutoExchangeEnvironment,
        apiKey: String,
        apiSecret: String,
        tradeOnlyConfirmed: Boolean,
        withdrawalsDisabledConfirmed: Boolean,
        ipWhitelistAck: Boolean,
        migratedFromDevice: Boolean
    ) {
        viewModelScope.launch {
            _autoManagementState.update { it.copy(isMutating = true, errorMessage = null, statusMessage = null) }
            autoManagementRepo.saveServerSideCredentials(
                exchange = exchange,
                environment = environment,
                apiKey = apiKey,
                apiSecret = apiSecret,
                tradeOnlyConfirmed = tradeOnlyConfirmed,
                withdrawalsDisabledConfirmed = withdrawalsDisabledConfirmed,
                ipWhitelistAck = ipWhitelistAck,
                migratedFromDevice = migratedFromDevice
            ).onSuccess { msg ->
                autoReconcileAttemptedForCredKey = null
                _autoManagementState.update { it.copy(isMutating = false, statusMessage = msg) }
                reconcileAutoManagementNow(preserveStatusPrefix = msg)
            }.onFailure { err ->
                _autoManagementState.update { it.copy(isMutating = false, errorMessage = err.message) }
            }
        }
    }

    fun migrateLegacyBybitCredentialsToServer() {
        viewModelScope.launch {
            val cfg = prefsStore.getConfigSnapshot()
            val key = cfg.exchangeApiKey.trim()
            val secret = cfg.exchangeApiSecret.trim()
            if (key.isBlank() || secret.isBlank()) {
                _autoManagementState.update { it.copy(errorMessage = "No on-device Bybit key found to migrate.") }
                return@launch
            }
            val exId = if (cfg.exchangeType.startsWith("BINANCE", ignoreCase = true)) {
                com.example.model.AutoExchangeId.BINANCE
            } else {
                com.example.model.AutoExchangeId.BYBIT
            }
            val env = when {
                cfg.exchangeType.contains("LIVE", ignoreCase = true) -> com.example.model.AutoExchangeEnvironment.LIVE
                cfg.exchangeType.contains("DEMO", ignoreCase = true) -> com.example.model.AutoExchangeEnvironment.DEMO
                else -> com.example.model.AutoExchangeEnvironment.TESTNET
            }
            // Non-destructive migration: NEVER deletes local BotPreferencesStore credentials automatically
            saveServerExchangeCredentials(
                exchange = exId,
                environment = env,
                apiKey = key,
                apiSecret = secret,
                tradeOnlyConfirmed = true,
                withdrawalsDisabledConfirmed = true,
                ipWhitelistAck = true,
                migratedFromDevice = true
            )
        }
    }

    private fun updateAutoManagementToggle(block: suspend () -> Result<Unit>) {
        viewModelScope.launch {
            _autoManagementState.update { it.copy(isMutating = true, errorMessage = null, statusMessage = null) }
            block().onSuccess {
                _autoManagementState.update { it.copy(isMutating = false) }
                refreshAutoManagement()
            }.onFailure { err ->
                _autoManagementState.update { it.copy(isMutating = false, errorMessage = err.message) }
            }
        }
    }

    override fun onCleared() {
        connectivityObserver.stop()
        FuturesLiveCoordinator.detachUi(_profitGuidanceSnapshot.value.activePositions)
        super.onCleared()
    }
}
