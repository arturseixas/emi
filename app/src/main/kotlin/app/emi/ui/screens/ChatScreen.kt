package app.emi.ui.screens

import android.Manifest
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.emi.agent.Agent
import app.emi.agent.UiAction
import app.emi.agent.UiMessage
import app.emi.agent.UiSource
import app.emi.agent.UiWeb
import app.emi.llm.LlmService
import app.emi.ui.LocalGraph
import app.emi.ui.NavState
import app.emi.ui.Tab
import app.emi.ui.components.Banner
import app.emi.ui.components.ConfirmDialog
import app.emi.ui.components.DotOrb
import app.emi.ui.components.Glyph
import app.emi.ui.components.Key
import app.emi.ui.components.KeyKind
import app.emi.ui.components.Label
import app.emi.ui.components.MarkdownText
import app.emi.ui.components.Mood
import app.emi.ui.components.PixelIcon
import app.emi.ui.components.RoundKey
import app.emi.ui.components.Tag
import app.emi.ui.components.Toggle
import app.emi.ui.components.VoiceProblem
import app.emi.ui.components.VoiceStrip
import app.emi.ui.components.mood
import app.emi.ui.components.rememberMicStart
import app.emi.ui.components.rememberVoice
import app.emi.ui.openContent
import app.emi.ui.openUrl
import app.emi.ui.theme.Emi
import app.emi.ui.theme.EmiType

@Composable
fun ChatScreen(nav: NavState, openSource: (String) -> Unit) {
    val g = LocalGraph.current
    val agent = g.agent
    val messages by agent.messages.collectAsState()
    val busy by agent.busy.collectAsState()
    val llmState by g.llm.state.collectAsState()
    val settings by g.settings.flow.collectAsState(initial = null)
    var input by rememberSaveable { mutableStateOf("") }
    var web by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val webOn = web ?: settings?.webDefault ?: false
    val list = rememberLazyListState()
    var hasModel by remember { mutableStateOf(true) }
    val voice = rememberVoice { webOn }
    val micStart = rememberMicStart(voice)
    val vstate by voice.state.collectAsState()

    LaunchedEffect(nav.chatDraft) { nav.chatDraft?.let { input = it; nav.chatDraft = null } }
    val modelStates by g.models.states.collectAsState()
    // Recalcula quando um download termina ou o modelo escolhido muda (antes ficava preso no valor da abertura).
    LaunchedEffect(modelStates, llmState, settings?.llmModel) { hasModel = g.llm.selectedSpec() != null }
    LaunchedEffect(messages.size, messages.lastOrNull()?.text?.length) { if (messages.isNotEmpty()) list.animateScrollToItem(messages.size - 1) }

    val mood = when {
        vstate.active -> vstate.phase.mood()
        busy -> Mood.THINK
        llmState is LlmService.State.Error -> Mood.ALERT
        !hasModel -> Mood.SLEEP
        messages.lastOrNull()?.extra?.actions?.any { it.state == UiAction.STATE_DONE } == true -> Mood.HAPPY
        else -> Mood.IDLE
    }
    val status = when (val s = llmState) {
        is LlmService.State.Ready -> "${s.model} · ${s.backend}"
        is LlmService.State.Loading -> "carregando ${s.model} · ${s.backend}…"
        is LlmService.State.Error -> "erro no modelo"
        LlmService.State.NoModel -> "sem modelo"
        LlmService.State.Idle -> if (hasModel) "pronto" else "sem modelo"
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 14.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            DotOrb(mood, size = 40.dp, level = vstate.level)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("EMI", style = EmiType.title, color = Emi.colors.ink)
                Label(status, color = if (llmState is LlmService.State.Error) Emi.colors.error else Emi.colors.inkDim)
            }
            if (messages.isNotEmpty()) Key("Novo", { agent.newChat() }, kind = KeyKind.GHOST, compact = true, glyph = Glyph.PLUS)
        }
        (llmState as? LlmService.State.Error)?.let { Banner(it.message, Modifier.padding(horizontal = 16.dp)) }

        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (messages.isEmpty()) item { ChatEmpty(hasModel, { input = it }, { nav.systemSection = "models"; nav.tab = Tab.SYSTEM }) }
            items(messages, key = { it.id }) { m ->
                when (m.role) {
                    UiMessage.USER -> UserBubble(m.text)
                    else -> AssistantBlock(m, agent, openSource) { nav.systemSection = "models"; nav.tab = Tab.SYSTEM }
                }
            }
        }

        VoiceProblem(voice, onModels = { nav.systemSection = "models"; nav.tab = Tab.SYSTEM }, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
        if (vstate.active) {
            VoiceStrip(voice, Modifier.background(Emi.colors.bg).padding(horizontal = 12.dp, vertical = 8.dp))
        } else InputBar(
            value = input, onChange = { input = it }, busy = busy, web = webOn, onWeb = { web = it },
            onSend = { agent.send(input, webOn); input = "" }, onStop = { agent.stop() }, onMic = micStart,
        )
    }
}

