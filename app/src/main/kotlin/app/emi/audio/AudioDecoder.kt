package app.emi.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import app.emi.core.audio.Pcm
import java.nio.ByteOrder

/**
 * Decodifica qualquer áudio que o Android saiba ler (m4a, mp3, ogg/opus, wav, amr...) para PCM
 * mono 16 kHz em blocos, sem carregar o arquivo inteiro na memória.
 */
object AudioDecoder {

    class Info(val durationMs: Long, val truncated: Boolean)

    /** Chama [onBlock] com blocos de amostras a 16 kHz. Retorna a duração decodificada. */
    fun decode(context: Context, uri: Uri, maxMs: Long, shouldStop: () -> Boolean, onBlock: (FloatArray) -> Unit): Info {
        val ex = MediaExtractor()
        ex.setDataSource(context, uri, null)
        try {
            val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: error("Sem trilha de áudio")
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            val mime = fmt.getString(MediaFormat.KEY_MIME)!!
            val codec = MediaCodec.createDecoderByType(mime)
            codec.configure(fmt, null, null, 0)
            codec.start()
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var floatPcm = false
            val pending = FloatArrayBuilder()
            var decodedFrames = 0L
            var truncated = false
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            try {
                while (!outputDone) {
                    if (shouldStop()) throw InterruptedException("cancelado")
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val buf = codec.getInputBuffer(inIdx)!!
                            val n = ex.readSampleData(buf, 0)
                            if (n < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, n, ex.sampleTime, 0)
                                ex.advance()
                            }
                        }
                    }
                    val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val of = codec.outputFormat
                            rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            floatPcm = of.containsKey(MediaFormat.KEY_PCM_ENCODING) && of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                        }
                        outIdx >= 0 -> {
                            val out = codec.getOutputBuffer(outIdx)!!.order(ByteOrder.LITTLE_ENDIAN)
                            out.position(info.offset); out.limit(info.offset + info.size)
                            val samples = if (floatPcm) {
                                val fb = out.asFloatBuffer(); FloatArray(fb.remaining()).also { fb.get(it) }
                            } else {
                                val sb = out.asShortBuffer(); FloatArray(sb.remaining()) { sb.get() / 32768f }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            val mono = if (channels > 1) Pcm.downmix(samples, channels) else samples
                            pending.add(mono)
                            decodedFrames += mono.size
                            if (pending.size >= rate * BLOCK_SECONDS) {
                                onBlock(Pcm.resample(pending.take(), rate, Pcm.WHISPER_RATE))
                            }
                            if (decodedFrames * 1000L / rate >= maxMs) { truncated = true; outputDone = true }
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        }
                    }
                }
                if (pending.size > 0) onBlock(Pcm.resample(pending.take(), rate, Pcm.WHISPER_RATE))
            } finally {
                runCatching { codec.stop() }
                codec.release()
            }
            return Info(decodedFrames * 1000L / rate.coerceAtLeast(1), truncated)
        } finally {
            ex.release()
        }
    }

    private const val BLOCK_SECONDS = 30

    private class FloatArrayBuilder {
        private var data = FloatArray(48_000 * 4)
        var size = 0
            private set

        fun add(a: FloatArray) {
            if (size + a.size > data.size) data = data.copyOf(maxOf(data.size * 2, size + a.size))
            System.arraycopy(a, 0, data, size, a.size)
            size += a.size
        }

        fun take(): FloatArray = data.copyOf(size).also { size = 0 }
    }
}
