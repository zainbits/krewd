package app.krewd.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.annotation.DrawableRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Stable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.krewd.LocalKrewdColors
import app.krewd.R
import app.krewd.data.AlertLevel
import app.krewd.data.NeedItem
import app.krewd.data.PushState
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// The Needs you cards on the Krewd tab (server alerts.py: `krewd needs add`), and the one-time alert setup.

/** "due in 1 h 20 min", "due in 12 min", "overdue 5 min", "due Tue 19:00"; null without a due time. */
fun dueText(due: Instant?, now: Instant): String? {
    due ?: return null
    val left = Duration.between(now, due)
    val minutes = left.toMinutes()
    return when {
        minutes < -60 * 24 -> "overdue since " + whenShort(due)
        minutes < -60 -> "overdue ${-minutes / 60} h ${-minutes % 60} min"
        minutes < 0 -> "overdue ${-minutes} min"
        minutes < 1 -> "due now"
        minutes < 60 -> "due in $minutes min"
        minutes < 24 * 60 -> "due in ${minutes / 60} h" + if (minutes % 60 != 0L) " ${minutes % 60} min" else ""
        else -> "due " + whenShort(due)
    }
}

private fun whenShort(at: Instant): String {
    val local = at.atZone(ZoneId.systemDefault())
    val today = LocalDate.now()
    val day = when (local.toLocalDate()) {
        today -> "today"
        today.plusDays(1) -> "tomorrow"
        else -> local.format(DateTimeFormatter.ofPattern("EEE d MMM"))
    }
    return day + " " + local.format(DateTimeFormatter.ofPattern("HH:mm"))
}

/** What the Needs you cards do, from the Krewd tab. */
class NeedHandlers(
    val open: (NeedItem) -> Unit,
    val done: (NeedItem) -> Unit,
    val dismiss: (NeedItem) -> Unit,
    val snooze: (NeedItem, Instant) -> Unit,
    /** A snoozed card back now. */
    val wake: (NeedItem) -> Unit,
    val calendar: NeedCalendar,
)

/**
 * One open Needs you card: where from, the countdown, the title, its calendar mark and Done. Swipe it left for
 * Snooze, Calendar and Dismiss (a long press opens the same as a sheet); after the calendar app it may ask "Added to
 * calendar?". Tapping it opens its link, or slides an open swipe back.
 */
