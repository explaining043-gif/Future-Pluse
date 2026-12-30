package com.example.ui.components

import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.AiTargetBadgeKind
import com.example.model.AiTargetChangeRecord
import com.example.model.AiTargetSnapshot
import com.example.model.AutoExchangeEnvironment
import com.example.model.AutoExchangeId
import com.example.model.AutoManagementEventType
import com.example.model.AutoManagementSettings
import com.example.model.AutoManagementTargetMath
import com.example.model.AutoPositionEventItem
import com.example.model.ManagedPositionItem
import com.example.model.ManagementAuditLogEntry
import com.example.model.PositionTargetTrackingState
import com.example.model.SmartSlStatus
import com.example.model.TargetProgressMetrics
import com.example.model.TimelineEntryCategory
import com.example.ui.theme.BadgeShape
import com.example.ui.theme.BearCrimson
import com.example.ui.theme.BearCrimsonContainer
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BinanceGoldContainer
import com.example.ui.theme.BullEmerald
import com.example.ui.theme.BullEmeraldContainer
import com.example.ui.theme.DeepNavyCanvas
import com.example.ui.theme.InfoCyan
import com.example.ui.theme.InfoCyanContainer
import com.example.ui.theme.MonoCaption
import com.example.ui.theme.OrangeEma
import com.example.ui.theme.PillShape
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalSurface
import com.example.ui.theme.TerminalSurfaceHigh
import com.example.ui.theme.TerminalSurfaceHighest
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TileShape
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            val scale = Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            )
            scale == 0f
        }.getOrDefault(false)
    }
}

fun formatCompactTimestamp(tsMs: Long?): String {
    if (tsMs == null || tsMs <= 0L) return "—"
    val diffMs = System.currentTimeMillis() - tsMs
    return when {
        diffMs in 0..59_999L -> "Just now"
        diffMs in 60_000L..3_599_999L -> "${diffMs / 60_000L}m ago"
        diffMs in 3_600_000L..86_399_999L -> "${diffMs / 3_600_000L}h ago"
        else -> SimpleDateFormat("MM/dd HH:mm", Locale.US).format(Date(tsMs))
    }
}

private fun formatQtyCompact(v: Double): String = when {
    v >= 1000.0 -> String.format(Locale.US, "%.1f", v)
    v >= 10.0 -> String.format(Locale.US, "%.2f", v)
    v >= 1.0 -> String.format(Locale.US, "%.3f", v)
    v <= 0.0 -> "0"
    else -> String.format(Locale.US, "%.4f", v)
}

/**
 * Compact native Compose Canvas flame vector used ONLY on exchange-confirmed TP hits.
 * Respects reduced-motion by drawing a crisp static flame when animations are disabled.
 */
@Composable
fun AnimatedTpFlameIcon(
    active: Boolean,
    modifier: Modifier = Modifier.size(16.dp),
    reducedMotion: Boolean = false
) {
    val flicker = if (active && !reducedMotion) {
        val transition = rememberInfiniteTransition(label = "tp_flame")
        val anim by transition.animateFloat(
            initialValue = 0.88f,
            targetValue = 1.08f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 520, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "flame_scale"
        )
        anim
    } else 1f

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val outer = Path().apply {
            moveTo(w * 0.5f, h * (0.08f + (1f - flicker) * 0.1f))
            cubicTo(w * 0.86f, h * 0.34f, w * 0.96f, h * 0.72f, w * 0.5f, h * 0.96f)
            cubicTo(w * 0.04f, h * 0.72f, w * 0.14f, h * 0.34f, w * 0.5f, h * (0.08f + (1f - flicker) * 0.1f))
            close()
        }
        drawPath(
            path = outer,
            brush = Brush.verticalGradient(listOf(BinanceGold, OrangeEma, BearCrimson))
        )
        val inner = Path().apply {
            moveTo(w * 0.5f, h * 0.42f)
            cubicTo(w * 0.68f, h * 0.56f, w * 0.72f, h * 0.78f, w * 0.5f, h * 0.90f)
            cubicTo(w * 0.28f, h * 0.78f, w * 0.32f, h * 0.56f, w * 0.5f, h * 0.42f)
            close()
        }
        drawPath(path = inner, color = Color(0xFFFFF3C4))
    }
}

/**
 * One-shot subtle electric-blue glow border for newly generated or updated AI targets.
 */
