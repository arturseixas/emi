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

/** Baixa um modelo com retomada (HTTP Range), mostra progresso e confere o SHA-256. */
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

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val spec = ModelCatalog.byId(inputData.getString(MODEL_ID) ?: "") ?: return@withContext Result.failure(workDataOf(ERROR to "Modelo desconhecido"))
        val mm = graph.models
        val dest = mm.fileFor(spec)
        val part = mm.partFor(spec)
        if (mm.isReady(spec)) return@withContext Result.success()
        runCatching { setForeground(foreground(spec.name, part.length(), spec.sizeBytes)) }

        var bytesIn = 0L
        var status = 0
        var finalHost = "huggingface.co"
        try {
            if (!part.exists() || part.length() < spec.sizeBytes) {
                val start = if (part.exists()) part.length() else 0L
                val req = Request.Builder().url(spec.url)
                    .header("User-Agent", "Emi-Android/1.0")
                    .apply { if (start > 0) header("Range", "bytes=$start-") }
                    .build()
                client.newCall(req).execute().use { resp ->
                    status = resp.code
                    finalHost = resp.request.url.host
                    if (resp.code !in listOf(200, 206)) throw IOException("HTTP ${resp.code}")
                    val append = resp.code == 206 && start > 0
                    RandomAccessFile(part, "rw").use { raf ->
                        if (append) raf.seek(start) else raf.setLength(0)
                        var done = if (append) start else 0L
                        val body = resp.body
                        val buf = ByteArray(1 shl 20)
                        var lastReport = 0L
                        body.byteStream().use { input ->
                            while (true) {
                                if (isStopped) return@withContext Result.retry()
                                val n = input.read(buf)
                                if (n < 0) break
                                raf.write(buf, 0, n)
                                done += n; bytesIn += n
                                val now = System.currentTimeMillis()
                                if (now - lastReport > 800) {
                                    lastReport = now
                                    setProgress(workDataOf(DONE to done))
                                    runCatching { setForeground(foreground("${spec.name} · ${fmt(done)} de ${fmt(spec.sizeBytes)}", done, spec.sizeBytes)) }
                                }
                            }
                        }
                    }
                }
            }
            if (part.length() != spec.sizeBytes) throw IOException("Tamanho inesperado: ${part.length()} de ${spec.sizeBytes} bytes")

            setProgress(workDataOf(DONE to spec.sizeBytes, VERIFYING to true))
            runCatching { setForeground(foreground("Conferindo SHA-256 de ${spec.name}…", 0, 0)) }
            val sha = sha256(part)
            if (sha != spec.sha256) {
                part.delete()
                logEgress(spec, bytesIn, status, finalHost, "SHA-256 não confere")
                return@withContext Result.failure(workDataOf(ERROR to "Arquivo corrompido (SHA-256 não confere). Tente de novo."))
            }
            dest.delete()
            if (!part.renameTo(dest)) throw IOException("Falha ao mover o arquivo")
            mm.markVerified(spec)
            logEgress(spec, bytesIn, status, finalHost, "ok")
            Result.success()
        } catch (e: IOException) {
            logEgress(spec, bytesIn, status, finalHost, "erro: ${e.message}")
            if (runAttemptCount < 5) Result.retry()
            else Result.failure(workDataOf(ERROR to "Falha no download: ${e.message}"))
        }
    }

    private fun logEgress(spec: ModelSpec, bytesIn: Long, status: Int, host: String, detail: String) {
        graph.egress.onEgress("huggingface.co", "GET", "Baixar modelo ${spec.name}", 0, bytesIn, status, "$detail · servidor final: $host")
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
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
