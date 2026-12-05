package app.emi.core.index

/**
 * Ajustes de texto para a busca local achar o que o OCR leu do jeito que as pessoas perguntam:
 * números com separador ("R$ 1.250,00", "98765-4321") também viram só dígitos no índice,
 * palavras do pedido ganham sinônimos de conta e comprovante ("luz" acha "Enel" e "energia"),
 * e o índice de trigramas acha palavras que o OCR grudou ("Comprovantedepagamento").
 */
object SearchText {

    private val thousands = Regex("(?<![\\d.,])\\d{1,3}(?:\\.\\d{3})+(?:,\\d{1,2})?(?![\\d])")
    private val thousandsEn = Regex("(?<![\\d.,])\\d{1,3}(?:,\\d{3})+(?:\\.\\d{1,2})?(?![\\d])")
    private val groups = Regex("(?<![\\d])\\(?\\d+\\)?(?:[ .\\-/]\\(?\\d+\\)?)+(?![\\d])")

    /** Tokens extras que entram no índice de palavras (não aparecem no texto mostrado). */
    fun numberTokens(text: String): List<String> {
        val out = LinkedHashSet<String>()
        for (m in thousands.findAll(text)) out += m.value.substringBefore(',').replace(".", "")
        for (m in thousandsEn.findAll(text)) out += m.value.substringBefore('.').replace(",", "")
        for (m in groups.findAll(text)) {
            val digits = m.value.filter { it.isDigit() }
            if (digits.length in 7..20) {
                out += digits
                // Telefone com DDD: também sem o DDD ("(11) 98765-4321" acha "987654321").
                if (m.value.trimStart().startsWith("(") && digits.length in 10..11) out += digits.drop(2)
            }
        }
        return out.toList()
    }

    fun forIndex(text: String): String {
        val extra = numberTokens(text)
        return if (extra.isEmpty()) text else text + "\n" + extra.joinToString(" ")
    }

    /** Texto do índice de trigramas: minúsculo e sem acentos (a consulta passa pelo mesmo ajuste). */
    fun forTrigram(text: String): String = QueryParser.fold(text)

    private val queryNumber = Regex("(?<![\\d.,/:])(r\\$\\s?)?(\\d{1,3}(?:\\.\\d{3})+|\\d+)(?:,(\\d{1,2}))?(?![\\d/:h])(\\s?(reais|real|conto|contos|pila|mil))?")
    private val MONEY_BEFORE = setOf("valor", "pix", "pagamento", "paguei", "pagou", "transferi", "transferencia", "boleto", "custou", "custa", "deu", "gastei", "recebi", "de")

    /**
     * Números do pedido que precisam aparecer no texto, já como dígitos: com cara de dinheiro
     * ("R$ 50", "50 reais", "pix de 1.250"), com separador de milhar, ou com 5 dígitos ou mais
     * (códigos, telefones). "últimos 3 prints", datas e horas ficam de fora.
     */
    fun queryNumbers(text: String): List<String> {
        val folded = QueryParser.fold(text)
        val out = LinkedHashSet<String>()
        for (m in queryNumber.findAll(folded)) {
            val int = m.groupValues[2].replace(".", "")
            val before = folded.substring(0, m.range.first).trim().split(' ').lastOrNull().orEmpty()
            val suffix = m.groupValues[5]
            val money = m.groupValues[1].isNotEmpty() || suffix in setOf("reais", "real", "conto", "contos", "pila") ||
                (before in MONEY_BEFORE && before != "de") || before == "de" && Regex("\\b(pix|valor|boleto|transferencia|pagamento)\\b").containsMatchIn(folded)
            val formatted = m.groupValues[2].contains('.') || m.groupValues[3].isNotEmpty()
            if (suffix == "mil") { out += int + "000"; continue }
            if (money || formatted || int.length >= 5) out += int.trimStart('0').ifEmpty { "0" }
        }
        return out.toList()
    }

    /**
     * Grupos de palavras equivalentes nos prints (contas, comprovantes, viagens). Uma palavra do
     * pedido acha qualquer uma do grupo. Frases ficam entre aspas no FTS.
     */
    private val GROUPS: List<List<String>> = listOf(
        listOf("luz", "energia", "eletricidade", "enel", "light", "cemig", "copel", "celesc", "coelba", "cpfl", "equatorial", "neoenergia", "kwh"),
        listOf("agua", "saneamento", "sabesp", "copasa", "cedae", "embasa", "sanepar", "compesa", "caesb", "casan", "corsan"),
        listOf("pix", "transferencia"),
        listOf("comprovante", "recibo"),
        listOf("boleto", "linha digitavel", "codigo de barras"),
        listOf("fiscal", "nfe", "danfe", "cupom fiscal"),
        listOf("fatura", "conta"),
        listOf("voo", "embarque", "passagem", "aereo", "portao"),
        listOf("hotel", "hospedagem", "pousada", "airbnb", "booking"),
        listOf("endereco", "rua", "avenida", "cep"),
        listOf("aluguel", "locacao", "locatario"),
        listOf("salario", "holerite", "contracheque"),
        listOf("rastreio", "rastreamento", "correios", "encomenda"),
        listOf("ingresso", "ingressos", "ticket", "sympla", "eventim"),
        listOf("multa", "infracao", "detran"),
        listOf("remedio", "medicamento", "farmacia"),
        listOf("wifi", "wi fi", "rede"),
        listOf("internet", "banda larga", "fibra"),
        listOf("senha", "password"),
        listOf("cartao", "credito", "debito"),
    )

    private val byStem: Map<String, List<String>> = buildMap {
        for (g in GROUPS) {
            val forms = g.map { if (' ' in it) it else QueryParser.stem(it) }.distinct()
            for (w in g) if (' ' !in w) put(QueryParser.stem(w), forms)
        }
    }

    /** O radical e os equivalentes dele (a própria palavra primeiro). */
    fun expand(stem: String): List<String> = byStem[stem]?.let { listOf(stem) + (it - stem) } ?: listOf(stem)

    /** Junta o texto de faixas de uma imagem alta lidas em separado, tirando as linhas repetidas na sobreposição. */
    fun joinOcrTiles(parts: List<String>): String {
        val out = mutableListOf<String>()
        for (p in parts) {
            val lines = p.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
            var skip = 0
            // Maior bloco de linhas no fim do que já temos que se repete no começo desta faixa.
            for (k in minOf(6, lines.size, out.size) downTo 1) {
                if (out.takeLast(k).map(::norm) == lines.take(k).map(::norm)) { skip = k; break }
            }
            out += lines.drop(skip)
        }
        return out.joinToString("\n")
    }

    private fun norm(s: String) = QueryParser.fold(s).replace(Regex("\\s+"), " ").trim()
}
