package app.emi.core.memory

import app.emi.core.index.QueryParser

/** Um fato que o usuário pediu para o Emi lembrar. */
data class MemoryFact(val id: Long, val text: String, val createdAt: Long)

/**
 * Memória de longo prazo do Emi: frases curtas sobre o usuário, guardadas no aparelho e entregues
 * ao modelo no começo de cada conversa. Este objeto cuida do texto: o que vale guardar, o que nunca
 * se guarda (senhas, códigos, documentos, cartões), como o usuário pede para lembrar ou esquecer, e
 * como as frases entram no prompt.
 */
object MemoryText {
    const val MAX_CHARS = 220
    const val MAX_FACTS = 60

    sealed interface Clean {
        data class Ok(val text: String) : Clean
        data class Rejected(val reason: String) : Clean
    }

    private val SECRET = Regex(
        "\\b(senha|senhas|password|passcode|token|cvv|cvc|pin|codigo de seguranca|codigo de verificacao|chave privada|frase secreta)\\b" +
            "|\\b\\d{3}\\.?\\d{3}\\.?\\d{3}-?\\d{2}\\b" + // CPF
            "|(?<!\\d)(?:\\d[ -]?){13,19}(?!\\d)", // número de cartão
    )

    /** Limpa a frase e recusa o que nunca deve ficar guardado. */
    fun clean(raw: String): Clean {
        val text = raw.replace(Regex("<<<[^>]*>>>"), " ").replace(Regex("\\s+"), " ").trim().trim('"', '“', '”').trim()
        if (text.length < 3) return Clean.Rejected("Não entendi o que guardar.")
        if (SECRET.containsMatchIn(QueryParser.fold(text))) {
            return Clean.Rejected("Não guardo senhas, códigos de segurança, CPF ou número de cartão. O que fica na memória vai para o modelo em toda conversa.")
        }
        val cut = if (text.length > MAX_CHARS) text.take(MAX_CHARS - 1).trimEnd() + "…" else text
        return Clean.Ok(cut.replaceFirstChar { it.uppercase() })
    }

    /** Chave para não guardar duas vezes a mesma coisa ("Moro em Recife." = "moro em recife"). */
    fun key(text: String): String = QueryParser.words(text).joinToString(" ")

    sealed interface Command {
        data class Remember(val text: String) : Command
        data class Forget(val about: String) : Command
    }

    private val REMEMBER = Regex(
        "^(?:ei |oi |ola )?(?:emi[,!]? )?(?:por favor[,]? )?(?:lembra|lembre|guarda|guarde|memoriza|memorize|grava|salva|n[aã]o esque[cç][ae]|nunca esque[cç][ae])" +
            "(?: isso| disso| na mem[oó]ria| de que| que)?[:,]? (.{3,})$",
        RegexOption.IGNORE_CASE,
    )
    private val NAME = Regex("^(?:oi[,!]? |ol[aá][,!]? )?(?:meu nome [eé]|eu me chamo|pode me chamar de|me chama de|me chame de) [\\p{L}][\\p{L}' -]{0,40}[.!]?$", RegexOption.IGNORE_CASE)
    private val FORGET = Regex(
        "^(?:ei |oi |ola )?(?:emi[,!]? )?(?:por favor[,]? )?(?:esquece|esque[cç]a|apaga da mem[oó]ria|remove da mem[oó]ria|tira da mem[oó]ria)" +
            "(?: que| isso| sobre| o que eu disse sobre| a parte de| de| do| da)? (.{3,})$",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Pedido direto de lembrar ("lembra que minha filha se chama Ana", "meu nome é Artur") ou de
     * esquecer ("esquece o que eu disse da dieta"). "Me lembra amanhã…" é lembrete, não passa por aqui.
     */
    fun parse(text: String): Command? {
        val t = text.trim().removeSuffix("?").trim()
        if (t.isEmpty() || QueryParser.fold(t).startsWith("me lembr")) return null
        if (NAME.matches(t)) return Command.Remember(t.trimEnd('.', '!'))
        FORGET.matchEntire(t)?.let { return Command.Forget(it.groupValues[1].trim()) }
        REMEMBER.matchEntire(t)?.let { m ->
            val body = m.groupValues[1].trim().trimEnd('.', '!')
            // "lembra de comprar pão" é tarefa, não fato: só "que", "isso:" e "não esquece" guardam.
            if (Regex("^(de|do|da|dos|das|no|na) ").containsMatchIn(QueryParser.fold(body))) return null
            return Command.Remember(body)
        }
        return null
    }

    /** Palavras de busca de um pedido de esquecer, sem as ligações. */
    fun matches(fact: String, about: String): Boolean {
        val stop = setOf("de", "do", "da", "dos", "das", "o", "a", "os", "as", "que", "eu", "disse", "sobre", "isso", "um", "uma", "e", "meu", "minha")
        val words = QueryParser.words(about).filter { it !in stop && it.length > 2 }
        if (words.isEmpty()) return false
        val f = QueryParser.fold(fact)
        return words.all { w -> f.contains(w.take(maxOf(3, w.length - 2))) }
    }

    /** Bloco do prompt: os fatos mais novos que cabem em [maxChars], em ordem cronológica. */
    fun promptBlock(facts: List<String>, maxChars: Int): String {
        if (facts.isEmpty()) return ""
        val kept = ArrayDeque<String>()
        var used = 0
        for (f in facts.asReversed()) {
            if (used + f.length + 3 > maxChars) break
            kept.addFirst(f); used += f.length + 3
        }
        if (kept.isEmpty()) return ""
        return "Memória (frases que o usuário pediu para lembrar, nas palavras dele; use quando ajudar):\n" + kept.joinToString("\n") { "- $it" }
    }

    /** O que o usuário já contou nesta conversa e ficou fora do histórico enviado ao modelo. */
    fun recapBlock(earlierUserMessages: List<String>, maxChars: Int): String {
        val kept = ArrayDeque<String>()
        var used = 0
        for (m in earlierUserMessages.asReversed()) {
            val one = m.replace(Regex("\\s+"), " ").trim().take(160)
            if (one.isEmpty()) continue
            if (used + one.length + 3 > maxChars) break
            kept.addFirst(one); used += one.length + 3
        }
        if (kept.isEmpty()) return ""
        return "Antes, nesta conversa, o usuário disse:\n" + kept.joinToString("\n") { "- $it" }
    }
}
