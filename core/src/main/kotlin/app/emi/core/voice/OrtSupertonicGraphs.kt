package app.emi.core.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * Os quatro modelos do Supertonic no ONNX Runtime (CPU). Mesma API Java no Android e no desktop.
 * [dir] é a pasta onnx/ do modelo (duration_predictor, text_encoder, vector_estimator, vocoder).
 */
class OrtSupertonicGraphs(dir: File, threads: Int) : SupertonicGraphs {
    private val env = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply {
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        setIntraOpNumThreads(threads)
        setInterOpNumThreads(1)
    }
    private val dp: OrtSession
    private val te: OrtSession
    private val ve: OrtSession
    private val voc: OrtSession

    init {
        val opened = mutableListOf<OrtSession>()
        try {
            dp = env.createSession(File(dir, "duration_predictor.onnx").path, opts).also { opened += it }
            te = env.createSession(File(dir, "text_encoder.onnx").path, opts).also { opened += it }
            ve = env.createSession(File(dir, "vector_estimator.onnx").path, opts).also { opened += it }
            voc = env.createSession(File(dir, "vocoder.onnx").path, opts).also { opened += it }
        } catch (t: Throwable) {
            opened.forEach { runCatching { it.close() } }
            runCatching { opts.close() }
            throw t
        }
    }

    private fun f(t: FloatTensor) = OnnxTensor.createTensor(env, FloatBuffer.wrap(t.data), t.shape)
    private fun ids(a: LongArray) = OnnxTensor.createTensor(env, LongBuffer.wrap(a), longArrayOf(1, a.size.toLong()))
    private fun scalar(v: Float) = OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(v)), longArrayOf(1))

    private inline fun <T> run(session: OrtSession, inputs: Map<String, OnnxTensor>, read: (OnnxTensor) -> T): T = try {
        session.run(inputs).use { r -> read(r.get(0) as OnnxTensor) }
    } finally {
        inputs.values.forEach { it.close() }
    }

    private fun OnnxTensor.toFloats(): FloatTensor {
        val b = floatBuffer
        val out = FloatArray(b.remaining())
        b.get(out)
        return FloatTensor(out, info.shape)
    }

    override fun duration(textIds: LongArray, styleDp: FloatTensor, textMask: FloatTensor): Float =
        run(dp, mapOf("text_ids" to ids(textIds), "style_dp" to f(styleDp), "text_mask" to f(textMask))) { it.floatBuffer.get(0) }

    override fun encodeText(textIds: LongArray, styleTtl: FloatTensor, textMask: FloatTensor): FloatTensor =
        run(te, mapOf("text_ids" to ids(textIds), "style_ttl" to f(styleTtl), "text_mask" to f(textMask))) { it.toFloats() }

    override fun estimate(noisy: FloatTensor, textEmb: FloatTensor, styleTtl: FloatTensor, textMask: FloatTensor, latentMask: FloatTensor, step: Int, totalSteps: Int): FloatTensor =
        run(
            ve,
            mapOf(
                "noisy_latent" to f(noisy), "text_emb" to f(textEmb), "style_ttl" to f(styleTtl), "text_mask" to f(textMask),
                "latent_mask" to f(latentMask), "current_step" to scalar(step.toFloat()), "total_step" to scalar(totalSteps.toFloat()),
            ),
        ) { it.toFloats() }

    override fun vocode(latent: FloatTensor): FloatArray = run(voc, mapOf("latent" to f(latent))) { it.toFloats().data }

    override fun close() {
        listOf(dp, te, ve, voc).forEach { runCatching { it.close() } }
        runCatching { opts.close() }
    }
}
