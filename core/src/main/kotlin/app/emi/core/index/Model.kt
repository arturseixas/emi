package app.emi.core.index

/** De onde veio o item indexado. */
enum class Source(val id: String, val label: String) {
    PHOTO("photo", "Foto"),
    SCREENSHOT("screenshot", "Print"),
    PDF("pdf", "PDF"),
    DOCUMENT("doc", "Documento"),
    AUDIO("audio", "Áudio"),
    NOTE("note", "Nota"),
    WHATSAPP("whatsapp", "WhatsApp"),
    FILE("file", "Arquivo do Emi");

    val isImage: Boolean get() = this == PHOTO || this == SCREENSHOT

    companion object {
        fun of(id: String): Source = entries.firstOrNull { it.id == id } ?: DOCUMENT
    }
}

enum class ItemStatus(val id: String) {
    PENDING("pending"), INDEXED("indexed"), FAILED("failed"), SKIPPED("skipped");

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id } ?: PENDING
    }
}

enum class ChunkKind(val id: String) {
    TEXT("text"), OCR("ocr"), TRANSCRIPT("transcript"), LABELS("labels"), META("meta");

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id } ?: TEXT
    }
}

data class Item(
    val id: Long,
    val source: Source,
    val uri: String,
    val title: String,
    val mime: String?,
    val sizeBytes: Long,
    val createdAt: Long,
    val modifiedAt: Long,
    val indexedAt: Long,
    val status: ItemStatus,
    val error: String?,
    val meta: Map<String, String>,
    val hasImageVector: Boolean,
)

data class Chunk(
    val id: Long,
    val itemId: Long,
    val ord: Int,
    val kind: ChunkKind,
    val text: String,
    val page: Int?,
    val startMs: Long?,
    val endMs: Long?,
)

data class NewChunk(
    val kind: ChunkKind,
    val text: String,
    val page: Int? = null,
    val startMs: Long? = null,
    val endMs: Long? = null,
)

/** O que a varredura encontrou no aparelho. */
data class Discovered(
    val source: Source,
    val uri: String,
    val title: String,
    val mime: String?,
    val sizeBytes: Long,
    val createdAt: Long,
    val modifiedAt: Long,
    val meta: Map<String, String> = emptyMap(),
)

data class SourceStats(val source: Source, val total: Int, val indexed: Int, val pending: Int, val failed: Int)

enum class EmbedTask(val prefix: String) {
    DOCUMENT("task: search result | text: "),
    QUERY("task: search query | text: "),
    SIMILARITY("task: sentence similarity | text: "),
}

/** Gera embeddings no aparelho (EmbeddingGemma 2 via LiteRT-LM no app). */
interface Embedder {
    val dimension: Int
    val supportsImages: Boolean
    suspend fun embedTexts(texts: List<String>, task: EmbedTask): List<FloatArray>
    suspend fun embedImage(encodedImage: ByteArray): FloatArray
}
