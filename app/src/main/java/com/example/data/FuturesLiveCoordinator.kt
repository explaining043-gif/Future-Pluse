package com.example.data

import com.example.analysis.TradeTrackingEngine
import com.example.model.BotConfig
import com.example.model.MarketPriceTick
import com.example.model.Timeframe
import com.example.model.TrackedTradeRecord
import com.example.model.TradeDirection
import com.example.model.TradeNotificationEvent
import com.example.model.TradeNotificationPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Process-scoped coordinator shared between FuturesViewModel (UI) and FuturesMonitorService (background).
 * Ensures WebSocket connections, active trade subscriptions, and DataStore trade mutations never conflict
 * or tear down background tracking when the Activity/ViewModel closes.
 */
object FuturesLiveCoordinator {

    val streamClient: BinanceFuturesStreamClient by lazy { BinanceFuturesStreamClient() }
    val tradeMutationMutex: Mutex = Mutex()

    @Volatile
    private var uiAttached: Boolean = false

    @Volatile
    private var serviceRunning: Boolean = false

    private val _serviceActive = MutableStateFlow(false)
    val serviceActive: StateFlow<Boolean> = _serviceActive.asStateFlow()

    fun attachUi(
        chartSymbol: String,
        chartTimeframe: Timeframe,
        trades: List<TrackedTradeRecord>
    ) {
        uiAttached = true
        syncTradeSubscriptions(trades)
        streamClient.setActiveChartStream(chartSymbol, chartTimeframe)
    }

    fun detachUi(trades: List<TrackedTradeRecord>) {
        uiAttached = false
        val hasLiveTrades = trades.any { it.lifecycleState.isLiveTrackable && !it.isPaused }
        if (serviceRunning || hasLiveTrades) {
            // Keep lightweight price/mark streams alive for background trade tracking,
            // while releasing high-bandwidth depth/aggTrade/kline streams.
            streamClient.clearChartStreamOnly()
            syncTradeSubscriptions(trades)
        } else {
            streamClient.disconnect()
        }
    }

    fun setServiceRunning(running: Boolean, trades: List<TrackedTradeRecord> = emptyList()) {
        serviceRunning = running
        _serviceActive.value = running
        if (!running && !uiAttached) {
            streamClient.disconnect()
        } else if (running) {
            syncTradeSubscriptions(trades)
        }
    }

    fun syncTradeSubscriptions(trades: List<TrackedTradeRecord>) {
        val symbols = trades
            .filter { it.lifecycleState.isLiveTrackable && !it.isPaused }
            .map { it.originalSignal.symbol.trim().uppercase() }
            .filter { it.isNotBlank() }
            .toSet()
        streamClient.updateSubscriptions(symbols)
    }

    suspend fun evaluateTickAtomically(
        tick: MarketPriceTick,
        tradesStore: TrackedTradesStore,
        prefs: TradeNotificationPreferences,
        config: BotConfig,
        repository: FuturesRepository,
        nowMillis: Long = System.currentTimeMillis()
    ): Pair<List<TrackedTradeRecord>, List<TradeNotificationEvent>> = tradeMutationMutex.withLock {
        val emitted = mutableListOf<TradeNotificationEvent>()
        var updatedListSnapshot: List<TrackedTradeRecord> = emptyList()
        tradesStore.updateTrades { stored ->
            val next = stored.map { trade ->
                if (!trade.lifecycleState.isLiveTrackable ||
                    trade.isPaused ||
                    !trade.originalSignal.symbol.equals(tick.symbol, ignoreCase = true)
                ) {
                    trade
                } else {
                    val riskInputs = repository.getCachedRiskInputs(trade.originalSignal.symbol)
                    val isLong = trade.originalSignal.direction == TradeDirection.LONG
                    val outcome = TradeTrackingEngine.evaluatePriceUpdate(
                        trade = trade,
                        tick = tick,
                        prefs = prefs,
                        nowMillis = nowMillis,
                        config = config,
                        atr = riskInputs?.atr14,
                        swingAnchor = if (isLong) riskInputs?.swingAnchorLong else riskInputs?.swingAnchorShort,
                        structuralObstacle = if (isLong) riskInputs?.structuralObstacleLong else riskInputs?.structuralObstacleShort
                    )
                    emitted += outcome.notifications
                    outcome.updatedTrade
                }
            }
            updatedListSnapshot = next
            next
        }
        syncTradeSubscriptions(updatedListSnapshot)
        updatedListSnapshot to emitted
    }
}
