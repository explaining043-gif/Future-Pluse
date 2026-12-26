package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoMode
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.ConfirmationActionType
import com.example.model.ManualPositionDraft
import com.example.model.PerpContractInfo
import com.example.model.ProfitGuidancePersistedSnapshot
import com.example.model.ProfitPositionSide
import com.example.model.Timeframe
import com.example.model.TrackingConnectionStatus
import com.example.ui.components.ManualPositionEntryDialog
import com.example.ui.components.ProfitManagementSection
import com.example.ui.components.V2Badge
import com.example.ui.components.V2GlassCard
import com.example.ui.components.V2LiveDot
import com.example.ui.components.V2RecessedTile
import com.example.ui.components.formatCompactUsd
import com.example.ui.theme.BearCrimson
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BullEmerald
import com.example.ui.theme.ButtonShape
import com.example.ui.theme.InfoCyan
import com.example.ui.theme.MonoCaption
import com.example.ui.theme.MonoPriceLarge
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.PillShape
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalHighlightBorder
import com.example.ui.theme.TerminalSurface
import com.example.ui.theme.TerminalSurfaceHigh
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TileShape
import java.util.Locale
import kotlin.math.abs

/**
 * Unified AI Position Tracking & Profit Management Dashboard.
 * Combines Manual Open Positions (tracked locally against live Binance Futures prices)
 * and Exchange-Synced Positions (Bybit) under one single source of truth.
 * Strict Manual Execution Only: AI only recommends, never opens/modifies/closes automatically.
 */
