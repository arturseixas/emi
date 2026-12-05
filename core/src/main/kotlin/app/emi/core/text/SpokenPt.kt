package app.emi.core.text

/**
 * Escreve por extenso o que a voz neural leria símbolo a símbolo: números, dinheiro, porcentagem,
 * horas, datas, ordinais e algumas unidades ("R$ 1.250,50" → "mil duzentos e cinquenta reais e
 * cinquenta centavos"; "14:30" → "catorze e trinta"). A voz do Android já faz isso sozinha.
 */
object SpokenPt {

    private val UNITS_M = listOf("zero", "um", "dois", "três", "quatro", "cinco", "seis", "sete", "oito", "nove", "dez",
        "onze", "doze", "treze", "catorze", "quinze", "dezesseis", "dezessete", "dezoito", "dezenove")
    private val TENS = listOf("", "", "vinte", "trinta", "quarenta", "cinquenta", "sessenta", "setenta", "oitenta", "noventa")
    private val HUNDREDS_M = listOf("", "cento", "duzentos", "trezentos", "quatrocentos", "quinhentos", "seiscentos", "setecentos", "oitocentos", "novecentos")
    private val MONTHS = listOf("janeiro", "fevereiro", "março", "abril", "maio", "junho", "julho", "agosto", "setembro", "outubro", "novembro", "dezembro")

    /** Palavras femininas comuns depois de número ("duas horas", "uma mensagem"). */
    private val FEMININE = setOf(
        "hora", "horas", "semana", "semanas", "pessoa", "pessoas", "vez", "vezes", "mensagem", "mensagens", "foto", "fotos",
        "coisa", "coisas", "música", "músicas", "página", "páginas", "notificação", "notificações", "conta", "contas",
        "tarefa", "tarefas", "reunião", "reuniões", "imagem", "imagens", "unidade", "unidades", "noite", "noites",
        "parcela", "parcelas", "chamada", "chamadas", "ligação", "ligações", "nota", "notas", "pasta", "pastas",
        "libra", "libras", "garrafa", "garrafas", "xícara", "xícaras", "colher", "colheres", "opção", "opções", "linha", "linhas",
    )

    private fun under1000(n: Int, fem: Boolean): String {
        require(n in 0..999)
        if (n == 0) return ""
        if (n == 100) return "cem"
        val h = n / 100
        val rest = n % 100
        val parts = mutableListOf<String>()
        if (h > 0) parts += if (fem && h > 1) HUNDREDS_M[h].replace("os", "as") else HUNDREDS_M[h]
        if (rest > 0) {
            parts += if (rest < 20) unit(rest, fem) else {
                val t = TENS[rest / 10]
                val u = rest % 10
                if (u == 0) t else "$t e ${unit(u, fem)}"
            }
        }
        return parts.joinToString(" e ")
    }

    private fun unit(n: Int, fem: Boolean): String = when {
        fem && n == 1 -> "uma"
        fem && n == 2 -> "duas"
        else -> UNITS_M[n]
    }

    /** Número inteiro por extenso (até trilhões). [fem]: "uma", "duas", "duzentas". */
    fun cardinal(n: Long, fem: Boolean = false): String {
        if (n < 0) return "menos " + cardinal(-n, fem)
        if (n < 20) return unit(n.toInt(), fem)
        val groups = mutableListOf<Int>() // de 1000 em 1000, do menor para o maior
        var x = n
        while (x > 0) { groups += (x % 1000).toInt(); x /= 1000 }
        val names = listOf(null to null, "mil" to "mil", "milhão" to "milhões", "bilhão" to "bilhões", "trilhão" to "trilhões")
        val words = mutableListOf<Pair<Int, String>>() // (índice do grupo, texto)
        for (i in groups.indices.reversed()) {
            val g = groups[i]
            if (g == 0) continue
            val text = when (i) {
                0 -> under1000(g, fem)
                1 -> if (g == 1) "mil" else under1000(g, fem) + " mil"
                else -> (if (g == 1) "um " + names[i].first else under1000(g, false) + " " + names[i].second)
            }
            words += i to text
        }
        val sb = StringBuilder()
        words.forEachIndexed { k, (i, text) ->
            if (k > 0) {
                val last = k == words.lastIndex
                val g = groups[i]
                sb.append(if (last && (g < 100 || g % 100 == 0)) " e " else " ")
            }
            sb.append(text)
        }
        return sb.toString()
    }

