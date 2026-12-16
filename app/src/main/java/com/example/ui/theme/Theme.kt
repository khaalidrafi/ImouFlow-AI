package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private val TacticalDarkColorScheme = darkColorScheme(
    primary = SignalCyan400,
    onPrimary = TacticalNavy950,
    primaryContainer = SignalCyan900,
    onPrimaryContainer = SignalCyan300,
    secondary = EmeraldGuard400,
    onSecondary = TacticalNavy950,
    secondaryContainer = EmeraldGuard900,
    onSecondaryContainer = Color(0xFFA7F3D0),
    tertiary = AmberWarn400,
    onTertiary = TacticalNavy950,
    tertiaryContainer = AmberWarn900,
    onTertiaryContainer = Color(0xFFFDE68A),
    error = AlertRed400,
    onError = Color.White,
    errorContainer = AlertRed900,
    onErrorContainer = Color(0xFFFECDD3),
    background = TacticalNavy950,
    onBackground = SlateText100,
    surface = TacticalNavy900,
    onSurface = SlateText100,
    surfaceVariant = TacticalNavy800,
    onSurfaceVariant = SlateText300,
    surfaceContainerHigh = TacticalNavy800,
    surfaceContainerHighest = TacticalNavy700,
    outline = SlateBorder
)

private val CrispLightColorScheme = lightColorScheme(
    primary = LightPrimaryCyan,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE0F2FE),
    onPrimaryContainer = Color(0xFF0C4A6E),
    secondary = LightSecondaryEmerald,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD1FAE5),
    onSecondaryContainer = Color(0xFF064E3B),
    tertiary = Color(0xFFD97706),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFEF3C7),
    onTertiaryContainer = Color(0xFF78350F),
    error = Color(0xFFE11D48),
    onError = Color.White,
    errorContainer = Color(0xFFFFE4E6),
    onErrorContainer = Color(0xFF881337),
    background = LightSurfaceBg,
    onBackground = LightTextPrimary,
    surface = LightCardSurface,
    onSurface = LightTextPrimary,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightTextSecondary,
    outline = LightOutline
)

private val AppShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp)
)

@Composable
fun ImouClipSyncTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> TacticalDarkColorScheme
        else -> CrispLightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = AppShapes,
        content = content
    )
}