@Composable
fun TradesDashboardScreen(
    profitGuidanceSnapshot: ProfitGuidancePersistedSnapshot = ProfitGuidancePersistedSnapshot(),
    streamConnectionStatus: TrackingConnectionStatus = TrackingConnectionStatus.DISCONNECTED,
    isProfitGuidanceRefreshing: Boolean = false,
    profitGuidanceError: String? = null,
    hasExchangeCredentials: Boolean = false,
    allPerpContracts: List<PerpContractInfo> = emptyList(),
    defaultSymbol: String = "BTCUSDT",
    defaultPrice: Double = 0.0,
    defaultLeverage: Int = 10,
    isProfitActionExecuting: Boolean = false,
    onRefreshProfitGuidance: () -> Unit = {},
    onToggleProfitGuidanceAlerts: () -> Unit = {},
    onOpenGuidanceSymbolChart: (String, Timeframe?) -> Unit = { _, _ -> },
    onConfirmProfitAction: (String) -> Unit = {},
    onRejectProfitAction: (String) -> Unit = {},
    onOpenManualPosition: (ManualPositionDraft) -> Unit = {},
    onRequestManualAction: (
        positionKey: String,
        actionType: ConfirmationActionType,
        partialClosePct: Double?,
        proposedStopLoss: Double?,
        checkpointKey: String?
    ) -> Unit = { _, _, _, _, _ -> },
    onTogglePausePosition: (String) -> Unit = {},
    onAnalyzePositionWithGemini: (String) -> Unit = {},
    onRemoveClosedPosition: (String) -> Unit = {},
    onOpenAutoManagement: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var showManualPositionDialog by rememberSaveable { mutableStateOf(false) }

    val activePositions = profitGuidanceSnapshot.activePositions
    val closedPositions = profitGuidanceSnapshot.closedPositions

    val totalUnrealizedPnl = remember(activePositions) {
        activePositions.sumOf { it.metrics.estimatedNetUnrealizedPnlUsd }
    }
    val totalRealizedPnl = remember(activePositions, closedPositions) {
        activePositions.sumOf { it.accumulatedRealizedPnlUsd } +
            closedPositions.sumOf { it.accumulatedRealizedPnlUsd }
    }
    val totalNotionalUsd = remember(activePositions) {
        activePositions.sumOf { it.metrics.positionNotionalUsd }
    }
    val longCount = remember(activePositions) {
        activePositions.count { it.side == ProfitPositionSide.LONG }
    }
    val shortCount = remember(activePositions) {
        activePositions.count { it.side == ProfitPositionSide.SHORT }
    }
    val manualCount = remember(activePositions) {
        activePositions.count { it.isManualPosition }
    }
    val bybitCount = remember(activePositions) {
        activePositions.count { !it.isManualPosition }
    }

    val availableSymbols = remember(allPerpContracts, defaultSymbol) {
        (listOf(defaultSymbol) + allPerpContracts.map { it.symbol })
            .map { it.trim().uppercase() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(12)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Transparent)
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
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = "Positions & Profit",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
                        color = TextPrimary
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val isWsLive = streamConnectionStatus == TrackingConnectionStatus.CONNECTED_WS
                        V2LiveDot(
                            color = if (isWsLive || hasExchangeCredentials) BullEmerald else BinanceGold,
                            active = isWsLive || activePositions.isNotEmpty(),
                            size = 6.dp
                        )
                        Text(
                            text = "$longCount L • $shortCount S • $manualCount Manual • $bybitCount Bybit",
                            style = MonoCaption,
                            color = TextSecondary
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = onOpenAutoManagement,
                        shape = ButtonShape,
                        border = BorderStroke(1.dp, BinanceGold.copy(alpha = 0.55f)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("open_auto_management_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoMode,
                            contentDescription = "Open Auto Management",
                            tint = BinanceGold,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Auto",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = BinanceGold
                        )
                    }

                    Button(
                        onClick = { showManualPositionDialog = true },
                        shape = ButtonShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BinanceGold,
                            contentColor = Color(0xFF0A0D12)
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("open_manual_position_header_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = "Open Manual Position",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Track",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.ExtraBold)
                        )
                    }

                    IconButton(
                        onClick = onRefreshProfitGuidance,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("bybit_sync_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh Live Positions",
                            tint = BinanceGold
                        )
                    }

                    val syncBadgeText = when {
                        hasExchangeCredentials && streamConnectionStatus == TrackingConnectionStatus.CONNECTED_WS -> "BYBIT + WS"
                        hasExchangeCredentials && streamConnectionStatus == TrackingConnectionStatus.RECONNECTING -> "BYBIT • WS RETRY"
                        hasExchangeCredentials -> "BYBIT • REST"
                        streamConnectionStatus == TrackingConnectionStatus.CONNECTED_WS -> "BINANCE WS"
                        streamConnectionStatus == TrackingConnectionStatus.RECONNECTING -> "WS RETRY"
                        else -> "LIVE"
                    }
                    val syncBadgeColor = when {
                        hasExchangeCredentials && streamConnectionStatus == TrackingConnectionStatus.CONNECTED_WS -> BullEmerald
                        hasExchangeCredentials -> BinanceGold
                        streamConnectionStatus == TrackingConnectionStatus.CONNECTED_WS -> InfoCyan
                        else -> BinanceGold
                    }
                    V2Badge(
                        text = syncBadgeText,
                        fgColor = syncBadgeColor,
                        shape = PillShape
                    )
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("ai_position_lazy_list"),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Unified Portfolio Summary Hero Card
                item(key = "ai_portfolio_kpi") {
                    AiPortfolioSummaryCard(
                        totalUnrealizedPnl = totalUnrealizedPnl,
                        totalRealizedPnl = totalRealizedPnl,
                        totalNotionalUsd = totalNotionalUsd,
                        longCount = longCount,
                        shortCount = shortCount,
                        manualCount = manualCount,
                        bybitCount = bybitCount,
                        totalPositions = activePositions.size,
                        hasCredentials = hasExchangeCredentials,
                        errorMessage = profitGuidanceError
                    )
                }

                // Single Unified Profit Management & AI Position Tracking Section
                item(key = "adaptive_profit_management") {
                    ProfitManagementSection(
                        activePositions = activePositions,
                        closedPositions = closedPositions,
                        alertPreferences = profitGuidanceSnapshot.alertPreferences,
                        isRefreshing = isProfitGuidanceRefreshing,
                        lastSyncMillis = profitGuidanceSnapshot.lastExchangeSyncMillis,
                        errorMessage = profitGuidanceError,
                        hasExchangeCredentials = hasExchangeCredentials,
                        onRefreshClick = onRefreshProfitGuidance,
                        onToggleAlerts = onToggleProfitGuidanceAlerts,
                        onOpenSymbolChart = { sym ->
                            val tf = activePositions.firstOrNull { it.symbol == sym }?.timeframeCode
                                ?.let { Timeframe.fromCode(it) }
                            onOpenGuidanceSymbolChart(sym, tf)
                        },
                        pendingConfirmations = profitGuidanceSnapshot.pendingConfirmations,
                        executionAudits = profitGuidanceSnapshot.executionAudits,
                        isActionExecuting = isProfitActionExecuting,
                        onConfirmAction = onConfirmProfitAction,
                        onRejectAction = onRejectProfitAction,
                        onOpenManualPositionClick = { showManualPositionDialog = true },
                        onRequestManualAction = onRequestManualAction,
                        onTogglePausePosition = onTogglePausePosition,
                        onAnalyzePositionWithGemini = onAnalyzePositionWithGemini,
                        onRemoveClosedPosition = onRemoveClosedPosition
                    )
                }
            }
        }
    }

    if (showManualPositionDialog) {
        ManualPositionEntryDialog(
            initialDraft = ManualPositionDraft(
                symbol = defaultSymbol,
                side = ProfitPositionSide.LONG,
                entryPrice = if (defaultPrice > 0.0) defaultPrice else 0.0,
                quantity = 0.01,
                leverage = defaultLeverage.toDouble().coerceIn(1.0, 125.0)
            ),
            availableSymbols = availableSymbols,
            onSave = { draft ->
                showManualPositionDialog = false
                onOpenManualPosition(draft)
            },
            onDismiss = { showManualPositionDialog = false }
        )
    }
}