@Composable
fun AiNewTargetGlowBox(
    hasUnseenUpdate: Boolean,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    var pulseOn by remember(hasUnseenUpdate) { mutableStateOf(hasUnseenUpdate && !reducedMotion) }
    LaunchedEffect(hasUnseenUpdate, reducedMotion) {
        if (hasUnseenUpdate && !reducedMotion) {
            pulseOn = true
            delay(1_100L)
            pulseOn = false
        }
    }
    val borderColor by animateColorAsState(
        targetValue = when {
            pulseOn -> InfoCyan
            hasUnseenUpdate -> InfoCyan.copy(alpha = 0.55f)
            else -> TerminalBorder
        },
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 450),
        label = "ai_target_border"
    )
    Surface(
        color = if (hasUnseenUpdate) InfoCyanContainer.copy(alpha = 0.35f) else DeepNavyCanvas,
        shape = TileShape,
        border = BorderStroke(if (hasUnseenUpdate) 1.25.dp else 1.dp, borderColor),
        modifier = modifier.fillMaxWidth()
    ) {
        content()
    }
}

/**
 * Smooth horizontal TP target progress bar with checkered finish-line marker.
 * Clamped below 100% until exchange confirms TP hit; glows emerald when TARGET NEAR.
 */
@Composable
fun AnimatedFinishLineProgressBar(
    metrics: TargetProgressMetrics,
    accentColor: Color,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier
) {
    val targetFraction = if (metrics.isValid) metrics.progressFraction.coerceIn(0f, 1f) else 0f
    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = tween(
            durationMillis = if (reducedMotion) 0 else 480,
            easing = FastOutSlowInEasing
        ),
        label = "tp_progress"
    )
    val nearGlowAlpha = if (metrics.isTargetNear && !metrics.isCompleted && !reducedMotion) {
        val t = rememberInfiniteTransition(label = "near_glow")
        val a by t.animateFloat(
            initialValue = 0.25f,
            targetValue = 0.7f,
            animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse),
            label = "near_alpha"
        )
        a
    } else if (metrics.isTargetNear && !metrics.isCompleted) 0.4f else 0f

    val barColor = when {
        metrics.isCompleted -> BullEmerald
        metrics.isTargetNear -> BullEmerald
        else -> accentColor
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(PillShape)
    ) {
        val h = size.height
        val w = size.width
        val finishZoneW = 8.dp.toPx()
        val trackW = (w - finishZoneW).coerceAtLeast(1f)

        // Track
        drawRoundRect(
            color = TerminalSurfaceHighest,
            topLeft = Offset.Zero,
            size = Size(w, h),
            cornerRadius = CornerRadius(h / 2f, h / 2f)
        )
        // Subtle emerald glow when target is near
        if (nearGlowAlpha > 0f) {
            drawRoundRect(
                color = BullEmerald.copy(alpha = nearGlowAlpha * 0.35f),
                topLeft = Offset.Zero,
                size = Size(w, h),
                cornerRadius = CornerRadius(h / 2f, h / 2f)
            )
        }
        // Progress fill
        val fillW = (trackW * animatedFraction).coerceAtLeast(if (metrics.isValid && animatedFraction > 0.01f) h * 0.9f else 0f)
        if (fillW > 0f) {
            drawRoundRect(
                brush = Brush.horizontalGradient(
                    listOf(barColor.copy(alpha = 0.72f), barColor)
                ),
                topLeft = Offset.Zero,
                size = Size(if (metrics.isCompleted) w else fillW.coerceAtMost(trackW), h),
                cornerRadius = CornerRadius(h / 2f, h / 2f)
            )
        }
        // Finish-line checkered marker at right edge
        val fx = w - finishZoneW
        val cell = h / 2f
        for (row in 0..1) {
            for (col in 0..1) {
                val isLight = (row + col) % 2 == 0
                drawRect(
                    color = if (metrics.isCompleted) {
                        if (isLight) BullEmerald else Color(0xFF07231A)
                    } else {
                        if (isLight) TextPrimary.copy(alpha = 0.65f) else TextMuted.copy(alpha = 0.35f)
                    },
                    topLeft = Offset(fx + col * (finishZoneW / 2f), row * cell),
                    size = Size(finishZoneW / 2f, cell)
                )
            }
        }
    }
}

