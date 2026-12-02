package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.analysis.TradeTrackingEngine
import com.example.model.ReversalDirection
import com.example.model.ReversalRiskLevel
import com.example.model.TrackedTradeRecord
import com.example.model.TrackingConnectionStatus
import com.example.model.TradeDirection
import com.example.model.TradePriceSource
import com.example.model.TrendReversalAnalysis
import com.example.ui.theme.BearCrimson
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BullEmerald
import com.example.ui.theme.ButtonShape
import com.example.ui.theme.CardShape
import com.example.ui.theme.DeepNavyCanvas
import com.example.ui.theme.InfoCyan
import com.example.ui.theme.MonoCaption
import com.example.ui.theme.MonoMetric
import com.example.ui.theme.PillShape
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalSurface
import com.example.ui.theme.TerminalSurfaceHigh
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import java.util.Locale

@Composable
fun ActiveTradesSection(
    trades: List<TrackedTradeRecord>,
    streamStatus: TrackingConnectionStatus,
    targetPriceSource: TradePriceSource,
    onOpenDetails: (String) -> Unit,
    onTogglePause: (String) -> Unit,
    onCloseManually: (String) -> Unit,
    onOpenSymbolChart: (String) -> Unit,
    reversalBySymbol: Map<String, TrendReversalAnalysis> = emptyMap(),
    modifier: Modifier = Modifier
) {
    if (trades.isEmpty()) return

    var showHistory by rememberSaveable { mutableStateOf(false) }
    val activeTrades = remember(trades) { trades.filter { !it.lifecycleState.isTerminal } }
    val historyTrades = remember(trades) { trades.filter { it.lifecycleState.isTerminal } }
    val displayed = if (showHistory) historyTrades else activeTrades

    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, TerminalBorder),
        shape = CardShape,
        modifier = modifier
            .fillMaxWidth()
            .testTag("active_trades_section")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Tracked Trades",
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary
                )

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    V2Badge(
                        text = "${activeTrades.size} LIVE",
                        fgColor = BullEmerald,
                        bgColor = BullEmerald.copy(alpha = 0.14f),
                        borderColor = BullEmerald.copy(alpha = 0.4f)
                    )
                    if (historyTrades.isNotEmpty()) {
                        Surface(
                            color = if (showHistory) BinanceGold.copy(alpha = 0.14f) else TerminalSurfaceHigh,
                            border = BorderStroke(1.dp, if (showHistory) BinanceGold else TerminalBorder),
                            shape = PillShape,
                            modifier = Modifier
                                .clip(PillShape)
                                .clickable { showHistory = !showHistory }
                        ) {
                            Text(
                                text = if (showHistory) "Live (${activeTrades.size})" else "History (${historyTrades.size})",
                                style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                                color = if (showHistory) BinanceGold else TextSecondary,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            if (displayed.isEmpty()) {
                Text(
                    text = if (showHistory) "No closed trades in history yet." else "No active live trades. Tap \"TRACK THIS TRADE\" on a confirmed signal.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            } else {
                displayed.forEachIndexed { idx, trade ->
                    val symbolRev = reversalBySymbol[trade.originalSignal.symbol.trim().uppercase()]
                    TrackedTradeRow(
                        trade = trade,
                        targetPriceSource = targetPriceSource,
                        reversalAnalysis = symbolRev,
                        onOpenDetails = { onOpenDetails(trade.tradeId) },
                        onTogglePause = { onTogglePause(trade.tradeId) },
                        onCloseManually = { onCloseManually(trade.tradeId) },
                        onOpenSymbol = { onOpenSymbolChart(trade.originalSignal.symbol) }
                    )
                    if (idx < displayed.lastIndex) {
                        HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f))
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackedTradeRow(
    trade: TrackedTradeRecord,
    targetPriceSource: TradePriceSource,
    reversalAnalysis: TrendReversalAnalysis? = null,
    onOpenDetails: () -> Unit,
    onTogglePause: () -> Unit,
    onCloseManually: () -> Unit,
    onOpenSymbol: () -> Unit
) {
    val dir = trade.originalSignal.direction
    val dirColor = if (dir == TradeDirection.LONG) BullEmerald else BearCrimson
    val metrics = remember(trade, targetPriceSource) {
        TradeTrackingEngine.calculateMetrics(trade, System.currentTimeMillis(), targetPriceSource)
    }
    val pnlColor = if (metrics.estimatedNetUnrealizedPnlUsd >= 0.0) BullEmerald else BearCrimson
    val (base, quote) = splitPerpSymbol(trade.originalSignal.symbol)

    val milestoneText = when {
        trade.isPaused -> "PAUSED"
        trade.tp3Hit -> "TP3 HIT"
        trade.tp2Hit -> "TP2 HIT"
        trade.tp1Hit -> "TP1 HIT"
        else -> trade.lifecycleState.label.uppercase()
    }
    val milestoneColor = if (trade.tp1Hit || trade.tp2Hit || trade.tp3Hit) BinanceGold else InfoCyan

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onOpenDetails() }
            .padding(vertical = 2.dp)
            .testTag("tracked_trade_card_${trade.originalSignal.symbol}"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // HTML v2 Top Row: Pair + LONG/SHORT Badge + TP Milestone Badge + Compact Pause/Close Icon Buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier.weight(1f)
            ) {
                CoinLogo(
                    symbol = trade.originalSignal.symbol,
                    size = 24.dp
                )
                Text(
                    text = "$base/$quote",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = TextPrimary,
                    modifier = Modifier.clickable { onOpenSymbol() }
                )
                V2Badge(
                    text = dir.label,
                    fgColor = dirColor,
                    bgColor = dirColor.copy(alpha = 0.14f),
                    borderColor = dirColor.copy(alpha = 0.4f)
                )
                V2Badge(
                    text = milestoneText,
                    fgColor = milestoneColor,
                    bgColor = milestoneColor.copy(alpha = 0.13f),
                    borderColor = milestoneColor.copy(alpha = 0.4f)
                )
                val opposesActive = reversalAnalysis != null &&
                    trade.lifecycleState.isLiveTrackable &&
                    !trade.isPaused &&
                    ((dir == TradeDirection.LONG && reversalAnalysis.reversalDirection == ReversalDirection.BEARISH_REVERSAL) ||
                        (dir == TradeDirection.SHORT && reversalAnalysis.reversalDirection == ReversalDirection.BULLISH_REVERSAL)) &&
                    reversalAnalysis.riskLevel.severityRank >= ReversalRiskLevel.ELEVATED.severityRank
                if (opposesActive && reversalAnalysis != null) {
                    val revColor = reversalRiskColor(reversalAnalysis.riskLevel)
                    V2Badge(
                        text = "REV ${reversalAnalysis.reversalRiskScore}",
                        fgColor = revColor,
                        bgColor = revColor.copy(alpha = 0.16f),
                        borderColor = revColor.copy(alpha = 0.5f),
                        modifier = Modifier.testTag("active_trade_reversal_badge_${trade.originalSignal.symbol}")
                    )
                }
            }

            if (trade.lifecycleState.isLiveTrackable) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(
                        color = TerminalSurfaceHigh,
                        border = BorderStroke(1.dp, TerminalBorder),
                        shape = ButtonShape,
                        modifier = Modifier
                            .size(34.dp)
                            .clip(ButtonShape)
                            .clickable { onTogglePause() }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (trade.isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                contentDescription = if (trade.isPaused) "Resume trade" else "Pause trade",
                                tint = TextPrimary,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                    Surface(
                        color = TerminalSurfaceHigh,
                        border = BorderStroke(1.dp, TerminalBorder),
                        shape = ButtonShape,
                        modifier = Modifier
                            .size(34.dp)
                            .clip(ButtonShape)
                            .clickable { onCloseManually() }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close trade",
                                tint = BearCrimson,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                }
            }
        }

        // PnL Row matching HTML
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (trade.lifecycleState.isTerminal) "Finalized Realized PnL" else "Est. Unrealized PnL",
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary
            )
            if (trade.lifecycleState.isTerminal) {
                Text(
                    text = formatSignedUsd(metrics.confirmedRealizedPnlUsd),
                    style = MonoMetric.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold),
                    color = if (metrics.confirmedRealizedPnlUsd >= 0.0) BullEmerald else BearCrimson
                )
            } else {
                Text(
                    text = formatSignedUsd(metrics.estimatedNetUnrealizedPnlUsd),
                    style = MonoMetric.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold),
                    color = pnlColor
                )
            }
        }

        // Compact Target Progress Bar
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

        val srcLabel = if (metrics.evaluationPriceSource == TradePriceSource.MARK_PRICE) "Mark" else "Last"
        Text(
            text = "Entry ${formatPrice(trade.actualEntryPrice)} · $srcLabel ${formatPrice(metrics.evaluationPrice)} · ${trade.leverage}x · Tap for details",
            style = MonoCaption.copy(fontSize = 11.sp),
            color = TextSecondary
        )
        val advisoryWarning = reversalAnalysis?.takeIf {
            trade.lifecycleState.isLiveTrackable &&
                !trade.isPaused &&
                ((dir == TradeDirection.LONG && it.reversalDirection == ReversalDirection.BEARISH_REVERSAL) ||
                    (dir == TradeDirection.SHORT && it.reversalDirection == ReversalDirection.BULLISH_REVERSAL)) &&
                it.riskLevel.severityRank >= ReversalRiskLevel.ELEVATED.severityRank
        }
        if (advisoryWarning != null) {
            Text(
                text = "Advisory: ${advisoryWarning.riskLevel.label} (${advisoryWarning.reversalRiskScore}/100) • Tracking Only (no auto SL/close)",
                style = MonoCaption.copy(fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold),
                color = reversalRiskColor(advisoryWarning.riskLevel)
            )
        }
    }
}
