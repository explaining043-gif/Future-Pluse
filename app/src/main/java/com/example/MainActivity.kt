package com.example

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.CandlestickChart
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.CandlestickChart
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ai.configureAppCheck
import com.example.model.Timeframe
import com.example.notifications.FuturesMonitorService
import com.example.notifications.SignalNotificationHelper
import com.example.ui.FuturesViewModel
import com.example.ui.components.AccountAuthSheet
import com.example.ui.components.TrackedTradeDetailSheet
import com.example.ui.components.TradeEntryConfirmationSheet
import com.example.ui.screens.AlertsScreen
import com.example.ui.screens.BotConfigScreen
import com.example.ui.screens.ChartAnalysisScreen
import com.example.ui.screens.IntroSplashSessionGuard
import com.example.ui.screens.ScannerScreen
import com.example.ui.screens.TradesDashboardScreen
import com.example.ui.screens.VideoSplashScreen
import com.example.ui.theme.BearCrimson
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BinanceGoldContainer
import com.example.ui.theme.BullEmerald
import com.example.ui.theme.DeepNavyCanvas
import com.example.ui.theme.FuturesPulseTheme
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalSurface
import com.example.ui.theme.TerminalSurfaceHigh
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

enum class BotDestination(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    CHART("Chart Bot", Icons.Filled.CandlestickChart, Icons.Outlined.CandlestickChart),
    TRADES("Trades", Icons.Filled.AccountBalanceWallet, Icons.Outlined.AccountBalanceWallet),
    SCANNER("Auto Scan", Icons.Filled.Radar, Icons.Outlined.Radar),
    ALERTS("Alerts", Icons.Filled.NotificationsActive, Icons.Outlined.NotificationsActive),
    CONFIG("Bot Config", Icons.Filled.Tune, Icons.Outlined.Tune)
}

data class NotificationTapPayload(
    val symbol: String? = null,
    val timeframeCode: String? = null,
    val destinationTab: String? = null,
    val tradeId: String? = null,
    val signalId: String? = null,
    val outboxEventId: String? = null,
    val side: String? = null,
    val entryPrice: Double? = null,
    val stopLoss: Double? = null,
    val tp1: Double? = null,
    val tp2: Double? = null,
    val tp3: Double? = null,
    val expiresAtMs: Long? = null,
    val candleConfirmationMs: Long? = null,
    val confidencePct: Int? = null,
    val lifecycleStatus: String? = null,
    val eventType: String? = null,
    val eventVersion: Int? = null
) {
    val hasNavigationTarget: Boolean
        get() = !symbol.isNullOrBlank() || !destinationTab.isNullOrBlank() || !tradeId.isNullOrBlank() || !signalId.isNullOrBlank()
}

private fun Intent.readStringOrNull(vararg keys: String): String? =
    keys.asSequence()
        .mapNotNull { key -> runCatching { getStringExtra(key) }.getOrNull() }
        .map { it.trim() }
        .firstOrNull { it.isNotBlank() }

private fun Intent.readDoubleOrNull(primaryKey: String, vararg stringFallbackKeys: String): Double? {
    if (hasExtra(primaryKey)) {
        val raw = runCatching { getDoubleExtra(primaryKey, Double.NaN) }.getOrDefault(Double.NaN)
        if (raw.isFinite() && raw > 0.0) return raw
        runCatching { getStringExtra(primaryKey) }.getOrNull()?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }?.let { return it }
    }
    return readStringOrNull(*stringFallbackKeys)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
}

private fun Intent.readLongOrNull(primaryKey: String, vararg stringFallbackKeys: String): Long? {
    if (hasExtra(primaryKey)) {
        val raw = runCatching { getLongExtra(primaryKey, -1L) }.getOrDefault(-1L)
        if (raw > 0L) return raw
        runCatching { getStringExtra(primaryKey) }.getOrNull()?.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
    }
    return readStringOrNull(*stringFallbackKeys)?.toLongOrNull()?.takeIf { it > 0L }
}

