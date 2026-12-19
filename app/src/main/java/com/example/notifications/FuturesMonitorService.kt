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
import com.example.data.BotPreferencesStore
import com.example.data.FuturesLiveCoordinator
import com.example.data.FuturesRepository
import com.example.data.ProfitGuidanceStore
import com.example.model.BotConfig
import com.example.model.MarketPriceTick
import com.example.model.MonitoredPositionState
import com.example.model.TrackingConnectionStatus
import com.example.profitmanagement.TradeGuidanceNotificationManager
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
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

class FuturesMonitorService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var prefsStore: BotPreferencesStore
    private lateinit var profitGuidanceStore: ProfitGuidanceStore
    private lateinit var repository: FuturesRepository
    private var monitorJob: Job? = null
    private var wsCollectorJob: Job? = null
    private val lastWsEvalBySymbol = ConcurrentHashMap<String, Long>()

    override fun onCreate() {
        super.onCreate()
        prefsStore = BotPreferencesStore(applicationContext)
        profitGuidanceStore = ProfitGuidanceStore(applicationContext)
        repository = FuturesRepository.obtainShared(
            streamClient = FuturesLiveCoordinator.streamClient,
            context = applicationContext
        )
        SignalNotificationHelper.ensureChannels(this)
        TradeGuidanceNotificationManager.ensureChannel(this)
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
                    val livePositions = liveActivePositions(profitGuidanceStore.getSnapshot().activePositions)
                    if (livePositions.isEmpty()) {
                        shutdownService()
                    } else {
                        updateOngoingMonitorNotification(
                            livePositionsCount = livePositions.size,
                            monitoredSymbolsCount = 0,
                            totalAlerts = 0,
                            signalMonitorEnabled = false
                        )
                    }
                }
                return START_STICKY
            }
        }

        val notification = SignalNotificationHelper.buildMonitorNotification(
            context = this,
            statusText = "Starting live Binance Futures WebSocket & AI position monitor..."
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

        FuturesLiveCoordinator.setServiceRunning(true)
        if (wsCollectorJob?.isActive != true) {
            startWebSocketPositionCollector()
        }
        if (monitorJob?.isActive != true) {
            startMonitoringLoop()
        }
        return START_STICKY
    }

    private fun startWebSocketPositionCollector() {
        wsCollectorJob = serviceScope.launch {
            FuturesLiveCoordinator.streamClient.ticks.collect { tick ->
                val symbolKey = tick.symbol.trim().uppercase(Locale.US)
                val now = System.currentTimeMillis()
                val lastEval = lastWsEvalBySymbol[symbolKey] ?: 0L
                if (now - lastEval < WS_TICK_THROTTLE_MS) return@collect
                lastWsEvalBySymbol[symbolKey] = now

                val config = runCatching { prefsStore.configFlow.first() }.getOrElse { BotConfig() }
                val output = FuturesLiveCoordinator.sharedGuidanceCoordinator.applyLivePriceTicks(
                    context = applicationContext,
                    store = profitGuidanceStore,
                    config = config,
                    ticksBySymbol = mapOf(symbolKey to tick),
                    nowMillis = now
                )
                if (output != null && output.newlyEmittedNotifications.isNotEmpty()) {
                    val activeCount = liveActivePositions(output.updatedSnapshot.activePositions).size
                    val alertPrefs = runCatching { prefsStore.alertPreferencesFlow.first() }.getOrNull()
                    updateOngoingMonitorNotification(
                        livePositionsCount = activeCount,
                        monitoredSymbolsCount = if (alertPrefs?.backgroundMonitorActive == true) config.watchlist.size else 0,
                        totalAlerts = output.newlyEmittedNotifications.size,
                        signalMonitorEnabled = alertPrefs?.backgroundMonitorActive == true
                    )
                }
            }
        }
    }

    private fun startMonitoringLoop() {
        monitorJob = serviceScope.launch {
            repository.ensureStabilityRestored()
            FuturesLiveCoordinator.sharedGuidanceCoordinator.ensureLegacyMigration(
                context = applicationContext,
                store = profitGuidanceStore,
                prefsStore = prefsStore
            )
            while (isActive) {
                val config = prefsStore.configFlow.first()
                val alertPrefs = prefsStore.alertPreferencesFlow.first()
                val snapshot = profitGuidanceStore.getSnapshot()
                val livePositions = liveActivePositions(snapshot.activePositions)
                val livePositionsCount = livePositions.size

                if (!alertPrefs.backgroundMonitorActive && livePositionsCount == 0) {
                    shutdownService()
                    break
                }

                FuturesLiveCoordinator.setServiceRunning(true, snapshot.activePositions)
                FuturesLiveCoordinator.syncPositionSubscriptions(snapshot.activePositions)
                FuturesLiveCoordinator.streamClient.ensureConnectedIfSubscribed()

                try {
                    var totalAlerts = 0
                    val monitoredSymbols = config.watchlist.distinct()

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
                            .map { it.symbol.trim().uppercase(Locale.US) to it.timeframe }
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

                    // Unified AI Position evaluation (Manual & Bybit-synced positions)
                    if (livePositionsCount > 0 || (config.exchangeApiKey.isNotBlank() && config.exchangeApiSecret.isNotBlank())) {
                        val now = System.currentTimeMillis()
                        val bulkTickers = if (livePositionsCount > 0) {
                            runCatching { repository.fetchBulkTickersForTracking() }.getOrDefault(emptyMap())
                        } else {
                            emptyMap()
                        }
                        val liveTicksBySymbol = buildMap<String, MarketPriceTick> {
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
                        val evalResult = FuturesLiveCoordinator.sharedGuidanceCoordinator.refreshAndEvaluate(
                            context = applicationContext,
                            store = profitGuidanceStore,
                            repository = repository,
                            config = config,
                            knownSignalRefs = emptyList(),
                            livePricesBySymbol = liveTicksBySymbol,
                            forceMarketRefresh = false,
                            nowMillis = now
                        )
                        FuturesLiveCoordinator.syncPositionSubscriptions(evalResult.updatedSnapshot.activePositions)
                        totalAlerts += evalResult.newlyEmittedNotifications.size
                    }

                    val refreshedLiveCount = liveActivePositions(profitGuidanceStore.getSnapshot().activePositions).size
                    updateOngoingMonitorNotification(
                        livePositionsCount = refreshedLiveCount,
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

    private fun liveActivePositions(positions: List<MonitoredPositionState>): List<MonitoredPositionState> =
        positions.filter { !it.isPaused && !it.lifecycleState.isTerminal && it.snapshot.size > 0.0 }

    private fun updateOngoingMonitorNotification(
        livePositionsCount: Int,
        monitoredSymbolsCount: Int,
        totalAlerts: Int,
        signalMonitorEnabled: Boolean
    ) {
        val wsLabel = FuturesLiveCoordinator.streamClient.connectionState.value.label
        val statusText = buildString {
            append("$wsLabel • $livePositionsCount live position")
            if (livePositionsCount != 1) append("s")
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
