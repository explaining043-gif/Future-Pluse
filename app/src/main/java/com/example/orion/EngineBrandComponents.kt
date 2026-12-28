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
import com.example.R
import com.example.ui.theme.BadgeShape
import com.example.ui.theme.CardShape

/**
 * Displays the user's exact uploaded logo mark for ORION or ATLAS.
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
    val drawableRes = if (isOrion) R.drawable.ic_engine_orion else R.drawable.ic_engine_atlas
    val contentDesc = if (isOrion) "ORION engine logo" else "ATLAS engine logo"
    val borderColor by animateColorAsState(
        targetValue = if (isActive) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outlineVariant,
        animationSpec = spring(),
        label = "engine_logo_border"
    )
    val shape = RoundedCornerShape(cornerRadius)

    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .border(width = if (isActive) 2.dp else 1.dp, color = borderColor, shape = shape)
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
    onSwitchEngine: (targetEngine: String) -> Unit,
    onOpenOrionConsole: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val cs = MaterialTheme.colorScheme
    val normalizedActive = if (activeEngine.equals("ORION", ignoreCase = true)) "ORION" else "ATLAS"
    var pendingTarget by remember { mutableStateOf<String?>(null) }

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
                        text = "Tap a logo card to switch between ATLAS and ORION",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant
                    )
                }
                Surface(
                    shape = BadgeShape,
                    color = cs.secondary.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, cs.secondary.copy(alpha = 0.45f))
                ) {
                    Text(
                        text = normalizedActive,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.ExtraBold),
                        color = cs.secondary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                EngineChoiceTile(
                    engineId = "ATLAS",
                    title = "ATLAS",
                    subtitle = "Existing Engine",
                    isSelected = normalizedActive == "ATLAS",
                    accent = cs.primary,
                    onClick = {
                        if (normalizedActive != "ATLAS") {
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
                    subtitle = "Next-Gen AI",
                    isSelected = normalizedActive == "ORION",
                    accent = cs.secondary,
                    onClick = {
                        if (normalizedActive != "ORION") {
                            pendingTarget = "ORION"
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("switch_engine_orion")
                )
            }

            if (onOpenOrionConsole != null) {
                OutlinedButton(
                    onClick = onOpenOrionConsole,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("open_orion_engine_button")
                ) {
                    Text(
                        text = if (normalizedActive == "ORION") "Open ORION Console" else "Open ORION Shadow Console",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }

    pendingTarget?.let { target ->
        val switchingToOrion = target == "ORION"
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
                    text = if (switchingToOrion) {
                        "This switches your selected engine to ORION (1D/4H/1H/15m Adaptive Intelligence). Existing ATLAS history and open positions remain untouched, and live auto-trading stays OFF."
                    } else {
                        "This switches your selected engine back to ATLAS. Existing ORION Shadow Mode history and open positions remain untouched."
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
        targetValue = if (isSelected) accent else cs.outlineVariant,
        animationSpec = spring(),
        label = "engine_tile_border"
    )
    val bgColor by animateColorAsState(
        targetValue = if (isSelected) accent.copy(alpha = 0.12f) else cs.surfaceVariant.copy(alpha = 0.45f),
        animationSpec = spring(),
        label = "engine_tile_bg"
    )

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = bgColor,
        border = BorderStroke(if (isSelected) 1.5.dp else 1.dp, borderColor),
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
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
                        size = 54.dp,
                        cornerRadius = 14.dp,
                        isActive = isSelected
                    )
                }
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "$title active",
                        tint = accent,
                        modifier = Modifier
                            .size(20.dp)
                            .background(cs.surface, RoundedCornerShape(10.dp))
                    )
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                    color = if (isSelected) accent else cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (isSelected) "Active • $subtitle" else subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
