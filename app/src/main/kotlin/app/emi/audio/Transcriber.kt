package app.emi.audio

import android.content.Context
import android.net.Uri
import app.emi.data.Settings
import app.emi.models.ModelCatalog
import app.emi.models.ModelKind
import app.emi.models.ModelManager
import app.emi.models.ModelSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Transcrição de áudio no aparelho com whisper.cpp. */
class Transcriber(private val context: Context, private val models: ModelManager, private val settings: Settings) {
    data class Segment(val startMs: Long, val endMs: Long, val text: String)
    data class Result(val language: String, val segments: List<Segment>, val durationMs: Long, val truncated: Boolean)

    private val mutex = Mutex()
    private var handle = 0L
    private var loadedId: String? = null

    suspend fun selectedSpec(): ModelSpec? {
        val chosen = ModelCatalog.byId(settings.current().whisperModel)?.takeIf { models.isReady(it) }
        return chosen ?: ModelCatalog.of(ModelKind.WHISPER).firstOrNull { models.isReady(it) }
    }

    suspend fun available() = selectedSpec() != null

    private suspend fun ensure(): Long {
        val spec = selectedSpec() ?: error("Modelo Whisper não baixado.")
        if (handle != 0L && loadedId == spec.id) return handle
        if (handle != 0L) WhisperNative.nativeFree(handle)
        handle = WhisperNative.nativeInit(models.fileFor(spec).absolutePath)
        check(handle != 0L) { "Falha ao carregar ${spec.name}" }
        loadedId = spec.id
        return handle
    }

    suspend fun transcribe(uri: Uri, maxMs: Long = MAX_MS, shouldStop: () -> Boolean = { false }, onProgress: (Long) -> Unit = {}): Result =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val h = ensure()
                val lang = settings.current().transcribeLanguage.ifBlank { "auto" }
                val threads = java.lang.Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
                val segments = mutableListOf<Segment>()
                var detected = lang
                var offsetMs = 0L
                val window = FloatArrayAccumulator(WINDOW_SAMPLES)
                fun flush(samples: FloatArray) {
                    if (samples.isEmpty()) return
                    if (shouldStop()) throw InterruptedException("cancelado")
                    val out = WhisperNative.nativeTranscribe(h, samples, lang, threads)
                    if (out.isNotEmpty()) {
                        if (out[0].isNotBlank()) detected = out[0]
                        for (line in out.drop(1)) {
                            val parts = line.split('\t', limit = 3)
                            if (parts.size < 3) continue
                            val text = parts[2].trim()
                            if (text.isEmpty() || text.startsWith("[") && text.endsWith("]")) continue
                            segments += Segment(offsetMs + parts[0].toLong(), offsetMs + parts[1].toLong(), text)
                        }
                    }
                    offsetMs += samples.size * 1000L / 16_000
                    onProgress(offsetMs)
                }
                val info = AudioDecoder.decode(context, uri, maxMs, shouldStop) { block ->
                    window.add(block)?.let { flush(it) }
                }
                flush(window.drain())
                Result(detected, segments, info.durationMs, info.truncated)
            }
        }

    /** Fala curta já gravada (16 kHz, mono): usado pelo modo de voz quando não há reconhecimento do Android. */
    suspend fun transcribePcm(samples: FloatArray): String = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (samples.isEmpty()) return@withContext ""
            val h = ensure()
            val lang = settings.current().transcribeLanguage.ifBlank { "pt" }
            val threads = java.lang.Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
            val out = WhisperNative.nativeTranscribe(h, samples, lang, threads)
            out.drop(1).mapNotNull { line -> line.split('\t', limit = 3).getOrNull(2)?.trim() }
                .filter { it.isNotEmpty() && !(it.startsWith("[") && it.endsWith("]")) && !(it.startsWith("(") && it.endsWith(")")) }
                .joinToString(" ").trim()
        }
    }

    fun cancel() { if (handle != 0L) WhisperNative.nativeCancel(handle) }

    fun release() {
        if (handle != 0L) WhisperNative.nativeFree(handle)
        handle = 0L
        loadedId = null
    }

    /** Junta blocos até formar uma janela (5 min) para o whisper. */
    private class FloatArrayAccumulator(private val cap: Int) {
        private var buf = FloatArray(cap)
        private var n = 0
        fun add(a: FloatArray): FloatArray? {
            var out: FloatArray? = null
            var src = 0
            while (src < a.size) {
                val take = minOf(cap - n, a.size - src)
                System.arraycopy(a, src, buf, n, take)
                n += take; src += take
                if (n == cap) { out = buf.copyOf(); n = 0 }
            }
            return out
        }
        fun drain(): FloatArray = buf.copyOf(n).also { n = 0 }
    }

    companion object {
        const val MAX_MS = 3L * 60 * 60 * 1000
        private const val WINDOW_SAMPLES = 16_000 * 300
    }
}
