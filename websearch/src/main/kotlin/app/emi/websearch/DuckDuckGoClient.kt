package app.emi.websearch

import java.io.IOException

/**
 * Busca no DuckDuckGo (HTML, com Lite como alternativa), com cache e limite de frequência.
 *
 * Política: se vier CAPTCHA/bloqueio, devolve [SearchOutcome.Blocked] imediatamente — não
 * troca de endpoint, não repete, não tenta contornar. O app avisa e oferece abrir no navegador.
 */
class DuckDuckGoClient(
    private val http: HttpFetcher,
    private val cache: SearchCache,
    private val rateLimiter: RateLimiter,
    private val region: String = "br-pt",
    private val maxResults: Int = 8,
) {

    suspend fun search(query: String): SearchOutcome {
        val q = query.trim()
        if (q.isEmpty()) return SearchOutcome.Failed(q, "Busca vazia.")
        val key = cacheKey(q, region)
        cache.getResults(key)?.let { cached ->
            return if (cached.isEmpty()) SearchOutcome.NoResults(q)
            else SearchOutcome.Success(q, cached, DdgEndpoint.HTML, fromCache = true)
        }
        var lastError: String? = null
        for (endpoint in listOf(DdgEndpoint.HTML, DdgEndpoint.LITE)) {
            when (val decision = rateLimiter.acquire()) {
                is RateLimiter.Decision.Denied -> return SearchOutcome.RateLimited(q, decision.retryAfterMillis)
                is RateLimiter.Decision.Allowed -> Unit
            }
            val response = try {
                http.fetch(
                    HttpRequest(
                        url = endpoint.baseUrl,
                        method = "POST",
                        form = mapOf("q" to q, "kl" to region),
                        purpose = "Busca na web (DuckDuckGo ${endpoint.name})",
                    ),
                )
            } catch (e: IOException) {
                lastError = e.message ?: e.javaClass.simpleName
                continue // falha de rede: tenta a versão Lite
            }
            when (val page = DuckDuckGoParser.parse(response.body, endpoint, response.status)) {
                is DdgPage.Blocked -> return SearchOutcome.Blocked(q, page.reason)
                is DdgPage.Results -> {
                    val top = page.results.take(maxResults)
                    cache.putResults(key, top)
                    return SearchOutcome.Success(q, top, endpoint, fromCache = false)
                }
                DdgPage.Empty -> {
                    cache.putResults(key, emptyList())
                    return SearchOutcome.NoResults(q)
                }
                is DdgPage.Unrecognized -> {
                    lastError = "Resposta inesperada do DuckDuckGo (${endpoint.name}, HTTP ${response.status}): ${page.detail}"
                }
            }
        }
        return SearchOutcome.Failed(q, lastError ?: "Falha desconhecida")
    }
}

/** Abre páginas de resultados e extrai o texto (com cache). */
class WebPageReader(
    private val http: HttpFetcher,
    private val cache: SearchCache,
    private val extractor: PageTextExtractor = PageTextExtractor(),
) {
    sealed interface Outcome {
        data class Ok(val page: ExtractedPage, val fromCache: Boolean) : Outcome
        data class Blocked(val url: String, val reason: String) : Outcome
        data class Failed(val url: String, val message: String) : Outcome
    }

    suspend fun read(url: String): Outcome {
        val safe = DuckDuckGoParser.resolveUrl(url) ?: return Outcome.Failed(url, "URL inválida")
        cache.getPage(safe)?.let { return Outcome.Ok(it, fromCache = true) }
        val resp = try {
            http.fetch(HttpRequest(safe, purpose = "Abrir página citada"))
        } catch (e: IOException) {
            return Outcome.Failed(safe, e.message ?: "erro de rede")
        }
        if (resp.status !in 200..299 && resp.status != 403 && resp.status != 429) {
            return Outcome.Failed(safe, "HTTP ${resp.status}")
        }
        return when (val r = extractor.extract(resp.finalUrl, resp.body, resp.contentType, resp.status)) {
            is PageTextExtractor.Result.Ok -> {
                cache.putPage(safe, r.page)
                Outcome.Ok(r.page, fromCache = false)
            }
            is PageTextExtractor.Result.Blocked -> Outcome.Blocked(safe, r.reason)
            is PageTextExtractor.Result.Unsupported -> Outcome.Failed(safe, r.reason)
        }
    }
}
