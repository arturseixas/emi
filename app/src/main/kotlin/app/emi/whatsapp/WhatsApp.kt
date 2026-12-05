package app.emi.whatsapp

import android.app.Notification
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.Settings as AndroidSettings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.emi.EmiApp
import app.emi.core.whatsapp.WaMessage
import app.emi.core.whatsapp.WaNotification
import app.emi.core.whatsapp.WhatsAppExportParser
import app.emi.core.whatsapp.WhatsAppNotificationParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipInputStream

/**
 * Lê as notificações do WhatsApp que chegam no aparelho (com a permissão de acesso a notificações
 * que o usuário concede). Não responde, não marca como lido e não aciona nenhuma ação da notificação.
 */
class WaNotificationListener : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName !in WhatsAppNotificationParser.PACKAGES) return
        scope.launch { capture(listOf(sbn)) }
    }

    /**
     * Ao conectar (permissão recém-concedida, app reiniciado ou celular ligado), guarda também as
     * notificações do WhatsApp que já estão na barra: sem isso, só mensagens novas apareceriam.
     */
    override fun onListenerConnected() {
        connected = true
        scope.launch {
            val active = runCatching { activeNotifications?.toList().orEmpty() }.getOrDefault(emptyList())
            capture(active.filter { it.packageName in WhatsAppNotificationParser.PACKAGES })
        }
    }

    override fun onListenerDisconnected() {
        connected = false
    }

    private suspend fun capture(list: List<StatusBarNotification>) {
        if (list.isEmpty()) return
        val g = EmiApp.graphOf(this)
        if (!g.settings.current().whatsappCapture) return
        val all = mutableListOf<WaMessage>()
        for (sbn in list) {
            val n = sbn.notification ?: continue
            val msgs = runCatching { WhatsAppNotificationParser.parse(toWaNotification(sbn.packageName, n, sbn.postTime)) }.getOrDefault(emptyList())
            if (msgs.isEmpty()) continue
            n.contentIntent?.let { pi -> msgs.map { it.chat }.distinct().forEach { WaBridge.chatIntents[it] = pi } }
            all += msgs
        }
        if (all.isEmpty()) return
        g.kv.put(KV_LAST_CAPTURE, System.currentTimeMillis().toString())
        if (g.whatsapp.insert(all) > 0) g.indexer.indexWhatsAppChats(all.map { it.chat }.toSet())
    }

    companion object {
        const val KV_LAST_CAPTURE = "wa_last_capture"
        /** O sistema conectou o serviço (permissão ativa e serviço vivo). */
        @Volatile var connected = false
    }

    private fun toWaNotification(pkg: String, n: Notification, postTime: Long): WaNotification {
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        val extras = n.extras
        val messages = style?.messages?.mapNotNull { m ->
            val text = m.text?.toString() ?: return@mapNotNull null
            Triple(m.person?.name?.toString(), text, m.timestamp)
        }.orEmpty()
        return WaNotification(
            packageName = pkg,
            title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            conversationTitle = style?.conversationTitle?.toString(),
            isGroup = style?.isGroupConversation == true,
            messages = messages,
            postTime = postTime,
            isGroupSummary = n.flags and Notification.FLAG_GROUP_SUMMARY != 0,
        )
    }
}

object WaBridge {
    /** Intents das notificações (abrem a conversa certa). Só existem enquanto o app está vivo. */
    val chatIntents = ConcurrentHashMap<String, PendingIntent>()

    fun listenerEnabled(context: Context): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

    /**
     * Pede ao Android para religar o serviço de notificações (ele relê as notificações já presentes).
     * Útil depois de religar a captura ou quando o sistema não reconectou após uma atualização do app.
     */
    fun rebind(context: Context) {
        if (!listenerEnabled(context)) return
        runCatching { NotificationListenerService.requestRebind(ComponentName(context, WaNotificationListener::class.java)) }
    }

    fun listenerSettingsIntent(context: Context): Intent =
        Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(AndroidSettings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, ComponentName(context, WaNotificationListener::class.java).flattenToString())

