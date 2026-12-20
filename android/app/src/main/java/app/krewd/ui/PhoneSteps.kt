package app.krewd.ui

/**
 * Phone control steps in the chat (`krewd phone ...` commands, see the server's phone.py): which kind each is and
 * how its line reads. A screen read (the screen as text) and a screenshot (a picture left the phone) are told apart
 * everywhere, so the owner always sees which one the agent used: in the work row's strip (a hollow tick for a read,
 * a lavender one for a screenshot), in its summary and on each step.
 */
internal enum class PhoneStepKind { Read, Shot, Act }

private val PHONE = Regex("""(?:^|[\s;&|(])krewd\s+phone\s+([a-z]+)([^\n;&|]*)""")

/** The `krewd phone` sub-command and its arguments in a shell command, or null when it is not one. */
internal fun phoneCommand(command: String?): Pair<String, String>? {
    if (command == null || !command.contains("krewd") || !command.contains("phone")) return null
    val m = PHONE.find(command) ?: return null
    return m.groupValues[1] to m.groupValues[2].trim()
}

/**
 * A step's kind from every `krewd phone` command in it (agents chain them: `tap 5; wait; screen`): a screenshot
 * anywhere makes it a screenshot, so one is never shown as a read; only reads make it a read; else an action.
 */
internal fun phoneKind(command: String?): PhoneStepKind? {
    if (command == null || !command.contains("krewd") || !command.contains("phone")) return null
    val subs = PHONE.findAll(command).map { it.groupValues[1] }.toList()
    return when {
        subs.isEmpty() -> null
        "shot" in subs -> PhoneStepKind.Shot
        subs.all { it == "screen" } -> PhoneStepKind.Read
        else -> PhoneStepKind.Act
    }
}

private fun arg(rest: String): String = rest.split(Regex("\\s+")).firstOrNull { it.isNotBlank() && !it.startsWith("-") }.orEmpty()

private fun unquote(text: String): String = text.trim().removeSurrounding("\"").removeSurrounding("'")

/**
 * A step's line: what the phone said it did when it did it ("Tapped [5] Item \"Mom\""), else what was asked
 * ("Tap [5]"); a screen read names the app and how much it saw ("Read screen · WhatsApp · 18 elements").
 */
internal fun phoneLine(command: String, output: String?, ok: Boolean): String {
    val (sub, rest) = phoneCommand(command) ?: return command
    if (sub != "shot" && phoneKind(command) == PhoneStepKind.Shot) return "Screenshot · with other phone steps"
    val first = output?.trim()?.lineSequence()?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    return when (sub) {
        "screen" -> {
            val changes = rest.contains("--changes")
            val seen = first?.takeIf { ok && it.startsWith("Screen: ") }?.removePrefix("Screen: ")?.let { head ->
                val parts = head.split(" · ")
                val app = parts.firstOrNull()?.substringBefore(" (")?.trim()
                listOfNotNull(app, parts.getOrNull(1)).joinToString(" · ")
            }
            listOfNotNull("Read screen", seen, if (changes) "changes only" else null).joinToString(" · ")
        }
        "shot" -> "Screenshot"
        "start" -> "Ask to use the phone"
        "stop" -> "Stop using the phone"
        "status" -> "Phone status"
        else -> first?.takeIf { ok } ?: when (sub) {
            "tap" -> "Tap ${rest.trim().let { if (it.contains(' ')) "at $it" else "[$it]" }}"
            "long" -> "Long-press ${rest.trim().let { if (it.contains(' ')) "at $it" else "[$it]" }}"
            "type" -> Regex("--into\\s+(\\d+)").find(rest)?.let { "Type into [${it.groupValues[1]}]" } ?: "Type"
            "scroll" -> "Scroll ${arg(rest)}"
            "swipe" -> "Swipe"
            "open" -> "Open ${unquote(rest.substringBefore(" --"))}"
            "apps" -> "List apps"
            "wait" -> "Wait for the screen"
            "back" -> "Back"
            "home" -> "Home"
            "recents" -> "Recent apps"
            "notifications" -> "Notifications"
            "enter" -> "Keyboard action key"
            else -> "Phone $sub"
        }
    }
}