@Composable
fun NeedItemCard(
    item: NeedItem,
    now: Instant,
    shape: RoundedCornerShape,
    corner: Dp,
    flash: Boolean,
    handlers: NeedHandlers,
    swipe: NeedSwipe,
) {
    val colors = MaterialTheme.colorScheme
    val krewd = LocalKrewdColors.current
    val due = dueText(item.dueAt, now)
    val late = item.dueAt?.isBefore(now) == true
    val soon = item.dueAt?.let { Duration.between(now, it).toMinutes() in 0..60 } == true
    val accent = when {
        item.level == AlertLevel.CRITICAL || late -> colors.error
        item.level == AlertLevel.URGENT || soon -> krewd.needs
        else -> colors.onSurfaceVariant
    }
    val fill by animateColorAsState(if (flash) krewd.needsContainer else colors.surfaceContainer, label = "needs-flash")
    var sheet by remember { mutableStateOf<NeedSheet?>(null) }
    LiquidSwipeActions(
        actions = listOf(
            SwipeAction("Dismiss", R.drawable.ic_ph_dismiss_24, colors.error) { close -> close(); handlers.dismiss(item) },
            SwipeAction("Calendar", R.drawable.ic_ph_calendar_plus_24, colors.primary) { close -> close(); handlers.calendar.add(item) },
            SwipeAction("Snooze", R.drawable.ic_ph_snooze_24, krewd.needs) { close -> close(); sheet = NeedSheet.SNOOZE },
        ),
        cardColor = fill,
        cardCorner = corner,
        showLabels = true,
        shut = swipe.shouldShut(item.id),
        peek = swipe.peekAt == item.id,
        onPeeked = swipe::peeked,
        onOpenChange = { open -> swipe.opened(item.id, open) },
    ) { open, close ->
        HoldSurface(shape, fill, if (item.level == AlertLevel.CRITICAL || item.level == AlertLevel.URGENT) BorderStroke(1.dp, accent.copy(alpha = 0.6f)) else null,
            onClick = { if (open) close() else handlers.open(item) },
            onLongClick = { close(); sheet = NeedSheet.ACTIONS },
        ) {
            Column(Modifier.padding(start = 18.dp, end = 14.dp, top = 14.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(painterResource(R.drawable.ic_ph_clock_24), contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
                    Text(
                        listOfNotNull(levelWord(item.level), item.source.ifBlank { null }).joinToString(" · "),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    due?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = accent, fontWeight = FontWeight.SemiBold) }
                }
                Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (handlers.calendar.waiting == item.id) {
                    CalendarQuestion(onAnswer = { added -> handlers.calendar.answer(item, added) })
                }
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { item.calendarAt?.let { CalendarTag(it) } }
                    Button(onClick = { handlers.done(item) }, colors = ButtonDefaults.buttonColors(containerColor = krewd.needs, contentColor = krewd.onNeeds)) {
                        Text("Done", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
    sheet?.let { NeedActionsSheet(item, it, now, snoozed = false, handlers) { sheet = null } }
}

/**
 * A snoozed card, folded to one line under "Snoozed": its title and when it comes back. Swipe it left for Wake,
 * Done and Dismiss (or long-press); a tap opens its link.
 */
@Composable
fun SnoozedNeedRow(item: NeedItem, now: Instant, shape: RoundedCornerShape, corner: Dp, handlers: NeedHandlers, swipe: NeedSwipe) {
    val colors = MaterialTheme.colorScheme
    val krewd = LocalKrewdColors.current
    var sheet by remember { mutableStateOf<NeedSheet?>(null) }
    val back = item.snoozedUntil?.let { "back " + whenShort(it).removePrefix("today ") }
    LiquidSwipeActions(
        actions = listOf(
            SwipeAction("Dismiss", R.drawable.ic_ph_dismiss_24, colors.error) { close -> close(); handlers.dismiss(item) },
            SwipeAction("Done", R.drawable.ic_ph_check_24, krewd.ok) { close -> close(); handlers.done(item) },
            SwipeAction("Wake", R.drawable.ic_ph_wake_24, krewd.needs) { close -> close(); handlers.wake(item) },
        ),
        cardColor = colors.surfaceContainerLow,
        cardCorner = corner,
        showLabels = true,
        shut = swipe.shouldShut(item.id),
        onOpenChange = { open -> swipe.opened(item.id, open) },
    ) { open, close ->
        HoldSurface(shape, colors.surfaceContainerLow, null,
            onClick = { if (open) close() else handlers.open(item) },
            onLongClick = { close(); sheet = NeedSheet.ACTIONS },
        ) {
            Row(Modifier.padding(start = 18.dp, end = 16.dp, top = 16.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(
                    painterResource(if (item.calendarAt != null && item.snoozedUntil == item.calendarAt) R.drawable.ic_ph_calendar_check_24 else R.drawable.ic_ph_snooze_24),
                    contentDescription = null, tint = colors.outline, modifier = Modifier.size(18.dp),
                )
                Text(item.title, style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                back?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = colors.outline) }
            }
        }
    }
    sheet?.let { NeedActionsSheet(item, it, now, snoozed = true, handlers) { sheet = null } }
}

/** "Snoozed (2)": opens and folds the snoozed cards. */
@Composable
fun SnoozedFold(count: Int, expanded: Boolean, onToggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onToggle, shape = RoundedCornerShape(50), color = Color.Transparent, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(painterResource(R.drawable.ic_ph_snooze_24), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
            Text("Snoozed ($count)", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
            Icon(
                painterResource(R.drawable.ic_ph_caret_down_24),
                contentDescription = if (expanded) "Fold" else "Show",
                tint = colors.onSurfaceVariant,
                modifier = Modifier.size(20.dp).rotate(if (expanded) 180f else 0f),
            )
        }
    }
}

/** The surface of a card or row: a tap and a long press (with a haptic), the ripple clipped to its shape. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HoldSurface(
    shape: RoundedCornerShape,
    color: Color,
    border: BorderStroke?,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    holdLabel: String = "More actions",
    content: @Composable () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    Surface(shape = shape, color = color, border = border, modifier = modifier.fillMaxWidth()) {
        Box(
            Modifier
                .clip(shape)
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = onLongClick?.let { { haptics.performHapticFeedback(HapticFeedbackType.LongPress); it() } },
                    onLongClickLabel = holdLabel.takeIf { onLongClick != null },
                ),
        ) { content() }
    }
}

@Composable
private fun CalendarTag(at: Instant) {
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(painterResource(R.drawable.ic_ph_calendar_check_24), contentDescription = null, tint = colors.primary, modifier = Modifier.size(16.dp))
        Text("In calendar · " + whenShort(at).removePrefix("today "), style = MaterialTheme.typography.labelMedium, color = colors.primary)
    }
}

@Composable
private fun CalendarQuestion(onAnswer: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(14.dp), color = colors.surfaceContainerHighest, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_ph_calendar_plus_24), contentDescription = null, tint = colors.primary, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text("Added to calendar?", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { onAnswer(false) }) { Text("No") }
            TextButton(onClick = { onAnswer(true) }) { Text("Yes", fontWeight = FontWeight.SemiBold) }
        }
    }
}

private enum class NeedSheet { ACTIONS, SNOOZE }

/** A long press (every action of the card) or Snooze (the times). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NeedActionsSheet(item: NeedItem, start: NeedSheet, now: Instant, snoozed: Boolean, handlers: NeedHandlers, onClose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var page by remember { mutableStateOf(start) }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 24.dp)) {
            Text(
                if (page == NeedSheet.SNOOZE) "Snooze until" else item.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
            )
            if (page == NeedSheet.SNOOZE) {
                snoozeChoices(now, item.dueAt).forEach { (label, until) ->
                    SheetRow(R.drawable.ic_ph_snooze_24, label) { onClose(); handlers.snooze(item, until) }
                }
            } else {
                if (snoozed) SheetRow(R.drawable.ic_ph_wake_24, "Wake now") { onClose(); handlers.wake(item) }
                SheetRow(R.drawable.ic_ph_check_24, "Done") { onClose(); handlers.done(item) }
                SheetRow(R.drawable.ic_ph_snooze_24, if (snoozed) "Snooze longer" else "Snooze") { page = NeedSheet.SNOOZE }
                SheetRow(R.drawable.ic_ph_calendar_plus_24, if (item.calendarAt != null) "Add to calendar again" else "Add to calendar") { onClose(); handlers.calendar.add(item) }
                SheetRow(R.drawable.ic_ph_dismiss_24, "Dismiss", colors.error) { onClose(); handlers.dismiss(item) }
            }
        }
    }
}

@Composable
internal fun SheetRow(
    @DrawableRes icon: Int, label: String, tint: Color = MaterialTheme.colorScheme.onSurface,
    /** Small, at the end of the line: a count, a name. */
    end: String? = null,
    checked: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(onClick = onClick, shape = RoundedCornerShape(14.dp), color = Color.Transparent, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(painterResource(icon), contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
            Text(label, style = MaterialTheme.typography.bodyLarge, color = tint, modifier = Modifier.weight(1f))
            end?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 140.dp)) }
            if (checked) Icon(painterResource(R.drawable.ic_ph_check_24), contentDescription = "Chosen", tint = tint, modifier = Modifier.size(20.dp))
        }
    }
}

/**
 * Which card's swipe is open (only one at a time), and the one-time hint: the first card slides open a little and
 * back, once per install.
 */
@Stable
class NeedSwipe internal constructor(private val prefs: android.content.SharedPreferences) {
    var openId by mutableStateOf<String?>(null)
        private set
    var peekAt by mutableStateOf<String?>(null)
        private set

    fun shouldShut(id: String): Boolean = openId != null && openId != id

    fun opened(id: String, open: Boolean) {
        if (open) {
            openId = id
            if (!prefs.getBoolean(HINT, false)) prefs.edit().putBoolean(HINT, true).apply()
        } else if (openId == id) {
            openId = null
        }
    }

    /** Called with the first open card: it peeks once if the owner has never swiped one. */
    fun offerHint(id: String?) {
        if (id != null && peekAt == null && !prefs.getBoolean(HINT, false)) peekAt = id
    }

    fun peeked() {
        prefs.edit().putBoolean(HINT, true).apply()
        peekAt = ""
    }

    private companion object {
        const val HINT = "needs_swipe_hint_shown"
    }
}

@Composable
fun rememberNeedSwipe(): NeedSwipe {
    val context = LocalContext.current
    return remember { NeedSwipe(context.getSharedPreferences("krewd_ui", Context.MODE_PRIVATE)) }
}

/** The bar after Done or Dismiss: "Marked done · Undo". */
@Composable
fun NeedUndoBar(title: String, action: String, onUndo: () -> Unit, modifier: Modifier = Modifier) =
    UndoBar((if (action == "done") "Marked done: " else "Dismissed: ") + title, onUndo, modifier)

/** What was just done, with Undo; [lines]: how much of it may show. */
@Composable
fun UndoBar(text: String, onUndo: () -> Unit, modifier: Modifier = Modifier, lines: Int = 1) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(18.dp), color = colors.inverseSurface, shadowElevation = 6.dp, modifier = modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 18.dp, end = 6.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inverseOnSurface,
                maxLines = lines,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onUndo) { Text("Undo", color = colors.inversePrimary, fontWeight = FontWeight.SemiBold) }
        }
    }
}

