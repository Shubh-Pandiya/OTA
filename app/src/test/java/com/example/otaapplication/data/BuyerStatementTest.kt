package com.example.otaapplication.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class BuyerStatementTest {
    private val today = LocalDate.of(2026, 12, 29)

    @Test
    fun agesOpenBalancesAtBucketBoundariesWithoutCountingUnknownAmounts() {
        fun bill(id: String, days: Long?, amount: Double?, settled: Double = 0.0, supplier: String = "Supplier A") =
            PartyBook.BillItem(Bill(id, "INV-1", days?.let(today::minusDays), amount,
                settled = settled, buyer = "Buyer A", supplier = supplier))
        val books = PartyBook.build(PartyType.BUYER, "Buyer A", emptyList(), listOf(
            bill("future", -1, 1.0), bill("today", 0, 9.0), bill("30", 30, 101.11, 1.10),
            bill("31", 31, 30.0), bill("60", 60, 60.0), bill("61", 61, 61.0), bill("90", 90, 90.0),
            bill("91", 91, 91.0), bill("undated", null, 50.0), bill("unknown", 91, null),
            bill("settled", 105, 50.0, 50.0), bill("other", 31, 200.0, supplier = "Supplier B")
        ), emptyList(), mapOf(PartyType.BUYER to listOf("Buyer A"), PartyType.SUPPLIER to listOf("Supplier A", "Supplier B")))

        val filtered = BuyerStatement.from(books, SearchText.partyKey("Supplier A"), today) { if (it == "30") 1.0 else 0.0 }
        assertEquals("Supplier A", filtered.supplier)
        assertEquals("Statement_Buyer_A_2026-12-29.pdf", filtered.fileName)
        assertEquals(mapOf(
            BuyerStatement.Age.CURRENT to 110.01,
            BuyerStatement.Age.OVER_30 to 90.0,
            BuyerStatement.Age.OVER_60 to 151.0,
            BuyerStatement.Age.OVER_90 to 91.0,
            BuyerStatement.Age.UNDATED to 50.0
        ), filtered.ageing)
        assertEquals(492.01, filtered.totalDue, 0.001)
        assertEquals(0L, filtered.rows.single { it.bill.id == "future" }.days)
        assertEquals(1.0, filtered.rows.single { it.bill.id == "30" }.paid, 0.001)
        assertEquals(10, filtered.rows.size)
        assertEquals(692.01, BuyerStatement.from(books, null, today) { 0.0 }.totalDue, 0.001)
    }
}
