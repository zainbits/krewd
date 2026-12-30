/**
 * Files an agent handed back, shown as they are where its reply names them (rules: data/Handed.kt and PlacedFiles.kt;
 * the web's ui/Handed.tsx): a picture of a video, PDF or page, a text's first words, a sound with its wave, an app with
 * its name. A tap opens the viewer; a video and a sound play in place (Playing.kt), never by themselves. What a preview
 * needs is asked for when its row comes near the screen, since the chat only builds those.
 */
package app.krewd.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.krewd.Connection
import app.krewd.KrewdViewModel
import app.krewd.LocalKrewdColors
import app.krewd.R
import app.krewd.data.Attachment
import app.krewd.data.FileAbout
import app.krewd.data.FileKind
import app.krewd.data.FileLoad
import app.krewd.data.FileLook
import app.krewd.data.ImageRef
import app.krewd.data.arrangeFiles
import app.krewd.data.clock
import app.krewd.data.fileWords
import app.krewd.data.look
import app.krewd.data.noteQuote
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** What the previews of a chat do: its screen gives this ([LocalHanded]). */
class HandedHost(val viewModel: KrewdViewModel, val player: FilePlayer, private val pictures: (Attachment) -> Unit, val showAll: () -> Unit) {
    val actions = FileActions(viewModel)
    internal val online = viewModel.state.map { it.connection is Connection.Online }.distinctUntilChanged()

    /** A tap on a file, or on a mention of it. */
    fun open(file: Attachment) = if (file.look == FileLook.Picture) pictures(file) else viewModel.openHandedFile(file)
}

val LocalHanded = staticCompositionLocalOf<HandedHost?> { null }

class FileActions(private val viewModel: KrewdViewModel) {
    fun save(f: Attachment) = viewModel.openSharedFile(f, open = false)
    /** Goes on with a paused or broken download, or opens the saved copy. */
    fun goOn(f: Attachment) = viewModel.openSharedFile(f)
    /** In an app the owner picks, such as VLC; downloaded first where it is not yet. */
    fun openWith(f: Attachment) = viewModel.openSharedFile(f, pick = true)
    fun pause(f: Attachment) = viewModel.pauseSharedFile(f)
    fun cancel(f: Attachment) = viewModel.cancelSharedFile(f)
}

private val GAP = 8.dp
private val WIDEST = 560.dp
private val FACE = RoundedCornerShape(16.dp)

/** The previews of the files a reply names in one place; [ids] are their numbers in the row, for margin notes. */
@Composable
fun HandedGroup(files: List<Attachment>, ids: List<Int>, modifier: Modifier = Modifier) {
    val host = LocalHanded.current
    val looks = files.map { it.look }
    if (host == null || looks.all { it == FileLook.Picture }) {
        HandedImages(files, modifier, ids)
        return
    }
    val a = remember(looks) { arrangeFiles(looks) }
    Column(modifier.widthIn(max = WIDEST).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(GAP)) {
        val rows: @Composable () -> Unit = { if (a.rows.isNotEmpty()) FileLines(a.rows.map { files[it] }, a.rows.map { ids[it] }, host) }
        if (a.rowsFirst) rows()
        a.large?.let { FileCard(files[it], ids[it], if (a.tiles.isEmpty()) CardSize.Single else CardSize.Large, host) }
        val moreInTiles = a.more > 0 && a.tiles.size % 2 == 1
        a.tiles.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(GAP)) {
                pair.forEach { Box(Modifier.weight(1f)) { FileCard(files[it], ids[it], CardSize.Tile, host) } }
                if (pair.size == 1) Box(Modifier.weight(1f)) { if (moreInTiles) MoreFiles(a.more, Modifier.fillMaxWidth().aspectRatio(4f / 3f), host.showAll) }
            }
        }
        if (!a.rowsFirst) rows()
        if (a.more > 0 && !moreInTiles) MoreFiles(a.more, Modifier.fillMaxWidth().height(48.dp), host.showAll)
    }
}

