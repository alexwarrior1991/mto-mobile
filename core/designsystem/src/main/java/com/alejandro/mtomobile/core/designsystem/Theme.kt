package com.alejandro.mtomobile.core.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Brand.Greens[7],
    onPrimary = Color.White,
    primaryContainer = Brand.Greens[1],
    onPrimaryContainer = Brand.Greens[9],
    secondary = Brand.Greens[8],
    onSecondary = Color.White,
    secondaryContainer = Brand.Greens[0],
    onSecondaryContainer = Brand.Greens[9],
    background = Color(0xFFFAFCFB),
    surface = Color.White,
    onBackground = Color(0xFF1B1F1D),
    onSurface = Color(0xFF1B1F1D),
)

/** De noche, en la vía, una pantalla blanca deslumbra: el tema oscuro sigue al del sistema. */
private val DarkColors = darkColorScheme(
    primary = Brand.Greens[3],
    onPrimary = Brand.Greens[9],
    primaryContainer = Brand.Greens[8],
    onPrimaryContainer = Brand.Greens[0],
    secondary = Brand.Greens[2],
    onSecondary = Brand.Greens[9],
    secondaryContainer = Brand.Greens[9],
    onSecondaryContainer = Brand.Greens[1],
)

/** La tipografía de Material con la letra de la marca en todos sus estilos. */
private val MtoTypography = Typography().let { base ->
    Typography(
        displayLarge = base.displayLarge.copy(fontFamily = Brand.FontFamily),
        displayMedium = base.displayMedium.copy(fontFamily = Brand.FontFamily),
        displaySmall = base.displaySmall.copy(fontFamily = Brand.FontFamily),
        headlineLarge = base.headlineLarge.copy(fontFamily = Brand.FontFamily),
        headlineMedium = base.headlineMedium.copy(fontFamily = Brand.FontFamily),
        headlineSmall = base.headlineSmall.copy(fontFamily = Brand.FontFamily),
        titleLarge = base.titleLarge.copy(fontFamily = Brand.FontFamily),
        titleMedium = base.titleMedium.copy(fontFamily = Brand.FontFamily),
        titleSmall = base.titleSmall.copy(fontFamily = Brand.FontFamily),
        bodyLarge = base.bodyLarge.copy(fontFamily = Brand.FontFamily),
        bodyMedium = base.bodyMedium.copy(fontFamily = Brand.FontFamily),
        bodySmall = base.bodySmall.copy(fontFamily = Brand.FontFamily),
        labelLarge = base.labelLarge.copy(fontFamily = Brand.FontFamily),
        labelMedium = base.labelMedium.copy(fontFamily = Brand.FontFamily),
        labelSmall = base.labelSmall.copy(fontFamily = Brand.FontFamily),
    )
}

/** El tema de la aplicación. Sin color dinámico: el verde es de la marca, no del fondo de pantalla. */
@Composable
fun MtoTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = MtoTypography,
        content = content,
    )
}
