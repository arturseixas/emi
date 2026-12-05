package app.emi.ui.screens

import android.Manifest
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.emi.core.agent.UntrustedContent
import app.emi.core.db.Reminder
import app.emi.core.mail.MailFull
import app.emi.core.mail.MailSummary
import app.emi.core.mail.OutgoingMail
import app.emi.core.whatsapp.WaChatSummary
import app.emi.core.whatsapp.WaMessage
import app.emi.index.Indexer
import app.emi.ui.InboxTarget
import app.emi.ui.LocalGraph
import app.emi.ui.NavState
import app.emi.ui.Tab
import app.emi.ui.components.Banner
import app.emi.ui.components.ConfirmDialog
import app.emi.ui.components.EmptyState
import app.emi.ui.components.Field
import app.emi.ui.components.Glyph
import app.emi.ui.components.Key
import app.emi.ui.components.KeyKind
import app.emi.ui.components.Label
import app.emi.ui.components.Led
import app.emi.ui.components.Mood
import app.emi.ui.components.Panel
import app.emi.ui.components.PixelIcon
import app.emi.ui.components.RoundKey
import app.emi.ui.components.ScreenHeader
import app.emi.ui.components.SwitchRow
import app.emi.ui.components.Tag
import app.emi.ui.components.Toggle
import app.emi.ui.dbVersion
import app.emi.ui.fmtDate
import app.emi.ui.safeStart
import app.emi.ui.theme.Emi
import app.emi.ui.theme.EmiType
import app.emi.ui.toast
import app.emi.whatsapp.WaBridge
import app.emi.whatsapp.WaImporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar

@Composable
fun InboxScreen(nav: NavState) {
    var tab by rememberSaveable { mutableStateOf(0) }
    LaunchedEffect(nav.inboxTarget) {
        when (nav.inboxTarget) {
            is InboxTarget.Mail -> tab = 0
            is InboxTarget.WhatsApp -> tab = 1
            null -> {}
        }
    }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("CAIXA", listOf("email · leitura não marca como lido", "whatsapp · nada é enviado sem seu toque", "lembretes do Emi")[tab])
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Toggle("Email", tab == 0, { tab = 0 })
            Toggle("WhatsApp", tab == 1, { tab = 1 })
            Toggle("Lembretes", tab == 2, { tab = 2 })
        }
        Spacer(Modifier.height(10.dp))
        Box(Modifier.weight(1f)) {
            when (tab) {
                0 -> MailTab(nav)
                1 -> WhatsAppTab(nav)
                else -> RemindersTab()
            }
        }
    }
}

// ---------------------------------------------------------------- Email

private sealed interface MailView {
    data object List : MailView
    data class Read(val uid: Long) : MailView
    data class Compose(val to: String, val cc: String, val subject: String, val body: String, val inReplyTo: String?, val original: MailFull?) : MailView
}

@Composable
private fun MailTab(nav: NavState) {
    val g = LocalGraph.current
    var configured by remember { mutableStateOf<Boolean?>(null) }
    var view by remember { mutableStateOf<MailView>(MailView.List) }
    LaunchedEffect(Unit) { configured = g.mail.configured() }
    LaunchedEffect(nav.inboxTarget) {
        (nav.inboxTarget as? InboxTarget.Mail)?.let { view = MailView.Read(it.uid); nav.inboxTarget = null }
    }
    when (configured) {
        null -> {}
        false -> EmptyState(
            Mood.IDLE, "Gmail não configurado",
            "Use uma senha de app do Google (não a sua senha normal). Ela é digitada só em Sistema › Email e fica criptografada no Android Keystore.",
            action = { Key("Configurar", { nav.systemSection = "mail"; nav.tab = Tab.SYSTEM }, kind = KeyKind.PRIMARY) },
        )
        true -> when (val v = view) {
            MailView.List -> MailList(onOpen = { view = MailView.Read(it) }, onNew = { view = MailView.Compose("", "", "", "", null, null) })
            is MailView.Read -> MailRead(v.uid, onBack = { view = MailView.List }, onReply = { full, body ->
                val subj = full.summary.subject.let { if (it.startsWith("Re:", true)) it else "Re: $it" }
                view = MailView.Compose(full.summary.fromAddress, "", subj, body, full.messageId, full)
            })
            is MailView.Compose -> MailCompose(v, onBack = { view = if (v.original != null) MailView.Read(v.original.summary.uid) else MailView.List }, onSent = { view = MailView.List })
        }
    }
}

