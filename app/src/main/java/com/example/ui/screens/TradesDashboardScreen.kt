package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CandlestickChart
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.analysis.AiPositionTrackingEngine
import com.example.model.AiPositionDecisionState
import com.example.model.AiPositionEvaluation
import com.example.model.ChartAnalysis
import com.example.model.ExchangePositionSnapshot
import com.example.model.ProfitGuidancePersistedSnapshot
import com.example.model.ProfitPositionSide
import com.example.model.Timeframe
import com.example.model.TrackedTradeRecord
import com.example.model.TrackingConnectionStatus
import com.example.model.TradeNotificationPreferences
import com.example.model.TrendReversalAnalysis
import com.example.ui.components.CoinLogo
import com.example.ui.components.ProfitManagementSection
import com.example.ui.components.V2Badge
import com.example.ui.components.V2RecessedTile
import com.example.ui.components.formatCompactUsd
import com.example.ui.components.formatPrice
import com.example.ui.components.formatSignedUsd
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
    chartAnalysesBySymbol: Map<String, ChartAnalysis> = emptyMap(),
    isProfitActionExecuting: Boolean = false,
    onConfirmProfitAction: (String) -> Unit = {},
    onRejectProfitAction: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var selectedPositionKey by rememberSaveable { mutableStateOf<String?>(null) }
    val nowMillis = remember(profitGuidanceSnapshot.lastExchangeSyncMillis) {
        System.currentTimeMillis()
    }

    val livePositions = profitGuidanceSnapshot.activePositions.map { it.snapshot }
    val evaluations = remember(profitGuidanceSnapshot.activePositions, chartAnalysesBySymbol, reversalBySymbol, nowMillis) {
        profitGuidanceSnapshot.activePositions.map { monitored ->
            AiPositionTrackingEngine.evaluatePosition(
                position = monitored.snapshot,
                analysis = chartAnalysesBySymbol[monitored.symbol],
                nowMillis = nowMillis,
                marketCategory = "Futures Perpetual",
                matchedSignalId = monitored.matchedSignalId ?: monitored.snapshot.matchedSignalId
            )
        }
    }

    val totalUnrealizedPnl = remember(livePositions) {
        livePositions.sumOf { it.unrealisedPnlUsd }
    }
    val totalNotionalUsd = remember(livePositions) {
        livePositions.sumOf { it.positionValueUsd }
    }
    val longCount = remember(livePositions) { livePositions.count { it.side == ProfitPositionSide.LONG } }
    val shortCount = remember(livePositions) { livePositions.count { it.side == ProfitPositionSide.SHORT } }

    val selectedEvaluation = remember(evaluations, selectedPositionKey) {
        evaluations.firstOrNull { it.positionKey == selectedPositionKey }
    }
    val selectedSnapshot = remember(livePositions, selectedPositionKey) {
        livePositions.firstOrNull { it.positionKey == selectedPositionKey }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .testTag("ai_position_tracking_dashboard"),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 860.dp)
        ) {
            // Header Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "AI Position Tracking",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
                        color = TextPrimary
                    )
                    Text(
                        text = "Bybit Live Sync • $longCount LONG • $shortCount SHORT",
                        style = MonoCaption,
                        color = TextSecondary
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onRefreshProfitGuidance,
                        modifier = Modifier.testTag("bybit_sync_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Sync Bybit Positions",
                            tint = BinanceGold
                        )
                    }

                    V2Badge(
                        text = if (hasExchangeCredentials) "BYBIT CONNECTED" else "NO API KEY",
                        fgColor = if (hasExchangeCredentials) BullEmerald else BearCrimson,
                        shape = PillShape
                    )
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("ai_position_lazy_list"),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Portfolio KPI Hero Card
                item(key = "ai_portfolio_kpi") {
                    AiPortfolioSummaryCard(
                        totalUnrealizedPnl = totalUnrealizedPnl,
                        totalNotionalUsd = totalNotionalUsd,
                        longCount = longCount,
                        shortCount = shortCount,
                        totalPositions = livePositions.size,
                        hasCredentials = hasExchangeCredentials,
                        errorMessage = profitGuidanceError
                    )
                }

                // Adaptive AI Profit Management + User Confirmation Center
                item(key = "adaptive_profit_management") {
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
                        onOpenSymbolChart = onOpenGuidanceSymbolChart,
                        pendingConfirmations = profitGuidanceSnapshot.pendingConfirmations,
                        executionAudits = profitGuidanceSnapshot.executionAudits,
                        isActionExecuting = isProfitActionExecuting,
                        onConfirmAction = onConfirmProfitAction,
                        onRejectAction = onRejectProfitAction
                    )
                }

                if (livePositions.isEmpty()) {
                    item(key = "empty_positions") {
                        EmptyAiPositionsCard(
                            hasCredentials = hasExchangeCredentials,
                            onRefresh = onRefreshProfitGuidance,
                            onGoToChart = onGoToChart
                        )
                    }
                } else {
                    items(
                        items = evaluations,
                        key = { it.positionKey }
                    ) { evaluation ->
                        val snapshot = livePositions.firstOrNull { it.positionKey == evaluation.positionKey }
                        if (snapshot != null) {
                            AiPositionCard(
                                evaluation = evaluation,
                                snapshot = snapshot,
                                onClick = { selectedPositionKey = evaluation.positionKey },
                                onOpenChart = {
                                    onOpenSymbolChart(evaluation.symbol, Timeframe.M15)
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    // Detail Modal Sheet when position is selected
    if (selectedEvaluation != null && selectedSnapshot != null) {
        AiPositionDetailSheet(
            evaluation = selectedEvaluation,
            snapshot = selectedSnapshot,
            onDismiss = { selectedPositionKey = null },
            onOpenChart = {
                val sym = selectedEvaluation.symbol
                selectedPositionKey = null
                onOpenSymbolChart(sym, Timeframe.M15)
            }
        )
    }
}

@Composable
private fun AiPortfolioSummaryCard(
    totalUnrealizedPnl: Double,
    totalNotionalUsd: Double,
    longCount: Int,
    shortCount: Int,
    totalPositions: Int,
    hasCredentials: Boolean,
    errorMessage: String?
) {
    val pnlColor = if (totalUnrealizedPnl >= 0.0) BullEmerald else BearCrimson

    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, TerminalBorder),
        shape = CardShape,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("ai_portfolio_summary_card")
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
                            BinanceGold.copy(alpha = 0.09f),
                            DeepNavyCanvas.copy(alpha = 0.3f)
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
                            text = "OPEN POSITIONS UNREALIZED PNL",
                            style = MonoCaption.copy(fontSize = 10.5.sp),
                            color = TextSecondary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = formatSignedUsd(totalUnrealizedPnl),
                            style = MonoPriceLarge.copy(fontWeight = FontWeight.ExtraBold),
                            color = pnlColor
                        )
                    }
                    V2Badge(
                        text = "$totalPositions OPEN POSITIONS",
                        fgColor = BinanceGold
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    V2RecessedTile(
                        label = "Total Notional",
                        value = formatCompactUsd(totalNotionalUsd),
                        valueColor = TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    V2RecessedTile(
                        label = "Long / Short",
                        value = "$longCount L / $shortCount S",
                        valueColor = BinanceGold,
                        modifier = Modifier.weight(1f)
                    )
                }

                if (!hasCredentials) {
                    Surface(
                        color = BearCrimson.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, BearCrimson.copy(alpha = 0.4f)),
                        shape = TileShape
                    ) {
                        Text(
                            text = "Bybit API Key not configured. Add API Key & Secret in Bot Config or AI Studio Secrets to sync real positions.",
                            style = MonoCaption.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold),
                            color = BearCrimson,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                } else if (errorMessage != null) {
                    Surface(
                        color = BearCrimson.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, BearCrimson.copy(alpha = 0.4f)),
                        shape = TileShape
                    ) {
                        Text(
                            text = "Bybit Sync Notice: $errorMessage",
                            style = MonoCaption.copy(fontSize = 11.sp),
                            color = BearCrimson,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AiPositionCard(
    evaluation: AiPositionEvaluation,
    snapshot: ExchangePositionSnapshot,
    onClick: () -> Unit,
    onOpenChart: () -> Unit
) {
    val isLong = evaluation.side == ProfitPositionSide.LONG
    val sideColor = if (isLong) BullEmerald else BearCrimson
    val pnlColor = if (evaluation.unrealisedPnlUsd >= 0.0) BullEmerald else BearCrimson
    val (base, quote) = remember(evaluation.symbol) { splitPerpSymbol(evaluation.symbol) }

    val stateColor = when (evaluation.decisionState) {
        AiPositionDecisionState.HEALTHY -> BullEmerald
        AiPositionDecisionState.PROFIT_PROTECTION -> BinanceGold
        AiPositionDecisionState.CAUTION -> InfoCyan
        AiPositionDecisionState.REVERSAL_WARNING -> BinanceGold
        AiPositionDecisionState.EXIT_RECOMMENDED -> BearCrimson
        AiPositionDecisionState.CRITICAL_RISK -> BearCrimson
    }

    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, sideColor.copy(alpha = 0.35f)),
        shape = CardShape,
        modifier = Modifier
            .fillMaxWidth()
            .clip(CardShape)
            .clickable { onClick() }
            .testTag("ai_position_card_${evaluation.symbol}")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header Row: Coin, Symbol, Side, Leverage, AI Decision State Badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    CoinLogo(symbol = evaluation.symbol, size = 26.dp)
                    Text(
                        text = "$base/$quote",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    V2Badge(text = evaluation.side.label, fgColor = sideColor)
                    V2Badge(
                        text = "${evaluation.leverage.toInt()}x",
                        fgColor = TextSecondary,
                        bgColor = TerminalSurfaceHigh,
                        borderColor = TerminalBorder
                    )
                }

                V2Badge(
                    text = evaluation.decisionState.label,
                    fgColor = stateColor,
                    bgColor = stateColor.copy(alpha = 0.15f),
                    borderColor = stateColor.copy(alpha = 0.45f)
                )
            }

            // Core Price & PnL Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                V2RecessedTile(
                    label = "Avg Entry",
                    value = formatPrice(evaluation.avgEntryPrice),
                    valueColor = TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                V2RecessedTile(
                    label = "Mark Price",
                    value = formatPrice(evaluation.markPrice),
                    valueColor = TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                V2RecessedTile(
                    label = "Unrealized PnL",
                    value = formatSignedUsd(evaluation.unrealisedPnlUsd),
                    valueColor = pnlColor,
                    modifier = Modifier.weight(1f)
                )
            }

            // AI Recommendation Banner
            Surface(
                color = stateColor.copy(alpha = 0.1f),
                border = BorderStroke(1.dp, stateColor.copy(alpha = 0.35f)),
                shape = TileShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = "AI Health Intelligence",
                            tint = stateColor,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = "AI Recommendation: ${evaluation.recommendedAction}",
                            style = MonoCaption.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold),
                            color = stateColor
                        )
                    }
                    Text(
                        text = evaluation.explanation,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = TextSecondary
                    )
                }
            }

            HorizontalDivider(color = TerminalBorder.copy(alpha = 0.5f))

            // Footer action buttons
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
                        .clip(ButtonShape)
                        .clickable { onClick() }
                ) {
                    Row(
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(vertical = 10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = "AI Health Breakdown",
                            tint = BinanceGold,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = "AI Health Breakdown",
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
                        .clip(ButtonShape)
                        .clickable { onOpenChart() }
                ) {
                    Row(
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CandlestickChart,
                            contentDescription = "Open chart",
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
            }
        }
    }
}

