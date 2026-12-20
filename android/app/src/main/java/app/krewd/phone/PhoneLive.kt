package app.krewd.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import app.krewd.MainActivity
import app.krewd.R

/**
 * What the owner sees while an agent uses this phone: an Android 16 Live Update (a promoted ongoing notification).
 * It shows as a chip in the status bar with what the agent does now ("Reading", "Tapping", "Shot"), at the top of the
 * notification shade and on the lock screen, with the chat's title and the agent's reason, and Stop. A tap opens
 * the chat. Nothing covers the apps (the pill over them is an opt-in setting, [PhoneOverlay]). Android draws the chip
 * in its own colours, so a screenshot shows as the camera icon there, and the screen's edge glows lavender once.
 * Where the phone does not promote it (the owner turned Live Updates off for Krewd), it is an ordinary ongoing
 * notification with the same Stop.
 */
internal class PhoneLive(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private var title = ""
    private var reason = ""
    private var sessionId: String? = null
    private var doing: PhoneOverlay.Doing = PhoneOverlay.Doing.Idle
    private val main = Handler(Looper.getMainLooper())

    val showing: Boolean get() = sessionId != null

    fun show(sessionId: String, title: String, reason: String) {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Phone control", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "While an agent uses this phone: what it does now, and Stop"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            },
        )
        this.sessionId = sessionId
        this.title = title
        this.reason = reason
        doing = PhoneOverlay.Doing.Idle
        post()
    }

    /** Main thread. A screenshot stays on the chip for [SHOT_MS] after it was taken, so it can be seen. */
    fun doing(what: PhoneOverlay.Doing) {
        if (sessionId == null || what == doing) return
        if (what == PhoneOverlay.Doing.Idle && doing == PhoneOverlay.Doing.Shot) {
            main.postDelayed({ if (doing == PhoneOverlay.Doing.Shot) { doing = PhoneOverlay.Doing.Idle; post() } }, SHOT_MS)
            return
        }
        doing = what
        post()
    }

    fun hide() {
        sessionId = null
        manager.cancel(ID)
    }

    private fun post() {
        val session = sessionId ?: return
        val open = PendingIntent.getActivity(
            context, ID,
            Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SESSION_ID, session)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getBroadcast(
            context, ID, Intent(context, PhoneStopReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val agent = title.ifBlank { "An agent" }
        val now = when (doing) {
            PhoneOverlay.Doing.Idle -> "Ready"
            PhoneOverlay.Doing.Shot -> "Took a screenshot"
            else -> doing.label
        }
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(icon(doing))
            .setContentTitle("$agent is using this phone")
            .setContentText(listOf(now, reason).filter { it.isNotBlank() }.joinToString(" · "))
            .setStyle(Notification.BigTextStyle().bigText(listOf(now, reason).filter { it.isNotBlank() }.joinToString("\n")))
            .setShortCriticalText(chip(doing))
            .setRequestPromotedOngoing(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
        runCatching { manager.notify(ID, notification) }
    }

    companion object {
        private const val CHANNEL = "phone_control"
        private const val ID = 0x50484f4e // "PHON"
        private const val SHOT_MS = 3_000L

        /** The chip's few characters: what the agent does now. */
        fun chip(doing: PhoneOverlay.Doing): String = when (doing) {
            PhoneOverlay.Doing.Idle -> "Krewd"
            PhoneOverlay.Doing.Shot -> "Shot"
            PhoneOverlay.Doing.Reading -> "Reading"
            PhoneOverlay.Doing.Tapping -> "Tapping"
            PhoneOverlay.Doing.Typing -> "Typing"
            PhoneOverlay.Doing.Scrolling -> "Scroll"
            PhoneOverlay.Doing.Opening -> "Opening"
            PhoneOverlay.Doing.Waiting -> "Waiting"
            PhoneOverlay.Doing.Reconnecting -> "Offline"
        }

        fun icon(doing: PhoneOverlay.Doing): Int = when (doing) {
            PhoneOverlay.Doing.Shot -> R.drawable.ic_phone_shot
            PhoneOverlay.Doing.Reading, PhoneOverlay.Doing.Waiting, PhoneOverlay.Doing.Idle,
            PhoneOverlay.Doing.Reconnecting -> R.drawable.ic_phone_read
            else -> R.drawable.ic_phone_act
        }
    }
}

/** The Live Update's Stop. */
class PhoneStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        PhoneControl.stop()
    }
}
