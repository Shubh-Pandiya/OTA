package com.example.otaapplication

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WhatsNewTest {
    private val notes = WhatsNew.parse(
        """
        # comment
        2.0.10
        - Ten a
        - Ten b
        2.0.9
        - Nine
        2.0.12
        - Twelve a
        - Twelve b
        - Twelve c
        """.trimIndent()
    )

    @Test
    fun everyReleaseHasNotesForItsVersion() {
        if (BuildConfig.IS_BRIDGE) return // the bridge keeps the old app's version line and shows no notes
        val bundled = WhatsNew.parse(File("src/main/assets/whats_new.txt").readText())
        assertTrue(
            "assets/whats_new.txt has no notes for ${BuildConfig.VERSION_NAME}: add a few plain-language lines for this release",
            WhatsNew.has(bundled, BuildConfig.VERSION_NAME)
        )
        assertTrue("Keep each release short", bundled.all { it.notes.size <= WhatsNew.MAX_NOTES })
    }

    @Test
    fun showsOnceAfterAnUpdateButNeverOnAFreshInstall() {
        assertEquals(WhatsNew.Decision.Remember, WhatsNew.decide(notes, null, "2.0.12", upgraded = false))
        val first = WhatsNew.decide(notes, null, "2.0.12", upgraded = true) as WhatsNew.Decision.Show
        assertEquals(listOf("2.0.12"), first.releases.map { it.version })
        assertEquals(WhatsNew.Decision.Nothing, WhatsNew.decide(notes, "2.0.12", "2.0.12", upgraded = true))
        // An update with no notes of its own just moves the marker on.
        assertEquals(WhatsNew.Decision.Remember, WhatsNew.decide(notes, "2.0.12", "2.0.13", upgraded = true))
    }

    @Test
    fun skippedVersionsAreCombinedNewestFirstAndKeptShort() {
        val shown = WhatsNew.decide(notes, "2.0.9", "2.0.12", upgraded = true) as WhatsNew.Decision.Show
        assertEquals(listOf("2.0.12", "2.0.10"), shown.releases.map { it.version })
        val capped = WhatsNew.since(notes, "2.0.8", "2.0.12", maxNotes = 4)
        assertEquals(listOf("2.0.12", "2.0.10"), capped.map { it.version })
        assertEquals(listOf("Twelve a", "Twelve b", "Twelve c", "Ten a"), capped.flatMap { it.notes })
    }
}