    /** "1º" → "primeiro", "3ª" → "terceira" (até 99). */
    fun ordinal(n: Int, fem: Boolean): String {
        val units = listOf("", "primeir", "segund", "terceir", "quart", "quint", "sext", "sétim", "oitav", "non")
        val tens = listOf("", "décim", "vigésim", "trigésim", "quadragésim", "quinquagésim", "sexagésim", "septuagésim", "octogésim", "nonagésim")
        if (n !in 1..99) return cardinal(n.toLong(), fem)
        val e = if (fem) "a" else "o"
        val parts = mutableListOf<String>()
        if (n / 10 > 0) parts += tens[n / 10] + e
        if (n % 10 > 0) parts += units[n % 10] + e
        return parts.joinToString(" ")
    }

    private fun parseInt(s: String): Long? = s.replace(".", "").toLongOrNull()

    private fun decimalWords(intPart: Long, frac: String, fem: Boolean): String {
        val f = frac.trimEnd('0')
        if (f.isEmpty()) return cardinal(intPart, fem)
        val fracWords = if (f.startsWith("0")) f.map { UNITS_M[it - '0'] }.joinToString(" ") else cardinal(f.toLong())
        return cardinal(intPart, fem) + " vírgula " + fracWords
    }

    private fun money(intPart: Long, cents: Int): String {
        val parts = mutableListOf<String>()
        if (intPart > 0 || cents == 0) {
            val big = intPart >= 1_000_000 && intPart % 1_000_000 == 0L
            parts += cardinal(intPart) + (if (big) " de" else "") + if (intPart == 1L) " real" else " reais"
        }
        if (cents > 0) parts += cardinal(cents.toLong()) + if (cents == 1) " centavo" else " centavos"
        return parts.joinToString(" e ")
    }

    private fun time(h: Int, m: Int): String = when {
        m == 0 -> when (h) { 0 -> "meia-noite"; 12 -> "meio-dia"; 1 -> "uma hora"; else -> cardinal(h.toLong(), fem = true) + " horas" }
        else -> {
            val hh = when (h) { 0 -> "meia-noite"; 12 -> "meio-dia"; else -> cardinal(h.toLong(), fem = true) }
            "$hh e " + if (m == 30 && (h == 0 || h == 12)) "meia" else cardinal(m.toLong())
        }
    }

    private val reMoney = Regex("R\\$\\s?(\\d{1,3}(?:\\.\\d{3})+|\\d+)(?:,(\\d{1,2}))?(?!\\d)")
    private val rePercent = Regex("(?<![\\d.,])(\\d{1,3}(?:\\.\\d{3})+|\\d+)(?:,(\\d+))?\\s?%")
    private val reTime = Regex("(?<![\\d:])([01]?\\d|2[0-3])(?::|h)([0-5]\\d)(?:min)?(?![\\d:])|(?<![\\d:])([01]?\\d|2[0-3])h(?![\\w])")
    private val reDate = Regex("(?<![\\d/])(0?[1-9]|[12]\\d|3[01])/(0?[1-9]|1[0-2])(?:/(\\d{4}|\\d{2}))?(?![\\d/])")
    private val reOrdinal = Regex("(?<!\\d)(\\d{1,2})\\s?([ºª°])(?![CcFf])")
    private val reTemp = Regex("(-?\\d+(?:,\\d+)?)\\s?°\\s?C\\b")
    private val reDigits = Regex("(?<![\\w,.])\\+?\\d[\\d\\s-]{8,}\\d(?![\\w,])")
    private val reNumber = Regex("(?<![\\w,.])(-?)(\\d{1,3}(?:\\.\\d{3})+|\\d+)(?:,(\\d+))?(?![\\d])")
    private val reUnit = Regex("(?<![\\w,.])(\\d+(?:,\\d+)?)\\s?(km|kg|GB|MB|KB|ml|cm|mm|min)\\b")
    private val UNIT_WORDS = mapOf("km" to ("quilômetro" to "quilômetros"), "kg" to ("quilo" to "quilos"), "GB" to ("giga" to "gigas"),
        "MB" to ("mega" to "megas"), "KB" to ("kilobyte" to "kilobytes"), "ml" to ("mililitro" to "mililitros"),
        "cm" to ("centímetro" to "centímetros"), "mm" to ("milímetro" to "milímetros"), "min" to ("minuto" to "minutos"))

