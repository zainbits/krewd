package app.krewd.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import app.krewd.Connection
import app.krewd.KrewdViewModel
import app.krewd.R
import app.krewd.UiState
import app.krewd.data.PlanUsage
import app.krewd.data.PlanLimit
import app.krewd.data.planName
import app.krewd.data.windowName
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Opening the page starts the check in openPlanUsage. Reconnecting never replaces the report. */
@Composable
fun PlanUsageScreen(state: UiState, viewModel: KrewdViewModel, padding: PaddingValues) {
    BackHandler { viewModel.closeSettingsPage() }
    val online = state.connection is Connection.Online
    val agents = state.planUsage
    val loading = state.planUsageLoading
    val colors = MaterialTheme.colorScheme
    LazyColumn(Modifier.fillMaxSize(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "head") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { viewModel.closeSettingsPage() }) {
                    Icon(painterResource(R.drawable.ic_chevron_left_24), "Back to Settings")
                }
                Text("Plan usage", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                FilledTonalButton(onClick = { viewModel.loadPlanUsage(refresh = true) }, enabled = online && !loading,
                    contentPadding = PaddingValues(horizontal = 14.dp)) {
                    if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Icon(painterResource(R.drawable.ic_refresh_24), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(7.dp))
                    Text("Refresh")
                }
            }
            val status = when {
                loading -> "Checking usage…"
                !online -> "Offline"
                state.planUsageError != null -> "Refresh failed"
                agents.isNullOrEmpty() -> "No agents available"
                else -> "Usage since each limit last reset"
            }
            val stale = !agents.isNullOrEmpty() && (!online || state.planUsageError != null)
            Text(status + if (stale) " · Showing previous report" else "",
                Modifier.padding(horizontal = 6.dp, vertical = 6.dp), style = MaterialTheme.typography.bodySmall,
                color = if (!online || state.planUsageError != null) colors.error else colors.onSurfaceVariant)
        }
        items(agents.orEmpty(), key = { it.engine }) { agent ->
            UsageCard(agent, lookFor(agent.engine, state.engines))
        }
    }
}

private val stamp = DateTimeFormatter.ofPattern("MMM d, h:mm a").withZone(ZoneId.systemDefault())

@Composable
private fun UsageCard(agent: PlanUsage, look: KrewdLook) {
    var expanded by rememberSaveable(agent.engine, agent.account) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val quiet = colors.onSurfaceVariant
    val ink = if (colors.surface.luminance() < .5f) look.color else colors.primary
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CrewFace(look, FaceState.Idle, 40.dp, animate = false)
            Column(Modifier.weight(1f)) {
                Text(agent.name, style = MaterialTheme.typography.titleLarge)
                val checked = agent.checkedAt?.let { runCatching { stamp.format(java.time.Instant.parse(it)) }.getOrNull() }
                if (checked != null) Text("Checked $checked", style = MaterialTheme.typography.bodySmall, color = quiet)
            }
        }
        if (agent.accounts.isNotEmpty()) {
            for (account in agent.accounts) {
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(listOfNotNull(account.label, account.plan?.let(::planName)).joinToString(" · "),
                        Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    if (account.active) Text("Active", color = ink, style = MaterialTheme.typography.labelMedium)
                }
                when {
                    account.needsSignIn -> Text(account.status, color = quiet)
                    account.usage.isEmpty() -> Text("Limits unavailable", color = quiet)
                    else -> account.usage.forEach { UsageBar(PlanLimit(it.minutes, 100 - it.usedPercent, it.resetsAt), ink) }
                }
            }
        } else {
            agent.account?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            agent.windows.forEach { UsageBar(it, ink) }
        }
        val note = when (agent.state) {
            "profile" -> "Billed by ${agent.profile ?: "the gateway"}"
            "signed_out" -> "Signed out"
            "none" -> "No usage command available"
            "error" -> agent.error ?: "Could not check usage"
            else -> if (agent.accounts.isEmpty() && agent.windows.isEmpty()) "No plan limits reported" else null
        }
        if (note != null) Text(note, color = if (agent.state == "error") colors.error else quiet,
            style = MaterialTheme.typography.bodyMedium)
        agent.text?.let { report ->
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.heightIn(min = 44.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("Full report", Modifier.weight(1f), color = quiet, style = MaterialTheme.typography.labelLarge)
                Icon(painterResource(R.drawable.ic_ph_caret_down_24), if (expanded) "Collapse" else "Expand",
                    Modifier.size(18.dp).rotate(if (expanded) 180f else 0f))
            }
            if (expanded) SelectionContainer { Markdown(report, Modifier.fillMaxWidth(), notes = false) }
        }
    }
}

@Composable
private fun UsageBar(window: PlanLimit, accent: Color) {
    val colors = MaterialTheme.colorScheme
    val used = (100 - window.left).coerceIn(0, 100)
    val ink = when {
        used >= 100 -> colors.error
        used < 85 -> accent
        colors.surface.luminance() < .5f -> Color(0xffffcc73)
        else -> Color(0xff865000)
    }
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(windowName(window.minutes), style = MaterialTheme.typography.bodyLarge)
            ResetCountdown(window, Modifier.padding(horizontal = 8.dp))
            Spacer(Modifier.weight(1f))
            Text("$used% used", style = MaterialTheme.typography.titleMedium, color = ink)
        }
        Box(Modifier.fillMaxWidth().height(8.dp).background(colors.surfaceContainerHighest, CircleShape)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(used / 100f).background(ink, CircleShape))
        }
        Text(window.reset?.let { "Resets ${stamp.format(it)}" } ?: "Reset unknown",
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
}
