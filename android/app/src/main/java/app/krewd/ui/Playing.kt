/**
 * Plays a handed-back video or sound where it stands in the chat (HandedPreviews.kt), read from Krewd piece by piece
 * ([FilePieces]) over the app's own connection. One at a time per chat: a new one ends the one before.
 */
package app.krewd.ui

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.krewd.R
import app.krewd.data.clock
import kotlinx.coroutines.delay

@Stable
class FilePlayer(context: Context, private val pieces: (path: String, size: Long) -> MediaDataSource, private val onFailed: (String) -> Unit) {
    /** What plays, or is paused; null: nothing. */
    var path by mutableStateOf<String?>(null); private set
    var playing by mutableStateOf(false); private set
    /** It has nothing to play yet. */
    var waiting by mutableStateOf(false); private set
    /** Where it is, and how long it is (ms; 0: not known). */
    var at by mutableLongStateOf(0L); private set
    var length by mutableLongStateOf(0L); private set
    /** A video's width for its height. */
    var ratio by mutableFloatStateOf(16f / 9f); private set

    private var player: MediaPlayer? = null
    private var ready = false
    private var surface: Surface? = null
    private val audio = context.getSystemService(AudioManager::class.java)
    private val sounds = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(sounds)
        .setOnAudioFocusChangeListener { if (it < 0) pause() }.build()

    fun start(path: String, size: Long, video: Boolean) {
        stop()
        this.path = path
        waiting = true
        playing = true
        val made = MediaPlayer()
        player = made
        try {
            made.setAudioAttributes(sounds)
            made.setDataSource(pieces(path, size))
            if (video) surface?.let(made::setSurface)
            made.setOnVideoSizeChangedListener { _, w, h -> if (made === player && w > 0 && h > 0) ratio = w.toFloat() / h }
            made.setOnPreparedListener {
                if (made !== player) return@setOnPreparedListener
                ready = true
                waiting = false
                length = made.duration.coerceAtLeast(0).toLong()
                if (playing) resume()
            }
            made.setOnInfoListener { _, what, _ ->
                if (made === player && what == MediaPlayer.MEDIA_INFO_BUFFERING_START) waiting = true
                if (made === player && what == MediaPlayer.MEDIA_INFO_BUFFERING_END) waiting = false
                false
            }
            made.setOnCompletionListener {
                if (made !== player) return@setOnCompletionListener
                playing = false
                made.seekTo(0)
                at = 0
                audio.abandonAudioFocusRequest(focus)
            }
            made.setOnErrorListener { _, _, _ -> if (made === player) fail(); true }
            made.prepareAsync()
        } catch (e: Exception) {
            android.util.Log.w("Krewd", "cannot play $path", e)
            fail()
        }
    }

    private fun fail() {
        val name = path?.substringAfterLast('/').orEmpty()
        stop()
        onFailed("Cannot play $name here. Download it to open it in another app.")
    }

    private fun resume() {
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { playing = false; return }
        player?.start()
        playing = true
    }

    fun pause() {
        playing = false
        if (ready) player?.takeIf { it.isPlaying }?.pause()
        audio.abandonAudioFocusRequest(focus)
    }

    fun toggle() = when {
        playing -> pause()
        ready -> resume()
        else -> playing = true // it starts once it is ready
    }

    fun seek(ms: Long) {
        if (!ready) return
        at = ms.coerceIn(0, length)
        player?.seekTo(at, MediaPlayer.SEEK_CLOSEST)
    }

    /** Reads where it is; called a few times a second while it plays. */
    fun tick() {
        if (ready && playing) at = player?.currentPosition?.toLong() ?: at
    }

    fun stop() {
        val old = player
        player = null
        ready = false
        path = null
        playing = false
        waiting = false
        at = 0
        length = 0
        ratio = 16f / 9f
        audio.abandonAudioFocusRequest(focus)
        // It waits for a read that is under way: not on the screen's thread.
        if (old != null) Thread({ runCatching { old.release() } }, "krewd-player-end").start()
    }

    internal fun shownOn(to: Surface) {
        surface = to
        player?.setSurface(to)
        // A paused video draws its picture again on the new screen.
        if (ready && !playing) player?.seekTo(at, MediaPlayer.SEEK_CLOSEST)
    }

