package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.CandlestickChart
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.analysis.TradeTrackingEngine
import com.example.model.ProfitGuidancePersistedSnapshot
import com.example.model.ReversalDirection
import com.example.model.ReversalRiskLevel
import com.example.model.Timeframe
import com.example.model.TrackedTradeRecord
import com.example.model.TrackingConnectionStatus
import com.example.model.TradeDirection
import com.example.model.TradeEntryMethod
import com.example.model.TradeLifecycleState
import com.example.model.TradeMetricsSnapshot
import com.example.model.TradeNotificationPreferences
import com.example.model.TrendReversalAnalysis
import com.example.ui.components.CoinLogo
import com.example.ui.components.ProfitManagementSection
import com.example.ui.components.V2Badge
import com.example.ui.components.V2RecessedTile
import com.example.ui.components.formatCompactUsd
import com.example.ui.components.formatPrice
import com.example.ui.components.formatSignedUsd
import com.example.ui.components.reversalRiskColor
import com.example.ui.components.splitPerpSymbol
import com.example.ui.theme.BearCrimson
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BullEmerald
import com.example.ui.theme.ButtonShape
import com.example.ui.theme.CardShape
import com.example.ui.theme.DeepNavyCanvas
import com.example.ui.theme.InfoCyan
import com.example.ui.theme.MonoCaption
import com.example.ui.theme.MonoMetric
import com.example.ui.theme.MonoPriceLarge
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.PillShape
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalSurface
import com.example.ui.theme.TerminalSurfaceHigh
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TileShape
import java.util.Locale

private enum class TradesFilter(val label: String) {
    ALL("All"),
    ACTIVE("Active"),
    PAUSED("Paused"),
    CLOSED("Closed")
}

private enum class TradesSort(val label: String) {
    LATEST("Latest"),
    PNL("PnL"),
    SYMBOL("Pair")
}

private data class TradeWithMetrics(
    val trade: TrackedTradeRecord,
    val metrics: TradeMetricsSnapshot
)

