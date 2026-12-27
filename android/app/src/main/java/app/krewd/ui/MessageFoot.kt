package app.krewd.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.krewd.R
import app.krewd.data.messageInstant
import app.krewd.data.messageTime
import app.krewd.data.messageTimeHolds
import kotlinx.coroutines.delay
import java.time.Instant

/** [iso] in words (data/MessageFoot.kt), kept right while the app is on screen: it sleeps until the words change. */
@Composable
private fun rememberMessageTime(iso: String?): String? {
    val at = remember(iso) { messageInstant(iso) } ?: return null
    var now by remember { mutableStateOf(Instant.now()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(at, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                now = Instant.now()
                delay(messageTimeHolds(at, now).toMillis())
            }
        }
    }
    return messageTime(at, now)
}

/**
 * The small line under each message, the owner's and the agent's: a copy button and when it was sent (the web's
 * MessageFoot.tsx). [text]: what the button copies ("" shows no button). [at]: when it was sent; null while it is not.
 * [quiet]: a reply still being written; the line keeps its place but shows nothing, so nothing moves when it is done.
 */
@Composable
internal fun MessageFoot(text: String, at: String?, color: Color, modifier: Modifier = Modifier, quiet: Boolean = false, more: @Composable RowScope.() -> Unit = {}) {
    val time = rememberMessageTime(at)
    val copy = rememberCopy()
    val (copied, markCopied) = rememberCopied()
    val style = MaterialTheme.typography.labelSmall
    Row(
        modifier.then(if (quiet) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (text.isNotEmpty()) {
            // Android widens a small button's reach to a finger's by itself.
            Icon(
                painterResource(if (copied) R.drawable.ic_check_24 else R.drawable.ic_copy_24),
                contentDescription = if (copied) "Copied" else "Copy message",
                tint = if (copied) MaterialTheme.colorScheme.primary else color,
                modifier = Modifier.clip(RoundedCornerShape(50))
                    .clickable(enabled = !quiet, onClickLabel = "Copy message") { copy("message", text); markCopied() }
                    .padding(horizontal = 3.dp, vertical = 1.dp).size(14.dp),
            )
        }
        // "Copied" stands in the time's place; both keep their room, so nothing moves.
        if (time != null || copied) Box(contentAlignment = Alignment.CenterStart) {
            if (time != null) Text(time, style = style, color = color, maxLines = 1, modifier = if (copied) Modifier.alpha(0f) else Modifier)
            if (text.isNotEmpty()) {
                Text("Copied", style = style, color = MaterialTheme.colorScheme.primary, maxLines = 1, modifier = if (copied) Modifier else Modifier.alpha(0f).clearAndSetSemantics {})
            }
        }
        more()
    }
}
