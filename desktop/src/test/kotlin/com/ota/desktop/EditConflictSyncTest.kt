package com.ota.desktop

import com.example.otaapplication.OrderFormData
import com.example.otaapplication.OrderItem
import com.example.otaapplication.OrderNumber
import com.example.otaapplication.cloud.ConflictView
import com.example.otaapplication.cloud.EditGuard.Choice
import com.example.otaapplication.cloud.PostgrestClient
import com.example.otaapplication.cloud.SessionStore
import com.example.otaapplication.cloud.SupabaseAuth
import com.example.otaapplication.cloud.SupabaseConfig
import com.example.otaapplication.data.SyncIds
import com.ota.desktop.data.CatalogStore
import com.ota.desktop.data.Numbers
import com.ota.desktop.data.OrderStore
import com.ota.desktop.data.PaymentStore
import com.ota.desktop.db.Db
import com.ota.desktop.db.Kv
import com.ota.desktop.sync.SyncEngine
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import java.time.LocalDate
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Two laptops edit the same record before syncing: nothing is overwritten until someone chooses. */
class EditConflictSyncTest {
    private class Device(val db: Db, cloud: FakeCloud, day: LocalDate) {
        val kv = Kv(db)
        val config = SupabaseConfig(cloud.url, "publishable")
        val auth = SupabaseAuth(config, SessionStore(kv))
        val orders = OrderStore(db)
        val payments = PaymentStore(db)
        val engine = SyncEngine(db, kv, auth, PostgrestClient(config, auth), CatalogStore(db), orders, payments, Numbers(db, kv) { day })
    }

    private lateinit var cloud: FakeCloud
    private lateinit var a: Device
    private lateinit var b: Device
    private val day = LocalDate.of(2026, 11, 10)

    @BeforeTest
    fun setUp() = runBlocking {
        cloud = FakeCloud()
        a = Device(TestDb.fresh(), cloud, day)
        b = Device(TestDb.other(), cloud, day)
        a.auth.signIn("shubham@ota.com", "x")
        b.auth.signIn("shubham@ota.com", "x")
        Unit
    }

    @AfterTest
    fun tearDown() { SyncIds.testMode = false; cloud.close() }

    private fun order(remarks: String = "") = OrderFormData(
        date = "10-11-2026", buyer = "Ram Traders", supplier = "Shiv Mills", remarks = remarks,
        items = listOf(OrderItem("1", "Shirting", "100", "120", "M"))
    )

    /** An order made on A that both laptops have synced. */
    private suspend fun shared(): String {
        val id = a.orders.create(order(), a.engine.allocateOrderNo(day)!!).id
        assertNull(a.engine.sync().error)
        assertNull(b.engine.sync().error)
        assertEquals("", b.orders.get(id)!!.data.remarks)
        return id
    }

    private fun cloudRemarks(id: String) = cloud.table("orders")[id]?.getString("remarks")

    @Test
    fun concurrentEditsAreSetAsideUntilKeepMine() = runBlocking {
        val id = shared()
        a.orders.update(id, a.orders.get(id)!!.data.copy(remarks = "from A"))
        b.orders.update(id, b.orders.get(id)!!.data.copy(remarks = "from B"))
        assertNull(a.engine.sync().error)
        assertEquals("from A", cloudRemarks(id))

        val status = b.engine.sync()
        assertNull(status.error)
        assertEquals(1, status.conflicts)
        assertEquals("from A", cloudRemarks(id), "B's edit never silently overwrites A's")
        assertEquals("from B", b.orders.get(id)!!.data.remarks, "B's version stays on B")
        val conflict = b.engine.conflicts().single()
        assertEquals(id, conflict.id)
        val changed = ConflictView.rows(conflict).flatMap { r -> r.fields.filter { it.changed }.map { it.label } }
        assertEquals(listOf("Remarks"), changed, "only the changed field is marked")

        // Other records keep syncing while the conflict waits.
        val other = b.orders.create(order("other"), b.engine.allocateOrderNo(day)!!).id
        assertNull(b.engine.sync().error)
        assertEquals("other", cloudRemarks(other))
        assertEquals("from A", cloudRemarks(id))

        b.engine.resolveConflict(id, Choice.KEEP_MINE)
        val after = b.engine.sync()
        assertEquals(0, after.conflicts)
        assertEquals("from B", cloudRemarks(id))
        assertEquals(0, a.engine.sync().conflicts)
        assertEquals("from B", a.orders.get(id)!!.data.remarks)
    }

