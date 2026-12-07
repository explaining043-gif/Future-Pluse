package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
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
import com.example.model.ExplainableAnalysisReport
import com.example.model.FinalSignalOutcome
import com.example.model.MarketZoneType
import com.example.model.SignalBlockCategory
import com.example.model.ZoneDirection
import com.example.ui.theme.BearCrimson
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BullEmerald
import com.example.ui.theme.CardShape
import com.example.ui.theme.DeepNavyCanvas
import com.example.ui.theme.InfoCyan
import com.example.ui.theme.MonoCaption
import com.example.ui.theme.MonoMetric
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalSurface
import com.example.ui.theme.TerminalSurfaceHigh
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TileShape
import java.util.Locale

@Composable
fun ExplainableAnalysisCard(
    report: ExplainableAnalysisReport,
    modifier: Modifier = Modifier
) {
    var expanded by rememberSaveable(report.symbol, report.entryTimeframe) { mutableStateOf(false) }

    val outcomeColor = when (report.finalOutcome) {
        FinalSignalOutcome.CONFIRMED_LONG -> BullEmerald
        FinalSignalOutcome.CONFIRMED_SHORT,
        FinalSignalOutcome.INVALID_SETUP -> BearCrimson
        FinalSignalOutcome.WAIT -> InfoCyan
        FinalSignalOutcome.NO_TRADE,
        FinalSignalOutcome.DATA_UNAVAILABLE -> BinanceGold
    }

    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, TerminalBorder),
        shape = CardShape,
        modifier = modifier
            .fillMaxWidth()
            .testTag("explainable_analysis_card")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .clip(TileShape)
                    .clickable { expanded = !expanded }
                    .testTag("explainable_analysis_toggle"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(
                        imageVector = Icons.Default.Analytics,
                        contentDescription = "Layered Quantitative Report",
                        tint = InfoCyan,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "Adaptive Trend & Quantitative Report",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary
                        )
                        Text(
                            text = report.adaptiveReport?.let {
                                "${it.selectedStrategy.code}. ${it.selectedStrategy.label} • ${it.lifecycleReport.stage.label}"
                            } ?: "${report.regimeReport.regime.label} • ${report.scoreBreakdown.tier.label}",
                            style = MonoCaption,
                            color = TextSecondary
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    V2Badge(
                        text = report.finalOutcome.shortLabel,
                        fgColor = outcomeColor,
                        bgColor = outcomeColor.copy(alpha = 0.14f),
                        borderColor = outcomeColor.copy(alpha = 0.42f)
                    )
                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (expanded) "Collapse report" else "Expand report",
                        tint = TextSecondary
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // 1. Market Regime, Lifecycle & Adaptive Strategy
                    ReportSectionTile(title = "1. Market Regime, Lifecycle & Adaptive Strategy", accent = InfoCyan) {
                        Text(report.regimeReport.summary, style = MonoCaption, color = TextPrimary)
                        report.adaptiveReport?.let { adaptive ->
                            Text(
                                text = "Selected: ${adaptive.selectedStrategy.code}. ${adaptive.selectedStrategy.label} • Lifecycle: ${adaptive.lifecycleReport.stage.label} (Exh ${adaptive.lifecycleReport.exhaustionScore}/100)",
                                style = MonoCaption,
                                color = BullEmerald
                            )
                            Text(
                                text = "Adaptive MTF: ${adaptive.mtfAssessment.mode.label} (${adaptive.mtfAssessment.alignmentScore}%) — ${adaptive.mtfAssessment.explanation}",
                                style = MonoCaption,
                                color = TextSecondary
                            )
                        }
                        Text(
                            text = "Guidance: ${report.regimeReport.regime.strategyGuidance}",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                        Text(
                            text = "Permitted: ${(report.regimeReport.contextualStrategies.ifEmpty { report.regimeReport.permittedStrategies }).joinToString(", ") { it.name.lowercase().replace('_', ' ') }.ifBlank { "None" }}",
                            style = MonoCaption,
                            color = BullEmerald
                        )
                    }

                    // 2 & 3. Higher-TF Bias, Conflicts & Structure
                    ReportSectionTile(title = "2–3. MTF Structure & Conflicts (${report.mtfReport.configuredStackLabel})", accent = BinanceGold) {
                        Text(report.mtfReport.summary, style = MonoCaption, color = TextPrimary)
                        Text(report.structureSummary, style = MonoCaption, color = TextSecondary)
                        report.mtfReport.timeframeDetails.forEach { d ->
                            Text(
                                text = "${d.timeframe.label} (${d.roleLabel}): ${d.trendBias.label} • ${d.structureState.label} • Str ${d.structuralStrengthScore}/100",
                                style = MonoCaption,
                                color = TextSecondary
                            )
                        }
                        if (report.mtfReport.conflicts.isNotEmpty()) {
                            report.mtfReport.conflicts.forEach { c ->
                                Text("Conflict [${c.severity}]: ${c.description}", style = MonoCaption, color = BearCrimson)
                            }
                        }
                    }

                    // 4. S&R, Liquidity & Candidate Zones (with OB/FVG caveat)
                    ReportSectionTile(title = "4. Key Zones, Liquidity & Sweeps", accent = BinanceGold) {
                        Text(report.zoneReport.summary, style = MonoCaption, color = TextPrimary)
                        report.zoneReport.nearestSupportZone?.let { s ->
                            Text(
                                text = "Nearest Support: ${s.type.label} ${formatPrice(s.lowPrice)}–${formatPrice(s.highPrice)} (${s.freshness.label}, ${String.format(Locale.US, "%.2f", s.distanceAtr)}x ATR)",
                                style = MonoCaption,
                                color = BullEmerald
                            )
                        }
                        report.zoneReport.nearestResistanceZone?.let { r ->
                            Text(
                                text = "Nearest Resistance: ${r.type.label} ${formatPrice(r.lowPrice)}–${formatPrice(r.highPrice)} (${r.freshness.label}, ${String.format(Locale.US, "%.2f", r.distanceAtr)}x ATR)",
                                style = MonoCaption,
                                color = BearCrimson
                            )
                        }
                        val hasObOrFvg = report.zoneReport.zones.any {
                            it.type == MarketZoneType.FVG_CANDIDATE_BULLISH ||
                                it.type == MarketZoneType.FVG_CANDIDATE_BEARISH ||
                                it.type == MarketZoneType.ORDER_BLOCK_CANDIDATE_BULLISH ||
                                it.type == MarketZoneType.ORDER_BLOCK_CANDIDATE_BEARISH
                        }
                        if (hasObOrFvg) {
                            Text(report.zoneReport.unguaranteedSmcCaveat, style = MonoCaption, color = TextMuted)
                        }
                    }

                    // 5. Chart & Candlestick Patterns
                    ReportSectionTile(title = "5. Chart & Candlestick Patterns", accent = InfoCyan) {
                        Text(report.patternReport.summary, style = MonoCaption, color = TextPrimary)
                        report.patternReport.chartPatterns.take(3).forEach { pat ->
                            Text(
                                text = "${pat.kind.label} [${pat.state.label}] • Q${pat.qualityScore}/100 • Target ${formatPrice(pat.targetProjection)} • Inv ${formatPrice(pat.invalidationLevel)}",
                                style = MonoCaption,
                                color = if (pat.directionIsShort) BearCrimson else BullEmerald
                            )
                        }
                        report.patternReport.candlestickPatterns.take(3).forEach { cp ->
                            Text(
                                text = "Candle: ${cp.kind.label} (Q${cp.qualityScore}/100, ${String.format(Locale.US, "%.2f", cp.volumeRatio)}x vol)${cp.contextZoneNote?.let { " • $it" } ?: ""}",
                                style = MonoCaption,
                                color = TextSecondary
                            )
                        }
                    }

                    // 6. Indicators & Momentum (EMA 20/50/200)
                    ReportSectionTile(title = "6. EMA 20/50/200, Momentum & VWAP", accent = TextPrimary) {
                        val m = report.momentumReport
                        Text(
                            text = "EMA20 ${formatPrice(m.ema20)} (${String.format(Locale.US, "%+.2f%%", m.priceVsEma20Pct)}) • EMA50 ${formatPrice(m.ema50)} • EMA200 ${m.ema200?.let { formatPrice(it) } ?: "--"}",
                            style = MonoCaption,
                            color = TextPrimary
                        )
                        Text(m.momentumSummary, style = MonoCaption, color = TextSecondary)
                        Text(m.antiDoubleCountNote, style = MonoCaption, color = TextMuted)
                    }

                    // 7 & 8. Entry Trigger, Dynamic Weighting & Adaptive Score
                    ReportSectionTile(title = "7–8. Entry Trigger & Adaptive Score (${report.scoreBreakdown.finalScore}/100)", accent = BinanceGold) {
                        Text("Trigger: ${report.entryTriggerType.label} — ${report.entryTriggerDetail}", style = MonoCaption, color = InfoCyan)
                        report.adaptiveReport?.let { adaptive ->
                            Text(
                                text = "Dynamic Strategy Score (${adaptive.selectedStrategy.code}): ${adaptive.weightProfile.normalizedScore}/100" +
                                    (if (adaptive.lateEntryDetected) " • Late Entry Warning" else ""),
                                style = MonoCaption,
                                color = if (adaptive.lateEntryDetected) BearCrimson else BullEmerald
                            )
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        report.scoreBreakdown.categories.forEach { cat ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(cat.category, style = MonoCaption, color = TextSecondary, modifier = Modifier.weight(1f))
                                Text("${cat.score}/${cat.maxScore}", style = MonoMetric.copy(fontSize = 11.sp), color = TextPrimary)
                            }
                        }
                        if (report.scoreBreakdown.penalties.isNotEmpty()) {
                            HorizontalDivider(color = TerminalBorder.copy(alpha = 0.4f))
                            report.scoreBreakdown.penalties.forEach { p ->
                                Text("Penalty -${p.pointsDeducted} [${p.code}]: ${p.reason}", style = MonoCaption, color = BinanceGold)
                            }
                        }
                        report.adaptiveReport?.let { adaptive ->
                            HorizontalDivider(color = TerminalBorder.copy(alpha = 0.4f))
                            Text(
                                text = "Lifecycle: ${adaptive.lifecycleReport.stage.label} • Exh ${adaptive.lifecycleReport.exhaustionScore}/100 • Ext ${String.format(Locale.US, "%+.2f", adaptive.lifecycleReport.extensionAtr)}x ATR",
                                style = MonoCaption,
                                color = if (adaptive.lifecycleReport.blocksNewContinuation) BinanceGold else InfoCyan
                            )
                            Text(
                                text = "MTF Roles (${adaptive.mtfAssessment.mode.label} ${adaptive.mtfAssessment.alignmentScore}%): ${adaptive.mtfAssessment.explanation}",
                                style = MonoCaption,
                                color = when {
                                    adaptive.mtfAssessment.conflictBlocksStrategy -> BearCrimson
                                    adaptive.mtfAssessment.requiresWait -> InfoCyan
                                    else -> BullEmerald
                                }
                            )
                            if (adaptive.blockReasons.isEmpty()) {
                                Text(
                                    text = "Adaptive Strategy & Safety Validation: All strategy & hard safety checks passed",
                                    style = MonoCaption,
                                    color = BullEmerald
                                )
                            } else {
                                adaptive.blockReasons.take(4).forEach { block ->
                                    val blockColor = when (block.category) {
                                        SignalBlockCategory.HARD_SAFETY_GATE -> BearCrimson
                                        SignalBlockCategory.STRATEGY_CONFIRMATION_GATE -> BinanceGold
                                        SignalBlockCategory.QUALITY_CONTROL -> InfoCyan
                                    }
                                    Text(
                                        text = "[${block.category.label}] ${block.message}",
                                        style = MonoCaption,
                                        color = blockColor
                                    )
                                }
                            }
                        }
                    }

                    // 9–15. Rejections, Decision, Execution Plan & Invalidation
                    ReportSectionTile(title = "9–15. Decision, Risk Plan & Invalidation", accent = outcomeColor) {
                        Text("Decision: ${report.finalOutcome.label}", style = MonoCaption.copy(fontWeight = FontWeight.Bold), color = outcomeColor)
                        report.waitMissingConfirmation?.let { wait ->
                            Text("Await: $wait", style = MonoCaption, color = InfoCyan)
                        }
                        if (report.hardRejections.isNotEmpty()) {
                            report.hardRejections.forEach { hr ->
                                Text("Hard Rejection: ${hr.label}", style = MonoCaption, color = BearCrimson)
                            }
                        }
                        if (report.entryPrice != null && report.stopLoss != null) {
                            val zoneText = if (report.entryZoneLow != null && report.entryZoneHigh != null) {
                                "${formatPrice(report.entryZoneLow)}–${formatPrice(report.entryZoneHigh)}"
                            } else formatPrice(report.entryPrice)
                            Text(
                                text = "Entry: ${formatPrice(report.entryPrice)} (Zone $zoneText, dev ${String.format(Locale.US, "%+.2f%%", report.entryDeviationPct ?: 0.0)})",
                                style = MonoCaption,
                                color = TextPrimary
                            )
                            Text(
                                text = "Stop Loss: ${formatPrice(report.stopLoss)} — ${report.stopLossRationale.orEmpty()}",
                                style = MonoCaption,
                                color = BearCrimson
                            )
                            report.takeProfitTargets.forEach { tp ->
                                Text(
                                    text = "TP${tp.index}: ${formatPrice(tp.price)} — ${tp.rationale}",
                                    style = MonoCaption,
                                    color = BullEmerald
                                )
                            }
                            Text(
                                text = "Net R:R TP1 ${String.format(Locale.US, "%.2f", report.netRiskRewardTp1 ?: 0.0)}R" +
                                    (report.netRiskRewardTp2?.let { " • TP2 ${String.format(Locale.US, "%.2f", it)}R" } ?: "") +
                                    (report.suggestedNotionalUsd?.let { " • Size ${formatCompactUsd(it)}" } ?: ""),
                                style = MonoCaption,
                                color = TextSecondary
                            )
                        }
                        if (report.riskWarnings.isNotEmpty()) {
                            report.riskWarnings.forEach { w ->
                                Text("Warning: $w", style = MonoCaption, color = BinanceGold)
                            }
                        }
                        Text("Invalidation: ${report.invalidationCondition}", style = MonoCaption, color = BearCrimson)
                    }

                    // 16. Calibration & Uncertainty Disclosure
                    ReportSectionTile(title = "16. Calibration & Uncertainty Disclosure", accent = TextMuted) {
                        val probLine = report.calibratedWinProbabilityPct?.let {
                            "Historical Out-of-Sample Calibrated Rate: $it% (n=${report.calibrationSampleCount})"
                        } ?: report.calibrationNote
                        Text(probLine, style = MonoCaption, color = TextPrimary)
                        Text(report.uncertaintyDisclosure, style = MonoCaption, color = TextMuted)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportSectionTile(
    title: String,
    accent: Color,
    content: @Composable () -> Unit
) {
    Surface(
        color = DeepNavyCanvas,
        border = BorderStroke(1.dp, TerminalBorder.copy(alpha = 0.8f)),
        shape = TileShape,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = accent
            )
            content()
        }
    }
}
