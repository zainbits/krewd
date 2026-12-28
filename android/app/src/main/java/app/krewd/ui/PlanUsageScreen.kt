package app.krewd.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import app.krewd.Connection
import app.krewd.KrewdViewModel
import app.krewd.R
import app.krewd.UiState
import app.krewd.data.PlanUsage
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Settings > Plan usage: how much of each agent's subscription limits (5-hour, weekly...) is used. Only an agent on
 * its sign-in account has them; each one's own usage command answers (Claude Code `/usage`, Codex `/status`), and
 * the page shows that answer as the agent wrote it. A page of its own, without the nav bar: Back returns to Settings.
 */
@Composable
fun PlanUsageScreen(state: UiState, viewModel: KrewdViewModel, padding: PaddingValues) {
    BackHandler { viewModel.closeSettingsPage() }
    val online = state.connection is Connection.Online
    val agents = state.planUsage
    val loading = state.planUsageLoading
    // Back online after a failed or missing answer: ask by itself (the server keeps answers a minute).
    LaunchedEffect(online) {
        if (online && (agents == null || state.planUsageError != null)) viewModel.loadPlanUsage(refresh = false)
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = padding,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "head") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { viewModel.closeSettingsPage() }) {
                    Icon(painterResource(R.drawable.ic_chevron_left_24), contentDescription = "Back to Settings")
                }
                Text("Plan usage", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    if (loading) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    else IconButton(onClick = { viewModel.loadPlanUsage(refresh = true) }, enabled = online) {
                        Icon(painterResource(R.drawable.ic_refresh_24), contentDescription = "Check again")
                    }
                }
            }
        }
        item(key = "about") {
            Text(
                "How much of each agent's plan limits is used, in the agent's own words. Only an agent on its sign-in " +
                    "account has plan limits; one on a profile is billed by its gateway. Checking costs no tokens.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        val problem = when {
            !online -> "Offline: plan usage needs a connection to Krewd."
            state.planUsageError != null -> "Could not check: ${state.planUsageError}"
            else -> null
        }
        if (problem != null) item(key = "problem") {
            SectionCard {
                Text(problem, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                if (online) OutlinedButton(
                    onClick = { viewModel.loadPlanUsage(refresh = false) },
                    enabled = !loading,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Try again") }
            }
        }
        if (agents == null) {
            if (loading) item(key = "asking") {
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("Asking the agents… this takes a few seconds.", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        } else if (agents.isEmpty()) {
            item(key = "empty") { SectionCard { Text("No agents are set up.", style = MaterialTheme.typography.bodyMedium) } }
        } else {
            items(agents, key = { it.engine }) { agent -> AgentUsageCard(agent) }
        }
    }
}

@Composable
private fun AgentUsageCard(agent: PlanUsage) {
    SectionCard {
        Text(agent.name, style = MaterialTheme.typography.titleMedium)
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        val line: String? = when (agent.state) {
            "ok" -> listOfNotNull(agent.account, agent.command?.let { "From its $it" }, checkedAt(agent.checkedAt)).joinToString(" · ")
            "profile" -> "Runs on ${agent.profile?.let { "the $it profile" } ?: "a profile"}: billed by that gateway, so no plan limits. " +
                "Switch it to its sign-in account under Settings > Agents to see them."
            "signed_out" -> "Not signed in. Sign in under Settings > Agents to see its plan limits."
            "none" -> "This agent has no usage command, so Krewd cannot ask it." + (checkedAt(agent.checkedAt)?.let { " · $it" } ?: "")
            else -> listOfNotNull(agent.error ?: "The check failed.", checkedAt(agent.checkedAt)).joinToString(" · ")
        }
        if (!line.isNullOrBlank()) Text(
            line,
            style = MaterialTheme.typography.bodySmall,
            color = if (agent.state == "error") MaterialTheme.colorScheme.error else muted,
        )
        agent.text?.let { text ->
            SelectionContainer { Markdown(text, Modifier.fillMaxWidth(), notes = false) }
        }
    }
}

private val CHECKED = DateTimeFormatter.ofPattern("HH:mm")

/** "Checked at 23:41" in the phone's time zone, from the server's ISO time; null when unknown or unreadable. */
private fun checkedAt(iso: String?): String? = iso?.let {
    runCatching { "Checked at " + OffsetDateTime.parse(it).atZoneSameInstant(ZoneId.systemDefault()).format(CHECKED) }.getOrNull()
}
