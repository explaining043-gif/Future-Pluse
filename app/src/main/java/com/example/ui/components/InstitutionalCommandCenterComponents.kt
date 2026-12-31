package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.ExchangeAccountRiskUi
import com.example.model.GranularTradePermissions
import com.example.model.ManagedPositionItem
import com.example.model.MarketEmergencyUi
import com.example.model.PortfolioRiskUi
import com.example.model.SystemHealthComponentUi
import com.example.model.SystemHealthUi
import com.example.ui.theme.BearCrimson
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BullEmerald
import com.example.ui.theme.InfoCyan
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import java.util.Locale

@Composable
fun MarketEmergencyBannerCard(
    emergency: MarketEmergencyUi,
    modifier: Modifier = Modifier
) {
    if (!emergency.isAlertActive) return
    val accent = when (emergency.level.uppercase()) {
        "EMERGENCY", "HIGH" -> BearCrimson
        else -> BinanceGold
    }
    V2GlassCard(
        accentColor = accent,
        borderColor = accent.copy(alpha = 0.65f),
        modifier = modifier
            .fillMaxWidth()
            .testTag("market_emergency_banner")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(accent.copy(alpha = 0.08f))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Warning,
                    contentDescription = "Market emergency warning",
                    tint = accent,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "GLOBAL MARKET ${emergency.level.uppercase()}",
                    color = accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp
                )
                Spacer(Modifier.weight(1f))
                if (emergency.suspendNewEntries) {
                    V2Badge(text = "ENTRIES PAUSED", fgColor = accent)
                }
            }
            Text(
                text = emergency.summary,
                color = TextPrimary,
                fontSize = 12.sp,
                lineHeight = 16.sp
            )
            emergency.reasons.take(2).forEach { reason ->
                Text(
                    text = "• $reason",
                    color = TextSecondary,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }
            Text(
                text = "Existing exchange SL/TP preserved. Positions are never auto-closed without permission.",
                color = TextMuted,
                fontSize = 10.sp
            )
        }
    }
}

