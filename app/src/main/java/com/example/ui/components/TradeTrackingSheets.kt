package com.example.ui.components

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.analysis.TradeTrackingEngine
import com.example.model.TrackedTradeRecord
import com.example.model.TradeDirection
import com.example.model.TradeEntryMethod
import com.example.model.TradePriceSource
import com.example.ui.theme.BearCrimson
import com.example.ui.theme.BearCrimsonContainer
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BullEmerald
import com.example.ui.theme.BullEmeraldContainer
import com.example.ui.theme.ButtonShape
import com.example.ui.theme.CardShape
import com.example.ui.theme.InfoCyan
import com.example.ui.theme.MonoCaption
import com.example.ui.theme.MonoMetric
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.SegControlShape
import com.example.ui.theme.SegItemShape
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalSurface
import com.example.ui.theme.TerminalSurfaceHigh
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TileShape
import java.util.Locale
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TradeEntryConfirmationSheet(
    draft: TrackedTradeRecord,
    onConfirm: (
        method: TradeEntryMethod,
        actualEntry: Double,
        qty: Double,
        leverage: Int,
        sl: Double,
        tp1: Double,
        tp2: Double,
        tp3: Double,
        onError: (String) -> Unit
    ) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val signal = draft.originalSignal
    val dirAccent = if (signal.direction == TradeDirection.LONG) BullEmerald else BearCrimson

    var selectedMethod by remember(draft.tradeId) { mutableStateOf(TradeEntryMethod.METHOD_A_AUTO_FILLED) }
    var entryText by remember(draft.tradeId) { mutableStateOf(rawInputNumber(signal.signalEntryPrice)) }
    var qtyText by remember(draft.tradeId) { mutableStateOf(rawInputNumber(signal.suggestedQuantity)) }
    var leverageText by remember(draft.tradeId) { mutableStateOf(signal.suggestedLeverage.toString()) }
    var slText by remember(draft.tradeId) { mutableStateOf(rawInputNumber(signal.stopLoss)) }
    var tp1Text by remember(draft.tradeId) { mutableStateOf(rawInputNumber(signal.tp1)) }
    var tp2Text by remember(draft.tradeId) { mutableStateOf(rawInputNumber(signal.tp2)) }
    var tp3Text by remember(draft.tradeId) { mutableStateOf(rawInputNumber(signal.tp3)) }
    var errorMessage by remember(draft.tradeId) { mutableStateOf<String?>(null) }

    val parsedEntry = entryText.toDoubleOrNull() ?: signal.signalEntryPrice
    val deviation = TradeTrackingEngine.computeEntryDeviation(
        originalEntry = signal.signalEntryPrice,
        actualEntry = parsedEntry,
        direction = signal.direction
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = null,
        containerColor = ObsidianBg,
        contentColor = TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 680.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            V2SheetTopBar(
                title = "Track Trade",
                subtitle = "${signal.symbol} • ${signal.direction.label} • ${signal.timeframeCode.uppercase()} • Score ${signal.confluenceScore}/100",
                onDismiss = onDismiss,
                trailingExtra = {
                    V2Badge(text = signal.direction.label, fgColor = dirAccent)
                }
            )

            // Immutable Original Signal Snapshot Summary
            Surface(
                color = TerminalSurface,
                border = BorderStroke(1.dp, TerminalBorder),
                shape = CardShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    val draftParts = remember(signal.symbol) { splitPerpSymbol(signal.symbol) }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CoinLogo(symbol = signal.symbol, size = 24.dp)
                        Text(
                            text = "${draftParts.first}/${draftParts.second} · Signal (${signal.signalId})",
                            style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                            color = InfoCyan
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Signal Entry ${formatPrice(signal.signalEntryPrice)} · SL ${formatPrice(signal.stopLoss)} · TP1 ${formatPrice(signal.tp1)} · Conf ${signal.confidencePct}%",
                        style = MonoCaption,
                        color = TextSecondary
                    )
                }
            }

            // Segmented Both-Method Switcher
            Surface(
                color = TerminalSurfaceHigh,
                border = BorderStroke(1.dp, TerminalBorder),
                shape = SegControlShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    TradeEntryMethod.entries.forEach { method ->
                        val active = selectedMethod == method
                        Surface(
                            color = if (active) TerminalSurface else Color.Transparent,
                            border = if (active) BorderStroke(1.dp, TerminalBorder) else null,
                            shape = SegItemShape,
                            modifier = Modifier
                                .weight(1f)
                                .clip(SegItemShape)
                                .clickable {
                                    selectedMethod = method
                                    errorMessage = null
                                    if (method == TradeEntryMethod.METHOD_A_AUTO_FILLED) {
                                        entryText = rawInputNumber(signal.signalEntryPrice)
                                        qtyText = rawInputNumber(signal.suggestedQuantity)
                                        leverageText = signal.suggestedLeverage.toString()
                                        slText = rawInputNumber(signal.stopLoss)
                                        tp1Text = rawInputNumber(signal.tp1)
                                        tp2Text = rawInputNumber(signal.tp2)
                                        tp3Text = rawInputNumber(signal.tp3)
                                    }
                                }
                                .testTag("entry_method_${method.name.lowercase()}")
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = if (method == TradeEntryMethod.METHOD_A_AUTO_FILLED) "Method A: Auto-Fill" else "Method B: Actual Entry",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = if (active) BinanceGold else TextSecondary
                                )
                                Text(
                                    text = if (method == TradeEntryMethod.METHOD_A_AUTO_FILLED) "Signal levels" else "Manual execution",
                                    style = MonoCaption.copy(fontSize = 10.sp),
                                    color = TextMuted
                                )
                            }
                        }
                    }
                }
            }

            // Comparison tiles
            val devColor = if (abs(deviation.deltaPct) < 0.001) TextSecondary
            else if (deviation.isFavorableSlippage) BullEmerald else BearCrimson
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                V2RecessedTile(
                    label = "SIGNAL ENTRY",
                    value = formatPrice(signal.signalEntryPrice),
                    valueColor = TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                V2RecessedTile(
                    label = "ACTUAL ENTRY",
                    value = formatPrice(parsedEntry),
                    valueColor = BinanceGold,
                    modifier = Modifier.weight(1f)
                )
                V2RecessedTile(
                    label = "DEVIATION",
                    value = "${if (deviation.deltaPct >= 0) "+" else ""}${String.format(Locale.US, "%.2f", deviation.deltaPct)}%",
                    valueColor = devColor,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TrackerNumericField(
                    label = "Actual Entry",
                    value = entryText,
                    onValueChange = { entryText = it },
                    enabled = selectedMethod == TradeEntryMethod.METHOD_B_ACTUAL_ENTRY,
                    modifier = Modifier.weight(1.4f).testTag("actual_entry_input")
                )
                TrackerNumericField(
                    label = "Quantity",
                    value = qtyText,
                    onValueChange = { qtyText = it },
                    modifier = Modifier.weight(1f).testTag("actual_qty_input")
                )
                TrackerNumericField(
                    label = "Lev (x)",
                    value = leverageText,
                    onValueChange = { leverageText = it },
                    isInteger = true,
                    modifier = Modifier.weight(0.75f).testTag("actual_leverage_input")
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TrackerNumericField(
                    label = "Stop Loss",
                    value = slText,
                    onValueChange = { slText = it },
                    modifier = Modifier.weight(1f)
                )
                TrackerNumericField(
                    label = "TP1",
                    value = tp1Text,
                    onValueChange = { tp1Text = it },
                    modifier = Modifier.weight(1f)
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TrackerNumericField(
                    label = "TP2",
                    value = tp2Text,
                    onValueChange = { tp2Text = it },
                    modifier = Modifier.weight(1f)
                )
                TrackerNumericField(
                    label = "TP3",
                    value = tp3Text,
                    onValueChange = { tp3Text = it },
                    modifier = Modifier.weight(1f)
                )
            }

            Text(
                text = "Contract Spec: Tick ${draft.contractSpec.tickSize} • Step ${draft.contractSpec.stepSize} • MinQty ${draft.contractSpec.minQty}",
                style = MonoCaption,
                color = TextMuted
            )

            errorMessage?.let { err ->
                Surface(
                    color = BearCrimsonContainer,
                    border = BorderStroke(1.dp, BearCrimson),
                    shape = CardShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = BearCrimson,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            Surface(
                color = TerminalSurface,
                border = BorderStroke(1.dp, TerminalBorder),
                shape = CardShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Shield,
                        contentDescription = "Manual tracking only",
                        tint = InfoCyan,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Manual Trade Tracking Only — No Binance orders placed. Tracking starts only after you confirm.",
                        style = MonoCaption,
                        color = TextSecondary
                    )
                }
            }

            Button(
                onClick = {
                    val e = entryText.toDoubleOrNull()
                    val q = qtyText.toDoubleOrNull()
                    val l = leverageText.toIntOrNull()
                    val sl = slText.toDoubleOrNull()
                    val t1 = tp1Text.toDoubleOrNull()
                    val t2 = tp2Text.toDoubleOrNull()
                    val t3 = tp3Text.toDoubleOrNull()
                    if (e == null || q == null || l == null || sl == null || t1 == null || t2 == null || t3 == null) {
                        errorMessage = "Please enter valid numeric values in all fields."
                    } else {
                        errorMessage = null
                        onConfirm(selectedMethod, e, q, l, sl, t1, t2, t3) { err ->
                            errorMessage = err
                        }
                    }
                },
                shape = ButtonShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = BinanceGold,
                    contentColor = Color(0xFF141414)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("confirm_track_trade_button")
            ) {
                Text("Confirm & Start Tracking", fontWeight = FontWeight.ExtraBold)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackedTradeDetailSheet(
    trade: TrackedTradeRecord,
    targetPriceSource: TradePriceSource,
    onConfirmPartialExit: (qty: Double, exitPrice: Double, source: TradePriceSource, milestone: String, onError: (String) -> Unit) -> Unit,
    onEditLevels: (sl: Double, tp1: Double, tp2: Double, tp3: Double, onError: (String) -> Unit, onSuccess: () -> Unit) -> Unit,
    onTogglePause: () -> Unit,
    onCloseManually: (Double?) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val metrics = remember(trade, targetPriceSource) {
        TradeTrackingEngine.calculateMetrics(trade, System.currentTimeMillis(), targetPriceSource)
    }
    var showEditLevels by remember(trade.tradeId) { mutableStateOf(false) }
    var slText by remember(trade.tradeId, trade.stopLoss) { mutableStateOf(rawInputNumber(trade.stopLoss)) }
    var tp1Text by remember(trade.tradeId, trade.tp1) { mutableStateOf(rawInputNumber(trade.tp1)) }
    var tp2Text by remember(trade.tradeId, trade.tp2) { mutableStateOf(rawInputNumber(trade.tp2)) }
    var tp3Text by remember(trade.tradeId, trade.tp3) { mutableStateOf(rawInputNumber(trade.tp3)) }

    var partialQtyText by remember(trade.tradeId, trade.remainingQuantity) {
        mutableStateOf(rawInputNumber((trade.remainingQuantity * 0.5).coerceAtLeast(trade.contractSpec.minQty)))
    }
    var partialPriceText by remember(trade.tradeId, metrics.evaluationPrice) {
        mutableStateOf(rawInputNumber(metrics.evaluationPrice))
    }
    var partialError by remember(trade.tradeId) { mutableStateOf<String?>(null) }
    var editError by remember(trade.tradeId) { mutableStateOf<String?>(null) }

    val pairParts = remember(trade.originalSignal.symbol) { splitPerpSymbol(trade.originalSignal.symbol) }
    val isLong = trade.originalSignal.direction == TradeDirection.LONG

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = null,
        containerColor = ObsidianBg,
        contentColor = TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 680.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp)
        ) {
            V2SheetTopBar(
                title = "${pairParts.first}/${pairParts.second} · ${trade.originalSignal.direction.label}",
                subtitle = "${trade.lifecycleState.label} • ${trade.connectionStatus.label} • ${trade.entryMethod.label}",
                onDismiss = onDismiss,
                trailingExtra = {
                    V2Badge(
                        text = trade.originalSignal.direction.label,
                        fgColor = if (isLong) BullEmerald else BearCrimson
                    )
                }
            )

            // Main Trade Detail Card matching HTML v2 Tracked Trade Detail (.pnl-box est + real + milestone badges + action grid)
            Surface(
                color = TerminalSurface,
                border = BorderStroke(1.dp, InfoCyan.copy(alpha = 0.40f)),
                shape = CardShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CoinLogo(
                                symbol = trade.originalSignal.symbol,
                                size = 24.dp
                            )
                            Text(
                                text = "${pairParts.first}/${pairParts.second}",
                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.5.sp, fontWeight = FontWeight.Bold),
                                color = TextPrimary
                            )
                            V2Badge(
                                text = trade.originalSignal.direction.label,
                                fgColor = if (isLong) BullEmerald else BearCrimson
                            )
                        }
                        V2Badge(
                            text = "TRACKED TRADE DETAIL",
                            fgColor = TextSecondary,
                            bgColor = TerminalSurfaceHigh,
                            borderColor = TerminalBorder
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // Side-by-side PnL Boxes matching HTML .pnl-box.est & .pnl-box.real
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            color = TerminalSurfaceHigh,
                            border = BorderStroke(1.dp, InfoCyan.copy(alpha = 0.40f)),
                            shape = RoundedCornerShape(11.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Column(modifier = Modifier.padding(11.dp)) {
                                Text(
                                    text = "EST. NET UNREALIZED PNL",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        letterSpacing = 0.4.sp
                                    ),
                                    color = TextSecondary
                                )
                                Spacer(modifier = Modifier.height(5.dp))
                                Text(
                                    text = formatSignedUsd(metrics.estimatedNetUnrealizedPnlUsd),
                                    style = MonoMetric.copy(fontSize = 16.5.sp, fontWeight = FontWeight.Bold),
                                    color = if (metrics.estimatedNetUnrealizedPnlUsd >= 0) InfoCyan else BearCrimson
                                )
                                Spacer(modifier = Modifier.height(3.dp))
                                Text(
                                    text = "Live (${String.format(Locale.US, "%+.2f", metrics.estimatedUnrealizedPnlPctOnMargin)}% ROE)",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                    color = TextMuted
                                )
                            }
                        }

                        Surface(
                            color = TerminalSurfaceHigh,
                            border = BorderStroke(1.dp, BullEmerald.copy(alpha = 0.40f)),
                            shape = RoundedCornerShape(11.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Column(modifier = Modifier.padding(11.dp)) {
                                Text(
                                    text = "CONFIRMED REALIZED PNL",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        letterSpacing = 0.4.sp
                                    ),
                                    color = TextSecondary
                                )
                                Spacer(modifier = Modifier.height(5.dp))
                                Text(
                                    text = formatSignedUsd(metrics.confirmedRealizedPnlUsd),
                                    style = MonoMetric.copy(fontSize = 16.5.sp, fontWeight = FontWeight.Bold),
                                    color = if (metrics.confirmedRealizedPnlUsd >= 0) BullEmerald else BearCrimson
                                )
                                Spacer(modifier = Modifier.height(3.dp))
                                Text(
                                    text = "Confirmed fills (${trade.leverage}x)",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                    color = TextMuted
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(11.dp))

                    // Milestone badges matching HTML: TP1 · HIT ✓, TP2 · ARMED, TP3 · PENDING, SL · ACTIVE
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val tp1TextBadge = if (trade.tp1Hit) "TP1 · HIT ✓" else "TP1 · ARMED"
                        val tp2TextBadge = when {
                            trade.tp2Hit -> "TP2 · HIT ✓"
                            trade.tp1Hit -> "TP2 · ARMED"
                            else -> "TP2 · PENDING"
                        }
                        val tp3TextBadge = when {
                            trade.tp3Hit -> "TP3 · HIT ✓"
                            trade.tp2Hit -> "TP3 · ARMED"
                            else -> "TP3 · PENDING"
                        }
                        val slTextBadge = if (trade.stopLossHit) "SL · HIT" else "SL · ACTIVE"

                        MilestoneBadgeChip(tp1TextBadge, trade.tp1Hit)
                        MilestoneBadgeChip(tp2TextBadge, trade.tp2Hit)
                        MilestoneBadgeChip(tp3TextBadge, trade.tp3Hit)
                        MilestoneBadgeChip(slTextBadge, trade.stopLossHit, isStop = true)
                    }

                    Spacer(modifier = Modifier.height(9.dp))
                    Text(
                        text = "Entry ${formatPrice(trade.actualEntryPrice)} · SL ${formatPrice(trade.stopLoss)} · TP1 ${formatPrice(trade.tp1)} · TP2 ${formatPrice(trade.tp2)}",
                        style = MonoCaption.copy(fontSize = 11.sp),
                        color = TextSecondary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Last ${trade.lastTradedPrice?.let(::formatPrice) ?: "—"} · Mark ${trade.lastMarkPrice?.let(::formatPrice) ?: "—"} · Rem Qty ${rawInputNumber(trade.remainingQuantity)}",
                        style = MonoCaption.copy(fontSize = 11.sp),
                        color = InfoCyan
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    // 2x2 Action Grid matching HTML .action-grid
                    if (trade.lifecycleState.isLiveTrackable) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { showEditLevels = !showEditLevels },
                                shape = ButtonShape,
                                border = BorderStroke(1.dp, TerminalBorder),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                            ) {
                                Text(if (showEditLevels) "Hide Editor" else "Edit Levels", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                            }
                            OutlinedButton(
                                onClick = onTogglePause,
                                shape = ButtonShape,
                                border = BorderStroke(1.dp, TerminalBorder),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                            ) {
                                Text(if (trade.isPaused) "Resume" else "Pause", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { onCloseManually(metrics.evaluationPrice) },
                                shape = ButtonShape,
                                border = BorderStroke(1.dp, TerminalBorder),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                            ) {
                                Text("Close Manually", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                            }
                            OutlinedButton(
                                onClick = onDelete,
                                shape = ButtonShape,
                                border = BorderStroke(1.dp, BearCrimson.copy(alpha = 0.45f)),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                            ) {
                                Text("Delete", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = BearCrimson)
                            }
                        }
                    } else {
                        OutlinedButton(
                            onClick = onDelete,
                            shape = ButtonShape,
                            border = BorderStroke(1.dp, BearCrimson.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(42.dp)
                        ) {
                            Text("Remove from History", fontWeight = FontWeight.Bold, color = BearCrimson)
                        }
                    }
                }
            }

            if (trade.lifecycleState.isLiveTrackable && showEditLevels) {
                Surface(
                    color = TerminalSurface,
                    border = BorderStroke(1.dp, TerminalBorder),
                    shape = CardShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Edit SL & Take Profit Levels",
                            style = MaterialTheme.typography.titleSmall,
                            color = InfoCyan
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TrackerNumericField("Stop Loss", slText, { slText = it }, modifier = Modifier.weight(1f))
                            TrackerNumericField("TP1", tp1Text, { tp1Text = it }, modifier = Modifier.weight(1f))
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TrackerNumericField("TP2", tp2Text, { tp2Text = it }, modifier = Modifier.weight(1f))
                            TrackerNumericField("TP3", tp3Text, { tp3Text = it }, modifier = Modifier.weight(1f))
                        }
                        editError?.let { Text(it, style = MonoCaption, color = BearCrimson) }
                        Button(
                            onClick = {
                                val s = slText.toDoubleOrNull()
                                val t1 = tp1Text.toDoubleOrNull()
                                val t2 = tp2Text.toDoubleOrNull()
                                val t3 = tp3Text.toDoubleOrNull()
                                if (s == null || t1 == null || t2 == null || t3 == null) {
                                    editError = "All level prices must be valid numbers."
                                } else {
                                    editError = null
                                    onEditLevels(s, t1, t2, t3, { editError = it }) {
                                        showEditLevels = false
                                    }
                                }
                            },
                            shape = ButtonShape,
                            colors = ButtonDefaults.buttonColors(containerColor = BinanceGold, contentColor = Color(0xFF141414)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp)
                        ) {
                            Text("Save Updated Levels", fontWeight = FontWeight.ExtraBold)
                        }
                    }
                }
            }

            // Partial Exit Confirmation Card
            if (trade.lifecycleState.isLiveTrackable && trade.remainingQuantity > 0.0) {
                Surface(
                    color = TerminalSurface,
                    border = BorderStroke(1.dp, if (trade.tp1Hit || trade.tp2Hit) BullEmerald.copy(alpha = 0.5f) else TerminalBorder),
                    shape = CardShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Confirm Partial Exit (Manual Exchange Sync)",
                            style = MaterialTheme.typography.titleSmall,
                            color = BinanceGold
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TrackerNumericField(
                                label = "Exited Qty",
                                value = partialQtyText,
                                onValueChange = { partialQtyText = it },
                                modifier = Modifier.weight(1f)
                            )
                            TrackerNumericField(
                                label = "Exit Price",
                                value = partialPriceText,
                                onValueChange = { partialPriceText = it },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        partialError?.let {
                            Text(it, style = MonoCaption, color = BearCrimson)
                        }
                        Button(
                            onClick = {
                                val q = partialQtyText.toDoubleOrNull()
                                val p = partialPriceText.toDoubleOrNull()
                                if (q == null || p == null) {
                                    partialError = "Enter valid exit quantity and price."
                                } else {
                                    partialError = null
                                    val milestone = when {
                                        trade.tp2Hit -> "TP2 Partial"
                                        trade.tp1Hit -> "TP1 Partial"
                                        else -> "Manual Partial"
                                    }
                                    onConfirmPartialExit(q, p, targetPriceSource, milestone) { err ->
                                        partialError = err
                                    }
                                }
                            },
                            shape = ButtonShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = BullEmeraldContainer,
                                contentColor = BullEmerald
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp)
                        ) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Record Confirmed Partial Exit", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // Unified Event History Timeline Card
            Surface(
                color = TerminalSurface,
                border = BorderStroke(1.dp, TerminalBorder),
                shape = CardShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Lifecycle Event History",
                            style = MaterialTheme.typography.titleSmall,
                            color = TextPrimary
                        )
                        V2Badge(
                            text = "${trade.eventHistory.size}",
                            fgColor = TextSecondary,
                            bgColor = TerminalSurfaceHigh,
                            borderColor = TerminalBorder
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    trade.eventHistory.forEachIndexed { idx, ev ->
                        Column(modifier = Modifier.padding(vertical = 4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(ev.title, style = MaterialTheme.typography.labelMedium, color = BinanceGold)
                                Text(formatCandleTime(ev.timestampMillis), style = MonoCaption, color = TextMuted)
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(ev.detail, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                        }
                        if (idx < trade.eventHistory.lastIndex) {
                            HorizontalDivider(
                                color = TerminalBorder.copy(alpha = 0.55f),
                                modifier = Modifier.padding(vertical = 4.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MilestoneBadgeChip(
    text: String,
    isHit: Boolean,
    isStop: Boolean = false
) {
    val fg = when {
        isHit && isStop -> BearCrimson
        isHit -> BullEmerald
        else -> TextSecondary
    }
    V2Badge(
        text = text,
        fgColor = fg,
        bgColor = if (isHit) fg.copy(alpha = 0.14f) else TerminalSurfaceHigh,
        borderColor = if (isHit) fg.copy(alpha = 0.42f) else TerminalBorder
    )
}

@Composable
private fun TrackerNumericField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean = true,
    isInteger: Boolean = false,
    modifier: Modifier = Modifier
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        enabled = enabled,
        singleLine = true,
        label = { Text(label, maxLines = 1) },
        keyboardOptions = KeyboardOptions(
            keyboardType = if (isInteger) KeyboardType.Number else KeyboardType.Decimal
        ),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = BinanceGold,
            unfocusedBorderColor = TerminalBorder,
            focusedContainerColor = TerminalSurfaceHigh,
            unfocusedContainerColor = TerminalSurfaceHigh,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary,
            disabledTextColor = TextSecondary,
            disabledBorderColor = TerminalBorder.copy(alpha = 0.4f)
        ),
        shape = TileShape,
        modifier = modifier
    )
}

private fun rawInputNumber(value: Double): String {
    return when {
        value >= 100.0 -> String.format(Locale.US, "%.2f", value)
        value >= 1.0 -> String.format(Locale.US, "%.4f", value)
        else -> String.format(Locale.US, "%.6f", value)
    }
}

internal fun formatSignedUsd(amount: Double): String {
    val sign = if (amount >= 0.0) "+" else "-"
    return "$sign$${String.format(Locale.US, "%,.2f", abs(amount))}"
}
