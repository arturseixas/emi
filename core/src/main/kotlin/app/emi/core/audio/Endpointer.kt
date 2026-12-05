package app.emi.core.audio

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Detecta início e fim da fala pela energia do microfone (usado com o Whisper, que não tem
 * detecção própria). Mede o ruído de fundo no começo e considera fala o que fica bem acima dele.
 *
 * Alimente com quadros de ~30 ms (16 kHz, float em [-1, 1]) e siga o [State] devolvido.
 */
class Endpointer(
    private val sampleRate: Int = Pcm.WHISPER_RATE,
    private val endSilenceMs: Int = 900,
    private val noSpeechMs: Int = 7_000,
    private val maxMs: Int = 20_000,
    private val minSpeechMs: Int = 120,
) {
    enum class State { WAITING, SPEECH, DONE, NO_SPEECH }

    var state = State.WAITING
        private set
    /** Nível do último quadro de 0 a 1 (escala em dB), para animar a tela. */
    var level = 0f
        private set

    private var elapsedMs = 0.0
    private var noise = -1.0
    private var calibMs = 0.0
    private var aboveMs = 0.0
    private var silenceMs = 0.0
    private var speechMs = 0.0

    fun accept(frame: FloatArray): State {
        if (state == State.DONE || state == State.NO_SPEECH || frame.isEmpty()) return state
        val ms = frame.size * 1000.0 / sampleRate
        elapsedMs += ms
        var sum = 0.0
        for (v in frame) sum += v * v
        val rms = sqrt(sum / frame.size)
        level = ((20 * log10(max(rms, 1e-5)) + 60) / 60).toFloat().coerceIn(0f, 1f)

        // Ruído de fundo: média dos primeiros 300 ms e depois só acompanha quedas (nunca sobe com a fala).
        if (calibMs < 300) {
            noise = if (noise < 0) rms else (noise * calibMs + rms * ms) / (calibMs + ms)
            calibMs += ms
        } else if (state == State.WAITING && rms < noise) {
            noise = noise * 0.9 + rms * 0.1
        }
        val threshold = max(noise * 3.2, 0.012)

        when (state) {
            State.WAITING -> {
                aboveMs = if (rms > threshold) aboveMs + ms else 0.0
                if (aboveMs >= minSpeechMs) { state = State.SPEECH; speechMs = aboveMs }
                else if (elapsedMs >= noSpeechMs) state = State.NO_SPEECH
            }
            State.SPEECH -> {
                speechMs += ms
                silenceMs = if (rms < threshold * 0.75) silenceMs + ms else 0.0
                if (silenceMs >= endSilenceMs || elapsedMs >= maxMs) state = State.DONE
            }
            else -> Unit
        }
        return state
    }
}
