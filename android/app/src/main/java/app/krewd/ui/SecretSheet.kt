package app.krewd.ui

import app.krewd.BuildConfig

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import app.krewd.KrewdViewModel
import app.krewd.data.SecretAsk

/** A sign-in request under Needs you: what the agent wants to sign in to, and a button to fill it. */
@Composable
fun SecretCard(ask: SecretAsk, engineName: String, shape: RoundedCornerShape, onFill: () -> Unit, onOpen: () -> Unit) {
    Surface(onClick = onOpen, shape = shape, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 18.dp, end = 16.dp, top = 15.dp, bottom = 13.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(when {
                ask.sudo -> "$engineName asks to run an admin command"
                ask.command != null -> "$engineName needs a secret for a command"
                else -> "$engineName needs you to sign in"
            }, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (ask.command != null) CommandText(ask.command, sudo = ask.sudo) else Text(ask.site, style = MaterialTheme.typography.titleMedium)
            if (ask.reason.isNotBlank()) Text(ask.reason, style = MaterialTheme.typography.bodyMedium)
            SudoWarnings(ask.warnings)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Button(onClick = onFill) { Text(if (ask.sudo) "Review" else "Fill in") }
            }
        }
    }
}

/**
 * The secure sheet for a sign-in request: real username/password fields that tell password managers which website
 * they belong to (so Bitwarden and others offer the saved login for that site), or paste, no screenshots or screen recording, no keyboard learning. Send asks for the fingerprint, then Krewd types
 * the values into the page and submits it; the agent only hears whether it worked.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SecretSheet(ask: SecretAsk, viewModel: KrewdViewModel, onDismiss: () -> Unit) {
    val values = remember(ask.id) { mutableStateMapOf<String, String>() }
    var shown by remember(ask.id) { mutableStateOf(false) }
    var sending by remember(ask.id) { mutableStateOf(false) }
    var error by remember(ask.id) { mutableStateOf<String?>(null) }
    val activity = LocalActivity.current
    val site = remember(ask.id) { SiteAddress.of(ask.origin) }
    // No screenshots or screen recording while the sheet is open; the demo build allows them, for the videos.
    val secure = !BuildConfig.DEMO
    DisposableEffect(Unit) {
        if (secure) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            if (secure) activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            values.clear()
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        properties = ModalBottomSheetProperties(securePolicy = if (secure) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 16.dp)
                .imePadding().navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(when {
                ask.sudo -> "Run as admin (sudo)?"
                ask.command != null -> "Secret for a command"
                else -> "Sign in on ${ask.site}"
            }, style = MaterialTheme.typography.titleLarge)
            if (ask.reason.isNotBlank()) Text(ask.reason, style = MaterialTheme.typography.bodyMedium)
            ask.command?.let { CommandText(it, sudo = ask.sudo, full = ask.sudo) }
            if (ask.sudo && ask.cwd != null) Text("In ${ask.cwd}", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            SudoWarnings(ask.warnings)
            Text(
                when {
                    ask.sudo -> "Approving runs exactly this command as root, once. Type this computer's password: it goes only to sudo, never to the agent, the chat or a file. Every admin command asks again."
                    ask.command != null -> "Only this phone sees what you type. After your fingerprint, Krewd hands it to this one command, once; it is never shown to the agent, put in the chat or kept."
                    else -> "Only this phone sees what you type. Krewd types it into the page and submits it; the agent never sees it."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ask.fields.forEach { field ->
                SiteField(
                    label = field.label,
                    kind = field.kind,
                    name = field.name,
                    site = site,
                    enabled = !sending,
                    shown = shown,
                    onValueChange = { values[field.name] = it },
                    trailing = if (field.kind == "password") {
                        { TextButton(onClick = { shown = !shown }) { Text(if (shown) "Hide" else "Show") } }
                    } else null,
                )
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                OutlinedButton(onClick = { viewModel.cancelSecret(ask); onDismiss() }, enabled = !sending) { Text("Decline") }
                Button(
                    enabled = !sending && ask.fields.all { !values[it.name].isNullOrEmpty() },
                    onClick = {
                        sending = true
                        error = null
                        viewModel.fillSecret(ask, ask.fields.associate { it.name to values[it.name].orEmpty() }) { problem ->
                            sending = false
                            if (problem == null) onDismiss() else error = problem
                        }
                    },
                ) { Text(if (sending) "Sending…" else if (ask.sudo) "Approve and run" else "Send") }
            }
        }
    }
}

/** The command a secret goes to, as the agent will run it; an admin command shows whole in the sheet, with `sudo`. */
@Composable
private fun CommandText(command: String, sudo: Boolean = false, full: Boolean = false) {
    Text(if (sudo) "sudo $command" else command, style = MaterialTheme.typography.bodyMedium,
        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
        color = app.krewd.LocalKrewdColors.current.needs, maxLines = if (full) Int.MAX_VALUE else 4,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
}

/** What to read twice before approving an admin command. Only a warning: the owner decides. */
@Composable
private fun SudoWarnings(warnings: List<String>) {
    warnings.forEach { warning ->
        Text("⚠ $warning", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    }
}
