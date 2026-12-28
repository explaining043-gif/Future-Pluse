package com.example.ui.trades

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Neutral, opaque-border, frame-and-panel UI tokens inspired by https://coss.com/ui.
 * Strictly scoped to the Trades tab so no other screen's theme or styling is changed.
 */
object CossTradeTokens {
    // Neutral dark canvas & surfaces
    val Canvas = Color(0xFF0A0A0A)
    val Frame = Color(0xFF111111)
    val Panel = Color(0xFF171717)
    val PanelElevated = Color(0xFF1F1F1F)
    val Track = Color(0xFF141414)
    val TabActive = Color(0xFF262626)

    // Semi-transparent opaque hairline borders (signature coss.com/ui style)
    val Border = Color(0x18FFFFFF)          // ~9% white
    val BorderStrong = Color(0x26FFFFFF)    // ~15% white
    val Divider = Color(0x12FFFFFF)         // ~7% white

    // Neutral foreground typography hierarchy
    val Foreground = Color(0xFFFAFAFA)
    val Secondary = Color(0xFFA3A3A3)
    val Muted = Color(0xFF737373)

    // Monochrome primary button (Cal.com / coss.com signature CTA)
    val PrimaryBg = Color(0xFFFAFAFA)
    val PrimaryFg = Color(0xFF0A0A0A)

    // Restrained semantic accents (used only for trading meaning: PnL / side / alerts)
    val Positive = Color(0xFF34D399)
    val Negative = Color(0xFFF87171)
    val Warning = Color(0xFFFBBF24)
    val Info = Color(0xFF93C5FD)

    // Base radius scale aligned with coss.com/ui (--radius: 0.625rem / 10dp)
    val FrameShape = RoundedCornerShape(14.dp)
    val PanelShape = RoundedCornerShape(10.dp)
    val ControlShape = RoundedCornerShape(8.dp)
    val BadgeShape = RoundedCornerShape(6.dp)
    val PillShape = CircleShape
}

/**
 * Outer coss.com/ui Frame container that groups a CardPanel and an optional footer strip
 * under one crisp opaque hairline border.
 */
@Composable
fun CossFrame(
    modifier: Modifier = Modifier,
    borderColor: Color = CossTradeTokens.Border,
    containerColor: Color = CossTradeTokens.Frame,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        color = containerColor,
        shape = CossTradeTokens.FrameShape,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

/**
 * Inner elevated CardPanel nested inside a [CossFrame] with clean padding and subtle border.
 */
@Composable
fun CossFramePanel(
    modifier: Modifier = Modifier,
    padding: Dp = 14.dp,
    containerColor: Color = CossTradeTokens.Panel,
    borderColor: Color = CossTradeTokens.Border,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        color = containerColor,
        shape = CossTradeTokens.PanelShape,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(padding),
            content = content
        )
    }
}

/**
 * Crisp neutral or subtly tinted coss.com/ui status badge.
 */
