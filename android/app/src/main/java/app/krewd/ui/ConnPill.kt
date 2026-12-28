package app.krewd.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.krewd.Connection
import app.krewd.LocalKrewdColors
import app.krewd.R
import app.krewd.UiState
import app.krewd.data.pillWords
import kotlinx.coroutines.delay

/** While Krewd is away: a pill at the top of every page that says why ([pillWords]), and that it is back. */
@Composable
fun ConnPill(state: UiState, glass: Boolean, onWhy: (String) -> Unit, modifier: Modifier = Modifier) {
    val away = state.restartingSince > 0 || state.downSince > 0
    var now by remember { mutableLongStateOf(0L) }
    LaunchedEffect(away) {
        while (away) {
            now = android.os.SystemClock.elapsedRealtime()
            delay(500)
        }
    }
    val words = if (away) pillWords(state.connection, state.restartingSince, state.downSince, maxOf(now, state.restartingSince, state.downSince)) else null
    val back = state.back
    if (words == null && back == null) return
    val colors = MaterialTheme.colorScheme
    val krewd = LocalKrewdColors.current
    KrewdPill(modifier, glass = glass, height = 42.dp) {
        // The seconds are for the eye: a screen reader hears that it restarts once.
        val said = words?.text?.replace(Regex(" \\d+ s$"), "") ?: "Krewd is back"
        Row(
            Modifier.padding(horizontal = 16.dp).then(if (words?.why == true) Modifier else Modifier.clearAndSetSemantics { contentDescription = said; liveRegion = LiveRegionMode.Polite }),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            when {
                words == null -> Icon(painterResource(R.drawable.ic_ph_check_circle_fill_24), contentDescription = null, tint = krewd.ok, modifier = Modifier.size(20.dp))
                words.waiting -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                else -> Icon(painterResource(R.drawable.ic_ph_wifi_slash_24), contentDescription = null, tint = krewd.needs, modifier = Modifier.size(20.dp))
            }
            // Digits of one width, so the pill does not shake as it counts.
            Text(words?.text ?: ("Krewd is back" + back?.takeIf { it.isNotEmpty() }?.let { " · $it" }.orEmpty()), style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
            if (words?.why == true) Text(
                "Why?", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold), color = colors.primary,
                modifier = Modifier.clickable { onWhy((state.connection as? Connection.Offline)?.reason ?: "Krewd does not answer") }.padding(vertical = 10.dp),
            )
        }
    }
}
