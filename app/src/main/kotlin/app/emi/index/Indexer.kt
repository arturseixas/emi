package app.emi.index

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import app.emi.AppGraph
import app.emi.core.db.Note
import app.emi.core.index.ChunkKind
import app.emi.core.index.Discovered
import app.emi.core.index.EmbedInput
import app.emi.core.index.EmbedTask
import app.emi.core.index.Item
import app.emi.core.index.NewChunk
import app.emi.core.index.Source
import app.emi.core.text.Chunker
import app.emi.core.audio.formatTimestamp
import app.emi.core.whatsapp.WaMessage
import app.emi.data.IndexSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class IndexProgress(
    val running: Boolean = false,
    val phase: String = "",
    val done: Int = 0,
    val total: Int = 0,
    val current: String? = null,
    val lastRun: Long = 0,
    val lastMessage: String? = null,
)

/**
 * Orquestra a indexação: varredura leve (metadados) a qualquer hora; leitura de conteúdo
 * (OCR, PDF, transcrição) e vetores só quando o worker roda com o carregador ligado.
 */
class Indexer(private val context: Context, private val g: AppGraph) {
    private val mutex = Mutex()
    private val _progress = MutableStateFlow(IndexProgress())
    val progress: StateFlow<IndexProgress> = _progress
    val ocr by lazy { OcrService() }
    private val pdf by lazy { PdfExtractor(context, ocr) }
    private val dateFmt = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.forLanguageTag("pt-BR"))

    fun hasImagePermission(): Boolean =
        granted(Manifest.permission.READ_MEDIA_IMAGES) ||
            (android.os.Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))

    fun hasAudioPermission(): Boolean = granted(Manifest.permission.READ_MEDIA_AUDIO)

    private fun granted(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    /** Varredura leve: atualiza a lista de itens. Retorna quantos precisam de indexação. */
    suspend fun scan(): Int = mutex.withLock {
        val s = g.settings.current()
        _progress.value = _progress.value.copy(running = true, phase = "Procurando arquivos", done = 0, total = 0, current = null)
        var pending = 0
        try {
            pending += scanImages(s)
            // Áudio e documentos podem vir de várias origens (MediaStore, pastas, compartilhados): sincroniza por origem.
            val audioMedia = if (hasAudioPermission() && IndexSource.AUDIO in s.sources) MediaScanner.audio(context) else emptyList()
            val fromFolders = if (IndexSource.FOLDERS in s.sources) g.folders.all().flatMap { f ->
                runCatching { FolderScanner.scan(context, Uri.parse(f.uri)) }.onFailure { Log.w(TAG, "pasta ${f.label}: ${it.message}") }.getOrDefault(emptyList())
            } else emptyList()
            for (src in listOf(Source.AUDIO, Source.PDF, Source.DOCUMENT)) {
                pending += sync(src, (audioMedia + fromFolders).filter { it.source == src })
            }
            _progress.value = _progress.value.copy(running = false, phase = "", lastRun = System.currentTimeMillis(), lastMessage = null)
        } catch (t: Throwable) {
            Log.w(TAG, "varredura falhou", t)
            _progress.value = _progress.value.copy(running = false, lastMessage = "Varredura falhou: ${t.message}")
        }
        g.index.pendingCount(Source.entries)
    }

    /** Varredura das imagens (só metadados, leve). */
    private fun scanImages(s: app.emi.data.AppSettings): Int {
        val gen = mediaGeneration() // antes da varredura: o que mudar durante ela conta na próxima
        var pending = 0
        if (hasImagePermission() && (IndexSource.PHOTOS in s.sources || IndexSource.SCREENSHOTS in s.sources)) {
            val all = MediaScanner.images(context)
            pending += sync(Source.PHOTO, if (IndexSource.PHOTOS in s.sources) all.filter { it.source == Source.PHOTO } else emptyList())
            pending += sync(Source.SCREENSHOT, if (IndexSource.SCREENSHOTS in s.sources) all.filter { it.source == Source.SCREENSHOT } else emptyList())
        } else {
            if (IndexSource.PHOTOS !in s.sources) sync(Source.PHOTO, emptyList())
            if (IndexSource.SCREENSHOTS !in s.sources) sync(Source.SCREENSHOT, emptyList())
        }
        lastImageScan = System.currentTimeMillis()
        lastGeneration = gen
        return pending
    }

    @Volatile private var lastImageScan = 0L
    @Volatile private var lastGeneration: Long? = null

    /** Contador de mudanças da galeria (MediaStore): muda quando entra, sai ou muda qualquer mídia. */
    private fun mediaGeneration(): Long? = runCatching {
        MediaStore.getExternalVolumeNames(context).sumOf { MediaStore.getGeneration(context, it) }
    }.getOrNull()

    /**
     * Precisa varrer as imagens de novo? Sim se a galeria mudou desde a última varredura (um print
     * tirado agora já entra na busca seguinte). Sem o contador, a cada minuto.
     */
    private fun imagesStale(): Boolean {
        if (lastImageScan == 0L) return true
        val gen = mediaGeneration()
        return if (gen != null && lastGeneration != null) gen != lastGeneration else System.currentTimeMillis() - lastImageScan > 60_000
    }

    /** Força a próxima busca a varrer as imagens de novo (ex.: fonte acabou de ser ligada). */
    fun invalidateImageScan() { lastImageScan = 0L }

    data class Freshness(val readNow: Int, val pending: Int, val sourcesOff: List<String>, val noPermission: Boolean, val busyIndexing: Boolean)

    /**
     * Antes de responder uma busca: atualiza a lista de imagens (só metadados) e lê na hora (OCR)
     * as imagens mais recentes ainda não lidas das fontes pedidas, no máximo [maxRead] e por poucos
     * segundos. Assim um print novo já responde; a leitura completa continua só com o carregador.
     */
    suspend fun freshen(sources: Set<Source>, maxRead: Int = 12, budgetMs: Long = 9_000, background: Boolean = false): Freshness {
        val s = g.settings.current()
        val wantImages = sources.filter { it.isImage }
        val off = buildList {
            if (Source.SCREENSHOT in sources && IndexSource.SCREENSHOTS !in s.sources) add("Prints")
            if (Source.PHOTO in sources && IndexSource.PHOTOS !in s.sources) add("Fotos")
            if (Source.AUDIO in sources && IndexSource.AUDIO !in s.sources) add("Gravações de áudio")
            if ((Source.PDF in sources || Source.DOCUMENT in sources) && IndexSource.FOLDERS !in s.sources) add("Pastas escolhidas")
        }
        val noPermission = wantImages.isNotEmpty() && !hasImagePermission()
        var read = 0
        var busy = false
        if (wantImages.isNotEmpty() && !noPermission && (s.quickRead || background)) {
            if (!mutex.tryLock()) busy = true // indexação pesada rodando agora: ela já lê os mais recentes primeiro
            else try {
                if (imagesStale()) runCatching { scanImages(s) }.onFailure { Log.w(TAG, "varredura rápida falhou", it) }
                val t0 = System.currentTimeMillis()
                for (item in g.index.pending(wantImages, maxRead)) {
                    if (System.currentTimeMillis() - t0 > budgetMs) break
                    try {
                        g.index.replaceChunks(item.id, imageChunks(item, Uri.parse(item.uri)))
                        g.index.markIndexed(item.id)
                        read++
                    } catch (e: SecurityException) {
                        g.index.markFailed(item.id, "Sem permissão de leitura: ${e.message}")
                    } catch (t: Throwable) {
                        Log.w(TAG, "leitura rápida falhou: ${item.title}", t)
                        g.index.markFailed(item.id, t.message?.take(300) ?: t.javaClass.simpleName)
                    }
                }
            } finally {
                mutex.unlock()
            }
            if (read > 0) IndexScheduler.heavyNow(context) // vetores desses itens: com o carregador
        }
        return Freshness(read, g.index.pendingCount(sources), off, noPermission, busy)
    }

    private fun isScannedUri(uri: String) = uri.startsWith("content://media/") || uri.contains("/tree/")

    /** Atualiza uma fonte varrida e remove o que sumiu do aparelho (sem tocar em itens compartilhados/criados). */
    private fun sync(source: Source, found: List<Discovered>): Int {
        val res = g.index.upsertAll(found)
        val keep = found.map { it.uri }.toSet()
        g.index.recent(listOf(source), 1_000_000).filter { it.uri !in keep && isScannedUri(it.uri) }.forEach { g.index.deleteItem(it.id) }
        return res.count { it.needsIndexing }
    }

    /** Leitura pesada de conteúdo + vetores. Chamado pelo worker com o carregador ligado. */
    suspend fun processHeavy(shouldStop: () -> Boolean, onProgress: (IndexProgress) -> Unit = {}) = mutex.withLock {
        val whisperReady = g.transcriber.available()
        val sources = Source.entries.filter { it != Source.NOTE && it != Source.WHATSAPP && (it != Source.AUDIO || whisperReady) }
        val total = g.index.pendingCount(sources)
        var done = 0
        fun report(phase: String, current: String?, d: Int, t: Int) {
            val p = IndexProgress(true, phase, d, t, current, _progress.value.lastRun)
            _progress.value = p
            onProgress(p)
        }
        try {
            while (!shouldStop()) {
                val batch = g.index.pending(sources, 20)
                if (batch.isEmpty()) break
                for (item in batch) {
                    if (shouldStop()) break
                    report("Lendo conteúdo", item.title, done, total)
                    processItem(item, shouldStop)
                    done++
                }
            }
            embedAll(shouldStop) { d, t, cur -> report("Gerando vetores", cur, d, t) }
        } finally {
            g.transcriber.release()
            g.embedder.release()
            _progress.value = IndexProgress(false, "", done, total, null, System.currentTimeMillis(), if (shouldStop()) "Pausado (carregador desligado ou sistema pediu)" else null)
        }
    }

    private suspend fun processItem(item: Item, shouldStop: () -> Boolean) {
        val uri = Uri.parse(item.uri)
        try {
            val chunks: List<NewChunk> = when (item.source) {
                Source.PHOTO, Source.SCREENSHOT -> imageChunks(item, uri)
                Source.PDF -> pdf.extract(uri, shouldStop = shouldStop).flatMap { p ->
                    Chunker.split(p.text).map { NewChunk(if (p.viaOcr) ChunkKind.OCR else ChunkKind.TEXT, it, page = p.page) }
                }
                Source.DOCUMENT, Source.FILE -> Chunker.split(DocumentExtractor.extract(context, uri, item.title, item.sizeBytes)).map { NewChunk(ChunkKind.TEXT, it) }
                Source.AUDIO -> audioChunks(item, uri, shouldStop)
                Source.NOTE, Source.WHATSAPP -> { g.index.markIndexed(item.id); return } // indexados na hora em que são salvos
            }
            g.index.replaceChunks(item.id, chunks)
            g.index.markIndexed(item.id)
        } catch (e: InterruptedException) {
            // Interrompido: o item continua pendente para a próxima rodada.
        } catch (e: SkipException) {
            g.index.markSkipped(item.id, e.message ?: "ignorado")
        } catch (e: SecurityException) {
            g.index.markFailed(item.id, "Sem permissão de leitura: ${e.message}")
        } catch (t: Throwable) {
            Log.w(TAG, "falha em ${item.title}", t)
            g.index.markFailed(item.id, t.message?.take(300) ?: t.javaClass.simpleName)
        }
    }

    private suspend fun imageChunks(item: Item, uri: Uri): List<NewChunk> {
        val read = ocr.readImage(context.contentResolver, uri)
        val when_ = dateFmt.format(Date(item.createdAt))
        val folder = item.meta["bucket"].orEmpty()
        val meta = "${item.source.label} de $when_${if (folder.isNotBlank()) " · pasta $folder" else ""} · ${item.title}" +
            (if (read.truncated) " · imagem muito longa: só o começo foi lido" else "")
        return listOf(NewChunk(ChunkKind.META, meta)) + Chunker.split(read.text).map { NewChunk(ChunkKind.OCR, it) }
    }

    private suspend fun audioChunks(item: Item, uri: Uri, shouldStop: () -> Boolean): List<NewChunk> {
        val r = g.transcriber.transcribe(uri, shouldStop = shouldStop)
        g.index.appendMeta(item.id, mapOf("language" to r.language, "durationMs" to r.durationMs.toString(), "truncated" to r.truncated.toString()))
        // Agrupa segmentos em trechos de ~900 caracteres, guardando o tempo inicial e final.
        val out = mutableListOf<NewChunk>()
        val sb = StringBuilder()
        var start = -1L
        var end = 0L
        for (s in r.segments) {
            if (start < 0) start = s.startMs
            sb.append(s.text).append(' ')
            end = s.endMs
            if (sb.length > 900) {
                out += NewChunk(ChunkKind.TRANSCRIPT, sb.toString().trim(), startMs = start, endMs = end)
                sb.setLength(0); start = -1
            }
        }
        if (sb.isNotBlank()) out += NewChunk(ChunkKind.TRANSCRIPT, sb.toString().trim(), startMs = start.coerceAtLeast(0), endMs = end)
        if (out.isEmpty()) out += NewChunk(ChunkKind.META, "Áudio sem fala reconhecida · ${item.title} · ${formatTimestamp(r.durationMs)}")
        return out
    }

    /** Gera vetores para trechos e imagens que ainda não têm. Troca de modelo zera e refaz. */
    private suspend fun embedAll(shouldStop: () -> Boolean, report: (Int, Int, String?) -> Unit) {
        val modelId = g.embedder.currentModelId() ?: return
        val prev = g.kv.get(KV_EMBED_MODEL)
        if (prev != null && prev != modelId) g.index.resetEmbeddings()
        g.kv.put(KV_EMBED_MODEL, modelId)
        val total = g.index.countChunksNeedingEmbedding() + g.index.countImagesNeedingEmbedding()
        var done = 0
        while (!shouldStop()) {
            val batch = g.index.chunksNeedingEmbedding(16)
            if (batch.isEmpty()) break
            report(done, total, batch.first().title)
            val vecs = g.embedder.embedTexts(batch.map { EmbedInput(it.text, it.title) }, EmbedTask.DOCUMENT)
            g.index.setChunkEmbeddings(batch.zip(vecs))
            done += batch.size
        }
        while (!shouldStop()) {
            val imgs = g.index.imagesNeedingEmbedding(8)
            if (imgs.isEmpty()) break
            for (it in imgs) {
                if (shouldStop()) break
                report(done, total, it.title)
                runCatching {
                    val bmp = Images.decode(context.contentResolver, Uri.parse(it.uri), 768)
                    val bytes = try { Images.jpeg(bmp) } finally { bmp.recycle() }
                    g.index.setImageEmbedding(it.id, it.source, g.embedder.embedImage(bytes))
                }.onFailure { e ->
                    Log.w(TAG, "vetor de imagem falhou: ${it.title}", e)
                    g.index.markFailed(it.id, "Vetor da imagem: ${e.message}")
                }
                done++
            }
        }
    }

    // --- Itens de texto do próprio Emi: indexados na hora (leve), vetores depois. ---

    fun indexNote(note: Note) {
        val id = g.index.upsertDiscovered(Discovered(Source.NOTE, note.uri, note.title.ifBlank { "Nota" }, "text/markdown", note.body.length.toLong(), note.createdAt, note.updatedAt)).id
        g.index.replaceChunks(id, Chunker.split("${note.title}\n\n${note.body}").map { NewChunk(ChunkKind.TEXT, it) })
        g.index.markIndexed(id)
    }

    fun removeNote(noteId: Long) = g.index.deleteByUri("emi://note/$noteId")

    fun indexWhatsAppChats(chats: Collection<String>) {
        for (chat in chats) {
            val msgs = g.whatsapp.messages(chat, 2000)
            if (msgs.isEmpty()) { g.index.deleteByUri(waUri(chat)); continue }
            val byDay = msgs.groupBy { SimpleDateFormat("dd/MM/yyyy", Locale.ROOT).format(Date(it.ts)) }
            val chunks = byDay.flatMap { (day, list) ->
                Chunker.split(list.joinToString("\n") { m -> "${timeOf(m)} ${m.sender}: ${m.text}" }).map { NewChunk(ChunkKind.TEXT, "Conversa $chat · $day\n$it") }
            }
            val last = msgs.maxOf { it.ts }
            val id = g.index.upsertDiscovered(Discovered(Source.WHATSAPP, waUri(chat), "WhatsApp · $chat", "text/plain", msgs.size.toLong(), msgs.minOf { it.ts }, last)).id
            g.index.replaceChunks(id, chunks)
            g.index.markIndexed(id)
        }
    }

    private fun timeOf(m: WaMessage) = SimpleDateFormat("HH:mm", Locale.ROOT).format(Date(m.ts))

    /** Arquivo criado/importado pelo Emi: indexa o texto imediatamente. */
    fun indexOwnFile(uri: Uri, name: String, mime: String, source: Source, text: String, size: Long) {
        val now = System.currentTimeMillis()
        val id = g.index.upsertDiscovered(Discovered(source, uri.toString(), name, mime, size, now, now, mapOf("emi" to "1"))).id
        g.index.replaceChunks(id, Chunker.split(text).map { NewChunk(ChunkKind.TEXT, it) })
        g.index.markIndexed(id)
    }

    /** Registra um arquivo compartilhado com o Emi para leitura completa na próxima indexação. */
    fun addPending(d: Discovered) { g.index.upsertDiscovered(d) }

    companion object {
        private const val TAG = "EmiIndexer"
        private const val KV_EMBED_MODEL = "embed_model_id"
        fun waUri(chat: String) = "emi://wa/" + URLEncoder.encode(chat, "UTF-8")
    }
}
