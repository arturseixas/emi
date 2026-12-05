package app.emi.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.emi.ui.theme.Emi
import kotlinx.coroutines.delay

/** Ícones 7×7 em matriz de pontos, desenhados no Canvas (sem bitmaps). */
enum class Glyph(vararg rows: String) {
    CHAT(".XXXXX.", "X.....X", "X.....X", "X.....X", ".XXXXX.", ".X.....", "X......"),
    SEARCH(".XXX...", "X...X..", "X...X..", "X...X..", ".XXX...", "....XX.", ".....XX"),
    FILES("XXXX...", "X..XX..", "X...XX.", "X....X.", "X....X.", "X....X.", "XXXXXX."),
    INBOX(".XXXXX.", "X.....X", "X.....X", "XX...XX", "X.XXX.X", "X.....X", "XXXXXXX"),
    SYSTEM("..XXX..", ".X...X.", "X..X..X", "X..X..X", "X.....X", ".X...X.", "..XXX.."),
    SEND("...X...", "..XXX..", ".X.X.X.", "X..X..X", "...X...", "...X...", "...X..."),
    PLUS("...X...", "...X...", "...X...", "XXXXXXX", "...X...", "...X...", "...X..."),
    CLOSE("X.....X", ".X...X.", "..X.X..", "...X...", "..X.X..", ".X...X.", "X.....X"),
    CHECK(".......", "......X", ".....X.", "X...X..", ".X.X...", "..X....", "......."),
    TRASH("..XXX..", "XXXXXXX", ".X...X.", ".X.X.X.", ".X.X.X.", ".X...X.", ".XXXXX."),
    DOWNLOAD("...X...", "...X...", "...X...", ".XXXXX.", "..XXX..", "...X...", "XXXXXXX"),
    OPEN("...XXXX", ".....XX", "....X.X", "X..X..X", "X.X....", "X......", "XXXXX.."),
    IMAGE("XXXXXXX", "X.....X", "X...X.X", "X..X.XX", "X.X...X", "XX....X", "XXXXXXX"),
    AUDIO("...X...", ".X.X...", ".X.X.X.", "XX.X.XX", ".X.X.X.", ".X.X...", "...X..."),
    NOTE("XXXXXXX", "X.....X", "X.XXX.X", "X.....X", "X.XXX.X", "X.....X", "XXXXXXX"),
    WEB("..XXX..", ".X.X.X.", "X..X..X", "XXXXXXX", "X..X..X", ".X.X.X.", "..XXX.."),
    MAIL(".......", "XXXXXXX", "XX...XX", "X.X.X.X", "X..X..X", "X.....X", "XXXXXXX"),
    CALENDAR(".X...X.", "XXXXXXX", "X.....X", "XXXXXXX", "X.X.X.X", "X.....X", "XXXXXXX"),
    ALARM("X.....X", ".XXXXX.", "X..X..X", "X..X..X", "X...X.X", "X.....X", ".XXXXX."),
    BELL("...X...", "..XXX..", ".X...X.", ".X...X.", ".X...X.", "XXXXXXX", "...X..."),
    APPS("XXX.XXX", "XXX.XXX", "XXX.XXX", ".......", "XXX.XXX", "XXX.XXX", "XXX.XXX"),
    STOP(".......", ".XXXXX.", ".XXXXX.", ".XXXXX.", ".XXXXX.", ".XXXXX.", "......."),
    BACK("...X...", "..X....", ".X.....", "XXXXXXX", ".X.....", "..X....", "...X..."),
    EDIT(".....XX", "....XXX", "...XXX.", "..XXX..", ".XXX...", "XXX....", "XX....."),
    COPY("XXXXX..", "X...X..", "X.XXXXX", "X.X...X", "XXX...X", "..X...X", "..XXXXX"),
    WARN("...X...", "..X.X..", "..X.X..", ".X.X.X.", ".X...X.", "X..X..X", "XXXXXXX"),
    LOCK("..XXX..", ".X...X.", ".X...X.", "XXXXXXX", "XXX.XXX", "XXX.XXX", "XXXXXXX"),
    BUBBLE(".XXXXX.", "X.....X", "X.X.X.X", "X.....X", ".XXXXX.", "X......", "......."),
    PLAY(".X.....", ".XX....", ".XXX...", ".XXXX..", ".XXX...", ".XX....", ".X....."),
    LINES(".......", "XXXXXXX", ".......", "XXXXXXX", ".......", "XXXX...", "......."),
    INFO("...X...", ".......", "...X...", "...X...", "...X...", "...X...", "..XXX.."),
    FOLDER("XXX....", "X..XXXX", "X.....X", "X.....X", "X.....X", "X.....X", "XXXXXXX"),
    PDF("XXXXXX.", "X....XX", "X.XX..X", "X.X.X.X", "X.XX..X", "X.X...X", "XXXXXXX"),
    MIC("..XXX..", "..XXX..", "X.XXX.X", "X.XXX.X", ".X...X.", "..XXX..", "...X..."),
    BOLT("....XX.", "...XX..", "..XX...", ".XXXXX.", "...XX..", "..XX...", ".XX...."),
    EXPAND("XXX.XXX", "XX...XX", "X.....X", ".......", "X.....X", "XX...XX", "XXX.XXX");

