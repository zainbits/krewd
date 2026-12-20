package app.krewd.phone

import android.accessibilityservice.AccessibilityService
import android.content.pm.PackageManager
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * The phone's screen as text for an agent (`krewd phone screen`): every element worth acting on or reading,
 * numbered in reading order, indented under the element it sits in:
 *
 * ```
 * Screen: WhatsApp (com.whatsapp) · 18 elements · keyboard open
 * [1] Text "Mom"
 * [2] List (scrollable)
 *   [3] Item "Did you leave? · 7:42 pm"
 * [4] Field "Message" (editable, focused)
 * ```
 *
 * The numbers stay valid until the next read ([ScreenRead.refs]). A tappable row without a label of its own is named
 * by the texts inside it, which are then not listed again. Password fields never show their text. Windows on top
 * (a dialog, the notification shade) come first. Krewd's own pill is never in it.
 */
/** [names]: each element's name as listed (a row named by the texts inside it, too), null when it has none. */
internal class ScreenRead(val text: String, val refs: List<AccessibilityNodeInfo>, val names: List<String?> = emptyList())

/** What one element shows, read from its node: kept apart from the node so the formatting can be tested. */
internal data class NodeFacts(
    val className: String,
    val text: String?,
    val description: String?,
    val hint: String?,
    val state: String?,
    val clickable: Boolean,
    val longClickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val checkable: Boolean,
    val checked: Boolean,
    val selected: Boolean,
    val enabled: Boolean,
    val focused: Boolean,
    val password: Boolean,
    val showingHint: Boolean,
) {
    /** What it says: its text (never a password's), else its description; a field showing its hint has none. */
    val label: String?
        get() = when {
            password -> null
            editable && showingHint -> null
            else -> clean(text) ?: clean(description)
        }

    val worthListing: Boolean
        get() = label != null || clickable || longClickable || editable || scrollable || checkable

    val role: String
        get() {
            val cls = className.substringAfterLast('.')
            return when {
                editable || cls.contains("EditText") -> "Field"
                cls.contains("Switch") -> "Switch"
                cls.contains("CheckBox") -> "Checkbox"
                cls.contains("RadioButton") -> "Radio"
                cls.contains("Button") -> "Button"
                cls.contains("Image") -> if (clickable) "Button" else "Image"
                cls.contains("SeekBar") || cls.contains("ProgressBar") -> "Slider"
                scrollable || cls.contains("RecyclerView") || cls.contains("ListView") || cls.contains("ScrollView") ||
                    cls.contains("ViewPager") || cls.contains("GridView") -> "List"
                cls == "TabWidget" || cls.contains("Tab") && clickable -> "Tab"
                clickable -> "Item"
                else -> "Text"
            }
        }

    fun states(): List<String> = buildList {
        if (password) add("password")
        if (editable) add("editable")
        if (checkable) add(if (checked) "checked" else "unchecked")
        clean(state)?.takeIf { !checkable || it.lowercase() !in setOf("checked", "not checked", "unchecked", "on", "off") }?.let { add(it) }
        if (selected) add("selected")
        if (!enabled) add("disabled")
        if (focused) add("focused")
        if (scrollable) add("scrollable")
        if (longClickable && !clickable) add("long-press")
    }

    companion object {
        const val MAX_LABEL = 160

        fun clean(text: CharSequence?): String? {
            val s = text?.toString()?.replace(Regex("\\s*\\n\\s*"), " ⏎ ")?.replace(Regex("\\s+"), " ")?.trim()
            if (s.isNullOrEmpty()) return null
            return if (s.length > MAX_LABEL) s.take(MAX_LABEL - 1) + "…" else s
        }

        fun of(node: AccessibilityNodeInfo): NodeFacts = NodeFacts(
            className = node.className?.toString().orEmpty(),
            text = node.text?.toString(),
            description = node.contentDescription?.toString(),
            hint = node.hintText?.toString(),
            state = node.stateDescription?.toString(),
            clickable = node.isClickable || node.offers(AccessibilityNodeInfo.ACTION_CLICK),
            longClickable = node.isLongClickable || node.offers(AccessibilityNodeInfo.ACTION_LONG_CLICK),
            editable = node.isEditable,
            scrollable = node.isScrollable,
            checkable = node.isCheckable,
            checked = node.isChecked,
            selected = node.isSelected,
            enabled = node.isEnabled,
            focused = node.isFocused,
            password = node.isPassword,
            showingHint = node.isShowingHintText,
        )
    }
}

