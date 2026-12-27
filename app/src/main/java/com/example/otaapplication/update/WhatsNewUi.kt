package com.example.otaapplication.update

import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.otaapplication.WhatsNew
import com.example.otaapplication.ui.icons.AutoAwesome
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.Box

/**
 * "What's new": the notes bundled in assets/whats_new.txt, shown once on the first launch after an
 * update (never after a fresh install). The last version shown stays on this phone only.
 */
class WhatsNewNotes(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("ota_whats_new", Context.MODE_PRIVATE)

    val all: List<WhatsNew.Release> by lazy {
        runCatching { app.assets.open(FILE).bufferedReader().use { WhatsNew.parse(it.readText()) } }.getOrDefault(emptyList())
    }

    /** The notes to show now for [current], or null; a fresh install just records the version. */
    fun onLaunch(current: String): List<WhatsNew.Release>? {
        val upgraded = runCatching {
            val info = if (Build.VERSION.SDK_INT >= 33) app.packageManager.getPackageInfo(app.packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0))
            else @Suppress("DEPRECATION") app.packageManager.getPackageInfo(app.packageName, 0)
            info.lastUpdateTime > info.firstInstallTime
        }.getOrDefault(false)
        return when (val d = WhatsNew.decide(all, prefs.getString(KEY_SEEN, null), current, upgraded)) {
            WhatsNew.Decision.Nothing -> null
            WhatsNew.Decision.Remember -> { markSeen(current); null }
            is WhatsNew.Decision.Show -> d.releases
        }
    }

    fun markSeen(version: String) = prefs.edit().putString(KEY_SEEN, version).apply()

    /** For "What's new" in settings: the latest notes up to [current]. */
    fun recent(current: String): List<WhatsNew.Release> = WhatsNew.since(all, null, current)

    companion object {
        const val FILE = "whats_new.txt"
        private const val KEY_SEEN = "last_seen_version"
    }
}

@Composable
fun WhatsNewDialog(releases: List<WhatsNew.Release>, onDone: () -> Unit) {
    if (releases.isEmpty()) return
    val single = releases.size == 1
    AlertDialog(
        onDismissRequest = onDone,
        icon = { Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text(if (single) "What's new in ${releases[0].version}" else "What's new") },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                releases.forEach { r ->
                    if (!single) Text("Version ${r.version}", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                    r.notes.forEach { note ->
                        Row {
                            Box(Modifier.padding(top = 8.dp).size(6.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
                            Spacer(Modifier.width(10.dp))
                            Text(note, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        },
        confirmButton = { Button(onClick = onDone) { Text("Got it") } }
    )
}
