package app.emi.voice

import android.content.Context
import app.emi.data.Settings
import app.emi.models.ModelCatalog
import app.emi.models.ModelManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Quem fala as respostas: a voz neural (Supertonic 3) quando está baixada e ligada, senão a voz do
 * Android. Se a neural falhar ao carregar, o que faltava falar passa para a do Android na hora.
 */
class VoiceOutput(context: Context, private val models: ModelManager, settings: Settings, scope: CoroutineScope) {
    enum class Status { STARTING, READY, NO_VOICE, FAILED }
    enum class Engine { NEURAL, SYSTEM }

    val system = SystemSpeaker(context)
    val neural = NeuralSpeaker(models)

    @Volatile private var neuralOn = true
    @Volatile private var neuralVoice = NeuralSpeaker.DEFAULT_VOICE
    private val _engine = MutableStateFlow(Engine.SYSTEM)
    /** A voz que vai falar a próxima frase. */
    val engine: StateFlow<Engine> = _engine

    val status: StateFlow<Status> = combine(system.status, _engine) { s, e -> if (e == Engine.NEURAL) Status.READY else s }
        .stateIn(scope, SharingStarted.Eagerly, Status.STARTING)
    val speaking: StateFlow<Boolean> = combine(system.speaking, neural.speaking) { a, b -> a || b }
        .stateIn(scope, SharingStarted.Eagerly, false)

    private var onIdle: (() -> Unit)? = null

    init {
        scope.launch {
            settings.flow.collect { st ->
                neuralOn = st.neuralVoice
                neuralVoice = st.neuralVoiceId
                neural.configure(st.neuralVoiceId, st.voiceSpeed)
                pick()
            }
        }
        scope.launch { models.states.collect { pick() } }
        scope.launch { neural.state.collect { pick() } }
        neural.onFailed = { texts ->
            pick()
            system.ensure()
            texts.forEach { system.speak(it) }
        }
        system.setOnIdle { if (idle) onIdle?.invoke() }
        neural.setOnIdle { if (idle) onIdle?.invoke() }
    }

    private fun pick() {
        _engine.value = if (neuralOn && neural.available() && neural.state.value != NeuralSpeaker.State.FAILED) Engine.NEURAL else Engine.SYSTEM
    }

    val voiceName: String?
        get() = if (_engine.value == Engine.NEURAL) "Supertonic 3 · " + (ModelCatalog.NEURAL_VOICES.firstOrNull { it.first == neuralVoice }?.second ?: neuralVoice)
        else system.voiceName

    /** Liga a voz do Android (reserva, leve). A neural só carrega na primeira fala ou em [prepare]. */
    fun ensure() {
        system.ensure()
        pick()
    }

    /** Modo de voz começando: carrega a voz neural enquanto o usuário fala, para a resposta não esperar. */
    fun prepare() {
        ensure()
        if (_engine.value == Engine.NEURAL) neural.prepare()
    }

    /** Põe na fila. Retorna false se não há voz para falar. */
    fun speak(text: String): Boolean {
        pick()
        if (_engine.value == Engine.NEURAL && neural.speak(text)) return true
        system.ensure()
        return system.speak(text)
    }

    /** Ouve uma voz neural específica (escolha nos ajustes), sem mudar a fila de mais ninguém. */
    fun preview(voiceId: String, text: String = SAMPLE): Boolean {
        stop()
        return neural.speak(text, voiceId)
    }

    fun setOnIdle(callback: (() -> Unit)?) { onIdle = callback }

    val idle: Boolean get() = system.idle && neural.idle

    fun stop() {
        neural.stop()
        system.stop()
    }

    fun shutdown() {
        neural.stop()
        system.shutdown()
    }

    companion object {
        const val SAMPLE = "Oi! Eu sou a Emi. Pode falar comigo quando quiser."
    }
}
