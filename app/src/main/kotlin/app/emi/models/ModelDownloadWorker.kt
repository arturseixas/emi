package app.emi.models

import android.app.Notification
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.emi.EmiApp
import app.emi.R
import app.emi.models.ModelManager.Companion.toHex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Baixa um modelo (um arquivo ou uma pasta de arquivos) com retomada (HTTP Range), mostra progresso e confere cada hash. */
class ModelDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val graph get() = (applicationContext as EmiApp).graph

    override suspend fun getForegroundInfo(): ForegroundInfo = foreground("Preparando download…", 0, 0)

    private fun foreground(text: String, done: Long, total: Long): ForegroundInfo {
        val n: Notification = NotificationCompat.Builder(applicationContext, EmiApp.CHANNEL_WORK)
            .setSmallIcon(R.drawable.ic_stat_emi)
            .setContentTitle("Emi · baixando modelo")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(if (total > 0) 1000 else 0, if (total > 0) (done * 1000 / total).toInt() else 0, total <= 0)
            .build()
        return ForegroundInfo(NOTIF_ID + id.hashCode() % 1000, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    /** Um arquivo a baixar: destino final, tamanho e como conferir. */
    private class Item(val url: String, val dest: File, val size: Long, val sha256: String?, val gitSha1: String?) {
        val part = File(dest.path + ".part")
    }

    private class Totals(var bytesIn: Long = 0, var status: Int = 0, var host: String = "huggingface.co")

    private class Corrupt(message: String) : Exception(message)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val spec = ModelCatalog.byId(inputData.getString(MODEL_ID) ?: "") ?: return@withContext Result.failure(workDataOf(ERROR to "Modelo desconhecido"))
        val mm = graph.models
        if (mm.isReady(spec)) return@withContext Result.success()
        runCatching { setForeground(foreground(spec.name, mm.bytesOnDisk(spec), spec.sizeBytes)) }

        val items = if (spec.isBundle) spec.parts.map { Item(spec.urlOf(it), mm.fileFor(spec, it), it.sizeBytes, it.sha256, it.gitSha1) }
        else listOf(Item(spec.url, mm.fileFor(spec), spec.sizeBytes, spec.sha256, null))
        val totals = Totals()
        try {
            var before = 0L
            for (item in items) {
                // Só chega ao destino depois de conferido: o que já está lá com o tamanho certo não é baixado de novo.
                if (item.dest.length() == item.size) { before += item.size; continue }
                item.dest.parentFile?.mkdirs()
                val ok = fetch(spec, item, before, totals)
                if (!ok) return@withContext Result.retry()
                before += item.size
            }
            mm.markVerified(spec)
            logEgress(spec, totals, "ok")
            Result.success()
        } catch (e: Corrupt) {
            logEgress(spec, totals, e.message ?: "conferência falhou")
            Result.failure(workDataOf(ERROR to "Arquivo corrompido (${e.message}). Tente de novo."))
        } catch (e: IOException) {
            logEgress(spec, totals, "erro: ${e.message}")
            if (runAttemptCount < 5) Result.retry()
            else Result.failure(workDataOf(ERROR to "Falha no download: ${e.message}"))
        }
    }

    /** Baixa (retomando a parte que já existe), confere e move para o destino. false = parado pelo sistema. */
    private suspend fun fetch(spec: ModelSpec, item: Item, before: Long, totals: Totals): Boolean {
        val part = item.part
        if (!part.exists() || part.length() < item.size) {
            val start = if (part.exists()) part.length() else 0L
            val req = Request.Builder().url(item.url)
                .header("User-Agent", "Emi-Android/1.0")
                .apply { if (start > 0) header("Range", "bytes=$start-") }
                .build()
            client.newCall(req).execute().use { resp ->
                totals.status = resp.code
                totals.host = resp.request.url.host
                if (resp.code !in listOf(200, 206)) throw IOException("HTTP ${resp.code}")
                val append = resp.code == 206 && start > 0
                RandomAccessFile(part, "rw").use { raf ->
                    if (append) raf.seek(start) else raf.setLength(0)
                    var done = if (append) start else 0L
                    val buf = ByteArray(1 shl 20)
                    var lastReport = 0L
                    resp.body.byteStream().use { input ->
                        while (true) {
                            if (isStopped) return false
                            val n = input.read(buf)
                            if (n < 0) break
                            raf.write(buf, 0, n)
                            done += n; totals.bytesIn += n
                            val now = System.currentTimeMillis()
                            if (now - lastReport > 800) {
                                lastReport = now
                                val all = before + done
                                setProgress(workDataOf(DONE to all))
                                runCatching { setForeground(foreground("${spec.name} · ${fmt(all)} de ${fmt(spec.sizeBytes)}", all, spec.sizeBytes)) }
                            }
                        }
                    }
                }
            }
        }
        if (part.length() != item.size) throw IOException("Tamanho inesperado: ${part.length()} de ${item.size} bytes")
        if (item.size > 50_000_000) {
            setProgress(workDataOf(DONE to before + item.size, VERIFYING to true))
            runCatching { setForeground(foreground("Conferindo ${spec.name}…", 0, 0)) }
        }
        val ok = when {
            item.sha256 != null -> digest(part, "SHA-256", null) == item.sha256
            item.gitSha1 != null -> digest(part, "SHA-1", "blob ${item.size}\u0000".toByteArray()) == item.gitSha1
            else -> false
        }
        if (!ok) {
            part.delete()
            throw Corrupt(if (item.sha256 != null) "SHA-256 não confere" else "hash do arquivo ${item.dest.name} não confere")
        }
        item.dest.delete()
        if (!part.renameTo(item.dest)) throw IOException("Falha ao mover o arquivo")
        return true
    }

    private fun logEgress(spec: ModelSpec, t: Totals, detail: String) {
        graph.egress.onEgress("huggingface.co", "GET", "Baixar modelo ${spec.name}", 0, t.bytesIn, t.status, "$detail · servidor final: ${t.host}")
    }

    /** Hash do arquivo; [prefix] entra antes do conteúdo (o SHA-1 de blob do git usa "blob <tamanho>" e um byte zero). */
    private fun digest(f: File, algorithm: String, prefix: ByteArray?): String {
        val md = MessageDigest.getInstance(algorithm)
        prefix?.let { md.update(it) }
        f.inputStream().buffered(1 shl 20).use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().toHex()
    }

    companion object {
        const val MODEL_ID = "model_id"
        const val DONE = "done"
        const val VERIFYING = "verifying"
        const val ERROR = "error"
        private const val NOTIF_ID = 4100
        private val client = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .retryOnConnectionFailure(true)
            .build()

        fun fmt(b: Long): String = when {
            b >= 1_000_000_000 -> "%.2f GB".format(b / 1e9)
            b >= 1_000_000 -> "%.0f MB".format(b / 1e6)
            else -> "%.0f KB".format(b / 1e3)
        }
    }
}
