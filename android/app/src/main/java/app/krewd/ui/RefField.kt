package app.krewd.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.ReplacementSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.OverScroller
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.viewinterop.AndroidView
import app.krewd.data.ImageRef
import app.krewd.data.PendingFile
import app.krewd.data.Refs
import app.krewd.data.humanSize
import kotlin.math.abs

/** How one ref in the composer's text looks: a chat (its agent's face and title), a file, or a picture. */
sealed class RefLook {
    data class Chat(val title: String, val face: KrewdLook?) : RefLook()
    data class File(val name: String, val meta: String, val busy: Boolean = false, val failed: Boolean = false) : RefLook()
    /** [bitmap] null while it loads. */
    data class Picture(val bitmap: Bitmap?, val busy: Boolean = false, val failed: Boolean = false) : RefLook()
}

/** The chip colours, from the theme. */
data class RefColors(val chip: Int, val text: Int, val muted: Int, val failed: Int, val onFailed: Int)

private const val OBJECT = '￼'

/**
 * The text box of the composer and of a margin note, with chats, files and pictures inside the text (the web's RefInput): Compose's own text
 * field cannot hold anything but text, so this is Android's EditText. Each ref is one object character with a
 * [RefChip] over it, so the keyboard sees one character, Backspace takes a chip out whole and the caret never lands
 * inside one. Its value outside is the draft's text with the refs written out (`[[file:L3]]`, `[[chat:<id>]]`,
 * [Refs]); pictures are as tall as [PICTURE_DP] and make their line that tall.
 */
@SuppressLint("ViewConstructor")
class RefEditText(context: Context) : EditText(context) {
    var looks: (String, String) -> RefLook = { _, key -> RefLook.File(key, "") }
    var colors = RefColors(0x33000000, 0xFF000000.toInt(), 0x99000000.toInt(), 0xFFFFDAD6.toInt(), 0xFF410002.toInt())
    /** The text (refs written out) and the caret in it, after each change the owner makes. */
    var onChange: (String, Int, Int) -> Unit = { _, _, _ -> }
    /** The caret came into this field. */
    var onFocused: () -> Unit = {}
    /** A picture in the text was tapped: its key. */
    var onOpenPicture: (String) -> Unit = {}
    private var tapped: RefChip? = null
    private var applying = false
    private val density = resources.displayMetrics.density
    /** False while EditText's own constructor runs: it calls [onSelectionChanged] before these fields are set. */
    private var ready = false
    /** How many lines of plain text the text is as tall as (a picture counts for the lines it takes), when that changes. */
    var onLines: (Int) -> Unit = {}
    private var lines = -1
    private var barColor: Int? = null
    /** Lets a scroll of the text run on after the finger is gone, which an EditText does not do by itself. */
    private val fling = OverScroller(context)
    private var speed: VelocityTracker? = null
    private var touchedAt = 0
    /** What [highlight] last applied (text, ranges, colours); null after the text was replaced. */
    private var highlighted: List<Any>? = null

