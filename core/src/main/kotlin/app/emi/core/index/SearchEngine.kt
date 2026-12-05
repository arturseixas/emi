package app.emi.core.index

import app.emi.core.db.Db
import app.emi.core.db.queryList
import app.emi.core.db.toBlob
import app.emi.core.db.toFloatArray
import kotlin.math.sqrt

/**
 * Busca híbrida local: vetores de texto (sqlite-vec), vetores de imagem (EmbeddingGemma 2
 * texto+visão, mesmo espaço) e palavras-chave (FTS5), fundidos por Reciprocal Rank Fusion.
 */
class SearchEngine(private val db: Db, private val repo: IndexRepository) {

    enum class Via { TEXT_VECTOR, IMAGE_VECTOR, KEYWORD }

    data class Hit(
        val item: Item,
        val chunk: Chunk?,
        val score: Double,
        val via: Set<Via>,
        val snippet: String,
        /** Tem todos os termos do pedido (por palavra ou pedaço de texto). Falso = só parecido. */
        val exact: Boolean = true,
    )

    private data class Ranked(val itemId: Long, val chunkId: Long?, val rank: Int)

    fun search(
        query: String,
        queryVector: FloatArray?,
        sources: Set<Source> = Source.entries.toSet(),
        limit: Int = 20,
        perList: Int = 60,
        maxDistance: Double = MAX_COSINE_DISTANCE,
    ): List<Hit> {
        if (sources.isEmpty()) return emptyList()
        val lists = mutableMapOf<Via, List<Ranked>>()
        if (queryVector != null) {
            lists[Via.TEXT_VECTOR] = textVectorHits(queryVector, sources, perList, maxDistance)
            if (sources.any { it.isImage }) lists[Via.IMAGE_VECTOR] = imageVectorHits(queryVector, sources.filter { it.isImage }.toSet(), perList, maxDistance)
        }
        val ftsQuery = buildFtsQuery(query)
        if (ftsQuery != null) lists[Via.KEYWORD] = keywordHits(ftsQuery, sources, perList)

        data class Acc(var score: Double = 0.0, var bestChunk: Long? = null, var bestChunkRank: Int = Int.MAX_VALUE, val via: MutableSet<Via> = mutableSetOf())
        val acc = LinkedHashMap<Long, Acc>()
        for ((via, list) in lists) {
            val seenItems = HashSet<Long>()
            for (r in list) {
                if (!seenItems.add(r.itemId)) continue // cada lista conta o melhor trecho de cada item
                val a = acc.getOrPut(r.itemId) { Acc() }
                a.score += 1.0 / (RRF_K + r.rank)
                a.via += via
                if (r.chunkId != null && r.rank < a.bestChunkRank) {
                    a.bestChunk = r.chunkId
                    a.bestChunkRank = r.rank
                }
            }
        }
        val terms = queryTerms(query)
        return acc.entries.sortedByDescending { it.value.score }.take(limit).mapNotNull { (itemId, a) ->
            val item = repo.get(itemId) ?: return@mapNotNull null
            val chunks = repo.chunks(itemId)
            val chunk = a.bestChunk?.let { id -> chunks.firstOrNull { it.id == id } } ?: chunks.firstOrNull()
            Hit(item, chunk, a.score, a.via, snippet(chunk?.text.orEmpty(), terms))
        }
    }