    val bits: List<String> = rows.toList()
}

@Composable
fun PixelIcon(glyph: Glyph, modifier: Modifier = Modifier, size: Dp = 18.dp, tint: Color = Emi.colors.ink, description: String? = null) {
    val m = if (description != null) modifier.semantics { contentDescription = description } else modifier
    Canvas(m.size(size)) {
        val rows = glyph.bits
        val n = rows.size
        val px = this.size.minDimension / n
        val r = px * 0.46f
        rows.forEachIndexed { y, row ->
            row.forEachIndexed { x, ch ->
                if (ch == 'X') drawCircle(tint, r, Offset(x * px + px / 2, y * px + px / 2))
            }
        }
    }
}

enum class Mood { IDLE, THINK, HAPPY, ALERT, SLEEP, LISTEN, SPEAK }

/** Pontos em anéis concêntricos (1 + 6 + 12 + 18): o símbolo do Emi. */
private data class OrbDot(val ring: Int, val x: Float, val y: Float)

private val ORB: List<OrbDot> = buildList {
    add(OrbDot(0, 0f, 0f))
    for (ring in 1..3) {
        val count = ring * 6
        for (i in 0 until count) {
            val a = (2 * Math.PI * i / count - Math.PI / 2).toFloat()
            add(OrbDot(ring, ring * kotlin.math.cos(a), ring * kotlin.math.sin(a)))
        }
    }
}

/**
 * O Emi como matriz de pontos. Parado: pontos fixos. Pensando: uma onda corre do centro para fora.
 * Ouvindo: o centro fica vermelho (microfone aberto) e os anéis acendem com o volume da voz.
 * Falando: os anéis pulsam. Alerta: centro vermelho. Sem modelo: pontos apagados.
 */
@Composable
fun DotOrb(mood: Mood, modifier: Modifier = Modifier, size: Dp = 64.dp, animate: Boolean = true, level: Float = 0f) {
    val c = Emi.colors
    val phase = if (animate && (mood == Mood.THINK || mood == Mood.SPEAK)) {
        val t = rememberInfiniteTransition(label = "onda")
        t.animateFloat(0f, 1f, infiniteRepeatable(tween(if (mood == Mood.SPEAK) 900 else 1100, easing = LinearEasing), RepeatMode.Restart), label = "fase").value
    } else -1f
    Canvas(modifier.size(size).semantics { contentDescription = "Emi" }) {
        val step = this.size.minDimension / 7.4f
        val center = Offset(this.size.width / 2, this.size.height / 2)
        for (d in ORB) {
            val base = when (mood) {
                Mood.SLEEP -> c.inkFaint
                else -> c.ink
            }
            val color = if (d.ring == 0 && (mood == Mood.ALERT || mood == Mood.THINK || mood == Mood.LISTEN)) c.accent else base
            val alpha = when {
                mood == Mood.LISTEN -> if (d.ring == 0 || level * 3.4f >= d.ring - 0.4f) 1f else 0.28f
                mood == Mood.SPEAK && phase >= 0f -> {
                    val wave = (kotlin.math.sin((phase - d.ring * 0.18f) * 2 * Math.PI).toFloat() + 1f) / 2f
                    0.35f + 0.65f * wave
                }
                phase >= 0f -> {
                    val dist = kotlin.math.abs(phase * 4f - d.ring)
                    (1f - dist / 1.6f).coerceIn(0.25f, 1f)
                }
                mood == Mood.SLEEP -> 0.8f
                else -> 1f
            }
            val grow = if (mood == Mood.LISTEN && d.ring > 0 && level * 3.4f >= d.ring - 0.4f) 1.15f else 1f
            val r = step * (0.36f - d.ring * 0.05f) * grow
            drawCircle(color.copy(alpha = color.alpha * alpha), r, Offset(center.x + d.x * step, center.y + d.y * step))
        }
    }
}
