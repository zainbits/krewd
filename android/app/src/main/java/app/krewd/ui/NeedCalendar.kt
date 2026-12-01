package app.krewd.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.krewd.data.NeedItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.Instant

/*
 * Calendar on a Needs you card. Krewd never writes to a calendar: it opens the phone's calendar app with a new event
 * filled in, and the owner saves it there or not. The event's notes end with a "From Krewd · card <id>" line.
 *
 * With the calendar permission (asked once, the first time Calendar is tapped) Krewd looks for those lines whenever
 * the app comes back: a card whose event it finds is marked "in calendar" and snoozed until the event starts (the
 * server's `calendar` action); a moved event moves both; a deleted one (of a card this phone opened the calendar for)
 * clears them. Without the permission the card asks "Added to calendar?" after the calendar app closes.
 */

/** The line in an event's notes that ties it to its card. */
internal fun calendarMarker(id: String): String = "From Krewd · card " + id.take(8)

private val MARKER = Regex("From Krewd · card ([0-9a-fA-F]{8})")

/** The card ids (first 8 characters) that the event notes [description] belong to, if any. */
internal fun markedCard(description: String?): String? = description?.let { MARKER.find(it)?.groupValues?.get(1)?.lowercase() }

/** Where the new event starts: 30 minutes before the card is due, or else the next full hour. */
internal fun calendarStart(item: NeedItem, now: Instant = Instant.now()): Instant =
    item.dueAt?.minusSeconds(30 * 60)?.takeIf { it.isAfter(now) }
        ?: Instant.ofEpochSecond((now.epochSecond / 3600 + 1) * 3600)

/** What the phone keeps for it: cards this phone opened the calendar for, the one waiting for "Added?". */
private class CalendarStore(context: Context) {
    private val prefs = context.getSharedPreferences("krewd_needs_calendar", Context.MODE_PRIVATE)

    var permissionAsked: Boolean
        get() = prefs.getBoolean("asked", false)
        set(value) = prefs.edit().putBoolean("asked", value).apply()

    /** Card id to the event start it was opened with. */
    fun tracked(): Map<String, Long> = prefs.getStringSet("tracked", emptySet())!!.mapNotNull {
        val (id, at) = it.split('=', limit = 2).takeIf { p -> p.size == 2 } ?: return@mapNotNull null
        at.toLongOrNull()?.let { ms -> id to ms }
    }.toMap()

    fun track(id: String, start: Instant) = saveTracked(tracked() + (id to start.toEpochMilli()))

    fun untrack(ids: Collection<String>) = saveTracked(tracked() - ids.toSet())

    private fun saveTracked(map: Map<String, Long>) =
        prefs.edit().putStringSet("tracked", map.map { (id, at) -> "$id=$at" }.toSet()).apply()

    /** The card the calendar app was just opened for (without the permission), until the owner answers. */
    var waiting: String?
        get() = prefs.getString("waiting", null)
        set(value) = prefs.edit().putString("waiting", value).apply()
}

private fun canRead(context: Context) = context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

/**
 * The events in the phone's calendars that carry a card's line: card id (first 8 characters) to the event's start
 * (the soonest still to come, else the latest). Null when the calendar cannot be read.
 */
private fun markedEvents(context: Context): Map<String, Instant>? = try {
    val since = Instant.now().minusSeconds(60L * 24 * 3600).toEpochMilli()
    context.contentResolver.query(
        CalendarContract.Events.CONTENT_URI,
        arrayOf(CalendarContract.Events.DESCRIPTION, CalendarContract.Events.DTSTART),
        "${CalendarContract.Events.DELETED} = 0 AND ${CalendarContract.Events.DESCRIPTION} LIKE ? AND ${CalendarContract.Events.DTSTART} >= ?",
        arrayOf("%From Krewd · card %", since.toString()),
        null,
    )?.use { cursor ->
        val now = System.currentTimeMillis()
        val found = HashMap<String, Long>()
        while (cursor.moveToNext()) {
            val id = markedCard(cursor.getString(0)) ?: continue
            val start = cursor.getLong(1)
            val old = found[id]
            // Prefer an event still to come (the soonest), else the latest one.
            found[id] = when {
                old == null -> start
                (start >= now) != (old >= now) -> if (start >= now) start else old
                start >= now -> minOf(start, old)
                else -> maxOf(start, old)
            }
        }
        found.mapValues { Instant.ofEpochMilli(it.value) }
    }
} catch (e: SecurityException) {
    Log.w("Krewd", "reading the calendar was refused", e)
    null
} catch (e: IllegalArgumentException) {
    Log.w("Krewd", "the calendar could not be read", e)
    null
}

