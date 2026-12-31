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
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.draw.alpha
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
import com.example.model.AutoManagementTargetMath
import com.example.model.SavedBotConfigCredential
import com.example.ui.components.AiActivityTimelineSection
import com.example.ui.components.ClosedPositionSummaryCard
import com.example.ui.components.ExchangeConnectionCard
import com.example.ui.components.SmartPositionCard
import com.example.ui.components.V2Badge
import com.example.ui.components.V2EmptyState
import com.example.ui.components.V2GlassCard
import com.example.ui.components.V2LiveDot
import com.example.ui.components.V2SectionTitle
import com.example.ui.components.V2SegmentedControl
import com.example.ui.components.V2Switch
import com.example.ui.components.rememberReducedMotion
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
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.PillShape
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalSurface
import com.example.ui.theme.TerminalSurfaceHigh
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.model.GranularTradePermissions
import com.example.ui.components.GranularTradePermissionsCard
import com.example.ui.components.MarketEmergencyBannerCard
import com.example.ui.components.PortfolioRiskGovernanceCard
import com.example.ui.components.SystemHealthStripCard
import com.example.ui.theme.TileShape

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
    onUpdateTrailingMode: (String) -> Unit = {},
    onAcknowledgeTargets: (String) -> Unit = {},
    onUpdatePositionPermissions: (String, GranularTradePermissions) -> Unit = { _, _ -> }
) {
    BackHandler(onBack = onBack)

    val reducedMotion = rememberReducedMotion()
    var credentialDialogExchange by remember { mutableStateOf<AutoExchangeId?>(null) }
    var preselectedSavedCredential by remember { mutableStateOf<SavedBotConfigCredential?>(null) }
    var confirmEmergencyDialog by remember { mutableStateOf(false) }
    var activeSectionIndex by remember { mutableIntStateOf(0) }

    val openPositions = state.openPositions
    val closedPositions = state.closedPositions
    val controlsEnabled = isSignedIn && !state.isMutating && !state.settings.emergencyStop
    val allTargetHistory = remember(state.targetTrackingByPosition) {
        state.targetTrackingByPosition.values.flatMap { it.history }.sortedByDescending { it.updatedAtMs }
    }
    val timelineCount = state.auditLogs.size + state.events.size + allTargetHistory.size
    val totalUnackTargets = remember(state.targetTrackingByPosition) {
        state.targetTrackingByPosition.values.sumOf { it.unacknowledgedCount }
    }

    val envColor = when (state.settings.environment) {
        AutoExchangeEnvironment.LIVE -> BearCrimson
        AutoExchangeEnvironment.DEMO -> BinanceGold
        AutoExchangeEnvironment.TESTNET -> InfoCyan
    }
    val engineStatus = AutoManagementTargetMath.engineStatusLabel(state.settings, state.errorMessage)
    val engineStatusColor = when (engineStatus) {
        "ACTIVE" -> BullEmerald
        "ARMED" -> InfoCyan
        "ERROR" -> BearCrimson
        else -> TextMuted
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBg)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp)
                .align(Alignment.TopCenter)
        ) {
            // 1. Institutional Top Header
            Surface(
                color = TerminalSurface,
                border = BorderStroke(1.dp, TerminalBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("auto_mgmt_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = TextPrimary
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Auto Management",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            V2LiveDot(color = engineStatusColor, size = 7.dp)
                        }
                        Text(
                            text = "${state.settings.trailingMode} · ${state.hostingMode.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }}",
                            style = MonoCaption,
                            color = TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    V2Badge(
                        text = state.settings.environment.label,
                        fgColor = envColor,
                        shape = PillShape
                    )
                    IconButton(
                        onClick = onRefresh,
                        enabled = !state.isLoading && !state.isReconciling,
                        modifier = Modifier.testTag("auto_mgmt_refresh_button")
                    ) {
                        if (state.isLoading || state.isReconciling) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = BinanceGold
                            )
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = TextPrimary)
                        }
                    }
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (!isSignedIn) {
                    item(key = "auth_gate") {
                        V2GlassCard(borderColor = BinanceGold.copy(alpha = 0.4f)) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Default.Lock, contentDescription = null, tint = BinanceGold, modifier = Modifier.size(18.dp))
                                    Text(
                                        text = "Sign in to manage cloud execution",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = TextPrimary
                                    )
                                }
                                Text(
                                    text = "Encrypted API keys, live positions, and AI target history are strictly isolated per account.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                                Button(
                                    onClick = onOpenAccountSheet,
                                    shape = ButtonShape,
                                    colors = ButtonDefaults.buttonColors(containerColor = BinanceGold, contentColor = Color(0xFF0A0D12)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .testTag("auto_mgmt_sign_in_btn")
                                ) {
                                    Text("Sign In / Create Account", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }

                // Error & Status Feedback Banners
                state.errorMessage?.takeIf { it.isNotBlank() }?.let { err ->
                    item(key = "error_banner") {
                        StatusBanner(text = err, isError = true)
                    }
                }
                state.statusMessage?.takeIf { it.isNotBlank() }?.let { msg ->
                    item(key = "status_banner") {
                        StatusBanner(text = msg, isError = false)
                    }
                }

                // 2. Visually Separate Emergency Stop Strip (existing behavior preserved)
                item(key = "emergency_stop") {
                    EmergencyStopStrip(
                        emergencyStop = state.settings.emergencyStop,
                        enabled = isSignedIn && !state.isMutating,
                        onTrigger = { confirmEmergencyDialog = true },
                        onReset = onResetEmergencyStop
                    )
                }

                // 2b. Global Market Emergency Alert (only visible when elevated/high/emergency)
                state.marketEmergency?.takeIf { it.isAlertActive }?.let { emergency ->
                    item(key = "market_emergency_banner") {
                        MarketEmergencyBannerCard(emergency = emergency)
                    }
                }

                // 2c. Cross-Exchange Portfolio Risk Governance (Binance & Bybit strictly isolated)
                state.portfolioRisk?.let { pr ->
                    item(key = "portfolio_risk_governance") {
                        PortfolioRiskGovernanceCard(portfolioRisk = pr)
                    }
                }

                // 2d. Institutional System Health Telemetry Strip
                state.systemHealth?.let { health ->
                    item(key = "system_health_telemetry") {
                        SystemHealthStripCard(health = health)
                    }
                }

                // 3. Execution Engine Control Center
                item(key = "execution_engine") {
                    ExecutionEngineCard(
                        state = state,
                        engineStatus = engineStatus,
                        engineStatusColor = engineStatusColor,
                        controlsEnabled = controlsEnabled,
                        onUpdateGlobal = onUpdateGlobal,
                        onUpdateBinance = onUpdateBinance,
                        onUpdateBybit = onUpdateBybit,
                        onUpdateTrailingMode = onUpdateTrailingMode,
                        onOpenCredentialDialog = { exchange ->
                            preselectedSavedCredential = null
                            credentialDialogExchange = exchange
                        },
                        onReconcileNow = onReconcileNow
                    )
                }

                // Saved Bot Config Quick-Connect Card
                if (isSignedIn && savedBotConfigCredentials.isNotEmpty()) {
                    val missingOnServer = savedBotConfigCredentials.filter { saved ->
                        state.credentials.none {
                            it.exchange == saved.exchange &&
                                it.environment == saved.environment &&
                                it.connectionStatus.equals("CONNECTED", ignoreCase = true)
                        }
                    }
                    if (missingOnServer.isNotEmpty()) {
                        item(key = "saved_creds_picker") {
                            SavedCredentialsCard(
                                missingOnServer = missingOnServer,
                                onSelect = { saved ->
                                    preselectedSavedCredential = saved
                                    credentialDialogExchange = saved.exchange
                                }
                            )
                        }
                    }
                }

                // Non-destructive legacy Bybit credential migration notice
                val hasServerBybit = state.credentials.any { it.exchange == AutoExchangeId.BYBIT }
                if (isSignedIn && hasLegacyBybitCredentialsOnDevice && !hasServerBybit) {
                    item(key = "legacy_migration") {
                        V2GlassCard(borderColor = InfoCyan.copy(alpha = 0.35f)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(Icons.Default.Security, contentDescription = null, tint = InfoCyan, modifier = Modifier.size(18.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "On-device Bybit key detected",
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                        color = TextPrimary
                                    )
                                    Text(
                                        text = "Copy to encrypted cloud vault without deleting local Bot Config.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = TextSecondary
                                    )
                                }
                                OutlinedButton(
                                    onClick = onMigrateLegacyBybit,
                                    enabled = !state.isMutating,
                                    border = BorderStroke(1.dp, InfoCyan.copy(alpha = 0.5f)),
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Text("Copy", color = InfoCyan, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }

                // 4. Section Switcher: Open | Closed | Timeline
                item(key = "section_switcher") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (totalUnackTargets > 0) {
                            Surface(
                                color = InfoCyan.copy(alpha = 0.12f),
                                shape = PillShape,
                                border = BorderStroke(1.dp, InfoCyan.copy(alpha = 0.38f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    V2LiveDot(color = InfoCyan, size = 6.dp)
                                    Text(
                                        text = "$totalUnackTargets new/updated AI target alert(s) across open positions",
                                        style = MonoCaption.copy(fontWeight = FontWeight.SemiBold),
                                        color = InfoCyan
                                    )
                                }
                            }
                        }
                        V2SegmentedControl(
                            options = listOf(
                                "Open (${openPositions.size})",
                                "Closed (${closedPositions.size})",
                                "Timeline ($timelineCount)"
                            ),
                            selectedIndex = activeSectionIndex,
                            onSelect = { activeSectionIndex = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("auto_mgmt_section_tabs")
                        )
                    }
                }

                when (activeSectionIndex) {
                    0 -> {
                        if (openPositions.isEmpty()) {
                            item(key = "open_empty") {
                                V2EmptyState(
                                    icon = Icons.Default.TrendingUp,
                                    title = "No open positions detected",
                                    subtitle = "Tap Sync Now after connecting Binance or Bybit to pull real open positions from the exchange."
                                )
                            }
                        } else {
                            itemsIndexed(
                                items = openPositions,
                                key = { _, item -> item.positionKey }
                            ) { idx, item ->
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SmartPositionCard(
                                        item = item,
                                        settings = state.settings,
                                        tracking = state.targetTrackingFor(item.positionKey),
                                        controlsEnabled = controlsEnabled,
                                        initiallyExpanded = idx == 0,
                                        reducedMotion = reducedMotion,
                                        onToggle = { enabled -> onTogglePosition(item.positionKey, enabled) },
                                        onAcknowledgeTargets = { onAcknowledgeTargets(item.positionKey) }
                                    )
                                    GranularTradePermissionsCard(
                                        position = item,
                                        enabled = controlsEnabled,
                                        onUpdatePermissions = onUpdatePositionPermissions
                                    )
                                }
                            }
                        }
                    }

                    1 -> {
                        if (closedPositions.isEmpty()) {
                            item(key = "closed_empty") {
                                V2EmptyState(
                                    icon = Icons.Default.History,
                                    title = "No closed positions yet",
                                    subtitle = "Closed positions confirmed by Binance or Bybit appear here with realized PnL."
                                )
                            }
                        } else {
                            items(
                                items = closedPositions,
                                key = { "closed_${it.positionKey}" }
                            ) { item ->
                                ClosedPositionSummaryCard(item = item)
                            }
                        }
                    }

                    else -> {
                        item(key = "ai_brain_card") {
                            ExternalAiStatusCard(state = state)
                        }
                        item(key = "timeline_section") {
                            V2SectionTitle(
                                title = "AI Activity & Audit Timeline",
                                trailing = {
                                    Text(text = "Real records only", style = MonoCaption, color = TextMuted)
                                }
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            AiActivityTimelineSection(
                                auditLogs = state.auditLogs,
                                events = state.events,
                                targetHistory = allTargetHistory
                            )
                        }
                    }
                }

                item(key = "bottom_spacer") {
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
        }
    }

    if (confirmEmergencyDialog) {
        AlertDialog(
            onDismissRequest = { confirmEmergencyDialog = false },
            containerColor = TerminalSurfaceHigh,
            title = {
                Text("Activate Emergency Stop?", color = BearCrimson, fontWeight = FontWeight.Bold)
            },
            text = {
                Text(
                    "All automatic management switches will be turned OFF immediately. Existing Stop Loss and Take Profit orders already placed on Binance or Bybit will remain intact.",
                    color = TextSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmEmergencyDialog = false
                        onEmergencyStop()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BearCrimson, contentColor = Color(0xFF0A0D12)),
                    modifier = Modifier.testTag("confirm_emergency_stop_btn")
                ) {
                    Text("Activate Stop", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmEmergencyDialog = false }) {
                    Text("Cancel", color = TextSecondary)
                }
            }
        )
    }

    credentialDialogExchange?.let { ex ->
        ServerCredentialDialog(
            exchange = ex,
            defaultEnv = state.settings.environment,
            savedOptions = savedBotConfigCredentials.filter { it.exchange == ex },
            initialSelected = preselectedSavedCredential?.takeIf { it.exchange == ex },
            onDismiss = {
                credentialDialogExchange = null
                preselectedSavedCredential = null
            },
            onSubmit = { env, key, secret, tradeOnly, noWithdraw, ipAck, migrated ->
                credentialDialogExchange = null
                preselectedSavedCredential = null
                onSaveCredentials(ex, env, key, secret, tradeOnly, noWithdraw, ipAck, migrated)
            }
        )
    }
}

@Composable
private fun StatusBanner(text: String, isError: Boolean) {
    val fg = if (isError) BearCrimson else BullEmerald
    val bg = if (isError) BearCrimsonContainer else BullEmeraldContainer
    Surface(
        color = bg.copy(alpha = 0.72f),
        shape = TileShape,
        border = BorderStroke(1.dp, fg.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = if (isError) Icons.Default.Warning else Icons.Default.CheckCircle,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) BearCrimson else TextPrimary,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun EmergencyStopStrip(
    emergencyStop: Boolean,
    enabled: Boolean,
    onTrigger: () -> Unit,
    onReset: () -> Unit
) {
    Surface(
        color = if (emergencyStop) BearCrimsonContainer else DeepNavyCanvas,
        shape = TileShape,
        border = BorderStroke(1.dp, BearCrimson.copy(alpha = if (emergencyStop) 0.75f else 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(BearCrimsonContainer)
            ) {
                Icon(Icons.Default.Block, contentDescription = null, tint = BearCrimson, modifier = Modifier.size(18.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (emergencyStop) "EMERGENCY STOP ACTIVE" else "Emergency Stop",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = if (emergencyStop) BearCrimson else TextPrimary
                )
                Text(
                    text = if (emergencyStop) "Automation halted. Exchange SL/TP kept intact." else "Halts new automation while keeping exchange SL/TP intact.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                    maxLines = 2
                )
            }
            Button(
                onClick = if (emergencyStop) onReset else onTrigger,
                enabled = enabled,
                shape = ButtonShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (emergencyStop) TerminalSurfaceHigh else BearCrimson,
                    contentColor = if (emergencyStop) TextPrimary else Color(0xFF0A0D12)
                ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag(if (emergencyStop) "emergency_reset_btn" else "emergency_stop_btn")
            ) {
                Text(
                    text = if (emergencyStop) "RESUME" else "STOP",
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun ExecutionEngineCard(
    state: AutoManagementDashboardState,
    engineStatus: String,
    engineStatusColor: Color,
    controlsEnabled: Boolean,
    onUpdateGlobal: (Boolean) -> Unit,
    onUpdateBinance: (Boolean) -> Unit,
    onUpdateBybit: (Boolean) -> Unit,
    onUpdateTrailingMode: (String) -> Unit,
    onOpenCredentialDialog: (AutoExchangeId) -> Unit,
    onReconcileNow: () -> Unit
) {
    val settings = state.settings
    val selectedTrailIdx = TRAILING_MODES.indexOfFirst { it.equals(settings.trailingMode, ignoreCase = true) }.coerceAtLeast(0)

    V2GlassCard(borderColor = engineStatusColor.copy(alpha = 0.35f)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Execution Engine",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary
                    )
                    Text(
                        text = "TP Split ${settings.tp1Pct.toInt()}/${settings.tp2Pct.toInt()}/${settings.tp3Pct.toInt()}/${settings.runnerPct.toInt()}% · Trend SL/TP Sync",
                        style = MonoCaption,
                        color = TextMuted
                    )
                }
                V2Badge(text = engineStatus, fgColor = engineStatusColor, shape = PillShape)
            }

            // Global switch row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Global Auto Management",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = TextPrimary
                    )
                    Text(
                        text = "Authorizes AI SL/TP shifts, break-even, profit lock & trailing.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                V2Switch(
                    checked = settings.globalEnabled,
                    onCheckedChange = { if (controlsEnabled) onUpdateGlobal(it) },
                    useGreen = true,
                    contentDescription = "Toggle Global Auto Management",
                    modifier = Modifier
                        .alpha(if (controlsEnabled) 1f else 0.45f)
                        .testTag("auto_global_switch")
                )
            }

            HorizontalDivider(color = TerminalBorder, thickness = 1.dp)

            // Compact side-by-side Exchange Connection Cards
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ExchangeConnectionCard(
                    exchange = AutoExchangeId.BINANCE,
                    environment = settings.environment,
                    connectionStatus = state.connectionStatusFor(AutoExchangeId.BINANCE),
                    maskedKey = state.maskedKeyFor(AutoExchangeId.BINANCE),
                    enabled = settings.binanceEnabled,
                    controlsEnabled = controlsEnabled,
                    onToggle = onUpdateBinance,
                    onConfigure = { onOpenCredentialDialog(AutoExchangeId.BINANCE) },
                    modifier = Modifier.weight(1f)
                )
                ExchangeConnectionCard(
                    exchange = AutoExchangeId.BYBIT,
                    environment = settings.environment,
                    connectionStatus = state.connectionStatusFor(AutoExchangeId.BYBIT),
                    maskedKey = state.maskedKeyFor(AutoExchangeId.BYBIT),
                    enabled = settings.bybitEnabled,
                    controlsEnabled = controlsEnabled,
                    onToggle = onUpdateBybit,
                    onConfigure = { onOpenCredentialDialog(AutoExchangeId.BYBIT) },
                    modifier = Modifier.weight(1f)
                )
            }

            // Trailing Mode
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Trailing & Trend Mode",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = TextPrimary
                    )
                    Text(
                        text = "BE @ ${settings.breakEvenTriggerR}R",
                        style = MonoCaption,
                        color = TextMuted
                    )
                }
                V2SegmentedControl(
                    options = TRAILING_MODES,
                    selectedIndex = selectedTrailIdx,
                    onSelect = { idx -> onUpdateTrailingMode(TRAILING_MODES[idx]) },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Primary actions: Configure keys + Sync Now
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { onOpenCredentialDialog(AutoExchangeId.BINANCE) },
                    shape = ButtonShape,
                    border = BorderStroke(1.dp, TerminalBorder),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Text("Binance Key", color = TextPrimary, fontSize = 12.sp, maxLines = 1)
                }
                OutlinedButton(
                    onClick = { onOpenCredentialDialog(AutoExchangeId.BYBIT) },
                    shape = ButtonShape,
                    border = BorderStroke(1.dp, TerminalBorder),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Text("Bybit Key", color = TextPrimary, fontSize = 12.sp, maxLines = 1)
                }
                Button(
                    onClick = onReconcileNow,
                    enabled = !state.isReconciling && !state.isMutating,
                    shape = ButtonShape,
                    colors = ButtonDefaults.buttonColors(containerColor = TextPrimary, contentColor = ObsidianBg),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(0.95f)
                        .height(48.dp)
                        .testTag("auto_sync_now_btn")
                ) {
                    Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Sync", fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun SavedCredentialsCard(
    missingOnServer: List<SavedBotConfigCredential>,
    onSelect: (SavedBotConfigCredential) -> Unit
) {
    V2GlassCard(borderColor = BinanceGold.copy(alpha = 0.35f)) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Saved in Bot Config · Ready to Encrypt",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = BinanceGold
            )
            missingOnServer.forEach { saved ->
                OutlinedButton(
                    onClick = { onSelect(saved) },
                    border = BorderStroke(1.dp, TerminalBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                ) {
                    Text(
                        text = "${saved.exchange.displayName} ${saved.environment.label} (${saved.maskedKey})",
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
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
                    Text(text = "Saved in Bot Config", style = MonoCaption, color = BinanceGold)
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
                Text(text = "Endpoint: $endpointHint", style = MonoCaption, color = BinanceGold)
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
