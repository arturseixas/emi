package app.emi.core

import app.emi.core.audio.Pcm
import app.emi.core.audio.formatTimestamp
import app.emi.core.docs.Block
import app.emi.core.docs.Csv
import app.emi.core.docs.Docx
import app.emi.core.docs.SimpleMarkdown
import app.emi.core.index.EmbedTask
import app.emi.core.text.Chunker
import app.emi.core.time.DateParsing
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.ByteArrayInputStream
import java.time.ZoneId
import java.util.zip.ZipInputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class FormatsTest {

    @Test
    fun `docx - escreve e le de volta titulos listas tabelas e acentos`() {
        val md = """
            # Relatório de Março
            Texto com **negrito** e *itálico* & símbolos <ok>.

            - Item um
            - Item dois

            | Nome | Valor |
            |---|---|
            | Água | 10 |
        """.trimIndent()
        val bytes = Docx.writeMarkdown(md, "Relatório")
        val names = ZipInputStream(ByteArrayInputStream(bytes)).use { z -> generateSequence { z.nextEntry?.name }.toList() }
        assertThat(names).containsAtLeast("[Content_Types].xml", "_rels/.rels", "word/document.xml", "word/styles.xml")
        val text = Docx.readText(ByteArrayInputStream(bytes))
        assertThat(text).contains("# Relatório de Março")
        assertThat(text).contains("Texto com negrito e itálico & símbolos <ok>.")
        assertThat(text).contains("- • Item um")
        assertThat(text).contains("Água\t10")
    }

    @Test
    fun `docx invalido gera erro claro`() {
        val notDocx = java.io.ByteArrayOutputStream().also { java.util.zip.ZipOutputStream(it).use { z -> z.putNextEntry(java.util.zip.ZipEntry("x.txt")); z.write(1) } }.toByteArray()
        val e = runCatching { Docx.readText(ByteArrayInputStream(notDocx)) }.exceptionOrNull()
        assertThat(e).hasMessageThat().contains("word/document.xml")
    }

    @Test
    fun `markdown simples vira blocos e texto puro`() {
        val blocks = SimpleMarkdown.parse("## Título\nlinha a\nlinha b\n\n* bala\n")
        assertThat(blocks).containsExactly(Block.Heading(2, "Título"), Block.Paragraph("linha a linha b"), Block.Bullet("bala")).inOrder()
        assertThat(SimpleMarkdown.toPlain("**a** e *b*")).isEqualTo("a e b")
    }

    @Test
    fun `csv - aspas virgulas quebras e ponto e virgula`() {
        val rows = listOf(listOf("nome", "obs"), listOf("Ana, Bia", "disse \"oi\""), listOf("Caio", "linha1\nlinha2"))
        val text = Csv.write(rows)
        assertThat(Csv.parse(text)).isEqualTo(rows)
        assertThat(Csv.parse("a;b\n1;2\n")).isEqualTo(listOf(listOf("a", "b"), listOf("1", "2")))
        assertThat(Csv.toReadable(rows)).startsWith("nome | obs")
    }

    @Test
    fun `chunker respeita tamanho e nao perde texto`() {
        val para = (1..40).joinToString(" ") { "Frase número $it sobre o projeto Emi." }
        val text = (1..6).joinToString("\n\n") { "Parágrafo $it. $para" }
        val chunks = Chunker.split(text, target = 900, max = 1200, overlap = 150)
        assertThat(chunks.size).isGreaterThan(5)
        assertThat(chunks.all { it.length <= 1200 + 160 }).isTrue()
        for (i in 1..6) assertThat(chunks.any { it.contains("Parágrafo $i.") }).isTrue()
        assertThat(Chunker.split("curto")).containsExactly("curto")
        assertThat(Chunker.split("   ")).isEmpty()
    }

    @Test
    fun `reamostragem 48k para 16k preserva duracao e frequencia`() {
        val rate = 48_000
        val f = 440.0
        val input = FloatArray(rate) { (0.5 * sin(2 * PI * f * it / rate)).toFloat() }
        val out = Pcm.resample(input, rate, 16_000)
        assertThat(out.size).isEqualTo(16_000)
        var crossings = 0
        for (i in 1 until out.size) if ((out[i - 1] < 0) != (out[i] < 0)) crossings++
        assertThat(abs(crossings / 2 - 440)).isAtMost(3)
        assertThat(out.maxOrNull()!!).isWithin(0.05f).of(0.5f)
    }

    @Test
    fun `reamostragem remove frequencias acima de nyquist`() {
        val rate = 48_000
        val input = FloatArray(rate) { (0.5 * sin(2 * PI * 15_000 * it / rate)).toFloat() } // acima de 8 kHz
        val out = Pcm.resample(input, rate, 16_000)
        val rms = kotlin.math.sqrt(out.drop(100).dropLast(100).map { it * it }.average())
        assertThat(rms).isLessThan(0.05)
    }

    @Test
    fun `wav ida e volta`() {
        val s = FloatArray(1600) { (it % 100) / 100f - 0.5f }
        val (back, rate) = Pcm.parseWav(Pcm.writeWav16(s, 16000))
        assertThat(rate).isEqualTo(16000)
        assertThat(back.size).isEqualTo(1600)
        assertThat(back[10]).isWithin(0.001f).of(s[10])
        assertThat(formatTimestamp(3_723_000)).isEqualTo("1:02:03")
        assertThat(formatTimestamp(65_000)).isEqualTo("01:05")
    }

    @Test
    fun `datas iso locais e dias da semana`() {
        val z = ZoneId.of("America/Sao_Paulo")
        assertThat(DateParsing.parseLocal("2026-12-05T14:00", z)!!.hour).isEqualTo(14)
        assertThat(DateParsing.parseLocal("2026-12-05 14:00:30", z)!!.second).isEqualTo(30)
        assertThat(DateParsing.parseLocal("2026-12-05", z)!!.hour).isEqualTo(0)
        assertThat(DateParsing.parseLocal("2026-12-05T17:00:00Z", z)!!.hour).isEqualTo(14)
        assertThat(DateParsing.parseLocal("amanhã", z)).isNull()
        assertThat(DateParsing.calendarDays(listOf("seg", "Quarta-feira", "sáb", "xx"))).containsExactly(2, 4, 7).inOrder()
    }

    @Test
    fun `prefixos do embeddinggemma 2 seguem o model card`() {
        assertThat(EmbedTask.QUERY.format("conta de luz")).isEqualTo("task: search result | query: conta de luz")
        assertThat(EmbedTask.DOCUMENT.format("Total R$ 90", "fatura.pdf")).isEqualTo("title: fatura.pdf | text: Total R$ 90")
        assertThat(EmbedTask.DOCUMENT.format("abc", null)).isEqualTo("title: none | text: abc")
        assertThat(EmbedTask.DOCUMENT.format("abc", "a|b")).isEqualTo("title: a/b | text: abc")
    }
}