private fun levelWord(level: String): String? = when (level) {
    AlertLevel.CRITICAL -> "Alarm"
    AlertLevel.URGENT -> "Urgent"
    else -> null
}

/** 15 minutes, an hour, 3 hours, this evening (18:00) and tomorrow 09:00; never past a due time an hour away. */
private fun snoozeChoices(now: Instant, due: Instant?): List<Pair<String, Instant>> {
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val evening = today.atTime(LocalTime.of(18, 0)).atZone(zone).toInstant()
    val tomorrow = today.plusDays(1).atTime(LocalTime.of(9, 0)).atZone(zone).toInstant()
    return buildList {
        add("15 minutes" to now.plusSeconds(15 * 60))
        add("1 hour" to now.plusSeconds(3600))
        add("3 hours" to now.plusSeconds(3 * 3600))
        if (evening.isAfter(now.plusSeconds(3600))) add("This evening, 18:00" to evening)
        add("Tomorrow, 09:00" to tomorrow)
    }.filter { (_, until) -> due == null || !until.isAfter(due) || due.isBefore(now) }.ifEmpty { listOf("15 minutes" to now.plusSeconds(15 * 60)) }
}

/** What the phone allows for Krewd's alerts, checked again whenever the app comes back to the front. */
data class AlertPermissions(val notifications: Boolean, val fullScreen: Boolean) {
    val complete: Boolean get() = notifications && fullScreen

