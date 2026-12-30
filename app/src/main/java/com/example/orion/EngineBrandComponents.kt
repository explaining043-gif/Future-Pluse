package com.example.orion

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.material3.CircularProgressIndicator
import com.example.R
import com.example.engine.EngineActivationStatus
import com.example.ui.theme.BadgeShape
import com.example.ui.theme.CardShape

/**
 * Compact verified active-engine indicator pill for production screens (Chart Bot, Auto Scan, Alerts, Trades).
 * Displays exact uploaded logo, engine ID, version, and Cloud sync/activation status.
 */
@Composable
fun ActiveEngineStatusPill(
    engineId: String,
    engineVersion: String,
    activationStatus: EngineActivationStatus = EngineActivationStatus.ACTIVE,
    selectionRevision: Long = 1L,
    isShadowMode: Boolean = false,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val cs = MaterialTheme.colorScheme
    val isOrion = engineId.equals("ORION", ignoreCase = true)
    val isTriton = engineId.equals("TRITON", ignoreCase = true)
    val tritonAccent = Color(0xFF75E055)
    val accent = when {
        activationStatus == EngineActivationStatus.SWITCH_FAILED ||
            activationStatus == EngineActivationStatus.VERSION_MISMATCH -> cs.error
        activationStatus == EngineActivationStatus.SWITCH_PENDING ||
            activationStatus == EngineActivationStatus.SYNC_PENDING -> cs.tertiary
        isOrion -> cs.secondary
        isTriton -> tritonAccent
        else -> Color(0xFFFAFAFA)
    }
    val statusText = when {
        activationStatus == EngineActivationStatus.SWITCH_PENDING -> "Switching…"
        activationStatus == EngineActivationStatus.SYNC_PENDING -> "Sync pending"
        activationStatus == EngineActivationStatus.SWITCH_FAILED -> "Switch failed"
        activationStatus == EngineActivationStatus.VERSION_MISMATCH -> "Version mismatch"
        isOrion && isShadowMode -> "Shadow"
        else -> "Verified"
    }
    val displayEngineName = when {
        isOrion -> "ORION"
        isTriton -> "TRITON"
        else -> "ATLAS"
    }

    Surface(
        shape = BadgeShape,
        color = Color(0xFF171717),
        border = BorderStroke(1.dp, if (isTriton) tritonAccent.copy(alpha = 0.4f) else Color(0x18FFFFFF)),
        modifier = modifier
            .then(
                if (onClick != null) {
                    Modifier
                        .minimumInteractiveComponentSize()
                        .clickable(onClick = onClick)
                } else {
                    Modifier
                }
            )
            .testTag("active_engine_status_pill")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            EngineLogoBadge(
                engineId = engineId,
                size = 18.dp,
                cornerRadius = 4.dp,
                isActive = activationStatus == EngineActivationStatus.ACTIVE
            )
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .clip(RoundedCornerShape(50))
                    .background(accent)
            )
            Text(
                text = "$displayEngineName • $statusText",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = Color(0xFFFAFAFA),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${engineVersion.take(12)} r$selectionRevision",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF737373),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
        }
    }
}

/**
 * Displays the user's exact uploaded logo mark for ORION, TRITON, or ATLAS.
 */
@Composable
fun EngineLogoBadge(
    engineId: String,
    size: Dp = 44.dp,
    cornerRadius: Dp = 12.dp,
    isActive: Boolean = false,
    modifier: Modifier = Modifier
) {
    val isOrion = engineId.equals("ORION", ignoreCase = true)
    val isTriton = engineId.equals("TRITON", ignoreCase = true)
    val drawableRes = when {
        isOrion -> R.drawable.ic_engine_orion
        isTriton -> R.drawable.ic_engine_triton
        else -> R.drawable.ic_engine_atlas
    }
    val contentDesc = when {
        isOrion -> "ORION engine logo"
        isTriton -> "TRITON engine logo"
        else -> "ATLAS engine logo"
    }
    val borderColor by animateColorAsState(
        targetValue = when {
            isActive && isTriton -> Color(0xFF75E055).copy(alpha = 0.72f)
            isActive -> Color(0x40FFFFFF)
            else -> Color(0x18FFFFFF)
        },
        animationSpec = spring(),
        label = "engine_logo_border"
    )
    val shape = RoundedCornerShape(cornerRadius)

    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .border(width = 1.dp, color = borderColor, shape = shape)
    ) {
        Image(
            painter = painterResource(id = drawableRes),
            contentDescription = contentDesc,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .matchParentSize()
                .clip(shape)
        )
    }
}

