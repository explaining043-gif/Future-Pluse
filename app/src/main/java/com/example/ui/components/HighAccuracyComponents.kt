package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.TrackChanges
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.AdaptiveMtfRole
import com.example.model.BacktestReport
import com.example.model.BacktestSegmentStats
import com.example.model.BotConfig
import com.example.model.ConfirmationStatus
import com.example.model.DealingRangePosition
import com.example.model.FinalSignalOutcome
import com.example.model.HighAccuracyDecision
import com.example.model.HighAccuracyEvaluation
import com.example.model.HighAccuracySignalState
import com.example.model.InstitutionalAnalysisBundle
import com.example.model.ModuleDataQuality
import com.example.model.ModuleDirection
import com.example.model.ObstacleCategory
import com.example.model.ObstacleDecision
import com.example.model.SetupTier
import com.example.model.SignalBlockCategory
import com.example.model.SmartEntryTimingState
import com.example.model.StructuralObstacleAssessment
import com.example.model.Timeframe
import com.example.model.TrendBias
import com.example.model.ZoneDirection
import com.example.ui.BacktestUiState
import com.example.ui.theme.BadgeShape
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
import com.example.ui.theme.InfoCyanContainer
import com.example.ui.theme.MonoCaption
import com.example.ui.theme.MonoMetric
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.PillShape
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalSurface
import com.example.ui.theme.TerminalSurfaceHigh
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TileShape
import com.example.ui.theme.VioletSignal
import java.util.Locale

@Composable
fun HighAccuracyModeBadge(modifier: Modifier = Modifier) {
    Surface(
        color = InfoCyanContainer,
        border = BorderStroke(1.dp, InfoCyan.copy(alpha = 0.50f)),
        shape = BadgeShape,
        modifier = modifier.testTag("high_accuracy_mode_badge")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Verified,
                contentDescription = "High Accuracy Mode Active",
                tint = InfoCyan,
                modifier = Modifier.size(12.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = "HIGH ACCURACY",
                style = MonoCaption.copy(fontSize = 10.sp, fontWeight = FontWeight.ExtraBold),
                color = InfoCyan
            )
        }
    }
}

fun decisionColors(decision: HighAccuracyDecision): Pair<Color, Color> = when (decision) {
    HighAccuracyDecision.CONFIRMED_LONG -> BullEmerald to BullEmeraldContainer
    HighAccuracyDecision.CONFIRMED_SHORT -> BearCrimson to BearCrimsonContainer
    HighAccuracyDecision.NO_TRADE -> BinanceGold to BinanceGoldContainer
}

fun outcomeColors(outcome: FinalSignalOutcome): Pair<Color, Color> = when (outcome) {
    FinalSignalOutcome.CONFIRMED_LONG -> BullEmerald to BullEmeraldContainer
    FinalSignalOutcome.CONFIRMED_SHORT,
    FinalSignalOutcome.INVALID_SETUP -> BearCrimson to BearCrimsonContainer
    FinalSignalOutcome.WAIT -> InfoCyan to InfoCyanContainer
    FinalSignalOutcome.NO_TRADE,
    FinalSignalOutcome.DATA_UNAVAILABLE -> BinanceGold to BinanceGoldContainer
}

