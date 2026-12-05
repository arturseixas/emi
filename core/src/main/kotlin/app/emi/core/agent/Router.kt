package app.emi.core.agent

import app.emi.core.index.LocalQuery
import app.emi.core.index.QueryParser
import app.emi.core.index.Source
import java.time.ZonedDateTime

/**
 * Decide, sem depender do modelo, o que buscar antes de responder. O Gemma pequeno nem sempre
 * chama a ferramenta certa; aqui a busca acontece de forma previsível e o modelo só redige a
 * resposta com as fontes (e continua podendo usar ferramentas para agir).
 */
object IntentRouter {

    enum class Intent { LOCAL, WHATSAPP, EMAIL, CHAT }

    data class Route(val intent: Intent, val local: LocalQuery, val chatHint: String? = null)

    private val WA = setOf("whatsapp", "zap", "wpp", "whats", "zapzap")
    private val MSG = listOf(
        "mensagem", "mensagens", "me mandou", "me mandaram", "me enviou", "me enviaram", "me escreveu", "me escreveram",
        "mandou mensagem", "me disse", "me falou", "me respondeu", "conversa com", "conversa da", "conversa do", "me chamou",
    )
    private val EMAIL = setOf("email", "emails", "e-mail", "e-mails", "gmail", "inbox")
    private val COMPOSE = setOf(
        "escreva", "escrever", "escreve", "redija", "redigir", "rascunho", "envie", "enviar", "envia", "mande", "mandar", "manda",
        "responda", "responder", "responde", "crie", "criar", "cria", "prepare", "preparar", "sugira", "sugerir",
    )
    private val READING = setOf(
        "ultimo", "ultima", "ultimos", "ultimas", "recebi", "chegou", "chegaram", "novos", "novas", "leia", "ler", "resuma", "resumir",
        "resumo", "qual", "quais", "quem", "tem", "algum", "alguma", "hoje", "ontem", "procure", "busque", "ache", "encontre",
    )
    private val LOCAL_NOUNS = setOf(
        "print", "prints", "printscreen", "screenshot", "screenshots", "captura", "capturas", "foto", "fotos", "imagem", "imagens",
        "selfie", "pdf", "pdfs", "documento", "documentos", "planilha", "audio", "audios", "gravacao", "gravacoes", "nota", "notas",
        "anotacao", "anotacoes", "arquivo", "arquivos", "comprovante", "comprovantes", "pix", "boleto", "boletos", "recibo", "recibos",
        "fatura", "faturas", "contrato", "contratos", "extrato", "extratos", "receita", "exame", "exames", "ingresso", "ingressos",
        "passagem", "passagens", "reserva", "voucher", "cupom", "galeria",
    )
    private val SEARCH_VERBS = setOf("procure", "procura", "procurar", "ache", "acha", "achar", "encontre", "encontra", "busque", "busca", "buscar", "pesquise")
    private val ACTIONS = setOf(
        "lembre", "lembrar", "lembrete", "alarme", "despertador", "desperte", "acorde", "evento", "agenda", "agende", "agendar", "marque",
        "abra", "abrir", "abre", "anote", "salve", "crie", "criar",
    )

    fun route(text: String, now: ZonedDateTime, previous: Intent? = null, knownChats: List<String> = emptyList(), emailConfigured: Boolean = false): Route {
        val folded = QueryParser.fold(text)
        val words = QueryParser.words(text)
        val ws = words.toSet()
        val local = QueryParser.parse(text, now)
        val hasImage = local.sources.any { it.isImage }
        val compose = ws.any { it in COMPOSE }
        val reading = ws.any { it in READING } || text.trim().endsWith("?")
        val chat = WaChatMatcher.match(text, knownChats)

        // 1) Prints/fotos sempre são busca local, mesmo citando WhatsApp ou Instagram ("print do WhatsApp").
        if (hasImage) return Route(Intent.LOCAL, local)

        // 2) WhatsApp: citado, ou pergunta sobre mensagens recebidas.
        val waWord = ws.any { it in WA }
        val msgPhrase = MSG.any { folded.contains(it) }
        val emailWord = ws.any { it in EMAIL } || folded.contains("e-mail")
        if ((waWord || msgPhrase && !emailWord) && (!compose || reading)) {
            return Route(Intent.WHATSAPP, local.copy(sources = setOf(Source.WHATSAPP)), chat)
        }

        // 3) Email (só leitura; redigir fica com o modelo e suas ferramentas).
        if (emailWord && !compose && reading && emailConfigured) return Route(Intent.EMAIL, local)

        // 4) Pedido de ação (lembrete, alarme, abrir app...): o modelo usa as ferramentas.
        if (ws.any { it in ACTIONS } && ws.none { it in SEARCH_VERBS }) return Route(Intent.CHAT, local)

        // 5) Busca nos arquivos do celular.
        if (ws.any { it in LOCAL_NOUNS } || ws.any { it in SEARCH_VERBS } || local.sources.any { it != Source.WHATSAPP }) return Route(Intent.LOCAL, local)

        // 6) Continuação curta de uma conversa sobre WhatsApp ("e da minha mãe?", "vamos dizer do João").
        if (previous == Intent.WHATSAPP && words.size <= 14 && (chat != null || WaChatMatcher.mentionsPerson(text))) {
            return Route(Intent.WHATSAPP, local.copy(sources = setOf(Source.WHATSAPP)), chat)
        }
        return Route(Intent.CHAT, local)
    }
}