@Composable
private fun ChatEmpty(hasModel: Boolean, onSuggestion: (String) -> Unit, onModels: () -> Unit) {
    val c = Emi.colors
    Column(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        DotOrb(if (hasModel) Mood.IDLE else Mood.SLEEP, size = 120.dp)
        Spacer(Modifier.height(28.dp))
        Text(if (hasModel) "Pergunte sobre seus prints, arquivos e mensagens." else "Falta o modelo de linguagem.", style = EmiType.heading, color = c.ink,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (!hasModel) {
            Spacer(Modifier.height(6.dp))
            Label("Gemma 4 E4B · 3,7 GB · baixado pelo app")
        }
        Spacer(Modifier.height(20.dp))
        if (!hasModel) {
            Key("Baixar modelos", onModels, kind = KeyKind.PRIMARY, glyph = Glyph.DOWNLOAD)
            Spacer(Modifier.height(28.dp))
            Label("Já funciona sem o modelo")
            Spacer(Modifier.height(8.dp))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            (if (hasModel) listOf(
                "Qual o valor do último Pix que aparece nos meus prints?",
                "O que a Ana me mandou no WhatsApp hoje?",
                "Me lembre amanhã às 9h de pagar a conta de luz",
                "Liga a lanterna",
            ) else listOf("Liga a lanterna", "Timer de 10 minutos", "Quanto de bateria eu tenho?", "Abre a câmera")).forEach { s ->
                Text(
                    s, style = EmiType.bodySmall, color = c.ink,
                    modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(c.surface).clickable { onSuggestion(s) }.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
internal fun UserBubble(text: String) {
    val c = Emi.colors
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        SelectionContainer {
            Text(
                text, style = EmiType.body, color = c.bg,
                modifier = Modifier.widthIn(max = 320.dp).clip(RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp)).background(c.ink).padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
internal fun AssistantBlock(m: UiMessage, agent: Agent, openSource: (String) -> Unit, onModels: () -> Unit) {
    val c = Emi.colors
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth()) {
        if (m.extra.trace.isNotEmpty()) {
            m.extra.trace.forEach { t -> Text("› $t", style = EmiType.mono, color = c.inkFaint) }
            Spacer(Modifier.height(6.dp))
        }
        if (m.text.isNotEmpty()) {
            val valid = remember(m.extra.sources) { m.extra.sources.map { it.n }.toSet() }
            SelectionContainer {
                MarkdownText(
                    m.text, validCitations = valid, streaming = m.streaming,
                    onCite = { n -> m.extra.sources.firstOrNull { it.n == n }?.let { openSource(it.uri) } },
                )
            }
        }
        if (m.streaming && m.text.isEmpty()) ThinkingDots()
        m.extra.web.forEach { WebCard(it) }
        if (m.extra.sources.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                m.extra.sources.forEach { s -> SourceChip(s) { openSource(s.uri) } }
            }
        }
        m.extra.actions.forEach { a ->
            Spacer(Modifier.height(10.dp))
            ActionCard(a, onRun = { agent.runAction(m.id, a) }, onCancel = { agent.cancelAction(m.id, a.id) }, onOpenFile = {
                if (a.tool == "open_note") openSource("emi://note/${a.args}") else ctx.openContent(Uri.parse(a.args), a.result)
            })
        }
        m.extra.notice?.let { notice ->
            Spacer(Modifier.height(8.dp))
            if (notice.contains("Sistema › Modelos")) Banner(notice, glyph = Glyph.DOWNLOAD) { Key("Abrir modelos", onModels, kind = KeyKind.PRIMARY, compact = true) }
            else Text(notice, style = EmiType.mono, color = c.inkFaint)
        }
        m.extra.error?.let { Spacer(Modifier.height(8.dp)); Banner(it, color = c.error) }
    }
}

@Composable
private fun ThinkingDots() {
    val t = rememberInfiniteTransition(label = "dots")
    val a by t.animateFloat(0.2f, 1f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "a")
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.padding(vertical = 6.dp)) {
        repeat(3) { i -> Box(Modifier.size(6.dp).alpha(if (i == 1) 1.2f - a else a).background(Emi.colors.ink, androidx.compose.foundation.shape.CircleShape)) }
    }
}

@Composable
private fun SourceChip(s: UiSource, onClick: () -> Unit) {
    val c = Emi.colors
    Row(
        Modifier.clip(RoundedCornerShape(14.dp)).background(c.surface).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp).widthIn(max = 240.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("${s.n}", style = EmiType.mono.copy(fontSize = androidx.compose.ui.unit.TextUnit(15f, androidx.compose.ui.unit.TextUnitType.Sp), fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = c.ink)
        Spacer(Modifier.width(6.dp))
        Column {
            Text(s.title, style = EmiType.bodySmall, color = c.ink, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Text((s.kind + (s.location?.let { " · $it" } ?: "")).uppercase(), style = EmiType.label, color = c.inkFaint, maxLines = 1)
        }
    }
}

@Composable
private fun WebCard(w: UiWeb) {
    val ctx = LocalContext.current
    Spacer(Modifier.height(8.dp))
    if (w.blocked != null) {
        Banner("O DuckDuckGo pediu verificação anti-robô para \"${w.query}\". Abra no navegador.", glyph = Glyph.WARN) {
            Key("Abrir no navegador", { ctx.openUrl(w.browserUrl) }, kind = KeyKind.PRIMARY, compact = true, glyph = Glyph.WEB)
        }
    }
}

@Composable
fun ActionCard(a: UiAction, onRun: () -> Unit, onCancel: () -> Unit, onOpenFile: () -> Unit) {
    val c = Emi.colors
    val ctx = LocalContext.current
    val g = LocalGraph.current
    var confirming by remember { mutableStateOf(false) }
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onRun() }
    // Ligar fonte pelo chat: a permissão de mídia é pedida aqui, no toque, e só depois a ação roda.
    val mediaPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onRun() }
    fun runEnableSource() {
        val keys = app.emi.agent.ToolExecutor.parse(a.args)["sources"].orEmpty().split(',')
        val ask = buildList {
            if (keys.any { it == "photos" || it == "screenshots" } && !g.indexer.hasImagePermission()) {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                if (android.os.Build.VERSION.SDK_INT >= 34) add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            }
            if ("audio" in keys && !g.indexer.hasAudioPermission()) add(Manifest.permission.READ_MEDIA_AUDIO)
        }
        if (ask.isEmpty()) onRun() else mediaPermissions.launch(ask.toTypedArray())
    }
    val glyph = when (a.tool) {
        "email_send" -> Glyph.MAIL; "whatsapp_open" -> Glyph.BUBBLE; "create_event" -> Glyph.CALENDAR; "set_alarm" -> Glyph.ALARM
        "set_reminder" -> Glyph.BELL; "delete_file" -> Glyph.TRASH; "edit_file" -> Glyph.EDIT; "open_note" -> Glyph.NOTE; "open_app" -> Glyph.APPS
        "enable_source" -> Glyph.SEARCH; "whatsapp_access" -> Glyph.BUBBLE; "open_settings" -> Glyph.SYSTEM; "device" -> Glyph.PLAY
        else -> Glyph.FILES
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(c.surface).padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PixelIcon(glyph, tint = c.ink, size = 16.dp)
            Spacer(Modifier.width(10.dp))
            Text(a.title, style = EmiType.heading, color = c.ink, modifier = Modifier.weight(1f))
            when (a.state) {
                UiAction.STATE_DONE -> Tag("feito", strong = true)
                UiAction.STATE_CANCELLED -> Tag("cancelado")
                UiAction.STATE_FAILED -> Tag("falhou", color = c.error)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(a.details, style = EmiType.mono, color = c.inkDim, maxLines = 14, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        a.warning?.let { Spacer(Modifier.height(8.dp)); Banner(it) }
        a.result?.takeIf { a.state != UiAction.STATE_WAITING && a.tool != "open_file" }?.let { Spacer(Modifier.height(6.dp)); Text(it, style = EmiType.bodySmall, color = if (a.state == UiAction.STATE_FAILED) c.error else c.ink) }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                a.state == UiAction.STATE_WAITING -> {
                    Key(a.buttonText, {
                        when {
                            a.confirm -> confirming = true
                            a.tool == "set_reminder" && !g.actions.canNotify() -> notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            a.tool == "enable_source" -> runEnableSource()
                            else -> onRun()
                        }
                    }, kind = if (a.tool == "delete_file") KeyKind.DANGER else KeyKind.PRIMARY, compact = true)
                    Key("Cancelar", onCancel, kind = KeyKind.GHOST, compact = true)
                }
                a.state == UiAction.STATE_DONE && (a.tool == "open_file" || a.tool == "open_note") -> Key(a.buttonText, onOpenFile, kind = KeyKind.SECONDARY, compact = true, glyph = Glyph.OPEN)
            }
        }
    }
    if (confirming) {
        ConfirmDialog(
            title = a.title, details = a.details, confirmText = a.buttonText, warning = a.warning, danger = a.tool == "delete_file",
            onConfirm = { confirming = false; onRun() }, onDismiss = { confirming = false },
        )
    }
}

@Composable
private fun InputBar(value: String, onChange: (String) -> Unit, busy: Boolean, web: Boolean, onWeb: (Boolean) -> Unit, onSend: () -> Unit, onStop: () -> Unit, onMic: () -> Unit) {
    val c = Emi.colors
    Column(Modifier.fillMaxWidth().background(c.bg).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Box(
                Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp)).background(c.surface)
                    .padding(horizontal = 18.dp, vertical = 13.dp),
            ) {
                if (value.isEmpty()) Text("Pergunte ou peça algo…", style = EmiType.body, color = c.inkFaint)
                BasicTextField(value, onChange, textStyle = EmiType.body.copy(color = c.ink), cursorBrush = SolidColor(c.accent), maxLines = 6, modifier = Modifier.fillMaxWidth())
            }
            Spacer(Modifier.width(8.dp))
            when {
                busy -> RoundKey(Glyph.STOP, "Parar", onStop, kind = KeyKind.SECONDARY, size = 48.dp)
                value.isBlank() -> RoundKey(Glyph.MIC, "Falar", onMic, kind = KeyKind.SECONDARY, size = 48.dp)
                else -> RoundKey(Glyph.SEND, "Enviar", onSend, kind = KeyKind.PRIMARY, size = 48.dp)
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Toggle("Web", web, onWeb)
            Spacer(Modifier.width(10.dp))
            Text(if (web) "buscas vão ao DuckDuckGo" else "só no aparelho", style = EmiType.mono, color = c.inkFaint)
        }
    }
}