@Composable
fun ExchangeConnectionCard(
    exchange: AutoExchangeId,
    environment: AutoExchangeEnvironment,
    connectionStatus: String,
    maskedKey: String?,
    enabled: Boolean,
    controlsEnabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onConfigure: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isConfirmedConnected = connectionStatus.startsWith("CONNECTED", ignoreCase = true)
    val isError = connectionStatus.contains("ERROR", ignoreCase = true) ||
        connectionStatus.contains("FAIL", ignoreCase = true)
    val statusColor = when {
        isConfirmedConnected -> BullEmerald
        isError -> BearCrimson
        else -> TextMuted
    }
    val statusLabel = when {
        isConfirmedConnected -> "CONNECTED"
        isError -> "ERROR"
        else -> "NOT CONNECTED"
    }

    Surface(
        color = DeepNavyCanvas,
        shape = TileShape,
        border = BorderStroke(
            1.dp,
            if (isConfirmedConnected && enabled) BullEmerald.copy(alpha = 0.38f) else TerminalBorder
        ),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (exchange == AutoExchangeId.BINANCE) "Binance USDⓈ-M" else "Bybit V5 Linear",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = environment.label,
                        style = MonoCaption,
                        color = BinanceGold
                    )
                }
                V2Switch(
                    checked = enabled,
                    onCheckedChange = { if (controlsEnabled) onToggle(it) },
                    useGreen = true,
                    contentDescription = "Toggle ${exchange.displayName} auto management",
                    modifier = Modifier
                        .alpha(if (controlsEnabled) 1f else 0.45f)
                        .testTag("auto_${exchange.name.lowercase()}_switch")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(statusColor)
                )
                Text(
                    text = statusLabel,
                    style = MonoCaption.copy(fontWeight = FontWeight.SemiBold),
                    color = statusColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = maskedKey ?: "No key set",
                    style = MonoCaption,
                    color = TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = onConfigure,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("auto_${exchange.name.lowercase()}_key_btn")
                ) {
                    Text(
                        text = if (isConfirmedConnected) "Update" else "Connect",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = BinanceGold
                    )
                }
            }
        }
    }
}

