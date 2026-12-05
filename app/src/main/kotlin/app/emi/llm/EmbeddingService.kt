package app.emi.llm

import android.content.Context
import android.util.Log
import app.emi.core.index.EmbedInput
import app.emi.core.index.EmbedTask
import app.emi.core.index.Embedder
import app.emi.data.Settings
import app.emi.models.ModelCatalog
import app.emi.models.ModelKind
import app.emi.models.ModelManager
import app.emi.models.ModelSpec
import app.emi.models.Runtime
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.EmbeddingEngine
import com.google.ai.edge.litertlm.EmbeddingEngineConfig
import com.google.ai.edge.litertlm.EmbeddingOptions
import com.google.ai.edge.litertlm.InputData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.sqrt

/** EmbeddingGemma 2 (texto + imagem, 768 dimensões) rodando no aparelho via LiteRT-LM. */
class EmbeddingService(private val context: Context, private val models: ModelManager, private val settings: Settings) : Embedder {
    override val dimension = 768
    override val supportsImages = true

    sealed interface State {
        data object NoModel : State
        data object Idle : State
        data class Ready(val model: String, val backend: String) : State
        data class Error(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    private val mutex = Mutex()
    private var engine: EmbeddingEngine? = null
    private var loadedId: String? = null

    suspend fun selectedSpec(): ModelSpec? {
        val chosen = ModelCatalog.byId(settings.current().embedModel)?.takeIf { models.isReady(it) }
        return chosen ?: ModelCatalog.of(ModelKind.EMBEDDING).firstOrNull { models.isReady(it) }
    }

    suspend fun available(): Boolean = selectedSpec() != null

    private suspend fun engine(): EmbeddingEngine {
        val spec = selectedSpec() ?: run {
            _state.value = State.NoModel
            throw IllegalStateException("Modelo de busca semântica não baixado.")
        }
        engine?.let { if (loadedId == spec.id) return it }
        engine?.runCatching { close() }
        engine = null
        val cache = File(context.cacheDir, "litertlm-embed").apply { mkdirs() }.absolutePath
        val path = models.fileFor(spec).absolutePath
        val attempts: List<Pair<String, () -> Backend>> = if (spec.runtime == Runtime.NPU_TENSOR_G5) {
            listOf("NPU" to { Backend.NPU(context.applicationInfo.nativeLibraryDir) })
        } else {
            listOf("GPU" to { Backend.GPU() }, "CPU" to { Backend.CPU(4, null) })
        }
        val errors = mutableListOf<String>()
        for ((name, make) in attempts) {
            try {
                val e = EmbeddingEngine(EmbeddingEngineConfig(path, make(), make(), null, cache, null, 512, 70))
                e.initialize()
                engine = e
                loadedId = spec.id
                _state.value = State.Ready(spec.name, name)
                return e
            } catch (t: Throwable) {
                Log.w("EmiEmbed", "backend $name falhou", t)
                errors += "$name: ${t.message?.take(160)}"
            }
        }
        val msg = "Não consegui iniciar ${spec.name}: ${errors.joinToString(" · ")}"
        _state.value = State.Error(msg)
        throw IllegalStateException(msg)
    }

    /** Identifica o modelo atual; se mudar, os vetores antigos precisam ser refeitos. */
    suspend fun currentModelId(): String? = selectedSpec()?.id

    override suspend fun embedTexts(inputs: List<EmbedInput>, task: EmbedTask): List<FloatArray> = mutex.withLock {
        try {
            withContext(Dispatchers.IO) {
                val e = engine()
                val opts = EmbeddingOptions(true, null, dimension, null)
                inputs.map { input ->
                    val text = task.format(input.text.take(MAX_CHARS), input.title)
                    normalize(e.computeEmbedding(listOf(InputData.Text(text)), opts).embedding)
                }
            }
        } finally {
            if (releaseRequested) closeNow()
        }
    }

    override suspend fun embedImage(encodedImage: ByteArray): FloatArray = mutex.withLock {
        try {
            withContext(Dispatchers.IO) {
                val e = engine()
                normalize(e.computeEmbedding(listOf(InputData.Image(encodedImage)), EmbeddingOptions(true, null, dimension, 70)).embedding)
            }
        } finally {
            if (releaseRequested) closeNow()
        }
    }

    suspend fun embedQuery(text: String): FloatArray? = runCatching { embedTexts(listOf(EmbedInput(text)), EmbedTask.QUERY).first() }.getOrNull()

    @Volatile private var releaseRequested = false

    /**
     * Libera a memória do modelo. Se um vetor estiver sendo calculado agora (ex.: busca do chat
     * enquanto o indexador termina), a liberação acontece logo depois, nunca no meio do cálculo.
     */
    fun release() {
        if (mutex.tryLock()) {
            try { closeNow() } finally { mutex.unlock() }
        } else {
            releaseRequested = true
        }
    }

    private fun closeNow() {
        releaseRequested = false
        engine?.runCatching { close() }
        engine = null
        loadedId = null
        _state.value = State.Idle
    }

    private fun normalize(v: FloatArray): FloatArray {
        require(v.size == dimension) { "Embedding com ${v.size} dimensões (esperado $dimension)" }
        val n = sqrt(v.sumOf { (it * it).toDouble() }).toFloat()
        if (n > 0f) for (i in v.indices) v[i] /= n
        return v
    }

    companion object {
        /** ~512 tokens de entrada: cortamos o texto antes para não estourar a janela. */
        private const val MAX_CHARS = 1800
    }
}
