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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.DirectionalBias
import com.example.model.HistoricalEvidenceImpact
import com.example.model.HistoricalIntelligenceReport
import com.example.model.HistoricalPatternMatch
import com.example.model.HistoricalReliabilityLevel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HistoricalIntelligenceCard(
    report: HistoricalIntelligenceReport?,
    modifier: Modifier = Modifier,
    evidenceImpact: HistoricalEvidenceImpact? = report?.evidenceImpact
) {
    if (report == null) return

    var isExpanded by remember { mutableStateOf(false) }

    val reliabilityColor = when (report.evidenceReliability) {
        HistoricalReliabilityLevel.HIGH -> MaterialTheme.colorScheme.secondary
        HistoricalReliabilityLevel.MEDIUM -> MaterialTheme.colorScheme.primary
        HistoricalReliabilityLevel.LOW -> MaterialTheme.colorScheme.tertiary
        HistoricalReliabilityLevel.INSUFFICIENT_DATA -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val qualityColor = when {
        report.dataCompletenessPct >= 95.0 -> MaterialTheme.colorScheme.secondary
        report.dataCompletenessPct >= 80.0 -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.error
    }

    val sim = report.patternSimilarity
    val out = report.outcomeValidation
    val simAvailable = !sim.insufficientData &&
        sim.evidenceReliability != HistoricalReliabilityLevel.INSUFFICIENT_DATA &&
        sim.sampleSize > 0
    val outAvailable = out != null && !out.insufficientData && out.totalTradesAnalyzed > 0
    val isInsufficient = report.evidenceReliability == HistoricalReliabilityLevel.INSUFFICIENT_DATA ||
        (!simAvailable && !outAvailable)

    val dateFormat = remember { SimpleDateFormat("yyyy-MM-dd", Locale.US) }
    val earliestDateStr = report.earliestDataAvailableMs?.let { dateFormat.format(Date(it)) } ?: "N/A"
    val filteredTotal = report.corruptCandlesFiltered + report.unclosedCandlesDropped

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("historical_intelligence_card"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.04f),
                            Color.Transparent
                        )
                    )
                )
                .padding(16.dp)
        ) {
            // Header: Title and Reliability Badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.History,
                            contentDescription = "Historical Intelligence",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    Column {
                        Text(
                            text = "HISTORICAL INTELLIGENCE",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            letterSpacing = 1.sp
                        )
                        Text(
                            text = "${report.totalHistoricalCandles} Validated Closed Candles",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Reliability Badge
                Surface(
                    modifier = Modifier.testTag("historical_reliability_badge"),
                    shape = RoundedCornerShape(8.dp),
                    color = reliabilityColor.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, reliabilityColor.copy(alpha = 0.45f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = if (isInsufficient) Icons.Default.Info else Icons.Default.Verified,
                            contentDescription = "Reliability ${report.evidenceReliability.name}",
                            tint = reliabilityColor,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = report.evidenceReliability.name,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = reliabilityColor
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Provenance & Audit Row
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    modifier = Modifier.testTag("historical_provenance_chip"),
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Text(
                        text = report.dataProvenance.replace('_', ' '),
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                }

                if (evidenceImpact != null && evidenceImpact.available) {
                    val adjColor = when {
                        evidenceImpact.scoreAdjustment > 0 -> MaterialTheme.colorScheme.secondary
                        evidenceImpact.scoreAdjustment < 0 -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Surface(
                        modifier = Modifier.testTag("historical_modifier_chip"),
                        shape = RoundedCornerShape(6.dp),
                        color = adjColor.copy(alpha = 0.12f),
                        border = BorderStroke(0.5.dp, adjColor.copy(alpha = 0.4f))
                    ) {
                        Text(
                            text = String.format(
                                Locale.US,
                                "Adaptive Mod: %+.2f pts (n=%d)",
                                evidenceImpact.scoreAdjustment,
                                evidenceImpact.sampleSize
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = adjColor,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                    }
                }

                if (evidenceImpact?.riskCautionFlag == true) {
                    Surface(
                        modifier = Modifier.testTag("historical_caution_chip"),
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = "Historical Risk Caution",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(11.dp)
                            )
                            Text(
                                text = "RISK CAUTION",
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Coverage & Data Integrity Audit Bar
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("historical_integrity_strip"),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Span: ${report.coverageDays}d ($earliestDateStr) • Gaps: ${report.gapsDetectedCount} • Filt: $filteredTotal",
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = String.format(Locale.US, "Quality: %.1f%%", report.dataCompletenessPct),
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = qualityColor
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (isInsufficient) {
                // Honest explicit insufficient state — never display fake 0% / 50% probabilities
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("historical_insufficient_banner"),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = "Insufficient Historical Data",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "INSUFFICIENT HISTORICAL DATA",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Need at least 80 validated closed trades or 5 matched historical setups before displaying win rates or modifiers (${report.totalHistoricalCandles} candles analyzed).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                lineHeight = 16.sp
                            )
                        }
                    }
                }
            } else {
                // Empirical Probabilities (only displayed when backed by real matched sample)
                if (simAvailable) {
                    val contProb = if (report.trendContext == DirectionalBias.BEARISH) {
                        sim.bearishContinuationProbabilityPct
                    } else {
                        sim.bullishContinuationProbabilityPct
                    }
                    val revProb = sim.reversalProbabilityPct

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MetricTile(
                            title = "Cont. Prob",
                            value = String.format(Locale.US, "%.1f%%", contProb),
                            subtitle = String.format(Locale.US, "±%.0f%% CI", sim.confidenceIntervalMarginPct),
                            color = if (contProb >= 60.0) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )

                        MetricTile(
                            title = "Rev. Risk",
                            value = String.format(Locale.US, "%.1f%%", revProb),
                            subtitle = "n=${sim.sampleSize}",
                            color = if (revProb >= 45.0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )

                        MetricTile(
                            title = "Sim TP1",
                            value = String.format(Locale.US, "%.1f%%", sim.tp1HitRatePct),
                            subtitle = "SL ${String.format(Locale.US, "%.0f%%", sim.slHitRatePct)}",
                            color = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.weight(1f)
                        )

                        MetricTile(
                            title = "Exp. R:R",
                            value = String.format(Locale.US, "%.2f:1", sim.expectedRewardToRisk),
                            subtitle = "${sim.medianBarsToOutcome} bars",
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                if (outAvailable && out != null) {
                    if (simAvailable) Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MetricTile(
                            title = "Net WR",
                            value = String.format(Locale.US, "%.1f%%", out.winRatePct),
                            subtitle = "n=${out.totalTradesAnalyzed}",
                            color = if (out.winRatePct >= 50.0) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f)
                        )
                        MetricTile(
                            title = "Expectancy",
                            value = String.format(Locale.US, "%+.2fR", out.expectancyR),
                            subtitle = "PF ${String.format(Locale.US, "%.2f", out.profitFactor)}",
                            color = if (out.expectancyR >= 0.0) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f)
                        )
                        MetricTile(
                            title = "TP1 / TP2",
                            value = String.format(Locale.US, "%.0f / %.0f%%", out.tp1AchievementPct, out.tp2AchievementPct),
                            subtitle = String.format(Locale.US, "TP3 %.0f%%", out.tp3AchievementPct),
                            color = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.weight(1f)
                        )
                        MetricTile(
                            title = "OOS WR",
                            value = String.format(Locale.US, "%.1f%%", out.walkForwardOosWinRatePct),
                            subtitle = String.format(Locale.US, "DD %.1f%%", out.maxDrawdownPct),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Honest Summary Text
            Text(
                text = report.summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                lineHeight = 18.sp
            )

            Spacer(modifier = Modifier.height(6.dp))

            // Expandable Deep Audit Toggle (>= 48dp touch target)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { isExpanded = !isExpanded }
                    .padding(horizontal = 4.dp, vertical = 8.dp)
                    .testTag("historical_expand_toggle"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isExpanded) {
                        "Hide Deep Historical Audit"
                    } else {
                        "View Deep Historical Audit (${sim.matchesFoundCount} Matches)"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
                Icon(
                    imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (isExpanded) "Collapse historical audit" else "Expand historical audit",
                    tint = MaterialTheme.colorScheme.primary
                )
            }

            AnimatedVisibility(visible = isExpanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

                    report.candlestickIntelligence?.let { cs ->
                        SubSectionCard(title = "Candlestick Historical Edge: ${cs.patternName}") {
                            if (cs.reliability == HistoricalReliabilityLevel.INSUFFICIENT_DATA || cs.occurrencesCount <= 0) {
                                Text(
                                    text = "Insufficient historical pattern sample (found ${cs.occurrencesCount}).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = String.format(Locale.US, "Samples: %d | Win Rate: %.1f%%", cs.occurrencesCount, cs.bullishWinRatePct),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = String.format(Locale.US, "Vol Edge: %+.1f%%", cs.volumeConfirmationAdvantagePct),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (cs.volumeConfirmationAdvantagePct >= 0) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }

                    report.elliottWaveIntelligence?.let { ew ->
                        SubSectionCard(title = "Elliott Wave Empirical Stats (${ew.currentWaveLabel})") {
                            if (ew.reliability == HistoricalReliabilityLevel.INSUFFICIENT_DATA || ew.sampleCount <= 0) {
                                Text(
                                    text = "Insufficient wave sequence sample (n=${ew.sampleCount}).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = String.format(Locale.US, "Completion: %.1f%% | Inval: %.1f%% (n=%d)", ew.historicalCompletionRatePct, ew.invalidationRatePct, ew.sampleCount),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = String.format(Locale.US, "Avg Ext: %.2fx", ew.avgExtensionRatio),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }

                    report.trendLifecycleIntelligence?.let { tl ->
                        SubSectionCard(title = "Trend Lifecycle Evidence (${tl.currentStage.name})") {
                            if (tl.reliability == HistoricalReliabilityLevel.INSUFFICIENT_DATA || tl.historicalSampleCount <= 0) {
                                Text(
                                    text = "Insufficient historical regime transitions (n=${tl.historicalSampleCount}).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "Avg Duration: ${tl.avgStageDurationBars} bars (n=${tl.historicalSampleCount})",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = String.format(Locale.US, "Fresh Cont: %.1f%%", tl.freshContinuationProbabilityPct),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                }
                            }
                        }
                    }

                    if (outAvailable && out != null) {
                        SubSectionCard(title = "Causal Walk-Forward Validation (${out.totalTradesAnalyzed} Trades)") {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = String.format(Locale.US, "Net WR: %.1f%% | PF: %.2f | SL: %.1f%%", out.winRatePct, out.profitFactor, out.slHitPct),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (out.winRatePct >= 50.0) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error
                                    )
                                    Text(
                                        text = String.format(Locale.US, "Sharpe %.2f / Sortino %.2f", out.walkForwardSharpeRatio, out.sortinoRatio),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "OOS WR %.1f%% (%+.2fR) • BE exits %d • Ambiguous %d • Liq %d • Cost %.2f%%",
                                        out.walkForwardOosWinRatePct,
                                        out.walkForwardOosExpectancyR,
                                        out.breakevenCount,
                                        out.ambiguousSameCandleCount,
                                        out.liquidationEventsCount,
                                        out.netCostAdjustmentPct
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (sim.topMatches.isNotEmpty()) {
                        Text(
                            text = "TOP NEAREST HISTORICAL MATCHES",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            letterSpacing = 0.5.sp
                        )

                        sim.topMatches.take(4).forEach { match ->
                            HistoricalMatchRow(match = match, dateFormat = dateFormat)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricTile(
    title: String,
    value: String,
    subtitle: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                color = color,
                maxLines = 1
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 9.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SubSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.45f),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(4.dp))
            content()
        }
    }
}

@Composable
private fun HistoricalMatchRow(
    match: HistoricalPatternMatch,
    dateFormat: SimpleDateFormat
) {
    val dateStr = dateFormat.format(Date(match.matchedCandleTime))
    val simPct = (match.similarityScore * 100).toInt()
    val isWin = match.subsequentReturnPct > 0

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
            ) {
                Text(
                    text = "$simPct% SIM",
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                )
            }
            Text(
                text = String.format(Locale.US, "%s @ %.2f", dateStr, match.matchedClosePrice),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        Text(
            text = String.format(Locale.US, "%+.2f%% (MFE: %.1f%%)", match.subsequentReturnPct, match.subsequentMfePct),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            color = if (isWin) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error
        )
    }
}
