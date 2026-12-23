package com.alejandro.mtomobile.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight

/**
 * La marca: su verde y su letra. Los mismos valores que `src/ui/brand.js` de mto-frontend, `styles.css` de
 * mto-backoffice y el tema de login de Keycloak en mto-platform: un cambio aquí se lleva a los tres.
 */
object Brand {
    /** El verde, de claro a oscuro. El 7 es el de los botones: con letra blanca encima pasa de 4,5:1 (WCAG AA). */
    val Greens = listOf(
        Color(0xFFEAF7EF), Color(0xFFD5EFDE), Color(0xFFACDFBF), Color(0xFF80CF9E), Color(0xFF5BC183),
        Color(0xFF41B571), Color(0xFF2B9E5F), Color(0xFF17804A), Color(0xFF106B3D), Color(0xFF0A5531),
    )

    /** JetBrains Mono (OFL-1.1), empaquetada en la aplicación: sin cobertura no hay de dónde descargarla. */
    val FontFamily = FontFamily(
        Font(R.font.jetbrains_mono_regular, FontWeight.Normal),
        Font(R.font.jetbrains_mono_medium, FontWeight.Medium),
        Font(R.font.jetbrains_mono_bold, FontWeight.Bold),
    )
}