private fun Intent.readIntOrNull(primaryKey: String, vararg stringFallbackKeys: String): Int? {
    if (hasExtra(primaryKey)) {
        val raw = runCatching { getIntExtra(primaryKey, Int.MIN_VALUE) }.getOrDefault(Int.MIN_VALUE)
        if (raw != Int.MIN_VALUE) return raw
        runCatching { getStringExtra(primaryKey) }.getOrNull()?.toIntOrNull()?.let { return it }
    }
    return readStringOrNull(*stringFallbackKeys)?.toIntOrNull()
}

private fun extractNotificationTapPayload(intent: Intent?): NotificationTapPayload {
    if (intent == null) return NotificationTapPayload()
    val symbol = intent.readStringOrNull(SignalNotificationHelper.EXTRA_NAVIGATE_SYMBOL, "symbol", "pair")
    val timeframe = intent.readStringOrNull(SignalNotificationHelper.EXTRA_NAVIGATE_TIMEFRAME, "timeframe", "timeframeCode")
    val tab = intent.readStringOrNull(SignalNotificationHelper.EXTRA_NAVIGATE_TAB, "tab", "destination")
    val tradeId = intent.readStringOrNull(
        SignalNotificationHelper.EXTRA_NAVIGATE_TRADE_ID,
        SignalNotificationHelper.EXTRA_POSITION_ID,
        "trade_id",
        "tradeId",
        "position_id"
    )
    val signalId = intent.readStringOrNull(SignalNotificationHelper.EXTRA_NAVIGATE_SIGNAL_ID, "signal_id", "signalId")
    val outboxEventId = intent.readStringOrNull(SignalNotificationHelper.EXTRA_OUTBOX_EVENT_ID, "event_id", "eventId")
    return NotificationTapPayload(
        symbol = symbol,
        timeframeCode = timeframe,
        destinationTab = tab,
        tradeId = tradeId,
        signalId = signalId,
        outboxEventId = outboxEventId,
        side = intent.readStringOrNull(SignalNotificationHelper.EXTRA_SIDE, "direction", "side", "signal_direction"),
        entryPrice = intent.readDoubleOrNull(SignalNotificationHelper.EXTRA_ENTRY_PRICE, "entry_price", "price"),
        stopLoss = intent.readDoubleOrNull(SignalNotificationHelper.EXTRA_STOP_LOSS, "stop_loss", "sl"),
        tp1 = intent.readDoubleOrNull(SignalNotificationHelper.EXTRA_TP1, "tp1", "takeProfit1"),
        tp2 = intent.readDoubleOrNull(SignalNotificationHelper.EXTRA_TP2, "tp2", "takeProfit2"),
        tp3 = intent.readDoubleOrNull(SignalNotificationHelper.EXTRA_TP3, "tp3", "takeProfit3"),
        expiresAtMs = intent.readLongOrNull(SignalNotificationHelper.EXTRA_EXPIRES_AT_MS, "expires_at_ms", "expiresAtMs"),
        candleConfirmationMs = intent.readLongOrNull(SignalNotificationHelper.EXTRA_CANDLE_CONFIRMATION_MS, "candle_confirmation_time_ms"),
        confidencePct = intent.readIntOrNull(SignalNotificationHelper.EXTRA_CONFIDENCE_PCT, "confidence", "confidence_score"),
        lifecycleStatus = intent.readStringOrNull(SignalNotificationHelper.EXTRA_LIFECYCLE_STATUS, "lifecycle_status"),
        eventType = intent.readStringOrNull(SignalNotificationHelper.EXTRA_EVENT_TYPE, "event_type", "type"),
        eventVersion = intent.readIntOrNull(SignalNotificationHelper.EXTRA_EVENT_VERSION, "event_version")
    )
}

class MainActivity : ComponentActivity() {
    private var dismissSplashSignal by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureAppCheck(this, intent)
        SignalNotificationHelper.ensureChannels(this)
        enableEdgeToEdge()
        val initialTap = extractNotificationTapPayload(intent)

