package app.krewd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.krewd.Connection
import app.krewd.KrewdViewModel
import app.krewd.LocalKrewdColors
import app.krewd.R
import app.krewd.UiState
import app.krewd.data.BoardCard
import app.krewd.data.CardRef
import app.krewd.data.MadeTone
import app.krewd.data.Stage
import app.krewd.data.madeLine

/**
 * The cards a turn put on the task board, under its reply (the web's `ui/MadeCards.tsx`): each stands as it is on the
 * board now, opens on a tap, and can be assigned here.
 */
@Composable
fun MadeCards(cards: List<CardRef>, state: UiState, viewModel: KrewdViewModel, known: (String) -> Boolean) {
    val colors = MaterialTheme.colorScheme
    val online = state.connection is Connection.Online
    // Assigned from here: Undo stands where Assign was, until the manager has planned the card.
    var assigned by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val waiting = cards.map { it.id }.filter { state.card(it)?.stage == Stage.Backlog }
    val assign = { ids: List<String> -> assigned = (assigned + ids).distinct(); viewModel.assignCards(ids) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp).heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (cards.size == 1) "Added to the board" else "${cards.size} cards added to the board",
                style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f),
            )
            if (waiting.size > 1) TextButton(onClick = { assign(waiting) }, enabled = online) { Text("Assign all") }
        }
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            cards.forEachIndexed { i, ref ->
                val card = state.card(ref.id)
                // A card's chat has its id, also once the card has left the board.
                val open: (() -> Unit)? = if (card != null) ({ viewModel.openMadeCard(card) }) else if (known(ref.id)) ({ viewModel.openChatFrom(ref.id) }) else null
                val (line, tone) = card?.let { madeLine(it, state.board?.times.orEmpty()) } ?: ("Not on the board any more" to MadeTone.Plain)
                Surface(shape = groupShape(i, cards.size), color = colors.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            Modifier.weight(1f).then(if (open != null) Modifier.clickable(onClick = open) else Modifier).heightIn(min = 64.dp)
                                .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MadeMark(card, state, 36.dp)
                            Column(Modifier.weight(1f)) {
                                Text(card?.title ?: ref.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                MadeWords(line, tone)
                            }
                        }
                        when {
                            card?.stage == Stage.Backlog -> FilledTonalButton(onClick = { assign(listOf(card.id)) }, enabled = online, modifier = Modifier.padding(end = 10.dp)) { Text("Assign") }
                            card?.stage == Stage.Assigned && !card.planned && card.id in assigned -> TextButton(
                                onClick = { assigned = assigned - card.id; viewModel.moveCard(card.id, Stage.Backlog) }, enabled = online, modifier = Modifier.padding(end = 6.dp),
                            ) { Text("Undo") }
                            open != null -> Icon(painterResource(R.drawable.ic_chevron_right_24), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.padding(end = 12.dp).size(20.dp))
                        }
                    }
                }
            }
        }
    }
}

/** Its agent's face once it has a chat, else the board's sign. */
@Composable
internal fun MadeMark(card: BoardCard?, state: UiState, size: Dp) {
    val colors = MaterialTheme.colorScheme
    if (card?.sessionId != null) {
        Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            CrewFace(lookFor(card.engine ?: state.board?.engine, state.engines), cardFace(card, state), if (size > 30.dp) 30.dp else size, animate = card.stage == Stage.Progress)
        }
    } else Box(
        Modifier.size(size).then(if (size > 30.dp) Modifier.background(colors.surfaceContainerHighest, RoundedCornerShape(11.dp)) else Modifier), contentAlignment = Alignment.Center,
    ) { Icon(painterResource(R.drawable.ic_nav_board_24), contentDescription = null, tint = colors.primary, modifier = Modifier.size(20.dp)) }
}

@Composable
internal fun MadeWords(line: String, tone: MadeTone) {
    val colors = MaterialTheme.colorScheme
    val krewd = LocalKrewdColors.current
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (tone == MadeTone.Needs) Box(Modifier.size(8.dp).background(krewd.needs, CircleShape))
        Text(
            line, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = when (tone) {
                MadeTone.Plain -> colors.onSurfaceVariant
                MadeTone.Needs -> colors.onSurface
                MadeTone.Works -> colors.primary
                MadeTone.Done -> krewd.ok
            },
        )
    }
}