@Composable
fun HighAccuracyVerdictCard(
    eval: HighAccuracyEvaluation,
    config: BotConfig,
    onRunBacktest: () -> Unit,
    onTrackTrade: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val (accent, _) = outcomeColors(eval.finalOutcome)
    val stateColor = when (eval.signalState) {
        HighAccuracySignalState.CONFIRMED -> BullEmerald
        HighAccuracySignalState.WARNING -> BinanceGold
        HighAccuracySignalState.TP1_HIT,
        HighAccuracySignalState.TP2_HIT,
        HighAccuracySignalState.TP3_HIT -> BullEmerald
        HighAccuracySignalState.STOPPED,
        HighAccuracySignalState.INVALIDATED,
        HighAccuracySignalState.CANCELLED -> BearCrimson
        HighAccuracySignalState.EXPIRED -> TextMuted
        HighAccuracySignalState.PENDING -> if (eval.finalOutcome == FinalSignalOutcome.WAIT) InfoCyan else BinanceGold
    }
    val tier = eval.explainableReport?.scoreBreakdown?.tier
    var showExtraDetails by rememberSaveable(eval.symbol, eval.entryTimeframe.code, "ha_extra_details") {
        mutableStateOf(false)
    }

    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
        shape = CardShape,
        modifier = modifier
            .fillMaxWidth()
            .testTag("high_accuracy_verdict_card")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // HTML v2 Header: Target Icon + High Accuracy Verdict + State Badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.TrackChanges,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(modifier = Modifier.width(7.dp))
                    Text(
                        text = eval.adaptiveReport?.let { "Adaptive Strategy Verdict" } ?: "High Accuracy Verdict",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary
                    )
                }
                V2Badge(
                    text = eval.signalState.label.uppercase(),
                    fgColor = stateColor,
                    bgColor = stateColor.copy(alpha = 0.14f),
                    borderColor = stateColor.copy(alpha = 0.40f)
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Prominent Verdict Headline + Entry Timeframe & Tier Tags
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = eval.finalOutcome.label,
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp
                    ),
                    color = accent
                )
                V2Badge(
                    text = "${eval.entryTimeframe.label.uppercase()} ENTRY",
                    fgColor = TextSecondary,
                    bgColor = TerminalSurfaceHigh,
                    borderColor = TerminalBorder
                )
                if (tier != null && tier != SetupTier.NO_TRADE) {
                    V2Badge(
                        text = tier.name.substringBefore('_'),
                        fgColor = BullEmerald,
                        bgColor = BullEmerald.copy(alpha = 0.14f),
                        borderColor = BullEmerald.copy(alpha = 0.4f)
                    )
                }
            }

            eval.adaptiveReport?.let { rep ->
                Spacer(modifier = Modifier.height(7.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    V2Badge(
                        text = "${rep.selectedStrategy.code}. ${rep.selectedStrategy.label}",
                        fgColor = VioletSignal,
                        bgColor = VioletSignal.copy(alpha = 0.14f),
                        borderColor = VioletSignal.copy(alpha = 0.42f)
                    )
                    V2Badge(
                        text = rep.lifecycleReport.stage.label,
                        fgColor = InfoCyan,
                        bgColor = InfoCyan.copy(alpha = 0.12f),
                        borderColor = InfoCyan.copy(alpha = 0.36f)
                    )
                }
            }

            if (eval.spotFallbackBlocked) {
                Spacer(modifier = Modifier.height(8.dp))
                V2Badge(
                    text = "SPOT FALLBACK • FUTURES DISABLED",
                    fgColor = BinanceGold,
                    bgColor = BinanceGold.copy(alpha = 0.14f),
                    borderColor = BinanceGold.copy(alpha = 0.45f)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Recessed Confluence Tile matching HTML .tile + .bar
            Surface(
                color = TerminalSurfaceHigh,
                border = BorderStroke(1.dp, TerminalBorder),
                shape = TileShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(11.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "CONFLUENCE",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = TextSecondary
                        )
                        Text(
                            text = eval.calibratedWinProbabilityPct?.let {
                                "Win Prob: $it% (n=${eval.calibrationSampleCount})"
                            } ?: "Closed ${formatCandleTime(eval.candleConfirmationTimeMillis)} • Uncalibrated",
                            style = MonoCaption,
                            color = if (eval.calibratedWinProbabilityPct != null) BullEmerald else TextSecondary
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = buildAnnotatedString {
                            withStyle(SpanStyle(color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)) {
                                append("${eval.confluenceScore}")
                            }
                            withStyle(SpanStyle(color = TextSecondary, fontSize = 12.sp)) {
                                append("/100")
                            }
                        },
                        style = MonoMetric
                    )
                    Spacer(modifier = Modifier.height(7.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(ObsidianBg)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth((eval.confluenceScore / 100f).coerceIn(0.03f, 1f))
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(4.dp))
                                .background(accent)
                        )
                    }
                }
            }

            val contextKey = "${eval.symbol}_${eval.entryTimeframe.code}"
            eval.institutionalAnalysis?.smartEntryTiming?.let { timing ->
                Spacer(modifier = Modifier.height(10.dp))
                SmartEntryTimingCard(timing = timing, contextKey = contextKey)
            }

            eval.institutionalAnalysis?.trendReversal?.let { reversal ->
                Spacer(modifier = Modifier.height(10.dp))
                ReversalDetectionCard(reversal = reversal, contextKey = contextKey)
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Vertical MULTI-TIMEFRAME MATRIX matching HTML .mtf-row
            Text(
                text = "MULTI-TIMEFRAME MATRIX",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = TextSecondary
            )
            Spacer(modifier = Modifier.height(4.dp))
            val orderedTfs = (listOf(
                Timeframe.D1,
                Timeframe.H4,
                Timeframe.H1,
                Timeframe.M15,
                Timeframe.M5,
                Timeframe.M1
            ).filter { it in eval.mtfStatuses || it == eval.entryTimeframe } + eval.entryTimeframe).distinct()
            orderedTfs.forEachIndexed { idx, tf ->
                val status = eval.mtfStatuses[tf]
                val trendColor = when (status?.trend) {
                    TrendBias.STRONG_BULLISH, TrendBias.BULLISH -> BullEmerald
                    TrendBias.STRONG_BEARISH, TrendBias.BEARISH -> BearCrimson
                    else -> BinanceGold
                }
                val trendLabel = when (status?.trend) {
                    TrendBias.STRONG_BULLISH -> "S.BULL"
                    TrendBias.BULLISH -> "BULL"
                    TrendBias.STRONG_BEARISH -> "S.BEAR"
                    TrendBias.BEARISH -> "BEAR"
                    else -> "NEUT"
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (tf == eval.entryTimeframe) "${tf.label} · Entry" else tf.label,
                        style = MonoCaption.copy(fontWeight = FontWeight.Bold, fontSize = 12.sp),
                        color = TextPrimary,
                        modifier = Modifier.width(86.dp)
                    )
                    V2Badge(
                        text = trendLabel,
                        fgColor = trendColor,
                        bgColor = trendColor.copy(alpha = 0.14f),
                        borderColor = trendColor.copy(alpha = 0.4f)
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = "ADX ${String.format(Locale.US, "%.0f", status?.adx14 ?: 0.0)}",
                        style = MonoCaption.copy(fontSize = 12.sp),
                        color = TextSecondary
                    )
                }
                if (idx < orderedTfs.lastIndex) {
                    HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f))
                }
            }

            val plan = eval.netTradePlan
            if (plan != null && eval.decision != HighAccuracyDecision.NO_TRADE) {
                Spacer(modifier = Modifier.height(10.dp))
                // 2x2 Tile Grid matching HTML: ENTRY, STOP LOSS, TAKE PROFIT 1 (+ TP2 ONLY if structurally supported)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    V2RecessedTile("ENTRY", formatPrice(plan.entryPrice), TextPrimary, Modifier.weight(1f))
                    V2RecessedTile("STOP LOSS", formatPrice(plan.stopLoss), BearCrimson, Modifier.weight(1f))
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    V2RecessedTile("TAKE PROFIT 1", formatPrice(plan.takeProfit1), BullEmerald, Modifier.weight(1f))
                    if (plan.supportedTakeProfitCount >= 2) {
                        V2RecessedTile("TAKE PROFIT 2", formatPrice(plan.takeProfit2), BullEmerald, Modifier.weight(1f))
                    } else {
                        V2RecessedTile("TARGET COUNT", "1 STRUCTURAL TP", BinanceGold, Modifier.weight(1f))
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Expandable Institutional & Risk Details (TP3 only if supported, Size, Margin, Liq, Net R:R, Rationales)
                Surface(
                    color = DeepNavyCanvas,
                    border = BorderStroke(1.dp, TerminalBorder),
                    shape = TileShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(TileShape)
                        .clickable { showExtraDetails = !showExtraDetails }
                        .testTag("ha_extra_details_toggle")
                ) {
                    Column(modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp)) {
                        val headerTpPrefix = if (plan.supportedTakeProfitCount >= 3) {
                            "TP3 ${formatPrice(plan.takeProfit3)} • "
                        } else {
                            ""
                        }
                        val headerRr = if (plan.supportedTakeProfitCount >= 2) {
                            plan.netRiskRewardTp2
                        } else {
                            plan.netRiskRewardTp1
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.Shield,
                                    contentDescription = null,
                                    tint = InfoCyan,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "${headerTpPrefix}Net ${String.format(Locale.US, "%.2f", headerRr)}R • ${config.leverage}x",
                                    style = MonoCaption.copy(fontWeight = FontWeight.SemiBold),
                                    color = TextPrimary
                                )
                            }
                            Icon(
                                imageVector = if (showExtraDetails) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = if (showExtraDetails) "Hide sizing details" else "Show sizing details",
                                tint = TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        AnimatedVisibility(visible = showExtraDetails) {
                            Column(
                                modifier = Modifier.padding(top = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (plan.stopLossRationale.isNotBlank()) {
                                    Text("SL Anchor: ${plan.stopLossRationale}", style = MonoCaption, color = BearCrimson)
                                }
                                if (plan.tp1Rationale.isNotBlank()) {
                                    Text("TP1 Target: ${plan.tp1Rationale}", style = MonoCaption, color = BullEmerald)
                                }
                                if (plan.supportedTakeProfitCount >= 2 && !plan.tp2Rationale.isNullOrBlank()) {
                                    Text("TP2 Target: ${plan.tp2Rationale}", style = MonoCaption, color = BullEmerald)
                                }
                                if (plan.supportedTakeProfitCount >= 3 && !plan.tp3Rationale.isNullOrBlank()) {
                                    Text("TP3 Target: ${plan.tp3Rationale}", style = MonoCaption, color = BullEmerald)
                                }
                                Text(
                                    text = "Zone: ${formatPrice(plan.entryZoneLow)}–${formatPrice(plan.entryZoneHigh)} • Size ${String.format(Locale.US, "%.4f", plan.positionSizeUnits)} (${formatCompactUsd(plan.notionalUsd)}) • Margin ${formatCompactUsd(plan.requiredMarginUsd)}",
                                    style = MonoCaption,
                                    color = TextSecondary
                                )
                                Text(
                                    text = "Est. Liquidation: ${formatPrice(plan.estLiquidationPrice)} (${String.format(Locale.US, "%.1f", plan.estLiquidationDistancePct)}% away) • Quality: ${eval.signalQuality.label}",
                                    style = MonoCaption,
                                    color = TextSecondary
                                )
                                plan.riskWarnings.forEach { warn ->
                                    Text("Warning: $warn", style = MonoCaption, color = BinanceGold)
                                }
                                Text(
                                    text = eval.calibrationSampleNote,
                                    style = MonoCaption,
                                    color = TextMuted
                                )
                            }
                        }
                    }
                }

                if (onTrackTrade != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = onTrackTrade,
                        shape = ButtonShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BinanceGold,
                            contentColor = Color(0xFF141414)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("track_this_trade_ha_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.TrackChanges,
                            contentDescription = "Track This Trade",
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(modifier = Modifier.width(7.dp))
                        Text("TRACK THIS TRADE", fontWeight = FontWeight.ExtraBold)
                    }
                }
            } else {
                Spacer(modifier = Modifier.height(10.dp))
                val isWait = eval.finalOutcome == FinalSignalOutcome.WAIT
                val bannerColor = if (isWait) InfoCyan else BinanceGold
                val bannerContainer = if (isWait) InfoCyanContainer else BinanceGoldContainer.copy(alpha = 0.45f)
                val bannerText = when {
                    isWait && !eval.waitCondition.isNullOrBlank() -> "WAIT — ${eval.waitCondition}"
                    eval.finalOutcome == FinalSignalOutcome.INVALID_SETUP ->
                        "INVALID SETUP — ${eval.rejectionReasons.firstOrNull() ?: "Invalidated by opposing obstacle or reversal trap."}"
                    eval.finalOutcome == FinalSignalOutcome.DATA_UNAVAILABLE ->
                        "DATA UNAVAILABLE — ${eval.rejectionReasons.firstOrNull() ?: "Insufficient validated market candles."}"
                    else -> {
                        val stratPrefix = eval.adaptiveReport?.let {
                            "${it.selectedStrategy.code}. ${it.selectedStrategy.label} (${it.regime.label}): "
                        }.orEmpty()
                        val primaryBlock = eval.adaptiveReport?.blockReasons?.firstOrNull()?.message
                            ?: eval.rejectionReasons.firstOrNull()
                            ?: "Adaptive strategy confirmation or score threshold (${eval.scoreThreshold}/100) not satisfied"
                        "NO TRADE — $stratPrefix$primaryBlock. Capital preserved."
                    }
                }
                Surface(
                    color = bannerContainer,
                    border = BorderStroke(1.dp, bannerColor.copy(alpha = 0.45f)),
                    shape = TileShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Block,
                            contentDescription = eval.finalOutcome.label,
                            tint = bannerColor,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = bannerText,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextPrimary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = onRunBacktest,
                shape = ButtonShape,
                border = BorderStroke(1.dp, TerminalBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .testTag("run_backtest_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Assessment,
                    contentDescription = "Run Historical Backtest",
                    tint = InfoCyan,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Run Causal OOS Backtest (${eval.symbol} ${eval.entryTimeframe.label})",
                    style = MaterialTheme.typography.labelLarge,
                    color = TextPrimary
                )
            }
        }
    }
}

