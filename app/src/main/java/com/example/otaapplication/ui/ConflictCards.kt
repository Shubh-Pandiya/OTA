package com.example.otaapplication.ui

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.otaapplication.cloud.ConflictView
import com.example.otaapplication.cloud.EditConflict
import com.example.otaapplication.cloud.EditGuard
import com.example.otaapplication.cloud.FieldDiff
import com.example.otaapplication.cloud.RowDiff
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Changed fields are marked in this soft yellow (light theme only). */
private val CHANGED = Color(0xFFFFF1B8)
private val CHANGED_TEXT = Color(0xFF5C4300)

/**
 * The conflicts waiting for a choice, each with both versions side by side (phone and desktop).
 * [here] names this device ("this phone"); [resolve] applies a choice and returns a message.
 */
@Composable
fun ConflictList(
    conflicts: List<EditConflict>,
    here: String,
    resolve: suspend (EditConflict, EditGuard.Choice) -> String,
    modifier: Modifier = Modifier,
    rowLabel: (table: String, id: String, values: JSONObject?) -> String? = { _, _, _ -> null }
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (conflicts.isEmpty()) {
            Text(
                "No conflicts. Records changed on two devices before they synced show up here, so nothing is overwritten without asking.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Text(
                "These records were changed here and on another device before syncing. Nothing was overwritten. " +
                    "Pick the version to keep; everything else keeps syncing meanwhile.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        conflicts.forEach { c -> ConflictCard(c, here, resolve, rowLabel) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConflictCard(
    c: EditConflict,
    here: String,
    resolve: suspend (EditConflict, EditGuard.Choice) -> String,
    rowLabel: (table: String, id: String, values: JSONObject?) -> String? = { _, _, _ -> null }
) {
    val scope = rememberCoroutineScope()
    var busy by remember(c) { mutableStateOf(false) }
    var message by remember(c) { mutableStateOf<String?>(null) }
    var confirm by remember(c) { mutableStateOf<EditGuard.Choice?>(null) }
    fun run(choice: EditGuard.Choice) {
        busy = true
        scope.launch {
            message = try {
                resolve(c, choice)
            } catch (e: Exception) {
                "Couldn't apply this choice: ${e.message ?: "no connection"}. Nothing changed; try again when online."
            }
            busy = false
        }
    }
    fun choose(choice: EditGuard.Choice) = if (ConflictView.deletes(c, choice)) confirm = choice else run(choice)

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        shadowElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(ConflictView.title(c), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(ConflictView.summary(c), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Side("Mine", "You, on $here", c.mineAt, Modifier.weight(1f))
                Side("Theirs", c.theirsBy, c.theirsAt, Modifier.weight(1f))
            }
            HorizontalDivider()
            ConflictView.rows(c, rowLabel).forEach { RowView(it) }
            message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = { choose(EditGuard.Choice.KEEP_MINE) }, enabled = !busy) { Text(ConflictView.keepMineLabel(c)) }
                OutlinedButton(onClick = { choose(EditGuard.Choice.KEEP_THEIRS) }, enabled = !busy) { Text(ConflictView.keepTheirsLabel(c)) }
                ConflictView.copyLabel(c)?.let { label ->
                    OutlinedButton(onClick = { choose(EditGuard.Choice.COPY_MINE) }, enabled = !busy) { Text(label) }
                }
                if (busy) CircularProgressIndicator(Modifier.size(24.dp).align(Alignment.CenterVertically), strokeWidth = 2.dp)
            }
        }
    }
    confirm?.let { choice ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Delete ${ConflictView.title(c)}?") },
            text = { Text("It is deleted for good on every device, with its lines and bill links. The other version is lost.") },
            confirmButton = {
                Button(
                    onClick = { confirm = null; run(choice) },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun Side(label: String, who: String, at: Long, modifier: Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        Text(who, style = MaterialTheme.typography.bodySmall)
        if (at > 0) Text(time(at), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun RowView(row: RowDiff) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(row.title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        if (row.mineNote != null || row.theirsNote != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Cell(row.mineNote ?: "Kept", row.mineNote != row.theirsNote, Modifier.weight(1f), italic = row.mineNote != null)
                Cell(row.theirsNote ?: "Kept", row.mineNote != row.theirsNote, Modifier.weight(1f), italic = row.theirsNote != null)
            }
        }
        row.fields.filter { it.mine.isNotBlank() || it.theirs.isNotBlank() }.forEach { FieldView(it, row) }
        Spacer(Modifier.height(2.dp))
    }
}

@Composable
private fun FieldView(f: FieldDiff, row: RowDiff) {
    Column {
        Text(f.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Cell(if (row.mineNote != null) "" else f.mine, f.changed, Modifier.weight(1f))
            Cell(if (row.theirsNote != null) "" else f.theirs, f.changed, Modifier.weight(1f))
        }
    }
}

@Composable
private fun Cell(text: String, changed: Boolean, modifier: Modifier, italic: Boolean = false) {
    Text(
        text.ifBlank { "—" },
        style = MaterialTheme.typography.bodyMedium.let { s ->
            if (italic) s.copy(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic) else s
        },
        fontWeight = if (changed) FontWeight.SemiBold else FontWeight.Normal,
        color = if (changed) CHANGED_TEXT else MaterialTheme.colorScheme.onSurface,
        modifier = modifier
            .background(if (changed) CHANGED else Color.Transparent, RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 3.dp)
    )
}

private val timeFormat = DateTimeFormatter.ofPattern("d MMM, h:mm a", Locale.ENGLISH)

private fun time(at: Long): String = timeFormat.format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))

/** "Conflicts (2)" label for Home and the sync status. */
fun conflictsLabel(count: Int) = "Conflicts ($count)"
