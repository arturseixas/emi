package app.emi.core.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Nível de risco de cada ferramenta.
 *
 * - [READ]: só lê dados locais ou busca na web (quando a web está ligada). Executa direto.
 * - [CREATE]: cria algo novo sem destruir nada (arquivo novo, nota, rascunho). Executa e mostra o resultado.
 * - [OPEN]: abre outro app já preenchido (agenda, relógio, WhatsApp). Só com toque do usuário no cartão.
 * - [CONFIRM]: envia, apaga ou sobrescreve. Só com confirmação explícita.
 */
enum class Risk { READ, CREATE, OPEN, CONFIRM }

data class Param(val name: String, val type: String, val description: String, val required: Boolean = true, val enum: List<String>? = null)

data class ToolSpec(
    val name: String,
    val description: String,
    val params: List<Param>,
    val risk: Risk,
    /** Precisa de internet (fica fora quando a web está desligada). */
    val needsNetwork: Boolean = false,
    /** Grupo de função: o app só oferece ao modelo as ferramentas de funções configuradas. */
    val group: Group,
) {
    enum class Group { LOCAL, WEB, FILES, EMAIL, WHATSAPP, ACTIONS }

    /** Especificação OpenAPI usada pelo LiteRT-LM (OpenApiTool). */
    fun openApiJson(): String = buildJsonObject {
        put("name", name)
        put("description", description)
        put("parameters", buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                for (p in params) put(p.name, buildJsonObject {
                    put("type", p.type)
                    put("description", p.description)
                    if (p.enum != null) put("enum", buildJsonArray { p.enum.forEach { add(JsonPrimitive(it)) } })
                    if (p.type == "array") put("items", buildJsonObject { put("type", "string") })
                })
            })
            put("required", buildJsonArray { params.filter { it.required }.forEach { add(JsonPrimitive(it.name)) } })
        })
    }.toString()
}

