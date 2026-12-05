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
 * - [DEVICE]: muda um ajuste do próprio celular (lanterna, volume, música, timer). Executa direto quando
 *   o pedido veio do usuário; depois de ler conteúdo externo no mesmo turno, vira cartão.
 * - [CONFIRM]: envia, apaga ou sobrescreve. Só com confirmação explícita.
 */
enum class Risk { READ, CREATE, OPEN, DEVICE, CONFIRM }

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
    enum class Group { LOCAL, WEB, FILES, EMAIL, WHATSAPP, ACTIONS, MEMORY }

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
    // Descrições curtas de propósito: os modelos NPU têm contexto fixo de ~4 mil tokens.
    val SEARCH_LOCAL = ToolSpec(
        "search_local", "Busca no celular: fotos e prints (texto por OCR), PDFs, documentos, áudios, notas e WhatsApp.",
        listOf(
            Param("query", "string", "O que procurar, como o usuário disse."),
            Param("source", "string", "Tipo de fonte.", required = false, enum = listOf("any", "photo", "screenshot", "pdf", "doc", "audio", "note", "whatsapp", "file")),
        ),
        Risk.READ, group = ToolSpec.Group.LOCAL,
    )
    val WEB_SEARCH = ToolSpec(
        "web_search", "Pesquisa na internet.",
        listOf(Param("query", "string", "Termos.")), Risk.READ, needsNetwork = true, group = ToolSpec.Group.WEB,
    )
    val READ_WEBPAGE = ToolSpec(
        "read_webpage", "Lê o texto de um link dos resultados.",
        listOf(Param("url", "string", "URL.")), Risk.READ, needsNetwork = true, group = ToolSpec.Group.WEB,
    )
    val CREATE_FILE = ToolSpec(
        "create_file", "Cria arquivo novo em Documentos/Emi.",
        listOf(
            Param("name", "string", "Nome sem extensão."),
            Param("format", "string", "Formato.", enum = listOf("txt", "md", "csv", "docx", "pdf")),
            Param("content", "string", "Conteúdo. md/docx/pdf aceitam # título, - lista, **negrito**. csv: vírgulas."),
        ),
        Risk.CREATE, group = ToolSpec.Group.FILES,
    )
    val EDIT_FILE = ToolSpec(
        "edit_file", "Substitui o conteúdo de um arquivo do Emi (o usuário confirma).",
        listOf(Param("file_id", "integer", "ID (list_files)."), Param("content", "string", "Conteúdo novo completo.")),
        Risk.CONFIRM, group = ToolSpec.Group.FILES,
    )
    val DELETE_FILE = ToolSpec(
        "delete_file", "Apaga um arquivo do Emi (o usuário confirma).",
        listOf(Param("file_id", "integer", "ID.")), Risk.CONFIRM, group = ToolSpec.Group.FILES,
    )
    val LIST_FILES = ToolSpec(
        "list_files", "Lista os arquivos do Emi (id, nome).", emptyList(), Risk.READ, group = ToolSpec.Group.FILES,
    )
    val READ_FILE = ToolSpec(
        "read_file", "Lê um arquivo pelo id.",
        listOf(Param("file_id", "integer", "ID.")), Risk.READ, group = ToolSpec.Group.FILES,
    )
    val CREATE_NOTE = ToolSpec(
        "create_note", "Cria uma nota.",
        listOf(Param("title", "string", "Título."), Param("body", "string", "Texto.")), Risk.CREATE, group = ToolSpec.Group.FILES,
    )
    val EMAIL_SEARCH = ToolSpec(
        "email_search", "Busca no Gmail (não marca como lido).",
        listOf(
            Param("query", "string", "Palavra; vazio = recentes.", required = false),
            Param("days", "integer", "Últimos N dias.", required = false),
        ),
        Risk.READ, needsNetwork = true, group = ToolSpec.Group.EMAIL,
    )
    val EMAIL_READ = ToolSpec(
        "email_read", "Lê um email (não marca como lido).",
        listOf(Param("email_id", "integer", "ID.")), Risk.READ, needsNetwork = true, group = ToolSpec.Group.EMAIL,
    )
    val EMAIL_DRAFT = ToolSpec(
        "email_draft", "Rascunho de email (o usuário confirma o envio).",
        listOf(
            Param("to", "string", "Destinatários, separados por vírgula."),
            Param("subject", "string", "Assunto."),
            Param("body", "string", "Corpo."),
            Param("reply_to_email_id", "integer", "ID do email respondido.", required = false),
        ),
        Risk.CONFIRM, needsNetwork = true, group = ToolSpec.Group.EMAIL,
    )
    val WHATSAPP_RECENT = ToolSpec(
        "whatsapp_recent", "Lê mensagens recebidas no WhatsApp.",
        listOf(
            Param("chat", "string", "Contato ou grupo; vazio = todas as recentes.", required = false),
            Param("limit", "integer", "Quantidade.", required = false),
        ),
        Risk.READ, group = ToolSpec.Group.WHATSAPP,
    )
    val WHATSAPP_PREPARE = ToolSpec(
        "whatsapp_prepare", "Mensagem pronta para o usuário enviar no WhatsApp.",
        listOf(
            Param("text", "string", "Texto."),
            Param("chat", "string", "Contato ou grupo.", required = false),
            Param("phone", "string", "Telefone com DDI, se o usuário deu.", required = false),
        ),
        Risk.OPEN, group = ToolSpec.Group.WHATSAPP,
    )
    val CREATE_EVENT = ToolSpec(
        "create_event", "Evento na agenda (abre preenchido; o usuário salva).",
        listOf(
            Param("title", "string", "Título."),
            Param("start", "string", "Início AAAA-MM-DDTHH:MM."),
            Param("end", "string", "Fim AAAA-MM-DDTHH:MM.", required = false),
            Param("location", "string", "Local.", required = false),
            Param("description", "string", "Descrição.", required = false),
            Param("all_day", "boolean", "Dia inteiro.", required = false),
        ),
        Risk.OPEN, group = ToolSpec.Group.ACTIONS,
    )
    val SET_ALARM = ToolSpec(
        "set_alarm", "Alarme no app Relógio.",
        listOf(
            Param("hour", "integer", "Hora 0-23."),
            Param("minute", "integer", "Minuto."),
            Param("label", "string", "Rótulo.", required = false),
            Param("days", "array", "Repetir: seg, ter, qua, qui, sex, sab, dom.", required = false),
        ),
        Risk.OPEN, group = ToolSpec.Group.ACTIONS,
    )
    val SET_REMINDER = ToolSpec(
        "set_reminder", "Lembrete (notificação na hora).",
        listOf(Param("text", "string", "Do que lembrar."), Param("at", "string", "Quando, AAAA-MM-DDTHH:MM.")),
        Risk.OPEN, group = ToolSpec.Group.ACTIONS,
    )
    val OPEN_APP = ToolSpec(
        "open_app", "Abre um app instalado.",
        listOf(Param("name", "string", "Nome do app.")), Risk.READ, group = ToolSpec.Group.ACTIONS,
    )
    val DEVICE = ToolSpec(
        "device", "Lanterna, timer, alarme, música (tocar por nome), volume, silencioso, câmera, Wi-Fi, Bluetooth, brilho.",
        listOf(Param("command", "string", "Ex.: \"toca Coldplay no Spotify\".")),
        Risk.DEVICE, group = ToolSpec.Group.ACTIONS,
    )

    val REMEMBER = ToolSpec(
        "remember", "Guarda um fato durável sobre o usuário (nome, família, gostos) ou o que ele pedir para lembrar.",
        listOf(Param("fact", "string", "Frase curta. Nunca senhas.")),
        Risk.CREATE, group = ToolSpec.Group.MEMORY,
    )

    val ALL = listOf(
        SEARCH_LOCAL, WEB_SEARCH, READ_WEBPAGE, LIST_FILES, READ_FILE, CREATE_FILE, EDIT_FILE, DELETE_FILE, CREATE_NOTE,
        EMAIL_SEARCH, EMAIL_READ, EMAIL_DRAFT, WHATSAPP_RECENT, WHATSAPP_PREPARE, CREATE_EVENT, SET_ALARM, SET_REMINDER, OPEN_APP, DEVICE,
        REMEMBER,
    )

    fun byName(name: String): ToolSpec? = ALL.firstOrNull { it.name == name }

    /** Ferramentas disponíveis conforme o que o usuário ligou. */
    fun available(webEnabled: Boolean, emailConfigured: Boolean, whatsappEnabled: Boolean, memoryEnabled: Boolean = true): List<ToolSpec> = ALL.filter {
        when (it.group) {
            ToolSpec.Group.WEB -> webEnabled
            ToolSpec.Group.EMAIL -> emailConfigured
            ToolSpec.Group.WHATSAPP -> whatsappEnabled
            ToolSpec.Group.MEMORY -> memoryEnabled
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
