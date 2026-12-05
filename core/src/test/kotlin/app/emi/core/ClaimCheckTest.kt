package app.emi.core

import app.emi.core.agent.ClaimCheck
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class ClaimCheckTest {
    private fun flagged(s: String, external: Boolean = false) = ClaimCheck.unbacked(s, toolsRan = false, hadExternal = external)

    @Test
    fun `promessas e acoes ditas sem ferramenta sao pegas`() {
        listOf(
            "Claro! Vou tocar Yellow do Coldplay no Spotify para você.",
            "Posso sim. Vou colocar a música agora.",
            "Estou procurando a música no Spotify, só um momento.",
            "Um momento, já já começa.",
            "Pronto, coloquei a playlist para tocar.",
            "Já agendei a reunião para amanhã às 9h.",
            "Deixa eu verificar isso pra você.",
            "Tocando agora: Águas de Março.",
            "Ok! Estou te enviando o arquivo.",
            "Feito! Liguei o Wi-Fi.",
            "Pode deixar, vou guardar isso na memória.",
            "Guardei! Seu cachorro se chama Thor.",
        ).forEach { assertWithMessage(it).that(flagged(it)).isTrue() }
    }

    @Test
    fun `respostas honestas e informacoes nao sao pegas`() {
        listOf(
            "Não consigo tocar músicas no Spotify por aqui, mas posso abrir o app.",
            "Não vou conseguir fazer isso: não tenho acesso a essa função.",
            "O último Pix foi de R$ 120,00 para Ana [1].",
            "A reunião é amanhã às 9h, segundo o print [2].",
            "Posso tocar uma música por nome no Spotify ou no YouTube Music. Qual você quer?",
            "Coldplay é uma banda britânica formada em 1996.",
            "Seu cachorro se chama Thor, você me contou antes.",
            "Não guardo senhas na memória.",
            "",
        ).forEach { assertWithMessage(it).that(flagged(it)).isFalse() }
    }

    @Test
    fun `com conteudo externo so espera sem acao conta`() {
        // A Ana pode ter escrito "vou mandar amanhã" e o modelo apenas citou.
        assertWithMessage("citação").that(flagged("A Ana disse: vou mandar o contrato amanhã.", external = true)).isFalse()
        assertWithMessage("espera").that(flagged("Um momento, estou abrindo a mensagem.", external = true)).isTrue()
    }

    @Test
    fun `nada a corrigir quando uma ferramenta rodou`() {
        assertWithMessage("ferramenta").that(ClaimCheck.unbacked("Pronto, liguei a lanterna.", toolsRan = true, hadExternal = false)).isFalse()
    }
}