    @Test
    fun keepTheirsAndCopyMine() = runBlocking {
        val id = shared()
        a.orders.update(id, a.orders.get(id)!!.data.copy(remarks = "from A"))
        b.orders.update(id, b.orders.get(id)!!.data.copy(remarks = "from B"))
        a.engine.sync()
        assertEquals(1, b.engine.sync().conflicts)

        b.engine.resolveConflict(id, Choice.COPY_MINE)
        val status = b.engine.sync()
        assertEquals(0, status.conflicts)
        assertEquals(0, status.pending)
        assertEquals("from A", b.orders.get(id)!!.data.remarks)
        val copies = cloud.table("orders").values.filter { it.getString("remarks") == "from B" }
        assertEquals(1, copies.size, "B's changes live on as a new order")
        assertTrue(copies.single().getString("id") != id)
        assertTrue(!OrderNumber.isPending(copies.single().getString("order_no")))
    }

    @Test
    fun copyMineKeepsTheAdvicesLocalImages() = runBlocking {
        val bill = a.orders.saveBill(null, "INV-9", com.example.otaapplication.data.BillDetails(billDate = day, amount = 1000.0, buyer = "Ram Traders", supplier = "Shiv Mills"), emptyList())
        fun draft(remarks: String, id: String? = null, images: List<String> = emptyList()) = com.example.otaapplication.data.AdviceDraft(
            id = id, payDate = day, buyer = "Ram Traders", supplier = "Shiv Mills", mode = com.example.otaapplication.data.PaymentMode.CHEQUE,
            reference = "", balanceAmount = null, balanceSide = null, remarks = remarks, images = images,
            lines = listOf(bill.id to com.example.otaapplication.data.LineAmounts(paid = 1000.0))
        )
        val id = a.payments.save(draft("")).id
        assertNull(a.engine.sync().error)
        assertNull(b.engine.sync().error)
        a.payments.save(draft("from A", id))
        val photo = java.io.File.createTempFile("cheque", ".png").apply {
            deleteOnExit(); javax.imageio.ImageIO.write(java.awt.image.BufferedImage(30, 20, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", this)
        }
        val image = com.ota.desktop.data.AdviceImages.import(id, photo)
        b.payments.save(draft("from B", id, listOf(image)))
        a.engine.sync()
        assertEquals(1, b.engine.sync().conflicts)

        b.engine.resolveConflict(id, Choice.COPY_MINE)
        assertNull(b.engine.sync().error)
        val copy = b.payments.search().single { it.id != id }.let { b.payments.advice(it.id)!! }
        assertEquals("from B", copy.remarks)
        assertEquals(1, copy.images.size)
        assertTrue(com.ota.desktop.data.AdviceImages.file(copy.id, copy.images.single()).isFile, "the copy keeps this laptop's cheque image")
        assertTrue(cloud.table("payment_advices").values.none { it.has("images") }, "images never sync")
    }

    @Test
    fun keepTheirsDropsMyEdit() = runBlocking {
        val id = shared()
        a.orders.update(id, a.orders.get(id)!!.data.copy(remarks = "from A"))
        b.orders.update(id, b.orders.get(id)!!.data.copy(remarks = "from B"))
        a.engine.sync()
        assertEquals(1, b.engine.sync().conflicts)
        b.engine.resolveConflict(id, Choice.KEEP_THEIRS)
        val status = b.engine.sync()
        assertEquals(0, status.conflicts)
        assertEquals(0, status.pending)
        assertEquals("from A", b.orders.get(id)!!.data.remarks)
        assertEquals("from A", cloudRemarks(id))
    }

    @Test
    fun deletedOnOneEditedOnTheOther() = runBlocking {
        val id = shared()
        a.orders.delete(id)
        b.orders.update(id, b.orders.get(id)!!.data.copy(remarks = "from B"))
        assertNull(a.engine.sync().error)
        assertNull(cloud.table("orders")[id])

        assertEquals(1, b.engine.sync().conflicts)
        assertEquals("from B", b.orders.get(id)!!.data.remarks, "the delete waits for a choice")
        assertTrue(b.engine.conflicts().single().theirsDeleted)

        b.engine.resolveConflict(id, Choice.KEEP_MINE)
        assertEquals(0, b.engine.sync().conflicts)
        assertEquals("from B", cloudRemarks(id), "kept: the order is created again")
        a.engine.sync()
        assertEquals("from B", a.orders.get(id)!!.data.remarks)
    }

    @Test
    fun anEditToAPurgedRecordPutsItBackWithoutAConflict() = runBlocking {
        val id = shared()
        cloud.table("orders").remove(id) // purged: gone from the cloud without a tombstone
        b.orders.update(id, b.orders.get(id)!!.data.copy(remarks = "late note"))
        val status = b.engine.sync()
        assertNull(status.error)
        assertEquals(0, status.conflicts, "a purge is not someone else's delete")
        assertEquals("late note", cloudRemarks(id))
        a.engine.sync()
        assertEquals("late note", a.orders.get(id)!!.data.remarks)
    }

    @Test
    fun deletingAPurgedRecordReachesEveryDevice() = runBlocking {
        val id = shared()
        cloud.table("orders").remove(id)
        b.orders.delete(id)
        val status = b.engine.sync()
        assertNull(status.error)
        assertEquals(0, status.conflicts)
        assertNotNull(cloud.table("ota_deletions")[id], "the delete leaves a tombstone though the row was already purged")
        a.engine.sync()
        assertNull(a.orders.get(id), "the laptop that still had it deletes it too")
    }

    @Test
    fun deleteHereAfterAnEditThereAsksFirst() = runBlocking {
        val id = shared()
        a.orders.update(id, a.orders.get(id)!!.data.copy(remarks = "from A"))
        b.orders.delete(id)
        a.engine.sync()

        assertEquals(1, b.engine.sync().conflicts)
        assertEquals("from A", cloudRemarks(id), "the delete isn't sent over A's edit")
        assertTrue(b.engine.conflicts().single().mineDeleted)
        b.engine.resolveConflict(id, Choice.KEEP_THEIRS)
        b.engine.sync()
        assertEquals("from A", b.orders.get(id)!!.data.remarks, "keeping theirs brings the order back")

        // The other way round: confirming the delete removes it everywhere.
        b.orders.delete(id)
        a.orders.update(id, a.orders.get(id)!!.data.copy(remarks = "A again"))
        a.engine.sync()
        assertEquals(1, b.engine.sync().conflicts)
        b.engine.resolveConflict(id, Choice.KEEP_MINE)
        assertEquals(0, b.engine.sync().conflicts)
        assertNull(cloud.table("orders")[id])
        a.engine.sync()
        assertNull(a.orders.get(id))
    }

    @Test
    fun keepTheirsReplacesRowsTheCloudDidNotChange() = runBlocking {
        val bills = listOf("PB-1", "PB-2").map {
            a.orders.saveBill(null, it, com.example.otaapplication.data.BillDetails(amount = 1000.0, buyer = "Ram Traders", supplier = "Shiv Mills"), emptyList())
        }
        fun draft(id: String?, remarks: String) = com.example.otaapplication.data.AdviceDraft(
            id = id, payDate = day, buyer = "Ram Traders", supplier = "Shiv Mills", mode = com.example.otaapplication.data.PaymentMode.CASH,
            reference = "", balanceAmount = null, balanceSide = null, remarks = remarks,
            lines = bills.map { it.id to com.example.otaapplication.data.LineAmounts(paid = 100.0) }
        )
        val advice = a.payments.save(draft(null, ""), a.engine.allocateAdviceNo(day)!!)
        a.engine.sync(); b.engine.sync()
        // B changes the advice's remarks; a phone changes only one line's amount.
        b.payments.save(draft(advice.id, "from B"), advice.adviceNo)
        val line = cloud.table("advice_lines").values.first()
        cloud.put("advice_lines", org.json.JSONObject(line.toString()).put("paid", 250.0).put("client_updated_at", System.currentTimeMillis()))
        assertEquals(1, b.engine.sync().conflicts)

        b.engine.resolveConflict(advice.id, Choice.KEEP_THEIRS)
        val status = b.engine.sync()
        assertEquals(0, status.conflicts)
        assertEquals(0, status.pending)
        val kept = b.payments.advice(advice.id)!!
        assertEquals("", kept.remarks, "the advice row the cloud didn't change is replaced too, not kept as synced")
        assertEquals(setOf(100.0, 250.0), kept.lines.map { it.amounts.paid }.toSet())
        assertEquals("", cloud.table("payment_advices")[advice.id]!!.getString("remarks"))
    }

    @Test
    fun oldClientWithoutRevisionStillWinsByEditTime() = runBlocking {
        val id = shared()
        // An app from before revisions upserts by REST with no base revision: accepted, last write wins.
        val old = cloud.table("orders")[id]!!.let { org.json.JSONObject(it.toString()) }
            .put("remarks", "old phone").put("client_updated_at", System.currentTimeMillis() + 60_000)
            .apply { remove("rev"); remove("updated_by"); remove("updated_at") }
        val http = java.net.http.HttpClient.newHttpClient()
        val response = http.send(
            java.net.http.HttpRequest.newBuilder(java.net.URI("${cloud.url}/rest/v1/orders?on_conflict=id"))
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(JSONArray().put(old).toString())).build(),
            java.net.http.HttpResponse.BodyHandlers.ofString()
        )
        assertEquals(201, response.statusCode())
        assertEquals("old phone", cloudRemarks(id))
        // Laptops without a pending edit just take it.
        assertEquals(0, a.engine.sync().conflicts)
        assertEquals("old phone", a.orders.get(id)!!.data.remarks)

        // A laptop whose rows don't know their revision yet (just updated) syncs the old way too.
        a.db.tx { c -> c.createStatement().use { it.execute("update orders set cloud_rev = -1") } }
        a.orders.update(id, a.orders.get(id)!!.data.copy(remarks = "A, no revision"))
        assertEquals(0, a.engine.sync().conflicts)
        assertEquals("A, no revision", cloudRemarks(id))
        assertNotNull(cloud.table("orders")[id]!!.opt("rev"))
        // That upload's revision is learned back, so the next edit is checked again.
        val learned = a.db.read { c -> c.prepareStatement("select cloud_rev from orders where id = ?::uuid").use { st -> st.setString(1, id); st.executeQuery().use { it.next(); it.getLong(1) } } }
        assertEquals(cloud.table("orders")[id]!!.getLong("rev"), learned)
        b.engine.sync()
        b.orders.update(id, b.orders.get(id)!!.data.copy(remarks = "B checked"))
        b.engine.sync()
        a.orders.update(id, a.orders.get(id)!!.data.copy(remarks = "A checked"))
        assertEquals(1, a.engine.sync().conflicts)
        assertEquals("B checked", cloudRemarks(id))
    }
}
