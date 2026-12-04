package app.emi.core.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.Closeable
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Banco local (SQLite empacotado no app + sqlite-vec).
 *
 * Duas conexões em modo WAL: uma de escrita e uma de leitura, cada uma com seu lock, para
 * a indexação não travar a busca. [vectorsEnabled] indica se a extensão sqlite-vec carregou;
 * se não carregar, o índice vetorial cai para varredura em Kotlin ([VectorIndex]).
 */
class Db(driver: SQLiteDriver, path: String, val vectorsEnabled: Boolean, val embeddingDim: Int = DEFAULT_DIM) : Closeable {

    private val writer: SQLiteConnection = driver.open(path)
    private val reader: SQLiteConnection
    private val wLock = ReentrantLock()
    private val rLock = ReentrantLock()
    private val _version = MutableStateFlow(0L)

    /** Incrementa a cada escrita: telas observam para recarregar. */
    val version: StateFlow<Long> = _version

    init {
        writer.execSQL("PRAGMA journal_mode=WAL")
        writer.execSQL("PRAGMA foreign_keys=ON")
        writer.execSQL("PRAGMA busy_timeout=5000")
        Schema.migrate(writer, vectorsEnabled, embeddingDim)
        reader = driver.open(path)
        reader.execSQL("PRAGMA foreign_keys=ON")
        reader.execSQL("PRAGMA busy_timeout=5000")
    }

    fun <T> read(block: (SQLiteConnection) -> T): T = rLock.withLock { block(reader) }

    fun <T> write(block: (SQLiteConnection) -> T): T = wLock.withLock {
        try {
            block(writer)
        } finally {
            _version.value = _version.value + 1
        }
    }

    fun <T> transaction(block: (SQLiteConnection) -> T): T = write { c ->
        c.execSQL("BEGIN IMMEDIATE")
        try {
            val r = block(c)
            c.execSQL("COMMIT")
            r
        } catch (t: Throwable) {
            runCatching { c.execSQL("ROLLBACK") }
            throw t
        }
    }

    override fun close() {
        wLock.withLock { writer.close() }
        rLock.withLock { reader.close() }
    }

    companion object {
        const val DEFAULT_DIM = 768
    }
}

// ---------- utilitários de SQL ----------

fun SQLiteStatement.bindAll(args: Array<out Any?>) {
    args.forEachIndexed { i, a ->
        val idx = i + 1
        when (a) {
            null -> bindNull(idx)
            is String -> bindText(idx, a)
            is Int -> bindLong(idx, a.toLong())
            is Long -> bindLong(idx, a)
            is Boolean -> bindLong(idx, if (a) 1 else 0)
            is Double -> bindDouble(idx, a)
            is Float -> bindDouble(idx, a.toDouble())
            is ByteArray -> bindBlob(idx, a)
            is FloatArray -> bindBlob(idx, a.toBlob())
            else -> bindText(idx, a.toString())
        }
    }
}

fun SQLiteConnection.exec(sql: String, vararg args: Any?) {
    prepare(sql).use { st ->
        st.bindAll(args)
        while (st.step()) { /* consome */ }
    }
}

fun <T> SQLiteConnection.queryList(sql: String, vararg args: Any?, map: (SQLiteStatement) -> T): List<T> =
    prepare(sql).use { st ->
        st.bindAll(args)
        val out = ArrayList<T>()
        while (st.step()) out += map(st)
        out
    }

fun <T> SQLiteConnection.queryOne(sql: String, vararg args: Any?, map: (SQLiteStatement) -> T): T? =
    prepare(sql).use { st ->
        st.bindAll(args)
        if (st.step()) map(st) else null
    }

fun SQLiteConnection.longValue(sql: String, vararg args: Any?): Long =
    queryOne(sql, *args) { it.getLong(0) } ?: 0L

fun SQLiteConnection.lastInsertId(): Long = longValue("SELECT last_insert_rowid()")

fun SQLiteStatement.textOrNull(i: Int): String? = if (isNull(i)) null else getText(i)
fun SQLiteStatement.longOrNull(i: Int): Long? = if (isNull(i)) null else getLong(i)

/** float32 little-endian (formato aceito pelo sqlite-vec). */
fun FloatArray.toBlob(): ByteArray {
    val bb = java.nio.ByteBuffer.allocate(size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    for (f in this) bb.putFloat(f)
    return bb.array()
}

fun ByteArray.toFloatArray(): FloatArray {
    val bb = java.nio.ByteBuffer.wrap(this).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    return FloatArray(size / 4) { bb.getFloat() }
}
