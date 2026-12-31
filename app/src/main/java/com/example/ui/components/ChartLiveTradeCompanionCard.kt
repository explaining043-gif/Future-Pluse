package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.ExitToApp
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SyncProblem
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.example.model.ChartLiveTradeRecord
import com.example.model.ChartTradeLifecycleState
import com.example.model.TakeProfitLegState
import com.example.model.TakeProfitStageStatus
import com.example.ui.theme.BearCrimson
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BullEmerald
import com.example.ui.theme.ButtonShape
import com.example.ui.theme.DeepNavyCanvas
import com.example.ui.theme.InfoCyan
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TileShape
import java.util.Locale

@Composable
fun ChartLiveTradeCompanionCard(
    trade: ChartLiveTradeRecord,
    isSyncing: Boolean,
    archivedCount: Int,
    onRefreshSync: () -> Unit,
    onRequestExit: () -> Unit,
    onCloseRemainingAuthorized: () -> Unit,
    onKeepMonitoring: () -> Unit,
    onRetrySync: () -> Unit,
    onDismissUnverifiedDraft: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isLong = trade.side.equals("LONG", ignoreCase = true)
    val sideColor = if (isLong) BullEmerald else BearCrimson
    val stateColor = when (trade.state) {
        ChartTradeLifecycleState.ACTIVE_MONITORING -> BullEmerald
        ChartTradeLifecycleState.TP_PARTIAL -> InfoCyan
        ChartTradeLifecycleState.EXIT_READY,
        ChartTradeLifecycleState.EXCHANGE_POSITION_CLOSED -> BinanceGold
        ChartTradeLifecycleState.SYNC_ERROR,
        ChartTradeLifecycleState.EXIT_CONFIRMATION -> BearCrimson
        ChartTradeLifecycleState.POSITION_SYNC_PENDING -> InfoCyan
        else -> TextSecondary
    }
    var showEvents by remember { mutableStateOf(false) }

    V2GlassCard(
        accentColor = stateColor,
        borderColor = stateColor.copy(alpha = 0.55f),
        modifier = modifier
            .fillMaxWidth()
            .testTag("chart_live_trade_dashboard")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header: State + Exchange + Coin/Side
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (trade.state == ChartTradeLifecycleState.POSITION_SYNC_PENDING || isSyncing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = stateColor
                    )
                } else {
                    V2LiveDot(color = stateColor, size = 8.dp)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = trade.state.label,
                        color = stateColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.7.sp
                    )
                    Text(
                        text = "${trade.symbol} · ${trade.side} · ${trade.exchange} ${trade.environment}",
                        color = TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                V2Badge(
                    text = "${formatClean(trade.leverage)}x ${trade.marginMode}",
                    fgColor = sideColor
                )
            }

            // Explicit Sync Error State (NEVER falsely marks active)
            if (trade.state == ChartTradeLifecycleState.SYNC_ERROR) {
                Surface(
                    color = BearCrimson.copy(alpha = 0.1f),
                    border = BorderStroke(1.dp, BearCrimson.copy(alpha = 0.4f)),
                    shape = TileShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Rounded.SyncProblem, contentDescription = "Sync error", tint = BearCrimson, modifier = Modifier.size(18.dp))
                            Text("Exchange Position Not Verified", color = BearCrimson, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                        Text(
                            text = trade.errorMessage ?: "Could not verify an open ${trade.symbol} position on ${trade.exchange}. Confirm you opened it on the exchange, then retry sync.",
                            color = TextPrimary,
                            fontSize = 11.sp,
                            lineHeight = 16.sp
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onRetrySync,
                        enabled = !isSyncing,
                        shape = ButtonShape,
                        colors = ButtonDefaults.buttonColors(containerColor = BinanceGold, contentColor = ObsidianBg),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("retry_enter_trade_sync_button")
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("RETRY SYNC", fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = onDismissUnverifiedDraft,
                        enabled = !isSyncing,
                        shape = ButtonShape,
                        border = BorderStroke(1.dp, TextMuted.copy(alpha = 0.5f)),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("dismiss_sync_error_button")
                    ) {
                        Text("Cancel", color = TextSecondary)
                    }
                }
                return@Column
            }

            // Residual Open Position Warning during EXIT_CONFIRMATION
            if (trade.state == ChartTradeLifecycleState.EXIT_CONFIRMATION && !trade.residualPositionWarning.isNullOrBlank()) {
                Surface(
                    color = BearCrimson.copy(alpha = 0.1f),
                    border = BorderStroke(1.dp, BearCrimson.copy(alpha = 0.45f)),
                    shape = TileShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Rounded.Warning, contentDescription = "Residual position warning", tint = BearCrimson, modifier = Modifier.size(18.dp))
                            Text("Exchange Position Still Open", color = BearCrimson, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                        Text(trade.residualPositionWarning, color = TextPrimary, fontSize = 11.sp, lineHeight = 16.sp)
                        Text(
                            text = "FuturePlus will not silently reset or discard an open exchange position.",
                            color = TextMuted,
                            fontSize = 10.sp
                        )
                    }
                }
            }

            // Price & Position Metrics Grid
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactMetric("ACTUAL ENTRY", if (trade.actualEntryPrice > 0.0) formatLifecyclePrice(trade.actualEntryPrice) else "Pending", TextPrimary, Modifier.weight(1f))
                CompactMetric("MARKET PRICE", if (trade.currentPrice > 0.0) formatLifecyclePrice(trade.currentPrice) else "—", InfoCyan, Modifier.weight(1f))
                CompactMetric("REMAINING QTY", formatQty(trade.remainingQuantity), TextPrimary, Modifier.weight(1f))
            }

            // PnL Row (Unrealized / Realized / Net after fees & funding)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val uColor = if (trade.unrealizedPnlUsd >= 0) BullEmerald else BearCrimson
                val rColor = if (trade.realizedPnlUsd >= 0) BullEmerald else BearCrimson
                val nColor = if (trade.netPnlUsd >= 0) BullEmerald else BearCrimson
                CompactMetric("UNREALIZED P&L", formatSignedUsd(trade.unrealizedPnlUsd), uColor, Modifier.weight(1f))
                CompactMetric("REALIZED P&L", formatSignedUsd(trade.realizedPnlUsd), rColor, Modifier.weight(1f))
                CompactMetric("NET P&L", formatSignedUsd(trade.netPnlUsd), nColor, Modifier.weight(1f))
            }

            // SL & Protection Status
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(DeepNavyCanvas)
                    .border(1.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Rounded.Shield, contentDescription = "Stop loss protection", tint = BearCrimson, modifier = Modifier.size(16.dp))
                    val slText = when {
                        trade.currentStopLoss != null -> "SL ${formatLifecyclePrice(trade.currentStopLoss)}"
                        trade.initialStopLoss != null -> "NO EXCHANGE SL · Plan ${formatLifecyclePrice(trade.initialStopLoss)}"
                        else -> "SL NONE"
                    }
                    Text(
                        text = slText,
                        color = if (trade.currentStopLoss != null) TextPrimary else BearCrimson,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = JetBrainsMonoFamily,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(8.dp))
                V2Badge(
                    text = trade.profitProtectionStatus,
                    fgColor = if (trade.profitProtectionStatus.contains("LOCK", true) || trade.profitProtectionStatus.contains("BREAK", true) || trade.profitProtectionStatus.contains("TRAIL", true)) BullEmerald else InfoCyan
                )
            }

            // Take Profit Lifecycle (Verified Exchange Execution Only)
            if (trade.tpLegs.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(
                        text = "TAKE PROFIT LIFECYCLE (EXCHANGE VERIFIED)",
                        color = TextMuted,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.6.sp
                    )
                    trade.tpLegs.forEach { leg ->
                        TpLifecycleRow(leg)
                    }
                }
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.06f))

            // Continuous AI Analysis Panel
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Rounded.Psychology, contentDescription = "Continuous AI analysis", tint = BinanceGold, modifier = Modifier.size(16.dp))
                    Text(
                        text = "CONTINUOUS AI ANALYSIS",
                        color = TextPrimary,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.6.sp
                    )
                    Spacer(Modifier.weight(1f))
                    val recColor = when {
                        trade.aiRecommendation.contains("EXIT", true) -> BearCrimson
                        trade.aiRecommendation.contains("PARTIAL", true) -> BinanceGold
                        trade.aiRecommendation.contains("SL", true) -> InfoCyan
                        else -> BullEmerald
                    }
                    V2Badge(text = trade.aiRecommendation, fgColor = recColor)
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val trendValue = trade.trendLifecycle
                        .takeIf { it.isNotBlank() && !it.equals("Unknown", ignoreCase = true) }
                        ?: trade.marketRegime.takeIf { it.isNotBlank() && !it.equals("Unknown", ignoreCase = true) }
                        ?: trade.trendLifecycle
                    CompactMetric("TREND", trendValue, InfoCyan, Modifier.weight(1f))
                    CompactMetric(
                        "STRENGTH",
                        trade.trendStrength?.let { "${it.toInt()}/100" } ?: "—",
                        BullEmerald,
                        Modifier.weight(0.8f)
                    )
                    CompactMetric(
                        "REV RISK",
                        trade.reversalRisk?.let { "${it.toInt()}%" } ?: "—",
                        if ((trade.reversalRisk ?: 0.0) >= 60.0) BearCrimson else BinanceGold,
                        Modifier.weight(0.8f)
                    )
                }

                Text(
                    text = "${trade.marketRegime} • ${trade.mtfSummary}",
                    color = TextSecondary,
                    fontSize = 10.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = trade.aiExplanation,
                    color = TextPrimary,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
                if (trade.aiEvidence.isNotEmpty()) {
                    trade.aiEvidence.take(3).forEach { ev ->
                        Text(text = "• $ev", color = TextSecondary, fontSize = 10.sp)
                    }
                }
            }

            // Sync & Auto Management Status Strip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Sync: ${trade.exchangeSyncStatus} • Auto: ${trade.autoManagementStatus} (${trade.permissionMode})",
                    color = TextMuted,
                    fontSize = 10.sp,
                    fontFamily = JetBrainsMonoFamily,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (archivedCount > 0) {
                    Text(
                        text = "History: $archivedCount",
                        color = InfoCyan,
                        fontSize = 10.sp,
                        fontFamily = JetBrainsMonoFamily
                    )
                }
            }

            // Primary Action Buttons driven strictly by Lifecycle State
            when (trade.state) {
                ChartTradeLifecycleState.EXIT_READY,
                ChartTradeLifecycleState.EXCHANGE_POSITION_CLOSED -> {
                    Button(
                        onClick = onRequestExit,
                        enabled = !isSyncing,
                        shape = ButtonShape,
                        colors = ButtonDefaults.buttonColors(containerColor = BinanceGold, contentColor = ObsidianBg),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("exit_complete_trade_button")
                    ) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(7.dp))
                        Text("EXIT / COMPLETE TRADE", fontWeight = FontWeight.ExtraBold)
                    }
                }

                ChartTradeLifecycleState.EXIT_CONFIRMATION -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onRequestExit,
                            enabled = !isSyncing,
                            shape = ButtonShape,
                            colors = ButtonDefaults.buttonColors(containerColor = InfoCyan, contentColor = ObsidianBg),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("recheck_exchange_exit_button")
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("RE-CHECK EXCHANGE POSITION", fontWeight = FontWeight.Bold)
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = onKeepMonitoring,
                                enabled = !isSyncing,
                                shape = ButtonShape,
                                border = BorderStroke(1.dp, BullEmerald.copy(alpha = 0.5f)),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("keep_monitoring_button")
                            ) {
                                Text("Keep Monitoring", color = BullEmerald, fontSize = 11.5.sp)
                            }
                            Button(
                                onClick = onCloseRemainingAuthorized,
                                enabled = !isSyncing,
                                shape = ButtonShape,
                                colors = ButtonDefaults.buttonColors(containerColor = BearCrimson, contentColor = Color.White),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("close_remaining_authorized_button")
                            ) {
                                Icon(Icons.Rounded.ExitToApp, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Close Remaining", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                else -> {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = onRefreshSync,
                            enabled = !isSyncing,
                            shape = ButtonShape,
                            border = BorderStroke(1.dp, stateColor.copy(alpha = 0.5f)),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("refresh_active_trade_sync_button")
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, tint = stateColor, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (isSyncing) "SYNCING..." else "SYNC EXCHANGE",
                                color = stateColor,
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.5.sp
                            )
                        }
                        OutlinedButton(
                            onClick = onRequestExit,
                            enabled = !isSyncing,
                            shape = ButtonShape,
                            border = BorderStroke(1.dp, BinanceGold.copy(alpha = 0.5f)),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("request_exit_trade_button")
                        ) {
                            Text("EXIT", color = BinanceGold, fontWeight = FontWeight.Bold, fontSize = 11.5.sp)
                        }
                    }
                }
            }

            // Expandable Lifecycle Audit Events
            if (trade.events.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable { showEvents = !showEvents },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Lifecycle Events (${trade.events.size})",
                        color = TextMuted,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Icon(
                        imageVector = if (showEvents) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = "Toggle lifecycle events",
                        tint = TextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
                AnimatedVisibility(visible = showEvents) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        trade.events.asReversed().take(8).forEach { ev ->
                            Text(
                                text = "• ${ev.title}: ${ev.detail}",
                                color = TextSecondary,
                                fontSize = 10.sp,
                                lineHeight = 14.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TpLifecycleRow(leg: TakeProfitLegState) {
    val color = when (leg.status) {
        TakeProfitStageStatus.FULLY_FILLED -> BullEmerald
        TakeProfitStageStatus.PARTIALLY_FILLED -> InfoCyan
        TakeProfitStageStatus.TRIGGERED -> BinanceGold
        TakeProfitStageStatus.FAILED, TakeProfitStageStatus.CANCELLED -> BearCrimson
        TakeProfitStageStatus.PENDING -> TextSecondary
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(7.dp))
            .background(Color.White.copy(alpha = 0.03f))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "${leg.stage}  •  ${formatLifecyclePrice(leg.targetPrice)}",
                color = TextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = JetBrainsMonoFamily
            )
            if (leg.executedQty > 0.0) {
                Text(
                    text = "Filled ${formatQty(leg.executedQty)} (exchange verified)",
                    color = BullEmerald,
                    fontSize = 9.5.sp
                )
            }
        }
        V2Badge(text = leg.status.label.uppercase(), fgColor = color)
    }
}

@Composable
private fun CompactMetric(
    label: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(7.dp))
            .background(Color.White.copy(alpha = 0.03f))
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Text(text = label, color = TextMuted, fontSize = 8.5.sp, letterSpacing = 0.4.sp, maxLines = 1)
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            color = color,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = JetBrainsMonoFamily,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun formatClean(v: Double): String =
    String.format(Locale.US, if (v % 1.0 == 0.0) "%.0f" else "%.1f", v)

private fun formatQty(v: Double): String =
    when {
        v <= 0.0 -> "0"
        v >= 100.0 -> String.format(Locale.US, "%.2f", v)
        v >= 1.0 -> String.format(Locale.US, "%.3f", v)
        else -> String.format(Locale.US, "%.4f", v)
    }

private fun formatSignedUsd(v: Double): String {
    val sign = if (v >= 0.0) "+" else ""
    return "$sign$${String.format(Locale.US, "%.2f", v)}"
}

private fun formatLifecyclePrice(p: Double): String =
    when {
        p >= 1000.0 -> String.format(Locale.US, "%.2f", p)
        p >= 1.0 -> String.format(Locale.US, "%.4f", p)
        else -> String.format(Locale.US, "%.6f", p)
    }
