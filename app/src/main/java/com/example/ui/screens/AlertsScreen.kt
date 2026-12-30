package com.example.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsNone
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.data.FcmSyncState
import com.example.model.AlertPreferences
import com.example.model.AlertTriggerCondition
import com.example.model.AnalysisMode
import com.example.model.BotConfig
import com.example.model.CloudScannerCycleDto
import com.example.model.CloudScannerHealthSummaryDto
import com.example.model.CloudTradingSignalDto
import com.example.model.NotificationPreferenceCategory
import com.example.model.PerpContractInfo
import com.example.model.SignalAlertRule
import com.example.model.SignalDirection
import com.example.model.Timeframe
import com.example.model.TradeAlertType
import com.example.model.TradeNotificationPreferences
import com.example.model.TradePriceSource
import com.example.model.TriggeredAlertEvent
import com.example.notifications.SignalNotificationHelper
import com.example.ui.components.CoinLogo
import com.example.ui.components.PairPickerSheet
import com.example.ui.components.SignalBadge
import com.example.ui.components.V2Badge
import com.example.ui.components.V2EmptyState
import com.example.ui.components.V2GlassCard
import com.example.ui.components.V2LiveDot
import com.example.ui.components.V2RecessedTile
import com.example.ui.components.V2SegmentedControl
import com.example.ui.components.V2SheetTopBar
import com.example.ui.components.V2Switch
import com.example.ui.components.formatClockTime
import com.example.ui.components.formatPrice
import com.example.ui.components.splitPerpSymbol
import com.example.ui.theme.BadgeShape
import com.example.ui.theme.BearCrimson
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BinanceGoldContainer
import com.example.ui.theme.BullEmerald
import com.example.ui.theme.BullEmeraldContainer
import com.example.ui.theme.ButtonShape
import com.example.ui.theme.CardShape
import com.example.ui.theme.InfoCyan
import com.example.ui.theme.MonoCaption
import com.example.ui.theme.MonoMetric
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.PillShape
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalHighlightBorder
import com.example.ui.theme.TerminalSurface
import com.example.ui.theme.TerminalSurfaceHigh
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TileShape
import com.example.ui.theme.VioletSignal