/**
 * Encontra a conversa do WhatsApp citada numa frase: nome do contato ou grupo, primeiro nome,
 * ou parentesco ("minha mãe" acha "Mãe", "Mamãe ❤️" ou "Mainha").
 */
object WaChatMatcher {
    private val KIN: List<Set<String>> = listOf(
        setOf("mae", "mamae", "mainha", "maezinha", "mom", "mommy", "mother", "mama"),
        setOf("pai", "papai", "painho", "paizinho", "dad", "daddy", "father"),
        setOf("vo", "vovo", "avo", "vozinha", "vozinho", "avos", "vovos"),
        setOf("irma", "irmazinha", "mana", "sis", "sister"),
        setOf("irmao", "irmaozinho", "mano", "brother"),
        setOf("filho", "filha", "filhao", "filhote"),
        setOf("esposa", "mulher", "marido", "esposo", "amor", "mozao", "mozinho", "vida", "namorada", "namorado", "noiva", "noivo"),
        setOf("tia", "tiazinha"), setOf("tio", "tiozinho"),
        setOf("sogra"), setOf("sogro"), setOf("prima"), setOf("primo"), setOf("chefe", "boss"),
    )
    private val IGNORE = setOf(
        "grupo", "familia", "de", "da", "do", "das", "dos", "e", "a", "o", "the", "and", "minha", "meu", "chat", "conversa",
        "mensagem", "mensagens", "whatsapp", "zap", "ultima", "ultimo", "hoje", "ontem", "que", "qual", "foi", "para", "pra",
    )

    private fun nameWords(s: String) = QueryParser.words(s).filter { it.length >= 2 }

    /** A frase fala de alguém (parentesco ou "do/da Fulano")? */
    fun mentionsPerson(text: String): Boolean {
        val ws = QueryParser.words(text).toSet()
        if (KIN.any { g -> ws.any { it in g } }) return true
        return Regex("\\b(do|da|de|com|pro|pra|para o|para a) [A-ZÀ-Ý][\\p{L}]+").containsMatchIn(text)
    }

    /** Parentesco citado na frase (ex.: "mãe"), para dizer ao usuário o que não foi encontrado. */
    fun kinship(text: String): String? {
        val ws = QueryParser.words(text)
        return ws.firstOrNull { w -> KIN.any { w in it } }
    }

    fun match(text: String, chats: List<String>): String? {
        if (chats.isEmpty()) return null
        val folded = " " + QueryParser.words(text).joinToString(" ") + " "
        val textWords = QueryParser.words(text).toSet()
        val kinGroups = KIN.filter { g -> textWords.any { it in g } }
        var best: String? = null
        var bestScore = 0
        var tie = false
        for (chat in chats) {
            val cw = nameWords(chat)
            if (cw.isEmpty()) continue
            val full = " " + cw.joinToString(" ") + " "
            val score = when {
                folded.contains(full) && cw.size > 1 -> 4
                folded.contains(full) && cw.first() !in IGNORE && cw.first().length >= 3 -> 3
                kinGroups.any { g -> cw.any { it in g } } -> 3
                cw.any { it.length >= 3 && it !in IGNORE && it in textWords } -> 1
                else -> 0
            }
            if (score > bestScore) { best = chat; bestScore = score; tie = false } else if (score == bestScore && score > 0) tie = true
        }
        return if (bestScore == 0 || tie && bestScore < 3) null else best
    }
}
