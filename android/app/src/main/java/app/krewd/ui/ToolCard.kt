package app.krewd.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.krewd.data.ChatItem
import app.krewd.data.TextItem
import app.krewd.data.ToolItem
import app.krewd.data.WorkItem
import org.json.JSONArray
import app.krewd.LocalKrewdColors
import org.json.JSONObject

/*
 * The agent's work in a chat. Tool calls between two replies are one row (a [WorkItem], see groupWork): what was
 * done in a line, a strip with a tick per call, and the calls themselves once it is opened. A typical chat has
 * dozens of calls and a long one hundreds, so a closed row costs one line and one small canvas, whatever it holds;
 * an opened one shows its newest [PAGE] steps. Edits that carry their changes are not in here: they stand in the
 * chat as diffs (DiffView.kt).
 */

/** Colours of the terminal panel, light or dark with the theme (the web app's `--term-*`, web/src/styles.css). */
@Immutable
private class TermColors(
    val background: Color, val border: Color, val prompt: Color, val command: Color, val output: Color, val muted: Color, val error: Color,
)

private val DarkTerm = TermColors(
    background = Color(0xFF0F1114), border = Color(0xFF23272E), prompt = Color(0xFF7EE787), command = Color(0xFFE6EDF3),
    output = Color(0xFFA9B4C0), muted = Color(0xFF6E7681), error = Color(0xFFFF7B72),
)
private val LightTerm = TermColors(
    background = Color(0xFFF6F8FA), border = Color(0xFFD1D9E0), prompt = Color(0xFF1A7F37), command = Color(0xFF1F2328),
    output = Color(0xFF424A53), muted = Color(0xFF59636E), error = Color(0xFFCF222E),
)

@Composable
private fun termColors(): TermColors = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) DarkTerm else LightTerm

internal enum class ToolKind(val label: String) {
    Shell("Shell"), Read("Read"), Edit("Edit"), Search("Search"), Web("Web"), Think("Think"), Other("Tool"), Work("Work"), Files("Files"),
    /** Phone control (`krewd phone`, see PhoneSteps.kt): the screen read as text, a screenshot, anything else. */
    PhoneRead("Screen read"), PhoneShot("Screenshot"), Phone("Phone"),
}

internal val ToolKind.isPhone: Boolean get() = this == ToolKind.PhoneRead || this == ToolKind.PhoneShot || this == ToolKind.Phone

private fun PhoneStepKind.toolKind(): ToolKind = when (this) {
    PhoneStepKind.Read -> ToolKind.PhoneRead
    PhoneStepKind.Shot -> ToolKind.PhoneShot
    PhoneStepKind.Act -> ToolKind.Phone
}

/** A `krewd phone` step's kind, checked by a plain search first (a closed row counts hundreds of calls). */
private fun phoneKindOf(item: ToolItem): ToolKind? =
    if (item.input?.contains("krewd phone") == true || item.title.contains("krewd phone")) {
        phoneKind(item.input?.let { runCatching { JSONObject(it).optString("command") }.getOrNull() }?.takeIf { it.isNotBlank() } ?: item.title)?.toolKind()
    } else null

/** What a tool call shows: a shell command with its console output, or a few labelled fields. */
internal class ToolView(
    val kind: ToolKind,
    val command: String?,
    val description: String?,
    val fields: List<Pair<String, String>>,
    val output: String?,
)

/** The kind of a call without reading its input as JSON (a closed row counts hundreds of them). */
internal fun quickKind(item: ToolItem): ToolKind = phoneKindOf(item) ?: when (item.kind) {
    "execute" -> ToolKind.Shell
    "read" -> ToolKind.Read
    "edit", "delete", "move" -> ToolKind.Edit
    "search" -> ToolKind.Search
    "fetch" -> ToolKind.Web
    "think" -> ToolKind.Think
    else -> if (item.input?.contains("\"command\"") == true) ToolKind.Shell else ToolKind.Other
}

