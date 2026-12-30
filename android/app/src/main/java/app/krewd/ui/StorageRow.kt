package app.krewd.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.krewd.R
import app.krewd.data.StorageItem

@Composable
internal fun StorageRow(item: StorageItem) {
    var expanded by rememberSaveable(item.key) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val failed = item.steps.any { it.state == "failed" }
    val accent = if (failed) colors.error else colors.primary
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp)
                .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
                .clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(painterResource(R.drawable.ic_ph_folder_24), null, Modifier.size(18.dp), tint = accent)
            Text("Phone · " + item.summary, Modifier.weight(1f, fill = false),
                color = if (failed) accent else colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            Icon(painterResource(R.drawable.ic_ph_caret_down_24), null,
                Modifier.size(15.dp).rotate(if (expanded) 180f else 0f), tint = colors.onSurfaceVariant)
        }
        AnimatedVisibility(expanded) {
            Column(Modifier.padding(start = 26.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item.steps.forEach { step ->
                    Column {
                        Text(step.path, style = MaterialTheme.typography.bodyMedium)
                        Text(step.label, style = MaterialTheme.typography.labelMedium,
                            color = if (step.state == "failed") colors.error else colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
