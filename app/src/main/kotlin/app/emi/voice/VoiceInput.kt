package app.emi.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import app.emi.audio.Transcriber
import app.emi.core.audio.Endpointer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** O que o microfone ouviu. */
sealed interface Heard {
    data class Level(val value: Float) : Heard
    data class Partial(val text: String) : Heard
    data class Final(val text: String) : Heard
    data object NoSpeech : Heard
    data class Failed(val reason: String, val fix: VoiceFix? = null) : Heard
}

/** O que o usuário pode fazer para a voz funcionar. */
enum class VoiceFix { MIC_PERMISSION, DOWNLOAD_LANGUAGE, WHISPER_MODEL }

interface VoiceInput {
    val name: String
    fun start(onEvent: (Heard) -> Unit)
    /** Para de ouvir e entrega o que já foi dito. */
    fun finish()
    fun cancel()
}

/**
 * Reconhecimento do próprio Android em modo "no aparelho" (createOnDeviceSpeechRecognizer):
 * o áudio é processado localmente pelo serviço de voz do sistema, nunca enviado pelo Emi.
 */
class AndroidVoiceInput(private val context: Context) : VoiceInput {
    override val name = "Android, no aparelho"
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null

    override fun start(onEvent: (Heard) -> Unit) {
        main.post { listen(onEvent) }
    }

    private fun listen(onEvent: (Heard) -> Unit) {
        cancelNow()
        val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        recognizer = r
        var lastPartial = ""
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) = onEvent(Heard.Level(((rmsdB + 2f) / 12f).coerceIn(0f, 1f)))
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {
                first(partialResults)?.let { lastPartial = it; onEvent(Heard.Partial(it)) }
            }
            override fun onResults(results: Bundle?) {
                val text = first(results) ?: lastPartial
                onEvent(if (text.isBlank()) Heard.NoSpeech else Heard.Final(text))
                release()
            }
            override fun onError(error: Int) {
                onEvent(mapError(error, lastPartial))
                release()
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        r.startListening(VoiceEngines.recognizerIntent())
    }

    private fun first(b: Bundle?): String? = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }

    private fun mapError(code: Int, partial: String): Heard = when (code) {
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> if (partial.isNotBlank()) Heard.Final(partial) else Heard.NoSpeech
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
            Heard.Failed("O reconhecimento de voz em português não está instalado no aparelho.", VoiceFix.DOWNLOAD_LANGUAGE)
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> Heard.Failed("O Emi não tem acesso ao microfone.", VoiceFix.MIC_PERMISSION)
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> Heard.Failed("O reconhecimento de voz está ocupado com outro app. Tente de novo.")
        SpeechRecognizer.ERROR_AUDIO -> Heard.Failed("O microfone não respondeu (outro app pode estar gravando).")
        SpeechRecognizer.ERROR_CLIENT -> Heard.NoSpeech
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_SERVER_DISCONNECTED ->
            Heard.Failed("O reconhecimento no aparelho pediu internet; o Emi não usa reconhecimento online.", VoiceFix.DOWNLOAD_LANGUAGE)
        else -> Heard.Failed("O reconhecimento de voz falhou (código $code).")
    }

    override fun finish() { main.post { recognizer?.stopListening() } }
    override fun cancel() { main.post { cancelNow() } }

    private fun cancelNow() {
        recognizer?.runCatching { cancel(); destroy() }
        recognizer = null
    }

    private fun release() = main.post { recognizer?.runCatching { destroy() }; recognizer = null }
}

/**
 * Reserva com o Whisper do próprio Emi: grava em 16 kHz, detecta o fim da fala pela energia e
 * transcreve no aparelho. Mais lento que o reconhecimento do Android, mas não depende dele.
 */
class WhisperVoiceInput(private val context: Context, private val transcriber: Transcriber, private val scope: CoroutineScope) : VoiceInput {
    override val name = "Whisper, no Emi"
    private var job: Job? = null
    @Volatile private var finishNow = false

    @SuppressLint("MissingPermission")
    override fun start(onEvent: (Heard) -> Unit) {
        cancel()
        finishNow = false
        job = scope.launch(Dispatchers.IO) {
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                onEvent(Heard.Failed("O Emi não tem acesso ao microfone.", VoiceFix.MIC_PERMISSION)); return@launch
            }
            val rate = 16_000
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = runCatching { AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate)) }.getOrNull()
            if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
                rec?.release(); onEvent(Heard.Failed("O microfone não respondeu (outro app pode estar gravando).")); return@launch
            }
            val ep = Endpointer()
            val frame = ShortArray(480)
            val audio = ArrayList<FloatArray>()
            try {
                rec.startRecording()
                while (isActive) {
                    val n = rec.read(frame, 0, frame.size)
                    if (n <= 0) break
                    val f = FloatArray(n) { frame[it] / 32768f }
                    audio += f
                    val st = ep.accept(f)
                    onEvent(Heard.Level(ep.level))
                    if (st == Endpointer.State.NO_SPEECH) { onEvent(Heard.NoSpeech); return@launch }
                    if (st == Endpointer.State.DONE || finishNow) break
                }
            } finally {
                runCatching { rec.stop() }
                rec.release()
            }
            if (!isActive) return@launch
            if (ep.state == Endpointer.State.WAITING) { onEvent(Heard.NoSpeech); return@launch }
            onEvent(Heard.Partial("…"))
            val all = FloatArray(audio.sumOf { it.size }).also { out -> var o = 0; audio.forEach { System.arraycopy(it, 0, out, o, it.size); o += it.size } }
            val text = runCatching { transcriber.transcribePcm(all) }.getOrElse {
                onEvent(Heard.Failed("O Whisper falhou: ${it.message}", VoiceFix.WHISPER_MODEL))
                return@launch
            }
            onEvent(if (text.isBlank()) Heard.NoSpeech else Heard.Final(text))
        }
    }

    override fun finish() { finishNow = true }
    override fun cancel() { job?.cancel(); job = null; transcriber.cancel() }
}
