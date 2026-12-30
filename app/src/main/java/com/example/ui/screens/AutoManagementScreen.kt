package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.AutoExchangeEnvironment
import com.example.model.AutoExchangeId
import com.example.model.AutoManagementDashboardState
import com.example.model.AutoManagementSettings
import com.example.model.ManagedPositionItem
import com.example.model.ManagementAuditLogEntry
import com.example.model.SavedBotConfigCredential
import com.example.ui.components.CoinLogo
import com.example.ui.components.V2Badge
import com.example.ui.components.V2EmptyState
import com.example.ui.components.V2GlassCard
import com.example.ui.components.V2LiveDot
import com.example.ui.components.V2SectionTitle
import com.example.ui.components.V2SegmentedControl
import com.example.ui.components.V2StatGrid
import com.example.ui.components.V2Switch
import com.example.ui.components.formatPrice
import com.example.ui.components.splitPerpSymbol
import com.example.ui.theme.BadgeShape
import com.example.ui.theme.BearCrimson
import com.example.ui.theme.BearCrimsonContainer
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BinanceGoldContainer
import com.example.ui.theme.BullEmerald
import com.example.ui.theme.BullEmeraldContainer
import com.example.ui.theme.ButtonShape
import com.example.ui.theme.DeepNavyCanvas
import com.example.ui.theme.InfoCyan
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
import java.util.Locale

private val TRAILING_MODES = listOf("ATR", "SWING", "HYBRID")