@Composable
fun PortfolioRiskGovernanceCard(
    portfolioRisk: PortfolioRiskUi,
    modifier: Modifier = Modifier
) {
    val riskColor = when (portfolioRisk.riskLevel.uppercase()) {
        "CRITICAL", "HIGH" -> BearCrimson
        "ELEVATED" -> BinanceGold
        else -> BullEmerald
    }
    V2GlassCard(
        accentColor = riskColor,
        borderColor = riskColor.copy(alpha = 0.35f),
        modifier = modifier
            .fillMaxWidth()
            .testTag("portfolio_risk_governance_card")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Shield,
                    contentDescription = "Portfolio risk governance",
                    tint = riskColor,
                    modifier = Modifier.size(18.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "PORTFOLIO RISK GOVERNANCE",
                        color = TextPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp
                    )
                    Text(
                        text = "Binance & Bybit balances isolated per exchange",
                        color = TextMuted,
                        fontSize = 10.sp
                    )
                }
                V2Badge(text = portfolioRisk.riskLevel.uppercase(), fgColor = riskColor)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MetricTile(
                    label = "OPEN",
                    value = portfolioRisk.totalOpenPositions.toString(),
                    accent = TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                MetricTile(
                    label = "LONG / SHORT",
                    value = "${portfolioRisk.aggregateLongCount} / ${portfolioRisk.aggregateShortCount}",
                    accent = InfoCyan,
                    modifier = Modifier.weight(1f)
                )
                MetricTile(
                    label = "BIAS",
                    value = portfolioRisk.netDirectionalBias.replace("_", " "),
                    accent = when (portfolioRisk.netDirectionalBias) {
                        "LONG_HEAVY" -> BullEmerald
                        "SHORT_HEAVY" -> BearCrimson
                        else -> TextSecondary
                    },
                    modifier = Modifier.weight(1.2f)
                )
            }

            if (portfolioRisk.accounts.isNotEmpty()) {
                HorizontalDivider(color = Color.White.copy(alpha = 0.06f))
                portfolioRisk.accounts.forEach { acct ->
                    SeparateExchangeAccountRow(acct)
                }
            }

            if (portfolioRisk.warnings.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    portfolioRisk.warnings.take(3).forEach { w ->
                        Text(
                            text = "⚠ $w",
                            color = BinanceGold,
                            fontSize = 10.sp,
                            lineHeight = 14.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SeparateExchangeAccountRow(acct: ExchangeAccountRiskUi) {
    val accent = if (acct.exchange.name == "BINANCE") BinanceGold else InfoCyan
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color.White.copy(alpha = 0.03f))
            .border(1.dp, Color.White.copy(alpha = 0.05f), RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "${acct.exchange.displayName} · ${acct.environment.label}",
                    color = accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (!acct.connected) {
                    V2Badge(text = "OFFLINE", fgColor = BearCrimson)
                } else if (acct.liquidationProximityWarning) {
                    V2Badge(text = "LIQ WARN", fgColor = BearCrimson)
                }
            }
            Text(
                text = buildString {
                    append("${acct.openPositionsCount} pos")
                    acct.maxPositionLeverage?.let { append(" • Max ${formatClean(it)}x") }
                    acct.grossNotionalUsd?.takeIf { it > 0.0 }?.let { append(" • $${formatClean(it)} notional") }
                },
                color = TextSecondary,
                fontSize = 10.sp,
                fontFamily = JetBrainsMonoFamily
            )
        }
        val pnl = acct.unrealizedPnlUsd
        Text(
            text = if (pnl != null) {
                val sign = if (pnl >= 0) "+" else ""
                "$sign$${formatClean(pnl)}"
            } else "—",
            color = if (pnl == null) TextMuted else if (pnl >= 0) BullEmerald else BearCrimson,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = JetBrainsMonoFamily
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SystemHealthStripCard(
    health: SystemHealthUi,
    modifier: Modifier = Modifier
) {
    if (health.components.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    val overallColor = when (health.overallStatus.uppercase()) {
        "HEALTHY" -> BullEmerald
        "DEGRADED" -> BinanceGold
        "DOWN" -> BearCrimson
        else -> TextMuted
    }
    V2GlassCard(
        accentColor = overallColor,
        borderColor = overallColor.copy(alpha = 0.28f),
        modifier = modifier
            .fillMaxWidth()
            .testTag("system_health_card")
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { expanded = !expanded }
                    .testTag("system_health_toggle"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.HealthAndSafety,
                    contentDescription = "System health status",
                    tint = overallColor,
                    modifier = Modifier.size(18.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "SYSTEM HEALTH TELEMETRY",
                        color = TextPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp
                    )
                    Text(
                        text = if (health.degradedComponents.isEmpty()) {
                            "${health.components.size} subsystems monitored"
                        } else {
                            "${health.degradedComponents.size} subsystem(s) need attention"
                        },
                        color = TextMuted,
                        fontSize = 10.sp
                    )
                }
                V2Badge(text = health.overallStatus.uppercase(), fgColor = overallColor)
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "Collapse health details" else "Expand health details",
                    tint = TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                health.components.forEach { comp ->
                    HealthChip(comp)
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HorizontalDivider(color = Color.White.copy(alpha = 0.06f))
                    health.components.forEach { comp ->
                        val color = healthColor(comp.status)
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = comp.label,
                                    color = TextPrimary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = comp.latencyMs?.let { "${comp.status} · ${it}ms" } ?: comp.status,
                                    color = color,
                                    fontSize = 10.sp,
                                    fontFamily = JetBrainsMonoFamily
                                )
                            }
                            if (comp.detail.isNotBlank()) {
                                Text(
                                    text = comp.detail,
                                    color = TextMuted,
                                    fontSize = 10.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            comp.selfHealingHint?.let { hint ->
                                Text(
                                    text = "→ $hint",
                                    color = InfoCyan,
                                    fontSize = 10.sp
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
private fun HealthChip(comp: SystemHealthComponentUi) {
    val color = healthColor(comp.status)
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.1f))
            .border(1.dp, color.copy(alpha = 0.25f), RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text = comp.label,
            color = TextPrimary,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
fun GranularTradePermissionsCard(
    position: ManagedPositionItem,
    enabled: Boolean,
    onUpdatePermissions: (String, GranularTradePermissions) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val perms = position.permissions
    val modeColor = when (perms.modeLabel) {
        "FULL_AUTO" -> BullEmerald
        "PARTIAL_AUTO" -> BinanceGold
        else -> InfoCyan
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.03f))
            .border(1.dp, modeColor.copy(alpha = 0.25f), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp)
            .testTag("granular_permissions_card_${position.symbol}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable { expanded = !expanded }
                .testTag("granular_permissions_toggle_${position.symbol}"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Tune,
                contentDescription = "Trade execution permissions",
                tint = modeColor,
                modifier = Modifier.size(16.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${position.symbol} · ${position.exchange.displayName} Permissions",
                    color = TextPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = buildString {
                        append("${perms.enabledCount}/5 auto actions enabled")
                        position.reversalState?.let { append(" • $it") }
                        position.activeScenario?.let { append(" • $it") }
                    },
                    color = TextMuted,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            V2Badge(text = perms.modeDisplayName, fgColor = modeColor)
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = if (expanded) "Collapse permissions" else "Expand permissions",
                tint = TextSecondary,
                modifier = Modifier.size(18.dp)
            )
        }

        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                HorizontalDivider(color = Color.White.copy(alpha = 0.06f))
                PermissionToggleRow(
                    label = "Partial Take Profit",
                    description = "Allow TP1 / TP2 / TP3 reduce-only scaling",
                    checked = perms.allowPartialTp,
                    enabled = enabled,
                    tag = "perm_partial_tp_${position.symbol}",
                    onChange = { onUpdatePermissions(position.positionKey, perms.copy(allowPartialTp = it)) }
                )
                PermissionToggleRow(
                    label = "Stop-Loss Adjustment",
                    description = "Allow initial SL placement & tightening",
                    checked = perms.allowSlAdjustment,
                    enabled = enabled,
                    tag = "perm_sl_adjust_${position.symbol}",
                    onChange = { onUpdatePermissions(position.positionKey, perms.copy(allowSlAdjustment = it)) }
                )
                PermissionToggleRow(
                    label = "Break-Even Protection",
                    description = "Move SL to net break-even once protected",
                    checked = perms.allowBreakEven,
                    enabled = enabled,
                    tag = "perm_break_even_${position.symbol}",
                    onChange = { onUpdatePermissions(position.positionKey, perms.copy(allowBreakEven = it)) }
                )
                PermissionToggleRow(
                    label = "Trailing Stop-Loss",
                    description = "Ratchet SL monotonically with trend",
                    checked = perms.allowTrailingSl,
                    enabled = enabled,
                    tag = "perm_trailing_sl_${position.symbol}",
                    onChange = { onUpdatePermissions(position.positionKey, perms.copy(allowTrailingSl = it)) }
                )
                PermissionToggleRow(
                    label = "Full Exit on Termination",
                    description = "Allow full reduce-only exit on confirmed reversal",
                    checked = perms.allowFullExit,
                    enabled = enabled,
                    tag = "perm_full_exit_${position.symbol}",
                    onChange = { onUpdatePermissions(position.positionKey, perms.copy(allowFullExit = it)) }
                )
            }
        }
    }
}

@Composable
private fun PermissionToggleRow(
    label: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    tag: String,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .alpha(if (enabled) 1f else 0.55f)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(text = label, color = TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Medium)
            Text(text = description, color = TextMuted, fontSize = 10.sp)
        }
        V2Switch(
            checked = checked,
            onCheckedChange = { if (enabled) onChange(it) },
            contentDescription = label,
            modifier = Modifier.testTag(tag)
        )
    }
}

@Composable
private fun MetricTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color.White.copy(alpha = 0.03f))
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Text(text = label, color = TextMuted, fontSize = 9.sp, letterSpacing = 0.5.sp)
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            color = accent,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = JetBrainsMonoFamily,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun healthColor(status: String): Color = when (status.uppercase()) {
    "HEALTHY" -> BullEmerald
    "DEGRADED" -> BinanceGold
    "DOWN" -> BearCrimson
    "NOT_CONFIGURED" -> InfoCyan
    else -> TextMuted
}

private fun formatClean(value: Double): String =
    String.format(Locale.US, if (value % 1.0 == 0.0) "%.0f" else "%.2f", value)
