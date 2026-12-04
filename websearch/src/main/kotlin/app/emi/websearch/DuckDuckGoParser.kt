package app.emi.websearch

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLDecoder

/**
 * Parser isolado das páginas HTML e Lite do DuckDuckGo.
 *
 * Não faz rede: recebe o HTML e devolve [DdgPage]. Testado com páginas reais em
 * `src/test/resources/ddg`.
 */
object DuckDuckGoParser {

    private val blockMarkers = listOf(
        "anomaly.js",
        "anomaly-modal",
        "challenge-form",
        "bots use duckduckgo too",
        "complete the following challenge",
        "g-recaptcha",
        "h-captcha",
        "cf-challenge",
    )

    /** Detecta CAPTCHA/bloqueio a partir do status HTTP e do conteúdo. */
    fun detectBlock(html: String, httpStatus: Int = 200): String? {
        val lower = html.lowercase()
        val marker = blockMarkers.firstOrNull { lower.contains(it) }
        return when {
            marker != null -> "O DuckDuckGo pediu verificação humana (CAPTCHA)."
            httpStatus == 403 -> "O DuckDuckGo recusou a busca (HTTP 403)."
            httpStatus == 429 -> "O DuckDuckGo limitou as buscas (HTTP 429)."
            else -> null
        }
    }

    fun parse(html: String, endpoint: DdgEndpoint, httpStatus: Int = 200): DdgPage {
        detectBlock(html, httpStatus)?.let { return DdgPage.Blocked(it) }
        val doc = Jsoup.parse(html, endpoint.baseUrl)
        return when (endpoint) {
            DdgEndpoint.HTML -> parseHtml(doc)
            DdgEndpoint.LITE -> parseLite(doc)
        }
    }

    private fun parseHtml(doc: Document): DdgPage {
        val container = doc.selectFirst("#links") ?: doc.selectFirst("div.results")
        val noResults = doc.selectFirst(".no-results") != null
        if (container == null) {
            return if (noResults) DdgPage.Empty else DdgPage.Unrecognized("sem #links")
        }
        val results = mutableListOf<SearchResult>()
        for (block in container.select("div.result")) {
            if (block.hasClass("result--ad") || block.hasClass("result--no-result")) continue
            val link = block.selectFirst("a.result__a") ?: continue
            val url = resolveUrl(link.attr("abs:href").ifBlank { link.attr("href") }) ?: continue
            if (isAdUrl(url)) continue
            val title = link.text().trim()
            if (title.isEmpty()) continue
            val snippet = block.selectFirst(".result__snippet")?.text()?.trim().orEmpty()
            val display = block.selectFirst(".result__url")?.text()?.trim().orEmpty()
            results += SearchResult(results.size + 1, title, url, snippet, display.ifEmpty { url })
        }
        val hasNext = doc.select("div.nav-link form input[name=s]").isNotEmpty()
        return when {
            results.isNotEmpty() -> DdgPage.Results(results, hasNext)
            noResults || container.select("div.result").isEmpty() -> DdgPage.Empty
            else -> DdgPage.Empty
        }
    }

    private fun parseLite(doc: Document): DdgPage {
        val links = doc.select("a.result-link")
        if (links.isEmpty()) {
            val hasTable = doc.select("table").size >= 2
            return if (hasTable || doc.text().contains("No results", ignoreCase = true)) DdgPage.Empty
            else DdgPage.Unrecognized("sem a.result-link")
        }
        val results = mutableListOf<SearchResult>()
        for (link in links) {
            val row = link.closest("tr") ?: continue
            if (row.hasClass("result-sponsored")) continue
            // Ignora o link "more info" dos anúncios.
            if (link.parent()?.text()?.contains("Sponsored link", ignoreCase = true) == true) continue
            val url = resolveUrl(link.attr("abs:href").ifBlank { link.attr("href") }) ?: continue
            if (isAdUrl(url)) continue
            val title = link.text().trim()
            if (title.isEmpty()) continue
            val snippetRow = nextRows(row).firstOrNull { it.selectFirst("td.result-snippet") != null }
            val snippet = snippetRow?.selectFirst("td.result-snippet")?.text()?.trim().orEmpty()
            val display = nextRows(row).firstNotNullOfOrNull { it.selectFirst("span.link-text")?.text()?.trim() }
            results += SearchResult(results.size + 1, title, url, snippet, display ?: url)
        }
        val hasNext = doc.selectFirst("form.next_form input[name=s]") != null
        return if (results.isEmpty()) DdgPage.Empty else DdgPage.Results(results, hasNext)
    }

    /** As linhas seguintes do mesmo resultado (até a próxima linha numerada). */
    private fun nextRows(row: Element): List<Element> {
        val out = mutableListOf<Element>()
        var cur = row.nextElementSibling()
        while (cur != null && out.size < 4) {
            if (cur.selectFirst("a.result-link") != null) break
            out.add(cur)
            cur = cur.nextElementSibling()
        }
        return out
    }

    private fun isAdUrl(url: String): Boolean {
        val u = url.lowercase()
        return u.contains("duckduckgo.com/y.js") || u.contains("ad_provider=") ||
            u.contains("bing.com/aclick") || u.contains("duckduckgo.com/duckduckgo-help-pages")
    }

    /**
     * Normaliza o link: resolve `//duckduckgo.com/l/?uddg=<url>` (redirecionamento)
     * e aceita apenas http(s).
     */
    internal fun resolveUrl(raw: String): String? {
        if (raw.isBlank()) return null
        var href = raw.trim()
        if (href.startsWith("//")) href = "https:$href"
        val uri = runCatching { URI(href) }.getOrNull() ?: return null
        if (uri.host?.endsWith("duckduckgo.com") == true && uri.path?.startsWith("/l/") == true) {
            val target = uri.rawQuery?.split('&')?.firstOrNull { it.startsWith("uddg=") }?.substringAfter("uddg=")
            return target?.let { URLDecoder.decode(it, Charsets.UTF_8) }?.takeIf { it.startsWith("http") }
        }
        val scheme = uri.scheme?.lowercase()
        return if (scheme == "http" || scheme == "https") href else null
    }
}