@Composable
private fun MailList(onOpen: (Long) -> Unit, onNew: () -> Unit) {
    val g = LocalGraph.current
    val c = Emi.colors
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var mails by remember { mutableStateOf<List<MailSummary>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    fun load() = scope.launch {
        loading = true; error = null
        runCatching { if (query.isBlank()) g.mail.recent(30) else g.mail.search(query.trim(), null, 30) }
            .onSuccess { mails = it }.onFailure { error = it.message ?: it.javaClass.simpleName }
        loading = false
    }
    LaunchedEffect(Unit) { if (mails == null) load() }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.Bottom) {
            Field(query, { query = it }, "Buscar no Gmail", Modifier.weight(1f), placeholder = "assunto, remetente ou texto")
            Spacer(Modifier.width(8.dp))
            RoundKey(Glyph.SEARCH, "Buscar", { load() }, kind = KeyKind.PRIMARY, enabled = !loading)
            Spacer(Modifier.width(6.dp))
            RoundKey(Glyph.EDIT, "Novo email", onNew, kind = KeyKind.GHOST)
        }
        Spacer(Modifier.height(8.dp))
        if (loading) Text("Conectando ao Gmail (IMAP, somente leitura)…", style = EmiType.mono, color = c.inkDim, modifier = Modifier.padding(horizontal = 16.dp))
        error?.let { Banner("Falha no Gmail: $it", Modifier.padding(horizontal = 16.dp), color = c.error) { Key("Tentar de novo", { load() }, compact = true, kind = KeyKind.GHOST) } }
        val list = mails ?: return@Column
        if (list.isEmpty() && !loading) EmptyState(Mood.IDLE, "Nada aqui", if (query.isBlank()) "Caixa de entrada vazia." else "Nenhum email encontrado para \"$query\".")
        LazyColumn(contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(list, key = { it.uid }) { m ->
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surface).border(1.dp, c.line, RoundedCornerShape(12.dp)).clickable { onOpen(m.uid) }.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Led(!m.seen)
                        Spacer(Modifier.width(8.dp))
                        Text(m.from.ifBlank { m.fromAddress }, style = EmiType.body.copy(fontWeight = if (m.seen) FontWeight.Normal else FontWeight.Bold), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Label(fmtDate(m.date))
                    }
                    Text(m.subject.ifBlank { "(sem assunto)" }, style = EmiType.bodySmall, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (m.snippet.isNotBlank()) Text(m.snippet, style = EmiType.bodySmall, color = c.inkFaint, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun MailRead(uid: Long, onBack: () -> Unit, onReply: (MailFull, String) -> Unit) {
    val g = LocalGraph.current
    val c = Emi.colors
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var mail by remember { mutableStateOf<MailFull?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var summary by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var intent by rememberSaveable { mutableStateOf("") }
    val agentBusy by g.agent.busy.collectAsState()
    LaunchedEffect(uid) { runCatching { g.mail.read(uid) }.onSuccess { mail = it; if (it == null) error = "Email não encontrado" }.onFailure { error = it.message } }

    suspend fun needLlm(): Boolean {
        if (g.llm.selectedSpec() == null) { ctx.toast("Baixe um modelo Gemma em Sistema › Modelos."); return false }
        if (agentBusy) { ctx.toast("O chat está gerando uma resposta. Tente em seguida."); return false }
        return true
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundKey(Glyph.BACK, "Voltar", onBack, kind = KeyKind.GHOST, size = 38.dp)
            Spacer(Modifier.width(10.dp))
            Label("Email · somente leitura")
        }
        error?.let { Text(it, color = c.error, modifier = Modifier.padding(16.dp)) }
        val m = mail ?: return@Column
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp)) {
            Text(m.summary.subject.ifBlank { "(sem assunto)" }, style = EmiType.heading, color = c.ink)
            Spacer(Modifier.height(4.dp))
            Text("${m.summary.from} <${m.summary.fromAddress}>", style = EmiType.bodySmall, color = c.inkDim)
            Label("${fmtDate(m.summary.date)} · para ${m.to.joinToString().take(80)}")
            if (UntrustedContent.looksLikeInjection(m.body)) {
                Spacer(Modifier.height(8.dp))
                Banner("Este email contém frases que parecem comandos para assistentes. O Emi trata tudo como texto e não obedece.", color = c.warn)
            }
            if (m.attachments.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { m.attachments.take(4).forEach { Tag(it.take(24)) } }
            }
            summary?.let {
                Spacer(Modifier.height(12.dp))
                Panel(title = "Resumo do Emi", accent = true) { app.emi.ui.components.MarkdownText(it) }
            }
            Spacer(Modifier.height(12.dp))
            SelectionContainer { Text(m.body.take(20_000), style = EmiType.body, color = c.inkDim) }
            Spacer(Modifier.height(16.dp))
            Field(intent, { intent = it }, "Orientação para a resposta (opcional)", placeholder = "ex.: aceito, mas só às 15h")
            busy?.let { Spacer(Modifier.height(8.dp)); Text(it, style = EmiType.mono, color = c.orange) }
        }
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Key("Resumir", {
                scope.launch {
                    if (!needLlm()) return@launch
                    busy = "Resumindo no aparelho…"
                    runCatching { g.assist.summarizeMail(m) }.onSuccess { summary = it }.onFailure { ctx.toast("Falhou: ${it.message}") }
                    busy = null
                }
            }, kind = KeyKind.GHOST, glyph = Glyph.SPARK, compact = true, enabled = busy == null)
            Key("Rascunhar", {
                scope.launch {
                    if (!needLlm()) return@launch
                    busy = "Escrevendo rascunho…"
                    runCatching { g.assist.draftMailReply(m, intent) }.onSuccess { onReply(m, it) }.onFailure { ctx.toast("Falhou: ${it.message}") }
                    busy = null
                }
            }, kind = KeyKind.GHOST, glyph = Glyph.EDIT, compact = true, enabled = busy == null)
            Spacer(Modifier.weight(1f))
            Key("Responder", { onReply(m, "") }, kind = KeyKind.PRIMARY, glyph = Glyph.MAIL, compact = true)
        }
    }
}

@Composable
private fun MailCompose(v: MailView.Compose, onBack: () -> Unit, onSent: () -> Unit) {
    val g = LocalGraph.current
    val c = Emi.colors
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var to by rememberSaveable { mutableStateOf(v.to) }
    var cc by rememberSaveable { mutableStateOf(v.cc) }
    var subject by rememberSaveable { mutableStateOf(v.subject) }
    var body by rememberSaveable { mutableStateOf(v.body) }
    var intent by rememberSaveable { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) }
    val agentBusy by g.agent.busy.collectAsState()
    val st by g.settings.flow.collectAsState(initial = null)
    val emailRx = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")
    fun parse(s: String) = s.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
    val toList = parse(to)
    val ccList = parse(cc)
    val valid = toList.isNotEmpty() && (toList + ccList).all { emailRx.matches(it) } && subject.isNotBlank() && body.isNotBlank()

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundKey(Glyph.BACK, "Voltar", onBack, kind = KeyKind.GHOST, size = 38.dp)
            Spacer(Modifier.width(10.dp))
            Label(if (v.inReplyTo != null) "Resposta" else "Novo email")
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp)) {
            Field(to, { to = it }, "Para", placeholder = "nome@exemplo.com", keyboardType = KeyboardType.Email)
            Spacer(Modifier.height(8.dp))
            Field(cc, { cc = it }, "Cc (opcional)", keyboardType = KeyboardType.Email)
            Spacer(Modifier.height(8.dp))
            Field(subject, { subject = it }, "Assunto")
            Spacer(Modifier.height(8.dp))
            Field(body, { body = it }, "Mensagem", singleLine = false, minLines = 10)
            if (v.original == null) {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Field(intent, { intent = it }, "Pedir ao Emi para escrever", Modifier.weight(1f), placeholder = "ex.: pedir orçamento da reforma")
                    Spacer(Modifier.width(8.dp))
                    RoundKey(Glyph.SPARK, "Escrever com IA", {
                        scope.launch {
                            if (g.llm.selectedSpec() == null) { ctx.toast("Baixe um modelo Gemma em Sistema › Modelos."); return@launch }
                            if (agentBusy) { ctx.toast("O chat está gerando uma resposta."); return@launch }
                            busy = "Escrevendo…"
                            runCatching { g.assist.draftNewMail(to.ifBlank { "o destinatário" }, intent) }.onSuccess { body = it }.onFailure { ctx.toast("Falhou: ${it.message}") }
                            busy = null
                        }
                    }, kind = KeyKind.GHOST, enabled = intent.isNotBlank() && busy == null)
                }
            }
            busy?.let { Spacer(Modifier.height(8.dp)); Text(it, style = EmiType.mono, color = c.orange) }
            if (!valid && (to.isNotBlank() || body.isNotBlank())) {
                Spacer(Modifier.height(8.dp))
                Text("Preencha destinatário(s) válido(s), assunto e mensagem.", style = EmiType.bodySmall, color = c.inkFaint)
            }
        }
        Row(Modifier.fillMaxWidth().padding(16.dp)) {
            Spacer(Modifier.weight(1f))
            Key("Enviar…", { confirm = true }, kind = KeyKind.PRIMARY, glyph = Glyph.SEND, enabled = valid && busy == null)
        }
    }
    if (confirm) {
        ConfirmDialog(
            "Enviar este email?",
            "De: ${st?.mailAddress.orEmpty()}\nPara: ${toList.joinToString()}" + (if (ccList.isNotEmpty()) "\nCc: ${ccList.joinToString()}" else "") +
                "\nAssunto: $subject\n\n${body.take(600)}${if (body.length > 600) "…" else ""}",
            "Enviar",
            onConfirm = {
                confirm = false
                scope.launch {
                    busy = "Enviando por SMTP…"
                    val r = g.mail.sendConfirmed(OutgoingMail(toList, ccList, subject.trim(), body, v.inReplyTo))
                    busy = null
                    r.onSuccess { ctx.toast("Email enviado"); onSent() }.onFailure { ctx.toast("Não enviado: ${it.message}") }
                }
            },
            onDismiss = { confirm = false },
        )
    }
}

