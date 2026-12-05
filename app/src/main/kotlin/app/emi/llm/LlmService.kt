package app.emi.llm

import android.content.Context
import android.util.Log
import app.emi.core.agent.ToolSpec
import app.emi.data.BackendPref
import app.emi.data.Settings
import app.emi.models.ModelCatalog
import app.emi.models.ModelKind
import app.emi.models.ModelManager
import app.emi.models.ModelSpec
import app.emi.models.Runtime
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.tool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Gemma 4 no aparelho via LiteRT-LM. Escolhe o backend na ordem NPU → GPU → CPU conforme o
 * arquivo do modelo e o ajuste do usuário, e cai para o próximo se a inicialização falhar.
 */
class LlmService(private val context: Context, private val models: ModelManager, private val settings: Settings) {

    sealed interface State {
        data object NoModel : State
        data object Idle : State
        data class Loading(val model: String, val backend: String) : State
        data class Ready(val model: String, val backend: String, val loadMillis: Long) : State
        data class Error(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    private val mutex = Mutex()
    /** Um uso do modelo por vez (criar outra conversa encerraria a que está gerando). */
    val generation = Mutex()
    private var engine: Engine? = null
    private var loadedKey: String? = null
    private val backendLog = mutableListOf<String>()

    /** Tentativas de backend da última carga (para a tela de sistema). */
    fun lastBackendAttempts(): List<String> = synchronized(backendLog) { backendLog.toList() }

    suspend fun selectedSpec(): ModelSpec? {
        val s = settings.current()
        val chosen = ModelCatalog.byId(s.llmModel)?.takeIf { models.isReady(it) }
        return chosen ?: ModelCatalog.of(ModelKind.LLM).firstOrNull { models.isReady(it) }
    }

    private fun backendsFor(spec: ModelSpec, pref: BackendPref): List<Pair<String, () -> Backend>> {
        val npu = "NPU" to { Backend.NPU(context.applicationInfo.nativeLibraryDir) as Backend }
        val gpu = "GPU" to { Backend.GPU() as Backend }
        val cpu = "CPU" to { Backend.CPU(java.lang.Runtime.getRuntime().availableProcessors().coerceAtMost(6), null) as Backend }
        return when (spec.runtime) {
            Runtime.NPU_TENSOR_G5 -> listOf(npu)
            else -> when (pref) {
                BackendPref.CPU -> listOf(cpu)
                BackendPref.GPU, BackendPref.AUTO, BackendPref.NPU -> listOf(gpu, cpu)
            }
        }
    }

    /** Carrega (ou reaproveita) o motor. Pode levar alguns segundos na primeira vez. */
    suspend fun engine(): Engine = mutex.withLock {
        withContext(Dispatchers.IO) {
            val spec = selectedSpec() ?: run {
                _state.value = State.NoModel
                throw IllegalStateException("Nenhum modelo de linguagem baixado. Vá em Sistema › Modelos.")
            }
            val pref = settings.current().backend
            val key = "${spec.id}:${pref.name}"
            engine?.let { if (loadedKey == key && it.isInitialized()) return@withContext it }
            engine?.runCatching { close() }
            engine = null
            val file = models.fileFor(spec)
            val cacheDir = File(context.cacheDir, "litertlm").apply { mkdirs() }.absolutePath
            val errors = mutableListOf<String>()
            synchronized(backendLog) { backendLog.clear() }
            for ((name, make) in backendsFor(spec, pref)) {
                _state.value = State.Loading(spec.name, name)
                val t0 = System.currentTimeMillis()
                try {
                    val e = Engine(EngineConfig(file.absolutePath, make(), null, null, MAX_TOKENS, null, cacheDir))
                    e.initialize()
                    engine = e
                    loadedKey = key
                    val ms = System.currentTimeMillis() - t0
                    synchronized(backendLog) { backendLog += "$name: ok (${ms} ms)" }
                    _state.value = State.Ready(spec.name, name, ms)
                    return@withContext e
                } catch (t: Throwable) {
                    Log.w(TAG, "backend $name falhou", t)
                    val msg = t.message?.take(200) ?: t.javaClass.simpleName
                    errors += "$name: $msg"
                    synchronized(backendLog) { backendLog += "$name: falhou ($msg)" }
                }
            }
            val hint = if (spec.runtime == Runtime.NPU_TENSOR_G5) " O arquivo NPU só roda no Tensor G5; baixe o Gemma 4 E4B ou E2B (GPU/CPU)." else ""
            val msg = "Não consegui iniciar ${spec.name}. ${errors.joinToString(" · ")}$hint"
            _state.value = State.Error(msg)
            throw IllegalStateException(msg)
        }
    }

    fun unload() {
        active?.runCatching { cancelProcess(); close() }
        active = null
        engine?.runCatching { close() }
        engine = null
        loadedKey = null
        _state.value = State.Idle
    }

    /** Ferramenta no formato OpenAPI. A execução é manual (automaticToolCalling = false). */
    private class SpecTool(private val spec: ToolSpec) : OpenApiTool {
        override fun getToolDescriptionJsonString(): String = spec.openApiJson()
        override fun execute(paramsJsonString: String): String = """{"error":"execução manual pelo app"}"""
    }

    /** Última conversa criada. O motor trabalha com uma conversa por vez: criar outra encerra a anterior. */
    @Volatile private var active: Conversation? = null

    suspend fun newConversation(system: String, tools: List<ToolSpec>, history: List<Pair<String, String>> = emptyList(), temperature: Double = 0.4): Conversation {
        val e = engine()
        return withContext(Dispatchers.IO) {
            active?.let { prev -> if (prev.isAlive) runCatching { prev.close() } }
            val initial = history.map { (role, text) -> if (role == "user") Message.user(text) else Message.model(text) }
            e.createConversation(
                ConversationConfig(
                    Contents.of(system),
                    initial,
                    tools.map { tool(SpecTool(it)) },
                    SamplerConfig(40, 0.95, temperature, 0),
                    false,
                ),
            ).also { active = it }
        }
    }

    /** Pedaço de resposta: texto incremental e/ou chamadas de ferramenta. */
    data class Chunk(val text: String, val toolCalls: List<com.google.ai.edge.litertlm.ToolCall>)

    fun stream(conversation: Conversation, userText: String): Flow<Chunk> =
        conversation.sendMessageAsync(Contents.of(userText)).map { it.toChunk() }.flowOn(Dispatchers.IO)

    fun streamToolResult(conversation: Conversation, results: List<Pair<String, String>>): Flow<Chunk> {
        val contents = Contents.of(results.map { (name, text) -> Content.ToolResponse(name, mapOf("result" to text)) })
        return conversation.sendMessageAsync(Message.tool(contents)).map { it.toChunk() }.flowOn(Dispatchers.IO)
    }

    /** Geração simples de uma só vez (resumos, sugestões), sem ferramentas. */
    suspend fun complete(system: String, prompt: String, temperature: Double = 0.3): String = generation.withLock {
        val conv = newConversation(system, emptyList(), temperature = temperature)
        try {
            val sb = StringBuilder()
            stream(conv, prompt).collect { sb.append(it.text) }
            sb.toString().trim()
        } finally {
            conv.close()
        }
    }

    private fun Message.toChunk() = Chunk(
        contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text },
        toolCalls,
    )

