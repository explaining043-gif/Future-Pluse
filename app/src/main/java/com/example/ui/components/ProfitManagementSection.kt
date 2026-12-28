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
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CandlestickChart
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Gavel
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import com.example.profitmanagement.ProfitCalculationEngine
import com.example.ui.trades.CossBadge
import com.example.ui.trades.CossFrame
import com.example.ui.trades.CossFramePanel
import com.example.ui.trades.CossOutlineButton
import com.example.ui.trades.CossPrimaryButton
import com.example.ui.trades.CossSegmentedTabs
import com.example.ui.trades.CossSemanticBadge
import com.example.ui.trades.CossTradeTokens
import java.util.Locale
import kotlin.math.abs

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

/**
 * Trades-tab position tracking & profit management section styled with coss.com/ui
 * neutral Frame/Panel cards, hairline opaque borders, and recessed segmented tabs.
 * All callbacks, validations, confirmation gates, and testTags are preserved intact.
 */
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
        activePositions.filter { it.positionFilterCategory != PositionFilterCategory.COMPLETED_POSITIONS }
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
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Minimal Section Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = "Positions",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.3).sp
                    ),
                    color = CossTradeTokens.Foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        append("Advisory · manual confirm")
                        if (lastSyncMillis > 0L) append(" · ${formatClockTime(lastSyncMillis)}")
                    },
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                    color = CossTradeTokens.Muted,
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
                        imageVector = Icons.Outlined.Add,
                        contentDescription = "Open Manual Position",
                        tint = CossTradeTokens.Secondary,
                        modifier = Modifier.size(19.dp)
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
                            Icons.Outlined.NotificationsActive
                        } else {
                            Icons.Outlined.NotificationsOff
                        },
                        contentDescription = if (alertPreferences.enabled) {
                            "Disable AI position alerts"
                        } else {
                            "Enable AI position alerts"
                        },
                        tint = if (alertPreferences.enabled) CossTradeTokens.Foreground else CossTradeTokens.Muted,
                        modifier = Modifier.size(18.dp)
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
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 1.8.dp,
                            color = CossTradeTokens.Foreground
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = "Refresh live market and exchange positions",
                            tint = CossTradeTokens.Secondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        // Sync Warning Banner (clean coss Alert style)
        if (!errorMessage.isNullOrBlank()) {
            Surface(
                color = CossTradeTokens.Warning.copy(alpha = 0.08f),
                border = BorderStroke(1.dp, CossTradeTokens.Warning.copy(alpha = 0.28f)),
                shape = CossTradeTokens.PanelShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("profit_guidance_error_banner")
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.WarningAmber,
                        contentDescription = "Position sync warning",
                        tint = CossTradeTokens.Warning,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = CossTradeTokens.Foreground,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Pending Action Confirmations Center
        if (activePendingConfirmations.isNotEmpty()) {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.testTag("user_confirmation_center")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Gavel,
                        contentDescription = "Pending Confirmations",
                        tint = CossTradeTokens.Warning,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = "Pending Confirmations (${activePendingConfirmations.size})",
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = CossTradeTokens.Foreground
                    )
                }
                activePendingConfirmations.forEach { conf ->
                    CossConfirmationActionCard(
                        recommendation = conf,
                        isExecuting = isActionExecuting,
                        onConfirm = { onConfirmAction(conf.confirmationId) },
                        onReject = { onRejectAction(conf.confirmationId) }
                    )
                }
            }
        }

        // Equal-width coss.com/ui Segmented Tabs
        CossSegmentedTabs(
            items = PositionFilterCategory.entries,
            selectedItem = selectedFilter,
            labelProvider = { cat ->
                when (cat) {
                    PositionFilterCategory.OPEN_POSITIONS -> "Open"
                    PositionFilterCategory.PARTIALLY_CLOSED -> "Partial"
                    PositionFilterCategory.COMPLETED_POSITIONS -> "Closed"
                }
            },
            countProvider = { cat ->
                when (cat) {
                    PositionFilterCategory.OPEN_POSITIONS -> openPositions.size
                    PositionFilterCategory.PARTIALLY_CLOSED -> partiallyClosedPositions.size
                    PositionFilterCategory.COMPLETED_POSITIONS -> completedPositions.size
                }
            },
            tagProvider = { cat -> "position_filter_tab_${cat.name.lowercase(Locale.US)}" },
            onSelect = { selectedFilter = it }
        )

        // Position Cards or Clean Empty State
        if (displayedPositions.isEmpty()) {
            CossFrame(modifier = Modifier.testTag("profit_guidance_empty_state")) {
                CossFramePanel(
                    padding = 24.dp,
                    modifier = Modifier.padding(4.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            color = Color(0x12FFFFFF),
                            shape = CossTradeTokens.PanelShape,
                            border = BorderStroke(1.dp, CossTradeTokens.Border)
                        ) {
                            Box(
                                modifier = Modifier.size(40.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Inbox,
                                    contentDescription = null,
                                    tint = CossTradeTokens.Muted,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                        Text(
                            text = when (selectedFilter) {
                                PositionFilterCategory.OPEN_POSITIONS -> "No open positions"
                                PositionFilterCategory.PARTIALLY_CLOSED -> "No partial positions"
                                PositionFilterCategory.COMPLETED_POSITIONS -> "No closed positions yet"
                            },
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = (-0.2).sp
                            ),
                            color = CossTradeTokens.Foreground
                        )
                        Text(
                            text = when (selectedFilter) {
                                PositionFilterCategory.OPEN_POSITIONS ->
                                    if (hasExchangeCredentials) {
                                        "Add a manual trade or open a position on Bybit / Binance Demo to track PnL, milestones, and break-even."
                                    } else {
                                        "Track any LONG or SHORT futures position with live prices, or connect exchange keys in Bot Config."
                                    }
                                PositionFilterCategory.PARTIALLY_CLOSED ->
                                    "Positions with confirmed partial bookings appear here while runners stay active."
                                PositionFilterCategory.COMPLETED_POSITIONS ->
                                    "Closed trades appear here with realized net PnL and execution history."
                            },
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp
                            ),
                            color = CossTradeTokens.Muted
                        )
                        if (selectedFilter == PositionFilterCategory.OPEN_POSITIONS) {
                            Spacer(modifier = Modifier.height(6.dp))
                            CossPrimaryButton(
                                text = "Track Manual Position",
                                onClick = onOpenManualPositionClick,
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Outlined.Add,
                                        contentDescription = "Open Manual Position",
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("empty_open_manual_position_button")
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
                    CossCompletedPositionCard(
                        position = pos,
                        onOpenSymbolChart = { onOpenSymbolChart(pos.symbol) },
                        onRemove = { onRemoveClosedPosition(pos.lifecycleId) }
                    )
                } else {
                    CossPositionFrameCard(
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
                                    title = "Confirm Break-Even Stop",
                                    summary = "Move Stop Loss on ${pos.symbol} ${pos.side.label} to Fee-Aware Net BE ${formatPrice(sl)}.",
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
                                    title = "Confirm Trailing Stop",
                                    summary = "Tighten Stop Loss on ${pos.symbol} ${pos.side.label} to ${formatPrice(sl)} (${trail?.structuralAnchorLabel ?: "Adaptive Trail"}).",
                                    estNetPnlUsd = trail?.estProtectedNetProfitUsd
                                )
                            }
                        },
                        onRequestFullClose = {
                            pendingManualDialog = ManualConfirmDialogRequest(
                                position = pos,
                                actionType = ConfirmationActionType.FULL_POSITION_EXIT,
                                title = "Close ${pos.symbol} Position",
                                summary = "Close remaining ${formatQty(pos.snapshot.size)} ${pos.symbol} (${pos.side.label}) at ~${formatPrice(pos.snapshot.effectiveMarketPrice)}.",
                                estNetPnlUsd = pos.metrics.estimatedNetUnrealizedPnlUsd
                            )
                        }
                    )
                }
            }
        }

        // Clean Collapsible Execution Audit Log
        if (executionAudits.isNotEmpty()) {
            CossFrame(modifier = Modifier.testTag("profit_execution_audits_toggle")) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .clickable { showExecutionAudits = !showExecutionAudits }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = "Confirmed execution audit log",
                            tint = CossTradeTokens.Positive,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Action Audit Log (${executionAudits.size})",
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            color = CossTradeTokens.Secondary
                        )
                    }
                    Icon(
                        imageVector = if (showExecutionAudits) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = if (showExecutionAudits) "Collapse audits" else "Expand audits",
                        tint = CossTradeTokens.Muted,
                        modifier = Modifier.size(18.dp)
                    )
                }
                AnimatedVisibility(visible = showExecutionAudits) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 6.dp, end = 6.dp, bottom = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        executionAudits.take(12).forEach { audit ->
                            val statusColor = if (audit.status == ProfitConfirmationStatus.EXECUTED_VERIFIED) {
                                CossTradeTokens.Positive
                            } else {
                                CossTradeTokens.Negative
                            }
                            CossFramePanel(padding = 10.dp) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${audit.symbol} ${audit.side.label} · ${audit.actionType.label}",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                                        color = CossTradeTokens.Foreground,
                                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    CossSemanticBadge(text = audit.status.label, accent = statusColor)
                                }
                                val detailText = buildString {
                                    audit.filledQty?.let { append("Booked ${formatQty(it)} ") }
                                    audit.avgFillPrice?.let { append("@ ${formatPrice(it)} ") }
                                    audit.realizedPnlUsd?.let { append("· Net ${formatSignedGuidanceUsd(it)} ") }
                                    audit.requestedSl?.let { append("SL ${formatPrice(it)} ") }
                                    audit.failureReason?.let { append(it) }
                                }.trim()
                                if (detailText.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Text(
                                        text = detailText,
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                        color = CossTradeTokens.Muted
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
            containerColor = CossTradeTokens.Panel,
            titleContentColor = CossTradeTokens.Foreground,
            textContentColor = CossTradeTokens.Secondary,
            shape = CossTradeTokens.FrameShape,
            title = {
                Text(
                    text = "Book Partial (${pos.symbol})",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Remaining: ${formatQty(pos.snapshot.size)} ${pos.symbol}. Suggested: $suggestedPct%.",
                        style = MaterialTheme.typography.bodySmall,
                        color = CossTradeTokens.Secondary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        presets.forEach { pct ->
                            val isRecommended = pct == suggestedPct
                            val clickHandler = {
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
                                    title = "Confirm $pct% Partial Close",
                                    summary = "Book $pct% (~${formatQty(estQty)} ${pos.symbol}) at ${formatPrice(pos.snapshot.effectiveMarketPrice)} and leave ~${formatQty((pos.snapshot.size - estQty).coerceAtLeast(0.0))} ${pos.symbol} running.",
                                    estNetPnlUsd = estNet
                                )
                            }
                            if (isRecommended) {
                                CossPrimaryButton(
                                    text = "$pct%",
                                    onClick = clickHandler,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("partial_pct_option_$pct")
                                )
                            } else {
                                CossOutlineButton(
                                    text = "$pct%",
                                    onClick = clickHandler,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("partial_pct_option_$pct")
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
                    Text("Cancel", color = CossTradeTokens.Secondary)
                }
            }
        )
    }

    // Explicit Manual Action Confirmation Dialog
    pendingManualDialog?.let { req ->
        AlertDialog(
            onDismissRequest = { pendingManualDialog = null },
            containerColor = CossTradeTokens.Panel,
            titleContentColor = CossTradeTokens.Foreground,
            textContentColor = CossTradeTokens.Secondary,
            shape = CossTradeTokens.FrameShape,
            modifier = Modifier.testTag("manual_action_confirm_dialog"),
            title = {
                Text(
                    text = req.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = req.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = CossTradeTokens.Foreground
                    )
                    req.estNetPnlUsd?.let { pnl ->
                        Text(
                            text = "Estimated Net PnL / Floor: ${formatSignedGuidanceUsd(pnl)}",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = if (pnl >= 0.0) CossTradeTokens.Positive else CossTradeTokens.Negative
                        )
                    }
                    Text(
                        text = when {
                            req.position.isManualPosition ->
                                "Manual local tracking only — updates balance cleanly without exchange orders."
                            req.position.exchangeEnvironmentCode.startsWith("BINANCE", ignoreCase = true) ->
                                "Binance Demo/Futures positions are read-only here. Use Cloud Auto Management or execute on Binance."
                            else ->
                                "Submitted to Bybit V5 after safety revalidation."
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = CossTradeTokens.Muted
                    )
                }
            },
            confirmButton = {
                CossPrimaryButton(
                    text = "Confirm",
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
                    modifier = Modifier.testTag("manual_dialog_confirm_button")
                )
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingManualDialog = null },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("manual_dialog_cancel_button")
                ) {
                    Text("Cancel", color = CossTradeTokens.Secondary)
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CossPositionFrameCard(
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

    val sideColor = if (position.side == ProfitPositionSide.LONG) CossTradeTokens.Positive else CossTradeTokens.Negative
    val netColor = if (position.metrics.estimatedNetUnrealizedPnlUsd >= 0.0) CossTradeTokens.Positive else CossTradeTokens.Negative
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
        !position.exitDecision.isReliableData -> "Wait for Data"
        prog != null -> prog.action.label
        else -> position.exitDecision.primaryAction.label
    }
    val pullbackBadgeLabel = prog?.pullbackVsReversalLabel
        ?: position.geminiAnalysis?.pullbackClassification?.replace('_', ' ')
        ?: position.reversalAssessment?.tier?.label

    val originLabel = when {
        position.exchangeEnvironmentCode.equals("BINANCE_DEMO", ignoreCase = true) -> "Binance Demo"
        position.exchangeEnvironmentCode.equals("BINANCE_TESTNET", ignoreCase = true) -> "Binance Test"
        position.exchangeEnvironmentCode.equals("BINANCE_LIVE", ignoreCase = true) -> "Binance Live"
        position.exchangeEnvironmentCode.equals("BYBIT_DEMO", ignoreCase = true) -> "Bybit Demo"
        position.exchangeEnvironmentCode.equals("BYBIT_TESTNET", ignoreCase = true) -> "Bybit Test"
        position.exchangeEnvironmentCode.equals("BYBIT_LIVE", ignoreCase = true) -> "Bybit Live"
        position.originKind == PositionOriginKind.MANUAL_TRACKED -> "Manual"
        position.originKind == PositionOriginKind.FUTUREPLUS_SIGNAL -> "Signal"
        position.originKind == PositionOriginKind.FUTUREPLUS_AUTO_MATCHED -> "Auto"
        else -> "Exchange"
    }

    CossFrame(
        modifier = Modifier.testTag("profit_guidance_card_${position.symbol}_${position.positionIdx}")
    ) {
        // Inner Main Panel
        CossFramePanel(
            padding = 12.dp,
            modifier = Modifier.padding(start = 3.dp, end = 3.dp, top = 3.dp)
        ) {
            // 1. Identity & PnL Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                        .clickable(onClick = onOpenSymbolChart)
                ) {
                    CoinLogo(symbol = position.symbol, size = 32.dp)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = position.symbol,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = (-0.2).sp
                            ),
                            color = CossTradeTokens.Foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            CossSemanticBadge(
                                text = "${position.side.label} ${position.snapshot.leverage.toInt()}x",
                                accent = sideColor
                            )
                            CossBadge(text = originLabel)
                            if (position.isPaused) {
                                CossSemanticBadge(text = "Paused", accent = CossTradeTokens.Warning)
                            }
                        }
                    }
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = formatSignedGuidanceUsd(position.metrics.estimatedNetUnrealizedPnlUsd),
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.4).sp
                        ),
                        color = netColor,
                        maxLines = 1
                    )
                    Text(
                        text = "${String.format(Locale.US, "%+.1f%%", position.metrics.netRoePct)} · ${String.format(Locale.US, "%+.2f", position.metrics.currentRMultiple)}R",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        color = netColor.copy(alpha = 0.88f),
                        maxLines = 1
                    )
                    Text(
                        text = ageLabel,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = CossTradeTokens.Muted
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            HorizontalDivider(color = CossTradeTokens.Divider, thickness = 1.dp)
            Spacer(modifier = Modifier.height(8.dp))

            // 2. Clean Open 2x2 Key-Value Grid (zero nested card clutter)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CossDataField(
                        label = "Entry Price",
                        value = formatPrice(position.snapshot.avgEntryPrice),
                        modifier = Modifier.weight(1f)
                    )
                    CossDataField(
                        label = "Mark Price",
                        value = formatPrice(position.snapshot.effectiveMarketPrice),
                        valueColor = netColor,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CossDataField(
                        label = "Size (Rem / Init)",
                        value = "${formatQty(position.snapshot.size)} / ${formatQty(position.initialQuantity)}",
                        modifier = Modifier.weight(1f)
                    )
                    CossDataField(
                        label = "Stop Loss",
                        value = position.snapshot.exchangeStopLoss?.let { formatPrice(it) } ?: "Not set",
                        valueColor = if (position.snapshot.exchangeStopLoss == null) CossTradeTokens.Warning else CossTradeTokens.Foreground,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // 3. Calm Advisory Strip (thin semantic accent bar + neutral text)
            val explanationText = position.geminiAnalysis?.summary?.takeIf { it.isNotBlank() }
                ?: prog?.rationale?.takeIf { it.isNotBlank() }
                ?: position.exitDecision.explanation
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .clip(CossTradeTokens.ControlShape)
                    .background(Color(0x09FFFFFF))
                    .testTag("profit_guidance_action_banner_${position.symbol}")
            ) {
                Box(
                    modifier = Modifier
                        .width(2.5.dp)
                        .fillMaxHeight()
                        .background(actionColor)
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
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
                            CossSemanticBadge(text = primaryActionHeadline, accent = actionColor)
                            if (position.exitDecision.isReliableData) {
                                CossBadge(
                                    text = "${prog?.confidencePct ?: position.exitDecision.confidencePct}%",
                                    foreground = CossTradeTokens.Foreground
                                )
                            } else {
                                CossSemanticBadge(text = "No data", accent = CossTradeTokens.Warning)
                            }
                            if (!pullbackBadgeLabel.isNullOrBlank()) {
                                CossSemanticBadge(
                                    text = pullbackBadgeLabel,
                                    accent = resolvePullbackColor(position.reversalAssessment?.tier)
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
                                imageVector = Icons.Outlined.AutoAwesome,
                                contentDescription = "Refresh AI Position Insight",
                                tint = CossTradeTokens.Secondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    Text(
                        text = position.exitDecision.headline,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        color = CossTradeTokens.Foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = explanationText,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp
                        ),
                        color = CossTradeTokens.Secondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // 4. Milestones Strip
            if (position.milestoneCheckpoints.isNotEmpty() || position.extendedTrendMode) {
                Spacer(modifier = Modifier.height(12.dp))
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
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            color = CossTradeTokens.Muted
                        )
                        if (position.extendedTrendMode) {
                            CossSemanticBadge(text = "Extended ≥300%", accent = CossTradeTokens.Positive)
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        position.milestoneCheckpoints.forEach { cp ->
                            CossMilestoneChip(cp)
                        }
                    }
                }
            }

            // 5. Hairline-divided Protection Metrics Row
            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = CossTradeTokens.Divider, thickness = 1.dp)
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("profit_protection_panel_${position.symbol}"),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CossMiniStat(
                    label = "Max ROI",
                    value = String.format(Locale.US, "%+.1f%%", position.highestObservedRoiPct),
                    valueColor = CossTradeTokens.Positive,
                    modifier = Modifier.weight(1f)
                )
                CossMiniStat(
                    label = "Giveback",
                    value = if (gb != null && gb.maxAchievedRoiPct > 0.0) {
                        "${String.format(Locale.US, "%.1f", gb.givebackRoiPct)}%"
                    } else "0.0%",
                    valueColor = if ((gb?.givebackRiskScore ?: 0) >= 55) CossTradeTokens.Warning else CossTradeTokens.Secondary,
                    modifier = Modifier.weight(1f)
                )
                CossMiniStat(
                    label = "Net BE",
                    value = position.breakEvenAdvice?.let { formatPrice(it.netBreakEvenPrice) } ?: "—",
                    valueColor = CossTradeTokens.Foreground,
                    modifier = Modifier.weight(1f)
                )
                CossMiniStat(
                    label = "Risk",
                    value = gb?.let { "${it.givebackRiskScore}/100" } ?: "—",
                    valueColor = when {
                        (gb?.givebackRiskScore ?: 0) >= 70 -> CossTradeTokens.Negative
                        (gb?.givebackRiskScore ?: 0) >= 45 -> CossTradeTokens.Warning
                        else -> CossTradeTokens.Positive
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Frame Footer Actions (outside inner panel — signature coss.com/ui CardFrame pattern)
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
                .padding(horizontal = 10.dp, vertical = 10.dp)
                .testTag("manual_controls_${position.symbol}")
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CossOutlineButton(
                    text = "Book Partial",
                    enabled = !isActionExecuting && position.snapshot.size > 0.0,
                    onClick = onOpenPartialPicker,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("manual_book_partial_button_${position.symbol}")
                )
                CossOutlineButton(
                    text = "Move BE",
                    enabled = !isActionExecuting && canMoveBe,
                    onClick = onRequestMoveBe,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("manual_move_be_button_${position.symbol}")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CossOutlineButton(
                    text = "Trail SL",
                    enabled = !isActionExecuting && canTrail,
                    onClick = onRequestTrailSl,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("manual_trail_sl_button_${position.symbol}")
                )
                CossOutlineButton(
                    text = "Close",
                    destructive = true,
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
                        imageVector = if (position.isPaused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                        contentDescription = if (position.isPaused) "Resume alerts" else "Pause alerts",
                        tint = if (position.isPaused) CossTradeTokens.Positive else CossTradeTokens.Secondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = onOpenSymbolChart,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("open_position_chart_${position.symbol}")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CandlestickChart,
                        contentDescription = "Open chart for ${position.symbol}",
                        tint = CossTradeTokens.Secondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // Expandable Details & Timeline Footer
        HorizontalDivider(color = CossTradeTokens.Divider, thickness = 1.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("profit_guidance_history_toggle_${position.symbol}")
                .clickable { detailsExpanded = !detailsExpanded }
                .padding(horizontal = 14.dp, vertical = 11.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Details & Timeline (${position.guidanceHistory.size})",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    color = CossTradeTokens.Muted
                )
                Icon(
                    imageVector = if (detailsExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = if (detailsExpanded) "Collapse details" else "Expand details",
                    tint = CossTradeTokens.Muted,
                    modifier = Modifier.size(16.dp)
                )
            }
            AnimatedVisibility(visible = detailsExpanded) {
                Column(
                    modifier = Modifier.padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    position.geminiAnalysis?.riskWarning?.takeIf { it.isNotBlank() }?.let { warn ->
                        Text(
                            text = "Risk Note: $warn",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Medium),
                            color = CossTradeTokens.Warning
                        )
                    }
                    position.exitDecision.evidenceBullets.take(4).forEach { bullet ->
                        Text(
                            text = "• $bullet",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = CossTradeTokens.Secondary
                        )
                    }
                    if (position.highestObservedRoiPct > 0.0) {
                        Text(
                            text = "Peak ${formatPrice(position.peakPrice)} (${formatClockTime(position.peakTimestampMillis)}) · Est Net ${formatSignedGuidanceUsd(position.peakUnrealizedPnlUsd)}",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = CossTradeTokens.Muted
                        )
                    }
                    position.trailingStopAdvice?.newSuggestedSl?.let { newSl ->
                        Text(
                            text = "Suggested Trail SL: ${formatPrice(newSl)} (${position.trailingStopAdvice.structuralAnchorLabel})",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = CossTradeTokens.Positive
                        )
                    }
                    position.trailingStopAdvice?.estProtectedNetProfitUsd?.let { floorUsd ->
                        Text(
                            text = "Protected Profit Floor: ${formatSignedGuidanceUsd(floorUsd)}",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = if (floorUsd >= 0.0) CossTradeTokens.Positive else CossTradeTokens.Secondary
                        )
                    }
                    if (abs(position.accumulatedRealizedPnlUsd) > 0.005) {
                        Text(
                            text = "Realized PnL: ${formatSignedGuidanceUsd(position.accumulatedRealizedPnlUsd)}",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Medium),
                            color = if (position.accumulatedRealizedPnlUsd >= 0.0) CossTradeTokens.Positive else CossTradeTokens.Negative
                        )
                    }
                    if (position.guidanceHistory.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(2.dp))
                        HorizontalDivider(color = CossTradeTokens.Divider, thickness = 1.dp)
                        Spacer(modifier = Modifier.height(4.dp))
                        position.guidanceHistory.take(10).forEach { h ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0x0BFFFFFF))
                                    .padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "${h.previousAction?.label ?: "INIT"} → ${h.newAction.label}",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Medium
                                        ),
                                        color = CossTradeTokens.Foreground,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = formatClockTime(h.timestampMillis),
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                        color = CossTradeTokens.Muted
                                    )
                                }
                                Text(
                                    text = h.reason,
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.5.sp),
                                    color = CossTradeTokens.Secondary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CossDataField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = CossTradeTokens.Foreground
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
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = (-0.1).sp
            ),
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun CossMiniStat(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = CossTradeTokens.Foreground
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
            color = CossTradeTokens.Muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            ),
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun CossCompletedPositionCard(
    position: MonitoredPositionState,
    onOpenSymbolChart: () -> Unit,
    onRemove: () -> Unit
) {
    val pnlColor = if (position.accumulatedRealizedPnlUsd >= 0.0) CossTradeTokens.Positive else CossTradeTokens.Negative
    val sideColor = if (position.side == ProfitPositionSide.LONG) CossTradeTokens.Positive else CossTradeTokens.Negative
    CossFrame(
        modifier = Modifier.testTag("completed_position_card_${position.lifecycleId}")
    ) {
        CossFramePanel(
            padding = 12.dp,
            modifier = Modifier.padding(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                ) {
                    CoinLogo(symbol = position.symbol, size = 26.dp)
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = position.symbol,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = CossTradeTokens.Foreground
                            )
                            CossSemanticBadge(
                                text = "${position.side.label} ${position.snapshot.leverage.toInt()}x",
                                accent = sideColor
                            )
                            CossBadge(text = position.originKind.label)
                        }
                        Text(
                            text = "Closed ${formatClockTime(position.closedAtMillis ?: position.lastAnalysisTimestampMillis)} · Entry ${formatPrice(position.snapshot.avgEntryPrice)}",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = CossTradeTokens.Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Text(
                    text = formatSignedGuidanceUsd(position.accumulatedRealizedPnlUsd),
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = pnlColor
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Max ROI ${String.format(Locale.US, "%+.1f%%", position.highestObservedRoiPct)} · Qty ${formatQty(position.executedPartialQtyTotal.coerceAtLeast(position.initialQuantity))}",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = CossTradeTokens.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onOpenSymbolChart, modifier = Modifier.minimumInteractiveComponentSize()) {
                    Icon(
                        imageVector = Icons.Outlined.CandlestickChart,
                        contentDescription = "View chart for ${position.symbol}",
                        tint = CossTradeTokens.Secondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(onClick = onRemove, modifier = Modifier.minimumInteractiveComponentSize()) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = "Remove completed history item",
                        tint = CossTradeTokens.Negative,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun CossMilestoneChip(cp: ProfitMilestoneCheckpoint) {
    val accent = when {
        cp.isBooked -> CossTradeTokens.Positive
        cp.isCurrentTier -> CossTradeTokens.Foreground
        cp.isReached -> CossTradeTokens.Info
        else -> CossTradeTokens.Muted
    }
    Surface(
        color = when {
            cp.isBooked -> CossTradeTokens.Positive.copy(alpha = 0.10f)
            cp.isCurrentTier -> Color(0x18FFFFFF)
            else -> Color(0x08FFFFFF)
        },
        border = BorderStroke(
            1.dp,
            when {
                cp.isBooked -> CossTradeTokens.Positive.copy(alpha = 0.30f)
                cp.isCurrentTier -> CossTradeTokens.BorderStrong
                else -> CossTradeTokens.Divider
            }
        ),
        shape = CossTradeTokens.ControlShape
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = cp.tierLabel,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = accent
            )
            Text(
                text = when {
                    cp.isBooked -> "Booked"
                    cp.isCurrentTier -> "Active"
                    cp.isReached -> "Passed"
                    else -> "Next"
                },
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
                color = accent.copy(alpha = 0.8f)
            )
        }
    }
}

@Composable
private fun CossConfirmationActionCard(
    recommendation: PendingConfirmationRecommendation,
    isExecuting: Boolean,
    onConfirm: () -> Unit,
    onReject: () -> Unit
) {
    val sideColor = if (recommendation.side == ProfitPositionSide.LONG) CossTradeTokens.Positive else CossTradeTokens.Negative
    val remainingSec = ((recommendation.expiresAtMillis - System.currentTimeMillis()).coerceAtLeast(0L) / 1000L)
    val expiryLabel = if (remainingSec >= 60L) "${remainingSec / 60L}m ${remainingSec % 60L}s" else "${remainingSec}s"

    CossFrame(
        borderColor = CossTradeTokens.Warning.copy(alpha = 0.38f),
        modifier = Modifier.testTag("confirmation_action_card_${recommendation.confirmationId}")
    ) {
        CossFramePanel(
            padding = 14.dp,
            modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    CossSemanticBadge(text = recommendation.actionType.label, accent = CossTradeTokens.Warning)
                    CossSemanticBadge(text = "${recommendation.symbol} ${recommendation.side.label}", accent = sideColor)
                }
                Text(
                    text = expiryLabel,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = CossTradeTokens.Muted
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = recommendation.title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = CossTradeTokens.Foreground
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = recommendation.reason,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                color = CossTradeTokens.Secondary
            )

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                recommendation.proposedOrderQty?.let { qty ->
                    CossMiniStat("Order Qty", formatQty(qty), modifier = Modifier.weight(1f))
                }
                recommendation.proposedClosePct?.let { pct ->
                    CossMiniStat("Close %", "${pct.toInt()}%", modifier = Modifier.weight(1f))
                }
                recommendation.remainingQtyAfterAction?.let { rem ->
                    CossMiniStat("Remain", formatQty(rem), modifier = Modifier.weight(1f))
                }
                recommendation.proposedStopLoss?.let { sl ->
                    CossMiniStat("Proposed SL", formatPrice(sl), modifier = Modifier.weight(1f))
                }
                recommendation.currentExchangeStopLoss?.let { curSl ->
                    CossMiniStat("Current SL", formatPrice(curSl), modifier = Modifier.weight(1f))
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                recommendation.estimatedGrossPnlUsd?.let { gross ->
                    CossMiniStat("Gross", formatSignedGuidanceUsd(gross), modifier = Modifier.weight(1f))
                }
                recommendation.estimatedFeesAndFundingUsd?.let { fees ->
                    CossMiniStat("Fees", "-$${String.format(Locale.US, "%.2f", abs(fees))}", modifier = Modifier.weight(1f), valueColor = CossTradeTokens.Warning)
                }
                recommendation.estimatedNetPnlUsd?.let { net ->
                    CossMiniStat(
                        "Net PnL",
                        formatSignedGuidanceUsd(net),
                        modifier = Modifier.weight(1f),
                        valueColor = if (net >= 0.0) CossTradeTokens.Positive else CossTradeTokens.Negative
                    )
                }
                recommendation.expectedNetRr?.let { rr ->
                    CossMiniStat("Net R:R", "${String.format(Locale.US, "%.2f", rr)}R", modifier = Modifier.weight(1f))
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CossPrimaryButton(
                text = if (isExecuting) "Executing…" else "Confirm",
                enabled = !isExecuting,
                onClick = onConfirm,
                leadingIcon = if (isExecuting) {
                    {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 1.8.dp,
                            color = CossTradeTokens.PrimaryFg
                        )
                    }
                } else {
                    {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = "Confirm action",
                            modifier = Modifier.size(16.dp)
                        )
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .testTag("confirm_action_button_${recommendation.confirmationId}")
            )

            CossOutlineButton(
                text = "Reject",
                enabled = !isExecuting,
                onClick = onReject,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = "Reject recommendation",
                        tint = CossTradeTokens.Secondary,
                        modifier = Modifier.size(16.dp)
                    )
                },
                modifier = Modifier.testTag("reject_action_button_${recommendation.confirmationId}")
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
        focusedBorderColor = CossTradeTokens.Foreground,
        unfocusedBorderColor = CossTradeTokens.BorderStrong,
        focusedTextColor = CossTradeTokens.Foreground,
        unfocusedTextColor = CossTradeTokens.Foreground,
        focusedLabelColor = CossTradeTokens.Foreground,
        unfocusedLabelColor = CossTradeTokens.Muted,
        cursorColor = CossTradeTokens.Foreground
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CossTradeTokens.Panel,
        titleContentColor = CossTradeTokens.Foreground,
        textContentColor = CossTradeTokens.Secondary,
        shape = CossTradeTokens.FrameShape,
        modifier = Modifier.testTag("manual_position_entry_dialog"),
        title = {
            Text(
                text = "Track Manual Position",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Tracked locally against live Binance Futures prices. Zero automatic exchange orders.",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                    color = CossTradeTokens.Muted
                )
                OutlinedTextField(
                    value = symbol,
                    onValueChange = { symbol = it.uppercase(Locale.US) },
                    label = { Text("Symbol (e.g. BTCUSDT)") },
                    singleLine = true,
                    shape = CossTradeTokens.ControlShape,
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
                            val isSelected = symbol == sym
                            Surface(
                                color = if (isSelected) CossTradeTokens.PrimaryBg else Color(0x0DFFFFFF),
                                border = BorderStroke(1.dp, if (isSelected) CossTradeTokens.PrimaryBg else CossTradeTokens.Border),
                                shape = CossTradeTokens.PillShape,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(CossTradeTokens.PillShape)
                                    .clickable { symbol = sym }
                            ) {
                                Text(
                                    text = sym.removeSuffix("USDT"),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium
                                    ),
                                    color = if (isSelected) CossTradeTokens.PrimaryFg else CossTradeTokens.Secondary,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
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
                        val color = if (option == ProfitPositionSide.LONG) CossTradeTokens.Positive else CossTradeTokens.Negative
                        CossOutlineButton(
                            text = option.label,
                            accent = if (active) color else null,
                            onClick = { side = option },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("manual_pos_side_${option.name.lowercase(Locale.US)}")
                        )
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
                        shape = CossTradeTokens.ControlShape,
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
                        shape = CossTradeTokens.ControlShape,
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
                        label = { Text("Lev") },
                        singleLine = true,
                        shape = CossTradeTokens.ControlShape,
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
                        shape = CossTradeTokens.ControlShape,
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
                        shape = CossTradeTokens.ControlShape,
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
                    shape = CossTradeTokens.ControlShape,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )

                validationError?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = CossTradeTokens.Negative
                    )
                }
            }
        },
        confirmButton = {
            CossPrimaryButton(
                text = "Save Position",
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
                modifier = Modifier.testTag("save_manual_position_button")
            )
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Text("Cancel", color = CossTradeTokens.Secondary)
            }
        }
    )
}

private fun resolveUnifiedActionColor(position: MonitoredPositionState): Color {
    if (!position.exitDecision.isReliableData) return CossTradeTokens.Muted
    val prog = position.progressiveExitAssessment?.action
    if (prog == ProgressiveExitAction.RECOMMEND_CLOSE_REMAINING_POSITION) {
        return CossTradeTokens.Negative
    }
    if (prog == ProgressiveExitAction.RECOMMEND_PROFIT_PROTECTION) return CossTradeTokens.Warning
    return when (position.exitDecision.primaryAction) {
        ProfitExitAction.HOLD,
        ProfitExitAction.CONSIDER_TRAILING_STOP,
        ProfitExitAction.CONSIDER_BREAK_EVEN,
        ProfitExitAction.BOOK_PARTIAL_PROFIT,
        ProfitExitAction.PREPARE_PARTIAL_PROFIT -> CossTradeTokens.Positive
        ProfitExitAction.HOLD_WITH_CAUTION,
        ProfitExitAction.PROTECT_PROFIT -> CossTradeTokens.Warning
        ProfitExitAction.REVERSAL_WARNING,
        ProfitExitAction.CONSIDER_EXIT,
        ProfitExitAction.EXIT_RECOMMENDED -> CossTradeTokens.Negative
        ProfitExitAction.NO_GUIDANCE_DATA_UNAVAILABLE -> CossTradeTokens.Muted
    }
}

private fun resolvePullbackColor(tier: ReversalExitTier?): Color = when (tier) {
    ReversalExitTier.NORMAL_PULLBACK, null -> CossTradeTokens.Positive
    ReversalExitTier.MOMENTUM_WEAKENING -> CossTradeTokens.Warning
    ReversalExitTier.EARLY_REVERSAL_WARNING -> CossTradeTokens.Warning
    ReversalExitTier.REVERSAL_CONFIRMED,
    ReversalExitTier.ORIGINAL_TRADE_THESIS_INVALIDATED -> CossTradeTokens.Negative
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
