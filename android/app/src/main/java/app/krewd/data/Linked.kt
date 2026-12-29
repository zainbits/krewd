package app.krewd.data

/** What a linked chat is doing for the chat it belongs to, most pressing first. */
enum class LinkState { NeedsYou, Working, Waiting, Replied, Quiet }

/** A chat that belongs to another one: its side session or sub-agent, or a chat it sent a message to. */
data class LinkedChat(val session: SessionInfo, val state: LinkState, /** Started from this chat; false: only owes it a reply. */ val child: Boolean)

/**
 * The chats linked to [chat] (its parent left out), the ones doing something first, then the newest. The web app has
 * the same in `web/src/lib/linked.ts`: keep the two alike.
 */
fun linkedChats(chat: SessionInfo, sessions: List<SessionInfo>): List<LinkedChat> =
    sessions.filter { it.id != chat.id && ((it.parentId == chat.id && !it.archived) || (it.id in chat.waitingOn && it.id != chat.parentId)) }
        .map { s ->
            val state = when {
                s.hasOwnerAction || s.pendingApprovals > 0 || s.status == "waiting" -> LinkState.NeedsYou
                s.status == "running" -> LinkState.Working
                s.id in chat.waitingOn -> LinkState.Waiting
                s.unread -> LinkState.Replied
                else -> LinkState.Quiet
            }
            LinkedChat(s, state, child = s.parentId == chat.id)
        }
        .sortedWith(compareBy<LinkedChat> { it.state }.thenByDescending { it.session.updatedAt })

/** What the pill over the message box says about the linked chats that do something: [title], then [status]. */
data class LinkedSummary(val chats: List<LinkedChat>, val title: String, val status: String, val state: LinkState) {
    /** Exactly one: its pill opens it. */
    val single: LinkedChat? get() = chats.singleOrNull()
}

/** Null while every linked chat is quiet: then there is no pill, and they are listed under This chat only. */
fun linkedSummary(linked: List<LinkedChat>): LinkedSummary? {
    val active = linked.filter { it.state != LinkState.Quiet }
    val first = active.firstOrNull() ?: return null
    val same = active.count { it.state == first.state }
    val word = when (first.state) {
        LinkState.NeedsYou -> if (active.size == 1) "needs you" else if (same == 1) "1 needs you" else "$same need you"
        LinkState.Working -> if (active.size == 1) "working" else "$same working"
        LinkState.Waiting -> if (active.size == 1) "waiting" else "$same waiting"
        else -> if (active.size == 1) "new reply" else if (same == 1) "1 new reply" else "$same new replies"
    }
    val title = when {
        active.size == 1 -> first.session.title
        active.all { it.child && it.session.returns } -> "${active.size} sub-agents"
        else -> "${active.size} linked chats"
    }
    return LinkedSummary(active, title, word, first.state)
}