    /** Abre o ajuste do Emi; se o aparelho não tiver a tela de detalhe, abre a lista geral. */
    fun openListenerSettings(context: Context) {
        try {
            context.startActivity(listenerSettingsIntent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: android.content.ActivityNotFoundException) {
            context.startActivity(Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun installedPackage(context: Context): String? = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull {
        runCatching { context.packageManager.getPackageInfo(it, 0) }.isSuccess
    }

    enum class OpenMode { CHAT_WITH_TEXT, CHAT_TEXT_COPIED, SHARE_PICKER }

    /**
     * Abre o WhatsApp com a mensagem pronta. O envio é sempre um toque do usuário no botão Enviar do WhatsApp.
     * - com telefone: abre a conversa com o texto preenchido (link oficial wa.me);
     * - com a conversa da notificação: abre a conversa e deixa o texto copiado para colar;
     * - senão: compartilha o texto e o usuário escolhe a conversa.
     */
    fun open(context: Context, text: String, chat: String?, phone: String?): OpenMode {
        val pkg = installedPackage(context)
        val digits = phone?.filter { it.isDigit() }.orEmpty()
        if (digits.length >= 10) {
            val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$digits?text=" + URLEncoder.encode(text, "UTF-8").replace("+", "%20")))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (pkg != null) i.setPackage(pkg)
            context.startActivity(i)
            return OpenMode.CHAT_WITH_TEXT
        }
        val pi = chat?.let { chatIntents[it] }
        if (pi != null) {
            copy(context, text)
            val opts = when {
                android.os.Build.VERSION.SDK_INT >= 36 -> ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS).toBundle()
                android.os.Build.VERSION.SDK_INT >= 34 -> @Suppress("DEPRECATION") ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle()
                else -> null
            }
            runCatching { pi.send(context, 0, null, null, null, null, opts) }.onSuccess { return OpenMode.CHAT_TEXT_COPIED }
        }
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (pkg != null) send.setPackage(pkg)
        context.startActivity(if (pkg != null) send else Intent.createChooser(send, "Enviar com").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return OpenMode.SHARE_PICKER
    }

    fun copy(context: Context, text: String) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Mensagem do Emi", text))
    }
}

/** Importa conversas exportadas pelo próprio WhatsApp ("Exportar conversa": .txt ou .zip). */
object WaImporter {
    data class Imported(val chat: String, val total: Int, val added: Int)

    fun import(context: Context, uri: Uri): Imported {
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "conversa.txt"
        var chatName = WhatsAppExportParser.chatNameFromFileName(name)
        val text: String = context.contentResolver.openInputStream(uri)!!.buffered().use { input ->
            // Detecta .zip pelo conteúdo (assinatura "PK\u0003\u0004"), não só pelo nome.
            input.mark(4)
            val magic = ByteArray(4).also { input.read(it) }
            input.reset()
            val isZip = magic[0] == 'P'.code.toByte() && magic[1] == 'K'.code.toByte() && magic[2] == 3.toByte() && magic[3] == 4.toByte()
            if (isZip) {
                var found: String? = null
                ZipInputStream(input).use { zip ->
                    while (true) {
                        val e = zip.nextEntry ?: break
                        if (!e.isDirectory && e.name.endsWith(".txt", ignoreCase = true)) {
                            found = String(zip.readNBytes(MAX_TEXT), Charsets.UTF_8)
                            val fromEntry = WhatsAppExportParser.chatNameFromFileName(e.name.substringAfterLast('/'))
                            if (fromEntry != "Conversa importada") chatName = fromEntry
                            break
                        }
                    }
                }
                found ?: error("O .zip não tem o arquivo de texto da conversa.")
            } else {
                String(input.readNBytes(MAX_TEXT), Charsets.UTF_8)
            }
        }
        val msgs: List<WaMessage> = WhatsAppExportParser.parse(text, chatName).map { it.copy(origin = "import") }
        require(msgs.isNotEmpty()) { "Não reconheci mensagens nesse arquivo. Use \"Exportar conversa\" no WhatsApp." }
        val g = EmiApp.graphOf(context)
        val added = g.whatsapp.insert(msgs)
        g.indexer.indexWhatsAppChats(setOf(chatName))
        return Imported(chatName, msgs.size, added)
    }

    private const val MAX_TEXT = 20 * 1024 * 1024
}
