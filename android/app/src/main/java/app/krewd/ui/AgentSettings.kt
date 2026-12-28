package app.krewd.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.krewd.R
import app.krewd.data.ConfigChoice
import app.krewd.data.ConfigOption
import app.krewd.data.EngineInfo
import app.krewd.data.splitModels
import app.krewd.data.toggleOf
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** One agent in a picker: who it is, how it looks, what it is doing, and a short note ("2 running"). */
data class CrewMember(val engine: EngineInfo, val look: KrewdLook, val state: FaceState, val note: String)

/** Agents as tiles with their faces; the picked one is outlined. */
@Composable
fun CrewPicker(members: List<CrewMember>, selected: String?, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    val scroll = members.size > 3
    Row(
        modifier.fillMaxWidth().then(if (scroll) Modifier.horizontalScroll(rememberScrollState()) else Modifier),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        members.forEach { m ->
            val picked = m.engine.id == selected
            Surface(
                onClick = { onPick(m.engine.id) },
                shape = RoundedCornerShape(22.dp),
                color = if (picked) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                border = if (picked) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                modifier = if (scroll) Modifier.width(112.dp) else Modifier.weight(1f),
            ) {
                Box {
                    Column(
                        Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 10.dp, start = 6.dp, end = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        CrewFace(m.look, m.state, 44.dp, description = "${m.engine.name}, ${m.state.label}")
                        Text(m.engine.name, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            m.note,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (m.state == FaceState.NeedsYou) app.krewd.LocalKrewdColors.current.needs else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    if (picked) {
                        Box(
                            Modifier.align(Alignment.TopEnd).padding(8.dp).size(20.dp).background(MaterialTheme.colorScheme.primary, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("✓", color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

/** The agents as faces alone, for the bottom panel's head. */
@Composable
fun CrewFaces(members: List<CrewMember>, selected: String?, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.clip(RoundedCornerShape(14.dp)).background(colors.surfaceContainerHighest).horizontalScroll(rememberScrollState()).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        members.forEach { m ->
            val picked = m.engine.id == selected
            Surface(
                onClick = { onPick(m.engine.id) },
                shape = RoundedCornerShape(11.dp),
                color = if (picked) colors.primary.copy(alpha = 0.16f) else Color.Transparent,
                border = if (picked) BorderStroke(2.dp, colors.primary) else null,
                modifier = Modifier.size(width = 46.dp, height = 34.dp).semantics { this.selected = picked; role = Role.RadioButton },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    CrewFace(m.look, m.state, 26.dp, Modifier.alpha(if (picked) 1f else 0.6f), description = "${m.engine.name}, ${m.state.label}")
                }
            }
        }
    }
}

/** "Default" means the agent asks before acting; say that instead. */
private fun modeLabel(name: String?): String = when {
    name == null -> "Ask first"
    name.equals("default", ignoreCase = true) -> "Ask first"
    else -> name
}

/** Up to three labelled values for the settings line: model, effort and how approvals work. */
fun settingsSummary(options: List<ConfigOption>, selected: (ConfigOption) -> String?, autoApprove: Boolean, legacyMode: String? = null): List<Pair<String, String>> {
    val out = mutableListOf<Pair<String, String>>()
    options.firstOrNull { it.category == "model" }?.let { out += "Model" to (it.nameOf(selected(it)) ?: "?") }
    options.firstOrNull { it.category == "thought_level" }?.let { out += "Effort" to (it.nameOf(selected(it)) ?: "?") }
    val mode = options.firstOrNull { it.isMode }
    out += "Approvals" to if (autoApprove) "Auto" else modeLabel(mode?.nameOf(selected(mode)) ?: legacyMode)
    return out
}

/** A section heading in a sheet; on glass it is the bottom panel's bold small caps in the glass's ink. */
@Composable
fun SheetLabel(text: String, modifier: Modifier = Modifier, trailing: String? = null, compact: Boolean = false) {
    val onGlass = LocalOnGlass.current
    val ink = if (onGlass) LocalContentColor.current.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant
    Row(modifier.fillMaxWidth().padding(top = if (compact) 12.dp else 18.dp, bottom = if (compact) 6.dp else 8.dp, start = 4.dp, end = 4.dp)) {
        Text(
            if (onGlass) text.uppercase() else text,
            style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
            fontWeight = if (onGlass) FontWeight.Bold else null,
            letterSpacing = if (onGlass) androidx.compose.ui.unit.TextUnit(0.8f, androidx.compose.ui.unit.TextUnitType.Sp) else androidx.compose.ui.unit.TextUnit.Unspecified,
            color = ink,
            modifier = Modifier.weight(1f),
        )
        if (trailing != null) Text(trailing, style = MaterialTheme.typography.labelMedium, color = ink)
    }
}

/** A short list as one bar of segments, the picked one filled (an agent's setting with short names, Grid and List). */
@Composable
fun PanelSegments(labels: List<String>, picked: Int, onPick: (Int) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, quiet: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().background(if (quiet) colors.surfaceContainerHigh else colors.surfaceContainerHighest, RoundedCornerShape(16.dp)).padding(4.dp)) {
        labels.forEachIndexed { i, label ->
            val on = i == picked
            Surface(
                onClick = { if (!on) onPick(i) },
                enabled = enabled,
                shape = RoundedCornerShape(12.dp),
                color = if (!on) Color.Transparent else if (quiet) colors.secondaryContainer else colors.primary,
                contentColor = if (!on) colors.onSurface else if (quiet) colors.onSecondaryContainer else colors.onPrimary,
                modifier = Modifier.weight(1f).height(38.dp).semantics { selected = on },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Whether these names fit side by side in [PanelSegments] on a phone. */
private fun fitSegments(names: List<String>) = names.sumOf { it.length + 3 } <= 36

/** By the ids Claude Code and Codex use; a mode of another agent shows its first letter. */
private val MODE_ICONS = mapOf(
    "default" to R.drawable.ic_ph_hand_24, "acceptEdits" to R.drawable.ic_ph_pencil_24, "plan" to R.drawable.ic_ph_list_checks_24,
    "auto" to R.drawable.ic_ph_magic_wand_24, "bypassPermissions" to R.drawable.ic_ph_lock_open_24,
    "read-only" to R.drawable.ic_ph_eye_24, "workspace-write" to R.drawable.ic_ph_folder_24,
    "agent" to R.drawable.ic_ph_magic_wand_24, "agent-full-access" to R.drawable.ic_ph_lock_open_24,
)
private val TILE_ICONS = mapOf(
    "ultracode" to R.drawable.ic_ph_lightning_24, "fast-mode" to R.drawable.ic_ph_gauge_24, "collaboration_mode" to R.drawable.ic_ph_list_checks_24,
)
private val MODE_WORD = Regex(" mode$", RegexOption.IGNORE_CASE)
private const val AUTO_APPROVE = "krewd:auto-approve"

/**
 * Whatever settings the agent advertises over ACP (model, effort, approvals, its own switches), turned into controls: the
 * model as a headline that opens the list, effort as a track under it, approvals as icons, and every switch as a tile.
 * Nothing here knows a model's name: the list is the agent's (data/AgentOptions.kt sorts it).
 *
 * [onPick] and [onAutoApprove] may return the request they started: the pick shows until it is done, then what
 * [selected] says. [listing] is whether the models stand in the settings' place; the panel hides the rest meanwhile.
 */
@Composable
fun AgentOptions(
    options: List<ConfigOption>,
    selected: (ConfigOption) -> String?,
    enabled: Boolean,
    onPick: (ConfigOption, String) -> Job?,
    autoApprove: Boolean,
    onAutoApprove: (Boolean) -> Job?,
    modifier: Modifier = Modifier,
    listing: MutableState<Boolean> = remember { mutableStateOf(false) },
) {
    val scope = rememberCoroutineScope()
    val held = remember { mutableStateMapOf<String, String>() }
    fun hold(id: String, value: String, sent: Job?) {
        if (sent == null) return
        held[id] = value
        // A newer pick of the same setting keeps its own hold.
        scope.launch { sent.join(); if (held[id] == value) held.remove(id) }
    }
    val valueOf = { o: ConfigOption -> held[o.id] ?: selected(o) }
    val pick = { o: ConfigOption, value: String -> if (value != valueOf(o)) hold(o.id, value, onPick(o, value)) }

    val all = ConfigOption.ordered(options)
    val model = all.firstOrNull { it.category == "model" }
    val effort = all.firstOrNull { it.category == "thought_level" }
    val mode = all.firstOrNull { it.isMode }
    val others = all.filter { it !== model && it !== effort && it !== mode }
    val auto = held[AUTO_APPROVE]?.let { it == "on" } ?: autoApprove
    // Back from the longer list, the model picked there is in sight.
    val hero = remember { BringIntoViewRequester() }
    var wasListing by remember { mutableStateOf(false) }
    LaunchedEffect(listing.value) { if (wasListing && !listing.value) hero.bringIntoView(); wasListing = listing.value }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (listing.value && model != null) {
            ModelList(model, valueOf(model), enabled, onBack = { listing.value = false }) { pick(model, it); listing.value = false }
            return@Column
        }
        if (model != null || effort != null) {
            Surface(shape = CARD_SHAPE, color = MaterialTheme.colorScheme.surfaceContainerHighest, contentColor = MaterialTheme.colorScheme.onSurface, modifier = Modifier.fillMaxWidth().bringIntoViewRequester(hero)) {
                Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val head: @Composable (Int) -> Unit = { step ->
                        AgentHead(model, model?.let(valueOf), effort?.choices?.getOrNull(step)?.name ?: "No".takeIf { effort != null }, enabled) { listing.value = true }
                    }
                    if (effort == null) head(-1)
                    else StepTrack("Effort", effort.choices.map { it.name }, effort.choices.indexOfFirst { it.value == valueOf(effort) }, enabled, onPick = { pick(effort, effort.choices[it].value) }, head = head)
                }
            }
        }
        if (mode != null) {
            IconSegments(mode.choices.map { IconSegment(it.value, modeLabel(it.name), it.description, MODE_ICONS[it.value]) }, valueOf(mode), enabled) { pick(mode, it) }
        }
        others.filter { toggleOf(it) == null }.forEach { o ->
            Column {
                SheetLabel(o.name, compact = true)
                if (fitSegments(o.choices.map { it.name })) PanelSegments(o.choices.map { it.name }, o.choices.indexOfFirst { it.value == valueOf(o) }, onPick = { pick(o, o.choices[it].value) }, enabled = enabled)
                else ListChoice(o.choices, valueOf(o), enabled) { pick(o, it) }
            }
        }
        ToggleTiles(
            others.mapNotNull { o ->
                val toggle = toggleOf(o) ?: return@mapNotNull null
                val on = valueOf(o) == toggle.on.value
                ToggleItem(TILE_ICONS[o.id] ?: R.drawable.ic_ph_sliders_24, o.name.replace(MODE_WORD, ""), (if (on) toggle.on else toggle.off).name, o.description, on) { pick(o, (if (it) toggle.on else toggle.off).value) }
            } + ToggleItem(
                R.drawable.ic_ph_shield_check_24, "Auto-approve", if (auto) "On" else "Off",
                if (auto) "Krewd answers the agent's prompts for you" else "You OK each prompt from the Krewd tab", auto,
            ) { hold(AUTO_APPROVE, if (it) "on" else "off", onAutoApprove(it)) },
            enabled,
        )
    }
}

/** The model as a headline that opens the list, and the effort in words at its end. */
@Composable
private fun AgentHead(model: ConfigOption?, value: String?, effort: String?, enabled: Boolean, onList: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            if (model != null) {
                val name = model.nameOf(value) ?: "Model"
                val opens = model.choices.size > 1
                Row(
                    Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .then(if (opens) Modifier.clickable(enabled, onClickLabel = "Change the model", role = Role.Button, onClick = onList).semantics { contentDescription = "Model: $name" } else Modifier)
                        .heightIn(min = 34.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        name, style = MaterialTheme.typography.titleLarge, fontSize = 19.sp, lineHeight = 24.sp, letterSpacing = (-0.2).sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                    )
                    if (opens) Icon(painterResource(R.drawable.ic_ph_caret_down_24), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(16.dp))
                }
            }
        }
        if (effort != null) {
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(color = colors.primary, fontWeight = FontWeight.Bold)) { append(effort) }
                    append(" effort")
                },
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1,
            )
        }
    }
}

/** The agent's models in the settings' place, with the older versions folded away. Back returns to the settings. */
@Composable
private fun ModelList(option: ConfigOption, value: String?, enabled: Boolean, onBack: () -> Unit, onPick: (String) -> Unit) {
    val (current, older) = remember(option.choices) { splitModels(option.choices) }
    var unfolded by remember { mutableStateOf(older.any { it.value == value }) }
    val top = remember { BringIntoViewRequester() }
    LaunchedEffect(Unit) { top.bringIntoView() }
    BackHandler(onBack = onBack)
    Row(
        Modifier.bringIntoViewRequester(top).clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = "Back to the settings", role = Role.Button, onClick = onBack).heightIn(min = 40.dp).padding(start = 2.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(painterResource(R.drawable.ic_ph_caret_left_24), contentDescription = null, modifier = Modifier.size(18.dp))
        Text("Model", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
    PickList(current, value, enabled, onPick)
    if (older.isEmpty()) return
    val turn by animateFloatAsState(if (unfolded) 180f else 0f, label = "fold")
    Row(
        Modifier.fillMaxWidth().clip(CARD_SHAPE).clickable(role = Role.Button) { unfolded = !unfolded }.semantics { stateDescription = if (unfolded) "Open" else "Closed" }.heightIn(min = 42.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        val ink = MaterialTheme.colorScheme.primary
        Text("${older.size} older model${if (older.size == 1) "" else "s"}", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = ink)
        Icon(painterResource(R.drawable.ic_ph_caret_down_24), contentDescription = null, tint = ink, modifier = Modifier.size(16.dp).rotate(turn))
    }
    if (unfolded) PickList(older, value, enabled, onPick)
}

/** A list to pick one from: rounded at its ends, tight between. Picking the one it has only leaves the list. */
@Composable
private fun PickList(choices: List<ConfigChoice>, picked: String?, enabled: Boolean, onPick: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().clip(CARD_SHAPE), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        choices.forEach { c ->
            val on = c.value == picked
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(if (on) colors.secondaryContainer else colors.surfaceContainerHighest)
                    .selectable(on, enabled, Role.RadioButton) { onPick(c.value) }
                    .heightIn(min = 52.dp)
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(c.name, style = MaterialTheme.typography.titleSmall, color = if (on) colors.onSecondaryContainer else colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!c.description.isNullOrBlank() && c.description != c.name) Text(c.description, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (on) Icon(painterResource(R.drawable.ic_ph_check_24), contentDescription = null, tint = colors.primary, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/** Choices as a connected list: rounded at the ends, tight in the middle. */
@Composable
private fun ListChoice(choices: List<ConfigChoice>, selected: String?, enabled: Boolean, onPick: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        choices.forEachIndexed { i, choice ->
            val top = if (i == 0) 20.dp else 6.dp
            val bottom = if (i == choices.lastIndex) 20.dp else 6.dp
            Surface(
                onClick = { if (choice.value != selected) onPick(choice.value) },
                enabled = enabled,
                shape = RoundedCornerShape(top, top, bottom, bottom),
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = choice.value == selected, onClick = null, enabled = enabled, modifier = Modifier.padding(6.dp))
                    Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                        Text(choice.name, style = MaterialTheme.typography.titleSmall)
                        if (!choice.description.isNullOrBlank() && choice.description != choice.name) {
                            Text(choice.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
