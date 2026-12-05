package app.emi.core.index

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import app.emi.core.db.Db
import app.emi.core.db.exec
import app.emi.core.db.lastInsertId
import app.emi.core.db.longOrNull
import app.emi.core.db.longValue
import app.emi.core.db.queryList
import app.emi.core.db.queryOne
import app.emi.core.db.textOrNull
import app.emi.core.db.toBlob
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

class IndexRepository(private val db: Db, private val clock: () -> Long = System::currentTimeMillis) {

    data class UpsertResult(val id: Long, val needsIndexing: Boolean)

    /** Registra/atualiza um item encontrado. Se não mudou desde a última indexação, nada a fazer. */
    fun upsertDiscovered(d: Discovered): UpsertResult = db.transaction { c -> upsertIn(c, d) }

    /** Varredura em lote: uma transação só para milhares de fotos. */
    fun upsertAll(list: List<Discovered>): List<UpsertResult> = db.transaction { c -> list.map { upsertIn(c, it) } }

    private fun upsertIn(c: SQLiteConnection, d: Discovered): UpsertResult {
        val existing = c.queryOne("SELECT id, modified_at, size_bytes, status FROM items WHERE uri=?", d.uri) {
            Triple(it.getLong(0), it.getLong(1) to it.getLong(2), it.getText(3))
        }
        if (existing == null) {
            c.exec(
                "INSERT INTO items(source, uri, title, mime, size_bytes, created_at, modified_at, status, meta) VALUES(?,?,?,?,?,?,?,?,?)",
                d.source.id, d.uri, d.title, d.mime, d.sizeBytes, d.createdAt, d.modifiedAt, ItemStatus.PENDING.id, encodeMeta(d.meta),
            )
            return UpsertResult(c.lastInsertId(), true)
        } else {
            val (id, prev, status) = existing
            val changed = prev.first != d.modifiedAt || prev.second != d.sizeBytes
            if (changed) {
                deleteChunks(c, id)
                c.exec(
                    "UPDATE items SET source=?, title=?, mime=?, size_bytes=?, created_at=?, modified_at=?, status=?, error=NULL, meta=?, has_image_vec=0, image_vec_blob=NULL WHERE id=?",
                    d.source.id, d.title, d.mime, d.sizeBytes, d.createdAt, d.modifiedAt, ItemStatus.PENDING.id, encodeMeta(d.meta), id,
                )
                if (db.vectorsEnabled) c.exec("DELETE FROM vec_images WHERE rowid=?", id)
            }
            return UpsertResult(id, changed || status == ItemStatus.PENDING.id)
        }
    }

    /** Apaga do índice itens que não existem mais no aparelho. Retorna quantos saíram. */
    fun removeMissing(source: Source, presentUris: Set<String>): Int = db.transaction { c ->
        val ids = c.queryList("SELECT id, uri FROM items WHERE source=?", source.id) { it.getLong(0) to it.getText(1) }
            .filter { it.second !in presentUris }.map { it.first }
        ids.forEach { deleteItem(c, it) }
        ids.size
    }

    fun deleteItem(id: Long) = db.transaction { c -> deleteItem(c, id) }

    fun deleteByUri(uri: String) = db.transaction { c ->
        c.queryOne("SELECT id FROM items WHERE uri=?", uri) { it.getLong(0) }?.let { deleteItem(c, it) }
    }

    private fun deleteItem(c: SQLiteConnection, id: Long) {
        deleteChunks(c, id)
        if (db.vectorsEnabled) c.exec("DELETE FROM vec_images WHERE rowid=?", id)
        c.exec("DELETE FROM items WHERE id=?", id)
    }

    private fun deleteChunks(c: SQLiteConnection, itemId: Long) {
        val ids = c.queryList("SELECT id FROM chunks WHERE item_id=?", itemId) { it.getLong(0) }
        for (cid in ids) {
            c.exec("DELETE FROM chunks_fts WHERE rowid=?", cid)
            c.exec("DELETE FROM chunks_tri WHERE rowid=?", cid)
            if (db.vectorsEnabled) c.exec("DELETE FROM vec_chunks WHERE rowid=?", cid)
        }
        c.exec("DELETE FROM chunks WHERE item_id=?", itemId)
    }

