package app.emi.websearch

import org.jsoup.Jsoup
import org.jsoup.nodes.Element

data class ExtractedPage(
    val url: String,
    val title: String,
    val text: String,
    /** true se o texto foi cortado em [PageTextExtractor.maxChars]. */
    val truncated: Boolean,
)

/** Extrai o texto legível de uma página (sem scripts, menus, rodapés e formulários). */
class PageTextExtractor(private val maxChars: Int = 12_000) {

    private val junkSelectors = listOf(
        "script", "style", "noscript", "template", "svg", "canvas", "iframe", "form", "button",
        "nav", "footer", "header", "aside", "menu", "dialog",
        "[role=navigation]", "[role=banner]", "[role=contentinfo]", "[aria-hidden=true]",
        ".cookie", ".cookies", "#cookie-banner", ".advert", ".ads", ".ad", ".share", ".social",
        ".newsletter", ".comments", "#comments", ".related",
    )

    private val pageBlockMarkers = listOf(
        "cf-challenge", "challenge-platform", "g-recaptcha", "h-captcha", "verify you are human",
        "checking your browser", "attention required! | cloudflare",
    )

    sealed interface Result {
        data class Ok(val page: ExtractedPage) : Result
        data class Blocked(val reason: String) : Result
        data class Unsupported(val reason: String) : Result
    }

    fun extract(url: String, html: String, contentType: String? = "text/html", status: Int = 200): Result {
        val ct = contentType?.lowercase().orEmpty()
        if (ct.isNotEmpty() && !ct.contains("html") && !ct.contains("text/plain") && !ct.contains("xml")) {
            return Result.Unsupported("Tipo de conteúdo não suportado: $contentType")
        }
        val lower = html.lowercase()
        if (pageBlockMarkers.any { lower.contains(it) } || status == 403 || status == 429) {
            return Result.Blocked("O site pediu verificação humana ou bloqueou o acesso.")
        }
        if (ct.contains("text/plain")) {
            return Result.Ok(clip(url, url, html.trim()))
        }
        val doc = Jsoup.parse(html, url)
        val title = doc.title().trim().ifEmpty { doc.selectFirst("h1")?.text()?.trim().orEmpty() }
        junkSelectors.forEach { sel -> doc.select(sel).remove() }
        val root: Element = doc.selectFirst("article")
            ?: doc.selectFirst("main")
            ?: doc.selectFirst("[role=main]")
            ?: densestBlock(doc.body() ?: doc)
        val lines = mutableListOf<String>()
        for (el in root.select("h1, h2, h3, h4, p, li, blockquote, pre, td")) {
            // Evita duplicar texto de elementos aninhados (ex.: <li><p>…</p></li>).
            if (el.parents().any { it != root && it.tagName() in setOf("p", "li", "blockquote", "pre", "td") && root.isAncestorOf(it) }) continue
            val t = el.text().trim()
            if (t.length < 2) continue
            lines += when (el.tagName()) {
                "h1", "h2", "h3", "h4" -> "## $t"
                "li" -> "- $t"
                else -> t
            }
        }
        val text = if (lines.isEmpty()) root.text().trim() else lines.distinct().joinToString("\n")
        return Result.Ok(clip(url, title, text))
    }

    private fun Element.isAncestorOf(other: Element): Boolean = other.parents().contains(this)

    private fun clip(url: String, title: String, text: String): ExtractedPage {
        val normalized = text.replace(Regex("[ \\t\\u00A0]+"), " ").replace(Regex("\\n{3,}"), "\n\n").trim()
        val truncated = normalized.length > maxChars
        return ExtractedPage(url, title, if (truncated) normalized.take(maxChars) else normalized, truncated)
    }

    /** Escolhe o bloco com mais texto em parágrafos (heurística de densidade). */
    private fun densestBlock(body: Element): Element {
        var best: Element = body
        var bestScore = 0
        for (el in body.select("div, section")) {
            val score = el.children().filter { it.tagName() == "p" }.sumOf { it.text().length }
            if (score > bestScore) {
                bestScore = score
                best = el
            }
        }
        return best
    }
}
