package app.emi.websearch

/** Cache de resultados de busca e de páginas extraídas. O app fornece uma implementação persistente. */
interface SearchCache {
    fun getResults(key: String): List<SearchResult>?
    fun putResults(key: String, results: List<SearchResult>)
    fun getPage(url: String): ExtractedPage?
    fun putPage(url: String, page: ExtractedPage)
}

/** Cache em memória com TTL e limite de entradas (LRU). */
class InMemorySearchCache(
    private val ttlMillis: Long = 6 * 60 * 60 * 1000L,
    private val maxEntries: Int = 200,
    private val clock: () -> Long = System::currentTimeMillis,
) : SearchCache {
    private data class Entry<T>(val value: T, val at: Long)

    private val results = object : LinkedHashMap<String, Entry<List<SearchResult>>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry<List<SearchResult>>>) =
            size > maxEntries
    }
    private val pages = object : LinkedHashMap<String, Entry<ExtractedPage>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry<ExtractedPage>>) =
            size > maxEntries
    }

    @Synchronized
    override fun getResults(key: String): List<SearchResult>? = results[key]?.takeIf { fresh(it.at) }?.value

    @Synchronized
    override fun putResults(key: String, results: List<SearchResult>) {
        this.results[key] = Entry(results, clock())
    }

    @Synchronized
    override fun getPage(url: String): ExtractedPage? = pages[url]?.takeIf { fresh(it.at) }?.value

    @Synchronized
    override fun putPage(url: String, page: ExtractedPage) {
        pages[url] = Entry(page, clock())
    }

    private fun fresh(at: Long) = clock() - at < ttlMillis
}

/** Chave canônica da busca (minúsculas, espaços normalizados, região). */
fun cacheKey(query: String, region: String): String =
    region + "|" + query.trim().lowercase().replace(Regex("\\s+"), " ")