private val fence = Regex("^```[\\w+-]*\\n(.*?)\\n?```\\s*$", RegexOption.DOT_MATCHES_ALL)

/** Output the agent wrapped in a ```console fence is shown as plain console text. */
internal fun unfence(text: String): String {
    val trimmed = text.trim('\n', '\r')
    return fence.matchEntire(trimmed)?.groupValues?.get(1)?.trimEnd() ?: trimmed.trimEnd()
}

private fun JSONObject.display(key: String): String = when (val v = opt(key)) {
    null, JSONObject.NULL -> ""
    is JSONArray -> (0 until v.length()).joinToString(" ") { v.opt(it).toString() }
    is String -> v
    else -> v.toString()
}

internal fun toolView(item: ToolItem): ToolView {
    val json = item.input?.let { runCatching { JSONObject(it) }.getOrNull() }
    val kind = item.kind
    val command = json?.display("command")?.takeIf { it.isNotBlank() && (kind == "execute" || kind == null || kind == "other") }
        ?: item.title.takeIf { kind == "execute" && json == null }
    val shell = command != null || kind == "execute"
    val hidden = setOf("command", "description", "timeout")
    val fields = json?.keys()?.asSequence()?.filter { it !in hidden || !shell }?.map { it to json.display(it) }
        ?.filter { it.second.isNotBlank() }?.toList()
        ?: if (shell || item.input == null) emptyList() else listOf("input" to item.input)
    return ToolView(
        kind = (if (shell) phoneKind(command ?: item.title)?.toolKind() else null)
            ?: if (shell) ToolKind.Shell else quickKind(item).let { if (it == ToolKind.Shell || it == ToolKind.Phone || it == ToolKind.PhoneRead || it == ToolKind.PhoneShot) ToolKind.Other else it },
        command = if (shell) command ?: item.title else null,
        description = json?.display("description")?.takeIf { it.isNotBlank() },
        fields = fields,
        output = item.output?.let(::unfence)?.takeIf { it.isNotBlank() },
    )
}

/** A run's steps in words: "3 reads, 1 search, 2 commands". */
internal fun workSummary(tools: List<ToolItem>): String = workSummaryOf(tools.map(::quickKind))

internal fun workSummaryOf(kinds: List<ToolKind>): String {
    val counts = IntArray(ToolKind.entries.size)
    for (kind in kinds) counts[kind.ordinal]++
    fun part(kind: ToolKind, one: String, many: String) = counts[kind.ordinal].let { n -> if (n == 0) null else "$n ${if (n == 1) one else many}" }
    return listOfNotNull(
        part(ToolKind.Read, "read", "reads"),
        part(ToolKind.Search, "search", "searches"),
        part(ToolKind.Shell, "command", "commands"),
        part(ToolKind.Web, "web page", "web pages"),
        part(ToolKind.Edit, "edit", "edits"),
        part(ToolKind.Think, "note", "notes"),
        part(ToolKind.Other, "tool", "tools"),
        part(ToolKind.PhoneRead, "screen read", "screen reads"),
        part(ToolKind.PhoneShot, "screenshot", "screenshots"),
        part(ToolKind.Phone, "phone action", "phone actions"),
    ).joinToString(", ")
}

private val SHOTS = Regex("\\b\\d+ screenshots?\\b")

/** A run's summary with its screenshot count in the lavender kept for screenshots. */
@Composable
private fun summaryText(text: String): AnnotatedString {
    val saw = LocalKrewdColors.current.saw
    return buildAnnotatedString {
        var at = 0
        for (m in SHOTS.findAll(text)) {
            append(text.substring(at, m.range.first))
            withStyle(SpanStyle(color = saw)) { append(m.value) }
            at = m.range.last + 1
        }
        append(text.substring(at))
    }
}

