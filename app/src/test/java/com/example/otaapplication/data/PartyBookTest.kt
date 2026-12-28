package com.example.otaapplication.data

import com.example.otaapplication.data.PartyBook.OrderState
import com.example.otaapplication.data.PartyBook.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PartyBookTest {
    private fun order(no: String, buyer: String, supplier: String, vararg bills: String, day: Int = 20260401,
                      ids: List<String> = bills.map { "b$it-$supplier" }) =
        PartyBook.Order(no, no, "", day, buyer, supplier, bills.toList(), ids)

    private fun bill(no: String, buyer: String, supplier: String, amount: Double?, settled: Double = 0.0) =
        PartyBook.BillItem(Bill(id = "b$no-$supplier", billNo = no, billDate = LocalDate.of(2026, 4, 2), amount = amount,
            settled = settled, buyer = buyer, supplier = supplier))

    private fun advice(no: String, buyer: String, supplier: String, paid: Double, vararg bills: String) =
        PartyBook.Advice(no, no, LocalDate.of(2026, 5, 1), buyer, supplier, paid, bills.toList())

    private val orders = listOf(
        order("O1", "Ram Textiles\nIndore", "Raymond Ltd", "B1"),
        order("O2", "Ram Textiles Pvt Ltd", "Arvind", "A7"),
        order("O3", "ram textiles", "Raymond Ltd"),
        order("O4", "Ram Textiles", "Raymond Ltd", "OLD9"),
        order("O5", "Shyam Garments", "Raymond Ltd", "B2")
    )
    private val bills = listOf(
        bill("B1", "Ram Textiles", "Raymond Ltd", 1050.0, settled = 400.0),
        bill("A7", "Ram Textiles", "Arvind", 500.0, settled = 500.0),
        // Same number from another supplier: must not be taken for Arvind's A7.
        bill("A7", "Shyam Garments", "Raymond Ltd", 300.0),
        bill("B2", "Shyam Garments", "Raymond Ltd", 200.0)
    )
    private val advices = listOf(
        advice("P1", "Ram Textiles", "Raymond Ltd", 400.0, "B1"),
        advice("P2", "Ram Textiles", "Arvind", 500.0, "A7"),
        advice("P3", "Shyam Garments", "Raymond Ltd", 50.0, "B2")
    )
    private val catalog = mapOf(
        PartyType.BUYER to listOf("Ram Textiles", "Shyam Garments", "Kiran"),
        PartyType.SUPPLIER to listOf("Raymond", "Arvind")
    )

    @Test
    fun tabsShowOpenFirstThenNewestAndCountTheCurrentFilter() {
        val buyer = "Ram Textiles"
        val supplier = "Raymond Ltd"
        val openOld = bill("OPEN1", buyer, supplier, 100.0)
        val openNew = bill("OPEN2", buyer, supplier, 100.0).let {
            it.copy(bill = it.bill.copy(billDate = it.bill.billDate!!.plusDays(1)))
        }
        val paid = bill("PAID", buyer, supplier, 100.0, settled = 100.0).let {
            it.copy(bill = it.bill.copy(billDate = it.bill.billDate!!.plusDays(2)))
        }
        val orderRows = listOf(
            order("Old", buyer, supplier, "OPEN1", day = 20260402),
            order("New", buyer, supplier, "OPEN2", day = 20260403),
            order("Settled", buyer, supplier, "PAID", day = 20260404)
        )
        val adviceRows = listOf(
            advice("P1", buyer, supplier, 10.0, "OPEN1"),
            advice("P2", buyer, supplier, 10.0, "OPEN2").copy(payDate = LocalDate.of(2026, 5, 2)),
            advice("P3", buyer, supplier, 100.0, "PAID").copy(payDate = LocalDate.of(2026, 5, 3))
        )
        val book = PartyBook.build(PartyType.BUYER, buyer, orderRows, listOf(openOld, openNew, paid), adviceRows, catalog)

        assertEquals(Tab.BILLS, book.defaultTab)
        assertEquals(Tab.ORDERS, book.copy(bills = listOf(PartyBook.BillEntry(paid, supplier))).defaultTab)
        assertEquals(listOf("New", "Old", "Settled"), book.forTab(Tab.ORDERS, false).orders.map { it.order.id })
        assertEquals(listOf("OPEN2", "OPEN1", "PAID"), book.forTab(Tab.BILLS, false).bills.map { it.bill.billNo })
        assertEquals(listOf("P2", "P1", "P3"), book.forTab(Tab.ADVICES, false).advices.map { it.advice.id })
        val advicesOnly = book.forTab(Tab.ADVICES, true)
        assertEquals(listOf("P2", "P1"), advicesOnly.advices.map { it.advice.id })
        assertTrue(advicesOnly.bills.isEmpty() && advicesOnly.orders.isEmpty())
        assertEquals(2, book.count(Tab.ADVICES, true))
        assertEquals(0, book.view(false, SearchText.partyKey("Arvind")).count(Tab.ADVICES, false))
    }

    @Test
    fun catalogBuyersSharingWordsKeepTheirOwnBooks() {
        val sajan = "Sajan Shree Aparels"
        val sajanIndia = "Sajan Shree Aparels India Pvt Ltd"
        val catalog = catalog + (PartyType.BUYER to listOf(sajan, sajanIndia))
        val orders = listOf(order("S1", sajan, "Raymond Ltd", "77"), order("S2", "$sajanIndia\nSurat", "Raymond Ltd", "78"))
        val bills = listOf(bill("77", sajan, "Raymond Ltd", 1000.0), bill("78", sajanIndia, "Raymond Ltd", 2500.0, settled = 500.0))
        val advices = listOf(advice("P9", sajanIndia, "Raymond Ltd", 500.0, "78"))

        val short = PartyBook.build(PartyType.BUYER, sajan, orders, bills, advices, catalog)
        assertEquals(listOf("S1"), short.orders.map { it.order.orderNo })
        assertEquals(listOf("77"), short.bills.map { it.bill.billNo })
        assertEquals(emptyList<String>(), short.advices.map { it.advice.adviceNo })
        assertEquals(1000.0, short.outstanding, 0.001)

        val india = PartyBook.build(PartyType.BUYER, sajanIndia, orders, bills, advices, catalog)
        assertEquals(listOf("S2"), india.orders.map { it.order.orderNo })
        assertEquals(listOf("78"), india.bills.map { it.bill.billNo })
        assertEquals(listOf("P9"), india.advices.map { it.advice.adviceNo })
        assertEquals(2000.0, india.outstanding, 0.001)
    }

    @Test
    fun spellingVariantsAndLinkedPartiesStayWithTheRightBuyer() {
        val short = "Sajan Shree Aparels"
        val long = "Sajan Shree Aparels India Pvt Ltd"
        val catalog = catalog + (PartyType.BUYER to listOf(short, long))
        val orders = listOf(
            order("T1", "M/s Sajan Shri Apparels", "Raymond", "B1", ids = listOf("bB1-Raymond")),
            order("T2", "", "Raymond", "B2", ids = listOf("bB2-")),
            order("T3", long, "Raymond"),
            order("T4", "Sajan Shree", "Raymond"),
            order("T5", "Unknown Buyer", "Raymond"),
            order("T6", "Buyer:\nSajan Shree Aparels\u00a0India Pvt Ltd", "Raymond")
        )
        val bills = listOf(
            bill("B1", "", "Raymond", 100.0),
            bill("B2", short, "", 200.0),
            bill("B3", "Sajan Shri Apparels India", "Raymond", 300.0),
            bill("B4", "Sajan Shree", "Raymond", 400.0)
        )

        val shortBook = PartyBook.build(PartyType.BUYER, short, orders, bills, emptyList(), catalog)
        val longBook = PartyBook.build(PartyType.BUYER, long, orders, bills, emptyList(), catalog)
        val unmatched = PartyBook.build(PartyType.BUYER, null, orders, bills, emptyList(), catalog)
        val supplier = PartyBook.build(PartyType.SUPPLIER, "Raymond", orders, bills, emptyList(), catalog)
        assertEquals(setOf("T1", "T2"), shortBook.orders.map { it.order.id }.toSet())
        assertEquals(setOf("B1", "B2"), shortBook.bills.map { it.bill.billNo }.toSet())
        assertEquals(setOf("T3", "T6"), longBook.orders.map { it.order.id }.toSet())
        assertEquals(listOf("B3"), longBook.bills.map { it.bill.billNo })
        assertEquals(setOf("T4", "T5"), unmatched.orders.map { it.order.id }.toSet())
        assertEquals(listOf("B4"), unmatched.bills.map { it.bill.billNo })
        assertEquals(orders.size, supplier.orders.size)
        assertEquals(bills.size, supplier.bills.size)
    }

    @Test
    fun duplicateBillNumbersAndConflictingLinksDoNotGuessTheBuyer() {
        val orders = listOf(
            order("T1", "Ram Textiles", "Raymond", "B1", ids = listOf("bB1-Raymond", "previous-fy")),
            order("T2", "Shyam Garments", "Raymond", "B1", ids = listOf("bB1-Raymond")),
            order("T3", "", "Arvind", "B1", ids = listOf("bB1-Arvind"))
        )
        val previous = bill("B1", "Ram Textiles", "Raymond", 50.0).let {
            it.copy(bill = it.bill.copy(id = "previous-fy", billDate = LocalDate.of(2026, 3, 31)))
        }
        val bills = listOf(bill("B1", "", "Raymond", 100.0), bill("B1", "Kiran", "Arvind", 200.0), previous)
        val unmatched = PartyBook.build(PartyType.BUYER, null, orders, bills, emptyList(), catalog)
        val ram = PartyBook.build(PartyType.BUYER, "Ram Textiles", orders, bills, emptyList(), catalog)
        val kiran = PartyBook.build(PartyType.BUYER, "Kiran", orders, bills, emptyList(), catalog)

        assertEquals("bB1-Raymond", unmatched.bills.single().bill.id)
        assertEquals("previous-fy", ram.bills.single().bill.id)
        assertEquals(setOf("previous-fy", "bB1-Raymond"), ram.orders.single().bills.map { it.id }.toSet())
        assertEquals("T3", kiran.orders.single().order.id)
        assertEquals("bB1-Arvind", kiran.bills.single().bill.id)
    }

    @Test
    fun duplicateCatalogNamesAndTiedTyposStayUnmatched() {
        val catalog = catalog + (PartyType.BUYER to listOf("Bansal Fabrics", "Bansal Fabric", "Kapoor", "KAPOOR"))
        val orders = listOf(order("T1", "Bansal Fabrick", "Raymond"), order("T2", "Kapoor", "Raymond"))
        val unmatched = PartyBook.build(PartyType.BUYER, null, orders, emptyList(), emptyList(), catalog)
        assertEquals(setOf("T1", "T2"), unmatched.orders.map { it.order.id }.toSet())
    }

    @Test
    fun buyerBookShowsEachOrderWithItsBillStatus() {
        val book = PartyBook.build(PartyType.BUYER, "Ram Textiles", orders, bills, advices, catalog)
        val states = book.orders.associate { it.order.orderNo to it.state }
        assertEquals(
            mapOf("O1" to OrderState.PARTLY_PAID, "O2" to OrderState.PAID, "O3" to OrderState.UNBILLED, "O4" to OrderState.BILLED),
            states
        )
        assertEquals(500.0, book.orders.first { it.order.orderNo == "O2" }.bills.single().amount!!, 0.0)
        assertEquals(listOf("P1", "P2"), book.advices.map { it.advice.adviceNo }.sorted())
    }

    @Test
    fun summaryCountsWhatIsStillDue() {
        val book = PartyBook.build(PartyType.BUYER, "Ram Textiles", orders, bills, advices, catalog)
        assertEquals(650.0, book.outstanding, 0.001)
        assertEquals(1, book.openBills)
        assertEquals(1, book.unbilledOrders)
        assertEquals(900.0, book.received, 0.001)
    }

    @Test
    fun openOnlyHidesSettledRecords() {
        val open = PartyBook.build(PartyType.BUYER, "Ram Textiles", orders, bills, advices, catalog).view(openOnly = true)
        assertEquals(listOf("O1", "O3"), open.orders.map { it.order.orderNo }.sorted())
        assertEquals(listOf("B1"), open.bills.map { it.bill.billNo })
        assertEquals(listOf("P1"), open.advices.map { it.advice.adviceNo })
        // Summary of the whole book is unchanged by the view of bills that are still open.
        assertEquals(650.0, open.outstanding, 0.001)
    }

    @Test
    fun supplierBookGroupsByBuyer() {
        val book = PartyBook.build(PartyType.SUPPLIER, "Raymond", orders, bills, advices, catalog)
        assertEquals(listOf("Ram Textiles", "Shyam Garments"), book.counterparties.map { it.name })
        assertEquals(500.0, book.counterparties[1].outstanding, 0.001)
        assertEquals(2, book.counterparties[1].openBills)
        val shyam = book.view(openOnly = false, counterparty = SearchText.partyKey("Shyam Garments"))
        assertEquals(listOf("O5"), shyam.orders.map { it.order.orderNo })
        assertEquals(listOf("A7", "B2"), shyam.bills.map { it.bill.billNo }.sorted())
        assertTrue(shyam.advices.single().open)
        assertEquals(500.0, shyam.outstanding, 0.001)
    }

    @Test
    fun billWithoutAmountIsOpenButAddsNothingDue() {
        val book = PartyBook.build(PartyType.BUYER, "Kiran", listOf(order("O9", "Kiran", "Arvind", "N1")),
            listOf(bill("N1", "Kiran", "Arvind", null)), emptyList(), catalog)
        assertEquals(OrderState.BILL_DUE, book.orders.single().state)
        assertEquals(1, book.openBills)
        assertEquals(1, book.noAmountBills)
        assertEquals(0.0, book.outstanding, 0.0)
    }
}
