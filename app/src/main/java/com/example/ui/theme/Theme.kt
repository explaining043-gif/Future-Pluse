package com.example.ui.theme

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.core.view.WindowCompat

private val FuturesDarkColorScheme = darkColorScheme(
    primary = BinanceGold,
    onPrimary = Color(0xFF141100),
    primaryContainer = BinanceGoldContainer,
    onPrimaryContainer = BinanceGold,
    secondary = BullEmerald,
    onSecondary = Color(0xFF002114),
    secondaryContainer = BullEmeraldContainer,
    onSecondaryContainer = BullEmerald,
    tertiary = InfoCyan,
    onTertiary = Color(0xFF001F2E),
    error = BearCrimson,
    onError = Color(0xFFFFFFFF),
    errorContainer = BearCrimsonContainer,
    onErrorContainer = BearCrimson,
    background = ObsidianBg,
    onBackground = TextPrimary,
    surface = TerminalSurface,
    onSurface = TextPrimary,
    surfaceVariant = TerminalSurfaceHigh,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLow = TerminalSurface,
    surfaceContainer = TerminalSurfaceHigh,
    surfaceContainerHigh = TerminalSurfaceHighest,
    outline = TerminalBorder,
    outlineVariant = TerminalBorderSubtle
)

val FuturesShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(26.dp)
)

val PillShape = RoundedCornerShape(24.dp)
val CardShape = RoundedCornerShape(16.dp)
val ButtonShape = RoundedCornerShape(12.dp)
val BadgeShape = RoundedCornerShape(8.dp)
val TileShape = RoundedCornerShape(12.dp)
val SegControlShape = RoundedCornerShape(14.dp)
val SegItemShape = RoundedCornerShape(10.dp)

@Composable
fun FuturesPulseTheme(
    content: @Composable () -> Unit
) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                }
            }
        }
    }

    MaterialTheme(
        colorScheme = FuturesDarkColorScheme,
        typography = AppTypography,
        shapes = FuturesShapes,
        content = content
    )
}