/** "0.8 s" is not worth a word; "3.1 s", "42 s", "2 min 5 s" are. */
internal fun durationText(ms: Long?): String? {
    if (ms == null || ms < 1_000) return null
    val seconds = ms / 1000
    return when {
        ms < 10_000 -> "${ms / 1000}.${(ms % 1000) / 100} s"
        seconds < 60 -> "$seconds s"
        seconds < 3600 -> "${seconds / 60} min" + (seconds % 60).let { if (it == 0L) "" else " $it s" }
        else -> "${seconds / 3600} h ${(seconds % 3600) / 60} min"
    }
}

private val ERROR_WORDS = Regex("error|exception|failed|fatal|traceback|denied|not found|no such|cannot|unable", RegexOption.IGNORE_CASE)

/** The line of a failed call's output that says what went wrong: the first that reads like an error, else the last. */
internal fun errorLine(output: String?): String? {
    val lines = output?.lineSequence()?.map { it.trim() }?.filter { it.isNotEmpty() && !it.startsWith("... (") }?.toList().orEmpty()
    return (lines.firstOrNull { ERROR_WORDS.containsMatchIn(it) } ?: lines.lastOrNull())?.take(200)
}

/** One line for a step: what the agent said it is doing (Claude Code describes its commands), else the command or title. */
private fun stepLine(item: ToolItem, view: ToolView): Pair<String, Boolean> =
    view.command?.takeIf { view.kind.isPhone }?.let { phoneLine(it, item.output, !item.failed) to false }
        ?: view.description?.let { it to false }
        ?: view.command?.let { it.trim().lineSequence().first() to true }
        ?: (item.title.lineSequence().firstOrNull().orEmpty() to false)

private const val PAGE = 40
private const val TAIL_LINES = 14

