package com.example.notifications

import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.example.analysis.TradeTrackingEngine
import com.example.data.BotPreferencesStore
import com.example.data.FuturesRepository
import com.example.data.TrackedTradesStore
import com.example.model.ChartAnalysis
import com.example.model.MarketPriceTick
import com.example.model.SignalDirection
import com.example.model.TrackingConnectionStatus
import com.example.model.TradeDirection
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

class FuturesMonitorService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var prefsStore: BotPreferencesStore
    private lateinit var tradesStore: TrackedTradesStore
    private lateinit var repository: FuturesRepository
    private var monitorJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        prefsStore = BotPreferencesStore(applicationContext)
        tradesStore = TrackedTradesStore(applicationContext)
        repository = FuturesRepository.obtainShared(context = applicationContext)
        SignalNotificationHelper.ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            serviceScope.launch {
                prefsStore.updateAlertPreferences { it.copy(backgroundMonitorActive = false) }
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = SignalNotificationHelper.buildMonitorNotification(
            context = this,
            statusText = "Starting live Binance Futures monitor & trade tracker..."
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                SignalNotificationHelper.MONITOR_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(SignalNotificationHelper.MONITOR_NOTIFICATION_ID, notification)
        }

        if (monitorJob?.isActive != true) {
            startMonitoringLoop()
        }
        return START_STICKY
    }

    private fun startMonitoringLoop() {
        monitorJob = serviceScope.launch {
            repository.ensureStabilityRestored()
            while (isActive) {
                val config = prefsStore.configFlow.first()
                val alertPrefs = prefsStore.alertPreferencesFlow.first()
                val currentTrades = tradesStore.getTradesSnapshot()
                val activeLiveTradesCount = currentTrades.count { it.lifecycleState.isLiveTrackable && !it.isPaused }

                if (!alertPrefs.backgroundMonitorActive && activeLiveTradesCount == 0) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    break
                }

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
                                SignalNotificationHelper.postSignalAlert(applicationContext, event)
                            }
                            prefsStore.appendTriggeredAlerts(triggered)
                            totalAlerts += triggered.size
                        }
                        if (updatedCooldowns != cooldowns) {
                            prefsStore.saveCooldowns(updatedCooldowns)
                        }
                    }

                    // Evaluate active tracked trades via REST ticker batch
                    if (activeLiveTradesCount > 0) {
                        val botConfig = runCatching { prefsStore.configFlow.first() }.getOrNull() ?: com.example.model.BotConfig()
                        val tradePrefs = tradesStore.getNotificationPreferencesSnapshot()
                        val bulkTickers = repository.fetchBulkTickersForTracking()
                        val now = System.currentTimeMillis()
                        val tradeAlertEvents = mutableListOf<TriggeredAlertEvent>()

                        tradesStore.updateTrades { stored ->
                            stored.map { trade ->
                                if (!trade.lifecycleState.isLiveTrackable || trade.isPaused) {
                                    trade
                                } else {
                                    val snap = bulkTickers[trade.originalSignal.symbol]
                                    val outcome = if (snap != null && (snap.lastPrice > 0.0 || (snap.markPrice ?: 0.0) > 0.0)) {
                                        val tick = MarketPriceTick(
                                            symbol = trade.originalSignal.symbol,
                                            lastPrice = snap.lastPrice.takeIf { it > 0.0 },
                                            markPrice = snap.markPrice?.takeIf { it > 0.0 },
                                            timestampMillis = now,
                                            source = TrackingConnectionStatus.CONNECTED_REST_FALLBACK
                                        )
                                        TradeTrackingEngine.evaluatePriceUpdate(trade, tick, tradePrefs, now, config = botConfig)
                                    } else {
                                        TradeTrackingEngine.handleConnectionTransition(
                                            trade = trade,
                                            isConnected = false,
                                            nextStatus = TrackingConnectionStatus.DISCONNECTED,
                                            prefs = tradePrefs,
                                            reason = "Background ticker feed unavailable for ${trade.originalSignal.symbol}.",
                                            nowMillis = now
                                        )
                                    }
                                    val rev = latestAnalysesBySymbol[trade.originalSignal.symbol.trim().uppercase()]
                                        ?.highAccuracy?.institutionalAnalysis?.trendReversal
                                    val reversalOutcome = TradeTrackingEngine.evaluateReversalWarning(
                                        trade = outcome.updatedTrade,
                                        reversal = rev,
                                        prefs = tradePrefs,
                                        nowMillis = now
                                    )
                                    (outcome.notifications + reversalOutcome.notifications).forEach { notif ->
                                        SignalNotificationHelper.postTradeAlert(applicationContext, notif)
                                        totalAlerts += 1
                                        tradeAlertEvents += TriggeredAlertEvent(
                                            id = notif.id,
                                            symbol = notif.symbol,
                                            timeframeCode = notif.timeframeCode,
                                            title = notif.title,
                                            message = notif.message,
                                            directionName = if (notif.direction == TradeDirection.LONG) {
                                                SignalDirection.LONG.name
                                            } else {
                                                SignalDirection.SHORT.name
                                            },
                                            triggerPrice = notif.triggerPrice,
                                            stopLoss = notif.stopLoss,
                                            takeProfit1 = notif.tp1,
                                            confidencePct = 100,
                                            triggeredAtMillis = notif.timestampMillis
                                        )
                                    }
                                    reversalOutcome.updatedTrade
                                }
                            }
                        }
                        if (tradeAlertEvents.isNotEmpty()) {
                            prefsStore.appendTriggeredAlerts(tradeAlertEvents)
                        }
                    }

                    val notifManager = getSystemService(NotificationManager::class.java)
                    val updatedNotif = SignalNotificationHelper.buildMonitorNotification(
                        context = applicationContext,
                        statusText = "Tracking $activeLiveTradesCount active trades • ${monitoredSymbols.size} perps • $totalAlerts alerts"
                    )
                    notifManager?.notify(SignalNotificationHelper.MONITOR_NOTIFICATION_ID, updatedNotif)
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

                delay(config.scanIntervalSeconds.coerceAtLeast(15) * 1000L)
            }
        }
    }

    override fun onDestroy() {
        monitorJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "FuturesMonitorService"
        const val ACTION_STOP = "com.example.action.STOP_MONITOR"
    }
}
