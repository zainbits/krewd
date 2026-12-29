package app.krewd.ui

import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.krewd.KrewdViewModel
import app.krewd.data.PhoneStorage

@Composable
fun PhoneStorageSettings(id: String, viewModel: KrewdViewModel) {
    val context = LocalContext.current
    var enabled by remember(id) { mutableStateOf(PhoneStorage.enabled(context, id)) }
    fun change(on: Boolean) {
        PhoneStorage.enable(context, id, on)
        enabled = on
        viewModel.storageRegistration()
    }
    LifecycleResumeEffect(id) {
        if (enabled && !Environment.isExternalStorageManager()) change(false)
        onPauseOrDispose {}
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Environment.isExternalStorageManager()) change(true)
    }
    SectionCard {
        Text("Phone storage", style = MaterialTheme.typography.titleMedium)
        Text("Allow agents on your paired server to list folders, save files and move items in shared storage while Krewd is connected. Existing files are never overwritten. Turn this off here or revoke All files access in Android Settings.",
            style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(enabled = id.isNotEmpty(), onClick = {
            if (enabled) change(false)
            else if (Environment.isExternalStorageManager()) change(true)
            else try {
                permission.launch(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")))
            } catch (_: android.content.ActivityNotFoundException) {
                permission.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        }) { Text(if (enabled) "Turn off file management" else "Allow all files access") }
    }
}
