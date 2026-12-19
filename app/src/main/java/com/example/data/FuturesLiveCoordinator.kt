package com.example.data

import com.example.model.MonitoredPositionState
import com.example.model.Timeframe
import com.example.profitmanagement.TradeGuidanceCoordinator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * Process-scoped coordinator shared between FuturesViewModel (UI) and FuturesMonitorService (background).
 * Ensures WebSocket connections, active monitored position subscriptions, and ProfitGuidanceStore mutations
 * share one mutex and never conflict or tear down background tracking when the Activity/ViewModel closes.
 */
object FuturesLiveCoordinator {

    val streamClient: BinanceFuturesStreamClient by lazy { BinanceFuturesStreamClient() }
    val sharedGuidanceCoordinator: TradeGuidanceCoordinator by lazy { TradeGuidanceCoordinator() }

    @Volatile
    private var uiAttached: Boolean = false

    @Volatile
    private var serviceRunning: Boolean = false

    private val _serviceActive = MutableStateFlow(false)
    val serviceActive: StateFlow<Boolean> = _serviceActive.asStateFlow()

    fun attachUi(
        chartSymbol: String,
        chartTimeframe: Timeframe,
        positions: List<MonitoredPositionState> = emptyList()
    ) {
        uiAttached = true
        syncPositionSubscriptions(positions)
        streamClient.setActiveChartStream(chartSymbol, chartTimeframe)
    }

    fun detachUi(positions: List<MonitoredPositionState> = emptyList()) {
        uiAttached = false
        val hasLivePositions = positions.any { !it.isPaused && !it.lifecycleState.isTerminal && it.snapshot.size > 0.0 }
        if (serviceRunning || hasLivePositions) {
            // Keep lightweight price/mark streams alive for background position monitoring,
            // while releasing high-bandwidth depth/aggTrade/kline streams.
            streamClient.clearChartStreamOnly()
            syncPositionSubscriptions(positions)
        } else {
            streamClient.disconnect()
        }
    }

    fun setServiceRunning(running: Boolean, positions: List<MonitoredPositionState> = emptyList()) {
        serviceRunning = running
        _serviceActive.value = running
        if (!running && !uiAttached) {
            streamClient.disconnect()
        } else if (running) {
            syncPositionSubscriptions(positions)
        }
    }

    fun syncPositionSubscriptions(positions: List<MonitoredPositionState>) {
        val symbols = positions
            .filter { !it.isPaused && !it.lifecycleState.isTerminal && it.snapshot.size > 0.0 }
            .map { it.symbol.trim().uppercase(Locale.US) }
            .filter { it.isNotBlank() }
            .toSet()
        streamClient.updateSubscriptions(symbols)
    }
}
