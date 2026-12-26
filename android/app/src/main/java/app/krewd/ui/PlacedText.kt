package app.krewd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.withAnnotation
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

/** The files and chats a text places, by [RefNode.id]: what stands in the line, and what a tap on it does. */
internal class PlacedRefs(val inline: Map<String, InlineTextContent>, val taps: Map<String, () -> Unit>)

/** Pictures, file and chat chips for the [refs] of a sent message's text, the way the composer showed them. A picture
 *  opens the viewer, a chat chip opens that chat. */
@Composable
internal fun placedRefs(
    refs: Set<Refs.Seg.Ref>,
    files: List<Attachment>,
    chats: List<ChatRef>,
    known: (String) -> Boolean,
    color: Color,
    onOpenChat: (String) -> Unit,
): PlacedRefs {
    if (refs.isEmpty()) return NO_REFS
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val label = MaterialTheme.typography.labelLarge
    val small = MaterialTheme.typography.bodySmall
    val viewer = LocalImageViewer.current
    val pictures = files.filter { it.isImage }
    val pictureRefs = pictures.map { ImageRef.Sent(it) }
    fun textWidth(text: String, style: TextStyle): Dp =
        with(density) { measurer.measure(text, style, maxLines = 1).size.width.toDp() }.coerceAtMost(CHIP_TEXT_MAX)

    val taps = HashMap<String, () -> Unit>()
    val inline = HashMap<String, InlineTextContent>()
    for (ref in refs) {
        val id = "${ref.kind}:${ref.n}"
        if (ref.kind == "chat") {
            val chat = chats.getOrNull(ref.n) ?: continue
            val there = known(chat.id)
            val w = 8.dp + 18.dp + 6.dp + textWidth(if (there) chat.title else "Deleted chat", label) +
                (if (there) 6.dp + 16.dp + 8.dp else 12.dp) + 2.dp
            inline[id] = InlineTextContent(placeholder(w, CHIP_H, density, PlaceholderVerticalAlign.TextCenter)) {
                Box(Modifier.padding(horizontal = 1.dp)) { ChatChip(chat, there, color, Color(0x22000000), onOpenChat) }
            }
            if (there) taps[id] = { onOpenChat(chat.id) }
            continue
        }
        val f = files.getOrNull(ref.n) ?: continue
        val at = pictures.indexOf(f)
        if (at >= 0) {
            inline[id] = InlineTextContent(placeholder(PICTURE_W + 4.dp, PICTURE_H + 4.dp, density, PlaceholderVerticalAlign.TextBottom)) {
                Thumbnail(
                    pictureRefs[at],
                    Modifier.padding(2.dp).fillMaxSize().clip(RoundedCornerShape(10.dp)).background(Color(0x22000000)),
                )
            }
            taps[id] = { viewer?.open?.invoke(pictureRefs, at) }
            continue
        }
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
    }
    return PlacedRefs(inline, taps)
}

private val NO_REFS = PlacedRefs(emptyMap(), emptyMap())

/** Marks a ref's place in a text, with its id. */
private const val REF_TAG = "placed-ref"

internal fun AnnotatedString.Builder.appendRef(id: String) {
    withAnnotation(REF_TAG, id) { appendInlineContent(id, "\uFFFC") }
}

/** The ids of the refs in this text, in its order. */
internal fun AnnotatedString.refIds(): List<String> = getStringAnnotations(REF_TAG, 0, length).sortedBy { it.start }.map { it.item }

/**
 * This text by lines: a line holding a ref lays out at its own height, so a picture or chip makes room for itself (a
 * fixed line height would draw it over the lines above). Lines of plain text keep [lineHeight]. Draw it with no line
 * height of its own.
 */
internal fun AnnotatedString.withRoomForRefs(lineHeight: TextUnit): AnnotatedString {
    val refs = getStringAnnotations(REF_TAG, 0, length)
    val lines = ArrayList<IntRange>()
    var from = 0
    while (from <= length) {
        val to = text.indexOf('\n', from).let { if (it < 0) length else it }
        lines += from until to
        from = to + 1
    }
    fun placed(line: IntRange) = refs.any { it.start in line }
    return buildAnnotatedString {
        // Runs of lines of the same kind make one paragraph each; paragraphs need no newline between them.
        var at = 0
        while (at < lines.size) {
            var to = at
            while (to + 1 < lines.size && placed(lines[to + 1]) == placed(lines[at])) to++
            withStyle(ParagraphStyle(lineHeight = if (placed(lines[at])) TextUnit.Unspecified else lineHeight)) {
                append(this@withRoomForRefs.subSequence(lines[at].first, lines[to].last + 1))
            }
            at = to + 1
        }
    }
}

/** Taps on the refs of the text laid out in [layout]: caught before the selection sees them. */
@Composable
internal fun Modifier.refTaps(layout: () -> TextLayoutResult?, ids: List<String>, taps: Map<String, () -> Unit>): Modifier {
    val currentIds by rememberUpdatedState(ids)
    val currentTaps by rememberUpdatedState(taps)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val rects = layout()?.placeholderRects ?: return@awaitEachGesture
            val hit = rects.indexOfFirst { it != null && it.contains(down.position) }
            val tap = currentTaps[currentIds.getOrNull(hit)] ?: return@awaitEachGesture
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
    }
}

private fun placeholder(w: Dp, h: Dp, density: androidx.compose.ui.unit.Density, align: PlaceholderVerticalAlign) =
    with(density) { Placeholder(w.toSp(), h.toSp(), align) }