object ToolCatalog {
    val SEARCH_LOCAL = ToolSpec(
        "search_local", "Busca no índice local do celular (fotos, prints, PDFs, documentos, áudios transcritos, notas, WhatsApp). Use para perguntas sobre os arquivos do usuário.",
        listOf(
            Param("query", "string", "O que procurar, em linguagem natural."),
            Param("source", "string", "Filtrar por tipo de fonte.", required = false, enum = listOf("any", "photo", "screenshot", "pdf", "doc", "audio", "note", "whatsapp", "file")),
        ),
        Risk.READ, group = ToolSpec.Group.LOCAL,
    )
    val WEB_SEARCH = ToolSpec(
        "web_search", "Pesquisa na internet pelo DuckDuckGo. Use só quando a resposta precisar de informação da web.",
        listOf(Param("query", "string", "Termos da busca.")), Risk.READ, needsNetwork = true, group = ToolSpec.Group.WEB,
    )
    val READ_WEBPAGE = ToolSpec(
        "read_webpage", "Abre uma página (de um resultado de busca) e extrai o texto para citar.",
        listOf(Param("url", "string", "URL http(s) da página.")), Risk.READ, needsNetwork = true, group = ToolSpec.Group.WEB,
    )
    val CREATE_FILE = ToolSpec(
        "create_file", "Cria um arquivo NOVO na pasta Documentos/Emi. Formatos: txt, md, csv, docx, pdf. Para csv, use linhas separadas por quebra de linha e colunas por vírgula.",
        listOf(
            Param("name", "string", "Nome do arquivo sem extensão."),
            Param("format", "string", "Formato.", enum = listOf("txt", "md", "csv", "docx", "pdf")),
            Param("content", "string", "Conteúdo completo. Em md/docx/pdf pode usar # títulos, listas com - e **negrito**."),
        ),
        Risk.CREATE, group = ToolSpec.Group.FILES,
    )
    val EDIT_FILE = ToolSpec(
        "edit_file", "Substitui o conteúdo de um arquivo existente criado pelo Emi ou indexado. Sobrescreve: o usuário precisa confirmar.",
        listOf(
            Param("file_id", "integer", "ID do arquivo (veja list_files ou as fontes)."),
            Param("content", "string", "Novo conteúdo completo."),
        ),
        Risk.CONFIRM, group = ToolSpec.Group.FILES,
    )
    val DELETE_FILE = ToolSpec(
        "delete_file", "Apaga um arquivo criado pelo Emi. O usuário precisa confirmar.",
        listOf(Param("file_id", "integer", "ID do arquivo.")), Risk.CONFIRM, group = ToolSpec.Group.FILES,
    )
    val LIST_FILES = ToolSpec(
        "list_files", "Lista os arquivos criados pelo Emi (id, nome, formato).", emptyList(), Risk.READ, group = ToolSpec.Group.FILES,
    )
    val READ_FILE = ToolSpec(
        "read_file", "Lê o texto de um arquivo indexado ou criado pelo Emi.",
        listOf(Param("file_id", "integer", "ID do arquivo/item.")), Risk.READ, group = ToolSpec.Group.FILES,
    )
    val CREATE_NOTE = ToolSpec(
        "create_note", "Cria uma nota no Emi.",
        listOf(Param("title", "string", "Título."), Param("body", "string", "Texto da nota.")), Risk.CREATE, group = ToolSpec.Group.FILES,
    )
    val EMAIL_SEARCH = ToolSpec(
        "email_search", "Busca emails no Gmail do usuário (somente leitura, não marca como lido).",
        listOf(
            Param("query", "string", "Palavras para procurar no assunto, remetente ou corpo. Vazio = mais recentes.", required = false),
            Param("days", "integer", "Limitar aos últimos N dias.", required = false),
        ),
        Risk.READ, needsNetwork = true, group = ToolSpec.Group.EMAIL,
    )
    val EMAIL_READ = ToolSpec(
        "email_read", "Lê o conteúdo de um email pelo id retornado em email_search (não marca como lido).",
        listOf(Param("email_id", "integer", "ID do email.")), Risk.READ, needsNetwork = true, group = ToolSpec.Group.EMAIL,
    )
    val EMAIL_DRAFT = ToolSpec(
        "email_draft", "Prepara um rascunho de email para o usuário revisar. NÃO envia. O envio só acontece se o usuário tocar em Enviar e confirmar.",
        listOf(
            Param("to", "string", "Destinatário(s), separados por vírgula."),
            Param("subject", "string", "Assunto."),
            Param("body", "string", "Corpo do email."),
            Param("reply_to_email_id", "integer", "Se for resposta, o id do email original.", required = false),
        ),
        Risk.CONFIRM, needsNetwork = true, group = ToolSpec.Group.EMAIL,
    )
    val WHATSAPP_RECENT = ToolSpec(
        "whatsapp_recent", "Lê mensagens recebidas do WhatsApp (notificações salvas e conversas importadas).",
        listOf(
            Param("chat", "string", "Nome do contato ou grupo. Vazio = conversas recentes.", required = false),
            Param("limit", "integer", "Quantidade de mensagens.", required = false),
        ),
        Risk.READ, group = ToolSpec.Group.WHATSAPP,
    )
    val WHATSAPP_PREPARE = ToolSpec(
        "whatsapp_prepare", "Prepara uma mensagem para o usuário abrir no WhatsApp e enviar ele mesmo. Nada é enviado automaticamente.",
        listOf(
            Param("text", "string", "Texto da mensagem."),
            Param("chat", "string", "Nome do contato/grupo, se souber.", required = false),
            Param("phone", "string", "Telefone com DDI, se o usuário informou (ex.: 5511999999999).", required = false),
        ),
        Risk.OPEN, group = ToolSpec.Group.WHATSAPP,
    )
    val CREATE_EVENT = ToolSpec(
        "create_event", "Prepara um evento na agenda. O app de agenda abre preenchido para o usuário salvar.",
        listOf(
            Param("title", "string", "Título."),
            Param("start", "string", "Início em ISO-8601 local, ex.: 2026-12-05T14:00."),
            Param("end", "string", "Fim em ISO-8601 local.", required = false),
            Param("location", "string", "Local.", required = false),
            Param("description", "string", "Descrição.", required = false),
            Param("all_day", "boolean", "Dia inteiro.", required = false),
        ),
        Risk.OPEN, group = ToolSpec.Group.ACTIONS,
    )
    val SET_ALARM = ToolSpec(
        "set_alarm", "Prepara um alarme no app Relógio.",
        listOf(
            Param("hour", "integer", "Hora (0-23)."),
            Param("minute", "integer", "Minuto (0-59)."),
            Param("label", "string", "Rótulo.", required = false),
            Param("days", "array", "Dias da semana para repetir: seg, ter, qua, qui, sex, sab, dom.", required = false),
        ),
        Risk.OPEN, group = ToolSpec.Group.ACTIONS,
    )
    val SET_REMINDER = ToolSpec(
        "set_reminder", "Agenda um lembrete do Emi (notificação no horário).",
        listOf(Param("text", "string", "Do que lembrar."), Param("at", "string", "Quando, em ISO-8601 local, ex.: 2026-12-05T09:30.")),
        Risk.OPEN, group = ToolSpec.Group.ACTIONS,
    )
    val OPEN_APP = ToolSpec(
        "open_app", "Abre um aplicativo instalado pelo nome.",
        listOf(Param("name", "string", "Nome do app, ex.: Spotify, Câmera, Maps.")), Risk.READ, group = ToolSpec.Group.ACTIONS,
    )

