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
    primary = Color(0xFFFAFAFA),
    onPrimary = Color(0xFF0A0A0A),
    primaryContainer = Color(0xFF262626),
    onPrimaryContainer = Color(0xFFFAFAFA),
    secondary = BullEmerald,
    onSecondary = Color(0xFF031F16),
    secondaryContainer = BullEmeraldContainer,
    onSecondaryContainer = BullEmerald,
    tertiary = InfoCyan,
    onTertiary = Color(0xFF08192B),
    error = BearCrimson,
    onError = Color(0xFF220708),
    errorContainer = BearCrimsonContainer,
    onErrorContainer = BearCrimson,
    background = ObsidianBg,
    onBackground = TextPrimary,
    surface = DeepNavyCanvas,
    onSurface = TextPrimary,
    surfaceVariant = TerminalSurfaceHigh,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLow = DeepNavyCanvas,
    surfaceContainer = TerminalSurface,
    surfaceContainerHigh = TerminalSurfaceHigh,
    surfaceContainerHighest = TerminalSurfaceHighest,
    outline = TerminalHighlightBorder,
    outlineVariant = TerminalBorder
)

val FuturesShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

val PillShape = RoundedCornerShape(24.dp)
val CardShape = RoundedCornerShape(14.dp)
val ButtonShape = RoundedCornerShape(8.dp)
val BadgeShape = RoundedCornerShape(6.dp)
val TileShape = RoundedCornerShape(10.dp)
val SegControlShape = RoundedCornerShape(10.dp)
val SegItemShape = RoundedCornerShape(8.dp)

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