@Composable
fun AutoManagementScreen(
    state: AutoManagementDashboardState,
    isSignedIn: Boolean,
    hasLegacyBybitCredentialsOnDevice: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onReconcileNow: () -> Unit,
    onUpdateGlobal: (Boolean) -> Unit,
    onUpdateBinance: (Boolean) -> Unit,
    onUpdateBybit: (Boolean) -> Unit,
    onTogglePosition: (String, Boolean) -> Unit,
    onEmergencyStop: () -> Unit,
    onResetEmergencyStop: () -> Unit,
    onSaveCredentials: (
        exchange: AutoExchangeId,
        environment: AutoExchangeEnvironment,
        apiKey: String,
        apiSecret: String,
        tradeOnlyConfirmed: Boolean,
        withdrawalsDisabledConfirmed: Boolean,
        ipWhitelistAck: Boolean,
        migratedFromDevice: Boolean
    ) -> Unit,
    onMigrateLegacyBybit: () -> Unit,
    onOpenAccountSheet: () -> Unit,
    modifier: Modifier = Modifier,
    savedBotConfigCredentials: List<SavedBotConfigCredential> = emptyList(),
    onUpdateTrailingMode: (String) -> Unit = {}
) {
    BackHandler(onBack = onBack)

    var showEmergencyConfirm by remember { mutableStateOf(false) }
    var credentialDialogExchange by remember { mutableStateOf<AutoExchangeId?>(null) }
    var preselectedCredential by remember { mutableStateOf<SavedBotConfigCredential?>(null) }
    var selectedSection by remember { mutableIntStateOf(0) }

    val openPositions = remember(state.positions) { state.openPositions }
    val closedPositions = remember(state.positions) { state.closedPositions }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .testTag("auto_management_screen"),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 860.dp)
        ) {
            // Clean coss.com/ui Top Bar
            Surface(color = ObsidianBg) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            IconButton(
                                onClick = onBack,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("auto_mgmt_back_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                    tint = TextPrimary
                                )
                            }
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 8.dp)
                            ) {
                                Text(
                                    text = "Auto Management",
                                    style = MaterialTheme.typography.titleLarge.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        letterSpacing = (-0.3).sp
                                    ),
                                    color = TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "Binance · Bybit Dual Execution",
                                    style = MonoCaption,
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
                            val envColor = when (state.settings.environment) {
                                AutoExchangeEnvironment.LIVE -> BearCrimson
                                AutoExchangeEnvironment.DEMO -> InfoCyan
                                AutoExchangeEnvironment.TESTNET -> BinanceGold
                            }
                            V2Badge(
                                text = state.settings.environment.label,
                                fgColor = envColor,
                                shape = PillShape
                            )
                            IconButton(
                                onClick = onRefresh,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("auto_mgmt_refresh_button")
                            ) {
                                if (state.isLoading || state.isReconciling) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        color = TextPrimary,
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = "Refresh",
                                        tint = TextPrimary
                                    )
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = TerminalBorder, thickness = 1.dp)
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (!isSignedIn) {
                    item {
                        V2GlassCard(borderColor = BinanceGold.copy(alpha = 0.45f)) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(Icons.Default.Lock, contentDescription = null, tint = BinanceGold)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            "Sign In Required",
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = TextPrimary
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            "Cloud Auto Position Management isolates open positions and encrypted API keys per account.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = TextSecondary
                                        )
                                    }
                                }
                                Button(
                                    onClick = onOpenAccountSheet,
                                    shape = ButtonShape,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = TextPrimary,
                                        contentColor = ObsidianBg
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .minimumInteractiveComponentSize()
                                        .testTag("auto_mgmt_sign_in_btn")
                                ) {
                                    Text("Sign In / Create Account", fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }

                // Inline status & error feedback
                state.errorMessage?.let { err ->
                    item {
                        Surface(
                            color = BearCrimsonContainer,
                            shape = TileShape,
                            border = BorderStroke(1.dp, BearCrimson.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = BearCrimson,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }

                state.statusMessage?.let { msg ->
                    item {
                        Surface(
                            color = BullEmeraldContainer,
                            shape = TileShape,
                            border = BorderStroke(1.dp, BullEmerald.copy(alpha = 0.4f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = BullEmerald,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }

                // Emergency Stop Strip (coss hairline card)
                item {
                    V2GlassCard(
                        borderColor = if (state.settings.emergencyStop) BearCrimson.copy(alpha = 0.6f) else TerminalBorder
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 10.dp)
                            ) {
                                Surface(
                                    color = BearCrimsonContainer,
                                    border = BorderStroke(1.dp, BearCrimson.copy(alpha = 0.35f)),
                                    shape = TileShape,
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = if (state.settings.emergencyStop) Icons.Default.Warning else Icons.Default.Block,
                                            contentDescription = null,
                                            tint = BearCrimson,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                Column {
                                    Text(
                                        text = if (state.settings.emergencyStop) "Emergency Stop Active" else "Emergency Stop",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (state.settings.emergencyStop) BearCrimson else TextPrimary
                                    )
                                    Text(
                                        text = "Halts new automation while keeping exchange SL/TP intact.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = TextSecondary
                                    )
                                }
                            }
                            if (state.settings.emergencyStop) {
                                OutlinedButton(
                                    onClick = onResetEmergencyStop,
                                    enabled = !state.isMutating && isSignedIn,
                                    border = BorderStroke(1.dp, BinanceGold.copy(alpha = 0.7f)),
                                    shape = ButtonShape,
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("auto_mgmt_reset_estop")
                                ) {
                                    Text("Reset", color = BinanceGold, fontWeight = FontWeight.SemiBold)
                                }
                            } else {
                                Button(
                                    onClick = { showEmergencyConfirm = true },
                                    enabled = !state.isMutating && isSignedIn,
                                    shape = ButtonShape,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = BearCrimson,
                                        contentColor = Color.White
                                    ),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("auto_mgmt_estop_btn")
                                ) {
                                    Text("STOP", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }

                // Engine Controls & Strategy Card
                item {
                    V2GlassCard(
                        borderColor = if (state.settings.globalEnabled) BullEmerald.copy(alpha = 0.38f) else TerminalBorder
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text(
                                        text = "Execution Engine",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = TextPrimary
                                    )
                                    Text(
                                        text = "TP Split ${state.settings.tp1Pct.toInt()}/${state.settings.tp2Pct.toInt()}/${state.settings.tp3Pct.toInt()}/${state.settings.runnerPct.toInt()}% • Trend SL/TP Sync",
                                        style = MonoCaption,
                                        color = TextMuted
                                    )
                                }
                                val isLiveEngine = state.settings.globalEnabled && !state.settings.emergencyStop
                                V2Badge(
                                    text = if (isLiveEngine) "ARMED" else "STANDBY",
                                    fgColor = if (isLiveEngine) BullEmerald else TextSecondary,
                                    shape = PillShape
                                )
                            }

                            HorizontalDivider(color = TerminalBorder)

                            MasterSwitchRow(
                                title = "Global Auto Management",
                                subtitle = "Authorizes auto SL placement, trend TP/SL shifts, break-even & trailing.",
                                checked = state.settings.globalEnabled,
                                enabled = isSignedIn && !state.isMutating && !state.settings.emergencyStop,
                                onCheckedChange = onUpdateGlobal,
                                tag = "switch_global_auto"
                            )

                            HorizontalDivider(color = TerminalBorder.copy(alpha = 0.6f))

                            MasterSwitchRow(
                                title = "Binance USDⓈ-M",
                                subtitle = formatExchangeSubtitle(
                                    state.connectionStatusFor(AutoExchangeId.BINANCE),
                                    state.maskedKeyFor(AutoExchangeId.BINANCE)
                                ),
                                checked = state.settings.binanceEnabled,
                                enabled = isSignedIn && !state.isMutating && !state.settings.emergencyStop,
                                onCheckedChange = onUpdateBinance,
                                tag = "switch_binance_auto"
                            )

                            HorizontalDivider(color = TerminalBorder.copy(alpha = 0.6f))

                            MasterSwitchRow(
                                title = "Bybit V5 Linear",
                                subtitle = formatExchangeSubtitle(
                                    state.connectionStatusFor(AutoExchangeId.BYBIT),
                                    state.maskedKeyFor(AutoExchangeId.BYBIT)
                                ),
                                checked = state.settings.bybitEnabled,
                                enabled = isSignedIn && !state.isMutating && !state.settings.emergencyStop,
                                onCheckedChange = onUpdateBybit,
                                tag = "switch_bybit_auto"
                            )

                            HorizontalDivider(color = TerminalBorder.copy(alpha = 0.6f))

                            // Trailing Strategy Selector
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Trailing & Trend Mode",
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                                        color = TextPrimary
                                    )
                                    Text(
                                        text = "BE @ ${String.format(Locale.US, "%.1f", state.settings.breakEvenTriggerR)}R",
                                        style = MonoCaption,
                                        color = TextSecondary
                                    )
                                }
                                val currentModeIdx = TRAILING_MODES.indexOfFirst {
                                    it.equals(state.settings.trailingMode, ignoreCase = true)
                                }.let { if (it >= 0) it else 2 }
                                V2SegmentedControl(
                                    options = TRAILING_MODES,
                                    selectedIndex = currentModeIdx,
                                    onSelect = { idx ->
                                        if (isSignedIn && !state.isMutating) {
                                            onUpdateTrailingMode(TRAILING_MODES[idx])
                                        }
                                    },
                                    testTagPrefix = "seg_trailing_mode"
                                )
                            }

                            Spacer(modifier = Modifier.height(2.dp))

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                OutlinedButton(
                                    onClick = { credentialDialogExchange = AutoExchangeId.BINANCE },
                                    enabled = isSignedIn,
                                    shape = ButtonShape,
                                    border = BorderStroke(1.dp, TerminalBorder),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .minimumInteractiveComponentSize()
                                        .testTag("btn_setup_binance_key")
                                ) {
                                    Text(
                                        "Binance Key",
                                        color = TextPrimary,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                OutlinedButton(
                                    onClick = { credentialDialogExchange = AutoExchangeId.BYBIT },
                                    enabled = isSignedIn,
                                    shape = ButtonShape,
                                    border = BorderStroke(1.dp, TerminalBorder),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .minimumInteractiveComponentSize()
                                        .testTag("btn_setup_bybit_key")
                                ) {
                                    Text(
                                        "Bybit Key",
                                        color = TextPrimary,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Button(
                                    onClick = onReconcileNow,
                                    enabled = isSignedIn && !state.isReconciling,
                                    shape = ButtonShape,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = TextPrimary,
                                        contentColor = ObsidianBg
                                    ),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                    modifier = Modifier
                                        .weight(0.95f)
                                        .minimumInteractiveComponentSize()
                                        .testTag("btn_reconcile_positions")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Sync,
                                        contentDescription = null,
                                        tint = ObsidianBg,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        if (state.isReconciling) "Sync…" else "Sync",
                                        color = ObsidianBg,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }

                // Saved Bot Config Credential Picker / Legacy Migration
                if (savedBotConfigCredentials.isNotEmpty()) {
                    item {
                        V2GlassCard(borderColor = BinanceGold.copy(alpha = 0.35f)) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Default.Security, contentDescription = null, tint = BinanceGold, modifier = Modifier.size(17.dp))
                                    Text(
                                        text = "Use Saved Bot Config Credentials",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = TextPrimary
                                    )
                                }
                                Text(
                                    text = "Select an API key already configured in Bot Config to verify and encrypt it server-side.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                                savedBotConfigCredentials.forEach { saved ->
                                    Surface(
                                        color = TerminalSurface,
                                        shape = TileShape,
                                        border = BorderStroke(1.dp, TerminalBorder),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .padding(end = 8.dp)
                                            ) {
                                                Text(
                                                    text = saved.label,
                                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                                    color = TextPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = "${saved.maskedKey} · ${saved.environment.label}",
                                                    style = MonoCaption,
                                                    color = TextSecondary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            OutlinedButton(
                                                onClick = {
                                                    preselectedCredential = saved
                                                    credentialDialogExchange = saved.exchange
                                                },
                                                enabled = isSignedIn && !state.isMutating,
                                                shape = ButtonShape,
                                                border = BorderStroke(1.dp, TerminalBorder),
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("use_bot_config_cred_${saved.exchangeType.lowercase(Locale.US)}")
                                            ) {
                                                Text("Select", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else if (hasLegacyBybitCredentialsOnDevice) {
                    item {
                        V2GlassCard(borderColor = BinanceGold.copy(alpha = 0.35f)) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(Icons.Default.Security, contentDescription = null, tint = BinanceGold, modifier = Modifier.size(17.dp))
                                    Text(
                                        "On-Device Exchange Key Detected",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = TextPrimary
                                    )
                                }
                                Text(
                                    "Migrate your saved key to server-side encrypted storage (trade-only) for background position monitoring.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                                OutlinedButton(
                                    onClick = onMigrateLegacyBybit,
                                    enabled = isSignedIn && !state.isMutating,
                                    shape = ButtonShape,
                                    border = BorderStroke(1.dp, BinanceGold.copy(alpha = 0.5f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .minimumInteractiveComponentSize()
                                        .testTag("btn_migrate_legacy_bybit")
                                ) {
                                    Text("Migrate Key Safely to Server", color = BinanceGold, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }

                // Clean coss Section Switcher: Open | Closed | Activity
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        V2SectionTitle(
                            title = "Positions & Execution",
                            subtitle = if (state.isReconciling) "Syncing live exchange state & trend targets…" else "Open positions are strictly separated from closed history"
                        )
                        V2SegmentedControl(
                            options = listOf(
                                "Open (${openPositions.size})",
                                "Closed (${closedPositions.size})",
                                "Activity (${state.auditLogs.size})"
                            ),
                            selectedIndex = selectedSection,
                            onSelect = { selectedSection = it },
                            testTagPrefix = "seg_auto_mgmt_section"
                        )
                    }
                }

                when (selectedSection) {
                    0 -> {
                        if (openPositions.isEmpty()) {
                            item {
                                V2EmptyState(
                                    icon = Icons.Default.TrendingUp,
                                    title = if (state.isReconciling) "Syncing Exchange Positions…" else "No Open Exchange Positions",
                                    subtitle = if (closedPositions.isNotEmpty()) {
                                        "All previous trades are closed (${closedPositions.size} in Closed tab). Open a position on Bybit/Binance and tap Sync."
                                    } else {
                                        "Auto Management tracks live open positions on your connected Bybit or Binance account. Tap Sync after opening a position."
                                    },
                                    accentColor = BullEmerald,
                                    actionLabel = if (isSignedIn && !state.isReconciling) "Sync Exchange Positions" else null,
                                    onAction = if (isSignedIn && !state.isReconciling) onReconcileNow else null
                                )
                            }
                        } else {
                            items(openPositions, key = { it.positionKey }) { pos ->
                                OpenManagedPositionCard(
                                    item = pos,
                                    settings = state.settings,
                                    switchEnabled = isSignedIn && !state.isMutating && !state.settings.emergencyStop,
                                    onToggle = { enabled -> onTogglePosition(pos.positionKey, enabled) }
                                )
                            }
                        }
                    }

                    1 -> {
                        if (closedPositions.isEmpty()) {
                            item {
                                V2EmptyState(
                                    icon = Icons.Default.History,
                                    title = "No Closed Positions Yet",
                                    subtitle = "Completed positions closed via TP, Stop Loss, or manual exit appear here with stale PnL cleared.",
                                    accentColor = TextSecondary
                                )
                            }
                        } else {
                            items(closedPositions, key = { it.positionKey }) { pos ->
                                ClosedManagedPositionCard(item = pos)
                            }
                        }
                    }

                    else -> {
                        item {
                            ExternalAiStatusCard(state)
                        }
                        if (state.auditLogs.isEmpty()) {
                            item {
                                V2EmptyState(
                                    icon = Icons.Default.CheckCircle,
                                    title = "No Audit Events Yet",
                                    subtitle = "Verified SL placements, trend-adaptive TP updates, break-even moves, and partial closes are logged here.",
                                    accentColor = InfoCyan
                                )
                            }
                        } else {
                            items(state.auditLogs.take(25), key = { it.id }) { log ->
                                AuditLogRow(log)
                            }
                        }
                    }
                }

                item { Spacer(modifier = Modifier.height(24.dp)) }
            }
        }
    }

    if (showEmergencyConfirm) {
        AlertDialog(
            onDismissRequest = { showEmergencyConfirm = false },
            containerColor = TerminalSurfaceHigh,
            title = { Text("Activate Emergency Stop?", color = BearCrimson, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "All Global, Exchange, and per-position Auto Management switches will be forced OFF immediately. Existing exchange stop-loss and take-profit orders remain protected.",
                    color = TextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showEmergencyConfirm = false
                        onEmergencyStop()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BearCrimson, contentColor = Color.White)
                ) {
                    Text("STOP NOW", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showEmergencyConfirm = false }) {
                    Text("Cancel", color = TextSecondary)
                }
            }
        )
    }

    credentialDialogExchange?.let { ex ->
        val matchingSaved = remember(savedBotConfigCredentials, ex) {
            savedBotConfigCredentials.filter { it.exchange == ex }
        }
        val initialCred = preselectedCredential?.takeIf { it.exchange == ex }
        ServerCredentialDialog(
            exchange = ex,
            defaultEnv = initialCred?.environment ?: state.settings.environment,
            savedOptions = matchingSaved,
            initialSelected = initialCred,
            onDismiss = {
                credentialDialogExchange = null
                preselectedCredential = null
            },
            onSubmit = { env, key, secret, tradeOnly, noWithdraw, ipAck, migrated ->
                credentialDialogExchange = null
                preselectedCredential = null
                onSaveCredentials(ex, env, key, secret, tradeOnly, noWithdraw, ipAck, migrated)
            }
        )
    }
}

@Composable
private fun MasterSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = TextPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        V2Switch(
            checked = checked,
            onCheckedChange = { if (enabled) onCheckedChange(it) },
            useGreen = true,
            contentDescription = title,
            modifier = Modifier.testTag(tag)
        )
    }
}

@Composable
private fun OpenManagedPositionCard(
    item: ManagedPositionItem,
    settings: AutoManagementSettings,
    switchEnabled: Boolean,
    onToggle: (Boolean) -> Unit
) {
    val isLong = item.side.equals("LONG", ignoreCase = true)
    val sideColor = if (isLong) BullEmerald else BearCrimson
    val pnlColor = if (item.unrealizedPnlUsd >= 0.0) BullEmerald else BearCrimson
    val (baseCoin, quoteCoin) = remember(item.symbol) { splitPerpSymbol(item.symbol) }
    val completedTps = listOf(item.tp1Completed, item.tp2Completed, item.tp3Completed).count { it }
    val tpProgress = completedTps / 3f

    val exchangeGateOn = if (item.exchange == AutoExchangeId.BINANCE) settings.binanceEnabled else settings.bybitEnabled
    val fullyArmed = item.autoManageEnabled && settings.globalEnabled && exchangeGateOn && !settings.emergencyStop

    V2GlassCard(
        borderColor = if (fullyArmed) BullEmerald.copy(alpha = 0.35f) else TerminalBorder
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Card Header: CoinLogo + Pair + Side/Exchange Badges + Per-Position Switch
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                ) {
                    CoinLogo(symbol = item.symbol, size = 30.dp)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "$baseCoin/$quoteCoin",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            V2Badge(
                                text = "${item.side.uppercase(Locale.US)} ${item.leverage.toInt()}x",
                                fgColor = sideColor,
                                shape = BadgeShape
                            )
                            V2Badge(
                                text = item.exchange.displayName,
                                fgColor = BinanceGold,
                                shape = BadgeShape
                            )
                        }
                        Spacer(modifier = Modifier.height(3.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            V2LiveDot(
                                color = if (fullyArmed) BullEmerald else BinanceGold,
                                active = fullyArmed,
                                size = 6.dp
                            )
                            Text(
                                text = "${item.environment.label} · ${item.positionMode.replace('_', ' ')} · ${if (fullyArmed) "AUTO ARMED" else "PASSIVE"}",
                                style = MonoCaption,
                                color = if (fullyArmed) BullEmerald else TextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                V2Switch(
                    checked = item.autoManageEnabled,
                    onCheckedChange = { if (switchEnabled) onToggle(it) },
                    useGreen = true,
                    contentDescription = "Auto manage ${item.symbol}",
                    modifier = Modifier.testTag("switch_pos_${item.symbol}")
                )
            }

            // Live Market Trend & Reversal Bar
            if (!item.trendBias.isNullOrBlank()) {
                val trendColor = when (item.trendBias.uppercase(Locale.US)) {
                    "BULLISH" -> BullEmerald
                    "BEARISH" -> BearCrimson
                    else -> BinanceGold
                }
                Surface(
                    color = TerminalSurface,
                    border = BorderStroke(1.dp, TerminalBorder),
                    shape = TileShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 11.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            V2Badge(
                                text = item.trendBias.uppercase(Locale.US),
                                fgColor = trendColor,
                                shape = BadgeShape
                            )
                            Text(
                                text = "Strength ${(item.trendStrength ?: 0.0).toInt()}%",
                                style = MonoCaption,
                                color = TextPrimary,
                                maxLines = 1
                            )
                        }
                        Text(
                            text = "Rev Risk ${(item.reversalRisk ?: 0.0).toInt()}% · ${item.trailingMode}",
                            style = MonoCaption,
                            color = if ((item.reversalRisk ?: 0.0) >= 45.0) BinanceGold else TextSecondary,
                            maxLines = 1
                        )
                    }
                }
            }

            // Smart Adaptive State, ROI Peak / Giveback & Protection Scores Strip
            val hasSmartTelemetry = !item.smartState.isNullOrBlank() || item.currentRoiPct != null || item.maxAchievedRoiPct != null || item.profitProtectionScore != null
            if (hasSmartTelemetry) {
                val stateLabel = (item.smartState ?: "NORMAL_MANAGEMENT").replace('_', ' ')
                val isFailure = stateLabel.contains("FAILURE", ignoreCase = true) || !item.protectionFailureReason.isNullOrBlank()
                val isWarning = stateLabel.contains("REVERSAL", ignoreCase = true) || (item.reversalRisk ?: 0.0) >= 56.0
                val stateColor = when {
                    isFailure -> BearCrimson
                    isWarning -> BinanceGold
                    item.profitLockActive || stateLabel.contains("LOCK", ignoreCase = true) -> BullEmerald
                    else -> InfoCyan
                }
                Surface(
                    color = if (isFailure) BearCrimson.copy(alpha = 0.12f) else TerminalSurface,
                    border = BorderStroke(1.dp, if (isFailure) BearCrimson.copy(alpha = 0.5f) else TerminalBorder),
                    shape = TileShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 11.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            V2Badge(text = stateLabel, fgColor = stateColor, shape = BadgeShape)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (item.profitLockActive) {
                                    V2Badge(text = "PROFIT LOCK", fgColor = BullEmerald, shape = BadgeShape)
                                }
                                Text(
                                    text = if (item.slConfirmed) "SL ✓" else "SL !",
                                    style = MonoCaption.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (item.slConfirmed) BullEmerald else BearCrimson
                                )
                                Text(
                                    text = if (item.tpConfirmed) "TP ✓" else "TP —",
                                    style = MonoCaption.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (item.tpConfirmed) InfoCyan else TextMuted
                                )
                            }
                        }
                        val roiNow = item.currentRoiPct
                        val roiMax = item.maxAchievedRoiPct
                        val gbRoi = item.givebackRoiPct
                        if (roiNow != null || roiMax != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "ROI ${roiNow?.let { String.format(Locale.US, "%+.1f%%", it) } ?: "—"} · Peak ${roiMax?.let { String.format(Locale.US, "+%.1f%%", it) } ?: "—"}",
                                    style = MonoCaption,
                                    color = if ((roiNow ?: 0.0) >= 0.0) BullEmerald else BearCrimson
                                )
                                if (gbRoi != null && gbRoi > 0.5) {
                                    Text(
                                        text = String.format(Locale.US, "Giveback -%.1f%%", gbRoi),
                                        style = MonoCaption,
                                        color = if (gbRoi >= 12.0) BinanceGold else TextSecondary
                                    )
                                }
                            }
                        }
                        if (item.profitProtectionScore != null || item.dataConfidenceScore != null) {
                            Text(
                                text = "Protect ${(item.profitProtectionScore ?: 0.0).toInt()} · Data ${(item.dataConfidenceScore ?: 0.0).toInt()}",
                                style = MonoCaption,
                                color = TextMuted
                            )
                        }
                        if (!item.protectionFailureReason.isNullOrBlank()) {
                            Text(
                                text = "Protection alert: ${item.protectionFailureReason}",
                                style = MonoCaption,
                                color = BearCrimson
                            )
                        }
                    }
                }
            }

            // Non-Truncated 2x2 Stat Grid
            V2StatGrid(
                items = listOf(
                    Triple("Entry Price", formatPrice(item.entryPrice), TextPrimary),
                    Triple("Mark Price", formatPrice(item.markPrice), TextPrimary),
                    Triple(
                        "Unrealized PnL",
                        String.format(Locale.US, "%+.2f USD", item.unrealizedPnlUsd),
                        pnlColor
                    ),
                    Triple(
                        "Remaining Qty",
                        "${fmtQty(item.confirmedRemainingQty)} / ${fmtQty(item.originalAuthorizedQty)}",
                        TextPrimary
                    )
                )
            )

            // SL / BE / TP Protection Card
            Surface(
                color = TerminalSurfaceHigh,
                border = BorderStroke(1.dp, TerminalBorder),
                shape = TileShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Exchange Stop Loss", style = MonoCaption, color = TextMuted)
                            Spacer(modifier = Modifier.height(2.dp))
                            val slText = when {
                                item.exchangeStopLoss != null -> formatPrice(item.exchangeStopLoss)
                                item.suggestedSl != null -> "Plan ${formatPrice(item.suggestedSl)}"
                                else -> "Pending"
                            }
                            val slColor = when {
                                item.exchangeStopLoss != null -> BullEmerald
                                item.suggestedSl != null -> BinanceGold
                                else -> TextSecondary
                            }
                            Text(
                                text = slText,
                                style = MonoMetric.copy(fontWeight = FontWeight.SemiBold),
                                color = slColor
                            )
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.End
                        ) {
                            Text("Exchange Final TP", style = MonoCaption, color = TextMuted)
                            Spacer(modifier = Modifier.height(2.dp))
                            val tpText = when {
                                item.exchangeTakeProfit != null -> formatPrice(item.exchangeTakeProfit)
                                item.suggestedTp3 != null -> "Plan ${formatPrice(item.suggestedTp3)}"
                                item.suggestedTp1 != null -> "Plan ${formatPrice(item.suggestedTp1)}"
                                else -> "Pending"
                            }
                            val tpColor = when {
                                item.exchangeTakeProfit != null -> InfoCyan
                                item.suggestedTp3 != null || item.suggestedTp1 != null -> BinanceGold
                                else -> TextSecondary
                            }
                            Text(
                                text = tpText,
                                style = MonoMetric.copy(fontWeight = FontWeight.SemiBold),
                                color = tpColor
                            )
                        }
                    }

                    HorizontalDivider(color = TerminalBorder.copy(alpha = 0.7f))

                    // 3-Stage TP Targets Strip
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TpStageChip(
                            label = "TP1 ${settings.tp1Pct.toInt()}%",
                            price = item.suggestedTp1,
                            completed = item.tp1Completed,
                            modifier = Modifier.weight(1f)
                        )
                        TpStageChip(
                            label = "TP2 ${settings.tp2Pct.toInt()}%",
                            price = item.suggestedTp2,
                            completed = item.tp2Completed,
                            modifier = Modifier.weight(1f)
                        )
                        TpStageChip(
                            label = "TP3 ${settings.tp3Pct.toInt()}%",
                            price = item.suggestedTp3,
                            completed = item.tp3Completed,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = when {
                                    item.profitLockActive -> "Profit Lock ACTIVE"
                                    item.breakEvenActivated -> "Break-Even ACTIVE (${item.netBreakEvenPrice?.let(::formatPrice) ?: "Entry"})"
                                    else -> "Break-Even @ +20% ROI / ${String.format(Locale.US, "%.1f", settings.breakEvenTriggerR)}R"
                                },
                                style = MonoCaption,
                                color = if (item.breakEvenActivated || item.profitLockActive) BullEmerald else TextSecondary
                            )
                            Text(
                                text = item.trailingStopPrice?.let { "Trail ${formatPrice(it)}" }
                                    ?: "Mode ${item.trailingMode}",
                                style = MonoCaption,
                                color = InfoCyan
                            )
                        }
                        LinearProgressIndicator(
                            progress = { tpProgress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(CircleShape),
                            color = BullEmerald,
                            trackColor = TerminalSurface
                        )
                    }
                }
            }

            // Actionable gate or last execution message
            val missingGateHint = buildList {
                if (settings.emergencyStop) add("Emergency Stop ON")
                if (!settings.globalEnabled) add("Global switch OFF")
                if (!exchangeGateOn) add("${item.exchange.displayName} switch OFF")
                if (!item.autoManageEnabled) add("Position switch OFF")
            }
            when {
                missingGateHint.isNotEmpty() -> {
                    Text(
                        text = "Automation paused: ${missingGateHint.joinToString(" · ")}. Enable switches & tap Sync to auto-apply SL/TP.",
                        style = MonoCaption,
                        color = BinanceGold
                    )
                }
                !item.lastExecutionMessage.isNullOrBlank() -> {
                    Text(
                        text = "${item.lastExecutionStatus ?: "SYNC"}: ${item.lastExecutionMessage}",
                        style = MonoCaption,
                        color = TextSecondary
                    )
                }
                !item.trendSummary.isNullOrBlank() -> {
                    Text(
                        text = item.trendSummary,
                        style = MonoCaption,
                        color = TextSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun TpStageChip(
    label: String,
    price: Double?,
    completed: Boolean,
    modifier: Modifier = Modifier
) {
    Surface(
        color = if (completed) BullEmeraldContainer else TerminalSurface,
        border = BorderStroke(1.dp, if (completed) BullEmerald.copy(alpha = 0.5f) else TerminalBorder),
        shape = BadgeShape,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = label,
                    style = MonoCaption.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                    color = if (completed) BullEmerald else TextMuted,
                    maxLines = 1
                )
                if (completed) {
                    Text(
                        text = "✓",
                        style = MonoCaption.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                        color = BullEmerald
                    )
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = price?.let(::formatPrice) ?: "—",
                style = MonoCaption.copy(fontWeight = FontWeight.SemiBold),
                color = if (completed) BullEmerald else TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ClosedManagedPositionCard(item: ManagedPositionItem) {
    val isLong = item.side.equals("LONG", ignoreCase = true)
    val sideColor = if (isLong) BullEmerald else BearCrimson
    val (baseCoin, quoteCoin) = remember(item.symbol) { splitPerpSymbol(item.symbol) }

    V2GlassCard(borderColor = TerminalBorder) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    CoinLogo(symbol = item.symbol, size = 26.dp)
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "$baseCoin/$quoteCoin",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = TextPrimary
                            )
                            V2Badge(text = "${item.side} ${item.leverage.toInt()}x", fgColor = sideColor)
                            V2Badge(text = item.exchange.displayName, fgColor = BinanceGold)
                        }
                        Text(
                            text = "${item.environment.label} · ${item.positionMode.replace('_', ' ')}",
                            style = MonoCaption,
                            color = TextMuted
                        )
                    }
                }
                V2Badge(text = "CLOSED", fgColor = TextSecondary, shape = PillShape)
            }

            V2StatGrid(
                items = listOf(
                    Triple("Entry Price", formatPrice(item.entryPrice), TextPrimary),
                    Triple("Close / Mark", formatPrice(item.markPrice), TextPrimary),
                    Triple("Original Qty", fmtQty(item.originalAuthorizedQty), TextSecondary),
                    Triple(
                        "Realized PnL",
                        if (item.realizedPnlUsd != 0.0) {
                            String.format(Locale.US, "%+.2f USD", item.realizedPnlUsd)
                        } else {
                            "Settled"
                        },
                        if (item.realizedPnlUsd > 0.0) BullEmerald
                        else if (item.realizedPnlUsd < 0.0) BearCrimson
                        else TextSecondary
                    )
                )
            )
        }
    }
}

