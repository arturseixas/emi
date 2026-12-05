package app.emi.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.emi.R

/**
 * Paleta monocromática no estilo Nothing: preto (ou cinza claro), blocos preenchidos sem
 * contorno e um único vermelho, reservado para a ação principal e para o que está ativo agora
 * (gravando, gerando, aba atual). Estado se mostra por preenchimento, não por cor.
 */
@Immutable
data class EmiColors(
    val dark: Boolean,
    val bg: Color,
    val surface: Color,
    val surfaceHi: Color,
    val line: Color,
    val ink: Color,
    val inkDim: Color,
    val inkFaint: Color,
    val accent: Color,
    val onAccent: Color,
    val error: Color,
) {
    companion object {
        val Dark = EmiColors(
            dark = true,
            bg = Color(0xFF000000),
            surface = Color(0xFF151515),
            surfaceHi = Color(0xFF242424),
            line = Color(0xFF2E2E2E),
            ink = Color(0xFFFFFFFF),
            inkDim = Color(0xFF9B9B9B),
            inkFaint = Color(0xFF5F5F5F),
            accent = Color(0xFFD71921),
            onAccent = Color(0xFFFFFFFF),
            error = Color(0xFFFF4D4D),
        )
        val Light = EmiColors(
            dark = false,
            bg = Color(0xFFEDEDED),
            surface = Color(0xFFFFFFFF),
            surfaceHi = Color(0xFFE2E2E2),
            line = Color(0xFFD6D6D6),
            ink = Color(0xFF000000),
            inkDim = Color(0xFF666666),
            inkFaint = Color(0xFF9E9E9E),
            accent = Color(0xFFD71921),
            onAccent = Color(0xFFFFFFFF),
            error = Color(0xFFC4141B),
        )
    }
}

val LocalEmiColors = staticCompositionLocalOf { EmiColors.Dark }

object EmiFonts {
    /** Matriz de pontos (Doto, OFL): só títulos de tela e números grandes. */
    @OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
    val dot = FontFamily(
        Font(R.font.doto, FontWeight.Black, variationSettings = FontVariation.Settings(FontVariation.weight(900))),
        Font(R.font.doto, FontWeight.Bold, variationSettings = FontVariation.Settings(FontVariation.weight(700))),
    )

    /** Geist (OFL), a família de texto do Nothing OS atual. */
    val sans = FontFamily(
        Font(R.font.geist_regular, FontWeight.Normal),
        Font(R.font.geist_italic, FontWeight.Normal, FontStyle.Italic),
        Font(R.font.geist_medium, FontWeight.Medium),
        Font(R.font.geist_semibold, FontWeight.Bold),
    )
    val mono = FontFamily(
        Font(R.font.geist_mono_regular, FontWeight.Normal),
        Font(R.font.geist_mono_medium, FontWeight.Medium),
        Font(R.font.geist_mono_medium, FontWeight.Bold),
    )
}

object EmiType {
    val display = TextStyle(fontFamily = EmiFonts.dot, fontWeight = FontWeight.Black, fontSize = 44.sp, lineHeight = 44.sp)
    val title = TextStyle(fontFamily = EmiFonts.dot, fontWeight = FontWeight.Black, fontSize = 30.sp, lineHeight = 32.sp)
    val heading = TextStyle(fontFamily = EmiFonts.sans, fontWeight = FontWeight.Medium, fontSize = 17.sp, lineHeight = 22.sp, letterSpacing = (-0.01).em)
    val body = TextStyle(fontFamily = EmiFonts.sans, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp)
    val bodySmall = TextStyle(fontFamily = EmiFonts.sans, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp)
    val button = TextStyle(fontFamily = EmiFonts.sans, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 18.sp)
    /** Metadados e rótulos de seção: mono maiúsculo, peso normal, com espaçamento. */
    val label = TextStyle(fontFamily = EmiFonts.mono, fontWeight = FontWeight.Normal, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.08.em)
    val mono = TextStyle(fontFamily = EmiFonts.mono, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 17.sp)
    val number = TextStyle(fontFamily = EmiFonts.dot, fontWeight = FontWeight.Black, fontSize = 24.sp, lineHeight = 24.sp)
}

object Emi {
    val colors: EmiColors @Composable get() = LocalEmiColors.current
}

/** Segue o tema do sistema (claro ou escuro). */
@Composable
fun EmiTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val c = if (dark) EmiColors.Dark else EmiColors.Light
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val scheme = base.copy(
        primary = c.accent, onPrimary = c.onAccent,
        secondary = c.ink, onSecondary = c.bg,
        background = c.bg, onBackground = c.ink,
        surface = c.surface, onSurface = c.ink,
        surfaceVariant = c.surfaceHi, onSurfaceVariant = c.inkDim,
        surfaceContainer = c.surface, surfaceContainerHigh = c.surface, surfaceContainerHighest = c.surfaceHi,
        surfaceContainerLow = c.surface, surfaceContainerLowest = c.bg,
        outline = c.line, outlineVariant = c.line,
        error = c.error, onError = c.onAccent,
    )
    val typography = Typography(
        displayLarge = EmiType.display, titleLarge = EmiType.title, titleMedium = EmiType.heading,
        bodyLarge = EmiType.body, bodyMedium = EmiType.body, bodySmall = EmiType.bodySmall,
        labelLarge = EmiType.button, labelMedium = EmiType.label, labelSmall = EmiType.label,
    )
    androidx.compose.runtime.CompositionLocalProvider(LocalEmiColors provides c) {
        MaterialTheme(colorScheme = scheme, typography = typography, content = content)
    }
}
