package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.model.AnalysisMode
import com.example.model.BotConfig
import com.example.model.ChartAnalysis
import com.example.model.CloudScannerCycleDto
import com.example.model.CloudScannerHealthSummaryDto
import com.example.model.CloudScannerSymbolDto
import com.example.model.CloudTradingSignalDto
import com.example.model.FinalSignalOutcome
import com.example.model.HighAccuracyDecision
import com.example.model.MarketFeedSource
import com.example.model.PerpContractInfo
import com.example.model.ScannerFilter
import com.example.model.ScannerSort
import com.example.model.ScannerUniverse
import com.example.model.SignalDirection
import com.example.ui.ScannerUiState
import com.example.ui.components.CoinLogo
import com.example.ui.components.PairPickerSheet
import com.example.ui.components.SignalBadge
import com.example.ui.components.V2Badge
import com.example.ui.components.V2EmptyState
import com.example.ui.components.V2LiveDot
import com.example.ui.components.V2SegmentedControl
import com.example.ui.components.decisionColors
import com.example.ui.components.formatClockTime
import com.example.ui.components.formatPrice
import com.example.ui.components.outcomeColors
import com.example.ui.components.signalColors
import com.example.ui.components.splitPerpSymbol
import com.example.ui.theme.BadgeShape
import com.example.ui.theme.BearCrimson
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BullEmerald
import com.example.ui.theme.ButtonShape
import com.example.ui.theme.CardShape
import com.example.ui.theme.DeepNavyCanvas
import com.example.ui.theme.InfoCyan
import com.example.ui.theme.MonoCaption
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.PillShape
import com.example.ui.theme.SegControlShape
import com.example.ui.theme.SegItemShape
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalHighlightBorder
import com.example.ui.theme.TerminalSurface
import com.example.ui.theme.TerminalSurfaceHigh
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TileShape
import java.util.Locale

