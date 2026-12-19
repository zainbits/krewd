package app.krewd.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.krewd.data.ChangesItem
import app.krewd.data.FileDiff
import app.krewd.data.ToolItem

/*
 * File changes, drawn like an editor's diff: the code in its language's colours, added lines on green and removed
 * ones on red, the changed words inside a replaced line a shade stronger, and each line's number in the file.
 *
 * Cheap on purpose. The rows come ready from the server (DiffModel.kt). A change is a few Text nodes of at most
 * [CHUNK_ROWS] lines each, not one node per line: the line backgrounds, numbers and signs are painted behind the text
 * in one pass from its layout, so wrapped lines stay right. Colours are worked out off the main thread and cached
 * (CodeHighlight.kt); until they arrive the change shows in the text colour.
 */

/** Rows per Text node: big enough that a usual edit is one node, small enough that a huge one lays out in parts. */
private const val CHUNK_ROWS = 100
/** A change longer than [PREVIEW_ALL] rows shows its first [PREVIEW_ROWS] in the chat until opened. */
private const val PREVIEW_ROWS = 12
private const val PREVIEW_ALL = 16
/** Lines wider than this many cells wrap even in the sideways layout. */
private const val MAX_COLS = 400

private val DIFF_STYLE = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 18.sp)
private val SIDE_PAD = 8.dp

internal class DiffColors(
    val add: Color, val addWord: Color, val addSign: Color,
    val del: Color, val delWord: Color, val delSign: Color,
    val gap: Color, val number: Color, val faint: Color,
)

@Composable
internal fun diffColors(): DiffColors {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.luminance() < 0.5f
    return remember(dark, scheme.onSurfaceVariant, scheme.surfaceContainerHighest) {
        if (dark) DiffColors(
            add = Color(0x292EA043), addWord = Color(0x6B2EA043), addSign = Color(0xFF56D364),
            del = Color(0x26F85149), delWord = Color(0x6BF85149), delSign = Color(0xFFF85149),
            gap = scheme.surfaceContainerHighest.copy(alpha = 0.45f), number = scheme.onSurfaceVariant.copy(alpha = 0.6f),
            faint = scheme.onSurfaceVariant.copy(alpha = 0.75f),
        ) else DiffColors(
            add = Color(0x212EA043), addWord = Color(0x522EA043), addSign = Color(0xFF1A7F37),
            del = Color(0x1ACF222E), delWord = Color(0x47CF222E), delSign = Color(0xFFCF222E),
            gap = scheme.surfaceContainerHighest.copy(alpha = 0.6f), number = scheme.onSurfaceVariant.copy(alpha = 0.7f),
            faint = scheme.onSurfaceVariant.copy(alpha = 0.8f),
        )
    }
}

/** Whether changes wrap their long lines or scroll sideways: one pick for every change, for as long as the app runs. */
internal object DiffWrap {
    var on by mutableStateOf(true)
}

/** A change parsed and, once worked out, coloured. */
internal class ReadyDiff(val diff: FileDiff, val rows: DiffRows, val colours: Highlighted?)

@Composable
internal fun rememberDiff(diff: FileDiff): ReadyDiff {
    val rows = remember(diff.patch) { DiffRowsCache.rows(diff.patch) }
    val context = LocalContext.current
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val scope = remember(diff.path) { CodeLanguages.scopeFor(diff.name) }
    val colours by produceState(CodeHighlight.cachedDiff(diff.patch, scope, dark), diff.patch, scope, dark) {
        value = CodeHighlight.cachedDiff(diff.patch, scope, dark)
        if (value == null && scope != null) value = CodeHighlight.highlightDiff(context, diff.patch, rows, scope, dark)
    }
    return remember(diff, rows, colours) { ReadyDiff(diff, rows, colours) }
}

/** Sizes of the gutter (line number, sign) for one change, in pixels. */
private class DiffMetrics(val paint: Paint, val cell: Float, val pad: Float, val digits: Int) {
    val signX: Float get() = pad + (if (digits > 0) (digits + 1) * cell else 0f)
    val gutter: Float get() = signX + cell + pad
}

@Composable
private fun diffMetrics(rows: DiffRows): DiffMetrics {
    val density = LocalDensity.current
    return remember(density, rows.maxNo) {
        val paint = Paint().apply {
            isAntiAlias = true
            typeface = Typeface.MONOSPACE
            textSize = with(density) { DIFF_STYLE.fontSize.toPx() }
        }
        DiffMetrics(paint, paint.measureText("0"), with(density) { SIDE_PAD.toPx() }, if (rows.maxNo > 0) maxOf(2, rows.maxNo.toString().length) else 0)
    }
}

