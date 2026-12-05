package app.emi.quick

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.StatusBarManager
import android.app.role.RoleManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import app.emi.MainActivity
import app.emi.R

/** Estado e atalhos dos pontos de acesso rápido do Emi. */
object QuickAccess {

    // ---------- Assistente do aparelho ----------

    fun isAssistant(c: Context): Boolean = runCatching { c.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT) }.getOrDefault(false)

    /** O papel de assistente não pode ser pedido por um app: abre a tela "App assistente digital" do Android. */
    fun assistantSettings(): List<Intent> = listOf(
        Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
        Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
    )

    // ---------- Bloco nas Configurações rápidas ----------

    /** Pede ao Android para mostrar o diálogo "Adicionar bloco". Resposta assíncrona. */
    fun requestTile(c: Context, onResult: (String) -> Unit) {
        val sbm = c.getSystemService(StatusBarManager::class.java)
        sbm.requestAddTileService(
            ComponentName(c, EmiTileService::class.java), "Emi", Icon.createWithResource(c, R.drawable.ic_stat_emi), c.mainExecutor,
        ) { code ->
            onResult(
                when (code) {
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "Bloco adicionado. Deslize a barra de notificações para baixo e toque em Emi."
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "O bloco do Emi já está nas Configurações rápidas."
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> "Bloco não adicionado."
                    else -> "O Android não mostrou o pedido. Adicione pelo lápis das Configurações rápidas."
                },
            )
        }
    }

    // ---------- Widgets ----------

    fun pinWidget(c: Context, voice: Boolean): Boolean {
        val m = AppWidgetManager.getInstance(c)
        if (!m.isRequestPinAppWidgetSupported) return false
        return m.requestPinAppWidget(ComponentName(c, if (voice) EmiVoiceWidget::class.java else EmiWidget::class.java), null, null)
    }

    // ---------- Bolha flutuante ----------

    const val CHANNEL_BUBBLE = "bubble"
    private const val BUBBLE_ID = 7001
    private const val SHORTCUT_ID = "emi_bubble"

    enum class BubbleBlock { NONE, NOTIFICATIONS, BUBBLES_OFF }

    fun bubbleBlock(c: Context): BubbleBlock {
        if (c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return BubbleBlock.NOTIFICATIONS
        val nm = c.getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) return BubbleBlock.NOTIFICATIONS
        val pref = runCatching { nm.bubblePreference }.getOrDefault(NotificationManager.BUBBLE_PREFERENCE_NONE)
        return if (pref == NotificationManager.BUBBLE_PREFERENCE_ALL) BubbleBlock.NONE else BubbleBlock.BUBBLES_OFF
    }

    fun bubbleSettings(c: Context): Intent = Intent(Settings.ACTION_APP_NOTIFICATION_BUBBLE_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName)

    fun bubbleShowing(c: Context): Boolean = c.getSystemService(NotificationManager::class.java).activeNotifications.any { it.id == BUBBLE_ID }

    private fun ensureChannel(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_BUBBLE) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_BUBBLE, c.getString(R.string.channel_bubble), NotificationManager.IMPORTANCE_DEFAULT).apply {
                setAllowBubbles(true)
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            },
        )
    }

    /** Mostra a bolha (conversa com o Emi). A notificação fica escondida da barra; só a bolha aparece. */
    fun showBubble(c: Context): Boolean {
        if (bubbleBlock(c) == BubbleBlock.NOTIFICATIONS) return false
        ensureChannel(c)
        val icon = IconCompat.createWithResource(c, R.mipmap.ic_launcher)
        val emi = Person.Builder().setName("Emi").setIcon(icon).setBot(true).setImportant(true).build()
        val me = Person.Builder().setName("Você").build()
        ShortcutManagerCompat.pushDynamicShortcut(
            c,
            ShortcutInfoCompat.Builder(c, SHORTCUT_ID)
                .setShortLabel("Emi").setLongLabel("Conversar com o Emi")
                .setIcon(icon).setPerson(emi).setLongLived(true)
                .setIntent(Intent(c, MainActivity::class.java).setAction(Intent.ACTION_VIEW))
                .build(),
        )
        val target = PendingIntent.getActivity(
            c, 3, Intent(c, BubbleActivity::class.java).setAction(QuickActivity.ACTION_ASK),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val bubble = NotificationCompat.BubbleMetadata.Builder(target, icon)
            .setDesiredHeight(640)
            .setSuppressNotification(true)
            .setAutoExpandBubble(false)
            .build()
        val n = NotificationCompat.Builder(c, CHANNEL_BUBBLE)
            .setSmallIcon(R.drawable.ic_stat_emi)
            .setContentTitle("Emi")
            .setContentText("Toque na bolha para falar com o Emi")
            .setShortcutId(SHORTCUT_ID)
            .addPerson(emi)
            .setStyle(NotificationCompat.MessagingStyle(me).addMessage("Toque para falar comigo", System.currentTimeMillis(), emi))
            .setBubbleMetadata(bubble)
            .setContentIntent(target)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setSilent(true)
            .build()
        if (c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        return try {
            NotificationManagerCompat.from(c).notify(BUBBLE_ID, n)
            true
        } catch (e: SecurityException) {
            false
        }
    }

    fun hideBubble(c: Context) = NotificationManagerCompat.from(c).cancel(BUBBLE_ID)
}

/** Bloco "Emi" nas Configurações rápidas: abre a sobreposição já ouvindo. */
class EmiTileService : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            label = "Emi"
            subtitle = "Falar"
            updateTile()
        }
    }

    override fun onClick() {
        if (isLocked) unlockAndRun { open() } else open()
    }

    /** Android 14+: só aceita PendingIntent. Android 13 (minSdk) só tem a versão com Intent. */
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun open() {
        val i = QuickActivity.voiceIntent(this)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 1, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        else @Suppress("DEPRECATION") startActivityAndCollapse(i)
    }
}

/** Widget em barra: "Pergunte ao Emi" (abre para digitar) e o microfone (abre ouvindo). */
class EmiWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val ask = PendingIntent.getActivity(context, 10, QuickActivity.askIntent(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val voice = PendingIntent.getActivity(context, 11, QuickActivity.voiceIntent(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        for (id in ids) {
            val v = RemoteViews(context.packageName, R.layout.widget_emi)
            v.setOnClickPendingIntent(R.id.widget_root, ask)
            v.setOnClickPendingIntent(R.id.widget_mic, voice)
            manager.updateAppWidget(id, v)
        }
    }
}

/** Widget redondo com o símbolo do Emi: um toque e ele já está ouvindo. */
class EmiVoiceWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val voice = PendingIntent.getActivity(context, 12, QuickActivity.voiceIntent(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        for (id in ids) {
            val v = RemoteViews(context.packageName, R.layout.widget_voice)
            v.setOnClickPendingIntent(R.id.widget_voice_root, voice)
            manager.updateAppWidget(id, v)
        }
    }
}