/** Files of a turn that no reply names outside a code block: pictures as they are, the rest as rows. */
@Composable
fun HandedRest(files: List<Attachment>) {
    val host = LocalHanded.current ?: return
    val (pictures, others) = remember(files) { files.withIndex().partition { it.value.look == FileLook.Picture } }
    Column(verticalArrangement = Arrangement.spacedBy(GAP)) {
        HandedImages(pictures.map { it.value }, ids = pictures.map { it.index })
        if (others.isNotEmpty()) FileLines(others.map { it.value }, others.map { it.index }, host)
    }
}

@Composable
private fun MoreFiles(more: Int, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier.clip(FACE).background(colors.surfaceContainerHigh).clickable(onClick = onClick),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("+$more", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text("Show all files", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
}

/** What the server knows of a file; null until it answers, [gone] when it has none. */
private class About(val got: FileAbout?, val gone: Boolean)

@Composable
private fun rememberAbout(file: Attachment, host: HandedHost): About {
    // Asked again once the connection is back.
    val about by produceState(About(host.viewModel.keptAbout(file.path), false), file.path, host.online.collectAsStateWithLifecycle(true).value) {
        value = try {
            About(host.viewModel.fileAbout(file.path), false)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not there any more, or no connection: its name and size stay.
            About(value.got, (e as? app.krewd.data.ApiException)?.code == 404)
        }
    }
    return about
}

private enum class CardSize { Single, Large, Tile }

private fun Modifier.opens(label: String, peek: (() -> Unit)?, onClick: () -> Unit) =
    combinedClickable(onClickLabel = label, onLongClickLabel = peek?.let { "Show the full name" }, onLongClick = peek, onClick = onClick)

@Composable
private fun FileCard(file: Attachment, id: Int, size: CardSize, host: HandedHost) {
    val colors = MaterialTheme.colorScheme
    val about = rememberAbout(file, host)
    val loads by host.viewModel.files.collectAsStateWithLifecycle()
    val load = loads[file.downloadKey]
    val look = file.look
    val video = look == FileLook.Video
    val plays = video && host.player.path == file.path
    val peek = LocalFilePeek.current
    var bounds by remember { mutableStateOf(Rect.Zero) }
    val single = size == CardSize.Single
    NoteTarget("f$id", plain = { file.noteQuote() }, look = NoteLook.Ring(if (single) 20.dp else 16.dp)) {
        Column(if (single) Modifier.clip(RoundedCornerShape(20.dp)).background(colors.surfaceContainer) else Modifier) {
            Box(
                Modifier.fillMaxWidth()
                    .then(
                        when {
                            size == CardSize.Tile -> Modifier.aspectRatio(4f / 3f)
                            video -> Modifier.aspectRatio(16f / 9f)
                            look == FileLook.Text -> Modifier.height(190.dp)
                            else -> Modifier.height(270.dp)
                        },
                    )
                    .clip(if (single) RoundedCornerShape(0.dp) else FACE).background(colors.surfaceContainerHighest)
                    .onGloballyPositioned { bounds = it.boundsInWindow() },
                contentAlignment = Alignment.Center,
            ) {
                if (plays) VideoFrame(host.player, file.name) { host.actions.openWith(file) } else {
                    Face(file, look, about, size)
                    if (video) {
                        PlayMark(if (size == CardSize.Tile) 44.dp else 54.dp)
                        about.got?.seconds?.takeIf { it > 0 }?.let { Length(clock(it), Modifier.align(Alignment.BottomEnd)) }
                    }
                    Box(
                        Modifier.matchParentSize().opens("${if (video) "Play" else "Open"} ${file.name}", peek?.let { show -> { show(file, bounds) } }) {
                            if (video) host.player.start(file, about.got) else host.open(file)
                        },
                    )
                }
            }
            when (size) {
                CardSize.Tile -> Text(
                    loadWords(load) ?: file.name, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                    color = if (load == FileLoad.Failed) colors.error else colors.onSurface, modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 5.dp, bottom = 2.dp),
                )
                else -> Row(Modifier.padding(start = if (single) 14.dp else 4.dp, end = 4.dp, top = if (single) 4.dp else 2.dp, bottom = if (single) 4.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
                    FileNames(file, about, load, Modifier.weight(1f))
                    LoadButtons(file, load, host.actions)
                }
            }
        }
    }
}

@Composable
private fun FileNames(file: Attachment, about: About, load: FileLoad?, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val name = about.got?.takeIf { file.look == FileLook.App && it.label.isNotEmpty() }?.let { "${it.label} ${it.appVersion}".trim() } ?: file.name
    Column(modifier) {
        Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        Text(
            loadWords(load) ?: if (about.gone) "Not there any more" else fileWords(file, about.got),
            style = MaterialTheme.typography.bodySmall, color = if (load == FileLoad.Failed) colors.error else colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** What a card shows of the file, before a tap. */
@Composable
private fun BoxScope.Face(file: Attachment, look: FileLook, about: About, size: CardSize) {
    val got = about.got
    when {
        got == null -> if (about.gone) KindIcon(file.name, 42.dp)
        look == FileLook.Text -> if (got.peek.isEmpty()) KindIcon(file.name, 42.dp) else Words(file, got.peek, size == CardSize.Tile)
        else -> {
            val tile = size == CardSize.Tile
            when (val load = rememberImage(ImageRef.Small(file.path, file.name, got.version, if (tile) 640 else 1200), 1280)) {
                is ImageLoad.Ready -> if (look == FileLook.Pdf) {
                    // A sheet of paper, from its top.
                    Box(Modifier.matchParentSize().padding(top = if (tile) 10.dp else 14.dp), contentAlignment = Alignment.TopCenter) {
                        Image(
                            load.bitmap, contentDescription = null, contentScale = ContentScale.FillWidth, alignment = Alignment.TopCenter,
                            modifier = Modifier.fillMaxWidth(if (tile) 0.8f else 0.66f).wrapContentHeight(Alignment.Top, unbounded = true).clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp)),
                        )
                    }
                } else Image(
                    load.bitmap, contentDescription = null, alignment = if (look == FileLook.Page || tile) Alignment.TopCenter else Alignment.Center,
                    contentScale = if (tile || look == FileLook.Page) ContentScale.Crop else ContentScale.Fit, modifier = Modifier.matchParentSize(),
                )
                is ImageLoad.Loading -> {}
                is ImageLoad.Failed -> KindIcon(file.name, 42.dp)
            }
        }
    }
}

/** A text's first words, fading out; Markdown as it is drawn. */
@Composable
private fun BoxScope.Words(file: Attachment, words: String, tile: Boolean) {
    val markdown = remember(file.name) { file.name.substringAfterLast('.').lowercase() in setOf("md", "markdown") }
    Box(
        Modifier.matchParentSize().clearAndSetSemantics {}
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                drawRect(Brush.verticalGradient(0.55f to Color.Black, 0.98f to Color.Transparent), blendMode = BlendMode.DstIn)
            }
            .padding(horizontal = if (tile) 12.dp else 16.dp, vertical = if (tile) 10.dp else 14.dp),
        contentAlignment = Alignment.TopStart,
    ) {
        val open = Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true)
        if (markdown) CompositionLocalProvider(LocalAnswers provides null, LocalNoteHooks provides null) { SmallMarkdown(words, open) }
        else Text(words, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = if (tile) 10.sp else 11.5.sp, lineHeight = if (tile) 14.sp else 17.sp), softWrap = false, modifier = open)
    }
}

