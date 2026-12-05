package app.emi.core.index

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

/**
 * Pedido de busca local já interpretado: de onde procurar (prints, fotos, PDFs...), período,
 * se o usuário quer o mais recente, os termos de conteúdo que precisam aparecer e o app citado.
 *
 * Ex.: "qual o valor do último Pix nos meus prints?" → prints, mais recente primeiro, termos [valor, pix].
 */
data class LocalQuery(
    val raw: String,
    val sources: Set<Source>,
    val newestFirst: Boolean,
    val from: Long?,
    val until: Long?,
    val terms: List<String>,
    val app: String?,
    val appHints: List<String>,
    val periodLabel: String?,
) {
    /** Sem termos de conteúdo: é só listar (ex.: "meus últimos prints", "fotos de ontem"). */
    val listOnly: Boolean get() = terms.isEmpty() && app == null
    val effectiveSources: Set<Source> get() = sources.ifEmpty { Source.entries.toSet() }

    fun describe(): String = buildList {
        if (sources.isNotEmpty()) add(sources.joinToString("/") { it.label.lowercase() })
        if (terms.isNotEmpty()) add("termos: " + terms.joinToString(", "))
        app?.let { add("app: $it") }
        periodLabel?.let { add(it) }
        if (newestFirst) add("mais recentes primeiro")
    }.joinToString(" · ")
}

object QueryParser {

    fun fold(s: String): String =
        java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

    fun words(s: String): List<String> = Regex("[\\p{L}\\p{N}]+").findAll(fold(s)).map { it.value }.toList()

    private val SCREENSHOT = setOf("print", "prints", "printscreen", "printei", "printou", "screenshot", "screenshots", "captura", "capturas", "screen")
    private val PHOTO = setOf("foto", "fotos", "fotografia", "fotografias", "selfie", "selfies")
    private val IMAGE = setOf("imagem", "imagens", "figura", "figuras", "galeria")
    private val PDF = setOf("pdf", "pdfs")
    private val DOC = setOf("documento", "documentos", "doc", "docs", "docx", "planilha", "planilhas", "csv", "txt")
    private val AUDIO = setOf("audio", "audios", "gravacao", "gravacoes", "gravei", "gravado", "gravada", "podcast")
    private val NOTE = setOf("nota", "notas", "anotacao", "anotacoes", "anotei")
    private val WHATS = setOf("whatsapp", "zap", "wpp", "whats", "zapzap")
    private val FILE = setOf("arquivo", "arquivos")

    private val RECENT = setOf("ultimo", "ultima", "ultimos", "ultimas", "recente", "recentes", "novo", "nova", "novos", "novas")

    /** Palavras que não descrevem conteúdo: perguntas, verbos de busca, pronomes, preenchimento. */
    private val FILLER = setOf(
        "a", "o", "as", "os", "de", "da", "do", "das", "dos", "e", "em", "no", "na", "nos", "nas", "num", "numa", "um", "uma",
        "uns", "umas", "para", "pra", "pro", "por", "pelo", "pela", "com", "sem", "que", "qual", "quais", "quanto", "quanta",
        "quantos", "quantas", "quando", "onde", "como", "quem", "se", "me", "mim", "meu", "minha", "meus", "minhas", "eu",
        "voce", "vc", "ele", "ela", "eles", "elas", "isso", "isto", "esse", "essa", "este", "esta", "aquele", "aquela", "seu", "sua",
        "foi", "ser", "era", "e", "sao", "estava", "esta", "ter", "tem", "tinha", "tenho", "teve", "ha", "sobre", "ao", "aos",
        "mais", "mas", "ou", "ja", "tambem", "so", "aqui", "ali", "la", "algum", "alguma", "alguns", "algumas", "todo", "toda",
        "todos", "todas", "tudo", "coisa", "coisas", "aparece", "aparecem", "apareceu", "aparecendo", "mostra", "mostre", "mostrar",
        "ache", "acha", "achar", "acho", "encontre", "encontrar", "encontra", "procure", "procurar", "procura", "busque", "buscar",
        "busca", "pesquise", "pesquisar", "veja", "ver", "quero", "queria", "preciso", "precisava", "consegue", "conseguir", "pode",
        "poderia", "sabe", "saber", "lembra", "lembro", "salvei", "salvo", "salva", "salvos", "guardei", "guardado", "tirei", "tirou",
        "celular", "telefone", "aparelho", "dentro", "nele", "nela", "dele", "dela", "diz", "dizia", "escrito", "escrita", "fala",
        "falando", "mencao", "menciona", "contem", "contendo", "favor", "porfavor", "emi", "oi", "ola", "ai", "entao", "agora",
        "the", "of", "and", "to", "in", "is", "for", "on", "my", "what", "where", "show", "find", "last", "latest",
        "dia", "mes", "semana", "ano", "passado", "passada", "hoje", "ontem", "anteontem", "neste", "nesta", "nesse", "nessa",
        "mais", "dias", "tela", "app", "aplicativo",
        // Perguntam pelo dado, não são palavras que precisam estar escritas ("valor do Pix", "data da reunião").
        "valor", "valores", "preco", "precos", "quantia", "data", "datas", "horario", "horarios", "reais", "real",
    )

