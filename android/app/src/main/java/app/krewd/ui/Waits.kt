/**
 * What chats wait for (the web app's Waits.tsx): a job that runs for long, a file, a time. Krewd wakes the chat when it
 * is over. On Home as cards, and over the composer in the chat itself; both can wake it now or call the wait off. A wait
 * the agent keeps itself is only shown: Krewd has no hand in it.
 */
package app.krewd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.krewd.LocalKrewdColors
import app.krewd.R
import app.krewd.data.Wait
import io.github.zainbits.cohesion.GlassBackdrop
import io.github.zainbits.vitreous.GlassShape
import java.time.Instant

@Composable
private fun Words(wait: Wait, chat: String?, now: Instant, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val needs = LocalKrewdColors.current.needs
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
        Icon(
            painterResource(R.drawable.ic_ph_hourglass_24), contentDescription = null,
            tint = if (wait.failed) needs else colors.primary, modifier = Modifier.padding(top = 2.dp).size(20.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(wait.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(wait.time(now), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            if (chat != null) Text(chat, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            wait.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (wait.failed) needs else colors.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Actions(wait: Wait, online: Boolean, onCancel: () -> Unit, onWake: () -> Unit, onReset: () -> Unit) {
    if (wait.own || wait.waking) return
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)) {
        TextButton(onClick = onCancel, enabled = online) { Text(if (wait.failed) "Dismiss" else "Cancel") }
        if (wait.failed && (wait.recovery == "quota" || wait.recovery == null)) {
            TextButton(onClick = onReset, enabled = online) { Text("Wake at reset") }
        }
        FilledTonalButton(onClick = onWake, enabled = online) { Text("Wake now") }
    }
}

/** On Home: a tap opens the chat. */
@Composable
internal fun WaitCard(
    wait: Wait, chat: String, shape: RoundedCornerShape, now: Instant, online: Boolean,
    onOpen: () -> Unit, onCancel: () -> Unit, onWake: () -> Unit, onReset: () -> Unit,
) {
    Surface(onClick = onOpen, shape = shape, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 18.dp, end = 14.dp, top = 14.dp, bottom = if (wait.own) 14.dp else 8.dp)) {
            Words(wait, chat, now)
            Actions(wait, online, onCancel, onWake, onReset)
        }
    }
}

/** Over the composer of the chat that waits. */
@Composable
internal fun WaitStrip(
    backdrop: GlassBackdrop, waits: List<Wait>, online: Boolean,
    onCancel: (Wait) -> Unit, onWake: (Wait) -> Unit, onReset: (Wait) -> Unit, modifier: Modifier = Modifier,
) {
    val now by produceState(Instant.now()) {
        while (true) {
            kotlinx.coroutines.delay(30_000)
            value = Instant.now()
        }
    }
    KrewdPanel(backdrop = backdrop, shape = GlassShape.rounded(30.dp), modifier = modifier, clipContent = false) {
        Column(
            Modifier.padding(10.dp).heightIn(max = 260.dp).clip(RoundedCornerShape(20.dp)).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            waits.forEach { w ->
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        .padding(start = 13.dp, end = 10.dp, top = 10.dp, bottom = if (w.own) 10.dp else 4.dp),
                ) {
                    Words(w, null, now)
                    Actions(w, online, { onCancel(w) }, { onWake(w) }, { onReset(w) })
                }
            }
        }
    }
}
