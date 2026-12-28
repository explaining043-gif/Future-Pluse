package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import com.example.analysis.GeminiAiUiState
import com.example.analysis.LiveGeminiAiBriefing
import com.example.model.CloudInstitutionalAiSummaryDto
import com.example.model.CloudTradingSignalDto
import com.example.model.Timeframe
import com.example.ui.theme.BearCrimson
import com.example.ui.theme.BearCrimsonContainer
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BinanceGoldContainer
import com.example.ui.theme.BullEmerald
import com.example.ui.theme.BullEmeraldContainer
import com.example.ui.theme.ButtonShape
import com.example.ui.theme.CardShape
import com.example.ui.theme.DeepNavyCanvas
import com.example.ui.theme.InfoCyan
import com.example.ui.theme.MonoCaption
import com.example.ui.theme.OrangeEma
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalSurface
import com.example.ui.theme.TerminalSurfaceHigh
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TileShape
import com.example.ui.theme.VioletSignal

data class AiStatusColors(
    val fg: Color,
    val bg: Color,
    val label: String
)

fun resolveInstitutionalAiStatusColors(rawStatus: String?): AiStatusColors {
    val norm = rawStatus?.trim()?.uppercase().orEmpty()
    return when {
        norm == "SIGNAL CONFIRMED" || norm == "CONFIRMED LONG" || norm == "CONFIRMED_LONG" -> AiStatusColors(
            fg = BullEmerald,
            bg = BullEmeraldContainer,
            label = if (norm == "CONFIRMED SHORT" || norm == "CONFIRMED_SHORT") "CONFIRMED SHORT" else if (norm == "SIGNAL CONFIRMED") "SIGNAL CONFIRMED" else "CONFIRMED LONG"
        )
        norm == "CONFIRMED SHORT" || norm == "CONFIRMED_SHORT" -> AiStatusColors(
            fg = BearCrimson,
            bg = BearCrimsonContainer,
            label = "CONFIRMED SHORT"
        )
        norm == "AI ANALYSIS COMPLETED" -> AiStatusColors(
            fg = InfoCyan,
            bg = Color(0xFF0F243A),
            label = "AI ANALYSIS COMPLETED"
        )
        norm == "QUANTITATIVE COMPLETED" || norm == "AI APPROVED (LOCAL)" -> AiStatusColors(
            fg = InfoCyan,
            bg = Color(0xFF0F243A),
            label = norm
        )
        norm == "AI APPROVED" || norm == "APPROVED" -> AiStatusColors(
            fg = BullEmerald,
            bg = BullEmeraldContainer,
            label = "AI APPROVED"
        )
        norm == "WAITING FOR ENTRY" || norm == "AI WAITING (LOCAL)" -> AiStatusColors(
            fg = BinanceGold,
            bg = BinanceGoldContainer,
            label = "WAITING FOR ENTRY"
        )
        norm == "SIGNAL NOT CONFIRMED" -> AiStatusColors(
            fg = BinanceGold,
            bg = BinanceGoldContainer,
            label = "SIGNAL NOT CONFIRMED"
        )
        norm == "WATCHING ENTRY ZONE" || norm == "WATCHING_ZONE" || norm == "WATCHING" -> AiStatusColors(
            fg = InfoCyan,
            bg = Color(0xFF0F243A),
            label = "WATCHING ENTRY ZONE"
        )
        norm == "ZONE REACHED" || norm == "ZONE_REACHED" -> AiStatusColors(
            fg = BinanceGold,
            bg = BinanceGoldContainer,
            label = "ZONE REACHED"
        )
        norm == "CONFIRMING" -> AiStatusColors(
            fg = VioletSignal,
            bg = Color(0xFF26183B),
            label = "CONFIRMING"
        )
        norm == "ANALYZING" -> AiStatusColors(
            fg = VioletSignal,
            bg = Color(0xFF26183B),
            label = "ANALYZING"
        )
        norm == "AI WAITING" || norm == "WAIT" -> AiStatusColors(
            fg = BinanceGold,
            bg = BinanceGoldContainer,
            label = if (norm == "WAIT") "WAIT" else "WAITING FOR ENTRY"
        )
        norm == "AI REJECTED" || norm == "REJECTED" || norm == "REJECT" || norm == "REJECT_SETUP" -> AiStatusColors(
            fg = BearCrimson,
            bg = BearCrimsonContainer,
            label = if (norm == "REJECTED") "REJECTED" else "SIGNAL NOT CONFIRMED"
        )
        norm == "SIGNAL INVALIDATED" || norm == "INVALIDATED" || norm == "INVALIDATE_SETUP" || norm == "SAFETY BLOCKED" -> AiStatusColors(
            fg = Color(0xFFE53935),
            bg = Color(0xFF381010),
            label = if (norm == "INVALIDATED") "INVALIDATED" else "SIGNAL INVALIDATED"
        )
        norm == "AI UNAVAILABLE" || norm == "QUOTA_LIMITED" -> AiStatusColors(
            fg = OrangeEma,
            bg = Color(0xFF2E1A0B),
            label = "AI UNAVAILABLE"
        )
        norm == "DATA UNAVAILABLE" || norm == "INSUFFICIENT_DATA" -> AiStatusColors(
            fg = OrangeEma,
            bg = Color(0xFF2E1A0B),
            label = "DATA UNAVAILABLE"
        )
        norm == "EXPIRED" -> AiStatusColors(
            fg = TextMuted,
            bg = TerminalSurfaceHigh,
            label = "EXPIRED"
        )
        norm.contains("QUOTA") || norm.contains("UNAVAILABLE") || norm.contains("FAILED") || norm.contains("INSUFFICIENT") -> AiStatusColors(
            fg = OrangeEma,
            bg = Color(0xFF2E1A0B),
            label = "DATA UNAVAILABLE"
        )
        else -> AiStatusColors(
            fg = TextSecondary,
            bg = TerminalSurfaceHigh,
            label = "AI NOT REVIEWED"
        )
    }
}

