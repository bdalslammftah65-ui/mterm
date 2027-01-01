package dev.mt.term

import android.app.*
import android.content.Intent
import android.os.*

class Tab(val handle: Long, var name: String, var reported: Boolean = false)
object Sessions {
    val tabs = mutableListOf<Tab>()
    fun closeAll() { tabs.forEach { NativeBridge.destroy(it.handle) }; tabs.clear() }
}

class TerminalService : Service() {
    private var lock: PowerManager.WakeLock? = null
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (i?.action == "stop") {
            Sessions.closeAll(); stopSelf()
            getSystemService(ActivityManager::class.java).appTasks.forEach { it.finishAndRemoveTask() }
            return START_NOT_STICKY
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("t", "Terminal", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, javaClass).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        startForeground(1, Notification.Builder(this, "t")
            .setSmallIcon(android.R.drawable.stat_notify_more)
            .setContentTitle("MTerm: ${Sessions.tabs.size} جلسة")
            .setContentText(Sessions.tabs.joinToString { it.name })
            .setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "إيقاف الكل", stop).build())
            .build())
        if (lock == null) lock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mterm:s").apply { acquire() }
        return START_NOT_STICKY
    }
    override fun onDestroy() { lock?.release(); lock = null; super.onDestroy() }
}