@Composable
fun SmartTpTargetPanel(
    item: ManagedPositionItem,
    settings: AutoManagementSettings,
    tracking: PositionTargetTrackingState?,
    reducedMotion: Boolean,
    onAcknowledgeTargets: () -> Unit,
    modifier: Modifier = Modifier
) {
    val unackCount = tracking?.unacknowledgedCount ?: 0

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Section header separating Exchange-Confirmed TP from AI Recommendations
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = InfoCyan,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = "Smart Take Profit Targets",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (unackCount > 0) {
                TextButton(
                    onClick = onAcknowledgeTargets,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("ack_targets_${item.symbol}")
                ) {
                    Text(
                        text = "Mark seen ($unackCount)",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = InfoCyan
                    )
                }
            }
        }

        // Active Exchange-Confirmed TP row (distinct from AI Recommended TP!)
        Surface(
            color = if (item.tpConfirmed && item.exchangeTakeProfit != null && item.exchangeTakeProfit > 0.0) {
                BullEmeraldContainer.copy(alpha = 0.5f)
            } else {
                TerminalSurfaceHigh
            },
            shape = TileShape,
            border = BorderStroke(
                1.dp,
                if (item.tpConfirmed && item.exchangeTakeProfit != null && item.exchangeTakeProfit > 0.0) {
                    BullEmerald.copy(alpha = 0.42f)
                } else {
                    TerminalBorder
                }
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "EXCHANGE-CONFIRMED ACTIVE TP",
                        style = MonoCaption.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                        color = if (item.tpConfirmed) BullEmerald else TextMuted
                    )
                    Text(
                        text = item.exchangeTakeProfit?.takeIf { it > 0.0 }?.let { formatPrice(it) }
                            ?: "No active TP order on exchange",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (item.tpConfirmed && item.exchangeTakeProfit != null) TextPrimary else TextSecondary
                    )
                }
                V2Badge(
                    text = if (item.tpConfirmed && item.exchangeTakeProfit != null && item.exchangeTakeProfit > 0.0) {
                        "CONFIRMED"
                    } else {
                        "UNCONFIRMED"
                    },
                    fgColor = if (item.tpConfirmed && item.exchangeTakeProfit != null && item.exchangeTakeProfit > 0.0) {
                        BullEmerald
                    } else {
                        BinanceGold
                    },
                    shape = PillShape
                )
            }
        }

        // AI Recommended TP1 / TP2 / TP3 rows
        val stages = listOf(
            Triple("TP1", item.suggestedTp1, settings.tp1Pct to (item.tp1Completed to item.tp1ExecutedQty)),
            Triple("TP2", item.suggestedTp2, settings.tp2Pct to (item.tp2Completed to item.tp2ExecutedQty)),
            Triple("TP3", item.suggestedTp3, settings.tp3Pct to (item.tp3Completed to item.tp3ExecutedQty))
        )
        stages.forEach { (stage, targetPrice, meta) ->
            val (splitPct, execPair) = meta
            val (completed, executedQty) = execPair
            val snap = tracking?.snapshotFor(stage)
            val isUnseen = snap != null && !snap.acknowledged &&
                (snap.badgeKind == AiTargetBadgeKind.NEW_TARGET || snap.badgeKind == AiTargetBadgeKind.UPDATED_TARGET)
            val matchedOnExchange = completed ||
                (item.tpConfirmed && AutoManagementTargetMath.isAiTpMatchedOnExchange(targetPrice, item.exchangeTakeProfit))
            val metrics = AutoManagementTargetMath.computeTargetProgress(
                side = item.side,
                entryPrice = item.entryPrice,
                markPrice = item.markPrice,
                targetPrice = targetPrice,
                confirmedCompleted = completed
            )

            AiNewTargetGlowBox(hasUnseenUpdate = isUnseen, reducedMotion = reducedMotion) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            if (completed) {
                                AnimatedTpFlameIcon(
                                    active = true,
                                    reducedMotion = reducedMotion,
                                    modifier = Modifier.size(15.dp)
                                )
                                Icon(
                                    imageVector = Icons.Default.EmojiEvents,
                                    contentDescription = "$stage confirmed hit",
                                    tint = BinanceGold,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                            Text(
                                text = "$stage · ${splitPct.toInt()}%",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = if (completed) BullEmerald else TextPrimary
                            )
                            if (isUnseen) {
                                V2Badge(
                                    text = snap.badgeKind.label,
                                    fgColor = InfoCyan,
                                    bgColor = InfoCyanContainer,
                                    borderColor = InfoCyan.copy(alpha = 0.5f),
                                    shape = PillShape
                                )
                            }
                        }

                        V2Badge(
                            text = when {
                                completed -> "$stage HIT"
                                matchedOnExchange -> "EXCHANGE MATCH"
                                targetPrice != null && targetPrice > 0.0 -> "AI PLAN"
                                else -> "PENDING"
                            },
                            fgColor = when {
                                completed -> BullEmerald
                                matchedOnExchange -> BullEmerald
                                targetPrice != null && targetPrice > 0.0 -> InfoCyan
                                else -> TextMuted
                            },
                            shape = BadgeShape
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        val priceText = targetPrice?.takeIf { it > 0.0 }?.let { formatPrice(it) } ?: "Awaiting AI plan"
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (snap?.previousPrice != null && snap.badgeKind == AiTargetBadgeKind.UPDATED_TARGET) {
                                    "${formatPrice(snap.previousPrice)} → $priceText"
                                } else {
                                    priceText
                                },
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = if (targetPrice != null && targetPrice > 0.0) TextPrimary else TextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val metaLine = buildString {
                                if (completed && executedQty > 0.0) {
                                    append("Filled ${formatQtyCompact(executedQty)}")
                                } else if (metrics.isValid && targetPrice != null && targetPrice > 0.0) {
                                    append(String.format(Locale.US, "%.1f%% · %.2f%% away", metrics.progressPct, metrics.distancePct))
                                } else {
                                    append("Waiting for valid structure target")
                                }
                                snap?.updatedAtMs?.takeIf { it > 0L }?.let {
                                    append(" · ${formatCompactTimestamp(it)}")
                                }
                            }
                            Text(
                                text = metaLine,
                                style = MonoCaption,
                                color = if (metrics.isTargetNear && !completed) BullEmerald else TextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        if (metrics.isTargetNear && !completed) {
                            V2Badge(
                                text = "TARGET NEAR",
                                fgColor = BullEmerald,
                                bgColor = BullEmeraldContainer,
                                shape = PillShape
                            )
                        }
                    }

                    AnimatedFinishLineProgressBar(
                        metrics = metrics,
                        accentColor = if (isUnseen) InfoCyan else BinanceGold,
                        reducedMotion = reducedMotion
                    )

                    if (!snap?.reason.isNullOrBlank() && (isUnseen || snap?.badgeKind == AiTargetBadgeKind.UPDATED_TARGET)) {
                        Text(
                            text = snap!!.reason!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun SmartStopLossPanel(
    item: ManagedPositionItem,
    slSnapshot: AiTargetSnapshot?,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier
) {
    val slStatus = remember(item) { AutoManagementTargetMath.classifySlStatus(item) }
    val tighterPlanned = remember(item) { AutoManagementTargetMath.isPlannedSlTighter(item) }
    val isLong = item.side.equals("LONG", ignoreCase = true)

    val statusColor = when (slStatus) {
        SmartSlStatus.PROFIT_LOCK_ACTIVE, SmartSlStatus.BREAK_EVEN_ACTIVE, SmartSlStatus.SL_CONFIRMED -> BullEmerald
        SmartSlStatus.TRAILING_ACTIVE -> InfoCyan
        SmartSlStatus.SL_UPDATE_PENDING -> BinanceGold
        SmartSlStatus.SL_PROTECTION_ERROR -> BearCrimson
        SmartSlStatus.INITIAL_SL -> TextSecondary
    }

    val flashBg = if (slStatus == SmartSlStatus.PROFIT_LOCK_ACTIVE && !reducedMotion) {
        BullEmeraldContainer.copy(alpha = 0.55f)
    } else if (slStatus == SmartSlStatus.SL_PROTECTION_ERROR) {
        BearCrimsonContainer.copy(alpha = 0.45f)
    } else {
        DeepNavyCanvas
    }

    Surface(
        color = flashBg,
        shape = TileShape,
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.42f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = when (slStatus) {
                            SmartSlStatus.PROFIT_LOCK_ACTIVE -> Icons.Default.Lock
                            SmartSlStatus.SL_PROTECTION_ERROR -> Icons.Default.ErrorOutline
                            else -> Icons.Default.Shield
                        },
                        contentDescription = null,
                        tint = statusColor,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Smart Stop Loss",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = TextPrimary
                    )
                }
                V2Badge(text = slStatus.label, fgColor = statusColor, shape = PillShape)
            }

            // Strictly separate Exchange-Confirmed SL vs AI Planned SL
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SlPriceBox(
                    label = if (item.slConfirmed) "EXCHANGE SL · CONFIRMED" else "EXCHANGE SL · UNVERIFIED",
                    price = item.exchangeStopLoss?.takeIf { it > 0.0 }?.let { formatPrice(it) } ?: "MISSING",
                    fgColor = if (item.slConfirmed && item.exchangeStopLoss != null && item.exchangeStopLoss > 0.0) {
                        BullEmerald
                    } else {
                        BearCrimson
                    },
                    modifier = Modifier.weight(1f)
                )
                SlPriceBox(
                    label = "AI PLANNED SL",
                    price = item.suggestedSl?.takeIf { it > 0.0 }?.let { formatPrice(it) } ?: "None",
                    fgColor = if (tighterPlanned) InfoCyan else TextPrimary,
                    trailingArrow = if (tighterPlanned) (if (isLong) "↑" else "↓") else null,
                    modifier = Modifier.weight(1f)
                )
            }

            // Compact meta line: Entry, Break-Even, Trailing mode, Last update
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val beText = item.netBreakEvenPrice?.takeIf { it > 0.0 }?.let { formatPrice(it) }
                    ?: if (item.breakEvenActivated) "Active" else "Wait"
                Text(
                    text = "BE: $beText · Trail: ${item.trailingMode}",
                    style = MonoCaption,
                    color = if (item.breakEvenActivated) BullEmerald else TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                val updatedAt = slSnapshot?.updatedAtMs?.takeIf { it > 0L } ?: item.lastSmartUpdateAtMs
                if (updatedAt != null && updatedAt > 0L) {
                    Text(
                        text = formatCompactTimestamp(updatedAt),
                        style = MonoCaption,
                        color = TextMuted
                    )
                }
            }

            if (!item.protectionFailureReason.isNullOrBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = BearCrimson,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = item.protectionFailureReason,
                        style = MaterialTheme.typography.bodySmall,
                        color = BearCrimson,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun SlPriceBox(
    label: String,
    price: String,
    fgColor: Color,
    trailingArrow: String? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        color = TerminalSurface,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, TerminalBorder),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Text(
                text = label,
                style = MonoCaption.copy(fontSize = 8.5.sp),
                color = TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = price,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                    color = fgColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (trailingArrow != null) {
                    Text(
                        text = trailingArrow,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = BullEmerald
                    )
                }
            }
        }
    }
}

@Composable
fun ProfitProtectionSummaryRow(
    item: ManagedPositionItem,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        val curRoi = item.currentRoiPct
        val maxRoi = item.maxAchievedRoiPct
        val giveback = item.givebackRoiPct

        ProtectionChip(
            label = "ROI",
            value = curRoi?.let { String.format(Locale.US, "%+.1f%%", it) } ?: "—",
            color = when {
                curRoi == null -> TextMuted
                curRoi >= 0.0 -> BullEmerald
                else -> BearCrimson
            },
            modifier = Modifier.weight(1f)
        )
        ProtectionChip(
            label = "MAX",
            value = maxRoi?.let { String.format(Locale.US, "%+.1f%%", it) } ?: "—",
            color = if ((maxRoi ?: 0.0) > 0.0) BullEmerald else TextSecondary,
            modifier = Modifier.weight(1f)
        )
        ProtectionChip(
            label = "GIVEBACK",
            value = giveback?.let { String.format(Locale.US, "%.1f%%", it) } ?: "—",
            color = when {
                giveback == null -> TextMuted
                giveback >= 15.0 -> BearCrimson
                giveback >= 8.0 -> BinanceGold
                else -> TextSecondary
            },
            modifier = Modifier.weight(1f)
        )
        ProtectionChip(
            label = "LOCK",
            value = when {
                item.profitLockActive -> "ON"
                item.breakEvenActivated -> "BE"
                else -> "WAIT"
            },
            color = if (item.profitLockActive || item.breakEvenActivated) BullEmerald else TextMuted,
            modifier = Modifier.weight(0.9f)
        )
    }
}