// ---------------------------------------------------------------- WhatsApp

@Composable
private fun WhatsAppTab(nav: NavState) {
    val g = LocalGraph.current
    val c = Emi.colors
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by g.settings.flow.collectAsState(initial = null)
    var listenerOn by remember { mutableStateOf(WaBridge.listenerEnabled(ctx)) }
    var openChat by remember { mutableStateOf<String?>(null) }
    var chats by remember { mutableStateOf<List<WaChatSummary>>(emptyList()) }
    val v = dbVersion()
    LifecycleResumeEffect(Unit) { listenerOn = WaBridge.listenerEnabled(ctx); onPauseOrDispose { } }
    LaunchedEffect(v) { chats = withContext(Dispatchers.IO) { g.whatsapp.chats() } }
    LaunchedEffect(nav.inboxTarget) {
        (nav.inboxTarget as? InboxTarget.WhatsApp)?.let { openChat = it.chat; nav.inboxTarget = null }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { WaImporter.import(ctx, uri) } }
            r.onSuccess { ctx.toast("\"${it.chat}\": ${it.added} mensagens novas de ${it.total}"); openChat = it.chat }
                .onFailure { ctx.toast("Não consegui importar: ${it.message}") }
        }
    }

    openChat?.let { chat -> WaChatView(chat, onBack = { openChat = null }); return }

    val capture = settings?.whatsappCapture != false
    LazyColumn(contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Panel(title = "Notificações recebidas") {
                SwitchRow("Guardar mensagens das notificações", "Só o texto das notificações do WhatsApp, guardado no celular. Nada é respondido automaticamente.", capture && listenerOn, { on ->
                    scope.launch {
                        g.settings.setWhatsappCapture(on)
                        if (on) WaBridge.rebind(ctx)
                    }
                    if (on && !listenerOn) runCatching { WaBridge.openListenerSettings(ctx) }
                })
                Spacer(Modifier.height(6.dp))
                when {
                    !listenerOn -> Banner("O Android ainda não deu ao Emi o acesso às notificações. Sem ele, nenhuma mensagem chega aqui.", glyph = Glyph.BELL) {
                        Key("Liberar acesso", { scope.launch { g.settings.setWhatsappCapture(true) }; runCatching { WaBridge.openListenerSettings(ctx) } }, compact = true, kind = KeyKind.PRIMARY)
                    }
                    !capture -> Label("Pausado por você · o acesso continua liberado", color = c.warn)
                    else -> Label("Ativo · mensagens novas (e as que já estão na barra) entram aqui", color = c.ok)
                }
                Spacer(Modifier.height(4.dp))
                Text("O WhatsApp só mostra notificação quando ele está fechado; mensagens antigas entram pela importação abaixo.", style = EmiType.bodySmall, color = c.inkFaint)
            }
        }
        item {
            Panel(title = "Importar conversa exportada") {
                Text("No WhatsApp: conversa › ⋮ › Mais › Exportar conversa › Sem mídia, e escolha o Emi (ou salve o arquivo e importe aqui).", style = EmiType.bodySmall, color = c.inkDim)
                Spacer(Modifier.height(8.dp))
                Key("Importar .txt ou .zip", { importer.launch(arrayOf("text/plain", "application/zip")) }, kind = KeyKind.GHOST, glyph = Glyph.DOWNLOAD, compact = true)
            }
        }
        if (chats.isEmpty()) item { EmptyState(Mood.SLEEP, "Nenhuma conversa", "Ative a captura de notificações ou importe uma conversa exportada.") }
        items(chats, key = { it.chat }) { ch ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surface).border(1.dp, c.line, RoundedCornerShape(12.dp)).clickable { openChat = ch.chat }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                PixelIcon(Glyph.BUBBLE, tint = c.ok, size = 16.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(ch.chat, style = EmiType.body, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${ch.lastSender}: ${ch.lastText}", style = EmiType.bodySmall, color = c.inkDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Label(fmtDate(ch.lastTs))
                    Label("${ch.count} msg")
                }
            }
        }
    }
}

