package app.emi.index

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import app.emi.core.index.ImageTiles
import app.emi.core.index.SearchText
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max

/** OCR no aparelho com ML Kit (modelo latino embutido no APK, sem download). */
class OcrService {
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    suspend fun recognize(bitmap: Bitmap): String {
        val result = recognizer.process(InputImage.fromBitmap(bitmap, 0)).await()
        return result.textBlocks.joinToString("\n") { b -> b.lines.joinToString("\n") { it.text } }.trim()
    }

    /** Texto da imagem inteira: print normal na resolução cheia, print de rolagem em faixas ([ImageTiles]). */
    suspend fun readImage(resolver: ContentResolver, uri: Uri): ImageText = ImageText.read(resolver, uri) { recognize(it) }

    fun close() = recognizer.close()
}

/** [tiles] faixas lidas; [truncated]: imagem alta demais, o fim não foi lido. */
data class ImageText(val text: String, val tiles: Int, val truncated: Boolean) {
    companion object {
        suspend fun read(resolver: ContentResolver, uri: Uri, recognize: suspend (Bitmap) -> String): ImageText {
            val size = Images.bounds(resolver, uri)
            val plan = size?.let { ImageTiles.plan(it.width, it.height) }
            // Faixas só sem rotação EXIF (prints): o recorte é feito nos pixels crus do arquivo.
            if (size == null || plan == null || !plan.tiled || Images.rotated(resolver, uri)) {
                val maxSide = if (size == null || plan == null) 2048 else (maxOf(size.width, size.height) * plan.scale).toInt().coerceAtLeast(1)
                val bmp = Images.decode(resolver, uri, maxSide)
                return try { ImageText(recognize(bmp), 1, false) } finally { bmp.recycle() }
            }
            val decoder = resolver.openInputStream(uri)?.use { BitmapRegionDecoder.newInstance(it) }
                ?: throw java.io.FileNotFoundException("não abriu $uri")
            try {
                val targetW = (size.width * plan.scale).toInt().coerceAtLeast(1)
                val parts = plan.bands.map { b ->
                    val opts = BitmapFactory.Options().apply { inSampleSize = plan.sampleSize; inPreferredConfig = Bitmap.Config.ARGB_8888 }
                    val raw = decoder.decodeRegion(Rect(0, b.top, size.width, b.bottom), opts)
                        ?: throw java.io.IOException("faixa ${b.top}-${b.bottom} ilegível")
                    val tile = if (raw.width == targetW) raw
                    else Bitmap.createScaledBitmap(raw, targetW, (raw.height * targetW.toFloat() / raw.width).toInt().coerceAtLeast(1), true).also { raw.recycle() }
                    try { recognize(tile) } finally { tile.recycle() }
                }
                return ImageText(SearchText.joinOcrTiles(parts), plan.bands.size, plan.truncated)
            } finally {
                decoder.recycle()
            }
        }
    }
}

suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { cont.resume(it) }
    addOnFailureListener { cont.resumeWithException(it) }
    addOnCanceledListener { cont.cancel() }
}

object Images {
    /** Decodifica reduzindo para no máximo [maxSide] px no lado maior (bitmap em software, legível pelo ML Kit). */
    fun decode(resolver: ContentResolver, uri: Uri, maxSide: Int): Bitmap {
        val src = ImageDecoder.createSource(resolver, uri)
        return ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = false
            val w = info.size.width
            val h = info.size.height
            val longest = max(w, h)
            if (longest > maxSide) {
                val scale = maxSide.toFloat() / longest
                decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
            }
        }
    }

    /** Largura e altura do arquivo, sem decodificar os pixels. */
    fun bounds(resolver: ContentResolver, uri: Uri): Size? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        if (o.outWidth > 0 && o.outHeight > 0) Size(o.outWidth, o.outHeight) else null
    }.getOrNull()

    /** A foto tem orientação EXIF diferente da normal (os pixels crus estão girados ou espelhados). */
    fun rotated(resolver: ContentResolver, uri: Uri): Boolean = runCatching {
        resolver.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
    }.getOrNull().let { it != null && it != ExifInterface.ORIENTATION_NORMAL && it != ExifInterface.ORIENTATION_UNDEFINED }

    fun scaled(b: Bitmap, maxSide: Int): Bitmap {
        val longest = max(b.width, b.height)
        if (longest <= maxSide) return b
        val s = maxSide.toFloat() / longest
        return Bitmap.createScaledBitmap(b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true)
    }

    fun jpeg(b: Bitmap, quality: Int = 85): ByteArray =
        ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()

    fun thumbnail(resolver: ContentResolver, uri: Uri, px: Int): Bitmap? = runCatching { resolver.loadThumbnail(uri, Size(px, px), null) }.getOrNull()
}
