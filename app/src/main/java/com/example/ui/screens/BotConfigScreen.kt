package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CandlestickChart
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.FcmSyncState
import com.example.data.SupabaseAuthState
import com.example.model.AnalysisMode
import com.example.model.BotConfig
import com.example.model.MtfProfile
import com.example.model.Timeframe
import com.example.ui.components.V2Badge
import com.example.ui.components.V2GlassCard
import com.example.ui.components.V2GoldSlider
import com.example.ui.components.V2LiveDot
import com.example.ui.components.V2RecessedTile
import com.example.ui.components.V2Switch
import com.example.ui.theme.BadgeShape
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BullEmerald
import com.example.ui.theme.CardShape
import com.example.ui.theme.DeepNavyCanvas
import com.example.ui.theme.InfoCyan
import com.example.ui.theme.TileShape
import com.example.ui.theme.MonoCaption
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.PillShape
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalHighlightBorder
import com.example.ui.theme.TerminalSurface
import com.example.ui.theme.TerminalSurfaceHigh
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.orion.DualEngineSwitcherCard
import com.example.ui.theme.VioletSignal
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun BotConfigScreen(
    config: BotConfig,
    authState: SupabaseAuthState = SupabaseAuthState(),
    fcmSyncState: FcmSyncState = FcmSyncState(),
    onOpenAccountSheet: () -> Unit = {},
    onUpdateConfig: ((BotConfig) -> BotConfig) -> Unit,
    trackedTradesCount: Int = 0,
    alertRulesCount: Int = 0,
    triggeredAlertsCount: Int = 0,
    backupStatusMessage: String? = null,
    onExportLocalBackup: () -> Unit = {},
    onRestoreLocalBackup: () -> Unit = {},
    onClearBackupStatus: () -> Unit = {},
    bybitTestStatus: Pair<Boolean, String>? = null,
    isTestingBybit: Boolean = false,
    onTestBybitConnection: () -> Unit = {},
    onPlaceBybitTestOrder: () -> Unit = {},
    onClearExchangeCredentials: () -> Unit = {},
    onClearBybitTestStatus: () -> Unit = {},
    activeEngine: String = "ATLAS",
    engineVersion: String = "v4-adaptive-persistence",
    selectionRevision: Long = 1L,
    engineActivationStatus: com.example.engine.EngineActivationStatus = com.example.engine.EngineActivationStatus.ACTIVE,
    pendingTargetEngine: String? = null,
    engineErrorMessage: String? = null,
    onSwitchEngine: (String) -> Unit = {},
    onOpenOrionEngine: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var showAdvancedGates by rememberSaveable { mutableStateOf(false) }
    var selectedCategory by rememberSaveable { mutableIntStateOf(0) }
    val showStrategy = selectedCategory == 0 || selectedCategory == 1
    val showRisk = selectedCategory == 0 || selectedCategory == 2
    val showCharts = selectedCategory == 0 || selectedCategory == 3
    val showCloudApi = selectedCategory == 0 || selectedCategory == 4

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Transparent),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 860.dp)
        ) {
            // Header
            item(key = "config_header", contentType = "header") {
                Column {
                    Text(
                        text = "Engine & Risk Console",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
                        color = TextPrimary
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Signal precision, sizing guards, chart layers & cloud sync",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
            }

            // Dual Engine Switcher (ATLAS <-> ORION) with uploaded logos
            item(key = "orion_shadow_launcher", contentType = "hero") {
                DualEngineSwitcherCard(
                    activeEngine = activeEngine,
                    engineVersion = engineVersion,
                    selectionRevision = selectionRevision,
                    activationStatus = engineActivationStatus,
                    pendingTargetEngine = pendingTargetEngine,
                    errorMessage = engineErrorMessage,
                    onSwitchEngine = onSwitchEngine,
                    onOpenOrionConsole = onOpenOrionEngine
                )
            }

            // Active Profile Hero Summary Card
            item(key = "config_summary_hero", contentType = "hero") {
                val isHighAcc = config.analysisMode == AnalysisMode.HIGH_ACCURACY
                V2GlassCard {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                V2LiveDot(
                                    color = if (config.autoScanEnabled) BullEmerald else TextSecondary,
                                    active = config.autoScanEnabled
                                )
                                Text(
                                    text = if (isHighAcc) "HIGH ACCURACY ENGINE" else "STANDARD ENGINE",
                                    style = MonoCaption.copy(fontWeight = FontWeight.SemiBold, fontSize = 11.sp),
                                    color = TextPrimary
                                )
                            }
                            V2Badge(
                                text = if (authState.isSignedIn) "CLOUD SYNCED" else "LOCAL MODE",
                                fgColor = if (authState.isSignedIn) BullEmerald else TextSecondary
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            V2RecessedTile(
                                label = "EQUITY / RISK",
                                value = "$${String.format(Locale.US, "%,d", config.accountEquityUsd.roundToInt())} • ${String.format(Locale.US, "%.1f", config.riskPerTradePct)}%",
                                valueColor = TextPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            V2RecessedTile(
                                label = "LEV / ATR SL",
                                value = "${config.leverage}x • ${String.format(Locale.US, "%.1f", config.atrSlMultiplier)}x",
                                valueColor = TextPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            V2RecessedTile(
                                label = "SCANNER",
                                value = if (config.autoScanEnabled) "Auto ${config.scanIntervalSeconds}s" else "Manual",
                                valueColor = if (config.autoScanEnabled) BullEmerald else TextSecondary,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            // Category Filter Strip
            item(key = "config_category_filters", contentType = "filters") {
                val categories = listOf("All", "Strategy", "Risk", "Charts", "Cloud & API")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    categories.forEachIndexed { idx, label ->
                        val active = selectedCategory == idx
                        Surface(
                            color = if (active) Color(0xFF262626) else TerminalSurface,
                            border = BorderStroke(1.dp, if (active) Color(0x33FFFFFF) else TerminalBorder),
                            shape = BadgeShape,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(BadgeShape)
                                .clickable { selectedCategory = idx }
                                .testTag("config_category_$idx")
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp)
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                                    ),
                                    color = if (active) TextPrimary else TextSecondary
                                )
                            }
                        }
                    }
                }
            }

            // 1. Signal Engine Mode Card (Radio Rows + MTF STACK + Cooldown + Thresholds)
            if (showStrategy) {
            item(key = "signal_engine_mode", contentType = "config_card") {
                val isHighAcc = config.analysisMode == AnalysisMode.HIGH_ACCURACY
                Surface(
                    color = DeepNavyCanvas,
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
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(
                                    imageVector = Icons.Default.Bolt,
                                    contentDescription = null,
                                    tint = if (isHighAcc) BinanceGold else InfoCyan,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Signal Engine Mode",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = TextPrimary
                                )
                            }
                            V2Badge(
                                text = if (isHighAcc) "HIGH ACCURACY" else "STANDARD",
                                fgColor = if (isHighAcc) BinanceGold else InfoCyan
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        AnalysisMode.entries.forEach { mode ->
                            val selected = config.analysisMode == mode
                            val subtitle = if (mode == AnalysisMode.HIGH_ACCURACY) {
                                "Adaptive Trend Intelligence (Regime, Lifecycle, Strategies A–G, Role MTF) + independent SL, Net R:R & data safety firewall"
                            } else {
                                "Single-TF weighted heuristic scanner with higher signal frequency"
                            }
                            Surface(
                                color = if (selected) Color(0xFF1F1F1F) else TerminalSurfaceHigh,
                                border = BorderStroke(1.dp, if (selected) Color(0x33FFFFFF) else TerminalBorder),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp)
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onUpdateConfig { it.copy(analysisMode = mode) } }
                                    .testTag("mode_option_${mode.name.lowercase()}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(11.dp),
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .padding(top = 1.dp)
                                            .size(18.dp)
                                            .border(
                                                width = 1.5.dp,
                                                color = if (selected) TextPrimary else TextMuted,
                                                shape = CircleShape
                                            )
                                    ) {
                                        if (selected) {
                                            Box(
                                                modifier = Modifier
                                                    .size(8.dp)
                                                    .clip(CircleShape)
                                                    .background(TextPrimary)
                                            )
                                        }
                                    }

                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = mode.shortLabel,
                                            style = MaterialTheme.typography.titleSmall.copy(
                                                fontSize = 13.5.sp,
                                                fontWeight = FontWeight.Bold
                                            ),
                                            color = TextPrimary
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = subtitle,
                                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                            color = TextSecondary
                                        )
                                    }
                                }
                            }
                        }

                        if (isHighAcc) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "MTF STACK",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        letterSpacing = 0.2.sp
                                    ),
                                    color = TextSecondary
                                )
                                Surface(
                                    color = if (config.mtfOptionalTimingEnabled) Color(0xFF262626) else TerminalSurfaceHigh,
                                    border = BorderStroke(
                                        1.dp,
                                        if (config.mtfOptionalTimingEnabled) Color(0x33FFFFFF) else TerminalBorder
                                    ),
                                    shape = BadgeShape,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clip(BadgeShape)
                                        .clickable {
                                            onUpdateConfig {
                                                it.copy(mtfOptionalTimingEnabled = !it.mtfOptionalTimingEnabled)
                                            }
                                        }
                                        .testTag("mtf_optional_1m_toggle")
                                ) {
                                    val optTimingLabel = if (config.mtfProfile == MtfProfile.SWING_4H_15M) "5m" else "1m"
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                    ) {
                                        Text(
                                            text = if (config.mtfOptionalTimingEnabled) "+$optTimingLabel Timing ON" else "+$optTimingLabel Timing OFF",
                                            style = MonoCaption.copy(fontWeight = FontWeight.SemiBold),
                                            color = if (config.mtfOptionalTimingEnabled) TextPrimary else TextSecondary
                                        )
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(7.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf(
                                    MtfProfile.AUTO to "Auto",
                                    MtfProfile.INTRADAY_5M to "1H→15M→5M",
                                    MtfProfile.SWING_4H_15M to "4H→1H→15M",
                                    MtfProfile.MACRO_15M to "1D→4H→1H"
                                ).forEach { (profile, label) ->
                                    val selected = config.mtfProfile == profile
                                    Surface(
                                        color = if (selected) Color(0xFF262626) else TerminalSurfaceHigh,
                                        border = BorderStroke(1.dp, if (selected) Color(0x33FFFFFF) else TerminalBorder),
                                        shape = BadgeShape,
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .clip(BadgeShape)
                                            .clickable { onUpdateConfig { it.copy(mtfProfile = profile) } }
                                            .testTag("mtf_profile_${profile.name.lowercase()}")
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                        ) {
                                            Text(
                                                text = label,
                                                style = MonoCaption.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
                                                color = if (selected) TextPrimary else TextSecondary
                                            )
                                        }
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(7.dp))
                            val useSwingPreview = config.mtfProfile == MtfProfile.SWING_4H_15M
                            val useIntradayPreview = !useSwingPreview && (
                                config.mtfProfile == MtfProfile.INTRADAY_5M ||
                                    (config.mtfProfile == MtfProfile.AUTO &&
                                        (config.timeframe == Timeframe.M5 || config.timeframe == Timeframe.M1))
                                )
                            val stackItems = when {
                                useSwingPreview -> listOf("4H", "1H")
                                useIntradayPreview -> listOf(
                                    config.mtfMainTrendTimeframe.label.uppercase(),
                                    config.mtfStructureTimeframe.label.uppercase()
                                )
                                else -> listOf("1D", "4H", "1H")
                            }
                            val entryPreviewLabel = when {
                                useSwingPreview -> if (config.timeframe == Timeframe.M5 || config.timeframe == Timeframe.M1) {
                                    "15M"
                                } else {
                                    config.timeframe.label.uppercase()
                                }
                                useIntradayPreview && config.mtfProfile == MtfProfile.INTRADAY_5M && config.timeframe == Timeframe.M15 ->
                                    config.mtfEntryTimeframe.label.uppercase()
                                else -> config.timeframe.label.uppercase()
                            }
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                stackItems.forEach { tf ->
                                    V2Badge(
                                        text = tf,
                                        fgColor = TextSecondary,
                                        bgColor = TerminalSurfaceHigh,
                                        borderColor = TerminalBorder
                                    )
                                    Text("→", color = TextMuted, style = MonoCaption)
                                }
                                V2Badge(
                                    text = "$entryPreviewLabel ENTRY",
                                    fgColor = BinanceGold
                                )
                                if (config.mtfOptionalTimingEnabled) {
                                    Text("→", color = TextMuted, style = MonoCaption)
                                    V2Badge(
                                        text = if (useSwingPreview) "5M OPT" else "1M OPT",
                                        fgColor = InfoCyan,
                                        bgColor = InfoCyan.copy(alpha = 0.14f),
                                        borderColor = InfoCyan.copy(alpha = 0.4f)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "SIGNAL COOLDOWN",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = TextSecondary
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf(15, 30, 60).forEach { mins ->
                                        val selected = config.signalCooldownMinutes == mins
                                        Surface(
                                            color = if (selected) Color(0xFF262626) else TerminalSurfaceHigh,
                                            border = BorderStroke(1.dp, if (selected) Color(0x33FFFFFF) else TerminalBorder),
                                            shape = BadgeShape,
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .clip(BadgeShape)
                                                .clickable { onUpdateConfig { it.copy(signalCooldownMinutes = mins) } }
                                                .testTag("signal_cooldown_${mins}m")
                                        ) {
                                            Box(
                                                contentAlignment = Alignment.Center,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                            ) {
                                                Text(
                                                    text = "${mins}m",
                                                    style = MonoCaption.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
                                                    color = if (selected) TextPrimary else TextSecondary
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .clickable { showAdvancedGates = !showAdvancedGates }
                                    .padding(vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Validation Thresholds (Score ≥${config.highAccuracyScoreThreshold} • ${String.format(Locale.US, "%.1f", config.minNetRiskRewardRatio)}R)",
                                    style = MonoCaption,
                                    color = InfoCyan
                                )
                                Icon(
                                    imageVector = if (showAdvancedGates) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = "Toggle gate thresholds",
                                    tint = TextSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }

                            AnimatedVisibility(visible = showAdvancedGates) {
                                Column(modifier = Modifier.padding(top = 8.dp)) {
                                    V2GoldSlider(
                                        label = "Confluence Score Threshold",
                                        valueText = "${config.highAccuracyScoreThreshold} / 100",
                                        value = config.highAccuracyScoreThreshold.toFloat(),
                                        valueRange = 70f..95f,
                                        onValueChange = { v ->
                                            onUpdateConfig { it.copy(highAccuracyScoreThreshold = v.roundToInt().coerceIn(70, 95)) }
                                        }
                                    )
                                    HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 4.dp))
                                    V2GoldSlider(
                                        label = "Min Net Risk-to-Reward (TP2)",
                                        valueText = "${String.format(Locale.US, "%.1f", config.minNetRiskRewardRatio)}R",
                                        value = config.minNetRiskRewardRatio.toFloat(),
                                        valueRange = 1.2f..2.5f,
                                        onValueChange = { v ->
                                            val snapped = ((v * 10f).roundToInt() / 10.0)
                                            onUpdateConfig { it.copy(minNetRiskRewardRatio = snapped) }
                                        }
                                    )
                                    HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 4.dp))
                                    V2GoldSlider(
                                        label = "Taker Fee (Per Side)",
                                        valueText = "${String.format(Locale.US, "%.2f", config.takerFeeRatePct)}%",
                                        value = config.takerFeeRatePct.toFloat(),
                                        valueRange = 0.02f..0.10f,
                                        onValueChange = { v ->
                                            val snapped = ((v * 100f).roundToInt() / 100.0)
                                            onUpdateConfig { it.copy(takerFeeRatePct = snapped) }
                                        }
                                    )
                                    HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 4.dp))
                                    V2GoldSlider(
                                        label = "Slippage Allowance (Per Side)",
                                        valueText = "${String.format(Locale.US, "%.2f", config.slippagePct)}%",
                                        value = config.slippagePct.toFloat(),
                                        valueRange = 0.00f..0.10f,
                                        onValueChange = { v ->
                                            val snapped = ((v * 100f).roundToInt() / 100.0)
                                            onUpdateConfig { it.copy(slippagePct = snapped) }
                                        }
                                    )
                                }
                            }
                        } else {
                            Spacer(modifier = Modifier.height(6.dp))
                            V2GoldSlider(
                                label = "Standard Alert Min Confidence",
                                valueText = "${config.minConfidencePct}%",
                                value = config.minConfidencePct.toFloat(),
                                valueRange = 40f..85f,
                                onValueChange = { v ->
                                    onUpdateConfig { it.copy(minConfidencePct = v.roundToInt().coerceIn(40, 85)) }
                                }
                            )
                        }
                    }
                }
            }
            }

            // 2. Auto-Scan Engine Card
            if (showStrategy) {
            item(key = "auto_scan_engine", contentType = "config_card") {
                Surface(
                    color = TerminalSurface,
                    border = BorderStroke(1.dp, TerminalHighlightBorder),
                    shape = CardShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = "Auto-Scan Engine",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                Text(
                                    text = "Automated Background Refresh",
                                    style = MaterialTheme.typography.titleSmall.copy(fontSize = 13.5.sp),
                                    color = TextPrimary
                                )
                                Text(
                                    text = "Re-scan the universe on the cadence below",
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                    color = TextSecondary
                                )
                            }
                            V2Switch(
                                checked = config.autoScanEnabled,
                                onCheckedChange = { enabled -> onUpdateConfig { it.copy(autoScanEnabled = enabled) } },
                                useGreen = true,
                                modifier = Modifier.testTag("config_auto_scan_switch")
                            )
                        }

                        HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 10.dp))

                        Text(
                            text = "SCAN CADENCE",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = TextSecondary
                        )
                        Spacer(modifier = Modifier.height(7.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            listOf(15, 20, 30, 60).forEach { sec ->
                                val selected = config.scanIntervalSeconds == sec
                                Surface(
                                    color = if (selected) Color(0xFF262626) else TerminalSurfaceHigh,
                                    border = BorderStroke(1.dp, if (selected) Color(0x33FFFFFF) else TerminalBorder),
                                    shape = BadgeShape,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clip(BadgeShape)
                                        .clickable { onUpdateConfig { it.copy(scanIntervalSeconds = sec) } }
                                        .testTag("cadence_chip_${sec}s")
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                                    ) {
                                        Text(
                                            text = "${sec}s",
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontSize = 12.sp,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                            ),
                                            color = if (selected) TextPrimary else TextSecondary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            }

            // 3. Position Sizing & Futures Risk Card
            if (showRisk) {
            item(key = "risk_sizing", contentType = "config_card") {
                Surface(
                    color = TerminalSurface,
                    border = BorderStroke(1.dp, TerminalHighlightBorder),
                    shape = CardShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(
                                imageVector = Icons.Default.Security,
                                contentDescription = null,
                                tint = BullEmerald,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Position Sizing & Futures Risk",
                                style = MaterialTheme.typography.titleMedium,
                                color = TextPrimary
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))

                        V2GoldSlider(
                            label = "Account Equity",
                            valueText = "$${String.format(Locale.US, "%,d", config.accountEquityUsd.roundToInt())}",
                            value = config.accountEquityUsd.toFloat(),
                            valueRange = 500f..50000f,
                            onValueChange = { v ->
                                val snapped = ((v / 250f).roundToInt() * 250).toDouble()
                                onUpdateConfig { it.copy(accountEquityUsd = snapped) }
                            }
                        )
                        HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 6.dp))

                        V2GoldSlider(
                            label = "Risk Per Trade",
                            valueText = "${String.format(Locale.US, "%.1f", config.riskPerTradePct)}%",
                            value = config.riskPerTradePct.toFloat(),
                            valueRange = 0.5f..5.0f,
                            onValueChange = { v ->
                                val snapped = ((v * 2f).roundToInt() / 2.0)
                                onUpdateConfig { it.copy(riskPerTradePct = snapped) }
                            }
                        )
                        HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 6.dp))

                        V2GoldSlider(
                            label = "Futures Leverage",
                            valueText = "${config.leverage}x",
                            value = config.leverage.toFloat(),
                            valueRange = 1f..50f,
                            onValueChange = { v ->
                                onUpdateConfig { it.copy(leverage = v.roundToInt().coerceIn(1, 50)) }
                            }
                        )
                        HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 6.dp))

                        V2GoldSlider(
                            label = "ATR Stop-Loss",
                            valueText = "${String.format(Locale.US, "%.1f", config.atrSlMultiplier)}x ATR",
                            value = config.atrSlMultiplier.toFloat(),
                            valueRange = 1.0f..3.0f,
                            onValueChange = { v ->
                                val snapped = ((v * 10f).roundToInt() / 10.0)
                                onUpdateConfig { it.copy(atrSlMultiplier = snapped) }
                            }
                        )
                    }
                }
            }

            // 3B. Smart Risk Management (Step 5) Card
            item(key = "smart_risk_management", contentType = "config_card") {
                Surface(
                    color = TerminalSurface,
                    border = BorderStroke(1.dp, TerminalHighlightBorder),
                    shape = CardShape,
                    modifier = Modifier.fillMaxWidth().testTag("config_smart_risk_card")
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Smart Risk Management (Step 5)",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = TextPrimary
                                )
                                Text(
                                    text = "Fee-aware BE • Monotonic trailing • Profit lock • Partial TPs",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                            }
                            V2Switch(
                                checked = config.smartRiskManagementEnabled,
                                onCheckedChange = { checked ->
                                    onUpdateConfig { it.copy(smartRiskManagementEnabled = checked) }
                                },
                                modifier = Modifier.testTag("switch_smart_risk_master")
                            )
                        }

                        if (config.smartRiskManagementEnabled) {
                            Spacer(modifier = Modifier.height(10.dp))
                            HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f))
                            Spacer(modifier = Modifier.height(10.dp))

                            // Fee-Aware Auto Break-Even
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Fee-Aware Auto Break-Even", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = TextPrimary)
                                    Text("Moves SL to entry + 2x taker fees + slippage buffer once trigger reached", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                                }
                                V2Switch(
                                    checked = config.autoBreakEvenEnabled,
                                    onCheckedChange = { checked ->
                                        onUpdateConfig { it.copy(autoBreakEvenEnabled = checked) }
                                    },
                                    modifier = Modifier.testTag("switch_auto_break_even")
                                )
                            }
                            if (config.autoBreakEvenEnabled) {
                                Spacer(modifier = Modifier.height(6.dp))
                                V2GoldSlider(
                                    label = "BE Trigger R-Multiple",
                                    valueText = "${String.format(Locale.US, "%.1f", config.breakEvenTriggerR)}R",
                                    value = config.breakEvenTriggerR.toFloat(),
                                    valueRange = 0.5f..3.0f,
                                    onValueChange = { v ->
                                        val snapped = ((v * 10f).roundToInt() / 10.0)
                                        onUpdateConfig { it.copy(breakEvenTriggerR = snapped) }
                                    }
                                )
                            }

                            HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 8.dp))

                            // Smart Trailing Stop-Loss
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Monotonic Trailing Stop-Loss", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = TextPrimary)
                                    Text("Tightens SL as price advances; never widens risk or loosens", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                                }
                                V2Switch(
                                    checked = config.trailingSlEnabled,
                                    onCheckedChange = { checked ->
                                        onUpdateConfig { it.copy(trailingSlEnabled = checked) }
                                    },
                                    modifier = Modifier.testTag("switch_trailing_sl")
                                )
                            }
                            if (config.trailingSlEnabled) {
                                Spacer(modifier = Modifier.height(6.dp))
                                V2GoldSlider(
                                    label = "Trailing ATR Distance",
                                    valueText = "${String.format(Locale.US, "%.1f", config.trailingSlAtrMultiplier)}x ATR",
                                    value = config.trailingSlAtrMultiplier.toFloat(),
                                    valueRange = 1.0f..4.0f,
                                    onValueChange = { v ->
                                        val snapped = ((v * 10f).roundToInt() / 10.0)
                                        onUpdateConfig { it.copy(trailingSlAtrMultiplier = snapped) }
                                    }
                                )
                            }

                            HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 8.dp))

                            // Profit Lock Floor
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Profit Lock Floor Protection", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = TextPrimary)
                                    Text("Guarantees a floor of accumulated profits on major favorable excursions", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                                }
                                V2Switch(
                                    checked = config.profitLockFloorEnabled,
                                    onCheckedChange = { checked ->
                                        onUpdateConfig { it.copy(profitLockFloorEnabled = checked) }
                                    },
                                    modifier = Modifier.testTag("switch_profit_lock")
                                )
                            }
                            if (config.profitLockFloorEnabled) {
                                Spacer(modifier = Modifier.height(6.dp))
                                V2GoldSlider(
                                    label = "Profit Lock Activation",
                                    valueText = "${String.format(Locale.US, "%.1f", config.profitLockTriggerR)}R",
                                    value = config.profitLockTriggerR.toFloat(),
                                    valueRange = 1.0f..3.5f,
                                    onValueChange = { v ->
                                        val snapped = ((v * 10f).roundToInt() / 10.0)
                                        onUpdateConfig { it.copy(profitLockTriggerR = snapped) }
                                    }
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                V2GoldSlider(
                                    label = "Floor Lock Ratio",
                                    valueText = "${config.profitLockFloorPct.toInt()}% of peak profit",
                                    value = config.profitLockFloorPct.toFloat(),
                                    valueRange = 25f..75f,
                                    onValueChange = { v ->
                                        val snapped = ((v / 5f).roundToInt() * 5).toDouble()
                                        onUpdateConfig { it.copy(profitLockFloorPct = snapped) }
                                    }
                                )
                            }

                            HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 8.dp))

                            // Partial Take-Profit Tracking
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Partial Take-Profit Auto-Tracking", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = TextPrimary)
                                    Text("Tracks TP1/TP2/TP3 partial milestone tranches (simulation only, zero exchange orders)", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                                }
                                V2Switch(
                                    checked = config.partialTpEnabled,
                                    onCheckedChange = { checked ->
                                        onUpdateConfig { it.copy(partialTpEnabled = checked) }
                                    },
                                    modifier = Modifier.testTag("switch_partial_tp")
                                )
                            }
                            if (config.partialTpEnabled) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    V2Badge(
                                        text = "TP1: ${config.tp1AllocationPct.toInt()}%",
                                        fgColor = BullEmerald,
                                        bgColor = BullEmerald.copy(alpha = 0.12f),
                                        borderColor = BullEmerald.copy(alpha = 0.35f)
                                    )
                                    V2Badge(
                                        text = "TP2: ${config.tp2AllocationPct.toInt()}%",
                                        fgColor = BinanceGold,
                                        bgColor = BinanceGold.copy(alpha = 0.12f),
                                        borderColor = BinanceGold.copy(alpha = 0.35f)
                                    )
                                    V2Badge(
                                        text = "TP3: ${config.tp3AllocationPct.toInt()}%",
                                        fgColor = InfoCyan,
                                        bgColor = InfoCyan.copy(alpha = 0.12f),
                                        borderColor = InfoCyan.copy(alpha = 0.35f)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            }

            // 4. Chart Technical Overlays Card
            if (showCharts) {
            item(key = "chart_overlays", contentType = "config_card") {
                val enabledCount = listOf(
                    config.showEma,
                    config.showBollinger,
                    config.showSupportResistance,
                    config.showTradePlan,
                    config.showVolume,
                    config.showElliottWave
                ).count { it }

                Surface(
                    color = TerminalSurface,
                    border = BorderStroke(1.dp, TerminalHighlightBorder),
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
                                Icon(
                                    imageVector = Icons.Default.CandlestickChart,
                                    contentDescription = null,
                                    tint = InfoCyan,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Chart Technical Overlays",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = TextPrimary
                                )
                            }
                            V2Badge(
                                text = "$enabledCount ON",
                                fgColor = TextSecondary,
                                bgColor = TerminalSurfaceHigh,
                                borderColor = TerminalBorder
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))

                        OverlayToggleRow("EMA Ribbon (9/21/50)", config.showEma, "overlay_ema_switch") { checked ->
                            onUpdateConfig { it.copy(showEma = checked) }
                        }
                        HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 6.dp))
                        OverlayToggleRow("Bollinger Bands (20, 2σ)", config.showBollinger, "overlay_bb_switch") { checked ->
                            onUpdateConfig { it.copy(showBollinger = checked) }
                        }
                        HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 6.dp))
                        OverlayToggleRow("Support & Resistance Pivots", config.showSupportResistance, "overlay_sr_switch") { checked ->
                            onUpdateConfig { it.copy(showSupportResistance = checked) }
                        }
                        HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 6.dp))
                        OverlayToggleRow("Bot SL/TP Targets", config.showTradePlan, "overlay_plan_switch") { checked ->
                            onUpdateConfig { it.copy(showTradePlan = checked) }
                        }
                        HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 6.dp))
                        OverlayToggleRow("Volume Histogram", config.showVolume, "overlay_volume_switch") { checked ->
                            onUpdateConfig { it.copy(showVolume = checked) }
                        }
                        HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 6.dp))
                        OverlayToggleRow("Elliott Wave Structure & Fibs", config.showElliottWave, "overlay_elliott_wave_switch") { checked ->
                            onUpdateConfig { it.copy(showElliottWave = checked) }
                        }
                    }
                }
            }
            }

            // 4b. Exchange & Auto Trading Card (Bybit / Binance Testnet API & Auto-execution)
            if (showCloudApi) {
            item(key = "exchange_auto_trading_card", contentType = "config_card") {
                var apiKeyInput by remember(config.exchangeApiKey) { mutableStateOf(config.exchangeApiKey) }
                var apiSecretInput by remember(config.exchangeApiSecret) { mutableStateOf(config.exchangeApiSecret) }
                var apiSecretVisible by remember { mutableStateOf(false) }

                Surface(
                    color = DeepNavyCanvas,
                    border = BorderStroke(1.dp, TerminalBorder),
                    shape = CardShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Exchange & Auto Trading API",
                                style = MaterialTheme.typography.titleMedium,
                                color = TextPrimary
                            )
                            V2Badge(
                                text = config.exchangeType,
                                fgColor = TextPrimary,
                                bgColor = Color(0x14FFFFFF),
                                borderColor = Color(0x26FFFFFF)
                            )
                        }
                        Text(
                            text = "Connect Bybit Demo/Testnet or Binance Futures to auto-execute confirmed institutional signals.",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp, lineHeight = 16.sp),
                            color = TextSecondary
                        )

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            listOf("BYBIT_DEMO", "BYBIT_TESTNET", "BYBIT_LIVE", "BINANCE_DEMO").forEach { exType ->
                                val selected = config.exchangeType == exType
                                Surface(
                                    color = if (selected) Color(0xFF262626) else TerminalSurfaceHigh,
                                    border = BorderStroke(1.dp, if (selected) Color(0x33FFFFFF) else TerminalBorder),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .minimumInteractiveComponentSize()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { onUpdateConfig { it.copy(exchangeType = exType) } }
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 10.dp)) {
                                        Text(
                                            text = when (exType) {
                                                "BYBIT_DEMO" -> "Bybit Demo"
                                                "BYBIT_TESTNET" -> "Testnet"
                                                "BYBIT_LIVE" -> "Bybit Live"
                                                "BINANCE_DEMO" -> "Binance Demo"
                                                else -> exType.replace("_", " ")
                                            },
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                                fontSize = 9.5.sp
                                            ),
                                            color = if (selected) TextPrimary else TextSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }

                        val (envEndpoint, envDescription) = when (config.exchangeType) {
                            "BYBIT_DEMO" -> "https://api-demo.bybit.com" to "Bybit Demo Trading Account (demo.bybit.com). Create API keys in Demo mode with Contract Orders & Positions."
                            "BYBIT_TESTNET" -> "https://api-testnet.bybit.com" to "Bybit Public Testnet (testnet.bybit.com). Only accepts keys created on Bybit Testnet."
                            "BYBIT_LIVE" -> "https://api.bybit.com" to "Bybit Production Mainnet. Live capital trading."
                            "BINANCE_DEMO" -> "https://demo-fapi.binance.com" to "Binance USDⓈ-M Futures Demo Trading (demo.binance.com). Tracks open Demo positions in read-only mode."
                            "BINANCE_TESTNET" -> "https://testnet.binancefuture.com" to "Legacy Binance Futures Testnet."
                            else -> "https://fapi.binance.com" to "Binance USDⓈ-M Futures Live."
                        }

                        Surface(
                            color = TerminalSurfaceHigh,
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(0.5.dp, TerminalBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "Target Endpoint: $envEndpoint",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = 10.sp),
                                    color = BinanceGold
                                )
                                Text(
                                    text = envDescription,
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.5.sp, lineHeight = 14.sp),
                                    color = TextSecondary
                                )
                            }
                        }

                        OutlinedTextField(
                            value = apiKeyInput,
                            onValueChange = {
                                apiKeyInput = it
                                onUpdateConfig { cfg -> cfg.copy(exchangeApiKey = it.trim()) }
                            },
                            label = { Text("Exchange API Key", maxLines = 1) },
                            singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Color(0x40FFFFFF),
                                unfocusedBorderColor = TerminalBorder,
                                focusedContainerColor = TerminalSurfaceHigh,
                                unfocusedContainerColor = TerminalSurfaceHigh,
                                focusedTextColor = TextPrimary,
                                unfocusedTextColor = TextPrimary
                            ),
                            shape = TileShape,
                            modifier = Modifier.fillMaxWidth().testTag("exchange_api_key_input")
                        )

                        OutlinedTextField(
                            value = apiSecretInput,
                            onValueChange = {
                                apiSecretInput = it
                                onUpdateConfig { cfg -> cfg.copy(exchangeApiSecret = it.trim()) }
                            },
                            label = { Text("Exchange API Secret", maxLines = 1) },
                            singleLine = true,
                            visualTransformation = if (apiSecretVisible) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { apiSecretVisible = !apiSecretVisible }) {
                                    Icon(
                                        imageVector = if (apiSecretVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                        contentDescription = "Toggle API secret visibility",
                                        tint = TextSecondary
                                    )
                                }
                            },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Color(0x40FFFFFF),
                                unfocusedBorderColor = TerminalBorder,
                                focusedContainerColor = TerminalSurfaceHigh,
                                unfocusedContainerColor = TerminalSurfaceHigh,
                                focusedTextColor = TextPrimary,
                                unfocusedTextColor = TextPrimary
                            ),
                            shape = TileShape,
                            modifier = Modifier.fillMaxWidth().testTag("exchange_api_secret_input")
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Credentials isolated for ${config.exchangeType.replace("_", " ")}",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.5.sp),
                                color = TextSecondary
                            )
                            if (apiKeyInput.isNotBlank() || apiSecretInput.isNotBlank()) {
                                TextButton(
                                    onClick = {
                                        apiKeyInput = ""
                                        apiSecretInput = ""
                                        onClearExchangeCredentials()
                                    }
                                ) {
                                    Text("Clear Credentials", style = MaterialTheme.typography.labelSmall, color = Color(0xFFEF5350))
                                }
                            }
                        }

                        HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f))

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onTestBybitConnection,
                                enabled = !isTestingBybit && apiKeyInput.isNotBlank() && apiSecretInput.isNotBlank(),
                                modifier = Modifier
                                    .weight(1.2f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("test_bybit_connection_button"),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = TextPrimary,
                                    contentColor = ObsidianBg,
                                    disabledContainerColor = Color(0x1FFFFFFF),
                                    disabledContentColor = TextMuted
                                ),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                if (isTestingBybit) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        color = ObsidianBg,
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Diagnosing...", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold, color = ObsidianBg))
                                } else {
                                    Text("Test Connection (Safe)", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold, color = ObsidianBg))
                                }
                            }

                            OutlinedButton(
                                onClick = onPlaceBybitTestOrder,
                                enabled = !isTestingBybit && apiKeyInput.isNotBlank() && apiSecretInput.isNotBlank(),
                                modifier = Modifier
                                    .weight(0.8f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("place_test_order_button"),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
                                border = BorderStroke(1.dp, Color(0x26FFFFFF)),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text("Demo Order", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium, color = TextPrimary))
                            }
                        }

                        bybitTestStatus?.let { (success, message) ->
                            Surface(
                                color = if (success) Color(0xFF1B5E20).copy(alpha = 0.35f) else Color(0xFFB71C1C).copy(alpha = 0.35f),
                                border = BorderStroke(1.dp, if (success) Color(0xFF4CAF50) else Color(0xFFEF5350)),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth().testTag("bybit_test_status_banner")
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = if (success) "Connection Verified" else "Diagnostic Report",
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontWeight = FontWeight.Bold,
                                                color = if (success) Color(0xFF81C784) else Color(0xFFE57373)
                                            )
                                        )
                                        TextButton(onClick = onClearBybitTestStatus) {
                                            Text("Dismiss", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                                        }
                                    }
                                    Text(
                                        text = message,
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 16.sp),
                                        color = if (success) Color(0xFFC8E6C9) else Color(0xFFFFCDD2)
                                    )
                                }
                            }
                        }

                        HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f))

                        Surface(
                            color = InfoCyan.copy(alpha = 0.08f),
                            border = BorderStroke(1.dp, InfoCyan.copy(alpha = 0.35f)),
                            shape = TileShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("manual_execution_policy_banner")
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text(
                                    text = "Manual Confirmation Execution Only",
                                    style = MaterialTheme.typography.titleSmall.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold),
                                    color = InfoCyan
                                )
                                Text(
                                    text = "FuturePlus AI never opens, modifies, or closes positions automatically. Every partial exit, break-even, trailing stop, and full exit requires your explicit confirmation.",
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp, lineHeight = 16.sp),
                                    color = TextSecondary
                                )
                            }
                        }
                    }
                }
            }

            // 5. Cloud Account Sync Card matching HTML v2 clickable row
            item(key = "account_cloud_card", contentType = "account_card") {
                Surface(
                    color = TerminalSurface,
                    border = BorderStroke(1.dp, TerminalHighlightBorder),
                    shape = CardShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .clip(CardShape)
                        .clickable { onOpenAccountSheet() }
                        .testTag("config_account_button")
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(11.dp)
                    ) {
                        Surface(
                            color = TerminalSurfaceHigh,
                            border = BorderStroke(
                                width = if (authState.isSignedIn) 1.5.dp else 1.dp,
                                color = if (authState.isSignedIn) BullEmerald.copy(alpha = 0.70f) else TerminalBorder
                            ),
                            shape = CircleShape,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Image(
                                painter = painterResource(
                                    id = if (authState.isSignedIn) {
                                        R.drawable.ic_profile_signed_in
                                    } else {
                                        R.drawable.ic_profile_guest
                                    }
                                ),
                                contentDescription = if (authState.isSignedIn) "Account Signed In" else "Guest Account",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape)
                            )
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (authState.isSignedIn) (authState.email ?: "Cloud Account Sync") else "Cloud Account Sync",
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = TextPrimary
                            )
                            Text(
                                text = if (authState.isSignedIn) {
                                    "Supabase • ${if (fcmSyncState.isSynced) "FCM bound" else "FCM sync pending"}"
                                } else {
                                    "Settings & tracked trades · Supabase"
                                },
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                color = TextSecondary
                            )
                        }

                        V2Badge(
                            text = if (authState.isSignedIn) "SYNCED" else "LOCAL",
                            fgColor = if (authState.isSignedIn) BullEmerald else BinanceGold
                        )

                        Icon(
                            imageVector = Icons.Default.ChevronRight,
                            contentDescription = "Open account settings",
                            tint = TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            // 5b. Local Data JSON Export & Restore Card (for unsynced trades, rules, config & history)
            item(key = "local_backup_card", contentType = "backup_card") {
                Surface(
                    color = TerminalSurface,
                    border = BorderStroke(1.dp, TerminalHighlightBorder),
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
                                text = "Local Data Backup & Restore",
                                style = MaterialTheme.typography.titleMedium,
                                color = TextPrimary
                            )
                            V2Badge(
                                text = "JSON",
                                fgColor = InfoCyan
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Trades, history, alert rules, bot settings & reversal states stay on-device (not synced to Supabase). Export JSON before reinstalling; passwords & keys are excluded.",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp, lineHeight = 16.sp),
                            color = TextSecondary
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "$trackedTradesCount tracked positions • $alertRulesCount alert rules • $triggeredAlertsCount alert events",
                            style = MonoCaption.copy(fontSize = 11.sp),
                            color = BinanceGold
                        )

                        if (!backupStatusMessage.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Surface(
                                color = TerminalSurfaceHigh,
                                border = BorderStroke(1.dp, InfoCyan.copy(alpha = 0.45f)),
                                shape = RoundedCornerShape(9.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .clickable { onClearBackupStatus() }
                            ) {
                                Text(
                                    text = backupStatusMessage,
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                    color = InfoCyan,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = onExportLocalBackup,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = TextPrimary,
                                    contentColor = ObsidianBg
                                ),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("export_local_backup_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Download,
                                    contentDescription = "Export local data backup",
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Export JSON",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                                )
                            }
                            OutlinedButton(
                                onClick = onRestoreLocalBackup,
                                border = BorderStroke(1.dp, Color(0x26FFFFFF)),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("restore_local_backup_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.UploadFile,
                                    contentDescription = "Restore local data backup",
                                    tint = TextPrimary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Restore JSON",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = InfoCyan
                                )
                            }
                        }
                    }
                }
            }
            }

            // 6. Cyan-Bordered Quantitative Analysis Disclaimer matching HTML v2
            item(key = "disclaimer_card", contentType = "disclaimer") {
                Surface(
                    color = InfoCyan.copy(alpha = 0.04f),
                    border = BorderStroke(1.dp, InfoCyan.copy(alpha = 0.40f)),
                    shape = CardShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = "Disclaimer",
                            tint = InfoCyan,
                            modifier = Modifier
                                .padding(top = 1.dp)
                                .size(18.dp)
                        )
                        Column {
                            Text(
                                text = stringResource(R.string.disclaimer_title),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = InfoCyan
                            )
                            Spacer(modifier = Modifier.height(5.dp))
                            Text(
                                text = stringResource(R.string.disclaimer_body),
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 19.sp),
                                color = TextSecondary
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OverlayToggleRow(
    label: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall.copy(fontSize = 13.5.sp),
            color = TextPrimary,
            modifier = Modifier.weight(1f).padding(end = 10.dp)
        )
        V2Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            useGreen = true,
            modifier = Modifier.testTag(testTag)
        )
    }
}
