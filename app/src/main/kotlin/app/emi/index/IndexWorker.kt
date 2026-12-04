package app.emi.index

import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.emi.EmiApp
import app.emi.R
import java.util.concurrent.TimeUnit

/**
 * Varredura (leve, a qualquer hora) ou indexação pesada (OCR, PDF, transcrição e vetores),
 * que o WorkManager só executa com o celular carregando e interrompe se o carregador sair.
 */
class IndexWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val graph get() = (applicationContext as EmiApp).graph

    override suspend fun getForegroundInfo(): ForegroundInfo = info("Preparando…", 0, 0)

    private fun info(text: String, done: Int, total: Int): ForegroundInfo {
        val n = NotificationCompat.Builder(applicationContext, EmiApp.CHANNEL_WORK)
            .setSmallIcon(R.drawable.ic_stat_emi)
            .setContentTitle("Emi · indexando (carregando)")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(total, done, total == 0)
            .build()
        return ForegroundInfo(4200, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    override suspend fun doWork(): Result {
        val heavy = inputData.getBoolean(HEAVY, false)
        val indexer = graph.indexer
        val pending = indexer.scan()
        if (!heavy) {
            if (pending > 0 || graph.index.countChunksNeedingEmbedding() > 0 || graph.index.countImagesNeedingEmbedding() > 0) {
                IndexScheduler.heavyNow(applicationContext)
            }
            return Result.success()
        }
        runCatching { setForeground(info("Lendo arquivos", 0, 0)) }
        var last = 0L
        indexer.processHeavy({ isStopped }) { p ->
            val now = System.currentTimeMillis()
            if (now - last > 1500) {
                last = now
                runCatching { setForegroundAsync(info("${p.phase} · ${p.done}/${p.total}", p.done, p.total)) }
            }
        }
        return Result.success()
    }

    companion object {
        const val HEAVY = "heavy"
    }
}

object IndexScheduler {
    private const val SCAN = "index-scan"
    private const val HEAVY_NOW = "index-heavy-now"
    private const val HEAVY_PERIODIC = "index-heavy-periodic"

    private fun heavyConstraints() = Constraints.Builder().setRequiresCharging(true).setRequiresStorageNotLow(true).build()

    /** Varredura leve (só metadados). Se houver trabalho, agenda a parte pesada para quando carregar. */
    fun scanNow(context: Context) {
        val req = OneTimeWorkRequestBuilder<IndexWorker>().setInputData(workDataOf(IndexWorker.HEAVY to false)).build()
        WorkManager.getInstance(context).enqueueUniqueWork(SCAN, ExistingWorkPolicy.REPLACE, req)
    }

    /** Indexação pesada: espera o carregador. */
    fun heavyNow(context: Context) {
        val req = OneTimeWorkRequestBuilder<IndexWorker>()
            .setInputData(workDataOf(IndexWorker.HEAVY to true))
            .setConstraints(heavyConstraints())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(HEAVY_NOW, ExistingWorkPolicy.KEEP, req)
    }

    fun ensurePeriodic(context: Context) {
        val req = PeriodicWorkRequestBuilder<IndexWorker>(6, TimeUnit.HOURS)
            .setInputData(workDataOf(IndexWorker.HEAVY to true))
            .setConstraints(heavyConstraints())
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(HEAVY_PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    fun heavyWorkFlow(context: Context) = WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(HEAVY_NOW)
}
