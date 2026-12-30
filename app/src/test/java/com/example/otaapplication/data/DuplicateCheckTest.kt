package com.example.otaapplication.data

import com.example.otaapplication.OrderFormData
import com.example.otaapplication.OrderItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class DuplicateCheckTest {
    private val sajan = "Sajan Shree Aparels"
    private val sajanIndia = "Sajan Shree Aparels India Pvt Ltd"

    @After
    fun noCatalog() = PartyMatch.useCatalog(null)

    private fun order(buyer: String, supplier: String, date: String, vararg items: OrderItem) =
        OrderFormData(date = date, buyer = buyer, supplier = supplier, items = items.toList())

    @Test
    fun orderWithSamePartiesDateAndTotalsMatchesEvenWhenRetyped() {
        val saved = DuplicateCheck.SavedOrder("o1", "OTA/1", order("Ram Textiles\nSurat", "Raymond Ltd", "04-05-2026", OrderItem(particulars = "Shirting", quantity = "100", rate = "50", unit = "M")))
        val new = order("ram textiles", "M/s Raymond", "04-05-2026", OrderItem(particulars = "shirting fabric", quantity = "100", rate = "50.00", unit = "M"))

        assertEquals(listOf("o1"), DuplicateCheck.orders(new, listOf(saved)).map { it.id })
        assertTrue(DuplicateCheck.orders(new.copy(date = "05-05-2026"), listOf(saved)).isEmpty())
        assertTrue(DuplicateCheck.orders(new.copy(items = listOf(OrderItem(quantity = "100", rate = "51", unit = "M"))), listOf(saved)).isEmpty())
    }

    @Test
    fun separateCatalogPartiesNeverCountAsTheSame() {
        PartyMatch.useCatalog { if (it == PartyType.SUPPLIER) listOf(sajan, sajanIndia) else emptyList() }
        val item = OrderItem(quantity = "10", rate = "5")
        val saved = DuplicateCheck.SavedOrder("o1", "OTA/1", order("Ram", sajan, "04-05-2026", item))
        assertTrue(DuplicateCheck.orders(order("Ram", sajanIndia, "04-05-2026", item), listOf(saved)).isEmpty())

        val day = LocalDate.of(2026, 5, 4)
        val bill = DuplicateCheck.SavedBill("b1", "101", sajan, day, 5250.0)
        assertTrue(DuplicateCheck.bills("102", sajanIndia, day, 5250.0, listOf(bill)).isEmpty())
        assertEquals(1, DuplicateCheck.bills("102", "$sajan\nSurat", day, 5250.0, listOf(bill)).size)
    }

    @Test
    fun billsMatchOnDateAndAmountOrOnNumberInAnotherYear() {
        val march = LocalDate.of(2026, 3, 31)
        val april = LocalDate.of(2026, 4, 1)
        val saved = listOf(DuplicateCheck.SavedBill("b1", "INV 7", "Raymond", march, 1000.0))

        assertEquals("Same supplier, date and amount", DuplicateCheck.bills("INV 8", "Raymond", march, 1000.0, saved).single().reason)
        assertTrue(DuplicateCheck.bills("INV 8", "Raymond", march, 1200.0, saved).isEmpty())
        assertEquals("31-03-2026 · Raymond · ₹1,000.00", DuplicateCheck.bills("INV 8", "Raymond", march, 1000.0, saved).single().detail)
        // The same number on April 1 is a new financial year: a different bill, but worth a look.
        assertTrue(DuplicateCheck.bills("inv  7", "Raymond", april, 99.0, saved).single().reason.startsWith("Same supplier and bill number"))
        assertTrue(DuplicateCheck.bills("INV 7", "Arvind", april, 1000.0, saved).isEmpty())
        // The same number this financial year is that bill itself (refused, or attached to), not a look-alike.
        assertTrue(DuplicateCheck.bills("INV 7", "Raymond", march.minusDays(3), 1000.0, saved).isEmpty())
        assertTrue(DuplicateCheck.bills("INV 8", "Raymond", march, 1000.0, saved, excludeId = "b1").isEmpty())
    }

    @Test
    fun advicesMatchOnPairDateAmountOrReference() {
        val day = LocalDate.of(2026, 6, 1)
        val saved = listOf(
            DuplicateCheck.SavedAdvice("a1", "PA/1", day, "Ram Textiles", "Raymond", PaymentMode.CHEQUE, "000123", 5000.0),
            DuplicateCheck.SavedAdvice("a2", "PA/2", day.minusDays(9), "Shyam", "Arvind", PaymentMode.ONLINE, "UTR 9988-7766", 10.0)
        )
        fun check(buyer: String, supplier: String, mode: PaymentMode, ref: String, paid: Double, date: LocalDate = day) =
            DuplicateCheck.advices(date, buyer, supplier, mode, ref, paid, saved).map { it.id }

        assertEquals(listOf("a1"), check("Ram Textiles", "Raymond", PaymentMode.CASH, "", 5000.0))
        assertEquals(listOf("a1"), check("Ram Textiles", "Other", PaymentMode.CHEQUE, "123", 1.0, day.plusDays(3)))
        // Cheque numbers repeat between buyers' cheque books; transaction IDs don't.
        assertTrue(check("Gopal", "Raymond", PaymentMode.CHEQUE, "123", 1.0).isEmpty())
        assertEquals(listOf("a2"), check("Gopal", "Raymond", PaymentMode.ONLINE, "utr99887766", 1.0))
        assertTrue(check("Ram Textiles", "Raymond", PaymentMode.CASH, "", 4999.0).isEmpty())
    }
}
