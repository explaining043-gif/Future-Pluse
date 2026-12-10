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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.ConfirmationStatus
import com.example.model.FailedBreakoutAnalysis
import com.example.model.FailedBreakoutDirection
import com.example.model.FibPriceInteraction
import com.example.model.FibonacciAnalysis
import com.example.model.ModuleDataQuality
import com.example.model.ReversalDirection
import com.example.model.ReversalLifecycleState
import com.example.model.ReversalRiskLevel
import com.example.model.SmartEntryTimingAnalysis
import com.example.model.SmartEntryTimingState
import com.example.model.TrendReversalAnalysis
import com.example.ui.theme.BearCrimson
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BullEmerald
import com.example.ui.theme.DeepNavyCanvas
import com.example.ui.theme.InfoCyan
import com.example.ui.theme.MonoCaption
import com.example.ui.theme.MonoMetric
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalSurface
import com.example.ui.theme.TerminalSurfaceHigh
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TileShape
import com.example.ui.theme.VioletSignal
import java.util.Locale

fun timingStateColor(state: SmartEntryTimingState): Color = when (state) {
    SmartEntryTimingState.ENTER_NOW -> BullEmerald
    SmartEntryTimingState.WAIT_PULLBACK -> BinanceGold
    SmartEntryTimingState.WAIT_CONFIRMATION -> InfoCyan
    SmartEntryTimingState.NO_TRADE -> BearCrimson
}