@Composable
private fun EmptyAiPositionsCard(
    hasCredentials: Boolean,
    onRefresh: () -> Unit,
    onGoToChart: () -> Unit
) {
    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, TerminalBorder),
        shape = CardShape,
        modifier = Modifier.fillMaxWidth()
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
                        imageVector = Icons.Default.Shield,
                        contentDescription = "No active positions",
                        tint = BinanceGold,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }

            Text(
                text = if (hasCredentials) "No Open Bybit Positions Detected" else "Bybit API Credentials Not Configured",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = TextPrimary
            )

            Text(
                text = if (hasCredentials)
                    "Open a manual position on Bybit or via your exchange app. FuturePlus will automatically detect and monitor it with Adaptive Trend Intelligence."
                else
                    "Please configure your Bybit API Key and Secret in Bot Config or AI Studio Secrets to sync your open positions.",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
                modifier = Modifier.widthIn(max = 300.dp)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AiPositionDetailSheet(
    evaluation: AiPositionEvaluation,
    snapshot: ExchangePositionSnapshot,
    onDismiss: () -> Unit,
    onOpenChart: () -> Unit
) {
    val pnlColor = if (evaluation.unrealisedPnlUsd >= 0.0) BullEmerald else BearCrimson
    val isLong = evaluation.side == ProfitPositionSide.LONG

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = ObsidianBg,
        contentColor = TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${evaluation.symbol} • ${evaluation.side.label} AI Health",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = TextPrimary
                )
                V2Badge(text = evaluation.decisionState.label, fgColor = BinanceGold)
            }

            Surface(
                color = TerminalSurface,
                border = BorderStroke(1.dp, TerminalBorder),
                shape = CardShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Trend Health & Market Context", style = MaterialTheme.typography.titleSmall, color = InfoCyan)
                    Text(evaluation.trendHealth, style = MaterialTheme.typography.bodySmall, color = TextPrimary)
                    HorizontalDivider(color = TerminalBorder)
                    Text("Profit Protection Advice", style = MaterialTheme.typography.titleSmall, color = BullEmerald)
                    Text(evaluation.profitProtectionAdvice, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                    HorizontalDivider(color = TerminalBorder)
                    Text("Supporting Evidence", style = MaterialTheme.typography.titleSmall, color = BinanceGold)
                    evaluation.supportingEvidence.forEach { ev ->
                        Text("• $ev", style = MonoCaption, color = TextSecondary)
                    }
                }
            }

            androidx.compose.material3.Button(
                onClick = onOpenChart,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Open Live Chart & Analysis")
            }
        }
    }
}
