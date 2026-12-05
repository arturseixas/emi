package app.emi.agent

import android.net.Uri
import app.emi.AppGraph
import app.emi.core.agent.PromptBuilder
import app.emi.core.agent.SourceRef
import app.emi.core.agent.TaintTracker
import app.emi.core.agent.ToolCall
import app.emi.core.agent.ToolCatalog
import app.emi.core.agent.UntrustedContent
import app.emi.core.audio.formatTimestamp
import app.emi.core.index.ChunkKind
import app.emi.core.index.ItemStatus
import app.emi.core.index.LocalQuery
import app.emi.core.index.QueryParser
import app.emi.core.index.SearchText
import app.emi.data.IndexSource
import app.emi.core.index.Source
import app.emi.core.time.DateParsing
import app.emi.files.FileFormat
import app.emi.files.FileStore
import app.emi.websearch.SearchOutcome
import app.emi.websearch.WebPageReader
import kotlinx.serialization.json.Json
import java.time.ZoneId
import java.util.UUID

/** Estado de um turno do chat: fontes numeradas, cartões de ação e o rastreio de conteúdo externo. */
class TurnCtx(val web: Boolean, val taint: TaintTracker, var nextN: Int = 1, val maxCharsPerSource: Int = 1500, val maxSources: Int = 5, val question: String = "") {
    val sources = mutableListOf<UiSource>()
    val actions = mutableListOf<UiAction>()
    val trace = mutableListOf<String>()
    val webs = mutableListOf<UiWeb>()
    /** Um comando abriu outro app. */
    var handoff = false
}

/**
 * Executa as ferramentas que o modelo pede. Leitura roda direto; criar arquivo/nota roda direto;
 * abrir app de agenda/relógio/WhatsApp vira cartão (toque do usuário); enviar, apagar e sobrescrever
 * viram cartão com confirmação explícita. Conteúdo externo volta ao modelo sempre embrulhado como dado.
 */
class ToolExecutor(private val g: AppGraph) {
    private val zone: ZoneId get() = ZoneId.systemDefault()

    suspend fun execute(call: ToolCall, ctx: TurnCtx): String {
        val spec = ToolCatalog.byName(call.name) ?: return "Ferramenta desconhecida: ${call.name}."
        if (spec.group == app.emi.core.agent.ToolSpec.Group.WEB && !ctx.web) return "A pesquisa na web está desligada neste chat. Diga ao usuário que ele pode ligar o botão WEB."
        return try {
            when (spec) {
                ToolCatalog.SEARCH_LOCAL -> searchLocal(call, ctx)
                ToolCatalog.WEB_SEARCH -> webSearch(call, ctx)
                ToolCatalog.READ_WEBPAGE -> readPage(call, ctx)
                ToolCatalog.LIST_FILES -> listFiles(ctx)
                ToolCatalog.READ_FILE -> readFile(call, ctx)
                ToolCatalog.CREATE_FILE -> createFile(call, ctx)
                ToolCatalog.EDIT_FILE -> editFile(call, ctx)
                ToolCatalog.DELETE_FILE -> deleteFile(call, ctx)
                ToolCatalog.CREATE_NOTE -> createNote(call, ctx)
                ToolCatalog.EMAIL_SEARCH -> emailSearch(call, ctx)
                ToolCatalog.EMAIL_READ -> emailRead(call, ctx)
                ToolCatalog.EMAIL_DRAFT -> emailDraft(call, ctx)
                ToolCatalog.WHATSAPP_RECENT -> waRecent(call, ctx)
                ToolCatalog.WHATSAPP_PREPARE -> waPrepare(call, ctx)
                ToolCatalog.CREATE_EVENT -> event(call, ctx)
                ToolCatalog.SET_ALARM -> alarm(call, ctx)
                ToolCatalog.SET_REMINDER -> reminder(call, ctx)
                ToolCatalog.OPEN_APP -> openApp(call, ctx)
                ToolCatalog.DEVICE -> device(call, ctx)
                ToolCatalog.REMEMBER -> remember(call, ctx)
                else -> "Ferramenta não suportada."
            }
        } catch (t: Throwable) {
            ctx.trace += "Erro em ${call.name}: ${t.message}"
            "Erro ao executar ${call.name}: ${t.message}"
        }
    }

    // ---------- Busca local ----------

    /** Resultado de uma busca feita pelo app: fontes numeradas e avisos (o que falta ler, o que está desligado). */
    data class Found(val refs: List<SourceRef>, val notes: List<String>)

    private val dateFmt = java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", java.util.Locale.forLanguageTag("pt-BR"))

    private fun untrustedKind(s: Source) = when (s) {
        Source.PHOTO, Source.SCREENSHOT -> UntrustedContent.Kind.OCR
        Source.AUDIO -> UntrustedContent.Kind.TRANSCRIPT
        Source.NOTE -> UntrustedContent.Kind.NOTE
        Source.WHATSAPP -> UntrustedContent.Kind.WHATSAPP
        else -> UntrustedContent.Kind.FILE
    }