    /**
     * Busca a partir de um pedido interpretado ([QueryParser]): filtra por fonte e período, exige
     * todos os termos de conteúdo (por radical, com prefixo) e, se o usuário pediu o mais recente,
     * ordena as correspondências exatas por data. Sem termos, só lista os itens do período/fonte.
     * Vetores (texto e imagem) completam quando há embedder.
     */
    fun find(
        q: LocalQuery,
        queryVector: FloatArray?,
        limit: Int = 8,
        perList: Int = 60,
        maxTextDistance: Double = FIND_MAX_TEXT_DISTANCE,
        maxImageDistance: Double = MAX_COSINE_DISTANCE,
    ): List<Hit> {
        val sources = q.effectiveSources
        if (q.listOnly) {
            return repo.recentBetween(sources, q.from, q.until, limit).map { item ->
                val chunks = repo.chunks(item.id)
                val chunk = chunks.firstOrNull { it.kind != ChunkKind.META } ?: chunks.firstOrNull()
                Hit(item, chunk, 0.0, emptySet(), snippet(chunk?.text.orEmpty(), emptyList()))
            }
        }
        val stems = q.terms.map { QueryParser.stem(it) }.filter { it.isNotBlank() }
        val strict = buildStrictFts(stems, q.appHints)?.let { keywordHitsIn(it, sources, q.from, q.until, perList) }.orEmpty()
        // Sem correspondência por palavra: procura os mesmos termos como pedaços de texto (OCR que grudou palavras).
        val partial = if (strict.isEmpty()) buildTrigram(stems, q.appHints)?.let { trigramHitsIn(it, sources, q.from, q.until, perList) }.orEmpty() else emptyList()
        val relaxed = if (strict.isEmpty() && stems.size + (if (q.appHints.isEmpty()) 0 else 1) > 1) {
            buildAnyFts(stems + q.appHints)?.let { keywordHitsIn(it, sources, q.from, q.until, perList) }.orEmpty()
        } else emptyList()
        val vectorLists = mutableListOf<List<Ranked>>()
        if (queryVector != null) {
            vectorLists += textVectorHits(queryVector, sources, perList, maxTextDistance)
            if (sources.any { it.isImage }) vectorLists += imageVectorHits(queryVector, sources.filter { it.isImage }.toSet(), perList, maxImageDistance)
        }
        val dated = if (q.from != null || q.until != null) {
            val ids = vectorLists.flatten().map { it.itemId }.toSet()
            val created = repo.createdAt(ids)
            vectorLists.map { l -> l.filter { r -> created[r.itemId]?.let { (q.from == null || it >= q.from) && (q.until == null || it < q.until) } == true } }
        } else vectorLists

        data class Acc(var score: Double = 0.0, var chunk: Long? = null, var chunkRank: Int = Int.MAX_VALUE, val via: MutableSet<Via> = mutableSetOf())
        val acc = LinkedHashMap<Long, Acc>()
        fun addList(list: List<Ranked>, via: Via, weight: Double) {
            val seen = HashSet<Long>()
            for (r in list) {
                if (!seen.add(r.itemId)) continue
                val a = acc.getOrPut(r.itemId) { Acc() }
                a.score += weight / (RRF_K + r.rank)
                a.via += via
                if (r.chunkId != null && (via == Via.KEYWORD || a.chunk == null) && r.rank < a.chunkRank) { a.chunk = r.chunkId; a.chunkRank = r.rank }
            }
        }
        addList(strict, Via.KEYWORD, 2.0)
        addList(partial, Via.KEYWORD, 1.4)
        addList(relaxed, Via.KEYWORD, 0.7)
        dated.forEachIndexed { i, l -> addList(l, if (i == 0) Via.TEXT_VECTOR else Via.IMAGE_VECTOR, 1.0) }

        val strictIds = strict.ifEmpty { partial }.map { it.itemId }.toSet()
        val byScore = acc.entries.sortedByDescending { it.value.score }.map { it.key }
        val ordered = when {
            strictIds.isEmpty() -> byScore
            // Há correspondência exata: ela manda. No máximo um extra "parecido" (vetor), e nenhum se pediu o mais recente.
            q.newestFirst -> { val created = repo.createdAt(strictIds); strictIds.sortedByDescending { created[it] ?: 0L } }
            else -> byScore.filter { it in strictIds } + byScore.filter { it !in strictIds }.take(1)
        }
        val marks = stems.flatMap { SearchText.expand(it) } + q.appHints
        return ordered.take(limit).mapNotNull { id ->
            val item = repo.get(id) ?: return@mapNotNull null
            val a = acc.getValue(id)
            val chunks = repo.chunks(id)
            val chunk = a.chunk?.let { cid -> chunks.firstOrNull { it.id == cid } } ?: chunks.firstOrNull { it.kind != ChunkKind.META } ?: chunks.firstOrNull()
            Hit(item, chunk, a.score, a.via, snippet(chunk?.text.orEmpty(), marks), exact = stems.isEmpty() && q.appHints.isEmpty() || id in strictIds)
        }
    }

    private fun keywordHitsIn(ftsQuery: String, sources: Set<Source>, from: Long?, until: Long?, k: Int): List<Ranked> =
        matchIn("chunks_fts", "bm25(chunks_fts, 1.0, 0.6)", ftsQuery, sources, from, until, k)

    private fun trigramHitsIn(query: String, sources: Set<Source>, from: Long?, until: Long?, k: Int): List<Ranked> =
        matchIn("chunks_tri", "bm25(chunks_tri)", query, sources, from, until, k)