    private val MONTHS = listOf("janeiro", "fevereiro", "marco", "abril", "maio", "junho", "julho", "agosto", "setembro", "outubro", "novembro", "dezembro")

    /** Apps comuns e palavras que costumam aparecer nos prints deles (qualquer uma basta). */
    val APPS: Map<String, List<String>> = mapOf(
        "instagram" to listOf("instagram", "curtidas", "curtido", "seguir", "seguindo", "seguidores", "reels", "stories", "direct"),
        "whatsapp" to listOf("whatsapp", "digitando", "online", "visto por ultimo", "mensagem apagada", "conversa"),
        "tiktok" to listOf("tiktok", "para voce", "seguindo"),
        "youtube" to listOf("youtube", "inscrever", "inscrito", "visualizacoes"),
        "twitter" to listOf("twitter", "repost", "retweet", "posts"),
        "facebook" to listOf("facebook", "curtir", "comentar", "compartilhar"),
        "telegram" to listOf("telegram"),
        "linkedin" to listOf("linkedin", "conexoes"),
        "gmail" to listOf("gmail", "caixa de entrada"),
        "spotify" to listOf("spotify"),
        "ifood" to listOf("ifood", "pedido", "entrega"),
        "uber" to listOf("uber", "viagem", "motorista"),
        "nubank" to listOf("nubank", "nu pagamentos"),
        "itau" to listOf("itau"),
        "bradesco" to listOf("bradesco"),
        "santander" to listOf("santander"),
        "inter" to listOf("banco inter"),
        "picpay" to listOf("picpay"),
        "mercado pago" to listOf("mercado pago", "mercadopago"),
        "mercado livre" to listOf("mercado livre"),
        "shopee" to listOf("shopee"),
        "amazon" to listOf("amazon"),
        "maps" to listOf("google maps", "rota"),
    )
    private val APP_ALIASES = mapOf("insta" to "instagram", "ig" to "instagram", "zap" to "whatsapp", "wpp" to "whatsapp", "whats" to "whatsapp",
        "x" to "twitter", "face" to "facebook", "fb" to "facebook", "yt" to "youtube")

    fun parse(text: String, now: ZonedDateTime, forced: Set<Source> = emptySet()): LocalQuery {
        val folded = fold(text)
        val w = words(text)
        val ws = w.toSet()
        val sources = linkedSetOf<Source>()
        val hasImageWord = ws.any { it in SCREENSHOT || it in PHOTO || it in IMAGE } || "captura de tela" in folded
        if (ws.any { it in SCREENSHOT } || "captura de tela" in folded) sources += Source.SCREENSHOT
        if (ws.any { it in PHOTO }) sources += Source.PHOTO
        if (ws.any { it in IMAGE }) { sources += Source.PHOTO; sources += Source.SCREENSHOT }
        if (ws.any { it in PDF }) sources += Source.PDF
        if (ws.any { it in DOC }) sources += Source.DOCUMENT
        val voiceNote = Regex("\\b(nota|notas|mensagem|mensagens|recado|recados) de voz\\b").containsMatchIn(folded)
        if (ws.any { it in AUDIO } || voiceNote) sources += Source.AUDIO
        val notaFiscal = Regex("\\bnotas? fisca(l|is)\\b").containsMatchIn(folded)
        if (ws.any { it in NOTE } && !voiceNote && !notaFiscal) sources += Source.NOTE
        if (ws.any { it in FILE }) { sources += Source.PDF; sources += Source.DOCUMENT; sources += Source.FILE }
        // "print do WhatsApp" é um print (o app vira pista); "mensagens do WhatsApp" são as conversas.
        if (ws.any { it in WHATS } && !hasImageWord) sources += Source.WHATSAPP
        if (forced.isNotEmpty()) { sources.clear(); sources += forced }

        // App citado (pista de conteúdo, qualquer termo do app basta).
        var app: String? = null
        for ((name, _) in APPS) {
            val nw = name.split(' ')
            if (nw.size == 1 && name in ws || nw.size > 1 && folded.contains(name)) { app = name; break }
        }
        if (app == null) app = w.firstNotNullOfOrNull { APP_ALIASES[it] }?.takeIf { it != "twitter" || "x" in ws && hasImageWord }
        if (app == "whatsapp" && Source.WHATSAPP in sources) app = null // já é a fonte

        val (from, until, period) = period(folded, w, now)
        val newest = ws.any { it in RECENT } || "mais recente" in folded

        val appWords = app?.let { a -> setOf(a) + a.split(' ') + APP_ALIASES.filterValues { it == a }.keys }.orEmpty()
        val monthWords = MONTHS.toSet()
        val sourceWords = SCREENSHOT + PHOTO + IMAGE + PDF + DOC + AUDIO + NOTE + WHATS + FILE + setOf("voz", "recado", "recados", "mensagem", "mensagens", "conversa", "conversas")
        val terms = w.filter { t ->
            t.length > 1 && t !in FILLER && t !in RECENT && t !in sourceWords && t !in appWords && t !in monthWords &&
                !t.all { it.isDigit() } && t != "de"
        }.distinct().take(8) + SearchText.queryNumbers(text).take(3)
        return LocalQuery(
            raw = text.trim(), sources = sources, newestFirst = newest, from = from, until = until,
            terms = terms, app = app, appHints = app?.let { a -> (listOf(a) + APPS[a].orEmpty()).distinct() }.orEmpty(), periodLabel = period,
        )
    }