@Composable
fun AdaptiveTrendIntelligenceCard(
    eval: HighAccuracyEvaluation,
    modifier: Modifier = Modifier
) {
    val report = eval.adaptiveReport ?: return
    var showWeightsAndStrategies by rememberSaveable(eval.symbol, eval.entryTimeframe.code, "adaptive_weights") {
        mutableStateOf(false)
    }

    Surface(
        color = TerminalSurfaceHigh,
        border = BorderStroke(1.dp, VioletSignal.copy(alpha = 0.5f)),
        shape = TileShape,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(
                        imageVector = Icons.Default.Psychology,
                        contentDescription = null,
                        tint = VioletSignal,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Adaptive Trend Intelligence",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                V2Badge(
                    text = "${report.regime.label} (${report.regimeConfidence}%)",
                    fgColor = BinanceGold,
                    bgColor = BinanceGold.copy(alpha = 0.14f),
                    borderColor = BinanceGold.copy(alpha = 0.4f)
                )
            }

            Spacer(modifier = Modifier.height(9.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("ACTIVE STRATEGY", style = MonoCaption, color = TextMuted)
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "${report.selectedStrategy.code}. ${report.selectedStrategy.label}",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = BullEmerald
                    )
                    Text(
                        text = "${report.mtfAssessment.mode.label} • Adaptive ${report.weightProfile.normalizedScore}/100",
                        style = MonoCaption,
                        color = TextSecondary
                    )
                }
                Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                    Text("TREND LIFECYCLE", style = MonoCaption, color = TextMuted)
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = report.lifecycleReport.stage.label,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = InfoCyan
                    )
                    Text(
                        text = "Exh ${report.lifecycleReport.exhaustionScore}/100 • Ext ${String.format(Locale.US, "%+.2f", report.lifecycleReport.extensionAtr)}x ATR",
                        style = MonoCaption,
                        color = TextSecondary
                    )
                }
            }

            if (report.mtfAssessment.roleAssessments.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(color = TerminalBorder.copy(alpha = 0.45f))
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "ADAPTIVE MTF ROLE HIERARCHY (${report.mtfAssessment.alignmentScore}%)",
                    style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                    color = TextMuted
                )
                Spacer(modifier = Modifier.height(4.dp))
                report.mtfAssessment.roleAssessments.forEach { roleItem ->
                    val shortRoleTag = when (roleItem.role) {
                        AdaptiveMtfRole.MACRO_CONTEXT_1D -> "Macro"
                        AdaptiveMtfRole.MAIN_STRUCTURE_4H -> "Main"
                        AdaptiveMtfRole.SHORT_TERM_REVERSAL_1H -> "Short-Term"
                        AdaptiveMtfRole.ENTRY_EXECUTION_15M -> "Entry"
                        AdaptiveMtfRole.MICRO_TIMING_5M -> "Micro"
                    }
                    val biasColor = when {
                        roleItem.trendBias.isBullish -> BullEmerald
                        roleItem.trendBias.isBearish -> BearCrimson
                        else -> TextSecondary
                    }
                    val flags = buildList {
                        if (roleItem.isExhausted) add("Exh ${roleItem.exhaustionScore}")
                        if (roleItem.hasChochTowardCandidate) add("CHoCH")
                        if (roleItem.hasBosTowardCandidate) add("BOS")
                        if (roleItem.hasSweepOrTrapTowardCandidate) add("Sweep")
                    }.joinToString(" · ")
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${roleItem.timeframe.label} $shortRoleTag",
                            style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                            color = TextPrimary,
                            modifier = Modifier.width(86.dp)
                        )
                        Text(
                            text = "${roleItem.trendBias.label} • ${roleItem.structureState.label}" +
                                if (flags.isNotBlank()) " ($flags)" else "",
                            style = MonoCaption,
                            color = biasColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            if (report.blockReasons.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(color = TerminalBorder.copy(alpha = 0.45f))
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "STRATEGY & HARD SAFETY STATUS",
                    style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                    color = TextMuted
                )
                Spacer(modifier = Modifier.height(4.dp))
                report.blockReasons.take(4).forEach { block ->
                    val blockColor = when (block.category) {
                        SignalBlockCategory.HARD_SAFETY_GATE -> BearCrimson
                        SignalBlockCategory.STRATEGY_CONFIRMATION_GATE -> BinanceGold
                        SignalBlockCategory.QUALITY_CONTROL -> InfoCyan
                    }
                    val tag = when (block.category) {
                        SignalBlockCategory.HARD_SAFETY_GATE -> "HARD SAFETY"
                        SignalBlockCategory.STRATEGY_CONFIRMATION_GATE -> "STRATEGY"
                        SignalBlockCategory.QUALITY_CONTROL -> "QUALITY"
                    }
                    Text(
                        text = "[$tag] ${block.message}",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = blockColor,
                        modifier = Modifier.padding(vertical = 1.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            HorizontalDivider(color = TerminalBorder.copy(alpha = 0.45f))
            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = report.summary,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                color = TextSecondary
            )

            if (report.lateEntryDetected && report.lateEntryWarning != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Surface(
                    color = BearCrimson.copy(alpha = 0.12f),
                    shape = TileShape,
                    border = BorderStroke(1.dp, BearCrimson.copy(alpha = 0.3f))
                ) {
                    Row(modifier = Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Warning, contentDescription = null, tint = BearCrimson, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(report.lateEntryWarning, style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp), color = BearCrimson)
                    }
                }
            }

            if (report.weightProfile.entries.isNotEmpty() || report.evaluatedStrategies.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    color = DeepNavyCanvas,
                    border = BorderStroke(1.dp, TerminalBorder),
                    shape = TileShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(TileShape)
                        .clickable { showWeightsAndStrategies = !showWeightsAndStrategies }
                        .testTag("adaptive_weights_strategies_toggle")
                ) {
                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Dynamic Weights (${report.weightProfile.entries.size}) & Strategies A–G (${report.evaluatedStrategies.size})",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = TextPrimary
                            )
                            Icon(
                                imageVector = if (showWeightsAndStrategies) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = null,
                                tint = TextSecondary,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                        AnimatedVisibility(visible = showWeightsAndStrategies) {
                            Column(
                                modifier = Modifier.padding(top = 7.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Text(
                                    text = "DYNAMIC EVIDENCE WEIGHTING (${report.selectedStrategy.code}. ${report.selectedStrategy.label})",
                                    style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                                    color = InfoCyan
                                )
                                report.weightProfile.entries.forEach { w ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "${w.factorName} (${String.format(Locale.US, "%.0f%%", w.weightPct)})",
                                            style = MonoCaption,
                                            color = if (w.evidencePresent) TextPrimary else TextMuted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = if (w.evidencePresent) {
                                                "${w.rawNormalizedScore}/100 (+${String.format(Locale.US, "%.1f", w.weightedContribution)})"
                                            } else {
                                                "Missing (0)"
                                            },
                                            style = MonoCaption,
                                            color = if (!w.evidencePresent) TextMuted else if (w.rawNormalizedScore >= 65) BullEmerald else BinanceGold
                                        )
                                    }
                                }
                                if (report.evaluatedStrategies.isNotEmpty()) {
                                    HorizontalDivider(color = TerminalBorder.copy(alpha = 0.45f))
                                    Text(
                                        text = "EVALUATED STRATEGIES (A–G)",
                                        style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                                        color = VioletSignal
                                    )
                                    report.evaluatedStrategies.forEach { cand ->
                                        val isWinner = cand.strategyType == report.selectedStrategy &&
                                            cand.candidateIsShort == (report.candidateDirection == HighAccuracyDecision.CONFIRMED_SHORT)
                                        val candColor = when {
                                            isWinner -> BullEmerald
                                            cand.mtfAllows && cand.blockReasons.isEmpty() -> InfoCyan
                                            else -> TextMuted
                                        }
                                        Text(
                                            text = "${if (isWinner) "▶ " else "• "}${cand.rationale}",
                                            style = MonoCaption,
                                            color = candColor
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
fun HighAccuracyChecklistCard(
    eval: HighAccuracyEvaluation,
    modifier: Modifier = Modifier
) {
    val adaptive = eval.adaptiveReport
    val obstacle = eval.obstacleAssessment
    val smartEntry = eval.institutionalAnalysis?.smartEntryTiming
    val explainable = eval.explainableReport
    val (outcomeColor, _) = outcomeColors(eval.finalOutcome)
    var showBreakdown by rememberSaveable(eval.symbol, eval.entryTimeframe.code, "ha_checklist_breakdown") {
        mutableStateOf(false)
    }

    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, VioletSignal.copy(alpha = 0.5f)),
        shape = CardShape,
        modifier = modifier
            .fillMaxWidth()
            .testTag("adaptive_strategy_validation_card")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            if (adaptive != null) {
                AdaptiveTrendIntelligenceCard(eval = eval)
                Spacer(modifier = Modifier.height(12.dp))
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(
                        imageVector = Icons.Default.Verified,
                        contentDescription = null,
                        tint = outcomeColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Adaptive Strategy Validation",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                V2Badge(
                    text = eval.finalOutcome.shortLabel,
                    fgColor = outcomeColor,
                    bgColor = outcomeColor.copy(alpha = 0.14f),
                    borderColor = outcomeColor.copy(alpha = 0.4f)
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            if (adaptive != null) {
                val strategyBlocks = adaptive.blockReasons.filter { it.category == SignalBlockCategory.STRATEGY_CONFIRMATION_GATE }
                val hardSafetyBlocks = adaptive.blockReasons.filter { it.category == SignalBlockCategory.HARD_SAFETY_GATE }
                val strategyReady = strategyBlocks.isEmpty() && !adaptive.lifecycleReport.blocksNewContinuation
                val mtfReady = adaptive.mtfAssessment.allowsCandidate &&
                    !adaptive.mtfAssessment.conflictBlocksStrategy &&
                    !adaptive.mtfAssessment.requiresWait

                AdaptiveValidationStatusRow(
                    title = "Strategy Authority (${adaptive.selectedStrategy.code}. ${adaptive.selectedStrategy.label})",
                    detail = "${adaptive.candidateDirection.label} • Confidence ${adaptive.strategyConfidence}/100" +
                        if (strategyBlocks.isNotEmpty()) " • ${strategyBlocks.first().message}" else "",
                    accent = when {
                        strategyBlocks.isEmpty() -> BullEmerald
                        eval.finalOutcome == FinalSignalOutcome.WAIT -> InfoCyan
                        else -> BearCrimson
                    },
                    passed = strategyBlocks.isEmpty(),
                    isWait = eval.finalOutcome == FinalSignalOutcome.WAIT && strategyBlocks.isNotEmpty()
                )
                HorizontalDivider(color = TerminalBorder.copy(alpha = 0.45f))

                AdaptiveValidationStatusRow(
                    title = "Trend Lifecycle (${adaptive.lifecycleReport.stage.label})",
                    detail = "Exhaustion ${adaptive.lifecycleReport.exhaustionScore}/100 • Ext ${String.format(Locale.US, "%+.2f", adaptive.lifecycleReport.extensionAtr)}x ATR" +
                        when {
                            adaptive.lifecycleReport.blocksNewContinuation -> " • Late continuation paused"
                            adaptive.lateEntryWarning != null -> " • ${adaptive.lateEntryWarning}"
                            else -> ""
                        },
                    accent = if (strategyReady && !adaptive.lateEntryDetected) BullEmerald else BinanceGold,
                    passed = !adaptive.lifecycleReport.blocksNewContinuation && !adaptive.lateEntryDetected,
                    isWait = adaptive.lifecycleReport.blocksNewContinuation || adaptive.lateEntryDetected
                )
                HorizontalDivider(color = TerminalBorder.copy(alpha = 0.45f))

                AdaptiveValidationStatusRow(
                    title = "Adaptive MTF Roles (${adaptive.mtfAssessment.mode.label} • ${adaptive.mtfAssessment.alignmentScore}%)",
                    detail = adaptive.mtfAssessment.explanation,
                    accent = when {
                        mtfReady -> BullEmerald
                        adaptive.mtfAssessment.requiresWait && !adaptive.mtfAssessment.conflictBlocksStrategy -> InfoCyan
                        else -> BearCrimson
                    },
                    passed = mtfReady,
                    isWait = adaptive.mtfAssessment.requiresWait && !adaptive.mtfAssessment.conflictBlocksStrategy
                )

                if (obstacle != null) {
                    HorizontalDivider(color = TerminalBorder.copy(alpha = 0.45f))
                    AdaptiveValidationStatusRow(
                        title = "Obstacle Decision (${obstacle.decision.label})",
                        detail = buildString {
                            append(obstacle.reason)
                            obstacle.strategyContextNote?.takeIf { it.isNotBlank() }?.let { append(" • $it") }
                        },
                        accent = when (obstacle.decision) {
                            ObstacleDecision.PASS -> BullEmerald
                            ObstacleDecision.WAIT -> InfoCyan
                            ObstacleDecision.REJECT -> BearCrimson
                        },
                        passed = obstacle.decision == ObstacleDecision.PASS,
                        isWait = obstacle.decision == ObstacleDecision.WAIT
                    )
                }

                if (smartEntry != null) {
                    HorizontalDivider(color = TerminalBorder.copy(alpha = 0.45f))
                    val timingAccent = when (smartEntry.timingState) {
                        SmartEntryTimingState.ENTER_NOW -> BullEmerald
                        SmartEntryTimingState.WAIT_PULLBACK,
                        SmartEntryTimingState.WAIT_CONFIRMATION -> InfoCyan
                        SmartEntryTimingState.NO_TRADE -> BearCrimson
                    }
                    AdaptiveValidationStatusRow(
                        title = "Smart Entry Timing (${smartEntry.timingState.label} • ${smartEntry.entryQualityScore}/100)",
                        detail = smartEntry.confirmationCondition ?: smartEntry.summary,
                        accent = timingAccent,
                        passed = smartEntry.timingState == SmartEntryTimingState.ENTER_NOW,
                        isWait = smartEntry.timingState == SmartEntryTimingState.WAIT_PULLBACK ||
                            smartEntry.timingState == SmartEntryTimingState.WAIT_CONFIRMATION
                    )
                }

                HorizontalDivider(color = TerminalBorder.copy(alpha = 0.45f))
                val safetyRejects = explainable?.hardRejections.orEmpty()
                val safetyOk = hardSafetyBlocks.isEmpty() && safetyRejects.isEmpty() && !eval.spotFallbackBlocked
                AdaptiveValidationStatusRow(
                    title = "Independent Hard Safety Firewall",
                    detail = when {
                        eval.spotFallbackBlocked -> "Spot mirror active — Futures perpetual execution disabled"
                        hardSafetyBlocks.isNotEmpty() -> hardSafetyBlocks.joinToString(" • ") { it.message }
                        safetyRejects.isNotEmpty() -> safetyRejects.joinToString(" • ") { it.label }
                        !eval.waitCondition.isNullOrBlank() -> "Data, closed candles, SL & Net R:R clear • Waiting: ${eval.waitCondition}"
                        else -> "Data validity, closed candles, SL bounds, min Net R:R & reversal invalidation checks passed"
                    },
                    accent = if (safetyOk) BullEmerald else BearCrimson,
                    passed = safetyOk,
                    isWait = false
                )
            } else {
                val fallbackMsg = eval.waitCondition
                    ?: eval.rejectionReasons.firstOrNull()
                    ?: "Adaptive strategy context unavailable — no signal authorized."
                AdaptiveValidationStatusRow(
                    title = "Adaptive Strategy Status (${eval.finalOutcome.label})",
                    detail = fallbackMsg,
                    accent = outcomeColor,
                    passed = eval.decision != HighAccuracyDecision.NO_TRADE,
                    isWait = eval.finalOutcome == FinalSignalOutcome.WAIT
                )
            }

            if (eval.categoryScores.isNotEmpty() || eval.rejectionReasons.isNotEmpty() || !eval.waitCondition.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    color = TerminalSurfaceHigh,
                    border = BorderStroke(1.dp, TerminalBorder),
                    shape = TileShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(TileShape)
                        .clickable { showBreakdown = !showBreakdown }
                        .testTag("adaptive_validation_breakdown_toggle")
                ) {
                    Column(modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Quantitative Score & Safety Explanations (${eval.confluenceScore}/100)",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = TextPrimary
                            )
                            Icon(
                                imageVector = if (showBreakdown) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = null,
                                tint = TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        AnimatedVisibility(visible = showBreakdown) {
                            Column(
                                modifier = Modifier.padding(top = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                eval.categoryScores.forEach { cat ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(cat.category, style = MaterialTheme.typography.labelMedium, color = TextPrimary)
                                            Text(cat.detail, style = MonoCaption, color = TextMuted)
                                        }
                                        Text(
                                            text = "${cat.score}/${cat.maxScore}",
                                            style = MonoMetric,
                                            color = if (cat.score >= (cat.maxScore * 0.7)) BullEmerald else BinanceGold
                                        )
                                    }
                                }
                                val penalties = explainable?.scoreBreakdown?.penalties.orEmpty()
                                if (penalties.isNotEmpty()) {
                                    HorizontalDivider(color = TerminalBorder.copy(alpha = 0.45f))
                                    penalties.forEach { pen ->
                                        Text(
                                            text = "• Penalty -${pen.pointsDeducted} [${pen.code}]: ${pen.reason}",
                                            style = MonoCaption,
                                            color = BinanceGold
                                        )
                                    }
                                }
                                if (!eval.waitCondition.isNullOrBlank()) {
                                    HorizontalDivider(color = TerminalBorder.copy(alpha = 0.45f))
                                    Text(
                                        text = "• Awaiting confirmation: ${eval.waitCondition}",
                                        style = MonoCaption,
                                        color = InfoCyan
                                    )
                                }
                                if (eval.rejectionReasons.isNotEmpty()) {
                                    HorizontalDivider(color = TerminalBorder.copy(alpha = 0.45f))
                                    eval.rejectionReasons.forEach { r ->
                                        Text("• $r", style = MonoCaption, color = BearCrimson)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (obstacle != null) {
                Spacer(modifier = Modifier.height(10.dp))
                Gate10DiagnosticPanel(assessment = obstacle, symbol = eval.symbol)
            }

            val institutional = eval.institutionalAnalysis
            if (institutional != null) {
                Spacer(modifier = Modifier.height(10.dp))
                InstitutionalAnalysisAccordion(
                    bundle = institutional,
                    entryTimeframe = eval.entryTimeframe,
                    symbol = eval.symbol
                )
            }
        }
    }
}

@Composable
private fun AdaptiveValidationStatusRow(
    title: String,
    detail: String,
    accent: Color,
    passed: Boolean,
    isWait: Boolean
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            imageVector = when {
                passed -> Icons.Default.CheckCircle
                isWait -> Icons.Default.Warning
                else -> Icons.Default.Cancel
            },
            contentDescription = when {
                passed -> "Passed"
                isWait -> "Waiting"
                else -> "Blocked"
            },
            tint = accent,
            modifier = Modifier
                .padding(top = 1.dp)
                .size(17.dp)
        )
        Spacer(modifier = Modifier.width(9.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                color = if (passed) TextPrimary else accent
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                color = TextSecondary
            )
        }
    }
}

@Composable
fun InstitutionalAnalysisAccordion(
    bundle: InstitutionalAnalysisBundle,
    entryTimeframe: Timeframe,
    symbol: String = "",
    modifier: Modifier = Modifier
) {
    var expanded by rememberSaveable(symbol, entryTimeframe.code, "institutional_accordion") {
        mutableStateOf(false)
    }

    Surface(
        color = DeepNavyCanvas,
        border = BorderStroke(1.dp, VioletSignal.copy(alpha = 0.45f)),
        shape = TileShape,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .clickable { expanded = !expanded }
                    .testTag("institutional_accordion_toggle"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Structure, Liquidity & Smart Money Details",
                        style = MaterialTheme.typography.labelLarge,
                        color = TextPrimary
                    )
                    Text(
                        text = "${bundle.entryStructure.state.label} • ${bundle.smc.premiumDiscount?.zone?.label ?: "Range"}",
                        style = MonoCaption,
                        color = VioletSignal
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse institutional details" else "Expand institutional details",
                    tint = VioletSignal
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val ms = bundle.entryStructure
                    Surface(
                        color = TerminalSurface,
                        border = BorderStroke(1.dp, TerminalBorder),
                        shape = TileShape,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text("Market Structure (${entryTimeframe.label})", style = MaterialTheme.typography.labelMedium, color = InfoCyan)
                            Text(
                                text = "Internal: ${ms.internalState.label} • External: ${ms.externalState.label} • ${ms.structureConfirmation.label}",
                                style = MonoCaption,
                                color = TextPrimary
                            )
                            Text(
                                text = "Ext Swing H/L: ${ms.externalSwingHigh?.let { formatPrice(it) } ?: "--"} / ${ms.externalSwingLow?.let { formatPrice(it) } ?: "--"}",
                                style = MonoCaption,
                                color = TextSecondary
                            )
                            Text(
                                text = "BOS: ${ms.latestBos?.let { "${it.type.label} @ ${formatPrice(it.brokenLevel)} (${it.ageBars}b)" } ?: "None"} • CHoCH: ${ms.latestChoch?.let { "${it.type.label} @ ${formatPrice(it.brokenLevel)} (${it.ageBars}b)" } ?: "None"}",
                                style = MonoCaption,
                                color = TextSecondary
                            )
                        }
                    }

                    val liq = bundle.liquidity
                    Surface(
                        color = TerminalSurface,
                        border = BorderStroke(1.dp, TerminalBorder),
                        shape = TileShape,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text("Liquidity Pools & Sweeps", style = MaterialTheme.typography.labelMedium, color = BinanceGold)
                            Text(
                                text = "Nearest BSL: ${liq.buySidePools.firstOrNull()?.price?.let { formatPrice(it) } ?: "--"} (${liq.equalHighs.size} EQH) • Nearest SSL: ${liq.sellSidePools.firstOrNull()?.price?.let { formatPrice(it) } ?: "--"} (${liq.equalLows.size} EQL)",
                                style = MonoCaption,
                                color = TextPrimary
                            )
                            Text(
                                text = "PDH/PDL: ${liq.previousDayHigh?.let { formatPrice(it) } ?: "--"} / ${liq.previousDayLow?.let { formatPrice(it) } ?: "--"} • PSH/PSL: ${liq.previousSessionHigh?.let { formatPrice(it) } ?: "--"} / ${liq.previousSessionLow?.let { formatPrice(it) } ?: "--"}",
                                style = MonoCaption,
                                color = TextSecondary
                            )
                            Text(
                                text = liq.latestSweep?.let { sw ->
                                    val dir = if (sw.isBullishReclaim) "Bullish SSL Reclaim" else "Bearish BSL Sweep"
                                    val status = if (sw.confirmedByClose) "Reclaim Confirmed" else "Stop Hunt (Unconfirmed)"
                                    "$dir @ ${formatPrice(sw.levelPrice)} ($status • ${sw.sweepBarAge}b • ${String.format(Locale.US, "%.2f", sw.wickDepthAtr)}x ATR • ${String.format(Locale.US, "%.2f", sw.volumeRatio)}x vol)"
                                } ?: "No recent confirmed liquidity sweep",
                                style = MonoCaption,
                                color = if (liq.latestSweep?.confirmedByClose == true) BullEmerald else TextSecondary
                            )
                        }
                    }

                    val smc = bundle.smc
                    val pd = smc.premiumDiscount
                    val pdColor = when (pd?.zone) {
                        DealingRangePosition.DISCOUNT -> BullEmerald
                        DealingRangePosition.PREMIUM -> BearCrimson
                        else -> VioletSignal
                    }
                    Surface(
                        color = TerminalSurface,
                        border = BorderStroke(1.dp, TerminalBorder),
                        shape = TileShape,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text("Smart Money Concepts (SMC)", style = MaterialTheme.typography.labelMedium, color = pdColor)
                            if (pd != null) {
                                Text(
                                    text = "Dealing Zone: ${pd.zone.label} (${String.format(Locale.US, "%.0f", pd.rangePositionPct)}%) • Range ${formatPrice(pd.dealingLow)} – ${formatPrice(pd.dealingHigh)}",
                                    style = MonoCaption,
                                    color = pdColor
                                )
                            }
                            val nearestBullOb = smc.activeOrderBlocks.firstOrNull { it.direction == ZoneDirection.BULLISH }
                            val nearestBearOb = smc.activeOrderBlocks.firstOrNull { it.direction == ZoneDirection.BEARISH }
                            val nearestFvg = smc.activeFvgs.firstOrNull()
                            Text(
                                text = "Active FVGs: ${smc.activeFvgs.size}${nearestFvg?.let { " (${it.direction.label} ${formatPrice(it.bottomPrice)}–${formatPrice(it.topPrice)})" } ?: ""}",
                                style = MonoCaption,
                                color = TextPrimary
                            )
                            Text(
                                text = "OBs Bull/Bear: ${nearestBullOb?.let { formatPrice(it.midpoint) } ?: "--"} / ${nearestBearOb?.let { formatPrice(it.midpoint) } ?: "--"} • Supply: ${smc.supplyZones.size} • Demand: ${smc.demandZones.size}",
                                style = MonoCaption,
                                color = TextSecondary
                            )
                        }
                    }

                    Surface(
                        color = TerminalSurface,
                        border = BorderStroke(1.dp, TerminalBorder),
                        shape = TileShape,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("MTF Institutional Alignment", style = MaterialTheme.typography.labelMedium, color = TextPrimary)
                            val instTfs = (listOf(
                                Timeframe.D1,
                                Timeframe.H4,
                                Timeframe.H1,
                                Timeframe.M15,
                                Timeframe.M5,
                                Timeframe.M1
                            ).filter { it in bundle.mtfSnapshots || it == entryTimeframe } + entryTimeframe).distinct()
                            instTfs.forEach { tf ->
                                val snap = bundle.mtfSnapshots[tf]
                                if (snap != null) {
                                    Text(
                                        text = "${tf.label}: ${snap.structureState.label} • ${snap.lastStructureEvent?.type?.label ?: "No BOS/CHoCH"} • ${snap.rangePosition?.label ?: "--"} • ${snap.activeAlignedZones} zones",
                                        style = MonoCaption,
                                        color = TextSecondary
                                    )
                                }
                            }
                        }
                    }

                    bundle.fibonacci?.let { fib ->
                        FibonacciAnalysisPanel(fib = fib)
                    }

                    bundle.failedBreakout?.let { fb ->
                        FailedBreakoutPanel(fb = fb)
                    }

                    bundle.vwap?.let { vwap ->
                        val vwapColor = when (vwap.direction) {
                            ModuleDirection.BULLISH -> BullEmerald
                            ModuleDirection.BEARISH -> BearCrimson
                            ModuleDirection.NEUTRAL -> InfoCyan
                        }
                        Surface(
                            color = TerminalSurface,
                            border = BorderStroke(1.dp, TerminalBorder),
                            shape = TileShape,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text("Institutional VWAP", style = MaterialTheme.typography.labelMedium, color = vwapColor)
                                if (vwap.dataQuality == ModuleDataQuality.UNAVAILABLE) {
                                    Text(vwap.explanation, style = MonoCaption, color = TextMuted)
                                } else {
                                    Text(
                                        text = "Session: ${formatPrice(vwap.sessionVwap)} (${String.format(Locale.US, "%+.2f%%", vwap.priceDistancePct)} • ${String.format(Locale.US, "%+.2fσ", vwap.sigmaDeviation)})",
                                        style = MonoCaption,
                                        color = TextPrimary
                                    )
                                    Text(
                                        text = "Anchored (${vwap.anchoredLabel ?: "Pivot"}): ${vwap.anchoredVwap?.let { formatPrice(it) } ?: "--"} • ±1σ ${formatPrice(vwap.lowerBand1Sigma)}–${formatPrice(vwap.upperBand1Sigma)}",
                                        style = MonoCaption,
                                        color = TextSecondary
                                    )
                                }
                            }
                        }
                    }

                    bundle.orderFlow?.let { of ->
                        val ofColor = when {
                            of.dataQuality == ModuleDataQuality.UNAVAILABLE || of.dataQuality == ModuleDataQuality.STALE -> TextMuted
                            of.direction == ModuleDirection.BULLISH -> BullEmerald
                            of.direction == ModuleDirection.BEARISH -> BearCrimson
                            else -> InfoCyan
                        }
                        Surface(
                            color = TerminalSurface,
                            border = BorderStroke(1.dp, TerminalBorder),
                            shape = TileShape,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text("Binance Futures Order Flow (${of.dataQuality.label})", style = MaterialTheme.typography.labelMedium, color = ofColor)
                                Text(of.explanation, style = MonoCaption, color = TextPrimary)
                                Text(
                                    text = "Vol Anomaly: ${String.format(Locale.US, "%.2fx", of.volumeAnomalyRatio)} • ${of.restingVsExecutedNote}",
                                    style = MonoCaption,
                                    color = TextMuted
                                )
                            }
                        }
                    }

                    bundle.openInterest?.let { oi ->
                        val oiColor = when {
                            oi.dataQuality == ModuleDataQuality.UNAVAILABLE -> TextMuted
                            oi.direction == ModuleDirection.BULLISH -> BullEmerald
                            oi.direction == ModuleDirection.BEARISH -> BearCrimson
                            else -> BinanceGold
                        }
                        Surface(
                            color = TerminalSurface,
                            border = BorderStroke(1.dp, TerminalBorder),
                            shape = TileShape,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text("Open Interest & Positioning", style = MaterialTheme.typography.labelMedium, color = oiColor)
                                Text(oi.explanation, style = MonoCaption, color = TextPrimary)
                                Text(oi.nonAssumptionCaveat, style = MonoCaption, color = TextMuted)
                            }
                        }
                    }

                    if (bundle.moduleConfirmations.isNotEmpty()) {
                        Surface(
                            color = TerminalSurface,
                            border = BorderStroke(1.dp, TerminalBorder),
                            shape = TileShape,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "Confirmation Modules A–G (Weighted ${bundle.weightedConfirmationScore}/100)",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (bundle.signalQualityFilterPassed) BullEmerald else BearCrimson
                                )
                                bundle.moduleConfirmations.forEach { mod ->
                                    val modColor = when (mod.confirmationStatus) {
                                        ConfirmationStatus.CONFIRMED -> BullEmerald
                                        ConfirmationStatus.SUPPORTIVE -> InfoCyan
                                        ConfirmationStatus.CONFLICTING, ConfirmationStatus.REJECTED -> BearCrimson
                                        ConfirmationStatus.NEUTRAL -> BinanceGold
                                        ConfirmationStatus.UNAVAILABLE -> TextMuted
                                    }
                                    Text(
                                        text = "${mod.moduleId}. ${mod.moduleName}: ${mod.confirmationStatus.label} (${mod.direction.label}, ${mod.technicalScore})",
                                        style = MonoCaption,
                                        color = modColor
                                    )
                                }
                                bundle.explanation?.let { exp ->
                                    HorizontalDivider(color = TerminalBorder.copy(alpha = 0.45f))
                                    Text(exp.tradeVerdictReason, style = MonoCaption, color = TextPrimary)
                                    exp.conflictWarnings.forEach { w ->
                                        Text("• $w", style = MonoCaption, color = BearCrimson)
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
fun Gate10DiagnosticPanel(
    assessment: StructuralObstacleAssessment,
    symbol: String = "",
    modifier: Modifier = Modifier
) {
    val (catColor, _) = when (assessment.category) {
        ObstacleCategory.STRONG_OBSTACLE -> BearCrimson to BearCrimsonContainer
        ObstacleCategory.MODERATE_OBSTACLE -> BinanceGold to BinanceGoldContainer
        ObstacleCategory.WEAK_OBSTACLE -> InfoCyan to InfoCyanContainer
        ObstacleCategory.NO_SIGNIFICANT_OBSTACLE -> BullEmerald to BullEmeraldContainer
    }
    val statusColor = when (assessment.decision) {
        ObstacleDecision.PASS -> BullEmerald
        ObstacleDecision.WAIT -> InfoCyan
        ObstacleDecision.REJECT -> BearCrimson
    }
    var expanded by rememberSaveable(symbol, assessment.obstaclePrice, assessment.decision.name, "gate10_panel") {
        mutableStateOf(false)
    }

    Surface(
        color = DeepNavyCanvas,
        border = BorderStroke(1.dp, catColor.copy(alpha = 0.45f)),
        shape = TileShape,
        modifier = modifier
            .fillMaxWidth()
            .testTag("gate10_diagnostic_panel")
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Structural Obstacle Assessment",
                        style = MaterialTheme.typography.labelLarge,
                        color = TextPrimary
                    )
                    Text(
                        text = "${assessment.obstaclePrice?.let { formatPrice(it) } ?: "Clear"} • Wall ${assessment.wallStrengthScore}/100",
                        style = MonoCaption,
                        color = TextSecondary
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    V2Badge(
                        text = assessment.decision.label,
                        fgColor = statusColor,
                        bgColor = statusColor.copy(alpha = 0.14f),
                        borderColor = statusColor.copy(alpha = 0.45f)
                    )
                    V2Badge(
                        text = assessment.category.label,
                        fgColor = catColor,
                        bgColor = catColor.copy(alpha = 0.14f),
                        borderColor = catColor.copy(alpha = 0.45f)
                    )
                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(top = 8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        V2RecessedTile(
                            label = "Obstacle Price",
                            value = assessment.obstaclePrice?.let { formatPrice(it) } ?: "Clear",
                            valueColor = if (assessment.obstaclePrice != null) catColor else BullEmerald,
                            modifier = Modifier.weight(1f)
                        )
                        V2RecessedTile(
                            label = "Distance (ATR)",
                            value = assessment.distanceAtr?.let {
                                "${String.format(Locale.US, "%.2f", it)}x ATR"
                            } ?: "> 1.50x",
                            valueColor = TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        V2RecessedTile(
                            label = "Wall Strength",
                            value = "${assessment.wallStrengthScore}/100",
                            valueColor = catColor,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        V2RecessedTile(
                            label = "Reactions / Age",
                            value = if (assessment.lastReactionAgeBars != null) {
                                "${assessment.reactionCount}x • ${assessment.lastReactionAgeBars}b"
                            } else {
                                "0x"
                            },
                            valueColor = TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        V2RecessedTile(
                            label = "Wick / Level Vol",
                            value = "${assessment.rejectionStrengthPct}% • ${String.format(Locale.US, "%.2f", assessment.volumeRatioAtLevel)}x",
                            valueColor = BinanceGold,
                            modifier = Modifier.weight(1f)
                        )
                        V2RecessedTile(
                            label = "TP1 Space / Net R",
                            value = "${assessment.tp1SpacePct?.let { String.format(Locale.US, "%.0f%%", it) } ?: "100%+"} • ${assessment.obstacleNetRr?.let { String.format(Locale.US, "%.2fR", it) } ?: "--"}",
                            valueColor = if ((assessment.obstacleNetRr ?: 99.0) >= 1.05) BullEmerald else BearCrimson,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    val htfText = if (assessment.htfConfluence.isEmpty()) {
                        "Entry TF only (no 1H/4H/1D S&R overlap)"
                    } else {
                        "HTF S&R Confluence: ${assessment.htfConfluence.joinToString(" • ") { it.label }}"
                    }
                    Text(
                        text = htfText,
                        style = MonoCaption,
                        color = if (assessment.htfConfluence.isEmpty()) TextMuted else InfoCyan
                    )

                    assessment.strategyContextNote?.let { ctxNote ->
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = ctxNote,
                            style = MonoCaption,
                            color = VioletSignal
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Surface(
                        color = ObsidianBg,
                        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.4f)),
                        shape = TileShape,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "${assessment.decision.label}: ${assessment.reason}",
                            style = MaterialTheme.typography.bodySmall,
                            color = when (assessment.decision) {
                                ObstacleDecision.PASS -> TextSecondary
                                ObstacleDecision.WAIT -> InfoCyan
                                ObstacleDecision.REJECT -> BearCrimson
                            },
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BacktestResultSheet(
    state: BacktestUiState,
    onDismiss: () -> Unit
) {
    if (state is BacktestUiState.Idle) return
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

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
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .padding(bottom = 28.dp)
        ) {
            val subtitle = when (state) {
                is BacktestUiState.Result -> {
                    val r = state.report
                    "Causal Historical Backtest — ${r.symbol} (${r.timeframe.label}) • ${r.barsTested} bars • ${r.totalTrades} confirmed trades"
                }
                is BacktestUiState.Running -> "Simulating ${state.symbol} across 15m/1H/4H/1D history with fees & slippage..."
                is BacktestUiState.Error -> "Backtest failed"
                BacktestUiState.Idle -> null
            }

            V2SheetTopBar(
                title = "Backtest",
                subtitle = subtitle,
                onDismiss = onDismiss
            )

            Spacer(modifier = Modifier.height(12.dp))

            when (state) {
                is BacktestUiState.Running -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(200.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(color = BinanceGold)
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "Running out-of-sample causal simulation...",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                        }
                    }
                }
                is BacktestUiState.Error -> {
                    Surface(
                        color = BearCrimsonContainer,
                        border = BorderStroke(1.dp, BearCrimson.copy(alpha = 0.5f)),
                        shape = CardShape,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = state.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = BearCrimson,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
                is BacktestUiState.Result -> {
                    BacktestReportBody(report = state.report)
                }
                BacktestUiState.Idle -> Unit
            }
        }
    }
}

@Composable
private fun BacktestReportBody(report: BacktestReport) {
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 560.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    V2RecessedTile("TOTAL TRADES", "${report.totalTrades}", TextPrimary, Modifier.weight(1f))
                    V2RecessedTile("WIN RATE", "${String.format(Locale.US, "%.1f", report.winRatePct)}%", BullEmerald, Modifier.weight(1f))
                    V2RecessedTile("PROFIT FACTOR", String.format(Locale.US, "%.2f", report.profitFactor), BinanceGold, Modifier.weight(1f))
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val pnlColor = if (report.netProfitUsd >= 0) BullEmerald else BearCrimson
                    V2RecessedTile(
                        "NET PROFIT",
                        "${if (report.netProfitPct >= 0) "+" else ""}${String.format(Locale.US, "%.1f", report.netProfitPct)}%",
                        pnlColor,
                        Modifier.weight(1f)
                    )
                    V2RecessedTile(
                        "EXPECTANCY",
                        "${String.format(Locale.US, "%.2f", report.expectancyR)}R",
                        pnlColor,
                        Modifier.weight(1f)
                    )
                    V2RecessedTile(
                        "MAX DD",
                        "-${String.format(Locale.US, "%.1f", kotlin.math.abs(report.maxDrawdownPct))}%",
                        BearCrimson,
                        Modifier.weight(1f)
                    )
                    V2RecessedTile(
                        "CONSEC LOSS",
                        "${report.maxConsecutiveLosses}",
                        if (report.maxConsecutiveLosses >= 4) BearCrimson else TextPrimary,
                        Modifier.weight(1f)
                    )
                }
            }
        }

        item {
            Surface(
                color = TerminalSurface,
                border = BorderStroke(1.dp, TerminalBorder),
                shape = CardShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(13.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Direction & Avg R", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                        Text(
                            text = "Avg ${String.format(Locale.US, "%.2f", report.avgRMultiple)}R",
                            style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                            color = BinanceGold
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    BacktestKvRow(
                        badgeText = "LONG",
                        badgeColor = BullEmerald,
                        leftLabel = "${report.longStats.trades} trades · ${String.format(Locale.US, "%.1f", report.longStats.winRatePct)}% win",
                        rightVal = "${if (report.longStats.avgRMultiple >= 0) "+" else ""}${String.format(Locale.US, "%.2f", report.longStats.avgRMultiple)}R",
                        rightColor = if (report.longStats.avgRMultiple >= 0) BullEmerald else BearCrimson
                    )
                    HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f))
                    BacktestKvRow(
                        badgeText = "SHORT",
                        badgeColor = BearCrimson,
                        leftLabel = "${report.shortStats.trades} trades · ${String.format(Locale.US, "%.1f", report.shortStats.winRatePct)}% win",
                        rightVal = "${if (report.shortStats.avgRMultiple >= 0) "+" else ""}${String.format(Locale.US, "%.2f", report.shortStats.avgRMultiple)}R",
                        rightColor = if (report.shortStats.avgRMultiple >= 0) BullEmerald else BearCrimson
                    )
                }
            }
        }

        item {
            Surface(
                color = TerminalSurface,
                border = BorderStroke(1.dp, TerminalBorder),
                shape = CardShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(13.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Chronological Splits", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                        V2Badge("NO LOOK-AHEAD", TextSecondary, TerminalSurfaceHigh, TerminalBorder)
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    report.splitStats.forEachIndexed { i, seg ->
                        SegmentKvRow(seg)
                        if (i < report.splitStats.lastIndex) {
                            HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f))
                        }
                    }
                }
            }
        }

        item {
            Surface(
                color = TerminalSurface,
                border = BorderStroke(1.dp, TerminalBorder),
                shape = CardShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(13.dp)) {
                    Text("Regime & Volatility Performance", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                    Spacer(modifier = Modifier.height(6.dp))
                    report.regimeStats.forEachIndexed { i, seg ->
                        SegmentKvRow(seg)
                        if (i < report.regimeStats.lastIndex) {
                            HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f))
                        }
                    }
                }
            }
        }

        if (report.setupCategoryStats.isNotEmpty()) {
            item {
                Surface(
                    color = TerminalSurface,
                    border = BorderStroke(1.dp, TerminalBorder),
                    shape = CardShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(13.dp)) {
                        Text("Setup / Pattern Breakdown", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                        Spacer(modifier = Modifier.height(6.dp))
                        report.setupCategoryStats.forEachIndexed { i, seg ->
                            SegmentKvRow(seg)
                            if (i < report.setupCategoryStats.lastIndex) {
                                HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f))
                            }
                        }
                    }
                }
            }
        }

        val activeLayeredRegimes = report.layeredRegimeStats.filter { it.trades > 0 }
        if (activeLayeredRegimes.isNotEmpty()) {
            item {
                Surface(
                    color = TerminalSurface,
                    border = BorderStroke(1.dp, TerminalBorder),
                    shape = CardShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(13.dp)) {
                        Text("8-Factor Market Regime Breakdown", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                        Spacer(modifier = Modifier.height(6.dp))
                        activeLayeredRegimes.forEachIndexed { i, seg ->
                            SegmentKvRow(seg)
                            if (i < activeLayeredRegimes.lastIndex) {
                                HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BacktestKvRow(
    badgeText: String,
    badgeColor: Color,
    leftLabel: String,
    rightVal: String,
    rightColor: Color
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            V2Badge(badgeText, badgeColor, badgeColor.copy(alpha = 0.14f), badgeColor.copy(alpha = 0.4f))
            Text(leftLabel, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        }
        Text(
            text = rightVal,
            style = MonoMetric.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold),
            color = rightColor
        )
    }
}

@Composable
private fun SegmentKvRow(seg: BacktestSegmentStats) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = seg.label,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
            color = TextSecondary,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = buildAnnotatedString {
                withStyle(SpanStyle(color = TextPrimary)) {
                    append("${seg.trades}t · WR ${String.format(Locale.US, "%.0f", seg.winRatePct)}% · ")
                }
                withStyle(
                    SpanStyle(
                        color = if (seg.avgRMultiple >= 0) BullEmerald else BearCrimson,
                        fontWeight = FontWeight.Bold
                    )
                ) {
                    append("${if (seg.avgRMultiple >= 0) "+" else ""}${String.format(Locale.US, "%.2f", seg.avgRMultiple)}R")
                }
            },
            style = MonoCaption.copy(fontSize = 12.sp)
        )
    }
}
