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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Sync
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
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.example.model.ManagedPositionItem
import com.example.model.ManagementAuditLogEntry
import com.example.model.SavedBotConfigCredential
import com.example.ui.components.V2Badge
import com.example.ui.components.V2GlassCard
import com.example.ui.components.V2LiveDot
import com.example.ui.components.V2RecessedTile
import com.example.ui.theme.BearCrimson
import com.example.ui.theme.BearCrimsonContainer
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BinanceGoldContainer
import com.example.ui.theme.BullEmerald
import com.example.ui.theme.BullEmeraldContainer
import com.example.ui.theme.ButtonShape
import com.example.ui.theme.InfoCyan
import com.example.ui.theme.MonoCaption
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
    savedBotConfigCredentials: List<SavedBotConfigCredential> = emptyList()
) {
    BackHandler(onBack = onBack)

    var showEmergencyConfirm by remember { mutableStateOf(false) }
    var credentialDialogExchange by remember { mutableStateOf<AutoExchangeId?>(null) }
    var preselectedCredential by remember { mutableStateOf<SavedBotConfigCredential?>(null) }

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
            // Top Header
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
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "Auto Management",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Binance + Bybit • Manual Entry Only",
                            style = MonoCaption,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    val envColor = if (state.settings.environment == AutoExchangeEnvironment.LIVE) BearCrimson else BinanceGold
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
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), color = BinanceGold, strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = BinanceGold)
                        }
                    }
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (!isSignedIn) {
                    item {
                        V2GlassCard(accentColor = BinanceGold) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(Icons.Default.Lock, contentDescription = null, tint = BinanceGold)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Sign In Required", color = TextPrimary, fontWeight = FontWeight.Bold)
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            "Cloud Auto Position Management isolates positions and encrypted API keys per account.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = TextSecondary
                                        )
                                    }
                                }
                                Button(
                                    onClick = onOpenAccountSheet,
                                    shape = ButtonShape,
                                    colors = ButtonDefaults.buttonColors(containerColor = BinanceGold, contentColor = Color(0xFF0A0D12)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .minimumInteractiveComponentSize()
                                        .testTag("auto_mgmt_sign_in_btn")
                                ) {
                                    Text("Sign In / Create Account", fontWeight = FontWeight.ExtraBold)
                                }
                            }
                        }
                    }
                }

                // Status / Feedback banner
                state.errorMessage?.let { err ->
                    item {
                        Surface(
                            color = BearCrimsonContainer,
                            shape = TileShape,
                            border = BorderStroke(1.dp, BearCrimson.copy(alpha = 0.5f)),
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
                            border = BorderStroke(1.dp, BullEmerald.copy(alpha = 0.45f)),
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

                // Emergency Stop Banner / Control
                item {
                    V2GlassCard(accentColor = if (state.settings.emergencyStop) BearCrimson else TerminalBorder) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Icon(
                                        imageVector = if (state.settings.emergencyStop) Icons.Default.Warning else Icons.Default.Block,
                                        contentDescription = null,
                                        tint = BearCrimson,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = if (state.settings.emergencyStop) "EMERGENCY STOP ACTIVE" else "Emergency Stop",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                                        color = if (state.settings.emergencyStop) BearCrimson else TextPrimary
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Immediately halts new automated orders while preserving existing exchange SL/TP protection.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                            }
                            if (state.settings.emergencyStop) {
                                OutlinedButton(
                                    onClick = onResetEmergencyStop,
                                    enabled = !state.isMutating && isSignedIn,
                                    border = BorderStroke(1.dp, BinanceGold),
                                    shape = ButtonShape,
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                    modifier = Modifier.minimumInteractiveComponentSize().testTag("auto_mgmt_reset_estop")
                                ) {
                                    Text("Reset", color = BinanceGold, fontWeight = FontWeight.Bold)
                                }
                            } else {
                                Button(
                                    onClick = { showEmergencyConfirm = true },
                                    enabled = !state.isMutating && isSignedIn,
                                    shape = ButtonShape,
                                    colors = ButtonDefaults.buttonColors(containerColor = BearCrimson, contentColor = Color.White),
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                    modifier = Modifier.minimumInteractiveComponentSize().testTag("auto_mgmt_estop_btn")
                                ) {
                                    Text("STOP", fontWeight = FontWeight.ExtraBold)
                                }
                            }
                        }
                    }
                }

                // Master Switches (Default OFF)
                item {
                    V2GlassCard(accentColor = if (state.settings.globalEnabled) BullEmerald else BinanceGold) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Master Controls (Default OFF)",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                                color = TextPrimary
                            )
                            MasterSwitchRow(
                                title = "Global Auto Management",
                                subtitle = "Master gate for all automated partial TP, break-even, and trailing updates.",
                                checked = state.settings.globalEnabled,
                                enabled = isSignedIn && !state.isMutating && !state.settings.emergencyStop,
                                onCheckedChange = onUpdateGlobal,
                                tag = "switch_global_auto"
                            )
                            HorizontalDivider(color = TerminalBorder)
                            MasterSwitchRow(
                                title = "Binance USDⓈ-M Futures",
                                subtitle = "Status: ${state.connectionStatusFor(AutoExchangeId.BINANCE)}" +
                                    (state.maskedKeyFor(AutoExchangeId.BINANCE)?.let { " ($it)" } ?: ""),
                                checked = state.settings.binanceEnabled,
                                enabled = isSignedIn && !state.isMutating && !state.settings.emergencyStop,
                                onCheckedChange = onUpdateBinance,
                                tag = "switch_binance_auto"
                            )
                            HorizontalDivider(color = TerminalBorder)
                            MasterSwitchRow(
                                title = "Bybit V5 USDT Linear",
                                subtitle = "Status: ${state.connectionStatusFor(AutoExchangeId.BYBIT)}" +
                                    (state.maskedKeyFor(AutoExchangeId.BYBIT)?.let { " ($it)" } ?: ""),
                                checked = state.settings.bybitEnabled,
                                enabled = isSignedIn && !state.isMutating && !state.settings.emergencyStop,
                                onCheckedChange = onUpdateBybit,
                                tag = "switch_bybit_auto"
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                OutlinedButton(
                                    onClick = { credentialDialogExchange = AutoExchangeId.BINANCE },
                                    enabled = isSignedIn,
                                    shape = ButtonShape,
                                    border = BorderStroke(1.dp, TerminalBorder),
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp),
                                    modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("btn_setup_binance_key")
                                ) {
                                    Text("Binance Key", color = TextPrimary, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                OutlinedButton(
                                    onClick = { credentialDialogExchange = AutoExchangeId.BYBIT },
                                    enabled = isSignedIn,
                                    shape = ButtonShape,
                                    border = BorderStroke(1.dp, TerminalBorder),
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp),
                                    modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("btn_setup_bybit_key")
                                ) {
                                    Text("Bybit Key", color = TextPrimary, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                OutlinedButton(
                                    onClick = onReconcileNow,
                                    enabled = isSignedIn && !state.isReconciling,
                                    shape = ButtonShape,
                                    border = BorderStroke(1.dp, BinanceGold.copy(alpha = 0.6f)),
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp),
                                    modifier = Modifier.weight(0.9f).minimumInteractiveComponentSize().testTag("btn_reconcile_positions")
                                ) {
                                    Icon(Icons.Default.Sync, contentDescription = null, tint = BinanceGold, modifier = Modifier.size(15.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Sync", color = BinanceGold, fontSize = 11.5.sp, maxLines = 1)
                                }
                            }
                        }
                    }
                }

                // Active / Detected Managed Positions (placed right below Master Controls for immediate visibility)
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Managed Positions (${state.positions.size})",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                                color = TextPrimary
                            )
                            if (state.isReconciling) {
                                Text(
                                    text = "Syncing…",
                                    style = MonoCaption,
                                    color = BullEmerald
                                )
                            }
                        }
                        Text(
                            text = "TP Split ${state.settings.tp1Pct.toInt()}/${state.settings.tp2Pct.toInt()}/${state.settings.tp3Pct.toInt()}/${state.settings.runnerPct.toInt()}%",
                            style = MonoCaption,
                            color = BinanceGold
                        )
                    }
                }

                if (state.positions.isEmpty()) {
                    item {
                        V2GlassCard {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = TextMuted, modifier = Modifier.size(30.dp))
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = if (state.isReconciling) "Syncing Exchange Positions…" else "No Exchange Positions Synced",
                                    color = TextPrimary,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Auto Management only tracks live open positions returned by your connected Bybit/Binance account (local manual entries in the Trades tab are separate). Tap Sync after opening a trade on the exchange.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                )
                            }
                        }
                    }
                } else {
                    items(state.positions, key = { it.positionKey }) { pos ->
                        ManagedPositionCard(
                            item = pos,
                            switchEnabled = isSignedIn && !state.isMutating && !state.settings.emergencyStop && pos.lifecycleStatus != "CLOSED",
                            onToggle = { enabled -> onTogglePosition(pos.positionKey, enabled) }
                        )
                    }
                }

                // Bot Config Credential Selector (reuse existing saved keys with zero re-typing)
                if (savedBotConfigCredentials.isNotEmpty()) {
                    item {
                        V2GlassCard(accentColor = BinanceGold) {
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
                                    Icon(Icons.Default.Security, contentDescription = null, tint = BinanceGold, modifier = Modifier.size(18.dp))
                                    Text(
                                        text = "Use Saved Bot Config Credentials",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                        color = BinanceGold
                                    )
                                }
                                Text(
                                    text = "Select an API key already configured in Bot Config to verify and encrypt it for Cloud Auto Management without re-entering it.",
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
                                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                                Text(
                                                    text = saved.label,
                                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                                    color = TextPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = "${saved.maskedKey} • ${saved.environment.label}",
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
                                                border = BorderStroke(1.dp, BinanceGold.copy(alpha = 0.65f)),
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("use_bot_config_cred_${saved.exchangeType.lowercase(Locale.US)}")
                                            ) {
                                                Text("Select", color = BinanceGold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else if (hasLegacyBybitCredentialsOnDevice) {
                    item {
                        V2GlassCard(accentColor = BinanceGold) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(Icons.Default.Security, contentDescription = null, tint = BinanceGold, modifier = Modifier.size(18.dp))
                                    Text(
                                        "On-Device Bybit Key Detected",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                        color = BinanceGold
                                    )
                                }
                                Text(
                                    "Your existing local Bybit key is preserved untouched. Migrate it to server-side encrypted storage (trade-only, no withdrawals) to enable cloud position tracking when the app is closed.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                                Button(
                                    onClick = onMigrateLegacyBybit,
                                    enabled = isSignedIn && !state.isMutating,
                                    shape = ButtonShape,
                                    colors = ButtonDefaults.buttonColors(containerColor = BinanceGoldContainer, contentColor = BinanceGold),
                                    border = BorderStroke(1.dp, BinanceGold.copy(alpha = 0.5f)),
                                    modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize().testTag("btn_migrate_legacy_bybit")
                                ) {
                                    Text("Migrate Key Safely to Server", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }

                // External Gemini AI Brain Status Card (100% Honest)
                item {
                    V2GlassCard(accentColor = InfoCyan) {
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
                                    text = "External Gemini AI Brain",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                V2Badge(
                                    text = if (state.externalAiStatus.importStatus == "IMPORTED_VERIFIED") "IMPORTED" else "PENDING IMPORT",
                                    fgColor = if (state.externalAiStatus.importStatus == "IMPORTED_VERIFIED") BullEmerald else BinanceGold,
                                    shape = PillShape
                                )
                            }
                            Text(
                                text = if (state.externalAiStatus.importStatus == "IMPORTED_VERIFIED") {
                                    "External AI Studio Analyst active alongside Adaptive Trend Intelligence."
                                } else {
                                    "${state.externalAiStatus.missingModulesCount} prompt modules awaiting export from your separate Google AI Studio project. Adaptive Trend Intelligence runs normally; AI never places orders directly."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                            Text(
                                text = "Hosting mode: ${state.hostingMode.replace('_', ' ')}",
                                style = MonoCaption,
                                color = TextMuted
                            )
                        }
                    }
                }

                // Immutable Execution Audit History
                item {
                    Text(
                        text = "Execution Audit History (${state.auditLogs.size})",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                        color = TextPrimary,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }

                if (state.auditLogs.isEmpty()) {
                    item {
                        Text(
                            text = "No audit events recorded yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextMuted,
                            modifier = Modifier.padding(bottom = 24.dp)
                        )
                    }
                } else {
                    items(state.auditLogs.take(20), key = { it.id }) { log ->
                        AuditLogRow(log)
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
            title = { Text("Activate Emergency Stop?", color = BearCrimson, fontWeight = FontWeight.ExtraBold) },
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
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold), color = TextPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFF0A0D12),
                checkedTrackColor = BullEmerald,
                uncheckedThumbColor = TextSecondary,
                uncheckedTrackColor = TerminalSurfaceHigh
            ),
            modifier = Modifier.minimumInteractiveComponentSize().testTag(tag)
        )
    }
}

@Composable
private fun ManagedPositionCard(
    item: ManagedPositionItem,
    switchEnabled: Boolean,
    onToggle: (Boolean) -> Unit
) {
    val isLong = item.side.equals("LONG", ignoreCase = true)
    val sideColor = if (isLong) BullEmerald else BearCrimson
    val pnlColor = if (item.unrealizedPnlUsd >= 0.0) BullEmerald else BearCrimson
    val completedTps = listOf(item.tp1Completed, item.tp2Completed, item.tp3Completed).count { it }
    val tpProgress = completedTps / 3f

    V2GlassCard(accentColor = sideColor) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        V2LiveDot(color = if (item.syncStatus == "VERIFIED") BullEmerald else BearCrimson, active = item.lifecycleStatus == "ACTIVE", size = 6.dp)
                        Text(item.symbol, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold), color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        V2Badge(text = "${item.side} ${item.leverage.toInt()}x", fgColor = sideColor, shape = PillShape)
                        V2Badge(text = item.exchange.displayName, fgColor = BinanceGold, shape = PillShape)
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "${item.environment.label} • ${item.positionMode} • ${item.syncStatus}",
                        style = MonoCaption,
                        color = TextMuted
                    )
                }
                Switch(
                    checked = item.autoManageEnabled,
                    onCheckedChange = onToggle,
                    enabled = switchEnabled,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color(0xFF0A0D12),
                        checkedTrackColor = BullEmerald
                    ),
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("switch_pos_${item.symbol}")
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                V2RecessedTile(
                    label = "Entry / Mark",
                    value = "${fmtNum(item.entryPrice)} / ${fmtNum(item.markPrice)}",
                    modifier = Modifier.weight(1f)
                )
                V2RecessedTile(
                    label = "Unrealized PnL",
                    value = String.format(Locale.US, "%+.2f USD", item.unrealizedPnlUsd),
                    valueColor = pnlColor,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                V2RecessedTile(
                    label = "Remaining Qty",
                    value = "${fmtNum(item.confirmedRemainingQty)} / ${fmtNum(item.originalAuthorizedQty)}",
                    modifier = Modifier.weight(1f)
                )
                V2RecessedTile(
                    label = "SL / Break-Even",
                    value = "${item.exchangeStopLoss?.let(::fmtNum) ?: "NONE"} • ${if (item.breakEvenActivated) "BE ON" else "BE WAIT"}",
                    valueColor = if (item.breakEvenActivated) BullEmerald else TextSecondary,
                    modifier = Modifier.weight(1f)
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        "TP1 ${if (item.tp1Completed) "✓" else "○"}  TP2 ${if (item.tp2Completed) "✓" else "○"}  TP3 ${if (item.tp3Completed) "✓" else "○"}",
                        style = MonoCaption,
                        color = if (completedTps > 0) BullEmerald else TextSecondary
                    )
                    Text(
                        "Trailing: ${item.trailingStopPrice?.let(::fmtNum) ?: item.trailingMode}",
                        style = MonoCaption,
                        color = InfoCyan
                    )
                }
                LinearProgressIndicator(
                    progress = { tpProgress },
                    modifier = Modifier.fillMaxWidth().height(5.dp),
                    color = BullEmerald,
                    trackColor = TerminalSurfaceHigh
                )
            }

            if (!item.lastAiSummary.isNullOrBlank() || !item.lastAiStatus.isNullOrBlank()) {
                Text(
                    "AI: ${item.lastAiAction ?: item.lastAiStatus ?: "ADVISORY"}" +
                        (item.lastAiConfidencePct?.let { " (${it.toInt()}%)" } ?: ""),
                    style = MonoCaption,
                    color = InfoCyan
                )
            }
            if (!item.lastExecutionMessage.isNullOrBlank()) {
                Text(
                    "Last Exec: ${item.lastExecutionStatus ?: ""} ${item.lastExecutionMessage}",
                    style = MonoCaption,
                    color = TextSecondary
                )
            }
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
        color = TerminalSurface,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, TerminalBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            V2Badge(text = log.outcome, fgColor = outcomeColor, shape = PillShape)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${log.symbol ?: "GLOBAL"} • ${log.actionType}",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = TextPrimary
                )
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
                                modifier = Modifier.weight(1f).minimumInteractiveComponentSize()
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
                            modifier = Modifier.weight(1f).minimumInteractiveComponentSize()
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

private fun fmtNum(v: Double): String =
    when {
        v >= 1000.0 -> String.format(Locale.US, "%.2f", v)
        v >= 1.0 -> String.format(Locale.US, "%.4f", v)
        else -> String.format(Locale.US, "%.6f", v)
    }