@Composable
private fun ProtectionChip(
    label: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        color = TerminalSurfaceHigh,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, TerminalBorder),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(text = label, style = MonoCaption.copy(fontSize = 8.sp), color = TextMuted, maxLines = 1)
            Text(
                text = value,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private data class TimelineUiItem(
    val id: String,
    val category: TimelineEntryCategory,
    val symbol: String,
    val title: String,
    val detail: String,
    val priceText: String?,
    val timestampMs: Long?,
    val timestampLabel: String
)

@Composable
fun AiActivityTimelineSection(
    auditLogs: List<ManagementAuditLogEntry>,
    events: List<AutoPositionEventItem>,
    targetHistory: List<AiTargetChangeRecord>,
    modifier: Modifier = Modifier
) {
    val merged = remember(auditLogs, events, targetHistory) {
        val list = mutableListOf<TimelineUiItem>()

        targetHistory.forEach { rec ->
            val cat = if (rec.exchangeConfirmed) TimelineEntryCategory.EXCHANGE_CONFIRMED else TimelineEntryCategory.AI_DECISION
            val priceDesc = if (rec.previousPrice != null) {
                "${formatPrice(rec.previousPrice)} → ${formatPrice(rec.newPrice)}"
            } else {
                formatPrice(rec.newPrice)
            }
            list.add(
                TimelineUiItem(
                    id = "hist_${rec.id}",
                    category = cat,
                    symbol = rec.symbol.ifBlank { "GLOBAL" },
                    title = "${rec.stage} · ${rec.badgeKind.label.ifBlank { "UPDATE" }}",
                    detail = rec.reason ?: rec.source?.replace('_', ' ') ?: "Target snapshot recorded",
                    priceText = priceDesc,
                    timestampMs = rec.updatedAtMs.takeIf { it > 0L },
                    timestampLabel = formatCompactTimestamp(rec.updatedAtMs)
                )
            )
        }

        events.forEach { ev ->
            val cat = when (ev.eventType) {
                AutoManagementEventType.EXECUTION_FAILED,
                AutoManagementEventType.EXCHANGE_DISCONNECTED,
                AutoManagementEventType.AUTOMATION_SUSPENDED,
                AutoManagementEventType.EMERGENCY_STOP_ACTIVATED -> TimelineEntryCategory.EXECUTION_FAILED
                AutoManagementEventType.TP1_COMPLETED,
                AutoManagementEventType.TP2_COMPLETED,
                AutoManagementEventType.TP3_COMPLETED,
                AutoManagementEventType.BREAK_EVEN_ACTIVATED,
                AutoManagementEventType.TRAILING_STOP_UPDATED,
                AutoManagementEventType.PARTIAL_CLOSE_COMPLETED,
                AutoManagementEventType.FINAL_POSITION_CLOSED,
                AutoManagementEventType.STOP_LOSS_HIT -> TimelineEntryCategory.EXCHANGE_CONFIRMED
                else -> TimelineEntryCategory.AI_DECISION
            }
            list.add(
                TimelineUiItem(
                    id = "ev_${ev.id}",
                    category = cat,
                    symbol = ev.symbol.ifBlank { "GLOBAL" },
                    title = ev.title,
                    detail = ev.body,
                    priceText = ev.closedPct?.let { String.format(Locale.US, "%.0f%% closed", it) },
                    timestampMs = ev.occurredAtMs.takeIf { it > 0L },
                    timestampLabel = formatCompactTimestamp(ev.occurredAtMs)
                )
            )
        }

        auditLogs.forEach { log ->
            val cat = when {
                log.outcome.equals("CONFIRMED", true) -> TimelineEntryCategory.EXCHANGE_CONFIRMED
                log.outcome.equals("FAILED", true) || log.outcome.equals("EMERGENCY_STOP", true) -> TimelineEntryCategory.EXECUTION_FAILED
                log.outcome.equals("SUBMITTED", true) || log.actionType.contains("ORDER", true) -> TimelineEntryCategory.ORDER_SUBMITTED
                else -> TimelineEntryCategory.AI_DECISION
            }
            list.add(
                TimelineUiItem(
                    id = "log_${log.id}",
                    category = cat,
                    symbol = log.symbol ?: "GLOBAL",
                    title = log.actionType.replace('_', ' '),
                    detail = log.reason,
                    priceText = log.avgFillPrice?.takeIf { it > 0.0 }?.let { formatPrice(it) },
                    timestampMs = null,
                    timestampLabel = log.createdAt.take(16).replace('T', ' ')
                )
            )
        }

        list.sortedByDescending { it.timestampMs ?: 0L }.take(60)
    }

    if (merged.isEmpty()) {
        V2EmptyState(
            icon = Icons.Default.Psychology,
            title = "No real AI activity yet",
            subtitle = "Confirmed orders, AI target updates, and execution audit records will appear here automatically."
        )
        return
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        merged.forEach { entry ->
            val color = when (entry.category) {
                TimelineEntryCategory.AI_DECISION -> InfoCyan
                TimelineEntryCategory.ORDER_SUBMITTED -> BinanceGold
                TimelineEntryCategory.EXCHANGE_CONFIRMED -> BullEmerald
                TimelineEntryCategory.EXECUTION_FAILED -> BearCrimson
            }
            val icon = when (entry.category) {
                TimelineEntryCategory.AI_DECISION -> Icons.Default.AutoAwesome
                TimelineEntryCategory.ORDER_SUBMITTED -> Icons.Default.Sync
                TimelineEntryCategory.EXCHANGE_CONFIRMED -> Icons.Default.VerifiedUser
                TimelineEntryCategory.EXECUTION_FAILED -> Icons.Default.ErrorOutline
            }
            Surface(
                color = DeepNavyCanvas,
                shape = TileShape,
                border = BorderStroke(1.dp, color.copy(alpha = 0.28f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(color.copy(alpha = 0.14f))
                    ) {
                        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(15.dp))
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            V2Badge(text = entry.category.label, fgColor = color, shape = BadgeShape)
                            Text(
                                text = entry.symbol,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = TextPrimary,
                                maxLines = 1
                            )
                            Spacer(modifier = Modifier.weight(1f))
                            Text(text = entry.timestampLabel, style = MonoCaption, color = TextMuted)
                        }
                        Text(
                            text = entry.title,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = TextPrimary
                        )
                        Text(
                            text = entry.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!entry.priceText.isNullOrBlank()) {
                            Text(
                                text = entry.priceText,
                                style = MonoCaption.copy(fontWeight = FontWeight.SemiBold),
                                color = color
                            )
                        }
                    }
                }
            }
        }
    }
}