@Composable
fun SmartEntryTimingCard(
    timing: SmartEntryTimingAnalysis,
    contextKey: String = "",
    modifier: Modifier = Modifier
) {
    val stateColor = timingStateColor(timing.timingState)
    var showBreakdown by rememberSaveable(contextKey, timing.timingState.name, "timing_breakdown") {
        mutableStateOf(false)
    }

    Surface(
        color = DeepNavyCanvas,
        border = BorderStroke(1.dp, stateColor.copy(alpha = 0.45f)),
        shape = TileShape,
        modifier = modifier
            .fillMaxWidth()
            .testTag("smart_entry_timing_card")
    ) {
        Column(modifier = Modifier.padding(11.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(
                        imageVector = Icons.Default.Schedule,
                        contentDescription = "Smart Entry Timing",
                        tint = stateColor,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Column {
                        Text(
                            text = "SMART ENTRY TIMING",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = TextSecondary
                        )
                        Text(
                            text = "Entry Quality Score: ${timing.entryQualityScore}/100 • ${timing.qualityRatingLabel}",
                            style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                            color = TextPrimary
                        )
                    }
                }
                V2Badge(
                    text = timing.timingState.shortLabel,
                    fgColor = stateColor,
                    bgColor = stateColor.copy(alpha = 0.14f),
                    borderColor = stateColor.copy(alpha = 0.45f)
                )
            }

            // Progress bar for Entry Quality Score (explicitly separate from Win Probability)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(ObsidianBg)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth((timing.entryQualityScore / 100f).coerceIn(0.03f, 1f))
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(3.dp))
                        .background(stateColor)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val zoneLabel = if (timing.suggestedEntryZoneLower != null && timing.suggestedEntryZoneUpper != null) {
                    "${formatPrice(timing.suggestedEntryZoneLower)}–${formatPrice(timing.suggestedEntryZoneUpper)}"
                } else {
                    "--"
                }
                V2RecessedTile(
                    label = "ENTRY ZONE",
                    value = zoneLabel,
                    valueColor = InfoCyan,
                    modifier = Modifier.weight(1f)
                )
                V2RecessedTile(
                    label = "INVALIDATION",
                    value = timing.invalidationPrice?.let { formatPrice(it) } ?: "--",
                    valueColor = BearCrimson,
                    modifier = Modifier.weight(1f)
                )
            }

            timing.confirmationCondition?.let { cond ->
                Text(
                    text = cond,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }

            timing.activeTrapWarning?.let { trap ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.WarningAmber,
                        contentDescription = "Trap Warning",
                        tint = BearCrimson,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = trap,
                        style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                        color = BearCrimson
                    )
                }
            }

            timing.invalidationReason?.let { inv ->
                Text(
                    text = "Invalidation: $inv",
                    style = MonoCaption,
                    color = TextMuted
                )
            }

            Surface(
                color = TerminalSurface,
                border = BorderStroke(1.dp, TerminalBorder),
                shape = TileShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(TileShape)
                    .clickable { showBreakdown = !showBreakdown }
                    .minimumInteractiveComponentSize()
                    .testTag("entry_timing_breakdown_toggle")
            ) {
                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Entry Quality Score Breakdown (${timing.categoryBreakdowns.size} categories)",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = TextPrimary
                        )
                        Icon(
                            imageVector = if (showBreakdown) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (showBreakdown) "Collapse score breakdown" else "Expand score breakdown",
                            tint = TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    AnimatedVisibility(visible = showBreakdown) {
                        Column(
                            modifier = Modifier.padding(top = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            timing.categoryBreakdowns.forEach { cat ->
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = cat.categoryName,
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                            color = TextPrimary
                                        )
                                        Text(
                                            text = "${cat.score}/${cat.maxScore}",
                                            style = MonoMetric,
                                            color = if (cat.score >= cat.maxScore * 0.7) BullEmerald else BinanceGold
                                        )
                                    }
                                    cat.factors.forEach { factor ->
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(ObsidianBg.copy(alpha = 0.65f), TileShape)
                                                .padding(horizontal = 8.dp, vertical = 5.dp),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Text(
                                                    text = "${factor.factorName} (${String.format(Locale.US, "%.0f%%", factor.weightPct)})",
                                                    style = MonoCaption.copy(fontWeight = FontWeight.SemiBold),
                                                    color = TextSecondary
                                                )
                                                Text(
                                                    text = "${factor.score}/${factor.maxScore}",
                                                    style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                                                    color = if (factor.score >= factor.maxScore * 0.7) BullEmerald else TextPrimary
                                                )
                                            }
                                            factor.positiveFactors.forEach { p ->
                                                Text("+ $p", style = MonoCaption, color = BullEmerald)
                                            }
                                            factor.negativeFactors.forEach { n ->
                                                Text("− $n", style = MonoCaption, color = BearCrimson)
                                            }
                                            factor.missingOrUnavailable.forEach { m ->
                                                Text("○ Missing/Excluded: $m", style = MonoCaption, color = TextMuted)
                                            }
                                        }
                                    }
                                    HorizontalDivider(color = TerminalBorder.copy(alpha = 0.4f))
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
fun FibonacciAnalysisPanel(
    fib: FibonacciAnalysis,
    modifier: Modifier = Modifier
) {
    val accent = when (fib.activeInteraction) {
        FibPriceInteraction.REJECTING -> BullEmerald
        FibPriceInteraction.TOUCHING -> InfoCyan
        FibPriceInteraction.APPROACHING -> BinanceGold
        FibPriceInteraction.NONE -> VioletSignal
    }

    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, TerminalBorder),
        shape = TileShape,
        modifier = modifier
            .fillMaxWidth()
            .testTag("fibonacci_analysis_panel")
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ShowChart,
                        contentDescription = "Fibonacci Analysis",
                        tint = accent,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = "Fibonacci & Golden Pocket (${fib.timeframe.label})",
                        style = MaterialTheme.typography.labelMedium,
                        color = accent
                    )
                }
                if (fib.activeInteraction != FibPriceInteraction.NONE) {
                    V2Badge(
                        text = fib.activeInteraction.label.uppercase(),
                        fgColor = accent,
                        bgColor = accent.copy(alpha = 0.14f),
                        borderColor = accent.copy(alpha = 0.4f)
                    )
                }
            }

            if (fib.dataQuality == ModuleDataQuality.UNAVAILABLE) {
                Text(fib.summary, style = MonoCaption, color = TextMuted)
            } else {
                Text(
                    text = "${fib.direction.label}: Swing Low ${fib.swingLowPrice?.let { formatPrice(it) } ?: "--"} ↔ High ${fib.swingHighPrice?.let { formatPrice(it) } ?: "--"}",
                    style = MonoCaption,
                    color = TextPrimary
                )
                fib.goldenPocket?.let { gp ->
                    val gpColor = if (gp.isPriceInside) BullEmerald else BinanceGold
                    Text(
                        text = "Golden Pocket (0.618–0.650): ${formatPrice(gp.lowerPrice)} – ${formatPrice(gp.upperPrice)} (${String.format(Locale.US, "%.2f", gp.distanceAtr)}x ATR • ${gp.interaction.label})",
                        style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                        color = gpColor
                    )
                }
                if (fib.retracementLevels.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        fib.retracementLevels.forEach { lvl ->
                            Text(
                                text = "${lvl.label}: ${formatPrice(lvl.price)}",
                                style = MonoCaption.copy(fontSize = 10.sp),
                                color = if (lvl.interaction != FibPriceInteraction.NONE) InfoCyan else TextSecondary,
                                modifier = Modifier
                                    .background(TerminalSurfaceHigh, TileShape)
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                if (fib.extensionLevels.isNotEmpty()) {
                    Text(
                        text = "Extensions: " + fib.extensionLevels.joinToString(" • ") { "${it.label} ${formatPrice(it.price)}" },
                        style = MonoCaption,
                        color = TextSecondary
                    )
                }
                if (fib.confluenceZones.isNotEmpty()) {
                    Text(
                        text = "Confluence: " + fib.confluenceZones.take(3).joinToString(" • ") { "${it.fibLabel} + ${it.confluenceWith}" },
                        style = MonoCaption,
                        color = InfoCyan
                    )
                }
            }
        }
    }
}