/** Whether the node lists [action] among its actions (some apps' rows take a click without being marked clickable). */
internal fun AccessibilityNodeInfo.offers(action: Int): Boolean = actionList.any { it.id == action }

/** One element's line: `[12] Button "Send" (disabled) @540,2210`. [merged] names a row by the texts inside it. */
internal fun elementLine(number: Int, facts: NodeFacts, merged: String?, centre: Pair<Int, Int>?): String = buildString {
    append('[').append(number).append("] ").append(facts.role)
    val label = facts.label ?: merged
    if (label != null) append(" \"").append(label.replace("\"", "'")).append('"')
    if (facts.editable && facts.label == null) NodeFacts.clean(facts.hint)?.let { append(" hint \"").append(it.replace("\"", "'")).append('"') }
    val states = facts.states()
    if (states.isNotEmpty()) append(" (").append(states.joinToString(", ")).append(')')
    if (centre != null) append(" @").append(centre.first).append(',').append(centre.second)
}

internal object ScreenText {
    const val MAX_ELEMENTS = 600
    const val MAX_CHARS = 60_000
    private const val MAX_DEPTH = 80

    /** At most this many rows a read asks for their label (see [askedLabel]). */
    private const val MAX_ASKED = 40

    fun read(service: AccessibilityService, withBounds: Boolean): ScreenRead {
        val refs = ArrayList<AccessibilityNodeInfo>()
        val names = ArrayList<String?>()
        val lines = ArrayList<String>()
        val windows = service.windows.orEmpty()
        val keyboard = windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        val screenHeight = service.resources.displayMetrics.heightPixels
        val shown = windows.filter { w ->
            when (w.type) {
                AccessibilityWindowInfo.TYPE_APPLICATION -> true
                AccessibilityWindowInfo.TYPE_SYSTEM -> {
                    val r = Rect().also(w::getBoundsInScreen)
                    w.isActive || w.isFocused || r.height() > screenHeight * 0.4
                }
                else -> false // the keyboard, Krewd's own pill, split-screen dividers, magnification
            }
        }.sortedByDescending { it.layer }
        var total = 0
        var cut = 0
        var asked = 0
        for ((i, window) in shown.withIndex()) {
            val root = window.root ?: continue
            if (root.packageName?.toString() == service.packageName) continue // never Krewd's own windows
            if (shown.size > 1) lines += "— ${window.title?.toString()?.takeIf { it.isNotBlank() } ?: appLabel(service, root.packageName?.toString())}${if (i == 0) " (on top)" else ""} —"
            val consumed = HashSet<AccessibilityNodeInfo>() // a node equals another copy of the same element
            fun walk(node: AccessibilityNodeInfo, depth: Int, indent: Int) {
                if (depth > MAX_DEPTH || !node.isVisibleToUser) return
                var facts = NodeFacts.of(node)
                if (asked < MAX_ASKED && asksForLabel(node, facts)) {
                    asked++
                    askedLabel(node)?.let { facts = facts.copy(text = null, description = it) }
                }
                var childIndent = indent
                if (facts.worthListing && node !in consumed) {
                    if (total >= MAX_ELEMENTS) { cut++; return }
                    val merged = if (facts.label == null && (facts.clickable || facts.longClickable)) mergedLabel(node, consumed) else null
                    refs += node
                    names += facts.label ?: merged
                    total++
                    val centre = if (withBounds) Rect().also(node::getBoundsInScreen).let { it.centerX() to it.centerY() } else null
                    lines += "  ".repeat(indent) + elementLine(refs.size, facts, merged, centre)
                    childIndent = indent + 1
                }
                for (c in 0 until node.childCount) node.getChild(c)?.let { walk(it, depth + 1, childIndent) }
            }
            walk(root, 0, 0)
        }
        val active = service.rootInActiveWindow?.packageName?.toString()
        val head = buildString {
            append("Screen: ").append(appLabel(service, active)).append(" (").append(active ?: "unknown").append(") · ")
            append(total).append(if (total == 1) " element" else " elements")
            if (keyboard) append(" · keyboard open")
        }
        val body = StringBuilder(head)
        for (line in lines) {
            if (body.length + line.length + 1 > MAX_CHARS) { cut++; continue }
            body.append('\n').append(line)
        }
        if (cut > 0) body.append("\n(").append(cut).append(" more elements not shown: scroll, or read again)")
        if (total == 0 && krewdShown(service)) body.append("\n($KREWD_SHOWN)")
        else if (total == 0) body.append("\n(no text on this screen: it may be drawn by the app itself; take a screenshot to see it)")
        return ScreenRead(body.toString(), refs, names)
    }

