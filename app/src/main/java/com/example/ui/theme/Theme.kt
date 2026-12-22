package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val TechnicalDarkColorScheme = darkColorScheme(
    primary = CyanAccent,
    onPrimary = BackgroundAbyss,
    primaryContainer = CyanDark,
    onPrimaryContainer = TextPrimary,
    secondary = EmeraldAccent,
    onSecondary = BackgroundAbyss,
    secondaryContainer = SurfaceElevated,
    onSecondaryContainer = TextPrimary,
    tertiary = SignalMedium,
    onTertiary = BackgroundAbyss,
    background = BackgroundAbyss,
    onBackground = TextPrimary,
    surface = SurfaceSlate,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceElevated,
    onSurfaceVariant = TextSecondary,
    outline = BorderHairline,
    outlineVariant = GridLine,
    error = SignalWeak,
    onError = BackgroundAbyss,
)

private val TechnicalShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun RoomScanTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = TechnicalDarkColorScheme,
        typography = Typography,
        shapes = TechnicalShapes,
        content = content,
    )
}