@Composable
fun CossBadge(
    text: String,
    modifier: Modifier = Modifier,
    foreground: Color = CossTradeTokens.Secondary,
    background: Color = Color(0x14FFFFFF),
    borderColor: Color = CossTradeTokens.Border,
    pill: Boolean = false
) {
    val shape = if (pill) CossTradeTokens.PillShape else CossTradeTokens.BadgeShape
    Box(
        modifier = modifier
            .clip(shape)
            .background(background)
            .border(1.dp, borderColor, shape)
            .padding(horizontal = 7.dp, vertical = 2.5.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.1.sp
            ),
            color = foreground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun CossSemanticBadge(
    text: String,
    accent: Color,
    modifier: Modifier = Modifier,
    pill: Boolean = false
) {
    CossBadge(
        text = text,
        foreground = accent,
        background = accent.copy(alpha = 0.10f),
        borderColor = accent.copy(alpha = 0.24f),
        pill = pill,
        modifier = modifier
    )
}

/**
 * Minimal live status indicator dot used inside neutral header pills.
 */
@Composable
fun CossStatusDot(
    color: Color,
    size: Dp = 6.dp,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(color)
    )
}

/**
 * Signature coss.com/ui monochrome primary button (crisp off-white surface, dark ink).
 */
@Composable
fun CossPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: (@Composable () -> Unit)? = null
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = CossTradeTokens.ControlShape,
        elevation = ButtonDefaults.buttonElevation(
            defaultElevation = 0.dp,
            pressedElevation = 0.dp,
            disabledElevation = 0.dp
        ),
        colors = ButtonDefaults.buttonColors(
            containerColor = CossTradeTokens.PrimaryBg,
            contentColor = CossTradeTokens.PrimaryFg,
            disabledContainerColor = Color(0x1FFFFFFF),
            disabledContentColor = CossTradeTokens.Muted
        ),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 42.dp)
    ) {
        if (leadingIcon != null) {
            leadingIcon()
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.1).sp
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Clean coss.com/ui outline/secondary button with crisp opaque hairline border.
 */
@Composable
fun CossOutlineButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accent: Color? = null,
    destructive: Boolean = false,
    leadingIcon: (@Composable () -> Unit)? = null
) {
    val fgColor = when {
        !enabled -> CossTradeTokens.Muted
        destructive -> CossTradeTokens.Negative
        accent != null -> accent
        else -> CossTradeTokens.Foreground
    }
    val bgColor = when {
        !enabled -> Color.Transparent
        destructive -> CossTradeTokens.Negative.copy(alpha = 0.08f)
        accent != null -> accent.copy(alpha = 0.08f)
        else -> Color(0x0DFFFFFF)
    }
    val borderColor = when {
        !enabled -> CossTradeTokens.Divider
        destructive -> CossTradeTokens.Negative.copy(alpha = 0.28f)
        accent != null -> accent.copy(alpha = 0.28f)
        else -> CossTradeTokens.BorderStrong
    }

    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = CossTradeTokens.ControlShape,
        border = BorderStroke(1.dp, borderColor),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = bgColor,
            contentColor = fgColor,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = CossTradeTokens.Muted
        ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 42.dp)
    ) {
        if (leadingIcon != null) {
            leadingIcon()
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = (-0.05).sp
            ),
            color = fgColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Equal-width recessed segmented control inspired by coss.com/ui Tabs.
 */
@Composable
fun <T> CossSegmentedTabs(
    items: List<T>,
    selectedItem: T,
    labelProvider: (T) -> String,
    countProvider: (T) -> Int,
    tagProvider: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = CossTradeTokens.Track,
        shape = CossTradeTokens.PanelShape,
        border = BorderStroke(1.dp, CossTradeTokens.Border),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            items.forEach { item ->
                val selected = item == selectedItem
                val bg by animateColorAsState(
                    targetValue = if (selected) CossTradeTokens.TabActive else Color.Transparent,
                    animationSpec = tween(durationMillis = 140),
                    label = "coss_tab_bg"
                )
                val fg by animateColorAsState(
                    targetValue = if (selected) CossTradeTokens.Foreground else CossTradeTokens.Secondary,
                    animationSpec = tween(durationMillis = 140),
                    label = "coss_tab_fg"
                )
                val count = countProvider(item)
                Surface(
                    color = bg,
                    shape = CossTradeTokens.ControlShape,
                    border = if (selected) BorderStroke(1.dp, CossTradeTokens.BorderStrong) else null,
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .clip(CossTradeTokens.ControlShape)
                        .clickable { onSelect(item) }
                        .testTag(tagProvider(item))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = labelProvider(item),
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            color = fg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Box(
                            modifier = Modifier
                                .clip(CossTradeTokens.PillShape)
                                .background(if (selected) Color(0x22FFFFFF) else Color(0x10FFFFFF))
                                .padding(horizontal = 5.5.dp, vertical = 1.dp)
                        ) {
                            Text(
                                text = count.toString(),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium
                                ),
                                color = if (selected) CossTradeTokens.Foreground else CossTradeTokens.Muted,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}
