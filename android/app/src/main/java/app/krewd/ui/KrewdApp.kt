package app.krewd.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.widget.Toast
import app.krewd.Connection
import app.krewd.KrewdViewModel
import app.krewd.NavTab
import app.krewd.R
import app.krewd.constants.ShellDimensions
import io.github.zainbits.cohesion.GlassMode
import io.github.zainbits.cohesion.ProvideGlass
import io.github.zainbits.cohesion.glassSource
import io.github.zainbits.cohesion.rememberGlassBackdrop
import io.github.zainbits.cohesion.rememberGlassThrottled
import io.github.zainbits.meniscus.MeniscusGlass
import io.github.zainbits.meniscus.MeniscusNavBar
import io.github.zainbits.meniscus.MeniscusNavBarDefaults
import io.github.zainbits.meniscus.MeniscusNavItem

// Phosphor icons (MIT): outlined on the bar, filled in the selected pill.
private enum class Tab(val title: String, val label: String, val icon: Int, val selectedIcon: Int) {
    Tasks("Crew", "Tasks", R.drawable.ic_nav_tasks_24, R.drawable.ic_nav_tasks_fill_24),
    Board("Board", "Board", R.drawable.ic_nav_board_24, R.drawable.ic_nav_board_fill_24),
    Routines("Routines", "Routines", R.drawable.ic_nav_routines_24, R.drawable.ic_nav_routines_fill_24),
    Browser("Browser", "Browser", R.drawable.ic_nav_browser_24, R.drawable.ic_nav_browser_fill_24),
    Settings("Settings", "Settings", R.drawable.ic_nav_settings_24, R.drawable.ic_nav_settings_fill_24),
}

private val navItems = Tab.entries.map { MeniscusNavItem(it.label, it.icon, it.selectedIcon) }

