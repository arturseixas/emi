package app.emi.voice

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import app.emi.AppGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Qual reconhecimento de voz o Emi pode usar neste aparelho, sem nunca recorrer ao reconhecimento online. */
object VoiceEngines {
    const val LANG = "pt-BR"

    enum class Kind { ANDROID, ANDROID_NEEDS_DOWNLOAD, ANDROID_DOWNLOADING, WHISPER, NONE }

    data class Status(val kind: Kind, val whisper: Boolean) {
        /** Motor usado agora (o Whisper cobre enquanto o pacote do Android não chega). */
        val usable: Boolean get() = kind == Kind.ANDROID || whisper
        val label: String get() = when (kind) {
            Kind.ANDROID -> "Android, no aparelho (pt-BR)"
            Kind.ANDROID_DOWNLOADING -> "Baixando o pacote pt-BR do Android" + if (whisper) " · usando o Whisper" else ""
            Kind.ANDROID_NEEDS_DOWNLOAD -> "Pacote pt-BR do Android não instalado" + if (whisper) " · usando o Whisper" else ""
            Kind.WHISPER -> "Whisper, no Emi"
            Kind.NONE -> "Sem reconhecimento no aparelho"
        }
    }

    @Volatile private var cached: Status? = null

    fun recognizerIntent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, LANG)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)

    fun invalidate() { cached = null }

    suspend fun status(context: Context, g: AppGraph, fresh: Boolean = false): Status {
        if (!fresh) cached?.let { return it }
        val whisper = runCatching { g.transcriber.available() }.getOrDefault(false)
        val kind = if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            if (whisper) Kind.WHISPER else Kind.NONE
        } else when (androidSupport(context)) {
            Support.INSTALLED, Support.UNKNOWN -> Kind.ANDROID
            Support.PENDING -> Kind.ANDROID_DOWNLOADING
            Support.SUPPORTED -> Kind.ANDROID_NEEDS_DOWNLOAD
            Support.NO -> if (whisper) Kind.WHISPER else Kind.NONE
        }
        return Status(kind, whisper).also { cached = it }
    }

    private enum class Support { INSTALLED, PENDING, SUPPORTED, NO, UNKNOWN }

    private suspend fun androidSupport(context: Context): Support = withContext(Dispatchers.Main) {
        withTimeoutOrNull(2_500) {
            suspendCancellableCoroutine { cont ->
                val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                fun done(s: Support) { r.runCatching { destroy() }; if (cont.isActive) cont.resume(s) }
                val pt = { list: List<String> -> list.any { it.equals(LANG, true) || it.startsWith("pt", true) } }
                r.checkRecognitionSupport(recognizerIntent(), { Handler(Looper.getMainLooper()).post(it) }, object : RecognitionSupportCallback {
                    override fun onSupportResult(s: RecognitionSupport) = done(
                        when {
                            pt(s.installedOnDeviceLanguages) -> Support.INSTALLED
                            pt(s.pendingOnDeviceLanguages) -> Support.PENDING
                            pt(s.supportedOnDeviceLanguages) -> Support.SUPPORTED
                            else -> Support.NO
                        },
                    )
                    override fun onError(error: Int) = done(Support.UNKNOWN)
                })
                cont.invokeOnCancellation { Handler(Looper.getMainLooper()).post { r.runCatching { destroy() } } }
            }
        } ?: Support.UNKNOWN
    }

    /** Pede ao serviço de voz do Android que baixe o pacote pt-BR (o download é feito pelo sistema, não pelo Emi). */
    suspend fun downloadLanguage(context: Context, g: AppGraph) = withContext(Dispatchers.Main) {
        val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        try {
            r.triggerModelDownload(recognizerIntent())
        } finally {
            r.runCatching { destroy() }
        }
        g.egress.onEgress("serviço de voz do Android", "SISTEMA", "Pedido para baixar o reconhecimento de voz pt-BR", 0, 0, 0,
            "O download é feito pelo próprio Android; o Emi só fez o pedido.")
        invalidate()
    }

    /** Motor para esta escuta. */
    fun inputFor(status: Status, context: Context, g: AppGraph): VoiceInput? = when {
        status.kind == Kind.ANDROID -> AndroidVoiceInput(context)
        status.whisper -> WhisperVoiceInput(context, g.transcriber, g.scope)
        else -> null
    }
}
