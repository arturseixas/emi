package app.emi.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import android.util.Log
import app.emi.core.text.SpokenPt
import app.emi.core.voice.NoiseSource
import app.emi.core.voice.OrtSupertonicGraphs
import app.emi.core.voice.SupertonicConfig
import app.emi.core.voice.SupertonicEngine
import app.emi.core.voice.SupertonicText
import app.emi.core.voice.UnicodeIndexer
import app.emi.core.voice.VoiceStyle
import app.emi.models.ModelCatalog
import app.emi.models.ModelManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Voz neural (Supertonic 3) gerada no aparelho. Cada frase vira áudio numa thread própria enquanto
 * a anterior toca (AudioTrack, float a 44,1 kHz), então a fala começa na primeira frase.
 * Os modelos (~400 MB na memória) saem da RAM depois de alguns minutos sem falar.
 */
class NeuralSpeaker(private val models: ModelManager) {
    enum class State { IDLE, LOADING, READY, FAILED }

    private val _state = MutableStateFlow(State.IDLE)
    val state: StateFlow<State> = _state
    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking
    @Volatile var lastError: String? = null
        private set
    /** Tempo de geração ÷ duração da fala na última frase (abaixo de 1 = mais rápido que o tempo real). */
    @Volatile var lastRtf: Float? = null
        private set
    /** Passos de refinamento: 8 (como o original); cai para 5 se o aparelho não acompanhar. */
    @Volatile var steps: Int = 8
        private set

    /** Textos que não puderam ser falados quando a voz falhou (o [VoiceOutput] passa para a voz do Android). */
    var onFailed: ((List<String>) -> Unit)? = null
    private var onIdle: (() -> Unit)? = null

    @Volatile private var voiceId = DEFAULT_VOICE
    @Volatile private var speed = DEFAULT_SPEED

    private val spec get() = ModelCatalog.byId(MODEL_ID)!!
    fun available(): Boolean = models.isReady(spec)

    fun configure(voice: String, speed: Float) {
        voiceId = voice.takeIf { v -> ModelCatalog.NEURAL_VOICES.any { it.first == v } } ?: DEFAULT_VOICE
        this.speed = speed.coerceIn(0.8f, 1.4f)
    }

    private class Item(val gen: Int, val text: String, val voice: String)
    private class Pcm(val gen: Int, val samples: FloatArray, val last: Boolean, val pauseFrames: Int)

    private val gen = AtomicInteger(0)
    private val pending = AtomicInteger(0)
    private val queue = Channel<Item>(Channel.UNLIMITED)
    private val audio = Channel<Pcm>(4)
    private val synthThread = Executors.newSingleThreadExecutor { r -> Thread(r, "emi-voz").apply { priority = Thread.NORM_PRIORITY + 1 } }
    private val synthScope = CoroutineScope(SupervisorJob() + synthThread.asCoroutineDispatcher())
    private val playScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Só a thread de síntese mexe nestes.
    private var engine: SupertonicEngine? = null
    private val styles = HashMap<String, VoiceStyle>()
    private val noise = NoiseSource.random()
    private var unloadJob: Job? = null

    // Só a corrotina de reprodução mexe nestes.
    private var track: AudioTrack? = null
    private var framesWritten = 0L
    @Volatile private var needsFlush = false

    init {
        synthScope.launch { for (item in queue) synth(item) }
        playScope.launch { for (p in audio) play(p) }
    }

    /** Carrega os modelos antes da primeira frase (ex.: quando o modo de voz começa a ouvir). */
    fun prepare() {
        if (!available() || _state.value == State.FAILED) return
        synthScope.launch {
            unloadJob?.cancel()
            runCatching {
                val e = load()
                if (lastRtf == null) e.infer("Ok.", "pt", style(voiceId), 1, speed, noise) // primeira execução é a mais lenta
            }.onFailure { failLoad(it, emptyList()) }
            scheduleUnload()
        }
    }

