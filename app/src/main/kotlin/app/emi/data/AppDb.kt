package app.emi.data

import android.content.Context
import android.util.Log
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.emi.core.db.Db
import java.io.File

/**
 * Abre o banco do Emi. Tenta carregar o sqlite-vec (compilado no app como libsqlite_vec.so);
 * se falhar, o índice vetorial funciona por varredura em Kotlin, sem perder dados.
 */
object AppDb {
    private const val TAG = "EmiDb"

    fun open(context: Context): Db {
        val path = File(context.filesDir, "emi.db").absolutePath
        val vecLib = File(context.applicationInfo.nativeLibraryDir, "libsqlite_vec.so")
        if (vecLib.exists()) {
            try {
                val driver = BundledSQLiteDriver().apply { addExtension(vecLib.absolutePath, "sqlite3_vec_init") }
                return Db(driver, path, vectorsEnabled = true)
            } catch (t: Throwable) {
                Log.w(TAG, "sqlite-vec indisponível, usando varredura: ${t.message}")
            }
        } else {
            Log.w(TAG, "libsqlite_vec.so não encontrada em ${vecLib.parent}")
        }
        return Db(BundledSQLiteDriver(), path, vectorsEnabled = false)
    }
}