/**
 * Interactive Dual Engine Switcher (ATLAS <-> ORION) featuring the exact uploaded logos.
 * Requires an explicit confirmation dialog when switching from ATLAS to ORION so live trading
 * stays OFF and engine isolation stays crystal clear.
 */
@Composable
fun DualEngineSwitcherCard(
    activeEngine: String,
    engineVersion: String = "v4-adaptive-persistence",
    selectionRevision: Long = 1L,
    activationStatus: EngineActivationStatus = EngineActivationStatus.ACTIVE,
    pendingTargetEngine: String? = null,
    errorMessage: String? = null,
    onSwitchEngine: (targetEngine: String) -> Unit,
    onOpenOrionConsole: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val cs = MaterialTheme.colorScheme
    val normalizedActive = when (activeEngine.trim().uppercase()) {
        "ORION" -> "ORION"
        "TRITON" -> "TRITON"
        else -> "ATLAS"
    }
    val tritonAccent = Color(0xFF75E055)
    val isSwitching = activationStatus == EngineActivationStatus.SWITCH_PENDING
    var pendingTarget by remember { mutableStateOf<String?>(null) }

    val badgeColor = when (activationStatus) {
        EngineActivationStatus.ACTIVE -> if (normalizedActive == "TRITON") tritonAccent else cs.secondary
        EngineActivationStatus.SWITCH_PENDING, EngineActivationStatus.SYNC_PENDING -> cs.tertiary
        EngineActivationStatus.SWITCH_FAILED, EngineActivationStatus.VERSION_MISMATCH -> cs.error
    }

    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = cs.surface),
        border = BorderStroke(1.dp, cs.outlineVariant),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Trading Engine Switcher",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                        color = cs.onSurface
                    )
                    Text(
                        text = if (isSwitching && pendingTargetEngine != null) {
                            "Waiting for Cloud confirmation to activate $pendingTargetEngine…"
                        } else {
                            "Verified: $normalizedActive ($engineVersion • rev $selectionRevision)"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Surface(
                    shape = BadgeShape,
                    color = badgeColor.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.45f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        if (isSwitching) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                strokeWidth = 1.5.dp,
                                color = badgeColor
                            )
                        }
                        Text(
                            text = if (activationStatus == EngineActivationStatus.ACTIVE) {
                                normalizedActive
                            } else {
                                "$normalizedActive • ${activationStatus.displayLabel}"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.ExtraBold),
                            color = badgeColor
                        )
                    }
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = cs.errorContainer.copy(alpha = 0.35f),
                    border = BorderStroke(1.dp, cs.error.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.error,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                EngineChoiceTile(
                    engineId = "ATLAS",
                    title = "ATLAS",
                    subtitle = if (normalizedActive == "ATLAS" && activationStatus == EngineActivationStatus.ACTIVE) "Verified" else "Adaptive",
                    isSelected = normalizedActive == "ATLAS",
                    accent = cs.primary,
                    onClick = {
                        if (!isSwitching && normalizedActive != "ATLAS") {
                            pendingTarget = "ATLAS"
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("switch_engine_atlas")
                )

                EngineChoiceTile(
                    engineId = "ORION",
                    title = "ORION",
                    subtitle = if (normalizedActive == "ORION" && activationStatus == EngineActivationStatus.ACTIVE) "Verified" else "Next-Gen AI",
                    isSelected = normalizedActive == "ORION",
                    accent = cs.secondary,
                    onClick = {
                        if (!isSwitching && normalizedActive != "ORION") {
                            pendingTarget = "ORION"
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("switch_engine_orion")
                )

                EngineChoiceTile(
                    engineId = "TRITON",
                    title = "TRITON",
                    subtitle = if (normalizedActive == "TRITON" && activationStatus == EngineActivationStatus.ACTIVE) "Verified" else "Classic",
                    isSelected = normalizedActive == "TRITON",
                    accent = tritonAccent,
                    onClick = {
                        if (!isSwitching && normalizedActive != "TRITON") {
                            pendingTarget = "TRITON"
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("switch_engine_triton")
                )
            }

            if (normalizedActive == "TRITON") {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = tritonAccent.copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, tritonAccent.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "TRITON runs the verified Dec. 13 FuturePlus engine (TechnicalAnalyzer + pre-HistoricalIntelligence 4-TF MTF cloud logic), isolated from ATLAS & ORION.",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFD4D4D4),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }
            }

            if (onOpenOrionConsole != null) {
                OutlinedButton(
                    onClick = onOpenOrionConsole,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, Color(0x26FFFFFF)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("open_orion_engine_button")
                ) {
                    Text(
                        text = if (normalizedActive == "ORION") "Open ORION Console" else "Open ORION Shadow Console",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                        color = Color(0xFFFAFAFA)
                    )
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        tint = Color(0xFFA3A3A3),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }

    pendingTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingTarget = null },
            icon = {
                EngineLogoBadge(
                    engineId = target,
                    size = 52.dp,
                    cornerRadius = 14.dp,
                    isActive = true
                )
            },
            title = {
                Text(
                    text = "Switch to $target Engine?",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            },
            text = {
                Text(
                    text = when (target) {
                        "ORION" -> "This switches your selected engine to ORION (1D/4H/1H/15m Adaptive Intelligence). Existing ATLAS and TRITON history remain untouched, and live auto-trading stays OFF."
                        "TRITON" -> "This switches your selected engine to TRITON (independent classic indicator engine). Existing ATLAS and ORION history remain untouched, and live auto-trading stays OFF."
                        else -> "This switches your selected engine back to ATLAS. Existing ORION and TRITON history and open positions remain untouched."
                    },
                    style = MaterialTheme.typography.bodySmall
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onSwitchEngine(target)
                        pendingTarget = null
                    },
                    modifier = Modifier.testTag("confirm_switch_engine_button")
                ) {
                    Text("Switch to $target")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingTarget = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun EngineChoiceTile(
    engineId: String,
    title: String,
    subtitle: String,
    isSelected: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cs = MaterialTheme.colorScheme
    val borderColor by animateColorAsState(
        targetValue = if (isSelected) Color(0x40FFFFFF) else Color(0x18FFFFFF),
        animationSpec = spring(),
        label = "engine_tile_border"
    )
    val bgColor by animateColorAsState(
        targetValue = if (isSelected) Color(0xFF1F1F1F) else Color(0xFF171717),
        animationSpec = spring(),
        label = "engine_tile_bg"
    )

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(contentAlignment = Alignment.TopEnd, modifier = Modifier.fillMaxWidth()) {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    EngineLogoBadge(
                        engineId = engineId,
                        size = 52.dp,
                        cornerRadius = 10.dp,
                        isActive = isSelected
                    )
                }
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "$title active",
                        tint = accent,
                        modifier = Modifier
                            .size(18.dp)
                            .background(Color(0xFF1F1F1F), RoundedCornerShape(9.dp))
                    )
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Color(0xFFFAFAFA),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (isSelected) "Active • $subtitle" else subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isSelected) Color(0xFFA3A3A3) else Color(0xFF737373),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