/** The rows [from, to) of a change as one text with its colours and changed-word marks. */
private fun chunkText(rows: DiffRows, from: Int, to: Int, colours: Highlighted?, c: DiffColors): AnnotatedString {
    val base = rows.start[from]
    val limit = rows.end[to - 1]
    val builder = AnnotatedString.Builder(rows.text.substring(base, limit))
    val spans = colours?.takeIf { it.code == rows.text }?.spans
    if (spans != null) {
        var i = 0
        while (i + 3 < spans.size) {
            val a = spans[i]
            val b = spans[i + 1]
            if (a < limit && b > base) {
                val argb = spans[i + 2] or 0xFF000000.toInt()
                val flags = spans[i + 3]
                builder.addStyle(
                    SpanStyle(
                        color = Color(argb),
                        fontStyle = if (flags and STYLE_ITALIC != 0) FontStyle.Italic else null,
                        fontWeight = if (flags and STYLE_BOLD != 0) FontWeight.SemiBold else null,
                    ),
                    maxOf(a, base) - base, minOf(b, limit) - base,
                )
            }
            i += 4
        }
    }
    var m = 0
    while (m + 1 < rows.marks.size) {
        val a = rows.marks[m]
        val b = rows.marks[m + 1]
        if (a < limit && b > base) {
            val added = rows.kind[rowAt(rows, a)] == ROW_ADD
            builder.addStyle(SpanStyle(background = if (added) c.addWord else c.delWord), maxOf(a, base) - base, minOf(b, limit) - base)
        }
        m += 2
    }
    for (r in from until to) {
        if (rows.kind[r] == ROW_GAP) builder.addStyle(SpanStyle(color = c.faint), rows.start[r] - base, rows.end[r] - base)
    }
    return builder.toAnnotatedString()
}

/** The row that holds the text offset. */
private fun rowAt(rows: DiffRows, offset: Int): Int {
    var lo = 0
    var hi = rows.size - 1
    while (lo < hi) {
        val mid = (lo + hi + 1) ushr 1
        if (rows.start[mid] <= offset) lo = mid else hi = mid - 1
    }
    return lo
}

/** Rows [from, to): one Text, with every row's background, number and sign painted behind it from its layout. */
@Composable
private fun DiffChunk(ready: ReadyDiff, from: Int, to: Int, metrics: DiffMetrics, colors: DiffColors) {
    val rows = ready.rows
    val text = remember(rows, from, to, ready.colours, colors) { chunkText(rows, from, to, ready.colours, colors) }
    val labels = remember(rows, from, to) { Array(to - from) { i -> rows.numberOf(from + i).takeIf { it > 0 }?.toString() } }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val density = LocalDensity.current
    val gutter = with(density) { metrics.gutter.toDp() }
    val numberArgb = colors.number.toArgb()
    val addArgb = colors.addSign.toArgb()
    val delArgb = colors.delSign.toArgb()
    Text(
        text = text,
        style = DIFF_STYLE,
        color = MaterialTheme.colorScheme.onSurface,
        onTextLayout = { layout = it },
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                val l = layout ?: return@drawBehind
                val length = l.layoutInput.text.length
                if (length != text.length) return@drawBehind // a layout of the text before this one
                val base = rows.start[from]
                val paint = metrics.paint
                drawIntoCanvas { canvas ->
                    for (i in 0 until to - from) {
                        val r = from + i
                        val a = (rows.start[r] - base).coerceIn(0, length)
                        val b = (rows.end[r] - base).coerceIn(a, length)
                        val first = l.getLineForOffset(a)
                        val top = l.getLineTop(first)
                        val bottom = l.getLineBottom(l.getLineForOffset(b))
                        val kind = rows.kind[r]
                        val fill = when (kind) {
                            ROW_ADD -> colors.add
                            ROW_DEL -> colors.del
                            ROW_GAP -> colors.gap
                            else -> null
                        }
                        if (fill != null) drawRect(fill, Offset(0f, top), Size(size.width, bottom - top))
                        val baseline = l.getLineBaseline(first)
                        val label = labels[i]
                        if (label != null) {
                            paint.color = numberArgb
                            canvas.nativeCanvas.drawText(label, metrics.pad + (metrics.digits - label.length) * metrics.cell, baseline, paint)
                        }
                        if (kind == ROW_ADD || kind == ROW_DEL) {
                            paint.color = if (kind == ROW_ADD) addArgb else delArgb
                            canvas.nativeCanvas.drawText(if (kind == ROW_ADD) "+" else "−", metrics.signX, baseline, paint)
                        }
                    }
                }
            }
            .padding(start = gutter, end = SIDE_PAD),
    )
}

