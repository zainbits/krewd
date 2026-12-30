package app.krewd.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.krewd.KrewdViewModel
import app.krewd.data.OutputFile
import app.krewd.data.OutputPreview
import app.krewd.data.deleteOutputs
import app.krewd.data.formatBytes
import app.krewd.data.outputs
import kotlinx.coroutines.delay

private fun List<OutputFile>.summary() =
    "$size ${if (size == 1) "file" else "files"} · ${formatBytes(sumOf { it.bytes })}"

@Composable
fun GeneratedFiles(viewModel: KrewdViewModel) {
    var input by rememberSaveable { mutableStateOf("30") }
    val days = input.toIntOrNull()?.takeIf { it in 1..3650 }
    var revision by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var flat by rememberSaveable { mutableStateOf(false) }
    var preview by remember(days, revision) { mutableStateOf<OutputPreview?>(null) }
    var problem by remember(days, revision) { mutableStateOf<String?>(null) }
    var selection by remember(days, revision) { mutableStateOf<List<OutputFile>?>(null) }
    LaunchedEffect(days, revision) {
        if (days != null) {
            delay(350)
            viewModel.request({ it.outputs(days) }) { result, error -> preview = result; problem = error }
        }
    }
    SectionCard {
        Text("Clean generated files", style = MaterialTheme.typography.titleMedium)
        Text("Only files in dedicated chat output folders. Legacy files, chats, code and memory stay intact.",
            style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(input, { input = it.filter(Char::isDigit).take(4); note = null },
            label = { Text("Last edited more than (days)") }, singleLine = true, enabled = !busy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), isError = days == null)
        note?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        val report = preview
        when {
            days == null -> Text("Enter 1 to 3650 days.")
            problem != null -> {
                Text(problem.orEmpty(), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { revision++ }) { Text("Retry") }
            }
            report == null -> Text("Looking…")
            !report.enabled -> Text("The outputs folder is not shared.")
            else -> {
                val files = report.files
                val groups = files.groupBy { it.chat }
                if (report.more) Text("Partial list. Only the files shown can be removed.")
                if (files.isEmpty()) Text("No matching files.") else {
                    Text(files.summary(), style = MaterialTheme.typography.titleLarge)
                    Button(onClick = { selection = files }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text(if (report.more) "Clean listed files" else "Clean all matching files")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!flat, { flat = false }, { Text("Chats (${groups.size})") })
                        FilterChip(flat, { flat = true }, { Text("Files (${files.size})") })
                    }
                    Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                        if (flat) files.forEach { file ->
                            OutputRow(file, true, busy) { selection = listOf(file) }
                        } else groups.forEach { (id, items) ->
                            var expanded by remember(id) { mutableStateOf(false) }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { expanded = !expanded }, modifier = Modifier.weight(1f)) {
                                    Text("${if (expanded) "▾" else "▸"} ${items.first().title}\n${items.summary()}",
                                        modifier = Modifier.fillMaxWidth())
                                }
                                OutlinedButton(onClick = { selection = items }, enabled = !busy) { Text("Clean") }
                            }
                            if (expanded) items.forEach { file ->
                                OutputRow(file, false, busy) { selection = listOf(file) }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
    val chosen = selection ?: return
    if (days == null) return
    AlertDialog(onDismissRequest = { selection = null },
        title = { Text("Delete ${chosen.summary()}?") },
        text = {
            Column(Modifier.heightIn(max = 350.dp).verticalScroll(rememberScrollState())) {
                Text("Older than $days days. These files will no longer open from chat. This cannot be undone.")
                chosen.forEach { Text("\n${it.name}\n${it.title} · ${formatBytes(it.bytes)}") }
            }
        },
        dismissButton = { TextButton(onClick = { selection = null }) { Text("Cancel") } },
        confirmButton = {
            TextButton(onClick = {
                selection = null
                busy = true
                viewModel.request({ it.deleteOutputs(days, chosen) }) { result, error ->
                    note = result ?: error
                    busy = false
                    revision++
                }
            }) { Text("Delete files", color = MaterialTheme.colorScheme.error) }
        })
}

@Composable
private fun OutputRow(file: OutputFile, flat: Boolean, busy: Boolean, remove: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(file.name)
            if (flat) Text(file.title, style = MaterialTheme.typography.bodySmall)
            Text("${formatBytes(file.bytes)} · ${file.age} days ago", style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = remove, enabled = !busy) { Text("Delete", color = MaterialTheme.colorScheme.error) }
    }
}
