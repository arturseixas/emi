package app.emi.models

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

sealed interface ModelState {
    data object Missing : ModelState
    data class Downloading(val done: Long, val total: Long, val waiting: Boolean, val verifying: Boolean = false) : ModelState
    data class Ready(val file: File) : ModelState
    data class Failed(val message: String) : ModelState
}

/**
 * Baixa, confere e guarda os modelos dentro do app (pasta privada). O download é feito pelo
 * próprio celular, direto do Hugging Face, com retomada e verificação de SHA-256.
 */
class ModelManager(private val context: Context) {
    val dir: File = File(context.filesDir, "models").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wm get() = WorkManager.getInstance(context)

    private val _states = MutableStateFlow(ModelCatalog.all().associate { it.id to diskState(it) })
    val states: StateFlow<Map<String, ModelState>> = _states

    init {
        scope.launch {
            wm.getWorkInfosByTagFlow(TAG).collect { infos -> onWork(infos) }
        }
    }

    /** O arquivo do modelo ou, num modelo de várias partes, a pasta dele. */
    fun fileFor(spec: ModelSpec) = File(dir, spec.file)
    fun partFor(spec: ModelSpec) = File(dir, spec.file + ".part")
    fun fileFor(spec: ModelSpec, part: ModelFile) = File(fileFor(spec), part.path)
    private fun markerFor(spec: ModelSpec) = File(dir, spec.file + ".sha256")

    /** Bytes já baixados (partes prontas + a que está em andamento). */
    fun bytesOnDisk(spec: ModelSpec): Long = if (!spec.isBundle) partFor(spec).length() else spec.parts.sumOf { p ->
        val f = fileFor(spec, p)
        if (f.length() == p.sizeBytes) p.sizeBytes else File(f.path + ".part").length()
    }

    fun isReady(spec: ModelSpec): Boolean = diskState(spec) is ModelState.Ready
    fun readyFile(id: String): File? = ModelCatalog.byId(id)?.takeIf { isReady(it) }?.let { fileFor(it) }

    private fun diskState(spec: ModelSpec): ModelState {
        val f = fileFor(spec)
        val marked = markerFor(spec).takeIf { it.exists() }?.readText()?.trim() == spec.verifyTag
        val ok = marked && if (spec.isBundle) spec.parts.all { fileFor(spec, it).length() == it.sizeBytes } else f.exists() && f.length() == spec.sizeBytes
        return if (ok) ModelState.Ready(f) else ModelState.Missing
    }

    fun refresh(id: String? = null) {
        _states.update { cur -> cur.toMutableMap().apply { ModelCatalog.all().filter { id == null || it.id == id }.forEach { put(it.id, diskState(it)) } } }
    }

    private fun onWork(infos: List<WorkInfo>) {
        val byModel = infos.groupBy { info -> info.tags.firstOrNull { it.startsWith("model:") }?.removePrefix("model:") }
        _states.update { cur ->
            val next = cur.toMutableMap()
            for (spec in ModelCatalog.all()) {
                val latest = byModel[spec.id]?.maxByOrNull { if (it.state.isFinished) 0 else 1 } ?: continue
                next[spec.id] = when (latest.state) {
                    WorkInfo.State.RUNNING -> ModelState.Downloading(
                        latest.progress.getLong(ModelDownloadWorker.DONE, bytesOnDisk(spec)),
                        spec.sizeBytes, waiting = false, verifying = latest.progress.getBoolean(ModelDownloadWorker.VERIFYING, false),
                    )
                    WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> ModelState.Downloading(bytesOnDisk(spec), spec.sizeBytes, waiting = true)
                    WorkInfo.State.FAILED -> latest.outputData.getString(ModelDownloadWorker.ERROR)?.let { ModelState.Failed(it) } ?: diskState(spec)
                    else -> diskState(spec)
                }
            }
            next
        }
    }

    fun download(spec: ModelSpec, wifiOnly: Boolean) {
        val req = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setInputData(workDataOf(ModelDownloadWorker.MODEL_ID to spec.id))
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .setRequiresStorageNotLow(true)
                    .build(),
            )
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .addTag(TAG).addTag("model:${spec.id}")
            .build()
        wm.enqueueUniqueWork("model-${spec.id}", ExistingWorkPolicy.KEEP, req)
        _states.update { it + (spec.id to ModelState.Downloading(bytesOnDisk(spec), spec.sizeBytes, waiting = true)) }
    }

    fun cancel(spec: ModelSpec) {
        wm.cancelUniqueWork("model-${spec.id}")
        refresh(spec.id)
    }

    /** Apaga o modelo do aparelho (a UI confirma antes). */
    fun delete(spec: ModelSpec) {
        wm.cancelUniqueWork("model-${spec.id}")
        markerFor(spec).delete()
        if (spec.isBundle) fileFor(spec).deleteRecursively() else fileFor(spec).delete()
        partFor(spec).delete()
        refresh(spec.id)
    }

    fun storageUsed(): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    /** Espaço que o Android consegue liberar para o app (inclui caches que ele pode limpar). */
    fun freeSpace(): Long = runCatching {
        val sm = context.getSystemService(android.os.storage.StorageManager::class.java)
        sm.getAllocatableBytes(sm.getUuidForPath(dir))
    }.getOrElse { dir.usableSpace }

    /** Importa um arquivo .litertlm/.bin já baixado (ex.: pelo navegador), conferindo o SHA-256. */
    suspend fun import(uri: Uri, onProgress: (Float) -> Unit): Result<ModelSpec> = withContext(Dispatchers.IO) {
        runCatching {
            val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            } ?: error("Não consegui ler o nome do arquivo.")
            val spec = ModelCatalog.byFileName(name)
                ?: error("\"$name\" não é um dos modelos suportados. Use o arquivo com o nome original do Hugging Face.")
            val tmp = File(dir, spec.file + ".import")
            val md = MessageDigest.getInstance("SHA-256")
            var copied = 0L
            context.contentResolver.openInputStream(uri)!!.use { input ->
                tmp.outputStream().buffered(1 shl 20).use { out ->
                    val buf = ByteArray(1 shl 20)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        md.update(buf, 0, n); out.write(buf, 0, n); copied += n
                        onProgress(copied.toFloat() / spec.sizeBytes)
                    }
                }
            }
            val sha = md.digest().toHex()
            if (copied != spec.sizeBytes || sha != spec.sha256) {
                tmp.delete()
                error("O arquivo não confere com o esperado (tamanho ou SHA-256 diferentes). Baixe de novo pelo app.")
            }
            val dest = fileFor(spec)
            dest.delete()
            check(tmp.renameTo(dest)) { "Falha ao mover o arquivo" }
            markerFor(spec).writeText(spec.verifyTag)
            partFor(spec).delete()
            refresh(spec.id)
            spec
        }
    }

    internal fun markVerified(spec: ModelSpec) {
        markerFor(spec).writeText(spec.verifyTag)
        refresh(spec.id)
    }

    companion object {
        const val TAG = "model-download"
        fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    }
}