/** A change's rows, the first [maxRows] of them. Long lines wrap, or with [wrap] off the whole change scrolls sideways. */
@Composable
internal fun DiffBody(ready: ReadyDiff, wrap: Boolean, modifier: Modifier = Modifier, maxRows: Int = Int.MAX_VALUE) {
    val rows = ready.rows
    val shown = minOf(rows.size, maxRows)
    if (shown <= 0) return
    val metrics = diffMetrics(rows)
    val colors = diffColors()
    val width = if (wrap) null else contentWidth(metrics, rows.maxCols)
    val scroll = rememberScrollState()
    SelectionContainer {
        Column(
            modifier.fillMaxWidth().then(if (width != null) Modifier.horizontalScroll(scroll).width(width) else Modifier),
        ) {
            var from = 0
            while (from < shown) {
                val to = minOf(from + CHUNK_ROWS, shown)
                DiffChunk(ready, from, to, metrics, colors)
                from = to
            }
        }
    }
}

/** How wide the sideways layout is: the gutter and the longest line (at least the space there is, see [DiffBody]). */
@Composable
private fun contentWidth(metrics: DiffMetrics, cols: Int): Dp =
    with(LocalDensity.current) { (metrics.gutter + (minOf(cols, MAX_COLS) + 1) * metrics.cell + metrics.pad).toDp() }

/** "+9 −3" and five small bars in their proportion. */
@Composable
internal fun DiffStat(adds: Int, dels: Int, bars: Boolean = true) {
    val colors = diffColors()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (adds > 0 || dels == 0) Text("+$adds", color = colors.addSign, style = STAT_STYLE)
        if (dels > 0) Text("−$dels", color = colors.delSign, style = STAT_STYLE)
        if (bars && adds + dels > 0) {
            val green = if (adds == 0) 0 else maxOf(1, Math.round(5f * adds / (adds + dels))).let { if (dels > 0) minOf(it, 4) else it }
            val outline = MaterialTheme.colorScheme.outlineVariant
            Row(horizontalArrangement = Arrangement.spacedBy(1.5.dp)) {
                repeat(5) { i ->
                    val color = when {
                        i < green -> colors.addSign
                        dels > 0 -> colors.delSign
                        else -> outline
                    }
                    Box(Modifier.size(width = 6.dp, height = 9.dp).clip(RoundedCornerShape(1.5.dp)).background(color))
                }
            }
        }
    }
}

private val STAT_STYLE = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)

@Composable
private fun Tag(text: String, color: Color) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        color = color,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = 0.14f)).padding(horizontal = 6.dp, vertical = 1.dp),
    )
}

/** Why a change has no lines to show, or what is missing from the ones shown. */
private fun diffNote(diff: FileDiff): String? = when {
    diff.trimmed -> "This chat was trimmed: the change's lines were not kept"
    diff.big -> "Too large to show"
    diff.patch.isBlank() && diff.op == "add" -> "New empty file"
    diff.patch.isBlank() -> "No lines to show"
    diff.cut > 0 -> "${diff.cut} more ${if (diff.cut == 1) "line was" else "lines were"} not kept"
    else -> null
}

/**
 * An edit in the chat: each file it changes as a card with the file's name, what was added and removed, and the
 * change itself (its first lines until Show all). A tap on the name folds the card.
 */
@Composable
internal fun EditCard(item: ToolItem, busy: Boolean, awaiting: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item.diffs.forEachIndexed { i, diff -> FileDiffCard(item, diff, "${item.key}#$i", busy, awaiting) }
    }
}

