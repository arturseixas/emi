package app.emi.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.emi.R

/** Paleta: preto Nothing, laranja Teenage Engineering, tinta off-white. */
@Immutable
data class EmiColors(
    val bg: Color = Color(0xFF0E0E0E),
    val surface: Color = Color(0xFF161616),
    val surfaceHi: Color = Color(0xFF1F1F1F),
    val line: Color = Color(0xFF2C2C2C),
    val dot: Color = Color(0xFF232323),
    val ink: Color = Color(0xFFF2F0EA),
    val inkDim: Color = Color(0xFFA19E96),
    val inkFaint: Color = Color(0xFF6B6963),
    val orange: Color = Color(0xFFFF4F00),
    val orangeDim: Color = Color(0xFF7A2A06),
    val key: Color = Color(0xFFD9D6CF),
    val keyInk: Color = Color(0xFF111111),
    val ok: Color = Color(0xFF7CF29C),
    val warn: Color = Color(0xFFFFC23D),
    val error: Color = Color(0xFFFF4747),
    val blue: Color = Color(0xFF6FA8FF),
)

val LocalEmiColors = staticCompositionLocalOf { EmiColors() }

object EmiFonts {
    @OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
    val dot = FontFamily(
        Font(R.font.doto, FontWeight.Black, variationSettings = FontVariation.Settings(FontVariation.weight(900))),
        Font(R.font.doto, FontWeight.Bold, variationSettings = FontVariation.Settings(FontVariation.weight(700))),
        Font(R.font.doto, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
    )

    @OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
    val grotesk = FontFamily(
        Font(R.font.space_grotesk, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
        Font(R.font.space_grotesk, FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
        Font(R.font.space_grotesk, FontWeight.Bold, variationSettings = FontVariation.Settings(FontVariation.weight(700))),
    )
    val mono = FontFamily(
        Font(R.font.space_mono, FontWeight.Normal),
        Font(R.font.space_mono_bold, FontWeight.Bold),
    )
}

object EmiType {
    val display = TextStyle(fontFamily = EmiFonts.dot, fontWeight = FontWeight.Black, fontSize = 40.sp, lineHeight = 40.sp, letterSpacing = 0.02.em)
    val title = TextStyle(fontFamily = EmiFonts.dot, fontWeight = FontWeight.Black, fontSize = 26.sp, lineHeight = 28.sp)
    val heading = TextStyle(fontFamily = EmiFonts.grotesk, fontWeight = FontWeight.Bold, fontSize = 18.sp, lineHeight = 22.sp)
    val body = TextStyle(fontFamily = EmiFonts.grotesk, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 21.sp)
    val bodySmall = TextStyle(fontFamily = EmiFonts.grotesk, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp)
    val label = TextStyle(fontFamily = EmiFonts.mono, fontWeight = FontWeight.Bold, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.08.em)
    val mono = TextStyle(fontFamily = EmiFonts.mono, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp)
    val number = TextStyle(fontFamily = EmiFonts.dot, fontWeight = FontWeight.Black, fontSize = 22.sp, lineHeight = 22.sp)
}

object Emi {
    val colors: EmiColors @Composable get() = LocalEmiColors.current
}

@Composable
fun EmiTheme(content: @Composable () -> Unit) {
    val c = EmiColors()
    @Suppress("UNUSED_VARIABLE") val dark = isSystemInDarkTheme() // o Emi é sempre escuro, como um aparelho
    val scheme = darkColorScheme(
        primary = c.orange, onPrimary = Color.Black,
        secondary = c.key, onSecondary = c.keyInk,
        background = c.bg, onBackground = c.ink,
        surface = c.surface, onSurface = c.ink,
        surfaceVariant = c.surfaceHi, onSurfaceVariant = c.inkDim,
        surfaceContainer = c.surface, surfaceContainerHigh = c.surfaceHi, surfaceContainerHighest = c.surfaceHi,
        surfaceContainerLow = c.surface, surfaceContainerLowest = c.bg,
        outline = c.line, outlineVariant = c.line,
        error = c.error, onError = Color.Black,
    )
    val typography = Typography(
        displayLarge = EmiType.display, titleLarge = EmiType.title, titleMedium = EmiType.heading,
        bodyLarge = EmiType.body, bodyMedium = EmiType.body, bodySmall = EmiType.bodySmall,
        labelLarge = EmiType.label, labelMedium = EmiType.label, labelSmall = EmiType.label,
    )
    androidx.compose.runtime.CompositionLocalProvider(LocalEmiColors provides c) {
        MaterialTheme(colorScheme = scheme, typography = typography, content = content)
    }
}
