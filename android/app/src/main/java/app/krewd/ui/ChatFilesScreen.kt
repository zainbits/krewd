package app.krewd.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.krewd.Connection
import app.krewd.KrewdViewModel
import app.krewd.R
import app.krewd.UiState
import app.krewd.data.ChatFile
import app.krewd.data.ChatFileList
import app.krewd.data.FileKind
import app.krewd.data.FileLoad
import app.krewd.data.ImageRef
import app.krewd.data.SessionInfo
import app.krewd.data.countWords
import app.krewd.data.hasPicture
import app.krewd.data.humanSize
import app.krewd.data.messageInstant
import app.krewd.data.messageTime
import app.krewd.data.showsInline
import app.krewd.data.tileShape
import app.krewd.data.typeName
import kotlinx.coroutines.delay

/** While the agent works, the list is asked for again after its steps, at most this often. */
private const val WORKING_MS = 8_000L

class ChatFilesState(val list: ChatFileList?, val error: String?, val retry: () -> Unit)

/** The files of a chat, loaded now, at the end of a turn and, while the agent works, after its steps. */
@Composable
fun rememberChatFiles(state: UiState, viewModel: KrewdViewModel, session: SessionInfo): ChatFilesState {
    val lists by viewModel.chatFiles.collectAsStateWithLifecycle()
    val busy = session.isBusy
    val online = state.connection is Connection.Online
    val steps = state.live[session.id]?.steps ?: 0
    var error by remember(session.id) { mutableStateOf<String?>(null) }
    var tries by remember(session.id) { mutableIntStateOf(0) }
    var at by remember(session.id) { mutableLongStateOf(0L) }
    var asked by remember(session.id) { mutableStateOf<Pair<Boolean, Int>?>(null) }
    LaunchedEffect(session.id, busy, steps, online, tries) {
        if (!online) return@LaunchedEffect
        if (asked == busy to tries) delay(at + WORKING_MS - System.currentTimeMillis())
        at = System.currentTimeMillis()
        asked = busy to tries
        viewModel.loadChatFiles(session.id) { error = it }
    }
    return ChatFilesState(lists[session.id], error) { tries++ }
}

/**
 * All the files of a chat on one page, over the chat (opened from This chat; the web's ChatFiles.tsx): what its replies
 * handed back and what its agent made in the shared folders without saying so. As a grid (masonry: each picture in its
 * own shape) or a list, the owner's pick for all their devices. A tap does what it does in the chat: pictures open in
 * the viewer, through all of them, Markdown, PDF and HTML in the app, anything else downloads and opens.
 */
@Composable
fun ChatFilesScreen(state: UiState, viewModel: KrewdViewModel, session: SessionInfo, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val shown = rememberChatFiles(state, viewModel, session)
    val loads by viewModel.files.collectAsStateWithLifecycle()
    val viewer = LocalImageViewer.current
    val online = state.connection is Connection.Online
    val files = shown.list?.files.orEmpty()
    val colors = MaterialTheme.colorScheme
    val open: (ChatFile) -> Unit = { f ->
        if (f.file.showsInline()) {
            val pictures = files.filter { it.file.showsInline() }
            viewer?.open?.invoke(pictures.map { ImageRef.Handed(it.file) }, pictures.indexOf(f))
        } else viewModel.openHandedFile(f.file)
    }
    val actions = remember(viewModel) { FileActions(viewModel) }
    Surface(color = colors.surface, contentColor = colors.onSurface, modifier = Modifier.fillMaxSize()) {
        Column(
            Modifier.windowInsetsPadding(
                WindowInsets.statusBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            ),
        ) {
            Row(Modifier.padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_chevron_left_24), contentDescription = "Back to the chat") }
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Files", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        listOfNotNull(shown.list?.let { countWords(files.size, it.total) }, session.title).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                PanelSegments(listOf("Grid", "List"), if (state.filesAsList) 1 else 0, onPick = { viewModel.setFilesAsList(it == 1) }, Modifier.width(144.dp), quiet = true)
            }
            shown.error?.let {
                Row(Modifier.padding(start = 16.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Could not load the files: $it", style = MaterialTheme.typography.bodyMedium, color = colors.error, modifier = Modifier.weight(1f))
                    TextButton(onClick = shown.retry) { Text("Try again") }
                }
            }
            when {
                files.isNotEmpty() -> if (state.filesAsList) FileList(files, loads, online, actions, open) else FileGrid(files, loads, online, actions, open)
                shown.list != null -> NoFiles("No files yet", "What this chat’s agent saves in the shared folder shows here, also when its reply does not say so.")
                shown.error == null -> NoFiles(if (online) "Looking for the files…" else "Waiting for the connection…", null)
            }
        }
    }
}

@Composable
private fun NoFiles(title: String, words: String?) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 96.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        words?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center) }
    }
}

private val GAP = 10.dp
private val COLUMN = 200.dp