/** [awaiting]: the edit waits for the owner's OK; the approval card right under it shows the change, so this one stays folded. */
@Composable
private fun FileDiffCard(item: ToolItem, diff: FileDiff, id: String, busy: Boolean, awaiting: Boolean) {
    var opened by rememberSaveable(id) { mutableStateOf(true) }
    val open = opened && !awaiting
    var all by rememberSaveable(id) { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val colors = diffColors()
    val hold = LocalHoldRow.current
    val viewer = LocalDiffViewer.current
    val ready = rememberDiff(diff)
    val rows = ready.rows
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = scheme.surfaceContainerLow,
        border = if (item.failed) BorderStroke(1.dp, scheme.error.copy(alpha = 0.5f)) else null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable(enabled = !awaiting) { hold(item.key); opened = !opened }.padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val writing = !item.done && busy && !awaiting
                GlyphTile(writing) {
                    ToolGlyph(ToolKind.Edit, if (item.failed) scheme.error else if (writing) scheme.primary else scheme.onSurfaceVariant)
                }
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            diff.name,
                            style = DIFF_STYLE.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.MiddleEllipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        when {
                            item.failed -> Tag("failed", scheme.error)
                            awaiting -> Tag("needs your OK", scheme.tertiary)
                            diff.op == "add" -> Tag("new", colors.addSign)
                            diff.op == "delete" -> Tag("deleted", colors.delSign)
                        }
                    }
                    if (writing) {
                        Text(
                            "Writing…",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                            modifier = Modifier.shimmer(true),
                        )
                    } else if (diff.folder.isNotEmpty()) {
                        Text(
                            diff.folder,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.StartEllipsis,
                        )
                    }
                }
                DiffStat(diff.adds, diff.dels)
            }
            if (open) {
                val preview = !all && rows.size > PREVIEW_ALL
                if (rows.size > 0) {
                    Surface(shape = RoundedCornerShape(11.dp), color = scheme.surfaceContainer, modifier = Modifier.padding(horizontal = 6.dp).fillMaxWidth()) {
                        DiffBody(ready, DiffWrap.on, Modifier.padding(vertical = 4.dp), if (preview) PREVIEW_ROWS else Int.MAX_VALUE)
                    }
                }
                diffNote(diff)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
                }
                if (item.failed) item.output?.let(::unfence)?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        it, style = DIFF_STYLE.copy(fontSize = 11.5.sp), color = scheme.error, maxLines = 4, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                    )
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (rows.size > PREVIEW_ALL) {
                        BarButton(if (all) "Show less" else "Show all ${rows.size} lines", active = !all) { hold(item.key); all = !all }
                    }
                    Box(Modifier.weight(1f))
                    if (rows.size > 0) {
                        BarButton("Wrap", active = DiffWrap.on) { DiffWrap.on = !DiffWrap.on }
                        BarButton("Full screen", active = false) { viewer(DiffViewRequest(diff.name, diff.folder, listOf(diff))) }
                    }
                }
            }
        }
    }
}

/** A change inside another card (an approval): the file's name and counts, then its first [maxRows] rows. */
@Composable
internal fun InlineDiff(diff: FileDiff, maxRows: Int = 40) {
    val scheme = MaterialTheme.colorScheme
    val viewer = LocalDiffViewer.current
    val ready = rememberDiff(diff)
    Surface(shape = RoundedCornerShape(12.dp), color = scheme.surface.copy(alpha = 0.7f), modifier = Modifier.fillMaxWidth()) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable { viewer(DiffViewRequest(diff.name, diff.folder, listOf(diff))) }.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    diff.path, style = DIFF_STYLE.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.StartEllipsis,
                    modifier = Modifier.weight(1f),
                )
                DiffStat(diff.adds, diff.dels, bars = false)
            }
            DiffBody(ready, wrap = true, Modifier.padding(bottom = 4.dp), maxRows)
            val more = ready.rows.size - maxRows
            val note = if (more > 0) "$more more lines: tap the file name to see them all" else diffNote(diff)
            note?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 10.dp).padding(bottom = 8.dp))
            }
        }
    }
}

