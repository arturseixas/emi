package app.emi.core

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.emi.core.db.Db
import app.emi.core.index.EmbedInput
import app.emi.core.index.EmbedTask
import app.emi.core.index.Embedder
import java.io.File
import kotlin.math.sqrt

/**
 * Embedder determinístico para testes de pipeline (hashing de palavras em 768 dimensões).
 * Não substitui o EmbeddingGemma: serve só para testar banco, sqlite-vec e fusão de rankings.
 */
class HashingTestEmbedder(override val dimension: Int = 768) : Embedder {
    override val supportsImages = true

    override suspend fun embedTexts(inputs: List<EmbedInput>, task: EmbedTask): List<FloatArray> = inputs.map { vec(it.text) }

    /** "Imagem" de teste: os bytes são um texto UTF-8 que descreve a cena. */
    override suspend fun embedImage(encodedImage: ByteArray): FloatArray = vec(String(encodedImage))

    fun vec(text: String): FloatArray {
        val v = FloatArray(dimension)
        Regex("[\\p{L}\\p{N}]+").findAll(text.lowercase()).forEach { m ->
            val h = m.value.hashCode()
            v[Math.floorMod(h, dimension)] += 1f
            v[Math.floorMod(h * 31 + 7, dimension)] += 0.5f
        }
        val n = sqrt(v.sumOf { (it * it).toDouble() }).toFloat()
        if (n > 0) for (i in v.indices) v[i] /= n
        return v
    }
}

object TestDb {
    val vecPath: String = System.getProperty("emi.sqliteVec") ?: error("propriedade emi.sqliteVec ausente")

    fun open(vectors: Boolean = true, dim: Int = 768): Pair<Db, File> {
        val dir = createTempDir()
        val file = File(dir, "emi.db")
        val driver = BundledSQLiteDriver()
        if (vectors) driver.addExtension(vecPath, "sqlite3_vec_init")
        return Db(driver, file.absolutePath, vectorsEnabled = vectors, embeddingDim = dim) to dir
    }

    private fun createTempDir(): File = kotlin.io.path.createTempDirectory("emi-test").toFile()
}
