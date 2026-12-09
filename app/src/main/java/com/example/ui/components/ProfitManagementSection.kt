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
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import com.example.model.DynamicProfitTarget
import com.example.model.MonitoredPositionState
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
    modifier: Modifier = Modifier
) {
    var showClosedHistory by remember { mutableStateOf(false) }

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
                            contentDescription = "AI Profit Guidance",
                            tint = BinanceGold,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "AI Profit Management",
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
                                    imageVector = Icons.Default.Visibility,
                                    contentDescription = "Read-only guidance mode",
                                    tint = InfoCyan,
                                    modifier = Modifier.size(11.dp)
                                )
                                Text(
                                    text = "READ-ONLY AI GUIDANCE",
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
                                "Add read-only Bybit credentials in Bot Config to monitor live manual or auto positions with dynamic targets, fee-aware break-even, and reversal warnings. Existing Tracked Trades remain untouched."
                            } else {
                                "Live Bybit positions (auto or manual, one-way or hedge) appear here automatically with real-time AI exit guidance. FuturePlus never alters exchange orders."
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

            // SECTION D: Profit Protection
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
                            text = "Profit Protection (Manual Exchange Control)",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = TextPrimary
                        )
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
                            "Last AI SL",
                            position.trailingStopAdvice?.lastSuggestedSl?.let { formatPrice(it) } ?: "—"
                        )
                        MetricMiniColumn(
                            "New AI SL",
                            position.trailingStopAdvice?.newSuggestedSl?.let { formatPrice(it) } ?: "—",
                            valueColor = GuidanceBullGreen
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
