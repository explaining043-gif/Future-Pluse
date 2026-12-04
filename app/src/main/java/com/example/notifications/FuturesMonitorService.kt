package com.example.notifications

import android.app.ForegroundServiceStartNotAllowedException
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.analysis.TradeTrackingEngine
import com.example.data.BotPreferencesStore
import com.example.data.FuturesLiveCoordinator
import com.example.data.FuturesRepository
import com.example.data.TrackedTradesStore
import com.example.model.BotConfig
import com.example.model.ChartAnalysis
import com.example.model.MarketPriceTick
import com.example.model.SignalDirection
import com.example.model.TrackingConnectionStatus
import com.example.model.TradeDirection
import com.example.model.TradeNotificationEvent
import com.example.model.TriggeredAlertEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

class FuturesMonitorService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var prefsStore: BotPreferencesStore
    private lateinit var tradesStore: TrackedTradesStore
    private lateinit var repository: FuturesRepository
    private var monitorJob: Job? = null
    private var wsCollectorJob: Job? = null
    private val lastWsEvalBySymbol = ConcurrentHashMap<String, Long>()

    override fun onCreate() {
        super.onCreate()
        prefsStore = BotPreferencesStore(applicationContext)
        tradesStore = TrackedTradesStore(applicationContext)
        repository = FuturesRepository.obtainShared(
            streamClient = FuturesLiveCoordinator.streamClient,
            context = applicationContext
        )
        SignalNotificationHelper.ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                serviceScope.launch {
                    prefsStore.updateAlertPreferences { it.copy(backgroundMonitorActive = false) }
                }
                shutdownService()
                return START_NOT_STICKY
            }
            ACTION_STOP_SIGNAL_SCAN -> {
                serviceScope.launch {
                    val liveTrades = tradesStore.getTradesSnapshot()
                        .filter { it.lifecycleState.isLiveTrackable && !it.isPaused }
                    if (liveTrades.isEmpty()) {
                        shutdownService()
                    } else {
                        updateOngoingMonitorNotification(
                            liveTradesCount = liveTrades.size,
                            monitoredSymbolsCount = 0,
                            totalAlerts = 0,
                            signalMonitorEnabled = false
                        )
                    }
                }
                return START_STICKY
            }
        }

        val initialTrades = emptyList<com.example.model.TrackedTradeRecord>()
        val notification = SignalNotificationHelper.buildMonitorNotification(
            context = this,
            statusText = "Starting live Binance Futures WebSocket & trade tracker..."
        )
        val startedForeground = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    SignalNotificationHelper.MONITOR_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(SignalNotificationHelper.MONITOR_NOTIFICATION_ID, notification)
            }
            true
        }.getOrElse { err ->
            Log.w(TAG, "Unable to promote FuturesMonitorService to foreground", err)
            false
        }

        if (!startedForeground) {
            FuturesLiveCoordinator.setServiceRunning(false)
            stopSelf()
            return START_NOT_STICKY
        }

        FuturesLiveCoordinator.setServiceRunning(true, initialTrades)
        if (wsCollectorJob?.isActive != true) {
            startWebSocketTradeCollector()
        }
        if (monitorJob?.isActive != true) {
            startMonitoringLoop()
        }
        return START_STICKY
    }

    private fun startWebSocketTradeCollector() {
        wsCollectorJob = serviceScope.launch {
            FuturesLiveCoordinator.streamClient.ticks.collect { tick ->
                val symbolKey = tick.symbol.trim().uppercase()
                val now = System.currentTimeMillis()
                val lastEval = lastWsEvalBySymbol[symbolKey] ?: 0L
                if (now - lastEval < WS_TICK_THROTTLE_MS) return@collect
                lastWsEvalBySymbol[symbolKey] = now

                val config = runCatching { prefsStore.configFlow.first() }.getOrElse { BotConfig() }
                val tradePrefs = tradesStore.getNotificationPreferencesSnapshot()
                val (updatedTrades, emitted) = FuturesLiveCoordinator.evaluateTickAtomically(
                    tick = tick,
                    tradesStore = tradesStore,
                    prefs = tradePrefs,
                    config = config,
                    repository = repository,
                    nowMillis = now
                )
                if (emitted.isNotEmpty()) {
                    emitTradeAlerts(emitted)
                    val activeCount = updatedTrades.count { it.lifecycleState.isLiveTrackable && !it.isPaused }
                    val alertPrefs = runCatching { prefsStore.alertPreferencesFlow.first() }.getOrNull()
                    updateOngoingMonitorNotification(
                        liveTradesCount = activeCount,
                        monitoredSymbolsCount = if (alertPrefs?.backgroundMonitorActive == true) config.watchlist.size else 0,
                        totalAlerts = emitted.size,
                        signalMonitorEnabled = alertPrefs?.backgroundMonitorActive == true
                    )
                }
            }
        }
    }

    private fun startMonitoringLoop() {
        monitorJob = serviceScope.launch {
            repository.ensureStabilityRestored()
            while (isActive) {
                val config = prefsStore.configFlow.first()
                val alertPrefs = prefsStore.alertPreferencesFlow.first()
                val currentTrades = tradesStore.getTradesSnapshot()
                val activeLiveTrades = currentTrades.filter { it.lifecycleState.isLiveTrackable && !it.isPaused }
                val activeLiveTradesCount = activeLiveTrades.size

                if (!alertPrefs.backgroundMonitorActive && activeLiveTradesCount == 0) {
                    shutdownService()
                    break
                }

                FuturesLiveCoordinator.setServiceRunning(true, currentTrades)
                FuturesLiveCoordinator.syncTradeSubscriptions(currentTrades)
                FuturesLiveCoordinator.streamClient.ensureConnectedIfSubscribed()

                try {
                    var totalAlerts = 0
                    val monitoredSymbols = config.watchlist.distinct()
                    var latestAnalysesBySymbol: Map<String, ChartAnalysis> = emptyMap()

                    if (alertPrefs.backgroundMonitorActive) {
                        val rules = prefsStore.alertRulesFlow.first()
                        val enabledRules = rules.filter { it.enabled }
                        val primaryAnalyses = repository.scanWatchlist(
                            symbols = monitoredSymbols,
                            timeframe = config.timeframe,
                            config = config
                        )
                        val existingKeys = primaryAnalyses.map { "${it.symbol}_${it.timeframe.code}" }.toHashSet()
                        val fetchErrors = mutableListOf<String>()
                        val extraRuleAnalyses = enabledRules
                            .map { it.symbol.trim().uppercase() to it.timeframe }
                            .distinct()
                            .filter { (sym, tf) -> "${sym}_${tf.code}" !in existingKeys }
                            .mapNotNull { (sym, tf) ->
                                runCatching { repository.analyzeSymbol(sym, tf, config) }
                                    .onFailure { err ->
                                        fetchErrors += "$sym (${tf.code}) fetch failed: ${err.message ?: "network error"}"
                                    }
                                    .getOrNull()
                            }
                        val analyses = (primaryAnalyses + extraRuleAnalyses)
                            .distinctBy { "${it.symbol}_${it.timeframe.code}" }
                        latestAnalysesBySymbol = analyses.associateBy { it.symbol.trim().uppercase() }

                        val cooldowns = prefsStore.cooldownsFlow.first()
                        val outcome = SignalAlertEngine.evaluateAnalysesDetailed(
                            analyses = analyses,
                            rules = rules,
                            alertPrefs = alertPrefs,
                            botConfig = config,
                            lastFiredMap = cooldowns,
                            nowMillis = repository.exchangeNowMillis()
                        )
                        (fetchErrors + outcome.missingDataReports.map { it.reason }).forEach { msg ->
                            Log.w(TAG, "Alert rule diagnostic: $msg")
                        }
                        val triggered = outcome.triggered
                        val updatedCooldowns = outcome.updatedCooldowns

                        if (triggered.isNotEmpty()) {
                            triggered.forEach { event ->
                                SignalNotificationHelper.prefetchCoinIcon(applicationContext, event.symbol)
                                SignalNotificationHelper.postSignalAlert(applicationContext, event)
                            }
                            prefsStore.appendTriggeredAlerts(triggered)
                            totalAlerts += triggered.size
                        }
                        if (updatedCooldowns != cooldowns) {
                            prefsStore.saveCooldowns(updatedCooldowns)
                        }
                    }

                    // REST fallback + reversal evaluation for active tracked trades
                    if (activeLiveTradesCount > 0) {
                        val now = System.currentTimeMillis()
                        val wsState = FuturesLiveCoordinator.streamClient.connectionState.value
                        val needsRestFallback = wsState != TrackingConnectionStatus.CONNECTED_WS ||
                            activeLiveTrades.any { (now - (it.lastMarketUpdateMillis ?: 0L)) > 12_000L }

                        val bulkTickers = if (needsRestFallback) {
                            repository.fetchBulkTickersForTracking()
                        } else {
                            emptyMap()
                        }

                        if (needsRestFallback || latestAnalysesBySymbol.isNotEmpty()) {
                            val tradePrefs = tradesStore.getNotificationPreferencesSnapshot()
                            val emittedNotifications = mutableListOf<TradeNotificationEvent>()
                            var updatedSnapshot = currentTrades

                            FuturesLiveCoordinator.tradeMutationMutex.withLock {
                                tradesStore.updateTrades { stored ->
                                    val next = stored.map { trade ->
                                        if (!trade.lifecycleState.isLiveTrackable || trade.isPaused) {
                                            trade
                                        } else {
                                            val symbolKey = trade.originalSignal.symbol.trim().uppercase()
                                            val riskInputs = repository.getCachedRiskInputs(symbolKey)
                                            val isLong = trade.originalSignal.direction == TradeDirection.LONG

                                            val priceEvaluated = if (needsRestFallback) {
                                                val snap = bulkTickers[trade.originalSignal.symbol]
                                                val outcome = if (snap != null && (snap.lastPrice > 0.0 || (snap.markPrice ?: 0.0) > 0.0)) {
                                                    val tick = MarketPriceTick(
                                                        symbol = trade.originalSignal.symbol,
                                                        lastPrice = snap.lastPrice.takeIf { it > 0.0 },
                                                        markPrice = snap.markPrice?.takeIf { it > 0.0 },
                                                        timestampMillis = now,
                                                        source = TrackingConnectionStatus.CONNECTED_REST_FALLBACK
                                                    )
                                                    TradeTrackingEngine.evaluatePriceUpdate(
                                                        trade = trade,
                                                        tick = tick,
                                                        prefs = tradePrefs,
                                                        nowMillis = now,
                                                        config = config,
                                                        atr = riskInputs?.atr14,
                                                        swingAnchor = if (isLong) riskInputs?.swingAnchorLong else riskInputs?.swingAnchorShort,
                                                        structuralObstacle = if (isLong) riskInputs?.structuralObstacleLong else riskInputs?.structuralObstacleShort
                                                    )
                                                } else if ((now - (trade.lastMarketUpdateMillis ?: 0L)) > 45_000L) {
                                                    TradeTrackingEngine.handleConnectionTransition(
                                                        trade = trade,
                                                        isConnected = false,
                                                        nextStatus = TrackingConnectionStatus.DISCONNECTED,
                                                        prefs = tradePrefs,
                                                        reason = "Background ticker feed unavailable for ${trade.originalSignal.symbol}.",
                                                        nowMillis = now
                                                    )
                                                } else {
                                                    null
                                                }
                                                if (outcome != null) {
                                                    emittedNotifications += outcome.notifications
                                                    outcome.updatedTrade
                                                } else {
                                                    trade
                                                }
                                            } else {
                                                trade
                                            }

                                            val rev = latestAnalysesBySymbol[symbolKey]?.highAccuracy?.institutionalAnalysis?.trendReversal
                                            if (rev != null) {
                                                val revOutcome = TradeTrackingEngine.evaluateReversalWarning(
                                                    trade = priceEvaluated,
                                                    reversal = rev,
                                                    prefs = tradePrefs,
                                                    nowMillis = now
                                                )
                                                emittedNotifications += revOutcome.notifications
                                                revOutcome.updatedTrade
                                            } else {
                                                priceEvaluated
                                            }
                                        }
                                    }
                                    updatedSnapshot = next
                                    next
                                }
                            }
                            FuturesLiveCoordinator.syncTradeSubscriptions(updatedSnapshot)
                            if (emittedNotifications.isNotEmpty()) {
                                emitTradeAlerts(emittedNotifications)
                                totalAlerts += emittedNotifications.size
                            }
                        }
                    }

                    updateOngoingMonitorNotification(
                        liveTradesCount = activeLiveTradesCount,
                        monitoredSymbolsCount = monitoredSymbols.size,
                        totalAlerts = totalAlerts,
                        signalMonitorEnabled = alertPrefs.backgroundMonitorActive
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val diag = repository.diagnostics.value
                    Log.w(
                        TAG,
                        "Background monitor cycle failed (source=${diag.activeOrigin.label}, status=${diag.lastHttpStatusCode}, err=${diag.lastErrorMessage})",
                        e
                    )
                }

                val delayMs = if (alertPrefs.backgroundMonitorActive) {
                    config.scanIntervalSeconds.coerceAtLeast(15) * 1000L
                } else {
                    15_000L
                }
                delay(delayMs)
            }
        }
    }

    private suspend fun emitTradeAlerts(events: List<TradeNotificationEvent>) {
        if (events.isEmpty()) return
        val alertEvents = events.map { notif ->
            SignalNotificationHelper.prefetchCoinIcon(applicationContext, notif.symbol)
            SignalNotificationHelper.postTradeAlert(applicationContext, notif)
            val mappedDir = when (SignalNotificationHelper.resolveToneForTradeEvent(notif)) {
                SignalNotificationHelper.NotificationTone.BULLISH -> SignalDirection.LONG
                SignalNotificationHelper.NotificationTone.BEARISH -> SignalDirection.SHORT
                SignalNotificationHelper.NotificationTone.NEUTRAL -> SignalDirection.NEUTRAL
            }
            TriggeredAlertEvent(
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
        }
        prefsStore.appendTriggeredAlerts(alertEvents)
    }

    private fun updateOngoingMonitorNotification(
        liveTradesCount: Int,
        monitoredSymbolsCount: Int,
        totalAlerts: Int,
        signalMonitorEnabled: Boolean
    ) {
        val wsLabel = FuturesLiveCoordinator.streamClient.connectionState.value.label
        val statusText = buildString {
            append("$wsLabel • $liveTradesCount live trade")
            if (liveTradesCount != 1) append("s")
            if (signalMonitorEnabled && monitoredSymbolsCount > 0) {
                append(" • $monitoredSymbolsCount perps")
            }
            if (totalAlerts > 0) {
                append(" • $totalAlerts alert")
                if (totalAlerts != 1) append("s")
            }
        }
        runCatching {
            val notifManager = getSystemService(NotificationManager::class.java)
            val updatedNotif = SignalNotificationHelper.buildMonitorNotification(
                context = applicationContext,
                statusText = statusText
            )
            notifManager?.notify(SignalNotificationHelper.MONITOR_NOTIFICATION_ID, updatedNotif)
        }.onFailure { err ->
            Log.w(TAG, "Unable to update ongoing monitor notification", err)
        }
    }

    private fun shutdownService() {
        FuturesLiveCoordinator.setServiceRunning(false)
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        FuturesLiveCoordinator.setServiceRunning(false)
        wsCollectorJob?.cancel()
        monitorJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "FuturesMonitorService"
        private const val WS_TICK_THROTTLE_MS = 750L
        const val ACTION_STOP = "com.example.action.STOP_MONITOR"
        const val ACTION_STOP_SIGNAL_SCAN = "com.example.action.STOP_SIGNAL_SCAN"

        fun startSafely(context: Context): Boolean {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, FuturesMonitorService::class.java)
            return try {
                ContextCompat.startForegroundService(appCtx, intent)
                true
            } catch (e: Exception) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                    Log.w(TAG, "Foreground service start disallowed from background state", e)
                } else {
                    Log.w(TAG, "Unable to start FuturesMonitorService", e)
                }
                false
            }
        }

        fun stopSafely(context: Context, signalScanOnly: Boolean = false) {
            val appCtx = context.applicationContext
            val stopIntent = Intent(appCtx, FuturesMonitorService::class.java).apply {
                action = if (signalScanOnly) ACTION_STOP_SIGNAL_SCAN else ACTION_STOP
            }
            runCatching {
                appCtx.startService(stopIntent)
            }.onFailure { err ->
                Log.d(TAG, "Monitor service stop skipped (likely not running): ${err.message}")
            }
        }
    }
}
