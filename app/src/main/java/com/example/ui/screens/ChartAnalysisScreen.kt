package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AutoGraph
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.ShowChart
import androidx.compose.material.icons.filled.TrackChanges
import androidx.compose.material.icons.filled.TrendingDown
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import androidx.compose.ui.unit.sp
import com.example.analysis.GeminiAiUiState
import com.example.data.SupabaseAuthState
import com.example.model.AnalysisFactor
import com.example.model.BotConfig
import com.example.model.ChartAnalysis
import com.example.model.CloudTradingSignalDto
import com.example.model.HighAccuracyDecision
import com.example.model.HighAccuracyEvaluation
import com.example.model.ManualPositionDraft
import com.example.model.MarketFeedSource
import com.example.model.OscillatorType
import com.example.model.PerpContractInfo
import com.example.model.PositionOriginKind
import com.example.model.ProfitPositionSide
import com.example.model.SignalDirection
import com.example.model.Timeframe
import com.example.ui.BacktestUiState
import com.example.ui.ChartUiState
import com.example.ui.components.BacktestResultSheet
import com.example.ui.components.ConfluenceMeter
import com.example.ui.components.CoinLogo
import com.example.ui.components.ElliottWaveIntelligenceCard
import com.example.ui.components.ExplainableAnalysisCard
import com.example.ui.components.HighAccuracyChecklistCard
import com.example.ui.components.HistoricalIntelligenceCard
import com.example.ui.components.HighAccuracyModeBadge
import com.example.ui.components.HighAccuracyVerdictCard
import com.example.ui.components.InteractiveFuturesChart
import com.example.ui.components.LiveGeminiAiAnalystCard
import com.example.ui.components.OscillatorCard
import com.example.ui.components.PairPickerSheet
import com.example.ui.components.SignalBadge
import com.example.ui.components.V2Badge
import com.example.ui.components.V2EmptyState
import com.example.ui.components.V2GlassCard
import com.example.ui.components.V2LiveDot
import com.example.ui.components.V2RangeBar
import com.example.ui.components.V2RecessedTile
import com.example.ui.components.V2SegmentedControl
import com.example.ui.components.V2StatGrid
import com.example.ui.components.decisionColors
import com.example.ui.components.formatClockTime
import com.example.ui.components.formatCompactUsd
import com.example.ui.components.formatPrice
import com.example.ui.components.outcomeColors
import com.example.ui.components.signalColors
import com.example.ui.components.splitPerpSymbol
import com.example.ui.theme.BadgeShape
import com.example.ui.theme.BearCrimson
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BinanceGoldContainer
import com.example.ui.theme.BullEmerald
import com.example.ui.theme.ButtonShape
import com.example.ui.theme.CardShape
import com.example.ui.theme.DeepNavyCanvas
import com.example.ui.theme.InfoCyan
import com.example.ui.theme.MonoCaption
import com.example.ui.theme.MonoMetric
import com.example.ui.theme.MonoPriceLarge
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.OrangeEma
import com.example.ui.theme.PillShape
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalHighlightBorder
import com.example.ui.theme.TerminalSurface
import com.example.ui.theme.TerminalSurfaceHigh
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.model.ChartTradeLifecycleSnapshot
import com.example.ui.components.ChartLiveTradeCompanionCard
import com.example.ui.theme.TileShape
import java.util.Locale