@Composable
private fun SmallMarkdown(text: String, modifier: Modifier) {
    val type = MaterialTheme.typography
    MaterialTheme(typography = remember(type) { type.copy(bodyLarge = type.bodyMedium, titleLarge = type.titleMedium) }) { Markdown(text, modifier, notes = false) }
}

/** A round play sign over a video's picture. */
@Composable
fun PlayMark(size: Dp) {
    Box(Modifier.size(size).clip(CircleShape).background(Color.Black.copy(alpha = 0.58f)), contentAlignment = Alignment.Center) {
        Icon(painterResource(R.drawable.ic_play_24), contentDescription = null, tint = Color.White, modifier = Modifier.size(size * 0.5f))
    }
}

@Composable
private fun Length(words: String, modifier: Modifier) = Text(
    words, style = MaterialTheme.typography.labelMedium, color = Color.White,
    modifier = modifier.padding(8.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.66f)).padding(horizontal = 7.dp, vertical = 2.dp),
)

@Composable
private fun FileLines(files: List<Attachment>, ids: List<Int>, host: HandedHost) {
    Column(Modifier.widthIn(max = WIDEST), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        files.forEachIndexed { i, f ->
            val top = if (i == 0) 20.dp else 6.dp
            val bottom = if (i == files.lastIndex) 20.dp else 6.dp
            FileLine(f, ids[i], host, RoundedCornerShape(top, top, bottom, bottom))
        }
    }
}

