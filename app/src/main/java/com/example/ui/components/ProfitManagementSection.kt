package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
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
import com.example.model.AdaptiveRunnerState
import com.example.model.AdaptiveTp1Decision
import com.example.model.BreakEvenTier
import com.example.model.ProfitConfirmationStatus
import com.example.model.DynamicProfitTarget
import com.example.model.ExecutionAuditRecord
import com.example.model.MonitoredPositionState
import com.example.model.PendingConfirmationRecommendation
import com.example.model.PositionOriginKind
import com.example.model.ProfitExitAction
import com.example.model.ProfitGuidanceAlertPreferences
import com.example.model.ProfitLifecycleState
import com.example.model.ProfitPositionSide
import com.example.model.ReversalExitTier
import com.example.model.TargetExecutionStatus
import com.example.ui.theme.BadgeShape
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BinanceGoldContainer
import com.example.ui.theme.CardShape
import com.example.ui.theme.DeepNavyCanvas
import com.example.ui.theme.InfoCyan
import com.example.ui.theme.MonoCaption
import com.example.ui.theme.MonoMetric
import com.example.ui.theme.OrangeEma
import com.example.ui.theme.PillShape
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalSurface
import com.example.ui.theme.TerminalSurfaceHigh
import com.example.ui.theme.TerminalSurfaceHighest
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TileShape
import java.util.Locale
import kotlin.math.abs

private val GuidanceBullGreen = Color(0xFF00A86B)
private val GuidanceBearRed = Color(0xFFF00018)
private val GuidanceNeutralGray = Color(0xFF6B7280)
private val GuidanceAmberWarn = Color(0xFFF59E0B)

