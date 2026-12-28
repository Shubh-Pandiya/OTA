package com.example.otaapplication.cloud

import com.example.otaapplication.cloud.EditRecords.Pull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditConflictsTest {
    private val id = "11111111-1111-4111-8111-111111111111"

    private fun order(remarks: String) = JSONObject().put("id", id).put("order_no", "26270001").put("order_date", "10-11-2026")
        .put("buyer", "Ram Traders").put("supplier", "Shiv Mills").put("items", JSONArray().put(JSONArray().put("1").put("Shirting").put("100").put("120").put("M")))
        .put("remarks", remarks).put("delivery_ready", "").put("transport_to", "").put("cash_payment", "").put("less_disc", "").put("side", "")

    @Test
    fun pulledEditOverAnUnsentEditIsAConflict() {
        // Another device changed the row after the revision this device edited.
        assertEquals(Pull.CONFLICT, EditRecords.onPulled(RowState(pending = true, baseRev = 5), remoteRev = 7, setAside = false))
        // The same revision this device last saw: already known, nothing to overwrite.
        assertEquals(Pull.SKIP, EditRecords.onPulled(RowState(pending = true, baseRev = 7), remoteRev = 7, setAside = false))
        // Nothing waiting here: just take it.
        assertEquals(Pull.APPLY, EditRecords.onPulled(RowState(pending = false, baseRev = 5), remoteRev = 7, setAside = false))
        // Set aside rows wait for the user's choice.
        assertEquals(Pull.SKIP, EditRecords.onPulled(RowState(pending = false, baseRev = 5), remoteRev = 7, setAside = true))
    }

    @Test
    fun rowsWithoutRevisionKeepLastWriteWins() {
        // Not yet learned here (just updated), or a cloud row from before revisions.
        assertEquals(Pull.APPLY, EditRecords.onPulled(RowState(pending = true, baseRev = -1), remoteRev = 7, setAside = false))
        assertEquals(Pull.APPLY, EditRecords.onPulled(RowState(pending = true, baseRev = 5), remoteRev = -1, setAside = false))
        assertEquals(Pull.APPLY, EditRecords.onTombstone(RowState(pending = true, baseRev = -1), childEdited = false, setAside = false))
    }

    @Test
    fun deleteVersusEdit() {
        // Deleted elsewhere, edited here.
        assertEquals(Pull.CONFLICT, EditRecords.onTombstone(RowState(pending = true, baseRev = 5), childEdited = false, setAside = false))
        assertEquals(Pull.CONFLICT, EditRecords.onTombstone(RowState(pending = false, baseRev = 5), childEdited = true, setAside = false))
        assertEquals(Pull.APPLY, EditRecords.onTombstone(RowState(pending = false, baseRev = 5), childEdited = false, setAside = false))
        // Kept here over exactly that delete: being restored, not asked again.
        assertEquals(Pull.SKIP, EditRecords.onTombstone(RowState(pending = true, baseRev = 9), childEdited = false, setAside = false, tombRev = 9))
        // Added again here after a delete elsewhere (same deterministic id): uploaded as a new record.
        assertEquals(Pull.SKIP, EditRecords.onTombstone(RowState(pending = true, baseRev = 0), childEdited = false, setAside = false, tombRev = 9))
        // Deleted here, edited elsewhere.
        assertEquals(Pull.CONFLICT, EditRecords.onPulled(RowState(pending = false, baseRev = 5, deletedHere = true), remoteRev = 8, setAside = false))
        assertEquals(Pull.SKIP, EditRecords.onPulled(RowState(pending = false, baseRev = 5, deletedHere = true), remoteRev = 5, setAside = false))
    }

    @Test
    fun conflictShowsBothVersionsWithChangedFields() {
        val c = EditConflict(
            "orders", id,
            mine = listOf(RecordRow("orders", id, order("from B"), rev = 5, at = 100, edited = true)),
            theirs = listOf(RecordRow("orders", id, order("from A"), rev = 7, by = "u", at = 200)),
            theirsBy = "Varun", detectedAt = 300
        )
        val again = EditConflict.fromJson(c.toJson())
        assertEquals(c.id, again.id)
        assertEquals("Varun", again.theirsBy)
        val fields = ConflictView.rows(again).flatMap { it.fields }
        assertEquals(listOf("Remarks"), fields.filter { it.changed }.map { it.label })
        assertEquals("from B" to "from A", fields.single { it.changed }.let { it.mine to it.theirs })
        assertEquals("Keep theirs + copy mine to a new order", ConflictView.copyLabel(again))
        assertFalse(EditRecords.sameAsCloud(c.mine, c.theirs))
        assertTrue(EditRecords.sameAsCloud(c.mine, listOf(RecordRow("orders", id, order("from B"), rev = 7))))
    }

    @Test
    fun deletedVersionHasNoCopyChoice() {
        val c = EditConflict(
            "orders", id,
            mine = listOf(RecordRow("orders", id, null, rev = 5, at = 100, edited = true)),
            theirs = listOf(RecordRow("orders", id, order("from A"), rev = 7, at = 200)),
            theirsBy = "Varun", detectedAt = 300
        )
        assertTrue(c.mineDeleted)
        assertNull(ConflictView.copyLabel(c))
    }
}
