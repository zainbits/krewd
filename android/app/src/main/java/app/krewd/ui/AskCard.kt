package app.krewd.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.krewd.KrewdViewModel
import app.krewd.LocalKrewdColors
import app.krewd.data.AgentAsk

/**
 * A question from an agent (`krewd ask`): the question, a reply box, Send and Decline. The answer is normal text:
 * it goes back to the agent and stays in the chat. Under Needs you it names the agent ([who]); in a chat it does not.
 * The typed answer survives the app being closed by the system (rememberSaveable).
 */
@Composable
fun AskCard(ask: AgentAsk, viewModel: KrewdViewModel, shape: RoundedCornerShape, who: String? = null, onOpen: (() -> Unit)? = null) {
    var text by rememberSaveable(ask.id) { mutableStateOf("") }
    var sending by rememberSaveable(ask.id) { mutableStateOf(false) }
    var error by rememberSaveable(ask.id) { mutableStateOf<String?>(null) }
    fun send() {
        if (text.isBlank() || sending) return
        sending = true
        error = null
        viewModel.answerAsk(ask, text) { problem ->
            sending = false
            if (problem == null) text = "" else error = problem
        }
    }
    val content: @Composable () -> Unit = {
        Column(Modifier.padding(start = 18.dp, end = 16.dp, top = 15.dp, bottom = 13.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (who != null) "$who asks you" else "Asks you", style = MaterialTheme.typography.labelLarge,
                color = LocalKrewdColors.current.needs)
            Text(ask.question, style = MaterialTheme.typography.bodyLarge)
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text(ask.placeholder.ifBlank { "Your answer" }) },
                singleLine = !ask.multiline,
                minLines = if (ask.multiline) 3 else 1,
                enabled = !sending,
                keyboardOptions = KeyboardOptions(imeAction = if (ask.multiline) ImeAction.Default else ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                modifier = Modifier.fillMaxWidth(),
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            Text("The answer goes to the agent and stays in the chat. Not for passwords.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                OutlinedButton(onClick = { viewModel.cancelAsk(ask) }, enabled = !sending) { Text("Decline") }
                Button(onClick = { send() }, enabled = !sending && text.isNotBlank()) { Text(if (sending) "Sending…" else "Send") }
            }
        }
    }
    if (onOpen != null) {
        Surface(onClick = onOpen, shape = shape, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) { content() }
    } else {
        Surface(shape = shape, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) { content() }
    }
}

/** An answered (or declined, or expired) question, kept in the chat: what was asked and what the owner said. */
@Composable
fun AskDoneRow(ask: AgentAsk) {
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("Asked you", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(ask.question, style = MaterialTheme.typography.bodyMedium)
            if (ask.status == "answered") {
                Text("You answered", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp))
                Text(ask.answer.orEmpty(), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            } else {
                Text(
                    when (ask.status) {
                        "cancelled" -> "Declined"
                        "expired" -> "No answer in time"
                        else -> "Not answered"
                    },
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
