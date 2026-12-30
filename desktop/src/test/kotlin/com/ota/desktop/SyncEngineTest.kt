package com.ota.desktop

import com.example.otaapplication.OrderFormData
import com.example.otaapplication.OrderItem
import com.example.otaapplication.OrderNumber
import com.example.otaapplication.cloud.OrderLimitReached
import com.ota.desktop.data.LocalSyncTable
import com.example.otaapplication.cloud.CloudException
import com.example.otaapplication.cloud.PostgrestClient
import com.example.otaapplication.cloud.SessionStore
import com.example.otaapplication.cloud.SupabaseAuth
import com.example.otaapplication.cloud.SupabaseConfig
import com.example.otaapplication.data.BillDetails
import com.example.otaapplication.data.AdviceDraft
import com.example.otaapplication.data.ChequeDetails
import com.example.otaapplication.data.LineAmounts
import com.example.otaapplication.data.PaymentMode
import com.ota.desktop.data.CatalogStore
import com.ota.desktop.data.Numbers
import com.ota.desktop.data.OrderStore
import com.ota.desktop.data.PaymentStore
import com.ota.desktop.data.ScanProfileCopy
import com.ota.desktop.db.Db
import com.ota.desktop.db.Kv
import com.ota.desktop.db.one
import com.ota.desktop.sync.CloudSettings
import com.ota.desktop.sync.SyncEngine
import com.ota.desktop.db.Migrations
import com.example.otaapplication.data.OtaAccounts
import com.example.otaapplication.data.SyncIds
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncEngineTest {
    private lateinit var cloud: FakeCloud
    private lateinit var db: Db
    private lateinit var kv: Kv
    private lateinit var auth: SupabaseAuth
    private lateinit var config: SupabaseConfig
    private lateinit var catalog: CatalogStore
    private lateinit var orders: OrderStore
    private lateinit var payments: PaymentStore
    private lateinit var engine: SyncEngine
    private val day = LocalDate.of(2026, 11, 10)
    private var serial = 0
    private fun numbered(data: OrderFormData) = orders.create(data, OrderNumber.formatFy(day, ++serial))

    @BeforeTest
    fun setUp() = runBlocking {
        cloud = FakeCloud()
        db = TestDb.fresh()
        kv = Kv(db)
        config = SupabaseConfig(cloud.url, "publishable")
        auth = SupabaseAuth(config, SessionStore(kv))
        auth.signIn("shubham@ota.com", "x")
        val numbers = Numbers(db, kv) { day }
        catalog = CatalogStore(db)
        orders = OrderStore(db)
        payments = PaymentStore(db)
        engine = SyncEngine(db, kv, auth, PostgrestClient(config, auth), catalog, orders, payments, numbers)
    }

    @AfterTest
    fun tearDown() { SyncIds.testMode = false; cloud.close() }

    private fun count(sql: String) = db.read { c -> c.one(sql) { it.getInt(1) } }!!

    private fun order(buyer: String = "Ram Traders") = OrderFormData(
        date = "10-11-2026", buyer = buyer, supplier = "Shiv Mills", items = listOf(OrderItem("1", "Shirting", "100", "120", "M"))
    )

    private fun cloudOrder(id: String, no: String) = JSONObject().put("id", id).put("order_no", no).put("order_date", "10-11-2026")
        .put("buyer", "Phone Buyer").put("supplier", "Shiv Mills").put("items", JSONArray().put(JSONArray().put("1").put("Suiting").put("5").put("900").put("T")))
        .put("remarks", "").put("delivery_ready", "").put("transport_to", "").put("cash_payment", "").put("less_disc", "").put("side", "")
        .put("deleted", false)

    @Test
    fun roundPullsPushesAndNumbersOfflineOrders() = runBlocking {
        cloud.put("buyers", JSONObject().put("id", "11111111-1111-4111-8111-111111111111").put("name", "Ram Traders").put("city", "Surat").put("deleted", false))
        // An old-format order from a phone keeps its number.
        cloud.put("orders", cloudOrder("22222222-2222-4222-8222-222222222222", "120261107001"))
        val online = orders.create(order(), engine.allocateOrderNo(day)!!)
        assertEquals("26270001", online.orderNo)
        // Saved while offline: no number yet, and never uploaded without one.
        val offline = orders.create(order(), "")
        val gone = orders.create(order(), "")
        orders.delete(gone.id)
        assertTrue(OrderNumber.isPending(offline.orderNo))
        assertEquals(listOf(online.id), LocalSyncTable.ORDERS.pending(db, 10).map { it.id })

        val status = engine.sync()
        assertNull(status.error)
        assertEquals(0, status.pending)
        assertEquals(3, engine.cachedStaff()!!.code)
        assertEquals(4.0, status.usage!!.percent)
        assertEquals(1, catalog.count(com.example.otaapplication.data.PartyType.BUYER))
        assertEquals("26270002", orders.get(offline.id)!!.orderNo)
        assertTrue(status.notices.any { it.contains("now order 26270002") })
        val numbers = cloud.table("orders").values.map { it.getString("order_no") }.sorted()
        assertEquals(listOf("120261107001", "26270001", "26270002"), numbers)
        assertTrue(cloud.table("orders").values.none { it.getString("id") == gone.id }, "a pending order deleted before numbering never uploads")
        // Units travel in the compact item arrays.
        assertEquals("T", orders.get("22222222-2222-4222-8222-222222222222")!!.data.items.single().unit)

        // A second round with nothing new sends nothing.
        val before = cloud.requests.count { it.startsWith("POST /rest/v1/orders") }
        engine.sync()
        assertEquals(before, cloud.requests.count { it.startsWith("POST /rest/v1/orders") })
    }

    @Test
    fun yearLimitKeepsOfflineOrdersPending() = runBlocking {
        cloud.orderLimitReached = true
        assertFailsWith<OrderLimitReached> { engine.allocateOrderNo(day) }
        val offline = orders.create(order(), "")
        val status = engine.sync()
        assertTrue(status.notices.any { it.contains("9999") })
        assertTrue(OrderNumber.isPending(orders.get(offline.id)!!.orderNo))
        assertTrue(cloud.table("orders").isEmpty())
        assertEquals(1, status.pending)

        // Signed out: the editor saves the order as pending.
        auth.signOut()
        assertNull(engine.allocateOrderNo(day))
    }

    @Test
    fun standaloneBillsAndClaimsSync() = runBlocking {
        val bill = orders.saveBill(
            null, "SB-1",
            BillDetails(amount = 1000.0, buyer = "Ram Traders\nSurat", supplier = "Shiv Mills", items = listOf(OrderItem("1", "Shirting", "25", "40", "M")), transport = "VRL Logistics"),
            emptyList()
        )
        orders.saveBill(null, "SB-2", BillDetails(amount = 50.0, buyer = "Ram Traders", supplier = "Shiv Mills"), emptyList())
        payments.save(
            com.example.otaapplication.data.AdviceDraft(
                payDate = day, buyer = "Ram Traders", supplier = "Shiv Mills", mode = com.example.otaapplication.data.PaymentMode.ONLINE, reference = "",
                balanceAmount = null, balanceSide = null, remarks = "",
                lines = listOf(bill.id to com.example.otaapplication.data.LineAmounts(paid = 900.0, claim = 100.0, claimNote = "2 than defective"))
            ),
            "26270001"
        )
        assertNull(engine.sync().error)
        val row = cloud.table("bills").values.single { it.getString("bill_no") == "SB-1" }
        assertEquals("VRL Logistics", row.getString("transport"))
        assertTrue(cloud.table("bills").values.single { it.getString("bill_no") == "SB-2" }.isNull("transport"))
        assertEquals("Ram Traders\nSurat", row.getString("buyer"))
        assertEquals("Shiv Mills", row.getString("supplier"))
        assertEquals(1, row.getJSONArray("items").length())
        val line = cloud.table("advice_lines").values.single()
        assertEquals(100.0, line.getDouble("claim"))
        assertEquals("2 than defective", line.getString("claim_note"))
        assertEquals(com.example.otaapplication.data.PaymentStatus.PAID, orders.bill(bill.id)!!.status)
    }

    @Test
    fun chequeDetailsPullAndClearWithoutSendingImages() = runBlocking {
        val bill = orders.saveBill(null, "CHECK-1",
            BillDetails(amount = 120.5, buyer = "Fixture Buyer", supplier = "Fixture Supplier"), emptyList())
        val draft = AdviceDraft(payDate = day, buyer = "Fixture Buyer", supplier = "Fixture Supplier",
            mode = PaymentMode.CHEQUE, reference = "000123", balanceAmount = null, balanceSide = null, remarks = "",
            lines = listOf(bill.id to LineAmounts(paid = 120.5)))
        val advice = payments.save(draft, "26270001")
        assertNull(engine.sync().error)
        val details = ChequeDetails().with(ChequeDetails.Field.BANK, "Fixture Bank").with(ChequeDetails.Field.AMOUNT, "120.50")
        val remote = JSONObject(cloud.table("payment_advices")[advice.id]!!.toString())
            .put("cheque_details", details.toJson()).put("client_updated_at", System.currentTimeMillis() + 60_000)
        cloud.put("payment_advices", remote)
        assertNull(engine.sync().error)
        assertEquals(details, payments.advice(advice.id)?.chequeDetails)
        payments.save(draft.copy(id = advice.id, mode = PaymentMode.ONLINE, reference = "TEST012345", chequeDetails = details))
        assertNull(engine.sync().error)
        val updated = cloud.table("payment_advices")[advice.id]!!
        assertTrue(updated.has("cheque_details") && updated.isNull("cheque_details"))
        assertTrue(!updated.has("images"))
        assertNull(payments.advice(advice.id)?.chequeDetails?.toJson())
    }

    @Test
    fun billDiscountsSyncAsCompactJson() = runBlocking {
        val less = listOf(
            com.example.otaapplication.data.BillDiscount(com.example.otaapplication.data.DiscountKind.CASH, 2.0, 20.0, ""),
            com.example.otaapplication.data.BillDiscount(com.example.otaapplication.data.DiscountKind.OTHER, null, 5.0, "Rate diff")
        )
        orders.saveBill(null, "D-1", BillDetails(amount = 1023.75, buyer = "Ram Traders", supplier = "Shiv Mills", gstPercent = 5.0, discounts = less), emptyList())
        orders.saveBill(null, "P-1", BillDetails(amount = 50.0, buyer = "Ram Traders", supplier = "Shiv Mills"), emptyList())
        assertNull(engine.sync().error)
        val bills = cloud.table("bills").values
        val row = bills.single { it.getString("bill_no") == "D-1" }.getJSONArray("discounts")
        assertEquals(less, com.example.otaapplication.data.BillDiscount.fromJson(row))
        assertEquals(setOf("k", "a", "r"), row.getJSONObject(1).keySet())
        assertTrue(bills.single { it.getString("bill_no") == "P-1" }.isNull("discounts"))
    }

    @Test
    fun billRemarkStaysOnThisLaptop() = runBlocking {
        val bill = orders.saveBill(null, "R-1", BillDetails(amount = 100.0, buyer = "Ram Traders", supplier = "Shiv Mills", localRemark = " Ask about lot 7 "), emptyList())
        assertNull(engine.sync().error)
        assertTrue(!cloud.table("bills")[bill.id]!!.has("local_remark"), "the remark is never uploaded")
        // A newer edit from another device updates the synced fields and keeps the remark.
        val newer = JSONObject(cloud.table("bills")[bill.id]!!.toString()).put("amount", 120.0).put("client_updated_at", System.currentTimeMillis() + 60_000)
        cloud.put("bills", newer)
        assertNull(engine.sync().error)
        assertEquals(120.0, orders.bill(bill.id)!!.amount)
        assertEquals("Ask about lot 7", orders.bill(bill.id)!!.localRemark)
        // Changing only the remark doesn't queue the bill for upload; a blank remark clears it.
        orders.setBillRemark(bill.id, "Credit note asked")
        assertEquals(0, orders.pendingCount())
        assertEquals("Credit note asked", orders.bill(bill.id)!!.localRemark)
        orders.attachBill(listOf(orders.create(order(), engine.allocateOrderNo(day)!!).id), "R-1", BillDetails(localRemark = ""))
        assertEquals("Credit note asked", orders.bill(bill.id)!!.localRemark, "attaching without a remark keeps it")
        orders.saveBill(bill.id, "R-1", BillDetails(amount = 120.0, buyer = "Ram Traders", supplier = "Shiv Mills", localRemark = ""), emptyList())
        assertEquals("", orders.bill(bill.id)!!.localRemark)
    }

    @Test
    fun sameNumberBillsOfTwoSuppliersSyncAsTwoRows() = runBlocking {
        val a = orders.saveBill(null, "123", BillDetails(billDate = day, amount = 100.0, buyer = "Ram Traders", supplier = "Shiv Mills"), emptyList())
        val b = orders.saveBill(null, "123", BillDetails(billDate = day, amount = 200.0, buyer = "Ram Traders", supplier = "Arvind Ltd"), emptyList())
        assertNull(engine.sync().error)
        val rows = cloud.table("bills").values.filter { it.getString("bill_no") == "123" }
        assertEquals(setOf(a.id, b.id), rows.map { it.getString("id") }.toSet())
        // A phone's same-number bill of a third supplier arrives as its own bill.
        val phone = JSONObject(cloud.table("bills")[a.id]!!.toString())
            .put("id", com.example.otaapplication.data.SyncIds.bill("123", "Laxmi Fabrics", day)).put("supplier", "Laxmi Fabrics")
            .put("amount", 300.0).put("client_updated_at", System.currentTimeMillis() + 60_000)
        cloud.put("bills", phone)
        assertNull(engine.sync().error)
        assertEquals(100.0, orders.bill(a.id)!!.amount)
        assertEquals(200.0, orders.bill(b.id)!!.amount)
        assertEquals(300.0, orders.bill(phone.getString("id"))!!.amount)
        assertEquals(phone.getString("id"), orders.billByNumber("123", "Laxmi Fabrics", day)!!.id)
    }

    @Test
    fun billGstSyncsAndTheRateComesFromTheCloud() = runBlocking {
        orders.saveBill(null, "G-1", BillDetails(amount = 1050.0, buyer = "Ram Traders", supplier = "Shiv Mills", gstPercent = 5.0), emptyList())
        orders.saveBill(null, "OLD-1", BillDetails(amount = 50.0, buyer = "Ram Traders", supplier = "Shiv Mills"), emptyList())
        cloud.usage.put("gst_percent", 12.0)
        try {
            assertNull(engine.sync().error)
            val bills = cloud.table("bills").values
            assertEquals(5.0, bills.single { it.getString("bill_no") == "G-1" }.getDouble("gst_percent"))
            assertTrue(bills.single { it.getString("bill_no") == "OLD-1" }.isNull("gst_percent"))
            assertEquals(12.0, com.example.otaapplication.data.GstSetting.percent)
        } finally {
            com.example.otaapplication.data.GstSetting.percent = 5.0
        }
    }

    @Test
    fun offlineAdvicesGetTheirFyNumberBeforeUploading() = runBlocking {
        val bill = orders.saveBill(null, "PB-1", BillDetails(amount = 1000.0, buyer = "Ram Traders", supplier = "Shiv Mills"), emptyList())
        fun draft(paid: Double) = com.example.otaapplication.data.AdviceDraft(
            payDate = day, buyer = "Ram Traders", supplier = "Shiv Mills", mode = com.example.otaapplication.data.PaymentMode.CASH, reference = "",
            balanceAmount = null, balanceSide = null, remarks = "", lines = listOf(bill.id to com.example.otaapplication.data.LineAmounts(paid = paid))
        )
        val online = payments.save(draft(100.0), engine.allocateAdviceNo(day)!!)
        assertEquals("26270001", online.adviceNo)
        val offline = payments.save(draft(200.0))
        val gone = payments.save(draft(50.0))
        payments.delete(gone.id)
        assertTrue(com.example.otaapplication.AdviceNumber.isPending(offline.adviceNo))
        // Neither the pending advice nor its line is pushable until it has a number.
        assertEquals(listOf(online.id), LocalSyncTable.ADVICES.pending(db, 10).map { it.id })
        assertTrue(LocalSyncTable.ADVICE_LINES.pending(db, 10).none { it.value.adviceId == offline.id })

        val status = engine.sync()
        assertNull(status.error)
        assertEquals(0, status.pending)
        assertEquals("26270002", payments.advice(offline.id)!!.adviceNo)
        assertTrue(status.notices.any { it.contains("now PA-26270002") })
        assertEquals(listOf("26270001", "26270002"), cloud.table("payment_advices").values.map { it.getString("advice_no") }.sorted())
        assertTrue(cloud.table("payment_advices").values.none { it.getString("id") == gone.id })
        assertEquals(2, cloud.table("advice_lines").size)
        // Orders keep their own counter.
        assertTrue(cloud.orderSerials.isEmpty())
    }

    @Test
    fun maintenanceArchivesThenPurgesButKeepsEverythingLocally() = runBlocking {
        val o = numbered(order())
        orders.attachBill(listOf(o.id), "B-1", BillDetails(amount = 500.0))
        cloud.put("orders", cloudOrder("22222222-2222-4222-8222-222222222222", "120261110001"))

        engine.sync(maintenance = true)
        val marks = cloud.requests.filter { it.contains("ota_mark_archived") }
        assertTrue(marks.isNotEmpty())
        assertTrue(cloud.requests.any { it.contains("ota_purge_archived_orders") })
        assertTrue(cloud.table("orders").isEmpty(), "archived orders were purged from the cloud")
        assertTrue(cloud.table("bills").isEmpty())
        assertEquals(2, orders.list().size, "the laptop keeps every order")
        assertEquals(1, orders.billsForOrder(o.id).size)
        assertTrue(engine.status.value.lastPurge!!.contains("2 orders"))

        // Purged rows just stop arriving; nothing is deleted locally on the next round.
        engine.sync()
        assertEquals(2, orders.list().size)
    }

    @Test
    fun openItemsPurgedEarlierAreUploadedOnceAgain() = runBlocking {
        fun advice(billId: String, paid: Double, no: String) = payments.save(
            com.example.otaapplication.data.AdviceDraft(
                payDate = day, buyer = "Ram Traders", supplier = "Shiv Mills", mode = com.example.otaapplication.data.PaymentMode.ONLINE, reference = "",
                balanceAmount = null, balanceSide = null, remarks = "", lines = listOf(billId to com.example.otaapplication.data.LineAmounts(paid = paid))
            ),
            no
        )
        val settled = numbered(order())
        orders.attachBill(listOf(settled.id), "B-1", BillDetails(amount = 1000.0))
        val settledBill = orders.billsForOrder(settled.id).single()
        val settledAdvice = advice(settledBill.id, 1000.0, "26270001")
        val open = numbered(order())
        orders.attachBill(listOf(open.id), "B-2", BillDetails(amount = 1000.0))
        val openBill = orders.billsForOrder(open.id).single()
        val openAdvice = advice(openBill.id, 400.0, "26270002")
        val unbilled = numbered(order())

        // An old cloud purged everything by date; the new rule keeps open items, and the laptop uploads them once.
        engine.sync(maintenance = true)
        cloud.purgeRule = "open_items"
        engine.sync(maintenance = true)
        assertEquals(setOf(open.id, unbilled.id), cloud.table("orders").keys)
        assertEquals(setOf(openBill.id), cloud.table("bills").keys)
        assertEquals(setOf(openAdvice.id), cloud.table("payment_advices").keys)
        assertEquals(1, cloud.table("order_bills").size)
        assertEquals(1, cloud.table("advice_lines").size)
        assertTrue(settled.id !in cloud.table("orders") && settledAdvice.id !in cloud.table("payment_advices"))
        assertTrue(engine.status.value.lastPurge!!.contains("uploaded again to complete their groups"))
        assertEquals(0, engine.sync().pending)

        // Nothing is missing any more: the next maintenance uploads nothing (the real purge keeps open items).
        cloud.purgeKeeps = listOf("orders", "bills", "order_bills", "payment_advices", "advice_lines").flatMap { cloud.table(it).keys }.toSet()
        engine.sync(maintenance = true)
        assertTrue(!engine.status.value.lastPurge!!.contains("uploaded again"))
        assertEquals(3, orders.list().size, "the laptop keeps every order")
    }

    @Test
    fun aLatePaymentOnAPurgedBillBringsBackItsWholeGroup() = runBlocking {
        cloud.purgeRule = "open_items"
        val o = numbered(order())
        orders.attachBill(listOf(o.id), "B-9", BillDetails(amount = 1000.0))
        val bill = orders.billsForOrder(o.id).single()
        val first = payments.save(
            com.example.otaapplication.data.AdviceDraft(
                payDate = day, buyer = "Ram Traders", supplier = "Shiv Mills", mode = com.example.otaapplication.data.PaymentMode.ONLINE, reference = "",
                balanceAmount = null, balanceSide = null, remarks = "", lines = listOf(bill.id to com.example.otaapplication.data.LineAmounts(paid = 1000.0))
            ),
            "26270001"
        )
        engine.sync(maintenance = true)
        assertTrue(cloud.table("bills").isEmpty() && cloud.table("payment_advices").isEmpty(), "the settled group left the cloud")

        // A phone that kept the bill records a claim against it: the bill and the new advice come back alone.
        val late = "33333333-3333-4333-8333-333333333333"
        val lateLine = "44444444-4444-4444-8444-444444444444"
        cloud.put("bills", JSONObject().put("id", bill.id).put("bill_no", "B-9").put("amount", 1000.0).put("bill_date", day.toString())
            .put("deleted", false).put("client_updated_at", System.currentTimeMillis()))
        cloud.put("payment_advices", JSONObject().put("id", late).put("advice_no", "26270002").put("pay_date", day.toString()).put("buyer", "Ram Traders")
            .put("supplier", "Shiv Mills").put("mode", "ONLINE").put("reference", "").put("remarks", "").put("deleted", false).put("client_updated_at", System.currentTimeMillis()))
        cloud.put("advice_lines", JSONObject().put("id", lateLine).put("advice_id", late).put("bill_id", bill.id).put("paid", 0).put("claim", 50.0)
            .put("claim_note", "short").put("deleted", false).put("client_updated_at", System.currentTimeMillis()))
        cloud.purgeKeeps = setOf(bill.id, late, lateLine)
        engine.sync(maintenance = true)

        // The laptop puts back the rest of the group, so every phone sees the bill with all its payments.
        assertEquals(setOf(o.id), cloud.table("orders").keys)
        assertEquals(setOf(first.id, late), cloud.table("payment_advices").keys)
        assertEquals(2, cloud.table("advice_lines").size)
        assertEquals(1, cloud.table("order_bills").size)
        assertTrue(engine.status.value.lastPurge!!.contains("uploaded again to complete their groups"))
        assertEquals(0, engine.status.value.pending)
    }

    @Test
    fun anArchiveReceiptIsKeptOnlyForRowsTheCloudMarked() = runBlocking {
        val kept = numbered(order())
        val marked = numbered(order())
        cloud.refuseArchive = setOf(kept.id)
        engine.sync(maintenance = true)
        fun receipt(id: String) = db.read { c -> c.one("select archived_updated_at from orders where id = ?::uuid", id) { it.getString(1) } }
        assertNull(receipt(kept.id), "not marked in the cloud: no receipt here")
        assertNotNull(receipt(marked.id))
        assertTrue(kept.id in cloud.table("orders"), "an unmarked row is never purged")

        // A cloud from before the exact acknowledgement: the count is trusted only when it covers the batch.
        cloud.archiveIds = false
        cloud.refuseArchive = emptySet()
        engine.sync(maintenance = true)
        assertNotNull(receipt(kept.id))
    }

    @Test
    fun eachRoundReportsHowFarThisLaptopHasRead() = runBlocking {
        numbered(order())
        assertNull(engine.sync().error)
        val (device, through) = cloud.devices.entries.single()
        assertTrue(java.time.Instant.parse(through) <= java.time.Instant.now(), "never ahead of the reads")
        assertNull(engine.sync().error)
        assertEquals(1, cloud.requests.count { it.contains("ota_report_pull") }, "at most one report every few hours")
        kv["sync.pull_reported_at"] = (System.currentTimeMillis() - 7 * 60 * 60 * 1000L).toString()
        cloud.expireNext = true
        assertTrue(engine.sync().notices.any { it.contains("over 60 days") })
        assertEquals(setOf(device), cloud.devices.keys, "the same installation reports again")
    }

    @Test
    fun nonAdminNeverArchivesOrPurges() = runBlocking {
        // Admin is decided by the sign-in email; a staff row flagged is_admin doesn't make someone admin.
        auth.signIn("staff@ota.com", "x")
        assertEquals(false, engine.isAdmin())
        numbered(order())
        engine.sync(maintenance = true)
        assertTrue(cloud.requests.none { it.contains("ota_mark_archived") || it.contains("ota_purge") })
        assertEquals(1, cloud.table("orders").size)
    }

    @Test
    fun fullCloudKeepsChangesLocalAndRetries() = runBlocking {
        cloud.failWrites = 402 to null
        numbered(order())
        val failed = engine.sync()
        assertTrue(failed.storageFull)
        assertEquals(SyncEngine.STORAGE_FULL, failed.error)
        assertEquals(1, failed.pending)
        assertEquals(1, orders.list().size)

        cloud.failWrites = null
        val ok = engine.sync()
        assertNull(ok.error)
        assertEquals(0, ok.pending)
        assertEquals(1, cloud.table("orders").size)
    }

    @Test
    fun onlyAdminsChangeCloudSettings() = runBlocking {
        val settings = CloudSettings(config, auth)
        settings.update(400, 70, 12.0)
        assertEquals(400, cloud.settings.getInt("storage_limit_mb"))
        assertEquals(12.0, cloud.settings.getDouble("gst_percent"))
        // Retention is fixed in the cloud now: the desktop no longer sends it.
        assertEquals(30, cloud.settings.getInt("retention_days"))
        cloud.staff = JSONObject().put("code", 4).put("is_admin", false)
        assertFailsWith<CloudException> { settings.update(500, 80, 5.0) }
        assertEquals(12.0, cloud.settings.getDouble("gst_percent"))
    }

    @Test
    fun adminFollowsTheSignInEmail() = runBlocking {
        assertTrue(engine.isAdmin())
        auth.signIn("varun@ota.com", "x"); assertTrue(engine.isAdmin())
        auth.signIn("testuser1@ota.com", "x"); assertEquals(false, engine.isAdmin())
    }

    @Test
    fun testLoginKeepsRealDataSideBySideAndHidden() = runBlocking {
        val real = numbered(order())
        assertNull(engine.sync().error)
        engine.sync() // pulls the pushed row back, which sets the cursors
        val chart = count("select count(*) from acc_accounts")
        val cursors = count("select count(*) from kv where key like 'cursor.%'")
        assertTrue(cursors > 0, "cursors")

        auth.signIn("testuser1@ota.com", "x")
        engine.adoptDataMode("testuser1@ota.com")
        assertEquals(OtaAccounts.MODE_TEST, engine.dataMode())
        assertTrue(SyncIds.testMode && db.schema == Db.TEST)
        assertTrue(orders.list().isEmpty(), "real orders are hidden from the test login")
        assertEquals(0, count("select count(*) from kv where key like 'cursor.%'"), "the test set syncs from scratch")
        assertEquals(chart, count("select count(*) from acc_accounts"), "the test books get their own default chart")
        // The test login reads only the cloud's test_ tables, never the real ones.
        cloud.put("test_orders", cloudOrder("33333333-3333-4333-8333-333333333333", "T26279001"))
        engine.sync()
        val pendingTest = numbered(order("Test Buyer"))
        engine.refreshPending()
        assertEquals(2, orders.list().size)
        assertEquals(1, engine.status.value.pending, "the test change waits for the next test login")

        auth.signIn("shubham@ota.com", "x")
        engine.adoptDataMode("shubham@ota.com")
        assertEquals(false, SyncIds.testMode)
        assertEquals(listOf(real.id), orders.list().map { it.id }, "real data is untouched and back")
        assertEquals(cursors, count("select count(*) from kv where key like 'cursor.%'"), "real cursors kept")
        assertEquals(0, engine.status.value.pending)
        assertEquals(1, count("select count(*) from ota_test.orders where id = '${pendingTest.id}'"), "test data kept, hidden")
    }

    @Test
    fun aTestLaptopFromBefore170MovesItsDataIntoTheTestSet() {
        numbered(order())
        db.read { c -> c.createStatement().use { it.execute("drop schema ota_test cascade") } }
        Kv(db)["data.mode"] = OtaAccounts.MODE_TEST
        Kv(db)["cursor.orders"] = "42"
        Migrations.run(db)
        assertEquals(0, count("select count(*) from public.orders"))
        assertEquals(1, count("select count(*) from ota_test.orders"))
        assertEquals("42", db.read { c -> c.one("select value from ota_test.kv where key = 'cursor.orders'") { it.getString(1) } })
        assertEquals(0, count("select count(*) from public.kv where key = 'cursor.orders'"))
        assertTrue(count("select count(*) from ota_test.acc_accounts") > 0)
    }

    @Test
    fun theOldTestCopyIsDroppedOnceForTheTestTables() = runBlocking {
        auth.signIn("testuser1@ota.com", "x")
        engine.adoptDataMode("testuser1@ota.com")
        val old = numbered(order())
        db.read { c ->
            c.createStatement().use {
                it.execute("delete from ota_test.kv where key = 'test_tables_split'")
                it.execute("insert into ota_test.kv(key, value) values ('cursor.orders', '42')")
            }
        }
        engine.loadDataMode()
        assertEquals(0, count("select count(*) from ota_test.orders"), "pre-1.10.0 test copy dropped")
        assertEquals(0, count("select count(*) from ota_test.kv where key like 'cursor.%'"), "pulled again from the test tables")
        val kept = numbered(order())
        engine.loadDataMode()
        assertEquals(listOf(kept.id), orders.list().map { it.id }, "only once")
        assertTrue(old.id != kept.id)
    }

    @Test
    fun onlyTheTestAccountCanClearAndItEmptiesCloudAndLaptop() = runBlocking {
        assertFailsWith<IllegalStateException> { engine.clearTestData() }
        assertEquals(0, cloud.clearCalls)

        auth.signIn("testuser1@ota.com", "x")
        engine.adoptDataMode("testuser1@ota.com")
        val o = numbered(order())
        orders.attachBill(listOf(o.id), "T-1", BillDetails(amount = 100.0))
        engine.sync()
        assertEquals(1, cloud.table("test_orders").size)
        assertTrue(cloud.table("orders").isEmpty(), "test rows never reach the real tables")

        val counts = engine.clearTestData()
        assertEquals(1, cloud.clearCalls)
        assertEquals(1, counts["orders"])
        assertTrue(cloud.table("test_orders").isEmpty() && cloud.table("test_bills").isEmpty())
        assertTrue(orders.list().isEmpty())
        assertEquals(0, count("select count(*) from bills"))
        assertEquals(0, engine.status.value.pending)
        assertEquals(OtaAccounts.MODE_TEST, engine.dataMode(), "still the test laptop")
    }

    /** A second device (another laptop) on the same cloud. */
    private inner class Device {
        val db = TestDb.other()
        val kv = Kv(db)
        val auth = SupabaseAuth(config, SessionStore(kv)).also { runBlocking { it.signIn("varun@ota.com", "x") } }
        val catalog = CatalogStore(db)
        val orders = OrderStore(db)
        val payments = PaymentStore(db)
        val engine = SyncEngine(db, kv, auth, PostgrestClient(config, auth), catalog, orders, payments, Numbers(db, kv) { day })
    }

    @Test
    fun hardDeletesReachOtherDevicesAndNeverComeBack() = runBlocking {
        val buyer = catalog.save(com.example.otaapplication.data.Party(type = com.example.otaapplication.data.PartyType.BUYER, name = "Ram Traders"))
        val kept = orders.create(order(), engine.allocateOrderNo(day)!!)
        val doomed = orders.create(order(), engine.allocateOrderNo(day)!!)
        val bill = orders.attachBill(listOf(doomed.id), "B-77")
        assertNull(engine.sync().error)
        val other = Device()
        assertNull(other.engine.sync().error)
        assertNotNull(other.orders.get(doomed.id))
        assertNotNull(other.orders.bill(bill.id))

        // The other laptop edits the order offline, before this laptop deletes it: it is asked which to keep.
        other.orders.update(doomed.id, order(buyer = "Edited offline"))
        Thread.sleep(5)
        orders.delete(doomed.id)
        catalog.delete(com.example.otaapplication.data.PartyType.BUYER, buyer.id)
        assertNull(orders.bill(bill.id), "a bill left with no order and no parties goes with it")
        assertEquals(0, count("select count(*) from order_bills"))
        engine.refreshPending()
        assertEquals(4, engine.status.value.pending, "order, its bill link, its bill and the buyer")
        assertNull(engine.sync().error)
        assertEquals(0, engine.status.value.pending)
        // Gone from the cloud, with only a small tombstone each.
        assertNull(cloud.table("orders")[doomed.id])
        assertNull(cloud.table("bills")[bill.id])
        assertNull(cloud.table("buyers")[buyer.id])
        assertTrue(cloud.table("order_bills").isEmpty())
        assertEquals(setOf(doomed.id, bill.id, buyer.id, SyncIds.link(doomed.id, bill.id)), cloud.table("ota_deletions").keys)

        // The other laptop's next sync asks before dropping its edit; nothing is uploaded meanwhile.
        assertEquals(1, other.engine.sync().conflicts)
        assertNull(cloud.table("orders")[doomed.id], "no resurrection")
        assertTrue(other.engine.conflicts().single().theirsDeleted)
        other.engine.resolveConflict(doomed.id, com.example.otaapplication.cloud.EditGuard.Choice.KEEP_THEIRS)
        assertNull(other.engine.sync().error)
        assertNull(other.orders.get(doomed.id))
        assertNull(other.orders.bill(bill.id))
        assertEquals(0, other.catalog.count(com.example.otaapplication.data.PartyType.BUYER))
        assertNotNull(other.orders.get(kept.id))
        assertNull(cloud.table("orders")[doomed.id], "no resurrection")
        assertEquals(0, other.engine.status.value.pending)

        // An old app pushing its stale copy (edited before the delete) is turned away by the cloud.
        val staleRow = cloudOrder(doomed.id, doomed.orderNo).put("client_updated_at", 1L)
        val code = java.net.http.HttpClient.newHttpClient().send(
            java.net.http.HttpRequest.newBuilder(java.net.URI("${cloud.url}/rest/v1/orders?on_conflict=id"))
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(JSONArray().put(staleRow).toString())).build(),
            java.net.http.HttpResponse.BodyHandlers.ofString()
        ).statusCode()
        assertEquals(201, code)
        assertNull(cloud.table("orders")[doomed.id])

        // Re-created after the delete (same bill number = same id): the newer row wins everywhere.
        Thread.sleep(5)
        val again = orders.attachBill(listOf(kept.id), "B-77")
        assertEquals(bill.id, again.id)
        assertNull(engine.sync().error)
        assertNotNull(cloud.table("bills")[bill.id])
        assertNull(cloud.table("ota_deletions")[bill.id])
        assertNull(other.engine.sync().error)
        assertEquals(listOf("B-77"), other.orders.billsForOrder(kept.id).map { it.billNo })
    }

    @Test
    fun deletesWaitUntilTheCloudHasHardDeletes() = runBlocking {
        val o = orders.create(order(), engine.allocateOrderNo(day)!!)
        assertNull(engine.sync().error)
        cloud.hardDeletes = false
        orders.delete(o.id)
        val status = engine.sync()
        assertNull(status.error, "an older cloud is not an error")
        assertEquals(1, status.pending)
        assertNotNull(cloud.table("orders")[o.id])
        cloud.hardDeletes = true
        assertEquals(0, engine.sync().pending)
        assertNull(cloud.table("orders")[o.id])
    }

    @Test
    fun anEditMadeAfterADeleteIsKept() = runBlocking {
        val o = orders.create(order(), engine.allocateOrderNo(day)!!)
        assertNull(engine.sync().error)
        // Another device edits the order in the cloud after this laptop's delete time.
        orders.delete(o.id)
        val newer = JSONObject(cloud.table("orders")[o.id]!!.toString()).put("buyer", "Edited later").put("client_updated_at", System.currentTimeMillis() + 60_000)
        cloud.put("orders", newer)
        assertEquals(1, engine.sync().conflicts, "deleted here, edited there: asked first")
        assertEquals("Edited later", cloud.table("orders")[o.id]!!.getString("buyer"))
        engine.resolveConflict(o.id, com.example.otaapplication.cloud.EditGuard.Choice.KEEP_THEIRS)
        assertNull(engine.sync().error)
        assertEquals("Edited later", orders.get(o.id)!!.data.buyer, "keeping theirs pulls the newer edit back")
        assertTrue(cloud.table("ota_deletions").isEmpty())
    }

    private fun engineWith(pageSize: Int = 1000, pushBatch: Int = 200) =
        SyncEngine(db, kv, auth, PostgrestClient(config, auth), catalog, orders, payments, Numbers(db, kv) { day }, pageSize = pageSize, pushBatch = pushBatch)

    private fun cloudOrders(times: List<Instant>) = times.mapIndexed { i, at ->
        "33333333-3333-4333-8333-33333333333$i".also { id -> cloud.put("orders", cloudOrder(id, "2627010$i"), at) }
    }

    private fun pulledOrders() = cloud.pulled.filter { it.first == "orders" }.map { it.second }

    @Test
    fun pagesNeverSkipRowsSharingATimestamp() = runBlocking {
        val at = Instant.now().minusSeconds(600)
        val ids = cloudOrders(List(5) { at })
        val small = engineWith(pageSize = 2)
        assertNull(small.sync().error)
        assertEquals(ids, ids.filter { orders.get(it) != null }, "every row sharing the boundary timestamp arrives")
        assertEquals(listOf(2, 2, 1), pulledOrders())
        assertTrue(cloud.requests.any { it.startsWith("GET /rest/v1/orders") && it.contains("&or=") }, "later pages continue after (updated_at, id)")

        // Those rows are older than the cloud clock at the start of the pull, so they aren't read again.
        cloud.pulled.clear()
        assertNull(small.sync().error)
        assertEquals(listOf(0), pulledOrders())
    }

    @Test
    fun interruptedPullResumesAtItsLastPage() = runBlocking {
        val start = Instant.now().minusSeconds(600)
        val ids = cloudOrders(List(5) { start.plusSeconds(60L * it) })
        val small = engineWith(pageSize = 2)
        cloud.getBudget["orders"] = 2
        assertNotNull(small.sync().error)
        assertEquals(4, ids.count { orders.get(it) != null }, "the pages read before the link dropped are kept")

        cloud.getBudget.clear()
        cloud.pulled.clear()
        assertNull(small.sync().error)
        assertEquals(5, ids.count { orders.get(it) != null })
        assertEquals(2, pulledOrders().sum(), "only the last page (plus the minute of overlap) is read again")
    }

    @Test
    fun pullsThePhonesScanLearning() = runBlocking {
        val profile = JSONObject().put("v", 1).put("g", 0).put("n", 3).put("gst", JSONObject().put("5", 3))
        cloud.table("scan_profiles")["s1"] = JSONObject().put("id", "s1").put("supplier_id", "s1")
            .put("profile", profile).put("rev", 4).put("updated_at", cloud.now())
        assertNull(engine.sync().error)
        val copy = ScanProfileCopy(db)
        assertEquals(1, copy.count())
        assertEquals(4, copy.get("s1")!!.rev)
        assertEquals(3, copy.get("s1")!!.profile.bills)
        assertTrue(cloud.requests.none { it.startsWith("POST /rest/v1/scan_profiles") || it.startsWith("PATCH /rest/v1/scan_profiles") })
    }

    @Test
    fun uploadsGoInBatches() = runBlocking {
        repeat(450) { numbered(order()) }
        assertNull(engineWith(pushBatch = 200).sync().error)
        // New rows go through the revision check (ota_apply_record_edit), still in batches.
        assertEquals(3, cloud.requests.count { it.startsWith("POST /rest/v1/rpc/ota_apply_record_edit") })
        assertEquals(450, cloud.table("orders").size)
    }

    @Test
    fun quietRoundOnlyAsksEachTableOnce() = runBlocking {
        numbered(order())
        assertNull(engine.sync().error)
        cloud.requests.clear()
        assertNull(engine.sync().error)
        // Staff row and storage use are cached: nothing was uploaded and both were read moments ago.
        assertEquals(
            listOf("ota_deletions", "buyers", "suppliers", "orders", "bills", "order_bills", "payment_advices", "advice_lines", "scan_profiles").sorted(),
            cloud.requests.map { it.removePrefix("GET /rest/v1/").substringBefore('?') }.sorted()
        )
        numbered(order())
        cloud.requests.clear()
        assertNull(engine.sync().error)
        assertTrue(cloud.requests.any { it.contains("rpc/ota_cloud_status") }, "an upload reads storage use again")
    }

    private fun settledGroup(no: String): Triple<String, String, String> {
        val o = numbered(order())
        orders.attachBill(listOf(o.id), "S-$no", BillDetails(amount = 1000.0))
        val bill = orders.billsForOrder(o.id).single()
        val advice = payments.save(
            com.example.otaapplication.data.AdviceDraft(
                payDate = day, buyer = "Ram Traders", supplier = "Shiv Mills", mode = com.example.otaapplication.data.PaymentMode.ONLINE, reference = "",
                balanceAmount = null, balanceSide = null, remarks = "", lines = listOf(bill.id to com.example.otaapplication.data.LineAmounts(paid = 1000.0))
            ),
            no
        )
        return Triple(o.id, bill.id, advice.id)
    }

    @Test
    fun healthCheckRestoresMissingRecordsButDoesNotOverwriteOrDelete() = runBlocking {
        val buyer = catalog.save(com.example.otaapplication.data.Party(type = com.example.otaapplication.data.PartyType.BUYER, name = "Ram Traders"))
        val lost = numbered(order())
        val stale = numbered(order())
        val deletedElsewhere = numbered(order())
        val editedHere = numbered(order())
        assertNull(engine.sync().error)
        assertNull(engine.sync().error)
        val longAgo = Instant.now().minusSeconds(3600)

        // The cloud lost an open order and a buyer; a phone's order and an edit never reached this laptop
        // (written behind its pull cursor); another order was deleted elsewhere but its tombstone was missed here.
        cloud.table("orders").remove(lost.id)
        cloud.table("buyers").remove(buyer.id)
        cloud.put("orders", cloudOrder("44444444-4444-4444-8444-444444444444", "26270099"), at = longAgo)
        cloud.put("orders", cloudOrder(stale.id, stale.orderNo).put("buyer", "Changed on a phone"), at = longAgo)
        cloud.table("orders").remove(deletedElsewhere.id)
        cloud.table("ota_deletions")[deletedElsewhere.id] = JSONObject().put("id", deletedElsewhere.id).put("tbl", "orders")
            .put("client_updated_at", System.currentTimeMillis()).put("updated_at", cloud.now()).put("rev", 9999)
        kv["cursor.ota_deletions"] = cloud.now().replace(Regex("^\\d{4}"), "2999")
        // Changed in the cloud and here: the edit here is never overwritten.
        cloud.put("orders", cloudOrder(editedHere.id, editedHere.orderNo).put("buyer", "Phone edit"), at = longAgo)
        orders.update(editedHere.id, order(buyer = "Laptop edit"))

        assertTrue(engine.healthDue())
        val report = engine.healthCheck()!!
        assertNull(report.error)
        fun kind(id: String) = report.items.filter { it.id == id }.map { it.kind }
        assertEquals(listOf(com.example.otaapplication.cloud.HealthKind.UPLOADED), kind(lost.id))
        assertEquals(listOf(com.example.otaapplication.cloud.HealthKind.MISSING_IN_CLOUD), kind(buyer.id))
        assertEquals(listOf(com.example.otaapplication.cloud.HealthKind.DOWNLOADED), kind("44444444-4444-4444-8444-444444444444"))
        assertEquals(listOf(com.example.otaapplication.cloud.HealthKind.DIFFERENT), kind(stale.id))
        assertEquals(listOf(com.example.otaapplication.cloud.HealthKind.DELETED_ELSEWHERE), kind(deletedElsewhere.id))
        assertEquals(listOf(com.example.otaapplication.cloud.HealthKind.DIFFERENT), kind(editedHere.id))
        assertTrue(report.items.any { it.label == "26270099" })

        assertNotNull(cloud.table("orders")[lost.id], "uploaded again")
        assertNull(cloud.table("buyers")[buyer.id], "catalog records have no compare-and-create RPC")
        assertNotNull(orders.get("44444444-4444-4444-8444-444444444444"))
        assertEquals("Ram Traders", orders.get(stale.id)!!.data.buyer)
        assertNotNull(orders.get(deletedElsewhere.id), "nothing is deleted by the check")
        assertNull(cloud.table("orders")[deletedElsewhere.id], "a deleted record is never sent back up")
        assertEquals("Laptop edit", orders.get(editedHere.id)!!.data.buyer)
        assertEquals(report, engine.status.value.health)
        assertTrue(!engine.healthDue(), "monthly")

        // Kept per data set across restarts; the next check finds only what still needs a look.
        val restarted = SyncEngine(db, kv, auth, PostgrestClient(config, auth), catalog, orders, payments, Numbers(db, kv) { day })
        assertEquals(report.summary(), restarted.status.value.health!!.summary())
        val again = engine.healthCheck()!!
        assertEquals(0, again.uploaded)
        assertEquals(0, again.downloaded)
        assertTrue(again.items.any { it.id == deletedElsewhere.id })
    }

    @Test
    fun healthCheckExpectsArchivedSettledRecordsToLeaveTheCloud() = runBlocking {
        settledGroup("26270001")
        assertNull(engine.sync(maintenance = true).error)
        assertTrue(cloud.table("orders").isEmpty())
        val clean = engine.healthCheck()!!
        assertTrue(clean.items.isEmpty(), clean.items.toString())
        assertEquals(5, clean.cleanedUp)
        assertEquals(0, clean.needsLook)

        // Settled but never archived here, yet gone from the cloud: listed, not uploaded (only open records are).
        val (o, b, a) = settledGroup("26270002")
        assertNull(engine.sync().error)
        listOf("orders" to o, "bills" to b, "payment_advices" to a).forEach { (t, id) -> cloud.table(t).remove(id) }
        cloud.table("order_bills").clear(); cloud.table("advice_lines").clear()
        val report = engine.healthCheck()!!
        assertEquals(5, report.items.size)
        assertTrue(report.items.all { it.kind == com.example.otaapplication.cloud.HealthKind.LOCAL_ONLY })
        assertTrue(cloud.table("orders").isEmpty())
    }

    @Test
    fun healthCheckOfTheTestLoginOnlyReadsTestTables() = runBlocking {
        numbered(order())
        assertNull(engine.sync().error)
        auth.signIn("testuser1@ota.com", "x")
        engine.adoptDataMode("testuser1@ota.com")
        assertNull(engine.status.value.health)
        assertNull(engine.sync().error)
        cloud.put("test_orders", cloudOrder("33333333-3333-4333-8333-333333333333", "T26279001"), at = Instant.now().minusSeconds(3600))
        cloud.requests.clear()
        val report = engine.healthCheck()!!
        assertNull(report.error)
        assertEquals(listOf("33333333-3333-4333-8333-333333333333"), report.items.map { it.id })
        val tables = cloud.requests.filter { it.startsWith("GET /rest/v1/") }.map { it.removePrefix("GET /rest/v1/").substringBefore('?') }.toSet()
        assertTrue(tables.none { it in setOf("orders", "bills", "buyers", "suppliers", "payment_advices", "order_bills", "advice_lines") }, tables.toString())
        assertEquals(1, cloud.table("orders").size, "real cloud rows untouched")

        auth.signIn("shubham@ota.com", "x")
        engine.adoptDataMode("shubham@ota.com")
        assertNull(engine.status.value.health, "each data set has its own report")
    }
}