    /** Substitui o texto de um item (OCR, transcrição, conteúdo do documento). */
    fun replaceChunks(itemId: Long, chunks: List<NewChunk>, title: String? = null) = db.transaction { c ->
        deleteChunks(c, itemId)
        if (title != null) c.exec("UPDATE items SET title=? WHERE id=?", title, itemId)
        val itemTitle = c.queryOne("SELECT title FROM items WHERE id=?", itemId) { it.getText(0) }.orEmpty()
        chunks.forEachIndexed { i, ch ->
            c.exec(
                "INSERT INTO chunks(item_id, ord, kind, text, page, start_ms, end_ms) VALUES(?,?,?,?,?,?,?)",
                itemId, i, ch.kind.id, ch.text, ch.page, ch.startMs, ch.endMs,
            )
            val cid = c.lastInsertId()
            c.exec("INSERT INTO chunks_fts(rowid, text, title) VALUES(?,?,?)", cid, SearchText.forIndex(ch.text), itemTitle)
            c.exec("INSERT INTO chunks_tri(rowid, text) VALUES(?,?)", cid, SearchText.forTrigram(ch.text))
        }
    }

    fun appendMeta(itemId: Long, extra: Map<String, String>) = db.write { c ->
        val cur = c.queryOne("SELECT meta FROM items WHERE id=?", itemId) { decodeMeta(it.getText(0)) } ?: emptyMap()
        c.exec("UPDATE items SET meta=? WHERE id=?", encodeMeta(cur + extra), itemId)
    }

    fun markIndexed(itemId: Long) = db.write { c ->
        c.exec("UPDATE items SET status=?, error=NULL, indexed_at=? WHERE id=?", ItemStatus.INDEXED.id, clock(), itemId)
    }

    fun markFailed(itemId: Long, error: String) = db.write { c ->
        c.exec("UPDATE items SET status=?, error=?, indexed_at=? WHERE id=?", ItemStatus.FAILED.id, error.take(500), clock(), itemId)
    }

    fun markSkipped(itemId: Long, reason: String) = db.write { c ->
        c.exec("UPDATE items SET status=?, error=?, indexed_at=? WHERE id=?", ItemStatus.SKIPPED.id, reason.take(500), clock(), itemId)
    }

    /** Volta itens com falha para a fila (ex.: depois de baixar o modelo que faltava). */
    fun retryFailed(source: Source? = null): Int = db.write { c ->
        if (source == null) c.exec("UPDATE items SET status='pending', error=NULL WHERE status IN ('failed','skipped')")
        else c.exec("UPDATE items SET status='pending', error=NULL WHERE status IN ('failed','skipped') AND source=?", source.id)
        c.longValue("SELECT changes()").toInt()
    }

    fun pending(sources: Collection<Source>, limit: Int): List<Item> = db.read { c ->
        if (sources.isEmpty()) return@read emptyList()
        val placeholders = sources.joinToString(",") { "?" }
        c.queryList(
            "SELECT $ITEM_COLS FROM items WHERE status='pending' AND source IN ($placeholders) ORDER BY created_at DESC LIMIT ?",
            *sources.map { it.id }.toTypedArray(), limit,
        ) { readItem(it) }
    }

    fun pendingCount(sources: Collection<Source>): Int = db.read { c ->
        if (sources.isEmpty()) return@read 0
        val placeholders = sources.joinToString(",") { "?" }
        c.longValue("SELECT COUNT(*) FROM items WHERE status='pending' AND source IN ($placeholders)", *sources.map { it.id }.toTypedArray()).toInt()
    }

    data class ChunkToEmbed(val chunkId: Long, val itemId: Long, val source: Source, val title: String, val text: String)

    fun chunksNeedingEmbedding(limit: Int): List<ChunkToEmbed> = db.read { c ->
        c.queryList(
            """SELECT c.id, c.item_id, i.source, i.title, c.text FROM chunks c JOIN items i ON i.id=c.item_id
               WHERE c.embedded=0 ORDER BY c.id LIMIT ?""",
            limit,
        ) { ChunkToEmbed(it.getLong(0), it.getLong(1), Source.of(it.getText(2)), it.getText(3), it.getText(4)) }
    }

