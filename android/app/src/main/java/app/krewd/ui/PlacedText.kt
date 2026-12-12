package app.krewd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.krewd.R
import app.krewd.data.Attachment
import app.krewd.data.ChatRef
import app.krewd.data.ImageRef
import app.krewd.data.Refs
import app.krewd.data.humanSize

private val PICTURE_W = 96.dp
private val PICTURE_H = 72.dp
private val CHIP_H = 34.dp
private val CHIP_TEXT_MAX = 240.dp

/**
 * A sent message's text with its files and chats where the owner placed them (Refs): pictures, file and chat chips
 * in the line, the way the composer showed them. A picture opens the viewer, a chat chip opens that chat.
 */
@Composable
fun PlacedText(
    segments: List<Refs.Seg>,
    files: List<Attachment>,
    chats: List<ChatRef>,
    known: (String) -> Boolean,
    color: Color,
    onOpenChat: (String) -> Unit,
) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val label = MaterialTheme.typography.labelLarge
    val small = MaterialTheme.typography.bodySmall
    val viewer = LocalImageViewer.current
    val pictures = files.filter { it.isImage }
    val pictureRefs = pictures.map { ImageRef.Sent(it) }
    fun textWidth(text: String, style: androidx.compose.ui.text.TextStyle): Dp =
        with(density) { measurer.measure(text, style, maxLines = 1).size.width.toDp() }.coerceAtMost(CHIP_TEXT_MAX)

    // Taps on a picture or a chat chip, by placeholder (in the text's order): caught before the selection sees them.
    val taps = ArrayList<(() -> Unit)?>()
    val inline = HashMap<String, InlineTextContent>()
    val body = LocalTextStyle.current
    // The text by lines; a line holding a ref lays out at its own height so a picture or chip makes room for itself
    // (a fixed line height would draw it over the lines above). Lines of plain text keep the bubble's line height.
    val lines = ArrayList<ArrayList<IndexedValue<Refs.Seg>>>()
    lines.add(ArrayList())
    segments.forEachIndexed { i, seg ->
        if (seg is Refs.Seg.Text) {
            seg.text.split('\n').forEachIndexed { j, part ->
                if (j > 0) lines.add(ArrayList())
                if (part.isNotEmpty()) lines.last().add(IndexedValue(i, Refs.Seg.Text(part)))
            }
        } else lines.last().add(IndexedValue(i, seg))
    }
    val text = buildAnnotatedString {
        fun line(segs: List<IndexedValue<Refs.Seg>>) = segs.forEach { (i, seg) ->
            when (seg) {
                is Refs.Seg.Text -> append(seg.text)
                is Refs.Seg.Ref -> {
                    val id = "ref$i"
                    if (seg.kind == "chat") {
                        val chat = chats.getOrNull(seg.n) ?: return@forEach
                        val there = known(chat.id)
                        val w = 8.dp + 18.dp + 6.dp + textWidth(if (there) chat.title else "Deleted chat", label) +
                            (if (there) 6.dp + 16.dp + 8.dp else 12.dp) + 2.dp
                        inline[id] = InlineTextContent(placeholder(w, CHIP_H, density, PlaceholderVerticalAlign.TextCenter)) {
                            Box(Modifier.padding(horizontal = 1.dp)) { ChatChip(chat, there, color, Color(0x22000000), onOpenChat) }
                        }
                        taps += if (there) ({ onOpenChat(chat.id) }) else null
                    } else {
                        val f = files.getOrNull(seg.n) ?: return@forEach
                        val at = pictures.indexOf(f)
                        if (at >= 0) {
                            inline[id] = InlineTextContent(placeholder(PICTURE_W + 4.dp, PICTURE_H + 4.dp, density, PlaceholderVerticalAlign.TextBottom)) {
                                Thumbnail(
                                    pictureRefs[at],
                                    Modifier.padding(2.dp).fillMaxSize().clip(RoundedCornerShape(10.dp)).background(Color(0x22000000)),
                                )
                            }
                            taps += { viewer?.open?.invoke(pictureRefs, at) }
                        } else {
                            val shown = "${f.name} · ${humanSize(f.size)}"
                            val w = 8.dp + 16.dp + 6.dp + textWidth(shown, small) + 10.dp + 2.dp
                            inline[id] = InlineTextContent(placeholder(w, 28.dp, density, PlaceholderVerticalAlign.TextCenter)) {
                                Row(
                                    Modifier.padding(horizontal = 1.dp).clip(CircleShape).background(Color(0x22000000)).padding(start = 8.dp, end = 10.dp, top = 5.dp, bottom = 5.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(painterResource(R.drawable.ic_attach_24), contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
                                    Text(shown, color = color, style = small, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            taps += null
                        }
                    }
                    appendInlineContent(id, "￼")
                }
            }
        }
        // Runs of lines of the same kind make one paragraph each; paragraphs need no newline between them.
        var from = 0
        while (from < lines.size) {
            val placed = lines[from].any { it.value is Refs.Seg.Ref }
            var to = from
            while (to + 1 < lines.size && lines[to + 1].any { it.value is Refs.Seg.Ref } == placed) to++
            withStyle(ParagraphStyle(lineHeight = if (placed) TextUnit.Unspecified else body.lineHeight)) {
                for (k in from..to) {
                    if (k > from) append('\n')
                    line(lines[k])
                }
            }
            from = to + 1
        }
    }
    var laid by remember { mutableStateOf<TextLayoutResult?>(null) }
    val currentTaps by rememberUpdatedState(taps)
    Box(
        Modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val rects = laid?.placeholderRects ?: return@awaitEachGesture
                val hit = rects.indexOfFirst { it != null && it.contains(down.position) }
                val tap = currentTaps.getOrNull(hit) ?: return@awaitEachGesture
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                    // Like a button: the finger may wander, as long as it stays on the picture or chip.
                    if (rects[hit]?.inflate(viewConfiguration.touchSlop)?.contains(change.position) != true) return@awaitEachGesture
                    if (change.uptimeMillis - down.uptimeMillis > viewConfiguration.longPressTimeoutMillis) return@awaitEachGesture
                    if (!change.pressed) {
                        change.consume()
                        tap()
                        return@awaitEachGesture
                    }
                }
            }
        },
    ) {
        SelectionContainer {
            Text(text, color = color, inlineContent = inline, style = body.copy(lineHeight = TextUnit.Unspecified), onTextLayout = { laid = it })
        }
    }
}

private fun placeholder(w: Dp, h: Dp, density: androidx.compose.ui.unit.Density, align: PlaceholderVerticalAlign) =
    with(density) { Placeholder(w.toSp(), h.toSp(), align) }
