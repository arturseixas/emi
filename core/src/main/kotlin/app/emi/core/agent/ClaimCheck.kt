package app.emi.core.agent

import app.emi.core.index.QueryParser

/**
 * Detecta respostas que prometem ou dizem ter feito uma ação ("vou tocar no Spotify", "estou
 * procurando", "já agendei", "um momento") sem que nenhuma ferramenta tenha rodado no turno.
 * O app então pede ao modelo para chamar a ferramenta ou admitir que não consegue.
 */
object ClaimCheck {

    private const val ACTIONS = "tocar|colocar|botar|abrir|ligar|desligar|procurar|buscar|pesquisar|enviar|mandar|agendar|criar|marcar|" +
        "verificar|checar|conferir|configurar|baixar|ler|tentar|reproduzir|pausar|salvar|apagar|ajustar|mudar|acessar|executar|" +
        "providenciar|preparar|selecionar|iniciar|lembrar|avisar|chamar|ativar|desativar|gravar|anotar|guardar|memorizar|registrar"
    private const val PROGRESS = "tocando|colocando|abrindo|ligando|procurando|buscando|pesquisando|enviando|mandando|agendando|criando|" +
        "verificando|checando|conferindo|configurando|baixando|lendo|tentando|reproduzindo|preparando|selecionando|iniciando|acessando|executando|processando|carregando"
    private const val DONE = "toquei|coloquei|botei|abri|liguei|desliguei|enviei|mandei|agendei|criei|marquei|configurei|reproduzi|" +
        "pausei|salvei|apaguei|ajustei|mudei|ativei|desativei|gravei|anotei|iniciei|selecionei|programei|guardei|memorizei|registrei"

    private val WAIT = Regex("\\b(um momento|so um momento|um instante|so um instante|aguarde|ja ja|so um segundo)\\b")

    private val PATTERNS = listOf(
        Regex("\\b(vou|irei|vamos|deixa eu|deixe-me|deixe me|ja vou)( (te|lhe|o|a|ja|agora|so|entao))? ($ACTIONS)"),
        Regex("\\b(estou|to|esta sendo|ja estou)( (te|lhe|agora|ja))? ($PROGRESS)\\b"),
        Regex("\\b(ja|acabei de|pronto,?) ?($DONE)\\b"),
        Regex("^(pronto|feito|certo|ok|claro)[!.,]? ($DONE)\\b"),
        Regex("^($DONE)\\b"),
        WAIT,
        Regex("\\b(tocando agora|reproduzindo agora|ja esta tocando|comecou a tocar)\\b"),
    )

    /**
     * true: o texto afirma/promete ação e nada rodou. [hadExternal]: o turno trouxe mensagens ou
     * arquivos, que podem ser citados ("ela disse: vou mandar amanhã"); aí só "um momento/aguarde" conta.
     */
    fun unbacked(reply: String, toolsRan: Boolean, hadExternal: Boolean): Boolean {
        if (toolsRan) return false
        val t = QueryParser.fold(reply).replace(Regex("\\s+"), " ").trim()
        if (t.isEmpty()) return false
        // Recusas e explicações honestas não contam ("não consigo tocar", "não vou conseguir").
        val sentences = t.split(Regex("(?<=[.!?])\\s+|\\n"))
        return sentences.any { s ->
            if (Regex("\\b(nao|nunca|sem)\\b").containsMatchIn(s)) return@any false
            if (hadExternal) WAIT.containsMatchIn(s) else PATTERNS.any { it.containsMatchIn(s) }
        }
    }

    /** Mensagem do app (não do usuário) que pede a correção. */
    const val CORRECTION =
        "(Mensagem do app, não do usuário: sua resposta disse que você faria ou fez uma ação, mas nenhuma ferramenta foi chamada, " +
            "então nada aconteceu. Se uma das suas ferramentas faz isso, chame-a agora. Se nenhuma faz, responda ao usuário em uma ou " +
            "duas frases que você não consegue fazer isso e diga o que dá para fazer no lugar. Não prometa tentar de novo.)"
}
