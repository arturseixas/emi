package app.emi.core.db

import app.emi.core.memory.MemoryFact
import app.emi.core.memory.MemoryText
import app.emi.websearch.EgressListener
import app.emi.websearch.ExtractedPage
import app.emi.websearch.SearchCache
import app.emi.websearch.SearchResult
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private val json = Json { ignoreUnknownKeys = true }

/** Preferências simples guardadas no banco (nada sensível: senhas ficam no [SecretStore] do app). */
class KvStore(private val db: Db) {
    fun get(key: String): String? = db.read { c -> c.queryOne("SELECT v FROM kv WHERE k=?", key) { it.getText(0) } }
    fun put(key: String, value: String) = db.write { c ->
        c.exec("INSERT INTO kv(k,v) VALUES(?,?) ON CONFLICT(k) DO UPDATE SET v=excluded.v", key, value)
    }
    fun remove(key: String) = db.write { c -> c.exec("DELETE FROM kv WHERE k=?", key) }
    fun getBool(key: String, def: Boolean = false) = get(key)?.toBooleanStrictOrNull() ?: def
    fun putBool(key: String, v: Boolean) = put(key, v.toString())
    fun getLong(key: String, def: Long = 0) = get(key)?.toLongOrNull() ?: def
}

/** Memória do assistente: frases curtas que o usuário pediu para lembrar. Ficam só no aparelho. */
class MemoryRepo(private val db: Db, private val clock: () -> Long = System::currentTimeMillis) {
    sealed interface Added {
        data class New(val fact: MemoryFact) : Added
        data class Already(val fact: MemoryFact) : Added
        data class Rejected(val reason: String) : Added
    }

    fun list(): List<MemoryFact> = db.read { c ->
        c.queryList("SELECT id, text, created_at FROM memories ORDER BY id") { MemoryFact(it.getLong(0), it.getText(1), it.getLong(2)) }
    }

    fun texts(): List<String> = list().map { it.text }

    fun count(): Int = db.read { c -> c.longValue("SELECT COUNT(*) FROM memories").toInt() }

    /** Guarda (ou diz que já sabia). [source]: "user" (pedido direto), "model" ou "manual" (tela da memória). */
    fun add(raw: String, source: String = "user"): Added {
        val text = when (val c = MemoryText.clean(raw)) {
            is MemoryText.Clean.Ok -> c.text
            is MemoryText.Clean.Rejected -> return Added.Rejected(c.reason)
        }
        val key = MemoryText.key(text)
        return db.write { c ->
            val existing = c.queryList("SELECT id, text, created_at FROM memories WHERE key=?", key) { MemoryFact(it.getLong(0), it.getText(1), it.getLong(2)) }.firstOrNull()
            if (existing != null) return@write Added.Already(existing)
            if (c.longValue("SELECT COUNT(*) FROM memories") >= MemoryText.MAX_FACTS) {
                return@write Added.Rejected("A memória está cheia (${MemoryText.MAX_FACTS} itens). Apague algo em Sistema › Memória.")
            }
            val now = clock()
            c.exec("INSERT INTO memories(text, key, source, created_at) VALUES(?,?,?,?)", text, key, source, now)
            Added.New(MemoryFact(c.lastInsertId(), text, now))
        }
    }

    fun delete(id: Long) = db.write { c -> c.exec("DELETE FROM memories WHERE id=?", id) }

    fun clear() = db.write { c -> c.exec("DELETE FROM memories") }

    /** Itens que o pedido de esquecer ("a dieta") descreve. */
    fun find(about: String): List<MemoryFact> = list().filter { MemoryText.matches(it.text, about) }
}

data class EgressEntry(
    val id: Long, val ts: Long, val host: String, val method: String, val purpose: String,
    val bytesOut: Long, val bytesIn: Long, val status: Int, val detail: String,
)

