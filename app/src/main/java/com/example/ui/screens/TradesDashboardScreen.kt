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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoMode
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import com.example.ui.components.formatCompactUsd
import com.example.ui.trades.CossFrame
import com.example.ui.trades.CossFramePanel
import com.example.ui.trades.CossOutlineButton
import com.example.ui.trades.CossPrimaryButton
import com.example.ui.trades.CossStatusDot
import com.example.ui.trades.CossTradeTokens
import java.util.Locale
import kotlin.math.abs

/**
 * Trades Tab — redesigned cleanly with coss.com/ui neutral Frame/Panel architecture,
 * opaque hairline borders, calm typography hierarchy, and high-contrast monochrome actions.
 * Strictly isolated to the Trades tab; all other tabs and underlying logic stay unchanged.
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
    exchangeTypeLabel: String? = null,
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
    val exchangeCount = remember(activePositions) {
        activePositions.count { !it.isManualPosition }
    }
    val hasBinancePositions = remember(activePositions) {
        activePositions.any { it.exchangeEnvironmentCode.startsWith("BINANCE", ignoreCase = true) }
    }
    val hasBybitPositions = remember(activePositions) {
        activePositions.any { it.exchangeEnvironmentCode.startsWith("BYBIT", ignoreCase = true) }
    }

    val isBinanceConfigured = exchangeTypeLabel?.startsWith("BINANCE", ignoreCase = true) == true
    val exchangeShortName = when {
        hasBinancePositions && hasBybitPositions -> "Dual"
        isBinanceConfigured || hasBinancePositions -> "Binance"
        else -> "Bybit"
    }

    val availableSymbols = remember(allPerpContracts, defaultSymbol) {
        (listOf(defaultSymbol) + allPerpContracts.map { it.symbol })
            .map { it.trim().uppercase() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(12)
    }

    val isWsLive = streamConnectionStatus == TrackingConnectionStatus.CONNECTED_WS
    val statusDotColor = when {
        isWsLive -> CossTradeTokens.Positive
        streamConnectionStatus == TrackingConnectionStatus.RECONNECTING -> CossTradeTokens.Warning
        hasExchangeCredentials -> CossTradeTokens.Info
        else -> CossTradeTokens.Muted
    }
    val statusPillLabel = when {
        hasExchangeCredentials && isWsLive -> "$exchangeShortName · Live"
        hasExchangeCredentials && streamConnectionStatus == TrackingConnectionStatus.RECONNECTING -> "$exchangeShortName · Retry"
        hasExchangeCredentials -> "$exchangeShortName · Sync"
        isWsLive -> "WS Live"
        streamConnectionStatus == TrackingConnectionStatus.RECONNECTING -> "Reconnecting"
        else -> "Standby"
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(CossTradeTokens.Canvas)
            .testTag("ai_position_tracking_dashboard"),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 860.dp)
        ) {
            // Minimal coss.com/ui Header
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Trades",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = (-0.4).sp
                            ),
                            color = CossTradeTokens.Foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = buildString {
                                append("${activePositions.size} open")
                                if (longCount + shortCount > 0) append(" · ${longCount}L/${shortCount}S")
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                            color = CossTradeTokens.Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(bottom = 2.dp)
                        )
                    }

                    // Neutral hairline connection badge
                    Surface(
                        color = CossTradeTokens.Panel,
                        shape = CossTradeTokens.PillShape,
                        border = BorderStroke(1.dp, CossTradeTokens.Border)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            CossStatusDot(color = statusDotColor, size = 6.dp)
                            Text(
                                text = statusPillLabel,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium
                                ),
                                color = CossTradeTokens.Secondary,
                                maxLines = 1
                            )
                        }
                    }
                }

                // Clean Action Row (Outline secondary + Monochrome white primary + Refresh icon)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CossOutlineButton(
                        text = "Auto Manage",
                        onClick = onOpenAutoManagement,
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.AutoMode,
                                contentDescription = "Open Auto Management",
                                tint = CossTradeTokens.Secondary,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("open_auto_management_button")
                    )

                    CossPrimaryButton(
                        text = "Track Trade",
                        onClick = { showManualPositionDialog = true },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.Add,
                                contentDescription = "Track a new trade",
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("open_manual_position_header_button")
                    )

                    Surface(
                        color = CossTradeTokens.Panel,
                        shape = CossTradeTokens.ControlShape,
                        border = BorderStroke(1.dp, CossTradeTokens.BorderStrong)
                    ) {
                        IconButton(
                            onClick = onRefreshProfitGuidance,
                            enabled = !isProfitGuidanceRefreshing,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("bybit_sync_refresh_button")
                        ) {
                            if (isProfitGuidanceRefreshing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 1.8.dp,
                                    color = CossTradeTokens.Foreground
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.Refresh,
                                    contentDescription = "Refresh Live Positions",
                                    tint = CossTradeTokens.Secondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = CossTradeTokens.Divider, thickness = 1.dp)

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 24.dp)
                    .testTag("ai_position_lazy_list"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CossPortfolioSummaryFrame(
                    totalUnrealizedPnl = totalUnrealizedPnl,
                    totalRealizedPnl = totalRealizedPnl,
                    totalNotionalUsd = totalNotionalUsd,
                    longCount = longCount,
                    shortCount = shortCount,
                    manualCount = manualCount,
                    exchangeCount = exchangeCount,
                    exchangeShortName = exchangeShortName,
                    totalPositions = activePositions.size,
                    hasCredentials = hasExchangeCredentials,
                    errorMessage = profitGuidanceError
                )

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
private fun CossPortfolioSummaryFrame(
    totalUnrealizedPnl: Double,
    totalRealizedPnl: Double,
    totalNotionalUsd: Double,
    longCount: Int,
    shortCount: Int,
    manualCount: Int,
    exchangeCount: Int,
    exchangeShortName: String,
    totalPositions: Int,
    hasCredentials: Boolean,
    errorMessage: String?
) {
    val pnlColor = when {
        totalPositions == 0 && totalUnrealizedPnl == 0.0 -> CossTradeTokens.Foreground
        totalUnrealizedPnl >= 0.0 -> CossTradeTokens.Positive
        else -> CossTradeTokens.Negative
    }
    val realizedColor = when {
        totalRealizedPnl > 0.004 -> CossTradeTokens.Positive
        totalRealizedPnl < -0.004 -> CossTradeTokens.Negative
        else -> CossTradeTokens.Foreground
    }

    CossFrame(
        modifier = Modifier.testTag("ai_portfolio_summary_card")
    ) {
        // Inner elevated KPI Panel
        CossFramePanel(
            padding = 10.dp,
            modifier = Modifier.padding(3.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Net Unrealized PnL",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        color = CossTradeTokens.Muted
                    )
                    Text(
                        text = formatSignedUsd(totalUnrealizedPnl),
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontSize = 23.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.5).sp
                        ),
                        color = pnlColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Surface(
                    color = Color(0x12FFFFFF),
                    shape = CossTradeTokens.BadgeShape,
                    border = BorderStroke(1.dp, CossTradeTokens.Border)
                ) {
                    Text(
                        text = "$totalPositions active",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        color = CossTradeTokens.Secondary,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }
            }

            if (longCount + shortCount > 0) {
                val longFrac = (longCount.toFloat() / (longCount + shortCount).toFloat()).coerceIn(0f, 1f)
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Long $longCount",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium),
                        color = CossTradeTokens.Positive
                    )
                    Text(
                        text = "Short $shortCount",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium),
                        color = CossTradeTokens.Negative
                    )
                }
                Spacer(modifier = Modifier.height(5.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(CossTradeTokens.Negative.copy(alpha = 0.65f))
                ) {
                    if (longFrac > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(longFrac)
                                .fillMaxHeight()
                                .background(CossTradeTokens.Positive.copy(alpha = 0.9f))
                        )
                    }
                }
            }
        }

        // Frame Footer 3-Column Metrics Row (clean hairline dividers, no noisy inner boxes)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PortfolioFooterMetric(
                label = "Notional",
                value = formatCompactUsd(totalNotionalUsd),
                valueColor = CossTradeTokens.Foreground,
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(28.dp)
                    .background(CossTradeTokens.Divider)
            )
            PortfolioFooterMetric(
                label = "Realized",
                value = formatSignedUsd(totalRealizedPnl),
                valueColor = realizedColor,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 14.dp)
            )
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(28.dp)
                    .background(CossTradeTokens.Divider)
            )
            PortfolioFooterMetric(
                label = "Exposure",
                value = "${longCount}L / ${shortCount}S",
                valueColor = CossTradeTokens.Foreground,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 14.dp)
            )
        }

        if (!hasCredentials) {
            HorizontalDivider(color = CossTradeTokens.Divider, thickness = 1.dp)
            Text(
                text = "Manual tracking ($manualCount) · Connect Bybit or Binance Demo in Bot Config to sync.",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                color = CossTradeTokens.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
            )
        } else if (errorMessage != null) {
            HorizontalDivider(color = CossTradeTokens.Divider, thickness = 1.dp)
            Text(
                text = "$exchangeShortName sync notice ($exchangeCount synced): $errorMessage",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                color = CossTradeTokens.Negative,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
            )
        }
    }
}

@Composable
private fun PortfolioFooterMetric(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
            color = CossTradeTokens.Muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall.copy(
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.2).sp
            ),
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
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
