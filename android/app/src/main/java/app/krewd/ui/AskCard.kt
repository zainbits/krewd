package app.krewd.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import app.krewd.R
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
import app.krewd.data.SharedLocation
import kotlin.math.roundToInt

/**
 * A question from an agent (`krewd ask`): the question, a reply box, Send and Decline. The answer is normal text:
 * it goes back to the agent and stays in the chat. Under Needs you it names the agent ([who]); in a chat it does not.
 * The typed answer survives the app being closed by the system (rememberSaveable).
 */
@Composable
fun AskCard(ask: AgentAsk, viewModel: KrewdViewModel, shape: RoundedCornerShape, who: String? = null, onOpen: (() -> Unit)? = null) {
    when {
        ask.wantsLocation -> LocationAskCard(ask, viewModel, shape, who, onOpen)
        ask.wantsPhone -> PhoneAskCard(ask, viewModel, shape, who, onOpen)
        else -> TextAskCard(ask, viewModel, shape, who, onOpen)
    }
}

/**
 * A phone question (`krewd phone start`): the agent's reason, then Allow on each phone whose Krewd phone control is
 * on (this phone first), or how to turn it on when none is. A phone another chat is using cannot be picked.
 */
@Composable
private fun PhoneAskCard(ask: AgentAsk, viewModel: KrewdViewModel, shape: RoundedCornerShape, who: String?, onOpen: (() -> Unit)?) {
    val context = LocalContext.current
    var busy by rememberSaveable(ask.id) { mutableStateOf(false) }
    var error by rememberSaveable(ask.id) { mutableStateOf<String?>(null) }
    val me = viewModel.deviceId()
    // This phone can always be allowed: its service is off until a chat uses it, then turns on (PhoneControl).
    val phones = listOfNotNull(me?.let { id -> app.krewd.data.PhoneChoice(id, "this phone", ask.phones.firstOrNull { it.id == id }?.busy) }) +
        ask.phones.filter { it.id != me }
    fun allow(id: String) {
        busy = true
        error = null
        viewModel.allowPhone(ask, id) { problem ->
            busy = false
            error = problem
            if (problem == null && id == me && !app.krewd.phone.PhoneControl.turnOn(context)) {
                // Krewd may not switch it on by itself (no one-time adb grant): the owner flips it once now.
                android.widget.Toast.makeText(context, "Turn on Krewd phone control. It turns itself off when the agent is done.",
                    android.widget.Toast.LENGTH_LONG).show()
                runCatching { context.startActivity(app.krewd.phone.PhoneControl.settingsIntent()) }
            }
        }
    }
    val content: @Composable () -> Unit = {
        Column(Modifier.padding(start = 18.dp, end = 16.dp, top = 15.dp, bottom = 13.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(painterResource(R.drawable.ic_phone_act), contentDescription = null, tint = LocalKrewdColors.current.needs, modifier = Modifier.size(18.dp))
                Text(if (who != null) "$who wants to use your phone" else "Wants to use your phone", style = MaterialTheme.typography.labelLarge,
                    color = LocalKrewdColors.current.needs)
            }
            Text(ask.question, style = MaterialTheme.typography.bodyLarge)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            Text("For this chat only: it reads the screen, takes screenshots when it needs to, taps, types and opens apps. " +
                "Phone control turns on now and off when it is done, with Stop in the status bar meanwhile. Every step " +
                "shows here, and it asks before sending anything. Payment apps refuse to pay while it is on: tap Stop first.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (me == null) {
                Text("Pair this phone with Krewd (Settings > Security) to allow it here.", style = MaterialTheme.typography.bodySmall)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { viewModel.cancelAsk(ask) }, enabled = !busy) { Text("Decline") }
            }
            phones.forEach { phone ->
                val label = if (phone.id == me) "Allow on this phone" else "Allow on ${phone.name}"
                Button(onClick = { allow(phone.id) }, enabled = !busy && phone.busy == null, modifier = Modifier.fillMaxWidth()) {
                    Text(if (phone.busy != null) "${phone.name}: another chat is using it" else label)
                }
            }
        }
    }
    if (onOpen != null) {
        Surface(onClick = onOpen, shape = shape, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) { content() }
    } else {
        Surface(shape = shape, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) { content() }
    }
}

