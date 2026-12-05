package app.emi.core

import app.emi.core.text.SpokenPt
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class SpokenPtTest {
    private fun n(s: String) = SpokenPt.normalize(s)

    @Test
    fun `numeros por extenso`() {
        mapOf(
            0L to "zero", 1L to "um", 16L to "dezesseis", 21L to "vinte e um", 100L to "cem", 101L to "cento e um",
            115L to "cento e quinze", 200L to "duzentos", 999L to "novecentos e noventa e nove", 1000L to "mil",
            1001L to "mil e um", 1100L to "mil e cem", 1250L to "mil duzentos e cinquenta", 2026L to "dois mil e vinte e seis",
            21000L to "vinte e um mil", 100_000L to "cem mil", 1_000_000L to "um milhão", 1_500_000L to "um milhão e quinhentos mil",
            2_300_045L to "dois milhões trezentos mil e quarenta e cinco", 3_000_000_000L to "três bilhões",
        ).forEach { (v, w) -> assertWithMessage("$v").that(SpokenPt.cardinal(v)).isEqualTo(w) }
        assertThat(SpokenPt.cardinal(2, fem = true)).isEqualTo("duas")
        assertThat(SpokenPt.cardinal(201, fem = true)).isEqualTo("duzentas e uma")
        assertThat(SpokenPt.ordinal(1, false)).isEqualTo("primeiro")
        assertThat(SpokenPt.ordinal(23, true)).isEqualTo("vigésima terceira")
    }

    @Test
    fun `dinheiro, porcentagem, horas e datas`() {
        assertThat(n("O Pix foi de R$ 1.250,50.")).isEqualTo("O Pix foi de mil duzentos e cinquenta reais e cinquenta centavos.")
        assertThat(n("Custa R$1,00")).isEqualTo("Custa um real")
        assertThat(n("Só R$ 0,99")).isEqualTo("Só noventa e nove centavos")
        assertThat(n("Prêmio de R$ 2.000.000")).isEqualTo("Prêmio de dois milhões de reais")
        assertThat(n("Bateria em 76%, carregando.")).isEqualTo("Bateria em setenta e seis por cento, carregando.")
        assertThat(n("Rendeu 12,5% ao ano")).isEqualTo("Rendeu doze vírgula cinco por cento ao ano")
        assertThat(n("São 14:30.")).isEqualTo("São catorze e trinta.")
        assertThat(n("Reunião às 9h, depois às 13h15")).isEqualTo("Reunião às nove horas, depois às treze e quinze")
        assertThat(n("Alarme para 07:00")).isEqualTo("Alarme para sete horas")
        assertThat(n("Começa 12:00 e acaba 00:30")).isEqualTo("Começa meio-dia e acaba meia-noite e meia")
        assertThat(n("Vence em 05/12/2026.")).isEqualTo("Vence em cinco de dezembro de dois mil e vinte e seis.")
        assertThat(n("Dia 1/3")).isEqualTo("Dia primeiro de março")
    }

    @Test
    fun `genero, ordinais, unidades, telefones e texto comum`() {
        assertThat(n("Faltam 2 horas e 1 semana")).isEqualTo("Faltam duas horas e uma semana")
        assertThat(n("Você tem 3 mensagens novas")).isEqualTo("Você tem três mensagens novas")
        assertThat(n("Tenho 2 arquivos")).isEqualTo("Tenho dois arquivos")
        assertThat(n("Ficou em 1º lugar e ela em 2ª")).isEqualTo("Ficou em primeiro lugar e ela em segunda")
        assertThat(n("Hoje faz 28°C")).isEqualTo("Hoje faz vinte e oito graus")
        assertThat(n("Corri 5 km em 30 min")).isEqualTo("Corri cinco quilômetros em trinta minutos")
        assertThat(n("Ligue para (11) 98765-4321")).isEqualTo("Ligue para (onze) nove oito sete seis cinco quatro três dois um")
        assertThat(n("Pi é 3,14")).isEqualTo("Pi é três vírgula catorze")
        assertThat(n("Nota 9,05")).isEqualTo("Nota nove vírgula zero cinco")
        assertThat(n("ana@exemplo.com")).isEqualTo("ana arroba exemplo.com")
        assertThat(n("Tudo certo por aqui!")).isEqualTo("Tudo certo por aqui!")
    }
}
