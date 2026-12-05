package app.emi.core.text

/**
 * Texto para ser falado: tira a marcação do Markdown, as citações [n], links e emojis, lê tabelas
 * linha a linha e troca blocos de código por um aviso curto (o código fica na tela).
 */
object SpeechText {

    private val emoji = Regex("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{FE0F}\\x{200D}\\x{2B00}-\\x{2BFF}]")
    private val url = Regex("https?://\\S+")

    fun fromMarkdown(md: String): String {
        val trimmed = md.trim()
        if (trimmed.isEmpty() || looksLikeToolJson(trimmed)) return ""
        val out = mutableListOf<String>()
        var saidCode = false
        for (b in Markdown.parse(trimmed)) {
            when (b) {
                is Markdown.Block.Heading -> out += sentence(flat(b.inlines))
                is Markdown.Block.Paragraph -> out += flat(b.inlines).replace('\n', ' ')
                is Markdown.Block.ListItem -> out += sentence(flat(b.inlines))
                is Markdown.Block.Quote -> out += flat(b.inlines)
                is Markdown.Block.Code -> if (!saidCode) { out += "O código está na tela."; saidCode = true }
                is Markdown.Block.Table -> {
                    val header = b.header.map { flat(it) }
                    b.rows.take(6).forEach { row ->
                        out += sentence(row.mapIndexed { i, cell ->
                            val h = header.getOrNull(i).orEmpty()
                            val v = flat(cell)
                            if (i == 0 || h.isBlank()) v else "$h: $v"
                        }.filter { it.isNotBlank() }.joinToString(", "))
                    }
                    if (b.rows.size > 6) out += "E mais ${b.rows.size - 6} linhas na tela."
                    if (b.rows.isEmpty() && header.isNotEmpty()) out += sentence(header.joinToString(", "))
                }
                Markdown.Block.Rule -> Unit
            }
        }
        return clean(out.filter { it.isNotBlank() }.joinToString(" "))
    }

    /** Linha solta de tabela ("| a | b |") ou separador ("|---|"), vindos do fluxo por linha. */
    private fun tableLine(line: String): String? {
        val t = line.trim()
        if (!t.startsWith("|")) return null
        if (Regex("^\\|?[\\s:|-]+\\|?$").matches(t)) return ""
        return sentence(t.trim('|').split('|').map { flat(Markdown.inline(it.trim())) }.filter { it.isNotBlank() }.joinToString(", "))
    }

    /** Uma unidade vinda do [SentenceStream]: pode ser frase, linha de tabela ou bloco de código. */
    fun unit(md: String): String = tableLine(md)?.let { clean(it) } ?: fromMarkdown(md)

    private fun looksLikeToolJson(s: String) = s.startsWith("{") && (s.contains("\"name\"") || s.contains("\"arguments\"")) ||
        s.startsWith("```tool") || s.startsWith("```json") && s.contains("\"name\"")

    private fun flat(inlines: List<Markdown.Inline>): String = buildString {
        for (x in inlines) when (x) {
            is Markdown.Inline.Text -> append(x.text)
            is Markdown.Inline.Bold -> append(flat(x.children))
            is Markdown.Inline.Italic -> append(flat(x.children))
            is Markdown.Inline.Strike -> append(flat(x.children))
            is Markdown.Inline.Code -> append(x.text)
            is Markdown.Inline.Link -> { val t = flat(x.children); append(if (t.startsWith("http")) "link" else t) }
            is Markdown.Inline.Citation -> Unit
        }
    }

    private fun sentence(s: String): String {
        val t = s.trim()
        if (t.isEmpty()) return t
        return if (t.last() in ".!?:;…") t else "$t."
    }

    private fun clean(s: String): String = s
        .replace(url, "link")
        .replace(Regex(" ?\\[\\d{1,3}]"), "")
        .replace(emoji, "")
        .replace(Regex("[*_#`|>~]+"), " ")
        .replace("→", ", ").replace("•", " ")
        .replace(Regex("\\s+([.,!?;:])"), "$1")
        .replace(Regex("\\s+"), " ")
        .trim()
}

/**
 * Divide o texto que chega aos pedaços (streaming) em unidades faladas: frases, linhas de lista e
 * de tabela, e blocos de código inteiros. Assim a voz começa na primeira frase, sem esperar a resposta toda.
 */
class SentenceStream {
    private val buf = StringBuilder()

    fun push(chunk: String): List<String> {
        buf.append(chunk)
        return drain(final = false)
    }

    fun finish(): List<String> = drain(final = true)

    /** Texto recebido que ainda não virou unidade. */
    val pendingLength: Int get() = buf.length

    private fun drain(final: Boolean): List<String> {
        val out = mutableListOf<String>()
        while (true) {
            val cut = nextCut() ?: break
            val unit = buf.substring(0, cut)
            buf.delete(0, cut)
            if (unit.isNotBlank()) out += unit.trim()
        }
        if (final) {
            if (buf.isNotBlank()) out += buf.toString().trim()
            buf.setLength(0)
        }
        return out
    }

    private fun isFence(line: String) = line.trimStart().let { it.startsWith("```") || it.startsWith("~~~") }
    private fun isBlockStart(t: String) = t.startsWith("|") || t.startsWith("#") || listMarker.containsMatchIn(t)

    /**
     * Posição (exclusiva) onde termina a próxima unidade completa, ou null se ainda falta texto.
     * O buffer sempre começa numa fronteira de unidade (nunca dentro de um bloco de código).
     */
    private fun nextCut(): Int? {
        val s = buf
        var inFence = false
        var lineStart = 0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\n') {
                val line = s.substring(lineStart, i)
                if (isFence(line)) {
                    if (inFence) return i + 1 // bloco de código inteiro
                    if (lineStart > 0) return lineStart // fala o que veio antes do bloco
                    inFence = true
                } else if (!inFence) {
                    val t = line.trim()
                    if (t.isEmpty() && i > 0) return i + 1
                    if (isBlockStart(t)) return i + 1
                    val next = s.substring(i + 1).trimStart(' ')
                    if (next.isNotEmpty() && (isBlockStart(next) || next.startsWith("```"))) return i + 1
                }
                lineStart = i + 1
            } else if (!inFence && (c == '.' || c == '!' || c == '?' || c == '…') && i + 1 < s.length && (s[i + 1] == ' ' || s[i + 1] == '\n')) {
                if (!isAbbreviation(s, i, lineStart)) return i + 1
            }
            i++
        }
        return null
    }

    private fun isAbbreviation(s: CharSequence, dot: Int, lineStart: Int): Boolean {
        if (s[dot] != '.') return false
        var j = dot - 1
        while (j >= lineStart && (s[j].isLetterOrDigit() || s[j] == 'º')) j--
        val word = s.substring(j + 1, dot).lowercase()
        if (word.isEmpty()) return false
        // "1. Item" no começo da linha é marcador de lista, não fim de frase.
        if (word.all { it.isDigit() } && s.substring(lineStart, j + 1).isBlank()) return true
        return word in ABBR || word.length == 1 && word[0].isLetter()
    }

    private companion object {
        val ABBR = setOf("sr", "sra", "srta", "dr", "dra", "prof", "profa", "av", "ex", "pag", "pág", "nº", "obs", "aprox", "tel", "vs", "jr", "ltda", "cia")
        val listMarker = Regex("^([-*+•]|\\d{1,3}[.)])\\s")
    }
}