    /**
     * Quanto cabe no contexto do modelo escolhido. Os arquivos para NPU têm contexto fixo na
     * compilação (4096 tokens nos modelos NPU publicados); GPU/CPU usam [MAX_TOKENS].
     */
    data class Budget(
        val contextTokens: Int,
        /** Acima disso, a próxima pergunta começa uma conversa nova (com um resumo do histórico). */
        val resetAt: Int,
        val sources: Int,
        val charsPerSource: Int,
        val historyMessages: Int,
        val historyChars: Int,
        val waPerChat: Int,
        val waChats: Int,
        /** Quanto da memória do usuário cabe no prompt. */
        val memoryChars: Int,
        /** Quanto do que o usuário já disse na conversa, fora do histórico, volta no prompt. */
        val recapChars: Int,
    )

    suspend fun budget(): Budget =
        if (selectedSpec()?.runtime == Runtime.NPU_TENSOR_G5) Budget(4096, 2600, 4, 500, 4, 300, 8, 3, memoryChars = 500, recapChars = 400)
        else Budget(MAX_TOKENS, 5200, 5, 1300, 8, 900, 15, 4, memoryChars = 2000, recapChars = 1200)

    companion object {
        private const val TAG = "EmiLlm"
        const val MAX_TOKENS = 8192
    }
}