@Composable
private fun WaChatView(chat: String, onBack: () -> Unit) {
    val g = LocalGraph.current
    val c = Emi.colors
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val v = dbVersion()
    var messages by remember { mutableStateOf<List<WaMessage>>(emptyList()) }
    var suggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    var reply by rememberSaveable(chat) { mutableStateOf("") }
    var intent by rememberSaveable(chat) { mutableStateOf("") }
    var phone by rememberSaveable(chat) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val agentBusy by g.agent.busy.collectAsState()
    LaunchedEffect(chat, v) { messages = withContext(Dispatchers.IO) { g.whatsapp.messages(chat, 60) } }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundKey(Glyph.BACK, "Voltar", onBack, kind = KeyKind.GHOST, size = 38.dp)
            Spacer(Modifier.width(10.dp))
            Text(chat, style = EmiType.heading, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            RoundKey(Glyph.TRASH, "Apagar do Emi", { confirmDelete = true }, kind = KeyKind.DANGER, size = 38.dp)
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp, 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp), reverseLayout = true) {
            items(messages.asReversed(), key = { it.ts.toString() + it.sender + it.text.hashCode() }) { m ->
                val mine = m.sender.equals("Eu", true) || m.sender.equals("Você", true) || m.sender.equals("You", true)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                    Column(Modifier.fillMaxWidth(0.82f).clip(RoundedCornerShape(12.dp)).background(if (mine) c.surfaceHi else c.surface).border(1.dp, c.line, RoundedCornerShape(12.dp)).padding(10.dp)) {
                        Label("${m.sender} · ${fmtDate(m.ts)}", color = if (mine) c.inkFaint else c.ok)
                        Text(m.text, style = EmiType.body, color = c.ink)
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().background(c.surface).padding(12.dp)) {
            if (suggestions.isNotEmpty()) {
                Label("Sugestões · toque para editar")
                Spacer(Modifier.height(6.dp))
                suggestions.forEach { s ->
                    Text(s, style = EmiType.bodySmall, color = c.ink, modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, c.line, RoundedCornerShape(8.dp)).clickable { reply = s }.padding(10.dp))
                }
                Spacer(Modifier.height(8.dp))
            }
            Row(verticalAlignment = Alignment.Bottom) {
                Field(intent, { intent = it }, "Orientação (opcional)", Modifier.weight(1f), placeholder = "ex.: dizer que chego 20h")
                Spacer(Modifier.width(8.dp))
                Key(if (busy) "…" else "Sugerir", {
                    scope.launch {
                        if (g.llm.selectedSpec() == null) { ctx.toast("Baixe um modelo Gemma em Sistema › Modelos."); return@launch }
                        if (agentBusy) { ctx.toast("O chat está gerando uma resposta."); return@launch }
                        busy = true
                        runCatching { g.assist.suggestWhatsApp(chat, messages, intent) }
                            .onSuccess { suggestions = it; if (it.isEmpty()) ctx.toast("O modelo não sugeriu nada útil.") }
                            .onFailure { ctx.toast("Falhou: ${it.message}") }
                        busy = false
                    }
                }, kind = KeyKind.GHOST, glyph = Glyph.SPARK, compact = true, enabled = !busy && messages.isNotEmpty())
            }
            Spacer(Modifier.height(8.dp))
            Field(reply, { reply = it }, "Mensagem", singleLine = false, minLines = 2)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Field(phone, { phone = it }, "Telefone com DDI (opcional)", Modifier.weight(1f), placeholder = "5511999998888", keyboardType = KeyboardType.Phone)
                Spacer(Modifier.width(8.dp))
                Key("Abrir no WhatsApp", {
                    val mode = runCatching { WaBridge.open(ctx, reply.trim(), chat, phone.ifBlank { null }) }
                    mode.onSuccess {
                        ctx.toast(
                            when (it) {
                                WaBridge.OpenMode.CHAT_WITH_TEXT -> "Mensagem pronta. Toque em Enviar no WhatsApp."
                                WaBridge.OpenMode.CHAT_TEXT_COPIED -> "Conversa aberta e texto copiado: cole e toque em Enviar."
                                WaBridge.OpenMode.SHARE_PICKER -> "Escolha a conversa no WhatsApp e toque em Enviar."
                            },
                        )
                    }.onFailure { ctx.toast("WhatsApp não encontrado.") }
                }, kind = KeyKind.PRIMARY, glyph = Glyph.OPEN, compact = true, enabled = reply.isNotBlank())
            }
            Spacer(Modifier.height(4.dp))
            Text("O Emi só abre o WhatsApp com o texto. O envio é sempre o seu toque no botão Enviar de lá.", style = EmiType.bodySmall, color = c.inkFaint)
        }
    }
    if (confirmDelete) {
        ConfirmDialog(
            "Apagar \"$chat\" do Emi?", "Remove as mensagens guardadas pelo Emi e do índice. Nada muda no WhatsApp.", "Apagar",
            onConfirm = {
                confirmDelete = false
                scope.launch {
                    withContext(Dispatchers.IO) { g.whatsapp.deleteChat(chat); g.index.deleteByUri(Indexer.waUri(chat)) }
                    ctx.toast("Conversa apagada do Emi"); onBack()
                }
            },
            onDismiss = { confirmDelete = false }, danger = true,
        )
    }
}