        setContent {
            FuturesPulseTheme {
                var isSplashVisible by rememberSaveable {
                    mutableStateOf(IntroSplashSessionGuard.shouldShowIntro())
                }

                LaunchedEffect(dismissSplashSignal) {
                    if (dismissSplashSignal) {
                        isSplashVisible = false
                    }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    FuturesPulseApp(
                        initialTapPayload = initialTap,
                        deferStartupPrompts = isSplashVisible
                    )

                    AnimatedVisibility(
                        visible = isSplashVisible,
                        exit = fadeOut(animationSpec = tween(durationMillis = 250))
                    ) {
                        VideoSplashScreen(
                            onSplashFinished = {
                                IntroSplashSessionGuard.markCompleted()
                                isSplashVisible = false
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val tap = extractNotificationTapPayload(intent)
        if (tap.hasNavigationTarget) {
            IntroSplashSessionGuard.markCompleted()
            dismissSplashSignal = true
            val vm = ViewModelProvider(this)[FuturesViewModel::class.java]
            vm.handleNotificationNavigation(
                symbol = tap.symbol,
                timeframeCode = tap.timeframeCode,
                destinationTab = tap.destinationTab,
                tradeId = tap.tradeId,
                signalId = tap.signalId,
                outboxEventId = tap.outboxEventId,
                direction = tap.side,
                entryPrice = tap.entryPrice,
                stopLoss = tap.stopLoss,
                tp1 = tap.tp1,
                tp2 = tap.tp2,
                tp3 = tap.tp3,
                expiresAtMs = tap.expiresAtMs,
                candleConfirmationMs = tap.candleConfirmationMs,
                confidencePct = tap.confidencePct,
                lifecycleStatus = tap.lifecycleStatus,
                eventType = tap.eventType,
                eventVersion = tap.eventVersion
            )
        }
    }
}

@Composable
fun FuturesPulseApp(
    initialTapPayload: NotificationTapPayload = NotificationTapPayload(),
    deferStartupPrompts: Boolean = false,
    viewModel: FuturesViewModel = viewModel()
) {
    val context = LocalContext.current
    var currentTab by rememberSaveable { mutableStateOf(BotDestination.CHART) }
    var hasRequestedNotifPermission by rememberSaveable { mutableStateOf(false) }
    var showAccountSheet by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    val startupNotifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onNotificationPermissionResult(granted)
    }

    val config by viewModel.config.collectAsStateWithLifecycle()
    val chartState by viewModel.chartState.collectAsStateWithLifecycle()
    val scannerState by viewModel.scannerState.collectAsStateWithLifecycle()
    val secondsUntilRefresh by viewModel.secondsUntilNextRefresh.collectAsStateWithLifecycle()
    val oscillatorType by viewModel.oscillatorType.collectAsStateWithLifecycle()
    val visibleCandlesCount by viewModel.visibleCandlesCount.collectAsStateWithLifecycle()
    val allPerpContracts by viewModel.allPerpContracts.collectAsStateWithLifecycle()
    val alertPrefs by viewModel.alertPreferences.collectAsStateWithLifecycle()
    val alertRules by viewModel.alertRules.collectAsStateWithLifecycle()
    val triggeredAlerts by viewModel.triggeredAlerts.collectAsStateWithLifecycle()
    val unreadAlertCount by viewModel.unreadAlertCount.collectAsStateWithLifecycle()
    val alertDiagnostics by viewModel.alertDiagnostics.collectAsStateWithLifecycle()
    val backtestState by viewModel.backtestState.collectAsStateWithLifecycle()
    val trackedTrades by viewModel.trackedTrades.collectAsStateWithLifecycle()
    val reversalBySymbol by viewModel.reversalBySymbol.collectAsStateWithLifecycle()
    val tradeNotifPrefs by viewModel.tradeNotifPrefs.collectAsStateWithLifecycle()
    val pendingTradeDraft by viewModel.pendingTradeDraft.collectAsStateWithLifecycle()
    val selectedTradeDetailId by viewModel.selectedTradeDetailId.collectAsStateWithLifecycle()
    val streamConnectionStatus by viewModel.streamConnectionStatus.collectAsStateWithLifecycle()
    val backgroundServiceActive by viewModel.backgroundServiceActive.collectAsStateWithLifecycle()
    val fcmSyncState by viewModel.fcmSyncState.collectAsStateWithLifecycle()
    val authState by viewModel.authState.collectAsStateWithLifecycle()
    val backupStatusMessage by viewModel.backupStatusMessage.collectAsStateWithLifecycle()
    val bybitTestStatus by viewModel.bybitTestStatus.collectAsStateWithLifecycle()
    val isTestingBybit by viewModel.isTestingBybit.collectAsStateWithLifecycle()
    val latestCloudCycle by viewModel.latestCloudCycle.collectAsStateWithLifecycle()
    val cloudSymbols by viewModel.cloudSymbols.collectAsStateWithLifecycle()
    val cloudSignals by viewModel.cloudSignals.collectAsStateWithLifecycle()
    val cloudHealthSummary by viewModel.cloudHealthSummary.collectAsStateWithLifecycle()
    val selectedCloudSignalId by viewModel.selectedCloudSignalId.collectAsStateWithLifecycle()
    val isCloudScannerLoading by viewModel.isCloudScannerLoading.collectAsStateWithLifecycle()
    val cloudScannerError by viewModel.cloudScannerError.collectAsStateWithLifecycle()
    val geminiAiState by viewModel.geminiAiState.collectAsStateWithLifecycle()
    val profitGuidanceSnapshot by viewModel.profitGuidanceSnapshot.collectAsStateWithLifecycle()
    val profitGuidanceChartAnalyses by viewModel.profitGuidanceChartAnalyses.collectAsStateWithLifecycle()
    val isProfitGuidanceRefreshing by viewModel.isProfitGuidanceRefreshing.collectAsStateWithLifecycle()
    val isProfitActionExecuting by viewModel.isProfitActionExecuting.collectAsStateWithLifecycle()
    val profitGuidanceError by viewModel.profitGuidanceError.collectAsStateWithLifecycle()
    val activeLiveTradesCount = remember(trackedTrades) {
        trackedTrades.count { it.lifecycleState.isLiveTrackable && !it.isPaused }
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            viewModel.exportLocalBackupToUri(uri)
        }
    }

    val restoreBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.restoreLocalBackupFromUri(uri)
        }
    }

    LaunchedEffect(deferStartupPrompts) {
        if (!deferStartupPrompts &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !SignalNotificationHelper.hasNotificationPermission(context) &&
            !hasRequestedNotifPermission
        ) {
            hasRequestedNotifPermission = true
            startupNotifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.onAppResumed()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(initialTapPayload) {
        if (initialTapPayload.hasNavigationTarget) {
            viewModel.handleNotificationNavigation(
                symbol = initialTapPayload.symbol,
                timeframeCode = initialTapPayload.timeframeCode,
                destinationTab = initialTapPayload.destinationTab,
                tradeId = initialTapPayload.tradeId,
                signalId = initialTapPayload.signalId,
                outboxEventId = initialTapPayload.outboxEventId,
                direction = initialTapPayload.side,
                entryPrice = initialTapPayload.entryPrice,
                stopLoss = initialTapPayload.stopLoss,
                tp1 = initialTapPayload.tp1,
                tp2 = initialTapPayload.tp2,
                tp3 = initialTapPayload.tp3,
                expiresAtMs = initialTapPayload.expiresAtMs,
                candleConfirmationMs = initialTapPayload.candleConfirmationMs,
                confidencePct = initialTapPayload.confidencePct,
                lifecycleStatus = initialTapPayload.lifecycleStatus,
                eventType = initialTapPayload.eventType,
                eventVersion = initialTapPayload.eventVersion
            )
        }
    }

    LaunchedEffect(Unit) {
        viewModel.notificationTabRequests.collect { tabName ->
            BotDestination.entries.firstOrNull { it.name == tabName }?.let { dest ->
                currentTab = dest
                if (dest == BotDestination.ALERTS) viewModel.markAlertsRead()
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.inAppAlertBanner.collect { event ->
            val result = snackbarHostState.showSnackbar(
                message = "${event.title} — ${event.message}",
                actionLabel = "View Chart",
                duration = SnackbarDuration.Short
            )
            if (result == SnackbarResult.ActionPerformed) {
                viewModel.selectSymbol(event.symbol, Timeframe.fromCode(event.timeframeCode))
                currentTab = BotDestination.CHART
            }
        }
    }

    if (currentTab != BotDestination.CHART) {
        BackHandler {
            currentTab = BotDestination.CHART
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg)
    ) {
        val useNavRail = maxWidth >= 680.dp

        Scaffold(
            containerColor = ObsidianBg,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = {
                SnackbarHost(hostState = snackbarHostState) { data ->
                    Snackbar(
                        snackbarData = data,
                        containerColor = TerminalSurfaceHigh,
                        contentColor = TextPrimary,
                        actionColor = BinanceGold
                    )
                }
            },
            bottomBar = {
                if (!useNavRail) {
                    V2BottomNavBar(
                        currentTab = currentTab,
                        unreadAlertCount = unreadAlertCount,
                        activeTradesCount = activeLiveTradesCount,
                        onSelectTab = { dest ->
                            currentTab = dest
                            if (dest == BotDestination.ALERTS) viewModel.markAlertsRead()
                        }
                    )
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavRail) {
                    NavigationRail(
                        containerColor = DeepNavyCanvas,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        BotDestination.entries.forEach { dest ->
                            val selected = currentTab == dest
                            NavigationRailItem(
                                selected = selected,
                                onClick = {
                                    currentTab = dest
                                    if (dest == BotDestination.ALERTS) viewModel.markAlertsRead()
                                },
                                icon = {
                                    DestinationIcon(
                                        dest = dest,
                                        selected = selected,
                                        unreadAlertCount = unreadAlertCount,
                                        activeTradesCount = activeLiveTradesCount
                                    )
                                },
                                label = { Text(dest.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = BinanceGold,
                                    selectedTextColor = TextPrimary,
                                    indicatorColor = BinanceGold.copy(alpha = 0.18f),
                                    unselectedIconColor = TextSecondary,
                                    unselectedTextColor = TextSecondary
                                ),
                                modifier = Modifier.testTag("nav_tab_${dest.name.lowercase()}")
                            )
                        }
                    }
                }

                Crossfade(
                    targetState = currentTab,
                    animationSpec = tween(durationMillis = 180),
                    label = "tabTransition",
                    modifier = Modifier.weight(1f)
                ) { tab ->
                    when (tab) {
                        BotDestination.CHART -> ChartAnalysisScreen(
                            uiState = chartState,
                            config = config,
                            secondsUntilRefresh = secondsUntilRefresh,
                            oscillatorType = oscillatorType,
                            visibleCandlesCount = visibleCandlesCount,
                            allPerpContracts = allPerpContracts,
                            backtestState = backtestState,
                            trackedTrades = trackedTrades,
                            reversalBySymbol = reversalBySymbol,
                            streamConnectionStatus = streamConnectionStatus,
                            tradeNotifPrefs = tradeNotifPrefs,
                            pendingTradeDraft = pendingTradeDraft,
                            selectedTradeDetailId = selectedTradeDetailId,
                            authState = authState,
                            cloudSignals = cloudSignals,
                            selectedCloudSignalId = selectedCloudSignalId,
                            geminiAiState = geminiAiState,
                            onRunGeminiAi = { viewModel.analyzeActiveChartWithGeminiAi(forceRefresh = true) },
                            onOpenAccountSheet = { showAccountSheet = true },
                            onSelectSymbol = { viewModel.selectSymbol(it) },
                            onSelectTimeframe = viewModel::selectTimeframe,
                            onToggleAutoScan = viewModel::toggleAutoScan,
                            onRefreshNow = { viewModel.refreshActiveChart(showLoading = true) },
                            onSelectOscillator = viewModel::setOscillatorType,
                            onCycleZoom = viewModel::cycleVisibleCandlesCount,
                            onRunBacktest = viewModel::runBacktestForSelectedSymbol,
                            onDismissBacktest = viewModel::dismissBacktest,
                            onTrackHighAccuracyTrade = { eval, mark, last ->
                                viewModel.openTradeDraftFromHighAccuracy(eval, mark, last)
                            },
                            onTrackStandardTrade = viewModel::openTradeDraftFromStandard,
                            onConfirmTradeDraft = { method, entry, qty, lev, sl, tp1, tp2, tp3, onErr ->
                                viewModel.confirmTradeDraft(method, entry, qty, lev, sl, tp1, tp2, tp3, onError = onErr)
                            },
                            onDismissTradeDraft = viewModel::dismissTradeDraft,
                            onOpenTradeDetails = viewModel::openTradeDetails,
                            onDismissTradeDetails = viewModel::dismissTradeDetails,
                            onConfirmPartialExit = { id, qty, price, src, milestone, onErr ->
                                viewModel.confirmPartialExit(id, qty, price, src, milestone, onErr)
                            },
                            onEditTrackedTradeLevels = { id, sl, tp1, tp2, tp3, onErr, onOk ->
                                viewModel.editTrackedTradeLevels(id, sl, tp1, tp2, tp3, onErr, onOk)
                            },
                            onTogglePauseTrackedTrade = viewModel::togglePauseTrackedTrade,
                            onCloseTrackedTradeManually = viewModel::closeTrackedTradeManually,
                            onDeleteTrackedTrade = viewModel::deleteTrackedTrade,
                            onToggleElliottWave = {
                                viewModel.updateBotSettings { cfg ->
                                    cfg.copy(showElliottWave = !cfg.showElliottWave)
                                }
                            }
                        )

                        BotDestination.TRADES -> TradesDashboardScreen(
                            trackedTrades = trackedTrades,
                            streamConnectionStatus = streamConnectionStatus,
                            backgroundServiceActive = backgroundServiceActive,
                            tradeNotifPrefs = tradeNotifPrefs,
                            reversalBySymbol = reversalBySymbol,
                            onOpenTradeDetails = viewModel::openTradeDetails,
                            onTogglePauseTrackedTrade = viewModel::togglePauseTrackedTrade,
                            onCloseTrackedTradeManually = viewModel::closeTrackedTradeManually,
                            onDeleteTrackedTrade = viewModel::deleteTrackedTrade,
                            onOpenSymbolChart = { symbol, tf ->
                                viewModel.selectSymbol(symbol, tf)
                                currentTab = BotDestination.CHART
                            },
                            onEnsureBackgroundTracking = {
                                FuturesMonitorService.startSafely(context)
                            },
                            onGoToChart = {
                                currentTab = BotDestination.CHART
                            },
                            profitGuidanceSnapshot = profitGuidanceSnapshot,
                            isProfitGuidanceRefreshing = isProfitGuidanceRefreshing,
                            profitGuidanceError = profitGuidanceError,
                            hasExchangeCredentials = config.exchangeApiKey.isNotBlank() && config.exchangeApiSecret.isNotBlank(),
                            onRefreshProfitGuidance = { viewModel.refreshProfitGuidance(forceMarketRefresh = true) },
                            onToggleProfitGuidanceAlerts = viewModel::toggleProfitGuidanceAlerts,
                            onOpenGuidanceSymbolChart = { symbol ->
                                viewModel.selectSymbol(symbol)
                                currentTab = BotDestination.CHART
                            },
                            chartAnalysesBySymbol = profitGuidanceChartAnalyses,
                            isProfitActionExecuting = isProfitActionExecuting,
                            onConfirmProfitAction = viewModel::confirmProfitAction,
                            onRejectProfitAction = viewModel::rejectProfitAction
                        )

                        BotDestination.SCANNER -> ScannerScreen(
                            scannerState = scannerState,
                            config = config,
                            allPerpContracts = allPerpContracts,
                            onScanNow = viewModel::scanCurrentUniverse,
                            onStopScan = viewModel::stopScan,
                            onSelectUniverse = viewModel::setScannerUniverse,
                            onSelectFilter = viewModel::setScannerFilter,
                            onSelectSort = viewModel::setScannerSort,
                            onOpenChart = { symbol ->
                                viewModel.selectSymbol(symbol)
                                currentTab = BotDestination.CHART
                            },
                            onAddPair = viewModel::addSymbolToWatchlist,
                            onAddAllPerps = viewModel::addAllPerpsToWatchlist,
                            onRemovePair = viewModel::removeSymbolFromWatchlist,
                            latestCloudCycle = latestCloudCycle,
                            cloudSymbols = cloudSymbols,
                            cloudSignals = cloudSignals,
                            cloudHealthSummary = cloudHealthSummary,
                            isCloudScannerLoading = isCloudScannerLoading,
                            cloudScannerError = cloudScannerError,
                            onRefreshCloudScanner = viewModel::refreshCloudScanner
                        )

                        BotDestination.ALERTS -> AlertsScreen(
                            alertPrefs = alertPrefs,
                            alertRules = alertRules,
                            triggeredAlerts = triggeredAlerts,
                            botConfig = config,
                            allPerpContracts = allPerpContracts,
                            tradeNotifPrefs = tradeNotifPrefs,
                            fcmSyncState = fcmSyncState,
                            alertDiagnostics = alertDiagnostics,
                            cloudSignals = cloudSignals,
                            latestCloudCycle = latestCloudCycle,
                            cloudHealthSummary = cloudHealthSummary,
                            isCloudScannerLoading = isCloudScannerLoading,
                            cloudScannerError = cloudScannerError,
                            onRefreshCloudScanner = viewModel::refreshCloudScanner,
                            onUpdateAlertPrefs = viewModel::updateAlertPreferences,
                            onUpdateTradeNotifPrefs = viewModel::updateTradeNotificationPreferences,
                            onToggleBackgroundMonitor = viewModel::toggleBackgroundMonitor,
                            onCreateRule = viewModel::createAlertRule,
                            onToggleRule = viewModel::toggleAlertRuleEnabled,
                            onDeleteRule = viewModel::deleteAlertRule,
                            onClearHistory = viewModel::clearAlertHistory,
                            onSendTestAlert = viewModel::sendLiveTestNotification,
                            onSyncFcmToken = { viewModel.syncFcmToken() },
                            onNotificationPermissionResult = viewModel::onNotificationPermissionResult,
                            onOpenChart = { symbol, tf ->
                                viewModel.selectSymbol(symbol, tf)
                                currentTab = BotDestination.CHART
                            }
                        )

                        BotDestination.CONFIG -> BotConfigScreen(
                            config = config,
                            authState = authState,
                            fcmSyncState = fcmSyncState,
                            onOpenAccountSheet = { showAccountSheet = true },
                            onUpdateConfig = viewModel::updateBotSettings,
                            trackedTradesCount = trackedTrades.size,
                            alertRulesCount = alertRules.size,
                            triggeredAlertsCount = triggeredAlerts.size,
                            backupStatusMessage = backupStatusMessage,
                            onExportLocalBackup = {
                                exportBackupLauncher.launch(viewModel.suggestBackupFileName())
                            },
                            onRestoreLocalBackup = {
                                restoreBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                            },
                            onClearBackupStatus = viewModel::clearBackupStatusMessage,
                            bybitTestStatus = bybitTestStatus,
                            isTestingBybit = isTestingBybit,
                            onTestBybitConnection = viewModel::testBybitConnection,
                            onPlaceBybitTestOrder = viewModel::placeBybitTestOrder,
                            onClearExchangeCredentials = viewModel::clearExchangeCredentials,
                            onClearBybitTestStatus = viewModel::clearBybitTestStatus
                        )
                    }
                }
            }
        }
    }

    if (showAccountSheet) {
        AccountAuthSheet(
            authState = authState,
            fcmSyncState = fcmSyncState,
            onSignIn = viewModel::signInWithSupabase,
            onSignUp = viewModel::signUpWithSupabase,
            onSignOut = viewModel::signOutFromSupabase,
            onSyncFcmToken = { viewModel.syncFcmToken() },
            onClearFeedback = viewModel::clearAuthFeedback,
            onDismiss = { showAccountSheet = false },
            onResendConfirmation = viewModel::resendSupabaseConfirmation
        )
    }

    pendingTradeDraft?.let { draft ->
        TradeEntryConfirmationSheet(
            draft = draft,
            onConfirm = { method, entry, qty, lev, sl, tp1, tp2, tp3, onErr ->
                viewModel.confirmTradeDraft(method, entry, qty, lev, sl, tp1, tp2, tp3, onError = onErr)
            },
            onDismiss = viewModel::dismissTradeDraft
        )
    }

    val selectedTrade = trackedTrades.firstOrNull { it.tradeId == selectedTradeDetailId }
    selectedTrade?.let { trade ->
        TrackedTradeDetailSheet(
            trade = trade,
            targetPriceSource = tradeNotifPrefs.targetPriceSource,
            onConfirmPartialExit = { qty, price, src, milestone, onErr ->
                viewModel.confirmPartialExit(trade.tradeId, qty, price, src, milestone, onErr)
            },
            onEditLevels = { sl, tp1, tp2, tp3, onErr, onOk ->
                viewModel.editTrackedTradeLevels(trade.tradeId, sl, tp1, tp2, tp3, onErr, onOk)
            },
            onTogglePause = { viewModel.togglePauseTrackedTrade(trade.tradeId) },
            onCloseManually = { closePrice -> viewModel.closeTrackedTradeManually(trade.tradeId, closePrice) },
            onDelete = { viewModel.deleteTrackedTrade(trade.tradeId) },
            onDismiss = viewModel::dismissTradeDetails
        )
    }
}

@Composable
private fun V2BottomNavBar(
    currentTab: BotDestination,
    unreadAlertCount: Int,
    activeTradesCount: Int,
    onSelectTab: (BotDestination) -> Unit
) {
    Surface(
        color = androidx.compose.ui.graphics.Color(0xF7101318),
        tonalElevation = 0.dp
    ) {
        Column(modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars)) {
            HorizontalDivider(color = TerminalBorder, thickness = 1.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                BotDestination.entries.forEach { dest ->
                    val selected = currentTab == dest
                    val iconColor = if (selected) BinanceGold else TextSecondary
                    val labelColor = if (selected) TextPrimary else TextSecondary
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                            .clickable { onSelectTab(dest) }
                            .padding(vertical = 5.dp)
                            .testTag("nav_tab_${dest.name.lowercase()}")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(width = 46.dp, height = 28.dp)
                                .clip(CircleShape)
                                .background(
                                    if (selected) BinanceGold.copy(alpha = 0.18f)
                                    else androidx.compose.ui.graphics.Color.Transparent
                                )
                        ) {
                            DestinationIcon(
                                dest = dest,
                                selected = selected,
                                unreadAlertCount = unreadAlertCount,
                                activeTradesCount = activeTradesCount,
                                tint = iconColor
                            )
                        }
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = dest.label,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 10.5.sp
                            ),
                            color = labelColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DestinationIcon(
    dest: BotDestination,
    selected: Boolean,
    unreadAlertCount: Int,
    activeTradesCount: Int,
    tint: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified
) {
    val icon = if (selected) dest.selectedIcon else dest.unselectedIcon
    when {
        dest == BotDestination.ALERTS && unreadAlertCount > 0 -> {
            BadgedBox(
                badge = {
                    Badge(containerColor = BearCrimson, contentColor = androidx.compose.ui.graphics.Color.White) {
                        Text(if (unreadAlertCount > 9) "9+" else "$unreadAlertCount")
                    }
                }
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = dest.label,
                    tint = tint,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        dest == BotDestination.TRADES && activeTradesCount > 0 -> {
            BadgedBox(
                badge = {
                    Badge(containerColor = BullEmerald, contentColor = androidx.compose.ui.graphics.Color(0xFF0A0D12)) {
                        Text(if (activeTradesCount > 9) "9+" else "$activeTradesCount")
                    }
                }
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = dest.label,
                    tint = tint,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        else -> {
            Icon(
                imageVector = icon,
                contentDescription = dest.label,
                tint = tint,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
