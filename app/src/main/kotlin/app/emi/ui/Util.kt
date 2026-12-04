package app.emi.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import app.emi.AppGraph
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

val LocalGraph = staticCompositionLocalOf<AppGraph> { error("AppGraph ausente") }

/** Valor que muda a cada escrita no banco: use como chave para recarregar listas. */
@Composable
fun dbVersion(): Long {
    val g = LocalGraph.current
    val v by g.db.version.collectAsState()
    return v
}

private val ptBR = Locale.forLanguageTag("pt-BR")

fun fmtDate(ms: Long): String {
    if (ms <= 0) return "—"
    val now = System.currentTimeMillis()
    val pattern = when {
        now - ms < 20 * 3600_000L && SimpleDateFormat("yyyyMMdd", ptBR).format(Date(ms)) == SimpleDateFormat("yyyyMMdd", ptBR).format(Date(now)) -> "HH:mm"
        SimpleDateFormat("yyyy", ptBR).format(Date(ms)) == SimpleDateFormat("yyyy", ptBR).format(Date(now)) -> "d MMM, HH:mm"
        else -> "d MMM yyyy"
    }
    return SimpleDateFormat(pattern, ptBR).format(Date(ms))
}

fun fmtBytes(b: Long): String = when {
    b >= 1_000_000_000 -> "%.2f GB".format(ptBR, b / 1e9)
    b >= 1_000_000 -> "%.0f MB".format(ptBR, b / 1e6)
    b >= 1_000 -> "%.0f KB".format(ptBR, b / 1e3)
    else -> "$b B"
}

fun fmtCount(n: Int): String = "%,d".format(ptBR, n)

fun Context.toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

fun Context.safeStart(intent: Intent, failMsg: String = "Nenhum app para abrir isso.") {
    try {
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        toast(failMsg)
    } catch (_: SecurityException) {
        toast("Sem permissão para abrir este item.")
    }
}

fun Context.openContent(uri: Uri, mime: String?) {
    val type = mime ?: contentResolver.getType(uri)
    safeStart(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
}

fun Context.openUrl(url: String) = safeStart(Intent(Intent.ACTION_VIEW, Uri.parse(url)), "Nenhum navegador instalado.")

fun Context.openAppSettings() = safeStart(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))

fun Context.share(uri: Uri, mime: String) = safeStart(
    Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Compartilhar"),
)

fun Context.isCharging(): Boolean {
    val bm = getSystemService(android.os.BatteryManager::class.java)
    return bm.isCharging
}