@Composable
fun ScannerScreen(
    scannerState: ScannerUiState,
    config: BotConfig,
    allPerpContracts: List<PerpContractInfo>,
    onScanNow: () -> Unit,
    onStopScan: () -> Unit,
    onSelectUniverse: (ScannerUniverse) -> Unit,
    onSelectFilter: (ScannerFilter) -> Unit,
    onSelectSort: (ScannerSort) -> Unit,
    onOpenChart: (String) -> Unit,
    onAddPair: (String) -> Unit,
    onAddAllPerps: () -> Unit,
    onRemovePair: (String) -> Unit,
    latestCloudCycle: CloudScannerCycleDto? = null,
    cloudSymbols: List<CloudScannerSymbolDto> = emptyList(),
    cloudSignals: List<CloudTradingSignalDto> = emptyList(),
    cloudHealthSummary: CloudScannerHealthSummaryDto? = null,
    isCloudScannerLoading: Boolean = false,
    cloudScannerError: String? = null,
    onRefreshCloudScanner: () -> Unit = {},
    activeEngineId: String = "ATLAS",
    modifier: Modifier = Modifier
) {
    var showAddPairSheet by remember { mutableStateOf(false) }
    var scannerViewTab by rememberSaveable { mutableIntStateOf(0) }

    // 60 FPS Optimization: memoize sorted/filtered list rather than sorting inside composition
    val displayed = remember(scannerState.results, scannerState.filter, scannerState.sort) {
        scannerState.filteredResults
    }

    val cloudStatusText = cloudHealthSummary?.healthStatus?.uppercase(Locale.US)?.takeIf { it.isNotBlank() }
        ?: latestCloudCycle?.status?.uppercase(Locale.US)
        ?: if (isCloudScannerLoading) "SYNCING" else "READY"
    val cloudStatusColor = when (cloudStatusText) {
        "HEALTHY", "COMPLETED", "OK" -> BullEmerald
        "RUNNING", "PROCESSING", "SYNCING" -> BinanceGold
        "FAILED", "OFFLINE" -> BearCrimson
        else -> InfoCyan
    }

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
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = "Perp Market Scanner",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
                        color = TextPrimary
                    )
                    val statusText = when {
                        scannerState.isScanning ->
                            "Analyzing ${scannerState.progressDone} / ${scannerState.progressTotal} perps • ${config.timeframe.label}"
                        scannerState.lastScanMillis != null ->
                            "Analyzed ${scannerState.results.size} perps • ${config.timeframe.label}"
                        else -> "${allPerpContracts.size} Binance perps • ${config.timeframe.label}"
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val usingSpotFallback = scannerState.results.any {
                        it.ticker.feedSource == MarketFeedSource.BINANCE_VISION_MIRROR
                    }
                    V2Badge(
                        text = when {
                            usingSpotFallback -> "SPOT"
                            config.analysisMode == AnalysisMode.HIGH_ACCURACY -> "PERPS • HA"
                            else -> "PERPS"
                        },
                        fgColor = if (usingSpotFallback) BinanceGold else TextSecondary,
                        bgColor = if (usingSpotFallback) BinanceGold.copy(alpha = 0.14f) else TerminalSurfaceHigh,
                        borderColor = if (usingSpotFallback) BinanceGold.copy(alpha = 0.45f) else TerminalBorder
                    )
                    Surface(
                        color = TerminalSurfaceHigh,
                        border = BorderStroke(1.dp, TerminalHighlightBorder),
                        shape = PillShape,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(PillShape)
                            .clickable { showAddPairSheet = true }
                            .testTag("add_pair_button")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = "Browse or add Binance perps",
                                tint = BinanceGold,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                text = "Perps",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.ExtraBold),
                                color = TextPrimary
                            )
                        }
                    }
                }
            }

            // Live 24/7 Cloud Pulse Banner (1-tap jump to Cloud Radar)
            Surface(
                color = TerminalSurface,
                border = BorderStroke(1.dp, cloudStatusColor.copy(alpha = 0.45f)),
                shape = TileShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp)
                    .minimumInteractiveComponentSize()
                    .clip(TileShape)
                    .clickable { scannerViewTab = 1 }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            androidx.compose.ui.graphics.Brush.horizontalGradient(
                                listOf(
                                    cloudStatusColor.copy(alpha = 0.08f),
                                    Color.Transparent
                                )
                            )
                        )
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        V2LiveDot(color = cloudStatusColor, active = cloudStatusText != "FAILED" && cloudStatusText != "OFFLINE")
                        val cloudDone = cloudHealthSummary?.completedSymbols ?: latestCloudCycle?.completedSymbols ?: 0
                        val cloudTotal = cloudHealthSummary?.totalSymbols ?: latestCloudCycle?.totalSymbols ?: cloudSymbols.size
                        val isOrionMode = activeEngineId.equals("ORION", ignoreCase = true)
                        val isTritonMode = activeEngineId.equals("TRITON", ignoreCase = true)
                        val cycleRanOrion = latestCloudCycle?.activeEngines?.any { it.equals("ORION", ignoreCase = true) } == true ||
                            latestCloudCycle?.engineVersion?.contains("orion", ignoreCase = true) == true
                        val cycleRanTriton = latestCloudCycle?.activeEngines?.any { it.equals("TRITON", ignoreCase = true) } == true ||
                            latestCloudCycle?.engineVersion?.contains("triton", ignoreCase = true) == true
                        val cycleEngineLabel = when {
                            isOrionMode && latestCloudCycle != null && !cycleRanOrion -> "ORION PENDING"
                            isOrionMode -> "ORION Cloud"
                            isTritonMode && latestCloudCycle != null && !cycleRanTriton -> "TRITON PENDING"
                            isTritonMode -> "TRITON Cloud"
                            else -> "Cloud 15m Engine"
                        }
                        Text(
                            text = "$cycleEngineLabel: $cloudStatusText • $cloudDone/$cloudTotal pairs",
                            style = MonoCaption.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    V2Badge(
                        text = "${cloudSignals.size} SIGNALS",
                        fgColor = if (cloudSignals.isNotEmpty()) BullEmerald else InfoCyan,
                        shape = PillShape
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Primary Mode Switcher: Device Live Scan vs 24/7 Cloud Radar
            V2SegmentedControl(
                options = listOf(
                    "Device Scan (${displayed.size})",
                    "Cloud Radar (${cloudSignals.size})"
                ),
                selectedIndex = scannerViewTab,
                onSelect = { scannerViewTab = it },
                activeColor = BinanceGold,
                testTagPrefix = "scanner_view_tab",
                modifier = Modifier.padding(horizontal = 14.dp)
            )

            Spacer(modifier = Modifier.height(10.dp))

            if (scannerViewTab == 0) {
                // Full-width SCAN / STOP CTA
                Box(modifier = Modifier.padding(horizontal = 14.dp)) {
                    if (scannerState.isScanning) {
                        Button(
                            onClick = onStopScan,
                            shape = ButtonShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = BearCrimson,
                                contentColor = Color.White
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("stop_scan_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Stop,
                                contentDescription = "Stop scan",
                                modifier = Modifier.size(17.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("STOP SCAN", fontWeight = FontWeight.ExtraBold)
                        }
                    } else {
                        Button(
                            onClick = onScanNow,
                            shape = ButtonShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = TextPrimary,
                                contentColor = ObsidianBg
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("scan_all_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = "Scan selected universe",
                                modifier = Modifier.size(17.dp)
                            )
                            Spacer(modifier = Modifier.width(7.dp))
                            Text("Scan Universe", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                if (scannerState.isScanning) {
                    val progress = if (scannerState.progressTotal > 0) {
                        scannerState.progressDone.toFloat() / scannerState.progressTotal.toFloat()
                    } else 0f
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                        LinearProgressIndicator(
                            progress = { progress },
                            color = TextPrimary,
                            trackColor = Color(0xFF262626),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .clip(CircleShape)
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.height(10.dp))
                }

                // UNIVERSE Segmented Control
                Column(modifier = Modifier.padding(horizontal = 14.dp)) {
                    Surface(
                        color = TerminalSurface,
                        border = BorderStroke(1.dp, TerminalBorder),
                        shape = SegControlShape,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(3.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            ScannerUniverse.entries.forEach { universe ->
                                val active = universe == config.scannerUniverse
                                val label = when (universe) {
                                    ScannerUniverse.WATCHLIST -> "Watchlist (${config.watchlist.size})"
                                    ScannerUniverse.TOP_30 -> "Top 30 Vol"
                                    ScannerUniverse.ALL_PERPS -> "All Perps (${allPerpContracts.size})"
                                }
                                Surface(
                                    color = if (active) Color(0xFF262626) else Color.Transparent,
                                    border = if (active) BorderStroke(1.dp, Color(0x26FFFFFF)) else null,
                                    shape = SegItemShape,
                                    modifier = Modifier
                                        .weight(1f)
                                        .minimumInteractiveComponentSize()
                                        .clip(SegItemShape)
                                        .clickable { onSelectUniverse(universe) }
                                        .testTag("scanner_universe_${universe.name.lowercase()}")
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 9.dp)
                                    ) {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                                fontSize = 11.5.sp
                                            ),
                                            color = if (active) TextPrimary else TextSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Filter chips + SORT badge (48dp touch targets)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ScannerFilter.entries.forEach { filter ->
                        val active = filter == scannerState.filter
                        Surface(
                            color = if (active) Color(0xFF262626) else TerminalSurface,
                            border = BorderStroke(1.dp, if (active) Color(0x33FFFFFF) else TerminalBorder),
                            shape = BadgeShape,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(BadgeShape)
                                .clickable { onSelectFilter(filter) }
                                .testTag("scanner_filter_${filter.name.lowercase()}")
                        ) {
                            Text(
                                text = filter.label,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontSize = 12.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                color = if (active) TextPrimary else TextSecondary,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(2.dp))
                    val nextSort = ScannerSort.entries[(scannerState.sort.ordinal + 1) % ScannerSort.entries.size]
                    Surface(
                        color = TerminalSurfaceHigh,
                        border = BorderStroke(1.dp, TerminalHighlightBorder),
                        shape = BadgeShape,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(BadgeShape)
                            .clickable { onSelectSort(nextSort) }
                            .testTag("scanner_sort_button")
                    ) {
                        Text(
                            text = "SORT: ${scannerState.sort.label.uppercase()} ▾",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 10.5.sp,
                                letterSpacing = 0.4.sp
                            ),
                            color = TextSecondary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                LazyColumn(
                    contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    if (displayed.isEmpty() && !scannerState.isScanning) {
                        item(key = "scanner_empty_state", contentType = "empty_state") {
                            V2EmptyState(
                                icon = Icons.Default.Radar,
                                title = "No Matching Setups Yet",
                                subtitle = scannerState.errorMessage
                                    ?: "Tap SCAN UNIVERSE above to evaluate live Binance Futures setups, or check 24/7 confirmed setups in Cloud Radar.",
                                accentColor = BinanceGold,
                                actionLabel = "Open Cloud Radar (${cloudSignals.size})",
                                onAction = { scannerViewTab = 1 }
                            )
                        }
                    } else {
                        items(
                            items = displayed,
                            key = { it.symbol },
                            contentType = { "scanner_signal_card" }
                        ) { item ->
                            ScannerSignalCard(
                                analysis = item,
                                canRemove = config.scannerUniverse == ScannerUniverse.WATCHLIST && config.watchlist.size > 1,
                                onClick = { onOpenChart(item.symbol) },
                                onRemove = { onRemovePair(item.symbol) }
                            )
                        }

                        if (displayed.isNotEmpty()) {
                            item(key = "scanner_footer_meta", contentType = "footer_meta") {
                                val updatedText = scannerState.lastScanMillis?.let { " • updated ${formatClockTime(it)}" } ?: ""
                                Text(
                                    text = "${displayed.size} pairs shown$updatedText",
                                    style = MonoCaption.copy(fontSize = 11.sp),
                                    color = TextMuted,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 2.dp),
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                )
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    item(key = "cloud_scanner_overview", contentType = "cloud_scanner_overview") {
                        CloudScannerOverviewCard(
                            latestCycle = latestCloudCycle,
                            cloudSymbolsCount = cloudSymbols.size,
                            cloudSignals = cloudSignals,
                            healthSummary = cloudHealthSummary,
                            isLoading = isCloudScannerLoading,
                            errorMessage = cloudScannerError,
                            activeEngineId = activeEngineId,
                            onRefresh = onRefreshCloudScanner,
                            onOpenChart = onOpenChart
                        )
                    }
                }
            }
        }
    }

    if (showAddPairSheet) {
        PairPickerSheet(
            title = "All Binance Perpetuals",
            availableContracts = allPerpContracts,
            selectedOrWatchlistPairs = config.watchlist.toSet(),
            isAddMode = true,
            onSelectPair = { onAddPair(it) },
            onAddAllPerps = onAddAllPerps,
            onDismiss = { showAddPairSheet = false }
        )
    }
}

@Composable
private fun ScannerSignalCard(
    analysis: ChartAnalysis,
    canRemove: Boolean,
    onClick: () -> Unit,
    onRemove: () -> Unit
) {
    val ticker = analysis.ticker
    val isUp24h = ticker.priceChangePercent24h >= 0
    val changeColor = if (isUp24h) BullEmerald else BearCrimson
    val ha = analysis.highAccuracy
    val (sigAccent, sigContainer) = if (ha != null) {
        outcomeColors(ha.finalOutcome)
    } else {
        signalColors(analysis.direction)
    }
    val (base, quote) = splitPerpSymbol(analysis.symbol)
    val sparkCloses = remember(analysis.candles) { analysis.candles.takeLast(24).map { it.close } }

    val isConfirmedSetup = ha != null && (
        ha.finalOutcome == FinalSignalOutcome.CONFIRMED_LONG ||
            ha.finalOutcome == FinalSignalOutcome.CONFIRMED_SHORT
        )

    Surface(
        color = TerminalSurface,
        border = BorderStroke(
            width = if (isConfirmedSetup) 1.25.dp else 1.dp,
            color = if (isConfirmedSetup) sigAccent.copy(alpha = 0.55f) else TerminalBorder
        ),
        shape = CardShape,
        modifier = Modifier
            .fillMaxWidth()
            .clip(CardShape)
            .clickable { onClick() }
            .testTag("scanner_card_${analysis.symbol}")
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 13.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CoinLogo(
                            symbol = analysis.symbol,
                            size = 24.dp
                        )
                        Text(
                            text = buildAnnotatedString {
                                withStyle(SpanStyle(color = TextPrimary, fontWeight = FontWeight.Bold)) {
                                    append(base)
                                }
                                withStyle(SpanStyle(color = TextSecondary, fontWeight = FontWeight.Medium)) {
                                    append(" /$quote")
                                }
                            },
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.5.sp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "${formatPrice(ticker.lastPrice)}  ·  ${if (isUp24h) "+" else ""}${String.format(Locale.US, "%.2f", ticker.priceChangePercent24h)}%",
                        style = MonoCaption.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                        color = changeColor,
                        maxLines = 1
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    MiniSparkline(
                        closes = sparkCloses,
                        lineColor = BinanceGold,
                        modifier = Modifier
                            .width(52.dp)
                            .height(18.dp)
                    )

                    if (ha != null) {
                        V2Badge(
                            text = ha.finalOutcome.shortLabel,
                            fgColor = sigAccent,
                            bgColor = sigContainer,
                            borderColor = sigAccent.copy(alpha = 0.42f),
                            shape = PillShape
                        )
                    } else {
                        SignalBadge(direction = analysis.direction, compact = true, filled = true)
                    }

                    if (canRemove) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(BadgeShape)
                                .clickable { onRemove() }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Remove ${analysis.symbol}",
                                tint = TextSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(11.dp))

            val headlineText = if (ha != null) {
                when (ha.finalOutcome) {
                    FinalSignalOutcome.WAIT -> ha.waitCondition ?: "Awaiting closed-bar entry trigger"
                    FinalSignalOutcome.CONFIRMED_LONG,
                    FinalSignalOutcome.CONFIRMED_SHORT -> "${ha.signalQuality.label} • ${ha.priceAction.structure.label}"
                    else -> ha.rejectionReasons.firstOrNull()
                        ?: ha.adaptiveReport?.blockReasons?.firstOrNull()?.message
                        ?: "Adaptive strategy conditions not satisfied"
                }
            } else {
                analysis.factors.firstOrNull()?.title ?: analysis.marketRegime
            }
            val scoreBadgeText = if (ha != null) {
                "${ha.confluenceScore}/100  ·  ADX ${String.format(Locale.US, "%.0f", ha.adx14)}"
            } else {
                "${analysis.confidencePct}%  ·  RSI ${String.format(Locale.US, "%.0f", analysis.latestRsi)}"
            }
            val barProgress = if (ha != null) {
                (ha.confluenceScore / 100f).coerceIn(0.05f, 1f)
            } else {
                (analysis.confidencePct / 100f).coerceIn(0.05f, 1f)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = headlineText,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = scoreBadgeText,
                    style = MonoCaption.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Bold),
                    color = BinanceGold
                )
            }

            Spacer(modifier = Modifier.height(9.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(7.dp)
                    .clip(RoundedCornerShapeCompat)
                    .background(TerminalSurfaceHigh)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(barProgress)
                        .fillMaxHeight()
                        .clip(RoundedCornerShapeCompat)
                        .background(if (isUp24h) BullEmerald else BearCrimson)
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            if (ha != null) {
                val netPlan = ha.netTradePlan
                if (netPlan != null && ha.decision != HighAccuracyDecision.NO_TRADE) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ScannerLevelBox(
                            label = "SL",
                            value = formatPrice(netPlan.stopLoss),
                            valueColor = BearCrimson,
                            modifier = Modifier.weight(1f)
                        )
                        ScannerLevelBox(
                            label = "TP1",
                            value = formatPrice(netPlan.takeProfit1),
                            valueColor = BullEmerald,
                            modifier = Modifier.weight(1f)
                        )
                        ScannerLevelBox(
                            label = "NET R:R",
                            value = "${String.format(Locale.US, "%.2f", netPlan.netRiskRewardTp2)}R",
                            valueColor = InfoCyan,
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = ha.finalOutcome.shortLabel,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 0.5.sp
                            ),
                            color = sigAccent
                        )
                        Text(
                            text = ha.adaptiveReport?.let { "${it.selectedStrategy.code}. ${it.selectedStrategy.label}" }
                                ?: ha.priceAction.structure.label,
                            style = MonoCaption.copy(fontSize = 11.5.sp),
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                        Text(
                            text = "RSI ${String.format(Locale.US, "%.0f", analysis.latestRsi)}",
                            style = MonoCaption.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                            color = InfoCyan
                        )
                    }
                }
            } else {
                val stdPlan = analysis.tradePlan
                if (stdPlan != null && analysis.direction != SignalDirection.NEUTRAL) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ScannerLevelBox(
                            label = "SL",
                            value = formatPrice(stdPlan.stopLoss),
                            valueColor = BearCrimson,
                            modifier = Modifier.weight(1f)
                        )
                        ScannerLevelBox(
                            label = "TP1",
                            value = formatPrice(stdPlan.takeProfit1),
                            valueColor = BullEmerald,
                            modifier = Modifier.weight(1f)
                        )
                        ScannerLevelBox(
                            label = "TP2",
                            value = formatPrice(stdPlan.takeProfit2),
                            valueColor = InfoCyan,
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (analysis.ticker.feedSource == MarketFeedSource.BINANCE_VISION_MIRROR) {
                                "SPOT FALLBACK • NO TRADE"
                            } else {
                                "NO TRADE"
                            },
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 0.5.sp
                            ),
                            color = BinanceGold
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        Text(
                            text = "RSI ${String.format(Locale.US, "%.0f", analysis.latestRsi)}",
                            style = MonoCaption.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                            color = InfoCyan
                        )
                    }
                }
            }
        }
    }
}

private val RoundedCornerShapeCompat = androidx.compose.foundation.shape.RoundedCornerShape(4.dp)

@Composable
private fun ScannerLevelBox(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        color = TerminalSurfaceHigh,
        border = BorderStroke(1.dp, TerminalBorder),
        shape = TileShape,
        modifier = modifier
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.5.sp
                ),
                color = TextSecondary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = value,
                style = MonoCaption.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                color = valueColor,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun MiniSparkline(
    closes: List<Double>,
    lineColor: Color,
    modifier: Modifier = Modifier
) {
    val bounds = remember(closes) {
        if (closes.size < 2) null
        else {
            val minV = closes.min()
            val maxV = closes.max()
            val span = (maxV - minV).coerceAtLeast(1e-9)
            Triple(minV, maxV, span)
        }
    }
    val sparkPath = remember { Path() }

    Canvas(modifier = modifier) {
        val b = bounds ?: return@Canvas
        val (minVal, _, span) = b
        val stepX = size.width / (closes.size - 1)
        sparkPath.reset()
        for (idx in closes.indices) {
            val x = idx * stepX
            val y = size.height * (1f - ((closes[idx] - minVal) / span).toFloat())
            if (idx == 0) sparkPath.moveTo(x, y) else sparkPath.lineTo(x, y)
        }
        drawPath(
            path = sparkPath,
            color = lineColor,
            style = Stroke(width = 3f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        val lastY = size.height * (1f - ((closes.last() - minVal) / span).toFloat())
        drawCircle(color = lineColor, radius = 3.2f, center = Offset(size.width, lastY))
    }
}

@Composable
private fun CloudScannerOverviewCard(
    latestCycle: CloudScannerCycleDto?,
    cloudSymbolsCount: Int,
    cloudSignals: List<CloudTradingSignalDto>,
    healthSummary: CloudScannerHealthSummaryDto?,
    isLoading: Boolean,
    errorMessage: String?,
    activeEngineId: String = "ATLAS",
    onRefresh: () -> Unit,
    onOpenChart: (String) -> Unit
) {
    val isOrionMode = activeEngineId.equals("ORION", ignoreCase = true)
    val isTritonMode = activeEngineId.equals("TRITON", ignoreCase = true)
    val cycleRanOrion = latestCycle?.activeEngines?.any { it.equals("ORION", ignoreCase = true) } == true ||
        latestCycle?.engineVersion?.contains("orion", ignoreCase = true) == true
    val cycleRanTriton = latestCycle?.activeEngines?.any { it.equals("TRITON", ignoreCase = true) } == true ||
        latestCycle?.engineVersion?.contains("triton", ignoreCase = true) == true
    var showAllSignals by remember { mutableStateOf(false) }
    val hasConfigBlock = errorMessage?.contains("SUPABASE_ANON_KEY", ignoreCase = true) == true ||
        errorMessage?.contains("not configured", ignoreCase = true) == true
    val healthStatusRaw = healthSummary?.healthStatus?.uppercase(Locale.US)?.takeIf { it.isNotBlank() }
    val status = when {
        hasConfigBlock -> "CONFIG"
        errorMessage != null && latestCycle == null && healthSummary == null -> "OFFLINE"
        healthStatusRaw != null -> healthStatusRaw
        latestCycle != null -> latestCycle.status.uppercase(Locale.US)
        isLoading -> "SYNCING"
        else -> "IDLE"
    }
    val statusColor = when (status) {
        "COMPLETED", "HEALTHY", "OK" -> BullEmerald
        "RUNNING", "PROCESSING", "SYNCING" -> BinanceGold
        "DEGRADED", "STALLED" -> BinanceGold
        "FAILED", "CONFIG", "OFFLINE" -> BearCrimson
        else -> InfoCyan
    }

    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, if (hasConfigBlock || status == "FAILED") BearCrimson.copy(alpha = 0.55f) else TerminalBorder),
        shape = CardShape,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cloud_scanner_card")
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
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
                        imageVector = Icons.Default.CloudDone,
                        contentDescription = null,
                        tint = statusColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.cloud_scanner_title),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            V2Badge(
                                text = status,
                                fgColor = statusColor,
                                bgColor = statusColor.copy(alpha = 0.14f),
                                borderColor = statusColor.copy(alpha = 0.45f),
                                modifier = Modifier.testTag("cloud_health_status_badge")
                            )
                        }
                        Spacer(modifier = Modifier.height(3.dp))
                        val universeCount = healthSummary?.activeSymbolCount?.takeIf { it > 0 }
                            ?: latestCycle?.totalSymbols?.takeIf { it > 0 }
                            ?: cloudSymbolsCount
                        val completedSyms = healthSummary?.completedSymbols ?: latestCycle?.completedSymbols ?: 0
                        val totalSyms = healthSummary?.totalSymbols?.takeIf { it > 0 }
                            ?: latestCycle?.totalSymbols?.takeIf { it > 0 }
                            ?: universeCount
                        val failedSyms = healthSummary?.failedSymbols ?: latestCycle?.failedSymbols ?: 0
                        val summary = when {
                            errorMessage != null -> errorMessage
                            isOrionMode && latestCycle != null && !cycleRanOrion ->
                                "Latest cycle (${latestCycle.engineVersion ?: "ATLAS"}) did not include ORION. Tap Refresh to trigger an ORION cloud scan."
                            isTritonMode && latestCycle != null && !cycleRanTriton ->
                                "Latest cycle (${latestCycle.engineVersion ?: "ATLAS"}) did not include TRITON. Tap Refresh to trigger a TRITON cloud scan."
                            healthSummary != null || latestCycle != null -> buildString {
                                if (isOrionMode) append("ORION • ")
                                if (isTritonMode) append("TRITON • ")
                                append("$completedSyms/$totalSyms perps")
                                if (universeCount > 0 && universeCount != totalSyms) {
                                    append(" (universe $universeCount)")
                                }
                                if (failedSyms > 0) append(" • $failedSyms failed")
                                append(" • ${cloudSignals.size} confirmed")
                            }
                            cloudSymbolsCount > 0 -> "$cloudSymbolsCount perps synced • ${cloudSignals.size} confirmed"
                            else -> stringResource(R.string.cloud_scanner_no_cycle)
                        }
                        Text(
                            text = summary,
                            style = MonoCaption.copy(fontSize = 11.sp),
                            color = when {
                                errorMessage != null -> BearCrimson
                                isOrionMode && latestCycle != null && !cycleRanOrion -> BinanceGold
                                else -> TextSecondary
                            },
                            maxLines = if (errorMessage != null || (isOrionMode && !cycleRanOrion)) 4 else 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("refresh_cloud_scanner_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = stringResource(R.string.cloud_scanner_refresh_desc),
                        tint = BinanceGold,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            if (healthSummary != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    V2Badge(
                        text = "UNIVERSE ${healthSummary.activeSymbolCount}",
                        fgColor = InfoCyan,
                        bgColor = TerminalSurfaceHigh,
                        borderColor = TerminalBorder
                    )
                    V2Badge(
                        text = "BATCHES ${healthSummary.completedBatches}/${healthSummary.totalBatches}",
                        fgColor = if (healthSummary.failedBatches > 0) BinanceGold else BullEmerald,
                        bgColor = TerminalSurfaceHigh,
                        borderColor = TerminalBorder
                    )
                    if (healthSummary.failedBatches > 0) {
                        V2Badge(
                            text = "FAILED BATCHES ${healthSummary.failedBatches}",
                            fgColor = BearCrimson,
                            bgColor = BearCrimson.copy(alpha = 0.12f),
                            borderColor = BearCrimson.copy(alpha = 0.45f)
                        )
                    }
                    V2Badge(
                        text = "OUTBOX P:${healthSummary.outboxPendingCount} S:${healthSummary.outboxSentCount} D:${healthSummary.outboxDeliveredCount} F:${healthSummary.outboxFailedCount}",
                        fgColor = if (healthSummary.outboxFailedCount > 0) BearCrimson else TextSecondary,
                        bgColor = TerminalSurfaceHigh,
                        borderColor = TerminalBorder
                    )
                    V2Badge(
                        text = "DEVICES ${healthSummary.activeDeviceCount}",
                        fgColor = TextSecondary,
                        bgColor = TerminalSurfaceHigh,
                        borderColor = TerminalBorder
                    )
                }
            }

            if (isLoading || ((status == "PROCESSING" || status == "RUNNING") && (healthSummary?.totalSymbols ?: latestCycle?.totalSymbols ?: 0) > 0)) {
                Spacer(modifier = Modifier.height(8.dp))
                val totalProg = (healthSummary?.totalSymbols ?: latestCycle?.totalSymbols ?: 0)
                val doneProg = (healthSummary?.completedSymbols ?: latestCycle?.completedSymbols ?: 0)
                if ((status == "PROCESSING" || status == "RUNNING") && totalProg > 0) {
                    val progress = (doneProg.toFloat() / totalProg.toFloat()).coerceIn(0f, 1f)
                    LinearProgressIndicator(
                        progress = { progress },
                        color = BinanceGold,
                        trackColor = TerminalSurfaceHigh,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(CircleShape)
                    )
                } else {
                    LinearProgressIndicator(
                        color = BinanceGold,
                        trackColor = TerminalSurfaceHigh,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(CircleShape)
                    )
                }
            }

            if (cloudSignals.isNotEmpty()) {
                val visibleSignals = if (showAllSignals) cloudSignals else cloudSignals.take(6)
                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f))
                Spacer(modifier = Modifier.height(8.dp))
                visibleSignals.forEachIndexed { idx, sig ->
                    val isLong = sig.direction.contains("LONG", ignoreCase = true)
                    val dirColor = if (isLong) BullEmerald else BearCrimson
                    val (base, quote) = splitPerpSymbol(sig.symbol)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .clip(TileShape)
                            .clickable { onOpenChart(sig.symbol) }
                            .padding(horizontal = 6.dp, vertical = 6.dp)
                            .testTag("cloud_signal_row_${sig.symbol}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                CoinLogo(
                                    symbol = sig.symbol,
                                    size = 24.dp
                                )
                                Text(
                                    text = "$base/$quote",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = TextPrimary,
                                    maxLines = 1
                                )
                                V2Badge(
                                    text = if (isLong) "LONG" else "SHORT",
                                    fgColor = dirColor,
                                    bgColor = dirColor.copy(alpha = 0.14f),
                                    borderColor = dirColor.copy(alpha = 0.45f)
                                )
                                com.example.ui.components.InstitutionalAiStatusBadge(signal = sig)
                                Text(
                                    text = sig.entryTimeframe,
                                    style = MonoCaption.copy(fontSize = 10.5.sp),
                                    color = TextMuted
                                )
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            val aiNote = sig.institutionalAiSummary?.let { ai ->
                                listOfNotNull(ai.entryTiming, ai.trendMaturity)
                                    .filter { it.isNotBlank() }
                                    .takeIf { it.isNotEmpty() }
                                    ?.joinToString(" · ")
                            }
                            Text(
                                text = buildString {
                                    append("Entry ${formatPrice(sig.entryPrice)} · SL ${formatPrice(sig.stopLoss)} · TP1 ${formatPrice(sig.tp1)}")
                                    if (!aiNote.isNullOrBlank()) append(" · $aiNote")
                                },
                                style = MonoCaption.copy(fontSize = 11.sp),
                                color = TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Text(
                            text = "${sig.confidenceScore}/100",
                            style = MonoCaption.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold),
                            color = BinanceGold
                        )
                    }
                    if (idx < visibleSignals.lastIndex) {
                        HorizontalDivider(color = TerminalBorder.copy(alpha = 0.35f))
                    }
                }
                if (cloudSignals.size > 6) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .clip(TileShape)
                            .clickable { showAllSignals = !showAllSignals }
                            .testTag("scanner_toggle_all_cloud_signals")
                    ) {
                        Text(
                            text = if (showAllSignals) "Show Fewer" else "View All ${cloudSignals.size} Cloud Signals",
                            style = MonoCaption.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Bold),
                            color = BinanceGold
                        )
                    }
                }
            }
        }
    }
}

