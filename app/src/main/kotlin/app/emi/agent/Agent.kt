package app.emi.agent

import android.content.Context
import android.net.Uri
import android.util.Log
import app.emi.AppGraph
import app.emi.core.agent.IntentRouter
import app.emi.core.agent.PromptBuilder
import app.emi.core.agent.TaintTracker
import app.emi.core.agent.ToolCall
import app.emi.core.agent.ToolCatalog
import app.emi.core.agent.ClaimCheck
import app.emi.core.device.DeviceCommands
import app.emi.core.db.MemoryRepo
import app.emi.core.memory.MemoryText
import app.emi.device.DeviceControl
import app.emi.core.mail.OutgoingMail
import app.emi.core.time.DateParsing
import app.emi.files.EmiFile
import app.emi.files.FileFormat
import app.emi.llm.LlmService
import app.emi.whatsapp.WaBridge
import com.google.ai.edge.litertlm.Conversation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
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
    private var conversationStartedAt = 0L
    /** Numeração das fontes contínua dentro da conversa do modelo (evita [1] de turnos diferentes). */
    private var nextSourceN = 1
    private var lastIntent: IntentRouter.Intent? = null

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
        lastIntent = null
        nextSourceN = 1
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

    /** spoken: pedido feito por voz (a resposta será falada: o modelo responde curto e sem Markdown). */
    fun send(text: String, web: Boolean, spoken: Boolean = false) {
        if (text.isBlank() || _busy.value) return
        _busy.value = true
        job = g.scope.launch {
            try {
                runTurn(text.trim(), web, spoken)
            } finally {
                _busy.value = false
            }
        }
    }

    private suspend fun runTurn(text: String, web: Boolean, spoken: Boolean) {
        upsertUi(save(UiMessage(0, UiMessage.USER, text, ts = System.currentTimeMillis())))
        var reply = save(UiMessage(0, UiMessage.ASSISTANT, "", UiExtra(), streaming = true, ts = System.currentTimeMillis()))
        upsertUi(reply)

        // 0a) Memória ("lembra que…", "esquece…"): o app guarda na hora, sem o modelo.
        memoryTurn(text, reply)?.let { r -> upsertUi(save(r)); return }

        // 0) Comandos do aparelho ("liga a lanterna", "timer de 5 minutos"): na hora, sem o modelo.
        DeviceCommands.parse(text)?.let { cmd ->
            val r = try {
                g.device.run(cmd)
            } catch (t: Throwable) {
                Log.w(TAG, "comando do aparelho falhou", t)
                DeviceControl.Result("Não deu: ${t.message ?: t.javaClass.simpleName}", ok = false)
            }
            if (r != null) {
                val actions = listOfNotNull(r.fix?.let { ToolExecutor.fixAction(it) })
                reply = reply.copy(text = r.text, extra = UiExtra(actions = actions, trace = listOf("Comando no celular"), handoff = r.leftApp), streaming = false)
                upsertUi(save(reply))
                return
            }
        }
        val taint = TaintTracker().apply { onUser(text) }
        val budget = g.llm.budget()
        val ctx = TurnCtx(web, taint, nextN = nextSourceN, maxCharsPerSource = budget.charsPerSource, maxSources = budget.sources, question = text)
        val now = ZonedDateTime.now(ZoneId.systemDefault())

        // 1) O app decide o que buscar (arquivos, WhatsApp, email) antes do modelo responder.
        val emailOk = runCatching { g.mail.configured() }.getOrDefault(false)
        val chats = runCatching { g.whatsapp.chats().map { it.chat } }.getOrDefault(emptyList())
        val route = IntentRouter.route(text, now, lastIntent, chats, emailOk)
        lastIntent = route.intent
        val searching = when (route.intent) {
            IntentRouter.Intent.LOCAL -> "Procurando no celular…"
            IntentRouter.Intent.WHATSAPP -> "Lendo mensagens do WhatsApp…"
            IntentRouter.Intent.EMAIL -> "Buscando no Gmail (somente leitura)…"
            IntentRouter.Intent.CHAT -> null
        }
        if (searching != null) { reply = reply.copy(extra = UiExtra(trace = listOf(searching))); upsertUi(reply) }
        val found: ToolExecutor.Found? = try {
            when (route.intent) {
                IntentRouter.Intent.LOCAL -> exec.localSearch(route.local, ctx, budget.sources)
                IntentRouter.Intent.WHATSAPP -> exec.whatsAppContext(route.chatHint, text, route.local, ctx, budget.waPerChat, if (route.chatHint != null) 1 else budget.waChats)
                IntentRouter.Intent.EMAIL -> exec.emailContext(route.local, ctx, budget.sources)
                IntentRouter.Intent.CHAT -> null
            }
        } catch (t: Throwable) {
            Log.w(TAG, "busca prévia falhou", t)
            ctx.trace += "A busca falhou: ${t.message ?: t.javaClass.simpleName}"
            null
        }
        nextSourceN = ctx.nextN

        // 2) Sem modelo de linguagem: mostra só o que achou, sem inventar resposta.
        if (g.llm.selectedSpec() == null) {
            val body = buildString {
                if (found != null && found.refs.isNotEmpty()) append("Achei isto no seu celular:\n\n").append(found.refs.joinToString("\n") { "- ${it.kindLabel}: ${it.title} [${it.number}]" })
                found?.notes?.filter { !it.startsWith("Busca feita") && !it.startsWith("Fontes em ordem") && !it.startsWith("Mensagens em ordem") }
                    ?.takeIf { it.isNotEmpty() }?.let { append("\n\n").append(it.joinToString("\n")) }
            }.trim()
            reply = reply.copy(
                text = body,
                extra = UiExtra(sources = ctx.sources, actions = ctx.actions, trace = ctx.trace, notice = "Nenhum modelo de linguagem baixado. Baixe o Gemma 4 em Sistema › Modelos para eu responder perguntas."),
                streaming = false,
            )
            upsertUi(save(reply)); return
        }

        val header = when (route.intent) {
            IntentRouter.Intent.WHATSAPP -> "Mensagens do WhatsApp guardadas no celular (cite pelo número):"
            IntentRouter.Intent.EMAIL -> "Emails encontrados no Gmail, somente leitura (cite pelo número):"
            else -> null
        }
        var visible = StringBuilder()
        var attempt = 0
        // Um uso do modelo por vez: resumos/sugestões da Caixa esperam o turno do chat (e vice-versa).
        if (g.llm.generation.isLocked) { reply = reply.copy(extra = extraOf(ctx).copy(trace = ctx.trace + "Esperando o modelo terminar outra tarefa…")); upsertUi(reply) }
        g.llm.generation.withLock { while (true) {
            try {
                val userTurn = PromptBuilder.userTurn(text, found?.refs.orEmpty(), found?.notes.orEmpty(),
                    maxCharsPerSource = if (attempt == 0) budget.charsPerSource else budget.charsPerSource / 2, header = header, spoken = spoken)
                val conversation = ensureConversation(web, emailOk, budget, userTurn.length, fresh = attempt > 0)
                var flow = g.llm.stream(conversation, userTurn)
                visible = StringBuilder()
                var rounds = 0
                var corrected = false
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
                    // Prometeu ou disse que fez algo sem chamar ferramenta: pede para chamar ou admitir.
                    if (calls.isEmpty() && rounds == 0 && !corrected &&
                        ClaimCheck.unbacked(segment.toString(), toolsRan = false, hadExternal = ctx.sources.isNotEmpty())
                    ) {
                        corrected = true
                        ctx.trace += "Conferindo a resposta: nada tinha sido executado"
                        reply = reply.copy(text = visible.toString().trim(), extra = extraOf(ctx))
                        upsertUi(reply)
                        flow = g.llm.stream(conversation, ClaimCheck.CORRECTION)
                        continue
                    }
                    visible.append(segment)
                    if (calls.isEmpty() || rounds >= MAX_TOOL_ROUNDS) break
                    rounds++
                    val results = calls.map { call ->
                        reply = reply.copy(text = visible.toString().trim(), extra = extraOf(ctx).copy(trace = ctx.trace + "Usando ${call.name}…"))
                        upsertUi(reply)
                        call.name to exec.execute(call, ctx)
                    }
                    nextSourceN = ctx.nextN
                    // Algo foi guardado nesta conversa: o modelo já sabe, não precisa recomeçar a conversa.
                    if (calls.any { it.name == ToolCatalog.REMEMBER.name }) {
                        val st = g.settings.current()
                        conversationKey = conversationKeyOf(web, emailOk, if (st.memory) g.memory.texts() else emptyList(), st.memory)
                    }
                    flow = g.llm.streamToolResult(conversation, results)
                }
                break
            } catch (t: CancellationException) {
                // Parado pelo usuário: guarda o que já tinha chegado.
                withContext(NonCancellable) {
                    val partial = PromptBuilder.cleanCitations(visible.toString(), ctx.sources.map { it.n }.toSet()).trim()
                    upsertUi(save(reply.copy(text = partial, extra = extraOf(ctx).copy(notice = if (partial.isEmpty()) "Interrompido." else null), streaming = false)))
                }
                throw t
            } catch (t: Throwable) {
                Log.w(TAG, "turno falhou (tentativa ${attempt + 1})", t)
                conversation?.runCatching { close() }
                conversation = null
                // Uma nova tentativa com conversa limpa e fontes menores (ex.: contexto do modelo estourou).
                // (Cartões da busca prévia não contam; cartões pedidos pelo modelo sim, para não duplicar.)
                if (attempt == 0 && visible.isBlank() && ctx.actions.all { it.tool in PREFETCH_ACTIONS } && g.llm.state.value !is LlmService.State.Error) { attempt++; continue }
                reply = reply.copy(text = visible.toString().trim(), extra = extraOf(ctx).copy(error = t.message ?: t.javaClass.simpleName), streaming = false)
                upsertUi(save(reply))
                return
            }
        } }
        nextSourceN = ctx.nextN
        val valid = ctx.sources.map { it.n }.toSet()
        reply = reply.copy(text = PromptBuilder.cleanCitations(visible.toString(), valid).trim(), extra = extraOf(ctx), streaming = false)
        if (reply.text.isEmpty() && ctx.actions.isEmpty()) reply = reply.copy(extra = reply.extra.copy(error = "O modelo não respondeu."))
        upsertUi(save(reply))
    }

    private suspend fun memoryTurn(text: String, reply: UiMessage): UiMessage? {
        val cmd = MemoryText.parse(text) ?: return null
        val on = g.settings.current().memory
        val trace = listOf("Memória")
        return when (cmd) {
            is MemoryText.Command.Remember -> {
                val answer = if (!on) "A memória está desligada. Ligue em Sistema › Memória e peça de novo." else when (val r = g.memory.add(cmd.text, "user")) {
                    is MemoryRepo.Added.New -> "Guardei: “${r.fact.text}”. Você vê e apaga em Sistema › Memória."
                    is MemoryRepo.Added.Already -> "Já sabia: “${r.fact.text}”."
                    is MemoryRepo.Added.Rejected -> r.reason
                }
                reply.copy(text = answer, extra = UiExtra(trace = trace), streaming = false)
            }
            is MemoryText.Command.Forget -> {
                // Sem nada parecido na memória, "esquece" é conversa normal ("esquece, deixa pra lá"): segue para o modelo.
                val found = if (on) g.memory.find(cmd.about) else emptyList()
                if (found.isEmpty()) return null
                val card = UiAction(
                    java.util.UUID.randomUUID().toString(), "forget", found.joinToString(",") { it.id.toString() },
                    if (found.size == 1) "Esquecer isto?" else "Esquecer estes ${found.size} itens?",
                    found.joinToString("\n") { "• ${it.text}" }, confirm = true, buttonText = "Esquecer",
                )
                reply.copy(text = "Achei na memória. Confirme no cartão para apagar.", extra = UiExtra(actions = listOf(card), trace = trace), streaming = false)
            }
        }
    }

    private fun extraOf(ctx: TurnCtx) = UiExtra(ctx.sources.toList(), ctx.actions.toList(), ctx.trace.toList(), ctx.webs.toList(), handoff = ctx.handoff)

    private suspend fun ensureConversation(web: Boolean, email: Boolean, budget: LlmService.Budget, incomingChars: Int, fresh: Boolean): Conversation {
        val s = g.settings.current()
        val facts = if (s.memory) g.memory.texts() else emptyList()
        val key = conversationKeyOf(web, email, facts, s.memory)
        val current = conversation
        val tokens = current?.let { c -> runCatching { c.getTokenCount() }.getOrDefault(Int.MAX_VALUE) } ?: 0
        val fits = tokens < budget.resetAt && tokens + incomingChars / 3 + RESPONSE_RESERVE < budget.contextTokens
        val young = System.currentTimeMillis() - conversationStartedAt < CONVERSATION_MAX_AGE_MS
        if (!fresh && current != null && conversationKey == key && current.isAlive && fits && young) return current
        current?.runCatching { close() }
        // Histórico como texto (sem as fontes antigas, cujos números não valem mais). O que o usuário disse
        // antes da janela do histórico não se perde: volta resumido em "recap" no prompt do sistema.
        val said = _messages.value
            .filter { (it.role == UiMessage.USER || it.role == UiMessage.ASSISTANT) && it.text.isNotBlank() && !it.streaming }
            .dropLast(1)
        val window = if (fresh) emptyList() else said.takeLast(budget.historyMessages)
        val history = window.map { m ->
            m.role to PromptBuilder.cleanCitations(m.text, emptySet()).take(if (m.role == UiMessage.USER) budget.historyChars else budget.historyChars * 2 / 3)
        }
        val recap = if (s.memory) MemoryText.recapBlock(said.dropLast(window.size).filter { it.role == UiMessage.USER }.map { it.text }, budget.recapChars) else ""
        val system = PromptBuilder.systemInstruction(
            ZonedDateTime.now(ZoneId.systemDefault()), s.userName, web, email,
            memory = MemoryText.promptBlock(facts, budget.memoryChars), recap = recap, memoryTools = s.memory,
        )
        val tools = ToolCatalog.available(web, email, whatsappEnabled = true, memoryEnabled = s.memory)
        return g.llm.newConversation(system, tools, history).also {
            conversation = it
            conversationKey = key
            conversationStartedAt = System.currentTimeMillis()
        }
    }

    private suspend fun conversationKeyOf(web: Boolean, email: Boolean, facts: List<String>, memoryOn: Boolean) =
        "$web|$email|${g.llm.selectedSpec()?.id}|$memoryOn|${facts.joinToString("\u0001").hashCode()}"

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
            // Fonte ligada a partir do chat: refaz a pergunta que esbarrou nela.
            if (action.tool == "enable_source" && result.isSuccess) {
                ToolExecutor.parse(action.args)["ask"]?.takeIf { it.isNotBlank() }?.let { send(it, false) }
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
            "enable_source" -> {
                val keys = args["sources"].orEmpty().split(',')
                val sources = app.emi.data.IndexSource.entries.filter { it.key in keys }
                val missing = buildList {
                    if (sources.any { it == app.emi.data.IndexSource.PHOTOS || it == app.emi.data.IndexSource.SCREENSHOTS } && !g.indexer.hasImagePermission()) add("fotos")
                    if (app.emi.data.IndexSource.AUDIO in sources && !g.indexer.hasAudioPermission()) add("áudios")
                }
                if (missing.isNotEmpty()) error("O Android não deu acesso a ${missing.joinToString(" e ")}. Libere em Sistema › Permissões e tente de novo.")
                sources.forEach { g.settings.setSource(it, true) }
                g.indexer.invalidateImageScan()
                app.emi.index.IndexScheduler.scanNow(context)
                "${sources.joinToString(" e ") { it.label }}: ligado"
            }
            "open_settings" -> {
                context.startActivity(android.content.Intent(a.args).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                "Ative o Emi na lista e volte"
            }
            "device" -> {
                val cmd = DeviceCommands.parse(a.args) ?: error("Comando não reconhecido")
                val r = g.device.run(cmd) ?: error("App não encontrado")
                if (!r.ok) error(r.text)
                r.text
            }
            "remember" -> when (val r = g.memory.add(a.args, "user")) {
                is MemoryRepo.Added.New -> "Guardado"
                is MemoryRepo.Added.Already -> "Já estava na memória"
                is MemoryRepo.Added.Rejected -> error(r.reason)
            }
            "forget" -> {
                val ids = a.args.split(',').mapNotNull { it.trim().toLongOrNull() }
                ids.forEach { g.memory.delete(it) }
                if (ids.size == 1) "Esquecido" else "${ids.size} itens esquecidos"
            }
            "whatsapp_access" -> if (a.args == "resume") {
                g.settings.setWhatsappCapture(true)
                WaBridge.rebind(context)
                "Captura retomada"
            } else {
                WaBridge.openListenerSettings(context)
                "Ative o Emi na lista e volte"
            }
            else -> error("Ação desconhecida")
        }
    }

    companion object {
        private const val TAG = "EmiAgent"
        private const val KV_CONV = "chat_conv"
        private const val MAX_TOOL_ROUNDS = 4
        private const val RESPONSE_RESERVE = 700
        private const val CONVERSATION_MAX_AGE_MS = 30 * 60_000L
        private val PREFETCH_ACTIONS = setOf("enable_source", "whatsapp_access")

        fun fileFromAction(a: UiAction): EmiFile? = runCatching {
            EmiFile(Uri.parse(a.args), a.details.substringBefore(" em "), FileFormat.entries.first { it.mime == a.result }, 0, 0)
        }.getOrNull()
    }
}
