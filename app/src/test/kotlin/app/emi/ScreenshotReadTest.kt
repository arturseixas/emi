package app.emi

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import app.emi.index.ImageText
import app.emi.index.IndexScheduler
import app.emi.index.NewScreenshotsWorker
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Prints lidos sem perder letra: resolução cheia, prints longos em faixas e leitura logo que o print é tirado. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenshotReadTest {
    private val app = ApplicationProvider.getApplicationContext<TestApp>()

    /** PNG de [w]×[h] com uma faixa colorida a cada 1000 px (para saber que pedaço o OCR recebeu). */
    private fun png(w: Int, h: Int): Uri {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(b)
        canvas.drawColor(Color.WHITE)
        val p = Paint().apply { color = Color.BLACK }
        for (y in 0 until h step 1000) canvas.drawRect(0f, y.toFloat(), w.toFloat(), y + 40f, p)
        val f = File(app.cacheDir, "shot_${w}x$h.png")
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        b.recycle()
        return Uri.fromFile(f)
    }

    @Test
    fun `print normal vai inteiro e na resolucao cheia para o OCR`() = runBlocking {
        val sizes = mutableListOf<Pair<Int, Int>>()
        val r = ImageText.read(app.contentResolver, png(1280, 2856)) { sizes += it.width to it.height; "Pix enviado\nR$ 50,00" }
        assertThat(sizes).containsExactly(1280 to 2856)
        assertThat(r.tiles).isEqualTo(1)
        assertThat(r.text).isEqualTo("Pix enviado\nR$ 50,00")
    }

    @Test
    fun `print de rolagem e lido em faixas e o texto repetido na emenda sai uma vez`() = runBlocking {
        val sizes = mutableListOf<Pair<Int, Int>>()
        var n = 0
        val r = ImageText.read(app.contentResolver, png(1280, 7000)) { bmp ->
            sizes += bmp.width to bmp.height
            n++
            // Cada faixa "lê" a última linha da anterior (a sobreposição).
            "linha ${n * 10 - 1}\nlinha ${n * 10}"
        }
        assertThat(r.tiles).isEqualTo(3)
        assertThat(sizes.map { it.first }.toSet()).containsExactly(1280)
        assertThat(sizes.first().second).isEqualTo(2400)
        assertThat(sizes.sumOf { it.second } - 160 * (sizes.size - 1)).isEqualTo(7000)
        assertThat(r.truncated).isFalse()
        assertThat(r.text.lines()).containsExactly("linha 9", "linha 10", "linha 19", "linha 20", "linha 29", "linha 30").inOrder()
    }

    @Test
    fun `print novo arma o gatilho da galeria e se rearma depois de rodar`() {
        val wm = WorkManager.getInstance(app)
        wm.cancelUniqueWork(IndexScheduler.NEW_SCREENSHOTS).result.get()
        IndexScheduler.watchScreenshots(app)
        val armed = wm.getWorkInfosForUniqueWork(IndexScheduler.NEW_SCREENSHOTS).get().single { !it.state.isFinished }
        assertThat(armed.state).isEqualTo(WorkInfo.State.ENQUEUED)
        assertThat(armed.constraints.contentUriTriggers.map { it.uri }).containsExactly(MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
        assertThat(armed.constraints.requiresBatteryNotLow()).isTrue()

        // Abrir o app de novo não duplica.
        IndexScheduler.watchScreenshots(app)
        assertThat(wm.getWorkInfosForUniqueWork(IndexScheduler.NEW_SCREENSHOTS).get().count { !it.state.isFinished }).isEqualTo(1)

        // Rodou (sem permissão de fotos: não lê nada) e deixou o próximo armado.
        val result = runBlocking { TestListenableWorkerBuilder<NewScreenshotsWorker>(app).build().doWork() }
        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(wm.getWorkInfosForUniqueWork(IndexScheduler.NEW_SCREENSHOTS).get().count { !it.state.isFinished }).isAtLeast(1)

        IndexScheduler.stopWatchingScreenshots(app)
        assertThat(wm.getWorkInfosForUniqueWork(IndexScheduler.NEW_SCREENSHOTS).get().all { it.state.isFinished }).isTrue()
    }
}
