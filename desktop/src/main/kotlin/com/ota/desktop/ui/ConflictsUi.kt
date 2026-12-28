package com.ota.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.otaapplication.ui.ConflictList
import com.example.otaapplication.ui.conflictsLabel

/** Records changed here and elsewhere before syncing, both versions side by side. */
@Composable
fun ConflictsDialog(onDismiss: () -> Unit) {
    val app = LocalApp.current
    val status by app.engine.status.collectAsState()
    val revision by app.revision.collectAsState()
    // A few small rows, read when the dialog opens or the count changes.
    val conflicts = remember(status.conflicts, revision) { app.engine.conflicts() }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.background, modifier = Modifier.width(860.dp).heightIn(max = 760.dp)) {
            Column(Modifier.padding(22.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(conflictsLabel(conflicts.size), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("Close") }
                }
                Spacer(Modifier.height(8.dp))
                ConflictList(
                    conflicts = conflicts,
                    here = "this laptop",
                    resolve = { c, choice -> app.resolveConflict(c.id, choice) },
                    rowLabel = { table, _, values ->
                        when (table) {
                            "advice_lines", "order_bills" -> values?.optString("bill_id")?.ifBlank { null }?.let { app.engine.records.billLabel(it) }
                            else -> null
                        }
                    },
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                )
            }
        }
    }
}

/** "Conflicts (N)" banner for Home and Sync; [onOpen] shows [ConflictsDialog]. */
@Composable
fun ConflictsBanner(count: Int, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    if (count == 0) return
    Banner(
        "${conflictsLabel(count)}: changed on this laptop and on another device before syncing. Nothing was overwritten; choose which version to keep.",
        Brand.Amber, modifier
    ) {
        Button(onClick = onOpen) { Text("Review") }
    }
}
