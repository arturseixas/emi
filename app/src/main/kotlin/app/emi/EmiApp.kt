package app.emi

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

open class EmiApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_WORK, getString(R.string.channel_work), NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CHANNEL_REMINDERS, getString(R.string.channel_reminders), NotificationManager.IMPORTANCE_HIGH))
        graph.onStart()
    }

    companion object {
        fun graphOf(context: android.content.Context): AppGraph = (context.applicationContext as EmiApp).graph
        const val CHANNEL_WORK = "work"
        const val CHANNEL_REMINDERS = "reminders"
    }
}