    /** Whether Krewd itself is on the screen (not only its pill): agents may not read, see or touch it. */
    fun krewdShown(service: AccessibilityService): Boolean =
        service.rootInActiveWindow?.packageName?.toString() == service.packageName ||
            service.windows.orEmpty().any {
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root?.packageName?.toString() == service.packageName
            }

    const val KREWD_SHOWN = "Krewd itself is on the screen: agents cannot read, see or touch it. Leave it with " +
        "`krewd phone back`, `home` or `open APP`"

    /**
     * A tappable row the app draws itself, with no text and nothing inside it (Telegram's chat list): such apps write
     * what the row says only when an accessibility event about it is sent. Selecting it for a moment sends one (Android
     * lets a service give accessibility focus only while a screen reader runs); the description it wrote is read and the
     * selection cleared again. Asked on every read, since a recycled row keeps the description of the chat it showed
     * before.
     */
    private fun asksForLabel(node: AccessibilityNodeInfo, facts: NodeFacts): Boolean =
        facts.text == null && node.childCount == 0 && (facts.clickable || facts.longClickable) && facts.role == "Item" &&
            !facts.selected && node.offers(AccessibilityNodeInfo.ACTION_SELECT)

    private fun askedLabel(node: AccessibilityNodeInfo): String? = runCatching {
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SELECT)) return@runCatching null
        try {
            node.refresh()
            node.contentDescription?.toString()?.takeIf { it.isNotBlank() } ?: node.text?.toString()?.takeIf { it.isNotBlank() }
        } finally {
            node.performAction(AccessibilityNodeInfo.ACTION_CLEAR_SELECTION)
        }
    }.getOrNull()

    /** A row's name from the texts inside it (up to 4), which are then not listed again. */
    private fun mergedLabel(node: AccessibilityNodeInfo, consumed: MutableSet<AccessibilityNodeInfo>): String? {
        val parts = ArrayList<String>()
        fun collect(n: AccessibilityNodeInfo, depth: Int) {
            if (parts.size >= 4 || depth > 6) return
            for (c in 0 until n.childCount) {
                val child = n.getChild(c) ?: continue
                if (!child.isVisibleToUser) continue
                val f = NodeFacts.of(child)
                if (f.clickable || f.editable || f.scrollable || f.checkable) continue // its own element
                f.label?.let { parts += it; consumed += child }
                collect(child, depth + 1)
            }
        }
        collect(node, 0)
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")?.let { NodeFacts.clean(it) }
    }

    fun appLabel(service: AccessibilityService, pkg: String?): String {
        if (pkg == null) return "Unknown app"
        return runCatching {
            val pm = service.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))).toString()
        }.getOrDefault(pkg)
    }
}
