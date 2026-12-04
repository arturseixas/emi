package app.emi.files

import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.StyleSpan
import app.emi.core.docs.Block
import app.emi.core.docs.SimpleMarkdown
import java.io.ByteArrayOutputStream

/** Gera PDF A4 a partir de Markdown simples (títulos, parágrafos, listas, tabelas) com o PdfDocument do Android. */
object PdfWriter {
    private const val W = 595
    private const val H = 842
    private const val M = 56f

    fun fromMarkdown(md: String, title: String): ByteArray {
        val doc = PdfDocument()
        var pageNo = 0
        var page: PdfDocument.Page? = null
        var y = 0f
        val width = (W - 2 * M).toInt()

        fun newPage() {
            page?.let { doc.finishPage(it) }
            pageNo++
            page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, pageNo).create())
            y = M
        }

        fun draw(text: CharSequence, paint: TextPaint, spacingAfter: Float, indent: Float = 0f) {
            val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width - indent.toInt())
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, 1.2f).build()
            for (line in 0 until layout.lineCount) {
                val top = layout.getLineTop(line).toFloat()
                val bottom = layout.getLineBottom(line).toFloat()
                val h = bottom - top
                if (page == null || y + h > H - M) newPage()
                val c = page!!.canvas
                c.save()
                c.translate(M + indent, y - top)
                c.clipRect(0f, top, (width - indent), bottom)
                layout.draw(c)
                c.restore()
                y += h
            }
            y += spacingAfter
        }

        val body = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply { textSize = 11f; typeface = Typeface.SANS_SERIF; color = 0xFF111111.toInt() }
        val mono = TextPaint(body).apply { typeface = Typeface.MONOSPACE; textSize = 9.5f }
        fun heading(level: Int) = TextPaint(body).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textSize = when (level) { 1 -> 20f; 2 -> 16f; else -> 13f }
        }

        newPage()
        if (title.isNotBlank() && !md.trimStart().startsWith("# ")) draw(title, heading(1), 10f)
        for (b in SimpleMarkdown.parse(md)) {
            when (b) {
                is Block.Heading -> { y += 4f; draw(SimpleMarkdown.stripInline(b.text), heading(b.level), 6f) }
                is Block.Paragraph -> draw(styled(b.text), body, 8f)
                is Block.Bullet -> draw(SpannableStringBuilder("•  ").append(styled(b.text)), body, 3f, indent = 10f)
                is Block.Table -> {
                    val cols = b.rows.maxOf { it.size }
                    val widths = (0 until cols).map { i -> b.rows.maxOf { r -> r.getOrNull(i)?.length ?: 0 }.coerceIn(3, 30) }
                    val lines = b.rows.mapIndexed { idx, r ->
                        val line = (0 until cols).joinToString(" │ ") { i -> (r.getOrNull(i) ?: "").take(30).padEnd(widths[i]) }
                        if (idx == 0) line + "\n" + widths.joinToString("─┼─") { "─".repeat(it) } else line
                    }
                    draw(lines.joinToString("\n"), mono, 8f)
                }
            }
        }
        page?.let { doc.finishPage(it) }
        return ByteArrayOutputStream().also { doc.writeTo(it); doc.close() }.toByteArray()
    }

    private fun styled(text: String): CharSequence {
        val sb = SpannableStringBuilder()
        for (s in SimpleMarkdown.spans(text)) {
            val start = sb.length
            sb.append(s.text)
            val style = when {
                s.bold && s.italic -> Typeface.BOLD_ITALIC
                s.bold -> Typeface.BOLD
                s.italic -> Typeface.ITALIC
                else -> null
            }
            if (style != null) sb.setSpan(StyleSpan(style), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }
}
