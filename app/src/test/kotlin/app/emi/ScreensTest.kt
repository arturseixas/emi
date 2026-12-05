package app.emi

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.emi.quick.QuickActivity
import app.emi.ui.components.VoiceStrip
import app.emi.ui.screens.QuickScreen
import app.emi.ui.theme.Emi
import app.emi.voice.Heard
import app.emi.voice.VoiceController
import app.emi.voice.VoiceInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.hasSetTextAction

import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.emi.agent.UiAction
import app.emi.agent.UiExtra
import app.emi.agent.UiSource
import app.emi.core.index.ChunkKind
import app.emi.core.index.Discovered
import app.emi.core.index.NewChunk
import app.emi.core.index.Source
import app.emi.core.whatsapp.WhatsAppExportParser
import app.emi.ui.EmiRoot
import app.emi.ui.LocalGraph
import app.emi.ui.theme.EmiTheme
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renderiza as telas reais do app (Robolectric + gráficos nativos) com dados de TESTE inseridos no banco.
 * As imagens vão para app/build/outputs/roborazzi/.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h892dp-xxhdpi")
@OptIn(ExperimentalRoborazziApi::class)
class ScreensTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val g get() = EmiApp.graphOf(compose.activity)
    private fun out(name: String) = "build/outputs/roborazzi/$name.png"

    private fun show(dark: Boolean = true) {
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides g) { EmiTheme(dark = dark) { EmiRoot(null, onSharedHandled = {}) } }
        }
        compose.waitForIdle()
    }

    private fun tab(label: String) { compose.onNodeWithText(label, ignoreCase = true).performClick(); compose.waitForIdle() }
    private fun chip(label: String) { compose.onNodeWithText(label, ignoreCase = true).performScrollTo().performClick(); compose.waitForIdle() }

    /** Listas carregam em Dispatchers.IO, que o waitForIdle não acompanha. */
    private fun waitText(text: String, substring: Boolean = false) {
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    private fun seedIndex() {
        val now = System.currentTimeMillis()
        fun add(src: Source, uri: String, title: String, mime: String, vararg chunks: NewChunk) {
            val r = g.index.upsertDiscovered(Discovered(src, uri, title, mime, 120_000, now - 86_400_000, now - 86_400_000))
            g.index.replaceChunks(r.id, chunks.toList())
            g.index.markIndexed(r.id)
        }
        add(Source.PDF, "content://teste/contrato.pdf", "contrato-aluguel.pdf", "application/pdf",
            NewChunk(ChunkKind.TEXT, "CONTRATO DE LOCAÇÃO RESIDENCIAL. Valor mensal do aluguel: R$ 2.300,00, reajuste anual pelo IPCA.", page = 1),
            NewChunk(ChunkKind.TEXT, "Cláusula 7: o vencimento do aluguel é todo dia 5.", page = 2))
        add(Source.SCREENSHOT, "content://teste/print1.png", "Screenshot_pix.png", "image/png",
            NewChunk(ChunkKind.META, "Print de 03/12/2026 · pasta Screenshots"),
            NewChunk(ChunkKind.OCR, "Pix enviado R$ 2.300,00 para Imobiliária Central. Aluguel dezembro."))
        add(Source.AUDIO, "content://teste/reuniao.m4a", "Gravação reunião.m4a", "audio/mp4",
            NewChunk(ChunkKind.TRANSCRIPT, "Ficou combinado renovar o contrato de aluguel por mais 30 meses.", startMs = 125_000, endMs = 160_000))
        val n = g.notes.create("Wi-fi do escritório", "A senha fica com a Ana da recepção.")
        g.indexer.indexNote(n)
        g.notes.create("Compras", "Pão, café, filtro de água")
    }

    private fun seedWhatsApp() {
        val txt = """
            03/12/2026 19:02 - Mãe: Filho, vem jantar amanhã?
            03/12/2026 19:05 - Eu: Vou sim!
            04/12/2026 08:10 - Mãe: Traz o pão de queijo 😄
        """.trimIndent()
        g.whatsapp.insert(WhatsAppExportParser.parse(txt, "Mãe"))
        g.indexer.indexWhatsAppChats(setOf("Mãe"))
    }

    private fun seedChat() {
        val json = Json { encodeDefaults = true }
        g.chats.add(1, "user", "Quanto é o aluguel e quando vence?")
        val extra = UiExtra(
            sources = listOf(
                UiSource(1, 1, "contrato-aluguel.pdf", "PDF", "content://teste/contrato.pdf", "página 1", "Valor mensal do aluguel: R$ 2.300,00"),
                UiSource(2, 1, "contrato-aluguel.pdf", "PDF", "content://teste/contrato.pdf", "página 2", "vencimento do aluguel é todo dia 5"),
            ),
            trace = listOf("Buscou no celular: \"aluguel vencimento\" (2)"),
        )
        g.chats.add(1, "assistant", "O aluguel é R$ 2.300,00 por mês [1] e vence todo dia 5 [2].", json.encodeToString(UiExtra.serializer(), extra))
        g.chats.add(1, "user", "Manda um email pra imobiliaria@exemplo.com avisando que pago dia 5.")
        val extra2 = UiExtra(actions = listOf(UiAction("a1", "email_send", "{}", "Enviar email?", "Para: imobiliaria@exemplo.com\nAssunto: Aluguel de dezembro\n\nOlá! Confirmo o pagamento no dia 5.", confirm = true, buttonText = "Enviar")))
        g.chats.add(1, "assistant", "Preparei o rascunho. Ele só sai se você tocar em Enviar e confirmar.", json.encodeToString(UiExtra.serializer(), extra2))
    }

    @Test fun chatVazio() { show(); compose.onRoot().captureRoboImage(out("01_chat_vazio")) }

    @Test fun chatComFontesECartao() {
        seedIndex(); seedChat(); show()
        compose.onRoot().captureRoboImage(out("02_chat_fontes_cartao"))
        compose.onNodeWithText("Enviar", ignoreCase = true).performClick()
        compose.waitForIdle()
        captureScreenRoboImage(out("03_chat_confirmar_envio"))
    }

    /** A resposta da captura de tela do usuário: Markdown cru e citações sem fonte. Agora vira lista com negrito e sem [n] falsos. */
    @Test fun chatMarkdown() {
        val json = Json { encodeDefaults = true }
        g.chats.add(1, "user", "Bom, o que tipo de coisa você consegue fazer?")
        g.chats.add(1, "assistant", """
            Olá! Eu sou a Emi, sua assistente pessoal no celular. Posso ajudar com:

            *   **Pesquisar informações** na internet [2].
            *   **Gerenciar sua agenda** (criar eventos, alarmes e lembretes) [6].
            *   **Organizar arquivos** (criar, ler, editar e deletar) [5].
            *   **Abrir aplicativos** instalados no seu celular [5].

            O que você gostaria de fazer primeiro?
        """.trimIndent())
        g.chats.add(1, "user", "Qual foi a última mensagem que me mandaram?")
        val extra = UiExtra(
            sources = listOf(UiSource(7, null, "WhatsApp · Trabalho", "WhatsApp", "emi://wa/Trabalho", "05/12 20:50", "Reunião às 15h amanhã")),
            trace = listOf("Leu mensagens do WhatsApp recentes (3)"),
        )
        g.chats.add(1, "assistant", "A última foi do **Carlos**, no grupo *Trabalho*, às 20:50: “Reunião às 15h amanhã” [7].", json.encodeToString(UiExtra.serializer(), extra))
        show()
        waitText("Pesquisar informações", substring = true)
        check(compose.onAllNodesWithText("**", substring = true).fetchSemanticsNodes().isEmpty()) { "Markdown cru na tela" }
        check(compose.onAllNodesWithText("[5]", substring = true).fetchSemanticsNodes().isEmpty()) { "citação sem fonte na tela" }
        check(compose.onAllNodesWithText("[7]", substring = true).fetchSemanticsNodes().isNotEmpty()) { "citação válida sumiu" }
        compose.onRoot().captureRoboImage(out("14_chat_markdown"))
    }

    @Test fun chatLigarPrints() {
        val json = Json { encodeDefaults = true }
        g.chats.add(1, "user", "Qual o valor do último Pix que aparece nos meus prints?")
        val action = app.emi.agent.UiAction(
            "a1", "enable_source", app.emi.agent.ToolExecutor.json(mapOf("sources" to "screenshots", "ask" to "Qual o valor do último Pix que aparece nos meus prints?")),
            "Ligar Prints", "Prints está desligado em Sistema › Indexação.\nO Android vai pedir acesso a fotos.\nTudo é lido no celular. Depois eu busco de novo.",
            false, "Ligar e buscar de novo",
        )
        val extra = UiExtra(actions = listOf(action), trace = listOf("Buscou no celular: prints, mais recentes primeiro, com \"pix\" (0)"))
        g.chats.add(1, "assistant", "Ainda não consigo ver seus prints: a fonte **Prints** está desligada. Toque no cartão abaixo para ligar; eu leio os mais recentes e busco o Pix de novo.", json.encodeToString(UiExtra.serializer(), extra))
        show()
        waitText("Ligar Prints")
        compose.onRoot().captureRoboImage(out("15_chat_ligar_prints"))
    }

    /** O app segue o tema do sistema: as mesmas telas no modo claro. */
    @Test fun chatClaro() {
        seedChat(); show(dark = false)
        waitText("Enviar email?")
        compose.onRoot().captureRoboImage(out("16_claro_chat"))
    }

    @Test fun caixaWhatsAppClaro() {
        seedWhatsApp(); show(dark = false); tab("CAIXA"); tab("WhatsApp"); waitText("Mãe")
        compose.onRoot().captureRoboImage(out("17_claro_whatsapp"))
    }

    @Test fun busca() {
        seedIndex(); show(); tab("BUSCA")
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("aluguel")
        compose.onAllNodes(hasSetTextAction()).onFirst().performImeAction()
        waitText("Só por palavras", substring = true)
        compose.onRoot().captureRoboImage(out("04_busca"))
    }

    @Test fun arquivos() { seedIndex(); show(); tab("ARQUIVOS"); waitText("Compras"); compose.onRoot().captureRoboImage(out("05_arquivos_notas")) }

    @Test fun caixaEmailSemConta() { show(); tab("CAIXA"); compose.onRoot().captureRoboImage(out("06_caixa_email")) }

    @Test fun caixaWhatsApp() {
        seedWhatsApp(); show(); tab("CAIXA"); tab("WhatsApp"); waitText("Mãe")
        compose.onRoot().captureRoboImage(out("07_caixa_whatsapp"))
        compose.onNodeWithText("Mãe").performClick(); waitText("Traz o pão de queijo", substring = true)
        compose.onRoot().captureRoboImage(out("08_whatsapp_conversa"))
    }

    @Test fun caixaLembretes() {
        g.reminders.add("Ligar para o banco", System.currentTimeMillis() + 3 * 3600_000L)
        show(); tab("CAIXA"); tab("Lembretes"); waitText("Ligar para o banco")
        compose.onRoot().captureRoboImage(out("09_caixa_lembretes"))
    }

    @Test fun sistemaModelos() { show(); tab("SISTEMA"); compose.onRoot().captureRoboImage(out("10_sistema_modelos")) }

    @Test fun sistemaIndexacao() { seedIndex(); show(); tab("SISTEMA"); tab("Indexação"); waitText("Nota"); compose.onRoot().captureRoboImage(out("11_sistema_indexacao")) }

    @Test fun sistemaEmail() { show(); tab("SISTEMA"); tab("Email"); compose.onRoot().captureRoboImage(out("12_sistema_email")) }

    @Test fun sistemaRegistro() {
        g.egress.onEgress("html.duckduckgo.com", "POST", "Busca na web: previsão do tempo", 120, 18_000, 200, "")
        show(); tab("SISTEMA"); chip("Registro de saída"); waitText("html.duckduckgo.com")
        compose.onRoot().captureRoboImage(out("13_sistema_registro"))
    }

    // ---------------- Voz e acesso rápido ----------------

    @Test fun sistemaVozAtalhos() {
        show(); tab("SISTEMA"); chip("Voz e atalhos"); waitText("Começar ouvindo")
        compose.onRoot().captureRoboImage(out("18_sistema_voz_atalhos"))
    }

    /** Voz natural "baixada": arquivos esparsos com o tamanho certo e o marcador de conferência. */
    private fun fakeVoiceModel(on: Boolean) {
        val s = app.emi.models.ModelCatalog.byId(app.emi.voice.NeuralSpeaker.MODEL_ID)!!
        if (!on) { g.models.delete(s); return }
        s.parts.forEach { p ->
            val f = g.models.fileFor(s, p)
            f.parentFile!!.mkdirs()
            java.io.RandomAccessFile(f, "rw").use { it.setLength(p.sizeBytes) }
        }
        java.io.File(g.models.dir, s.file + ".sha256").writeText(s.verifyTag)
        g.models.refresh(s.id)
    }

    @Test fun sistemaVozNatural() {
        fakeVoiceModel(true)
        try {
            show(); tab("SISTEMA"); chip("Voz e atalhos"); waitText("Ritmo")
            compose.onNodeWithText("Testar voz").performScrollTo()
            compose.waitForIdle()
            compose.onRoot().captureRoboImage(out("23_sistema_voz_natural"))
        } finally { fakeVoiceModel(false) }
    }

    @Test fun sistemaModelosVoz() {
        show(); tab("SISTEMA")
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Supertonic 3"))
        waitText("Baixar 401 MB")
        compose.onRoot().captureRoboImage(out("24_sistema_modelo_voz"))
    }

    @Test fun sistemaMemoria() {
        g.memory.clear()
        listOf("Meu nome é Artur", "Minha filha se chama Ana", "Moro em Recife", "Sou alérgico a dipirona").forEach { g.memory.add(it) }
        try {
            show(); tab("SISTEMA"); chip("Memória"); waitText("Minha filha se chama Ana")
            compose.onRoot().captureRoboImage(out("25_sistema_memoria"))
        } finally { g.memory.clear() }
    }

    /** A folha por cima de outro app (aqui, um fundo neutro no lugar do app aberto). */
    private fun showQuick(dark: Boolean = true) {
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides g) {
                EmiTheme(dark = dark) {
                    Box(Modifier.fillMaxSize().background(Color(0xFF3A4048))) {
                        QuickScreen(bubble = false, mode = QuickActivity.MODE_TEXT, request = 0, onClose = {}, onOpenApp = {})
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun rapidoVazio() { showQuick(); compose.onRoot().captureRoboImage(out("19_rapido_vazio")) }

    @Test fun rapidoComando() {
        showQuick()
        compose.onNodeWithText("Timer de 10 minutos").performClick()
        waitText("Timer de 10 minutos começou.")
        compose.onRoot().captureRoboImage(out("20_rapido_comando"))
    }

    @Test fun rapidoClaro() { showQuick(dark = false); compose.onRoot().captureRoboImage(out("21_claro_rapido")) }

    @Test fun vozOuvindo() {
        val mic = object : VoiceInput {
            var cb: ((Heard) -> Unit)? = null
            override val name = "teste"
            override fun start(onEvent: (Heard) -> Unit) { cb = onEvent }
            override fun finish() = Unit
            override fun cancel() = Unit
        }
        val vc = VoiceController(compose.activity.applicationContext, g, CoroutineScope(SupervisorJob()), { false }, inputOverride = mic)
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides g) {
                EmiTheme(dark = true) {
                    Box(Modifier.fillMaxSize().background(Emi.colors.bg).padding(16.dp), contentAlignment = Alignment.BottomCenter) {
                        VoiceStrip(vc, orb = 52.dp)
                    }
                }
            }
        }
        compose.runOnUiThread { vc.start() }
        compose.waitUntil(5_000) { vc.state.value.phase == VoiceController.Phase.LISTENING }
        compose.runOnUiThread { mic.cb?.invoke(Heard.Level(0.7f)); mic.cb?.invoke(Heard.Partial("quanto de bateria eu tenho")) }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage(out("22_voz_ouvindo"))
        compose.runOnUiThread { vc.cancel() }
    }
}
