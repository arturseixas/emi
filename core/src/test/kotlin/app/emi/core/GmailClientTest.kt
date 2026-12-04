package app.emi.core

import app.emi.core.mail.GmailClient
import app.emi.core.mail.MailConfig
import app.emi.core.mail.OutgoingMail
import com.google.common.truth.Truth.assertThat
import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.GreenMailUtil
import com.icegreen.greenmail.util.ServerSetupTest
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.Properties
import javax.mail.Folder
import javax.mail.Session

/** Testa o cliente contra um servidor IMAP/SMTP local (GreenMail). */
class GmailClientTest {
    private lateinit var green: GreenMail
    private val events = mutableListOf<String>()
    private lateinit var client: GmailClient

    @Before
    fun setUp() {
        green = GreenMail(ServerSetupTest.SMTP_IMAP)
        green.start()
        green.setUser("eu@teste.com", "eu@teste.com", "senha-de-app")
        val cfg = MailConfig(
            "eu@teste.com", "senha-de-app",
            imapHost = "127.0.0.1", imapPort = ServerSetupTest.IMAP.port,
            smtpHost = "127.0.0.1", smtpPort = ServerSetupTest.SMTP.port, ssl = false,
        )
        client = GmailClient(cfg) { host, method, purpose, _, _, status, _ -> events += "$method|$purpose|$status|$host" }
        GreenMailUtil.sendTextEmail("eu@teste.com", "joao@empresa.com", "Reunião amanhã", "Podemos mudar para 15h?", ServerSetupTest.SMTP)
        GreenMailUtil.sendTextEmail("eu@teste.com", "loja@shop.com", "Seu pedido", "Pedido 123 enviado.", ServerSetupTest.SMTP)
    }

    @After
    fun tearDown() = green.stop()

    @Test
    fun `lista busca e le sem marcar como lido`() = runBlocking {
        val recent = client.recent(10)
        assertThat(recent).hasSize(2)
        assertThat(recent.none { it.seen }).isTrue()

        val found = client.search("Reunião", null)
        assertThat(found.single().fromAddress).isEqualTo("joao@empresa.com")

        val full = client.read(found.single().uid)!!
        assertThat(full.body).contains("Podemos mudar para 15h?")
        assertThat(full.summary.subject).isEqualTo("Reunião amanhã")

        // Depois de ler: continua NÃO lido no servidor.
        assertThat(client.recent(10).none { it.seen }).isTrue()
        assertThat(events.all { it.startsWith("IMAP|") }).isTrue()
    }

    @Test
    fun `controle - abrir em leitura e escrita marca como lido (o teste detecta)`() = runBlocking {
        val s = Session.getInstance(Properties())
        val store = s.getStore("imap")
        store.connect("127.0.0.1", ServerSetupTest.IMAP.port, "eu@teste.com", "senha-de-app")
        val f = store.getFolder("INBOX")
        f.open(Folder.READ_WRITE)
        f.getMessage(1).content // FETCH BODY[] sem PEEK
        f.close(false)
        store.close()
        assertThat(client.recent(10).count { it.seen }).isEqualTo(1)
    }

    @Test
    fun `envio por smtp com autenticacao`() = runBlocking {
        val r = client.send(OutgoingMail(listOf("joao@empresa.com"), subject = "Re: Reunião", body = "Pode ser às 15h.", inReplyTo = "<abc@x>"))
        assertThat(r.isSuccess).isTrue()
        val received = green.receivedMessages.last()
        assertThat(received.subject).isEqualTo("Re: Reunião")
        assertThat(received.getHeader("In-Reply-To")[0]).isEqualTo("<abc@x>")
        assertThat(events.last()).startsWith("SMTP|Enviar email confirmado|250")
    }

    @Test
    fun `senha errada falha no verify e nunca aparece no toString`() = runBlocking {
        val bad = GmailClient(MailConfig("eu@teste.com", "errada", imapHost = "127.0.0.1", imapPort = ServerSetupTest.IMAP.port, ssl = false)) { _, _, _, _, _, _, _ -> }
        assertThat(bad.verify().isFailure).isTrue()
        assertThat(MailConfig("a@b.com", "segredo123").toString()).doesNotContain("segredo123")
    }
}