/** The files a turn changed: each opens all of its changes from that turn full screen. */
@Composable
internal fun ChangesCard(item: ChangesItem) {
    var open by rememberSaveable(item.key) { mutableStateOf(item.files.size <= 6) }
    val scheme = MaterialTheme.colorScheme
    val colors = diffColors()
    val hold = LocalHoldRow.current
    val viewer = LocalDiffViewer.current
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = scheme.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.addSign.copy(alpha = 0.3f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable { hold(item.key); open = !open }.padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(Modifier.size(28.dp).clip(RoundedCornerShape(9.dp)).background(scheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                    ToolGlyph(ToolKind.Files, colors.addSign)
                }
                Text(
                    "Changed ${item.files.size} ${if (item.files.size == 1) "file" else "files"}",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                DiffStat(item.adds, item.dels, bars = false)
                Chevron(open)
            }
            if (open) {
                item.files.forEach { file ->
                    HorizontalDivider(Modifier.padding(horizontal = 10.dp), color = scheme.outlineVariant.copy(alpha = 0.5f))
                    Row(
                        Modifier.fillMaxWidth().clickable { viewer(DiffViewRequest(file.name, file.path.substringBeforeLast('/', ""), file.diffs)) }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            file.path, style = DIFF_STYLE.copy(fontSize = 12.5.sp), maxLines = 1, overflow = TextOverflow.StartEllipsis,
                            modifier = Modifier.weight(1f),
                        )
                        when (file.op) {
                            "add" -> Tag("new", colors.addSign)
                            "delete" -> Tag("deleted", colors.delSign)
                        }
                        DiffStat(file.adds, file.dels, bars = false)
                    }
                }
            }
        }
    }
}

/** Changes of one file to read full screen: one edit's, or every edit of the file in a turn, in order. */
class DiffViewRequest(val name: String, val folder: String, val diffs: List<FileDiff>)

/** Opens a file's changes full screen (the viewer lives at the app's root, [DiffViewerHost]). */
val LocalDiffViewer = staticCompositionLocalOf<(DiffViewRequest) -> Unit> { {} }

@Composable
fun DiffViewerHost(content: @Composable () -> Unit) {
    var request by remember { mutableStateOf<DiffViewRequest?>(null) }
    val open = remember { { r: DiffViewRequest -> request = r } }
    CompositionLocalProvider(LocalDiffViewer provides open) {
        content()
        request?.let { DiffViewer(it, onDismiss = { request = null }) }
    }
}

@Composable
private fun DiffViewer(request: DiffViewRequest, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val scheme = MaterialTheme.colorScheme
        val colors = diffColors()
        val wrap = DiffWrap.on
        val ready = request.diffs.map { rememberDiff(it) }
        Surface(color = scheme.surface, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BarButton("Close", active = false, onClick = onDismiss)
                    Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
                        Text(request.name, style = DIFF_STYLE.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                        if (request.folder.isNotEmpty()) {
                            Text(request.folder, style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp), color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.StartEllipsis)
                        }
                    }
                    DiffStat(request.diffs.sumOf { it.adds }, request.diffs.sumOf { it.dels }, bars = false)
                    BarButton("Wrap", active = wrap) { DiffWrap.on = !DiffWrap.on }
                }
                HorizontalDivider(color = scheme.outlineVariant)
                // Sideways, every change scrolls together: the list is as wide as the widest of them.
                val metrics = ready.map { diffMetrics(it.rows) }
                val width = if (wrap) null else {
                    val widest = ready.indices.maxByOrNull { metrics[it].gutter + minOf(ready[it].rows.maxCols, MAX_COLS) * metrics[it].cell }
                    widest?.let { contentWidth(metrics[it], ready[it].rows.maxCols) }
                }
                val scroll = rememberScrollState()
                SelectionContainer(Modifier.weight(1f)) {
                    Box(Modifier.fillMaxSize().then(if (width != null) Modifier.horizontalScroll(scroll) else Modifier)) {
                        LazyColumn(Modifier.then(if (width != null) Modifier.width(width) else Modifier.fillMaxWidth()).fillMaxSize()) {
                            ready.forEachIndexed { d, one ->
                                if (ready.size > 1) {
                                    item(key = "head-$d") {
                                        Row(
                                            Modifier.fillMaxWidth().background(scheme.surfaceContainer).padding(horizontal = 12.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text("Edit ${d + 1} of ${ready.size}", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                                            DiffStat(one.diff.adds, one.diff.dels, bars = false)
                                        }
                                    }
                                }
                                val rows = one.rows
                                var from = 0
                                while (from < rows.size) {
                                    val start = from
                                    val to = minOf(from + CHUNK_ROWS, rows.size)
                                    item(key = "rows-$d-$start") { DiffChunk(one, start, to, metrics[d], colors) }
                                    from = to
                                }
                                diffNote(one.diff)?.let { note ->
                                    item(key = "note-$d") {
                                        Text(note, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                                    }
                                }
                                item(key = "gap-$d") { Box(Modifier.height(10.dp)) }
                            }
                        }
                    }
                }
            }
        }
    }
}