    fun countChunksNeedingEmbedding(): Int = db.read { c -> c.longValue("SELECT COUNT(*) FROM chunks WHERE embedded=0").toInt() }

    fun setChunkEmbeddings(entries: List<Pair<ChunkToEmbed, FloatArray>>) = db.transaction { c ->
        for ((chunk, vec) in entries) {
            require(vec.size == db.embeddingDim) { "dimensão ${vec.size} != ${db.embeddingDim}" }
            if (db.vectorsEnabled) {
                c.exec("DELETE FROM vec_chunks WHERE rowid=?", chunk.chunkId)
                c.exec("INSERT INTO vec_chunks(rowid, embedding, source) VALUES(?,?,?)", chunk.chunkId, vec.toBlob(), chunk.source.id)
                c.exec("UPDATE chunks SET embedded=1 WHERE id=?", chunk.chunkId)
            } else {
                c.exec("UPDATE chunks SET embedded=1, vec_blob=? WHERE id=?", vec.toBlob(), chunk.chunkId)
            }
        }
    }

    fun setImageEmbedding(itemId: Long, source: Source, vec: FloatArray) = db.transaction { c ->
        require(vec.size == db.embeddingDim) { "dimensão ${vec.size} != ${db.embeddingDim}" }
        if (db.vectorsEnabled) {
            c.exec("DELETE FROM vec_images WHERE rowid=?", itemId)
            c.exec("INSERT INTO vec_images(rowid, embedding, source) VALUES(?,?,?)", itemId, vec.toBlob(), source.id)
            c.exec("UPDATE items SET has_image_vec=1 WHERE id=?", itemId)
        } else {
            c.exec("UPDATE items SET has_image_vec=1, image_vec_blob=? WHERE id=?", vec.toBlob(), itemId)
        }
    }

    /** Imagens indexadas sem vetor de imagem (ex.: o modelo foi baixado depois). */
    fun imagesNeedingEmbedding(limit: Int): List<Item> = db.read { c ->
        c.queryList(
            "SELECT $ITEM_COLS FROM items WHERE source IN ('photo','screenshot') AND status='indexed' AND has_image_vec=0 ORDER BY created_at DESC LIMIT ?",
            limit,
        ) { readItem(it) }
    }

    fun countImagesNeedingEmbedding(): Int = db.read { c ->
        c.longValue("SELECT COUNT(*) FROM items WHERE source IN ('photo','screenshot') AND status='indexed' AND has_image_vec=0").toInt()
    }

    fun get(id: Long): Item? = db.read { c -> c.queryOne("SELECT $ITEM_COLS FROM items WHERE id=?", id) { readItem(it) } }

    fun getByUri(uri: String): Item? = db.read { c -> c.queryOne("SELECT $ITEM_COLS FROM items WHERE uri=?", uri) { readItem(it) } }

    fun chunks(itemId: Long): List<Chunk> = db.read { c ->
        c.queryList("SELECT id, item_id, ord, kind, text, page, start_ms, end_ms FROM chunks WHERE item_id=? ORDER BY ord", itemId) { readChunk(it) }
    }

    fun recent(sources: Collection<Source>, limit: Int, offset: Int = 0): List<Item> = db.read { c ->
        val placeholders = sources.joinToString(",") { "?" }
        c.queryList(
            "SELECT $ITEM_COLS FROM items WHERE source IN ($placeholders) ORDER BY created_at DESC LIMIT ? OFFSET ?",
            *sources.map { it.id }.toTypedArray(), limit, offset,
        ) { readItem(it) }
    }

    /** Itens das fontes no período [from, until), mais recentes primeiro. */
    fun recentBetween(sources: Collection<Source>, from: Long?, until: Long?, limit: Int): List<Item> = db.read { c ->
        if (sources.isEmpty()) return@read emptyList()
        val args = mutableListOf<Any>()
        args.addAll(sources.map { it.id })
        val dateSql = buildString {
            if (from != null) { append(" AND created_at >= ?"); args += from }
            if (until != null) { append(" AND created_at < ?"); args += until }
        }
        args += limit
        c.queryList(
            "SELECT $ITEM_COLS FROM items WHERE source IN (${sources.joinToString(",") { "?" }})$dateSql ORDER BY created_at DESC LIMIT ?",
            *args.toTypedArray(),
        ) { readItem(it) }
    }

