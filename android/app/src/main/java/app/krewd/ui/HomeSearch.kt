package app.krewd.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import app.krewd.KrewdViewModel
import app.krewd.R
import app.krewd.UiState
import app.krewd.constants.ShellDimensions
import app.krewd.data.SessionInfo
import io.github.zainbits.vitreous.GlassShape

/** The search icon's size in Home's header, which the open field grows out of. */
internal val SEARCH_ICON_SIZE = 36.dp

/**
 * Home's search: only an icon in the header until it is tapped ([open]). It is kept above the screens, so going back
 * from a chat it found lands on the same results.
 */
@Stable
class HomeSearch(open: Boolean = false, query: String = "") {
    var open by mutableStateOf(open)
        private set
    var query by mutableStateOf(query)
        private set
    /** The results' place; back at the top whenever the words change. */
    val list = LazyListState()
    /** Set by the icon: the field takes the keyboard once (not again on the way back from a chat). */
    var wantsFocus by mutableStateOf(false)

    fun start() {
        open = true
        wantsFocus = true
    }

    fun type(text: String) {
        query = text
        list.requestScrollToItem(0)
    }

    fun close() {
        open = false
        wantsFocus = false
        type("")
    }
}

@Composable
fun rememberHomeSearch(): HomeSearch = rememberSaveable(
    saver = listSaver(save = { listOf(it.open, it.query) }, restore = { HomeSearch(it[0] as Boolean, it[1] as String) }),
) { HomeSearch() }

/**
 * The chats with every word of [typed] in the title or the latest message (as the row shows it, so a link's hidden
 * address does not match): title matches first, each part newest first. The web's lib/search.ts does the same.
 */
fun findChats(typed: String, chats: List<SessionInfo>): List<SessionInfo> {
    val words = typed.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    fun String.hasAll() = words.all { contains(it, ignoreCase = true) }
    val (byTitle, others) = chats.sortedByDescending { it.updatedAt }.partition { it.title.hasAll() }
    // The plain check first: it is cheap, and leaves few messages to clean of their Markdown.
    return byTitle + others.filter { "${it.title} ${it.lastText}".hasAll() && "${it.title} ${plainPreview(it.lastText)}".hasAll() }
}

/** The open search: the header's icon grown to the left into a field over the title, floating while results scroll. */
@Composable
fun HomeSearchBar(search: HomeSearch, backEnabled: Boolean, modifier: Modifier = Modifier) {
    val grown by animateFloatAsState(if (search.open) 1f else 0f, tween(260, easing = FastOutSlowInEasing), label = "search")
    if (!search.open && grown == 0f) return
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    BackHandler(enabled = search.open && backEnabled) { search.close() }
    BoxWithConstraints(modifier.fillMaxWidth().height(ShellDimensions.TITLE_PILL_HEIGHT), contentAlignment = Alignment.CenterEnd) {
        KrewdPanel(
            backdrop = LocalKrewdBackdrop.current,
            shape = GlassShape.Capsule,
            modifier = Modifier
                .width(lerp(SEARCH_ICON_SIZE, maxWidth, grown))
                .height(lerp(SEARCH_ICON_SIZE, ShellDimensions.TITLE_PILL_HEIGHT, grown)),
        ) {
            Row(Modifier.fillMaxSize().padding(start = lerp(9.dp, 16.dp, grown)), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(painterResource(R.drawable.ic_ph_magnifying_glass_24), contentDescription = null, modifier = Modifier.size(lerp(18.dp, 20.dp, grown)))
                if (search.open) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (search.query.isEmpty()) Text("Search chats", style = MaterialTheme.typography.bodyLarge, color = LocalContentColor.current.copy(alpha = 0.7f), maxLines = 1)
                        BasicTextField(
                            value = search.query,
                            onValueChange = { search.type(it.take(100)) },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = LocalContentColor.current),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                            modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Search chats" },
                        )
                    }
                    IconButton(onClick = search::close) {
                        Icon(painterResource(R.drawable.ic_close_24), contentDescription = "Close search", modifier = Modifier.size(20.dp))
                    }
                    LaunchedEffect(search.wantsFocus) {
                        if (search.wantsFocus) {
                            focus.requestFocus()
                            search.wantsFocus = false
                        }
                    }
                }
            }
        }
    }
}

/** What the search finds, in place of Home's page: the chats, then the archived ones. */
@Composable
internal fun HomeSearchResults(search: HomeSearch, state: UiState, viewModel: KrewdViewModel, padding: PaddingValues) {
    val chats = remember(search.query, state.sessions) { findChats(search.query, state.sessions.filter { !it.archived && !it.manager }) }
    val archived = remember(search.query, state.sessions, state.archived) {
        val listed = state.sessions.filter { !it.archived }.mapTo(HashSet()) { it.id }
        findChats(search.query, state.archived.orEmpty().filter { it.id !in listed })
    }
    val focusManager = LocalFocusManager.current
    val open = { id: String ->
        focusManager.clearFocus()
        viewModel.openSession(id)
    }
    val dir = LocalLayoutDirection.current
    val keyboard = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
    LazyColumn(
        state = search.list,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = padding.calculateStartPadding(dir),
            end = padding.calculateEndPadding(dir),
            top = padding.calculateTopPadding() + ShellDimensions.TITLE_PILL_HEIGHT,
            bottom = maxOf(padding.calculateBottomPadding(), keyboard + ShellDimensions.CONTENT_CLEARANCE),
        ),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        if (chats.isNotEmpty()) {
            item(key = "found-title") { SectionTitle("Chats", chats.size.toString()) }
            items(chats, key = { "found-" + it.id }) { TaskRowItem(it, state, viewModel, onOpen = open) }
        }
        if (archived.isNotEmpty()) {
            item(key = "archived-title") { SectionTitle("Archived", archived.size.toString()) }
            items(archived, key = { "archived-" + it.id }) { chat ->
                Box(Modifier.padding(vertical = 2.dp)) { TaskRow(chat, lookFor(chat.engine, state.engines), onClick = { open(chat.id) }) }
            }
        }
        if (chats.isEmpty() && archived.isEmpty()) item(key = "found-none") {
            Text(
                "No chat has “${search.query.trim()}” in its title or latest message.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 20.dp),
            )
        }
    }
}
