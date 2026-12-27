package app.krewd.data

import org.json.JSONObject
import java.time.OffsetDateTime

/**
 * How Home groups the chats: Pinned and the projects are one group of rows that open, between Unread and Today, and
 * every chat shows in one place only. The web has the same in `lib/projects.ts`, with the same test cases: keep the
 * two alike.
 */

/** One list for the chats and the board's cards (server projects.py), the one used last first. */
data class Project(val id: String, val name: String) {
    companion object {
        fun from(o: JSONObject) = Project(o.optString("id"), o.optString("name"))
    }
}

/** The key of Pinned among the open rows; a project's is its id. */
const val PINNED_ROW = "*pinned"

/** Chats an opened row shows before "Show N more". */
const val PROJECT_SHOWN = 5

/** A project's row on Home. */
data class HomeProject(
    val project: Project,
    /** Those listed in it: its pinned chats first, then newest first. */
    val chats: List<SessionInfo>,
    /** Its chats that show further up instead, in the order they stand there: needing the owner, working, unread. */
    val above: List<SessionInfo>,
    val working: Int,
    val unread: Int,
) {
    val count: Int get() = chats.size + above.size

    /** "1 working and 2 unread": what the line in an open project says of its chats further up. */
    val aboveWords: String get() = listOfNotNull(if (working > 0) "$working working" else null, if (unread > 0) "$unread unread" else null).joinToString(" and ")
}

data class HomeGroups(
    val working: List<SessionInfo>,
    val unread: List<SessionInfo>,
    val pinned: List<SessionInfo>,
    val projects: List<HomeProject>,
    val today: List<SessionInfo>,
    val earlier: List<SessionInfo>,
)

private fun at(s: SessionInfo): Long = runCatching { OffsetDateTime.parse(s.updatedAt).toInstant().toEpochMilli() }.getOrDefault(0L)

/** The project a chat is in; null when it has none, or one that was deleted. */
fun projectOf(s: SessionInfo, projects: List<Project>?): Project? = s.projectId?.let { id -> projects?.firstOrNull { it.id == id } }

/** A routine's run has none (its next run may delete it), nor has the board manager's chat; null: an older server. */
fun canHaveProject(s: SessionInfo, projects: List<Project>?): Boolean = projects != null && !s.runChat && !s.manager

/**
 * [sessions]: every chat of the list. [needing]: the chats shown under Needs you (an OK they wait for): in no list
 * here, but their project counts them as working. [today]: whether a time is today.
 */
fun homeGroups(sessions: List<SessionInfo>, needing: Set<String>, projects: List<Project>?, today: (String) -> Boolean): HomeGroups {
    val times = sessions.associate { it.id to at(it) }
    val active = sessions.filter { !it.archived && !it.manager }.sortedByDescending { times[it.id] }
    val asks = active.filter { it.id in needing }
    val working = active.filter { it.isBusy && it.id !in needing }
    val others = active.filter { !it.isBusy && it.id !in needing }
    val (unread, rest) = others.partition { it.unread }
    val (inProject, loose) = rest.partition { projectOf(it, projects) != null }
    val rows = projects.orEmpty().mapNotNull { p ->
        fun mine(list: List<SessionInfo>) = list.filter { it.projectId == p.id }
        val (first, then) = mine(inProject).partition { it.pinned }
        val busy = mine(asks) + mine(working)
        val new = mine(unread)
        HomeProject(p, first + then, busy + new, busy.size, new.size).takeIf { it.count > 0 }
    }
    val (pinned, plain) = loose.partition { it.pinned }
    val (todays, earlier) = plain.partition { today(it.updatedAt) }
    return HomeGroups(
        working, unread, pinned,
        rows.sortedByDescending { r -> (r.chats + r.above).maxOf { times[it.id] ?: 0L } },
        todays, earlier,
    )
}

private fun key(name: String) = name.lowercase().filterNot { it.isWhitespace() }

/** The project a typed name already is, whatever its capitals or spaces (the server decides it the same way). */
fun namedProject(name: String, projects: List<Project>?): Project? = projects?.firstOrNull { key(it.name) == key(name) }

/** Every project for the sheet, with how many chats it has: those on Home in their order there, then the others. */
fun projectChoices(sessions: List<SessionInfo>, projects: List<Project>?): List<Pair<Project, Int>> {
    val home = homeGroups(sessions, emptySet(), projects) { true }.projects
    val there = home.mapTo(HashSet()) { it.project.id }
    return home.map { it.project to it.count } + projects.orEmpty().filter { it.id !in there }.map { it to 0 }
}