    private fun matchIn(table: String, order: String, ftsQuery: String, sources: Set<Source>, from: Long?, until: Long?, k: Int): List<Ranked> = db.read { c ->
        val placeholders = sources.joinToString(",") { "?" }
        val args = mutableListOf<Any>(ftsQuery)
        args.addAll(sources.map { it.id })
        val dateSql = buildString {
            if (from != null) { append(" AND i.created_at >= ?"); args += from }
            if (until != null) { append(" AND i.created_at < ?"); args += until }
        }
        args += k
        c.queryList(
            """SELECT f.rowid, ch.item_id FROM $table f
               JOIN chunks ch ON ch.id = f.rowid JOIN items i ON i.id = ch.item_id
               WHERE $table MATCH ? AND i.source IN ($placeholders)$dateSql
               ORDER BY $order LIMIT ?""",
            *args.toTypedArray(),
        ) { it.getLong(1) to it.getLong(0) }
    }.mapIndexed { i, (itemId, chunkId) -> Ranked(itemId, chunkId, i + 1) }

    private fun textVectorHits(q: FloatArray, sources: Set<Source>, k: Int, maxDistance: Double): List<Ranked> {
        val all = sources.size == Source.entries.size
        val raw: List<Triple<Long, Long, Double>> = if (db.vectorsEnabled) {
            db.read { c ->
                val sql = """SELECT v.rowid, c.item_id, v.distance FROM vec_chunks v JOIN chunks c ON c.id = v.rowid
                             WHERE v.embedding MATCH ? AND k = ?""" + if (all) "" else " AND v.source = ?"
                if (all) c.queryList(sql, q.toBlob(), k) { Triple(it.getLong(0), it.getLong(1), it.getDouble(2)) }
                else sources.flatMap { s -> c.queryList(sql, q.toBlob(), k, s.id) { Triple(it.getLong(0), it.getLong(1), it.getDouble(2)) } }
            }
        } else {
            db.read { c ->
                val placeholders = sources.joinToString(",") { "?" }
                c.queryList(
                    "SELECT c.id, c.item_id, c.vec_blob FROM chunks c JOIN items i ON i.id=c.item_id WHERE c.vec_blob IS NOT NULL AND i.source IN ($placeholders)",
                    *sources.map { it.id }.toTypedArray(),
                ) { Triple(it.getLong(0), it.getLong(1), cosineDistance(q, it.getBlob(2).toFloatArray())) }
            }
        }
        return raw.filter { it.third <= maxDistance }.sortedBy { it.third }.take(k)
            .mapIndexed { i, t -> Ranked(t.second, t.first, i + 1) }
    }

    private fun imageVectorHits(q: FloatArray, sources: Set<Source>, k: Int, maxDistance: Double): List<Ranked> {
        val raw: List<Pair<Long, Double>> = if (db.vectorsEnabled) {
            db.read { c ->
                sources.flatMap { s ->
                    c.queryList("SELECT rowid, distance FROM vec_images WHERE embedding MATCH ? AND k = ? AND source = ?", q.toBlob(), k, s.id) {
                        it.getLong(0) to it.getDouble(1)
                    }
                }
            }
        } else {
            db.read { c ->
                val placeholders = sources.joinToString(",") { "?" }
                c.queryList(
                    "SELECT id, image_vec_blob FROM items WHERE image_vec_blob IS NOT NULL AND source IN ($placeholders)",
                    *sources.map { it.id }.toTypedArray(),
                ) { it.getLong(0) to cosineDistance(q, it.getBlob(1).toFloatArray()) }
            }
        }
        return raw.filter { it.second <= maxDistance }.sortedBy { it.second }.take(k)
            .mapIndexed { i, p -> Ranked(p.first, null, i + 1) }
    }

    private fun keywordHits(ftsQuery: String, sources: Set<Source>, k: Int): List<Ranked> = db.read { c ->
        val placeholders = sources.joinToString(",") { "?" }
        c.queryList(
            """SELECT f.rowid, ch.item_id FROM chunks_fts f
               JOIN chunks ch ON ch.id = f.rowid JOIN items i ON i.id = ch.item_id
               WHERE chunks_fts MATCH ? AND i.source IN ($placeholders)
               ORDER BY bm25(chunks_fts, 1.0, 0.6) LIMIT ?""",
            ftsQuery, *sources.map { it.id }.toTypedArray(), k,
        ) { it.getLong(1) to it.getLong(0) }
    }.mapIndexed { i, (itemId, chunkId) -> Ranked(itemId, chunkId, i + 1) }