@Composable
fun FailedBreakoutPanel(
    fb: FailedBreakoutAnalysis,
    modifier: Modifier = Modifier
) {
    val latest = fb.latestEvent
    val accent = when {
        fb.dataQuality == ModuleDataQuality.UNAVAILABLE -> TextMuted
        latest == null -> TextSecondary
        latest.direction == FailedBreakoutDirection.BULLISH_FAILURE -> BullEmerald
        latest.direction == FailedBreakoutDirection.BEARISH_FAILURE -> BearCrimson
        else -> BinanceGold
    }

    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, if (latest != null) accent.copy(alpha = 0.4f) else TerminalBorder),
        shape = TileShape,
        modifier = modifier
            .fillMaxWidth()
            .testTag("failed_breakout_panel")
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Failed Breakouts & Traps (${fb.timeframe.label})",
                    style = MaterialTheme.typography.labelMedium,
                    color = accent
                )
                if (fb.hasActiveBullTrap || fb.hasActiveBearTrap) {
                    val trapText = if (fb.hasActiveBullTrap) "BULL TRAP" else "BEAR TRAP"
                    val trapColor = if (fb.hasActiveBullTrap) BearCrimson else BullEmerald
                    V2Badge(
                        text = trapText,
                        fgColor = trapColor,
                        bgColor = trapColor.copy(alpha = 0.14f),
                        borderColor = trapColor.copy(alpha = 0.45f)
                    )
                }
            }

            if (latest == null) {
                Text(fb.summary, style = MonoCaption, color = TextMuted)
            } else {
                Text(
                    text = "${latest.type.label} @ ${formatPrice(latest.levelPrice)} (${latest.levelSource}) • ${latest.confirmationStatus.label}",
                    style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                    color = if (latest.confirmationStatus == ConfirmationStatus.CONFIRMED) accent else TextPrimary
                )
                Text(
                    text = latest.reason,
                    style = MonoCaption,
                    color = TextSecondary
                )
            }
        }
    }
}

fun reversalRiskColor(level: ReversalRiskLevel): Color = when (level) {
    ReversalRiskLevel.LOW -> BullEmerald
    ReversalRiskLevel.MODERATE -> InfoCyan
    ReversalRiskLevel.ELEVATED -> BinanceGold
    ReversalRiskLevel.HIGH -> BearCrimson
    ReversalRiskLevel.CRITICAL -> BearCrimson
}

fun reversalLifecycleColor(state: ReversalLifecycleState): Color = when (state) {
    ReversalLifecycleState.NORMAL -> TextSecondary
    ReversalLifecycleState.EARLY_WARNING -> InfoCyan
    ReversalLifecycleState.REVERSAL_DEVELOPING -> BinanceGold
    ReversalLifecycleState.REVERSAL_CONFIRMED -> BearCrimson
    ReversalLifecycleState.INVALIDATED -> BullEmerald
}

