package com.budgetpilot.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkFintechColorScheme = darkColorScheme(
    primary = BrandGreen,
    onPrimary = Color(0xFF0B0C0F),
    primaryContainer = BrandGreenSoft,
    onPrimaryContainer = BrandGreen,
    secondary = MutedSlate,
    onSecondary = Color.White,
    secondaryContainer = SurfaceTint,
    onSecondaryContainer = InkPrimary,
    background = BgCanvas,
    onBackground = InkPrimary,
    surface = SurfaceWhite,
    onSurface = InkPrimary,
    surfaceVariant = SurfaceTint,
    onSurfaceVariant = InkSecondary,
    outline = BorderHairline,
    outlineVariant = BorderHairline,
    error = AlertRed,
    onError = Color(0xFF0B0C0F),
    errorContainer = AlertRedSoft,
    onErrorContainer = AlertRed,
)

@Composable
fun BudgetPilotTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkFintechColorScheme,
        typography = BudgetPilotTypography,
        content = content,
    )
}
