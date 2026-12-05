package app.emi.core.whatsapp

import app.emi.core.db.Db
import app.emi.core.db.exec
import app.emi.core.db.queryList
import app.emi.core.db.queryOne
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.ZoneId

data class WaMessage(val chat: String, val sender: String, val text: String, val ts: Long, val origin: String) {
    val dedupeKey: String get() = sha1("$chat|$sender|${ts / 60_000}|${text.trim()}")
}

data class WaChatSummary(val chat: String, val lastText: String, val lastSender: String, val lastTs: Long, val count: Int)

/**
 * Parser da conversa exportada pelo WhatsApp ("Exportar conversa"). Suporta os formatos
 * de Android e iOS, com data dd/mm ou mm/dd (detectada pelos dados), 12h/24h e linhas
 * de continuação. Mensagens de sistema (sem remetente) e mídia omitida são ignoradas.
 */
object WhatsAppExportParser {

    private val android = Regex("^(\\d{1,2})/(\\d{1,2})/(\\d{2,4}),? (\\d{1,2}):(\\d{2})(?::(\\d{2}))?\\s?([AaPp]\\.?\\s?[Mm]\\.?)? - (.*)$")
    private val ios = Regex("^\\[(\\d{1,2})/(\\d{1,2})/(\\d{2,4}),? (\\d{1,2}):(\\d{2})(?::(\\d{2}))?\\s?([AaPp]\\.?\\s?[Mm]\\.?)?] (.*)$")
    private val mediaMarkers = listOf("<mídia oculta>", "<media omitted>", "<arquivo de mídia oculto>", "arquivo anexado", "file attached",
        "imagem ocultada", "image omitted", "áudio ocultado", "audio omitted", "vídeo omitido", "video omitted", "figurinha omitida", "sticker omitted")

    private data class Raw(val a: Int, val b: Int, val y: Int, val h: Int, val m: Int, val s: Int, val ampm: String?, val rest: String)

    fun chatNameFromFileName(fileName: String): String {
        val base = fileName.substringAfterLast('/').substringBeforeLast('.')
        val patterns = listOf("Conversa do WhatsApp com ", "WhatsApp Chat with ", "WhatsApp Chat - ", "Chat de WhatsApp con ")
        for (p in patterns) if (base.startsWith(p, ignoreCase = true)) return base.substring(p.length).trim()
        return if (base == "_chat") "Conversa importada" else base.trim()
    }

    fun parse(text: String, chatName: String, zone: ZoneId = ZoneId.systemDefault()): List<WaMessage> {
        val raws = mutableListOf<Pair<Raw, StringBuilder>>()
        for (line0 in text.replace("\r\n", "\n").split('\n')) {
            val line = line0.replace("‎", "").replace(" ", " ").replace(" ", " ")
            val m = android.matchEntire(line) ?: ios.matchEntire(line)
            if (m != null) {
                val g = m.groupValues
                raws += Raw(g[1].toInt(), g[2].toInt(), g[3].toInt(), g[4].toInt(), g[5].toInt(), g[6].toIntOrNull() ?: 0, g[7].ifBlank { null }, g[8]) to StringBuilder()
            } else if (raws.isNotEmpty()) {
                raws.last().second.append('\n').append(line)
            }
        }
        if (raws.isEmpty()) return emptyList()
        val dayFirst = when {
            raws.any { it.first.a > 12 } -> true
            raws.any { it.first.b > 12 } -> false
            else -> true
        }
        val out = mutableListOf<WaMessage>()
        for ((r, cont) in raws) {
            val sep = r.rest.indexOf(": ")
            if (sep <= 0) continue // mensagem de sistema
            val sender = r.rest.substring(0, sep).trim()
            val body = (r.rest.substring(sep + 2) + cont.toString()).trim()
            if (body.isEmpty() || mediaMarkers.any { body.lowercase().contains(it) } && body.length < 80) continue
            val (day, month) = if (dayFirst) r.a to r.b else r.b to r.a
            val year = if (r.y < 100) 2000 + r.y else r.y
            var hour = r.h
            r.ampm?.lowercase()?.let { ap ->
                val pm = ap.startsWith("p")
                if (pm && hour < 12) hour += 12
                if (!pm && hour == 12) hour = 0
            }
            val ts = runCatching { LocalDateTime.of(year, month, day, hour, r.m, r.s).atZone(zone).toInstant().toEpochMilli() }.getOrNull() ?: continue
            out += WaMessage(chatName, sender, body, ts, "import")
        }
        return out
    }
}

/** Uma notificação do WhatsApp já reduzida a dados simples (o app extrai do StatusBarNotification). */
data class WaNotification(
    val packageName: String,
    val title: String?,
    val text: String?,
    val conversationTitle: String?,
    val isGroup: Boolean,
    val messages: List<Triple<String?, String, Long>>,
    val postTime: Long,
    val isGroupSummary: Boolean,
)

object WhatsAppNotificationParser {
    val PACKAGES = setOf("com.whatsapp", "com.whatsapp.w4b")
    private val summaryText = Regex("^\\d+ (novas? mensage(m|ns)|new messages?|mensagens de \\d+ conversas|messages from \\d+ chats)", RegexOption.IGNORE_CASE)

