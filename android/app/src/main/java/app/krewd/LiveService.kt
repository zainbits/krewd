package app.krewd

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/**
 * Keeps Krewd connected while it is in Recents (the owner switched to another app, or locked the phone), so coming
 * back is instant: a foreground service holds the process, which Android then neither freezes nor closes, and the live
 * connection stays open, checked only every few minutes in the background (see KrewdViewModel, `Timing.LIVE_PING_*`).
 * Its notification is silent and minimised (a channel of minimum importance: no sound, no status bar icon), with
 * Disconnect. Swiping Krewd away from Recents ends it (`stopWithTask`), and the connection rests until the app is
 * opened again; push still brings alerts.
 */
class LiveService : Service() {
    private val krewd: KrewdViewModel get() = (application as KrewdApplication).krewd

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DISCONNECT) {
            krewd.keepLive(false, "disconnect button")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        // With Share location without asking on, it also holds location access, so the phone can answer an agent's
        // location request while Krewd is in Recents (Android lets a foreground service started from the screen do that).
        val withLocation = krewd.locationInBackground()
        val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or (if (withLocation) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
        runCatching { startForeground(NOTIFICATION_ID, notification(this), types) }.onFailure {
            android.util.Log.w("Krewd", "connection service without location access", it)
            startForeground(NOTIFICATION_ID, notification(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        }
        krewd.keepLive(true, "app opened")
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        krewd.keepLive(false, "swiped away")
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        krewd.keepLive(false, "service stopped")
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "connection"
        private const val NOTIFICATION_ID = 4107
        private const val ACTION_DISCONNECT = "app.krewd.live.DISCONNECT"

        /** From the app's screen (a foreground start is allowed then); again while it runs only refreshes it. */
        fun start(context: Context) {
            runCatching { context.startForegroundService(Intent(context, LiveService::class.java)) }
                .onFailure { android.util.Log.w("Krewd", "could not start the connection service", it) }
        }

        fun channel(context: Context) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Connection", NotificationManager.IMPORTANCE_MIN).apply {
                    description = "Keeps Krewd connected while it is in Recents. Silent; swipe Krewd away to end it."
                    setShowBadge(false)
                    setSound(null, null)
                    enableVibration(false)
                },
            )
        }

        private fun notification(context: Context): Notification {
            val open = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val disconnect = PendingIntent.getService(
                context, 1, Intent(context, LiveService::class.java).setAction(ACTION_DISCONNECT), PendingIntent.FLAG_IMMUTABLE,
            )
            return Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Krewd is connected")
                .setContentText("Swipe Krewd away from Recents to disconnect")
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .addAction(Notification.Action.Builder(null, "Disconnect", disconnect).build())
                .build()
        }
    }
}