/**
 * A run of the agent's work. [busy]: the chat's turn is running, so a call that is not done is still going (in an
 * idle chat it was cut off); [live]: this is the chat's last row, so a closing thought means the agent is thinking now.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun WorkCard(item: WorkItem, busy: Boolean, live: Boolean, images: @Composable (ToolItem) -> Unit) {
    var open by rememberSaveable(item.key) { mutableStateOf(false) }
    var copying by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val scheme = MaterialTheme.colorScheme
    val hold = LocalHoldRow.current
    val tools = remember(item) { item.tools }
    val solo = item.steps.size == 1
    val running = if (busy) tools.lastOrNull { !it.done } else null
    val failed = remember(tools) { tools.count { it.failed } }
    val thinking = live && running == null && (item.steps.lastOrNull() as? TextItem) != null
    val lead = running ?: tools.last()
    val leadView = remember(lead.input, lead.output, lead.kind, lead.title) { toolView(lead) }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = scheme.surfaceContainerLow,
        border = if (solo && failed > 0) BorderStroke(1.dp, scheme.error.copy(alpha = 0.5f)) else null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().combinedClickable(
                    onLongClickLabel = "Copy",
                    onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); copying = true },
                ) { hold(item.key); open = !open }.padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val live = running != null || thinking
                GlyphTile(live) {
                    when {
                        running != null -> ToolGlyph(leadView.kind, scheme.primary)
                        thinking -> ToolGlyph(ToolKind.Think, scheme.primary)
                        solo -> ToolGlyph(leadView.kind, if (failed > 0) scheme.error else scheme.onSurfaceVariant)
                        else -> ToolGlyph(ToolKind.Work, scheme.onSurfaceVariant)
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (solo || running != null) {
                        val (line, mono) = stepLine(lead, leadView)
                        Text(
                            buildAnnotatedString {
                                if (!solo) append("Running ")
                                if (mono) withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 12.5.sp)) { append(line) } else append(line)
                            },
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                            color = if (running != null) scheme.onSurfaceVariant else Color.Unspecified,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.shimmer(running != null),
                        )
                    } else {
                        Text(
                            if (thinking) AnnotatedString("Thinking…") else summaryText(workSummary(tools).replaceFirstChar { it.uppercase() }),
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                            color = if (thinking) scheme.onSurfaceVariant else Color.Unspecified,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.shimmer(thinking),
                        )
                    }
                    val took = remember(tools) { durationText(tools.sumOf { it.ms ?: 0L }) }
                    val second = buildAnnotatedString {
                        fun dot() { if (length > 0) append(" · ") }
                        if (!solo && (running != null || thinking)) append(summaryText(workSummary(tools)))
                        if (!solo && failed > 0) { dot(); withStyle(SpanStyle(color = scheme.error)) { append("$failed failed") } }
                        if (solo && failed > 0) { dot(); withStyle(SpanStyle(color = scheme.error)) { append(lead.exit?.takeIf { it != 0 }?.let { "exit $it" } ?: "failed") } }
                        if (running == null && took != null) { dot(); append(took) }
                    }
                    if (second.isNotEmpty()) {
                        Text(second, style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp), color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (solo && failed > 0 && !open) errorLine(leadView.output)?.let { ErrorLine(it) }
                    if (tools.size > 1) Strip(tools, busy, Modifier.padding(top = 3.dp))
                }
                if (running != null) LiveTimer(running.started)
                Chevron(open)
            }
            if (copying) {
                if (solo) StepCopySheet(lead, running = running != null) { copying = false }
                else RunCopySheet(tools, "all ${tools.size} steps") { copying = false }
            }
            if (open) {
                if (solo) {
                    Column(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        StepDetail(lead, leadView) { hold(item.key) }
                        images(lead)
                    }
                } else {
                    Steps(item, busy, images) { hold(item.key) }
                }
            }
        }
    }
}

/** The opened run: its newest [PAGE] steps (older ones a tap away), and filters once there are many. */
@Composable
private fun Steps(item: WorkItem, busy: Boolean, images: @Composable (ToolItem) -> Unit, hold: () -> Unit) {
    var filter by rememberSaveable(item.key) { mutableStateOf<String?>(null) }
    var pages by rememberSaveable(item.key) { mutableIntStateOf(1) }
    val scheme = MaterialTheme.colorScheme
    val tools = item.tools
    var copying by remember { mutableStateOf(false) }
    val picked = when (filter) {
        "failed" -> tools.filter { it.failed }
        "shell" -> tools.filter { quickKind(it) == ToolKind.Shell }
        "read" -> tools.filter { quickKind(it) == ToolKind.Read }
        else -> tools
    }
    Column(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 6.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (tools.size > 12) {
                val failed = tools.count { it.failed }
                val shells = tools.count { quickKind(it) == ToolKind.Shell }
                val reads = tools.count { quickKind(it) == ToolKind.Read }
                FilterChip("All ${tools.size}", filter == null) { hold(); filter = null; pages = 1 }
                if (failed > 0) FilterChip("Failed $failed", filter == "failed") { hold(); filter = "failed"; pages = 1 }
                if (shells in 1 until tools.size) FilterChip(if (reads in 1 until tools.size && failed > 0) "Cmds $shells" else "Commands $shells", filter == "shell") { hold(); filter = "shell"; pages = 1 }
                if (reads in 1 until tools.size) FilterChip("Reads $reads", filter == "read") { hold(); filter = "read"; pages = 1 }
            }
            Spacer(Modifier.weight(1f))
            // Copies what the filter shows (thoughts are left out).
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(scheme.surfaceContainerHighest)
                    .clickable(onClickLabel = "Copy these steps") { hold(); copying = true }.padding(horizontal = 9.dp, vertical = 5.dp),
            ) {
                androidx.compose.material3.Icon(
                    androidx.compose.ui.res.painterResource(app.krewd.R.drawable.ic_copy_24),
                    contentDescription = "Copy steps",
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
        if (copying) {
            val what = when (filter) {
                "failed" -> if (picked.size == 1) "1 failed step" else "${picked.size} failed steps"
                "shell" -> if (picked.size == 1) "1 command" else "${picked.size} commands"
                "read" -> if (picked.size == 1) "1 read" else "${picked.size} reads"
                else -> "all ${picked.size} steps"
            }
            RunCopySheet(picked, what) { copying = false }
        }
        val steps = if (filter == null) item.steps else picked
        val shown = steps.takeLast(PAGE * pages)
        val earlier = steps.size - shown.size
        if (earlier > 0) {
            Text(
                "Show ${minOf(PAGE, earlier)} earlier of $earlier",
                style = MaterialTheme.typography.labelMedium,
                color = scheme.primary,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { pages++ }.padding(horizontal = 6.dp, vertical = 8.dp),
            )
        }
        shown.forEach { step ->
            HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.5f))
            androidx.compose.runtime.key(step.key) {
                when (step) {
                    is ToolItem -> StepRow(step, busy, images, hold)
                    is TextItem -> ThoughtStep(step, hold)
                    else -> Unit
                }
            }
        }
    }
}

