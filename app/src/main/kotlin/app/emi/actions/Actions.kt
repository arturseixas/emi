package app.emi.actions

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.emi.EmiApp
import app.emi.MainActivity
import app.emi.R
import app.emi.core.index.SearchEngine
import java.time.ZonedDateTime

/** Ações que abrem outro app já preenchido: o usuário confirma lá (salvar evento, salvar alarme). */
class Actions(private val context: Context) {

    data class EventDraft(val title: String, val start: ZonedDateTime, val end: ZonedDateTime?, val location: String?, val description: String?, val allDay: Boolean)
    data class AlarmDraft(val hour: Int, val minute: Int, val label: String?, val days: List<Int>)

    fun openCalendarInsert(e: EventDraft) {
        val i = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, e.title)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, e.start.toInstant().toEpochMilli())
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, (e.end ?: e.start.plusHours(1)).toInstant().toEpochMilli())
            .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, e.allDay)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        e.location?.let { i.putExtra(CalendarContract.Events.EVENT_LOCATION, it) }
        e.description?.let { i.putExtra(CalendarContract.Events.DESCRIPTION, it) }
        context.startActivity(i)
    }

    /** Abre o Relógio com o alarme preenchido (EXTRA_SKIP_UI = false: o usuário confirma no app). */
    fun openAlarm(a: AlarmDraft) {
        val i = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, a.hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, a.minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        a.label?.let { i.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        if (a.days.isNotEmpty()) i.putExtra(AlarmClock.EXTRA_DAYS, ArrayList(a.days))
        context.startActivity(i)
    }

    // --- Lembretes do próprio Emi ---

    fun canExact(): Boolean = context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    fun exactAlarmSettings(): Intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).setData(android.net.Uri.parse("package:${context.packageName}"))
    fun canNotify(): Boolean = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Agenda (o usuário já tocou em "Agendar"). Retorna true se for exato. */
    fun scheduleReminder(text: String, atMillis: Long): Pair<Long, Boolean> {
        val g = EmiApp.graphOf(context)
        val id = g.reminders.add(text, atMillis)
        return id to arm(id, atMillis)
    }

    fun arm(id: Long, atMillis: Long): Boolean {
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = reminderIntent(id)
        return if (am.canScheduleExactAlarms()) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi); true
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi); false
        }
    }

    fun cancelReminder(id: Long) {
        context.getSystemService(AlarmManager::class.java).cancel(reminderIntent(id))
        EmiApp.graphOf(context).reminders.setState(id, "cancelled")
    }

    private fun reminderIntent(id: Long): PendingIntent = PendingIntent.getBroadcast(
        context, id.toInt(), Intent(context, ReminderReceiver::class.java).putExtra("id", id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    // --- Abrir apps ---

    data class AppEntry(val label: String, val packageName: String)

    fun launchableApps(): List<AppEntry> {
        val pm = context.packageManager
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(i, 0).map { AppEntry(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .distinctBy { it.packageName }.sortedBy { it.label.lowercase() }
    }

    fun findApp(name: String): AppEntry? {
        val key = SearchEngine.foldAccents(name.lowercase().trim())
        val apps = launchableApps()
        return apps.firstOrNull { SearchEngine.foldAccents(it.label.lowercase()) == key }
            ?: apps.firstOrNull { SearchEngine.foldAccents(it.label.lowercase()).startsWith(key) }
            ?: apps.firstOrNull { SearchEngine.foldAccents(it.label.lowercase()).contains(key) }
    }

    fun openApp(entry: AppEntry): Boolean {
        val i = context.packageManager.getLaunchIntentForPackage(entry.packageName) ?: return false
        context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra("id", -1)
        val g = EmiApp.graphOf(context)
        val r = g.reminders.get(id) ?: return
        if (r.state != "scheduled") return
        g.reminders.setState(id, "done")
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, EmiApp.CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_stat_emi)
            .setContentTitle("Lembrete")
            .setContentText(r.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(r.text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        NotificationManagerCompat.from(context).notify(5000 + id.toInt(), n)
    }
}

/** Reagenda lembretes depois de reiniciar o aparelho. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != android.app.AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED) return
        val g = EmiApp.graphOf(context)
        val now = System.currentTimeMillis()
        val pending = goAsync()
        Thread {
            try {
                g.reminders.upcoming().filter { it.state == "scheduled" && it.at > now }.forEach { g.actions.arm(it.id, it.at) }
                if (intent.action == Intent.ACTION_BOOT_COMPLETED && g.settings.blocking().bubble) app.emi.quick.QuickAccess.showBubble(context)
            } finally {
                pending.finish()
            }
        }.start()
    }
}
