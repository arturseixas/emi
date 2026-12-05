package app.emi

import android.app.Notification
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.emi.agent.ToolExecutor
import app.emi.agent.TurnCtx
import app.emi.core.agent.IntentRouter
import app.emi.core.agent.TaintTracker
import app.emi.core.agent.ToolCall
import app.emi.core.agent.ToolCatalog
import app.emi.core.index.ChunkKind
import app.emi.core.index.Discovered
import app.emi.core.index.NewChunk
import app.emi.core.index.QueryParser
import app.emi.core.index.Source
import app.emi.core.whatsapp.WaMessage
import app.emi.index.Indexer
import app.emi.whatsapp.WaNotificationListener
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import java.time.ZonedDateTime

/**
 * O caminho das perguntas que falharam no aparelho: o app decide o que buscar, busca de verdade
 * no banco e entrega ao modelo fontes numeradas e avisos. Sem modelo (não roda no host).
 */
@RunWith(AndroidJUnit4::class)
class AssistantFlowTest {
    private val app = ApplicationProvider.getApplicationContext<TestApp>()
    private lateinit var g: AppGraph
    private lateinit var ex: ToolExecutor

    @Before
    fun setUp() {
        g = EmiApp.graphOf(app)
        ex = ToolExecutor(g)
    }

    private fun ctx(question: String = "") = TurnCtx(false, TaintTracker(), maxCharsPerSource = 500, maxSources = 4, question = question)

    private fun shot(uri: String, title: String, created: Long, ocr: String?) {
        val id = g.index.upsertDiscovered(Discovered(Source.SCREENSHOT, uri, title, "image/png", 10, created, created)).id
        if (ocr != null) {
            g.index.replaceChunks(id, listOf(NewChunk(ChunkKind.META, "Print · $title"), NewChunk(ChunkKind.OCR, ocr)))
            g.index.markIndexed(id)
        }
    }

    @Test
    fun `ultimo pix nos prints - roteia, acha o mais recente e avisa o que falta ler`() = runBlocking {
        val now = System.currentTimeMillis()
        shot("content://media/external/images/media/1", "Screenshot_1.png", now - 5 * 86_400_000L, "Pix enviado Valor R$ 80,00 Banco")
        shot("content://media/external/images/media/2", "Screenshot_2.png", now - 2 * 86_400_000L, "Comprovante Pix Valor R$ 1.250,00 para Maria")
        shot("content://media/external/images/media/3", "Screenshot_3.png", now - 1 * 86_400_000L, "joao Curtido por ana e outras pessoas Seguir")
        shot("content://media/external/images/media/4", "Screenshot_4.png", now - 3_600_000L, null) // novo, ainda não lido

        val text = "Qual o valor do último Pix que aparece nos meus prints?"
        val route = IntentRouter.route(text, ZonedDateTime.now())
        assertThat(route.intent).isEqualTo(IntentRouter.Intent.LOCAL)
        val c = ctx(text)
        val found = ex.localSearch(route.local, c, 4)
        assertThat(found.refs.first().text).contains("1.250,00")
        assertThat(c.sources.first().uri).endsWith("/2")
        // Sem permissão de fotos no teste: o app diz isso e quantos itens faltam ler.
        assertThat(found.notes.joinToString()).contains("permissão")
        assertThat(ToolExecutor.parse(c.actions.first().args)["ask"]).isEqualTo(text)
        assertThat(found.notes.joinToString()).contains("ainda não foram lidos")
        // E oferece o cartão que pede a permissão na hora e refaz a pergunta.
        val fix = c.actions.single()
        assertThat(fix.tool).isEqualTo("enable_source")
        assertThat(ToolExecutor.parse(fix.args)["sources"]).contains("screenshots")
        assertThat(fix.confirm).isFalse()

        val ig = ex.localSearch(QueryParser.parse("última print do Instagram", ZonedDateTime.now()), ctx(), 4)
        assertThat(ig.refs.first().uri).endsWith("/3")
    }

    @Test
    fun `whatsapp - diagnostico quando nada chegou e ferramenta sempre disponivel`() = runBlocking {
        assertThat(ToolCatalog.available(false, false, true).map { it.name }).contains("whatsapp_recent")
        val c = ctx()
        val r = ex.whatsAppContext(null, "qual foi a última mensagem que me mandaram?", null, c)
        assertThat(r.refs).isEmpty()
        val notes = r.notes.joinToString(" ")
        assertThat(notes).contains("acesso às notificações")
        assertThat(notes).contains("Nenhuma mensagem do WhatsApp guardada")
        assertThat(c.actions.single().tool).isEqualTo("whatsapp_access")
        assertThat(c.actions.single().args).isEqualTo("listener")
        val tool = ex.execute(ToolCall("whatsapp_recent", ToolCall.parseArgs("{}")), ctx())
        assertThat(tool).contains("Caixa › WhatsApp")
    }

