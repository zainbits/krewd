package app.krewd.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Whether the liquid glass (Vitreous on the chat's title bar and composer, Meniscus on the nav bar) is drawn. Off,
 * the same pieces draw flat in solid colours with no offscreen pass, and still stretch and merge. [on] is the
 * Settings switch unless [throttled]: battery saver or a hot phone turn the glass off, and Settings then shows the
 * switch off and greyed out. [clarity] and [dark] are what the
 * glass is drawn with (the Glass clarity setting and the theme), for a piece that needs its own variant; [tint] is
 * the glass colour, the theme's surface container, so it follows the wallpaper (Monet).
 */
@Immutable
data class KrewdGlass(
    val on: Boolean,
    val throttled: Boolean,
    val clarity: Float = 0.35f,
    val dark: Boolean = false,
    val tint: Color = Color.Unspecified,
)

val LocalKrewdGlass = compositionLocalOf { KrewdGlass(on = false, throttled = false) }