    companion object {
        fun of(context: Context): AlertPermissions {
            val manager = context.getSystemService(NotificationManager::class.java)
            return AlertPermissions(
                notifications = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
                    manager.areNotificationsEnabled(),
                fullScreen = manager.canUseFullScreenIntent(),
            )
        }
    }
}

@Composable
fun rememberAlertPermissions(): AlertPermissions {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    return remember(tick) { AlertPermissions.of(context) }
}

fun openNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

fun openFullScreenSettings(context: Context) {
    val intent = Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${context.packageName}"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }.onFailure { openNotificationSettings(context) }
}

/**
 * The one-time alert setup, step by step: notifications on, then full-screen alarms (for Critical alerts over the lock
 * screen), then whether push reaches this phone, and test alerts for each level. Do Not Disturb is left to the
 * owner: alarms wait while it is on.
 */
@Composable
fun AlertSetup(permissions: AlertPermissions, push: PushState, online: Boolean, onTest: (String) -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SetupStep(
            1, "Notifications", permissions.notifications,
            if (permissions.notifications) "On" else "Off: Krewd cannot tell you anything while it is closed",
            "Turn on",
        ) { openNotificationSettings(context) }
        SetupStep(
            2, "Full-screen alarms", permissions.fullScreen,
            if (permissions.fullScreen) "On: a Critical alert opens over the lock screen" else "Off: a Critical alert only rings as a notification",
            "Allow",
        ) { openFullScreenSettings(context) }
        val pushText = when {
            !push.built -> "This build has no push (${push.provider}): alerts come only while Krewd is open"
            push.active -> "On: ${push.provider}" + (push.project?.let { " ($it)" } ?: "")
            push.registered && push.serverKey == false -> "Bottle has no FCM key yet: alerts come only while Krewd is open"
            push.error != null -> "Not working: ${push.error}"
            else -> "Connecting…"
        }
        SetupStep(3, "Push from Bottle", push.active, pushText, null) {}
        Text(
            "Do Not Disturb is up to you: alarms and urgent alerts stay silent while it is on, and wait in the notifications.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        Text("Send a test", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(AlertLevel.ACTION to "Action", AlertLevel.URGENT to "Urgent", AlertLevel.CRITICAL to "Critical").forEach { (level, label) ->
                OutlinedButton(onClick = { onTest(level) }, enabled = online) { Text(label) }
            }
        }
        Text(
            "Critical alarms ring only for routines you mark \"Alarm if a run fails\" (a routine's page). Agents can ask for at most Urgent.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun SetupStep(n: Int, title: String, done: Boolean, detail: String, action: String?, onAction: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val krewd = LocalKrewdColors.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(shape = RoundedCornerShape(50), color = if (done) krewd.ok.copy(alpha = 0.18f) else colors.surfaceContainerHighest, modifier = Modifier.size(28.dp)) {
            Box(contentAlignment = Alignment.Center) {
                if (done) Icon(painterResource(R.drawable.ic_check_24), contentDescription = "Done", tint = krewd.ok, modifier = Modifier.size(16.dp))
                else Text(n.toString(), style = MaterialTheme.typography.labelLarge)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        if (!done && action != null) FilledTonalButton(onClick = onAction) { Text(action) }
    }
}