private fun openCalendar(context: Context, item: NeedItem, start: Instant): Boolean {
    val notes = listOfNotNull(item.source.ifBlank { null }, item.link?.takeUnless { it.startsWith("krewd:") }, calendarMarker(item.id))
    val intent = Intent(Intent.ACTION_INSERT)
        .setData(CalendarContract.Events.CONTENT_URI)
        .putExtra(CalendarContract.Events.TITLE, item.title)
        .putExtra(CalendarContract.Events.DESCRIPTION, notes.joinToString("\n"))
        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start.toEpochMilli())
        .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, start.toEpochMilli() + 30 * 60_000)
    return runCatching { context.startActivity(intent) }.onFailure {
        Log.w("Krewd", "no calendar app for card ${item.id}", it)
        Toast.makeText(context, "No calendar app to add it to", Toast.LENGTH_SHORT).show()
    }.isSuccess
}

/** The Calendar action on the cards, and the "Added to calendar?" question; see the top of this file. */
@Stable
class NeedCalendar internal constructor(
    private val addImpl: (NeedItem) -> Unit,
    private val answerImpl: (NeedItem, Boolean) -> Unit,
    waitingState: () -> String?,
) {
    private val waitingOf = waitingState

    /** The card asking "Added to calendar?" (no permission, the calendar app was opened for it). */
    val waiting: String? get() = waitingOf()

    fun add(item: NeedItem) = addImpl(item)

    fun answer(item: NeedItem, added: Boolean) = answerImpl(item, added)
}

/**
 * @param needs the open cards.
 * @param onCalendar the card is in the calendar with its event at this start (null: its event is gone).
 */
@Composable
fun rememberNeedCalendar(needs: List<NeedItem>, onCalendar: (NeedItem, Instant?) -> Unit): NeedCalendar {
    val context = LocalContext.current
    val store = remember { CalendarStore(context) }
    val currentNeeds by rememberUpdatedState(needs)
    val report by rememberUpdatedState(onCalendar)
    var waiting by remember { mutableStateOf(store.waiting) }
    var resumed by remember { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf<NeedItem?>(null) }

    fun launch(item: NeedItem) {
        val start = calendarStart(item)
        if (!openCalendar(context, item, start)) return
        store.track(item.id, start)
        if (!canRead(context)) {
            store.waiting = item.id
            waiting = item.id
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        pending?.let(::launch)
        pending = null
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumed++ }

    // Each time the app comes back (and when the cards change): find the cards' events and bring the marks in step.
    val ids = needs.map { it.id }.toSet()
    LaunchedEffect(resumed, ids) {
        if (!canRead(context)) return@LaunchedEffect
        // The calendar app may still be saving as Krewd comes back: look again a moment later.
        repeat(2) { pass ->
            if (pass == 1) delay(3_000)
            val found = withContext(Dispatchers.IO) { markedEvents(context) } ?: return@LaunchedEffect
            val tracked = store.tracked()
            val gone = mutableListOf<String>()
            for (item in currentNeeds) {
                val at = found[item.id.take(8).lowercase()]
                when {
                    at != null && at != item.calendarAt -> report(item, at)
                    at == null && item.calendarAt != null && item.id in tracked && pass == 1 -> {
                        report(item, null)
                        gone += item.id
                    }
                }
            }
            // Forget cards that closed, and events that are gone.
            store.untrack(gone + tracked.keys.filter { id -> currentNeeds.none { it.id == id } })
        }
        if (waiting != null) {
            store.waiting = null
            waiting = null
        }
    }

    return remember(store) {
        NeedCalendar(
            addImpl = { item ->
                if (!canRead(context) && !store.permissionAsked) {
                    store.permissionAsked = true
                    pending = item
                    permission.launch(Manifest.permission.READ_CALENDAR)
                } else {
                    launch(item)
                }
            },
            answerImpl = { item, added ->
                if (added) report(item, Instant.ofEpochMilli(store.tracked()[item.id] ?: calendarStart(item).toEpochMilli()))
                if (!added) store.untrack(listOf(item.id))
                store.waiting = null
                waiting = null
            },
            waitingState = { waiting },
        )
    }
}
