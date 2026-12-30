package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.TrendingDown
import androidx.compose.material.icons.filled.TrendingFlat
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.AiTargetBadgeKind
import com.example.model.AutoManagementSettings
import com.example.model.AutoManagementTargetMath
import com.example.model.ManagedPositionItem
import com.example.model.PositionTargetTrackingState
import com.example.model.TrendStatusLabel
import com.example.ui.theme.BadgeShape
import com.example.ui.theme.BearCrimson
import com.example.ui.theme.BearCrimsonContainer
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BullEmerald
import com.example.ui.theme.DeepNavyCanvas
import com.example.ui.theme.InfoCyan
import com.example.ui.theme.InfoCyanContainer
import com.example.ui.theme.MonoCaption
import com.example.ui.theme.PillShape
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalSurfaceHigh
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TileShape
import java.util.Locale

private fun fmtQty(v: Double): String = when {
    v >= 1000.0 -> String.format(Locale.US, "%.1f", v)
    v >= 10.0 -> String.format(Locale.US, "%.2f", v)
    v >= 1.0 -> String.format(Locale.US, "%.3f", v)
    v <= 0.0 -> "0"
    else -> String.format(Locale.US, "%.4f", v)
}

@Composable
fun SmartPositionCard(
    item: ManagedPositionItem,
    settings: AutoManagementSettings,
    tracking: PositionTargetTrackingState?,
    controlsEnabled: Boolean,
    initiallyExpanded: Boolean,
    reducedMotion: Boolean,
    onToggle: (Boolean) -> Unit,
    onAcknowledgeTargets: () -> Unit,
    modifier: Modifier = Modifier
) {
    val unackCount = tracking?.unacknowledgedCount ?: 0
    var expanded by rememberSaveable(item.positionKey) {
        mutableStateOf(initiallyExpanded || unackCount > 0)
    }

    val isLong = item.side.equals("LONG", ignoreCase = true)
    val sideColor = if (isLong) BullEmerald else BearCrimson
    val pnlColor = when {
        item.unrealizedPnlUsd > 0.0 -> BullEmerald
        item.unrealizedPnlUsd < 0.0 -> BearCrimson
        else -> TextSecondary
    }
    val trendStatus = remember(item) { AutoManagementTargetMath.classifyTrendStatus(item) }
    val trendColor = when (trendStatus) {
        TrendStatusLabel.STRONG, TrendStatusLabel.HEALTHY -> BullEmerald
        TrendStatusLabel.WEAKENING -> BinanceGold
        TrendStatusLabel.REVERSAL_WARNING -> BearCrimson
    }
    val warningPulse = if (trendStatus == TrendStatusLabel.REVERSAL_WARNING && !reducedMotion) {
        val t = rememberInfiniteTransition(label = "rev_warn")
        val a by t.animateFloat(
            initialValue = 0.6f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(750), RepeatMode.Reverse),
            label = "rev_alpha"
        )
        a
    } else 1f

    val exchangeGateOk = settings.globalEnabled && !settings.emergencyStop && !settings.automationPauseLock &&
        when (item.exchange) {
            com.example.model.AutoExchangeId.BINANCE -> settings.binanceEnabled
            com.example.model.AutoExchangeId.BYBIT -> settings.bybitEnabled
        }

    V2GlassCard(
        borderColor = when {
            unackCount > 0 -> InfoCyan.copy(alpha = 0.55f)
            trendStatus == TrendStatusLabel.REVERSAL_WARNING -> BearCrimson.copy(alpha = 0.45f)
            item.autoManageEnabled && exchangeGateOk -> BullEmerald.copy(alpha = 0.42f)
            else -> TerminalBorder
        },
        modifier = modifier.testTag("smart_pos_card_${item.symbol}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 1. Header: logo, symbol, side/lev, exchange, env, switch, expand toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .clickable { expanded = !expanded }
                ) {
                    CoinLogo(symbol = item.symbol, size = 32.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val (base, quote) = remember(item.symbol) { splitPerpSymbol(item.symbol) }
                            Text(
                                text = "$base/$quote",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            V2Badge(
                                text = "${item.side.uppercase()} ${item.leverage.toInt()}x",
                                fgColor = sideColor,
                                shape = BadgeShape
                            )
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            V2LiveDot(color = if (item.autoManageEnabled && exchangeGateOk) BullEmerald else TextMuted, size = 6.dp)
                            Text(
                                text = "${item.exchange.displayName} · ${item.environment.label} · ${item.syncStatus}",
                                style = MonoCaption,
                                color = TextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    V2Switch(
                        checked = item.autoManageEnabled,
                        onCheckedChange = { if (controlsEnabled) onToggle(it) },
                        useGreen = true,
                        contentDescription = "Toggle ${item.symbol} auto management",
                        modifier = Modifier
                            .alpha(if (controlsEnabled) 1f else 0.45f)
                            .testTag("pos_switch_${item.symbol}")
                    )
                    Surface(
                        color = Color.Transparent,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clickable { expanded = !expanded }
                            .testTag("pos_expand_${item.symbol}")
                    ) {
                        Icon(
                            imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (expanded) "Collapse ${item.symbol}" else "Expand ${item.symbol}",
                            tint = TextSecondary,
                            modifier = Modifier
                                .padding(10.dp)
                                .size(20.dp)
                        )
                    }
                }
            }

            // 2. Unacknowledged AI Target Alert pill (immediately visible even if collapsed)
            if (unackCount > 0) {
                Surface(
                    color = InfoCyanContainer.copy(alpha = 0.7f),
                    shape = PillShape,
                    border = BorderStroke(1.dp, InfoCyan.copy(alpha = 0.48f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .clickable { expanded = true }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = InfoCyan, modifier = Modifier.size(14.dp))
                        Text(
                            text = if (unackCount == 1) "1 new/updated AI target waiting" else "$unackCount new/updated AI targets waiting",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = InfoCyan,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = if (expanded) "Shown below" else "View",
                            style = MonoCaption,
                            color = TextPrimary
                        )
                    }
                }
            }

            // 3. AI Market Intelligence Strip
            Surface(
                color = if (trendStatus == TrendStatusLabel.REVERSAL_WARNING) {
                    BearCrimsonContainer.copy(alpha = 0.55f)
                } else {
                    DeepNavyCanvas
                },
                shape = TileShape,
                border = BorderStroke(1.dp, trendColor.copy(alpha = 0.32f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (trendStatus == TrendStatusLabel.REVERSAL_WARNING) warningPulse else 1f)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = when {
                            trendStatus == TrendStatusLabel.REVERSAL_WARNING -> Icons.Default.Warning
                            item.trendBias.equals("BULLISH", true) -> Icons.Default.TrendingUp
                            item.trendBias.equals("BEARISH", true) -> Icons.Default.TrendingDown
                            else -> Icons.Default.TrendingFlat
                        },
                        contentDescription = null,
                        tint = trendColor,
                        modifier = Modifier.size(16.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        val parts = buildList {
                            item.trendBias?.takeIf { it.isNotBlank() }?.let { add(it.uppercase()) }
                            item.trendStrength?.let { add("STR ${it.toInt()}%") }
                            item.reversalRisk?.let { add("REV ${it.toInt()}%") }
                            item.lastAiConfidencePct?.let { add("AI ${it.toInt()}%") }
                        }
                        Text(
                            text = if (parts.isNotEmpty()) parts.joinToString(" · ") else "Awaiting market intelligence sync",
                            style = MonoCaption.copy(fontWeight = FontWeight.SemiBold),
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val sub = buildString {
                            append(item.smartState?.replace('_', ' ') ?: item.lifecycleStatus)
                            item.lastAiEvaluatedAtMs?.let { append(" · ${formatCompactTimestamp(it)}") }
                        }
                        Text(text = sub, style = MonoCaption.copy(fontSize = 9.sp), color = TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    V2Badge(text = trendStatus.label, fgColor = trendColor, shape = PillShape)
                }
            }

            // 4. Key Position Info Grid + Profit Protection chips
            V2StatGrid(
                items = listOf(
                    Triple("Entry / Mark", "${formatPrice(item.entryPrice)} / ${formatPrice(item.markPrice)}", TextPrimary),
                    Triple("Unrealized PnL", String.format(Locale.US, "%+.2f USD", item.unrealizedPnlUsd), pnlColor),
                    Triple("Remaining Qty", "${fmtQty(item.confirmedRemainingQty)} / ${fmtQty(item.originalAuthorizedQty)}", TextSecondary),
                    Triple("Exchange SL", item.exchangeStopLoss?.takeIf { it > 0.0 }?.let { formatPrice(it) } ?: "MISSING", if (item.slConfirmed && item.exchangeStopLoss != null && item.exchangeStopLoss > 0.0) BullEmerald else BearCrimson)
                )
            )
            ProfitProtectionSummaryRow(item = item)

            // 5. Smart TP Targets (always visible so new AI targets & progress bars stand out clearly)
            SmartTpTargetPanel(
                item = item,
                settings = settings,
                tracking = tracking,
                reducedMotion = reducedMotion,
                onAcknowledgeTargets = onAcknowledgeTargets
            )

            // 6. Expandable Details: Smart Stop Loss Panel, Execution Status, AI Target History
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(if (reducedMotion) 0 else 220)) + fadeIn(tween(if (reducedMotion) 0 else 180)),
                exit = shrinkVertically(tween(if (reducedMotion) 0 else 180)) + fadeOut(tween(if (reducedMotion) 0 else 140))
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    HorizontalDivider(color = TerminalBorder, thickness = 1.dp)

                    SmartStopLossPanel(
                        item = item,
                        slSnapshot = tracking?.snapshotFor("SL"),
                        reducedMotion = reducedMotion
                    )

                    if (!item.lastExecutionMessage.isNullOrBlank()) {
                        Surface(
                            color = TerminalSurfaceHigh,
                            shape = TileShape,
                            border = BorderStroke(1.dp, TerminalBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(
                                    text = "LAST EXECUTION · ${item.lastExecutionStatus ?: "INFO"}",
                                    style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                                    color = if (item.lastExecutionStatus.equals("CONFIRMED", true)) BullEmerald else BinanceGold
                                )
                                Text(
                                    text = item.lastExecutionMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                            }
                        }
                    }

                    // Advanced real telemetry row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = buildString {
                                append("Plan v${item.smartPlanVersion}")
                                item.profitProtectionScore?.let { append(" · Prot ${it.toInt()}%") }
                                item.dataConfidenceScore?.let { append(" · Data ${it.toInt()}%") }
                            },
                            style = MonoCaption,
                            color = TextMuted
                        )
                        Text(
                            text = "Sync ${formatCompactTimestamp(item.lastReconciledAtMs)}",
                            style = MonoCaption,
                            color = TextMuted
                        )
                    }

                    // Per-position real target change history (last 5 entries)
                    val recentChanges = tracking?.history.orEmpty().take(5)
                    if (recentChanges.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "Recent AI Target Updates",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = TextSecondary
                            )
                            recentChanges.forEach { rec ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = buildString {
                                            append("${rec.stage} ")
                                            if (rec.previousPrice != null) {
                                                append("${formatPrice(rec.previousPrice)} → ")
                                            }
                                            append(formatPrice(rec.newPrice))
                                        },
                                        style = MonoCaption,
                                        color = if (rec.badgeKind == AiTargetBadgeKind.NEW_TARGET || rec.badgeKind == AiTargetBadgeKind.UPDATED_TARGET) InfoCyan else TextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = "${if (rec.exchangeConfirmed) "CONFIRMED" else "AI"} · ${formatCompactTimestamp(rec.updatedAtMs)}",
                                        style = MonoCaption.copy(fontSize = 9.sp),
                                        color = if (rec.exchangeConfirmed) BullEmerald else TextMuted
                                    )
                                }
                            }
                        }
                    }

                    if (!exchangeGateOk && item.autoManageEnabled) {
                        Text(
                            text = "Paused by Global or ${item.exchange.displayName} master switch.",
                            style = MonoCaption,
                            color = BinanceGold
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ClosedPositionSummaryCard(
    item: ManagedPositionItem,
    modifier: Modifier = Modifier
) {
    val sideColor = if (item.side.equals("LONG", ignoreCase = true)) BullEmerald else BearCrimson
    V2GlassCard(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    CoinLogo(symbol = item.symbol, size = 30.dp)
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val (base, quote) = remember(item.symbol) { splitPerpSymbol(item.symbol) }
                            Text(
                                text = "$base/$quote",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = TextPrimary
                            )
                            V2Badge(text = "${item.side} ${item.leverage.toInt()}x", fgColor = sideColor)
                            V2Badge(text = item.exchange.displayName, fgColor = BinanceGold)
                        }
                        Text(
                            text = "${item.environment.label} · ${item.positionMode.replace('_', ' ')}",
                            style = MonoCaption,
                            color = TextMuted
                        )
                    }
                }
                V2Badge(text = "CLOSED", fgColor = TextSecondary, shape = PillShape)
            }

            V2StatGrid(
                items = listOf(
                    Triple("Entry Price", formatPrice(item.entryPrice), TextPrimary),
                    Triple("Close / Mark", formatPrice(item.markPrice), TextPrimary),
                    Triple("Original Qty", fmtQty(item.originalAuthorizedQty), TextSecondary),
                    Triple(
                        "Realized PnL",
                        if (item.realizedPnlUsd != 0.0) {
                            String.format(Locale.US, "%+.2f USD", item.realizedPnlUsd)
                        } else {
                            "Settled"
                        },
                        if (item.realizedPnlUsd > 0.0) BullEmerald
                        else if (item.realizedPnlUsd < 0.0) BearCrimson
                        else TextSecondary
                    )
                )
            )
        }
    }
}
