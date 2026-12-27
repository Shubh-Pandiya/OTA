package com.ota.desktop

import com.example.otaapplication.BuildConfig
import com.example.otaapplication.WhatsNew
import com.ota.desktop.update.WhatsNewNotes
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WhatsNewTest {
    @Test
    fun everyReleaseHasNotesForItsVersion() {
        val bundled = WhatsNewNotes.bundled()
        assertTrue(WhatsNew.has(bundled, BuildConfig.VERSION_NAME),
            "src/main/resources/whats_new.txt has no notes for ${BuildConfig.VERSION_NAME}: add a few plain-language lines for this release")
        assertTrue(bundled.all { it.notes.size <= WhatsNew.MAX_NOTES }, "Keep each release short")
    }

    @Test
    fun showsOnceAfterAnUpdateAndNeverOnAFreshInstall() {
        val home = Files.createTempDirectory("ota-whatsnew").toFile()
        try {
            WhatsNewNotes.at(home, BuildConfig.VERSION_NAME).apply { onLaunch(freshInstall = true); assertNull(showing.value) }
            WhatsNewNotes.at(home, BuildConfig.VERSION_NAME).apply { onLaunch(freshInstall = false); assertNull(showing.value) }

            val updated = Files.createTempDirectory("ota-whatsnew").toFile()
            val first = WhatsNewNotes.at(updated, BuildConfig.VERSION_NAME)
            first.onLaunch(freshInstall = false)
            assertEquals(BuildConfig.VERSION_NAME, first.showing.value?.single()?.version)
            first.done()
            assertNull(first.showing.value)
            WhatsNewNotes.at(updated, BuildConfig.VERSION_NAME).apply { onLaunch(freshInstall = false); assertNull(showing.value) }
            updated.deleteRecursively()
        } finally {
            home.deleteRecursively()
        }
    }
}
