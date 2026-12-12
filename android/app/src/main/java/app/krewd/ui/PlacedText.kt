package app.krewd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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

    val inline = HashMap<String, InlineTextContent>()
    val text = buildAnnotatedString {
        segments.forEachIndexed { i, seg ->
            when (seg) {
                is Refs.Seg.Text -> append(seg.text)
                is Refs.Seg.Ref -> {
                    val id = "ref$i"
                    if (seg.kind == "chat") {
                        val chat = chats.getOrNull(seg.n) ?: return@forEachIndexed
                        val there = known(chat.id)
                        val w = 8.dp + 18.dp + 6.dp + textWidth(if (there) chat.title else "Deleted chat", label) +
                            (if (there) 6.dp + 16.dp + 8.dp else 12.dp) + 2.dp
                        inline[id] = InlineTextContent(placeholder(w, CHIP_H, density, PlaceholderVerticalAlign.TextCenter)) {
                            Box(Modifier.padding(horizontal = 1.dp)) { ChatChip(chat, there, color, Color(0x22000000), onOpenChat) }
                        }
                    } else {
                        val f = files.getOrNull(seg.n) ?: return@forEachIndexed
                        val at = pictures.indexOf(f)
                        if (at >= 0) {
                            inline[id] = InlineTextContent(placeholder(PICTURE_W + 4.dp, PICTURE_H + 4.dp, density, PlaceholderVerticalAlign.TextBottom)) {
                                Thumbnail(
                                    pictureRefs[at],
                                    Modifier.padding(2.dp).fillMaxSize().clip(RoundedCornerShape(10.dp)).background(Color(0x22000000))
                                        .clickable { viewer?.open?.invoke(pictureRefs, at) },
                                )
                            }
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
                        }
                    }
                    appendInlineContent(id, "￼")
                }
            }
        }
    }
    SelectionContainer { Text(text, color = color, inlineContent = inline) }
}

private fun placeholder(w: Dp, h: Dp, density: androidx.compose.ui.unit.Density, align: PlaceholderVerticalAlign) =
    with(density) { Placeholder(w.toSp(), h.toSp(), align) }
