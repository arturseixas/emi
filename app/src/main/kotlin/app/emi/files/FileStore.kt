package app.emi.files

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import app.emi.core.docs.Csv
import app.emi.core.docs.Docx
import app.emi.core.docs.SimpleMarkdown
import app.emi.core.index.Source
import app.emi.index.Indexer
import app.emi.index.PdfExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class FileFormat(val ext: String, val mime: String, val label: String) {
    TXT("txt", "text/plain", "Texto"),
    MD("md", "text/markdown", "Markdown"),
    CSV("csv", "text/csv", "Planilha CSV"),
    DOCX("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "Word (DOCX)"),
    PDF("pdf", "application/pdf", "PDF");

    companion object {
        fun of(ext: String?): FileFormat? = entries.firstOrNull { it.ext.equals(ext?.trim()?.removePrefix("."), ignoreCase = true) }
        fun ofName(name: String) = of(name.substringAfterLast('.', ""))
    }
}

data class EmiFile(val uri: Uri, val name: String, val format: FileFormat, val size: Long, val modified: Long)

/**
 * Arquivos criados pelo Emi ficam em Documentos/Emi (visíveis no app Arquivos). Criar é livre;
 * sobrescrever e apagar só acontecem depois da confirmação na tela (quem chama garante isso).
 */
class FileStore(private val context: Context, private val indexer: () -> Indexer, private val pdf: () -> PdfExtractor) {
    private val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val relPath = "Documents/Emi/"

    sealed interface CreateResult {
        data class Created(val file: EmiFile) : CreateResult
        data class Exists(val existing: EmiFile) : CreateResult
    }

    suspend fun list(): List<EmiFile> = withContext(Dispatchers.IO) {
        val proj = arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DISPLAY_NAME, MediaStore.Files.FileColumns.SIZE, MediaStore.Files.FileColumns.DATE_MODIFIED)
        val out = mutableListOf<EmiFile>()
        context.contentResolver.query(
            collection, proj, "${MediaStore.Files.FileColumns.RELATIVE_PATH}=?", arrayOf(relPath),
            "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC",
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                val fmt = FileFormat.ofName(name) ?: continue
                out += EmiFile(ContentUris.withAppendedId(collection, c.getLong(0)), name, fmt, c.getLong(2), c.getLong(3) * 1000)
            }
        }
        out
    }

    suspend fun find(name: String): EmiFile? = list().firstOrNull { it.name.equals(name, ignoreCase = true) }

    fun fileName(base: String, format: FileFormat): String {
        val clean = base.trim().replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), "_").take(80).ifBlank { "documento" }
        return if (clean.endsWith(".${format.ext}", ignoreCase = true)) clean else "$clean.${format.ext}"
    }

    /** Cria um arquivo novo. Se o nome já existir, devolve Exists (a UI pede confirmação para sobrescrever). */
    suspend fun create(base: String, format: FileFormat, content: String): CreateResult = withContext(Dispatchers.IO) {
        val name = fileName(base, format)
        find(name)?.let { return@withContext CreateResult.Exists(it) }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, format.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(collection, values) ?: error("Não consegui criar $name")
        val bytes = render(format, content, name.substringBeforeLast('.'))
        context.contentResolver.openOutputStream(uri, "w")!!.use { it.write(bytes) }
        context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        val file = EmiFile(uri, name, format, bytes.size.toLong(), System.currentTimeMillis())
        index(file, content)
        CreateResult.Created(file)
    }

    /** Sobrescreve. Só chamar depois que o usuário confirmou na tela. */
    suspend fun overwriteConfirmed(file: EmiFile, content: String): EmiFile = withContext(Dispatchers.IO) {
        val bytes = render(file.format, content, file.name.substringBeforeLast('.'))
        context.contentResolver.openOutputStream(file.uri, "wt")!!.use { it.write(bytes) }
        val updated = file.copy(size = bytes.size.toLong(), modified = System.currentTimeMillis())
        index(updated, content)
        updated
    }

    /** Apaga. Só chamar depois que o usuário confirmou na tela. */
    suspend fun deleteConfirmed(file: EmiFile) = withContext(Dispatchers.IO) {
        context.contentResolver.delete(file.uri, null, null)
        app.emi.EmiApp.graphOf(context).index.deleteByUri(file.uri.toString())
    }

    suspend fun readText(file: EmiFile): String = withContext(Dispatchers.IO) { readText(file.uri, file.format) }

    fun readText(uri: Uri, format: FileFormat): String = when (format) {
        FileFormat.DOCX -> context.contentResolver.openInputStream(uri)!!.use { Docx.readText(it) }
        FileFormat.PDF -> pdf().plainText(uri)
        else -> context.contentResolver.openInputStream(uri)!!.use { String(it.readBytes(), Charsets.UTF_8) }
    }

    private fun render(format: FileFormat, content: String, title: String): ByteArray = when (format) {
        FileFormat.TXT, FileFormat.MD -> content.toByteArray(Charsets.UTF_8)
        FileFormat.CSV -> {
            val rows = Csv.parse(content)
            (if (rows.isEmpty()) content else Csv.write(rows)).toByteArray(Charsets.UTF_8)
        }
        FileFormat.DOCX -> Docx.writeMarkdown(content, title)
        FileFormat.PDF -> PdfWriter.fromMarkdown(content, title)
    }

    private fun index(file: EmiFile, content: String) {
        val text = when (file.format) {
            FileFormat.CSV -> Csv.toReadable(Csv.parse(content))
            FileFormat.MD, FileFormat.DOCX, FileFormat.PDF -> SimpleMarkdown.toPlain(content)
            else -> content
        }
        val source = if (file.format == FileFormat.PDF) Source.PDF else Source.DOCUMENT
        indexer().indexOwnFile(file.uri, file.name, file.format.mime, source, text, file.size)
    }
}
