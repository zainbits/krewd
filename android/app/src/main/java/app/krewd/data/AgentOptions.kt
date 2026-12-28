package app.krewd.data

// How the settings an agent advertises are sorted into controls (ui/AgentSettings.kt; the web app's lib/agentOptions.ts
// is the same). Nothing here knows a model's name.

private val ON = setOf("on", "enabled", "yes", "true")
private val OFF = setOf("off", "disabled", "no", "false", "default", "standard")
private fun ConfigChoice.says(words: Set<String>) = name.lowercase() in words || value.lowercase() in words

/** A setting with two choices, as a switch: what it says when on and when off. */
data class Toggle(val on: ConfigChoice, val off: ConfigChoice)

/** [option] as a switch, null unless it has two choices. Without a plain "off" the first choice is. */
fun toggleOf(option: ConfigOption): Toggle? {
    val choices = option.choices
    if (choices.size != 2) return null
    val off = choices.firstOrNull { it.says(OFF) } ?: choices.firstOrNull { !it.says(ON) } ?: choices[0]
    return Toggle(on = choices.first { it !== off }, off = off)
}

/** An agent's models: those to show, and the ones it also lists in a newer version. */
data class Models(val current: List<ConfigChoice>, val older: List<ConfigChoice>)

private val VERSION = Regex("""\d+(?:\.\d+)*""")
private val SPACES = Regex("""\s+""")
private fun versionOf(name: String): List<Int>? = VERSION.find(name)?.value?.split('.')?.map { it.toIntOrNull() ?: Int.MAX_VALUE }
private fun familyOf(name: String) = VERSION.replaceFirst(name, "").replace(SPACES, " ").trim().lowercase()
private fun isLess(a: List<Int>, b: List<Int>): Boolean {
    for (i in 0 until maxOf(a.size, b.size)) {
        val x = a.getOrElse(i) { 0 }
        val y = b.getOrElse(i) { 0 }
        if (x != y) return x < y
    }
    return false
}

/** The models in the agent's order, without those the list also has in a newer version ("Opus 5.5" next to "Opus 5.6"). */
fun splitModels(choices: List<ConfigChoice>): Models {
    val newest = HashMap<String, List<Int>>()
    for (c in choices) {
        val version = versionOf(c.name) ?: continue
        val best = newest[familyOf(c.name)]
        if (best == null || isLess(best, version)) newest[familyOf(c.name)] = version
    }
    val (older, current) = choices.partition { c -> versionOf(c.name)?.let { isLess(it, newest.getValue(familyOf(c.name))) } == true }
    return Models(current, older)
}

/** The id of the setting [withModes] makes; it is sent as the chat's mode, not as one of the agent's options. */
const val LEGACY_MODE = "krewd:mode"

/** [options], with the older ACP modes list as one more setting for an agent that offers only that. */
fun withModes(options: List<ConfigOption>, modes: List<ModeInfo>, current: String?): List<ConfigOption> =
    if (modes.isEmpty() || options.any { it.isMode }) options
    else options + ConfigOption(LEGACY_MODE, "Mode", null, "mode", current, modes.map { ConfigChoice(it.id, it.name, it.description) })