@Composable
fun ReversalDetectionCard(
    reversal: TrendReversalAnalysis,
    contextKey: String = "",
    modifier: Modifier = Modifier
) {
    val riskColor = reversalRiskColor(reversal.riskLevel)
    val lifecycleColor = reversalLifecycleColor(reversal.lifecycleState)
    var showEvidence by rememberSaveable(contextKey, reversal.confirmationTimeframe.code, "reversal_evidence") {
        mutableStateOf(false)
    }

    Surface(
        color = DeepNavyCanvas,
        border = BorderStroke(
            1.dp,
            if (reversal.riskLevel.severityRank >= ReversalRiskLevel.ELEVATED.severityRank) {
                riskColor.copy(alpha = 0.55f)
            } else {
                TerminalBorder
            }
        ),
        shape = TileShape,
        modifier = modifier
            .fillMaxWidth()
            .testTag("reversal_detection_card")
    ) {
        Column(modifier = Modifier.padding(11.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(
                        imageVector = Icons.Default.WarningAmber,
                        contentDescription = "Trend Reversal Detection",
                        tint = riskColor,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Column {
                        Text(
                            text = "REVERSAL DETECTION (${reversal.confirmationTimeframe.label})",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = TextSecondary
                        )
                        Text(
                            text = "Risk Score: ${reversal.reversalRiskScore}/100 • ${reversal.riskLevel.label}",
                            style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                            color = TextPrimary
                        )
                    }
                }
                V2Badge(
                    text = reversal.lifecycleState.label.uppercase(),
                    fgColor = lifecycleColor,
                    bgColor = lifecycleColor.copy(alpha = 0.14f),
                    borderColor = lifecycleColor.copy(alpha = 0.45f)
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(ObsidianBg)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth((reversal.reversalRiskScore / 100f).coerceIn(0.03f, 1f))
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(3.dp))
                        .background(riskColor)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val dirColor = when (reversal.reversalDirection) {
                    ReversalDirection.BEARISH_REVERSAL -> BearCrimson
                    ReversalDirection.BULLISH_REVERSAL -> BullEmerald
                    ReversalDirection.NONE -> TextSecondary
                }
                V2RecessedTile(
                    label = "REVERSAL BIAS",
                    value = reversal.reversalDirection.label,
                    valueColor = dirColor,
                    modifier = Modifier.weight(1f)
                )
                V2RecessedTile(
                    label = "INVALIDATION",
                    value = reversal.invalidationPrice?.let { formatPrice(it) } ?: "--",
                    valueColor = InfoCyan,
                    modifier = Modifier.weight(1f)
                )
            }

            Text(
                text = reversal.summary,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )

            Text(
                text = "Pending Setup: ${reversal.pendingSetupAction}",
                style = MonoCaption,
                color = if (reversal.confirmedReversal || reversal.invalidationTriggered) riskColor else TextMuted
            )

            if (reversal.reversalRiskScore >= 50 || reversal.confirmedReversal || reversal.activeTradeWarning != null) {
                Surface(
                    color = riskColor.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, riskColor.copy(alpha = 0.4f)),
                    shape = TileShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = reversal.guidance.activeTradeGuidance,
                        style = MonoCaption.copy(fontWeight = FontWeight.SemiBold),
                        color = riskColor,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                    )
                }
            }

            reversal.invalidationCondition?.let { cond ->
                Text(
                    text = "Invalidation Condition: $cond",
                    style = MonoCaption,
                    color = TextMuted
                )
            }

            val totalItems = reversal.supportingEvidence.size +
                reversal.conflictingFactors.size +
                reversal.missingIndicators.size
            Surface(
                color = TerminalSurface,
                border = BorderStroke(1.dp, TerminalBorder),
                shape = TileShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(TileShape)
                    .clickable { showEvidence = !showEvidence }
                    .minimumInteractiveComponentSize()
                    .testTag("reversal_evidence_toggle")
            ) {
                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Reversal Evidence & Conflicting Factors ($totalItems)",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = TextPrimary
                        )
                        Icon(
                            imageVector = if (showEvidence) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (showEvidence) "Collapse reversal evidence" else "Expand reversal evidence",
                            tint = TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    AnimatedVisibility(visible = showEvidence) {
                        Column(
                            modifier = Modifier.padding(top = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text(
                                text = "Bullish Rev Score: ${reversal.bullishReversalScore}/100 • Bearish Rev Score: ${reversal.bearishReversalScore}/100",
                                style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                                color = InfoCyan
                            )
                            if (reversal.supportingEvidence.isNotEmpty()) {
                                Text("Supporting Evidence", style = MonoCaption.copy(fontWeight = FontWeight.Bold), color = riskColor)
                                reversal.supportingEvidence.forEach { ev ->
                                    Text("• $ev", style = MonoCaption, color = TextPrimary)
                                }
                            }
                            if (reversal.conflictingFactors.isNotEmpty()) {
                                Text("Conflicting Trend Continuation", style = MonoCaption.copy(fontWeight = FontWeight.Bold), color = BullEmerald)
                                reversal.conflictingFactors.forEach { cf ->
                                    Text("+ $cf", style = MonoCaption, color = TextSecondary)
                                }
                            }
                            if (reversal.missingIndicators.isNotEmpty()) {
                                Text("Unavailable / Missing Inputs", style = MonoCaption.copy(fontWeight = FontWeight.Bold), color = TextMuted)
                                reversal.missingIndicators.forEach { missing ->
                                    Text("○ $missing", style = MonoCaption, color = TextMuted)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