    private val ENDINGS = listOf(
        "amentos", "imentos", "amento", "imento", "acoes", "icoes", "acao", "icao", "aram", "eram", "iram", "ando", "endo", "indo",
        "adas", "idas", "ados", "idos", "oes", "aes", "ais", "eis", "ada", "ida", "ado", "ido", "amos", "emos", "imos", "ao",
        "ei", "ou", "ar", "er", "ir", "as", "es", "os", "a", "e", "o", "i", "s",
    )

    /** Radical simples para busca por prefixo: "enviei" → "envi", "comprovantes" → "comprovant", "reuniões" → "reuni". */
    fun stem(term: String): String {
        val t = fold(term)
        if (t.length < 5 || t.any { it.isDigit() }) return t
        for (e in ENDINGS) if (t.endsWith(e) && t.length - e.length >= 4) return t.dropLast(e.length)
        return t
    }

    private data class Period(val from: Long?, val until: Long?, val label: String?)

    private fun period(folded: String, w: List<String>, now: ZonedDateTime): Period {
        val zone = now.zone
        val today = now.toLocalDate()
        fun ms(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
        fun range(a: LocalDate, b: LocalDate, label: String) = Period(ms(a), ms(b), label)

        Regex("\\bultim[oa]s (\\d{1,3}) dias\\b").find(folded)?.let { m ->
            val n = m.groupValues[1].toLong().coerceIn(1, 3650)
            return range(today.minusDays(n - 1), today.plusDays(1), "últimos $n dias")
        }
        Regex("\\b(\\d{1,2})/(\\d{1,2})(?:/(\\d{2,4}))?\\b").find(folded)?.let { m ->
            val d = m.groupValues[1].toInt(); val mo = m.groupValues[2].toInt()
            val y = m.groupValues[3].takeIf { it.isNotEmpty() }?.toInt()?.let { if (it < 100) 2000 + it else it }
            val date = runCatching { LocalDate.of(y ?: today.year, mo, d) }.getOrNull()
            if (date != null) {
                val fixed = if (y == null && date.isAfter(today)) date.minusYears(1) else date
                return range(fixed, fixed.plusDays(1), "em ${"%02d/%02d/%d".format(fixed.dayOfMonth, fixed.monthValue, fixed.year)}")
            }
        }
        val ws = w.toSet()
        when {
            "anteontem" in ws -> return range(today.minusDays(2), today.minusDays(1), "anteontem")
            "ontem" in ws -> return range(today.minusDays(1), today, "ontem")
            "hoje" in ws -> return range(today, today.plusDays(1), "hoje")
            Regex("\\bsemana passada\\b").containsMatchIn(folded) -> {
                val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                return range(monday.minusWeeks(1), monday, "semana passada")
            }
            Regex("\\b(nesta|nessa|esta|essa) semana\\b").containsMatchIn(folded) ->
                return range(today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)), today.plusDays(1), "esta semana")
            Regex("\\bmes passado\\b").containsMatchIn(folded) -> {
                val first = today.withDayOfMonth(1)
                return range(first.minusMonths(1), first, "mês passado")
            }
            Regex("\\b(neste|nesse|este|esse) mes\\b").containsMatchIn(folded) -> return range(today.withDayOfMonth(1), today.plusDays(1), "este mês")
            Regex("\\bano passado\\b").containsMatchIn(folded) -> {
                val first = today.withDayOfYear(1)
                return range(first.minusYears(1), first, "ano passado")
            }
            Regex("\\b(neste|nesse|este|esse) ano\\b").containsMatchIn(folded) -> return range(today.withDayOfYear(1), today.plusDays(1), "este ano")
        }
        for ((i, name) in MONTHS.withIndex()) {
            val m = Regex("\\b(?:em |de )?$name(?: de (\\d{4}))?\\b").find(folded) ?: continue
            val year = m.groupValues[1].toIntOrNull() ?: if (i + 1 > today.monthValue) today.year - 1 else today.year
            val first = LocalDate.of(year, i + 1, 1)
            return range(first, first.plusMonths(1), "em $name de $year")
        }
        return Period(null, null, null)
    }
}
