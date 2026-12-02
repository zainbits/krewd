package app.krewd.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.krewd.Connection
import app.krewd.KrewdViewModel
import app.krewd.UiState
import app.krewd.data.Device
import app.krewd.data.OwnerKey

/**
 * Settings > Security: set this phone up with an owner passkey (on the security key or kept by the phone's password
 * manager), see or remove the owner's phones and browsers, and add or remove owner keys.
 */
@Composable
fun SecurityCard(state: UiState, viewModel: KrewdViewModel) {
    val settings = state.settings
    val online = state.connection is Connection.Online
    val busy = state.securityStep != null
    var name by remember { mutableStateOf(android.os.Build.MODEL) }
    var error by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<Device?>(null) }
    var removingKey by remember { mutableStateOf<OwnerKey?>(null) }
    LaunchedEffect(online, settings.paired) { if (online && settings.paired) viewModel.loadSecurity() }

    val keys = state.ownerKeys.orEmpty()


    state.securityStep?.let { step ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Owner key") },
            text = { Text(step) },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { viewModel.cancelKeyStep() }) { Text("Cancel") } },
        )
    }
    removing?.let { device ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${device.name}?") },
            text = { Text(if (device.current) "This phone stops working with Krewd until you set it up again with an owner key." else "That phone can no longer use Krewd. Confirm with an owner key.") },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    error = null
                    viewModel.removeDevice(device) { error = it }
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
    removingKey?.let { key ->
        val phones = state.devices.orEmpty().filter { it.key == key.id }
        AlertDialog(
            onDismissRequest = { removingKey = null },
            title = { Text("Remove ${key.name}?") },
            text = {
                Text(
                    (if (key.onSecurityKey) "Krewd stops accepting this passkey on your security key. "
                     else "Krewd stops accepting this passkey. Delete it from your password manager too if you like. ") +
                        (if (phones.isEmpty()) "No phone was added with it."
                         else "Phones added with it are removed too: " + phones.joinToString { it.name + if (it.current) " (this phone)" else "" } + ".")
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    removingKey = null
                    error = null
                    viewModel.removeOwnerKey(key) { error = it }
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { removingKey = null }) { Text("Cancel") } },
        )
    }

    SectionCard {
        Text("Security", style = MaterialTheme.typography.titleMedium)
        if (!settings.paired) {
            val firstSetup = settings.token.isNotBlank()
            Text(
                if (firstSetup)
                    "Set Krewd up with an owner passkey: on your security key (YubiKey: its PIN and a touch; it never leaves the key), " +
                        "or kept by this phone's password manager. Krewd then trusts only your phones and browsers: this phone proves itself " +
                        "with its own key, your fingerprint confirms sign-ins and gateway keys, and adding a phone needs an owner key. The setup token stops working."
                else
                    "Set this phone up with your Krewd passkey: plug your security key into the USB-C port or hold it to the back (then its PIN and a touch), " +
                        "or use the passkey synced to this phone by your password manager.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = name, onValueChange = { name = it }, label = { Text("This phone's name") }, singleLine = true,
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
            )
            if (firstSetup) {
                Button(
                    onClick = { error = null; viewModel.pairPhone(name, onSecurityKey = true) { error = it } },
                    enabled = settings.addresses.isNotEmpty() && !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Set up with security key") }
                OutlinedButton(
                    onClick = { error = null; viewModel.pairPhone(name) { error = it } },
                    enabled = settings.addresses.isNotEmpty() && !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Set up with phone passkey") }
            } else {
                Button(
                    onClick = { error = null; viewModel.pairPhone(name) { error = it } },
                    enabled = settings.addresses.isNotEmpty() && !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Set up with passkey") }
            }
        } else {
            Text(
                "This phone signs in with its own key. Sign-ins and gateway keys need your fingerprint; adding or removing a phone, a browser or an owner key needs an owner passkey.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text("Phones and browsers", style = MaterialTheme.typography.titleSmall)
            state.devices?.forEach { device ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(device.name + if (device.current) " (this phone)" else "", style = MaterialTheme.typography.bodyLarge)
                        val via = keys.firstOrNull { it.id == device.key }?.name
                        Text("Added ${localTime(device.createdAt)}" + (via?.let { " with $it" } ?: "") +
                                (device.lastSeen?.let { ", last seen ${localTime(it)}" } ?: ""),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { removing = device }, enabled = online && !busy) { Text("Remove") }
                }
            }
            Text("Owner keys", style = MaterialTheme.typography.titleSmall)
            keys.forEach { key ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(key.name, style = MaterialTheme.typography.bodyLarge)
                        Text(key.label,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { removingKey = key }, enabled = online && !busy && keys.size > 1) { Text("Remove") }
                }
            }
            if (state.passkeyRpId != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { error = null; viewModel.addOwnerKey("security-key") { error = it } },
                        enabled = online && !busy && keys.isNotEmpty(), modifier = Modifier.weight(1f),
                    ) { Text("Add security key") }
                    OutlinedButton(
                        onClick = { error = null; viewModel.addOwnerKey("passkey") { error = it } },
                        enabled = online && !busy && keys.isNotEmpty(), modifier = Modifier.weight(1f),
                    ) { Text("Add phone passkey") }
                }
            }
            if (state.ownerKeys != null && state.passkeyRpId == null) {
                Text("Passkeys are off on the server (KREWD_PASSKEY_RP_ID in krewd.env).",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                "New phone: install Krewd, open the code from ./master.sh token on it (or enter the address), then use your passkey (security key or phone). " +
                    "Lost every owner key: ./master.sh security reset on the server.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
    }
}

/** An ISO time from the server, in this phone's time zone: "14 Nov, 01:29". */
private fun localTime(iso: String): String = runCatching {
    java.time.OffsetDateTime.parse(iso).atZoneSameInstant(java.time.ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofPattern("d MMM, HH:mm"))
}.getOrDefault(iso.take(10))
