package app.emi.core.text

/**
 * Divide texto longo em trechos de tamanho controlado para busca e para caber no contexto
 * do modelo. Quebra preferindo parágrafo → frase → palavra, com sobreposição.
 */
object Chunker {

    fun split(text: String, target: Int = 900, max: Int = 1200, overlap: Int = 150): List<String> {
        val clean = text.replace("\r\n", "\n").replace(Regex("[ \\t\\u00A0]+"), " ").replace(Regex("\\n{3,}"), "\n\n").trim()
        if (clean.isEmpty()) return emptyList()
        if (clean.length <= max) return listOf(clean)

        val pieces = mutableListOf<String>()
        for (para in clean.split(Regex("\\n\\s*\\n"))) {
            val p = para.trim()
            if (p.isEmpty()) continue
            if (p.length <= max) pieces += p else pieces += splitLong(p, max)
        }
        val chunks = mutableListOf<String>()
        val cur = StringBuilder()
        for (piece in pieces) {
            if (cur.isNotEmpty() && cur.length + 2 + piece.length > target) {
                chunks += cur.toString().trim()
                val tail = tailForOverlap(cur.toString(), overlap)
                cur.setLength(0)
                if (tail.isNotEmpty() && tail.length + 2 + piece.length <= max) cur.append(tail).append("\n\n")
            }
            if (cur.isNotEmpty()) cur.append("\n\n")
            cur.append(piece)
        }
        if (cur.isNotBlank()) chunks += cur.toString().trim()
        return chunks
    }

    private fun splitLong(p: String, max: Int): List<String> {
        val sentences = Regex("(?<=[.!?…])\\s+").split(p)
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        for (s in sentences) {
            val sentence = s.trim()
            if (sentence.length > max) {
                if (cur.isNotEmpty()) { out += cur.toString(); cur.setLength(0) }
                out += hardWrap(sentence, max)
                continue
            }
            if (cur.isNotEmpty() && cur.length + 1 + sentence.length > max) {
                out += cur.toString(); cur.setLength(0)
            }
            if (cur.isNotEmpty()) cur.append(' ')
            cur.append(sentence)
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }

    private fun hardWrap(s: String, max: Int): List<String> {
        val out = mutableListOf<String>()
        var rest = s
        while (rest.length > max) {
            var cut = rest.lastIndexOf(' ', max)
            if (cut < max / 2) cut = max
            out += rest.substring(0, cut).trim()
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) out += rest
        return out
    }

    private fun tailForOverlap(s: String, overlap: Int): String {
        if (overlap <= 0 || s.length <= overlap) return ""
        val start = s.length - overlap
        val sentenceStart = Regex("(?<=[.!?…])\\s+").findAll(s.substring(start)).firstOrNull()?.range?.last
        val from = if (sentenceStart != null) start + sentenceStart + 1 else s.indexOf(' ', start).let { if (it < 0) start else it + 1 }
        return s.substring(from).trim()
    }
}
