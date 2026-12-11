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
import com.example.analysis.LiveGeminiAiBriefing
import com.example.analysis.TradeTrackingEngine
import com.example.data.AuthOperationResult
import com.example.data.BotPreferencesStore
import com.example.data.CloudSignalSyncWorker
import com.example.data.FcmSyncState
import com.example.data.FcmTokenRepository
import com.example.data.FuturesLiveCoordinator
import com.example.data.FuturesRepository
import com.example.data.LocalDataBackupManager
import com.example.data.NetworkConnectivityObserver
import com.example.data.SupabaseAuthRepository
import com.example.data.SupabaseAuthState
import com.example.data.BybitTradingApiClient
import com.example.data.ProfitGuidanceStore
import com.example.data.TrackedTradesStore
import com.example.profitmanagement.ProfitGuidanceSupabaseRepository
import com.example.profitmanagement.TradeGuidanceCoordinator
import com.example.profitmanagement.TradeGuidanceNotificationManager
import com.example.model.ProfitGuidancePersistedSnapshot
import com.example.model.ProfitPositionSide
import com.example.model.AlertPreferences
import com.example.model.AlertTriggerCondition
import com.example.model.AnalysisMode
import com.example.model.BacktestReport
import com.example.model.BotConfig
import com.example.model.ChartAnalysis
import com.example.model.CloudTradingSignalDto
import com.example.model.FeedDiagnosticsState
import com.example.model.HighAccuracyDecision
import com.example.model.HighAccuracyEvaluation
import com.example.model.LiveKlineUpdate
import com.example.model.MarketFeedSource
import com.example.model.MarketPriceTick
import com.example.model.OscillatorType
import com.example.model.PerpContractInfo
import com.example.model.ScannerFilter
import com.example.model.ScannerSort
import com.example.model.ScannerUniverse
import com.example.model.SignalAlertRule
import com.example.model.SignalDirection
import com.example.model.Timeframe
import com.example.model.TrackedTradeRecord
import com.example.model.TrackingConnectionStatus
import com.example.model.TradeDirection
import com.example.model.TradeEntryMethod
import com.example.model.TradeNotificationEvent
import com.example.model.TradeNotificationPreferences
import com.example.model.TradePriceSource
import com.example.model.TrendReversalAnalysis
import com.example.model.TriggeredAlertEvent
import com.example.notifications.FuturesMonitorService
import com.example.notifications.SignalAlertEngine
import com.example.notifications.SignalNotificationHelper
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import java.util.UUID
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
    private val tradesStore = TrackedTradesStore(application)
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
        tradesStore = tradesStore,
        onStateRestored = {
            repository.reloadPersistedStates()
            ensureBackgroundMonitorSynced(
                trades = tradesStore.getTradesSnapshot(),
                signalMonitorActive = prefsStore.getAlertPreferencesSnapshot().backgroundMonitorActive
            )
        }
    )
    private val tradeMutationMutex = FuturesLiveCoordinator.tradeMutationMutex
    private val alertEvaluationMutex = Mutex()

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

    private val _trackedTrades = MutableStateFlow<List<TrackedTradeRecord>>(emptyList())
    val trackedTrades: StateFlow<List<TrackedTradeRecord>> = _trackedTrades.asStateFlow()

    private val _tradeNotifPrefs = MutableStateFlow(TradeNotificationPreferences())
    val tradeNotifPrefs: StateFlow<TradeNotificationPreferences> = _tradeNotifPrefs.asStateFlow()

    private val _pendingTradeDraft = MutableStateFlow<TrackedTradeRecord?>(null)
    val pendingTradeDraft: StateFlow<TrackedTradeRecord?> = _pendingTradeDraft.asStateFlow()

    private val _selectedTradeDetailId = MutableStateFlow<String?>(null)
    val selectedTradeDetailId: StateFlow<String?> = _selectedTradeDetailId.asStateFlow()

    private val _reversalBySymbol = MutableStateFlow<Map<String, TrendReversalAnalysis>>(emptyMap())
    val reversalBySymbol: StateFlow<Map<String, TrendReversalAnalysis>> = _reversalBySymbol.asStateFlow()

    private val _fcmSyncState = MutableStateFlow(FcmSyncState())
    val fcmSyncState: StateFlow<FcmSyncState> = _fcmSyncState.asStateFlow()

    private val _authState = MutableStateFlow(SupabaseAuthState())
    val authState: StateFlow<SupabaseAuthState> = _authState.asStateFlow()

    private val _backupStatusMessage = MutableStateFlow<String?>(null)
    val backupStatusMessage: StateFlow<String?> = _backupStatusMessage.asStateFlow()

    private val cloudScannerRepo = com.example.data.CloudScannerRepository(application)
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
    private val _geminiAiState = MutableStateFlow<GeminiAiUiState>(GeminiAiUiState.Idle)
    val geminiAiState: StateFlow<GeminiAiUiState> = _geminiAiState.asStateFlow()
    private val geminiAiCache = LinkedHashMap<String, LiveGeminiAiBriefing>()
    private var activeAiJob: Job? = null
    private var inFlightAiKey: String? = null

    // Strictly Isolated Adaptive AI Profit Management (User-Confirmed Execution)
    private val profitGuidanceStore = ProfitGuidanceStore(application)
    private val profitGuidanceSupabaseRepo = ProfitGuidanceSupabaseRepository(application)
    private val profitGuidanceCoordinator = TradeGuidanceCoordinator()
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
        CloudSignalSyncWorker.schedulePeriodicSync(appContext)
        connectivityObserver.start()

        viewModelScope.launch {
            val initialConfig = prefsStore.configFlow.first()
            _config.value = initialConfig
            val initialAlertPrefs = prefsStore.alertPreferencesFlow.first()
            _alertPreferences.value = initialAlertPrefs
            _alertRules.value = prefsStore.alertRulesFlow.first()
            _triggeredAlerts.value = prefsStore.triggeredAlertsFlow.first()
            _cloudSignals.value = prefsStore.getCloudSignalsCacheSnapshot()
            _cloudHealthSummary.value = prefsStore.getCloudHealthCacheSnapshot()
            cooldownsCache = prefsStore.cooldownsFlow.first()
            _trackedTrades.value = tradesStore.tradesFlow.first()
            _tradeNotifPrefs.value = tradesStore.notificationPreferencesFlow.first()
            _secondsUntilNextRefresh.value = initialConfig.scanIntervalSeconds

            FuturesLiveCoordinator.attachUi(
                chartSymbol = initialConfig.selectedSymbol,
                chartTimeframe = initialConfig.timeframe,
                trades = _trackedTrades.value
            )
            ensureBackgroundMonitorSynced(
                trades = _trackedTrades.value,
                signalMonitorActive = initialAlertPrefs.backgroundMonitorActive
            )

            _allPerpContracts.value = repository.getAllPerpContracts()

            repository.ensureStabilityRestored()
            TradeGuidanceNotificationManager.ensureChannel(appContext)
            _profitGuidanceSnapshot.value = profitGuidanceStore.getSnapshot()
            refreshActiveChart(showLoading = true)
            scanCurrentUniverse()
            launchCloudScannerSync(force = false)
            startAutoRefreshLoop()
            startTradeTrackingLoop()
            startProfitGuidanceLoop()

            launch {
                profitGuidanceStore.snapshotFlow.collect { snap ->
                    _profitGuidanceSnapshot.value = snap
                }
            }

            launch {
                connectivityObserver.reconnectedEvents.collect {
                    CloudSignalSyncWorker.enqueueReconnectSync(appContext, "connectivity_restored")
                    syncFcmToken()
                    launchCloudScannerSync(force = false)
                }
            }
            launch {
                prefsStore.cloudSignalsCacheFlow.collect { cached ->
                    if (cached.isNotEmpty() && cached != _cloudSignals.value) {
                        _cloudSignals.value = cached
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
                prefsStore.triggeredAlertsFlow.collect { _triggeredAlerts.value = it }
            }
            launch {
                prefsStore.cooldownsFlow.collect { latest ->
                    alertEvaluationMutex.withLock {
                        cooldownsCache = latest
                    }
                }
            }
            launch {
                tradesStore.tradesFlow.collect { trades ->
                    _trackedTrades.value = trades
                    syncStreamSubscriptions(trades)
                }
            }
            launch {
                tradesStore.notificationPreferencesFlow.collect { _tradeNotifPrefs.value = it }
            }
            launch {
                streamClient.ticks.collect { tick ->
                    processIncomingTick(tick)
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

    private fun syncStreamSubscriptions(trades: List<TrackedTradeRecord>) {
        FuturesLiveCoordinator.syncTradeSubscriptions(trades)
    }

    private fun ensureBackgroundMonitorSynced(
        trades: List<TrackedTradeRecord>,
        signalMonitorActive: Boolean = _alertPreferences.value.backgroundMonitorActive
    ) {
        val hasActiveLiveTrades = trades.any { it.lifecycleState.isLiveTrackable && !it.isPaused }
        if (signalMonitorActive || hasActiveLiveTrades) {
            FuturesMonitorService.startSafely(appContext)
        } else {
            FuturesMonitorService.stopSafely(appContext, signalScanOnly = false)
        }
    }

    private suspend fun processIncomingTick(tick: MarketPriceTick) {
        // When FuturesMonitorService is active it owns tick evaluation & persistence to prevent duplicate work
        if (FuturesLiveCoordinator.serviceActive.value) return
        val current = _trackedTrades.value
        if (current.none { it.lifecycleState.isLiveTrackable && !it.isPaused && it.originalSignal.symbol == tick.symbol }) {
            return
        }
        val (updatedList, emittedNotifications) = FuturesLiveCoordinator.evaluateTickAtomically(
            tick = tick,
            tradesStore = tradesStore,
            prefs = _tradeNotifPrefs.value,
            config = _config.value,
            repository = repository
        )
        _trackedTrades.value = updatedList
        dispatchTradeNotifications(emittedNotifications)
    }

    private fun startTradeTrackingLoop() {
        viewModelScope.launch {
            while (isActive) {
                delay(6_000L)
                if (FuturesLiveCoordinator.serviceActive.value) continue
                val liveTrades = _trackedTrades.value.filter { it.lifecycleState.isLiveTrackable && !it.isPaused }
                if (liveTrades.isEmpty()) continue

                val now = System.currentTimeMillis()
                val wsState = streamClient.connectionState.value
                val needsRestSync = wsState != TrackingConnectionStatus.CONNECTED_WS ||
                    liveTrades.any { (now - (it.lastMarketUpdateMillis ?: 0L)) > 12_000L }

                if (needsRestSync) {
                    val bulkTickers = repository.fetchBulkTickersForTracking()
                    val emitted = mutableListOf<TradeNotificationEvent>()
                    var latestSnapshot = _trackedTrades.value
                    tradeMutationMutex.withLock {
                        val prefs = _tradeNotifPrefs.value
                        val checkNow = System.currentTimeMillis()
                        val cfg = _config.value
                        tradesStore.updateTrades { stored ->
                            val next = stored.map { trade ->
                                if (!trade.lifecycleState.isLiveTrackable || trade.isPaused) {
                                    trade
                                } else {
                                    val symbolKey = trade.originalSignal.symbol.trim().uppercase()
                                    val riskInputs = repository.getCachedRiskInputs(symbolKey)
                                    val isLong = trade.originalSignal.direction == TradeDirection.LONG
                                    val snap = bulkTickers[trade.originalSignal.symbol]
                                    if (snap != null && (snap.lastPrice > 0.0 || (snap.markPrice ?: 0.0) > 0.0)) {
                                        val tick = MarketPriceTick(
                                            symbol = trade.originalSignal.symbol,
                                            lastPrice = snap.lastPrice.takeIf { it > 0.0 },
                                            markPrice = snap.markPrice?.takeIf { it > 0.0 },
                                            timestampMillis = checkNow,
                                            source = TrackingConnectionStatus.CONNECTED_REST_FALLBACK
                                        )
                                        val outcome = TradeTrackingEngine.evaluatePriceUpdate(
                                            trade = trade,
                                            tick = tick,
                                            prefs = prefs,
                                            nowMillis = checkNow,
                                            config = cfg,
                                            atr = riskInputs?.atr14,
                                            swingAnchor = if (isLong) riskInputs?.swingAnchorLong else riskInputs?.swingAnchorShort,
                                            structuralObstacle = if (isLong) riskInputs?.structuralObstacleLong else riskInputs?.structuralObstacleShort
                                        )
                                        emitted += outcome.notifications
                                        outcome.updatedTrade
                                    } else if ((checkNow - (trade.lastMarketUpdateMillis ?: 0L)) > 45_000L) {
                                        val outcome = TradeTrackingEngine.handleConnectionTransition(
                                            trade = trade,
                                            isConnected = false,
                                            nextStatus = TrackingConnectionStatus.DISCONNECTED,
                                            prefs = prefs,
                                            reason = "No WebSocket or REST price update for ${trade.originalSignal.symbol} (>45s).",
                                            nowMillis = checkNow
                                        )
                                        emitted += outcome.notifications
                                        outcome.updatedTrade
                                    } else {
                                        trade
                                    }
                                }
                            }
                            latestSnapshot = next
                            next
                        }
                    }
                    _trackedTrades.value = latestSnapshot
                    syncStreamSubscriptions(latestSnapshot)
                    dispatchTradeNotifications(emitted)
                }
            }
        }
    }

    private suspend fun dispatchTradeNotifications(events: List<TradeNotificationEvent>) {
        if (events.isEmpty()) return
        val alertEvents = events.map { notif ->
            SignalNotificationHelper.prefetchCoinIcon(appContext, notif.symbol)
            SignalNotificationHelper.postTradeAlert(appContext, notif)
            val mappedDir = when (SignalNotificationHelper.resolveToneForTradeEvent(notif)) {
                SignalNotificationHelper.NotificationTone.BULLISH -> SignalDirection.LONG
                SignalNotificationHelper.NotificationTone.BEARISH -> SignalDirection.SHORT
                SignalNotificationHelper.NotificationTone.NEUTRAL -> SignalDirection.NEUTRAL
            }
            val mapped = TriggeredAlertEvent(
                id = notif.id,
                symbol = notif.symbol,
                timeframeCode = notif.timeframeCode,
                title = notif.title,
                message = notif.message,
                directionName = mappedDir.name,
                triggerPrice = notif.triggerPrice,
                stopLoss = notif.stopLoss,
                takeProfit1 = notif.tp1,
                confidencePct = 100,
                triggeredAtMillis = notif.timestampMillis
            )
            _inAppAlertBanner.tryEmit(mapped)
            mapped
        }
        prefsStore.appendTriggeredAlerts(alertEvents)
        _unreadAlertCount.update { it + alertEvents.size }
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
                        refreshActiveChart(showLoading = false)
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
                    forceFuturesProbe = forceFuturesProbe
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
        val key = "${targetSymbol}_${targetTf.code}_${analysis.confirmedClosedCandleTimeMillis}"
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
                val briefing = geminiAiClient.analyzeChart(analysis) { charsReceived ->
                    if (isAiContextCurrent()) {
                        _geminiAiState.value = GeminiAiUiState.Streaming(
                            symbol = targetSymbol,
                            timeframe = targetTf,
                            charsReceived = charsReceived
                        )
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
                Log.w("FuturesViewModel", "Gemini AI timed out for $targetSymbol; using Adaptive Intelligence fallback.", e)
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
                    "Gemini AI unavailable for $targetSymbol (${GeminiInstitutionalAiClient.collectCauseChainMessages(e)}); using Adaptive Intelligence fallback.",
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
            // Initial check right after startup if credentials are configured
            val cfg = prefsStore.getConfigSnapshot()
            if (cfg.exchangeApiKey.isNotBlank() && cfg.exchangeApiSecret.isNotBlank()) {
                refreshProfitGuidance(forceMarketRefresh = false)
            }
            while (isActive) {
                delay(25_000L)
                val latestCfg = prefsStore.getConfigSnapshot()
                if (latestCfg.exchangeApiKey.isNotBlank() && latestCfg.exchangeApiSecret.isNotBlank()) {
                    refreshProfitGuidance(forceMarketRefresh = false)
                }
            }
        }
    }

    fun refreshProfitGuidance(forceMarketRefresh: Boolean = true) {
        if (_isProfitGuidanceRefreshing.value) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val cfg = prefsStore.getConfigSnapshot()
            if (cfg.exchangeApiKey.isBlank() || cfg.exchangeApiSecret.isBlank()) {
                _profitGuidanceError.value = null
                return@launch
            }
            _isProfitGuidanceRefreshing.value = true
            try {
                // Passive read-only signal lookup to tag AUTO vs MANUAL origin without touching TrackedTrades
                val knownRefs = buildList {
                    _trackedTrades.value.forEach { t ->
                        val side = if (t.originalSignal.direction == TradeDirection.LONG) {
                            ProfitPositionSide.LONG
                        } else {
                            ProfitPositionSide.SHORT
                        }
                        add(Triple(t.originalSignal.symbol, side, t.originalSignal.signalId))
                    }
                    _cloudSignals.value.forEach { cs ->
                        val dirUpper = cs.direction.uppercase()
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
                val auth = authRepo.authStateFlow.first()
                val token = authRepo.getValidAccessToken()
                val result = profitGuidanceCoordinator.refreshAndEvaluate(
                    context = appContext,
                    store = profitGuidanceStore,
                    repository = repository,
                    config = cfg,
                    knownSignalRefs = knownRefs,
                    supabaseRepo = profitGuidanceSupabaseRepo,
                    supabaseUserId = auth.userId,
                    supabaseAccessToken = token,
                    forceMarketRefresh = forceMarketRefresh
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
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _profitGuidanceError.value = e.localizedMessage ?: "Unable to sync Bybit positions"
            } finally {
                _isProfitGuidanceRefreshing.value = false
            }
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
                    _profitGuidanceError.value = err.localizedMessage ?: "Unable to execute confirmed Bybit action"
                }
                outcomeResult.onSuccess { outcome ->
                    if (outcome.auditRecord.status != com.example.model.ProfitConfirmationStatus.EXECUTED_VERIFIED) {
                        _profitGuidanceError.value = outcome.auditRecord.failureReason
                            ?: outcome.updatedConfirmation.resolutionNote
                            ?: "Bybit action not executed (${outcome.auditRecord.status.label})"
                    } else {
                        // Immediately re-evaluate updated position state & runner metrics
                        refreshProfitGuidance(forceMarketRefresh = false)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _profitGuidanceError.value = e.localizedMessage ?: "Error confirming Bybit action"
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

    fun refreshCloudScanner() {
        launchCloudScannerSync(force = true)
    }

    private fun launchCloudScannerSync(force: Boolean) {
        lastCloudSyncAttemptMs = System.currentTimeMillis()
        viewModelScope.launch {
            _isCloudScannerLoading.value = true
            syncFcmToken()
            cloudScannerRepo.triggerCloudScan(force = force)
            val result = cloudScannerRepo.fetchAllCloudState(
                syncMissedSignals = true,
                recordSyncedAlerts = true
            )
            _latestCloudCycle.value = result.latestCycle
            _cloudSymbols.value = result.symbols
            if (result.signals.isNotEmpty() || result.errorMessage == null) {
                _cloudSignals.value = result.signals
                val signalSymbols = result.signals.map { it.symbol }.distinct()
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
                _unreadAlertCount.update { it + result.newlySyncedSignals.size }
            }
            _cloudScannerError.value = result.errorMessage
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
                    config = cfg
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
                    runCatching { repository.analyzeSymbol(sym, tf, latestConfig) }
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

        val discoveredReversals = buildMap<String, TrendReversalAnalysis> {
            combinedAnalyses.forEach { analysis ->
                val rev = analysis.highAccuracy?.institutionalAnalysis?.trendReversal
                if (rev != null) {
                    put(analysis.symbol.trim().uppercase(), rev)
                }
            }
        }
        if (discoveredReversals.isNotEmpty()) {
            _reversalBySymbol.update { prev -> prev + discoveredReversals }
        }

        // Auto-trading execution for confirmed high-accuracy signals
        if (latestConfig.autoTradingEnabled) {
            val activeTrackedSymbols = _trackedTrades.value
                .filter { it.lifecycleState.isLiveTrackable && !it.isPaused }
                .map { it.originalSignal.symbol.trim().uppercase() }
                .toSet()

            combinedAnalyses.forEach { analysis ->
                val ha = analysis.highAccuracy
                if (ha != null && (ha.decision == HighAccuracyDecision.CONFIRMED_LONG || ha.decision == HighAccuracyDecision.CONFIRMED_SHORT)) {
                    val sym = analysis.symbol.trim().uppercase()
                    if (sym !in activeTrackedSymbols) {
                        val contract = _allPerpContracts.value.firstOrNull { it.symbol == analysis.symbol }
                        val draft = TradeTrackingEngine.createDraftFromHighAccuracy(
                            eval = ha,
                            contractInfo = contract,
                            config = latestConfig,
                            currentMarkPrice = analysis.ticker.markPrice,
                            currentLastPrice = analysis.ticker.lastPrice
                        )
                        if (draft != null) {
                            val outcome = TradeTrackingEngine.confirmEntry(
                                draft = draft,
                                entryMethod = TradeEntryMethod.METHOD_A_AUTO_FILLED,
                                actualEntryPrice = analysis.ticker.lastPrice,
                                quantity = draft.initialQuantity,
                                leverage = latestConfig.leverage,
                                stopLoss = draft.stopLoss,
                                tp1 = draft.tp1,
                                tp2 = draft.tp2,
                                tp3 = draft.tp3,
                                prefs = _tradeNotifPrefs.value
                            )
                            if (outcome.rejectedReason == null) {
                                var nextSnapshot = _trackedTrades.value
                                tradeMutationMutex.withLock {
                                    tradesStore.updateTrades { stored ->
                                        val next = listOf(outcome.updatedTrade) + stored
                                        nextSnapshot = next
                                        next
                                    }
                                }
                                _trackedTrades.value = nextSnapshot
                                syncStreamSubscriptions(nextSnapshot)
                                dispatchTradeNotifications(outcome.notifications)
                                FuturesMonitorService.startSafely(appContext)

                                if (latestConfig.autoTradingEnabled && latestConfig.exchangeApiKey.isNotBlank() && latestConfig.exchangeApiSecret.isNotBlank()) {
                                    val isLong = ha.decision == HighAccuracyDecision.CONFIRMED_LONG
                                    val symbol = analysis.symbol
                                    val qty = draft.initialQuantity.toString()
                                    val lev = latestConfig.leverage
                                    val sl = draft.stopLoss
                                    val tp = draft.tp1
                                    val env = com.example.data.BybitEnvironment.fromExchangeType(latestConfig.exchangeType)
                                    viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                        val client = BybitTradingApiClient(latestConfig.exchangeApiKey, latestConfig.exchangeApiSecret, env)
                                        client.executeOrder(symbol, isLong, qty, lev, sl, tp)
                                            .onSuccess { msg -> Log.i("AutoTrading", "Bybit Order Success: $msg") }
                                            .onFailure { err -> Log.e("AutoTrading", "Bybit Order Failed: ${err.message}", err) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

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
                _unreadAlertCount.update { it + outcome.triggered.size }
            }
        }

        evaluateTradeReversalWarnings(discoveredReversals)
    }

    private suspend fun evaluateTradeReversalWarnings(
        reversalUpdates: Map<String, TrendReversalAnalysis>
    ) {
        if (reversalUpdates.isEmpty()) return
        val hasCandidate = _trackedTrades.value.any { trade ->
            trade.lifecycleState.isLiveTrackable &&
                !trade.isPaused &&
                trade.originalSignal.symbol.trim().uppercase() in reversalUpdates
        }
        if (!hasCandidate) return

        val emitted = mutableListOf<TradeNotificationEvent>()
        var latestSnapshot = _trackedTrades.value
        tradeMutationMutex.withLock {
            val prefs = _tradeNotifPrefs.value
            val now = System.currentTimeMillis()
            tradesStore.updateTrades { stored ->
                val next = stored.map { trade ->
                    if (!trade.lifecycleState.isLiveTrackable || trade.isPaused) {
                        trade
                    } else {
                        val rev = reversalUpdates[trade.originalSignal.symbol.trim().uppercase()]
                        val outcome = TradeTrackingEngine.evaluateReversalWarning(trade, rev, prefs, now)
                        emitted += outcome.notifications
                        outcome.updatedTrade
                    }
                }
                latestSnapshot = next
                next
            }
        }
        _trackedTrades.value = latestSnapshot
        dispatchTradeNotifications(emitted)
    }

    fun sendLiveTestNotification() {
        viewModelScope.launch {
            val notificationsAllowed = SignalNotificationHelper.areNotificationsAllowed(appContext)
            val cfg = _config.value
            val currentSuccess = (_chartState.value as? ChartUiState.Success)?.analysis
            val analysis = currentSuccess ?: runCatching {
                repository.analyzeSymbol(cfg.selectedSymbol, cfg.timeframe, cfg)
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
                    title = "$dirLabel • ${analysis.symbol} (${analysis.timeframe.label}) • ${analysis.confidencePct}%",
                    message = "Live signal check at ${formatPrice(analysis.ticker.lastPrice)} — ${analysis.factors.firstOrNull()?.title ?: analysis.marketRegime}",
                    directionName = effectiveDirection.name,
                    triggerPrice = plan?.entryPrice ?: analysis.candles.lastOrNull()?.close ?: analysis.ticker.lastPrice,
                    stopLoss = plan?.stopLoss ?: 0.0,
                    takeProfit1 = plan?.takeProfit1 ?: 0.0,
                    confidencePct = analysis.confidencePct,
                    triggeredAtMillis = System.currentTimeMillis()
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
                    triggeredAtMillis = System.currentTimeMillis()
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
                val hasActiveTrades = _trackedTrades.value.any { it.lifecycleState.isLiveTrackable && !it.isPaused }
                FuturesMonitorService.stopSafely(appContext, signalScanOnly = hasActiveTrades)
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
                val analysis = repository.analyzeSymbol(cleanSymbol, timeframe, _config.value)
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

    // --- C. BOTH METHODS Trade Tracking Actions ---

    fun openTradeDraftFromHighAccuracy(
        eval: HighAccuracyEvaluation,
        currentMarkPrice: Double? = null,
        currentLastPrice: Double? = null
    ) {
        val contract = _allPerpContracts.value.firstOrNull { it.symbol == eval.symbol }
        val draft = TradeTrackingEngine.createDraftFromHighAccuracy(
            eval = eval,
            contractInfo = contract,
            config = _config.value,
            currentMarkPrice = currentMarkPrice,
            currentLastPrice = currentLastPrice
        )
        _pendingTradeDraft.value = draft
    }

    fun openTradeDraftFromStandard(analysis: ChartAnalysis) {
        val contract = _allPerpContracts.value.firstOrNull { it.symbol == analysis.symbol }
        val draft = TradeTrackingEngine.createDraftFromStandard(
            analysis = analysis,
            contractInfo = contract,
            config = _config.value
        )
        _pendingTradeDraft.value = draft
    }

    fun dismissTradeDraft() {
        _pendingTradeDraft.value = null
    }

    fun confirmTradeDraft(
        entryMethod: TradeEntryMethod,
        actualEntryPrice: Double,
        quantity: Double,
        leverage: Int,
        stopLoss: Double,
        tp1: Double,
        tp2: Double,
        tp3: Double,
        onError: (String) -> Unit = {},
        onSuccess: () -> Unit = {}
    ) {
        val draft = _pendingTradeDraft.value ?: return
        val outcome = TradeTrackingEngine.confirmEntry(
            draft = draft,
            entryMethod = entryMethod,
            actualEntryPrice = actualEntryPrice,
            quantity = quantity,
            leverage = leverage,
            stopLoss = stopLoss,
            tp1 = tp1,
            tp2 = tp2,
            tp3 = tp3,
            prefs = _tradeNotifPrefs.value
        )
        if (outcome.rejectedReason != null) {
            onError(outcome.rejectedReason)
            return
        }
        _pendingTradeDraft.value = null
        viewModelScope.launch {
            var nextSnapshot = _trackedTrades.value
            tradeMutationMutex.withLock {
                tradesStore.updateTrades { stored ->
                    val next = listOf(outcome.updatedTrade) + stored
                    nextSnapshot = next
                    next
                }
            }
            _trackedTrades.value = nextSnapshot
            syncStreamSubscriptions(nextSnapshot)
            dispatchTradeNotifications(outcome.notifications)
            // Always start foreground WebSocket monitor so live trade tracking survives background/kill
            FuturesMonitorService.startSafely(appContext)
            onSuccess()
        }
    }

    fun openTradeDetails(tradeId: String) {
        _selectedTradeDetailId.value = tradeId
    }

    fun dismissTradeDetails() {
        _selectedTradeDetailId.value = null
    }

    fun confirmPartialExit(
        tradeId: String,
        exitedQty: Double,
        exitPrice: Double,
        priceSource: TradePriceSource,
        milestoneLabel: String,
        onError: (String) -> Unit = {}
    ) {
        viewModelScope.launch {
            var nextSnapshot = _trackedTrades.value
            var rejectedError: String? = null
            var emittedNotifications: List<TradeNotificationEvent> = emptyList()
            val prefs = tradesStore.getNotificationPreferencesSnapshot()
            tradeMutationMutex.withLock {
                tradesStore.updateTrades { stored ->
                    val target = stored.firstOrNull { it.tradeId == tradeId } ?: return@updateTrades stored
                    val outcome = TradeTrackingEngine.confirmPartialExit(
                        trade = target,
                        exitedQty = exitedQty,
                        exitPrice = exitPrice,
                        priceSource = priceSource,
                        milestoneLabel = milestoneLabel,
                        prefs = prefs,
                        emitBookedNotification = true
                    )
                    if (outcome.rejectedReason != null) {
                        rejectedError = outcome.rejectedReason
                        return@updateTrades stored
                    }
                    emittedNotifications = outcome.notifications
                    val next = stored.map { if (it.tradeId == tradeId) outcome.updatedTrade else it }
                    nextSnapshot = next
                    next
                }
            }
            if (rejectedError != null) {
                onError(rejectedError!!)
                return@launch
            }
            _trackedTrades.value = nextSnapshot
            syncStreamSubscriptions(nextSnapshot)
            dispatchTradeNotifications(emittedNotifications)
            ensureBackgroundMonitorSynced(nextSnapshot)
        }
    }

    fun editTrackedTradeLevels(
        tradeId: String,
        stopLoss: Double,
        tp1: Double,
        tp2: Double,
        tp3: Double,
        onError: (String) -> Unit = {},
        onSuccess: () -> Unit = {}
    ) {
        viewModelScope.launch {
            var nextSnapshot = _trackedTrades.value
            var rejectedError: String? = null
            var updated = false
            tradeMutationMutex.withLock {
                tradesStore.updateTrades { stored ->
                    val target = stored.firstOrNull { it.tradeId == tradeId } ?: return@updateTrades stored
                    val outcome = TradeTrackingEngine.editLevels(target, stopLoss, tp1, tp2, tp3)
                    if (outcome.rejectedReason != null) {
                        rejectedError = outcome.rejectedReason
                        return@updateTrades stored
                    }
                    val next = stored.map { if (it.tradeId == tradeId) outcome.updatedTrade else it }
                    nextSnapshot = next
                    updated = true
                    next
                }
            }
            if (rejectedError != null) {
                onError(rejectedError!!)
                return@launch
            }
            if (updated) {
                _trackedTrades.value = nextSnapshot
                onSuccess()
            }
        }
    }

    fun togglePauseTrackedTrade(tradeId: String) {
        viewModelScope.launch {
            var nextSnapshot = _trackedTrades.value
            tradeMutationMutex.withLock {
                tradesStore.updateTrades { stored ->
                    val next = stored.map { trade ->
                        if (trade.tradeId != tradeId) trade
                        else if (trade.isPaused) TradeTrackingEngine.resumeTracking(trade)
                        else TradeTrackingEngine.pauseTracking(trade)
                    }
                    nextSnapshot = next
                    next
                }
            }
            _trackedTrades.value = nextSnapshot
            syncStreamSubscriptions(nextSnapshot)
            ensureBackgroundMonitorSynced(nextSnapshot)
        }
    }

    fun closeTrackedTradeManually(tradeId: String, closePrice: Double? = null) {
        viewModelScope.launch {
            var nextSnapshot = _trackedTrades.value
            var emittedNotifications: List<TradeNotificationEvent> = emptyList()
            val prefs = tradesStore.getNotificationPreferencesSnapshot()
            tradeMutationMutex.withLock {
                tradesStore.updateTrades { stored ->
                    val next = stored.map { trade ->
                        if (trade.tradeId == tradeId) {
                            val outcome = TradeTrackingEngine.closeManuallyWithOutcome(
                                trade = trade,
                                closePrice = closePrice,
                                exitReason = "Manual Close",
                                isExchangeVerified = false,
                                prefs = prefs
                            )
                            emittedNotifications = outcome.notifications
                            outcome.updatedTrade
                        } else {
                            trade
                        }
                    }
                    nextSnapshot = next
                    next
                }
            }
            _trackedTrades.value = nextSnapshot
            syncStreamSubscriptions(nextSnapshot)
            dispatchTradeNotifications(emittedNotifications)
            ensureBackgroundMonitorSynced(nextSnapshot)
        }
    }

    fun deleteTrackedTrade(tradeId: String) {
        viewModelScope.launch {
            if (_selectedTradeDetailId.value == tradeId) {
                _selectedTradeDetailId.value = null
            }
            var nextSnapshot = _trackedTrades.value
            tradeMutationMutex.withLock {
                tradesStore.updateTrades { stored ->
                    val next = stored.filterNot { it.tradeId == tradeId }
                    nextSnapshot = next
                    next
                }
            }
            _trackedTrades.value = nextSnapshot
            syncStreamSubscriptions(nextSnapshot)
            ensureBackgroundMonitorSynced(nextSnapshot)
        }
    }

    fun updateTradeNotificationPreferences(
        transform: (TradeNotificationPreferences) -> TradeNotificationPreferences
    ) {
        viewModelScope.launch {
            tradesStore.updateNotificationPreferences(transform)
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
                        outboxEventType = eventType
                    )
                    _cloudSignals.update { current ->
                        if (current.any { it.signalId == cleanSignalId }) current
                        else listOf(synthesized) + current
                    }
                    viewModelScope.launch {
                        prefsStore.mergeAndSaveCloudSignalsCache(listOf(synthesized))
                    }
                }
                launchCloudScannerSync(force = false)
            }
        }
        if (cleanTradeId != null) {
            _selectedTradeDetailId.value = cleanTradeId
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
            val env = com.example.data.BybitEnvironment.fromExchangeType(cfg.exchangeType)

            if (cleanKey.isBlank() || cleanSecret.isBlank()) {
                _bybitTestStatus.value = false to "Error: API Key and API Secret are required to test connection."
                return@launch
            }
            _isTestingBybit.value = true
            _bybitTestStatus.value = null

            val client = BybitTradingApiClient(cleanKey, cleanSecret, env)
            val res = client.testConnection(cfg.leverage)
            res.onSuccess { report ->
                _bybitTestStatus.value = report.isSuccess to report.diagnosticSummary
            }.onFailure { err ->
                _bybitTestStatus.value = false to (err.message ?: "Connection diagnostic failed.")
            }
            _isTestingBybit.value = false
        }
    }

    fun placeBybitTestOrder() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val cfg = prefsStore.getConfigSnapshot()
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

    override fun onCleared() {
        connectivityObserver.stop()
        FuturesLiveCoordinator.detachUi(_trackedTrades.value)
        super.onCleared()
    }
}
