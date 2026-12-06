package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

// Cinema Dark color scheme: intentionally dark for both Android TV (living room) and tablets
private val CinemaDarkColorScheme = darkColorScheme(
    primary = LuminousCyan,
    onPrimary = OnCyanDark,
    primaryContainer = DeepCyanContainer,
    onPrimaryContainer = TextPrimary,
    secondary = WarmAmber,
    onSecondary = OnAmberDark,
    secondaryContainer = DeepAmberContainer,
    onSecondaryContainer = TextPrimary,
    tertiary = SignalMint,
    onTertiary = OnCyanDark,
    tertiaryContainer = DeepMintContainer,
    onTertiaryContainer = TextPrimary,
    background = ObsidianBackground,
    onBackground = TextPrimary,
    surface = MidnightSurface,
    onSurface = TextPrimary,
    surfaceVariant = SlateSurfaceVariant,
    onSurfaceVariant = TextSecondary,
    surfaceContainerHigh = ElevatedCardSurface,
    outline = OutlineSubtle,
    outlineVariant = FocusRingGlow,
    error = SoftCoralError,
    errorContainer = DeepErrorContainer,
    onErrorContainer = TextPrimary
)

private val CastReceiverShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

@Composable
fun CastReceiverTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = CinemaDarkColorScheme,
        typography = CastReceiverTypography,
        shapes = CastReceiverShapes,
        content = content
    )
}