@Composable
fun TradesDashboardScreen(
    trackedTrades: List<TrackedTradeRecord>,
    streamConnectionStatus: TrackingConnectionStatus,
    backgroundServiceActive: Boolean,
    tradeNotifPrefs: TradeNotificationPreferences,
    reversalBySymbol: Map<String, TrendReversalAnalysis>,
    onOpenTradeDetails: (String) -> Unit,
    onTogglePauseTrackedTrade: (String) -> Unit,
    onCloseTrackedTradeManually: (String, Double?) -> Unit,
    onDeleteTrackedTrade: (String) -> Unit,
    onOpenSymbolChart: (String, Timeframe) -> Unit,
    onEnsureBackgroundTracking: () -> Unit,
    onGoToChart: () -> Unit,
    profitGuidanceSnapshot: ProfitGuidancePersistedSnapshot = ProfitGuidancePersistedSnapshot(),
    isProfitGuidanceRefreshing: Boolean = false,
    profitGuidanceError: String? = null,
    hasExchangeCredentials: Boolean = false,
    onRefreshProfitGuidance: () -> Unit = {},
    onToggleProfitGuidanceAlerts: () -> Unit = {},
    onOpenGuidanceSymbolChart: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var selectedFilter by rememberSaveable { mutableStateOf(TradesFilter.ALL) }
    var selectedSort by rememberSaveable { mutableStateOf(TradesSort.LATEST) }
    var searchQuery by rememberSaveable { mutableStateOf("") }

    val nowMillis = remember(trackedTrades) { System.currentTimeMillis() }
    val allEntries = remember(trackedTrades, tradeNotifPrefs.targetPriceSource, nowMillis) {
        trackedTrades.map { trade ->
            TradeWithMetrics(
                trade = trade,
                metrics = TradeTrackingEngine.calculateMetrics(
                    trade = trade,
                    nowMillis = nowMillis,
                    preferredSource = tradeNotifPrefs.targetPriceSource
                )
            )
        }
    }

    val activeCount = remember(allEntries) {
        allEntries.count { it.trade.lifecycleState.isLiveTrackable && !it.trade.isPaused }
    }
    val pausedCount = remember(allEntries) {
        allEntries.count { it.trade.lifecycleState.isLiveTrackable && it.trade.isPaused }
    }
    val closedEntries = remember(allEntries) {
        allEntries.filter { it.trade.lifecycleState.isTerminal }
    }

    val totalUnrealizedPnl = remember(allEntries) {
        allEntries
            .filter { !it.trade.lifecycleState.isTerminal }
            .sumOf { it.metrics.estimatedNetUnrealizedPnlUsd }
    }
    val totalRealizedPnl = remember(allEntries) {
        allEntries.sumOf { it.metrics.confirmedRealizedPnlUsd }
    }
    val totalActiveMargin = remember(allEntries) {
        allEntries
            .filter { it.trade.lifecycleState.isLiveTrackable }
            .sumOf { it.metrics.initialMarginUsd }
    }
    val winningClosedCount = remember(closedEntries) {
        closedEntries.count { it.metrics.confirmedRealizedPnlUsd > 0.0 }
    }

    val visibleEntries = remember(allEntries, selectedFilter, selectedSort, searchQuery) {
        val cleanQuery = searchQuery.trim().uppercase(Locale.US)
        val filtered = allEntries.filter { entry ->
            val t = entry.trade
            val passesFilter = when (selectedFilter) {
                TradesFilter.ALL -> true
                TradesFilter.ACTIVE -> t.lifecycleState.isLiveTrackable && !t.isPaused
                TradesFilter.PAUSED -> t.lifecycleState.isLiveTrackable && t.isPaused
                TradesFilter.CLOSED -> t.lifecycleState.isTerminal
            }
            val passesSearch = cleanQuery.isEmpty() ||
                t.originalSignal.symbol.uppercase(Locale.US).contains(cleanQuery)
            passesFilter && passesSearch
        }
        when (selectedSort) {
            TradesSort.LATEST -> filtered.sortedByDescending { it.trade.confirmedAtMillis ?: it.trade.createdAtMillis }
            TradesSort.PNL -> filtered.sortedByDescending { entry ->
                if (entry.trade.lifecycleState.isTerminal) {
                    entry.metrics.confirmedRealizedPnlUsd
                } else {
                    entry.metrics.estimatedNetUnrealizedPnlUsd + entry.metrics.confirmedRealizedPnlUsd
                }
            }
            TradesSort.SYMBOL -> filtered.sortedBy { it.trade.originalSignal.symbol }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .testTag("trades_dashboard_screen"),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 860.dp)
        ) {
            // Top Header Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Tracked Trades",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
                        color = TextPrimary
                    )
                    Text(
                        text = "$activeCount live • $pausedCount paused • ${closedEntries.size} closed",
                        style = MonoCaption,
                        color = TextSecondary
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val connColor = when (streamConnectionStatus) {
                        TrackingConnectionStatus.CONNECTED_WS -> BullEmerald
                        TrackingConnectionStatus.CONNECTED_REST_FALLBACK,
                        TrackingConnectionStatus.RECONNECTING -> BinanceGold
                        else -> BearCrimson
                    }
                    V2Badge(
                        text = streamConnectionStatus.label,
                        fgColor = connColor,
                        shape = PillShape,
                        modifier = Modifier.testTag("trades_stream_status_badge")
                    )

                    Surface(
                        color = if (backgroundServiceActive) BullEmerald.copy(alpha = 0.14f) else TerminalSurfaceHigh,
                        border = BorderStroke(
                            1.dp,
                            if (backgroundServiceActive) BullEmerald.copy(alpha = 0.45f) else TerminalBorder
                        ),
                        shape = PillShape,
                        modifier = Modifier
                            .clip(PillShape)
                            .clickable(enabled = activeCount > 0 && !backgroundServiceActive) {
                                onEnsureBackgroundTracking()
                            }
                            .testTag("trades_bg_service_badge")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = "Background Trade Monitor Status",
                                tint = if (backgroundServiceActive) BullEmerald else TextSecondary,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = if (backgroundServiceActive) "BG ACTIVE" else if (activeCount > 0) "START BG" else "BG IDLE",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 10.sp
                                ),
                                color = if (backgroundServiceActive) BullEmerald else TextSecondary
                            )
                        }
                    }
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("trades_lazy_list"),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Portfolio Summary KPI Hero
                item(key = "portfolio_summary") {
                    PortfolioSummaryCard(
                        totalUnrealizedPnl = totalUnrealizedPnl,
                        totalRealizedPnl = totalRealizedPnl,
                        totalActiveMargin = totalActiveMargin,
                        winningClosedCount = winningClosedCount,
                        totalClosedCount = closedEntries.size,
                        totalTradesCount = allEntries.size
                    )
                }

                // Isolated AI-Guided Profit Management (MODE A: Read-Only Exchange Positions)
                item(key = "ai_profit_management") {
                    ProfitManagementSection(
                        activePositions = profitGuidanceSnapshot.activePositions,
                        closedPositions = profitGuidanceSnapshot.closedPositions,
                        alertPreferences = profitGuidanceSnapshot.alertPreferences,
                        isRefreshing = isProfitGuidanceRefreshing,
                        lastSyncMillis = profitGuidanceSnapshot.lastExchangeSyncMillis,
                        errorMessage = profitGuidanceError,
                        hasExchangeCredentials = hasExchangeCredentials,
                        onRefreshClick = onRefreshProfitGuidance,
                        onToggleAlerts = onToggleProfitGuidanceAlerts,
                        onOpenSymbolChart = onOpenGuidanceSymbolChart
                    )
                }

                // Filter + Sort + Search Controls
                item(key = "filter_sort_controls") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            TradesFilter.entries.forEach { filter ->
                                val count = when (filter) {
                                    TradesFilter.ALL -> allEntries.size
                                    TradesFilter.ACTIVE -> activeCount
                                    TradesFilter.PAUSED -> pausedCount
                                    TradesFilter.CLOSED -> closedEntries.size
                                }
                                val selected = selectedFilter == filter
                                Surface(
                                    color = if (selected) BinanceGold.copy(alpha = 0.16f) else TerminalSurfaceHigh,
                                    border = BorderStroke(1.dp, if (selected) BinanceGold else TerminalBorder),
                                    shape = PillShape,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clip(PillShape)
                                        .clickable { selectedFilter = filter }
                                        .testTag("trades_filter_${filter.name.lowercase(Locale.US)}")
                                ) {
                                    Text(
                                        text = "${filter.label} ($count)",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 12.sp
                                        ),
                                        color = if (selected) BinanceGold else TextSecondary,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "SORT BY",
                                style = MonoCaption.copy(fontSize = 10.sp),
                                color = TextMuted
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TradesSort.entries.forEach { sort ->
                                    val selected = selectedSort == sort
                                    Surface(
                                        color = if (selected) InfoCyan.copy(alpha = 0.14f) else TerminalSurface,
                                        border = BorderStroke(
                                            1.dp,
                                            if (selected) InfoCyan.copy(alpha = 0.6f) else TerminalBorder
                                        ),
                                        shape = PillShape,
                                        modifier = Modifier
                                            .clip(PillShape)
                                            .clickable { selectedSort = sort }
                                            .testTag("trades_sort_${sort.name.lowercase(Locale.US)}")
                                    ) {
                                        Text(
                                            text = sort.label,
                                            style = MonoCaption.copy(fontWeight = FontWeight.Bold, fontSize = 11.sp),
                                            color = if (selected) InfoCyan else TextSecondary,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                        )
                                    }
                                }
                            }
                        }

                        if (allEntries.size > 3) {
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholder = { Text("Filter by symbol (e.g. BTCUSDT)", color = TextMuted) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Search,
                                        contentDescription = "Search trades",
                                        tint = TextSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                singleLine = true,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = BinanceGold,
                                    unfocusedBorderColor = TerminalBorder,
                                    focusedContainerColor = TerminalSurface,
                                    unfocusedContainerColor = TerminalSurface,
                                    focusedTextColor = TextPrimary,
                                    unfocusedTextColor = TextPrimary
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("trades_search_input")
                            )
                        }
                    }
                }

                if (visibleEntries.isEmpty()) {
                    item(key = "trades_empty") {
                        EmptyTradesCard(
                            hasAnyTrades = allEntries.isNotEmpty(),
                            onGoToChart = onGoToChart,
                            onResetFilter = {
                                selectedFilter = TradesFilter.ALL
                                searchQuery = ""
                            }
                        )
                    }
                } else {
                    items(
                        items = visibleEntries,
                        key = { it.trade.tradeId }
                    ) { entry ->
                        val sym = entry.trade.originalSignal.symbol.trim().uppercase(Locale.US)
                        TrackedTradeDashboardCard(
                            trade = entry.trade,
                            metrics = entry.metrics,
                            reversalAnalysis = reversalBySymbol[sym],
                            onOpenDetails = { onOpenTradeDetails(entry.trade.tradeId) },
                            onTogglePause = { onTogglePauseTrackedTrade(entry.trade.tradeId) },
                            onCloseManually = { onCloseTrackedTradeManually(entry.trade.tradeId, null) },
                            onDelete = { onDeleteTrackedTrade(entry.trade.tradeId) },
                            onOpenChart = {
                                onOpenSymbolChart(
                                    entry.trade.originalSignal.symbol,
                                    Timeframe.fromCode(entry.trade.originalSignal.timeframeCode)
                                )
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PortfolioSummaryCard(
    totalUnrealizedPnl: Double,
    totalRealizedPnl: Double,
    totalActiveMargin: Double,
    winningClosedCount: Int,
    totalClosedCount: Int,
    totalTradesCount: Int
) {
    val combinedPnl = totalUnrealizedPnl + totalRealizedPnl
    val netColor = if (combinedPnl >= 0.0) BullEmerald else BearCrimson
    val unrealColor = if (totalUnrealizedPnl >= 0.0) BullEmerald else BearCrimson
    val realColor = if (totalRealizedPnl >= 0.0) BullEmerald else BearCrimson
    val winRateLabel = if (totalClosedCount > 0) {
        val pct = (winningClosedCount * 100.0 / totalClosedCount).toInt()
        "$winningClosedCount/$totalClosedCount ($pct%)"
    } else {
        "—"
    }

    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, TerminalBorder),
        shape = CardShape,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("trades_portfolio_summary")
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
                            BinanceGold.copy(alpha = 0.08f),
                            DeepNavyCanvas.copy(alpha = 0.25f)
                        )
                    )
                )
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "PORTFOLIO NET PNL (EST.)",
                            style = MonoCaption.copy(fontSize = 10.5.sp),
                            color = TextSecondary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = formatSignedUsd(combinedPnl),
                            style = MonoPriceLarge.copy(fontWeight = FontWeight.ExtraBold),
                            color = netColor
                        )
                    }
                    V2Badge(
                        text = "$totalTradesCount TOTAL",
                        fgColor = BinanceGold
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    V2RecessedTile(
                        label = "Unrealized PnL",
                        value = formatSignedUsd(totalUnrealizedPnl),
                        valueColor = unrealColor,
                        modifier = Modifier.weight(1f)
                    )
                    V2RecessedTile(
                        label = "Realized PnL",
                        value = formatSignedUsd(totalRealizedPnl),
                        valueColor = realColor,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    V2RecessedTile(
                        label = "Active Margin",
                        value = formatCompactUsd(totalActiveMargin),
                        valueColor = TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    V2RecessedTile(
                        label = "Closed Win Rate",
                        value = winRateLabel,
                        valueColor = if (totalClosedCount > 0 && winningClosedCount * 2 >= totalClosedCount) {
                            BullEmerald
                        } else {
                            TextPrimary
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun TrackedTradeDashboardCard(
    trade: TrackedTradeRecord,
    metrics: TradeMetricsSnapshot,
    reversalAnalysis: TrendReversalAnalysis?,
    onOpenDetails: () -> Unit,
    onTogglePause: () -> Unit,
    onCloseManually: () -> Unit,
    onDelete: () -> Unit,
    onOpenChart: () -> Unit
) {
    val dir = trade.originalSignal.direction
    val dirColor = if (dir == TradeDirection.LONG) BullEmerald else BearCrimson
    val (base, quote) = remember(trade.originalSignal.symbol) { splitPerpSymbol(trade.originalSignal.symbol) }
    val priceSourceLabel = if (metrics.evaluationPriceSource.name == "MARK_PRICE") "Mark" else "Last"
    val activePnl = if (trade.lifecycleState.isTerminal) {
        metrics.confirmedRealizedPnlUsd
    } else {
        metrics.estimatedNetUnrealizedPnlUsd
    }
    val pnlColor = if (activePnl >= 0.0) BullEmerald else BearCrimson

    val statusText = when {
        trade.isPaused -> "PAUSED"
        trade.lifecycleState == TradeLifecycleState.STOP_LOSS_HIT -> "SL HIT"
        trade.lifecycleState == TradeLifecycleState.MANUALLY_CLOSED -> "CLOSED"
        trade.tp3Hit -> "TP3 HIT"
        trade.tp2Hit -> "TP2 HIT"
        trade.tp1Hit -> "TP1 HIT"
        else -> trade.lifecycleState.label
    }
    val statusColor = when {
        trade.isPaused -> TextSecondary
        trade.lifecycleState == TradeLifecycleState.STOP_LOSS_HIT -> BearCrimson
        trade.tp1Hit || trade.tp2Hit || trade.tp3Hit -> BullEmerald
        trade.lifecycleState == TradeLifecycleState.BREAK_EVEN ||
            trade.lifecycleState == TradeLifecycleState.TRAILING -> BinanceGold
        else -> InfoCyan
    }

    val entryModeBadge = if (trade.entryMethod == TradeEntryMethod.METHOD_B_ACTUAL_ENTRY) "ACTUAL" else "AUTO"
    val tfLabel = Timeframe.fromCode(trade.originalSignal.timeframeCode).label

    Surface(
        color = TerminalSurface,
        border = BorderStroke(
            1.dp,
            if (trade.lifecycleState.isLiveTrackable && !trade.isPaused) {
                dirColor.copy(alpha = 0.32f)
            } else {
                TerminalBorder
            }
        ),
        shape = CardShape,
        modifier = Modifier
            .fillMaxWidth()
            .clip(CardShape)
            .clickable { onOpenDetails() }
            .testTag("dashboard_trade_card_${trade.originalSignal.symbol}")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header Row: Pair, Direction, TF, Entry Method, Status
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    CoinLogo(
                        symbol = trade.originalSignal.symbol,
                        size = 24.dp
                    )
                    Text(
                        text = "$base/$quote",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    V2Badge(text = dir.label, fgColor = dirColor)
                    V2Badge(
                        text = tfLabel,
                        fgColor = TextSecondary,
                        bgColor = TerminalSurfaceHigh,
                        borderColor = TerminalBorder
                    )
                    V2Badge(
                        text = entryModeBadge,
                        fgColor = BinanceGold,
                        bgColor = BinanceGold.copy(alpha = 0.12f),
                        borderColor = BinanceGold.copy(alpha = 0.35f)
                    )
                }

                V2Badge(text = statusText, fgColor = statusColor)
            }

            // Reversal Advisory if opposing elevated/critical risk exists
            val opposingReversal = reversalAnalysis?.takeIf {
                trade.lifecycleState.isLiveTrackable &&
                    !trade.isPaused &&
                    ((dir == TradeDirection.LONG && it.reversalDirection == ReversalDirection.BEARISH_REVERSAL) ||
                        (dir == TradeDirection.SHORT && it.reversalDirection == ReversalDirection.BULLISH_REVERSAL)) &&
                    it.riskLevel.severityRank >= ReversalRiskLevel.ELEVATED.severityRank
            }
            if (opposingReversal != null) {
                val revColor = reversalRiskColor(opposingReversal.riskLevel)
                Surface(
                    color = revColor.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, revColor.copy(alpha = 0.4f)),
                    shape = TileShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Reversal Risk: ${opposingReversal.riskLevel.label} (${opposingReversal.reversalRiskScore}/100) • Monitoring only",
                        style = MonoCaption.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                        color = revColor,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            // Core Price & PnL Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                V2RecessedTile(
                    label = "Entry (${trade.leverage}x)",
                    value = formatPrice(trade.actualEntryPrice),
                    valueColor = TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                V2RecessedTile(
                    label = "Live $priceSourceLabel",
                    value = formatPrice(metrics.evaluationPrice),
                    valueColor = TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                V2RecessedTile(
                    label = if (trade.lifecycleState.isTerminal) "Realized PnL" else "Est. PnL",
                    value = formatSignedUsd(activePnl),
                    valueColor = pnlColor,
                    modifier = Modifier.weight(1f)
                )
            }

            // Levels & Remaining Qty Strip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                LevelMiniPill(
                    label = "SL",
                    value = formatPrice(trade.stopLoss),
                    highlight = trade.stopLossHit,
                    highlightColor = BearCrimson,
                    modifier = Modifier.weight(1f)
                )
                LevelMiniPill(
                    label = "TP1",
                    value = formatPrice(trade.tp1),
                    highlight = trade.tp1Hit,
                    highlightColor = BullEmerald,
                    modifier = Modifier.weight(1f)
                )
                LevelMiniPill(
                    label = "TP2",
                    value = formatPrice(trade.tp2),
                    highlight = trade.tp2Hit,
                    highlightColor = BullEmerald,
                    modifier = Modifier.weight(1f)
                )
                LevelMiniPill(
                    label = "TP3",
                    value = formatPrice(trade.tp3),
                    highlight = trade.tp3Hit,
                    highlightColor = BullEmerald,
                    modifier = Modifier.weight(1f)
                )
            }

            // Target progress bar
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(CircleShape)
                    .background(TerminalSurfaceHigh)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(metrics.targetProgress0to1.coerceIn(0.03f, 1f))
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(dirColor)
                )
            }

            // Position metadata line
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Qty ${formatQtyCompact(trade.remainingQuantity)} / ${formatQtyCompact(trade.initialQuantity)} • Margin ${formatCompactUsd(metrics.initialMarginUsd)}",
                    style = MonoCaption.copy(fontSize = 11.sp),
                    color = TextSecondary
                )
                if (trade.partialExits.isNotEmpty() && !trade.lifecycleState.isTerminal) {
                    Text(
                        text = "Realized ${formatSignedUsd(trade.confirmedRealizedPnlUsd)}",
                        style = MonoCaption.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold),
                        color = if (trade.confirmedRealizedPnlUsd >= 0.0) BullEmerald else BearCrimson
                    )
                } else {
                    Text(
                        text = "R:R ${String.format(Locale.US, "%.2f", metrics.riskRewardTp2)}x",
                        style = MonoCaption.copy(fontSize = 11.sp),
                        color = TextSecondary
                    )
                }
            }

            HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f))

            // Quick Actions Row (48.dp minimum interactive height)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = BinanceGold.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, BinanceGold.copy(alpha = 0.45f)),
                    shape = ButtonShape,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(ButtonShape)
                        .clickable { onOpenDetails() }
                        .testTag("trade_details_button_${trade.originalSignal.symbol}")
                ) {
                    Row(
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = "Manage trade details",
                            tint = BinanceGold,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = "Manage",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = BinanceGold
                        )
                    }
                }

                Surface(
                    color = TerminalSurfaceHigh,
                    border = BorderStroke(1.dp, TerminalBorder),
                    shape = ButtonShape,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(ButtonShape)
                        .clickable { onOpenChart() }
                        .testTag("trade_chart_button_${trade.originalSignal.symbol}")
                ) {
                    Row(
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CandlestickChart,
                            contentDescription = "Open chart for ${trade.originalSignal.symbol}",
                            tint = TextPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = "Chart",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = TextPrimary
                        )
                    }
                }

                if (trade.lifecycleState.isLiveTrackable) {
                    Surface(
                        color = TerminalSurfaceHigh,
                        border = BorderStroke(1.dp, TerminalBorder),
                        shape = ButtonShape,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(ButtonShape)
                            .clickable { onTogglePause() }
                            .testTag("trade_pause_button_${trade.originalSignal.symbol}")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (trade.isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                contentDescription = if (trade.isPaused) "Resume tracking" else "Pause tracking",
                                tint = if (trade.isPaused) BullEmerald else TextPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    Surface(
                        color = BearCrimson.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, BearCrimson.copy(alpha = 0.45f)),
                        shape = ButtonShape,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(ButtonShape)
                            .clickable { onCloseManually() }
                            .testTag("trade_close_button_${trade.originalSignal.symbol}")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close tracked trade",
                                tint = BearCrimson,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                } else {
                    Surface(
                        color = TerminalSurfaceHigh,
                        border = BorderStroke(1.dp, TerminalBorder),
                        shape = ButtonShape,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(ButtonShape)
                            .clickable { onDelete() }
                            .testTag("trade_delete_button_${trade.originalSignal.symbol}")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.DeleteOutline,
                                contentDescription = "Delete closed trade",
                                tint = TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LevelMiniPill(
    label: String,
    value: String,
    highlight: Boolean,
    highlightColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        color = if (highlight) highlightColor.copy(alpha = 0.14f) else TerminalSurfaceHigh,
        border = BorderStroke(1.dp, if (highlight) highlightColor.copy(alpha = 0.55f) else TerminalBorder),
        shape = TileShape,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = label,
                style = MonoCaption.copy(fontSize = 9.5.sp, fontWeight = FontWeight.Bold),
                color = if (highlight) highlightColor else TextMuted
            )
            Text(
                text = value,
                style = MonoMetric.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                color = if (highlight) highlightColor else TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun EmptyTradesCard(
    hasAnyTrades: Boolean,
    onGoToChart: () -> Unit,
    onResetFilter: () -> Unit
) {
    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, TerminalBorder),
        shape = CardShape,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("trades_empty_state")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                color = BinanceGold.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, BinanceGold.copy(alpha = 0.35f)),
                shape = CircleShape,
                modifier = Modifier.size(52.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.AccountBalanceWallet,
                        contentDescription = null,
                        tint = BinanceGold,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
            Text(
                text = if (hasAnyTrades) "No Matching Trades" else "No Tracked Trades Yet",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = TextPrimary
            )
            Text(
                text = if (hasAnyTrades) {
                    "Try clearing your search query or switching to All trades."
                } else {
                    "Analyze a perpetual pair on Chart Bot and tap Track This Trade to monitor TP1–TP3, Break-Even, ATR trailing SL, and live PnL—even in the background."
                },
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
            Spacer(modifier = Modifier.height(4.dp))
            Button(
                onClick = if (hasAnyTrades) onResetFilter else onGoToChart,
                shape = ButtonShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = BinanceGold,
                    contentColor = Color(0xFF141414)
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag(if (hasAnyTrades) "trades_reset_filter_cta" else "trades_open_chart_cta")
            ) {
                Text(
                    text = if (hasAnyTrades) "Show All Trades" else "Open Chart Bot",
                    fontWeight = FontWeight.ExtraBold
                )
            }
        }
    }
}

private fun formatQtyCompact(qty: Double): String {
    return when {
        qty >= 100.0 -> String.format(Locale.US, "%.1f", qty)
        qty >= 1.0 -> String.format(Locale.US, "%.3f", qty)
        else -> String.format(Locale.US, "%.4f", qty)
    }
}