    val ALL = listOf(
        SEARCH_LOCAL, WEB_SEARCH, READ_WEBPAGE, LIST_FILES, READ_FILE, CREATE_FILE, EDIT_FILE, DELETE_FILE, CREATE_NOTE,
        EMAIL_SEARCH, EMAIL_READ, EMAIL_DRAFT, WHATSAPP_RECENT, WHATSAPP_PREPARE, CREATE_EVENT, SET_ALARM, SET_REMINDER, OPEN_APP,
    )

    fun byName(name: String): ToolSpec? = ALL.firstOrNull { it.name == name }

    /** Ferramentas disponíveis conforme o que o usuário ligou. */
    fun available(webEnabled: Boolean, emailConfigured: Boolean, whatsappEnabled: Boolean): List<ToolSpec> = ALL.filter {
        when (it.group) {
            ToolSpec.Group.WEB -> webEnabled
            ToolSpec.Group.EMAIL -> emailConfigured
            ToolSpec.Group.WHATSAPP -> whatsappEnabled
            else -> true
        }
    }
}

/** Chamada de ferramenta proposta pelo modelo. */
data class ToolCall(val name: String, val args: JsonObject) {
    fun str(key: String): String? = (args[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.takeIf { it.isNotBlank() }
    fun long(key: String): Long? = (args[key] as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() ?: it.content.trim().toLongOrNull() }
    fun bool(key: String): Boolean? = (args[key] as? JsonPrimitive)?.let { it.booleanOrNull ?: it.content.toBooleanStrictOrNull() }
    fun list(key: String): List<String> = when (val v = args[key]) {
        is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.content }
        is JsonPrimitive -> v.content.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        else -> emptyList()
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        fun parseArgs(raw: Any?): JsonObject = when (raw) {
            null -> JsonObject(emptyMap())
            is JsonObject -> raw
            is String -> runCatching { json.parseToJsonElement(raw) as JsonObject }.getOrElse { JsonObject(emptyMap()) }
            is Map<*, *> -> JsonObject(raw.entries.associate { (k, v) -> k.toString() to toJson(v) })
            else -> JsonObject(emptyMap())
        }

        fun toJson(v: Any?): JsonElement = when (v) {
            null -> JsonNull
            is JsonElement -> v
            is String -> JsonPrimitive(v)
            is Number -> JsonPrimitive(v)
            is Boolean -> JsonPrimitive(v)
            is Map<*, *> -> JsonObject(v.entries.associate { (k, x) -> k.toString() to toJson(x) })
            is Iterable<*> -> JsonArray(v.map { toJson(it) })
            else -> JsonPrimitive(v.toString())
        }

        /**
         * Reserva: alguns modelos escrevem a chamada no texto. Aceita
         * ```tool_code / json``` com {"name": ..., "arguments"|"args"|"parameters": {...}}.
         */
        fun parseFromText(text: String): ToolCall? {
            val candidates = Regex("\\{[\\s\\S]*\\}").findAll(text).map { it.value }.toList()
            for (c in candidates) {
                val obj = runCatching { json.parseToJsonElement(c) as? JsonObject }.getOrNull() ?: continue
                val name = (obj["name"] ?: obj["tool"] ?: obj["function"])?.jsonPrimitive?.content ?: continue
                if (ToolCatalog.byName(name) == null) continue
                val args = (obj["arguments"] ?: obj["args"] ?: obj["parameters"]) as? JsonObject ?: JsonObject(emptyMap())
                return ToolCall(name, args)
            }
            return null
        }
    }
}