@Composable
private fun AiPortfolioSummaryCard(
    totalUnrealizedPnl: Double,
    totalRealizedPnl: Double,
    totalNotionalUsd: Double,
    longCount: Int,
    shortCount: Int,
    manualCount: Int,
    bybitCount: Int,
    totalPositions: Int,
    hasCredentials: Boolean,
    errorMessage: String?
) {
    val pnlColor = when {
        totalPositions == 0 && totalUnrealizedPnl == 0.0 -> TextPrimary
        totalUnrealizedPnl >= 0.0 -> BullEmerald
        else -> BearCrimson
    }
    val cardAccent = if (totalPositions == 0) BinanceGold else pnlColor

    V2GlassCard(
        accentColor = cardAccent,
        borderColor = if (totalPositions > 0) cardAccent.copy(alpha = 0.42f) else TerminalHighlightBorder,
        modifier = Modifier.testTag("ai_portfolio_summary_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column {
                    Text(
                        text = "NET UNREALIZED PNL",
                        style = MonoCaption.copy(
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.7.sp
                        ),
                        color = TextSecondary
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = formatSignedUsd(totalUnrealizedPnl),
                        style = MonoPriceLarge.copy(fontSize = 28.sp, fontWeight = FontWeight.ExtraBold),
                        color = pnlColor
                    )
                }
                V2Badge(
                    text = "$totalPositions ACTIVE",
                    fgColor = BinanceGold,
                    shape = PillShape
                )
            }

            if (longCount + shortCount > 0) {
                val longFrac = (longCount.toFloat() / (longCount + shortCount).toFloat()).coerceIn(0f, 1f)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "LONG $longCount",
                            style = MonoCaption.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                            color = BullEmerald
                        )
                        Text(
                            text = "SHORT $shortCount",
                            style = MonoCaption.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                            color = BearCrimson
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(CircleShape)
                            .background(BearCrimson.copy(alpha = 0.85f))
                    ) {
                        if (longFrac > 0f) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(longFrac)
                                    .fillMaxHeight()
                                    .background(BullEmerald)
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                V2RecessedTile(
                    label = "Notional",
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
                V2RecessedTile(
                    label = "Realized Net",
                    value = formatSignedUsd(totalRealizedPnl),
                    valueColor = if (totalRealizedPnl >= 0.0) BullEmerald else BearCrimson,
                    modifier = Modifier.weight(1f)
                )
            }

            if (!hasCredentials) {
                Surface(
                    color = TerminalSurfaceHigh,
                    border = BorderStroke(1.dp, InfoCyan.copy(alpha = 0.32f)),
                    shape = TileShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Live Binance Futures tracking active ($manualCount manual) • Connect optional Bybit keys in Bot Config.",
                        style = MonoCaption.copy(fontSize = 10.5.sp),
                        color = InfoCyan,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }
            } else if (errorMessage != null) {
                Surface(
                    color = BearCrimson.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, BearCrimson.copy(alpha = 0.4f)),
                    shape = TileShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Bybit Sync Notice ($bybitCount synced): $errorMessage",
                        style = MonoCaption.copy(fontSize = 11.sp),
                        color = BearCrimson,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
        }
    }
}

private fun formatSignedUsd(amount: Double): String {
    val sign = if (amount >= 0.0) "+" else "-"
    val absVal = abs(amount)
    return if (absVal >= 1000.0) {
        String.format(Locale.US, "%s$%,.1f", sign, absVal)
    } else {
        String.format(Locale.US, "%s$%.2f", sign, absVal)
    }
}
