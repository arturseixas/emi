package app.emi.core.voice

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.text.Normalizer
import java.util.Random

/**
 * Port em Kotlin da inferência do Supertonic 3 (py/helper.py de supertone-inc/supertonic, MIT):
 * texto → ids por caractere → duração → codificação do texto → [steps] passos de fluxo sobre um
 * latente com ruído → vocoder (áudio float a 44,1 kHz). Os quatro modelos ONNX ficam atrás de
 * [SupertonicGraphs], para os testes rodarem com grafos minúsculos.
 */
data class SupertonicConfig(val sampleRate: Int, val baseChunkSize: Int, val chunkCompressFactor: Int, val latentDim: Int) {
    val chunkSize: Int get() = baseChunkSize * chunkCompressFactor
    val latentChannels: Int get() = latentDim * chunkCompressFactor

    companion object {
        fun parse(json: String): SupertonicConfig {
            val o = Json.parseToJsonElement(json).jsonObject
            val ae = o.getValue("ae").jsonObject
            val ttl = o.getValue("ttl").jsonObject
            return SupertonicConfig(
                ae.getValue("sample_rate").jsonPrimitive.int,
                ae.getValue("base_chunk_size").jsonPrimitive.int,
                ttl.getValue("chunk_compress_factor").jsonPrimitive.int,
                ttl.getValue("latent_dim").jsonPrimitive.int,
            )
        }
    }
}

/** Tensor float simples (linha a linha, como o numpy). */
class FloatTensor(val data: FloatArray, val shape: LongArray) {
    init { require(shape.fold(1L) { a, b -> a * b } == data.size.toLong()) { "forma ${shape.toList()} não bate com ${data.size} valores" } }
}

/** Estilo de voz (F1…F5, M1…M5): dois tensores [1, a, b] lidos do JSON oficial. */
class VoiceStyle(val ttl: FloatTensor, val dp: FloatTensor) {
    companion object {
        fun parse(json: String): VoiceStyle {
            val o = Json.parseToJsonElement(json).jsonObject
            fun tensor(key: String): FloatTensor {
                val t = o.getValue(key).jsonObject
                val dims = t.getValue("dims").jsonArray.map { it.jsonPrimitive.int.toLong() }
                val out = ArrayList<Float>(dims.fold(1L) { a, b -> a * b }.toInt())
                fun flatten(e: JsonElement) {
                    if (e is JsonArray) e.forEach(::flatten) else out += (e as JsonPrimitive).float
                }
                flatten(t.getValue("data"))
                return FloatTensor(out.toFloatArray(), longArrayOf(1, dims[1], dims[2]))
            }
            return VoiceStyle(tensor("style_ttl"), tensor("style_dp"))
        }
    }
}

/** Os quatro modelos. Cada função recebe e devolve tensores com batch 1. */
interface SupertonicGraphs : AutoCloseable {
    /** Duração em segundos. */
    fun duration(textIds: LongArray, styleDp: FloatTensor, textMask: FloatTensor): Float
    fun encodeText(textIds: LongArray, styleTtl: FloatTensor, textMask: FloatTensor): FloatTensor
    fun estimate(noisy: FloatTensor, textEmb: FloatTensor, styleTtl: FloatTensor, textMask: FloatTensor, latentMask: FloatTensor, step: Int, totalSteps: Int): FloatTensor
    fun vocode(latent: FloatTensor): FloatArray
}

/** Fonte do ruído gaussiano do latente (injetável nos testes). */
fun interface NoiseSource {
    fun gaussian(n: Int): FloatArray

    companion object {
        fun random(seed: Long? = null): NoiseSource {
            val r = if (seed == null) Random() else Random(seed)
            return NoiseSource { n -> FloatArray(n) { r.nextGaussian().toFloat() } }
        }
    }
}

object SupertonicText {
    private val emoji = Regex(
        "[\\x{1F600}-\\x{1F64F}\\x{1F300}-\\x{1F5FF}\\x{1F680}-\\x{1F6FF}\\x{1F700}-\\x{1F77F}\\x{1F780}-\\x{1F7FF}" +
            "\\x{1F800}-\\x{1F8FF}\\x{1F900}-\\x{1F9FF}\\x{1FA00}-\\x{1FA6F}\\x{1FA70}-\\x{1FAFF}\\x{2600}-\\x{26FF}\\x{2700}-\\x{27BF}" +
            "\\x{1F1E6}-\\x{1F1FF}]+",
    )
    private val replacements = listOf(
        "–" to "-", "‑" to "-", "—" to "-", "_" to " ", "“" to "\"", "”" to "\"", "‘" to "'", "’" to "'",
        "´" to "'", "`" to "'", "[" to " ", "]" to " ", "|" to " ", "/" to " ", "#" to " ", "→" to " ", "←" to " ",
    )
    private val ws = Regex("(?U)\\s+")
    private val endsWell = Regex("[.!?;:,'\"')\\]}…。」』】〉》›»]$")

    /** Mesmo pré-processamento do helper.py, com a marca de idioma ("<pt>…</pt>"). */
    fun preprocess(text: String, lang: String): String {
        var t = Normalizer.normalize(text, Normalizer.Form.NFKD)
        t = emoji.replace(t, "")
        for ((k, v) in replacements) t = t.replace(k, v)
        t = t.replace(Regex("[♥☆♡©\\\\]"), "")
        t = t.replace("@", " at ").replace("e.g.,", "for example, ").replace("i.e.,", "that is, ")
        t = t.replace(" ,", ",").replace(" .", ".").replace(" !", "!").replace(" ?", "?").replace(" ;", ";").replace(" :", ":").replace(" '", "'")
        while ("\"\"" in t) t = t.replace("\"\"", "\"")
        while ("''" in t) t = t.replace("''", "'")
        while ("``" in t) t = t.replace("``", "`")
        t = ws.replace(t, " ").trim()
        if (!endsWell.containsMatchIn(t)) t += "."
        return "<$lang>$t</$lang>"
    }

