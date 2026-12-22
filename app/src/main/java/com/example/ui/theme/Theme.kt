package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val MinimalistLightColorScheme = lightColorScheme(
    primary = InkPrimary,
    onPrimary = SurfaceWhite,
    primaryContainer = AccentBlueSoft,
    onPrimaryContainer = AccentBlue,
    secondary = AccentBlue,
    onSecondary = SurfaceWhite,
    secondaryContainer = SurfaceSoft,
    onSecondaryContainer = InkPrimary,
    tertiary = AccentEmerald,
    onTertiary = SurfaceWhite,
    background = CanvasLight,
    onBackground = InkPrimary,
    surface = SurfaceWhite,
    onSurface = InkPrimary,
    surfaceVariant = SurfaceSoft,
    onSurfaceVariant = InkSecondary,
    outline = HairlineBorder,
    outlineVariant = BlueprintGrid,
    error = SignalWeak,
    onError = SurfaceWhite,
)

private val MinimalistShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun RoomScanTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = MinimalistLightColorScheme,
        typography = Typography,
        shapes = MinimalistShapes,
        content = content,
    )
}