    internal fun hiddenFrom(gone: Surface) {
        if (surface !== gone) return
        surface = null
        player?.setSurface(null)
    }
}

/** The chat's player: it stops with the chat, and pauses when the app leaves the screen. */
@Composable
fun rememberFilePlayer(key: Any?, pieces: (String, Long) -> MediaDataSource, onFailed: (String) -> Unit): FilePlayer {
    val context = androidx.compose.ui.platform.LocalContext.current
    val player = remember(key) { FilePlayer(context.applicationContext, pieces, onFailed) }
    DisposableEffect(player) { onDispose { player.stop() } }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { player.pause() }
    LaunchedEffect(player, player.playing) {
        while (player.playing) {
            player.tick()
            delay(200)
        }
    }
    return player
}

/** The video that plays, in its card; its button opens it over the whole screen, going on where it is. */
@Composable
fun VideoFrame(player: FilePlayer, name: String) {
    var full by remember { mutableStateOf(false) }
    // Scrolled away: it does not go on unseen.
    val mine = remember { player.path }
    DisposableEffect(player) { onDispose { if (player.path == mine) player.pause() } }
    if (!full) VideoStage(player, name, R.drawable.ic_ph_arrows_out_24, "Full screen", Modifier.fillMaxSize()) { full = true }
    else Dialog(onDismissRequest = { full = false }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        VideoStage(player, name, R.drawable.ic_ph_arrows_in_24, "Back to the chat", Modifier.fillMaxSize().navigationBarsPadding()) { full = false }
    }
}

@Composable
private fun VideoStage(player: FilePlayer, name: String, icon: Int, label: String, modifier: Modifier, onSize: () -> Unit) {
    var controls by remember { mutableStateOf(true) }
    var touched by remember { mutableLongStateOf(0L) }
    LaunchedEffect(player.playing, touched) {
        controls = true
        if (player.playing) { delay(2_500); controls = false }
    }
    Box(Modifier.background(Color.Black).then(modifier), contentAlignment = Alignment.Center) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val tall = maxWidth / maxHeight < player.ratio
            AndroidView(
                factory = { context -> TextureView(context).apply { surfaceTextureListener = Screen(player) } },
                update = { it.keepScreenOn = player.playing },
                modifier = Modifier.then(if (tall) Modifier.fillMaxWidth() else Modifier).aspectRatio(player.ratio, matchHeightConstraintsFirst = !tall),
            )
        }
        Box(
            Modifier.matchParentSize().semantics { contentDescription = name }
                .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = "Show the controls") { if (controls && player.playing) controls = false else touched++ },
        )
        if (player.waiting) CircularProgressIndicator(Modifier.size(34.dp), color = Color.White, strokeWidth = 3.dp)
        if (controls) {
            if (!player.waiting) IconButton(onClick = { player.toggle(); touched++ }, Modifier.size(56.dp).background(Color.Black.copy(alpha = 0.5f), androidx.compose.foundation.shape.CircleShape)) {
                Icon(painterResource(if (player.playing) R.drawable.ic_pause_24 else R.drawable.ic_play_24), contentDescription = if (player.playing) "Pause" else "Play", tint = Color.White, modifier = Modifier.size(28.dp))
            }
            Row(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f)))).padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val words = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
                Text(clock(player.at / 1000.0), style = words, color = Color.White)
                Slider(
                    value = if (player.length > 0) player.at.toFloat() / player.length else 0f, onValueChange = { player.seek((it * player.length).toLong()); touched++ },
                    modifier = Modifier.weight(1f).padding(horizontal = 10.dp).semantics { contentDescription = "Position" },
                    colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White, inactiveTrackColor = Color.White.copy(alpha = 0.35f)),
                )
                Text(clock(player.length / 1000.0), style = words, color = Color.White)
                IconButton(onClick = onSize) { Icon(painterResource(icon), contentDescription = label, tint = Color.White, modifier = Modifier.size(20.dp)) }
            }
        }
    }
}

private class Screen(private val player: FilePlayer) : TextureView.SurfaceTextureListener {
    private var surface: Surface? = null
    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) { surface = Surface(texture).also(player::shownOn) }
    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {}
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        surface?.let { player.hiddenFrom(it); it.release() }
        surface = null
        return true
    }
}
