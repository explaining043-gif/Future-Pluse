package com.example.orion

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.theme.BadgeShape
import com.example.ui.theme.CardShape
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OrionEngineScreen(
    state: OrionDashboardState,
    isSignedIn: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onAnalyzeSymbol: (OrionExchangeId, String) -> Unit,
    onRunBacktest: (OrionExchangeId, String) -> Unit,
    onToggleShadowMode: (Boolean) -> Unit,
    onSwitchEngine: (String) -> Unit,
    onOpenAccountSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler { onBack() }

    var selectedExchange by rememberSaveable { mutableStateOf(OrionExchangeId.BINANCE) }
    var symbolInput by rememberSaveable { mutableStateOf("BTCUSDT") }

    val colorScheme = MaterialTheme.colorScheme
    val backgroundBrush = Brush.verticalGradient(
        colors = listOf(colorScheme.background, colorScheme.surface.copy(alpha = 0.92f), colorScheme.background)
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(backgroundBrush)
    ) {
        // Header
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp)
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("orion_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = colorScheme.onBackground
                )
            }
            EngineLogoBadge(
                engineId = state.preferences.activeEngine,
                size = 36.dp,
                cornerRadius = 10.dp,
                isActive = true
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "ORION AI Engine",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                    color = colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Active: ${state.preferences.activeEngine} • Isolated Engines",
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            val badgeActive = state.preferences.activeEngine.equals("ORION", ignoreCase = true)
            Surface(
                shape = BadgeShape,
                color = (if (badgeActive) colorScheme.secondary else colorScheme.tertiary).copy(alpha = 0.16f),
                border = BorderStroke(1.dp, (if (badgeActive) colorScheme.secondary else colorScheme.tertiary).copy(alpha = 0.45f))
            ) {
                Text(
                    text = if (badgeActive) "ORION ON" else "SHADOW",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = if (badgeActive) colorScheme.secondary else colorScheme.tertiary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
            IconButton(
                onClick = onRefresh,
                enabled = !state.isLoading,
                modifier = Modifier.testTag("orion_refresh_button")
            ) {
                if (state.isLoading) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Refresh ORION dashboard",
                        tint = colorScheme.primary
                    )
                }
            }
        }

        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 760.dp)
            ) {
                if (!isSignedIn) {
                    item(key = "orion_signin") {
                        Card(
                            shape = CardShape,
                            colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceVariant),
                            border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.35f))
                        ) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    text = "Sign in to access ORION Cloud Shadow Mode",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = colorScheme.onSurface
                                )
                                Text(
                                    text = "ORION decisions are Cloud-First and isolated per user from ATLAS. No live orders are ever placed.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colorScheme.onSurfaceVariant
                                )
                                Button(
                                    onClick = onOpenAccountSheet,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("orion_signin_button")
                                ) {
                                    Text("Sign In / Create Account")
                                }
                            }
                        }
                    }
                }

                state.errorMessage?.let { err ->
                    item(key = "orion_error") {
                        Surface(
                            shape = CardShape,
                            color = colorScheme.errorContainer,
                            border = BorderStroke(1.dp, colorScheme.error.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = colorScheme.onErrorContainer,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }

                state.statusBanner?.let { msg ->
                    item(key = "orion_banner") {
                        Surface(
                            shape = CardShape,
                            color = colorScheme.secondaryContainer,
                            border = BorderStroke(1.dp, colorScheme.secondary.copy(alpha = 0.4f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }

                // Dual Engine Switcher with exact uploaded ATLAS & ORION logos
                item(key = "orion_dual_switcher") {
                    DualEngineSwitcherCard(
                        activeEngine = state.preferences.activeEngine,
                        onSwitchEngine = onSwitchEngine
                    )
                }

                // Engine Isolation & Safety Card
                item(key = "orion_isolation") {
                    Card(
                        shape = CardShape,
                        colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
                        border = BorderStroke(1.dp, colorScheme.outlineVariant)
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Default.Shield, contentDescription = null, tint = colorScheme.secondary, modifier = Modifier.size(18.dp))
                                Text(
                                    text = "Engine Isolation & Safety Gate",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = colorScheme.onSurface
                                )
                            }
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Production Active Engine", style = MaterialTheme.typography.bodySmall, color = colorScheme.onSurfaceVariant)
                                Text(
                                    text = state.preferences.activeEngine,
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.ExtraBold),
                                    color = colorScheme.primary
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("ORION Shadow Mode", style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold), color = colorScheme.onSurface)
                                    Text("Observes live markets with zero orders & zero ATLAS overlap.", style = MaterialTheme.typography.labelSmall, color = colorScheme.onSurfaceVariant)
                                }
                                Switch(
                                    checked = state.preferences.orionShadowModeEnabled,
                                    onCheckedChange = onToggleShadowMode,
                                    enabled = isSignedIn,
                                    modifier = Modifier.testTag("orion_shadow_toggle")
                                )
                            }
                            Text(
                                text = if (state.preferences.orionProductionApproved) {
                                    "Production promotion explicitly approved."
                                } else {
                                    "Production activation locked until Backtesting, Shadow Mode, and explicit approval complete."
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // Analyze & Backtest Controls
                item(key = "orion_controls") {
                    Card(
                        shape = CardShape,
                        colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
                        border = BorderStroke(1.dp, colorScheme.outlineVariant)
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Default.Science, contentDescription = null, tint = colorScheme.tertiary, modifier = Modifier.size(18.dp))
                                Text(
                                    text = "Run Isolated ORION Analysis",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = colorScheme.onSurface
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OrionExchangeId.entries.forEach { ex ->
                                    FilterChip(
                                        selected = selectedExchange == ex,
                                        onClick = { selectedExchange = ex },
                                        label = { Text("${ex.name} PERP") },
                                        modifier = Modifier.testTag("orion_exchange_${ex.name.lowercase()}")
                                    )
                                }
                            }
                            OutlinedTextField(
                                value = symbolInput,
                                onValueChange = { symbolInput = it.uppercase().filter { ch -> ch.isLetterOrDigit() }.take(18) },
                                label = { Text("USDT Perpetual Symbol") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("orion_symbol_input")
                            )
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = { onAnalyzeSymbol(selectedExchange, symbolInput) },
                                    enabled = isSignedIn && !state.isAnalyzing && symbolInput.endsWith("USDT"),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("orion_analyze_button")
                                ) {
                                    if (state.isAnalyzing) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = colorScheme.onPrimary)
                                    } else {
                                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Analyze")
                                    }
                                }
                                OutlinedButton(
                                    onClick = { onRunBacktest(selectedExchange, symbolInput) },
                                    enabled = isSignedIn && !state.isBacktesting && symbolInput.endsWith("USDT"),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("orion_backtest_button")
                                ) {
                                    if (state.isBacktesting) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    } else {
                                        Icon(Icons.Default.Analytics, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Backtest")
                                    }
                                }
                            }
                        }
                    }
                }

                // Latest Decision Cards
                if (state.decisions.isEmpty()) {
                    item(key = "orion_empty_decisions") {
                        Card(
                            shape = CardShape,
                            colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
                            border = BorderStroke(1.dp, colorScheme.outlineVariant)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = colorScheme.onSurfaceVariant, modifier = Modifier.size(28.dp))
                                Text("No ORION Shadow Decisions Yet", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold), color = colorScheme.onSurface)
                                Text(
                                    "Tap Analyze on any Binance or Bybit USDT perpetual pair to run ORION across 1D, 4H, 1H & 15m in Shadow Mode.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else {
                    items(state.decisions, key = { it.signalId }) { dec ->
                        OrionDecisionCard(dec)
                    }
                }

                // Real Backtest Results
                if (state.backtestRuns.isNotEmpty()) {
                    item(key = "orion_bt_header") {
                        Text(
                            text = "Deterministic Backtest Runs (Net of Fees, Slippage & Funding)",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = colorScheme.onBackground
                        )
                    }
                    items(state.backtestRuns.indices.toList(), key = { "bt_$it" }) { idx ->
                        val bt = state.backtestRuns[idx]
                        Card(
                            shape = CardShape,
                            colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
                            border = BorderStroke(1.dp, colorScheme.outlineVariant)
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "${bt.exchange} • ${bt.symbol} (${bt.totalTrades} trades)",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = colorScheme.onSurface
                                )
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    MetricPill("Win Rate", "${bt.winRatePct}%", colorScheme.onSurface)
                                    MetricPill(
                                        "Net PnL",
                                        String.format(Locale.US, "%+.2f%%", bt.netProfitPctAfterCosts),
                                        if (bt.netProfitPctAfterCosts >= 0) colorScheme.secondary else colorScheme.error
                                    )
                                    MetricPill("PF", String.format(Locale.US, "%.2f", bt.profitFactor), colorScheme.primary)
                                    MetricPill("Max DD", String.format(Locale.US, "%.2f%%", bt.maxDrawdownPct), colorScheme.error)
                                    MetricPill("Late", "${bt.lateEntryCount}", colorScheme.onSurfaceVariant)
                                }
                                Text(
                                    text = "Costs deducted: Fee ${bt.feePctRoundTrip}% • Slip ${bt.slippagePctRoundTrip}% • Funding ${bt.fundingPct}%",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OrionDecisionCard(dec: OrionDecisionUi) {
    val cs = MaterialTheme.colorScheme
    val statusColor = when (dec.status) {
        OrionStatus.CONFIRMED -> cs.secondary
        OrionStatus.MONITORING -> cs.primary
        OrionStatus.EARLY_SETUP -> cs.tertiary
        OrionStatus.REJECTED -> cs.error
        OrionStatus.WAIT, OrionStatus.DATA_PENDING -> cs.onSurfaceVariant
    }

    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = cs.surface),
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${dec.symbol} ${dec.direction}",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                        color = cs.onSurface
                    )
                    Text(
                        text = "${dec.exchange} • ${dec.engineVersion} • ${if (dec.isShadowMode) "Shadow" else "Active"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant
                    )
                }
                Surface(
                    shape = BadgeShape,
                    color = statusColor.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, statusColor.copy(alpha = 0.55f))
                ) {
                    Text(
                        text = dec.status.name.replace('_', ' '),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = statusColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            // Confidence bar vs adaptive threshold
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        text = "Confidence: ${dec.confidenceLevel.name} (${dec.confidenceScore}%)",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = cs.onSurface
                    )
                    Text(
                        text = "Adaptive Threshold: ${dec.adaptiveThreshold}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant
                    )
                }
                LinearProgressIndicator(
                    progress = { (dec.confidenceScore / 100f).coerceIn(0f, 1f) },
                    color = statusColor,
                    trackColor = cs.surfaceVariant,
                    modifier = Modifier.fillMaxWidth().height(6.dp)
                )
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                InfoChip(dec.marketRegime.replace('_', ' '))
                InfoChip(dec.trendLifecycle.replace('_', ' '))
                InfoChip("Timing: ${dec.entryTimingState.replace('_', ' ')}")
                InfoChip("RevRisk: ${dec.reversalRiskLevel}")
                InfoChip(if (dec.candleClosed) "15m Closed" else "15m Forming")
            }

            if (dec.entryPrice != null && dec.stopLoss != null && dec.takeProfitLevels.isNotEmpty()) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    MetricPill("Entry", formatPrice(dec.entryPrice), cs.onSurface)
                    MetricPill("SL", formatPrice(dec.stopLoss), cs.error)
                    MetricPill("TP1", formatPrice(dec.takeProfitLevels.first()), cs.secondary)
                    MetricPill("Net R:R", dec.netRiskReward?.let { String.format(Locale.US, "%.2f", it) } ?: "—", cs.primary)
                }
            }

            Text(
                text = dec.statusTransitionReason,
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant
            )

            if (dec.mtfRows.isNotEmpty()) {
                HorizontalDivider(color = cs.outlineVariant)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    dec.mtfRows.forEach { row ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(
                                text = "${row.timeframe} ${row.role}",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = cs.onSurface
                            )
                            Text(
                                text = "${row.bias} • ${row.structure}",
                                style = MaterialTheme.typography.labelSmall,
                                color = when (row.bias) {
                                    "LONG" -> cs.secondary
                                    "SHORT" -> cs.error
                                    else -> cs.onSurfaceVariant
                                }
                            )
                        }
                    }
                }
            }

            if (dec.annotations.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    dec.annotations.take(5).forEach { ann ->
                        InfoChip(ann.label)
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoChip(text: String) {
    Surface(
        shape = BadgeShape,
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun MetricPill(label: String, value: String, valueColor: Color) {
    Column {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text = value, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = valueColor)
    }
}

private fun formatPrice(p: Double): String = when {
    p >= 1000.0 -> String.format(Locale.US, "%.2f", p)
    p >= 1.0 -> String.format(Locale.US, "%.4f", p)
    else -> String.format(Locale.US, "%.6f", p)
}
