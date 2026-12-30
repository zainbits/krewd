/**
 * Plays a handed-back video or sound where it stands in the chat (HandedPreviews.kt), with Media3's ExoPlayer: from its copy
 * on the phone, else from Krewd, some way ahead (data/FileSource.kt). A quick look, on purpose: anything more is for another
 * app (Open in another app). One at a time per chat: a new one ends the one before.
 */
package app.krewd.ui

import android.content.Context
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.systemBarsPadding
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
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import app.krewd.R
import app.krewd.data.ApiException
import app.krewd.data.Attachment
import app.krewd.data.FileAbout
import app.krewd.data.clock
import kotlinx.coroutines.delay

@OptIn(UnstableApi::class)
@Stable
class FilePlayer(private val context: Context, private val source: (Attachment, FileAbout?) -> MediaSource, private val onFailed: (String) -> Unit) {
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

    private var player: ExoPlayer? = null
    private var surface: Surface? = null

    fun start(file: Attachment, about: FileAbout?) {
        stop()
        path = file.path
        waiting = true
        val made = ExoPlayer.Builder(context, DefaultRenderersFactory(context).setEnableDecoderFallback(true))
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(AHEAD_MS, AHEAD_MS, 1_500, 4_000).setTargetBufferBytes(AHEAD_BYTES).setPrioritizeTimeOverSizeThresholds(false).build())
            // It pauses for a call or another app's sound, and when headphones are pulled out.
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        player = made
        made.addListener(object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                if (made !== player) return
                playing = made.playWhenReady
                waiting = made.playbackState == Player.STATE_BUFFERING
                length = made.duration.coerceAtLeast(0)
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (made !== player || state != Player.STATE_ENDED) return
                made.pause()
                made.seekTo(0)
                at = 0
            }
            override fun onVideoSizeChanged(size: VideoSize) {
                if (made === player && size.width > 0 && size.height > 0) ratio = size.width * size.pixelWidthHeightRatio / size.height
            }
            override fun onPlayerError(e: PlaybackException) { if (made === player) fail(file.name, e) }
        })
        surface?.let(made::setVideoSurface)
        made.setMediaSource(source(file, about))
        made.playWhenReady = true
        playing = true
        made.prepare()
    }

    private fun fail(name: String, e: PlaybackException) {
        android.util.Log.w("Krewd", "cannot play $name: ${e.errorCodeName}", e)
        val refused = generateSequence<Throwable>(e) { it.cause }.firstNotNullOfOrNull { it as? ApiException }?.takeIf { it.refusal }
        stop()
        onFailed(
            refused?.message ?: if (e.errorCode in 2000..2999) "The connection broke off while $name played. Tap it to try again, or download it."
            else "Cannot play $name here. Open it in another app.",
        )
    }

    fun pause() { player?.pause() }

    fun toggle() { player?.let { if (it.playWhenReady) it.pause() else it.play() } }

    fun seek(ms: Long) {
        val p = player ?: return
        if (length <= 0) return
        at = ms.coerceIn(0, length)
        p.seekTo(at)
    }

    /** Reads where it is; called a few times a second while it plays. */
    fun tick() { player?.let { if (it.playbackState != Player.STATE_IDLE) at = it.currentPosition } }

    fun stop() {
        val old = player
        player = null
        path = null
        playing = false
        waiting = false
        at = 0
        length = 0
        ratio = 16f / 9f
        old?.release()
    }

    internal fun shownOn(to: Surface) {
        surface = to
        val p = player ?: return
        p.setVideoSurface(to)
        // A paused video draws its picture again on the new screen.
        if (!p.playWhenReady) p.seekTo(p.currentPosition)
    }

    internal fun hiddenFrom(gone: Surface) {
        if (surface !== gone) return
        surface = null
        player?.clearVideoSurface(gone)
    }

    private companion object {
        /** How far it loads ahead: this long, but no more than these bytes, which a full-quality video fills in about 10 s. */
        const val AHEAD_MS = 50_000
        const val AHEAD_BYTES = 32 shl 20
    }
}

/** The chat's player: it stops with the chat, and pauses when the app leaves the screen. */
@Composable
fun rememberFilePlayer(key: Any?, source: (Attachment, FileAbout?) -> MediaSource, onFailed: (String) -> Unit): FilePlayer {
    val context = androidx.compose.ui.platform.LocalContext.current
    val player = remember(key) { FilePlayer(context.applicationContext, source, onFailed) }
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
fun VideoFrame(player: FilePlayer, name: String, onOpenWith: () -> Unit) {
    var full by remember { mutableStateOf(false) }
    // Scrolled away: it does not go on unseen.
    val mine = remember { player.path }
    DisposableEffect(player) { onDispose { if (player.path == mine) player.pause() } }
    if (!full) VideoStage(player, name, R.drawable.ic_ph_arrows_out_24, "Full screen", Modifier.fillMaxSize(), onOpenWith) { full = true }
    else Dialog(onDismissRequest = { full = false }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        VideoStage(player, name, R.drawable.ic_ph_arrows_in_24, "Back to the chat", Modifier.fillMaxSize().systemBarsPadding(), onOpenWith) { full = false }
    }
}

@Composable
private fun VideoStage(player: FilePlayer, name: String, icon: Int, label: String, modifier: Modifier, onOpenWith: () -> Unit, onSize: () -> Unit) {
    var controls by remember { mutableStateOf(true) }
    // Where the finger is on the line: the video goes there once it lets go, not at every step on the way.
    var sliding by remember { mutableStateOf<Float?>(null) }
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
            IconButton(onClick = { player.pause(); onOpenWith() }, Modifier.align(Alignment.TopEnd).padding(4.dp).background(Color.Black.copy(alpha = 0.5f), androidx.compose.foundation.shape.CircleShape)) {
                Icon(painterResource(R.drawable.ic_ph_open_with_24), contentDescription = "Open in another app", tint = Color.White, modifier = Modifier.size(20.dp))
            }
            Row(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f)))).padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val words = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
                Text(clock((sliding?.let { it * player.length } ?: player.at.toFloat()) / 1000.0), style = words, color = Color.White)
                Slider(
                    value = sliding ?: if (player.length > 0) (player.at.toFloat() / player.length).coerceIn(0f, 1f) else 0f, onValueChange = { sliding = it; touched++ },
                    onValueChangeFinished = { sliding?.let { player.seek((it * player.length).toLong()) }; sliding = null },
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