@Composable
private fun ExternalAiStatusCard(state: AutoManagementDashboardState) {
    V2GlassCard(borderColor = InfoCyan.copy(alpha = 0.35f)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Psychology, contentDescription = null, tint = InfoCyan, modifier = Modifier.size(18.dp))
                Text(
                    text = "Auto-Trade Gemini Brain",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                V2Badge(
                    text = if (state.externalAiStatus.geminiKeyConfigured) "GEMINI ACTIVE" else "QUANTITATIVE ENGINE",
                    fgColor = if (state.externalAiStatus.geminiKeyConfigured) BullEmerald else BinanceGold,
                    shape = PillShape
                )
            }
            Text(
                text = if (state.externalAiStatus.geminiKeyConfigured) {
                    "Server-side Gemini advisory (${state.externalAiStatus.geminiKeySource}) + MTF Adaptive Trend Engine govern dynamic SL/TP targets within safety firewall limits."
                } else {
                    "MTF Adaptive Trend Engine (15m/1H/4H EMA, ADX, ATR, RSI) governs dynamic SL/TP targets with deterministic safety checks."
                },
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
            Text(
                text = "Execution: ${state.hostingMode.replace('_', ' ')}",
                style = MonoCaption,
                color = TextMuted
            )
        }
    }
}

