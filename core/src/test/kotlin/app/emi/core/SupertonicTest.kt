package app.emi.core

import app.emi.core.voice.NoiseSource
import app.emi.core.voice.OrtSupertonicGraphs
import app.emi.core.voice.SupertonicConfig
import app.emi.core.voice.SupertonicEngine
import app.emi.core.voice.SupertonicText
import app.emi.core.voice.UnicodeIndexer
import app.emi.core.voice.VoiceStyle
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Motor do Supertonic em Kotlin contra a referência em Python (tools/supertonic_fakes.py), sobre
 * grafos ONNX minúsculos com as mesmas entradas e saídas dos modelos reais.
 */
class SupertonicTest {
    companion object {
        private val dir = File(SupertonicTest::class.java.getResource("/supertonic/tts.json")!!.toURI()).parentFile
        private val cases = Json.parseToJsonElement(File(dir, "cases.json").readText()).jsonObject
        private lateinit var engine: SupertonicEngine
        private lateinit var style: VoiceStyle

        @BeforeClass @JvmStatic fun open() {
            engine = SupertonicEngine(
                SupertonicConfig.parse(File(dir, "tts.json").readText()),
                UnicodeIndexer.parse(File(dir, "unicode_indexer.json").readText()),
                OrtSupertonicGraphs(dir, threads = 1),
            )
            style = VoiceStyle.parse(File(dir, "voice.json").readText())
        }

        @AfterClass @JvmStatic fun close() = engine.close()

        private fun floats(name: String): FloatArray {
            val b = ByteBuffer.wrap(File(dir, name).readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            return FloatArray(b.remaining()).also { b.get(it) }
        }
    }

    @Test
    fun `configuracao e estilo de voz sao lidos como no python`() {
        assertThat(engine.config).isEqualTo(SupertonicConfig(1000, 8, 2, 3))
        assertThat(style.ttl.shape.toList()).containsExactly(1L, 4L, 5L).inOrder()
        assertThat(style.dp.shape.toList()).containsExactly(1L, 2L, 3L).inOrder()
    }

    @Test
    fun `pre-processamento e ids iguais aos da referencia`() {
        for (c in cases.getValue("cases").jsonArray.map { it.jsonObject }) {
            val text = c.getValue("text").jsonPrimitive.content
            assertWithMessage(text).that(SupertonicText.preprocess(text, "pt")).isEqualTo(c.getValue("preprocessed").jsonPrimitive.content)
            assertWithMessage(text).that(engine.ids(text, "pt").toList()).isEqualTo(c.getValue("ids").jsonArray.map { it.jsonPrimitive.long })
        }
    }

    @Test
    fun `divisao em pedacos igual a da referencia`() {
        val ch = cases.getValue("chunks").jsonObject
        val expected = ch.getValue("expected").jsonArray.map { it.jsonPrimitive.content }
        assertThat(SupertonicText.chunk(ch.getValue("text").jsonPrimitive.content, ch.getValue("max_len").jsonPrimitive.int)).isEqualTo(expected)
        assertThat(expected.size).isGreaterThan(3)
    }

    @Test
    fun `audio igual ao da referencia com o mesmo ruido`() {
        cases.getValue("cases").jsonArray.forEachIndexed { i, e ->
            val c = e.jsonObject
            val noise = floats("noise$i.bin")
            val shape = c.getValue("noise_shape").jsonArray.map { it.jsonPrimitive.int }
            val out = engine.infer(c.getValue("text").jsonPrimitive.content, "pt", style, 5, 1.05f, NoiseSource { n ->
                assertThat(n).isEqualTo(shape[1] * shape[2])
                noise.copyOf()
            })!!
            assertWithMessage("duração $i").that(out.durationSec).isWithin(1e-5f).of(c.getValue("duration").jsonPrimitive.float)
            val ref = floats("wav$i.bin")
            assertWithMessage("amostras $i").that(out.wav.size).isEqualTo(ref.size)
            val maxDiff = out.wav.indices.maxOf { abs(out.wav[it] - ref[it]) }
            assertWithMessage("diferença máxima $i").that(maxDiff).isLessThan(1e-4f)
            assertThat(out.trimmed(1000).size).isEqualTo((1000 * out.durationSec).toInt())
        }
    }

    @Test
    fun `texto longo vira pedacos com pausa e caracteres desconhecidos sao pulados`() {
        val wav = engine.synthesize("Primeira frase. Segunda frase!", "pt", style, steps = 2, noise = NoiseSource.random(1))
        val one = engine.infer("Primeira frase. Segunda frase!", "pt", style, 2, 1.05f, NoiseSource.random(1))!!
        assertThat(wav.size).isEqualTo(one.trimmed(1000).size) // cabe num pedaço só: sem pausa
        assertThat(engine.ids("ok 😀 ✓", "pt").toList()).isEqualTo(engine.ids("ok", "pt").toList()) // emojis saem no pré-processamento
        assertThat(engine.ids("ok ж", "pt").size).isEqualTo("<pt>ok ж.</pt>".length - 1) // letra fora do indexador é pulada
        assertThat(engine.infer("😀", "pt", style, 2, 1f, NoiseSource.random(1))).isNotNull() // vira só "." com a marca de idioma
    }
}
