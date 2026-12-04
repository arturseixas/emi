package app.emi.index

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import app.emi.core.index.Discovered
import app.emi.core.index.Source

/** Varredura leve: só metadados (nome, tamanho, datas). O conteúdo é lido depois, com o carregador ligado. */
object MediaScanner {

    fun images(context: Context): List<Discovered> {
        val out = mutableListOf<Discovered>()
        val proj = arrayOf(
            MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.SIZE, MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.DATE_MODIFIED, MediaStore.Images.Media.RELATIVE_PATH, MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.WIDTH, MediaStore.Images.Media.HEIGHT,
        )
        val base = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        context.contentResolver.query(base, proj, null, null, "${MediaStore.Images.Media.DATE_ADDED} DESC")?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val name = c.getString(1) ?: "imagem"
                val path = c.getString(7).orEmpty()
                val bucket = c.getString(8).orEmpty()
                val taken = c.getLong(4).takeIf { it > 0 } ?: (c.getLong(5) * 1000)
                val source = if (isScreenshot(path, bucket, name)) Source.SCREENSHOT else Source.PHOTO
                out += Discovered(
                    source, ContentUris.withAppendedId(base, id).toString(), name, c.getString(2), c.getLong(3),
                    taken, c.getLong(6) * 1000,
                    mapOf("bucket" to bucket, "path" to path, "w" to c.getInt(9).toString(), "h" to c.getInt(10).toString()),
                )
            }
        }
        return out
    }

    fun isScreenshot(path: String, bucket: String, name: String): Boolean {
        val p = (path + "/" + bucket).lowercase()
        return "screenshot" in p || "capturas de tela" in p || "capturas de ecrã" in p || name.lowercase().startsWith("screenshot")
    }

    /** Gravações e áudios do usuário (exclui músicas, toques e notificações). */
    fun audio(context: Context): List<Discovered> {
        val out = mutableListOf<Discovered>()
        val proj = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.DATE_ADDED, MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.RELATIVE_PATH,
        )
        val sel = "${MediaStore.Audio.Media.IS_MUSIC}=0 AND ${MediaStore.Audio.Media.IS_RINGTONE}=0 AND " +
            "${MediaStore.Audio.Media.IS_NOTIFICATION}=0 AND ${MediaStore.Audio.Media.IS_ALARM}=0 AND " +
            "${MediaStore.Audio.Media.IS_PODCAST}=0 AND ${MediaStore.Audio.Media.IS_AUDIOBOOK}=0 AND ${MediaStore.Audio.Media.DURATION}>1500"
        val base = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        context.contentResolver.query(base, proj, sel, null, "${MediaStore.Audio.Media.DATE_ADDED} DESC")?.use { c ->
            while (c.moveToNext()) {
                out += Discovered(
                    Source.AUDIO, ContentUris.withAppendedId(base, c.getLong(0)).toString(), c.getString(1) ?: "áudio",
                    c.getString(2), c.getLong(3), c.getLong(4) * 1000, c.getLong(5) * 1000,
                    mapOf("duration" to c.getLong(6).toString(), "path" to c.getString(7).orEmpty()),
                )
            }
        }
        return out
    }
}

/** Percorre uma pasta escolhida pelo usuário (Storage Access Framework). */
object FolderScanner {
    private val docExt = setOf("txt", "md", "markdown", "csv", "tsv", "docx", "log", "json")
    private val audioExt = setOf("m4a", "mp3", "ogg", "opus", "wav", "aac", "amr", "flac", "3gp", "webm")

    fun sourceFor(name: String, mime: String?): Source? {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when {
            ext == "pdf" || mime == "application/pdf" -> Source.PDF
            ext in docExt -> Source.DOCUMENT
            ext in audioExt || mime?.startsWith("audio/") == true -> Source.AUDIO
            else -> null
        }
    }

    fun scan(context: Context, tree: Uri, maxFiles: Int = 20_000): List<Discovered> {
        val out = mutableListOf<Discovered>()
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val stack = ArrayDeque<Pair<String, Int>>().apply { add(rootId to 0) }
        val proj = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        while (stack.isNotEmpty() && out.size < maxFiles) {
            val (docId, depth) = stack.removeLast()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            context.contentResolver.query(children, proj, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    val name = c.getString(1) ?: continue
                    if (name.startsWith(".")) continue
                    val mime = c.getString(2)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (depth < 8) stack.add(id to depth + 1)
                        continue
                    }
                    val source = sourceFor(name, mime) ?: continue
                    val modified = c.getLong(4)
                    out += Discovered(
                        source, DocumentsContract.buildDocumentUriUsingTree(tree, id).toString(), name, mime, c.getLong(3),
                        modified, modified, mapOf("folder" to tree.toString()),
                    )
                }
            }
        }
        return out
    }
}
