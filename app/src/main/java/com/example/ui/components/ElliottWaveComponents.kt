package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Timeline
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.CloudElliottWaveAiInsightDto
import com.example.model.CloudElliottWaveSummaryDto
import com.example.model.ElliottWaveAiInsight
import com.example.model.ElliottWaveAnalysis
import com.example.model.Timeframe
import com.example.model.WaveCountCandidate
import com.example.model.WaveDirection
import com.example.model.WaveFibonacciTarget
import com.example.model.WaveReversalState
import com.example.model.WaveValidityState
import com.example.ui.theme.BearCrimson
import com.example.ui.theme.BearCrimsonContainer
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BinanceGoldContainer
import com.example.ui.theme.BullEmerald
import com.example.ui.theme.BullEmeraldContainer
import com.example.ui.theme.CardShape
import com.example.ui.theme.DeepNavyCanvas
import com.example.ui.theme.InfoCyan
import com.example.ui.theme.InfoCyanContainer
import com.example.ui.theme.MonoCaption
import com.example.ui.theme.MonoMetric
import com.example.ui.theme.OrangeEma
import com.example.ui.theme.PillShape
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalSurface
import com.example.ui.theme.TerminalSurfaceHigh
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TileShape
import com.example.ui.theme.VioletSignal
import com.example.ui.theme.VioletSignalContainer
import java.util.Locale

fun waveValidityColors(state: WaveValidityState): Pair<Color, Color> = when (state) {
    WaveValidityState.VALID -> BullEmerald to BullEmeraldContainer
    WaveValidityState.PROVISIONAL -> BinanceGold to BinanceGoldContainer
    WaveValidityState.INVALID -> BearCrimson to BearCrimsonContainer
    WaveValidityState.UNAVAILABLE -> TextSecondary to TerminalSurfaceHigh
}

fun waveDirectionColors(direction: WaveDirection): Pair<Color, Color> = when (direction) {
    WaveDirection.BULLISH -> InfoCyan to InfoCyanContainer
    WaveDirection.BEARISH -> OrangeEma to Color(0xFF2E1A0B)
    WaveDirection.NEUTRAL -> TextSecondary to TerminalSurfaceHigh
}