    /**
     * Busca local a partir do pedido interpretado: lê na hora as imagens novas (se pedido de
     * prints/fotos), busca com filtros de fonte/período/termos e devolve fontes numeradas.
     */
    suspend fun localSearch(q: LocalQuery, ctx: TurnCtx, limit: Int = 5): Found {
        val fresh = g.indexer.freshen(q.effectiveSources)
        if (fresh.readNow > 0) ctx.trace += "Leu agora ${fresh.readNow} imagem(ns) recente(s)"
        val vec = if (!q.listOnly && g.embedder.available()) g.embedder.embedQuery(q.raw) else null
        val hits = g.search.find(q, vec, limit)
        val refs = hits.map { h ->
            val n = ctx.nextN++
            val chunks = g.index.chunks(h.item.id)
            val body = buildString {
                append("Data: ").append(dateFmt.format(java.util.Date(h.item.createdAt))).append('\n')
                if (h.item.source.isImage) chunks.firstOrNull { it.kind == ChunkKind.META }?.let { append(it.text).append('\n') }
                val main = h.chunk?.takeIf { it.kind != ChunkKind.META }?.text ?: chunks.firstOrNull { it.kind != ChunkKind.META }?.text
                if (main != null) append(main) else if (h.item.status == ItemStatus.PENDING) append("(ainda não lido: o conteúdo será lido com o celular carregando)")
            }
            val location = h.chunk?.page?.let { "página $it" } ?: h.chunk?.startMs?.let { formatTimestamp(it) }
            ctx.taint.onExternal("${h.item.source.label}: ${h.item.title}", body)
            ctx.sources += UiSource(n, h.item.id, h.item.title, h.item.source.label, h.item.uri, location ?: dateFmt.format(java.util.Date(h.item.createdAt)), h.snippet)
            SourceRef(n, h.item.id, h.item.title, h.item.source.label, h.item.uri, body.take(ctx.maxCharsPerSource), location, untrustedKind(h.item.source))
        }
        val notes = buildList {
            q.describe().takeIf { it.isNotBlank() }?.let { add("Busca feita: $it.") }
            if (q.newestFirst || q.listOnly) add("Fontes em ordem da mais recente para a mais antiga.")
            if (fresh.sourcesOff.isNotEmpty()) add("Fontes desligadas pelo usuário em Sistema › Indexação: ${fresh.sourcesOff.joinToString()}.")
            if (fresh.noPermission) add("O app não tem permissão de acesso às fotos (Sistema › Permissões).")
            if (fresh.pending > 0) add("${fresh.pending} itens dessas fontes ainda não foram lidos (OCR/transcrição); a leitura completa roda com o celular carregando.")
            if (fresh.busyIndexing) add("A indexação está rodando agora; tente de novo em alguns minutos para resultados mais completos.")
            if (hits.isEmpty()) add("Nada encontrado com esses critérios.")
            else if (q.terms.isNotEmpty() && hits.none { it.exact }) {
                val nums = SearchText.queryNumbers(q.raw)
                add("Nenhum item tem todos os termos" + (if (nums.isNotEmpty()) " (nenhum tem ${nums.joinToString(" nem ")})" else "") +
                    ". Estes são só parecidos: diga isso ao usuário e não trate como o que ele pediu.")
            }
        }
        offerSourceFix(q, fresh, ctx)
        ctx.trace += "Buscou no celular: ${q.describe().ifBlank { "\"${q.raw}\"" }} (${refs.size})"
        return Found(refs, notes)
    }

    /**
     * Fonte desligada ou sem permissão: em vez de só avisar, o chat mostra um cartão que liga a
     * fonte e pede a permissão na hora (a permissão é pedida quando a função é usada).
     */
    private fun offerSourceFix(q: LocalQuery, fresh: app.emi.index.Indexer.Freshness, ctx: TurnCtx) {
        if (ctx.actions.any { it.tool == "enable_source" }) return
        val off = fresh.sourcesOff.mapNotNull { label -> IndexSource.entries.firstOrNull { it.label == label } }.filter { it != IndexSource.FOLDERS }
        val imageWanted = q.effectiveSources.mapNotNull { if (it == Source.PHOTO) IndexSource.PHOTOS else if (it == Source.SCREENSHOT) IndexSource.SCREENSHOTS else null }
        val enable = (off + if (fresh.noPermission) imageWanted else emptyList()).distinct()
        if (enable.isEmpty()) return
        val needImage = enable.any { it == IndexSource.PHOTOS || it == IndexSource.SCREENSHOTS } && !g.indexer.hasImagePermission()
        val needAudio = IndexSource.AUDIO in enable && !g.indexer.hasAudioPermission()
        val names = enable.joinToString(" e ") { it.label }
        val title = if (off.isEmpty()) "Permitir acesso às fotos" else "Ligar $names"
        val details = buildString {
            if (off.isNotEmpty()) append(off.joinToString(" e ") { it.label }).append(if (off.size > 1) " estão desligadas" else " está desligado").append(" em Sistema › Indexação.\n")
            val perms = listOfNotNull("fotos".takeIf { needImage }, "áudios".takeIf { needAudio })
            if (perms.isNotEmpty()) append("O Android vai pedir acesso a ${perms.joinToString(" e ")}.\n")
            append("Tudo é lido no celular. Depois eu busco de novo.")
        }
        val ask = ctx.question.ifBlank { q.raw }
        ctx.actions += UiAction(UUID.randomUUID().toString(), "enable_source", json(mapOf("sources" to enable.joinToString(",") { it.key }, "ask" to ask)), title, details, false, "Ligar e buscar de novo")
    }

    private suspend fun searchLocal(call: ToolCall, ctx: TurnCtx): String {
        val text = call.str("query") ?: return "Faltou o parâmetro query."
        val src = call.str("source")?.takeIf { it != "any" }?.let { id -> Source.entries.firstOrNull { it.id == id } }
        val q = QueryParser.parse(text, java.time.ZonedDateTime.now(zone), if (src != null) setOf(src) else emptySet())
        val r = localSearch(q, ctx, ctx.maxSources)
        val notes = r.notes.joinToString("\n")
        if (r.refs.isEmpty()) return "Nada encontrado no índice local para \"$text\".\n$notes"
        return PromptBuilder.toolResult("Resultados do índice local para \"$text\" (cite pelo número):\n$notes", r.refs)
    }

    /**
     * Mensagens do WhatsApp guardadas no celular, com diagnóstico quando não há nada (acesso às
     * notificações desligado, captura pausada, conversa não encontrada).
     */
    suspend fun whatsAppContext(chatHint: String?, mention: String?, q: LocalQuery?, ctx: TurnCtx, perChat: Int = 12, maxChats: Int = 4): Found {
        val notes = mutableListOf<String>()
        val listener = app.emi.whatsapp.WaBridge.listenerEnabled(g.context)
        val capture = g.settings.current().whatsappCapture
        if (!listener) notes += "O acesso às notificações do Android não está liberado para o Emi, então mensagens novas do WhatsApp não chegam. O usuário libera tocando em Liberar acesso (cartão abaixo) ou em Caixa › WhatsApp."
        else if (!capture) notes += "A captura de mensagens do WhatsApp está pausada pelo usuário; o cartão abaixo retoma."
        if ((!listener || !capture) && ctx.actions.none { it.tool == "whatsapp_access" }) {
            ctx.actions += if (!listener) UiAction(
                UUID.randomUUID().toString(), "whatsapp_access", "listener", "Liberar acesso às notificações",
                "O Android abre a tela de acesso às notificações: ative o Emi e volte. As mensagens do WhatsApp que já estão na barra entram na hora; nada é respondido automaticamente.",
                false, "Abrir ajuste do Android",
            ) else UiAction(
                UUID.randomUUID().toString(), "whatsapp_access", "resume", "Retomar captura do WhatsApp",
                "Volta a guardar no celular o texto das notificações do WhatsApp.", false, "Retomar",
            )
        }
        val chats = g.whatsapp.chats()
        if (chats.isEmpty()) {
            notes += "Nenhuma mensagem do WhatsApp guardada ainda. Entram as que chegam por notificação depois que o acesso foi liberado (com o WhatsApp fechado) e as conversas importadas em Caixa › WhatsApp."
            ctx.trace += "WhatsApp: nada guardado ainda"
            return Found(emptyList(), notes)
        }
        val names = chats.map { it.chat }
        val chat = chatHint ?: mention?.let { g.whatsapp.findChat(it) ?: app.emi.core.agent.WaChatMatcher.match(it, names) }
        val kin = mention?.let { app.emi.core.agent.WaChatMatcher.kinship(it) }
        if (chat == null && (kin != null || (mention != null && q == null))) {
            notes += "Não encontrei conversa para \"${kin ?: mention}\". Conversas guardadas: ${names.take(15).joinToString()}. Pergunte ao usuário qual é."
            ctx.trace += "WhatsApp: conversa \"${kin ?: mention}\" não encontrada"
            return Found(emptyList(), notes)
        }
        val from = q?.from
        val until = q?.until
        val terms = q?.terms.orEmpty().filter { it.length > 2 }.map { QueryParser.stem(it) }
        var msgs = g.whatsapp.query(chat, from, until, terms, perChat * maxChats)
        if (msgs.isEmpty() && terms.isNotEmpty()) msgs = g.whatsapp.query(chat, from, until, emptyList(), perChat * maxChats)
        q?.periodLabel?.let { notes += "Período: $it." }
        if (msgs.isEmpty()) {
            notes += if (chat != null) "Nenhuma mensagem de \"$chat\" nesse período." else "Nenhuma mensagem nesse período."
            ctx.trace += "WhatsApp: nenhuma mensagem${chat?.let { " de $it" }.orEmpty()}"
            return Found(emptyList(), notes)
        }
        val fmt = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.ROOT)
        val groups = msgs.groupBy { it.chat }.entries.sortedByDescending { e -> e.value.maxOf { it.ts } }.take(maxChats)
        val refs = groups.map { (name, list) ->
            val n = ctx.nextN++
            val newest = list.sortedByDescending { it.ts }.take(perChat)
            val body = buildString {
                append("Conversa: ").append(name).append(" · mensagem mais recente em ").append(fmt.format(java.util.Date(newest.first().ts))).append('\n')
                newest.forEach { m -> append(fmt.format(java.util.Date(m.ts))).append(' ').append(m.sender).append(": ").append(m.text.replace('\n', ' ')).append('\n') }
            }
            ctx.taint.onExternal("whatsapp $name", body)
            ctx.sources += UiSource(n, null, "WhatsApp · $name", "WhatsApp", app.emi.index.Indexer.waUri(name), fmt.format(java.util.Date(newest.first().ts)), newest.first().text.take(160))
            SourceRef(n, null, name, "WhatsApp", app.emi.index.Indexer.waUri(name), body.take(ctx.maxCharsPerSource), null, UntrustedContent.Kind.WHATSAPP)
        }
        notes += "Mensagens em ordem da mais recente para a mais antiga; a primeira conversa é a que recebeu mensagem por último."
        ctx.trace += "Leu mensagens do WhatsApp${chat?.let { " de $it" } ?: " recentes"} (${msgs.size})"
        return Found(refs, notes)
    }

    // ---------- Web ----------

    private suspend fun webSearch(call: ToolCall, ctx: TurnCtx): String {
        val q = call.str("query") ?: return "Faltou o parâmetro query."
        return when (val r = g.ddg.search(q)) {
            is SearchOutcome.Success -> {
                val refs = r.results.take(6).map { res ->
                    val n = ctx.nextN++
                    ctx.sources += UiSource(n, null, res.title, "Web", res.url, res.host, res.snippet)
                    ctx.taint.onExternal("web ${res.host}", res.title + " " + res.snippet)
                    SourceRef(n, null, res.title, "Resultado web (${res.host})", res.url, "${res.title}\n${res.snippet}\n${res.url}", null, UntrustedContent.Kind.SEARCH_RESULT)
                }
                ctx.webs += UiWeb(q, r.results.take(6).map { UiWebResult(it.title, it.url, it.snippet) }, null, r.browserUrl)
                ctx.trace += "Pesquisou na web: \"$q\"${if (r.fromCache) " (cache)" else ""}"
                PromptBuilder.toolResult("Resultados do DuckDuckGo para \"$q\" (use read_webpage para abrir um link antes de afirmar detalhes):", refs)
            }
            is SearchOutcome.NoResults -> { ctx.trace += "Web sem resultados: \"$q\""; "Nenhum resultado na web para \"$q\"." }
            is SearchOutcome.Blocked -> {
                ctx.webs += UiWeb(q, emptyList(), r.reason, r.browserUrl)
                ctx.trace += "DuckDuckGo pediu verificação (CAPTCHA). Não foi contornado."
                "O DuckDuckGo bloqueou a busca e pediu verificação humana. NÃO tente de novo. Avise o usuário e diga que ele pode abrir a busca no navegador pelo botão do cartão."
            }
            is SearchOutcome.RateLimited -> "Limite de buscas do app atingido para evitar abuso. Tente de novo em ${r.retryAfterMillis / 1000} s."
            is SearchOutcome.Failed -> "A busca falhou: ${r.message}"
        }
    }

    private suspend fun readPage(call: ToolCall, ctx: TurnCtx): String {
        val url = call.str("url") ?: return "Faltou o parâmetro url."
        return when (val r = g.pages.read(url)) {
            is WebPageReader.Outcome.Ok -> {
                val n = ctx.nextN++
                val host = Uri.parse(r.page.url).host.orEmpty()
                ctx.sources += UiSource(n, null, r.page.title.ifBlank { host }, "Web", r.page.url, host, r.page.text.take(200))
                ctx.taint.onExternal("página $host", r.page.text)
                ctx.trace += "Leu a página $host"
                PromptBuilder.toolResult("Texto da página:", listOf(SourceRef(n, null, r.page.title, "Página web ($host)", r.page.url, r.page.text, null, UntrustedContent.Kind.WEB)))
            }
            is WebPageReader.Outcome.Blocked -> { ctx.trace += "Página bloqueou o acesso: $url"; "A página bloqueou o acesso automático (${r.reason}). Não tente contornar; ofereça abrir no navegador." }
            is WebPageReader.Outcome.Failed -> "Não consegui abrir a página: ${r.message}"
        }
    }

    // ---------- Arquivos e notas ----------

    private suspend fun emiFiles(): List<Pair<Long, app.emi.files.EmiFile>> = g.files.list().mapNotNull { f ->
        val item = g.index.getByUri(f.uri.toString()) ?: run {
            g.indexer.indexOwnFile(f.uri, f.name, f.format.mime, if (f.format == FileFormat.PDF) Source.PDF else Source.DOCUMENT, runCatching { g.files.readText(f) }.getOrDefault(""), f.size)
            g.index.getByUri(f.uri.toString())
        }
        item?.let { it.id to f }
    }

    private suspend fun listFiles(ctx: TurnCtx): String {
        val list = emiFiles()
        ctx.trace += "Listou arquivos do Emi (${list.size})"
        if (list.isEmpty()) return "Nenhum arquivo criado pelo Emi ainda."
        return "Arquivos em Documentos/Emi:\n" + list.joinToString("\n") { (id, f) -> "id=$id | ${f.name} | ${f.format.ext}" }
    }

    private suspend fun readFile(call: ToolCall, ctx: TurnCtx): String {
        val id = call.long("file_id") ?: return "Faltou file_id."
        val item = g.index.get(id) ?: return "Arquivo $id não encontrado."
        val own = emiFiles().firstOrNull { it.first == id }?.second
        val text = if (own != null) g.files.readText(own) else g.index.chunks(id).joinToString("\n") { it.text }
        val n = ctx.nextN++
        ctx.sources += UiSource(n, id, item.title, item.source.label, item.uri, null, text.take(200))
        ctx.taint.onExternal("arquivo ${item.title}", text)
        ctx.trace += "Leu ${item.title}"
        return PromptBuilder.toolResult("Conteúdo de ${item.title}:", listOf(SourceRef(n, id, item.title, item.source.label, item.uri, text, null, UntrustedContent.Kind.FILE)))
    }

    private suspend fun createFile(call: ToolCall, ctx: TurnCtx): String {
        val name = call.str("name") ?: return "Faltou name."
        val fmt = FileFormat.of(call.str("format")) ?: return "Formato inválido. Use txt, md, csv, docx ou pdf."
        val content = call.str("content") ?: return "Faltou content."
        return when (val r = g.files.create(name, fmt, content)) {
            is FileStore.CreateResult.Created -> {
                ctx.actions += UiAction(UUID.randomUUID().toString(), "open_file", r.file.uri.toString(), "Arquivo criado", "${r.file.name} em Documentos/Emi", false, "Abrir", state = UiAction.STATE_DONE, result = r.file.format.mime)
                ctx.trace += "Criou ${r.file.name}"
                "Arquivo ${r.file.name} criado em Documentos/Emi."
            }
            is FileStore.CreateResult.Exists -> {
                val id = g.index.getByUri(r.existing.uri.toString())?.id
                ctx.actions += UiAction(
                    UUID.randomUUID().toString(), "edit_file", json(mapOf("uri" to r.existing.uri.toString(), "content" to content)),
                    "Sobrescrever ${r.existing.name}?", "Já existe um arquivo com esse nome${if (id != null) " (id $id)" else ""}.\nNovo conteúdo:\n${content.take(700)}${if (content.length > 700) "…" else ""}",
                    confirm = true, buttonText = "Sobrescrever", warning = taintWarning(ctx),
                )
                "Já existe ${r.existing.name}. Mostrei um cartão para o usuário confirmar se quer sobrescrever. Nada foi alterado ainda."
            }
        }
    }

    private suspend fun ownFile(id: Long?): app.emi.files.EmiFile? = id?.let { i -> emiFiles().firstOrNull { it.first == i }?.second }

    private suspend fun editFile(call: ToolCall, ctx: TurnCtx): String {
        val file = ownFile(call.long("file_id")) ?: return "Só posso editar arquivos criados pelo Emi (veja list_files)."
        val content = call.str("content") ?: return "Faltou content."
        ctx.actions += UiAction(
            UUID.randomUUID().toString(), "edit_file", json(mapOf("uri" to file.uri.toString(), "content" to content)),
            "Sobrescrever ${file.name}?", "O conteúdo atual será substituído por:\n${content.take(900)}${if (content.length > 900) "…" else ""}",
            confirm = true, buttonText = "Sobrescrever", warning = taintWarning(ctx),
        )
        return "Mostrei um cartão para o usuário confirmar a alteração de ${file.name}. Nada foi alterado ainda."
    }

    private suspend fun deleteFile(call: ToolCall, ctx: TurnCtx): String {
        val file = ownFile(call.long("file_id")) ?: return "Só posso apagar arquivos criados pelo Emi (veja list_files)."
        ctx.actions += UiAction(
            UUID.randomUUID().toString(), "delete_file", json(mapOf("uri" to file.uri.toString())),
            "Apagar ${file.name}?", "O arquivo será removido de Documentos/Emi. Não dá para desfazer.",
            confirm = true, buttonText = "Apagar", warning = taintWarning(ctx),
        )
        return "Mostrei um cartão para o usuário confirmar se quer apagar ${file.name}. Nada foi apagado ainda."
    }

    private fun createNote(call: ToolCall, ctx: TurnCtx): String {
        val title = call.str("title") ?: "Nota"
        val body = call.str("body") ?: return "Faltou body."
        val note = g.notes.create(title, body)
        g.indexer.indexNote(note)
        ctx.actions += UiAction(UUID.randomUUID().toString(), "open_note", note.id.toString(), "Nota criada", title, false, "Ver notas", state = UiAction.STATE_DONE)
        ctx.trace += "Criou a nota \"$title\""
        return "Nota \"$title\" criada."
    }

    // ---------- Email ----------

    private suspend fun emailSearch(call: ToolCall, ctx: TurnCtx): String {
        if (!g.mail.configured()) return "O email não está configurado. Oriente o usuário a usar Sistema › Email (a senha de app nunca vai no chat)."
        val list = g.mail.search(call.str("query"), call.long("days")?.toInt(), 10)
        ctx.trace += "Buscou emails: \"${call.str("query").orEmpty()}\" (${list.size})"
        if (list.isEmpty()) return "Nenhum email encontrado."
        val refs = list.map { m ->
            val n = ctx.nextN++
            val date = java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", java.util.Locale.ROOT).format(java.util.Date(m.date))
            ctx.sources += UiSource(n, null, m.subject.ifBlank { "(sem assunto)" }, "Email", "emi://mail/${m.uid}", m.from, m.snippet)
            ctx.taint.onExternal("email de ${m.fromAddress}", "${m.from} ${m.subject} ${m.snippet}")
            SourceRef(n, null, m.subject, "Email (email_id=${m.uid})", "emi://mail/${m.uid}", "De: ${m.from} <${m.fromAddress}>\nData: $date\nAssunto: ${m.subject}\n${m.snippet}", null, UntrustedContent.Kind.EMAIL)
        }
        return PromptBuilder.toolResult("Emails encontrados (somente leitura, nada foi marcado como lido):", refs)
    }

    /** Emails para responder uma pergunta de leitura ("tem email novo do banco?"). Somente leitura (PEEK). */
    suspend fun emailContext(q: LocalQuery, ctx: TurnCtx, limit: Int = 6): Found {
        if (!g.mail.configured()) return Found(emptyList(), listOf("O email não está configurado. O usuário configura em Sistema › Email (a senha de app nunca vai no chat)."))
        val generic = setOf("email", "emails", "mail", "gmail", "inbox", "caixa", "entrada", "recebi", "chegou", "chegaram", "novo", "novos", "nova", "novas")
        val term = q.terms.firstOrNull { it !in generic && it.length > 2 }
        val days = q.from?.let { ((System.currentTimeMillis() - it) / 86_400_000L + 1).toInt().coerceAtLeast(1) }
        val list = g.mail.search(term, days, limit)
        val fmt = java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", java.util.Locale.ROOT)
        val refs = list.map { m ->
            val n = ctx.nextN++
            ctx.sources += UiSource(n, null, m.subject.ifBlank { "(sem assunto)" }, "Email", "emi://mail/${m.uid}", m.from, m.snippet)
            ctx.taint.onExternal("email de ${m.fromAddress}", "${m.from} ${m.subject} ${m.snippet}")
            SourceRef(n, null, m.subject, "Email (email_id=${m.uid})", "emi://mail/${m.uid}",
                "De: ${m.from} <${m.fromAddress}>\nData: ${fmt.format(java.util.Date(m.date))}\nAssunto: ${m.subject}\n${m.snippet}".take(ctx.maxCharsPerSource), null, UntrustedContent.Kind.EMAIL)
        }
        ctx.trace += "Buscou emails${term?.let { ": \"$it\"" }.orEmpty()} (${list.size}) · somente leitura"
        val notes = buildList {
            add("Emails do mais recente para o mais antigo. Nada foi marcado como lido. Para ler um inteiro, use email_read com o email_id.")
            q.periodLabel?.let { add("Período: $it.") }
            if (list.isEmpty()) add("Nenhum email encontrado.")
        }
        return Found(refs, notes)
    }

    private suspend fun emailRead(call: ToolCall, ctx: TurnCtx): String {
        if (!g.mail.configured()) return "O email não está configurado."
        val uid = call.long("email_id") ?: return "Faltou email_id."
        val m = g.mail.read(uid) ?: return "Email $uid não encontrado."
        val n = ctx.nextN++
        ctx.sources += UiSource(n, null, m.summary.subject, "Email", "emi://mail/$uid", m.summary.from, m.body.take(200))
        ctx.taint.onExternal("email de ${m.summary.fromAddress}", m.body)
        ctx.trace += "Leu o email \"${m.summary.subject}\" (continua não lido no Gmail)"
        val text = "De: ${m.summary.from} <${m.summary.fromAddress}>\nPara: ${m.to.joinToString()}\nAssunto: ${m.summary.subject}\n" +
            (if (m.attachments.isNotEmpty()) "Anexos: ${m.attachments.joinToString()}\n" else "") + "\n" + m.body
        return PromptBuilder.toolResult("Email completo:", listOf(SourceRef(n, null, m.summary.subject, "Email", "emi://mail/$uid", text, null, UntrustedContent.Kind.EMAIL)))
    }

    private suspend fun emailDraft(call: ToolCall, ctx: TurnCtx): String {
        if (!g.mail.configured()) return "O email não está configurado."
        val to = call.str("to")?.split(',', ';')?.map { it.trim() }?.filter { it.contains('@') }.orEmpty()
        if (to.isEmpty()) return "Faltou um destinatário válido."
        val subject = call.str("subject").orEmpty()
        val body = call.str("body") ?: return "Faltou body."
        val replyUid = call.long("reply_to_email_id")
        val fromExternal = ctx.taint.valuesOnlyFromExternal(to)
        val warn = when {
            fromExternal.isNotEmpty() -> "Destinatário que só apareceu em conteúdo externo (email/site/arquivo), não no seu pedido: ${fromExternal.joinToString()}. Confira antes de enviar."
            else -> taintWarning(ctx)
        }
        ctx.actions += UiAction(
            UUID.randomUUID().toString(), "email_send",
            json(mapOf("to" to to.joinToString(","), "subject" to subject, "body" to body, "reply" to (replyUid?.toString() ?: ""))),
            "Enviar email?", "De: ${g.mail.address()}\nPara: ${to.joinToString()}\nAssunto: $subject\n\n$body",
            confirm = true, buttonText = "Enviar", warning = warn,
        )
        return "Rascunho mostrado ao usuário. O email só será enviado se ele tocar em Enviar e confirmar. Não diga que foi enviado."
    }

    // ---------- WhatsApp ----------

    private suspend fun waRecent(call: ToolCall, ctx: TurnCtx): String {
        val limit = (call.long("limit") ?: 12).toInt().coerceIn(1, 40)
        val name = call.str("chat")
        val r = whatsAppContext(null, name, null, ctx, perChat = limit, maxChats = if (name != null) 1 else 4)
        val notes = r.notes.joinToString("\n")
        if (r.refs.isEmpty()) return notes.ifBlank { "Nenhuma mensagem encontrada." }
        return PromptBuilder.toolResult("Mensagens do WhatsApp guardadas no celular:\n$notes", r.refs)
    }

    private fun waPrepare(call: ToolCall, ctx: TurnCtx): String {
        val text = call.str("text") ?: return "Faltou text."
        val chat = call.str("chat")?.let { g.whatsapp.findChat(it) ?: it }
        val phone = call.str("phone")
        ctx.actions += UiAction(
            UUID.randomUUID().toString(), "whatsapp_open", json(mapOf("text" to text, "chat" to (chat ?: ""), "phone" to (phone ?: ""))),
            "Mensagem para ${chat ?: phone ?: "WhatsApp"}", text, confirm = false, buttonText = "Abrir no WhatsApp", warning = taintWarning(ctx),
        )
        return "Cartão mostrado. O WhatsApp só abre quando o usuário tocar, e ele mesmo toca em Enviar lá. Não diga que foi enviado."
    }

    // ---------- Agenda, alarme, lembrete, apps ----------

    private fun event(call: ToolCall, ctx: TurnCtx): String {
        val title = call.str("title") ?: return "Faltou title."
        val start = DateParsing.parseLocal(call.str("start"), zone) ?: return "Data de início inválida. Use AAAA-MM-DDTHH:MM."
        val end = DateParsing.parseLocal(call.str("end"), zone)
        val details = buildString {
            append(title).append('\n').append(DateParsing.human(start))
            end?.let { append(" até ").append(DateParsing.human(it)) }
            call.str("location")?.let { append("\nLocal: ").append(it) }
            call.str("description")?.let { append("\n").append(it) }
        }
        ctx.actions += UiAction(UUID.randomUUID().toString(), "create_event", call.args.toString(), "Evento na agenda", details, false, "Abrir na agenda", warning = taintWarning(ctx))
        return "Cartão do evento mostrado. A agenda abre preenchida quando o usuário tocar; ele salva lá."
    }

    private fun alarm(call: ToolCall, ctx: TurnCtx): String {
        val h = call.long("hour")?.toInt() ?: return "Faltou hour."
        val m = call.long("minute")?.toInt() ?: 0
        if (h !in 0..23 || m !in 0..59) return "Horário inválido."
        val days = DateParsing.calendarDays(call.list("days"))
        val details = "%02d:%02d".format(h, m) + (call.str("label")?.let { " · $it" } ?: "") + if (days.isNotEmpty()) " · repete: ${call.list("days").joinToString()}" else ""
        ctx.actions += UiAction(UUID.randomUUID().toString(), "set_alarm", call.args.toString(), "Alarme", details, false, "Abrir no Relógio", warning = taintWarning(ctx))
        return "Cartão do alarme mostrado. O app Relógio abre preenchido quando o usuário tocar."
    }

    private fun reminder(call: ToolCall, ctx: TurnCtx): String {
        val text = call.str("text") ?: return "Faltou text."
        val at = DateParsing.parseLocal(call.str("at"), zone) ?: return "Horário inválido. Use AAAA-MM-DDTHH:MM."
        if (at.toInstant().toEpochMilli() < System.currentTimeMillis()) return "Esse horário já passou."
        ctx.actions += UiAction(UUID.randomUUID().toString(), "set_reminder", call.args.toString(), "Lembrete", "$text\n${DateParsing.human(at)}", false, "Agendar lembrete", warning = taintWarning(ctx))
        return "Cartão do lembrete mostrado. Ele só é agendado quando o usuário tocar."
    }

    private fun openApp(call: ToolCall, ctx: TurnCtx): String {
        val name = call.str("name") ?: return "Faltou name."
        val app = g.actions.findApp(name) ?: return "Não encontrei um app chamado \"$name\" instalado."
        if (!ctx.taint.tainted) {
            if (!g.actions.openApp(app)) return "O app ${app.label} não pode ser aberto."
            ctx.trace += "Abriu ${app.label}"
            return "Abri o app ${app.label}."
        }
        ctx.actions += UiAction(UUID.randomUUID().toString(), "open_app", app.packageName, "Abrir app", app.label, false, "Abrir ${app.label}")
        return "Cartão para abrir ${app.label} mostrado."
    }

    /** Comando do aparelho pedido pelo modelo: roda direto se o pedido veio do usuário; depois de ler conteúdo externo, vira cartão. */
    private fun device(call: ToolCall, ctx: TurnCtx): String {
        val command = call.str("command") ?: return "Faltou command."
        val cmd = app.emi.core.device.DeviceCommands.parse(command)
            ?: return "NÃO EXECUTADO: \"$command\" não é um comando que o app sabe fazer. Diga ao usuário que você não consegue fazer isso e sugira algo possível. " +
                "Comandos possíveis: lanterna, timer, alarme, tocar/pausar/pular música, tocar uma música ou artista por nome (Spotify, YouTube Music), volume, silencioso/vibrar, câmera, abrir apps, painéis de Wi-Fi/Bluetooth/brilho, bateria."
        if (ctx.taint.tainted) {
            ctx.actions += UiAction(UUID.randomUUID().toString(), "device", command, "Comando no celular", command, false, "Executar", warning = taintWarning(ctx))
            return "Cartão mostrado. O comando só roda quando o usuário tocar."
        }
        val r = g.device.run(cmd) ?: return "Esse app não está instalado."
        ctx.trace += "Celular: ${r.text}"
        if (r.leftApp) ctx.handoff = true
        r.fix?.let { ctx.actions += fixAction(it) }
        return r.text
    }

    /**
     * Guardar na memória. Só o que o usuário disse vale: depois de ler conteúdo externo no mesmo
     * turno (email, site, mensagem), o fato vira cartão com toque, para um texto malicioso não
     * escrever na memória sozinho.
     */
    private suspend fun remember(call: ToolCall, ctx: TurnCtx): String {
        if (!g.settings.current().memory) return "A memória está desligada (Sistema › Memória). Diga ao usuário que ele pode ligar."
        val fact = call.str("fact") ?: return "Faltou fact."
        if (ctx.taint.tainted) {
            ctx.actions += UiAction(UUID.randomUUID().toString(), "remember", fact, "Guardar na memória?", fact, false, "Guardar", warning = taintWarning(ctx))
            return "Cartão mostrado. Só é guardado quando o usuário tocar."
        }
        return when (val r = g.memory.add(fact, "model")) {
            is app.emi.core.db.MemoryRepo.Added.New -> { ctx.trace += "Guardou na memória: ${r.fact.text}"; "Guardado: ${r.fact.text}" }
            is app.emi.core.db.MemoryRepo.Added.Already -> "Já estava na memória: ${r.fact.text}"
            is app.emi.core.db.MemoryRepo.Added.Rejected -> "NÃO GUARDADO: ${r.reason}"
        }
    }

    private fun taintWarning(ctx: TurnCtx): String? =
        if (ctx.taint.tainted) "Esta ação foi sugerida depois de ler conteúdo externo (${ctx.taint.externalOrigins().take(2).joinToString()}). Confira os dados." else null

    companion object {
        fun fixAction(f: app.emi.device.DeviceControl.Fix) =
            UiAction(UUID.randomUUID().toString(), "open_settings", f.settingsAction, f.title, f.details, false, "Permitir")

        fun json(map: Map<String, String>): String =
            kotlinx.serialization.json.JsonObject(map.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }).toString()

        fun parse(s: String): Map<String, String> = runCatching {
            Json.parseToJsonElement(s).let { it as kotlinx.serialization.json.JsonObject }
                .mapValues { (it.value as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty() }
        }.getOrDefault(emptyMap())
    }
}