/** A file without a picture: a sound that plays here, an app to install, anything else to download. */
@Composable
private fun FileLine(file: Attachment, id: Int, host: HandedHost, shape: RoundedCornerShape) {
    val colors = MaterialTheme.colorScheme
    val about = rememberAbout(file, host)
    val loads by host.viewModel.files.collectAsStateWithLifecycle()
    val load = loads[file.downloadKey]
    val sound = file.look == FileLook.Sound
    val player = host.player
    val mine = sound && player.path == file.path
    val peek = LocalFilePeek.current
    var bounds by remember { mutableStateOf(Rect.Zero) }
    val press: () -> Unit = {
        when {
            mine -> player.toggle()
            sound -> player.start(file, about.got)
            load is FileLoad.Running -> {} // its buttons pause and cancel
            else -> host.open(file)
        }
    }
    NoteTarget("f$id", plain = { file.noteQuote() }, look = NoteLook.Ring(16.dp)) {
        Row(
            Modifier.fillMaxWidth().clip(shape).background(colors.surfaceContainer).onGloballyPositioned { bounds = it.boundsInWindow() }
                .opens(if (sound) (if (mine && player.playing) "Pause" else "Play") else "Open", peek?.let { show -> { show(file, bounds) } }, press)
                .heightIn(min = 62.dp).padding(start = 10.dp, end = 4.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (sound) Box(Modifier.size(42.dp).clip(CircleShape).background(colors.primary), contentAlignment = Alignment.Center) {
                if (mine && player.waiting) CircularProgressIndicator(Modifier.size(20.dp), color = colors.onPrimary, strokeWidth = 2.dp)
                else Icon(painterResource(if (mine && player.playing) R.drawable.ic_pause_24 else R.drawable.ic_play_24), contentDescription = null, tint = colors.onPrimary, modifier = Modifier.size(20.dp))
            } else Box(Modifier.size(42.dp).clip(RoundedCornerShape(13.dp)).background(colors.surfaceContainerHighest), contentAlignment = Alignment.Center) { KindIcon(file.name, 23.dp) }
            Column(Modifier.weight(1f)) {
                FileNames(file, about, load, Modifier)
                if (sound) Wave(about.got?.bars.orEmpty(), if (mine) player else null, about.got?.seconds ?: 0.0)
            }
            if (mine) Text(clock(player.at / 1000.0), style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"), color = colors.onSurfaceVariant)
            if (file.look == FileLook.App && !load.underWay) FilledTonalButton(onClick = { host.actions.goOn(file) }, Modifier.padding(end = 6.dp)) { Text("Install") }
            else LoadButtons(file, load, host.actions)
        }
    }
}

/** A sound's wave: it fills as it plays, and a tap or a slide on it goes there. */
@Composable
private fun Wave(bars: List<Int>, player: FilePlayer?, seconds: Double) {
    val colors = MaterialTheme.colorScheme
    val heights = bars.ifEmpty { List(56) { 18 } }
    val total = player?.length?.takeIf { it > 0 } ?: (seconds * 1000).toLong()
    val part = if (player == null || total <= 0) 0f else (player.at.toFloat() / total).coerceIn(0f, 1f)
    Box(
        Modifier.padding(top = 4.dp).fillMaxWidth().height(24.dp)
            .then(
                if (player == null || total <= 0) Modifier.clearAndSetSemantics {} else Modifier
                    .semantics {
                        contentDescription = "Position"
                        progressBarRangeInfo = ProgressBarRangeInfo(part, 0f..1f)
                        setProgress { player.seek((it * total).toLong()); true }
                    }
                    .pointerInput(player, total) { detectTapGestures { player.seek((it.x / size.width * total).toLong()) } },
            )
            .drawBehind {
                val step = size.width / heights.size
                val wide = minOf(step * 0.62f, 4.dp.toPx())
                heights.forEachIndexed { i, h ->
                    val tall = maxOf(size.height * h / 100f, 2.dp.toPx())
                    drawRoundRect(
                        if (part > 0 && (i + 0.5f) / heights.size <= part) colors.primary else colors.outlineVariant,
                        Offset(i * step, (size.height - tall) / 2), Size(wide, tall), CornerRadius(wide / 2),
                    )
                }
            },
    )
}

// What the Files screen shows too.

/** Neither waiting to be asked for nor saved. */
internal val FileLoad?.underWay get() = this != null && this != FileLoad.Done

internal fun loadWords(load: FileLoad?): String? = when (load) {
    is FileLoad.Running -> "Downloading, ${(load.progress * 100).toInt()}%"
    is FileLoad.Paused -> "Paused at ${(load.progress * 100).toInt()}%"
    FileLoad.Failed -> "Download failed"
    FileLoad.Done, null -> null
}

/** Download, or what can be done with a download. */
@Composable
internal fun LoadButtons(f: Attachment, load: FileLoad?, actions: FileActions) {
    val colors = MaterialTheme.colorScheme
    @Composable fun button(icon: Int, label: String, tint: Color, onClick: () -> Unit) =
        IconButton(onClick = onClick) { Icon(painterResource(icon), contentDescription = "$label ${f.name}", tint = tint, modifier = Modifier.size(20.dp)) }
    when (load) {
        null -> button(R.drawable.ic_download_24, "Download", colors.primary) { actions.save(f) }
        FileLoad.Done -> button(R.drawable.ic_check_24, "Open the saved", LocalKrewdColors.current.ok) { actions.goOn(f) }
        is FileLoad.Running -> Box(contentAlignment = Alignment.Center) {
            CircularProgressIndicator(progress = { load.progress }, Modifier.size(34.dp), strokeWidth = 2.dp)
            button(R.drawable.ic_pause_24, "Pause", colors.primary) { actions.pause(f) }
        }
        is FileLoad.Paused, FileLoad.Failed -> button(R.drawable.ic_play_24, "Go on with", colors.primary) { actions.goOn(f) }
    }
    if (!load.underWay && f.look == FileLook.Video) button(R.drawable.ic_ph_open_with_24, "Open in another app", colors.primary) { actions.openWith(f) }
    if (load.underWay) button(R.drawable.ic_close_24, "Cancel", colors.onSurfaceVariant) { actions.cancel(f) }
}

@Composable
internal fun KindIcon(name: String, size: Dp, modifier: Modifier = Modifier) = Icon(
    painterResource(
        when (FileKind.of(name)) {
            FileKind.Picture -> R.drawable.ic_ph_file_image_24
            FileKind.Video -> R.drawable.ic_ph_file_video_24
            FileKind.Sound -> R.drawable.ic_ph_file_sound_24
            FileKind.App -> R.drawable.ic_ph_file_app_24
            FileKind.Pdf -> R.drawable.ic_ph_file_pdf_24
            FileKind.Page -> R.drawable.ic_ph_file_page_24
            FileKind.Table -> R.drawable.ic_ph_file_table_24
            FileKind.Archive -> R.drawable.ic_ph_file_archive_24
            FileKind.Text -> R.drawable.ic_ph_file_text_24
            FileKind.Other -> R.drawable.ic_ph_file_24
        },
    ),
    contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = modifier.size(size),
)
