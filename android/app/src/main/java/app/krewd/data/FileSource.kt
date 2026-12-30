package app.krewd.data

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection

/**
 * What the player (ui/Playing.kt) reads a video or a sound from: the copy saved on this phone, else Krewd, over the app's
 * own connection ([open]: a file's path, first byte and last byte, or null for its end). What was read stays in the app's
 * cache, up to [KEPT] bytes, so that playing it again or going back does not fetch it again.
 */
@OptIn(UnstableApi::class)
class FileSources(private val context: Context, private val open: (path: String, from: Long, to: Long?) -> HttpURLConnection) {
    private val cache by lazy { SimpleCache(File(context.cacheDir, "played"), LeastRecentlyUsedCacheEvictor(KEPT), StandaloneDatabaseProvider(context)) }

    fun saved(copy: Uri): MediaSource = ProgressiveMediaSource.Factory(DefaultDataSource.Factory(context)).createMediaSource(MediaItem.fromUri(copy))

    /** [version] tells a changed file from the one before; without it nothing is kept. */
    fun remote(path: String, version: String?): MediaSource {
        val krewd = DataSource.Factory { FileSource(open) }
        val from = if (version.isNullOrEmpty()) krewd else
            CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(krewd).setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val item = MediaItem.Builder().setUri(Uri.Builder().scheme("krewd").path(path).build()).setCustomCacheKey("$path|$version").build()
        return ProgressiveMediaSource.Factory(from).setLoadErrorHandlingPolicy(PATIENT).createMediaSource(item)
    }

    private companion object {
        const val KEPT = 300L shl 20

        /** A connection that breaks is tried again for about 20 s; a file Krewd refuses is not. */
        val PATIENT = object : DefaultLoadErrorHandlingPolicy(8) {
            override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
                if (generateSequence<Throwable>(info.exception) { it.cause }.any { it is ApiException && it.refusal }) C.TIME_UNSET
                else super.getRetryDelayMsFor(info)
        }
    }
}

/** One read of a file on the server, from where the player wants it until it has enough. */
@OptIn(UnstableApi::class)
private class FileSource(private val connect: (path: String, from: Long, to: Long?) -> HttpURLConnection) : BaseDataSource(true) {
    private var uri: Uri? = null
    private var conn: HttpURLConnection? = null
    private var input: InputStream? = null
    private var left = C.LENGTH_UNSET.toLong()
    private var started = false

    override fun open(spec: DataSpec): Long {
        uri = spec.uri
        transferInitializing(spec)
        val made = try {
            connect(checkNotNull(spec.uri.path), spec.position, if (spec.length == C.LENGTH_UNSET.toLong()) null else spec.position + spec.length - 1)
        } catch (e: ApiException) {
            // 416: the file ends before that place.
            throw if (e.code == 416) DataSourceException(e, PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE) else e
        }
        conn = made
        input = made.inputStream
        left = if (spec.length != C.LENGTH_UNSET.toLong()) spec.length else made.contentLengthLong.takeIf { it >= 0 } ?: C.LENGTH_UNSET.toLong()
        started = true
        transferStarted(spec)
        return left
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left == 0L) return C.RESULT_END_OF_INPUT
        val n = checkNotNull(input).read(buffer, offset, if (left > 0) minOf(left, length.toLong()).toInt() else length)
        if (n < 0) {
            if (left > 0) throw java.io.EOFException("The connection ended early")
            return C.RESULT_END_OF_INPUT
        }
        if (left > 0) left -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        // Read to its end, the connection is kept for the next request; with more to come it can only be dropped.
        val all = left == 0L
        runCatching { if (all) input?.close() else conn?.disconnect() }
        input = null
        conn = null
        uri = null
        if (started) { started = false; transferEnded() }
    }
}