// ---------------------------------------------------------------- Lembretes

@Composable
private fun RemindersTab() {
    val g = LocalGraph.current
    val c = Emi.colors
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val v = dbVersion()
    var list by remember { mutableStateOf<List<Reminder>>(emptyList()) }
    var canExact by remember { mutableStateOf(g.actions.canExact()) }
    var canNotify by remember { mutableStateOf(g.actions.canNotify()) }
    var text by rememberSaveable { mutableStateOf("") }
    var at by rememberSaveable { mutableStateOf(0L) }
    var confirmCancel by remember { mutableStateOf<Reminder?>(null) }
    LifecycleResumeEffect(Unit) { canExact = g.actions.canExact(); canNotify = g.actions.canNotify(); onPauseOrDispose { } }
    LaunchedEffect(v) { list = withContext(Dispatchers.IO) { g.reminders.all() } }
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { canNotify = it }

    fun pickDateTime() {
        val cal = Calendar.getInstance().apply { if (at > 0) timeInMillis = at else add(Calendar.HOUR_OF_DAY, 1) }
        DatePickerDialog(ctx, { _, y, mo, d ->
            TimePickerDialog(ctx, { _, h, mi ->
                at = Calendar.getInstance().apply { set(y, mo, d, h, mi, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
            }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show()
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
    }

    LazyColumn(contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!canNotify) item {
            Banner("Sem permissão de notificação os lembretes não aparecem.", glyph = Glyph.BELL) {
                Key("Permitir", { notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS) }, compact = true, kind = KeyKind.GHOST)
            }
        }
        if (!canExact) item {
            Banner("Alarmes exatos desligados: o Android pode atrasar o lembrete alguns minutos.", glyph = Glyph.ALARM, color = c.warn) {
                Key("Permitir horário exato", { ctx.safeStart(g.actions.exactAlarmSettings()) }, compact = true, kind = KeyKind.GHOST)
            }
        }
        item {
            Panel(title = "Novo lembrete") {
                Field(text, { text = it }, "Lembrar de", placeholder = "pagar a conta de luz")
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Key(if (at > 0) fmtDate(at) else "Escolher data e hora", { pickDateTime() }, kind = KeyKind.GHOST, glyph = Glyph.CALENDAR, compact = true)
                    Spacer(Modifier.weight(1f))
                    Key("Agendar", {
                        if (at <= System.currentTimeMillis()) { ctx.toast("Escolha um horário no futuro."); return@Key }
                        scope.launch {
                            val (_, exact) = withContext(Dispatchers.IO) { g.actions.scheduleReminder(text.trim(), at) }
                            ctx.toast(if (exact) "Lembrete agendado" else "Agendado (pode atrasar: alarme exato desligado)")
                            text = ""; at = 0
                        }
                    }, kind = KeyKind.PRIMARY, glyph = Glyph.CHECK, compact = true, enabled = text.isNotBlank() && at > 0)
                }
            }
        }
        if (list.isEmpty()) item { EmptyState(Mood.SLEEP, "Sem lembretes", "Crie aqui ou peça no chat: \"me lembra amanhã às 9h de ligar para o banco\".") }
        items(list, key = { it.id }) { r ->
            val upcoming = r.state == "scheduled" && r.at > System.currentTimeMillis()
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surface).border(1.dp, c.line, RoundedCornerShape(12.dp)).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                PixelIcon(Glyph.BELL, tint = if (upcoming) c.orange else c.inkFaint, size = 16.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(r.text, style = EmiType.body, color = if (upcoming) c.ink else c.inkDim, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Label("${fmtDate(r.at)} · ${when (r.state) { "scheduled" -> if (upcoming) "agendado" else "pendente"; "done" -> "disparado"; "cancelled" -> "cancelado"; else -> r.state }}")
                }
                if (upcoming) RoundKey(Glyph.CLOSE, "Cancelar lembrete", { confirmCancel = r }, kind = KeyKind.DANGER, size = 36.dp)
            }
        }
    }
    confirmCancel?.let { r ->
        ConfirmDialog(
            "Cancelar lembrete?", "\"${r.text}\" em ${fmtDate(r.at)}", "Cancelar lembrete",
            onConfirm = { confirmCancel = null; scope.launch(Dispatchers.IO) { g.actions.cancelReminder(r.id) } },
            onDismiss = { confirmCancel = null }, danger = true,
        )
    }
}
