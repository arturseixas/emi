package app.emi.core

import app.emi.core.audio.Endpointer
import app.emi.core.text.SentenceStream
import app.emi.core.text.SpeechText
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class SpeechTest {

    @Test
    fun `markdown vira texto falado sem marcacao, citacoes, links nem emojis`() {
        val md = """
            # Resumo
            O valor do **último Pix** foi *R$ 250,00* [1] 🎉. Veja [o comprovante](https://exemplo.com/a).
            - Pago em `05/12`
            - Para João
            > Observação importante
            ```kotlin
            println("oi")
            ```
        """.trimIndent()
        val s = SpeechText.fromMarkdown(md)
        assertThat(s).isEqualTo("Resumo. O valor do último Pix foi R$ 250,00. Veja o comprovante. Pago em 05/12. Para João. Observação importante O código está na tela.")
        assertThat(s).doesNotContain("[1]")
        assertThat(s).doesNotContain("*")
    }

    @Test
    fun `tabelas sao lidas linha a linha e json de ferramenta nao e falado`() {
        val md = "| Item | Valor |\n|---|---|\n| Luz | R$ 120 |\n| Água | R$ 80 |"
        assertThat(SpeechText.fromMarkdown(md)).isEqualTo("Luz, Valor: R$ 120. Água, Valor: R$ 80.")
        assertThat(SpeechText.fromMarkdown("{\"name\": \"device\", \"arguments\": {\"command\": \"liga\"}}")).isEmpty()
        assertThat(SpeechText.unit("| Luz | R$ 120 |")).isEqualTo("Luz, R$ 120.")
        assertThat(SpeechText.unit("|---|---|")).isEmpty()
    }

    @Test
    fun `fluxo divide em frases conforme o texto chega`() {
        val st = SentenceStream()
        val out = mutableListOf<String>()
        "O Sr. Silva pagou R$ 1.234,56 ontem. Depois enviou o recibo! E agora?".chunked(5).forEach { out += st.push(it) }
        assertThat(out).containsExactly("O Sr. Silva pagou R$ 1.234,56 ontem.", "Depois enviou o recibo!").inOrder()
        assertThat(st.finish()).containsExactly("E agora?")
    }

    @Test
    fun `fluxo respeita listas e blocos de codigo`() {
        val st = SentenceStream()
        val text = "Passos:\n1. Abra o app.\n2. Toque em enviar.\n```\nval x = 1. y\n```\nPronto."
        val out = mutableListOf<String>()
        text.chunked(3).forEach { out += st.push(it) }
        out += st.finish()
        assertThat(out).containsExactly("Passos:", "1. Abra o app.", "2. Toque em enviar.", "```\nval x = 1. y\n```", "Pronto.").inOrder()
    }

    private fun tone(ms: Int, amp: Float, rnd: Random): FloatArray = FloatArray(16 * ms) { i ->
        (amp * sin(2 * PI * 220 * i / 16_000)).toFloat() + (rnd.nextFloat() - 0.5f) * 0.004f
    }
    private fun noise(ms: Int, rnd: Random): FloatArray = FloatArray(16 * ms) { (rnd.nextFloat() - 0.5f) * 0.004f }

    private fun run(e: Endpointer, audio: FloatArray): Pair<Endpointer.State, Int> {
        var t = 0
        audio.toList().chunked(480).forEach { f ->
            val s = e.accept(f.toFloatArray())
            t += 30
            if (s == Endpointer.State.DONE || s == Endpointer.State.NO_SPEECH) return s to t
        }
        return e.state to t
    }

    @Test
    fun `detector de fala acha o fim depois do silencio`() {
        val rnd = Random(1)
        val audio = noise(800, rnd) + tone(1500, 0.2f, rnd) + noise(2000, rnd)
        val (state, at) = run(Endpointer(), audio)
        assertThat(state).isEqualTo(Endpointer.State.DONE)
        // Fala termina em 2,3 s; com 0,9 s de silêncio, o fim fica perto de 3,2 s.
        assertThat(at).isIn(3000..3500)
    }

    @Test
    fun `detector desiste sem fala e corta fala longa`() {
        val rnd = Random(2)
        assertThat(run(Endpointer(noSpeechMs = 3000), noise(5000, rnd)).first).isEqualTo(Endpointer.State.NO_SPEECH)
        val (state, at) = run(Endpointer(maxMs = 4000), noise(500, rnd) + tone(8000, 0.3f, rnd))
        assertThat(state).isEqualTo(Endpointer.State.DONE)
        assertThat(at).isIn(3900..4100)
    }
}
