package com.example.otaapplication

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.otaapplication.cloud.CloudSync
import com.example.otaapplication.cloud.EditConflict
import com.example.otaapplication.cloud.EditGuard
import com.example.otaapplication.ui.ConflictList
import com.example.otaapplication.ui.conflictsLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Full-screen list of edit conflicts, opened from Home and from the sync status. */
@Composable
fun ConflictsDialog(cloud: CloudSync, onDismiss: () -> Unit) {
    val status by cloud.status.collectAsState()
    val changes by cloud.orderChanges.collectAsState()
    val conflicts by produceState(emptyList<EditConflict>(), status.conflicts, changes) {
        value = withContext(Dispatchers.IO) { cloud.conflicts() }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        ConflictsPage(
            conflicts = conflicts,
            resolve = { c, choice -> cloud.resolveConflict(c.id, choice) },
            rowLabel = { table, _, values ->
                when (table) {
                    "advice_lines", "order_bills" -> values?.optString("bill_id")?.ifBlank { null }?.let { cloud.billLabel(it) }
                    else -> null
                }
            },
            onBack = onDismiss
        )
    }
}

/** The conflicts list with its top bar (no data loading). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConflictsPage(
    conflicts: List<EditConflict>,
    resolve: suspend (EditConflict, EditGuard.Choice) -> String,
    rowLabel: (table: String, id: String, values: JSONObject?) -> String?,
    onBack: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(conflictsLabel(conflicts.size)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }
            )
        }
    ) { padding ->
        ConflictList(
            conflicts = conflicts,
            here = "this phone",
            resolve = resolve,
            rowLabel = rowLabel,
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp)
        )
    }
}

/** Home card shown while records wait for a choice between two versions. */
@Composable
fun ConflictsBanner(count: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Color(0xFFFFF1B8),
        modifier = modifier.fillMaxWidth().clickable(onClick = onClick)
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Warning, null, tint = Color(0xFF5C4300), modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(conflictsLabel(count), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Color(0xFF5C4300))
                Text(
                    "Changed here and on another device before syncing. Tap to choose which version to keep.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF5C4300)
                )
            }
        }
    }
}