/** Room at the end for the navigation bar; the lists scroll behind it. */
@Composable
private fun listPadding() = PaddingValues(start = 16.dp, end = 16.dp, bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 16.dp)

@Composable
private fun FileGrid(files: List<ChatFile>, loads: Map<String, FileLoad>, online: Boolean, actions: FileActions, onOpen: (ChatFile) -> Unit) {
    BoxWithConstraints {
        val columns = ((maxWidth - 32.dp + GAP) / (COLUMN + GAP)).toInt().coerceAtLeast(2)
        LazyVerticalStaggeredGrid(
            StaggeredGridCells.Fixed(columns), Modifier.fillMaxSize(), contentPadding = listPadding(),
            verticalItemSpacing = GAP, horizontalArrangement = Arrangement.spacedBy(GAP),
        ) {
            items(files, key = { it.file.path }) { f -> FileTile(f, loads[f.file.downloadKey], online, actions, onOpen) }
        }
    }
}

@Composable
private fun FileTile(f: ChatFile, load: FileLoad?, online: Boolean, actions: FileActions, onOpen: (ChatFile) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = { onOpen(f) }, shape = RoundedCornerShape(20.dp), color = colors.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column {
            if (hasPicture(f.file.name)) {
                Box(contentAlignment = Alignment.Center) {
                    SmallPicture(f, 480, online, 34.dp, Modifier.fillMaxWidth().aspectRatio(1 / tileShape(f.width, f.height, f.file.name)).background(colors.surfaceContainerHighest))
                    if (FileKind.of(f.file.name) == FileKind.Video) PlayMark(44.dp)
                }
            } else Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 16.dp, bottom = 2.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // The drawing itself starts a little inside its box: in line with the words under it.
                KindIcon(f.file.name, 32.dp, Modifier.offset(x = (-4).dp))
                if (f.peek.isNotEmpty()) Text(f.peek, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 6, overflow = TextOverflow.Ellipsis)
            }
            Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 9.dp, bottom = 12.dp)) {
                Text(f.file.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    loadWords(load) ?: "${typeName(f.file.name)} · ${humanSize(f.file.size)}",
                    style = MaterialTheme.typography.bodySmall, color = if (load == FileLoad.Failed) colors.error else colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (load.underWay) Row(Modifier.padding(start = 4.dp, end = 4.dp, bottom = 4.dp)) { LoadButtons(f.file, load, actions) }
        }
    }
}

@Composable
private fun FileList(files: List<ChatFile>, loads: Map<String, FileLoad>, online: Boolean, actions: FileActions, onOpen: (ChatFile) -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = listPadding(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        items(files, key = { it.file.path }) { f ->
            val first = f === files.first()
            val last = f === files.last()
            val shape = RoundedCornerShape(
                topStart = if (first) 20.dp else 6.dp, topEnd = if (first) 20.dp else 6.dp,
                bottomStart = if (last) 20.dp else 6.dp, bottomEnd = if (last) 20.dp else 6.dp,
            )
            FileRow(f, loads[f.file.downloadKey], online, actions, onOpen, shape)
        }
    }
}

@Composable
private fun FileRow(f: ChatFile, load: FileLoad?, online: Boolean, actions: FileActions, onOpen: (ChatFile) -> Unit, shape: RoundedCornerShape) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(shape).background(colors.surfaceContainer).clickable(onClickLabel = "Open") { onOpen(f) }
            .heightIn(min = 66.dp).padding(start = 10.dp, end = 4.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val mark = Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(colors.surfaceContainerHighest)
        if (hasPicture(f.file.name)) SmallPicture(f, 160, online, 24.dp, mark)
        else Box(mark, contentAlignment = Alignment.Center) { KindIcon(f.file.name, 24.dp) }
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 4.dp)) {
            Text(f.file.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val about = listOfNotNull(
                typeName(f.file.name), humanSize(f.file.size), messageInstant(f.at)?.let { messageTime(it) },
                f.folder.ifEmpty { null }, if (f.named) null else "not\u00a0in\u00a0a\u00a0reply",
            ).joinToString(" · ")
            Text(loadWords(load) ?: about, style = MaterialTheme.typography.bodySmall, color = if (load == FileLoad.Failed) colors.error else colors.onSurfaceVariant)
        }
        LoadButtons(f.file, load, actions)
    }
}

/** The picture's small copy, its top where it is cut; the kind's icon where there is none. */
@Composable
private fun SmallPicture(f: ChatFile, width: Int, online: Boolean, icon: Dp, modifier: Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        // Asked for again once connected.
        key(online) {
            when (val load = rememberImage(ImageRef.Small(f.file.path, f.file.name, f.version, width), width * 2)) {
                is ImageLoad.Ready -> Image(load.bitmap, contentDescription = null, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.matchParentSize())
                is ImageLoad.Loading -> {}
                is ImageLoad.Failed -> KindIcon(f.file.name, icon)
            }
        }
    }
}
