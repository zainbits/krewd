package app.krewd.data

import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/*
 * What stands under each message (ui/MessageFoot.kt): when it was sent, in the words people use, and what its copy
 * button copies. The web's lib/message.ts has the same rules and test cases: change both.
 */

private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
private val DAY = DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.ENGLISH)
private val DAY_OF_YEAR = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.ENGLISH)

/** An event's `created_at`; null when it is missing or not a time. */
fun messageInstant(iso: String?): Instant? = iso?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }

/** "just now", "14:32", "Yesterday 09:10", "24 Dec, 18:05", "24 Dec 2025, 18:05". */
fun messageTime(at: Instant, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String {
    // Also a little ahead of this phone's clock: the time is the server's.
    if (Duration.between(at, now).abs() < Duration.ofMinutes(1)) return "just now"
    val local = at.atZone(zone)
    val today = now.atZone(zone).toLocalDate()
    return when {
        local.toLocalDate() == today -> local.format(TIME)
        local.toLocalDate() == today.minusDays(1) -> "Yesterday " + local.format(TIME)
        local.year == today.year -> local.format(DAY)
        else -> local.format(DAY_OF_YEAR)
    }
}

/** How long [messageTime]'s words stay as they are: "just now" for its minute, the others until midnight. */
fun messageTimeHolds(at: Instant, now: Instant, zone: ZoneId = ZoneId.systemDefault()): Duration {
    val minute = Duration.between(now, at.plusSeconds(60))
    if (Duration.between(at, now).abs() < Duration.ofMinutes(1)) return minute.coerceAtLeast(Duration.ofSeconds(1))
    val midnight = now.atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant()
    return Duration.between(now, midnight).plus(1, ChronoUnit.SECONDS)
}

/**
 * A sent message as text: its margin notes first (the quoted words, then the note), then what was typed, with names in
 * place of the files and chats in it. "" when it holds only files.
 */
fun sentText(item: UserItem): String {
    val names = item.attachments.map { it.name }
    fun plain(text: String) = Refs.plain(text, names, item.chats).trim()
    val notes = item.notes.map { n ->
        (n.quote.trim().lines().map { "> $it" } + plain(n.note)).filter { it.isNotEmpty() }.joinToString("\n")
    }
    return (notes + plain(item.text)).filter { it.isNotEmpty() }.joinToString("\n\n")
}
