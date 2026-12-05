package app.emi.core.text

/**
 * Markdown simples das respostas do modelo, transformado numa árvore que a tela desenha.
 * Cobre o que o Gemma costuma escrever: títulos, parágrafos, listas (com níveis), citações,
 * blocos de código, tabelas, linhas horizontais, **negrito**, *itálico*, ~~riscado~~, `código`,
 * [links](https://…), links soltos e as citações de fonte [n].
 *
 * Citações [n] só viram [Inline.Citation] quando n está em [validCitations]; as outras somem
 * (o modelo às vezes inventa números sem fonte).
 */
object Markdown {

    sealed interface Block {
        data class Heading(val level: Int, val inlines: List<Inline>) : Block
        data class Paragraph(val inlines: List<Inline>) : Block
        data class ListItem(val ordered: Boolean, val marker: String, val level: Int, val inlines: List<Inline>) : Block
        data class Quote(val inlines: List<Inline>) : Block
        data class Code(val language: String?, val text: String) : Block
        data class Table(val header: List<List<Inline>>, val rows: List<List<List<Inline>>>) : Block
        data object Rule : Block
    }

    sealed interface Inline {
        data class Text(val text: String) : Inline
        data class Bold(val children: List<Inline>) : Inline
        data class Italic(val children: List<Inline>) : Inline
        data class Strike(val children: List<Inline>) : Inline
        data class Code(val text: String) : Inline
        data class Link(val children: List<Inline>, val url: String) : Inline
        data class Citation(val number: Int) : Inline
    }

    private val heading = Regex("^(#{1,6})\\s+(.*?)\\s*#*\\s*$")
    private val bullet = Regex("^(\\s*)([-*+•])\\s+(.*)$")
    private val ordered = Regex("^(\\s*)(\\d{1,3})[.)]\\s+(.*)$")
    private val fence = Regex("^\\s*(```|~~~)\\s*([\\w+#-]*)\\s*$")
    private val rule = Regex("^\\s*([-*_])(\\s*\\1){2,}\\s*$")
    private val tableSep = Regex("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$")