    fun parse(n: WaNotification): List<WaMessage> {
        if (n.packageName !in PACKAGES || n.isGroupSummary) return emptyList()
        val chat = (n.conversationTitle ?: n.title)?.let { cleanGroupTitle(it) }?.takeIf { it.isNotBlank() } ?: return emptyList()
        if (chat.equals("WhatsApp", ignoreCase = true)) return emptyList()
        if (n.messages.isNotEmpty()) {
            return n.messages.mapNotNull { (sender, text, ts) ->
                val t = text.trim()
                if (t.isEmpty() || summaryText.containsMatchIn(t)) null
                else WaMessage(chat, sender?.takeIf { it.isNotBlank() } ?: chat, t, if (ts > 0) ts else n.postTime, "notification")
            }
        }
        val text = n.text?.trim().orEmpty()
        if (text.isEmpty() || summaryText.containsMatchIn(text)) return emptyList()
        // Em grupos sem MessagingStyle o texto vem como "Remetente: mensagem".
        return if (n.isGroup && text.contains(": ")) {
            listOf(WaMessage(chat, text.substringBefore(": ").trim(), text.substringAfter(": ").trim(), n.postTime, "notification"))
        } else listOf(WaMessage(chat, n.title?.trim() ?: chat, text, n.postTime, "notification"))
    }

    /** "Família (3 mensagens)" → "Família". */
    private fun cleanGroupTitle(t: String) = t.replace(Regex("\\s*\\(\\d+ (mensage(m|ns)|messages?)\\)$"), "").trim()
}

class WhatsAppRepo(private val db: Db) {
    /** Insere ignorando duplicadas. Retorna quantas eram novas. */
    fun insert(messages: List<WaMessage>): Int = db.transaction { c ->
        var n = 0
        for (m in messages) {
            val before = c.queryList("SELECT 1 FROM wa_messages WHERE dedupe=?", m.dedupeKey) { 1 }.isNotEmpty()
            if (before) continue
            c.exec("INSERT INTO wa_messages(chat, sender, text, ts, origin, dedupe) VALUES(?,?,?,?,?,?)", m.chat, m.sender, m.text, m.ts, m.origin, m.dedupeKey)
            n++
        }
        n
    }

    fun chats(): List<WaChatSummary> = db.read { c ->
        c.queryList(
            """SELECT w.chat, w.text, w.sender, w.ts, x.cnt FROM wa_messages w
               JOIN (SELECT chat, MAX(ts) AS mts, COUNT(*) AS cnt FROM wa_messages GROUP BY chat) x ON x.chat=w.chat AND x.mts=w.ts
               GROUP BY w.chat ORDER BY w.ts DESC""",
        ) { WaChatSummary(it.getText(0), it.getText(1), it.getText(2), it.getLong(3), it.getLong(4).toInt()) }
    }

    fun messages(chat: String, limit: Int = 50): List<WaMessage> = db.read { c ->
        c.queryList("SELECT chat, sender, text, ts, origin FROM wa_messages WHERE chat=? ORDER BY ts DESC LIMIT ?", chat, limit) {
            WaMessage(it.getText(0), it.getText(1), it.getText(2), it.getLong(3), it.getText(4))
        }.reversed()
    }

    fun recent(limit: Int = 30): List<WaMessage> = db.read { c ->
        c.queryList("SELECT chat, sender, text, ts, origin FROM wa_messages ORDER BY ts DESC LIMIT ?", limit) {
            WaMessage(it.getText(0), it.getText(1), it.getText(2), it.getLong(3), it.getText(4))
        }
    }

    /**
     * Mensagens filtradas por conversa (opcional), período [from, until) e termos (por radical,
     * sem acento; todos precisam aparecer). Mais recentes primeiro.
     */
    fun query(chat: String?, from: Long?, until: Long?, terms: List<String>, limit: Int): List<WaMessage> {
        val rows = db.read { c ->
            val args = mutableListOf<Any>()
            val where = buildList {
                if (chat != null) { add("chat=?"); args += chat }
                if (from != null) { add("ts>=?"); args += from }
                if (until != null) { add("ts<?"); args += until }
            }
            val sql = "SELECT chat, sender, text, ts, origin FROM wa_messages" + (if (where.isEmpty()) "" else " WHERE " + where.joinToString(" AND ")) +
                " ORDER BY ts DESC LIMIT ?"
            args += if (terms.isEmpty()) limit else 5000
            c.queryList(sql, *args.toTypedArray()) { WaMessage(it.getText(0), it.getText(1), it.getText(2), it.getLong(3), it.getText(4)) }
        }
        if (terms.isEmpty()) return rows
        val keys = terms.map { fold(it) }
        return rows.filter { m -> val t = fold(m.text + " " + m.sender); keys.all { t.contains(it) } }.take(limit)
    }

    fun count(): Int = db.read { c -> c.queryOne("SELECT COUNT(*) FROM wa_messages") { it.getLong(0).toInt() } ?: 0 }

    /** Encontra a conversa pelo nome aproximado (sem acento, contém). */
    fun findChat(name: String): String? {
        val key = fold(name)
        val chats = chats().map { it.chat }
        return chats.firstOrNull { fold(it) == key } ?: chats.firstOrNull { fold(it).contains(key) } ?: chats.firstOrNull { key.contains(fold(it)) }
    }

    fun deleteChat(chat: String) = db.write { c -> c.exec("DELETE FROM wa_messages WHERE chat=?", chat) }

    private fun fold(s: String) = java.text.Normalizer.normalize(s.lowercase().trim(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
}

internal fun sha1(s: String): String =
    MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
