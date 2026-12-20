package app.krewd.phone

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.annotation.SuppressLint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import app.krewd.R

/**
 * The pill the owner can turn on (Settings > Phone control > Show a pill; the Live Update, [PhoneLive], is always
 * there): a small pill over any app while an agent uses the phone (an accessibility overlay), with the agent's face,
 * what it does now and Stop. It can be dragged anywhere and stays where it was left (kept on this phone). Reading the screen as text shows the
 * lines icon; a screenshot turns it lavender for a moment and the screen's edge glows once, like a camera flash (the
 * pill itself is hidden while the picture is taken). The icon's tile breathes while a command runs; it rests when
 * the agent is idle. With Remove animations on, nothing moves (ValueAnimator follows the phone's animation scale).
 * Main thread only.
 */
internal class PhoneOverlay(private val service: AccessibilityService, private val onStop: () -> Unit) {
    enum class Doing(val label: String, val shot: Boolean = false) {
        Reading("Reading"), Shot("Screenshot", shot = true), Tapping("Tapping"), Typing("Typing"), Scrolling("Scrolling"),
        Opening("Opening"), Waiting("Watching"), Idle("Ready"), Reconnecting("Reconnecting"),
    }

    private val wm = service.getSystemService(WindowManager::class.java)
    private var pill: View? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var icon: ImageView? = null
    private var tile: FrameLayout? = null
    private var label: TextView? = null
    private var breath: ValueAnimator? = null

    val showing: Boolean get() = pill != null

    private fun dp(v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, service.resources.displayMetrics).toInt()

    fun show(agent: String) {
        if (pill != null) return
        val tileBg = GradientDrawable().apply { cornerRadius = dp(7f).toFloat(); setColor(TILE) }
        val face = View(service).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF8FB4FF.toInt(), 0xFFC79BFF.toInt())).apply { shape = GradientDrawable.OVAL }
            contentDescription = agent
        }
        val iconView = ImageView(service).apply { setImageResource(R.drawable.ic_phone_read); setColorFilter(PRIMARY) }
        val tileView = FrameLayout(service).apply {
            background = tileBg
            addView(iconView, FrameLayout.LayoutParams(dp(13f), dp(13f), Gravity.CENTER))
        }
        val labelView = TextView(service).apply {
            setTextColor(ON)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            text = Doing.Idle.label
            minWidth = dp(68f)
        }
        val stop = TextView(service).apply {
            text = "Stop"
            setTextColor(ON)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = GradientDrawable().apply { cornerRadius = dp(99f).toFloat(); setColor(STOP_BG) }
            setPadding(dp(11f), dp(4f), dp(11f), dp(4f))
            setOnClickListener { onStop() }
            contentDescription = "Stop $agent using this phone"
        }
        val row = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(99f).toFloat(); setColor(PILL_BG); setStroke(dp(1f), PILL_STROKE)
            }
            setPadding(dp(6f), dp(5f), dp(5f), dp(5f))
            addView(face, LinearLayout.LayoutParams(dp(16f), dp(16f)).apply { marginEnd = dp(6f) })
            addView(tileView, LinearLayout.LayoutParams(dp(22f), dp(22f)).apply { marginEnd = dp(7f) })
            addView(labelView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6f) })
            addView(stop)
            contentDescription = "$agent is using this phone"
        }
        val top = runCatching {
            wm.currentWindowMetrics.windowInsets.getInsets(WindowInsets.Type.statusBars()).top
        }.getOrDefault(dp(28f))
        val saved = PhoneControl.prefs(service)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = saved.getInt("pill_x", 0)
            y = saved.getInt("pill_y", top + dp(6f))
            title = "Krewd phone control"
        }
        draggable(row, params)
        runCatching { wm.addView(row, params) }.onFailure { return }
        pill = row; pillParams = params; icon = iconView; tile = tileView; label = labelView
    }

    /** Drag the pill anywhere (Stop keeps its own taps); where it is left is kept for next time. */
    @SuppressLint("ClickableViewAccessibility")
    private fun draggable(view: View, params: WindowManager.LayoutParams) {
        val slop = ViewConfiguration.get(service).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = params.x; startY = params.y; moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (moved || dx * dx + dy * dy > slop * slop) {
                        moved = true
                        val bounds = wm.currentWindowMetrics.bounds
                        val half = ((bounds.width() - v.width) / 2).coerceAtLeast(0)
                        params.x = (startX + dx.toInt()).coerceIn(-half, half)
                        params.y = (startY + dy.toInt()).coerceIn(0, (bounds.height() - v.height).coerceAtLeast(0))
                        runCatching { wm.updateViewLayout(v, params) }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (moved) {
                    PhoneControl.prefs(service).edit().putInt("pill_x", params.x).putInt("pill_y", params.y).apply()
                }
            }
            true
        }
    }

    fun hide() {
        breath?.cancel(); breath = null
        pill?.let { runCatching { wm.removeView(it) } }
        pill = null; pillParams = null; icon = null; tile = null; label = null
    }

    /** What the agent does now; [busy] breathes the tile until the next call. */
    fun doing(what: Doing, busy: Boolean) {
        val text = label ?: return
        text.text = what.label
        text.setTextColor(if (what.shot) SAW else if (what == Doing.Reconnecting) DIM else ON)
        icon?.setImageResource(if (what.shot) R.drawable.ic_phone_shot else if (what == Doing.Reading || what == Doing.Waiting || what == Doing.Idle || what == Doing.Reconnecting) R.drawable.ic_phone_read else R.drawable.ic_phone_act)
        val accent = if (what.shot) SAW else PRIMARY
        icon?.setColorFilter(if (what == Doing.Reconnecting) DIM else accent)
        val bg = tile?.background as? GradientDrawable ?: return
        breath?.cancel()
        breath = null
        if (!busy) {
            bg.setColor(TILE)
            return
        }
        breath = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 900
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { bg.setColor(ColorUtils.blendARGB(TILE, ColorUtils.compositeColors(ColorUtils.setAlphaComponent(accent, 66), TILE), it.animatedValue as Float)) }
            start()
        }
    }

    /** Hides the pill for a screenshot (so the picture shows the app, not Krewd). */
    fun setHidden(hidden: Boolean) {
        pill?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
    }

    /** While a gesture runs, the pill lets touches through (an agent's tap under it must reach the app, not Stop). */
    fun passTouches(on: Boolean) {
        val view = pill ?: return
        val params = pillParams ?: return
        params.flags = if (on) params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        else params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        runCatching { wm.updateViewLayout(view, params) }
    }

    /** The screen's edge glows lavender once: a screenshot was just taken. */
    fun flash() {
        val edge = View(service).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(36f).toFloat()
                setStroke(dp(3f), SAW)
                setColor(Color.TRANSPARENT)
            }
            alpha = 0f
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { title = "Krewd screenshot" }
        if (runCatching { wm.addView(edge, params) }.isFailure) return
        edge.animate().alpha(1f).setDuration(90).withEndAction {
            edge.animate().alpha(0f).setDuration(520).withEndAction { runCatching { wm.removeView(edge) } }.start()
        }.start()
    }

    companion object {
        private const val PILL_BG = 0xE0141820.toInt()
        private const val PILL_STROKE = 0xFF3A3E48.toInt()
        private const val TILE = 0xFF34373F.toInt()
        private const val STOP_BG = 0xFF3A3E48.toInt()
        private const val ON = 0xFFDFE2EA.toInt()
        private const val DIM = 0xFF9AA0AD.toInt()
        private const val PRIMARY = 0xFFAAC7FF.toInt()
        const val SAW = 0xFFE2B8FF.toInt()
    }
}