    @Test
    fun `whatsapp - ultima mensagem, conversa da mae e parentesco sem conversa`() = runBlocking {
        val now = System.currentTimeMillis()
        g.whatsapp.insert(
            listOf(
                WaMessage("Mãe ❤️", "Mãe ❤️", "Filho, já almoçou?", now - 7_200_000L, "notification"),
                WaMessage("Mãe ❤️", "Mãe ❤️", "Me liga quando puder", now - 3_600_000L, "notification"),
                WaMessage("Trabalho", "Carlos", "Reunião às 15h amanhã", now - 600_000L, "notification"),
            ),
        )
        val chats = g.whatsapp.chats().map { it.chat }

        val last = IntentRouter.route("Qual foi a última mensagem que me mandaram?", ZonedDateTime.now(), knownChats = chats)
        val c1 = ctx()
        val r1 = ex.whatsAppContext(last.chatHint, "Qual foi a última mensagem que me mandaram?", last.local, c1)
        assertThat(r1.refs.first().title).isEqualTo("Trabalho") // a conversa mais recente vem primeiro
        assertThat(r1.refs.first().text).contains("Carlos: Reunião às 15h amanhã")
        assertThat(r1.refs[1].text).contains("Me liga quando puder")

        val mae = IntentRouter.route("Vamos dizer aqui do contato da minha mãe", ZonedDateTime.now(), previous = IntentRouter.Intent.WHATSAPP, knownChats = chats)
        assertThat(mae.intent).isEqualTo(IntentRouter.Intent.WHATSAPP)
        val r2 = ex.whatsAppContext(mae.chatHint, "Vamos dizer aqui do contato da minha mãe", mae.local, ctx())
        assertThat(r2.refs.single().title).isEqualTo("Mãe ❤️")
        assertThat(r2.refs.single().text.lines()[1]).contains("Me liga quando puder") // mais recente primeiro

        val r3 = ex.whatsAppContext(null, "o que meu pai disse?", null, ctx())
        assertThat(r3.refs).isEmpty()
        assertThat(r3.notes.joinToString()).contains("Não encontrei conversa para \"pai\"")
        assertThat(r3.notes.joinToString()).contains("Mãe ❤️")
    }

    @Test
    fun `notificacao do WhatsApp (MessagingStyle) e guardada e indexada`() = runBlocking {
        val now = System.currentTimeMillis()
        val ana = Person.Builder().setName("Ana").build()
        val style = NotificationCompat.MessagingStyle(Person.Builder().setName("Você").build())
            .addMessage("Oi! Chego às 19h", now - 60_000, ana)
            .addMessage("Leva o carregador?", now, ana)
        val n: Notification = NotificationCompat.Builder(app, "x").setSmallIcon(android.R.drawable.sym_def_app_icon)
            .setContentTitle("Ana").setContentText("Leva o carregador?").setStyle(style).build()
        @Suppress("DEPRECATION")
        val sbn = StatusBarNotification("com.whatsapp", "com.whatsapp", 7, null, Process.myUid(), 0, 0, n, Process.myUserHandle(), now)
        val service = Robolectric.buildService(WaNotificationListener::class.java).create().get()
        service.onNotificationPosted(sbn)
        // Notificação de outro app é ignorada.
        @Suppress("DEPRECATION")
        service.onNotificationPosted(StatusBarNotification("com.other", "com.other", 8, null, Process.myUid(), 0, 0, n, Process.myUserHandle(), now))

        val deadline = System.currentTimeMillis() + 10_000
        while (g.whatsapp.count() < 2 && System.currentTimeMillis() < deadline) Thread.sleep(50)
        val msgs = g.whatsapp.messages("Ana")
        assertThat(msgs.map { it.text }).containsExactly("Oi! Chego às 19h", "Leva o carregador?").inOrder()
        assertThat(msgs.first().sender).isEqualTo("Ana")
        assertThat(g.whatsapp.chats().map { it.chat }).containsExactly("Ana")
        // Repostar a mesma notificação não duplica.
        service.onNotificationPosted(sbn)
        Thread.sleep(300)
        assertThat(g.whatsapp.count()).isEqualTo(2)
        // Entrou no índice: a busca local acha.
        val deadline2 = System.currentTimeMillis() + 5_000
        while (g.index.getByUri(Indexer.waUri("Ana")) == null && System.currentTimeMillis() < deadline2) Thread.sleep(50)
        val hits = g.search.search("carregador", null, setOf(Source.WHATSAPP))
        assertThat(hits.single().item.title).isEqualTo("WhatsApp · Ana")
    }
}
