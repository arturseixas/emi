package app.emi.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import app.emi.AppGraph
import app.emi.agent.UiAction
import app.emi.agent.UiMessage
import app.emi.core.device.DeviceCommand
import app.emi.core.device.DeviceCommands
import app.emi.core.text.SentenceStream
import app.emi.core.text.SpeechText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Conversa por voz: ouvir → pensar → falar → (ouvir de novo). Usa o mesmo chat do app, então tudo
 * fica no histórico e os cartões de confirmação continuam exigindo toque.
 */
class VoiceController(
    private val context: Context,
    private val g: AppGraph,
    private val scope: CoroutineScope,
    private val web: () -> Boolean,
    /** Só nos testes: uma fonte de falas no lugar do microfone. */
    private val inputOverride: VoiceInput? = null,
) {
    enum class Phase { IDLE, PREPARING, LISTENING, THINKING, SPEAKING }

    data class State(
        val phase: Phase = Phase.IDLE,
        val heard: String = "",
        val level: Float = 0f,
        val error: String? = null,
        val fix: VoiceFix? = null,
        val engine: String? = null,
        /** A resposta abriu outro app (a sobreposição fecha). */
        val handoff: Boolean = false,
        /** Falta um toque do usuário num cartão. */
        val needsTap: Boolean = false,
    ) {
        val active: Boolean get() = phase != Phase.IDLE
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private val out get() = g.voiceOut
    private val audio by lazy { context.getSystemService(AudioManager::class.java) }
    private var focus: AudioFocusRequest? = null
    private var input: VoiceInput? = null
    private var follow: Job? = null
    private var session = 0
    private var awaitingIdle = false

    /** Começa a ouvir (botão do microfone, atalho de voz ou botão liga/desliga). */
    fun start() {
        val s = ++session
        input?.cancel(); input = null
        follow?.cancel()
        awaitingIdle = false
        out.prepare()
        out.stop()
        _state.value = State(Phase.PREPARING)
        scope.launch(Dispatchers.Main.immediate) {
            val inp = inputOverride ?: run {
                val st = VoiceEngines.status(context, g)
                if (s != session) return@launch
                VoiceEngines.inputFor(st, context, g) ?: run {
                    _state.value = when (st.kind) {
                        VoiceEngines.Kind.ANDROID_NEEDS_DOWNLOAD -> State(error = "Falta o pacote de reconhecimento de voz em português do Android.", fix = VoiceFix.DOWNLOAD_LANGUAGE)
                        VoiceEngines.Kind.ANDROID_DOWNLOADING -> State(error = "O pacote de voz em português está baixando. Tente de novo em alguns minutos.")
                        else -> State(error = "Este aparelho não tem reconhecimento de voz offline. Baixe o Whisper em Sistema › Modelos.", fix = VoiceFix.WHISPER_MODEL)
                    }
                    return@launch
                }
            }
            input = inp
            requestFocus()
            _state.value = State(Phase.LISTENING, engine = inp.name)
            inp.start { e -> scope.launch(Dispatchers.Main.immediate) { if (s == session) onHeard(e, s) } }
        }
    }

    /** Para de ouvir e manda o que foi dito. */
    fun finishListening() { input?.finish() }

    /** Toque durante a fala: cala e volta a ouvir. */
    fun interrupt() {
        awaitingIdle = false
        out.setOnIdle(null)
        out.stop()
        start()
    }

    /** Encerra tudo (fechar, sair da tela). */
    fun cancel() {
        session++
        input?.cancel(); input = null
        follow?.cancel(); follow = null
        awaitingIdle = false
        out.setOnIdle(null)
        out.stop()
        abandonFocus()
        _state.value = State(heard = _state.value.heard)
    }

    fun clearError() { _state.value = _state.value.copy(error = null, fix = null) }

    private fun onHeard(e: Heard, s: Int) {
        when (e) {
            is Heard.Level -> if (_state.value.phase == Phase.LISTENING) _state.value = _state.value.copy(level = e.value)
            is Heard.Partial -> _state.value = _state.value.copy(heard = e.text)
            is Heard.Final -> { input = null; ask(e.text, s) }
            Heard.NoSpeech -> { input = null; end() }
            is Heard.Failed -> {
                input = null
                if (e.fix == VoiceFix.DOWNLOAD_LANGUAGE) VoiceEngines.invalidate()
                abandonFocus()
                _state.value = State(error = e.reason, fix = e.fix)
            }
        }
    }

    private fun ask(text: String, s: Int) {
        _state.value = State(Phase.THINKING, heard = text)
        // Música: devolve o áudio antes, para o comando de tocar/pausar valer depois que o Emi sair do caminho.
        DeviceCommands.parse(text).let { if (it is DeviceCommand.Media || it is DeviceCommand.PlaySearch) abandonFocus() }
        val before = g.agent.messages.value.lastOrNull()?.id ?: 0L
        if (g.agent.busy.value) g.agent.stop()
        g.agent.send(text, web(), spoken = true)
        follow = scope.launch(Dispatchers.Main.immediate) { followReply(before, s) }
    }

    private suspend fun followReply(before: Long, s: Int) {
        val speakOn = g.settings.current().voiceSpeak
        var stream = SentenceStream()
        var fed = ""
        var spoke = false
        fun say(unit: String) {
            val t = SpeechText.unit(unit)
            if (t.isNotBlank() && speakOn && out.speak(t)) {
                spoke = true
                if (_state.value.phase != Phase.SPEAKING) _state.value = _state.value.copy(phase = Phase.SPEAKING)
            }
        }
        fun feed(text: String) {
            if (text.startsWith(fed)) {
                stream.push(text.substring(fed.length)).forEach(::say)
            } else {
                // O texto encolheu (citação removida, chamada de ferramenta escondida): refaz o que ainda não foi falado.
                val spokenLen = (fed.length - stream.pendingLength).coerceAtLeast(0)
                stream = SentenceStream()
                if (spokenLen <= text.length && text.startsWith(fed.substring(0, spokenLen))) stream.push(text.substring(spokenLen)).forEach(::say)
            }
            fed = text
        }
        val final = withTimeoutOrNull(REPLY_TIMEOUT_MS) {
            g.agent.messages.first { list ->
                val m = list.lastOrNull { it.role == UiMessage.ASSISTANT && it.id > before } ?: return@first false
                feed(m.text)
                !m.streaming
            }.lastOrNull { it.role == UiMessage.ASSISTANT && it.id > before }
        }
        if (s != session) return
        if (final == null) { end(error = "O Emi não respondeu a tempo."); return }
        val waiting = final.extra.actions.any { it.state == UiAction.STATE_WAITING }
        if (final.extra.handoff) {
            out.stop()
            abandonFocus()
            _state.value = State(heard = _state.value.heard, handoff = true)
            return
        }
        stream.finish().forEach(::say)
        when {
            final.extra.error != null -> say("Não deu certo: ${final.extra.error}")
            final.text.isBlank() && final.extra.notice != null -> say(final.extra.notice!!)
        }
        if (waiting) say("Toque no cartão na tela para continuar.")
        val again = g.settings.current().voiceContinuous && spoke && !waiting && final.extra.error == null
        if (spoke && !out.idle) {
            awaitingIdle = true
            val done = {
                scope.launch(Dispatchers.Main.immediate) {
                    if (awaitingIdle && s == session) { awaitingIdle = false; afterReply(again, waiting) }
                }
                Unit
            }
            out.setOnIdle(done)
            if (out.idle) done() // terminou entre a conferência e o registro
        } else afterReply(again, waiting)
    }

    private fun afterReply(listenAgain: Boolean, waiting: Boolean) {
        out.setOnIdle(null)
        if (listenAgain) start() else end(needsTap = waiting)
    }

    private fun end(error: String? = null, needsTap: Boolean = false) {
        abandonFocus()
        _state.value = State(heard = _state.value.heard, error = error, needsTap = needsTap)
    }

    private fun requestFocus() {
        if (focus != null) return
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setOnAudioFocusChangeListener { }
            .build()
        if (runCatching { audio.requestAudioFocus(req) }.getOrNull() == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) focus = req
    }

    private fun abandonFocus() {
        focus?.let { runCatching { audio.abandonAudioFocusRequest(it) } }
        focus = null
    }

    private companion object {
        const val REPLY_TIMEOUT_MS = 180_000L
    }
}