    init {
        background = null
        setPadding(0, 0, (SCROLLBAR_ROOM_DP * density).toInt(), 0)
        gravity = Gravity.TOP or Gravity.START
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        setHorizontallyScrolling(false)
        // More text than fits: a thin bar that stays, and the cut line fades out, so it is plain there is more.
        isVerticalScrollBarEnabled = true
        isScrollbarFadingEnabled = false
        scrollBarSize = (3 * density).toInt()
        // At the view's own edge, in the room its padding keeps free of text.
        scrollBarStyle = SCROLLBARS_OUTSIDE_OVERLAY
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength((18 * density).toInt())
        overScrollMode = OVER_SCROLL_NEVER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        lineHeight = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 24f, resources.displayMetrics).toInt()
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) {
                if (applying) return
                applying = true
                try {
                    // An object character without its chip (typed, pasted) is not a ref: it goes.
                    var i = s.length - 1
                    while (i >= 0) {
                        if (s[i] == OBJECT && s.getSpans(i, i + 1, RefChip::class.java).none { s.getSpanStart(it) == i }) s.delete(i, i + 1)
                        i--
                    }
                } finally {
                    applying = false
                }
                report()
                countLines()
            }
        })
        setOnFocusChangeListener { _, has -> if (has) onFocused() }
        ready = true
    }

    /** Focus and the keyboard, once the view is on the screen. */
    fun takeKeyboard() = post {
        requestFocus()
        context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(this, 0)
    }

    /** The scrollbar's thumb, in the text's own quiet colour. */
    fun scrollbar(color: Int) {
        // Asking the view for its thumb crashes until one is set, so the colour is kept here.
        if (color == barColor) return
        barColor = color
        verticalScrollbarThumbDrawable = GradientDrawable().apply { setColor(color); cornerRadius = 2 * density }
    }

    /**
     * Compose gives a view it lays out at a fixed height that height as its minimum too, and never takes it back: the
     * box could not become small again after full height. The least height here is [setMinLines]' alone.
     */
    override fun getSuggestedMinimumHeight() = 0

    private fun countLines() {
        val tall = layout?.height ?: return
        val now = ((tall + lineHeight / 2) / lineHeight.coerceAtLeast(1)).coerceAtLeast(1)
        if (now != lines) { lines = now; onLines(now) }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        countLines()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!ready || oldh == 0 || h == oldh) return
        post {
            val end = scrollEnd()
            // Taller: no empty lines under the text. Shorter (the keyboard came up): the caret stays in view.
            if (scrollY > end) scrollTo(scrollX, end)
            if (h < oldh && isFocused && selectionEnd >= 0) bringPointIntoView(selectionEnd)
        }
    }

    private fun scrollEnd() = ((layout?.height ?: 0) - (height - totalPaddingTop - totalPaddingBottom)).coerceAtLeast(0)

    override fun computeScroll() {
        if (ready && fling.computeScrollOffset()) {
            scrollTo(scrollX, fling.currY.coerceIn(0, scrollEnd()))
            postInvalidateOnAnimation()
        } else super.computeScroll()
    }

    /** The text runs on as the finger left it. Not after selecting text or a tap: those did not scroll it. */
    private fun follow(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                fling.forceFinished(true)
                touchedAt = scrollY
                // A text that scrolls keeps the finger: nothing around it (a tray, a sheet, the chat) scrolls instead.
                if (scrollEnd() > 0) parent?.requestDisallowInterceptTouchEvent(true)
                speed?.recycle()
                speed = VelocityTracker.obtain().apply { addMovement(event) }
            }
            MotionEvent.ACTION_MOVE -> speed?.addMovement(event)
            MotionEvent.ACTION_UP -> {
                speed?.let { v ->
                    v.addMovement(event)
                    val config = ViewConfiguration.get(context)
                    v.computeCurrentVelocity(1000, config.scaledMaximumFlingVelocity.toFloat())
                    if (scrollY != touchedAt && !hasSelection() && abs(v.yVelocity) > config.scaledMinimumFlingVelocity) {
                        fling.fling(scrollX, scrollY, 0, -v.yVelocity.toInt(), scrollX, scrollX, 0, scrollEnd())
                        postInvalidateOnAnimation()
                    }
                }
                speed?.recycle(); speed = null
            }
            MotionEvent.ACTION_CANCEL -> { speed?.recycle(); speed = null }
        }
    }

    /**
     * A tap on a picture opens it (as the tiles above the text did); anything else, a drag or a long press on it
     * included, is the text field's own (the caret, selecting).
     */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> tapped = pictureAt(event.x, event.y)
            MotionEvent.ACTION_MOVE -> if (tapped != null && pictureAt(event.x, event.y) !== tapped) tapped = null
            MotionEvent.ACTION_CANCEL -> tapped = null
            MotionEvent.ACTION_UP -> {
                val chip = tapped
                tapped = null
                if (chip != null && event.eventTime - event.downTime < ViewConfiguration.getLongPressTimeout() && pictureAt(event.x, event.y) === chip) {
                    val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                    super.onTouchEvent(cancel)
                    cancel.recycle()
                    onOpenPicture(chip.key)
                    return true
                }
            }
        }
        val used = super.onTouchEvent(event)
        follow(event)
        return used
    }

    private fun pictureAt(x: Float, y: Float): RefChip? {
        val s = text as? Spanned ?: return null
        val lx = x - totalPaddingLeft + scrollX
        val ly = y - totalPaddingTop + scrollY
        return s.getSpans(0, s.length, RefChip::class.java).firstOrNull { it.picture?.contains(lx, ly) == true }
    }

    /** The text with every chip written out as its ref. */
    fun tokenText(): String = written(text, text.length)

    private fun written(s: CharSequence, upTo: Int): String {
        val sp = s as? Spanned ?: return s.substring(0, upTo)
        val out = StringBuilder()
        var i = 0
        while (i < upTo) {
            val c = s[i]
            if (c == OBJECT) sp.getSpans(i, i + 1, RefChip::class.java).firstOrNull { sp.getSpanStart(it) == i }?.let { out.append(it.token) }
            else out.append(c)
            i++
        }
        return out.toString()
    }

    /** Where offset [at] of the written-out text is in the box. */
    private fun boxOffset(written: String, at: Int): Int {
        var box = 0
        var i = 0
        val refs = Refs.draftRefs(written)
        while (i < at) {
            val ref = refs.firstOrNull { it.range.first == i }
            if (ref != null && ref.range.last < at) { i = ref.range.last + 1; box++ } else if (ref != null) break else { i++; box++ }
        }
        return box
    }

    /** Shows [value] (refs written out) with its caret, when it is not what the box already shows. */
    fun show(value: String, selStart: Int, selEnd: Int) {
        // The caret too is not reported back: onChange reads the draft's state, and Compose would then run this again
        // with the old [value] at the next keystroke, which undid it (the first thing typed after a file was added).
        applying = true
        try {
            if (value != tokenText()) {
                setText(build(value), BufferType.EDITABLE)
                highlighted = null
            }
            val a = boxOffset(value, selStart.coerceIn(0, value.length)).coerceIn(0, text.length)
            val b = boxOffset(value, selEnd.coerceIn(0, value.length)).coerceIn(0, text.length)
            if (selectionStart != a || selectionEnd != b) setSelection(minOf(a, b), maxOf(a, b))
        } finally {
            applying = false
        }
    }

    private fun build(value: String): SpannableStringBuilder {
        val out = SpannableStringBuilder()
        var at = 0
        for (ref in Refs.draftRefs(value)) {
            out.append(value, at, ref.range.first)
            val start = out.length
            out.append(OBJECT)
            out.setSpan(RefChip(value.substring(ref.range), ref.kind, ref.key), start, start + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            at = ref.range.last + 1
        }
        out.append(value, at, value.length)
        return out
    }

    /** The chips draw again with [looks] (a title, an upload's state or a picture changed). */
    fun refreshChips() {
        val s = text
        val chips = s.getSpans(0, s.length, RefChip::class.java)
        if (chips.isEmpty()) return
        applying = true
        try {
            chips.forEach { c ->
                val a = s.getSpanStart(c)
                val b = s.getSpanEnd(c)
                s.removeSpan(c)
                s.setSpan(RefChip(c.token, c.kind, c.key), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        } finally {
            applying = false
        }
    }

    /** Colours [ranges] of the written-out text (the agent's commands), in [ink] on a light [wash]. */
    fun highlight(ranges: List<IntRange>, ink: Int, wash: Int) {
        val s = text
        // Runs on every recomposition (each selection change): touch the spans only when the text or ranges changed.
        val want = listOf(tokenText(), ranges, ink, wash)
        if (want == highlighted) return
        highlighted = want
        s.getSpans(0, s.length, CommandInk::class.java).forEach { s.removeSpan(it) }
        s.getSpans(0, s.length, CommandWash::class.java).forEach { s.removeSpan(it) }
        if (ranges.isEmpty()) return
        val written = tokenText()
        for (r in ranges) {
            val a = boxOffset(written, r.first.coerceIn(0, written.length))
            val b = boxOffset(written, (r.last + 1).coerceIn(0, written.length))
            if (b > a && b <= s.length) {
                s.setSpan(CommandInk(ink), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                s.setSpan(CommandWash(wash), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        // EditText's constructor sets the selection before this class's fields exist (onChange is still null then).
        if (!ready || applying || text == null) return
        report()
    }

    private fun report() {
        val s = text ?: return
        val written = written(s, s.length)
        val a = written(s, selectionStart.coerceIn(0, s.length)).length
        val b = written(s, selectionEnd.coerceIn(0, s.length)).length
        onChange(written, a, b)
    }

    private class CommandInk(color: Int) : ForegroundColorSpan(color)
    private class CommandWash(color: Int) : BackgroundColorSpan(color)

    /** One ref drawn over its object character: a pill (chat, file) or a picture. */
    inner class RefChip(val token: String, val kind: String, val key: String) : ReplacementSpan() {
        private val look = looks(kind, key)
        /** Where a picture was last drawn, in the text's layout (for taps); null for a pill. */
        var picture: RectF? = null
            private set
        private val label = TextPaint(Paint.ANTI_ALIAS_FLAG)
        private fun dp(v: Float) = v * density

        private fun chipText(paint: Paint): Pair<String, Float> {
            label.set(paint)
            label.textSize = paint.textSize * 0.88f
            val (name, meta) = when (look) {
                is RefLook.Chat -> look.title to ""
                is RefLook.File -> look.name to look.meta
                is RefLook.Picture -> "" to ""
            }
            val shown = TextUtils.ellipsize(name, label, dp(170f), TextUtils.TruncateAt.END).toString()
            val metaWidth = if (meta.isNotEmpty()) dp(6f) + label.measureText(meta) else 0f
            return shown to label.measureText(shown) + metaWidth
        }

        private fun pictureSize(): Pair<Float, Float> {
            val h = dp(PICTURE_DP)
            val bmp = (look as RefLook.Picture).bitmap ?: return h to h
            val w = (h * bmp.width / bmp.height.coerceAtLeast(1)).coerceIn(dp(40f), dp(PICTURE_MAX_W_DP))
            return w to h
        }

        override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
            val (w, h) = when (look) {
                is RefLook.Picture -> pictureSize()
                else -> {
                    val (_, textW) = chipText(paint)
                    val lead = if (look is RefLook.Chat) dp(18f + 6f) else 0f
                    dp(8f) + lead + textW + dp(10f) to dp(CHIP_DP)
                }
            }
            if (fm != null) {
                val font = paint.fontMetricsInt
                val textH = font.descent - font.ascent
                if (h > textH) {
                    // Taller than the text: the line grows upwards, the baseline stays at the bottom.
                    val extra = h.toInt() - textH
                    val up = if (look is RefLook.Picture) extra else extra / 2
                    fm.ascent = font.ascent - up
                    fm.top = minOf(font.top, fm.ascent)
                    fm.descent = font.descent + (extra - up)
                    fm.bottom = maxOf(font.bottom, fm.descent)
                } else {
                    fm.ascent = font.ascent; fm.top = font.top; fm.descent = font.descent; fm.bottom = font.bottom
                }
            }
            return (w + dp(4f)).toInt()
        }

        override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            val left = x + dp(2f)
            val font = paint.fontMetrics
            when (look) {
                is RefLook.Picture -> {
                    val (w, h) = pictureSize()
                    val rect = RectF(left, y + font.descent - h, left + w, y + font.descent)
                    picture = rect
                    val radius = dp(10f)
                    val bmp = look.bitmap
                    val fill = Paint(Paint.ANTI_ALIAS_FLAG)
                    if (bmp != null) {
                        val save = canvas.save()
                        val path = android.graphics.Path().apply { addRoundRect(rect, radius, radius, android.graphics.Path.Direction.CW) }
                        canvas.clipPath(path)
                        // Cropped to fill, like the web's object-fit: cover.
                        val scale = maxOf(w / bmp.width, h / bmp.height)
                        val sw = w / scale
                        val sh = h / scale
                        val src = android.graphics.Rect(((bmp.width - sw) / 2).toInt(), ((bmp.height - sh) / 2).toInt(), ((bmp.width + sw) / 2).toInt(), ((bmp.height + sh) / 2).toInt())
                        fill.isFilterBitmap = true
                        if (look.busy) fill.alpha = 140
                        canvas.drawBitmap(bmp, src, rect, fill)
                        canvas.restoreToCount(save)
                    } else {
                        fill.color = colors.chip
                        canvas.drawRoundRect(rect, radius, radius, fill)
                    }
                    if (look.failed) {
                        fill.color = colors.failed; fill.alpha = 200
                        canvas.drawRoundRect(rect, radius, radius, fill)
                    }
                }
                else -> {
                    val (shown, textW) = chipText(paint)
                    val failed = look is RefLook.File && look.failed
                    val lead = if (look is RefLook.Chat) dp(18f + 6f) else 0f
                    val w = dp(8f) + lead + textW + dp(10f)
                    val h = dp(CHIP_DP)
                    val cy = y + (font.ascent + font.descent) / 2
                    val rect = RectF(left, cy - h / 2, left + w, cy + h / 2)
                    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (failed) colors.failed else colors.chip }
                    canvas.drawRoundRect(rect, h / 2, h / 2, fill)
                    var tx = left + dp(8f)
                    if (look is RefLook.Chat) {
                        val face = look.face
                        val side = dp(18f)
                        if (face != null) drawStillFace(canvas, face, tx, cy - side / 2, side)
                        else canvas.drawCircle(tx + side / 2, cy, side / 2, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors.muted })
                        tx += side + dp(6f)
                    }
                    label.color = if (failed) colors.onFailed else if (look is RefLook.File && look.busy) colors.muted else colors.text
                    val base = cy - (label.ascent() + label.descent()) / 2
                    canvas.drawText(shown, tx, base, label)
                    if (look is RefLook.File && look.meta.isNotEmpty()) {
                        label.color = if (failed) colors.onFailed else colors.muted
                        canvas.drawText(look.meta, tx + label.measureText(shown) + dp(6f), base, label)
                    }
                }
            }
        }
    }

    companion object {
        const val PICTURE_DP = 72f
        const val PICTURE_MAX_W_DP = 150f
        const val CHIP_DP = 28f
        const val SCROLLBAR_ROOM_DP = 10f
    }
}

/** How a draft's [PendingFile]s look in a text, by their key in it; [key] changes when one should draw again. */
class FileLooks(val of: (String) -> RefLook, val key: Any)

@Composable
fun rememberFileLooks(files: List<PendingFile>): FileLooks {
    // Pictures for their chips, small (the chip is 72 dp tall).
    val pictures = files.filter { it.isImage }.associate { f ->
        f.localId to key(f.localId) {
            (rememberImage(f.image, 360) as? ImageLoad.Ready)?.bitmap?.asAndroidBitmap()
        }
    }
    return FileLooks(
        of = { key ->
            val f = files.firstOrNull { "L${it.localId}" == key }
            when {
                f == null -> RefLook.File("File not here any more", "", failed = true)
                f.isImage -> RefLook.Picture(pictures[f.localId], busy = f.uploading, failed = f.error != null)
                else -> RefLook.File(f.name, if (f.error != null) "not uploaded" else if (f.uploading) "uploading…" else humanSize(f.size),
                    busy = f.uploading, failed = f.error != null)
            }
        },
        key = listOf(files, pictures.mapValues { it.value != null }),
    )
}

/** Reaches a [RefField] from outside it: [takeKeyboard] puts the caret back where it was and opens the keyboard. */
class RefFieldHandle {
    internal var open: () -> Unit = {}
    fun takeKeyboard() = open()
}

/**
 * [RefEditText] in Compose: [value] holds the draft's text with refs written out; [looks] draws each ref ([looksKey]
 * changes when one should draw again); [commandRanges] are the agent's commands in the text, shown in [ink].
 */
@Composable
fun RefField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    looks: (String, String) -> RefLook,
    looksKey: Any,
    hint: String,
    textColor: Color,
    hintColor: Color,
    ink: Color,
    colors: RefColors,
    commandRanges: List<IntRange>,
    /** The box grows to this many lines, then its text scrolls; null: as tall as the layout lets it be. */
    maxLines: Int?,
    modifier: Modifier = Modifier,
    textSizeSp: Float = 16f,
    lineHeightSp: Float = 24f,
    medium: Boolean = false,
    minLines: Int = 1,
    /** Focus and the keyboard as soon as it is shown (the new-task sheet). */
    autoFocus: Boolean = false,
    /** The draft's files: a tapped picture opens in the viewer with the others, in the order the text places them. */
    files: List<PendingFile> = emptyList(),
    /** Turned on, it takes focus and the keyboard once, then calls [onKeyboardTaken] (a note just added). */
    takeKeyboard: Boolean = false,
    onKeyboardTaken: () -> Unit = {},
    /** The caret came into this field: files added next go here. */
    onFocused: () -> Unit = {},
    /** How many lines tall the whole text is, also while only part of it shows. */
    onLines: (Int) -> Unit = {},
    /** Focuses the field and opens the keyboard when called (the bottom panel closing back to it). */
    handle: RefFieldHandle? = null,
) {
    val view = remember { arrayOfNulls<RefEditText>(1) }
    if (handle != null) DisposableEffect(handle) {
        val open: () -> Unit = { view[0]?.takeKeyboard() }
        handle.open = open
        onDispose { if (handle.open === open) handle.open = {} }
    }
    LaunchedEffect(takeKeyboard) {
        if (takeKeyboard) {
            view[0]?.takeKeyboard()
            onKeyboardTaken()
        }
    }
    val viewer = LocalImageViewer.current
    val openPicture: (String) -> Unit = { key ->
        val shown = Refs.draftRefs(value.text).filter { it.kind == "file" }.map { it.key }.distinct()
            .mapNotNull { k -> files.firstOrNull { "L${it.localId}" == k && it.isImage } }
        val at = shown.indexOfFirst { "L${it.localId}" == key }
        if (at >= 0) viewer?.open?.invoke(shown.map { it.image }, at)
    }
    AndroidView(
        factory = { context ->
            RefEditText(context).apply {
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, textSizeSp)
                lineHeight = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, lineHeightSp, resources.displayMetrics).toInt()
                if (medium) typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, 500, false)
                this.minLines = minLines
                if (autoFocus) takeKeyboard()
                view[0] = this
            }
        },
        modifier = modifier,
        update = { e ->
            e.onChange = { text, a, b -> onValueChange(TextFieldValue(text, TextRange(a, b))) }
            e.onOpenPicture = openPicture
            e.onFocused = onFocused
            e.onLines = onLines
            e.colors = colors
            val looksChanged = e.tag != looksKey
            e.looks = looks
            e.tag = looksKey
            // Every selection change recomposes this, so only what really changed is set: setHint in particular
            // throws away the text layout (WRAP_CONTENT width), and with it the long press's drag to select and the
            // selection toolbar.
            if (e.currentTextColor != textColor.toArgb()) e.setTextColor(textColor.toArgb())
            if (e.currentHintTextColor != hintColor.toArgb()) e.setHintTextColor(hintColor.toArgb())
            if (e.hint?.toString() != hint) e.hint = hint
            e.scrollbar(hintColor.copy(alpha = hintColor.alpha * 0.45f).toArgb())
            val maxPx = maxLines?.let { it * e.lineHeight } ?: Int.MAX_VALUE
            if (e.maxHeight != maxPx) e.maxHeight = maxPx
            if ((e.textCursorDrawable as? LineCursor)?.color != ink.toArgb()) e.textCursorDrawable = LineCursor(e, ink.toArgb())
            e.show(value.text, value.selection.start, value.selection.end)
            if (looksChanged) e.refreshChips()
            e.highlight(commandRanges, ink.toArgb(), ink.copy(alpha = 0.16f).toArgb())
        },
    )
}

/**
 * The caret: one text line tall at most. A line a picture made taller keeps its text at the bottom, and the caret
 * stays there beside the text instead of running the picture's whole height.
 */
private class LineCursor(private val field: EditText, val color: Int) : Drawable() {
    private val paint = Paint().apply { this.color = this@LineCursor.color }
    private val width = (2 * field.resources.displayMetrics.density).toInt()

    override fun draw(canvas: Canvas) {
        val b = bounds
        val font = field.paint.fontMetricsInt
        val tall = (font.descent - font.ascent) + font.descent
        canvas.drawRect(b.left.toFloat(), maxOf(b.top, b.bottom - tall).toFloat(), (b.left + width).toFloat(), b.bottom.toFloat(), paint)
    }

    override fun getIntrinsicWidth() = width
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