@Composable
fun InstitutionalAiStatusBadge(
    signal: CloudTradingSignalDto,
    modifier: Modifier = Modifier
) {
    val statusColors = resolveInstitutionalAiStatusColors(signal.resolvedAiDisplayStatus())
    V2Badge(
        text = statusColors.label,
        fgColor = statusColors.fg,
        bgColor = statusColors.bg,
        borderColor = statusColors.fg.copy(alpha = 0.45f),
        modifier = modifier.testTag("institutional_ai_status_badge_${signal.signalId}")
    )
}

@Composable
fun InstitutionalAiReviewPanel(
    signal: CloudTradingSignalDto,
    initiallyExpanded: Boolean = false,
    modifier: Modifier = Modifier
) {
    val summary = signal.institutionalAiSummary
    val displayStatus = signal.resolvedAiDisplayStatus()
    val statusColors = resolveInstitutionalAiStatusColors(displayStatus)
    var expanded by rememberSaveable(signal.signalId, signal.symbol, signal.entryTimeframe) { mutableStateOf(initiallyExpanded) }

    Surface(
        color = DeepNavyCanvas,
        border = BorderStroke(1.dp, statusColors.fg.copy(alpha = 0.38f)),
        shape = TileShape,
        modifier = modifier
            .fillMaxWidth()
            .testTag("institutional_ai_panel_${signal.signalId}")
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .clip(TileShape)
                    .clickable { expanded = !expanded }
                    .testTag("institutional_ai_toggle_${signal.signalId}"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f).padding(end = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = "Institutional Gemini AI Analyst",
                        tint = VioletSignal,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Institutional Gemini AI",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val quickLine = buildCompactPreviewLine(summary, statusColors.label)
                        Text(
                            text = quickLine,
                            style = MonoCaption.copy(fontSize = 10.5.sp),
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    V2Badge(
                        text = statusColors.label,
                        fgColor = statusColors.fg,
                        bgColor = statusColors.bg,
                        borderColor = statusColors.fg.copy(alpha = 0.45f)
                    )
                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (expanded) "Collapse AI review" else "Expand AI review",
                        tint = TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f))

                    if (summary == null || statusColors.label in setOf("AI NOT REVIEWED", "AI UNAVAILABLE")) {
                        val fallbackMsg = when {
                            statusColors.label == "AI UNAVAILABLE" ->
                                "Gemini AI review is currently unavailable or daily quota is reached. Displayed levels come strictly from the deterministic quantitative MTF & Risk engine — not Gemini approval."
                            else ->
                                "This signal was cleared by the deterministic Adaptive Trend & Risk engine but was outside the prioritized Gemini AI review batch. Levels come solely from the deterministic MTF & Risk engine."
                        }
                        Text(
                            text = summary?.reasoning?.takeIf { it.isNotBlank() } ?: fallbackMsg,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                        Text(
                            text = "AI Review Status: ${statusColors.label} • Quantitative Status: ${summary?.quantitativeStatus ?: signal.signalQuality}",
                            style = MonoCaption.copy(fontSize = 10.5.sp),
                            color = statusColors.fg
                        )
                    } else {
                        // Core 4 summary tiles (Items 1, 2, 4, 5)
                        V2StatGrid(
                            items = listOf(
                                Triple(
                                    "1. AI Market Bias",
                                    summary.marketBias ?: "—",
                                    biasColor(summary.marketBias)
                                ),
                                Triple(
                                    "2. Trend Maturity",
                                    summary.trendMaturity ?: "—",
                                    maturityColor(summary.trendMaturity)
                                ),
                                Triple(
                                    "4. Entry Timing",
                                    buildString {
                                        append(summary.entryTiming ?: "—")
                                        summary.entryQuality?.let { append(" ($it)") }
                                    },
                                    timingColor(summary.entryTiming)
                                ),
                                Triple(
                                    "5. Reversal Risk",
                                    buildString {
                                        append(summary.reversalRisk ?: "—")
                                        summary.reversalDirection?.takeIf { it != "NONE" }?.let {
                                            append(" • $it")
                                        }
                                        if (summary.trendExhaustionDetected == true) append(" (EXHAUSTED)")
                                    },
                                    reversalRiskColor(summary.reversalRisk)
                                )
                            )
                        )

                        // Item 3: MTF Alignment + 1D / 4H / 1H / 15M assessment
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "3. MTF Alignment: ${summary.mtfAlignment ?: "—"}",
                                style = MonoCaption.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold),
                                color = InfoCyan
                            )
                            summary.mtfAssessment?.let { mtf ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    listOf(
                                        "1D" to mtf.daily,
                                        "4H" to mtf.fourHour,
                                        "1H" to mtf.oneHour,
                                        "15M" to mtf.fifteenMinute
                                    ).forEach { (tf, note) ->
                                        if (!note.isNullOrBlank()) {
                                            V2Badge(
                                                text = "$tf: ${note.take(28)}",
                                                fgColor = TextSecondary,
                                                bgColor = TerminalSurfaceHigh,
                                                borderColor = TerminalBorder
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Items 6 & 7: Bullish & Bearish Scenarios
                        summary.bullishScenario?.takeIf { it.isNotBlank() }?.let { bull ->
                            AiKeyValueBlock(
                                title = "6. Bullish Scenario",
                                body = bull,
                                accent = BullEmerald
                            )
                        }
                        summary.bearishScenario?.takeIf { it.isNotBlank() }?.let { bear ->
                            AiKeyValueBlock(
                                title = "7. Bearish Scenario",
                                body = bear,
                                accent = BearCrimson
                            )
                        }

                        // Items 8 & 9: Primary & Alternative Scenarios
                        summary.primaryScenario?.let { primary ->
                            val primaryText = buildString {
                                append(primary.direction ?: "—")
                                primary.confirmation?.takeIf { it.isNotBlank() }?.let { append(" • Confirm: $it") }
                                primary.invalidation?.takeIf { it.isNotBlank() }?.let { append(" • Inval: $it") }
                            }
                            AiKeyValueBlock(
                                title = "8. Primary Scenario",
                                body = primaryText,
                                accent = InfoCyan
                            )
                        }
                        summary.alternativeScenario?.let { alt ->
                            val altText = buildString {
                                append(alt.direction ?: "—")
                                alt.confirmation?.takeIf { it.isNotBlank() }?.let { append(" • Confirm: $it") }
                                alt.invalidation?.takeIf { it.isNotBlank() }?.let { append(" • Inval: $it") }
                            }
                            AiKeyValueBlock(
                                title = "9. Alternative Scenario",
                                body = altText,
                                accent = BinanceGold
                            )
                        }

                        // Predictive Entry Zone & Risk Firewall Audit (entry hidden unless confirmed)
                        val isSignalConfirmedForUi = (signal.direction.contains("LONG", ignoreCase = true) || signal.direction.contains("SHORT", ignoreCase = true)) &&
                            statusColors.label !in setOf("SIGNAL NOT CONFIRMED", "SIGNAL INVALIDATED", "DATA UNAVAILABLE", "EXPIRED", "WAITING FOR ENTRY")
                        val zoneText = buildString {
                            if (isSignalConfirmedForUi) {
                                if (signal.entryZoneLow != null && signal.entryZoneHigh != null) {
                                    append("Zone: [${signal.entryZoneLow} - ${signal.entryZoneHigh}]")
                                    append(" • Entry: ${signal.entryPrice}")
                                } else {
                                    append("Confirmed Entry: ${signal.entryPrice}")
                                }
                            } else {
                                append("Entry Price: Locked until confirmed")
                            }
                            append(" • SL: ${signal.stopLoss}")
                            append(" • TP1: ${signal.tp1}")
                            signal.netRrTp1?.let { append(" • Net R:R: ${it}x") }
                            signal.invalidationCondition?.takeIf { it.isNotBlank() }?.let {
                                append("\nInvalidation Level: $it")
                            }
                            append("\nRisk Firewall: Veto authority active • Structural SL confirmed • Min R:R threshold verified")
                        }
                        AiKeyValueBlock(
                            title = "Predictive Entry Zone & Risk Firewall",
                            body = zoneText,
                            accent = InfoCyan
                        )

                        // Items 10 & 11: AI Decision & Reasoning + Counter-Argument
                        val decisionText = buildString {
                            append("Final Decision: ${summary.finalDecision ?: signal.aiFinalDecision ?: "—"}")
                            summary.geminiDecision?.let { append(" (Gemini: $it)") }
                            summary.preferredAction?.let { append(" • Action: $it") }
                        }
                        AiKeyValueBlock(
                            title = "10. AI Decision",
                            body = decisionText,
                            accent = statusColors.fg
                        )

                        val reasoningBody = buildString {
                            summary.reasoning?.takeIf { it.isNotBlank() }?.let { append(it) }
                            summary.counterArgument?.takeIf { it.isNotBlank() }?.let {
                                if (isNotEmpty()) append("\n")
                                append("Counter-Argument: $it")
                            }
                        }
                        if (reasoningBody.isNotBlank()) {
                            AiKeyValueBlock(
                                title = "11. Reasoning & Counter-Argument",
                                body = reasoningBody,
                                accent = TextPrimary
                            )
                        }

                        // Item 12: AI Review Status & Audit Metadata
                        val metaFooter = buildString {
                            append("12. Status: ${statusColors.label}")
                            summary.modelUsed?.takeIf { it.isNotBlank() }?.let { append(" • Model: $it") }
                            summary.cacheHit?.let { append(if (it) " • Cache Hit" else " • Live Analysis") }
                            summary.promptVersion?.takeIf { it.isNotBlank() }?.let { append(" • $it") }
                        }
                        Text(
                            text = metaFooter,
                            style = MonoCaption.copy(fontSize = 10.sp),
                            color = TextMuted
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AiKeyValueBlock(
    title: String,
    body: String,
    accent: Color
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = accent
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
            color = TextSecondary
        )
    }
}

private fun buildCompactPreviewLine(
    summary: CloudInstitutionalAiSummaryDto?,
    statusLabel: String
): String {
    if (summary == null) return "$statusLabel • Tap for details"
    val parts = buildList {
        summary.marketBias?.takeIf { it.isNotBlank() }?.let { add(it) }
        summary.entryTiming?.takeIf { it.isNotBlank() }?.let { add(it) }
        summary.trendMaturity?.takeIf { it.isNotBlank() }?.let { add(it) }
        summary.reversalRisk?.takeIf { it.isNotBlank() }?.let { add("Rev $it") }
    }
    return if (parts.isNotEmpty()) parts.joinToString(" · ") else "$statusLabel • Tap for full briefing"
}

private fun biasColor(bias: String?): Color = when {
    bias.isNullOrBlank() -> TextSecondary
    bias.contains("BULL", ignoreCase = true) -> BullEmerald
    bias.contains("BEAR", ignoreCase = true) -> BearCrimson
    bias.contains("CONFLICT", ignoreCase = true) || bias.contains("RANGE", ignoreCase = true) -> BinanceGold
    else -> TextPrimary
}

private fun maturityColor(maturity: String?): Color = when {
    maturity.isNullOrBlank() -> TextSecondary
    maturity.contains("EARLY", ignoreCase = true) -> BullEmerald
    maturity.contains("MID", ignoreCase = true) -> InfoCyan
    maturity.contains("LATE", ignoreCase = true) || maturity.contains("EXHAUST", ignoreCase = true) -> BearCrimson
    else -> BinanceGold
}

private fun timingColor(timing: String?): Color = when {
    timing.isNullOrBlank() -> TextSecondary
    timing.contains("GOOD", ignoreCase = true) || timing.contains("PULLBACK", ignoreCase = true) ||
        timing.contains("RETEST", ignoreCase = true) -> BullEmerald
    timing.contains("CHASE", ignoreCase = true) || timing.contains("LATE", ignoreCase = true) -> BearCrimson
    else -> BinanceGold
}

private fun reversalRiskColor(risk: String?): Color = when {
    risk.isNullOrBlank() -> TextSecondary
    risk.contains("LOW", ignoreCase = true) -> BullEmerald
    risk.contains("HIGH", ignoreCase = true) || risk.contains("CRITICAL", ignoreCase = true) -> BearCrimson
    else -> BinanceGold
}

@Composable
fun LiveGeminiAiAnalystCard(
    aiState: GeminiAiUiState,
    symbol: String,
    timeframe: Timeframe,
    onAnalyzeClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeBriefing: LiveGeminiAiBriefing? = (aiState as? GeminiAiUiState.Success)
        ?.briefing
        ?.takeIf { it.symbol.equals(symbol, ignoreCase = true) && it.timeframe == timeframe }

    val statusColors = when {
        aiState is GeminiAiUiState.Loading && aiState.symbol.equals(symbol, ignoreCase = true) ->
            AiStatusColors(VioletSignal, Color(0xFF26183B), "ANALYZING")
        aiState is GeminiAiUiState.Streaming && aiState.symbol.equals(symbol, ignoreCase = true) ->
            AiStatusColors(VioletSignal, Color(0xFF26183B), "STREAMING")
        aiState is GeminiAiUiState.Error && aiState.symbol.equals(symbol, ignoreCase = true) ->
            AiStatusColors(BearCrimson, BearCrimsonContainer, "DATA UNAVAILABLE")
        activeBriefing != null ->
            resolveInstitutionalAiStatusColors(activeBriefing.entryStatusLabel)
        else ->
            AiStatusColors(InfoCyan, Color(0xFF0F243A), "READY")
    }

    val completionColors = if (activeBriefing != null) {
        resolveInstitutionalAiStatusColors(activeBriefing.completionStatusBadge)
    } else {
        statusColors
    }

    // Requirement 6: Institutional detailed breakdown is collapsed by default (expanded = false) and keyed by (symbol, timeframe)
    var expanded by rememberSaveable(symbol, timeframe.code, "ai_institutional_details") { mutableStateOf(false) }

    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, statusColors.fg.copy(alpha = 0.45f)),
        shape = CardShape,
        modifier = modifier
            .fillMaxWidth()
            .testTag("live_gemini_ai_card")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = "AI Analysis Summary",
                        tint = VioletSignal,
                        modifier = Modifier.size(19.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "AI Analysis Summary",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "$symbol · ${timeframe.code.uppercase()}",
                            style = MonoCaption.copy(fontSize = 11.sp),
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                V2Badge(
                    text = completionColors.label,
                    fgColor = completionColors.fg,
                    bgColor = completionColors.bg,
                    borderColor = completionColors.fg.copy(alpha = 0.45f),
                    modifier = Modifier.testTag("ai_completion_badge")
                )
            }

            when {
                aiState is GeminiAiUiState.Loading && aiState.symbol.equals(symbol, ignoreCase = true) -> {
                    Surface(
                        color = DeepNavyCanvas,
                        border = BorderStroke(1.dp, VioletSignal.copy(alpha = 0.35f)),
                        shape = TileShape,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(
                                color = VioletSignal,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Running live AI analysis on $symbol (${timeframe.code}) closed-candle structure...",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                        }
                    }
                }

                aiState is GeminiAiUiState.Streaming && aiState.symbol.equals(symbol, ignoreCase = true) -> {
                    Surface(
                        color = DeepNavyCanvas,
                        border = BorderStroke(1.dp, VioletSignal.copy(alpha = 0.45f)),
                        shape = TileShape,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(
                                color = VioletSignal,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Streaming AI briefing (${aiState.charsReceived} chars received)...",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextPrimary
                            )
                        }
                    }
                }

                aiState is GeminiAiUiState.Error && aiState.symbol.equals(symbol, ignoreCase = true) -> {
                    Surface(
                        color = BearCrimsonContainer.copy(alpha = 0.45f),
                        border = BorderStroke(1.dp, BearCrimson.copy(alpha = 0.55f)),
                        shape = TileShape,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.WarningAmber,
                                    contentDescription = "Gemini AI Error",
                                    tint = BearCrimson,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Gemini AI Unavailable",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                    color = BearCrimson
                                )
                            }
                            Text(
                                text = aiState.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = TextPrimary
                            )
                            Button(
                                onClick = onAnalyzeClick,
                                shape = ButtonShape,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = VioletSignal,
                                    contentColor = Color.White
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("gemini_ai_analyze_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Retry Gemini AI Analysis", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                activeBriefing != null -> {
                    val summary = activeBriefing.summary

                    // Explicit Entry Status Badge Row + Last Analysis Timestamp
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        V2Badge(
                            text = activeBriefing.entryStatusLabel,
                            fgColor = statusColors.fg,
                            bgColor = statusColors.bg,
                            borderColor = statusColors.fg.copy(alpha = 0.45f),
                            modifier = Modifier.testTag("ai_entry_status_badge")
                        )
                        Text(
                            text = "Updated ${formatClockTime(activeBriefing.generatedAtMillis)}",
                            style = MonoCaption.copy(fontSize = 10.sp),
                            color = TextMuted
                        )
                    }

                    // Primary Summary Grid: Market Bias, Final AI Decision, Entry Status, Reversal Risk
                    V2StatGrid(
                        items = listOf(
                            Triple(
                                "Market Bias",
                                summary.marketBias ?: "—",
                                biasColor(summary.marketBias)
                            ),
                            Triple(
                                "Final AI Decision",
                                summary.finalDecision ?: "WAIT",
                                when (summary.finalDecision?.uppercase()) {
                                    "APPROVE" -> BullEmerald
                                    "REJECT" -> BearCrimson
                                    else -> BinanceGold
                                }
                            ),
                            Triple(
                                "Entry Status",
                                activeBriefing.entryStatusLabel,
                                statusColors.fg
                            ),
                            Triple(
                                "Reversal Risk",
                                buildString {
                                    append(summary.reversalRisk ?: "LOW")
                                    summary.reversalDirection?.takeIf { it != "NONE" }?.let { append(" • $it") }
                                },
                                reversalRiskColor(summary.reversalRisk)
                            )
                        )
                    )

                    // Trade Levels Tile: Entry Price shown ONLY when confirmed!
                    if (activeBriefing.isSignalConfirmed && activeBriefing.entryPrice != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            V2RecessedTile(
                                label = "Entry Price",
                                value = formatPrice(activeBriefing.entryPrice),
                                valueColor = TextPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            V2RecessedTile(
                                label = "Stop Loss",
                                value = activeBriefing.stopLoss?.let { formatPrice(it) } ?: "—",
                                valueColor = BearCrimson,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            V2RecessedTile(
                                label = "TP1",
                                value = activeBriefing.tp1?.let { formatPrice(it) } ?: "—",
                                valueColor = BullEmerald,
                                modifier = Modifier.weight(1f)
                            )
                            V2RecessedTile(
                                label = "TP2",
                                value = activeBriefing.tp2?.let { formatPrice(it) } ?: "—",
                                valueColor = BullEmerald,
                                modifier = Modifier.weight(1f)
                            )
                            V2RecessedTile(
                                label = "TP3",
                                value = activeBriefing.tp3?.let { formatPrice(it) } ?: "—",
                                valueColor = InfoCyan,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    } else {
                        Surface(
                            color = DeepNavyCanvas,
                            border = BorderStroke(1.dp, TerminalBorder),
                            shape = TileShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("ai_unconfirmed_levels_notice")
                        ) {
                            Text(
                                text = "Entry, SL & TPs withheld until ${activeBriefing.symbol} (${activeBriefing.timeframe.code}) setup is confirmed.",
                                style = MonoCaption.copy(fontSize = 11.sp),
                                color = TextSecondary,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }

                    // Short Evidence-Based Explanation + Recommendation
                    val recLabel = summary.preferredAction?.replace('_', ' ') ?: "WAIT FOR CONFIRMATION"
                    Surface(
                        color = DeepNavyCanvas,
                        border = BorderStroke(1.dp, TerminalBorder),
                        shape = TileShape,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "Recommendation: $recLabel",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = statusColors.fg
                            )
                            Text(
                                text = summary.reasoning?.takeIf { it.isNotBlank() }
                                    ?: "Quantitative synthesis completed for ${activeBriefing.symbol} (${activeBriefing.timeframe.code}).",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextPrimary,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Non-blocking Cloud AI notice if Gemini cloud failed and local quantitative synthesis was used
                    activeBriefing.aiErrorDetail?.takeIf { it.isNotBlank() }?.let { errMsg ->
                        Surface(
                            color = Color(0xFF2E1A0B),
                            border = BorderStroke(1.dp, OrangeEma.copy(alpha = 0.55f)),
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
                                    contentDescription = "Cloud AI unavailable",
                                    tint = OrangeEma,
                                    modifier = Modifier
                                        .padding(top = 1.dp)
                                        .size(16.dp)
                                )
                                val isOrionBriefing = activeBriefing.modelUsed.startsWith("orion", ignoreCase = true)
                                Text(
                                    text = if (isOrionBriefing) {
                                        "ORION AI unavailable — showing ORION quantitative fallback ($errMsg)"
                                    } else {
                                        "Cloud Gemini AI unavailable — showing Quantitative fallback ($errMsg)"
                                    },
                                    style = MonoCaption.copy(fontSize = 10.5.sp, lineHeight = 14.5.sp),
                                    color = OrangeEma,
                                    maxLines = 5,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    // Expand/Collapse toggle for Detailed 12-Point Institutional Analysis
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .clip(TileShape)
                            .clickable { expanded = !expanded }
                            .padding(vertical = 2.dp)
                            .testTag("gemini_ai_details_toggle"),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (expanded) "Hide Institutional Breakdown" else "Show Institutional Breakdown",
                            style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                            color = InfoCyan
                        )
                        Icon(
                            imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (expanded) "Collapse institutional details" else "Expand institutional details",
                            tint = TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    AnimatedVisibility(visible = expanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            V2StatGrid(
                                items = listOf(
                                    Triple("1. AI Market Bias", summary.marketBias ?: "—", biasColor(summary.marketBias)),
                                    Triple("2. Trend Maturity", summary.trendMaturity ?: "—", maturityColor(summary.trendMaturity)),
                                    Triple(
                                        "4. Entry Timing",
                                        buildString {
                                            append(summary.entryTiming ?: "—")
                                            summary.entryQuality?.let { append(" ($it)") }
                                        },
                                        timingColor(summary.entryTiming)
                                    ),
                                    Triple(
                                        "5. Reversal Risk",
                                        buildString {
                                            append(summary.reversalRisk ?: "—")
                                            summary.reversalDirection?.takeIf { it != "NONE" }?.let { append(" • $it") }
                                            if (summary.trendExhaustionDetected == true) append(" (EXHAUSTED)")
                                        },
                                        reversalRiskColor(summary.reversalRisk)
                                    )
                                )
                            )

                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "3. MTF Alignment: ${summary.mtfAlignment ?: "—"}",
                                    style = MonoCaption.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold),
                                    color = InfoCyan
                                )
                                summary.mtfAssessment?.let { mtf ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        listOf(
                                            "1D" to mtf.daily,
                                            "4H" to mtf.fourHour,
                                            "1H" to mtf.oneHour,
                                            "15M" to mtf.fifteenMinute
                                        ).forEach { (tf, note) ->
                                            if (!note.isNullOrBlank()) {
                                                V2Badge(
                                                    text = "$tf: ${note.take(28)}",
                                                    fgColor = TextSecondary,
                                                    bgColor = TerminalSurfaceHigh,
                                                    borderColor = TerminalBorder
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            summary.bullishScenario?.takeIf { it.isNotBlank() }?.let {
                                AiKeyValueBlock("6. Bullish Scenario", it, BullEmerald)
                            }
                            summary.bearishScenario?.takeIf { it.isNotBlank() }?.let {
                                AiKeyValueBlock("7. Bearish Scenario", it, BearCrimson)
                            }

                            summary.primaryScenario?.let { primary ->
                                val txt = buildString {
                                    append(primary.direction ?: "—")
                                    primary.confirmation?.takeIf { it.isNotBlank() }?.let { append(" • Confirm: $it") }
                                    primary.invalidation?.takeIf { it.isNotBlank() }?.let { append(" • Inval: $it") }
                                }
                                AiKeyValueBlock("8. Primary Scenario", txt, InfoCyan)
                            }
                            summary.alternativeScenario?.let { alt ->
                                val txt = buildString {
                                    append(alt.direction ?: "—")
                                    alt.confirmation?.takeIf { it.isNotBlank() }?.let { append(" • Confirm: $it") }
                                    alt.invalidation?.takeIf { it.isNotBlank() }?.let { append(" • Inval: $it") }
                                }
                                AiKeyValueBlock("9. Alternative Scenario", txt, BinanceGold)
                            }

                            val decisionText = buildString {
                                append("Final Decision: ${summary.finalDecision ?: "—"}")
                                summary.preferredAction?.let { append(" • Action: $it") }
                            }
                            AiKeyValueBlock("10. AI Decision", decisionText, statusColors.fg)

                            val reasoningText = buildString {
                                summary.reasoning?.takeIf { it.isNotBlank() }?.let { append(it) }
                                summary.counterArgument?.takeIf { it.isNotBlank() }?.let {
                                    if (isNotEmpty()) append("\n")
                                    append("Counter-Argument: $it")
                                }
                            }
                            if (reasoningText.isNotBlank()) {
                                AiKeyValueBlock("11. Reasoning & Counter-Argument", reasoningText, TextPrimary)
                            }

                            Text(
                                text = "12. Model: ${activeBriefing.modelUsed} • Analysed ${formatClockTime(activeBriefing.generatedAtMillis)}",
                                style = MonoCaption.copy(fontSize = 10.sp),
                                color = TextMuted
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = onAnalyzeClick,
                        shape = ButtonShape,
                        border = BorderStroke(1.dp, VioletSignal.copy(alpha = 0.5f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("gemini_ai_analyze_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            tint = VioletSignal,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (activeBriefing.modelUsed.startsWith("orion", ignoreCase = true)) {
                                "Re-run ORION AI Analysis"
                            } else {
                                "Re-run Gemini AI Analysis"
                            },
                            color = TextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                else -> {
                    Text(
                        text = "Generate an institutional Bullish/Bearish scenario review, predictive zone critique, and Elliott Wave synthesis for $symbol (${timeframe.code}).",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                    Button(
                        onClick = onAnalyzeClick,
                        shape = ButtonShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = VioletSignal,
                            contentColor = Color.White
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("gemini_ai_analyze_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Analyze with Gemini AI", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

