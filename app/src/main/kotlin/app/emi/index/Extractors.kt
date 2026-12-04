package app.emi.index

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import app.emi.core.docs.Csv
import app.emi.core.docs.Docx
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper

/** Texto de uma página (ou trecho) com a localização para citar a fonte. */
data class PageText(val page: Int?, val text: String, val viaOcr: Boolean = false)

class SkipException(message: String) : Exception(message)

/** PDFs: texto embutido com PdfBox; páginas escaneadas (sem texto) passam por OCR. */
class PdfExtractor(private val context: Context, private val ocr: OcrService) {
    private val initialized by lazy { PDFBoxResourceLoader.init(context); true }

    suspend fun extract(uri: Uri, maxOcrPages: Int = 40, shouldStop: () -> Boolean): List<PageText> {
        check(initialized)
        val pages = mutableListOf<PageText>()
        val needOcr = mutableListOf<Int>()
        try {
            context.contentResolver.openInputStream(uri)!!.use { input ->
                PDDocument.load(input).use { doc ->
                    val n = doc.numberOfPages
                    val stripper = PDFTextStripper()
                    for (p in 1..n) {
                        if (shouldStop()) throw InterruptedException("cancelado")
                        stripper.startPage = p
                        stripper.endPage = p
                        val t = stripper.getText(doc).trim()
                        if (t.length >= 25) pages += PageText(p, t) else needOcr += p
                    }
                }
            }
        } catch (e: InvalidPasswordException) {
            throw SkipException("PDF protegido por senha")
        }
        if (needOcr.isNotEmpty()) pages += ocrPages(uri, needOcr.take(maxOcrPages), shouldStop)
        return pages.sortedBy { it.page }
    }

    private suspend fun ocrPages(uri: Uri, pageNumbers: List<Int>, shouldStop: () -> Boolean): List<PageText> {
        val out = mutableListOf<PageText>()
        val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return out
        pfd.use {
            PdfRenderer(it).use { renderer ->
                for (p in pageNumbers) {
                    if (shouldStop()) throw InterruptedException("cancelado")
                    renderer.openPage(p - 1).use { page ->
                        val scale = (2000f / maxOf(page.width, page.height)).coerceIn(1f, 3f)
                        val bmp = Bitmap.createBitmap((page.width * scale).toInt(), (page.height * scale).toInt(), Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val text = ocr.recognize(bmp)
                        bmp.recycle()
                        if (text.isNotBlank()) out += PageText(p, text, viaOcr = true)
                    }
                }
            }
        }
        return out
    }

    /** Texto completo (para ler um arquivo criado pelo Emi). */
    fun plainText(uri: Uri): String {
        check(initialized)
        context.contentResolver.openInputStream(uri)!!.use { input ->
            PDDocument.load(input).use { doc -> return PDFTextStripper().getText(doc).trim() }
        }
    }
}

/** TXT, MD, CSV, DOCX e afins. */
object DocumentExtractor {
    private const val MAX_BYTES = 4L * 1024 * 1024

    fun extract(context: Context, uri: Uri, name: String, size: Long): String {
        if (size > MAX_BYTES * 4) throw SkipException("Arquivo grande demais para indexar (${size / 1_000_000} MB)")
        val ext = name.substringAfterLast('.', "").lowercase()
        context.contentResolver.openInputStream(uri)!!.use { input ->
            return when (ext) {
                "docx" -> Docx.readText(input)
                "csv", "tsv" -> Csv.toReadable(Csv.parse(String(input.readNBytes(MAX_BYTES.toInt()), Charsets.UTF_8)))
                else -> String(input.readNBytes(MAX_BYTES.toInt()), Charsets.UTF_8)
            }
        }
    }
}