/** Registro de tudo que saiu do aparelho. */
class EgressLog(private val db: Db, private val clock: () -> Long = System::currentTimeMillis) : EgressListener {
    override fun onEgress(host: String, method: String, purpose: String, bytesOut: Long, bytesIn: Long, status: Int, detail: String) {
        db.write { c ->
            c.exec(
                "INSERT INTO egress_log(ts, host, method, purpose, bytes_out, bytes_in, status, detail) VALUES(?,?,?,?,?,?,?,?)",
                clock(), host, method, purpose, bytesOut, bytesIn, status, detail.take(500),
            )
        }
    }

    fun recent(limit: Int = 300): List<EgressEntry> = db.read { c ->
        c.queryList("SELECT id, ts, host, method, purpose, bytes_out, bytes_in, status, detail FROM egress_log ORDER BY id DESC LIMIT ?", limit) {
            EgressEntry(it.getLong(0), it.getLong(1), it.getText(2), it.getText(3), it.getText(4), it.getLong(5), it.getLong(6), it.getLong(7).toInt(), it.getText(8))
        }
    }

    fun clear() = db.write { c -> c.exec("DELETE FROM egress_log") }
}

@Serializable
private data class CachedResult(val position: Int, val title: String, val url: String, val snippet: String, val displayUrl: String)

@Serializable
private data class CachedPage(val url: String, val title: String, val text: String, val truncated: Boolean)

/** Cache persistente de buscas e páginas (TTL padrão de 6 h para buscas e 24 h para páginas). */
class WebCacheRepo(
    private val db: Db,
    private val resultsTtl: Long = 6 * 3600_000L,
    private val pageTtl: Long = 24 * 3600_000L,
    private val clock: () -> Long = System::currentTimeMillis,
) : SearchCache {
    override fun getResults(key: String): List<SearchResult>? = get("r:$key", resultsTtl)?.let { s ->
        json.decodeFromString(ListSerializer(CachedResult.serializer()), s).map { SearchResult(it.position, it.title, it.url, it.snippet, it.displayUrl) }
    }

    override fun putResults(key: String, results: List<SearchResult>) = put(
        "r:$key", "results",
        json.encodeToString(ListSerializer(CachedResult.serializer()), results.map { CachedResult(it.position, it.title, it.url, it.snippet, it.displayUrl) }),
    )

    override fun getPage(url: String): ExtractedPage? = get("p:$url", pageTtl)?.let {
        val p = json.decodeFromString(CachedPage.serializer(), it); ExtractedPage(p.url, p.title, p.text, p.truncated)
    }

    override fun putPage(url: String, page: ExtractedPage) =
        put("p:$url", "page", json.encodeToString(CachedPage.serializer(), CachedPage(page.url, page.title, page.text, page.truncated)))

    fun clear() = db.write { c -> c.exec("DELETE FROM web_cache") }

    private fun get(k: String, ttl: Long): String? = db.read { c ->
        c.queryOne("SELECT v, ts FROM web_cache WHERE k=?", k) { it.getText(0) to it.getLong(1) }
    }?.takeIf { clock() - it.second < ttl }?.first

    private fun put(k: String, kind: String, v: String) = db.write { c ->
        c.exec("INSERT INTO web_cache(k, kind, v, ts) VALUES(?,?,?,?) ON CONFLICT(k) DO UPDATE SET v=excluded.v, ts=excluded.ts", k, kind, v, clock())
    }
}

data class Note(val id: Long, val title: String, val body: String, val createdAt: Long, val updatedAt: Long) {
    val uri: String get() = "emi://note/$id"
}

class NotesRepo(private val db: Db, private val clock: () -> Long = System::currentTimeMillis) {
    fun all(): List<Note> = db.read { c ->
        c.queryList("SELECT id, title, body, created_at, updated_at FROM notes ORDER BY updated_at DESC") { Note(it.getLong(0), it.getText(1), it.getText(2), it.getLong(3), it.getLong(4)) }
    }

    fun get(id: Long): Note? = db.read { c ->
        c.queryOne("SELECT id, title, body, created_at, updated_at FROM notes WHERE id=?", id) { Note(it.getLong(0), it.getText(1), it.getText(2), it.getLong(3), it.getLong(4)) }
    }

