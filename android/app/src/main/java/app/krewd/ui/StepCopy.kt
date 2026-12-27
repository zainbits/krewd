package app.krewd.ui

import android.content.ClipData
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.krewd.R
import app.krewd.data.ToolItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * Copying from the agent's work (WorkCard in ToolCard.kt): a step's command, its output, both as a terminal log, a
 * field's value, or every step of a run under its filter. The text always comes from what Krewd holds for the call,
 * never from what is on screen (a closed output shows only its end). Android shows its own clipboard preview after a
 * copy, so the app adds only the button's Copied tick and a haptic.
 */

/** Whole-run copies keep each step's output to its last lines, so a paste into a chat stays readable. */
internal const val CARD_OUTPUT_LINES = 40

private const val COPIED_MS = 1_500L

/** [text]'s last [lines] lines, led by "… N earlier lines" when some were left out. */
internal fun tailLines(text: String, lines: Int): String {
    val all = text.lines()
    if (all.size <= lines) return text
    return "… ${all.size - lines} earlier lines\n" + all.takeLast(lines).joinToString("\n")
}

/** How a call ended, as the last line of its log: "(exit 1)", "(failed)", or nothing. */
private fun endLine(item: ToolItem): String? = item.exit?.let { "(exit $it)" } ?: "(failed)".takeIf { item.failed }

/** A field list as `key: value` lines. */
internal fun fieldsText(view: ToolView): String = view.fields.joinToString("\n") { (key, value) -> "$key: $value" }

/**
 * One step as a terminal log: `$ command`, then what it printed, then how it ended. A call that is not a command
 * starts with its title and its fields. [outputLines] keeps only the end of the output.
 */
internal fun stepLog(item: ToolItem, view: ToolView, outputLines: Int? = null): String = buildList {
    if (view.command != null) {
        add("$ " + view.command.trim())
    } else {
        add(item.title.trim())
        if (view.fields.isNotEmpty()) add(fieldsText(view))
    }
    view.output?.let { add(if (outputLines != null) tailLines(it, outputLines) else it) }
    endLine(item)?.let(::add)
}.filter { it.isNotBlank() }.joinToString("\n")

/**
 * Every step of a run, in order. [withOutput]: each as its log (output to its last [CARD_OUTPUT_LINES] lines), a
 * blank line between them; else one command per line, and a call that is not a command as a `# title` comment, so
 * the text still runs as a script.
 */
internal fun runText(tools: List<ToolItem>, withOutput: Boolean): String =
    if (withOutput) {
        tools.joinToString("\n\n") { stepLog(it, toolView(it), CARD_OUTPUT_LINES) }
    } else {
        tools.joinToString("\n") { tool ->
            val view = toolView(tool)
            view.command?.trim() ?: ("# " + tool.title.trim().lineSequence().firstOrNull().orEmpty())
        }
    }

/** Puts [text] on the clipboard with a short haptic tick. */
@Composable
internal fun rememberCopy(): (label: String, text: String) -> Unit {
    val clipboard = LocalClipboard.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    return remember(clipboard, haptics, scope) {
        { label, text ->
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(label, text))) }
        }
    }
}

/** Whether something was just copied, and how to say so: true for a moment after each call. */
@Composable
internal fun rememberCopied(): Pair<Boolean, () -> Unit> {
    var copies by remember { mutableIntStateOf(0) }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copies) {
        if (copies > 0) { copied = true; delay(COPIED_MS); copied = false }
    }
    return copied to { copies++ }
}

/** A small Copy button that turns into Copied for a moment. [label] says what it copies (for TalkBack). */
@Composable
internal fun CopyButton(label: String, text: () -> String, color: Color, iconOnly: Boolean = false) {
    val copy = rememberCopy()
    val (copied, markCopied) = rememberCopied()
    val tint = if (copied) MaterialTheme.colorScheme.primary else color
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .clickable(onClickLabel = label) { copy(label, text()); markCopied() }
            .padding(horizontal = if (iconOnly) 6.dp else 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            painterResource(if (copied) R.drawable.ic_check_24 else R.drawable.ic_copy_24),
            contentDescription = if (iconOnly) label else null,
            tint = tint,
            modifier = Modifier.size(14.dp),
        )
        if (!iconOnly) Text(if (copied) "Copied" else "Copy", fontSize = 11.5.sp, color = tint)
    }
}

/** A long press on a step: copy its command, its output, both, or its fields. A step still running offers no output. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StepCopySheet(item: ToolItem, running: Boolean, onClose: () -> Unit) {
    val view = remember(item) { toolView(item) }
    val copy = rememberCopy()
    fun pick(label: String, text: String) { copy(label, text); onClose() }
    val output = view.output.takeIf { !running }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 24.dp)) {
            SheetPreview(view.command?.let { "$ " + it.trim() } ?: item.title.trim())
            if (view.command != null) {
                CopyRow("Copy command") { pick("command", view.command.trim()) }
                if (output != null) {
                    CopyRow("Copy output", lineCount(output)) { pick("output", output) }
                    CopyRow("Copy command and output", "As a terminal log") { pick("terminal log", stepLog(item, view)) }
                }
            } else {
                view.fields.firstOrNull { it.first == "path" || it.first == "file_path" || it.first == "url" }?.let { (key, value) ->
                    CopyRow(if (key == "url") "Copy link" else "Copy path") { pick(key, value) }
                }
                if (view.fields.isNotEmpty()) CopyRow("Copy all fields", view.fields.joinToString(", ") { it.first }) { pick("fields", fieldsText(view)) }
                if (output != null) CopyRow("Copy result", lineCount(output)) { pick("result", output) }
                CopyRow("Copy everything", "Title, fields and result") { pick("step", stepLog(item, view)) }
            }
        }
    }
}

/** The copy chip of an opened run: every step its filter shows, as commands or as logs with their output. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RunCopySheet(tools: List<ToolItem>, what: String, onClose: () -> Unit) {
    var withOutput by rememberSaveable { mutableStateOf(true) }
    val copy = rememberCopy()
    val text = remember(tools, withOutput) { runText(tools, withOutput) }
    val scheme = MaterialTheme.colorScheme
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Copy $what", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 12.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(50)).background(scheme.surfaceContainerHighest).padding(3.dp),
            ) {
                listOf(false to "Commands only", true to "With output").forEach { (value, label) ->
                    val on = withOutput == value
                    Text(
                        label,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (on) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f).clip(RoundedCornerShape(50))
                            .background(if (on) scheme.secondaryContainer else Color.Transparent)
                            .clickable { withOutput = value }.padding(vertical = 8.dp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }
            SheetPreview(text, lines = 6)
            CopyRow(
                "Copy",
                if (withOutput) "${steps(tools.size)} · each output to its last $CARD_OUTPUT_LINES lines" else "${steps(tools.size)} · one per line",
            ) { copy("steps", text); onClose() }
        }
    }
}

private fun steps(n: Int) = if (n == 1) "1 step" else "$n steps"

private fun lineCount(text: String): String = text.lines().size.let { if (it == 1) "1 line" else "$it lines" }

@Composable
private fun SheetPreview(text: String, lines: Int = 3) {
    Text(
        text,
        fontFamily = FontFamily.Monospace,
        fontSize = 11.5.sp,
        lineHeight = 16.sp,
        maxLines = lines,
        overflow = TextOverflow.Ellipsis,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    )
}

@Composable
private fun CopyRow(label: String, hint: String? = null, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(14.dp), color = Color.Transparent, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(painterResource(R.drawable.ic_copy_24), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Column {
                Text(label, style = MaterialTheme.typography.bodyLarge)
                if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
