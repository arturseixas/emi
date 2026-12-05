package app.emi.core

import app.emi.core.agent.IntentRouter
import app.emi.core.agent.IntentRouter.Intent
import app.emi.core.agent.WaChatMatcher
import app.emi.core.index.QueryParser
import app.emi.core.index.Source
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class QueryAndRouterTest {
    private val zone = ZoneId.of("America/Sao_Paulo")
    private val now = ZonedDateTime.of(2026, 12, 5, 21, 0, 0, 0, zone)
    private fun day(y: Int, m: Int, d: Int) = ZonedDateTime.of(y, m, d, 0, 0, 0, 0, zone).toInstant().toEpochMilli()

    @Test
    fun `ultimo pix nos prints`() {
        val q = QueryParser.parse("Qual o valor do último Pix que aparece nos meus prints?", now)
        assertThat(q.sources).containsExactly(Source.SCREENSHOT)
        assertThat(q.newestFirst).isTrue()
        assertThat(q.terms).containsExactly("pix") // "valor" é o que se pergunta, não precisa estar escrito
        assertThat(q.app).isNull()
        assertThat(q.listOnly).isFalse()
    }

    @Test
    fun `print do instagram vira pista de app, nao termo obrigatorio`() {
        val q = QueryParser.parse("me mostra a última print do Instagram", now)
        assertThat(q.sources).containsExactly(Source.SCREENSHOT)
        assertThat(q.app).isEqualTo("instagram")
        assertThat(q.appHints).contains("curtidas")
        assertThat(q.terms).isEmpty()
        assertThat(q.newestFirst).isTrue()
        // "print do WhatsApp" é print, não as mensagens.
        val w = QueryParser.parse("acha o print do zap com o endereço", now)
        assertThat(w.sources).containsExactly(Source.SCREENSHOT)
        assertThat(w.app).isEqualTo("whatsapp")
        assertThat(w.terms).containsExactly("endereco")
    }

    @Test
    fun `periodos e listagem sem termos`() {
        val ontem = QueryParser.parse("fotos de ontem", now)
        assertThat(ontem.sources).containsExactly(Source.PHOTO)
        assertThat(ontem.listOnly).isTrue()
        assertThat(ontem.from).isEqualTo(day(2026, 12, 4))
        assertThat(ontem.until).isEqualTo(day(2026, 12, 5))
        val mes = QueryParser.parse("PDFs do mês passado", now)
        assertThat(mes.sources).containsExactly(Source.PDF)
        assertThat(mes.from).isEqualTo(day(2026, 11, 1))
        assertThat(mes.until).isEqualTo(day(2026, 12, 1))
        val data = QueryParser.parse("comprovante de 28/11", now)
        assertThat(data.from).isEqualTo(day(2026, 11, 28))
        assertThat(data.terms).containsExactly("comprovante")
        val marco = QueryParser.parse("áudios de março", now)
        assertThat(marco.sources).containsExactly(Source.AUDIO)
        assertThat(marco.from).isEqualTo(day(2026, 3, 1))
        val dez = QueryParser.parse("nota fiscal de dezembro", now)
        assertThat(dez.sources).doesNotContain(Source.NOTE)
        assertThat(dez.terms).contains("fiscal")
        assertThat(QueryParser.parse("prints dos últimos 7 dias", now).from).isEqualTo(day(2026, 11, 29))
        val voz = QueryParser.parse("nota de voz sobre a reunião", now)
        assertThat(voz.sources).containsExactly(Source.AUDIO)
    }

    @Test
    fun `radicais para busca por prefixo`() {
        assertThat(QueryParser.stem("enviei")).isEqualTo("envi")
        assertThat(QueryParser.stem("comprovantes")).isEqualTo("comprovant")
        assertThat(QueryParser.stem("reuniões")).isEqualTo("reuni")
        assertThat(QueryParser.stem("recebi")).isEqualTo("receb")
        assertThat(QueryParser.stem("pix")).isEqualTo("pix")
        assertThat(QueryParser.stem("valor")).isEqualTo("valor")
    }

    @Test
    fun `roteamento das perguntas das capturas de tela do usuario`() {
        val chats = listOf("Mãe ❤️", "Ana Souza", "Trabalho")
        assertThat(IntentRouter.route("Qual foi a última mensagem que me mandaram?", now, knownChats = chats).intent).isEqualTo(Intent.WHATSAPP)
        assertThat(IntentRouter.route("Ok, você pode pesquisar qual foi a última mensagem que me mandaram?", now).intent).isEqualTo(Intent.WHATSAPP)
        val mae = IntentRouter.route("Vamos dizer aqui do contato da minha mãe", now, previous = Intent.WHATSAPP, knownChats = chats)
        assertThat(mae.intent).isEqualTo(Intent.WHATSAPP)
        assertThat(mae.chatHint).isEqualTo("Mãe ❤️")
        assertThat(IntentRouter.route("último Pix nos prints", now).intent).isEqualTo(Intent.LOCAL)
        assertThat(IntentRouter.route("última print do Instagram", now).intent).isEqualTo(Intent.LOCAL)
        assertThat(IntentRouter.route("O que a Ana me mandou no WhatsApp hoje?", now, knownChats = chats).let { it.intent to it.chatHint })
            .isEqualTo(Intent.WHATSAPP to "Ana Souza")
        assertThat(IntentRouter.route("Bom, o que tipo de coisa você consegue fazer?", now).intent).isEqualTo(Intent.CHAT)
        assertThat(IntentRouter.route("Me lembre amanhã às 9h de pagar a conta de luz", now).intent).isEqualTo(Intent.CHAT)
        assertThat(IntentRouter.route("Qual o valor do aluguel no meu contrato?", now).intent).isEqualTo(Intent.LOCAL)
        assertThat(IntentRouter.route("mande uma mensagem pra Ana no WhatsApp dizendo que chego às 8", now).intent).isEqualTo(Intent.CHAT)
        assertThat(IntentRouter.route("tenho algum email novo do banco?", now, emailConfigured = true).intent).isEqualTo(Intent.EMAIL)
        assertThat(IntentRouter.route("tenho algum email novo do banco?", now, emailConfigured = false).intent).isEqualTo(Intent.CHAT)
    }

    @Test
    fun `conversa pelo nome, primeiro nome ou parentesco`() {
        val chats = listOf("Mamãe", "Pai", "Ana Souza", "Ana Clara", "Família Silva")
        assertThat(WaChatMatcher.match("o que minha mãe disse?", chats)).isEqualTo("Mamãe")
        assertThat(WaChatMatcher.match("mensagens do meu pai", chats)).isEqualTo("Pai")
        assertThat(WaChatMatcher.match("o que a ana souza falou", chats)).isEqualTo("Ana Souza")
        assertThat(WaChatMatcher.match("o que a ana falou", chats)).isNull() // duas Anas: ambíguo
        assertThat(WaChatMatcher.match("e no grupo família silva?", chats)).isEqualTo("Família Silva")
        assertThat(WaChatMatcher.match("qual a última mensagem?", chats)).isNull()
        assertThat(WaChatMatcher.kinship("contato da minha mãe")).isEqualTo("mae")
    }
}