    companion object {
        const val RRF_K = 60.0
        /** Vetores muito distantes não contam (similaridade de cosseno < 0,15). */
        const val MAX_COSINE_DISTANCE = 0.85
        /** Pedidos interpretados: trechos de texto só contam se forem de fato parecidos (similaridade ≥ 0,35). */
        const val FIND_MAX_TEXT_DISTANCE = 0.65

        private val STOPWORDS = setOf(
            "a", "o", "as", "os", "de", "da", "do", "das", "dos", "e", "é", "em", "no", "na", "nos", "nas", "um", "uma",
            "uns", "umas", "para", "pra", "por", "com", "sem", "que", "qual", "quais", "se", "me", "meu", "minha", "meus",
            "minhas", "eu", "você", "voce", "ele", "ela", "isso", "isto", "esse", "essa", "este", "esta", "onde", "quando",
            "como", "foi", "ser", "ter", "tem", "tinha", "sobre", "ao", "aos", "à", "às", "mais", "mas", "ou", "já",
            "the", "of", "and", "to", "in", "is", "for", "on", "my", "what", "where", "show", "mostre", "mostra", "ache",
            "acha", "encontre", "procure", "busque", "foto", "fotos", "print", "prints",
        )

        fun queryTerms(query: String): List<String> =
            Regex("[\\p{L}\\p{N}]+").findAll(query.lowercase()).map { it.value }
                .filter { it.length > 1 && it !in STOPWORDS }.distinct().toList()

        /** Monta a consulta FTS5 com termos entre aspas (sem operadores vindos do usuário). */
        fun buildFtsQuery(query: String): String? {
            val terms = queryTerms(query).take(12)
            if (terms.isEmpty()) return null
            return terms.joinToString(" OR ") { "\"" + it.replace("\"", "") + "\"*" }
        }

        /** Termo entre aspas, por prefixo; números só inteiros ("50" não acha "500"). */
        private fun ftsTerm(t: String): String = "\"" + t.replace("\"", "") + "\"" + if (t.all { it.isDigit() }) "" else "*"

        private fun group(stem: String): String {
            val forms = SearchText.expand(stem)
            return if (forms.size == 1) ftsTerm(stem) else forms.joinToString(" OR ", "(", ")") { ftsTerm(it) }
        }

        /** Todos os termos (por radical, cada um com seus equivalentes) e, se houver, pelo menos uma pista do app. */
        fun buildStrictFts(stems: List<String>, appHints: List<String>): String? {
            val parts = stems.map { group(it) }.toMutableList()
            if (appHints.isNotEmpty()) parts += appHints.joinToString(" OR ", "(", ")") { ftsTerm(it) }
            return parts.takeIf { it.isNotEmpty() }?.joinToString(" AND ")
        }

        fun buildAnyFts(terms: List<String>): String? = terms.filter { it.isNotBlank() }.flatMap { SearchText.expand(it) }.distinct()
            .takeIf { it.isNotEmpty() }?.joinToString(" OR ") { ftsTerm(it) }

        /**
         * Consulta no índice de trigramas: cada termo (com equivalentes) como pedaço de texto. Termos com
         * menos de 3 letras não entram (trigramas não os acham); sem nenhum termo útil, null.
         */
        fun buildTrigram(stems: List<String>, appHints: List<String>): String? {
            fun q(t: String) = "\"" + t.replace("\"", "") + "\""
            val parts = stems.filter { it.length >= 3 }.map { st ->
                val forms = SearchText.expand(st).filter { it.length >= 3 }
                if (forms.size == 1) q(forms[0]) else forms.joinToString(" OR ", "(", ")") { q(it) }
            }.toMutableList()
            if (parts.isEmpty()) return null
            val hints = appHints.filter { it.length >= 3 }
            if (hints.isNotEmpty()) parts += hints.joinToString(" OR ", "(", ")") { q(it) }
            return parts.joinToString(" AND ")
        }

        fun cosineDistance(a: FloatArray, b: FloatArray): Double {
            if (a.size != b.size) return 2.0
            var dot = 0.0; var na = 0.0; var nb = 0.0
            for (i in a.indices) {
                dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i]
            }
            if (na == 0.0 || nb == 0.0) return 2.0
            return 1.0 - dot / (sqrt(na) * sqrt(nb))
        }

        /** Trecho de até ~240 caracteres em torno do primeiro termo encontrado. */
        fun snippet(text: String, terms: List<String>, size: Int = 240): String {
            val clean = text.replace(Regex("\\s+"), " ").trim()
            if (clean.length <= size) return clean
            val lower = foldAccents(clean.lowercase())
            val pos = terms.map { lower.indexOf(foldAccents(it)) }.filter { it >= 0 }.minOrNull() ?: 0
            val start = (pos - size / 3).coerceIn(0, clean.length - size)
            val prefix = if (start > 0) "…" else ""
            val suffix = if (start + size < clean.length) "…" else ""
            return prefix + clean.substring(start, start + size).trim() + suffix
        }

        fun foldAccents(s: String): String =
            java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
    }
}