@Composable
fun ElliottWaveIntelligenceCard(
    analysis: ElliottWaveAnalysis?,
    selectedCountId: String?,
    onSelectCount: (String) -> Unit,
    cloudWaveSummary: CloudElliottWaveSummaryDto? = null,
    cloudAiInsight: CloudElliottWaveAiInsightDto? = null,
    localAiInsight: ElliottWaveAiInsight? = null,
    modifier: Modifier = Modifier
) {
    val allCounts = analysis?.overlay?.counts.orEmpty()
    val activeCount = allCounts.firstOrNull { it.id == selectedCountId } ?: analysis?.primaryCount
    var showRules by rememberSaveable(analysis?.symbol, analysis?.timeframe) { mutableStateOf(false) }
    var showMtf by rememberSaveable(analysis?.symbol, analysis?.timeframe) { mutableStateOf(true) }

    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, InfoCyan.copy(alpha = 0.35f)),
        shape = CardShape,
        modifier = modifier
            .fillMaxWidth()
            .testTag("elliott_wave_intelligence_card")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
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
                    Icon(
                        imageVector = Icons.Default.Timeline,
                        contentDescription = "Elliott Wave Intelligence",
                        tint = InfoCyan,
                        modifier = Modifier.size(19.dp)
                    )
                    Column {
                        Text(
                            text = "Elliott Wave Intelligence",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary
                        )
                        Text(
                            text = analysis?.dataCoverageNote ?: "Causal adaptive zigzag + Fibonacci structure",
                            style = MonoCaption.copy(fontSize = 10.5.sp),
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                val topValidity = activeCount?.validityState ?: analysis?.validityState ?: WaveValidityState.UNAVAILABLE
                val (vFg, vBg) = waveValidityColors(topValidity)
                V2Badge(
                    text = topValidity.label,
                    fgColor = vFg,
                    bgColor = vBg,
                    borderColor = vFg.copy(alpha = 0.45f)
                )
            }

            if (analysis == null || activeCount == null || analysis.validityState == WaveValidityState.UNAVAILABLE) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    color = TerminalSurfaceHigh,
                    border = BorderStroke(1.dp, TerminalBorder),
                    shape = TileShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "Wave Structure Unavailable",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = BinanceGold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = analysis?.reversalSignal?.reason
                                ?: "Insufficient closed candles or unclear swing geometry. Missing data never produces a fabricated wave count.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }
                }
                if (cloudWaveSummary != null || cloudAiInsight != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    CloudWaveSupplementBox(cloudWaveSummary = cloudWaveSummary, cloudAiInsight = cloudAiInsight)
                }
                return@Column
            }

            // Primary / Alt 1 / Alt 2 Switcher
            if (allCounts.size > 1) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    allCounts.forEachIndexed { idx, cand ->
                        val isSelected = cand.id == activeCount.id
                        val roleLabel = when (cand.rank) {
                            1 -> "Primary"
                            2 -> "Alt 1"
                            else -> "Alt ${cand.rank - 1}"
                        }
                        val pillBorder = if (isSelected) InfoCyan else TerminalBorder
                        val pillBg = if (isSelected) InfoCyan.copy(alpha = 0.16f) else TerminalSurfaceHigh
                        Surface(
                            color = pillBg,
                            border = BorderStroke(1.dp, pillBorder),
                            shape = PillShape,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(PillShape)
                                .clickable { onSelectCount(cand.id) }
                                .testTag("elliott_count_pill_$idx")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = "$roleLabel · ${cand.currentWaveLabel}",
                                    style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                                    color = if (isSelected) InfoCyan else TextPrimary
                                )
                                Text(
                                    text = "${cand.waveScore}",
                                    style = MonoCaption.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                                    color = if (cand.validityState == WaveValidityState.INVALID) BearCrimson else BinanceGold
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            ActiveWaveCountOverview(candidate = activeCount)

            // Exhaustion / Reversal warning
            val rev = analysis.reversalSignal
            if (rev.state != WaveReversalState.NONE) {
                Spacer(modifier = Modifier.height(10.dp))
                WaveReversalAlertBox(reversalState = rev.state, triggerWave = rev.triggerWave, reason = rev.reason, factors = rev.confluenceFactors)
            }

            // Signal confluence impact badge
            if (analysis.signalImpact.summary.isNotBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                val adj = analysis.signalImpact.confluenceAdjustment
                val adjColor = when {
                    analysis.signalImpact.waveBlocksSignal || adj < 0 -> BearCrimson
                    adj > 0 -> BullEmerald
                    else -> TextSecondary
                }
                Surface(
                    color = DeepNavyCanvas,
                    border = BorderStroke(1.dp, adjColor.copy(alpha = 0.40f)),
                    shape = TileShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Signal Impact: ${analysis.signalImpact.summary}",
                            style = MonoCaption.copy(fontSize = 11.sp),
                            color = adjColor,
                            modifier = Modifier.weight(1f)
                        )
                        V2Badge(
                            text = if (adj >= 0) "+$adj pts" else "$adj pts",
                            fgColor = adjColor,
                            bgColor = adjColor.copy(alpha = 0.14f),
                            borderColor = adjColor.copy(alpha = 0.40f)
                        )
                    }
                }
            }

            // Fibonacci Retracements & Extensions
            if (activeCount.fibRetracements.isNotEmpty() || activeCount.fibExtensions.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                WaveFibonacciSection(
                    retracements = activeCount.fibRetracements,
                    extensions = activeCount.fibExtensions
                )
            }

            // Multi-Timeframe Wave Nesting (1D -> 4H -> 1H -> 15m)
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(TileShape)
                    .clickable { showMtf = !showMtf }
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "MTF Wave Nesting (${analysis.mtfAlignment.alignmentScore}/100)",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = TextPrimary
                )
                Icon(
                    imageVector = if (showMtf) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = "Toggle MTF wave nesting",
                    tint = TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
            AnimatedVisibility(visible = showMtf) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = analysis.mtfAlignment.nestingSummary,
                        style = MonoCaption.copy(fontSize = 11.sp),
                        color = InfoCyan
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(Timeframe.D1, Timeframe.H4, Timeframe.H1, Timeframe.M15).forEach { tf ->
                            val snap = analysis.mtfAlignment.hierarchySnapshots[tf]
                            if (snap != null) {
                                val (dFg, _) = waveDirectionColors(snap.primaryDirection)
                                Surface(
                                    color = TerminalSurfaceHigh,
                                    border = BorderStroke(1.dp, dFg.copy(alpha = 0.45f)),
                                    shape = PillShape
                                ) {
                                    Text(
                                        text = "${tf.label.uppercase()} · ${snap.currentWaveLabel} (${snap.waveScore})",
                                        style = MonoCaption.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                                        color = dFg,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            } else if (tf in analysis.mtfAlignment.missingTimeframes) {
                                Surface(
                                    color = TerminalSurfaceHigh,
                                    border = BorderStroke(1.dp, TerminalBorder),
                                    shape = PillShape
                                ) {
                                    Text(
                                        text = "${tf.label.uppercase()} · N/A",
                                        style = MonoCaption.copy(fontSize = 10.sp),
                                        color = TextMuted,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                    }
                    analysis.mtfAlignment.conflicts.forEach { conflict ->
                        Text(
                            text = "Conflict: $conflict",
                            style = MonoCaption.copy(fontSize = 10.5.sp),
                            color = BinanceGold
                        )
                    }
                }
            }

            // Expandable Elliott Rule Validation Checks
            Spacer(modifier = Modifier.height(8.dp))
            HorizontalDivider(color = TerminalBorder.copy(alpha = 0.5f))
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(TileShape)
                    .clickable { showRules = !showRules }
                    .padding(vertical = 4.dp)
                    .testTag("elliott_rules_toggle"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val passedCount = activeCount.ruleChecks.count { it.passed }
                Text(
                    text = "Wave Rules & Score Breakdown ($passedCount/${activeCount.ruleChecks.size} passed)",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = TextPrimary
                )
                Icon(
                    imageVector = if (showRules) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = "Toggle wave rule checks",
                    tint = TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
            AnimatedVisibility(visible = showRules) {
                Column(
                    modifier = Modifier.padding(top = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val bd = activeCount.scoreBreakdown
                    V2StatGrid(
                        items = listOf(
                            Triple("Structure", "${bd.structureValidityPts}/25", InfoCyan),
                            Triple("Fibonacci", "${bd.fibonacciAccuracyPts}/20", BinanceGold),
                            Triple("MTF Wave", "${bd.mtfAlignmentPts}/20", BullEmerald),
                            Triple("Mom / Vol / MS", "${bd.momentumAlignmentPts + bd.volumeBehaviorPts + bd.marketStructurePts + bd.pivotClarityPts}/35", VioletSignal)
                        )
                    )
                    activeCount.ruleChecks.forEach { rule ->
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = if (rule.passed) Icons.Default.CheckCircle else Icons.Default.Cancel,
                                contentDescription = if (rule.passed) "Rule passed" else "Rule failed",
                                tint = if (rule.passed) BullEmerald else BearCrimson,
                                modifier = Modifier.size(15.dp).padding(top = 2.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${rule.ruleName}${if (rule.isHardRule) " [HARD]" else ""}",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = if (rule.passed) TextPrimary else BearCrimson
                                )
                                Text(
                                    text = rule.detail,
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                    color = TextSecondary
                                )
                            }
                        }
                    }
                }
            }

            // Gemini AI Wave Insight (Live AI / Shortlisted Signals)
            Spacer(modifier = Modifier.height(10.dp))
            ElliottAiInsightSection(
                localAiInsight = localAiInsight ?: analysis.aiInsight,
                cloudAiInsight = cloudAiInsight,
                cloudWaveSummary = cloudWaveSummary
            )
        }
    }
}

@Composable
private fun ActiveWaveCountOverview(candidate: WaveCountCandidate) {
    val (dirFg, dirBg) = waveDirectionColors(candidate.direction)
    Surface(
        color = DeepNavyCanvas,
        border = BorderStroke(1.dp, TerminalBorder),
        shape = TileShape,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(11.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = candidate.patternType.label,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary
                    )
                    Text(
                        text = "${candidate.degree.label} Degree • Active: ${candidate.currentWaveLabel}",
                        style = MonoCaption.copy(fontSize = 11.sp),
                        color = dirFg
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "${candidate.waveScore}/100",
                        style = MonoMetric.copy(fontSize = 17.sp, fontWeight = FontWeight.ExtraBold),
                        color = if (candidate.waveScore >= 70) BullEmerald else BinanceGold
                    )
                    Text(
                        text = "WAVE QUALITY",
                        style = MonoCaption.copy(fontSize = 9.sp),
                        color = TextMuted
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                V2Badge(
                    text = candidate.direction.label.uppercase(),
                    fgColor = dirFg,
                    bgColor = dirBg,
                    borderColor = dirFg.copy(alpha = 0.45f)
                )
                V2Badge(
                    text = if (candidate.hasProvisionalTail) "TAIL PROVISIONAL" else "CONFIRMED PIVOTS",
                    fgColor = if (candidate.hasProvisionalTail) BinanceGold else BullEmerald,
                    bgColor = TerminalSurfaceHigh,
                    borderColor = TerminalBorder
                )
            }

            Text(
                text = candidate.currentPhaseNote,
                style = MaterialTheme.typography.bodySmall,
                color = TextPrimary
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                V2RecessedTile(
                    label = "INVALIDATION",
                    value = formatPrice(candidate.invalidationLevel),
                    valueColor = BearCrimson,
                    modifier = Modifier.weight(1f)
                )
                V2RecessedTile(
                    label = "PRIMARY TARGET",
                    value = candidate.fibExtensions.firstOrNull()?.let { formatPrice(it.price) } ?: "—",
                    valueColor = InfoCyan,
                    modifier = Modifier.weight(1f)
                )
            }

            Text(
                text = "Confirm: ${candidate.confirmationCondition}",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                color = BullEmerald
            )
            Text(
                text = "Invalidate: ${candidate.invalidationReason}",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                color = BearCrimson
            )
            Text(
                text = "Note: Wave Quality Score measures structural & Fibonacci alignment, NOT win probability.",
                style = MonoCaption.copy(fontSize = 9.5.sp),
                color = TextMuted
            )
        }
    }
}

@Composable
private fun WaveReversalAlertBox(
    reversalState: WaveReversalState,
    triggerWave: String,
    reason: String,
    factors: List<String>
) {
    val accent = when (reversalState) {
        WaveReversalState.CONFIRMED -> BearCrimson
        WaveReversalState.POTENTIAL -> BinanceGold
        WaveReversalState.INVALIDATED -> TextSecondary
        WaveReversalState.NONE -> TextSecondary
    }
    Surface(
        color = accent.copy(alpha = 0.11f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
        shape = TileShape,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.WarningAmber,
                contentDescription = "Wave reversal status",
                tint = accent,
                modifier = Modifier.size(17.dp).padding(top = 1.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = "${reversalState.label} • $triggerWave",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = accent
                )
                Text(
                    text = reason,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                    color = TextPrimary
                )
                if (factors.isNotEmpty()) {
                    Text(
                        text = factors.joinToString(" • "),
                        style = MonoCaption.copy(fontSize = 10.sp),
                        color = TextSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun WaveFibonacciSection(
    retracements: List<WaveFibonacciTarget>,
    extensions: List<WaveFibonacciTarget>
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "Fibonacci Wave Levels",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = TextSecondary
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            (extensions.take(4) + retracements.take(3)).forEach { fib ->
                val accent = if (fib.isExtension) InfoCyan else BinanceGold
                Surface(
                    color = TerminalSurfaceHigh,
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
                    shape = PillShape
                ) {
                    Text(
                        text = "${fib.label}: ${formatPrice(fib.price)}",
                        style = MonoCaption.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                        color = accent,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ElliottAiInsightSection(
    localAiInsight: ElliottWaveAiInsight?,
    cloudAiInsight: CloudElliottWaveAiInsightDto?,
    cloudWaveSummary: CloudElliottWaveSummaryDto?
) {
    Surface(
        color = VioletSignalContainer.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, VioletSignal.copy(alpha = 0.42f)),
        shape = TileShape,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("elliott_ai_insight_card")
    ) {
        Column(modifier = Modifier.padding(11.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = "Gemini AI Wave Assistant",
                        tint = VioletSignal,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Gemini AI Wave Assistant",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary
                    )
                }
                val tagText = when {
                    cloudAiInsight != null -> buildString {
                        append(cloudAiInsight.modelUsed ?: "gemini-3.5-flash-lite")
                        if (cloudAiInsight.cacheHit == true) append(" • CACHE")
                        else if (cloudAiInsight.isFallback == true) append(" • FALLBACK")
                    }
                    localAiInsight != null -> "${localAiInsight.modelUsed}${if (localAiInsight.fromCache) " • CACHE" else ""}"
                    else -> "READY"
                }
                V2Badge(
                    text = tagText.uppercase(Locale.US),
                    fgColor = VioletSignal,
                    bgColor = VioletSignal.copy(alpha = 0.14f),
                    borderColor = VioletSignal.copy(alpha = 0.40f)
                )
            }

            when {
                cloudAiInsight != null && !cloudAiInsight.narrativeSummary.isNullOrBlank() -> {
                    Text(
                        text = cloudAiInsight.narrativeSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextPrimary
                    )
                    cloudAiInsight.primaryVsAltReasoning?.takeIf { it.isNotBlank() }?.let { alt ->
                        Text(
                            text = "Primary vs Alt: $alt",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = InfoCyan
                        )
                    }
                    cloudAiInsight.invalidationExplanation?.takeIf { it.isNotBlank() }?.let { inv ->
                        Text(
                            text = "Invalidation Risk: $inv",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = BearCrimson
                        )
                    }
                    cloudAiInsight.riskCaution?.takeIf { it.isNotBlank() }?.let { risk ->
                        Text(
                            text = "Caution: $risk",
                            style = MonoCaption.copy(fontSize = 10.5.sp),
                            color = BinanceGold
                        )
                    }
                }
                localAiInsight != null -> {
                    Text(
                        text = localAiInsight.marketContextAlignment,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextPrimary
                    )
                    Text(
                        text = "Alt Risk: ${localAiInsight.alternativeCountRisk}",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                        color = InfoCyan
                    )
                    Text(
                        text = "Invalidation: ${localAiInsight.invalidationRiskNote}",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                        color = BearCrimson
                    )
                }
                else -> {
                    Text(
                        text = "Run Gemini AI Analysis above to generate live wave commentary for this chart. Mathematical Elliott rules & SL/TP remain authoritative.",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                        color = TextSecondary
                    )
                }
            }

            if (cloudWaveSummary != null && !cloudWaveSummary.primarySummary.isNullOrBlank()) {
                Text(
                    text = "Cloud Wave Sync: ${cloudWaveSummary.primarySummary} (${cloudWaveSummary.validity ?: ""})",
                    style = MonoCaption.copy(fontSize = 10.sp),
                    color = TextSecondary
                )
            }
        }
    }
}

@Composable
private fun CloudWaveSupplementBox(
    cloudWaveSummary: CloudElliottWaveSummaryDto?,
    cloudAiInsight: CloudElliottWaveAiInsightDto?
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        cloudWaveSummary?.let { cw ->
            Surface(
                color = DeepNavyCanvas,
                border = BorderStroke(1.dp, InfoCyan.copy(alpha = 0.35f)),
                shape = TileShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = "Cloud Synced Wave: ${cw.pattern ?: "N/A"} • ${cw.currentWave ?: "N/A"} (${cw.waveQualityScore ?: 0}/100)",
                        style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                        color = InfoCyan
                    )
                    cw.primarySummary?.takeIf { it.isNotBlank() }?.let {
                        Text(text = it, style = MaterialTheme.typography.bodySmall, color = TextPrimary)
                    }
                }
            }
        }
        if (cloudAiInsight != null) {
            ElliottAiInsightSection(
                localAiInsight = null,
                cloudAiInsight = cloudAiInsight,
                cloudWaveSummary = cloudWaveSummary
            )
        }
    }
}