@Composable
fun ProfitManagementSection(
    activePositions: List<MonitoredPositionState>,
    closedPositions: List<MonitoredPositionState>,
    alertPreferences: ProfitGuidanceAlertPreferences,
    isRefreshing: Boolean,
    lastSyncMillis: Long,
    errorMessage: String?,
    hasExchangeCredentials: Boolean,
    onRefreshClick: () -> Unit,
    onToggleAlerts: () -> Unit,
    onOpenSymbolChart: (String) -> Unit,
    modifier: Modifier = Modifier,
    pendingConfirmations: List<PendingConfirmationRecommendation> = emptyList(),
    executionAudits: List<ExecutionAuditRecord> = emptyList(),
    isActionExecuting: Boolean = false,
    onConfirmAction: (String) -> Unit = {},
    onRejectAction: (String) -> Unit = {}
) {
    var showClosedHistory by remember { mutableStateOf(false) }
    var showExecutionAudits by remember { mutableStateOf(false) }
    val activePendingConfirmations = remember(pendingConfirmations) {
        pendingConfirmations.filter { it.status == ProfitConfirmationStatus.PENDING }
    }

    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, BinanceGold.copy(alpha = 0.35f)),
        shape = CardShape,
        modifier = modifier
            .fillMaxWidth()
            .testTag("profit_management_section")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = "Adaptive AI Profit Management",
                            tint = BinanceGold,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Adaptive AI Profit Management",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                            color = TextPrimary
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(top = 2.dp)
                    ) {
                        Surface(
                            color = InfoCyan.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, InfoCyan.copy(alpha = 0.38f)),
                            shape = PillShape
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Gavel,
                                    contentDescription = "User confirmation required for execution",
                                    tint = InfoCyan,
                                    modifier = Modifier.size(11.dp)
                                )
                                Text(
                                    text = "ADAPTIVE AI • USER-CONFIRMED",
                                    style = MonoCaption.copy(fontSize = 9.5.sp, fontWeight = FontWeight.Bold),
                                    color = InfoCyan
                                )
                            }
                        }
                        if (lastSyncMillis > 0L) {
                            Text(
                                text = "Sync ${formatClockTime(lastSyncMillis)}",
                                style = MonoCaption.copy(fontSize = 10.sp),
                                color = TextMuted
                            )
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onToggleAlerts,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("profit_guidance_alerts_toggle")
                    ) {
                        Icon(
                            imageVector = if (alertPreferences.enabled) {
                                Icons.Default.NotificationsActive
                            } else {
                                Icons.Default.NotificationsOff
                            },
                            contentDescription = if (alertPreferences.enabled) {
                                "Disable AI profit guidance notifications"
                            } else {
                                "Enable AI profit guidance notifications"
                            },
                            tint = if (alertPreferences.enabled) BinanceGold else TextMuted
                        )
                    }
                    IconButton(
                        onClick = onRefreshClick,
                        enabled = !isRefreshing,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("profit_guidance_refresh_button")
                    ) {
                        if (isRefreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = BinanceGold
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Refresh live Bybit positions for AI profit guidance",
                                tint = BinanceGold
                            )
                        }
                    }
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                Surface(
                    color = GuidanceAmberWarn.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, GuidanceAmberWarn.copy(alpha = 0.45f)),
                    shape = TileShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("profit_guidance_error_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = "Exchange sync warning",
                            tint = GuidanceAmberWarn,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            if (activePendingConfirmations.isNotEmpty()) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.testTag("user_confirmation_center")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Gavel,
                            contentDescription = "User Confirmation Center",
                            tint = BinanceGold,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "User Confirmation Center (${activePendingConfirmations.size})",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.ExtraBold),
                            color = BinanceGold
                        )
                    }
                    activePendingConfirmations.forEach { conf ->
                        ConfirmationActionCard(
                            recommendation = conf,
                            isExecuting = isActionExecuting,
                            onConfirm = { onConfirmAction(conf.confirmationId) },
                            onReject = { onRejectAction(conf.confirmationId) }
                        )
                    }
                }
            }

            if (activePositions.isEmpty()) {
                Surface(
                    color = DeepNavyCanvas,
                    border = BorderStroke(1.dp, TerminalBorder),
                    shape = TileShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("profit_guidance_empty_state")
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = if (!hasExchangeCredentials) {
                                "Connect Bybit API Keys in Bot Config"
                            } else {
                                "No Open Exchange Positions"
                            },
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = TextPrimary
                        )
                        Text(
                            text = if (!hasExchangeCredentials) {
                                "Add Bybit V5 credentials in Bot Config to monitor live manual or auto positions with Adaptive TP1, Adaptive Profit Runner, and user-confirmed Break-Even & Trailing Stop controls."
                            } else {
                                "Live Bybit positions (auto or manual, one-way or hedge) appear here with Adaptive TP1, Runner Continuation, and Break-Even recommendations. Every exchange action requires your explicit confirmation."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }
                }
            } else {
                activePositions.forEach { pos ->
                    ProfitGuidancePositionCard(
                        position = pos,
                        onOpenSymbolChart = { onOpenSymbolChart(pos.symbol) }
                    )
                }
            }

            if (executionAudits.isNotEmpty()) {
                Surface(
                    color = TerminalSurfaceHigh,
                    border = BorderStroke(1.dp, TerminalBorder),
                    shape = TileShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(TileShape)
                        .clickable { showExecutionAudits = !showExecutionAudits }
                        .testTag("profit_execution_audits_toggle")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = "Confirmed execution history",
                                tint = GuidanceBullGreen,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "Confirmed Execution Audits (${executionAudits.size})",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = TextSecondary
                            )
                        }
                        Icon(
                            imageVector = if (showExecutionAudits) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = "Toggle execution audits",
                            tint = TextSecondary
                        )
                    }
                }
                AnimatedVisibility(visible = showExecutionAudits) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        executionAudits.take(10).forEach { audit ->
                            val statusColor = if (audit.status == ProfitConfirmationStatus.EXECUTED_VERIFIED) {
                                GuidanceBullGreen
                            } else {
                                GuidanceBearRed
                            }
                            Surface(
                                color = DeepNavyCanvas,
                                border = BorderStroke(1.dp, statusColor.copy(alpha = 0.4f)),
                                shape = TileShape,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "${audit.symbol} ${audit.side.label} • ${audit.actionType.label}",
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                            color = TextPrimary
                                        )
                                        GuidanceBadge(text = audit.status.label, color = statusColor)
                                    }
                                    val detailText = buildString {
                                        audit.filledQty?.let { append("Fill: ${String.format(Locale.US, "%.4f", it)} ") }
                                        audit.avgFillPrice?.let { append("@ ${formatPrice(it)} ") }
                                        audit.requestedSl?.let { append("SL: ${formatPrice(it)} ") }
                                        audit.exchangeOrderId?.let { append("Order: ${it.take(12)} ") }
                                        audit.failureReason?.let { append(it) }
                                    }.trim()
                                    if (detailText.isNotBlank()) {
                                        Text(
                                            text = detailText,
                                            style = MonoCaption.copy(fontSize = 10.sp),
                                            color = TextSecondary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (closedPositions.isNotEmpty()) {
                Surface(
                    color = TerminalSurfaceHigh,
                    border = BorderStroke(1.dp, TerminalBorder),
                    shape = TileShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(TileShape)
                        .clickable { showClosedHistory = !showClosedHistory }
                        .testTag("profit_guidance_closed_toggle")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.History,
                                contentDescription = "Closed guidance history",
                                tint = TextSecondary,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "Closed Exchange Positions (${closedPositions.size})",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = TextSecondary
                            )
                        }
                        Icon(
                            imageVector = if (showClosedHistory) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = "Toggle closed exchange positions",
                            tint = TextSecondary
                        )
                    }
                }

                AnimatedVisibility(visible = showClosedHistory) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        closedPositions.take(10).forEach { closed ->
                            val pnlColor = if (closed.accumulatedRealizedPnlUsd >= 0.0) GuidanceBullGreen else GuidanceBearRed
                            Surface(
                                color = DeepNavyCanvas,
                                border = BorderStroke(1.dp, TerminalBorder),
                                shape = TileShape,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text(
                                            text = "${closed.symbol} ${closed.side.label} (${closed.originKind.label})",
                                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                            color = TextPrimary
                                        )
                                        Text(
                                            text = "Closed ${formatClockTime(closed.closedAtMillis ?: closed.lastAnalysisTimestampMillis)} • Entry ${formatPrice(closed.snapshot.avgEntryPrice)}",
                                            style = MonoCaption.copy(fontSize = 10.sp),
                                            color = TextMuted
                                        )
                                    }
                                    Text(
                                        text = formatSignedGuidanceUsd(closed.accumulatedRealizedPnlUsd),
                                        style = MonoMetric.copy(fontWeight = FontWeight.Bold),
                                        color = pnlColor
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfitGuidancePositionCard(
    position: MonitoredPositionState,
    onOpenSymbolChart: () -> Unit
) {
    var historyExpanded by remember { mutableStateOf(false) }

    val sideColor = if (position.side == ProfitPositionSide.LONG) GuidanceBullGreen else GuidanceBearRed
    val netColor = if (position.metrics.estimatedNetUnrealizedPnlUsd >= 0.0) GuidanceBullGreen else GuidanceBearRed
    val actionColor = resolveActionColor(position.exitDecision.primaryAction)
    val ageMinutes = ((System.currentTimeMillis() - position.openedAtMillis).coerceAtLeast(0L) / 60_000L)
    val ageLabel = when {
        ageMinutes < 60L -> "${ageMinutes}m"
        ageMinutes < 1440L -> "${ageMinutes / 60L}h ${ageMinutes % 60L}m"
        else -> "${ageMinutes / 1440L}d ${(ageMinutes % 1440L) / 60L}h"
    }

    Surface(
        color = DeepNavyCanvas,
        border = BorderStroke(1.dp, actionColor.copy(alpha = 0.48f)),
        shape = CardShape,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("profit_guidance_card_${position.symbol}_${position.positionIdx}")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // SECTION A: Position Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = position.symbol,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                            color = TextPrimary,
                            modifier = Modifier.clickable(onClick = onOpenSymbolChart)
                        )
                        GuidanceBadge(
                            text = "${position.side.label} ${position.snapshot.leverage.toInt()}x",
                            color = sideColor
                        )
                        GuidanceBadge(
                            text = when (position.originKind) {
                                PositionOriginKind.FUTUREPLUS_AUTO_MATCHED -> "AUTO"
                                PositionOriginKind.MANUAL_EXCHANGE -> "MANUAL"
                                PositionOriginKind.UNKNOWN_EXTERNAL -> "EXTERNAL"
                            },
                            color = if (position.originKind == PositionOriginKind.FUTUREPLUS_AUTO_MATCHED) BinanceGold else InfoCyan
                        )
                        if (position.positionIdx != 0) {
                            GuidanceBadge(
                                text = "HEDGE #${position.positionIdx}",
                                color = TextSecondary
                            )
                        }
                    }
                    Text(
                        text = "${position.lifecycleState.label} • Age $ageLabel",
                        style = MonoCaption.copy(fontSize = 10.sp),
                        color = TextMuted,
                        modifier = Modifier.padding(top = 3.dp)
                    )
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = formatSignedGuidanceUsd(position.metrics.estimatedNetUnrealizedPnlUsd),
                        style = MonoMetric.copy(fontWeight = FontWeight.ExtraBold, fontSize = 15.sp),
                        color = netColor
                    )
                    Text(
                        text = "Gross ${formatSignedGuidanceUsd(position.metrics.grossUnrealizedPnlUsd)} (${String.format(Locale.US, "%+.2f", position.metrics.currentRMultiple)}R)",
                        style = MonoCaption.copy(fontSize = 10.sp),
                        color = TextSecondary
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                MetricMiniColumn("Entry", formatPrice(position.snapshot.avgEntryPrice))
                MetricMiniColumn("Current", formatPrice(position.snapshot.effectiveMarketPrice))
                MetricMiniColumn("Qty", String.format(Locale.US, "%.4f", position.snapshot.size))
                MetricMiniColumn("Net ROE", String.format(Locale.US, "%+.1f%%", position.metrics.netRoePct), valueColor = netColor)
            }

            HorizontalDivider(color = TerminalBorder)

            // SECTION B: AI Guidance
            Surface(
                color = actionColor.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, actionColor.copy(alpha = 0.50f)),
                shape = TileShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("profit_guidance_action_banner_${position.symbol}")
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            GuidanceBadge(
                                text = position.exitDecision.primaryAction.label,
                                color = actionColor
                            )
                            Text(
                                text = if (position.exitDecision.isReliableData) {
                                    "${position.exitDecision.confidencePct}% conf"
                                } else {
                                    "STALE / UNAVAILABLE"
                                },
                                style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                                color = if (position.exitDecision.isReliableData) TextSecondary else GuidanceAmberWarn
                            )
                        }
                        if (!position.isExchangeConnected || position.staleReason != null) {
                            GuidanceBadge(
                                text = if (!position.isExchangeConnected) "DISCONNECTED" else "STALE",
                                color = GuidanceAmberWarn
                            )
                        }
                    }

                    Text(
                        text = position.exitDecision.headline,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.ExtraBold),
                        color = TextPrimary
                    )
                    Text(
                        text = position.exitDecision.explanation,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                    position.exitDecision.evidenceBullets.take(3).forEach { bullet ->
                        Text(
                            text = "• $bullet",
                            style = MonoCaption.copy(fontSize = 10.5.sp),
                            color = TextPrimary.copy(alpha = 0.88f)
                        )
                    }
                    Text(
                        text = "Next Trigger: ${position.exitDecision.nextTriggerCondition}",
                        style = MonoCaption.copy(fontSize = 10.sp),
                        color = BinanceGold
                    )
                }
            }

            // SECTION C: Profit Targets (TP1-TP3)
            if (position.targets.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Dynamic Profit Targets (Advisory Only)",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary
                    )
                    position.targets.forEach { target ->
                        TargetRow(target = target)
                    }
                    position.partialPlan?.let { plan ->
                        Text(
                            text = plan.note,
                            style = MonoCaption.copy(fontSize = 10.sp),
                            color = TextMuted
                        )
                    }
                }
            }

            // SECTION C2: Adaptive TP1 & Adaptive Profit Runner Status
            if (position.adaptiveTp1Assessment != null || position.adaptiveRunnerAssessment != null || position.tp1Completed) {
                Surface(
                    color = TerminalSurface,
                    border = BorderStroke(1.dp, BinanceGold.copy(alpha = 0.35f)),
                    shape = TileShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("adaptive_runner_panel_${position.symbol}")
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.TrendingUp,
                                    contentDescription = "Adaptive TP1 & Profit Runner",
                                    tint = BinanceGold,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "Adaptive TP1 & Profit Runner",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = TextPrimary
                                )
                            }
                            GuidanceBadge(
                                text = if (position.tp1Completed) "TP1 COMPLETED" else "TP1 ADAPTIVE",
                                color = if (position.tp1Completed) GuidanceBullGreen else InfoCyan
                            )
                        }

                        position.adaptiveTp1Assessment?.let { tp1 ->
                            val tp1Color = when (tp1.decision) {
                                AdaptiveTp1Decision.COMPLETED_LOCKED,
                                AdaptiveTp1Decision.HOLD_FOR_EXPANSION -> GuidanceBullGreen
                                AdaptiveTp1Decision.TAKE_PARTIAL_TP1 -> BinanceGold
                                AdaptiveTp1Decision.HOLD_AND_MOVE_SL_INSTEAD -> InfoCyan
                                AdaptiveTp1Decision.FULL_EXIT_SMALL_POSITION -> GuidanceBearRed
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "TP1: ${tp1.decision.label}",
                                    style = MonoCaption.copy(fontSize = 10.5.sp, fontWeight = FontWeight.Bold),
                                    color = tp1Color
                                )
                                Text(
                                    text = if (tp1.adjustedCloseQty > 0.0) {
                                        "${tp1.recommendedClosePct.toInt()}% (${String.format(Locale.US, "%.4f", tp1.adjustedCloseQty)}) • Net ${formatSignedGuidanceUsd(tp1.estimatedNetPnlUsd)}"
                                    } else {
                                        tp1.smallPositionAlternative ?: "Target ${formatPrice(tp1.tp1Price)}"
                                    },
                                    style = MonoCaption.copy(fontSize = 10.sp),
                                    color = TextSecondary
                                )
                            }
                        }

                        val runner = position.adaptiveRunnerAssessment
                        if (runner != null && runner.isActive) {
                            val runnerColor = when (runner.runnerState) {
                                AdaptiveRunnerState.STRONG_CONTINUATION,
                                AdaptiveRunnerState.HEALTHY_CONTINUATION -> GuidanceBullGreen
                                AdaptiveRunnerState.MOMENTUM_WEAKENING -> GuidanceAmberWarn
                                AdaptiveRunnerState.REVERSAL_WARNING -> OrangeEma
                                AdaptiveRunnerState.CONFIRMED_STRUCTURAL_REVERSAL,
                                AdaptiveRunnerState.TRADE_THESIS_INVALIDATED -> GuidanceBearRed
                            }
                            HorizontalDivider(color = TerminalBorder.copy(alpha = 0.6f))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                GuidanceBadge(
                                    text = runner.runnerState.uiStatusTitle,
                                    color = runnerColor
                                )
                                Text(
                                    text = "ROI ${String.format(Locale.US, "%+.1f%%", runner.currentRoiPct)} (Peak ${String.format(Locale.US, "%+.1f%%", runner.highestObservedRoiPct)})",
                                    style = MonoCaption.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                                    color = runnerColor
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                MetricMiniColumn("Runner Qty", "${String.format(Locale.US, "%.4f", runner.remainingQty)} (${runner.remainingRatioPct.toInt()}%)")
                                MetricMiniColumn("Runner Net", formatSignedGuidanceUsd(runner.runnerNetUnrealizedPnlUsd), valueColor = netColor)
                                MetricMiniColumn("Peak Since TP1", formatPrice(runner.peakPriceSinceTp1))
                            }
                            Text(
                                text = runner.rationale,
                                style = MonoCaption.copy(fontSize = 10.sp),
                                color = TextSecondary
                            )
                        } else {
                            Text(
                                text = "Profit Runner: Standby — activates automatically after Adaptive TP1 executes.",
                                style = MonoCaption.copy(fontSize = 10.sp),
                                color = TextMuted
                            )
                        }
                    }
                }
            }

            // SECTION D: Profit Protection (3-Tier Break-Even + Adaptive Trailing)
            Surface(
                color = TerminalSurface,
                border = BorderStroke(1.dp, TerminalBorder),
                shape = TileShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = "Profit protection levels",
                                tint = BinanceGold,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "Profit Protection (User-Confirmed)",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = TextPrimary
                            )
                        }
                        position.trailingStopAdvice?.let { trail ->
                            GuidanceBadge(text = trail.selectedMethod.name, color = InfoCyan)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        MetricMiniColumn(
                            "Exchange SL",
                            position.snapshot.exchangeStopLoss?.let { formatPrice(it) } ?: "None",
                            valueColor = if (position.snapshot.exchangeStopLoss == null) GuidanceAmberWarn else TextPrimary
                        )
                        MetricMiniColumn(
                            "Net Break-Even",
                            position.breakEvenAdvice?.let { formatPrice(it.netBreakEvenPrice) } ?: "—",
                            valueColor = InfoCyan
                        )
                        MetricMiniColumn(
                            "Profit-Lock SL",
                            position.breakEvenAdvice?.profitLockPrice?.let { formatPrice(it) } ?: "—",
                            valueColor = GuidanceBullGreen
                        )
                        MetricMiniColumn(
                            "New AI SL",
                            position.trailingStopAdvice?.newSuggestedSl?.let { formatPrice(it) } ?: "—",
                            valueColor = GuidanceBullGreen
                        )
                    }

                    position.breakEvenAdvice?.let { be ->
                        val tierLabel = if (be.tier != BreakEvenTier.NONE) be.tier.label else "Waiting for BE Trigger"
                        Text(
                            text = "BE Tier: $tierLabel • Raw Entry ${formatPrice(be.entryOnlyBreakEvenPrice)} vs Net BE ${formatPrice(be.netBreakEvenPrice)} (Fees+Fund ~$$${String.format(Locale.US, "%.2f", be.estimatedFeesAndFundingUsd)})",
                            style = MonoCaption.copy(fontSize = 9.5.sp),
                            color = TextSecondary
                        )
                    }

                    position.trailingStopAdvice?.estProtectedNetProfitUsd?.let { floorUsd ->
                        Text(
                            text = "Protected Profit Floor Est.: ${formatSignedGuidanceUsd(floorUsd)} (${position.trailingStopAdvice.structuralAnchorLabel})",
                            style = MonoCaption.copy(fontSize = 10.sp),
                            color = if (floorUsd >= 0.0) GuidanceBullGreen else TextSecondary
                        )
                    }

                    position.trailingStopAdvice?.slRiskWarning?.let { warn ->
                        Text(
                            text = "Warning: $warn",
                            style = MonoCaption.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                            color = GuidanceAmberWarn
                        )
                    }
                }
            }

            // SECTION E: Trend & Reversal Condition
            if (position.trendHealth != null || position.reversalAssessment != null) {
                Surface(
                    color = TerminalSurface,
                    border = BorderStroke(1.dp, TerminalBorder),
                    shape = TileShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Trend & Reversal Condition",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = TextPrimary
                            )
                            position.reversalAssessment?.let { rev ->
                                val revColor = when (rev.tier) {
                                    ReversalExitTier.NORMAL_PULLBACK -> GuidanceBullGreen
                                    ReversalExitTier.MOMENTUM_WEAKENING -> GuidanceAmberWarn
                                    ReversalExitTier.EARLY_REVERSAL_WARNING -> OrangeEma
                                    ReversalExitTier.REVERSAL_CONFIRMED,
                                    ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED -> GuidanceBearRed
                                }
                                GuidanceBadge(text = rev.tier.label, color = revColor)
                            }
                        }

                        position.trendHealth?.let { health ->
                            Text(
                                text = health.summary,
                                style = MonoCaption.copy(fontSize = 10.5.sp),
                                color = TextSecondary
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                health.timeframeConditions.forEach { tf ->
                                    GuidanceBadge(
                                        text = "${tf.timeframeCode}: ${if (tf.isAlignedWithPosition) "Aligned" else "Opposing"}",
                                        color = if (tf.isAlignedWithPosition) GuidanceBullGreen else GuidanceAmberWarn
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // SECTION F: Guidance History (Expandable)
            if (position.guidanceHistory.isNotEmpty()) {
                Surface(
                    color = TerminalSurfaceHigh,
                    border = BorderStroke(1.dp, TerminalBorder),
                    shape = TileShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(TileShape)
                        .clickable { historyExpanded = !historyExpanded }
                        .testTag("profit_guidance_history_toggle_${position.symbol}")
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Guidance History (${position.guidanceHistory.size})",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = TextSecondary
                            )
                            Icon(
                                imageVector = if (historyExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = "Toggle guidance history",
                                tint = TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        AnimatedVisibility(visible = historyExpanded) {
                            Column(
                                modifier = Modifier.padding(top = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                position.guidanceHistory.take(15).forEach { h ->
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(DeepNavyCanvas, RoundedCornerShape(6.dp))
                                            .padding(8.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = "${h.previousAction?.label ?: "INIT"} -> ${h.newAction.label}",
                                                style = MonoCaption.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                                                color = TextPrimary
                                            )
                                            Text(
                                                text = "${formatPrice(h.triggerPrice)} • ${formatClockTime(h.timestampMillis)}",
                                                style = MonoCaption.copy(fontSize = 9.5.sp),
                                                color = TextMuted
                                            )
                                        }
                                        Text(
                                            text = h.reason,
                                            style = MonoCaption.copy(fontSize = 10.sp),
                                            color = TextSecondary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TargetRow(target: DynamicProfitTarget) {
    val statusColor = when (target.status) {
        TargetExecutionStatus.PARTIALLY_BOOKED_CONFIRMED -> GuidanceBullGreen
        TargetExecutionStatus.REACHED_UNCONFIRMED -> BinanceGold
        TargetExecutionStatus.APPROACHING -> InfoCyan
        TargetExecutionStatus.BYPASSED_OR_REPLACED -> GuidanceAmberWarn
        TargetExecutionStatus.PENDING -> GuidanceNeutralGray
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(TerminalSurfaceHighest.copy(alpha = 0.45f), TileShape)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "TP${target.tpIndex} • ${formatPrice(target.targetPrice)} (${target.suggestedBookPct.toInt()}%)",
                style = MonoMetric.copy(fontWeight = FontWeight.Bold, fontSize = 12.sp),
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            GuidanceBadge(text = target.status.label, color = statusColor)
        }
        LinearProgressIndicator(
            progress = { target.progressRatio.toFloat().coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(PillShape),
            color = statusColor,
            trackColor = TerminalBorder
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "${target.rationale} • ${String.format(Locale.US, "%.2f", target.netRiskReward)}R",
                style = MonoCaption.copy(fontSize = 9.5.sp),
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Est. ${formatSignedGuidanceUsd(target.estNetProfitAtTargetUsd)}",
                style = MonoCaption.copy(fontSize = 9.5.sp),
                color = GuidanceBullGreen
            )
        }
    }
}

@Composable
private fun MetricMiniColumn(
    label: String,
    value: String,
    valueColor: Color = TextPrimary
) {
    Column {
        Text(
            text = label,
            style = MonoCaption.copy(fontSize = 9.5.sp),
            color = TextMuted
        )
        Text(
            text = value,
            style = MonoMetric.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Bold),
            color = valueColor
        )
    }
}

@Composable
private fun GuidanceBadge(text: String, color: Color) {
    Surface(
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f)),
        shape = BadgeShape
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.ExtraBold,
                fontSize = 9.5.sp
            ),
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun ConfirmationActionCard(
    recommendation: PendingConfirmationRecommendation,
    isExecuting: Boolean,
    onConfirm: () -> Unit,
    onReject: () -> Unit
) {
    val sideColor = if (recommendation.side == ProfitPositionSide.LONG) GuidanceBullGreen else GuidanceBearRed
    val remainingSec = ((recommendation.expiresAtMillis - System.currentTimeMillis()).coerceAtLeast(0L) / 1000L)
    val expiryLabel = if (remainingSec >= 60L) "${remainingSec / 60L}m ${remainingSec % 60L}s" else "${remainingSec}s"

    Surface(
        color = DeepNavyCanvas,
        border = BorderStroke(1.2.dp, BinanceGold.copy(alpha = 0.7f)),
        shape = CardShape,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("confirmation_action_card_${recommendation.confirmationId}")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    GuidanceBadge(text = recommendation.actionType.label, color = BinanceGold)
                    GuidanceBadge(text = "${recommendation.symbol} ${recommendation.side.label}", color = sideColor)
                }
                Text(
                    text = "Expires $expiryLabel",
                    style = MonoCaption.copy(fontSize = 10.sp),
                    color = TextMuted
                )
            }

            Text(
                text = recommendation.title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                color = TextPrimary
            )
            Text(
                text = recommendation.reason,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                recommendation.proposedOrderQty?.let { qty ->
                    MetricMiniColumn("Order Qty", String.format(Locale.US, "%.4f", qty), valueColor = BinanceGold)
                }
                recommendation.proposedClosePct?.let { pct ->
                    MetricMiniColumn("Close %", "${pct.toInt()}%")
                }
                recommendation.remainingQtyAfterAction?.let { rem ->
                    MetricMiniColumn("Runner Remain", String.format(Locale.US, "%.4f", rem))
                }
                recommendation.proposedStopLoss?.let { sl ->
                    MetricMiniColumn("Proposed SL", formatPrice(sl), valueColor = InfoCyan)
                }
                recommendation.currentExchangeStopLoss?.let { curSl ->
                    MetricMiniColumn("Current SL", formatPrice(curSl))
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                recommendation.estimatedGrossPnlUsd?.let { gross ->
                    MetricMiniColumn("Est. Gross", formatSignedGuidanceUsd(gross))
                }
                recommendation.estimatedFeesAndFundingUsd?.let { fees ->
                    MetricMiniColumn("Est. Fees", "-$${String.format(Locale.US, "%.2f", abs(fees))}", valueColor = GuidanceAmberWarn)
                }
                recommendation.estimatedNetPnlUsd?.let { net ->
                    MetricMiniColumn(
                        "Est. Net PnL",
                        formatSignedGuidanceUsd(net),
                        valueColor = if (net >= 0.0) GuidanceBullGreen else GuidanceBearRed
                    )
                }
                recommendation.expectedNetRr?.let { rr ->
                    MetricMiniColumn("Net R:R", "${String.format(Locale.US, "%.2f", rr)}R")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onConfirm,
                    enabled = !isExecuting,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BinanceGold,
                        contentColor = Color(0xFF0A0D12)
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag("confirm_action_button_${recommendation.confirmationId}")
                ) {
                    if (isExecuting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Color(0xFF0A0D12)
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = "Confirm action on Bybit",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "CONFIRM ACTION",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.ExtraBold)
                        )
                    }
                }

                OutlinedButton(
                    onClick = onReject,
                    enabled = !isExecuting,
                    border = BorderStroke(1.dp, TerminalBorder),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("reject_action_button_${recommendation.confirmationId}")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Reject recommendation",
                        tint = TextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "REJECT",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = TextSecondary
                    )
                }
            }
        }
    }
}

private fun resolveActionColor(action: ProfitExitAction): Color {
    return when (action) {
        ProfitExitAction.HOLD,
        ProfitExitAction.CONSIDER_TRAILING_STOP,
        ProfitExitAction.CONSIDER_BREAK_EVEN,
        ProfitExitAction.BOOK_PARTIAL_PROFIT,
        ProfitExitAction.PREPARE_PARTIAL_PROFIT -> GuidanceBullGreen
        ProfitExitAction.HOLD_WITH_CAUTION,
        ProfitExitAction.PROTECT_PROFIT -> GuidanceAmberWarn
        ProfitExitAction.REVERSAL_WARNING,
        ProfitExitAction.CONSIDER_EXIT,
        ProfitExitAction.EXIT_RECOMMENDED -> GuidanceBearRed
        ProfitExitAction.NO_GUIDANCE_DATA_UNAVAILABLE -> GuidanceNeutralGray
    }
}

private fun formatSignedGuidanceUsd(value: Double): String {
    val sign = if (value >= 0.0) "+" else "-"
    return "$sign$${String.format(Locale.US, "%.2f", abs(value))}"
}
