package com.example.otaapplication.cloud

import com.example.otaapplication.data.RemoteScanProfile
import com.example.otaapplication.data.ScanProfile
import com.example.otaapplication.data.ScanProfileLocal
import com.example.otaapplication.data.StoredScanProfile
import com.example.otaapplication.data.vote
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ScanProfileSyncTest {
    private val supplier = "6f1c2b8e-0000-4000-8000-000000000001"

    /** The cloud table: rows only change at the revision they were read at. */
    private class Cloud : ScanProfileApi {
        val rows = mutableMapOf<String, RemoteScanProfile>()
        private var clock = Instant.parse("2026-07-01T10:00:00Z")
        private fun stamp() = clock.plusSeconds(1).also { clock = it }.toString()

        override suspend fun pull(after: String?, afterId: String?, limit: Int) = rows.values.sortedBy { it.updatedAt }
        override suspend fun get(supplierId: String) = rows[supplierId]
        override suspend fun insert(supplierId: String, json: String): RemoteScanProfile? {
            if (supplierId in rows) return null
            return RemoteScanProfile(supplierId, json, 1, stamp()).also { rows[supplierId] = it }
        }
        override suspend fun update(supplierId: String, rev: Long, json: String): RemoteScanProfile? {
            val row = rows[supplierId]?.takeIf { it.rev == rev } ?: return null
            return RemoteScanProfile(supplierId, json, row.rev + 1, stamp()).also { rows[supplierId] = it }
        }
    }

    private class Phone(cloud: Cloud) : ScanProfileLocal {
        val rows = mutableMapOf<String, StoredScanProfile>()
        private var cursor: String? = null
        val sync = ScanProfileSync(this, cloud, { cursor }, { cursor = it })

        fun learn(id: String, change: (ScanProfile) -> ScanProfile) {
            val old = rows[id]
            rows[id] = StoredScanProfile(id, change(old?.profile ?: ScanProfile(id)), old?.rev ?: 0, dirty = true)
        }

        fun profile(id: String) = rows.getValue(id).profile
        override fun get(supplierId: String) = rows[supplierId]
        override fun dirty() = rows.values.filter { it.dirty }
        override fun applyRemote(rows: List<RemoteScanProfile>): Int = rows.count { r ->
            val new = ScanProfileLocal.merged(this.rows[r.supplierId], r) ?: return@count false
            (this.rows.put(r.supplierId, new)?.profile != new.profile)
        }
        override fun markPushed(supplierId: String, sentJson: String, rev: Long) {
            val now = rows.getValue(supplierId)
            rows[supplierId] = now.copy(rev = rev, dirty = ScanProfile.fromJson(supplierId, sentJson) != now.profile)
        }
        override fun remove(supplierId: String) { rows.remove(supplierId) }
    }

    @Test
    fun learningOnTwoPhonesAtOnceIsMergedNotOverwritten() = runBlocking {
        val cloud = Cloud()
        val a = Phone(cloud)
        val b = Phone(cloud)
        a.learn(supplier) { it.copy(bills = 1, gstPercents = it.gstPercents.vote("5")) }
        a.sync.sync()
        b.sync.sync()
        assertEquals(5.0, b.profile(supplier).gstPercent)

        // Both learn from a different bill before either syncs.
        a.learn(supplier) { it.copy(bills = 2, unitVotes = it.unitVotes.vote("thn\tT")) }
        b.learn(supplier) { it.copy(bills = 2, particularVotes = it.particularVotes.vote("pv sutng\tPoly Viscose Suiting")) }
        a.sync.sync()
        b.sync.sync()
        a.sync.sync()

        for (phone in listOf(a, b)) with(phone.profile(supplier)) {
            assertEquals("T", unitAliases["thn"])
            assertEquals("Poly Viscose Suiting", particulars["pv sutng"])
            assertEquals(5.0, gstPercent)
        }
        assertEquals(a.profile(supplier), b.profile(supplier))
        assertEquals(3L, cloud.rows.getValue(supplier).rev)
        assertTrue(a.dirty().isEmpty() && b.dirty().isEmpty())
    }

    @Test
    fun resetClearsLearningOnEveryPhone() = runBlocking {
        val cloud = Cloud()
        val a = Phone(cloud)
        val b = Phone(cloud)
        a.learn(supplier) { it.copy(bills = 3, gstPercents = it.gstPercents.vote("12")) }
        a.sync.sync()
        b.sync.sync()

        a.learn(supplier) { it.reset() }
        // B learned once more before hearing of the reset: the reset still wins.
        b.learn(supplier) { it.copy(bills = 4, dateOrders = it.dateOrders.vote("MDY")) }
        a.sync.sync()
        b.sync.sync()
        assertTrue(a.profile(supplier).isEmpty)
        assertTrue(b.profile(supplier).isEmpty)
        assertEquals(1, b.profile(supplier).gen)
    }
}