@Composable
private fun FilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Text(
        label,
        style = MaterialTheme.typography.labelMedium,
        color = if (selected) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(if (selected) scheme.secondaryContainer else scheme.surfaceContainerHighest)
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

/** One call in an opened run: its kind, what it did in a line, how it ended; a tap shows the rest. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StepRow(item: ToolItem, busy: Boolean, images: @Composable (ToolItem) -> Unit, hold: () -> Unit) {
    var open by rememberSaveable(item.key) { mutableStateOf(false) }
    var copying by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val scheme = MaterialTheme.colorScheme
    val view = remember(item.input, item.output, item.kind, item.title) { toolView(item) }
    val (line, mono) = stepLine(item, view)
    val going = busy && !item.done
    if (copying) StepCopySheet(item, running = busy && !item.done) { copying = false }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).combinedClickable(
            onLongClickLabel = "Copy",
            onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); copying = true },
        ) { hold(); open = !open },
    ) {
        Row(Modifier.padding(vertical = 8.dp, horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Box(Modifier.breathingAlpha(going)) {
                ToolGlyph(view.kind, if (item.failed) scheme.error else if (going) scheme.primary else if (view.kind == ToolKind.PhoneShot) LocalKrewdColors.current.saw else scheme.onSurfaceVariant, 15.dp)
            }
            Text(
                line,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = if (mono) 12.sp else 13.sp),
                fontFamily = if (mono) FontFamily.Monospace else null,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (going) scheme.onSurfaceVariant else Color.Unspecified,
                modifier = Modifier.weight(1f).shimmer(going),
            )
            if (item.images.isNotEmpty() && !open) Text("picture", style = MaterialTheme.typography.labelSmall,
                color = if (view.kind == ToolKind.PhoneShot) LocalKrewdColors.current.saw else scheme.onSurfaceVariant)
            when {
                going -> LiveTimer(item.started)
                item.failed -> Text(
                    item.exit?.takeIf { it != 0 }?.let { "exit $it" } ?: "failed",
                    style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = scheme.error,
                )
                else -> durationText(item.ms)?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant) }
            }
        }
        if (item.failed && !open) errorLine(view.output)?.let { ErrorLine(it, Modifier.padding(start = 26.dp, bottom = 7.dp)) }
        if (open) {
            Column(Modifier.padding(start = 2.dp, end = 2.dp, bottom = 9.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StepDetail(item, view, hold)
                images(item)
            }
        }
    }
}

@Composable
private fun ErrorLine(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
        fontFamily = FontFamily.Monospace,
        color = MaterialTheme.colorScheme.error,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/** A thought among the steps: its first line, the whole of it on a tap. */
@Composable
private fun ThoughtStep(item: TextItem, hold: () -> Unit) {
    var open by rememberSaveable(item.key) { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { hold(); open = !open }.padding(vertical = 8.dp, horizontal = 2.dp),
        verticalAlignment = if (open) Alignment.Top else Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        ToolGlyph(ToolKind.Think, scheme.onSurfaceVariant, 15.dp)
        Text(
            if (open) item.text.trim() else item.text.trim().lineSequence().firstOrNull().orEmpty(),
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
            fontStyle = FontStyle.Italic,
            color = scheme.onSurfaceVariant,
            maxLines = if (open) Int.MAX_VALUE else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/** All of a call: a command with what it printed, or its fields and its result. */
@Composable
private fun StepDetail(item: ToolItem, view: ToolView, hold: () -> Unit) {
    val foot = listOfNotNull(
        item.exit?.let { "exit $it" } ?: "failed".takeIf { item.failed },
        durationText(item.ms),
    ).joinToString(" · ").takeIf { it.isNotEmpty() }
    if (view.command != null) {
        Terminal(view.command, view.output, item.failed, foot, hold)
    } else {
        if (view.fields.isNotEmpty()) FieldList(view.fields)
        view.output?.let { Terminal(null, it, item.failed, foot, hold) }
    }
}

/** A console: green prompt, the command, a hairline, then the end of what it printed (the start a tap away). */
@Composable
private fun Terminal(command: String?, output: String?, failed: Boolean, foot: String?, hold: () -> Unit) {
    val term = termColors()
    var all by remember { mutableStateOf(false) }
    val lines = remember(output) { output?.lines().orEmpty() }
    val clipped = !all && lines.size > TAIL_LINES + 2
    val shown = remember(output, clipped) { if (clipped) lines.takeLast(TAIL_LINES).joinToString("\n") else output }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = term.background,
        border = BorderStroke(1.dp, if (failed) term.error.copy(alpha = 0.6f) else term.border),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (command != null) {
                        Row(verticalAlignment = Alignment.Top) {
                            Text(
                                buildAnnotatedString {
                                    withStyle(SpanStyle(color = term.prompt, fontWeight = FontWeight.Bold)) { append("$ ") }
                                    withStyle(SpanStyle(color = term.command)) { append(command.trim()) }
                                },
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp,
                                maxLines = if (all) Int.MAX_VALUE else 12,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(top = 2.dp),
                            )
                            androidx.compose.foundation.text.selection.DisableSelection {
                                CopyButton("Copy command", { command.trim() }, term.muted, iconOnly = true)
                            }
                        }
                    }
                    if (shown != null) {
                        if (command != null) Box(Modifier.fillMaxWidth().height(1.dp).background(term.border))
                        // The copy takes the whole output, also while only its end is shown.
                        androidx.compose.foundation.text.selection.DisableSelection {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    (if (command != null) "output" else "result") + " · " + lines.size + if (lines.size == 1) " line" else " lines",
                                    color = term.muted, fontFamily = FontFamily.Monospace, fontSize = 10.5.sp, modifier = Modifier.weight(1f),
                                )
                                CopyButton(if (command != null) "Copy output" else "Copy result", { output.orEmpty() }, term.output)
                            }
                        }
                        // Of a failed call only the lines that read like the error are red: the rest stays readable.
                        val text = remember(shown, failed, term) {
                            if (!failed) androidx.compose.ui.text.AnnotatedString(shown) else buildAnnotatedString {
                                append(shown)
                                var at = 0
                                for (line in shown.lineSequence()) {
                                    if (ERROR_WORDS.containsMatchIn(line)) addStyle(SpanStyle(color = term.error), at, at + line.length)
                                    at += line.length + 1
                                }
                            }
                        }
                        Text(text, color = term.output, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp)
                    } else if (command != null) {
                        Text("no output", color = term.muted, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    }
                }
            }
            val more = lines.size > TAIL_LINES + 2
            if (more || foot != null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (foot != null) Text(foot, color = if (failed) term.error else term.muted, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    Box(Modifier.weight(1f))
                    if (more) {
                        Text(
                            if (all) "Show the end only" else "Show all ${lines.size} lines",
                            color = term.output,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { hold(); all = !all }.padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FieldList(fields: List<Pair<String, String>>) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        fields.forEach { (key, value) ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(key, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                Text(
                    value,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 8,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(top = 3.dp),
                )
                CopyButton("Copy $key", { value }, MaterialTheme.colorScheme.onSurfaceVariant, iconOnly = true)
            }
        }
    }
}

/**
 * One tick per call, in order: grey for a call that went through, red for one that failed, green for an edit, the
 * theme's colour (pulsing) for the one running. More calls than fit share ticks, each taking its loudest colour.
 */
@Composable
private fun Strip(tools: List<ToolItem>, busy: Boolean, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val quiet = scheme.outline.copy(alpha = 0.55f)
    val readLine = scheme.outline.copy(alpha = 0.8f)
    val edit = diffColors().addSign.copy(alpha = 0.85f)
    val saw = LocalKrewdColors.current.saw
    val going = busy && tools.any { !it.done }
    val pulse: State<Float>? = if (going) {
        rememberInfiniteTransition(label = "strip").animateFloat(1f, 0.35f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "tick")
    } else null
    val kinds = remember(tools) { tools.map(::quickKind) }
    Canvas(modifier.fillMaxWidth().height(8.dp)) {
        val tick = 5.dp.toPx()
        val step = tick + 2.dp.toPx()
        val slots = maxOf(1, minOf(tools.size, ((size.width + 2.dp.toPx()) / step).toInt()))
        val radius = CornerRadius(2.dp.toPx())
        val ring = 1.2.dp.toPx()
        for (slot in 0 until slots) {
            // The strongest call in the slot wins: 5 failed, 4 running, 3 screenshot, 2 edit, 1 screen read, 0 quiet.
            var level = 0
            for (i in slot * tools.size / slots until (slot + 1) * tools.size / slots) {
                val tool = tools[i]
                level = maxOf(level, when {
                    tool.failed -> 5
                    busy && !tool.done -> 4
                    kinds[i] == ToolKind.PhoneShot -> 3
                    tool.kind == "edit" || tool.kind == "delete" || tool.kind == "move" -> 2
                    kinds[i] == ToolKind.PhoneRead -> 1
                    else -> 0
                })
            }
            val at = Offset(slot * step, 0f)
            when (level) {
                1 -> drawRoundRect(readLine, Offset(at.x + ring / 2, ring / 2), Size(tick - ring, size.height - ring), radius, style = Stroke(ring))
                else -> drawRoundRect(
                    when (level) {
                        5 -> scheme.error
                        4 -> scheme.primary.copy(alpha = pulse?.value ?: 1f)
                        3 -> saw
                        2 -> edit
                        else -> quiet
                    },
                    at, Size(tick, size.height), radius,
                )
            }
        }
    }
}

@Composable
internal fun Chevron(open: Boolean) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.size(16.dp).rotate(if (open) 180f else 0f)) {
        val s = size.width / 16f
        val path = Path().apply { moveTo(4f * s, 6f * s); lineTo(8f * s, 10f * s); lineTo(12f * s, 6f * s) }
        drawPath(path, color, style = Stroke(1.6f * s, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** A small line icon for a kind of step, drawn on a 16 by 16 grid. */
@Composable
internal fun ToolGlyph(kind: ToolKind, color: Color, size: Dp = 16.dp) {
    Canvas(Modifier.size(size)) {
        scale(this.size.width / 16f, pivot = Offset.Zero) { glyph(kind, color) }
    }
}

private fun DrawScope.glyph(kind: ToolKind, color: Color) {
    val stroke = Stroke(1.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun line(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(color, Offset(x1, y1), Offset(x2, y2), 1.5f, StrokeCap.Round)
    fun path(build: Path.() -> Unit) = drawPath(Path().apply(build), color, style = stroke)
    when (kind) {
        ToolKind.Shell -> {
            path { moveTo(3f, 4.5f); lineTo(6.5f, 8f); lineTo(3f, 11.5f) }
            line(8.5f, 11.5f, 13f, 11.5f)
        }
        ToolKind.Read -> {
            path { moveTo(4f, 2.5f); lineTo(9.5f, 2.5f); lineTo(12.5f, 5.5f); lineTo(12.5f, 13.5f); lineTo(4f, 13.5f); close() }
            line(6f, 8.5f, 10.5f, 8.5f)
            line(6f, 11f, 9f, 11f)
        }
        ToolKind.Edit -> path { moveTo(10.5f, 3f); lineTo(13f, 5.5f); lineTo(6f, 12.5f); lineTo(2.8f, 13.2f); lineTo(3.5f, 10f); close() }
        ToolKind.Search -> {
            drawCircle(color, 4f, Offset(7f, 7f), style = stroke)
            line(10f, 10f, 13.5f, 13.5f)
        }
        ToolKind.Web -> {
            drawCircle(color, 5.5f, Offset(8f, 8f), style = stroke)
            line(2.5f, 8f, 13.5f, 8f)
            drawOval(color, Offset(5.6f, 2.5f), Size(4.8f, 11f), style = Stroke(1.2f))
        }
        ToolKind.Think -> {
            drawCircle(color, 1.1f, Offset(4f, 8f))
            drawCircle(color, 1.1f, Offset(8f, 8f))
            drawCircle(color, 1.1f, Offset(12f, 8f))
        }
        ToolKind.Other -> {
            drawRoundRect(color, Offset(3.5f, 3.5f), Size(9f, 9f), CornerRadius(2f), style = stroke)
            drawCircle(color, 1.2f, Offset(8f, 8f))
        }
        ToolKind.Work -> {
            drawRoundRect(color, Offset(2.5f, 3f), Size(11f, 10f), CornerRadius(2f), style = Stroke(1.4f))
            path { moveTo(5f, 6.5f); lineTo(7f, 8f); lineTo(5f, 9.5f) }
            line(8.5f, 10f, 11f, 10f)
        }
        ToolKind.PhoneRead -> {
            drawRoundRect(color, Offset(3f, 1.8f), Size(10f, 12.4f), CornerRadius(2.2f), style = Stroke(1.4f))
            line(5.5f, 5.5f, 10.5f, 5.5f)
            line(5.5f, 8f, 10.5f, 8f)
            line(5.5f, 10.5f, 8.5f, 10.5f)
        }
        ToolKind.PhoneShot -> {
            drawRoundRect(color, Offset(1.8f, 3.6f), Size(12.4f, 9.4f), CornerRadius(2.4f), style = stroke)
            drawCircle(color, 2.4f, Offset(8f, 8.3f))
            path { moveTo(5.6f, 3.6f); lineTo(6.5f, 2.2f); lineTo(9.5f, 2.2f); lineTo(10.4f, 3.6f) }
        }
        ToolKind.Phone -> {
            drawCircle(color.copy(alpha = color.alpha * 0.55f), 3.6f, Offset(7f, 6f), style = Stroke(1.3f))
            drawCircle(color, 1.4f, Offset(7f, 6f))
            line(7f, 7.5f, 7f, 13.5f)
            line(7f, 13.5f, 9f, 12f)
            line(7f, 13.5f, 5.4f, 11.9f)
        }
        ToolKind.Files -> {
            path { moveTo(5f, 2.5f); lineTo(10f, 2.5f); lineTo(13f, 5.5f); lineTo(13f, 13.5f); lineTo(5f, 13.5f); close() }
            path { moveTo(3f, 5f); lineTo(3f, 14.5f); lineTo(11f, 14.5f) }
        }
    }
}