    private val sentenceSplit = Regex(
        "(?<!Mr\\.)(?<!Mrs\\.)(?<!Ms\\.)(?<!Dr\\.)(?<!Prof\\.)(?<!Sr\\.)(?<!Jr\\.)(?<!Ph\\.D\\.)(?<!etc\\.)(?<!e\\.g\\.)(?<!i\\.e\\.)" +
            "(?<!vs\\.)(?<!Inc\\.)(?<!Ltd\\.)(?<!Co\\.)(?<!Corp\\.)(?<!St\\.)(?<!Ave\\.)(?<!Blvd\\.)(?<!\\b[A-Z]\\.)(?<=[.!?])\\s+",
    )

    /** Divide em pedaços de até [maxLen] caracteres por parágrafo e frase (chunk_text do helper.py). */
    fun chunk(text: String, maxLen: Int = 300): List<String> {
        val chunks = mutableListOf<String>()
        for (p in text.trim().split(Regex("\\n\\s*\\n+")).map { it.trim() }.filter { it.isNotEmpty() }) {
            var current = ""
            for (s in p.split(sentenceSplit)) {
                if (current.length + s.length + 1 <= maxLen) current += (if (current.isNotEmpty()) " " else "") + s
                else {
                    if (current.isNotEmpty()) chunks += current.trim()
                    current = s
                }
            }
            if (current.isNotEmpty()) chunks += current.trim()
        }
        return chunks
    }
}

/** Mapa caractere → id do modelo (unicode_indexer.json: lista indexada pelo código do caractere). */
class UnicodeIndexer(private val table: IntArray) {
    /** Ids do texto já pré-processado. Caracteres que o modelo não conhece são pulados. */
    fun encode(text: String): LongArray {
        val out = LongArray(text.length)
        var n = 0
        for (ch in text) {
            val id = table.getOrElse(ch.code) { -1 }
            if (id >= 0) out[n++] = id.toLong()
        }
        return out.copyOf(n)
    }

    companion object {
        fun parse(json: String): UnicodeIndexer = UnicodeIndexer(Json.parseToJsonElement(json).jsonArray.map { it.jsonPrimitive.int }.toIntArray())
    }
}

class SupertonicEngine(val config: SupertonicConfig, private val indexer: UnicodeIndexer, private val graphs: SupertonicGraphs) : AutoCloseable {

    /** Áudio de um pedaço, sem cortar o fim (como sai do vocoder), e a duração prevista. */
    class Chunk(val wav: FloatArray, val durationSec: Float) {
        /** Amostras que contam (o resto é enchimento do último bloco do latente). */
        fun trimmed(sampleRate: Int): FloatArray = wav.copyOf(minOf(wav.size, (sampleRate * durationSec).toInt()))
    }

    fun ids(text: String, lang: String): LongArray = indexer.encode(SupertonicText.preprocess(text, lang))

    fun infer(text: String, lang: String, style: VoiceStyle, steps: Int, speed: Float, noise: NoiseSource, cancelled: () -> Boolean = { false }): Chunk? {
        val ids = ids(text, lang)
        if (ids.isEmpty()) return null
        val textMask = FloatTensor(FloatArray(ids.size) { 1f }, longArrayOf(1, 1, ids.size.toLong()))
        val dur = graphs.duration(ids, style.dp, textMask) / speed
        val emb = graphs.encodeText(ids, style.ttl, textMask)
        val sr = config.sampleRate
        val chunk = config.chunkSize
        val latentLen = ((dur * sr + chunk - 1) / chunk).toInt()
        val latentValid = (((dur * sr).toLong() + chunk - 1) / chunk).toInt()
        val ch = config.latentChannels
        val latentMask = FloatTensor(FloatArray(latentLen) { if (it < latentValid) 1f else 0f }, longArrayOf(1, 1, latentLen.toLong()))
        val z = noise.gaussian(ch * latentLen)
        for (c in 0 until ch) for (t in latentValid until latentLen) z[c * latentLen + t] = 0f
        var xt = FloatTensor(z, longArrayOf(1, ch.toLong(), latentLen.toLong()))
        for (step in 0 until steps) {
            if (cancelled()) return null
            xt = graphs.estimate(xt, emb, style.ttl, textMask, latentMask, step, steps)
        }
        if (cancelled()) return null
        return Chunk(graphs.vocode(xt), dur)
    }

    /** Texto inteiro: pedaços de até 300 caracteres, cortados na duração prevista, com pausa entre eles. */
    fun synthesize(text: String, lang: String, style: VoiceStyle, steps: Int = 8, speed: Float = 1.05f, noise: NoiseSource = NoiseSource.random(), pauseSec: Float = 0.3f): FloatArray {
        val parts = SupertonicText.chunk(text).mapNotNull { infer(it, lang, style, steps, speed, noise)?.trimmed(config.sampleRate) }
        if (parts.isEmpty()) return FloatArray(0)
        val gap = (pauseSec * config.sampleRate).toInt()
        val out = FloatArray(parts.sumOf { it.size } + gap * (parts.size - 1))
        var at = 0
        parts.forEachIndexed { i, p ->
            if (i > 0) at += gap
            p.copyInto(out, at); at += p.size
        }
        return out
    }

    override fun close() = graphs.close()
}
