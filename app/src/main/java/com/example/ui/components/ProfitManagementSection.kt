package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CandlestickChart
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.ConfirmationActionType
import com.example.model.ExecutionAuditRecord
import com.example.model.GivebackAction
import com.example.model.ManualPositionDraft
import com.example.model.MonitoredPositionState
import com.example.model.PendingConfirmationRecommendation
import com.example.model.PositionFilterCategory
import com.example.model.PositionOriginKind
import com.example.model.ProfitConfirmationStatus
import com.example.model.ProfitExitAction
import com.example.model.ProfitGuidanceAlertPreferences
import com.example.model.ProfitMilestoneCheckpoint
import com.example.model.ProfitPositionSide
import com.example.model.ProgressiveExitAction
import com.example.model.ReversalExitTier
import com.example.profitmanagement.ExchangePrecisionHelper
import com.example.profitmanagement.ProfitCalculationEngine
import com.example.ui.theme.BadgeShape
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BullEmerald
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

private data class ManualConfirmDialogRequest(
    val position: MonitoredPositionState,
    val actionType: ConfirmationActionType,
    val partialClosePct: Double? = null,
    val proposedStopLoss: Double? = null,
    val checkpointKey: String? = null,
    val title: String,
    val summary: String,
    val estNetPnlUsd: Double? = null
)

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
    onRejectAction: (String) -> Unit = {},
    onOpenManualPositionClick: () -> Unit = {},
    onRequestManualAction: (
        positionKey: String,
        actionType: ConfirmationActionType,
        partialClosePct: Double?,
        proposedStopLoss: Double?,
        checkpointKey: String?
    ) -> Unit = { _, _, _, _, _ -> },
    onTogglePausePosition: (String) -> Unit = {},
    onAnalyzePositionWithGemini: (String) -> Unit = {},
    onRemoveClosedPosition: (String) -> Unit = {}
) {
    var selectedFilter by rememberSaveable { mutableStateOf(PositionFilterCategory.OPEN_POSITIONS) }
    var showExecutionAudits by remember { mutableStateOf(false) }
    var pendingManualDialog by remember { mutableStateOf<ManualConfirmDialogRequest?>(null) }
    var partialPickerPosition by remember { mutableStateOf<MonitoredPositionState?>(null) }

    val activePendingConfirmations = remember(pendingConfirmations) {
        pendingConfirmations.filter { it.status == ProfitConfirmationStatus.PENDING }
    }

    val openPositions = remember(activePositions) {
        activePositions.filter { it.positionFilterCategory == PositionFilterCategory.OPEN_POSITIONS }
    }
    val partiallyClosedPositions = remember(activePositions) {
        activePositions.filter { it.positionFilterCategory == PositionFilterCategory.PARTIALLY_CLOSED }
    }
    val completedPositions = remember(activePositions, closedPositions) {
        (activePositions.filter { it.positionFilterCategory == PositionFilterCategory.COMPLETED_POSITIONS } + closedPositions)
            .distinctBy { it.lifecycleId }
    }

    val displayedPositions = when (selectedFilter) {
        PositionFilterCategory.OPEN_POSITIONS -> openPositions
        PositionFilterCategory.PARTIALLY_CLOSED -> partiallyClosedPositions
        PositionFilterCategory.COMPLETED_POSITIONS -> completedPositions
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("profit_management_section"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Clean Section Header (no heavy outer box wrapper)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                Text(
                    text = "Tracked Positions",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        append("AI Advisory • Manual Confirm")
                        if (lastSyncMillis > 0L) {
                            append(" • Sync ${formatClockTime(lastSyncMillis)}")
                        }
                    },
                    style = MonoCaption.copy(fontSize = 10.sp),
                    color = TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onOpenManualPositionClick,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("open_manual_position_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "Open Manual Position",
                        tint = BullEmerald,
                        modifier = Modifier.size(20.dp)
                    )
                }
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
                            "Disable AI position alerts"
                        } else {
                            "Enable AI position alerts"
                        },
                        tint = if (alertPreferences.enabled) BinanceGold else TextMuted,
                        modifier = Modifier.size(19.dp)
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
                            modifier = Modifier.size(17.dp),
                            strokeWidth = 2.dp,
                            color = BinanceGold
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh live market and exchange positions",
                            tint = BinanceGold,
                            modifier = Modifier.size(19.dp)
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
                            contentDescription = "Position sync warning",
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

            // Section: User Confirmation Center (engine-generated action prompts awaiting confirm/reject)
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
                            contentDescription = "Pending Confirmations",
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

            // Section F: Position Category Filter Tabs
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PositionFilterCategory.entries.forEach { cat ->
                    val count = when (cat) {
                        PositionFilterCategory.OPEN_POSITIONS -> openPositions.size
                        PositionFilterCategory.PARTIALLY_CLOSED -> partiallyClosedPositions.size
                        PositionFilterCategory.COMPLETED_POSITIONS -> completedPositions.size
                    }
                    val selected = selectedFilter == cat
                    Surface(
                        color = if (selected) BinanceGold.copy(alpha = 0.16f) else TerminalSurfaceHigh,
                        border = BorderStroke(1.dp, if (selected) BinanceGold else TerminalBorder),
                        shape = PillShape,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(PillShape)
                            .clickable { selectedFilter = cat }
                            .testTag("position_filter_tab_${cat.name.lowercase(Locale.US)}")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = "${cat.label} ($count)",
                                style = MonoCaption.copy(
                                    fontSize = 11.sp,
                                    fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold
                                ),
                                color = if (selected) BinanceGold else TextSecondary
                            )
                        }
                    }
                }
            }

            // Positions List or Category Empty State
            if (displayedPositions.isEmpty()) {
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
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = when (selectedFilter) {
                                PositionFilterCategory.OPEN_POSITIONS -> "No Open Positions Tracked"
                                PositionFilterCategory.PARTIALLY_CLOSED -> "No Partially Closed Positions"
                                PositionFilterCategory.COMPLETED_POSITIONS -> "No Completed Positions Yet"
                            },
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = TextPrimary
                        )
                        Text(
                            text = when (selectedFilter) {
                                PositionFilterCategory.OPEN_POSITIONS ->
                                    if (hasExchangeCredentials) {
                                        "Add a manual position, or open a trade on Bybit / Binance Demo to track it with AI milestones, Giveback Protection, and Fee-Aware Break-Even."
                                    } else {
                                        "Tap Track Trade above to monitor any LONG or SHORT futures position using live prices — or connect Bybit / Binance Demo keys in Bot Config."
                                    }
                                PositionFilterCategory.PARTIALLY_CLOSED ->
                                    "Positions with confirmed partial profit bookings appear here so you can manage your remaining profit runner and trailing protection."
                                PositionFilterCategory.COMPLETED_POSITIONS ->
                                    "Closed manual, Bybit, and Binance positions appear here with realized net PnL and execution audit records."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                        if (selectedFilter == PositionFilterCategory.OPEN_POSITIONS) {
                            Button(
                                onClick = onOpenManualPositionClick,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = BinanceGold,
                                    contentColor = Color(0xFF0A0D12)
                                ),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .testTag("empty_open_manual_position_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = "Open Manual Position",
                                    modifier = Modifier.size(17.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "+ OPEN MANUAL POSITION",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.ExtraBold)
                                )
                            }
                        }
                    }
                }
            } else {
                displayedPositions.forEach { pos ->
                    if (selectedFilter == PositionFilterCategory.COMPLETED_POSITIONS ||
                        pos.lifecycleState.isTerminal
                    ) {
                        CompletedPositionCard(
                            position = pos,
                            onOpenSymbolChart = { onOpenSymbolChart(pos.symbol) },
                            onRemove = { onRemoveClosedPosition(pos.lifecycleId) }
                        )
                    } else {
                        UnifiedPositionCard(
                            position = pos,
                            isActionExecuting = isActionExecuting,
                            onOpenSymbolChart = { onOpenSymbolChart(pos.symbol) },
                            onTogglePause = { onTogglePausePosition(pos.positionKey) },
                            onAnalyzeWithGemini = { onAnalyzePositionWithGemini(pos.positionKey) },
                            onOpenPartialPicker = { partialPickerPosition = pos },
                            onRequestMoveBe = {
                                val be = pos.breakEvenAdvice
                                val sl = be?.proposedSlPrice ?: be?.netBreakEvenPrice
                                if (sl != null) {
                                    pendingManualDialog = ManualConfirmDialogRequest(
                                        position = pos,
                                        actionType = ConfirmationActionType.MOVE_SL_BREAK_EVEN,
                                        proposedStopLoss = sl,
                                        title = "Confirm Break-Even Stop Loss",
                                        summary = "Set Stop Loss on ${pos.symbol} ${pos.side.label} to Fee-Aware Net BE ${formatPrice(sl)} (locks fees & funding).",
                                        estNetPnlUsd = be?.expectedNetOutcomeIfTriggeredUsd
                                    )
                                }
                            },
                            onRequestTrailSl = {
                                val trail = pos.trailingStopAdvice
                                val sl = trail?.newSuggestedSl ?: trail?.effectiveStopFloor
                                if (sl != null) {
                                    pendingManualDialog = ManualConfirmDialogRequest(
                                        position = pos,
                                        actionType = ConfirmationActionType.UPDATE_TRAILING_SL,
                                        proposedStopLoss = sl,
                                        title = "Confirm Trailing Stop Update",
                                        summary = "Tighten Stop Loss on ${pos.symbol} ${pos.side.label} to ${formatPrice(sl)} (${trail?.structuralAnchorLabel ?: "Adaptive Trail"}).",
                                        estNetPnlUsd = trail?.estProtectedNetProfitUsd
                                    )
                                }
                            },
                            onRequestFullClose = {
                                pendingManualDialog = ManualConfirmDialogRequest(
                                    position = pos,
                                    actionType = ConfirmationActionType.FULL_POSITION_EXIT,
                                    title = "Confirm Full Exit (${pos.symbol})",
                                    summary = "Close remaining ${formatQty(pos.snapshot.size)} ${pos.symbol} (${pos.side.label}) at ~${formatPrice(pos.snapshot.effectiveMarketPrice)}.",
                                    estNetPnlUsd = pos.metrics.estimatedNetUnrealizedPnlUsd
                                )
                            }
                        )
                    }
                }
            }

            // Confirmed Execution Audit Trail
            if (executionAudits.isNotEmpty()) {
                Surface(
                    color = TerminalSurfaceHigh,
                    border = BorderStroke(1.dp, TerminalBorder),
                    shape = TileShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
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
                                contentDescription = "Confirmed execution audit log",
                                tint = GuidanceBullGreen,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "Confirmed Action Audit Log (${executionAudits.size})",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = TextSecondary
                            )
                        }
                        Icon(
                            imageVector = if (showExecutionAudits) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (showExecutionAudits) "Collapse audits" else "Expand audits",
                            tint = TextSecondary
                        )
                    }
                }
                AnimatedVisibility(visible = showExecutionAudits) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        executionAudits.take(12).forEach { audit ->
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
                                        audit.filledQty?.let { append("Booked: ${formatQty(it)} ") }
                                        audit.avgFillPrice?.let { append("@ ${formatPrice(it)} ") }
                                        audit.realizedPnlUsd?.let { append("• Net ${formatSignedGuidanceUsd(it)} ") }
                                        audit.requestedSl?.let { append("SL: ${formatPrice(it)} ") }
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
        }

    // Partial Percent Picker Dialog
    partialPickerPosition?.let { pos ->
        val suggestedPct = (pos.progressiveExitAssessment?.recommendedPartialPct ?: 30.0).toInt()
        val presets = listOf(25, 30, 50, 75)
        AlertDialog(
            onDismissRequest = { partialPickerPosition = null },
            containerColor = TerminalSurface,
            titleContentColor = TextPrimary,
            textContentColor = TextSecondary,
            title = {
                Text(
                    text = "Select Partial Booking % (${pos.symbol})",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Remaining qty: ${formatQty(pos.snapshot.size)} ${pos.symbol}. AI suggestion: $suggestedPct%.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        presets.forEach { pct ->
                            val isRecommended = pct == suggestedPct
                            OutlinedButton(
                                onClick = {
                                    val estQty = (pos.snapshot.size * (pct / 100.0)).coerceIn(0.0, pos.snapshot.size)
                                    val estNet = ProfitCalculationEngine.calculateRealizedSliceNetPnl(
                                        side = pos.side,
                                        closedQty = estQty,
                                        avgEntryPrice = pos.snapshot.avgEntryPrice,
                                        exitReferencePrice = pos.snapshot.effectiveMarketPrice
                                    )
                                    partialPickerPosition = null
                                    pendingManualDialog = ManualConfirmDialogRequest(
                                        position = pos,
                                        actionType = if (pos.tp1Completed) {
                                            ConfirmationActionType.RUNNER_PARTIAL_CLOSE
                                        } else {
                                            ConfirmationActionType.TP1_PARTIAL_CLOSE
                                        },
                                        partialClosePct = pct.toDouble(),
                                        checkpointKey = pos.progressiveExitAssessment?.checkpointKey,
                                        title = "Confirm $pct% Partial Profit Booking",
                                        summary = "Book $pct% (~${formatQty(estQty)} ${pos.symbol}) at ${formatPrice(pos.snapshot.effectiveMarketPrice)} and leave ~${formatQty((pos.snapshot.size - estQty).coerceAtLeast(0.0))} ${pos.symbol} running.",
                                        estNetPnlUsd = estNet
                                    )
                                },
                                border = BorderStroke(1.dp, if (isRecommended) BinanceGold else TerminalBorder),
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("partial_pct_option_$pct")
                            ) {
                                Text(
                                    text = "$pct%",
                                    style = MonoCaption.copy(fontWeight = FontWeight.ExtraBold),
                                    color = if (isRecommended) BinanceGold else TextPrimary
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(
                    onClick = { partialPickerPosition = null },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text("Cancel", color = TextSecondary)
                }
            }
        )
    }

    // Explicit Manual Action Confirmation Modal
    pendingManualDialog?.let { req ->
        AlertDialog(
            onDismissRequest = { pendingManualDialog = null },
            containerColor = TerminalSurface,
            titleContentColor = TextPrimary,
            textContentColor = TextSecondary,
            modifier = Modifier.testTag("manual_action_confirm_dialog"),
            title = {
                Text(
                    text = req.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold)
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(text = req.summary, style = MaterialTheme.typography.bodySmall, color = TextPrimary)
                    req.estNetPnlUsd?.let { pnl ->
                        Text(
                            text = "Estimated Net PnL / Floor: ${formatSignedGuidanceUsd(pnl)}",
                            style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                            color = if (pnl >= 0.0) GuidanceBullGreen else GuidanceBearRed
                        )
                    }
                    Text(
                        text = when {
                            req.position.isManualPosition ->
                                "Manual local tracking only — updates position & realized balance cleanly without exchange API orders."
                            req.position.exchangeEnvironmentCode.startsWith("BINANCE", ignoreCase = true) ->
                                "Binance Demo/Futures positions are tracked read-only here. Use Cloud Auto Management or execute directly on Binance."
                            else ->
                                "Confirmed action will be submitted to Bybit V5 after strict safety revalidation."
                        },
                        style = MonoCaption.copy(fontSize = 10.sp),
                        color = InfoCyan
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingManualDialog = null
                        onRequestManualAction(
                            req.position.positionKey,
                            req.actionType,
                            req.partialClosePct,
                            req.proposedStopLoss,
                            req.checkpointKey
                        )
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BinanceGold,
                        contentColor = Color(0xFF0A0D12)
                    ),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("manual_dialog_confirm_button")
                ) {
                    Text("CONFIRM ACTION", fontWeight = FontWeight.ExtraBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingManualDialog = null },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("manual_dialog_cancel_button")
                ) {
                    Text("Cancel", color = TextSecondary)
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UnifiedPositionCard(
    position: MonitoredPositionState,
    isActionExecuting: Boolean,
    onOpenSymbolChart: () -> Unit,
    onTogglePause: () -> Unit,
    onAnalyzeWithGemini: () -> Unit,
    onOpenPartialPicker: () -> Unit,
    onRequestMoveBe: () -> Unit,
    onRequestTrailSl: () -> Unit,
    onRequestFullClose: () -> Unit
) {
    var detailsExpanded by remember { mutableStateOf(false) }

    val sideColor = if (position.side == ProfitPositionSide.LONG) GuidanceBullGreen else GuidanceBearRed
    val netColor = if (position.metrics.estimatedNetUnrealizedPnlUsd >= 0.0) GuidanceBullGreen else GuidanceBearRed
    val actionColor = resolveUnifiedActionColor(position)
    val ageMinutes = ((System.currentTimeMillis() - position.openedAtMillis).coerceAtLeast(0L) / 60_000L)
    val ageLabel = when {
        ageMinutes < 60L -> "${ageMinutes}m"
        ageMinutes < 1440L -> "${ageMinutes / 60L}h ${ageMinutes % 60L}m"
        else -> "${ageMinutes / 1440L}d ${(ageMinutes % 1440L) / 60L}h"
    }

    val prog = position.progressiveExitAssessment
    val gb = position.givebackAssessment
    val primaryActionHeadline = when {
        !position.exitDecision.isReliableData -> "WAIT FOR DATA"
        prog != null -> prog.action.label.uppercase(Locale.US)
        else -> position.exitDecision.primaryAction.label
    }
    val pullbackBadgeLabel = prog?.pullbackVsReversalLabel
        ?: position.geminiAnalysis?.pullbackClassification?.replace('_', ' ')
        ?: position.reversalAssessment?.tier?.label

    val originLabel = when {
        position.exchangeEnvironmentCode.equals("BINANCE_DEMO", ignoreCase = true) -> "BINANCE DEMO"
        position.exchangeEnvironmentCode.equals("BINANCE_TESTNET", ignoreCase = true) -> "BINANCE TEST"
        position.exchangeEnvironmentCode.equals("BINANCE_LIVE", ignoreCase = true) -> "BINANCE LIVE"
        position.exchangeEnvironmentCode.equals("BYBIT_DEMO", ignoreCase = true) -> "BYBIT DEMO"
        position.exchangeEnvironmentCode.equals("BYBIT_TESTNET", ignoreCase = true) -> "BYBIT TEST"
        position.exchangeEnvironmentCode.equals("BYBIT_LIVE", ignoreCase = true) -> "BYBIT LIVE"
        position.originKind == PositionOriginKind.MANUAL_TRACKED -> "MANUAL"
        position.originKind == PositionOriginKind.FUTUREPLUS_SIGNAL -> "SIGNAL"
        position.originKind == PositionOriginKind.FUTUREPLUS_AUTO_MATCHED -> "AUTO"
        else -> "EXCHANGE"
    }
    val originColor = when {
        position.isManualPosition -> InfoCyan
        position.exchangeEnvironmentCode.startsWith("BINANCE", ignoreCase = true) -> BinanceGold
        else -> Color(0xFFB79CFF)
    }

    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, netColor.copy(alpha = 0.24f)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("profit_guidance_card_${position.symbol}_${position.positionIdx}")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Clean Top Identity + PnL Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                ) {
                    CoinLogo(symbol = position.symbol, size = 30.dp)
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = position.symbol,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = (-0.2).sp
                            ),
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable(onClick = onOpenSymbolChart)
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            GuidanceBadge(
                                text = "${position.side.label} ${position.snapshot.leverage.toInt()}x",
                                color = sideColor
                            )
                            GuidanceBadge(text = originLabel, color = originColor)
                            if (position.isPaused) {
                                GuidanceBadge(text = "PAUSED", color = GuidanceAmberWarn)
                            }
                        }
                    }
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = formatSignedGuidanceUsd(position.metrics.estimatedNetUnrealizedPnlUsd),
                        style = MonoMetric.copy(fontWeight = FontWeight.ExtraBold, fontSize = 18.sp),
                        color = netColor,
                        maxLines = 1
                    )
                    Text(
                        text = "${String.format(Locale.US, "%+.1f%%", position.metrics.netRoePct)} • ${String.format(Locale.US, "%+.2f", position.metrics.currentRMultiple)}R",
                        style = MonoCaption.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                        color = netColor.copy(alpha = 0.9f),
                        maxLines = 1
                    )
                    Text(
                        text = ageLabel,
                        style = MonoCaption.copy(fontSize = 9.5.sp),
                        color = TextMuted
                    )
                }
            }

            // 2. Spacious 2x2 Price & Size Grid (never collides even with long decimals)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PositionStatTile(
                        label = "ENTRY PRICE",
                        value = formatPrice(position.snapshot.avgEntryPrice),
                        modifier = Modifier.weight(1f)
                    )
                    PositionStatTile(
                        label = "LIVE MARK",
                        value = formatPrice(position.snapshot.effectiveMarketPrice),
                        valueColor = netColor,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PositionStatTile(
                        label = "QTY (REM / INIT)",
                        value = "${formatQty(position.snapshot.size)} / ${formatQty(position.initialQuantity)}",
                        modifier = Modifier.weight(1f)
                    )
                    PositionStatTile(
                        label = "STOP LOSS",
                        value = position.snapshot.exchangeStopLoss?.let { formatPrice(it) } ?: "None",
                        valueColor = if (position.snapshot.exchangeStopLoss == null) GuidanceAmberWarn else TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // 3. Slim AI Verdict Strip (left accent bar instead of heavy nested bordered box)
            val explanationText = position.geminiAnalysis?.summary?.takeIf { it.isNotBlank() }
                ?: prog?.rationale?.takeIf { it.isNotBlank() }
                ?: position.exitDecision.explanation
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .clip(RoundedCornerShape(10.dp))
                    .background(actionColor.copy(alpha = 0.08f))
                    .testTag("profit_guidance_action_banner_${position.symbol}")
            ) {
                Box(
                    modifier = Modifier
                        .width(3.5.dp)
                        .fillMaxHeight()
                        .background(actionColor)
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            GuidanceBadge(text = primaryActionHeadline, color = actionColor)
                            if (position.exitDecision.isReliableData) {
                                GuidanceBadge(
                                    text = "${prog?.confidencePct ?: position.exitDecision.confidencePct}%",
                                    color = TextPrimary
                                )
                            } else {
                                GuidanceBadge(text = "NO DATA", color = GuidanceAmberWarn)
                            }
                            if (!pullbackBadgeLabel.isNullOrBlank()) {
                                GuidanceBadge(
                                    text = pullbackBadgeLabel.uppercase(Locale.US),
                                    color = resolvePullbackColor(position.reversalAssessment?.tier)
                                )
                            }
                        }
                        IconButton(
                            onClick = onAnalyzeWithGemini,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("gemini_refresh_position_${position.symbol}")
                        ) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = "Refresh Gemini Position Insight",
                                tint = BinanceGold,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    Text(
                        text = position.exitDecision.headline,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = explanationText,
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 16.sp),
                        color = TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // 4. Compact Horizontal Milestones (no extra outer box)
            if (position.milestoneCheckpoints.isNotEmpty() || position.extendedTrendMode) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.testTag("milestone_checkpoints_${position.symbol}")
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Milestones",
                            style = MonoCaption.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                            color = TextMuted
                        )
                        if (position.extendedTrendMode) {
                            GuidanceBadge(text = "EXTENDED >=300%", color = BullEmerald)
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        position.milestoneCheckpoints.forEach { cp ->
                            MilestoneChip(cp)
                        }
                    }
                }
            }

            // 5. Clean Protection Metrics Row (spaced cleanly, never overlaps)
            HorizontalDivider(color = TerminalBorder.copy(alpha = 0.6f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("profit_protection_panel_${position.symbol}"),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MetricMiniColumn(
                    label = "Max ROI",
                    value = String.format(Locale.US, "%+.1f%%", position.highestObservedRoiPct),
                    valueColor = GuidanceBullGreen,
                    modifier = Modifier.weight(1f)
                )
                MetricMiniColumn(
                    label = "Giveback",
                    value = if (gb != null && gb.maxAchievedRoiPct > 0.0) {
                        "${String.format(Locale.US, "%.1f", gb.givebackRoiPct)}%"
                    } else "0.0%",
                    valueColor = if ((gb?.givebackRiskScore ?: 0) >= 55) GuidanceAmberWarn else TextSecondary,
                    modifier = Modifier.weight(1f)
                )
                MetricMiniColumn(
                    label = "Net BE",
                    value = position.breakEvenAdvice?.let { formatPrice(it.netBreakEvenPrice) } ?: "—",
                    valueColor = InfoCyan,
                    modifier = Modifier.weight(1f)
                )
                MetricMiniColumn(
                    label = "Risk",
                    value = gb?.let { "${it.givebackRiskScore}/100" } ?: "—",
                    valueColor = when {
                        (gb?.givebackRiskScore ?: 0) >= 70 -> GuidanceBearRed
                        (gb?.givebackRiskScore ?: 0) >= 45 -> GuidanceAmberWarn
                        else -> GuidanceBullGreen
                    },
                    modifier = Modifier.weight(1f)
                )
            }

            // 6. Clean Tonal Action Grid (Manual Confirm Always Required)
            val canMoveBe = (position.breakEvenAdvice?.proposedSlPrice ?: position.breakEvenAdvice?.netBreakEvenPrice)
                ?.let { candidate ->
                    val curSl = position.snapshot.exchangeStopLoss
                    val ref = position.snapshot.effectiveMarketPrice
                    val validSide = if (position.side.isShort) candidate > ref else candidate < ref
                    val monotonic = curSl == null || (if (position.side.isShort) candidate <= curSl + 1e-8 else candidate >= curSl - 1e-8)
                    validSide && monotonic
                } ?: false
            val canTrail = position.trailingStopAdvice?.newSuggestedSl != null

            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("manual_controls_${position.symbol}")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ActionPillButton(
                        text = "Book Partial",
                        accent = BinanceGold,
                        enabled = !isActionExecuting && position.snapshot.size > 0.0,
                        onClick = onOpenPartialPicker,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("manual_book_partial_button_${position.symbol}")
                    )
                    ActionPillButton(
                        text = "Move BE",
                        accent = InfoCyan,
                        enabled = !isActionExecuting && canMoveBe,
                        onClick = onRequestMoveBe,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("manual_move_be_button_${position.symbol}")
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ActionPillButton(
                        text = "Trail SL",
                        accent = GuidanceBullGreen,
                        enabled = !isActionExecuting && canTrail,
                        onClick = onRequestTrailSl,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("manual_trail_sl_button_${position.symbol}")
                    )
                    ActionPillButton(
                        text = "Close",
                        accent = GuidanceBearRed,
                        enabled = !isActionExecuting && position.snapshot.size > 0.0,
                        onClick = onRequestFullClose,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("manual_close_position_button_${position.symbol}")
                    )
                    IconButton(
                        onClick = onTogglePause,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("toggle_pause_position_${position.symbol}")
                    ) {
                        Icon(
                            imageVector = if (position.isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                            contentDescription = if (position.isPaused) "Resume alerts" else "Pause alerts",
                            tint = if (position.isPaused) GuidanceBullGreen else BinanceGold,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    IconButton(
                        onClick = onOpenSymbolChart,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("open_position_chart_${position.symbol}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.CandlestickChart,
                            contentDescription = "Open chart for ${position.symbol}",
                            tint = TextPrimary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }

            // 7. Expandable Details & Timeline Drawer (keeps main card calm & clean)
            Surface(
                color = TerminalSurfaceHigh,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { detailsExpanded = !detailsExpanded }
                    .testTag("profit_guidance_history_toggle_${position.symbol}")
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Details & Timeline (${position.guidanceHistory.size})",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = TextSecondary
                        )
                        Icon(
                            imageVector = if (detailsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (detailsExpanded) "Collapse details" else "Expand details",
                            tint = TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    AnimatedVisibility(visible = detailsExpanded) {
                        Column(
                            modifier = Modifier.padding(top = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            position.geminiAnalysis?.riskWarning?.takeIf { it.isNotBlank() }?.let { warn ->
                                Text(
                                    text = "AI Risk Note: $warn",
                                    style = MonoCaption.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                                    color = GuidanceAmberWarn
                                )
                            }
                            position.exitDecision.evidenceBullets.take(4).forEach { bullet ->
                                Text(
                                    text = "• $bullet",
                                    style = MonoCaption.copy(fontSize = 10.sp),
                                    color = TextPrimary.copy(alpha = 0.88f)
                                )
                            }
                            if (position.highestObservedRoiPct > 0.0) {
                                Text(
                                    text = "Peak: ${formatPrice(position.peakPrice)} (${formatClockTime(position.peakTimestampMillis)}) • Est Peak Net ${formatSignedGuidanceUsd(position.peakUnrealizedPnlUsd)}",
                                    style = MonoCaption.copy(fontSize = 9.5.sp),
                                    color = TextSecondary
                                )
                            }
                            position.trailingStopAdvice?.newSuggestedSl?.let { newSl ->
                                Text(
                                    text = "Suggested Trail SL: ${formatPrice(newSl)} (${position.trailingStopAdvice.structuralAnchorLabel})",
                                    style = MonoCaption.copy(fontSize = 9.5.sp),
                                    color = GuidanceBullGreen
                                )
                            }
                            position.trailingStopAdvice?.estProtectedNetProfitUsd?.let { floorUsd ->
                                Text(
                                    text = "Protected Profit Floor: ${formatSignedGuidanceUsd(floorUsd)}",
                                    style = MonoCaption.copy(fontSize = 9.5.sp),
                                    color = if (floorUsd >= 0.0) GuidanceBullGreen else TextSecondary
                                )
                            }
                            if (abs(position.accumulatedRealizedPnlUsd) > 0.005) {
                                Text(
                                    text = "Realized PnL: ${formatSignedGuidanceUsd(position.accumulatedRealizedPnlUsd)}",
                                    style = MonoCaption.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                                    color = if (position.accumulatedRealizedPnlUsd >= 0.0) GuidanceBullGreen else GuidanceBearRed
                                )
                            }
                            if (position.guidanceHistory.isNotEmpty()) {
                                HorizontalDivider(color = TerminalBorder.copy(alpha = 0.5f), modifier = Modifier.padding(vertical = 4.dp))
                                position.guidanceHistory.take(10).forEach { h ->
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
                                                style = MonoCaption.copy(fontSize = 9.5.sp, fontWeight = FontWeight.Bold),
                                                color = TextPrimary,
                                                modifier = Modifier.weight(1f),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = formatClockTime(h.timestampMillis),
                                                style = MonoCaption.copy(fontSize = 9.sp),
                                                color = TextMuted
                                            )
                                        }
                                        Text(
                                            text = h.reason,
                                            style = MonoCaption.copy(fontSize = 9.5.sp),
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
private fun PositionStatTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = TextPrimary
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(TerminalSurfaceHigh)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            style = MonoCaption.copy(fontSize = 9.sp, letterSpacing = 0.4.sp),
            color = TextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = value,
            style = MonoMetric.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Bold),
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ActionPillButton(
    text: String,
    accent: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, if (enabled) accent.copy(alpha = 0.5f) else TerminalBorder),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (enabled) accent.copy(alpha = 0.1f) else Color.Transparent,
            contentColor = if (enabled) accent else TextMuted
        ),
        modifier = modifier.minimumInteractiveComponentSize()
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
            color = if (enabled) accent else TextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun CompletedPositionCard(
    position: MonitoredPositionState,
    onOpenSymbolChart: () -> Unit,
    onRemove: () -> Unit
) {
    val pnlColor = if (position.accumulatedRealizedPnlUsd >= 0.0) GuidanceBullGreen else GuidanceBearRed
    val sideColor = if (position.side == ProfitPositionSide.LONG) GuidanceBullGreen else GuidanceBearRed
    Surface(
        color = DeepNavyCanvas,
        border = BorderStroke(1.dp, pnlColor.copy(alpha = 0.4f)),
        shape = CardShape,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("completed_position_card_${position.lifecycleId}")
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
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    CoinLogo(symbol = position.symbol, size = 24.dp)
                    Column {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = position.symbol,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                                color = TextPrimary
                            )
                            GuidanceBadge(text = "${position.side.label} ${position.snapshot.leverage.toInt()}x", color = sideColor)
                            GuidanceBadge(text = position.originKind.label, color = InfoCyan)
                        }
                        Text(
                            text = "Closed ${formatClockTime(position.closedAtMillis ?: position.lastAnalysisTimestampMillis)} • Entry ${formatPrice(position.snapshot.avgEntryPrice)}",
                            style = MonoCaption.copy(fontSize = 10.sp),
                            color = TextMuted
                        )
                    }
                }
                Text(
                    text = formatSignedGuidanceUsd(position.accumulatedRealizedPnlUsd),
                    style = MonoMetric.copy(fontWeight = FontWeight.ExtraBold),
                    color = pnlColor
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Max ROI ${String.format(Locale.US, "%+.1f%%", position.highestObservedRoiPct)} • Booked Qty ${formatQty(position.executedPartialQtyTotal.coerceAtLeast(position.initialQuantity))}",
                    style = MonoCaption.copy(fontSize = 10.sp),
                    color = TextSecondary
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onOpenSymbolChart, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(
                            imageVector = Icons.Default.CandlestickChart,
                            contentDescription = "View chart for ${position.symbol}",
                            tint = TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(onClick = onRemove, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = "Remove completed history item",
                            tint = GuidanceBearRed,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MilestoneChip(cp: ProfitMilestoneCheckpoint) {
    val color = when {
        cp.isBooked -> GuidanceBullGreen
        cp.isCurrentTier -> BinanceGold
        cp.isReached -> InfoCyan
        else -> TextMuted
    }
    Surface(
        color = if (cp.isBooked || cp.isCurrentTier) color.copy(alpha = 0.16f) else TerminalSurfaceHigh,
        border = BorderStroke(1.dp, color.copy(alpha = if (cp.isReached || cp.isBooked) 0.7f else 0.35f)),
        shape = TileShape
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = cp.tierLabel,
                style = MonoCaption.copy(fontSize = 10.5.sp, fontWeight = FontWeight.ExtraBold),
                color = color
            )
            Text(
                text = when {
                    cp.isBooked -> "Booked"
                    cp.isCurrentTier -> "Active"
                    cp.isReached -> "Passed"
                    else -> "Next"
                },
                style = MonoCaption.copy(fontSize = 8.5.sp),
                color = color.copy(alpha = 0.9f)
            )
        }
    }
}

@Composable
fun ManualPositionEntryDialog(
    initialDraft: ManualPositionDraft?,
    availableSymbols: List<String>,
    onSave: (ManualPositionDraft) -> Unit,
    onDismiss: () -> Unit
) {
    var symbol by remember(initialDraft) { mutableStateOf(initialDraft?.symbol ?: "BTCUSDT") }
    var side by remember(initialDraft) { mutableStateOf(initialDraft?.side ?: ProfitPositionSide.LONG) }
    var entryText by remember(initialDraft) {
        mutableStateOf(initialDraft?.entryPrice?.takeIf { it > 0.0 }?.let { formatInputNumber(it) } ?: "")
    }
    var qtyText by remember(initialDraft) {
        mutableStateOf(initialDraft?.quantity?.takeIf { it > 0.0 }?.let { formatInputNumber(it) } ?: "")
    }
    var levText by remember(initialDraft) {
        mutableStateOf((initialDraft?.leverage ?: 10.0).toInt().toString())
    }
    var slText by remember(initialDraft) {
        mutableStateOf(initialDraft?.stopLoss?.takeIf { it > 0.0 }?.let { formatInputNumber(it) } ?: "")
    }
    var tpText by remember(initialDraft) {
        mutableStateOf(initialDraft?.takeProfit?.takeIf { it > 0.0 }?.let { formatInputNumber(it) } ?: "")
    }
    var noteText by remember(initialDraft) { mutableStateOf(initialDraft?.note ?: "") }
    var validationError by remember { mutableStateOf<String?>(null) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = BinanceGold,
        unfocusedBorderColor = TerminalBorder,
        focusedTextColor = TextPrimary,
        unfocusedTextColor = TextPrimary,
        focusedLabelColor = BinanceGold,
        unfocusedLabelColor = TextSecondary
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = TerminalSurface,
        titleContentColor = TextPrimary,
        textContentColor = TextSecondary,
        modifier = Modifier.testTag("manual_position_entry_dialog"),
        title = {
            Text(
                text = "Open Manual Position",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold)
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Tracked locally against live Binance Futures prices. Zero automatic order execution.",
                    style = MonoCaption.copy(fontSize = 10.sp),
                    color = InfoCyan
                )
                OutlinedTextField(
                    value = symbol,
                    onValueChange = { symbol = it.uppercase(Locale.US) },
                    label = { Text("Symbol (e.g. BTCUSDT)") },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("manual_pos_symbol_input")
                )
                if (availableSymbols.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        availableSymbols.take(6).forEach { sym ->
                            Surface(
                                color = if (symbol == sym) BinanceGold.copy(alpha = 0.18f) else TerminalSurfaceHigh,
                                border = BorderStroke(1.dp, if (symbol == sym) BinanceGold else TerminalBorder),
                                shape = PillShape,
                                modifier = Modifier
                                    .clip(PillShape)
                                    .clickable { symbol = sym }
                            ) {
                                Text(
                                    text = sym.removeSuffix("USDT"),
                                    style = MonoCaption.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                                    color = if (symbol == sym) BinanceGold else TextSecondary,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ProfitPositionSide.entries.forEach { option ->
                        val active = side == option
                        val color = if (option == ProfitPositionSide.LONG) GuidanceBullGreen else GuidanceBearRed
                        OutlinedButton(
                            onClick = { side = option },
                            border = BorderStroke(1.2.dp, if (active) color else TerminalBorder),
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("manual_pos_side_${option.name.lowercase(Locale.US)}")
                        ) {
                            Text(
                                text = option.label,
                                fontWeight = FontWeight.ExtraBold,
                                color = if (active) color else TextSecondary
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = entryText,
                        onValueChange = { entryText = it },
                        label = { Text("Entry Price") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        colors = fieldColors,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("manual_pos_entry_input")
                    )
                    OutlinedTextField(
                        value = qtyText,
                        onValueChange = { qtyText = it },
                        label = { Text("Quantity") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        colors = fieldColors,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("manual_pos_qty_input")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = levText,
                        onValueChange = { levText = it },
                        label = { Text("Leverage") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        colors = fieldColors,
                        modifier = Modifier
                            .weight(0.8f)
                            .testTag("manual_pos_leverage_input")
                    )
                    OutlinedTextField(
                        value = slText,
                        onValueChange = { slText = it },
                        label = { Text("SL (Opt)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        colors = fieldColors,
                        modifier = Modifier
                            .weight(1.1f)
                            .testTag("manual_pos_sl_input")
                    )
                    OutlinedTextField(
                        value = tpText,
                        onValueChange = { tpText = it },
                        label = { Text("TP (Opt)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        colors = fieldColors,
                        modifier = Modifier
                            .weight(1.1f)
                            .testTag("manual_pos_tp_input")
                    )
                }
                OutlinedTextField(
                    value = noteText,
                    onValueChange = { noteText = it },
                    label = { Text("Note (optional)") },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )

                validationError?.let { err ->
                    Text(
                        text = err,
                        style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                        color = GuidanceBearRed
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cleanSym = symbol.trim().uppercase(Locale.US)
                    val entry = entryText.toDoubleOrNull()
                    val qty = qtyText.toDoubleOrNull()
                    val lev = levText.toDoubleOrNull() ?: 10.0
                    val sl = slText.toDoubleOrNull()?.takeIf { it > 0.0 }
                    val tp = tpText.toDoubleOrNull()?.takeIf { it > 0.0 }

                    validationError = when {
                        cleanSym.isBlank() -> "Symbol is required."
                        entry == null || !entry.isFinite() || entry <= 0.0 -> "Enter a valid Entry Price."
                        qty == null || !qty.isFinite() || qty <= 0.0 -> "Enter a valid Quantity."
                        lev < 1.0 || lev > 125.0 -> "Leverage must be 1x–125x."
                        sl != null && side == ProfitPositionSide.LONG && sl >= entry -> "LONG Stop Loss must be below entry."
                        sl != null && side == ProfitPositionSide.SHORT && sl <= entry -> "SHORT Stop Loss must be above entry."
                        else -> null
                    }
                    if (validationError == null && entry != null && qty != null) {
                        onSave(
                            ManualPositionDraft(
                                symbol = cleanSym,
                                side = side,
                                entryPrice = entry,
                                quantity = qty,
                                leverage = lev,
                                stopLoss = sl,
                                takeProfit = tp,
                                originKind = initialDraft?.originKind ?: PositionOriginKind.MANUAL_TRACKED,
                                matchedSignalId = initialDraft?.matchedSignalId,
                                timeframeCode = initialDraft?.timeframeCode,
                                note = noteText.trim().takeIf { it.isNotBlank() }
                            )
                        )
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = BinanceGold,
                    contentColor = Color(0xFF0A0D12)
                ),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("save_manual_position_button")
            ) {
                Text("Save Position", fontWeight = FontWeight.ExtraBold)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Text("Cancel", color = TextSecondary)
            }
        }
    )
}

@Composable
private fun MetricMiniColumn(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = TextPrimary
) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MonoCaption.copy(fontSize = 9.5.sp),
            color = TextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = value,
            style = MonoMetric.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Bold),
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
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
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                recommendation.proposedOrderQty?.let { qty ->
                    MetricMiniColumn("Order Qty", formatQty(qty), modifier = Modifier.weight(1f), valueColor = BinanceGold)
                }
                recommendation.proposedClosePct?.let { pct ->
                    MetricMiniColumn("Close %", "${pct.toInt()}%", modifier = Modifier.weight(1f))
                }
                recommendation.remainingQtyAfterAction?.let { rem ->
                    MetricMiniColumn("Remain", formatQty(rem), modifier = Modifier.weight(1f))
                }
                recommendation.proposedStopLoss?.let { sl ->
                    MetricMiniColumn("Proposed SL", formatPrice(sl), modifier = Modifier.weight(1f), valueColor = InfoCyan)
                }
                recommendation.currentExchangeStopLoss?.let { curSl ->
                    MetricMiniColumn("Current SL", formatPrice(curSl), modifier = Modifier.weight(1f))
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                recommendation.estimatedGrossPnlUsd?.let { gross ->
                    MetricMiniColumn("Est. Gross", formatSignedGuidanceUsd(gross), modifier = Modifier.weight(1f))
                }
                recommendation.estimatedFeesAndFundingUsd?.let { fees ->
                    MetricMiniColumn("Est. Fees", "-$${String.format(Locale.US, "%.2f", abs(fees))}", modifier = Modifier.weight(1f), valueColor = GuidanceAmberWarn)
                }
                recommendation.estimatedNetPnlUsd?.let { net ->
                    MetricMiniColumn(
                        "Est. Net PnL",
                        formatSignedGuidanceUsd(net),
                        modifier = Modifier.weight(1f),
                        valueColor = if (net >= 0.0) GuidanceBullGreen else GuidanceBearRed
                    )
                }
                recommendation.expectedNetRr?.let { rr ->
                    MetricMiniColumn("Net R:R", "${String.format(Locale.US, "%.2f", rr)}R", modifier = Modifier.weight(1f))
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
                            contentDescription = "Confirm action",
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

private fun resolveUnifiedActionColor(position: MonitoredPositionState): Color {
    if (!position.exitDecision.isReliableData) return GuidanceNeutralGray
    val prog = position.progressiveExitAssessment?.action
    if (prog == ProgressiveExitAction.RECOMMEND_CLOSE_REMAINING_POSITION) {
        return GuidanceBearRed
    }
    if (prog == ProgressiveExitAction.RECOMMEND_PROFIT_PROTECTION) return GuidanceAmberWarn
    return when (position.exitDecision.primaryAction) {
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

private fun resolvePullbackColor(tier: ReversalExitTier?): Color = when (tier) {
    ReversalExitTier.NORMAL_PULLBACK, null -> GuidanceBullGreen
    ReversalExitTier.MOMENTUM_WEAKENING -> GuidanceAmberWarn
    ReversalExitTier.EARLY_REVERSAL_WARNING -> OrangeEma
    ReversalExitTier.REVERSAL_CONFIRMED,
    ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED -> GuidanceBearRed
}

private fun formatSignedGuidanceUsd(value: Double): String {
    val sign = if (value >= 0.0) "+" else "-"
    return "$sign$${String.format(Locale.US, "%.2f", abs(value))}"
}

private fun formatQty(qty: Double): String = when {
    qty >= 100.0 -> String.format(Locale.US, "%.2f", qty)
    qty >= 1.0 -> String.format(Locale.US, "%.3f", qty)
    else -> String.format(Locale.US, "%.4f", qty)
}

private fun formatInputNumber(v: Double): String = String.format(Locale.US, "%.4f", v).trimEnd('0').trimEnd('.')