@Composable
fun ChartAnalysisScreen(
    uiState: ChartUiState,
    config: BotConfig,
    secondsUntilRefresh: Int,
    oscillatorType: OscillatorType,
    visibleCandlesCount: Int,
    allPerpContracts: List<PerpContractInfo>,
    backtestState: BacktestUiState = BacktestUiState.Idle,
    authState: SupabaseAuthState = SupabaseAuthState(),
    cloudSignals: List<CloudTradingSignalDto> = emptyList(),
    selectedCloudSignalId: String? = null,
    geminiAiState: GeminiAiUiState = GeminiAiUiState.Idle,
    onRunGeminiAi: () -> Unit = {},
    onOpenAccountSheet: () -> Unit = {},
    onSelectSymbol: (String) -> Unit,
    onSelectTimeframe: (Timeframe) -> Unit,
    onToggleAutoScan: () -> Unit,
    onRefreshNow: () -> Unit,
    onSelectOscillator: (OscillatorType) -> Unit,
    onCycleZoom: () -> Unit,
    onRunBacktest: () -> Unit = {},
    onDismissBacktest: () -> Unit = {},
    onTrackPositionDraft: (ManualPositionDraft) -> Unit = {},
    onToggleElliottWave: () -> Unit = {},
    onToggleEma: () -> Unit = {},
    onToggleBollinger: () -> Unit = {},
    onToggleSupportResistance: () -> Unit = {},
    onToggleTradePlan: () -> Unit = {},
    onToggleVolume: () -> Unit = {},
    chartTradeLifecycleState: ChartTradeLifecycleSnapshot = ChartTradeLifecycleSnapshot(),
    isChartTradeSyncing: Boolean = false,
    onEnterTradeFromSignal: (ManualPositionDraft) -> Unit = onTrackPositionDraft,
    onRefreshActiveChartTrade: () -> Unit = {},
    onRequestExitChartTrade: () -> Unit = {},
    onCloseResidualChartTrade: () -> Unit = {},
    onKeepMonitoringChartTrade: () -> Unit = {},
    onDismissChartTradeSyncError: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var showPairPicker by remember { mutableStateOf(false) }
    val matchingCloudSignal = remember(cloudSignals, selectedCloudSignalId, config.selectedSymbol, config.timeframe) {
        if (!selectedCloudSignalId.isNullOrBlank()) {
            cloudSignals.firstOrNull {
                it.signalId == selectedCloudSignalId &&
                    it.symbol.equals(config.selectedSymbol, ignoreCase = true)
            }
        } else {
            cloudSignals.firstOrNull {
                it.symbol.equals(config.selectedSymbol, ignoreCase = true) &&
                    it.entryTimeframe.equals(config.timeframe.code, ignoreCase = true) &&
                    it.isLiveActive()
            } ?: cloudSignals.firstOrNull {
                it.symbol.equals(config.selectedSymbol, ignoreCase = true) &&
                    it.entryTimeframe.equals(config.timeframe.code, ignoreCase = true)
            } ?: cloudSignals.firstOrNull {
                it.symbol.equals(config.selectedSymbol, ignoreCase = true)
            }
        }
    }

    val pulseTransition = rememberInfiniteTransition(label = "botPulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 800),
            repeatMode = RepeatMode.Reverse
        ),
        label = "botPulseAlpha"
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Transparent),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 860.dp)
        ) {
            // Top Workstation Bar: Pair Pill + Live BOT Pill + Refresh + Account
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Surface(
                    color = TerminalSurface,
                    border = BorderStroke(1.dp, TerminalHighlightBorder),
                    shape = PillShape,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .padding(end = 6.dp)
                        .minimumInteractiveComponentSize()
                        .clip(PillShape)
                        .clickable { showPairPicker = true }
                        .testTag("pair_selector_button")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 6.dp)
                    ) {
                        val (base, quote) = splitPerpSymbol(config.selectedSymbol)
                        CoinLogo(
                            symbol = config.selectedSymbol,
                            size = 24.dp
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "$base/$quote",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        val isSpotFallback = (uiState as? ChartUiState.Success)
                            ?.analysis?.ticker?.feedSource == MarketFeedSource.BINANCE_VISION_MIRROR
                        Surface(
                            color = if (isSpotFallback) BinanceGold.copy(alpha = 0.14f) else TerminalSurfaceHigh,
                            border = BorderStroke(
                                1.dp,
                                if (isSpotFallback) BinanceGold.copy(alpha = 0.55f) else TerminalBorder
                            ),
                            shape = RoundedCornerShape(5.dp)
                        ) {
                            Text(
                                text = if (isSpotFallback) "SPOT" else "PERP",
                                style = MonoCaption.copy(
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    letterSpacing = 0.6.sp
                                ),
                                color = if (isSpotFallback) BinanceGold else TextSecondary,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(2.dp))
                        Icon(
                            imageVector = Icons.Default.ArrowDropDown,
                            contentDescription = "Select Futures pair",
                            tint = BinanceGold,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Surface(
                        color = if (config.autoScanEnabled) BullEmerald.copy(alpha = 0.13f) else TerminalSurfaceHigh,
                        border = BorderStroke(
                            1.dp,
                            if (config.autoScanEnabled) BullEmerald.copy(alpha = 0.45f) else TerminalBorder
                        ),
                        shape = PillShape,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(PillShape)
                            .clickable { onToggleAutoScan() }
                            .testTag("auto_scan_toggle")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .alpha(if (config.autoScanEnabled) pulseAlpha else 0.5f)
                                    .clip(CircleShape)
                                    .background(if (config.autoScanEnabled) BullEmerald else TextMuted)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = if (config.autoScanEnabled) "BOT ${secondsUntilRefresh}s" else "PAUSED",
                                style = MonoCaption.copy(fontSize = 10.5.sp, fontWeight = FontWeight.Bold),
                                color = if (config.autoScanEnabled) BullEmerald else TextSecondary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(ButtonShape)
                            .clickable { onRefreshNow() }
                            .testTag("refresh_chart_button")
                    ) {
                        Surface(
                            color = TerminalSurfaceHigh,
                            border = BorderStroke(1.dp, TerminalBorder),
                            shape = ButtonShape,
                            modifier = Modifier.requiredSize(36.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = "Refresh live chart analysis",
                                    tint = TextPrimary,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                    }

                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(CircleShape)
                            .clickable { onOpenAccountSheet() }
                            .testTag("account_auth_button")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .requiredSize(36.dp)
                                .aspectRatio(1f)
                                .clip(CircleShape)
                                .background(TerminalSurfaceHigh)
                        ) {
                            Image(
                                painter = painterResource(
                                    id = if (authState.isSignedIn) {
                                        R.drawable.ic_profile_signed_in
                                    } else {
                                        R.drawable.ic_profile_guest
                                    }
                                ),
                                contentDescription = if (authState.isSignedIn) {
                                    "Cloud Account Signed In"
                                } else {
                                    "Sign in to Cloud"
                                },
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape)
                            )
                            Surface(
                                color = Color.Transparent,
                                border = BorderStroke(
                                    width = if (authState.isSignedIn) 1.5.dp else 1.dp,
                                    color = if (authState.isSignedIn) BullEmerald.copy(alpha = 0.75f) else TerminalBorder
                                ),
                                shape = CircleShape,
                                modifier = Modifier.fillMaxSize()
                            ) {}
                        }
                    }
                }
            }

            // Timeframe Selector Pills with guaranteed 48dp touch targets
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Timeframe.entries.forEach { tf ->
                    val active = tf == config.timeframe
                    Surface(
                        color = if (active) Color(0xFF262626) else TerminalSurface,
                        border = BorderStroke(1.dp, if (active) Color(0x33FFFFFF) else TerminalBorder),
                        shape = BadgeShape,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(BadgeShape)
                            .clickable { onSelectTimeframe(tf) }
                            .testTag("timeframe_chip_${tf.code}")
                    ) {
                        Text(
                            text = tf.label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = 12.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            color = if (active) TextPrimary else TextSecondary,
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            when (uiState) {
                is ChartUiState.Loading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        V2GlassCard {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(28.dp)
                            ) {
                                CircularProgressIndicator(color = TextPrimary, strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.height(16.dp))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    V2LiveDot(color = BullEmerald, active = true)
                                    Text(
                                        text = "Loading ${config.selectedSymbol} (${config.timeframe.label})",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                        color = TextPrimary
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Fetching perpetual candles & MTF engine analysis...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                            }
                        }
                    }
                }

                is ChartUiState.Error -> {
                    LazyColumn(
                        contentPadding = PaddingValues(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        if (matchingCloudSignal != null) {
                            item(key = "offline_canonical_cloud_signal", contentType = "canonical_cloud_signal") {
                                CanonicalCloudSignalCard(
                                    signal = matchingCloudSignal,
                                    isOfflineFallback = true
                                )
                            }
                        }
                        item(key = "feed_error_card", contentType = "feed_error") {
                            Surface(
                                color = TerminalSurface,
                                border = BorderStroke(1.dp, BearCrimson.copy(alpha = 0.5f)),
                                shape = CardShape,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.padding(20.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.WarningAmber,
                                        contentDescription = "Feed error",
                                        tint = BearCrimson,
                                        modifier = Modifier.size(36.dp)
                                    )
                                    Spacer(modifier = Modifier.height(10.dp))
                                    Text(
                                        text = "Market Feed Unavailable",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = TextPrimary
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = uiState.message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = TextSecondary
                                    )
                                    Spacer(modifier = Modifier.height(16.dp))
                                    Button(
                                        onClick = onRefreshNow,
                                        shape = ButtonShape,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = TextPrimary,
                                            contentColor = ObsidianBg
                                        ),
                                        modifier = Modifier
                                            .height(48.dp)
                                            .testTag("retry_chart_button")
                                    ) {
                                        Text("Retry Live Feed", fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    }
                }

                is ChartUiState.Success -> {
                    val analysis = uiState.analysis
                    val haEval = analysis.highAccuracy
                    val ewAnalysis = haEval?.elliottWave ?: analysis.elliottWave
                    var selectedCandleIndex by remember(analysis.symbol, analysis.timeframe) {
                        mutableStateOf<Int?>(null)
                    }
                    var chartZoomOverride by remember(visibleCandlesCount, analysis.symbol, analysis.timeframe) {
                        mutableStateOf<Int?>(null)
                    }
                    var chartPanOffset by remember(analysis.symbol, analysis.timeframe) {
                        mutableIntStateOf(0)
                    }
                    var selectedWaveCountId by rememberSaveable(
                        analysis.symbol,
                        analysis.timeframe,
                        ewAnalysis?.overlay?.activeCountId
                    ) {
                        mutableStateOf(ewAnalysis?.overlay?.activeCountId)
                    }
                    var chartWorkspaceTab by rememberSaveable { mutableIntStateOf(0) }

                    LazyColumn(
                        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 28.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        analysis.feedWarning?.let { warning ->
                            item(key = "feed_warning_banner", contentType = "feed_warning") {
                                Surface(
                                    color = BinanceGold.copy(alpha = 0.12f),
                                    border = BorderStroke(1.dp, BinanceGold.copy(alpha = 0.45f)),
                                    shape = TileShape,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.WarningAmber,
                                            contentDescription = "Spot fallback active",
                                            tint = BinanceGold,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = warning,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = BinanceGold
                                        )
                                    }
                                }
                            }
                        }

                        item(key = "ticker_hero", contentType = "ticker_hero") {
                            TickerHeroCard(analysis = analysis)
                        }

                        item(key = "interactive_chart", contentType = "candlestick_chart") {
                            InteractiveFuturesChart(
                                analysis = analysis,
                                config = config,
                                visibleCount = visibleCandlesCount,
                                selectedLocalIndex = selectedCandleIndex,
                                onSelectLocalIndex = { selectedCandleIndex = it },
                                onCycleZoom = onCycleZoom,
                                selectedWaveCountId = selectedWaveCountId,
                                onSelectWaveCount = { selectedWaveCountId = it },
                                onToggleElliottWave = onToggleElliottWave,
                                onToggleEma = onToggleEma,
                                onToggleBollinger = onToggleBollinger,
                                onToggleSupportResistance = onToggleSupportResistance,
                                onToggleTradePlan = onToggleTradePlan,
                                onToggleVolume = onToggleVolume,
                                externalZoomCount = chartZoomOverride,
                                onExternalZoomCountChange = { chartZoomOverride = it },
                                externalPanOffset = chartPanOffset,
                                onExternalPanOffsetChange = { chartPanOffset = it }
                            )
                        }

                        item(key = "oscillator_pane", contentType = "oscillator_card") {
                            OscillatorCard(
                                analysis = analysis,
                                visibleCount = chartZoomOverride ?: visibleCandlesCount,
                                oscillatorType = oscillatorType,
                                selectedLocalIndex = selectedCandleIndex,
                                onSelectOscillator = onSelectOscillator,
                                panOffsetFromRight = chartPanOffset
                            )
                        }

                        item(key = "workspace_tab_bar", contentType = "workspace_tabs") {
                            V2SegmentedControl(
                                options = listOf("Plan & AI", "Wave", "Gates", "All"),
                                selectedIndex = chartWorkspaceTab,
                                onSelect = { chartWorkspaceTab = it },
                                activeColor = BinanceGold,
                                testTagPrefix = "chart_workspace_tab"
                            )
                        }

                        val localWaveAiInsight = (geminiAiState as? GeminiAiUiState.Success)
                            ?.briefing
                            ?.takeIf {
                                it.symbol.equals(analysis.symbol, ignoreCase = true) &&
                                    it.timeframe == analysis.timeframe
                            }
                            ?.elliottInsight

                        val showPlanAi = chartWorkspaceTab == 0 || chartWorkspaceTab == 3
                        val showWaveHist = chartWorkspaceTab == 1 || chartWorkspaceTab == 3
                        val showGatesTech = chartWorkspaceTab == 2 || chartWorkspaceTab == 3

                        if (showPlanAi) {
                            val activeChartTrade = chartTradeLifecycleState.tradeForSymbol(analysis.symbol)
                            if (activeChartTrade != null) {
                                item(
                                    key = "live_trade_companion_inplace_${activeChartTrade.symbol}",
                                    contentType = "live_trade_companion"
                                ) {
                                    ChartLiveTradeCompanionCard(
                                        trade = activeChartTrade,
                                        isSyncing = isChartTradeSyncing,
                                        archivedCount = chartTradeLifecycleState.archivedTrades.count {
                                            it.symbol.equals(analysis.symbol, ignoreCase = true)
                                        },
                                        onRefreshSync = onRefreshActiveChartTrade,
                                        onRequestExit = onRequestExitChartTrade,
                                        onCloseRemainingAuthorized = onCloseResidualChartTrade,
                                        onKeepMonitoring = onKeepMonitoringChartTrade,
                                        onRetrySync = onRefreshActiveChartTrade,
                                        onDismissUnverifiedDraft = onDismissChartTradeSyncError
                                    )
                                }
                            } else {
                                if (matchingCloudSignal != null) {
                                    item(key = "canonical_cloud_signal", contentType = "canonical_cloud_signal") {
                                        CanonicalCloudSignalCard(
                                            signal = matchingCloudSignal,
                                            isOfflineFallback = false
                                        )
                                    }
                                }

                                if (haEval != null) {
                                    item(key = "high_acc_verdict", contentType = "ha_verdict") {
                                        HighAccuracyVerdictCard(
                                            eval = haEval,
                                            config = config,
                                            onRunBacktest = onRunBacktest,
                                            onTrackTrade = {
                                                val draft = buildManualDraftFromHighAccuracy(
                                                    eval = haEval,
                                                    analysis = analysis,
                                                    config = config,
                                                    matchedSignalId = matchingCloudSignal?.signalId
                                                )
                                                if (draft != null) onEnterTradeFromSignal(draft)
                                            }
                                        )
                                    }
                                } else {
                                    item(key = "bot_verdict", contentType = "std_verdict") {
                                        BotVerdictCard(
                                            analysis = analysis,
                                            config = config,
                                            onTrackTrade = {
                                                val draft = buildManualDraftFromStandard(
                                                    analysis = analysis,
                                                    config = config,
                                                    matchedSignalId = matchingCloudSignal?.signalId
                                                )
                                                if (draft != null) onEnterTradeFromSignal(draft)
                                            }
                                        )
                                    }
                                }
                            }

                            item(key = "live_gemini_ai_analyst", contentType = "live_gemini_ai") {
                                LiveGeminiAiAnalystCard(
                                    aiState = geminiAiState,
                                    symbol = analysis.symbol,
                                    timeframe = analysis.timeframe,
                                    onAnalyzeClick = onRunGeminiAi
                                )
                            }
                        }

                        if (showWaveHist) {
                            item(key = "elliott_wave_card", contentType = "elliott_wave_intelligence") {
                                ElliottWaveIntelligenceCard(
                                    analysis = ewAnalysis,
                                    selectedCountId = selectedWaveCountId,
                                    onSelectCount = { selectedWaveCountId = it },
                                    cloudWaveSummary = matchingCloudSignal?.elliottWaveSummary,
                                    cloudAiInsight = matchingCloudSignal?.elliottAiInsight,
                                    localAiInsight = localWaveAiInsight
                                )
                            }

                            val histRep = analysis.historicalIntelligence
                            if (histRep != null) {
                                item(key = "historical_intelligence_card", contentType = "historical_intelligence") {
                                    HistoricalIntelligenceCard(
                                        report = histRep,
                                        evidenceImpact = haEval?.historicalEvidenceImpact ?: histRep.evidenceImpact
                                    )
                                }
                            } else if (chartWorkspaceTab == 1) {
                                item(key = "historical_empty", contentType = "empty_state") {
                                    V2EmptyState(
                                        icon = Icons.Default.AutoGraph,
                                        title = "Historical Analogues Pending",
                                        subtitle = "Pull down or switch to 15m/1h/4h to compute historical regime performance for ${analysis.symbol}.",
                                        accentColor = InfoCyan
                                    )
                                }
                            }
                        }

                        if (showGatesTech) {
                            if (haEval != null) {
                                item(key = "high_acc_checklist", contentType = "ha_checklist") {
                                    HighAccuracyChecklistCard(eval = haEval)
                                }

                                haEval.explainableReport?.let { rep ->
                                    item(key = "explainable_analysis_report", contentType = "explainable_report") {
                                        ExplainableAnalysisCard(report = rep)
                                    }
                                }
                            }

                            item(key = "technical_breakdown", contentType = "technical_breakdown") {
                                TechnicalBreakdownAccordion(
                                    analysis = analysis,
                                    ha = haEval,
                                    initiallyExpanded = chartWorkspaceTab == 2
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showPairPicker) {
        PairPickerSheet(
            title = "Select Binance Perpetual Pair",
            availableContracts = allPerpContracts,
            selectedOrWatchlistPairs = setOf(config.selectedSymbol),
            isAddMode = false,
            onSelectPair = { onSelectSymbol(it) },
            onDismiss = { showPairPicker = false }
        )
    }

    BacktestResultSheet(
        state = backtestState,
        onDismiss = onDismissBacktest
    )
}

@Composable
private fun TickerHeroCard(analysis: ChartAnalysis) {
    val ticker = analysis.ticker
    val isUp = ticker.priceChangePercent24h >= 0.0
    val changeColor = if (isUp) BullEmerald else BearCrimson
    val rangeSpan = (ticker.high24h - ticker.low24h).takeIf { it > 0.0 } ?: 1.0
    val rangeProgress = ((ticker.lastPrice - ticker.low24h) / rangeSpan).toFloat().coerceIn(0f, 1f)

    V2GlassCard(
        accentColor = changeColor,
        borderColor = TerminalHighlightBorder
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = formatPrice(ticker.lastPrice),
                        style = MonoPriceLarge.copy(fontSize = 30.sp, fontWeight = FontWeight.ExtraBold),
                        color = TextPrimary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            color = changeColor.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, changeColor.copy(alpha = 0.38f)),
                            shape = BadgeShape
                        ) {
                            Text(
                                text = "${if (isUp) "▲ +" else "▼ "}${String.format(Locale.US, "%.2f", ticker.priceChangePercent24h)}%",
                                style = MonoMetric.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold),
                                color = changeColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                        Text(
                            text = ticker.feedSource.displayLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    val ha = analysis.highAccuracy
                    if (ha != null) {
                        val (haFg, haBg) = outcomeColors(ha.finalOutcome)
                        V2Badge(
                            text = ha.finalOutcome.shortLabel,
                            fgColor = haFg,
                            bgColor = haBg,
                            borderColor = haFg.copy(alpha = 0.42f)
                        )
                        HighAccuracyModeBadge()
                    } else {
                        SignalBadge(direction = analysis.direction, filled = true)
                    }
                }
            }

            if (ticker.high24h > ticker.low24h) {
                Spacer(modifier = Modifier.height(12.dp))
                V2RangeBar(
                    lowLabel = "L ${formatPrice(ticker.low24h)}",
                    highLabel = "H ${formatPrice(ticker.high24h)}",
                    progress = rangeProgress,
                    accentColor = changeColor
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            val fourthLabel = if (ticker.fundingRate != null) "Funding" else "Regime"
            val fourthValue = if (ticker.fundingRate != null) {
                "${String.format(Locale.US, "%.4f", ticker.fundingRate * 100)}%"
            } else {
                analysis.marketRegime.substringBefore(" ")
            }
            val fourthColor = if (ticker.fundingRate != null) {
                if (ticker.fundingRate >= 0) OrangeEma else InfoCyan
            } else {
                TextPrimary
            }

            V2StatGrid(
                items = listOf(
                    Triple("24h High", formatPrice(ticker.high24h), TextPrimary),
                    Triple("24h Low", formatPrice(ticker.low24h), TextPrimary),
                    Triple("24h Volume", formatCompactUsd(ticker.quoteVolume24h), TextPrimary),
                    Triple(fourthLabel, fourthValue, fourthColor)
                )
            )
        }
    }
}

@Composable
private fun BotVerdictCard(
    analysis: ChartAnalysis,
    config: BotConfig,
    onTrackTrade: (() -> Unit)? = null
) {
    val plan = analysis.tradePlan
    val (accent, _) = signalColors(analysis.direction)
    var showRiskDetails by rememberSaveable(analysis.symbol, analysis.timeframe) { mutableStateOf(false) }

    V2GlassCard(
        accentColor = if (analysis.direction != SignalDirection.NEUTRAL) accent else null,
        borderColor = if (analysis.direction != SignalDirection.NEUTRAL) accent.copy(alpha = 0.45f) else TerminalBorder
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Bolt,
                        contentDescription = "Auto Bot Trade Plan",
                        tint = BinanceGold,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Auto Bot Trade Plan",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary
                    )
                }
                Text(
                    text = "${analysis.confidencePct}%",
                    style = MonoMetric.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold),
                    color = BinanceGold
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Text(
                    text = "Confidence score • ${analysis.marketRegime}",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 10.dp)
                )
                Text(
                    text = "Confluence ${if (analysis.confluenceScore >= 0) "+${analysis.confluenceScore}" else "${analysis.confluenceScore}"}",
                    style = MonoCaption,
                    color = TextSecondary,
                    maxLines = 1,
                    softWrap = false
                )
            }

            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = analysis.calibratedWinProbabilityPct?.let {
                    "Estimated Win Prob: $it% (n=${analysis.calibrationSampleCount})"
                } ?: analysis.calibrationStatus,
                style = MonoCaption,
                color = if (analysis.calibratedWinProbabilityPct != null) BullEmerald else TextSecondary
            )

            Spacer(modifier = Modifier.height(7.dp))
            ConfluenceMeter(
                score = analysis.confluenceScore,
                confidencePct = analysis.confidencePct,
                direction = analysis.direction,
                showHeader = false
            )

            Spacer(modifier = Modifier.height(12.dp))
            if (plan != null && analysis.direction != SignalDirection.NEUTRAL) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    V2RecessedTile(
                        label = "ENTRY ZONE",
                        value = formatPrice(plan.entryPrice),
                        valueColor = TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    V2RecessedTile(
                        label = "STOP LOSS",
                        value = formatPrice(plan.stopLoss),
                        valueColor = BearCrimson,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    V2RecessedTile(
                        label = "TAKE PROFIT 1",
                        value = formatPrice(plan.takeProfit1),
                        valueColor = BullEmerald,
                        modifier = Modifier.weight(1f)
                    )
                    V2RecessedTile(
                        label = "TAKE PROFIT 2",
                        value = formatPrice(plan.takeProfit2),
                        valueColor = BullEmerald,
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    color = DeepNavyCanvas,
                    border = BorderStroke(1.dp, TerminalBorder.copy(alpha = 0.7f)),
                    shape = TileShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(TileShape)
                        .clickable { showRiskDetails = !showRiskDetails }
                ) {
                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.Shield,
                                    contentDescription = "Position Sizing",
                                    tint = TextSecondary,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "TP3 ${formatPrice(plan.takeProfit3)} • Net ${String.format(Locale.US, "%.2f", plan.riskRewardRatio)}R • ${formatCompactUsd(plan.suggestedPositionNotionalUsd)} (${config.leverage}x)",
                                    style = MonoCaption,
                                    color = TextSecondary
                                )
                            }
                            Icon(
                                imageVector = if (showRiskDetails) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = "Toggle risk sizing details",
                                tint = TextSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        AnimatedVisibility(visible = showRiskDetails) {
                            Column(modifier = Modifier.padding(top = 6.dp)) {
                                HorizontalDivider(color = TerminalBorder.copy(alpha = 0.5f))
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "Risk ${config.riskPerTradePct}% of $${config.accountEquityUsd.toInt()} • Margin ${formatCompactUsd(plan.requiredMarginUsd)} • Est. Liq ~${String.format(Locale.US, "%.1f", plan.estLiquidationDistancePct)}% away",
                                    style = MonoCaption,
                                    color = InfoCyan
                                )
                            }
                        }
                    }
                }

                if (onTrackTrade != null) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = onTrackTrade,
                        shape = ButtonShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = TextPrimary,
                            contentColor = ObsidianBg
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("enter_trade_std_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.TrackChanges,
                            contentDescription = "Enter Trade",
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(modifier = Modifier.width(7.dp))
                        Text("ENTER TRADE", fontWeight = FontWeight.ExtraBold)
                    }
                }
            } else {
                Surface(
                    color = TerminalSurfaceHigh,
                    border = BorderStroke(1.dp, BinanceGold.copy(alpha = 0.35f)),
                    shape = TileShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = if (analysis.ticker.feedSource == MarketFeedSource.BINANCE_VISION_MIRROR) {
                                "NO TRADE — Futures Signals Disabled on Spot Fallback"
                            } else {
                                "NO TRADE — Neutral Setup"
                            },
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = BinanceGold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = analysis.feedWarning
                                ?: "Signal direction is neutral on the latest closed candle. Waiting for clear trend/momentum alignment before generating entry or SL/TP levels.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TechnicalBreakdownAccordion(
    analysis: ChartAnalysis,
    ha: HighAccuracyEvaluation?,
    initiallyExpanded: Boolean = false
) {
    var expanded by rememberSaveable(analysis.symbol, analysis.timeframe, initiallyExpanded) {
        mutableStateOf(initiallyExpanded)
    }

    V2GlassCard(borderColor = TerminalBorder) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .clip(TileShape)
                    .clickable { expanded = !expanded },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(
                        imageVector = Icons.Default.AutoGraph,
                        contentDescription = null,
                        tint = BinanceGold,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "Bot Technical Breakdown",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary
                        )
                        Text(
                            text = "${analysis.factors.size} live indicators • RSI ${String.format(Locale.US, "%.1f", analysis.latestRsi)} • Vol ${String.format(Locale.US, "%.2f", ha?.volumeRatio ?: analysis.volumeRatio)}x",
                            style = MonoCaption,
                            color = TextSecondary
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    V2Badge(
                        text = "${analysis.factors.size} SIGNALS",
                        fgColor = TextSecondary,
                        bgColor = TerminalSurfaceHigh,
                        borderColor = TerminalBorder
                    )
                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (expanded) "Collapse signals" else "Expand signals",
                        tint = TextSecondary
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    V2StatGrid(
                        items = listOf(
                            Triple(
                                "RSI (14)",
                                String.format(Locale.US, "%.1f", analysis.latestRsi),
                                when {
                                    analysis.latestRsi >= 70 -> BearCrimson
                                    analysis.latestRsi <= 30 -> BullEmerald
                                    else -> TextPrimary
                                }
                            ),
                            Triple(
                                if (ha != null) "ADX (14)" else "ATR (14)",
                                if (ha != null) String.format(Locale.US, "%.1f", ha.adx14) else formatPrice(analysis.latestAtr),
                                if (ha != null && ha.adx14 >= 20.0) BullEmerald else BinanceGold
                            ),
                            Triple(
                                "Vol Ratio",
                                "${String.format(Locale.US, "%.2f", ha?.volumeRatio ?: analysis.volumeRatio)}x",
                                if ((ha?.volumeRatio ?: analysis.volumeRatio) >= 1.5) BullEmerald else TextPrimary
                            ),
                            Triple(
                                "BB Width",
                                "${String.format(Locale.US, "%.2f", ha?.bbWidthPct ?: analysis.bbWidthPct)}%",
                                InfoCyan
                            )
                        )
                    )

                    HorizontalDivider(color = TerminalBorder.copy(alpha = 0.5f))

                    analysis.factors.forEachIndexed { idx, factor ->
                        FactorRowItem(factor = factor)
                        if (idx < analysis.factors.lastIndex) {
                            HorizontalDivider(color = TerminalBorder.copy(alpha = 0.4f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FactorRowItem(factor: AnalysisFactor) {
    val accent = when (factor.isBullish) {
        true -> BullEmerald
        false -> BearCrimson
        null -> BinanceGold
    }
    val icon = when (factor.isBullish) {
        true -> Icons.Default.TrendingUp
        false -> Icons.Default.TrendingDown
        null -> Icons.Default.ShowChart
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top
    ) {
        Surface(
            color = accent.copy(alpha = 0.14f),
            shape = BadgeShape,
            modifier = Modifier.size(30.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = factor.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                if (factor.impactScore != 0) {
                    Text(
                        text = if (factor.impactScore > 0) "+${factor.impactScore} pts" else "${factor.impactScore} pts",
                        style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                        color = accent
                    )
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = factor.detail,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
        }
    }
}

@Composable
private fun CanonicalCloudSignalCard(
    signal: CloudTradingSignalDto,
    isOfflineFallback: Boolean
) {
    val statusLabel = signal.resolvedLifecycleLabel()
    val isLong = signal.direction.contains("LONG", ignoreCase = true)
    val dirColor = if (isLong) BullEmerald else BearCrimson
    val statusColor = when (statusLabel) {
        "ACTIVE", "TP1 HIT", "TP2 HIT", "TP3 HIT" -> BullEmerald
        "STOPPED", "INVALIDATED", "CANCELLED" -> BearCrimson
        else -> BinanceGold
    }
    val borderColor = when (statusLabel) {
        "ACTIVE", "TP1 HIT", "TP2 HIT", "TP3 HIT" -> InfoCyan.copy(alpha = 0.45f)
        "STOPPED", "INVALIDATED", "CANCELLED" -> BearCrimson.copy(alpha = 0.45f)
        else -> BinanceGold.copy(alpha = 0.45f)
    }

    V2GlassCard(
        accentColor = statusColor,
        borderColor = borderColor,
        modifier = Modifier.testTag("canonical_cloud_signal_card")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    CoinLogo(symbol = signal.symbol, size = 24.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Canonical Cloud Signal",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val metaLine = buildString {
                            append(signal.symbol)
                            append(" • ")
                            append(signal.entryTimeframe)
                            append(" • ")
                            append(signal.engineVersion ?: "v2-parity")
                            if (isOfflineFallback) append(" • Offline Snapshot")
                        }
                        Text(
                            text = metaLine,
                            style = MonoCaption.copy(fontSize = 11.sp),
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    V2Badge(
                        text = if (isLong) "LONG" else "SHORT",
                        fgColor = dirColor,
                        bgColor = dirColor.copy(alpha = 0.14f),
                        borderColor = dirColor.copy(alpha = 0.45f)
                    )
                    V2Badge(
                        text = statusLabel,
                        fgColor = statusColor,
                        bgColor = statusColor.copy(alpha = 0.14f),
                        borderColor = statusColor.copy(alpha = 0.45f)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                com.example.ui.components.InstitutionalAiStatusBadge(signal = signal)
                signal.institutionalAiSummary?.entryTiming?.takeIf { it.isNotBlank() }?.let { timing ->
                    V2Badge(
                        text = timing,
                        fgColor = InfoCyan,
                        bgColor = TerminalSurfaceHigh,
                        borderColor = TerminalBorder
                    )
                }
                signal.institutionalAiSummary?.trendMaturity?.takeIf { it.isNotBlank() }?.let { maturity ->
                    V2Badge(
                        text = maturity,
                        fgColor = TextSecondary,
                        bgColor = TerminalSurfaceHigh,
                        borderColor = TerminalBorder
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                V2RecessedTile(
                    label = "CANONICAL ENTRY",
                    value = formatPrice(signal.entryPrice),
                    valueColor = TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                V2RecessedTile(
                    label = "STOP LOSS",
                    value = formatPrice(signal.stopLoss),
                    valueColor = BearCrimson,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                V2RecessedTile(
                    label = "TP1",
                    value = formatPrice(signal.tp1),
                    valueColor = BullEmerald,
                    modifier = Modifier.weight(1f)
                )
                V2RecessedTile(
                    label = "TP2",
                    value = formatPrice(signal.tp2),
                    valueColor = BullEmerald,
                    modifier = Modifier.weight(1f)
                )
                V2RecessedTile(
                    label = "TP3",
                    value = formatPrice(signal.tp3),
                    valueColor = InfoCyan,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            V2StatGrid(
                items = listOf(
                    Triple(
                        "Entry Zone",
                        if (signal.entryZoneLow != null && signal.entryZoneHigh != null) {
                            "${formatPrice(signal.entryZoneLow)} – ${formatPrice(signal.entryZoneHigh)}"
                        } else {
                            formatPrice(signal.entryPrice)
                        },
                        TextPrimary
                    ),
                    Triple(
                        "Confidence",
                        "${signal.confidenceScore}/100 (${signal.signalQuality})",
                        BinanceGold
                    ),
                    Triple(
                        "Net R:R",
                        buildString {
                            val r1 = signal.netRrTp1?.let { String.format(Locale.US, "%.2f", it) } ?: "—"
                            val r2 = signal.netRrTp2?.let { String.format(Locale.US, "%.2f", it) } ?: "—"
                            append("TP1 ${r1}R · TP2 ${r2}R")
                        },
                        InfoCyan
                    ),
                    Triple(
                        "Regime",
                        signal.regime ?: "MTF Parity",
                        TextSecondary
                    )
                )
            )

            Spacer(modifier = Modifier.height(10.dp))
            com.example.ui.components.InstitutionalAiReviewPanel(
                signal = signal,
                initiallyExpanded = false
            )

            signal.signalReason?.takeIf { it.isNotBlank() }?.let { reason ->
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Reason: $reason",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextPrimary
                )
            }
            signal.invalidationCondition?.takeIf { it.isNotBlank() }?.let { invalidation ->
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Invalidation: $invalidation",
                    style = MaterialTheme.typography.bodySmall,
                    color = BearCrimson
                )
            }
            signal.scoreSummary?.takeIf { it.isNotBlank() }?.let { summary ->
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = summary,
                    style = MonoCaption.copy(fontSize = 11.sp),
                    color = TextSecondary
                )
            }

            signal.timeframeSummary?.let { tfSummary ->
                if (!tfSummary.summary.isNullOrBlank() || !tfSummary.snapshots.isNullOrEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    HorizontalDivider(color = TerminalBorder.copy(alpha = 0.5f))
                    Spacer(modifier = Modifier.height(6.dp))
                    tfSummary.summary?.takeIf { it.isNotBlank() }?.let { summaryText ->
                        Text(
                            text = summaryText,
                            style = MonoCaption.copy(fontSize = 11.sp),
                            color = InfoCyan
                        )
                    }
                    tfSummary.snapshots?.takeIf { it.isNotEmpty() }?.let { snapshots ->
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf("1d", "4h", "1h", "15m").forEach { tfKey ->
                                val snap = snapshots[tfKey] ?: return@forEach
                                val bias = snap.trendBias ?: "NEUTRAL"
                                val biasColor = when {
                                    bias.contains("BULL", ignoreCase = true) -> BullEmerald
                                    bias.contains("BEAR", ignoreCase = true) -> BearCrimson
                                    else -> TextSecondary
                                }
                                V2Badge(
                                    text = "$tfKey: $bias${snap.rsi14?.let { " · RSI ${String.format(Locale.US, "%.0f", it)}" } ?: ""}",
                                    fgColor = biasColor,
                                    bgColor = TerminalSurfaceHigh,
                                    borderColor = biasColor.copy(alpha = 0.35f)
                                )
                            }
                        }
                    }
                }
            }

            if (signal.candleConfirmationTimeMs > 0L || signal.expiresAtMs > 0L) {
                Spacer(modifier = Modifier.height(8.dp))
                val timestamps = buildString {
                    if (signal.candleConfirmationTimeMs > 0L) {
                        append("Confirmed ${formatClockTime(signal.candleConfirmationTimeMs)}")
                    }
                    if (signal.expiresAtMs > 0L) {
                        if (isNotEmpty()) append(" • ")
                        append(if (statusLabel == "EXPIRED") "Expired ${formatClockTime(signal.expiresAtMs)}" else "Valid until ${formatClockTime(signal.expiresAtMs)}")
                    }
                }
                Text(
                    text = timestamps,
                    style = MonoCaption.copy(fontSize = 10.5.sp),
                    color = TextMuted
                )
            }
        }
    }
}

private fun buildManualDraftFromHighAccuracy(
    eval: HighAccuracyEvaluation,
    analysis: ChartAnalysis,
    config: BotConfig,
    matchedSignalId: String?
): ManualPositionDraft? {
    val side = when (eval.decision) {
        HighAccuracyDecision.CONFIRMED_LONG -> ProfitPositionSide.LONG
        HighAccuracyDecision.CONFIRMED_SHORT -> ProfitPositionSide.SHORT
        HighAccuracyDecision.NO_TRADE -> when (analysis.direction) {
            SignalDirection.LONG, SignalDirection.STRONG_LONG -> ProfitPositionSide.LONG
            SignalDirection.SHORT, SignalDirection.STRONG_SHORT -> ProfitPositionSide.SHORT
            SignalDirection.NEUTRAL -> return null
        }
    }
    val netPlan = eval.netTradePlan
    val entry = analysis.ticker.lastPrice.takeIf { it.isFinite() && it > 0.0 }
        ?: netPlan?.entryPrice?.takeIf { it.isFinite() && it > 0.0 }
        ?: return null
    val sl = netPlan?.stopLoss?.takeIf { it.isFinite() && it > 0.0 }
    val riskDist = sl?.let { kotlin.math.abs(entry - it) }?.takeIf { it > 0.0 } ?: (entry * 0.015)
    val riskUsd = (config.accountEquityUsd * (config.riskPerTradePct / 100.0)).coerceAtLeast(5.0)
    val qty = (riskUsd / riskDist).takeIf { it.isFinite() && it > 0.0 } ?: 0.01
    return ManualPositionDraft(
        symbol = eval.symbol,
        side = side,
        entryPrice = entry,
        quantity = String.format(Locale.US, "%.4f", qty).toDoubleOrNull() ?: qty,
        leverage = config.leverage.toDouble().coerceIn(1.0, 125.0),
        stopLoss = sl,
        takeProfit = netPlan?.takeProfit1?.takeIf { it.isFinite() && it > 0.0 },
        originKind = PositionOriginKind.FUTUREPLUS_SIGNAL,
        matchedSignalId = matchedSignalId ?: "${eval.symbol}_${eval.entryTimeframe.code}_${eval.candleConfirmationTimeMillis}",
        timeframeCode = eval.entryTimeframe.code
    )
}

private fun buildManualDraftFromStandard(
    analysis: ChartAnalysis,
    config: BotConfig,
    matchedSignalId: String?
): ManualPositionDraft? {
    val plan = analysis.tradePlan ?: return null
    val side = when (analysis.direction) {
        SignalDirection.LONG, SignalDirection.STRONG_LONG -> ProfitPositionSide.LONG
        SignalDirection.SHORT, SignalDirection.STRONG_SHORT -> ProfitPositionSide.SHORT
        SignalDirection.NEUTRAL -> return null
    }
    val entry = analysis.ticker.lastPrice.takeIf { it.isFinite() && it > 0.0 }
        ?: plan.entryPrice.takeIf { it.isFinite() && it > 0.0 }
        ?: return null
    val sl = plan.stopLoss.takeIf { it.isFinite() && it > 0.0 }
    val riskDist = sl?.let { kotlin.math.abs(entry - it) }?.takeIf { it > 0.0 } ?: (entry * 0.015)
    val riskUsd = (config.accountEquityUsd * (config.riskPerTradePct / 100.0)).coerceAtLeast(5.0)
    val qty = (riskUsd / riskDist).takeIf { it.isFinite() && it > 0.0 } ?: 0.01
    return ManualPositionDraft(
        symbol = analysis.symbol,
        side = side,
        entryPrice = entry,
        quantity = String.format(Locale.US, "%.4f", qty).toDoubleOrNull() ?: qty,
        leverage = config.leverage.toDouble().coerceIn(1.0, 125.0),
        stopLoss = sl,
        takeProfit = plan.takeProfit1.takeIf { it.isFinite() && it > 0.0 },
        originKind = PositionOriginKind.FUTUREPLUS_SIGNAL,
        matchedSignalId = matchedSignalId,
        timeframeCode = analysis.timeframe.code
    )
}


