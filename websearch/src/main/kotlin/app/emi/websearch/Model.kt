package app.emi.websearch

/** Um resultado orgânico (anúncios são descartados pelo parser). */
data class SearchResult(
    val position: Int,
    val title: String,
    val url: String,
    val snippet: String,
    val displayUrl: String,
) {
    val host: String
        get() = runCatching { java.net.URI(url).host.orEmpty().removePrefix("www.") }.getOrDefault("")
}

/** Qual variante do DuckDuckGo foi usada. */
enum class DdgEndpoint(val baseUrl: String) {
    HTML("https://html.duckduckgo.com/html/"),
    LITE("https://lite.duckduckgo.com/lite/"),
}

/** Resultado de interpretar uma página do DuckDuckGo. */
sealed interface DdgPage {
    data class Results(val results: List<SearchResult>, val hasNextPage: Boolean) : DdgPage

    /** Nenhum resultado orgânico (busca válida, página sem links). */
    data object Empty : DdgPage

    /**
     * O DuckDuckGo pediu verificação humana (CAPTCHA / "anomaly") ou bloqueou o acesso.
     * O app NÃO tenta contornar: avisa o usuário e oferece abrir a busca no navegador.
     */
    data class Blocked(val reason: String) : DdgPage

    /** HTML irreconhecível (layout mudou ou resposta inesperada). */
    data class Unrecognized(val detail: String) : DdgPage
}

/** Resultado final de uma busca para o restante do app. */
sealed interface SearchOutcome {
    val query: String

    /** URL para o usuário abrir a mesma busca no navegador. */
    val browserUrl: String get() = browserSearchUrl(query)

    data class Success(
        override val query: String,
        val results: List<SearchResult>,
        val endpoint: DdgEndpoint,
        val fromCache: Boolean,
    ) : SearchOutcome

    data class NoResults(override val query: String) : SearchOutcome

    data class Blocked(override val query: String, val reason: String) : SearchOutcome

    data class RateLimited(override val query: String, val retryAfterMillis: Long) : SearchOutcome

    data class Failed(override val query: String, val message: String) : SearchOutcome
}

fun browserSearchUrl(query: String): String =
    "https://duckduckgo.com/?q=" + java.net.URLEncoder.encode(query, Charsets.UTF_8)