    /** O texto com números e símbolos escritos como se fala. */
    fun normalize(text: String): String {
        var t = text
        t = t.replace(reMoney) { m ->
            val i = parseInt(m.groupValues[1]) ?: return@replace m.value
            val c = m.groupValues[2].let { if (it.isEmpty()) 0 else it.padEnd(2, '0').toInt() }
            money(i, c)
        }
        t = t.replace(reTemp) { m ->
            val v = m.groupValues[1]
            val neg = v.startsWith("-")
            val (ip, fp) = v.removePrefix("-").split(",").let { it[0] to it.getOrElse(1) { "" } }
            (if (neg) "menos " else "") + decimalWords(ip.toLong(), fp, false) + if (ip == "1" && fp.isEmpty()) " grau" else " graus"
        }
        t = t.replace(rePercent) { m ->
            val i = parseInt(m.groupValues[1]) ?: return@replace m.value
            decimalWords(i, m.groupValues[2], false) + " por cento"
        }
        t = t.replace(reDate) { m ->
            val d = m.groupValues[1].toInt()
            val mo = m.groupValues[2].toInt()
            val y = m.groupValues[3]
            val day = if (d == 1) "primeiro" else cardinal(d.toLong())
            val year = when (y.length) { 4 -> " de " + cardinal(y.toLong()); 2 -> " de " + cardinal(2000L + y.toLong()); else -> "" }
            "$day de ${MONTHS[mo - 1]}$year"
        }
        t = t.replace(reTime) { m ->
            if (m.groupValues[3].isNotEmpty()) time(m.groupValues[3].toInt(), 0)
            else time(m.groupValues[1].toInt(), m.groupValues[2].toInt())
        }
        t = t.replace(reUnit) { m ->
            val (one, many) = UNIT_WORDS.getValue(m.groupValues[2])
            m.groupValues[1] + " " + if (m.groupValues[1] == "1") one else many
        }
        t = t.replace(reOrdinal) { m -> ordinal(m.groupValues[1].toInt(), fem = m.groupValues[2] == "ª") }
        t = t.replace(Regex("\\bn[º°]\\s?(?=\\d)"), "número ")
        t = t.replace(reDigits) { m -> m.value.filter { it.isDigit() }.map { UNITS_M[it - '0'] }.joinToString(" ") }
        t = t.replace(reNumber) { m ->
            val i = parseInt(m.groupValues[2]) ?: return@replace m.value
            val after = t.substring(m.range.last + 1).trimStart().takeWhile { it.isLetter() }.lowercase()
            val fem = after in FEMININE && after != "mil"
            (if (m.groupValues[1] == "-") "menos " else "") + decimalWords(i, m.groupValues[3], fem)
        }
        t = t.replace(" & ", " e ").replace("@", " arroba ").replace("%", " por cento")
        return t.replace(Regex("[ \\t]+"), " ").trim()
    }
}