@Composable
private fun TextAskCard(ask: AgentAsk, viewModel: KrewdViewModel, shape: RoundedCornerShape, who: String?, onOpen: (() -> Unit)?) {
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

/**
 * A location request from an agent (`krewd location`): its reason, Decline and Share location. Nothing is shared
 * without a tap on Share, each time; Android's own permission is asked only the first time (or until it is given).
 * Share reads the phone's position once, names the place when the phone's geocoder can, and sends both.
 */
@Composable
private fun LocationAskCard(ask: AgentAsk, viewModel: KrewdViewModel, shape: RoundedCornerShape, who: String?, onOpen: (() -> Unit)?) {
    val context = LocalContext.current
    var busy by rememberSaveable(ask.id) { mutableStateOf<String?>(null) }
    var error by rememberSaveable(ask.id) { mutableStateOf<String?>(null) }
    var blocked by rememberSaveable(ask.id) { mutableStateOf(false) }

    fun share() {
        error = null
        busy = "Finding you…"
        readPhoneLocation(context) { location, problem ->
            if (location == null) {
                busy = null
                error = problem
                return@readPhoneLocation
            }
            busy = "Sending…"
            describePlace(context, location.latitude, location.longitude) { address ->
                val shared = SharedLocation(
                    latitude = location.latitude,
                    longitude = location.longitude,
                    accuracy = location.accuracy.toDouble().takeIf { location.hasAccuracy() },
                    time = location.time / 1000.0,
                    address = address,
                )
                viewModel.shareLocation(ask, shared) { failed ->
                    busy = null
                    error = failed
                }
            }
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.any { it }) {
            blocked = false
            share()
        } else {
            blocked = true
            error = "Krewd has no location permission. Allow it (While using the app) in Krewd's settings, then tap Share again."
        }
    }

    fun tapShare() {
        val fine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (fine || coarse) share()
        else permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    val content: @Composable () -> Unit = {
        Column(Modifier.padding(start = 18.dp, end = 16.dp, top = 15.dp, bottom = 13.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(painterResource(R.drawable.ic_ph_map_pin_fill_24), contentDescription = null, tint = LocalKrewdColors.current.needs, modifier = Modifier.size(18.dp))
                Text(if (who != null) "$who asks for your location" else "Asks for your location", style = MaterialTheme.typography.labelLarge,
                    color = LocalKrewdColors.current.needs)
            }
            Text(ask.question, style = MaterialTheme.typography.bodyLarge)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            Text("Shared once, for this task: where you are now, the address when the phone knows it, and a map link.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                if (blocked) {
                    TextButton(onClick = {
                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }) { Text("Settings") }
                }
                OutlinedButton(onClick = { viewModel.cancelAsk(ask) }, enabled = busy == null) { Text("Decline") }
                Button(onClick = { tapShare() }, enabled = busy == null) {
                    if (busy != null) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(busy ?: "Share location")
                }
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
    val uriHandler = LocalUriHandler.current
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(if (ask.wantsLocation) "Asked for your location" else "Asked you", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(ask.question, style = MaterialTheme.typography.bodyMedium)
            val place = ask.location
            if (ask.status == "answered" && ask.wantsLocation && place != null) {
                Text(if (place.auto) "Shared without asking (your setting)" else "You shared", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp))
                Text(place.address ?: place.coordinates, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        listOfNotNull(place.coordinates.takeIf { place.address != null }, place.accuracy?.let { "±${it.roundToInt()} m" }).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { runCatching { uriHandler.openUri(place.mapUrl) } }) { Text("Map") }
                }
            } else if (ask.status == "answered") {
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