@Composable
private fun AuditLogRow(log: ManagementAuditLogEntry) {
    val outcomeColor = when (log.outcome) {
        "CONFIRMED" -> BullEmerald
        "VETOED", "PAUSED" -> BinanceGold
        "FAILED", "EMERGENCY_STOP" -> BearCrimson
        else -> InfoCyan
    }
    Surface(
        color = DeepNavyCanvas,
        shape = TileShape,
        border = BorderStroke(1.dp, TerminalBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            V2Badge(text = log.outcome, fgColor = outcomeColor, shape = BadgeShape)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${log.symbol ?: "GLOBAL"} · ${log.actionType.replace('_', ' ')}",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = TextPrimary
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(text = log.reason, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            }
        }
    }
}

@Composable
private fun ServerCredentialDialog(
    exchange: AutoExchangeId,
    defaultEnv: AutoExchangeEnvironment,
    savedOptions: List<SavedBotConfigCredential> = emptyList(),
    initialSelected: SavedBotConfigCredential? = null,
    onDismiss: () -> Unit,
    onSubmit: (AutoExchangeEnvironment, String, String, Boolean, Boolean, Boolean, Boolean) -> Unit
) {
    val availableEnvs = remember(exchange) {
        listOf(AutoExchangeEnvironment.DEMO, AutoExchangeEnvironment.TESTNET, AutoExchangeEnvironment.LIVE)
    }
    var env by remember(exchange, defaultEnv) {
        mutableStateOf(if (defaultEnv in availableEnvs) defaultEnv else availableEnvs.first())
    }
    var apiKey by remember(initialSelected) { mutableStateOf(initialSelected?.apiKey.orEmpty()) }
    var apiSecret by remember(initialSelected) { mutableStateOf(initialSelected?.apiSecret.orEmpty()) }
    var usingSavedFromConfig by remember(initialSelected) { mutableStateOf(initialSelected != null) }
    var tradeOnly by remember { mutableStateOf(false) }
    var noWithdraw by remember { mutableStateOf(false) }
    var ipAck by remember { mutableStateOf(false) }

    val endpointHint = when (exchange to env) {
        AutoExchangeId.BYBIT to AutoExchangeEnvironment.DEMO -> "https://api-demo.bybit.com (Bybit Demo Trading)"
        AutoExchangeId.BYBIT to AutoExchangeEnvironment.TESTNET -> "https://api-testnet.bybit.com (testnet.bybit.com)"
        AutoExchangeId.BYBIT to AutoExchangeEnvironment.LIVE -> "https://api.bybit.com (Mainnet Live)"
        AutoExchangeId.BINANCE to AutoExchangeEnvironment.DEMO -> "https://demo-fapi.binance.com (Binance Futures Demo)"
        AutoExchangeId.BINANCE to AutoExchangeEnvironment.LIVE -> "https://fapi.binance.com (Mainnet Live)"
        else -> "https://testnet.binancefuture.com (Binance Futures Testnet)"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = TerminalSurfaceHigh,
        title = { Text("Connect ${exchange.displayName} (Server Encrypted)", color = TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (usingSavedFromConfig) {
                        "Loaded from your saved Bot Config credentials. Confirm the safety checks below to verify & encrypt server-side."
                    } else {
                        "Select saved Bot Config credentials below or enter keys. Keys are verified read-only and encrypted server-side with AES-256-GCM."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
                if (savedOptions.isNotEmpty()) {
                    Text(
                        text = "Saved in Bot Config",
                        style = MonoCaption,
                        color = BinanceGold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        savedOptions.forEach { saved ->
                            val isChosen = usingSavedFromConfig && env == saved.environment && apiKey == saved.apiKey
                            OutlinedButton(
                                onClick = {
                                    env = saved.environment
                                    apiKey = saved.apiKey
                                    apiSecret = saved.apiSecret
                                    usingSavedFromConfig = true
                                },
                                border = BorderStroke(1.dp, if (isChosen) BullEmerald else TerminalBorder),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (isChosen) BullEmeraldContainer else Color.Transparent
                                ),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                            ) {
                                Text(
                                    text = "${saved.environment.label} (${saved.maskedKey})",
                                    color = if (isChosen) BullEmerald else TextSecondary,
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    availableEnvs.forEach { option ->
                        OutlinedButton(
                            onClick = { env = option },
                            border = BorderStroke(1.dp, if (env == option) BinanceGold else TerminalBorder),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (env == option) BinanceGoldContainer else Color.Transparent
                            ),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                        ) {
                            Text(
                                option.label,
                                color = if (env == option) BinanceGold else TextSecondary,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                Text(
                    text = "Endpoint: $endpointHint",
                    style = MonoCaption,
                    color = BinanceGold
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = {
                        apiKey = it
                        usingSavedFromConfig = false
                    },
                    label = { Text("API Key") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = apiSecret,
                    onValueChange = {
                        apiSecret = it
                        usingSavedFromConfig = false
                    },
                    label = { Text("API Secret") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = tradeOnly, onCheckedChange = { tradeOnly = it })
                    Text("Trade-only Futures permission enabled", style = MaterialTheme.typography.bodySmall, color = TextPrimary)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = noWithdraw, onCheckedChange = { noWithdraw = it })
                    Text("Withdrawal permission DISABLED", style = MaterialTheme.typography.bodySmall, color = TextPrimary)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = ipAck, onCheckedChange = { ipAck = it })
                    Text("I understand IP whitelisting is recommended", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(env, apiKey, apiSecret, tradeOnly, noWithdraw, ipAck, usingSavedFromConfig) },
                enabled = apiKey.trim().length >= 8 && apiSecret.trim().length >= 12 && tradeOnly && noWithdraw,
                colors = ButtonDefaults.buttonColors(containerColor = BinanceGold, contentColor = Color(0xFF0A0D12))
            ) {
                Text("Verify & Encrypt", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = TextSecondary) }
        }
    )
}

private fun formatExchangeSubtitle(status: String, maskedKey: String?): String =
    if (maskedKey.isNullOrBlank()) status else "$status · $maskedKey"

private fun fmtQty(v: Double): String =
    when {
        v >= 1000.0 -> String.format(Locale.US, "%.1f", v)
        v >= 10.0 -> String.format(Locale.US, "%.2f", v)
        v >= 1.0 -> String.format(Locale.US, "%.3f", v)
        v <= 0.0 -> "0"
        else -> String.format(Locale.US, "%.4f", v)
    }