@Composable
fun KrewdApp(viewModel: KrewdViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val tabIndex = state.navTab
    val context = LocalContext.current
    val landscape = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
    // Each list's place lives here, above the screens: opening a chat disposes the screen under it, and going back
    // must land where you were, not at the top.
    val tasksList = rememberLazyListState()
    val boardList = rememberLazyListState()
    val routinesList = rememberLazyListState()
    val settingsList = rememberLazyListState()
    val routineList = rememberSaveable(state.openRoutineId, saver = LazyListState.Saver) { LazyListState() }

    LaunchedEffect(state.message) {
        state.message?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.dismissMessage()
        }
    }
    LaunchedEffect(state.connection) {
        if (state.connection == Connection.NotSetUp) viewModel.navigate(NavTab.SETTINGS)
    }
    BackHandler(enabled = state.openSessionId == null && state.openRoutineId == null && state.openCardId == null && tabIndex != NavTab.TASKS) { viewModel.backFromTab() }
    BackHandler(enabled = state.openSessionId == null && state.openRoutineId != null) { viewModel.closeRoutine() }
    BackHandler(enabled = state.openSessionId == null && state.openCardId != null) { viewModel.closeCard() }
    BackHandler(enabled = state.openSessionId != null) { viewModel.backFromChat() }

    state.confirmStop?.let { id ->
        AlertDialog(
            onDismissRequest = { viewModel.answerStop(false) },
            title = { Text("Stop this task?") },
            text = { Text(state.sessions.firstOrNull { it.id == id }?.title ?: "The running turn ends and queued messages are dropped.") },
            confirmButton = { TextButton(onClick = { viewModel.answerStop(true) }) { Text("Stop") } },
            dismissButton = { TextButton(onClick = { viewModel.answerStop(false) }) { Text("Keep running") } },
        )
    }

    // Depth: 0 tabs, 1 a routine's page, 2 a board card's page, 3 a task's chat (from such a page, back returns to it),
    // 4 a card's page opened from a chat.
    val depth = when {
        state.openSessionId != null -> 3
        state.openCardId != null -> if (state.cardOverChat) 4 else 2
        state.openRoutineId != null -> 1
        else -> 0
    }
    // Liquid glass: the Settings switch, off by itself in battery saver or heat (then Settings shows it off).
    val glassThrottled = rememberGlassThrottled()
    val darkGlass = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    // The glass takes the wallpaper's colour (Monet): fully tinted glass is the theme's surface container, not black.
    val glassTint = if (darkGlass) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.surfaceContainerLow
    val glass = KrewdGlass(on = state.glassEnabled && !glassThrottled, throttled = glassThrottled, clarity = state.glassClarity, dark = darkGlass, tint = glassTint)
    // The tab screens are what the nav bar's glass (Meniscus) shows through.
    val tabsBackdrop = rememberGlassBackdrop()
    val homeAsk = rememberHomeAsk()
    val boardUi = remember { BoardUi() }
    val projectUi = remember { ProjectUi() }
    // The card last open, so its page stays drawn while it slides away.
    val lastCard = remember { arrayOfNulls<app.krewd.data.BoardCard>(1) }
    state.card(state.openCardId)?.let { lastCard[0] = it }
    // A sheet belongs to the screen it was opened on.
    LaunchedEffect(state.openSessionId, state.openCardId, tabIndex) { boardUi.sheet = null; projectUi.sheet = null }
    val homeSearch = rememberHomeSearch()
    LaunchedEffect(tabIndex) { if (tabIndex != NavTab.TASKS) homeSearch.close() }
    // A share sent to New chat: the Ask Krewd sheet opens with it attached.
    LaunchedEffect(state.askNewTask) {
        if (state.askNewTask > 0) {
            homeAsk.open(null)
            viewModel.newTaskAsked()
        }
    }
    // In-window menus (glass over the screen behind them) open here, over everything.
    val menuHost = remember { GlassMenuHost() }
    val navGlass = remember(tabsBackdrop, glass.on) { if (glass.on) MeniscusGlass(tabsBackdrop) else null }
    CompositionLocalProvider(
        // The theme's text colour everywhere, glass included (white on dark, near-black on light).
        LocalContentColor provides MaterialTheme.colorScheme.onSurface,
        LocalCodeWrap provides CodeWrap(state.codeWrap, viewModel::setCodeWrap),
        LocalKrewdGlass provides glass,
        LocalKrewdBackdrop provides if (glass.on) tabsBackdrop else null,
        LocalGlassMenuHost provides menuHost,
        LocalProjectUi provides projectUi,
    ) {
    ProvideGlass(
        clarity = state.glassClarity,
        dark = darkGlass,
        mode = GlassMode.Full,
        tint = glassTint,
    ) {
    Box(Modifier.fillMaxSize()) {
    AnimatedContent(
        targetState = depth,
        transitionSpec = {
            if (targetState > initialState) {
                (slideInHorizontally { it } + fadeIn()) togetherWith (slideOutHorizontally { -it / 4 } + fadeOut())
            } else {
                (slideInHorizontally { -it / 4 } + fadeIn()) togetherWith (slideOutHorizontally { it } + fadeOut())
            }
        },
        label = "chat",
    ) { level ->
        if (level == 3) {
            ChatScreen(state, viewModel, boardUi)
        } else if (level == 2 || level == 4) {
            lastCard[0]?.let { CardScreen(state, viewModel, it, boardUi) }
        } else if (level == 1) {
            RoutineScreen(state, viewModel, routineList)
        } else {
            val tab = Tab.entries[tabIndex]
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
                // The Krewd tab's page starts level with the title (its connection status sits at the top right of
                // the page, beside the title) and has the Ask Krewd bar above the nav bar.
                // A page opened from Settings (Chats & storage, Plan usage) is a screen of its own: no nav bar and no
                // title pill over it (its own header has Back), so its content uses that room.
                val settingsPage = tab == Tab.Settings && state.settingsPage != null
                val padding = when {
                    tab == Tab.Tasks -> shellContentPadding(titlePill = false, extraBottom = ASK_BAR_HEIGHT + ASK_BAR_GAP)
                    tab == Tab.Board -> shellContentPadding(extraBottom = ASK_BAR_HEIGHT + ASK_BAR_GAP)
                    settingsPage -> shellContentPadding(titlePill = false, navBar = false)
                    else -> shellContentPadding()
                }
                // The glass (nav bar, title) shows the tab screens. Not the browser: its page never passes under the
                // glass and changes with every video frame, so it is drawn outside the recording, which then holds
                // only the plain background (the same look for the nav bar, at no cost).
                Box(Modifier.fillMaxSize().then(if (glass.on) Modifier.glassSource(tabsBackdrop) else Modifier).background(MaterialTheme.colorScheme.surface)) {
                    when (tab) {
                        Tab.Tasks -> TasksScreen(state, viewModel, padding, tasksList, homeAsk, homeSearch, onOpenSettings = { viewModel.navigate(NavTab.SETTINGS) })
                        Tab.Board -> BoardScreen(state, viewModel, padding, boardList, boardUi, if (glass.on) tabsBackdrop else null)
                        Tab.Routines -> RoutinesScreen(state, viewModel, padding, routinesList)
                        Tab.Browser -> {}
                        Tab.Settings -> SettingsScreen(state, viewModel, padding, settingsList)
                    }
                }
                if (tab == Tab.Browser) BrowserScreen(state, viewModel, landscape)
                // Outside the glass source, so it can be glass over the tasks.
                if (tab == Tab.Tasks) HomeAskBar(state, viewModel, homeAsk)
                if (tab == Tab.Board) BoardIdeaBar(state, viewModel, boardUi)
                val topBar = Modifier
                    .windowInsetsPadding(
                        WindowInsets.statusBars.union(WindowInsets.displayCutout)
                            .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                    )
                    .padding(top = ShellDimensions.TITLE_PILL_TOP_GAP)
                // The open search takes the title's place.
                if (tab != Tab.Browser && !settingsPage) AnimatedVisibility(
                    visible = !(tab == Tab.Tasks && homeSearch.open),
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.TopStart).then(topBar).padding(start = ShellDimensions.TITLE_PILL_START_MARGIN),
                ) {
                    TitlePill(title = if (tab == Tab.Tasks) "Krewd" else tab.title, wordmark = tab == Tab.Tasks)
                }
                if (tab == Tab.Board) BoardActions(state, viewModel, boardUi, Modifier.align(Alignment.TopEnd).then(topBar).padding(end = ShellDimensions.TITLE_PILL_START_MARGIN))
                if (tab == Tab.Tasks) HomeSearchBar(
                    homeSearch,
                    backEnabled = depth == 0,
                    modifier = Modifier.align(Alignment.TopCenter).then(topBar).padding(horizontal = ShellDimensions.CONTENT_HORIZONTAL_PADDING),
                )
                if (!(tab == Tab.Browser && landscape) && !settingsPage) MeniscusNavBar(
                    items = navItems,
                    selectedIndex = tabIndex,
                    onSelect = { viewModel.navigate(it) },
                    glass = navGlass,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .windowInsetsPadding(
                            WindowInsets.navigationBars.union(WindowInsets.displayCutout)
                                .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                        )
                        .padding(
                            start = MeniscusNavBarDefaults.SideMargin,
                            end = MeniscusNavBarDefaults.SideMargin,
                            bottom = MeniscusNavBarDefaults.BottomGap,
                        ),
                )
                // The new task: a glass sheet over the Krewd tab, outside its glass source and over the nav bar.
                if (tab == Tab.Tasks && homeAsk.asking) NewTaskSheet(
                    state, viewModel, homeAsk.engine,
                    onDismiss = { homeAsk.asking = false },
                    onOpenSettings = { viewModel.navigate(NavTab.SETTINGS) },
                    backdrop = if (glass.on) tabsBackdrop else null,
                )
                if (tab == Tab.Board && depth == 0) BoardSheets(state, viewModel, boardUi, if (glass.on) tabsBackdrop else null)
                // An agent's proposal, reviewed in the same sheet.
                if (tab == Tab.Tasks) homeAsk.reviewing?.let { id ->
                    val proposal = state.proposals.firstOrNull { it.id == id }
                    if (proposal == null) LaunchedEffect(id) { homeAsk.reviewing = null }
                    else NewTaskSheet(
                        state, viewModel, proposal.engine ?: state.session(proposal.sessionId)?.engine,
                        onDismiss = { homeAsk.reviewing = null },
                        onOpenSettings = { viewModel.navigate(NavTab.SETTINGS) },
                        backdrop = if (glass.on) tabsBackdrop else null,
                        proposal = proposal,
                    )
                }
            }
        }
    }
    state.pendingDelete?.let { deleted ->
        UndoPill(
            text = "Deleted \u201c${deleted.title}\u201d",
            onUndo = viewModel::undoDelete,
            glass = depth == 0,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(
                    bottom = MeniscusNavBarDefaults.BottomGap + MeniscusNavBarDefaults.Height + 12.dp +
                        if (depth == 0 && (tabIndex == NavTab.TASKS || tabIndex == NavTab.BOARD)) ASK_BAR_HEIGHT + ASK_BAR_GAP else 0.dp,
                    start = 16.dp,
                    end = 16.dp,
                ),
        )
    }
    if (state.restarting) {
        RestartingPill(
            glass = depth == 0,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(top = ShellDimensions.TITLE_PILL_TOP_GAP + ShellDimensions.TITLE_PILL_HEIGHT + 8.dp),
        )
    }
    GlassMenuLayer(menuHost)
    // A project change can be made on Home, in its search or in a chat: its Undo and its sheets are over all of them.
    val projectUndo = state.projectUndo?.takeIf { state.pendingDelete == null }
    AnimatedVisibility(
        visible = projectUndo != null,
        enter = fadeIn(),
        exit = fadeOut(),
        // In a chat the message box is at the bottom, so there it comes at the top.
        modifier = Modifier
            .align(if (depth == 0) Alignment.BottomCenter else Alignment.TopCenter)
            .windowInsetsPadding(if (depth == 0) WindowInsets.navigationBars.union(WindowInsets.ime) else WindowInsets.statusBars)
            .padding(
                start = 16.dp, end = 16.dp,
                top = if (depth == 0) 0.dp else ShellDimensions.TITLE_PILL_TOP_GAP + ShellDimensions.TITLE_PILL_HEIGHT + 8.dp,
                bottom = if (depth == 0) MeniscusNavBarDefaults.BottomGap + MeniscusNavBarDefaults.Height + ASK_BAR_GAP + ASK_BAR_HEIGHT + 10.dp else 0.dp,
            ),
    ) {
        var shown by remember { mutableStateOf(projectUndo) }
        projectUndo?.let { shown = it }
        shown?.let { UndoBar(it.text, onUndo = viewModel::undoProject, lines = 2) }
    }
    // The glass shows the tab screens, so over a chat's page the sheets are plain.
    ProjectSheets(state, viewModel, projectUi, if (glass.on && depth == 0) tabsBackdrop else null)
    // Something shared from another app waits for a chat (also after Krewd was closed and opened again).
    if (state.sharePending) ShareSheet(state, viewModel)
    }
    }
    }
}

