package com.example.otaapplication

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.example.otaapplication.data.DuplicateCheck

/**
 * Warns that [what] looks like one already saved, listing [matches]. Only a warning: Save anyway
 * saves it as entered, Open existing shows the (tapped or first) saved one instead, Cancel goes back.
 */
@Composable
fun DuplicateWarningDialog(
    what: String,
    matches: List<DuplicateCheck.Match>,
    onOpen: (DuplicateCheck.Match) -> Unit,
    onSaveAnyway: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary) },
        title = { Text("Already entered?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (matches.size == 1) "This $what looks like one saved before. Check it isn't entered twice."
                    else "This $what looks like ${matches.size} saved before. Check it isn't entered twice."
                )
                matches.forEach { m ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .clickable { onOpen(m) }
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(m.title, style = MaterialTheme.typography.titleSmall)
                        if (m.detail.isNotBlank()) Text(m.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(m.reason, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onSaveAnyway) { Text("Save anyway") } },
        // Both buttons go straight into the dialog's button row.
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
            TextButton(onClick = { onOpen(matches.first()) }) { Text("Open existing") }
        }
    )
}