    /** Data de criação de cada item (para filtrar e ordenar resultados). */
    fun createdAt(ids: Collection<Long>): Map<Long, Long> {
        if (ids.isEmpty()) return emptyMap()
        return db.read { c ->
            ids.chunked(400).flatMap { part ->
                c.queryList("SELECT id, created_at FROM items WHERE id IN (${part.joinToString(",") { "?" }})", *part.toTypedArray()) { it.getLong(0) to it.getLong(1) }
            }.toMap()
        }
    }

    fun stats(): List<SourceStats> = db.read { c ->
        val rows = c.queryList("SELECT source, status, COUNT(*) FROM items GROUP BY source, status") {
            Triple(Source.of(it.getText(0)), ItemStatus.of(it.getText(1)), it.getLong(2).toInt())
        }
        Source.entries.map { s ->
            val r = rows.filter { it.first == s }
            SourceStats(
                s,
                total = r.sumOf { it.third },
                indexed = r.filter { it.second == ItemStatus.INDEXED }.sumOf { it.third },
                pending = r.filter { it.second == ItemStatus.PENDING }.sumOf { it.third },
                failed = r.filter { it.second == ItemStatus.FAILED || it.second == ItemStatus.SKIPPED }.sumOf { it.third },
            )
        }
    }

    fun failures(limit: Int = 50): List<Item> = db.read { c ->
        c.queryList("SELECT $ITEM_COLS FROM items WHERE status IN ('failed','skipped') ORDER BY indexed_at DESC LIMIT ?", limit) { readItem(it) }
    }

    /** Esquece todos os vetores (o modelo de embedding mudou): o texto e o FTS continuam, os vetores são refeitos. */
    fun resetEmbeddings() = db.transaction { c ->
        if (db.vectorsEnabled) {
            c.exec("DELETE FROM vec_chunks")
            c.exec("DELETE FROM vec_images")
        }
        c.exec("UPDATE chunks SET embedded=0, vec_blob=NULL")
        c.exec("UPDATE items SET has_image_vec=0, image_vec_blob=NULL")
    }

    /** Conta itens por estado, para a tela de sistema. */
    fun totals(): Map<ItemStatus, Int> = db.read { c ->
        c.queryList("SELECT status, COUNT(*) FROM items GROUP BY status") { ItemStatus.of(it.getText(0)) to it.getLong(1).toInt() }.toMap()
    }

    /** Apaga todo o índice de uma fonte (quando o usuário desliga a fonte). */
    fun clearSource(source: Source) = db.transaction { c ->
        c.queryList("SELECT id FROM items WHERE source=?", source.id) { it.getLong(0) }.forEach { deleteItem(c, it) }
    }

    companion object {
        internal const val ITEM_COLS =
            "id, source, uri, title, mime, size_bytes, created_at, modified_at, indexed_at, status, error, meta, has_image_vec"

        internal fun readItem(st: SQLiteStatement) = Item(
            id = st.getLong(0),
            source = Source.of(st.getText(1)),
            uri = st.getText(2),
            title = st.getText(3),
            mime = st.textOrNull(4),
            sizeBytes = st.getLong(5),
            createdAt = st.getLong(6),
            modifiedAt = st.getLong(7),
            indexedAt = st.getLong(8),
            status = ItemStatus.of(st.getText(9)),
            error = st.textOrNull(10),
            meta = decodeMeta(st.getText(11)),
            hasImageVector = st.getLong(12) == 1L,
        )

        internal fun readChunk(st: SQLiteStatement) = Chunk(
            id = st.getLong(0), itemId = st.getLong(1), ord = st.getLong(2).toInt(), kind = ChunkKind.of(st.getText(3)),
            text = st.getText(4), page = st.longOrNull(5)?.toInt(), startMs = st.longOrNull(6), endMs = st.longOrNull(7),
        )

        fun encodeMeta(m: Map<String, String>): String = JsonObject(m.mapValues { JsonPrimitive(it.value) }).toString()

        fun decodeMeta(s: String): Map<String, String> = runCatching {
            Json.parseToJsonElement(s).let { it as JsonObject }.mapValues { it.value.jsonPrimitive.content }
        }.getOrDefault(emptyMap())
    }
}