/** "Deleted" with Undo, for the 3 seconds before a delete reaches the server. */
@Composable
private fun UndoPill(text: String, onUndo: () -> Unit, glass: Boolean, modifier: Modifier = Modifier) {
    KrewdPill(modifier, glass = glass) {
        Row(
            Modifier.padding(start = 20.dp, end = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            TextButton(onClick = onUndo) { Text("Undo") }
        }
    }
}

/** While the server restarts: a pill at the top until it answers again (the chat history is on the server). */
@Composable
private fun RestartingPill(glass: Boolean, modifier: Modifier = Modifier) {
    KrewdPill(modifier, glass = glass) {
        Row(
            Modifier.padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Text("Restarting Krewd… reconnecting", style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Content scrolls edge to edge behind the title pill and the nav bar, with room to clear both. */
@Composable
private fun shellContentPadding(
    titlePill: Boolean = true,
    navBar: Boolean = true,
    extraBottom: androidx.compose.ui.unit.Dp = 0.dp,
): PaddingValues {
    val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout).asPaddingValues()
    val dir = LocalLayoutDirection.current
    return PaddingValues(
        start = bars.calculateStartPadding(dir) + ShellDimensions.CONTENT_HORIZONTAL_PADDING,
        end = bars.calculateEndPadding(dir) + ShellDimensions.CONTENT_HORIZONTAL_PADDING,
        top = bars.calculateTopPadding() + ShellDimensions.TITLE_PILL_TOP_GAP +
            (if (titlePill) ShellDimensions.TITLE_PILL_HEIGHT + ShellDimensions.CONTENT_CLEARANCE else 0.dp),
        bottom = bars.calculateBottomPadding() + extraBottom +
            if (navBar) MeniscusNavBarDefaults.BottomGap + MeniscusNavBarDefaults.Height + ShellDimensions.CONTENT_CLEARANCE
            else ShellDimensions.CONTENT_CLEARANCE,
    )
}
