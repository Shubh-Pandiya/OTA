package com.ota.desktop.update

import com.example.otaapplication.WhatsNew
import com.ota.desktop.backup.LocalSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * "What's new": the notes bundled as the whats_new.txt resource, shown once on the first start
 * after an update (never after a fresh install). The last version shown stays on this laptop
 * (`app.properties` in the data folder), outside the database and backups.
 */
class WhatsNewNotes(private val settings: LocalSettings, private val current: String) {
    private val _showing = MutableStateFlow<List<WhatsNew.Release>?>(null)
    /** The notes on screen now, or null. */
    val showing: StateFlow<List<WhatsNew.Release>?> = _showing.asStateFlow()

    val all: List<WhatsNew.Release> by lazy { bundled() }

    /** Once per start; [freshInstall]: there was no local data before this start. */
    fun onLaunch(freshInstall: Boolean) {
        when (val d = WhatsNew.decide(all, settings[KEY_SEEN], current, upgraded = !freshInstall)) {
            WhatsNew.Decision.Nothing -> Unit
            WhatsNew.Decision.Remember -> settings[KEY_SEEN] = current
            is WhatsNew.Decision.Show -> _showing.value = d.releases
        }
    }

    /** "What's new" in Sync & Cloud: the latest notes up to this version. */
    fun open() { _showing.value = WhatsNew.since(all, null, current).ifEmpty { null } }

    fun done() {
        settings[KEY_SEEN] = current
        _showing.value = null
    }

    companion object {
        const val RESOURCE = "/whats_new.txt"
        private const val KEY_SEEN = "whats_new_seen"

        fun at(home: File, current: String) = WhatsNewNotes(LocalSettings(File(home, "app.properties")), current)

        fun bundled(): List<WhatsNew.Release> = runCatching {
            WhatsNewNotes::class.java.getResourceAsStream(RESOURCE)!!.bufferedReader().use { WhatsNew.parse(it.readText()) }
        }.getOrDefault(emptyList())
    }
}