/** On the Krewd tab until the setup is done: one line that opens it. */
@Composable
fun AlertSetupBanner(onOpen: () -> Unit) {
    val krewd = LocalKrewdColors.current
    Surface(onClick = onOpen, shape = RoundedCornerShape(20.dp), color = krewd.needsContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(painterResource(R.drawable.ic_notification), contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(20.dp))
            Column(Modifier.weight(1f)) {
                Text("Set up alerts", style = MaterialTheme.typography.titleSmall)
                Text("Allow notifications and full-screen alarms, so nothing that needs you is missed", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(painterResource(R.drawable.ic_chevron_right_24), contentDescription = null, modifier = Modifier.size(18.dp))
        }
    }
}

/** At the top of the Krewd tab while a Critical alarm rings (or waits out Do Not Disturb): what it is, and Got it,
 *  the only thing that stops it. Open chat looks at its chat and leaves it ringing. */
@Composable
fun RingingAlarmCard(alarm: app.krewd.data.AlertInfo, quiet: Boolean, onGotIt: () -> Unit, onOpenChat: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(24.dp), color = colors.errorContainer, modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        Column(Modifier.padding(start = 18.dp, end = 16.dp, top = 14.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(painterResource(R.drawable.ic_notification), contentDescription = null, tint = colors.error, modifier = Modifier.size(20.dp))
                Text(if (quiet) "Alarm (held by Do Not Disturb)" else "Alarm ringing", style = MaterialTheme.typography.labelLarge, color = colors.onErrorContainer, fontWeight = FontWeight.SemiBold)
            }
            Text(alarm.title, style = MaterialTheme.typography.titleMedium, color = colors.onErrorContainer)
            if (alarm.body.isNotBlank()) Text(alarm.body, style = MaterialTheme.typography.bodyMedium, color = colors.onErrorContainer.copy(alpha = 0.85f))
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                onOpenChat?.let { TextButton(onClick = it) { Text("Open chat", color = colors.onErrorContainer) } }
                Button(onClick = onGotIt, colors = ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError)) {
                    Text("Got it", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
