package app.emi.voice

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Fala com o TextToSpeech do Android, só com vozes que funcionam sem internet. É a voz de reserva
 * quando a voz neural não está baixada ou falha. Sem voz pt-BR instalada, avisa (a resposta continua na tela).
 */
class SystemSpeaker(private val context: Context) {
    private val _status = MutableStateFlow(VoiceOutput.Status.STARTING)
    val status: StateFlow<VoiceOutput.Status> = _status
    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking
    var voiceName: String? = null
        private set

    private val pending = AtomicInteger(0)
    private val seq = AtomicInteger(0)
    private var tts: TextToSpeech? = null
    private var onIdle: (() -> Unit)? = null

    fun ensure() {
        if (tts != null) return
        tts = TextToSpeech(context) { code ->
            if (code != TextToSpeech.SUCCESS) { _status.value = VoiceOutput.Status.FAILED; return@TextToSpeech }
            val t = tts ?: return@TextToSpeech
            t.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            val voice = pickVoice(t)
            if (voice != null) {
                t.voice = voice
                voiceName = voice.name
                _status.value = VoiceOutput.Status.READY
            } else {
                _status.value = VoiceOutput.Status.NO_VOICE
            }
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { _speaking.value = true }
                override fun onDone(utteranceId: String?) = finished()
                @Deprecated("API antiga") override fun onError(utteranceId: String?) = finished()
                override fun onError(utteranceId: String?, errorCode: Int) = finished()
                override fun onStop(utteranceId: String?, interrupted: Boolean) = finished()
            })
        }
    }

    private fun pickVoice(t: TextToSpeech): Voice? = runCatching {
        t.voices.orEmpty()
            .filter { it.locale.language == "pt" && !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features }
            .sortedWith(compareByDescending<Voice> { it.locale.country == "BR" }.thenByDescending { it.quality }.thenBy { it.latency })
            .firstOrNull()
    }.getOrNull()

    private fun finished() {
        if (pending.decrementAndGet() <= 0) {
            pending.set(0)
            _speaking.value = false
            onIdle?.invoke()
        }
    }

    /** Põe na fila. Retorna false se não há voz para falar. */
    fun speak(text: String): Boolean {
        val t = tts ?: return false
        if (_status.value != VoiceOutput.Status.READY || text.isBlank()) return false
        pending.incrementAndGet()
        _speaking.value = true
        val params = Bundle().apply { putString(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS, "false") }
        val r = t.speak(text, TextToSpeech.QUEUE_ADD, params, "emi-${seq.incrementAndGet()}")
        if (r != TextToSpeech.SUCCESS) { finished(); return false }
        return true
    }

    /** Chamado quando a fila de fala esvazia. */
    fun setOnIdle(callback: (() -> Unit)?) { onIdle = callback }

    val idle: Boolean get() = pending.get() <= 0

    fun stop() {
        tts?.stop()
        pending.set(0)
        _speaking.value = false
    }

    fun shutdown() {
        tts?.runCatching { stop(); shutdown() }
        tts = null
        _status.value = VoiceOutput.Status.STARTING
    }

    companion object {
        val PT_BR: Locale = Locale.forLanguageTag("pt-BR")
    }
}