    fun parse(text: String, validCitations: Set<Int> = emptySet()): List<Block> {
        val lines = text.replace("\r\n", "\n").split('\n')
        val out = mutableListOf<Block>()
        val para = mutableListOf<String>()
        fun flushPara() {
            if (para.isNotEmpty()) {
                val joined = para.joinToString("\n").trim()
                if (joined.isNotEmpty()) out += Block.Paragraph(inline(joined, validCitations))
                para.clear()
            }
        }
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val f = fence.matchEntire(line)
            if (f != null) {
                flushPara()
                val marker = f.groupValues[1]
                val lang = f.groupValues[2].ifBlank { null }
                val body = mutableListOf<String>()
                i++
                while (i < lines.size && !lines[i].trim().startsWith(marker)) { body += lines[i]; i++ }
                out += Block.Code(lang, body.joinToString("\n"))
                i++ // pula o fechamento (ou o fim do texto, se ainda está chegando)
                continue
            }
            if (line.isBlank()) { flushPara(); i++; continue }
            if (rule.matches(line)) { flushPara(); out += Block.Rule; i++; continue }
            val h = heading.matchEntire(line)
            if (h != null) {
                flushPara()
                out += Block.Heading(h.groupValues[1].length, inline(h.groupValues[2], validCitations))
                i++
                continue
            }
            if (line.trimStart().startsWith("|") && i + 1 < lines.size && tableSep.matches(lines[i + 1])) {
                flushPara()
                val header = cells(line).map { inline(it, validCitations) }
                i += 2
                val rows = mutableListOf<List<List<Inline>>>()
                while (i < lines.size && lines[i].trimStart().startsWith("|")) {
                    rows += cells(lines[i]).map { inline(it, validCitations) }
                    i++
                }
                out += Block.Table(header, rows)
                continue
            }
            val b = bullet.matchEntire(line)
            if (b != null) {
                flushPara()
                out += Block.ListItem(false, "•", level(b.groupValues[1]), inline(b.groupValues[3], validCitations))
                i++
                continue
            }
            val o = ordered.matchEntire(line)
            if (o != null) {
                flushPara()
                out += Block.ListItem(true, o.groupValues[2] + ".", level(o.groupValues[1]), inline(o.groupValues[3], validCitations))
                i++
                continue
            }
            if (line.trimStart().startsWith(">")) {
                flushPara()
                val quote = mutableListOf<String>()
                while (i < lines.size && lines[i].trimStart().startsWith(">")) {
                    quote += lines[i].trimStart().removePrefix(">").removePrefix(" ")
                    i++
                }
                out += Block.Quote(inline(quote.joinToString("\n"), validCitations))
                continue
            }
            // Continuação de item de lista (linha recuada logo depois de um item).
            val prev = out.lastOrNull()
            if (para.isEmpty() && prev is Block.ListItem && line.startsWith("  ")) {
                out[out.size - 1] = prev.copy(inlines = prev.inlines + Inline.Text("\n") + inline(line.trim(), validCitations))
                i++
                continue
            }
            para += line
            i++
        }
        flushPara()
        return out
    }

    private fun level(indent: String): Int = (indent.replace("\t", "    ").length / 2).coerceAtMost(3)

    private fun cells(line: String): List<String> = line.trim().removePrefix("|").removeSuffix("|").split('|').map { it.trim() }

    // Ordem importa: código primeiro (nada é interpretado dentro dele), depois links, negrito, itálico...
    private val inlineRe = Regex(
        "`([^`\\n]+)`" + // 1 código
            "|\\[([^\\]\\n]+)]\\((https?://[^\\s)]+)\\)" + // 2,3 link
            "|\\*\\*(?=\\S)(.+?)(?<=\\S)\\*\\*" + // 4 negrito **
            "|__(?=\\S)(.+?)(?<=\\S)__" + // 5 negrito __
            "|~~(?=\\S)(.+?)(?<=\\S)~~" + // 6 riscado
            "|(?<![\\w*])\\*(?=[^\\s*])(.+?)(?<=[^\\s*])\\*(?![\\w*])" + // 7 itálico *
            "|(?<![\\p{L}\\p{N}_])_(?=\\S)(.+?)(?<=\\S)_(?![\\p{L}\\p{N}_])" + // 8 itálico _
            "|\\[(\\d{1,3})]" + // 9 citação
            "|(https?://[^\\s<>()\\[\\]]+[^\\s<>()\\[\\].,;:!?'\"])", // 10 link solto
    )

    fun inline(text: String, validCitations: Set<Int> = emptySet()): List<Inline> {
        val out = mutableListOf<Inline>()
        val buf = StringBuilder()
        fun flush() { if (buf.isNotEmpty()) { out += Inline.Text(buf.toString()); buf.setLength(0) } }
        var last = 0
        for (m in inlineRe.findAll(text)) {
            buf.append(text, last, m.range.first)
            val g = m.groupValues
            when {
                g[1].isNotEmpty() -> { flush(); out += Inline.Code(g[1]) }
                g[2].isNotEmpty() -> { flush(); out += Inline.Link(inline(g[2], validCitations), g[3]) }
                g[4].isNotEmpty() -> { flush(); out += Inline.Bold(inline(g[4], validCitations)) }
                g[5].isNotEmpty() -> { flush(); out += Inline.Bold(inline(g[5], validCitations)) }
                g[6].isNotEmpty() -> { flush(); out += Inline.Strike(inline(g[6], validCitations)) }
                g[7].isNotEmpty() -> { flush(); out += Inline.Italic(inline(g[7], validCitations)) }
                g[8].isNotEmpty() -> { flush(); out += Inline.Italic(inline(g[8], validCitations)) }
                g[9].isNotEmpty() -> {
                    val n = g[9].toInt()
                    if (n in validCitations) { flush(); out += Inline.Citation(n) } else trimTrailingSpace(buf)
                }
                g[10].isNotEmpty() -> { flush(); out += Inline.Link(listOf(Inline.Text(g[10])), g[10]) }
            }
            last = m.range.last + 1
        }
        buf.append(text, last, text.length)
        flush()
        return out
    }

    /** "texto [7]." sem a fonte 7 vira "texto." e não "texto ." */
    private fun trimTrailingSpace(sb: StringBuilder) {
        while (sb.isNotEmpty() && sb.last() == ' ') sb.setLength(sb.length - 1)
    }

    /** Texto puro (para copiar, notificações e testes). */
    fun plain(inlines: List<Inline>): String = buildString {
        for (x in inlines) when (x) {
            is Inline.Text -> append(x.text)
            is Inline.Bold -> append(plain(x.children))
            is Inline.Italic -> append(plain(x.children))
            is Inline.Strike -> append(plain(x.children))
            is Inline.Code -> append(x.text)
            is Inline.Link -> append(plain(x.children))
            is Inline.Citation -> append('[').append(x.number).append(']')
        }
    }
}
