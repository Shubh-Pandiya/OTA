package com.ota.desktop

import com.example.otaapplication.AdviceNumber
import com.example.otaapplication.OrderFormData
import com.example.otaapplication.OrderItem
import com.example.otaapplication.OrderNumber
import com.example.otaapplication.data.AdviceDraft
import com.example.otaapplication.data.BalanceSide
import com.example.otaapplication.data.BillDetails
import com.example.otaapplication.data.BillValue
import com.example.otaapplication.data.LineAmounts
import com.example.otaapplication.data.PaymentMode
import com.example.otaapplication.data.PaymentStatus
import com.example.otaapplication.data.RemoteRow
import com.example.otaapplication.data.SearchKind
import com.ota.desktop.data.AdviceFilter
import com.ota.desktop.data.DesktopSearch
import com.ota.desktop.data.LocalSyncTable
import com.ota.desktop.data.Numbers
import com.ota.desktop.data.OrderFilter
import com.ota.desktop.data.OrderStore
import com.ota.desktop.data.PaymentStore
import com.ota.desktop.db.Kv
import com.ota.desktop.db.Db
import com.ota.desktop.db.one
import com.ota.desktop.db.update
import java.time.LocalDate
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StoresTest {
    private val day = LocalDate.of(2026, 11, 10)
    private lateinit var db: com.ota.desktop.db.Db
    private lateinit var numbers: Numbers
    private lateinit var orders: OrderStore
    private lateinit var payments: PaymentStore

    @BeforeTest
    fun setUp() {
        db = TestDb.fresh()
        numbers = Numbers(db, Kv(db)) { day }
        orders = OrderStore(db)
        payments = PaymentStore(db)
    }

    private fun order(buyer: String = "Ram Traders\nSurat", supplier: String = "Shiv Mills", qty: String = "100") = OrderFormData(
        date = "10-11-2026", buyer = buyer, supplier = supplier,
        items = listOf(OrderItem("1", "Cotton shirting", qty, "120", "M"), OrderItem("2", "Suiting", "5", "900", "T"))
    )

    private var serial = 0
    private fun numbered(data: OrderFormData = order()) = orders.create(data, OrderNumber.formatFy(day, ++serial))

    @Test
    fun globalSearchReadsOnlyTheCurrentSchemaAndReturnsRecordIds() {
        val production = numbered(order(buyer = "Production Textiles"))
        db.schema = Db.TEST
        val test = orders.create(order(buyer = "Demo Traders"), "T26270001")
        val bill = orders.saveBill(null, "B/210", BillDetails(billDate = day, amount = 1200.0, lrNo = "LR-18",
            transport = "Demo Carrier", buyer = "Demo Traders", supplier = "Shiv Mills"), listOf(test.id))
        val advice = payments.save(AdviceDraft(payDate = day, buyer = "Demo Traders", supplier = "Shiv Mills",
            mode = PaymentMode.CHEQUE, reference = "CHQ0772", balanceAmount = null, balanceSide = null, remarks = "",
            lines = listOf(bill.id to LineAmounts(paid = 835.50))), "T26270002")
        val search = DesktopSearch(db)
        assertFailsWith<IllegalStateException> { search.load(Db.PRODUCTION) }
        val testIndex = search.load(Db.TEST)
        assertTrue(testIndex.find("production").isEmpty())
        assertEquals(test.id, testIndex.find("cotton").getValue(SearchKind.ORDER).single().id)
        assertEquals(bill.id, testIndex.find("LR-18 Carrier").getValue(SearchKind.BILL).single().id)
        assertEquals(advice.id, testIndex.find("0772 835.50").getValue(SearchKind.ADVICE).single().id)
        payments.delete(advice.id)
        assertTrue(search.load(Db.TEST).find("0772").isEmpty())

        db.schema = Db.PRODUCTION
        assertFailsWith<IllegalStateException> { search.load(Db.TEST) }
        val real = search.load(Db.PRODUCTION)
        assertEquals(production.id, real.find("production").getValue(SearchKind.ORDER).single().id)
        assertTrue(real.find("demo traders").isEmpty())
        assertTrue(real.find("LR-18").isEmpty())
    }

    @Test
    fun ordersKeepTheirFyNumberOrWaitForOne() {
        val a = numbered()
        val b = numbered()
        assertEquals("26270001", a.orderNo)
        assertEquals("26270002", b.orderNo)
        assertFailsWith<IllegalArgumentException> { orders.create(order(), "26270001") }
        val p1 = orders.create(order(), "")
        val p2 = orders.create(order(), "")
        assertTrue(OrderNumber.isPending(p1.orderNo) && OrderNumber.isPending(p2.orderNo))
        assertEquals(listOf("M", "T"), a.data.items.map { it.unit })
        assertEquals(day, a.day)

        assertEquals(4, orders.list(OrderFilter(buyer = "ram traders")).size)
        assertEquals(1, orders.list(OrderFilter(text = "26270002")).size)
        assertEquals(4, orders.list(OrderFilter(text = "suiting")).size)

        // A pending order can't get a bill until it has its number.
        assertFailsWith<IllegalArgumentException> { orders.attachBill(listOf(p1.id), "X1") }
        // Both were saved in the same millisecond, so their order is not defined.
        assertEquals(setOf(p1.id, p2.id), orders.numberPending().map { it.first }.toSet())
        assertTrue(orders.assignNumber(p1.id, "26270003"))
        assertFalse(orders.assignNumber(p1.id, "26270004"), "a number is given once")
        assertEquals("26270003", orders.get(p1.id)!!.orderNo)
        orders.attachBill(listOf(p1.id), "X1")

        orders.update(a.id, a.data.copy(remarks = "urgent"))
        assertEquals("urgent", orders.get(a.id)!!.data.remarks)
        assertEquals("26270001", orders.get(a.id)!!.orderNo)
        orders.delete(b.id)
        assertNull(orders.get(b.id))
    }

    @Test
    fun standaloneBillsCarryTheirOwnPartiesAndLines() {
        val lines = listOf(OrderItem("1", "Cotton shirting", "25", "120", "M"), OrderItem("2", "Suiting", "1", "900", "T"))
        assertFailsWith<IllegalArgumentException> { orders.saveBill(null, "SB-1", BillDetails(amount = 3900.0), emptyList()) }
        val bill = orders.saveBill(null, " sb-1 ", BillDetails(amount = 3900.0, items = lines, buyer = "Ram Traders\nSurat", supplier = "Shiv Mills"), emptyList())
        assertEquals("sb-1", bill.billNo)
        assertEquals(0, bill.orderCount)
        assertEquals("Ram Traders\nSurat", bill.buyer)
        assertEquals(lines.map { it.copy(key = 0L) }, bill.items.map { it.copy(key = 0L) })
        assertFailsWith<IllegalArgumentException>("numbers stay unique per supplier") {
            orders.saveBill(null, " SB-1", BillDetails(buyer = "x", supplier = "Shiv Mills"), emptyList())
        }

        // Paid through an advice even with no orders; listed with its own parties.
        val pair = payments.pairBills("ram traders", "Shiv Mills")
        assertEquals(listOf("sb-1"), pair.map { it.bill.billNo })
        assertEquals("Ram Traders", payments.bills(com.ota.desktop.data.BillFilter(text = "shirting")).single().buyer)

        // Edit: link an order; the stored parties stay.
        val o = numbered()
        val edited = orders.saveBill(bill.id, "ignored", BillDetails(amount = 4000.0, items = lines, buyer = "Ram Traders\nSurat", supplier = "Shiv Mills"), listOf(o.id))
        assertEquals(4000.0, edited.amount)
        assertEquals(1, edited.orderCount)
        assertEquals("sb-1", edited.billNo)
        // Detaching its only order doesn't retire a bill with parties.
        orders.detachBill(o.id, bill.id)
        assertNotNull(orders.bill(bill.id))

        // Claim counts towards settled; a bill on an advice can't be deleted.
        val adv = payments.save(
            AdviceDraft(
                payDate = day, buyer = "Ram Traders", supplier = "Shiv Mills", mode = PaymentMode.CASH, reference = "", balanceAmount = null,
                balanceSide = null, remarks = "", lines = listOf(bill.id to LineAmounts(paid = 3800.0, claim = 200.0, claimNote = "shade variation"))
            ),
            "26270001"
        )
        assertEquals(4000.0, orders.bill(bill.id)!!.settled)
        assertEquals(PaymentStatus.PAID, orders.bill(bill.id)!!.status)
        assertEquals("shade variation", payments.advice(adv.id)!!.lines.single().amounts.claimNote)
        assertFailsWith<IllegalArgumentException> { orders.deleteBill(bill.id) }
        payments.delete(adv.id)
        orders.deleteBill(bill.id)
        assertNull(orders.billByNumber("SB-1"))
        assertTrue(payments.bills().none { it.bill.id == bill.id })
        // Its number is free again.
        assertNotNull(orders.saveBill(null, "SB-1", BillDetails(buyer = "a", supplier = "b"), emptyList()))
    }

    @Test
    fun othersSettlesAnOlderBillAndImagesStayWithTheAdvice() {
        val bill = orders.saveBill(null, "INV-101", BillDetails(billDate = day.minusDays(60), amount = 4000.0, buyer = "Ram Traders", supplier = "Shiv Mills"), emptyList())
        fun draft(date: LocalDate, amounts: LineAmounts, images: List<String> = emptyList()) = AdviceDraft(
            payDate = date, buyer = "Ram Traders", supplier = "Shiv Mills", mode = PaymentMode.CHEQUE, reference = "", balanceAmount = null,
            balanceSide = null, remarks = "", lines = listOf(bill.id to amounts), images = images
        )
        val first = payments.save(draft(day.minusDays(30), LineAmounts(paid = 3877.0)), "26270001")
        assertEquals(123.0, orders.bill(bill.id)!!.let { it.amount!! - it.settled }, 0.001)
        // An advice still waiting for its number counts as the latest of its day, never as earlier.
        val pending = payments.save(draft(day.minusDays(30), LineAmounts(other = 23.0)), "")
        assertEquals(0.0, payments.advice(first.id)!!.lines.single().earlier, 0.001)
        assertEquals(3877.0, payments.advice(pending.id)!!.lines.single().earlier, 0.001)
        payments.delete(pending.id)

        // The short payment is settled later as "Others" on a new advice, with a picture picked before saving.
        val key = com.ota.desktop.data.AdviceImages.newDraftKey()
        val photo = java.awt.image.BufferedImage(40, 20, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val picked = java.io.File.createTempFile("cheque", ".png").apply { deleteOnExit(); javax.imageio.ImageIO.write(photo, "png", this) }
        val image = com.ota.desktop.data.AdviceImages.import(key, picked)
        val later = payments.save(draft(day, LineAmounts(other = 123.0, otherNote = LineAmounts.OLDER_BILL_NOTE), listOf(image)), "26270002", imageDraftKey = key)
        assertEquals(PaymentStatus.PAID, orders.bill(bill.id)!!.status)
        val line = payments.advice(later.id)!!.lines.single()
        assertEquals(123.0, line.amounts.other)
        assertEquals("Older bill settlement", line.amounts.otherNote)
        assertEquals(3877.0, line.earlier, 0.001)
        assertTrue(line.olderBill)
        assertFalse(payments.advice(first.id)!!.lines.single().olderBill)
        assertEquals(listOf(image), payments.advice(later.id)!!.images)
        assertTrue(com.ota.desktop.data.AdviceImages.file(later.id, image).isFile)
        assertFalse(com.ota.desktop.data.AdviceImages.dir(key).exists())

        // Removing the image on edit drops its file; deleting the advice reopens the balance.
        payments.save(draft(day, LineAmounts(other = 123.0)).copy(id = later.id), "26270002")
        assertFalse(com.ota.desktop.data.AdviceImages.dir(later.id).exists())
        payments.delete(later.id)
        assertEquals(123.0, orders.bill(bill.id)!!.let { it.amount!! - it.settled }, 0.001)
    }

    @Test
    fun billNumbersBelongToTheSupplierAndFinancialYear() {
        val shiv = numbered()
        val arvind = numbered(order(supplier = "Arvind Ltd"))
        // Same number and date, even the same buyer: two suppliers, two bills.
        val a = orders.attachBill(listOf(shiv.id), "123", BillDetails(billDate = day, amount = 100.0))
        val b = orders.attachBill(listOf(arvind.id), "123", BillDetails(billDate = day, amount = 200.0))
        assertTrue(a.id != b.id)
        assertEquals(100.0, orders.bill(a.id)!!.amount)
        assertEquals(200.0, orders.bill(b.id)!!.amount)
        assertEquals(a.id, orders.billByNumber("123", "Shiv Mills", day)!!.id)
        assertEquals(b.id, orders.billByNumber("123", "Arvind Ltd", day)!!.id)
        // Another order of the same supplier joins its bill; the suffix on the name doesn't matter.
        val shiv2 = numbered(order(supplier = "M/s. Shiv Mills"))
        assertEquals(a.id, orders.attachBill(listOf(shiv2.id), "123", BillDetails(billDate = day)).id)
        assertEquals(2, orders.bill(a.id)!!.orderCount)
        // Typing the same supplier's bill again is refused; another supplier's is fine.
        assertFailsWith<IllegalArgumentException> { orders.saveBill(null, "123", BillDetails(billDate = day, buyer = "x", supplier = "Shiv Mills"), emptyList()) }
        val c = orders.saveBill(null, "123", BillDetails(billDate = day, buyer = "x", supplier = "Laxmi Fabrics"), emptyList())
        assertEquals(3, setOf(a.id, b.id, c.id).size)
        // Numbering restarts in April: next year's 123 is a new bill.
        val next = orders.saveBill(null, "123", BillDetails(billDate = day.plusYears(1), buyer = "x", supplier = "Shiv Mills"), emptyList())
        assertTrue(next.id != a.id)
        assertEquals(com.example.otaapplication.data.SyncIds.bill("123", "Shiv Mills", day), a.id)
    }

    @Test
    fun billsMadeBeforeTheSupplierRuleKeepTheirIds() {
        val o = numbered()
        val legacy = com.example.otaapplication.data.SyncIds.legacyBill("77")
        db.tx { c ->
            c.update("insert into bills (id, bill_no, bill_key, amount, supplier, buyer) values (?::uuid, '77', '77', 500, '', '')", legacy)
        }
        // The old bill has no supplier, so the order joins it instead of making a second "77".
        val joined = orders.attachBill(listOf(o.id), "77", BillDetails(billDate = day))
        assertEquals(legacy, joined.id)
        assertEquals(1, orders.bill(legacy)!!.orderCount)
    }

    @Test
    fun billsAttachToManyOrdersAndRetireWhenOrphaned() {
        val a = numbered()
        val b = numbered()
        val bill = orders.attachBill(listOf(a.id, b.id), " inv  77 ", BillDetails(amount = 1000.0, lrNo = "LR9"))
        assertEquals("inv 77", bill.billNo)
        assertEquals(2, bill.orderCount)
        assertEquals(1000.0, bill.amount)
        assertEquals(listOf("inv 77"), orders.get(a.id)!!.billNos)

        // Same number again (any case/spacing) reuses the bill; only given details change.
        val again = orders.attachBill(listOf(a.id), "INV 77", BillDetails(billDate = day))
        assertEquals(bill.id, again.id)
        assertEquals(1000.0, again.amount)
        assertEquals(day, again.billDate)
        assertEquals(2, orders.ordersForBill(bill.id).size)

        orders.detachBill(a.id, bill.id)
        assertNotNull(orders.bill(bill.id))
        assertEquals(1, orders.bill(bill.id)!!.orderCount)
        orders.detachBill(b.id, bill.id)
        assertNull(orders.billByNumber("inv 77"))

        // Re-attaching revives the same bill and link ids.
        val revived = orders.attachBill(listOf(a.id), "Inv 77")
        assertEquals(bill.id, revived.id)
        assertEquals(1, revived.orderCount)
    }

    @Test
    fun adviceBillPickerForgivesCityAndSuffixAndListsEveryAdviceOfABill() {
        // Orders typed with the city on the name line; the advice picks catalog names.
        val a = numbered(order(buyer = "Shyam Garments Surat", supplier = "Arvind Ahmedabad"))
        val b = numbered(order(buyer = "M/s. Shyam Garments", supplier = "Arvind Ltd"))
        val other = numbered(order(buyer = "Shyam Textiles", supplier = "Arvind"))
        val b1 = orders.attachBill(listOf(a.id), "AR-1", BillDetails(amount = 1000.0))
        val b2 = orders.attachBill(listOf(b.id), "AR-2", BillDetails(amount = 400.0))
        orders.attachBill(listOf(other.id), "ST-1", BillDetails(amount = 300.0))

        val pair = payments.pairBills("Shyam Garments", "Arvind")
        assertEquals(listOf("AR-1", "AR-2"), pair.map { it.bill.billNo }.sorted())
        assertTrue(pair.none { it.exactParties })
        assertEquals("Shyam Garments Surat", pair.single { it.bill.billNo == "AR-1" }.buyer)

        // Two bills on one advice, then a second advice on a partly paid bill.
        val draft = AdviceDraft(
            payDate = day, buyer = "Shyam Garments", supplier = "Arvind", mode = PaymentMode.CASH, reference = "",
            balanceAmount = null, balanceSide = null, remarks = "",
            lines = listOf(b1.id to LineAmounts(paid = 600.0), b2.id to LineAmounts(paid = 400.0))
        )
        val first = payments.save(draft, "26270001")
        assertEquals(400.0, payments.pairBills("Shyam Garments", "Arvind").single { it.bill.billNo == "AR-1" }.balanceBefore)
        assertFalse(payments.pairBills("Shyam Garments", "Arvind").single { it.bill.billNo == "AR-2" }.due)
        val second = payments.save(draft.copy(lines = listOf(b1.id to LineAmounts(paid = 400.0))), "26270002")
        assertEquals(listOf(first.id, second.id), payments.advicesForBill(b1.id).map { it.adviceId })
        assertEquals(PaymentStatus.PAID, orders.bill(b1.id)!!.status)

        // Search all unpaid bills: only ST-1 is still due, with its own parties for the "names differ" note.
        val unpaid = payments.unpaidBills()
        assertEquals(listOf("ST-1"), unpaid.map { it.bill.billNo })
        assertEquals("Shyam Textiles" to "Arvind", unpaid.single().buyer to unpaid.single().supplier)
        assertEquals("Arvind Ahmedabad", payments.pairBill(b1.id)!!.supplier)
    }

    @Test
    fun catalogBuyersSharingWordsStayApartInAdvicePicker() {
        val catalog = com.ota.desktop.data.CatalogStore(db)
        try {
            catalog.save(com.example.otaapplication.data.Party(type = com.example.otaapplication.data.PartyType.BUYER, name = "Sajan Shree Aparels"))
            val short = numbered(order(buyer = "Sajan Shree Aparels", supplier = "Arvind"))
            val india = numbered(order(buyer = "Sajan Shree Aparels India Pvt Ltd\nSurat", supplier = "Arvind"))
            orders.attachBill(listOf(short.id), "S-1", BillDetails(amount = 100.0))
            orders.attachBill(listOf(india.id), "S-2", BillDetails(amount = 200.0))
            // With only the short name in the catalog, the longer name is taken for it, as before.
            assertEquals(listOf("S-1", "S-2"), payments.pairBills("Sajan Shree Aparels", "Arvind").map { it.bill.billNo }.sorted())

            // Once both are catalog buyers they never share bills.
            catalog.save(com.example.otaapplication.data.Party(type = com.example.otaapplication.data.PartyType.BUYER, name = "Sajan Shree Aparels India Pvt Ltd"))
            assertEquals(listOf("S-1"), payments.pairBills("Sajan Shree Aparels", "Arvind").map { it.bill.billNo })
            assertEquals(listOf("S-2"), payments.pairBills("Sajan Shree Aparels India Pvt Ltd", "Arvind").map { it.bill.billNo })
        } finally {
            com.example.otaapplication.data.PartyMatch.useCatalog(null)
        }
    }

    @Test
    fun billTransportIsSavedSuggestedAndSearchable() {
        val o = numbered()
        val b = orders.attachBill(listOf(o.id), "TR-1", BillDetails(amount = 100.0, transport = "VRL Logistics"))
        orders.saveBill(null, "TR-2", BillDetails(amount = 50.0, buyer = "Ram Traders", supplier = "Shiv Mills", transport = " vrl logistics "), emptyList())
        orders.saveBill(null, "TR-3", BillDetails(amount = 50.0, buyer = "Ram Traders", supplier = "Shiv Mills", transport = "Patel Roadways"), emptyList())
        assertEquals("VRL Logistics", orders.bill(b.id)!!.transport)
        assertEquals("vrl logistics", orders.transports("").first()) // one entry per company, latest spelling
        assertEquals(2, orders.transports("").size)
        assertEquals(listOf("Patel Roadways"), orders.transports("road"))
        assertEquals(listOf("TR-3"), payments.bills(com.ota.desktop.data.BillFilter(text = "patel")).map { it.bill.billNo })
        // The full bill editor saves every field, so clearing Transport clears it.
        orders.saveBill(b.id, "TR-1", BillDetails(amount = 120.0), listOf(o.id))
        assertEquals("", orders.bill(b.id)!!.transport)
    }

    @Test
    fun advicesSettleBillsAndAreSearchable() {
        val a = numbered()
        val other = numbered(order(buyer = "Other Buyer"))
        val bill = orders.attachBill(listOf(a.id), "B1", BillDetails(amount = 1000.0))
        orders.attachBill(listOf(other.id), "B2", BillDetails(amount = 500.0))

        val pair = payments.pairBills("Ram Traders", "shiv  mills")
        assertEquals(listOf("B1"), pair.map { it.bill.billNo })
        assertFalse(pair.single().mixedParties)

        val draft = AdviceDraft(
            payDate = day, buyer = "Ram Traders\nSurat", supplier = "Shiv Mills", mode = PaymentMode.CHEQUE, reference = " 004512 ",
            balanceAmount = 200.0, balanceSide = BalanceSide.DR, remarks = "",
            lines = listOf(bill.id to LineAmounts(paid = 700.0, cdPercent = 2.0, cdAmount = 20.0, goodsReturn = 30.0))
        )
        val adv = payments.save(draft, "26270001")
        assertEquals("26270001", adv.adviceNo)
        assertEquals("PA-26270001", AdviceNumber.display(adv.adviceNo))
        assertEquals("Ram Traders", adv.buyer)
        assertEquals("004512", adv.reference)
        val settled = orders.bill(bill.id)!!
        assertEquals(750.0, settled.settled)
        assertEquals(PaymentStatus.PARTLY_PAID, settled.status)
        assertEquals(1, payments.advicesForBill(bill.id).size)

        assertEquals(1, payments.search(AdviceFilter(text = "b1")).size)
        assertEquals(1, payments.search(AdviceFilter(text = "004512")).size)
        assertEquals(0, payments.search(AdviceFilter(text = "zzz")).size)
        assertEquals(1, payments.search(AdviceFilter(text = "pa-26270001")).size)
        assertEquals(1, payments.search(AdviceFilter(text = "26270001")).size)

        // Editing the advice: settledElsewhere excludes it, a second advice settles the rest.
        assertEquals(0.0, payments.pairBills("Ram Traders", "Shiv Mills", adv.id).single().settledElsewhere)
        val second = payments.save(draft.copy(lines = listOf(bill.id to LineAmounts(paid = 250.0))), "26270002")
        assertEquals("26270002", second.adviceNo)
        assertFailsWith<IllegalArgumentException> { payments.save(draft.copy(id = null), "26270002") }
        assertEquals(PaymentStatus.PAID, orders.bill(bill.id)!!.status)
        assertEquals(1, payments.bills().count { it.bill.status == PaymentStatus.PAID })

        assertTrue(payments.delete(second.id))
        assertEquals(PaymentStatus.PARTLY_PAID, orders.bill(bill.id)!!.status)
        assertEquals("Ram Traders", payments.bills(com.ota.desktop.data.BillFilter(text = "b1")).single().buyer)
    }

    @Test
    fun pulledRowsMergeAndArchiveOnlyCloudVersions() {
        val t = LocalSyncTable.BILLS
        val id = "6b7f8f8c-0a42-4a7e-9d1b-1a2b3c4d5e6f"
        val v1 = RemoteRow(id, BillValue("X1", "2026-11-01", 10.0), false, 1000, "2026-11-10T10:00:00.000001+00:00")
        assertEquals(1, t.applyPulled(db, listOf(v1)))
        assertEquals(0, t.applyPulled(db, listOf(v1)), "unchanged row is a no-op")
        assertEquals(listOf(id to v1.serverUpdatedAt), t.toArchive(db, 10))
        t.markArchived(db, t.toArchive(db, 10))
        assertTrue(t.toArchive(db, 10).isEmpty())

        // A newer local edit wins over an older cloud version and blocks archiving until pushed.
        orders.saveBill(id, "X1", BillDetails(amount = 20.0, buyer = "B", supplier = "S"), emptyList())
        assertEquals(0, t.applyPulled(db, listOf(v1.copy(clientUpdatedAt = 999, serverUpdatedAt = "2026-11-10T11:00:00+00:00"))))
        assertEquals(20.0, orders.bill(id)!!.amount)
        assertTrue(t.toArchive(db, 10).isEmpty())
        val pending = t.pending(db, 10)
        assertEquals(1, pending.size)
        t.markPushed(db, pending)
        assertEquals(0, db.read { c -> t.pendingCount(c) })
        assertTrue(t.toArchive(db, 10).isEmpty(), "pushed version is archived only after it is pulled back")

        // The GST % travels both ways (null stays null for bills entered before it was recorded).
        assertNull(orders.bill(id)!!.gstPercent)
        val gst = RemoteRow(id, BillValue("X1", "2026-11-01", 10.5, gstPercent = 5.0), false, System.currentTimeMillis(), "2026-11-10T11:10:00+00:00")
        assertEquals(1, t.applyPulled(db, listOf(gst)))
        assertEquals(5.0, orders.bill(id)!!.gstPercent)
        orders.saveBill(id, "X1", BillDetails(amount = 20.0, buyer = "B", supplier = "S", gstPercent = 5.0), emptyList())
        assertEquals(5.0, t.pending(db, 10).single().value.gstPercent)
        t.markPushed(db, t.pending(db, 10))

        // Discount lines travel both ways too.
        val less = listOf(com.example.otaapplication.data.BillDiscount(com.example.otaapplication.data.DiscountKind.OTHER, null, 2.0, "Short length"))
        assertEquals(1, t.applyPulled(db, listOf(RemoteRow(id, BillValue("X1", "2026-11-01", 20.0, gstPercent = 5.0, discounts = less), false, System.currentTimeMillis(), "2026-11-10T11:20:00+00:00"))))
        assertEquals(less, orders.bill(id)!!.discounts)
        orders.saveBill(id, "X1", BillDetails(amount = 20.0, buyer = "B", supplier = "S", gstPercent = 5.0, discounts = less), emptyList())
        assertEquals(less, t.pending(db, 10).single().value.discounts)
        t.markPushed(db, t.pending(db, 10))

        // A deleted row from an app before hard deletes removes the local row; an older one does not.
        val stale = v1.copy(deleted = true, clientUpdatedAt = 1, serverUpdatedAt = "2026-11-10T11:30:00+00:00")
        assertEquals(0, t.applyPulled(db, listOf(stale)))
        assertEquals(20.0, orders.bill(id)!!.amount)
        val dead = v1.copy(deleted = true, clientUpdatedAt = System.currentTimeMillis() + 10_000, serverUpdatedAt = "2026-11-10T12:00:00+00:00")
        assertEquals(1, t.applyPulled(db, listOf(dead)))
        assertNull(orders.bill(id))
        assertEquals(0, t.applyPulled(db, listOf(dead)), "never stored again")
        assertNull(orders.bill(id))
    }

    @Test
    fun historyFileCarriesEveryRecordAndNeedsItsCode() {
        val o = numbered()
        orders.attachBill(listOf(o.id), "B-7", BillDetails(amount = 500.0))
        val bill = orders.billsForOrder(o.id).single()
        val advice = payments.save(AdviceDraft(payDate = day, buyer = "Ram Traders", supplier = "Shiv Mills", mode = PaymentMode.ONLINE,
            reference = "", balanceAmount = null, balanceSide = null, remarks = "", lines = listOf(bill.id to LineAmounts(paid = 500.0))), "26270001")
        val file = kotlin.io.path.createTempFile(suffix = ".otah").toFile()
        try {
            val result = com.ota.desktop.data.HistoryExport.write(db, file, testData = false)
            assertEquals(5, result.rows)
            val history = file.inputStream().use { com.example.otaapplication.data.HistoryTransfer.read(it, result.code) }
            assertFalse(history.testData)
            assertEquals(listOf(o.id), history.tables.getValue("orders").map { it.getString("id") })
            assertEquals(listOf(bill.id), history.tables.getValue("bills").map { it.getString("id") })
            assertEquals(listOf(advice.id), history.tables.getValue("payment_advices").map { it.getString("id") })
            assertEquals(bill.id, history.tables.getValue("advice_lines").single().getString("bill_id"))
            assertEquals(1, history.tables.getValue("order_bills").size)
            val wrong = com.example.otaapplication.data.HistoryTransfer.newCode()
            assertFailsWith<java.io.IOException> { file.inputStream().use { com.example.otaapplication.data.HistoryTransfer.read(it, wrong) } }
            assertFailsWith<java.io.IOException> { "not a history file".byteInputStream().use { com.example.otaapplication.data.HistoryTransfer.read(it, result.code) } }
        } finally {
            file.delete()
        }
    }
}
