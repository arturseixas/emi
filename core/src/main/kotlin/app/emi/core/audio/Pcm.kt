package app.emi.core.audio

import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/** Conversões de áudio para o Whisper (16 kHz, mono, float32 em [-1, 1]). */
object Pcm {
    const val WHISPER_RATE = 16_000

    fun pcm16ToFloat(bytes: ByteArray, length: Int = bytes.size): FloatArray {
        val n = length / 2
        val out = FloatArray(n)
        for (i in 0 until n) {
            val lo = bytes[2 * i].toInt() and 0xFF
            val hi = bytes[2 * i + 1].toInt()
            out[i] = ((hi shl 8) or lo).toShort() / 32768f
        }
        return out
    }

    fun downmix(interleaved: FloatArray, channels: Int): FloatArray {
        if (channels <= 1) return interleaved
        val frames = interleaved.size / channels
        return FloatArray(frames) { f ->
            var s = 0f
            for (c in 0 until channels) s += interleaved[f * channels + c]
            s / channels
        }
    }

    /**
     * Reamostragem com filtro sinc janelado (Hann). Ao reduzir a taxa aplica passa-baixa
     * em fc = taxa_destino/2 para evitar aliasing.
     */
    fun resample(input: FloatArray, fromRate: Int, toRate: Int = WHISPER_RATE, halfTaps: Int = 16): FloatArray {
        if (fromRate == toRate || input.isEmpty()) return input.copyOf()
        val ratio = toRate.toDouble() / fromRate
        val outLen = floor(input.size * ratio).toInt()
        val out = FloatArray(outLen)
        val cutoff = min(1.0, ratio) // relativo à Nyquist da entrada
        val support = halfTaps / cutoff
        for (i in 0 until outLen) {
            val center = i / ratio
            val start = kotlin.math.ceil(center - support).toInt().coerceAtLeast(0)
            val end = floor(center + support).toInt().coerceAtMost(input.size - 1)
            var acc = 0.0
            var wsum = 0.0
            for (j in start..end) {
                val x = (j - center) * cutoff
                val sinc = if (x == 0.0) 1.0 else sin(PI * x) / (PI * x)
                val win = 0.5 + 0.5 * kotlin.math.cos(PI * (j - center) / (support + 1))
                val w = sinc * win
                acc += input[j] * w
                wsum += w
            }
            out[i] = if (wsum != 0.0) (acc / wsum).toFloat() else 0f
        }
        return out
    }

    /** Lê um WAV PCM16 simples (para testes e gravações próprias). */
    fun parseWav(bytes: ByteArray): Pair<FloatArray, Int> {
        require(String(bytes, 0, 4) == "RIFF" && String(bytes, 8, 4) == "WAVE") { "não é WAV" }
        var pos = 12
        var channels = 1
        var rate = 16000
        var bits = 16
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4)
            val size = le32(bytes, pos + 4)
            if (id == "fmt ") {
                channels = le16(bytes, pos + 10)
                rate = le32(bytes, pos + 12)
                bits = le16(bytes, pos + 22)
            } else if (id == "data") {
                require(bits == 16) { "só PCM 16 bits" }
                val len = min(size, bytes.size - pos - 8)
                val samples = pcm16ToFloat(bytes.copyOfRange(pos + 8, pos + 8 + len))
                return downmix(samples, channels) to rate
            }
            pos += 8 + size + (size and 1)
        }
        error("WAV sem bloco data")
    }

    private fun le16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun le32(b: ByteArray, o: Int) = le16(b, o) or (le16(b, o + 2) shl 16)

    fun writeWav16(samples: FloatArray, rate: Int): ByteArray {
        val data = java.nio.ByteBuffer.allocate(44 + samples.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        data.put("RIFF".toByteArray()).putInt(36 + samples.size * 2).put("WAVE".toByteArray())
        data.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        data.put("data".toByteArray()).putInt(samples.size * 2)
        for (s in samples) data.putShort((s.coerceIn(-1f, 1f) * 32767).toInt().toShort())
        return data.array()
    }
}

/** Formata milissegundos como 01:02:03 ou 02:03. */
fun formatTimestamp(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}
