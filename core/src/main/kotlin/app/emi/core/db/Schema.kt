package app.emi.core.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

internal object Schema {
    const val VERSION = 1

    fun migrate(c: SQLiteConnection, vectors: Boolean, dim: Int) {
        val current = c.longValue("PRAGMA user_version").toInt()
        if (current < 1) {
            c.execSQL("BEGIN")
            try {
                v1().forEach { c.execSQL(it) }
                c.execSQL("PRAGMA user_version = $VERSION")
                c.execSQL("COMMIT")
            } catch (t: Throwable) {
                c.execSQL("ROLLBACK")
                throw t
            }
        }
        ensureVectorTables(c, vectors, dim)
    }

    /** As tabelas vec0 só existem se a extensão carregou. A dimensão fica registrada no kv. */
    fun ensureVectorTables(c: SQLiteConnection, vectors: Boolean, dim: Int) {
        if (!vectors) return
        val stored = c.queryOne("SELECT v FROM kv WHERE k='vec_dim'") { it.getText(0) }?.toIntOrNull()
        if (stored != null && stored != dim) {
            // Modelo de embedding mudou de dimensão: recria e marca tudo para re-embutir.
            c.execSQL("DROP TABLE IF EXISTS vec_chunks")
            c.execSQL("DROP TABLE IF EXISTS vec_images")
            c.execSQL("UPDATE chunks SET embedded=0")
            c.execSQL("UPDATE items SET has_image_vec=0")
        }
        c.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS vec_chunks USING vec0(embedding float[$dim] distance_metric=cosine, source text)")
        c.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS vec_images USING vec0(embedding float[$dim] distance_metric=cosine, source text)")
        c.exec("INSERT INTO kv(k,v) VALUES('vec_dim',?) ON CONFLICT(k) DO UPDATE SET v=excluded.v", dim.toString())
    }

    private fun v1() = listOf(
        """CREATE TABLE kv(k TEXT PRIMARY KEY, v TEXT NOT NULL)""",
        """CREATE TABLE items(
            id INTEGER PRIMARY KEY,
            source TEXT NOT NULL,
            uri TEXT NOT NULL UNIQUE,
            title TEXT NOT NULL DEFAULT '',
            mime TEXT,
            size_bytes INTEGER NOT NULL DEFAULT 0,
            created_at INTEGER NOT NULL DEFAULT 0,
            modified_at INTEGER NOT NULL DEFAULT 0,
            indexed_at INTEGER NOT NULL DEFAULT 0,
            status TEXT NOT NULL DEFAULT 'pending',
            error TEXT,
            meta TEXT NOT NULL DEFAULT '{}',
            has_image_vec INTEGER NOT NULL DEFAULT 0,
            image_vec_blob BLOB
        )""",
        """CREATE INDEX items_source_status ON items(source, status)""",
        """CREATE INDEX items_created ON items(created_at)""",
        """CREATE TABLE chunks(
            id INTEGER PRIMARY KEY,
            item_id INTEGER NOT NULL REFERENCES items(id) ON DELETE CASCADE,
            ord INTEGER NOT NULL,
            kind TEXT NOT NULL,
            text TEXT NOT NULL,
            page INTEGER,
            start_ms INTEGER,
            end_ms INTEGER,
            embedded INTEGER NOT NULL DEFAULT 0,
            vec_blob BLOB
        )""",
        """CREATE INDEX chunks_item ON chunks(item_id)""",
        """CREATE INDEX chunks_embedded ON chunks(embedded)""",
        """CREATE VIRTUAL TABLE chunks_fts USING fts5(text, title, tokenize='unicode61 remove_diacritics 2')""",
        """CREATE TABLE egress_log(
            id INTEGER PRIMARY KEY, ts INTEGER NOT NULL, host TEXT NOT NULL, method TEXT NOT NULL,
            purpose TEXT NOT NULL, bytes_out INTEGER NOT NULL, bytes_in INTEGER NOT NULL,
            status INTEGER NOT NULL, detail TEXT NOT NULL DEFAULT ''
        )""",
        """CREATE TABLE web_cache(k TEXT PRIMARY KEY, kind TEXT NOT NULL, v TEXT NOT NULL, ts INTEGER NOT NULL)""",
        """CREATE TABLE notes(id INTEGER PRIMARY KEY, title TEXT NOT NULL, body TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)""",
        """CREATE TABLE wa_messages(
            id INTEGER PRIMARY KEY, chat TEXT NOT NULL, sender TEXT NOT NULL, text TEXT NOT NULL,
            ts INTEGER NOT NULL, origin TEXT NOT NULL, dedupe TEXT NOT NULL UNIQUE
        )""",
        """CREATE INDEX wa_chat_ts ON wa_messages(chat, ts)""",
        """CREATE TABLE reminders(id INTEGER PRIMARY KEY, text TEXT NOT NULL, at INTEGER NOT NULL, created_at INTEGER NOT NULL, state TEXT NOT NULL DEFAULT 'scheduled')""",
        """CREATE TABLE chat_messages(id INTEGER PRIMARY KEY, conv INTEGER NOT NULL, role TEXT NOT NULL, text TEXT NOT NULL, extra TEXT NOT NULL DEFAULT '{}', ts INTEGER NOT NULL)""",
        """CREATE INDEX chat_conv ON chat_messages(conv, id)""",
        """CREATE TABLE folders(id INTEGER PRIMARY KEY, uri TEXT NOT NULL UNIQUE, label TEXT NOT NULL, kind TEXT NOT NULL, added_at INTEGER NOT NULL)""",
    )
}
