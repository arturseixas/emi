package app.emi.agent

import android.content.Context
import android.net.Uri
import android.util.Log
import app.emi.AppGraph
import app.emi.core.agent.PromptBuilder
import app.emi.core.agent.TaintTracker
import app.emi.core.agent.ToolCall
import app.emi.core.agent.ToolCatalog
import app.emi.core.mail.OutgoingMail
import app.emi.core.time.DateParsing
import app.emi.files.EmiFile
import app.emi.files.FileFormat
import app.emi.whatsapp.WaBridge
import com.google.ai.edge.litertlm.Conversation
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * O chat do Emi: recupera fontes locais, conversa com o Gemma, executa ferramentas e
 * transforma ações sensíveis em cartões que só rodam com o toque (e confirmação) do usuário.
 */
class Agent(private val context: Context, private val g: AppGraph) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val exec = ToolExecutor(g)
    private val _messages = MutableStateFlow<List<UiMessage>>(emptyList())
    val messages: StateFlow<List<UiMessage>> = _messages
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy
    private var conv: Long = 0
    private var conversation: Conversation? = null
    private var conversationKey: String? = null
    private var job: Job? = null

    fun load() {
        conv = g.kv.getLong(KV_CONV, 1L)
        _messages.value = g.chats.messages(conv).map { row ->
            UiMessage(row.id, row.role, row.text, runCatching { json.decodeFromString(UiExtra.serializer(), row.extra) }.getOrDefault(UiExtra()), ts = row.ts)
        }
    }

    fun newChat() {
        stop()
        conversation?.runCatching { close() }
        conversation = null
        conv = System.currentTimeMillis()
        g.kv.put(KV_CONV, conv.toString())
        _messages.value = emptyList()
    }

    fun stop() {
        conversation?.runCatching { cancelProcess() }
        job?.cancel()
        _busy.value = false
    }

    private fun save(m: UiMessage): UiMessage {
        val extra = json.encodeToString(UiExtra.serializer(), m.extra)
        return if (m.id <= 0) m.copy(id = g.chats.add(conv, m.role, m.text, extra)) else { g.chats.update(m.id, m.text, extra); m }
    }

    private fun upsertUi(m: UiMessage) = _messages.update { list ->
        val i = list.indexOfFirst { it.id == m.id }
        if (i >= 0) list.toMutableList().also { it[i] = m } else list + m
    }

    fun send(text: String, web: Boolean) {
        if (text.isBlank() || _busy.value) return
        _busy.value = true
        job = g.scope.launch {
            try {
                runTurn(text.trim(), web)
            } finally {
                _busy.value = false
            }
        }
    }

    private suspend fun runTurn(text: String, web: Boolean) {
        upsertUi(save(UiMessage(0, UiMessage.USER, text, ts = System.currentTimeMillis())))
        var reply = save(UiMessage(0, UiMessage.ASSISTANT, "", UiExtra(), streaming = true, ts = System.currentTimeMillis()))
        upsertUi(reply)
        val taint = TaintTracker().apply { onUser(text) }
        val ctx = TurnCtx(web, taint)

        // 1) Fontes locais relevantes (busca híbrida no índice).
        val autoSources = if (text.length >= 8) runCatching { exec.retrieve(text, ctx, 4, maxDistance = 0.6) }.getOrDefault(emptyList()) else emptyList()
        if (autoSources.isNotEmpty()) ctx.trace += "Encontrou ${autoSources.size} fonte(s) no celular"

        // 2) Sem modelo de linguagem: mostra só o que achou, sem inventar resposta.
        if (g.llm.selectedSpec() == null) {
            reply = reply.copy(
                text = if (autoSources.isEmpty()) "" else "Achei estes itens no seu celular:",
                extra = UiExtra(sources = ctx.sources, trace = ctx.trace, notice = "Nenhum modelo de linguagem baixado. Baixe o Gemma 4 em Sistema › Modelos para eu responder perguntas."),
                streaming = false,
            )
            upsertUi(save(reply)); return
        }

        try {
            val conversation = ensureConversation(web)
            var flow = g.llm.stream(conversation, PromptBuilder.userTurn(text, autoSources))
            val visible = StringBuilder()
            var rounds = 0
            while (true) {
                val segment = StringBuilder()
                val calls = mutableListOf<ToolCall>()
                flow.collect { chunk ->
                    if (chunk.text.isNotEmpty()) {
                        segment.append(chunk.text)
                        reply = reply.copy(text = (visible.toString() + segment).trimStart(), extra = extraOf(ctx))
                        upsertUi(reply)
                    }
                    chunk.toolCalls.forEach { tc -> calls += ToolCall(tc.name, ToolCall.parseArgs(tc.arguments)) }
                }
                // Alguns modelos escrevem a chamada como JSON no texto: reconhecemos e escondemos.
                if (calls.isEmpty()) {
                    ToolCall.parseFromText(segment.toString())?.takeIf { segment.trim().startsWith("{") || segment.contains("```") }?.let {
                        calls += it
                        segment.setLength(0)
                    }
                }
                visible.append(segment)
                if (calls.isEmpty() || rounds >= MAX_TOOL_ROUNDS) break
                rounds++
                val results = calls.map { call ->
                    reply = reply.copy(text = visible.toString().trim(), extra = extraOf(ctx).copy(trace = ctx.trace + "Usando ${call.name}…"))
                    upsertUi(reply)
                    call.name to exec.execute(call, ctx)
                }
                flow = g.llm.streamToolResult(conversation, results)
            }
            reply = reply.copy(text = visible.toString().trim(), extra = extraOf(ctx), streaming = false)
            if (reply.text.isEmpty() && ctx.actions.isEmpty()) reply = reply.copy(extra = reply.extra.copy(error = "O modelo não respondeu."))
        } catch (t: Throwable) {
            Log.w(TAG, "turno falhou", t)
            conversation?.runCatching { close() }
            conversation = null
            reply = reply.copy(extra = extraOf(ctx).copy(error = t.message ?: t.javaClass.simpleName), streaming = false)
        }
        upsertUi(save(reply))
    }

    private fun extraOf(ctx: TurnCtx) = UiExtra(ctx.sources.toList(), ctx.actions.toList(), ctx.trace.toList(), ctx.webs.toList())

    private suspend fun ensureConversation(web: Boolean): Conversation {
        val s = g.settings.current()
        val email = g.mail.configured()
        val wa = s.whatsappCapture || g.whatsapp.chats().isNotEmpty()
        val key = "$web|$email|$wa|${g.llm.selectedSpec()?.id}"
        val current = conversation
        if (current != null && conversationKey == key && current.isAlive && runCatching { current.getTokenCount() }.getOrDefault(0) < TOKEN_RESET) return current
        current?.runCatching { close() }
        val history = _messages.value.filter { (it.role == UiMessage.USER || it.role == UiMessage.ASSISTANT) && it.text.isNotBlank() && !it.streaming }
            .dropLast(1).takeLast(6).map { it.role to it.text.take(1200) }
        val system = PromptBuilder.systemInstruction(ZonedDateTime.now(ZoneId.systemDefault()), s.userName)
        val tools = ToolCatalog.available(web, email, wa)
        return g.llm.newConversation(system, tools, history).also {
            conversation = it
            conversationKey = key
        }
    }

    // ---------- Cartões de ação (executados só depois do toque/confirmação na tela) ----------

    private fun updateAction(msgId: Long, actionId: String, f: (UiAction) -> UiAction) {
        val m = _messages.value.firstOrNull { it.id == msgId } ?: return
        val updated = m.copy(extra = m.extra.copy(actions = m.extra.actions.map { if (it.id == actionId) f(it) else it }))
        upsertUi(save(updated))
    }

    fun cancelAction(msgId: Long, actionId: String) = updateAction(msgId, actionId) { it.copy(state = UiAction.STATE_CANCELLED, result = "Cancelado por você") }

    /** Executa um cartão. Para envio/apagar/sobrescrever a tela já mostrou o diálogo de confirmação. */
    fun runAction(msgId: Long, action: UiAction) {
        g.scope.launch {
            val result = runCatching { perform(action) }
            updateAction(msgId, action.id) {
                result.fold(
                    { r -> it.copy(state = UiAction.STATE_DONE, result = r) },
                    { e -> it.copy(state = UiAction.STATE_FAILED, result = e.message ?: "Falhou") },
                )
            }
        }
    }

    private suspend fun perform(a: UiAction): String {
        val args = ToolExecutor.parse(a.args)
        return when (a.tool) {
            "email_send" -> {
                val replyUid = args["reply"]?.toLongOrNull()
                val inReplyTo = replyUid?.let { g.mail.read(it)?.messageId }
                g.mail.sendConfirmed(OutgoingMail(args["to"].orEmpty().split(','), subject = args["subject"].orEmpty(), body = args["body"].orEmpty(), inReplyTo = inReplyTo)).getOrThrow()
                "Email enviado"
            }
            "edit_file" -> {
                val uri = Uri.parse(args["uri"])
                val file = g.files.list().firstOrNull { it.uri == uri } ?: error("Arquivo não encontrado")
                g.files.overwriteConfirmed(file, args["content"].orEmpty())
                "Arquivo atualizado"
            }
            "delete_file" -> {
                val uri = Uri.parse(args["uri"])
                val file = g.files.list().firstOrNull { it.uri == uri } ?: error("Arquivo não encontrado")
                g.files.deleteConfirmed(file)
                "Arquivo apagado"
            }
            "whatsapp_open" -> {
                val mode = WaBridge.open(context, args["text"].orEmpty(), args["chat"]?.ifBlank { null }, args["phone"]?.ifBlank { null })
                when (mode) {
                    WaBridge.OpenMode.CHAT_WITH_TEXT -> "WhatsApp aberto com o texto. Toque em Enviar lá."
                    WaBridge.OpenMode.CHAT_TEXT_COPIED -> "Conversa aberta e texto copiado: cole e toque em Enviar."
                    WaBridge.OpenMode.SHARE_PICKER -> "Escolha a conversa no WhatsApp e toque em Enviar."
                }
            }
            "create_event" -> {
                val call = ToolCall("create_event", ToolCall.parseArgs(a.args))
                val zone = ZoneId.systemDefault()
                val start = DateParsing.parseLocal(call.str("start"), zone) ?: error("data inválida")
                g.actions.openCalendarInsert(
                    app.emi.actions.Actions.EventDraft(call.str("title").orEmpty(), start, DateParsing.parseLocal(call.str("end"), zone), call.str("location"), call.str("description"), call.bool("all_day") == true),
                )
                "Agenda aberta. Salve o evento lá."
            }
            "set_alarm" -> {
                val call = ToolCall("set_alarm", ToolCall.parseArgs(a.args))
                g.actions.openAlarm(app.emi.actions.Actions.AlarmDraft(call.long("hour")!!.toInt(), (call.long("minute") ?: 0).toInt(), call.str("label"), DateParsing.calendarDays(call.list("days"))))
                "Relógio aberto. Confirme o alarme lá."
            }
            "set_reminder" -> {
                val call = ToolCall("set_reminder", ToolCall.parseArgs(a.args))
                val at = DateParsing.parseLocal(call.str("at"), ZoneId.systemDefault()) ?: error("horário inválido")
                val (_, exact) = g.actions.scheduleReminder(call.str("text").orEmpty(), at.toInstant().toEpochMilli())
                if (exact) "Lembrete agendado para ${DateParsing.human(at)}" else "Agendado para ${DateParsing.human(at)} (horário aproximado: permita alarmes exatos em Sistema para precisão)"
            }
            "open_app" -> {
                val entry = g.actions.launchableApps().firstOrNull { it.packageName == a.args } ?: error("App não encontrado")
                g.actions.openApp(entry); "Aberto"
            }
            else -> error("Ação desconhecida")
        }
    }

    companion object {
        private const val TAG = "EmiAgent"
        private const val KV_CONV = "chat_conv"
        private const val MAX_TOOL_ROUNDS = 4
        private const val TOKEN_RESET = 9000

        fun fileFromAction(a: UiAction): EmiFile? = runCatching {
            EmiFile(Uri.parse(a.args), a.details.substringBefore(" em "), FileFormat.entries.first { it.mime == a.result }, 0, 0)
        }.getOrNull()
    }
}
