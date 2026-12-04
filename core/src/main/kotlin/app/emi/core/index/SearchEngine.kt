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