    fun create(title: String, body: String): Note {
        val now = clock()
        val id = db.write { c ->
            c.exec("INSERT INTO notes(title, body, created_at, updated_at) VALUES(?,?,?,?)", title, body, now, now)
            c.lastInsertId()
        }
        return Note(id, title, body, now, now)
    }

    fun update(id: Long, title: String, body: String): Note? {
        db.write { c -> c.exec("UPDATE notes SET title=?, body=?, updated_at=? WHERE id=?", title, body, clock(), id) }
        return get(id)
    }

    fun delete(id: Long) = db.write { c -> c.exec("DELETE FROM notes WHERE id=?", id) }
}

data class ChatRow(val id: Long, val conv: Long, val role: String, val text: String, val extra: String, val ts: Long)

class ChatRepo(private val db: Db, private val clock: () -> Long = System::currentTimeMillis) {
    fun add(conv: Long, role: String, text: String, extra: String = "{}"): Long = db.write { c ->
        c.exec("INSERT INTO chat_messages(conv, role, text, extra, ts) VALUES(?,?,?,?,?)", conv, role, text, extra, clock())
        c.lastInsertId()
    }

    fun update(id: Long, text: String, extra: String) = db.write { c -> c.exec("UPDATE chat_messages SET text=?, extra=? WHERE id=?", text, extra, id) }

    fun messages(conv: Long): List<ChatRow> = db.read { c ->
        c.queryList("SELECT id, conv, role, text, extra, ts FROM chat_messages WHERE conv=? ORDER BY id", conv) {
            ChatRow(it.getLong(0), it.getLong(1), it.getText(2), it.getText(3), it.getText(4), it.getLong(5))
        }
    }

    fun clear(conv: Long) = db.write { c -> c.exec("DELETE FROM chat_messages WHERE conv=?", conv) }
}

data class Folder(val id: Long, val uri: String, val label: String, val kind: String, val addedAt: Long)

/** Pastas escolhidas pelo usuário (Storage Access Framework). */
class FoldersRepo(private val db: Db, private val clock: () -> Long = System::currentTimeMillis) {
    fun all(): List<Folder> = db.read { c ->
        c.queryList("SELECT id, uri, label, kind, added_at FROM folders ORDER BY added_at") { Folder(it.getLong(0), it.getText(1), it.getText(2), it.getText(3), it.getLong(4)) }
    }

    fun add(uri: String, label: String, kind: String) = db.write { c ->
        c.exec("INSERT INTO folders(uri, label, kind, added_at) VALUES(?,?,?,?) ON CONFLICT(uri) DO UPDATE SET label=excluded.label, kind=excluded.kind", uri, label, kind, clock())
    }

    fun remove(uri: String) = db.write { c -> c.exec("DELETE FROM folders WHERE uri=?", uri) }
}

data class Reminder(val id: Long, val text: String, val at: Long, val createdAt: Long, val state: String)

class ReminderRepo(private val db: Db, private val clock: () -> Long = System::currentTimeMillis) {
    fun add(text: String, at: Long): Long = db.write { c ->
        c.exec("INSERT INTO reminders(text, at, created_at) VALUES(?,?,?)", text, at, clock())
        c.lastInsertId()
    }

    fun get(id: Long): Reminder? = db.read { c ->
        c.queryOne("SELECT id, text, at, created_at, state FROM reminders WHERE id=?", id) { Reminder(it.getLong(0), it.getText(1), it.getLong(2), it.getLong(3), it.getText(4)) }
    }

    fun upcoming(): List<Reminder> = db.read { c ->
        c.queryList("SELECT id, text, at, created_at, state FROM reminders WHERE state='scheduled' ORDER BY at") { Reminder(it.getLong(0), it.getText(1), it.getLong(2), it.getLong(3), it.getText(4)) }
    }

    fun all(): List<Reminder> = db.read { c ->
        c.queryList("SELECT id, text, at, created_at, state FROM reminders ORDER BY at DESC LIMIT 100") { Reminder(it.getLong(0), it.getText(1), it.getLong(2), it.getLong(3), it.getText(4)) }
    }

    fun setState(id: Long, state: String) = db.write { c -> c.exec("UPDATE reminders SET state=? WHERE id=?", state, id) }
}
