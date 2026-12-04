package app.emi.core

import app.emi.core.whatsapp.WaNotification
import app.emi.core.whatsapp.WhatsAppExportParser
import app.emi.core.whatsapp.WhatsAppNotificationParser
import app.emi.core.whatsapp.WhatsAppRepo
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class WhatsAppTest {
    private val zone = ZoneId.of("America/Sao_Paulo")

    @Test
    fun `exportacao android pt-br com mensagens multilinha e sistema`() {
        val txt = """
            12/03/2024 14:35 - As mensagens e as chamadas são protegidas com a criptografia de ponta a ponta.
            12/03/2024 14:36 - Maria Silva: Oi! Você vem amanhã?
            12/03/2024 14:37 - Eu: Vou sim
            levo o bolo
            13/03/2024 09:02 - Maria Silva: <Mídia oculta>
            13/03/2024 09:03 - Maria Silva: Ótimo: te espero às 15h
        """.trimIndent()
        val msgs = WhatsAppExportParser.parse(txt, "Maria Silva", zone)
        assertThat(msgs.map { it.sender }).containsExactly("Maria Silva", "Eu", "Maria Silva").inOrder()
        assertThat(msgs[1].text).isEqualTo("Vou sim\nlevo o bolo")
        assertThat(msgs[2].text).isEqualTo("Ótimo: te espero às 15h")
        val dt = Instant.ofEpochMilli(msgs[0].ts).atZone(zone)
        assertThat(listOf(dt.dayOfMonth, dt.monthValue, dt.year, dt.hour, dt.minute)).containsExactly(12, 3, 2024, 14, 36).inOrder()
    }

    @Test
    fun `exportacao ios com colchetes segundos e marcas invisiveis`() {
        val txt = "[05/01/25, 08:15:42] João: Bom dia\n‎[05/01/25, 08:16:01] João: ‎imagem ocultada\n[05/01/25, 20:01:00] Ana: Até mais"
        val msgs = WhatsAppExportParser.parse(txt, "Grupo", zone)
        assertThat(msgs.map { it.text }).containsExactly("Bom dia", "Até mais").inOrder()
        assertThat(Instant.ofEpochMilli(msgs[0].ts).atZone(zone).year).isEqualTo(2025)
    }

    @Test
    fun `formato americano 12h com mes primeiro`() {
        val txt = "3/14/24, 2:05 PM - Bob: hi\n3/15/24, 12:30 AM - Bob: late"
        val msgs = WhatsAppExportParser.parse(txt, "Bob", zone)
        val a = Instant.ofEpochMilli(msgs[0].ts).atZone(zone)
        val b = Instant.ofEpochMilli(msgs[1].ts).atZone(zone)
        assertThat(listOf(a.monthValue, a.dayOfMonth, a.hour)).containsExactly(3, 14, 14).inOrder()
        assertThat(b.hour).isEqualTo(0)
    }

    @Test
    fun `nome da conversa a partir do arquivo`() {
        assertThat(WhatsAppExportParser.chatNameFromFileName("Conversa do WhatsApp com Mãe.txt")).isEqualTo("Mãe")
        assertThat(WhatsAppExportParser.chatNameFromFileName("WhatsApp Chat with Bob.txt")).isEqualTo("Bob")
        assertThat(WhatsAppExportParser.chatNameFromFileName("_chat.txt")).isEqualTo("Conversa importada")
    }

    @Test
    fun `notificacao com messagingstyle de grupo`() {
        val n = WaNotification(
            "com.whatsapp", "Família (2 mensagens)", "Pai: chego 19h", "Família (2 mensagens)", true,
            listOf(Triple("Pai", "chego 19h", 1000L), Triple("Mãe", "traz pão", 2000L)), 3000, false,
        )
        val msgs = WhatsAppNotificationParser.parse(n)
        assertThat(msgs.map { it.chat }.toSet()).containsExactly("Família")
        assertThat(msgs.map { "${it.sender}:${it.text}" }).containsExactly("Pai:chego 19h", "Mãe:traz pão").inOrder()
    }

    @Test
    fun `ignora resumo e outros apps`() {
        val summary = WaNotification("com.whatsapp", "WhatsApp", "5 mensagens de 3 conversas", null, false, emptyList(), 1, true)
        assertThat(WhatsAppNotificationParser.parse(summary)).isEmpty()
        val other = WaNotification("com.telegram", "Ana", "oi", null, false, emptyList(), 1, false)
        assertThat(WhatsAppNotificationParser.parse(other)).isEmpty()
        val direct = WaNotification("com.whatsapp.w4b", "Loja X", "Seu pedido saiu", null, false, emptyList(), 5, false)
        assertThat(WhatsAppNotificationParser.parse(direct).single().sender).isEqualTo("Loja X")
    }

    @Test
    fun `repositorio deduplica e encontra conversa sem acento`() {
        val (db, _) = TestDb.open(vectors = false)
        val repo = WhatsAppRepo(db)
        val msgs = WhatsAppExportParser.parse("12/03/2024 14:36 - Mãe: Oi\n12/03/2024 14:37 - Eu: Oi mãe", "Mãe", zone)
        assertThat(repo.insert(msgs)).isEqualTo(2)
        assertThat(repo.insert(msgs)).isEqualTo(0)
        assertThat(repo.findChat("mae")).isEqualTo("Mãe")
        assertThat(repo.chats().single().count).isEqualTo(2)
        assertThat(repo.messages("Mãe").last().text).isEqualTo("Oi mãe")
        db.close()
    }
}