    fun speak(text: String, voice: String = voiceId): Boolean {
        if (text.isBlank() || !available() || _state.value == State.FAILED) return false
        pending.incrementAndGet()
        _speaking.value = true
        queue.trySend(Item(gen.get(), text, voice))
        return true
    }

    fun setOnIdle(callback: (() -> Unit)?) { onIdle = callback }

    val idle: Boolean get() = pending.get() <= 0

    fun stop() {
        gen.incrementAndGet()
        pending.set(0)
        needsFlush = true
        runCatching { track?.pause(); track?.flush() }
        _speaking.value = false
    }

    /** Depois de uma falha, tenta de novo na próxima fala. */
    fun reset() {
        if (_state.value == State.FAILED) { lastError = null; _state.value = State.IDLE }
    }

    /** Tira os modelos da memória (ex.: modelo apagado). */
    fun release() {
        stop()
        synthScope.launch { unload() }
    }

    // ------------------------------------------------------------------ síntese

    private fun load(): SupertonicEngine {
        engine?.let { return it }
        _state.value = State.LOADING
        val t0 = SystemClock.elapsedRealtime()
        val onnx = File(models.fileFor(spec), "onnx")
        val cfg = SupertonicConfig.parse(File(onnx, "tts.json").readText())
        val indexer = UnicodeIndexer.parse(File(onnx, "unicode_indexer.json").readText())
        val threads = (java.lang.Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
        val e = SupertonicEngine(cfg, indexer, OrtSupertonicGraphs(onnx, threads))
        engine = e
        _state.value = State.READY
        Log.i(TAG, "Supertonic carregado em ${SystemClock.elapsedRealtime() - t0} ms ($threads threads)")
        return e
    }

    private fun style(id: String): VoiceStyle = styles.getOrPut(id) {
        VoiceStyle.parse(File(models.fileFor(spec), "voice_styles/$id.json").readText())
    }

    private fun unload() {
        runCatching { engine?.close() }
        engine = null
        styles.clear()
        if (_state.value == State.READY) _state.value = State.IDLE
        playScope.launch { runCatching { track?.release() }; track = null; framesWritten = 0 }
    }

    private fun scheduleUnload() {
        unloadJob?.cancel()
        unloadJob = synthScope.launch {
            delay(UNLOAD_AFTER_MS)
            if (pending.get() == 0) unload()
        }
    }

    private suspend fun synth(item: Item) {
        if (item.gen != gen.get()) return
        unloadJob?.cancel()
        val e = try { load() } catch (t: Throwable) { failLoad(t, listOf(item.text)); return }
        val sr = e.config.sampleRate
        try {
            val st = style(item.voice)
            val chunks = SupertonicText.chunk(SpokenPt.normalize(item.text))
            for ((i, c) in chunks.withIndex()) {
                val t0 = SystemClock.elapsedRealtime()
                val out = e.infer(c, "pt", st, steps, speed, noise) { item.gen != gen.get() } ?: continue
                if (item.gen != gen.get()) return
                val pcm = out.trimmed(sr)
                adapt(SystemClock.elapsedRealtime() - t0, pcm.size, sr)
                fade(pcm, sr)
                val last = i == chunks.lastIndex
                audio.send(Pcm(item.gen, pcm, last, ((if (last) SENTENCE_PAUSE else CHUNK_PAUSE) * sr).toInt()))
            }
            if (chunks.isEmpty()) audio.send(Pcm(item.gen, FloatArray(0), true, 0))
        } catch (t: Throwable) {
            Log.w(TAG, "frase não gerada", t)
            if (item.gen == gen.get()) audio.send(Pcm(item.gen, FloatArray(0), true, 0)) // segue para a próxima
        } finally {
            scheduleUnload()
        }
    }

    private fun failLoad(t: Throwable, texts: List<String>) {
        Log.w(TAG, "voz neural não carregou", t)
        runCatching { engine?.close() }
        engine = null
        lastError = when {
            t is OutOfMemoryError -> "memória insuficiente agora"
            t is LinkageError -> "o ONNX Runtime não rodou neste aparelho"
            t is java.io.IOException -> "não consegui ler os arquivos da voz"
            else -> "os arquivos da voz parecem danificados; apague e baixe de novo em Modelos"
        }
        _state.value = State.FAILED
        val left = texts.toMutableList()
        while (true) {
            val n = queue.tryReceive().getOrNull() ?: break
            if (n.gen == gen.get()) left += n.text
        }
        pending.set(0)
        _speaking.value = false
        if (left.isNotEmpty()) onFailed?.invoke(left)
    }

    /** Se gerar estiver perto do tempo real, usa menos passos; se sobrar folga, volta aos 8. */
    private fun adapt(ms: Long, frames: Int, sr: Int) {
        if (frames < sr / 2) return
        val rtf = ms / (frames * 1000f / sr)
        lastRtf = rtf
        steps = when {
            rtf > 0.8f && steps > 5 -> 5
            rtf < 0.3f && steps < 8 -> 8
            else -> steps
        }
    }

    private fun fade(pcm: FloatArray, sr: Int) {
        val n = minOf(pcm.size / 2, sr * 4 / 1000)
        for (i in 0 until n) {
            val g = i.toFloat() / n
            pcm[i] *= g
            pcm[pcm.size - 1 - i] *= g
        }
    }

    // ------------------------------------------------------------------ reprodução

    private fun newTrack(sr: Int): AudioTrack {
        val min = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        return AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(sr).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).build())
            .setBufferSizeInBytes(maxOf(min, sr * 4 / 2)) // ~0,5 s
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private suspend fun play(p: Pcm) {
        if (p.gen != gen.get()) return
        val t = track ?: newTrack(SAMPLE_RATE).also { track = it; framesWritten = 0 }
        if (needsFlush) { runCatching { t.pause(); t.flush() }; framesWritten = 0; needsFlush = false }
        if (t.playState != AudioTrack.PLAYSTATE_PLAYING) t.play()
        if (!write(t, p.samples, p.gen)) return
        if (p.pauseFrames > 0 && !write(t, FloatArray(p.pauseFrames), p.gen)) return
        if (!p.last) return
        if (pending.decrementAndGet() > 0) return
        pending.set(0)
        // Fila vazia: espera o que está no buffer terminar de tocar.
        val deadline = SystemClock.elapsedRealtime() + framesWritten * 1000 / SAMPLE_RATE + 1500
        while (p.gen == gen.get() && pending.get() == 0 && SystemClock.elapsedRealtime() < deadline &&
            (t.playbackHeadPosition.toLong() and 0xffffffffL) < framesWritten
        ) delay(20)
        if (p.gen != gen.get() || pending.get() != 0) return
        runCatching { t.pause(); t.flush() }
        framesWritten = 0
        _speaking.value = false
        onIdle?.invoke()
    }

    private fun write(t: AudioTrack, data: FloatArray, g: Int): Boolean {
        var off = 0
        while (off < data.size) {
            if (g != gen.get()) return false
            val n = minOf(SLICE, data.size - off)
            val w = t.write(data, off, n, AudioTrack.WRITE_BLOCKING)
            if (w <= 0) return false
            off += w
            framesWritten += w
        }
        return true
    }

    companion object {
        const val MODEL_ID = "supertonic-3"
        const val DEFAULT_VOICE = "F1"
        const val DEFAULT_SPEED = 1.05f
        private const val SAMPLE_RATE = 44_100
        private const val SLICE = 2048
        private const val SENTENCE_PAUSE = 0.12f
        private const val CHUNK_PAUSE = 0.25f
        private const val UNLOAD_AFTER_MS = 180_000L
        private const val TAG = "NeuralSpeaker"
    }
}
