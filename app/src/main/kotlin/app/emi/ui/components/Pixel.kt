package app.emi.ui.components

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

/** Ícones em pixel art 7×7, desenhados no Canvas (sem bitmaps). */
enum class Glyph(vararg rows: String) {
    CHAT(".XXXXX.", "X.....X", "X.....X", "X.....X", ".XXXXX.", ".X.....", "X......"),
    SEARCH(".XXX...", "X...X..", "X...X..", "X...X..", ".XXX...", "....XX.", ".....XX"),
    FILES("XXXX...", "X..XX..", "X...XX.", "X....X.", "X....X.", "X....X.", "XXXXXX."),
    INBOX(".XXXXX.", "X.....X", "X.....X", "XX...XX", "X.XXX.X", "X.....X", "XXXXXXX"),
    SYSTEM("..XXX..", ".X...X.", "X..X..X", "X..X..X", "X.....X", ".X...X.", "..XXX.."),
    SEND("X......", "XXX....", "X.XXX..", "X...XXX", "X.XXX..", "XXX....", "X......"),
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
    SPARK("...X...", "...X...", "..XXX..", "XXXXXXX", "..XXX..", "...X...", "...X..."),
    FOLDER("XXX....", "X..XXXX", "X.....X", "X.....X", "X.....X", "X.....X", "XXXXXXX"),
    PDF("XXXXXX.", "X....XX", "X.XX..X", "X.X.X.X", "X.XX..X", "X.X...X", "XXXXXXX");

    val bits: List<String> = rows.toList()
}

@Composable
fun PixelIcon(glyph: Glyph, modifier: Modifier = Modifier, size: Dp = 18.dp, tint: Color = Emi.colors.ink, description: String? = null) {
    val m = if (description != null) modifier.semantics { contentDescription = description } else modifier
    Canvas(m.size(size)) {
        val rows = glyph.bits
        val n = rows.size
        val px = this.size.minDimension / n
        rows.forEachIndexed { y, row ->
            row.forEachIndexed { x, ch ->
                if (ch == 'X') drawRect(tint, Offset(x * px, y * px), Size(px + 0.5f, px + 0.5f))
            }
        }
    }
}

enum class Mood { IDLE, THINK, HAPPY, ALERT, SLEEP }

private val BASE = listOf(
    ".....OO.....",
    ".....WW.....",
    "..WWWWWWWW..",
    ".WWWWWWWWWW.",
    ".WWKKWWKKWW.",
    ".WWKKWWKKWW.",
    ".WWWWWWWWWW.",
    ".WOOWWWWOOW.",
    ".WWWWKKWWWW.",
    "..WWWWWWWW..",
    "...WW..WW...",
    "..WWW..WWW..",
)

private fun sprite(mood: Mood, blink: Boolean): List<String> {
    val s = BASE.toMutableList()
    when (mood) {
        Mood.IDLE -> Unit
        Mood.THINK -> { s[4] = ".WWWKKWWKKW."; s[5] = ".WWWWWWWWWW."; s[8] = ".WWWWWKWWWW." }
        Mood.HAPPY -> { s[4] = ".WWWWWWWWWW."; s[5] = ".WWKKWWKKWW."; s[8] = ".WWKWWWWKWW."; s[9] = "..WWKKKKWW.." }
        Mood.ALERT -> { s[4] = ".WWOOWWOOWW."; s[5] = ".WWOOWWOOWW."; s[8] = ".WWWWKKWWWW."; s[9] = "..WWWKKWWW.." }
        Mood.SLEEP -> { s[4] = ".WWWWWWWWWW."; s[5] = ".WKKKWWKKKW."; s[8] = ".WWWWWWWWWW."; s[0] = "............" }
    }
    if (blink && (mood == Mood.IDLE || mood == Mood.THINK)) {
        s[4] = ".WWWWWWWWWW."; s[5] = ".WWKKWWKKWW."
    }
    return s
}

/** O Emi: um robozinho em pixel art que pisca e muda de humor. */
@Composable
fun EmiMascot(mood: Mood, modifier: Modifier = Modifier, size: Dp = 64.dp, animate: Boolean = true) {
    val c = Emi.colors
    var blink by remember { mutableStateOf(false) }
    if (animate) {
        LaunchedEffect(mood) {
            while (true) {
                delay(2600L + (0..1800).random())
                blink = true; delay(140); blink = false
            }
        }
    }
    val pulse = if (animate && mood == Mood.THINK) {
        val t = rememberInfiniteTransition(label = "antena")
        t.animateFloat(0.25f, 1f, infiniteRepeatable(tween(520), RepeatMode.Reverse), label = "pulso").value
    } else 1f
    val rows = sprite(mood, blink)
    Canvas(modifier.size(size).semantics { contentDescription = "Emi" }) {
        val px = this.size.minDimension / 12f
        rows.forEachIndexed { y, row ->
            row.forEachIndexed { x, ch ->
                val color = when (ch) {
                    'W' -> c.ink
                    'K' -> c.bg
                    'O' -> if (y == 0) c.orange.copy(alpha = pulse) else c.orange
                    else -> null
                }
                if (color != null) drawRect(color, Offset(x * px, y * px), Size(px + 0.6f, px + 0.6f))
            }
        }
    }
}