@Composable
fun AlertsScreen(
    alertPrefs: AlertPreferences,
    alertRules: List<SignalAlertRule>,
    triggeredAlerts: List<TriggeredAlertEvent>,
    botConfig: BotConfig,
    allPerpContracts: List<PerpContractInfo>,
    tradeNotifPrefs: TradeNotificationPreferences = TradeNotificationPreferences(),
    fcmSyncState: FcmSyncState = FcmSyncState(),
    alertDiagnostics: List<String> = emptyList(),
    cloudSignals: List<CloudTradingSignalDto> = emptyList(),
    latestCloudCycle: CloudScannerCycleDto? = null,
    cloudHealthSummary: CloudScannerHealthSummaryDto? = null,
    isCloudScannerLoading: Boolean = false,
    cloudScannerError: String? = null,
    onRefreshCloudScanner: () -> Unit = {},
    onUpdateAlertPrefs: ((AlertPreferences) -> AlertPreferences) -> Unit,
    onUpdateTradeNotifPrefs: ((TradeNotificationPreferences) -> TradeNotificationPreferences) -> Unit = {},
    onToggleBackgroundMonitor: (Boolean) -> Unit,
    onCreateRule: (String, Timeframe, AlertTriggerCondition, Double?) -> Unit,
    onToggleRule: (String) -> Unit,
    onDeleteRule: (String) -> Unit,
    onClearHistory: () -> Unit,
    onSendTestAlert: () -> Unit,
    onSyncFcmToken: () -> Unit = {},
    onNotificationPermissionResult: (Boolean) -> Unit = {},
    onOpenChart: (String, Timeframe) -> Unit,
    modifier: Modifier = Modifier,
    activeEngine: String = "ATLAS"
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasNotifPermission by remember {
        mutableStateOf(SignalNotificationHelper.hasNotificationPermission(context))
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasNotifPermission = SignalNotificationHelper.hasNotificationPermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotifPermission = granted
        onNotificationPermissionResult(granted)
    }

    var showCreateRuleSheet by remember { mutableStateOf(false) }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val normalizedEngine = remember(activeEngine) {
        when (activeEngine.trim().uppercase()) {
            "ORION" -> "ORION"
            "TRITON" -> "TRITON"
            else -> "ATLAS"
        }
    }
    val visibleCloudSignals = remember(cloudSignals, normalizedEngine) {
        cloudSignals.filter { (it.engineId ?: "ATLAS").equals(normalizedEngine, ignoreCase = true) }
    }
    val visibleTriggeredAlerts = remember(triggeredAlerts, normalizedEngine) {
        triggeredAlerts.filter { it.engineId.equals(normalizedEngine, ignoreCase = true) }
    }
    val liveCloudCount = remember(visibleCloudSignals) {
        val now = System.currentTimeMillis()
        visibleCloudSignals.count { it.isLiveActive(now) }
    }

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
            // Header: "Signal Alerts & Push" + "+ New Rule"
            item(key = "alerts_header", contentType = "header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "Signal Alerts & Push",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
                            color = TextPrimary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Showing $normalizedEngine signals only • 24/7 Cloud radar & triggers",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }

                    Button(
                        onClick = { showCreateRuleSheet = true },
                        shape = ButtonShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = TextPrimary,
                            contentColor = ObsidianBg
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("create_alert_rule_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = "New Alert Trigger",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("New Rule", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            // Live Push & Monitor Status Hero Card
            item(key = "alerts_status_hero", contentType = "hero") {
                val monitorOn = alertPrefs.backgroundMonitorActive
                val statusAccent = when {
                    !hasNotifPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> BearCrimson
                    monitorOn -> BullEmerald
                    else -> BinanceGold
                }
                V2GlassCard(accentColor = statusAccent) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                                V2LiveDot(color = statusAccent, active = monitorOn && hasNotifPermission)
                                Text(
                                    text = if (monitorOn) "LIVE MONITOR • ${botConfig.watchlist.size} PAIRS" else "MONITOR STANDBY",
                                    style = MonoCaption.copy(fontWeight = FontWeight.ExtraBold, fontSize = 11.sp),
                                    color = statusAccent,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            V2Badge(
                                text = if (fcmSyncState.isSynced) "FCM CLOUD" else "LOCAL",
                                fgColor = if (fcmSyncState.isSynced) BullEmerald else VioletSignal
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            V2RecessedTile(
                                label = "CLOUD LIVE",
                                value = "$liveCloudCount Active",
                                valueColor = if (liveCloudCount > 0) BullEmerald else TextSecondary,
                                modifier = Modifier.weight(1f)
                            )
                            V2RecessedTile(
                                label = "RULES ON",
                                value = "${alertRules.count { it.enabled }} / ${alertRules.size}",
                                valueColor = BinanceGold,
                                modifier = Modifier.weight(1f)
                            )
                            V2RecessedTile(
                                label = "LOGGED",
                                value = "${visibleTriggeredAlerts.size} Today",
                                valueColor = InfoCyan,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            // Android 13+ Notification Permission CTA Card
            if (!hasNotifPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                item(key = "notif_permission_cta", contentType = "permission_banner") {
                    Surface(
                        color = BinanceGoldContainer,
                        border = BorderStroke(1.dp, BinanceGold),
                        shape = CardShape,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.NotificationsOff,
                                    contentDescription = "Notifications disabled",
                                    tint = BinanceGold,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Enable Push Notifications",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = BinanceGold
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Grant notification permission so FuturesPulse can alert you in real time when Long, Short, RSI, or price target signals trigger.",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextPrimary
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Button(
                                onClick = {
                                    permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                },
                                shape = ButtonShape,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = TextPrimary,
                                    contentColor = ObsidianBg
                                ),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("grant_notifications_button")
                            ) {
                                Text("Allow Signal Notifications", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }

            // 3-Tab Segmented Workspace: Cloud & Log | Rules | Push & Prefs
            item(key = "alerts_segmented_tabs", contentType = "tabs") {
                V2SegmentedControl(
                    options = listOf(
                        "Cloud & Log",
                        "Rules (${alertRules.size})",
                        "Push & Prefs"
                    ),
                    selectedIndex = selectedTab,
                    onSelect = { selectedTab = it },
                    activeColor = BinanceGold,
                    testTagPrefix = "alerts_tab",
                    modifier = Modifier.fillMaxWidth()
                )
            }

            when (selectedTab) {
                0 -> {
                    // Live Cloud Health & Confirmed Signals feed card
                    item(key = "cloud_signals_feed_card", contentType = "cloud_signals_card") {
                        CloudSignalsFeedCard(
                            cloudSignals = visibleCloudSignals,
                            latestCycle = latestCloudCycle,
                            healthSummary = cloudHealthSummary,
                            isLoading = isCloudScannerLoading,
                            errorMessage = cloudScannerError,
                            onRefresh = onRefreshCloudScanner,
                            onOpenChart = onOpenChart
                        )
                    }

                    // Triggered Signal Log unified card
                    item(key = "triggered_log_card", contentType = "log_card") {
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
                                        text = "Triggered Signal Log",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = TextPrimary
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        if (visibleTriggeredAlerts.isNotEmpty()) {
                                            Box(
                                                contentAlignment = Alignment.Center,
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .clip(BadgeShape)
                                                    .clickable { onClearHistory() }
                                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                            ) {
                                                Text(
                                                    text = "Clear",
                                                    style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                                                    color = BearCrimson
                                                )
                                            }
                                        }
                                        V2Badge(
                                            text = if (visibleTriggeredAlerts.isNotEmpty()) "${visibleTriggeredAlerts.size} • TODAY" else "TODAY",
                                            fgColor = TextSecondary,
                                            bgColor = TerminalSurfaceHigh,
                                            borderColor = TerminalBorder
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(10.dp))
                                if (visibleTriggeredAlerts.isEmpty()) {
                                    V2EmptyState(
                                        icon = Icons.Default.NotificationsNone,
                                        title = "No $normalizedEngine Signals Logged Yet",
                                        subtitle = "Confirmed $normalizedEngine Long/Short push triggers appear here. Signals from other engines are hidden.",
                                        accentColor = InfoCyan
                                    )
                                } else {
                                    visibleTriggeredAlerts.forEachIndexed { idx, event ->
                                        TriggeredAlertLogRow(
                                            event = event,
                                            onClick = { onOpenChart(event.symbol, Timeframe.fromCode(event.timeframeCode)) }
                                        )
                                        if (idx < visibleTriggeredAlerts.lastIndex) {
                                            HorizontalDivider(
                                                color = TerminalBorder.copy(alpha = 0.55f),
                                                modifier = Modifier.padding(vertical = 9.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                1 -> {
                    // Monitored Asset Triggers grouped card
                    item(key = "monitored_triggers_card", contentType = "rules_card") {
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
                                        text = "Monitored Asset Triggers",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = TextPrimary
                                    )
                                    V2Badge(
                                        text = "${alertRules.size}",
                                        fgColor = BinanceGold,
                                        bgColor = TerminalSurfaceHigh,
                                        borderColor = TerminalBorder
                                    )
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                                if (alertDiagnostics.isNotEmpty()) {
                                    Surface(
                                        color = BinanceGold.copy(alpha = 0.12f),
                                        border = BorderStroke(1.dp, BinanceGold.copy(alpha = 0.45f)),
                                        shape = TileShape,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(bottom = 10.dp)
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(10.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Text(
                                                text = "RULE DATA DIAGNOSTICS",
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                color = BinanceGold
                                            )
                                            alertDiagnostics.take(3).forEach { msg ->
                                                Text(
                                                    text = "• $msg",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = TextSecondary
                                                )
                                            }
                                        }
                                    }
                                }
                                if (alertRules.isEmpty()) {
                                    V2EmptyState(
                                        icon = Icons.Default.NotificationsActive,
                                        title = "No Custom Trigger Rules",
                                        subtitle = "Monitor any Binance perpetual for Strong Long/Short, RSI extremes, or target price breakouts.",
                                        accentColor = BinanceGold,
                                        actionLabel = "+ Create Signal Rule",
                                        onAction = { showCreateRuleSheet = true }
                                    )
                                } else {
                                    alertRules.forEachIndexed { idx, rule ->
                                        AlertRuleRow(
                                            rule = rule,
                                            onToggle = { onToggleRule(rule.id) },
                                            onDelete = { onDeleteRule(rule.id) },
                                            onOpen = { onOpenChart(rule.symbol, rule.timeframe) }
                                        )
                                        if (idx < alertRules.lastIndex) {
                                            HorizontalDivider(
                                                color = TerminalBorder.copy(alpha = 0.55f),
                                                modifier = Modifier.padding(vertical = 8.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                else -> {
                    // Main Alert Controls Card
                    item(key = "monitor_controls", contentType = "monitor_card") {
                        Surface(
                            color = TerminalSurface,
                            border = BorderStroke(1.dp, TerminalHighlightBorder),
                            shape = CardShape,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                V2ToggleRow(
                                    title = "Background Real-Time Monitor",
                                    subtitle = if (alertPrefs.backgroundMonitorActive) {
                                        "Scanning ${botConfig.watchlist.size} pairs every ${botConfig.scanIntervalSeconds}s"
                                    } else {
                                        "Watches the market even when the app is closed"
                                    },
                                    checked = alertPrefs.backgroundMonitorActive,
                                    useGreen = true,
                                    testTag = "background_monitor_switch",
                                    onCheckedChange = { enabled ->
                                        if (!hasNotifPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                        }
                                        onToggleBackgroundMonitor(enabled)
                                    }
                                )

                                HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 8.dp))

                                V2ToggleRow(
                                    title = "Auto-Alert Watchlist Signals",
                                    subtitle = if (botConfig.analysisMode == AnalysisMode.HIGH_ACCURACY) {
                                        "Notify when High Accuracy confirms ≥${botConfig.highAccuracyScoreThreshold}/100"
                                    } else {
                                        "Push when watchlist pairs reach ≥${botConfig.minConfidencePct}%"
                                    },
                                    checked = alertPrefs.autoWatchlistAlerts,
                                    useGreen = true,
                                    testTag = "auto_watchlist_alerts_switch",
                                    onCheckedChange = { enabled ->
                                        onUpdateAlertPrefs { it.copy(autoWatchlistAlerts = enabled) }
                                    }
                                )

                                HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 8.dp))

                                V2ToggleRow(
                                    title = "Strong Signals Only",
                                    subtitle = "Skip standard LONG / SHORT alerts",
                                    checked = alertPrefs.strongSignalsOnly,
                                    useGreen = true,
                                    testTag = "strong_signals_only_switch",
                                    onCheckedChange = { enabled ->
                                        onUpdateAlertPrefs { it.copy(strongSignalsOnly = enabled) }
                                    }
                                )

                                HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 10.dp))

                                Text(
                                    text = "SIGNAL COOLDOWN",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        letterSpacing = 0.2.sp
                                    ),
                                    color = TextSecondary
                                )
                                Spacer(modifier = Modifier.height(7.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    listOf(5, 15, 30, 60).forEach { mins ->
                                        val active = alertPrefs.cooldownMinutes == mins
                                        Surface(
                                            color = if (active) Color(0xFF262626) else TerminalSurfaceHigh,
                                            border = BorderStroke(1.dp, if (active) Color(0x33FFFFFF) else TerminalBorder),
                                            shape = BadgeShape,
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .clip(BadgeShape)
                                                .clickable {
                                                    onUpdateAlertPrefs { it.copy(cooldownMinutes = mins) }
                                                }
                                        ) {
                                            Box(
                                                contentAlignment = Alignment.Center,
                                                modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp)
                                            ) {
                                                Text(
                                                    text = "${mins}m",
                                                    style = MaterialTheme.typography.labelMedium.copy(
                                                        fontSize = 12.sp,
                                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                                                    ),
                                                    color = if (active) TextPrimary else TextSecondary
                                                )
                                            }
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(13.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                        V2Badge(
                                            text = "☁ CLOUD PUSH (FCM • SUPABASE)",
                                            fgColor = if (fcmSyncState.isSynced) BullEmerald else VioletSignal
                                        )
                                        Spacer(modifier = Modifier.height(3.dp))
                                        Text(
                                            text = fcmSyncState.syncStatusMessage,
                                            style = MonoCaption.copy(fontSize = 10.5.sp),
                                            color = TextSecondary,
                                            maxLines = 1
                                        )
                                    }

                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        OutlinedButton(
                                            onClick = onSyncFcmToken,
                                            shape = ButtonShape,
                                            border = BorderStroke(1.dp, TerminalBorder),
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("sync_fcm_token_button")
                                        ) {
                                            Text("Sync", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                                        }

                                        OutlinedButton(
                                            onClick = {
                                                if (!hasNotifPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                                    permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                                } else {
                                                    onSendTestAlert()
                                                }
                                            },
                                            shape = ButtonShape,
                                            border = BorderStroke(1.dp, TerminalBorder),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("test_notification_button")
                                        ) {
                                            Text("Test Push", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Trade Lifecycle Alerts Card
                    item(key = "trade_lifecycle_alerts", contentType = "trade_alerts_config") {
                        TradeLifecycleAlertsConfigCard(
                            prefs = tradeNotifPrefs,
                            onUpdatePrefs = onUpdateTradeNotifPrefs
                        )
                    }
                }
            }
        }
    }

    if (showCreateRuleSheet) {
        CreateAlertRuleSheet(
            defaultSymbol = botConfig.selectedSymbol,
            defaultTimeframe = botConfig.timeframe,
            allPerpContracts = allPerpContracts,
            onCreate = { sym, tf, cond, target ->
                onCreateRule(sym, tf, cond, target)
                showCreateRuleSheet = false
            },
            onDismiss = { showCreateRuleSheet = false }
        )
    }
}

@Composable
private fun V2ToggleRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    useGreen: Boolean = true,
    testTag: String? = null,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontSize = 13.5.sp),
                color = TextPrimary
            )
            if (subtitle != null) {
                Spacer(modifier = Modifier.height(1.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                    color = TextSecondary
                )
            }
        }
        V2Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            useGreen = useGreen,
            modifier = if (testTag != null) Modifier.testTag(testTag) else Modifier
        )
    }
}

@Composable
private fun TradeLifecycleAlertsConfigCard(
    prefs: TradeNotificationPreferences,
    onUpdatePrefs: ((TradeNotificationPreferences) -> TradeNotificationPreferences) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    var advancedExpanded by remember { mutableStateOf(false) }
    var pendingDisableCategory by remember { mutableStateOf<NotificationPreferenceCategory?>(null) }

    val enabledCategoryCount = NotificationPreferenceCategory.entries.count { prefs.isCategoryEnabled(it) }

    pendingDisableCategory?.let { criticalCat ->
        AlertDialog(
            onDismissRequest = { pendingDisableCategory = null },
            icon = {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = "Critical notification warning",
                    tint = BearCrimson
                )
            },
            title = {
                Text(
                    text = "Disable ${criticalCat.title}?",
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary
                )
            },
            text = {
                Text(
                    text = "${criticalCat.title} protects live risk (${criticalCat.subtitle}). Disabling these alerts may cause you to miss critical entry, reversal, or stop-loss updates.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onUpdatePrefs { it.withCategoryEnabled(criticalCat, false) }
                        pendingDisableCategory = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BearCrimson),
                    modifier = Modifier.testTag("confirm_disable_critical_notif")
                ) {
                    Text("Disable Anyway", color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDisableCategory = null },
                    modifier = Modifier.testTag("cancel_disable_critical_notif")
                ) {
                    Text("Keep Enabled", color = BullEmerald, fontWeight = FontWeight.SemiBold)
                }
            },
            containerColor = TerminalSurfaceHigh
        )
    }

    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, TerminalHighlightBorder),
        shape = CardShape,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("trade_lifecycle_alerts_card")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .clickable { expanded = !expanded }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Notification Categories & Lifecycle Rules",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        V2Badge(
                            text = "$enabledCategoryCount/${NotificationPreferenceCategory.entries.size} GROUPS",
                            fgColor = BinanceGold
                        )
                        Icon(
                            imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (expanded) "Collapse" else "Expand",
                            tint = TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    V2Badge(
                        text = "APPROACHING ${prefs.approachingThresholdPct.toInt()}%",
                        fgColor = TextSecondary,
                        bgColor = TerminalSurfaceHigh,
                        borderColor = TerminalBorder
                    )
                    V2Badge(
                        text = "SL: ${if (prefs.useMarkPriceForStopLoss) "MARK" else "LAST"}",
                        fgColor = TextSecondary,
                        bgColor = TerminalSurfaceHigh,
                        borderColor = TerminalBorder
                    )
                    V2Badge(
                        text = "TP: ${prefs.targetPriceSource.label.uppercase()}",
                        fgColor = TextSecondary,
                        bgColor = TerminalSurfaceHigh,
                        borderColor = TerminalBorder
                    )
                    V2Badge(
                        text = "${prefs.enabledAlertTypes.size}/${TradeAlertType.entries.size} EVENTS",
                        fgColor = TextSecondary,
                        bgColor = TerminalSurfaceHigh,
                        borderColor = TerminalBorder
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f))
            Spacer(modifier = Modifier.height(8.dp))

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                NotificationPreferenceCategory.entries.forEach { category ->
                    val isEnabled = prefs.isCategoryEnabled(category)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = category.title,
                                    style = MaterialTheme.typography.titleSmall.copy(fontSize = 13.5.sp),
                                    color = TextPrimary
                                )
                                if (category.isCritical) {
                                    V2Badge(
                                        text = "CRITICAL",
                                        fgColor = if (isEnabled) BinanceGold else BearCrimson,
                                        bgColor = TerminalSurfaceHigh,
                                        borderColor = if (isEnabled) BinanceGold.copy(alpha = 0.45f) else BearCrimson.copy(alpha = 0.55f)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(1.dp))
                            Text(
                                text = category.subtitle,
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                color = TextSecondary
                            )
                        }
                        V2Switch(
                            checked = isEnabled,
                            onCheckedChange = { checked ->
                                if (!checked && category.isCritical) {
                                    pendingDisableCategory = category
                                } else {
                                    onUpdatePrefs { it.withCategoryEnabled(category, checked) }
                                }
                            },
                            useGreen = true,
                            modifier = Modifier.testTag("notif_cat_${category.name.lowercase()}")
                        )
                    }
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f))

                    Text("APPROACHING THRESHOLD (% ENTRY→LEVEL)", style = MonoCaption, color = TextSecondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(5.0, 10.0, 15.0, 20.0).forEach { pct ->
                            val active = prefs.approachingThresholdPct == pct
                            Surface(
                                color = if (active) Color(0xFF262626) else TerminalSurfaceHigh,
                                border = BorderStroke(1.dp, if (active) Color(0x33FFFFFF) else TerminalBorder),
                                shape = BadgeShape,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(BadgeShape)
                                    .clickable {
                                        onUpdatePrefs { it.copy(approachingThresholdPct = pct) }
                                    }
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                ) {
                                    Text(
                                        text = "${pct.toInt()}%",
                                        style = MonoCaption.copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium),
                                        color = if (active) TextPrimary else TextSecondary
                                    )
                                }
                            }
                        }
                    }

                    V2ToggleRow(
                        title = "Use Mark Price for Stop Loss",
                        subtitle = "Reduces wick false-trigger risk vs Last Price",
                        checked = prefs.useMarkPriceForStopLoss,
                        useGreen = true,
                        onCheckedChange = { useMark ->
                            onUpdatePrefs { it.copy(useMarkPriceForStopLoss = useMark) }
                        }
                    )

                    Text("TAKE PROFIT TRIGGER PRICE SOURCE", style = MonoCaption, color = TextSecondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TradePriceSource.entries.forEach { source ->
                            val active = prefs.targetPriceSource == source
                            Surface(
                                color = if (active) Color(0xFF262626) else TerminalSurfaceHigh,
                                border = BorderStroke(1.dp, if (active) Color(0x33FFFFFF) else TerminalBorder),
                                shape = BadgeShape,
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .clip(BadgeShape)
                                    .clickable { onUpdatePrefs { it.copy(targetPriceSource = source) } }
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 10.dp)) {
                                    Text(
                                        text = source.label,
                                        style = MonoCaption.copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium),
                                        color = if (active) TextPrimary else TextSecondary
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .clickable { advancedExpanded = !advancedExpanded }
                            .padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "GRANULAR EVENT CONTROLS (${prefs.enabledAlertTypes.size}/${TradeAlertType.entries.size})",
                            style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                            color = TextSecondary
                        )
                        Icon(
                            imageVector = if (advancedExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (advancedExpanded) "Hide granular event controls" else "Show granular event controls",
                            tint = TextSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }

                    AnimatedVisibility(visible = advancedExpanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            TradeAlertType.entries.forEach { type ->
                                val enabled = prefs.isEnabled(type)
                                V2ToggleRow(
                                    title = type.label,
                                    subtitle = type.description,
                                    checked = enabled,
                                    useGreen = true,
                                    onCheckedChange = { checked ->
                                        onUpdatePrefs { current ->
                                            val nextSet = if (checked) {
                                                current.enabledAlertTypes + type.name
                                            } else {
                                                current.enabledAlertTypes - type.name
                                            }
                                            current.copy(enabledAlertTypes = nextSet)
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlertRuleRow(
    rule: SignalAlertRule,
    onToggle: () -> Unit,
    onDelete: () -> Unit,
    onOpen: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clip(BadgeShape)
            .clickable { onOpen() }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CoinLogo(
                    symbol = rule.symbol,
                    size = 24.dp
                )
                Text(
                    text = rule.symbol,
                    style = MonoMetric.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold),
                    color = TextPrimary
                )
                V2Badge(
                    text = rule.timeframe.label,
                    fgColor = TextSecondary,
                    bgColor = TerminalSurfaceHigh,
                    borderColor = TerminalBorder
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            val condText = buildString {
                append(rule.condition.label)
                rule.targetPrice?.let { append(" ${formatPrice(it)}") }
            }
            Text(
                text = condText,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                color = TextSecondary
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            V2Switch(
                checked = rule.enabled,
                onCheckedChange = { onToggle() },
                useGreen = true
            )
            IconButton(
                onClick = onDelete,
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = "Delete rule for ${rule.symbol}",
                    tint = BearCrimson,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun TriggeredAlertLogRow(
    event: TriggeredAlertEvent,
    onClick: () -> Unit
) {
    val parts = remember(event.symbol) { splitPerpSymbol(event.symbol) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clip(BadgeShape)
            .clickable { onClick() }
            .padding(vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = formatClockTime(event.triggeredAtMillis),
                style = MonoCaption.copy(fontSize = 11.5.sp),
                color = TextSecondary
            )
            CoinLogo(
                symbol = event.symbol,
                size = 24.dp
            )
            Text(
                text = "${parts.first}/${parts.second}",
                style = MaterialTheme.typography.titleSmall.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Bold),
                color = TextPrimary
            )
            SignalBadge(direction = event.direction, compact = false, filled = true)
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = Timeframe.fromCode(event.timeframeCode).label,
                style = MonoCaption.copy(fontSize = 11.sp),
                color = TextMuted
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = buildAnnotatedString {
                withStyle(SpanStyle(color = TextSecondary)) { append("Entry ") }
                withStyle(SpanStyle(color = TextPrimary)) { append(formatPrice(event.triggerPrice)) }
                withStyle(SpanStyle(color = TextSecondary)) { append(" · SL ") }
                withStyle(SpanStyle(color = BearCrimson)) { append(formatPrice(event.stopLoss)) }
                withStyle(SpanStyle(color = TextSecondary)) { append(" · TP1 ") }
                withStyle(SpanStyle(color = BullEmerald)) { append(formatPrice(event.takeProfit1)) }
            },
            style = MonoCaption.copy(fontSize = 11.5.sp)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CreateAlertRuleSheet(
    defaultSymbol: String,
    defaultTimeframe: Timeframe,
    allPerpContracts: List<PerpContractInfo>,
    onCreate: (String, Timeframe, AlertTriggerCondition, Double?) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedSymbol by remember { mutableStateOf(defaultSymbol) }
    var selectedTimeframe by remember { mutableStateOf(defaultTimeframe) }
    var selectedCondition by remember { mutableStateOf(AlertTriggerCondition.STRONG_LONG) }
    var targetPriceInput by remember { mutableStateOf("") }
    var showPairPicker by remember { mutableStateOf(false) }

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
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            V2SheetTopBar(
                title = "Create Signal Push Rule",
                subtitle = "Real-time trigger monitored across Binance Futures",
                onDismiss = onDismiss
            )

            Surface(
                color = TerminalSurface,
                border = BorderStroke(1.dp, TerminalHighlightBorder),
                shape = CardShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .clip(CardShape)
                    .clickable { showPairPicker = true }
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CoinLogo(
                            symbol = selectedSymbol,
                            size = 24.dp
                        )
                        Column {
                            Text("Monitored Asset", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
                            Text(selectedSymbol, style = MaterialTheme.typography.titleMedium, color = BinanceGold)
                        }
                    }
                    Text("Change", style = MonoMetric, color = InfoCyan)
                }
            }

            Text("TIMEFRAME", style = MonoCaption, color = TextSecondary)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Timeframe.entries.forEach { tf ->
                    val active = tf == selectedTimeframe
                    Surface(
                        color = if (active) Color(0xFF262626) else TerminalSurfaceHigh,
                        border = BorderStroke(1.dp, if (active) Color(0x33FFFFFF) else TerminalBorder),
                        shape = BadgeShape,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(BadgeShape)
                            .clickable { selectedTimeframe = tf }
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = tf.label,
                                style = MonoMetric,
                                color = if (active) TextPrimary else TextSecondary
                            )
                        }
                    }
                }
            }

            Text("TRIGGER CONDITION", style = MonoCaption, color = TextSecondary)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AlertTriggerCondition.entries.chunked(2).forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        rowItems.forEach { cond ->
                            val active = cond == selectedCondition
                            Surface(
                                color = if (active) BullEmeraldContainer else TerminalSurfaceHigh,
                                border = BorderStroke(1.dp, if (active) BullEmerald else TerminalBorder),
                                shape = TileShape,
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .clip(TileShape)
                                    .clickable { selectedCondition = cond }
                            ) {
                                Box(
                                    contentAlignment = Alignment.CenterStart,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp)
                                ) {
                                    Text(
                                        text = cond.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (active) BullEmerald else TextSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (selectedCondition.requiresTargetPrice) {
                OutlinedTextField(
                    value = targetPriceInput,
                    onValueChange = { targetPriceInput = it },
                    singleLine = true,
                    label = { Text("Target Price (USDT)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color(0x40FFFFFF),
                        unfocusedBorderColor = TerminalBorder,
                        focusedContainerColor = TerminalSurfaceHigh,
                        unfocusedContainerColor = TerminalSurfaceHigh,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    ),
                    shape = TileShape,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            val parsedTarget = targetPriceInput.toDoubleOrNull()
            val isValid = !selectedCondition.requiresTargetPrice || (parsedTarget != null && parsedTarget > 0.0)

            Button(
                onClick = { onCreate(selectedSymbol, selectedTimeframe, selectedCondition, parsedTarget) },
                enabled = isValid,
                shape = ButtonShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = TextPrimary,
                    contentColor = ObsidianBg
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("confirm_create_rule_button")
            ) {
                Text("Activate Real-Time Alert", fontWeight = FontWeight.SemiBold)
            }
        }
    }

    if (showPairPicker) {
        PairPickerSheet(
            title = "Choose Binance Perpetual",
            availableContracts = allPerpContracts,
            selectedOrWatchlistPairs = setOf(selectedSymbol),
            isAddMode = false,
            onSelectPair = { selectedSymbol = it },
            onDismiss = { showPairPicker = false }
        )
    }
}

@Composable
private fun CloudSignalsFeedCard(
    cloudSignals: List<CloudTradingSignalDto>,
    latestCycle: CloudScannerCycleDto?,
    healthSummary: CloudScannerHealthSummaryDto?,
    isLoading: Boolean,
    errorMessage: String?,
    onRefresh: () -> Unit,
    onOpenChart: (String, Timeframe) -> Unit
) {
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }

    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(15_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    val healthStatus = healthSummary?.healthStatus?.uppercase(java.util.Locale.US)?.takeIf { it.isNotBlank() }
    val healthColor = when (healthStatus) {
        "HEALTHY", "COMPLETED", "OK" -> BullEmerald
        "RUNNING", "PROCESSING", "DEGRADED", "STALLED" -> BinanceGold
        "FAILED" -> BearCrimson
        else -> InfoCyan
    }

    val liveSignals = remember(cloudSignals, nowMs) {
        cloudSignals.filter { it.isLiveActive(nowMs) }
    }
    val expiredSignals = remember(cloudSignals, nowMs) {
        cloudSignals.filter { !it.isLiveActive(nowMs) }
    }

    var expiredExpanded by remember { mutableStateOf(false) }

    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, if (errorMessage != null || healthStatus == "FAILED") BearCrimson.copy(alpha = 0.55f) else TerminalHighlightBorder),
        shape = CardShape,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cloud_signals_feed_card")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = stringResource(R.string.cloud_signals_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary
                    )
                    val subtitleText = when {
                        healthSummary != null -> "Health $healthStatus • ${healthSummary.completedBatches}/${healthSummary.totalBatches} batches • ${healthSummary.activeSymbolCount} perps"
                        latestCycle != null -> "Cycle ${latestCycle.status} • ${latestCycle.completedSymbols}/${latestCycle.totalSymbols} pairs"
                        else -> null
                    }
                    subtitleText?.let { sub ->
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = sub,
                            style = MonoCaption.copy(fontSize = 11.sp),
                            color = TextSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (healthStatus != null) {
                        V2Badge(
                            text = healthStatus,
                            fgColor = healthColor,
                            bgColor = healthColor.copy(alpha = 0.14f),
                            borderColor = healthColor.copy(alpha = 0.45f),
                            modifier = Modifier.testTag("alerts_cloud_health_card")
                        )
                    }
                    V2Badge(
                        text = when {
                            isLoading -> "SYNCING"
                            errorMessage != null && cloudSignals.isEmpty() -> "SETUP"
                            else -> "${liveSignals.size} LIVE"
                        },
                        fgColor = when {
                            errorMessage != null && cloudSignals.isEmpty() -> BearCrimson
                            liveSignals.isNotEmpty() -> BullEmerald
                            else -> TextSecondary
                        },
                        bgColor = TerminalSurfaceHigh,
                        borderColor = TerminalBorder
                    )
                    IconButton(
                        onClick = onRefresh,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("alerts_refresh_cloud_signals_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.cloud_scanner_refresh_desc),
                            tint = BinanceGold,
                            modifier = Modifier.size(18.dp)
                        )
                    }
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
                        text = "PAIRS ${healthSummary.completedSymbols}/${healthSummary.totalSymbols}",
                        fgColor = if (healthSummary.failedSymbols > 0) BinanceGold else BullEmerald,
                        bgColor = TerminalSurfaceHigh,
                        borderColor = TerminalBorder
                    )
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

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f))
            Spacer(modifier = Modifier.height(10.dp))

            // LIVE SIGNALS SECTION
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("live_signals_section"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "ACTIVE LIVE SIGNALS (${liveSignals.size})",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = BullEmerald
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            if (errorMessage != null && cloudSignals.isEmpty()) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = BearCrimson
                )
            } else if (liveSignals.isEmpty()) {
                Text(
                    text = stringResource(R.string.cloud_signals_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            } else {
                liveSignals.forEachIndexed { idx, sig ->
                    val isLong = sig.direction.contains("LONG", ignoreCase = true)
                    val direction = if (isLong) SignalDirection.STRONG_LONG else SignalDirection.STRONG_SHORT
                    val parts = splitPerpSymbol(sig.symbol)
                    val remainingMs = (sig.expiresAtMs - nowMs).coerceAtLeast(0L)
                    val remainingMin = remainingMs / 60_000L
                    val countdownStr = if (remainingMin > 0) "${remainingMin}m left" else "< 1m left"

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .clip(BadgeShape)
                            .clickable {
                                onOpenChart(sig.symbol, Timeframe.fromCode(sig.entryTimeframe))
                            }
                            .padding(vertical = 4.dp)
                            .testTag("alerts_cloud_signal_${sig.signalId}")
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val signalTimeMs = if (sig.candleConfirmationTimeMs > 0L) sig.candleConfirmationTimeMs else {
                                runCatching { java.time.Instant.parse(sig.createdAt).toEpochMilli() }.getOrDefault(0L)
                            }
                            if (signalTimeMs > 0L) {
                                Text(
                                    text = formatClockTime(signalTimeMs),
                                    style = MonoCaption.copy(fontSize = 11.5.sp),
                                    color = TextSecondary
                                )
                            }
                            CoinLogo(symbol = sig.symbol, size = 24.dp)
                            Text(
                                text = "${parts.first}/${parts.second}",
                                style = MaterialTheme.typography.titleSmall.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Bold),
                                color = TextPrimary
                            )
                            SignalBadge(direction = direction, compact = true, filled = true)
                            V2Badge(
                                text = "${sig.confidenceScore}/100",
                                fgColor = BinanceGold,
                                bgColor = BinanceGold.copy(alpha = 0.14f),
                                borderColor = BinanceGold.copy(alpha = 0.45f)
                            )
                            com.example.ui.components.InstitutionalAiStatusBadge(signal = sig)
                            V2Badge(
                                text = countdownStr,
                                fgColor = InfoCyan,
                                bgColor = TerminalSurfaceHigh,
                                borderColor = InfoCyan.copy(alpha = 0.45f)
                            )
                            Spacer(modifier = Modifier.weight(1f))
                            Text(
                                text = sig.entryTimeframe,
                                style = MonoCaption.copy(fontSize = 11.sp),
                                color = TextMuted
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = buildAnnotatedString {
                                withStyle(SpanStyle(color = TextSecondary)) { append("Entry ") }
                                withStyle(SpanStyle(color = TextPrimary)) { append(formatPrice(sig.entryPrice)) }
                                withStyle(SpanStyle(color = TextSecondary)) { append(" · SL ") }
                                withStyle(SpanStyle(color = BearCrimson)) { append(formatPrice(sig.stopLoss)) }
                                withStyle(SpanStyle(color = TextSecondary)) { append(" · TP1 ") }
                                withStyle(SpanStyle(color = BullEmerald)) { append(formatPrice(sig.tp1)) }
                            },
                            style = MonoCaption.copy(fontSize = 11.5.sp)
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        com.example.ui.components.InstitutionalAiReviewPanel(
                            signal = sig,
                            initiallyExpanded = false
                        )
                    }
                    if (idx < liveSignals.lastIndex) {
                        HorizontalDivider(
                            color = TerminalBorder.copy(alpha = 0.55f),
                            modifier = Modifier.padding(vertical = 6.dp)
                        )
                    }
                }
            }

            // EXPIRED / ARCHIVED SIGNALS ACCORDION
            if (expiredSignals.isNotEmpty()) {
                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider(color = TerminalBorder.copy(alpha = 0.55f))
                Spacer(modifier = Modifier.height(10.dp))

                Surface(
                    color = TerminalSurfaceHigh,
                    border = BorderStroke(1.dp, TerminalBorder),
                    shape = BadgeShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .clip(BadgeShape)
                        .clickable { expiredExpanded = !expiredExpanded }
                        .testTag("expired_signals_toggle")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "EXPIRED & ARCHIVED SIGNALS",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = TextSecondary
                            )
                            V2Badge(
                                text = "${expiredSignals.size}",
                                fgColor = TextSecondary,
                                bgColor = TerminalSurface,
                                borderColor = TerminalBorder
                            )
                        }
                        Icon(
                            imageVector = if (expiredExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (expiredExpanded) "Collapse Expired Archive" else "Expand Expired Archive",
                            tint = TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                AnimatedVisibility(visible = expiredExpanded) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp)
                            .testTag("expired_signals_section"),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        expiredSignals.forEachIndexed { idx, sig ->
                            val isLong = sig.direction.contains("LONG", ignoreCase = true)
                            val direction = if (isLong) SignalDirection.STRONG_LONG else SignalDirection.STRONG_SHORT
                            val parts = splitPerpSymbol(sig.symbol)
                            val badgeLabel = sig.lifecycleStatus?.uppercase()?.takeIf { it.isNotBlank() } ?: "EXPIRED"

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(BadgeShape)
                                    .clickable {
                                        onOpenChart(sig.symbol, Timeframe.fromCode(sig.entryTimeframe))
                                    }
                                    .background(ObsidianBg.copy(alpha = 0.4f))
                                    .padding(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    val signalTimeMs = if (sig.candleConfirmationTimeMs > 0L) sig.candleConfirmationTimeMs else {
                                        runCatching { java.time.Instant.parse(sig.createdAt).toEpochMilli() }.getOrDefault(0L)
                                    }
                                    if (signalTimeMs > 0L) {
                                        Text(
                                            text = formatClockTime(signalTimeMs),
                                            style = MonoCaption.copy(fontSize = 11.5.sp),
                                            color = TextSecondary
                                        )
                                    }
                                    CoinLogo(symbol = sig.symbol, size = 22.dp)
                                    Text(
                                        text = "${parts.first}/${parts.second}",
                                        style = MaterialTheme.typography.titleSmall.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold),
                                        color = TextSecondary
                                    )
                                    SignalBadge(direction = direction, compact = true, filled = false)
                                    V2Badge(
                                        text = badgeLabel,
                                        fgColor = BinanceGold,
                                        bgColor = TerminalSurfaceHigh,
                                        borderColor = BinanceGold.copy(alpha = 0.45f)
                                    )
                                    Spacer(modifier = Modifier.weight(1f))
                                    Text(
                                        text = sig.entryTimeframe,
                                        style = MonoCaption.copy(fontSize = 11.sp),
                                        color = TextMuted
                                    )
                                }
                                Spacer(modifier = Modifier.height(3.dp))
                                Text(
                                    text = buildAnnotatedString {
                                        withStyle(SpanStyle(color = TextSecondary)) { append("Entry ") }
                                        withStyle(SpanStyle(color = TextSecondary)) { append(formatPrice(sig.entryPrice)) }
                                        withStyle(SpanStyle(color = TextSecondary)) { append(" · SL ") }
                                        withStyle(SpanStyle(color = TextSecondary)) { append(formatPrice(sig.stopLoss)) }
                                        withStyle(SpanStyle(color = TextSecondary)) { append(" · TP1 ") }
                                        withStyle(SpanStyle(color = TextSecondary)) { append(formatPrice(sig.tp1)) }
                                    },
                                    style = MonoCaption.copy(fontSize = 11.sp)
                                )
                            }
                            if (idx < expiredSignals.lastIndex) {
                                HorizontalDivider(
                                    color = TerminalBorder.copy(alpha = 0.35f),
                                    modifier = Modifier.padding(vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

