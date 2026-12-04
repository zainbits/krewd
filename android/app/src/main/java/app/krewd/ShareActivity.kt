package app.krewd

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Where other apps' Share sheets send files and text. The other app's links work only while this screen is open,
 * so it copies every file into Krewd first (a small card shows if that takes a moment), then opens Krewd, whose
 * Share to sheet asks which chat they go to. Nothing else happens here.
 */
class ShareActivity : ComponentActivity() {
    private val viewModel: KrewdViewModel get() = (application as KrewdApplication).krewd
    private var receipt: KrewdViewModel.ShareReceipt? = null
    private var slow by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Recreated (the share was taken in already): just go on to Krewd.
        if (savedInstanceState != null) {
            openKrewd()
            return
        }
        val shared = Shared.from(intent, packageName)
        if (shared.uris.isEmpty() && shared.text.isNullOrBlank()) {
            Toast.makeText(this, "Krewd can't take anything from this share", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        if (shared.dropped > 0) {
            Toast.makeText(this, "Krewd takes up to $MAX_SHARE_FILES files at a time; ${shared.dropped} left out", Toast.LENGTH_LONG).show()
        }
        val taken = viewModel.receiveShare(shared.uris, shared.text)
        receipt = taken
        setContent {
            KrewdTheme {
                BackHandler { cancel() }
                if (slow) CopyingCard(count = shared.uris.size, onCancel = ::cancel)
            }
        }
        lifecycleScope.launch {
            // Most copies end at once; a card shows only for a big file.
            if (withTimeoutOrNull(SLOW_MS) { taken.copies.joinAll() } == null) {
                slow = true
                taken.copies.joinAll()
            }
            if (receipt == null) return@launch // cancelled meanwhile
            receipt = null
            openKrewd()
        }
    }

    private fun cancel() {
        receipt?.let(viewModel::cancelShare)
        receipt = null
        Toast.makeText(this, "Share cancelled", Toast.LENGTH_SHORT).show()
        finish()
    }

    /** Krewd's own window comes to the front (in its own task) with the Share to sheet. */
    private fun openKrewd() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }

    /** Content links another app shared; never Krewd's own files, nor raw file paths (which could name them). */
    private class Shared(val uris: List<Uri>, val text: String?, val dropped: Int) {
        companion object {
            fun from(intent: Intent, ownPackage: String): Shared {
                val found = LinkedHashSet<Uri>()
                when (intent.action) {
                    Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let(found::add)
                    Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let(found::addAll)
                }
                intent.clipData?.let { clip -> (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }.forEach(found::add) }
                val allowed = found.filter { uri ->
                    uri.scheme == "content" && uri.authority?.let { it == ownPackage || it.startsWith("$ownPackage.") } != true
                }
                val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                    ?: intent.getCharSequenceArrayListExtra(Intent.EXTRA_TEXT)?.joinToString("\n")
                val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim()
                // A shared link often brings the page's title as its subject.
                val full = when {
                    text.isNullOrBlank() -> null
                    subject.isNullOrBlank() || text.contains(subject) -> text.trim()
                    else -> "$subject\n${text.trim()}"
                }
                return Shared(allowed.take(MAX_SHARE_FILES), full, (allowed.size - MAX_SHARE_FILES).coerceAtLeast(0))
            }
        }
    }

    private companion object {
        const val SLOW_MS = 400L
    }
}

@androidx.compose.runtime.Composable
private fun CopyingCard(count: Int, onCancel: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 6.dp) {
            Column(
                Modifier.padding(start = 24.dp, end = 12.dp, top = 22.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    Text(
                        if (count == 1) "Adding to Krewd…" else "Adding $count files to Krewd…",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(end = 12.dp),
                    )
                }
                TextButton(onClick = onCancel, modifier = Modifier.align(Alignment.End)) { Text("Cancel") }
            }
        }
    }
}
