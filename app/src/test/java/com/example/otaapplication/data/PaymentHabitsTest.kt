package com.example.otaapplication.data

import com.example.otaapplication.data.PaymentHabits.Payment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PaymentHabitsTest {
    private val today = LocalDate.of(2026, 6, 30)
    private fun bill(id: String, date: LocalDate?, amount: Double?, settled: Double = 0.0) =
        Bill(id = id, billNo = id, billDate = date, amount = amount, settled = settled)

    @Test
    fun medianOfDaysToFullSettlement() {
        val bills = listOf(
            bill("A", LocalDate.of(2026, 1, 1), 1000.0, 1000.0),
            bill("B", LocalDate.of(2026, 2, 1), 500.0, 500.0),
            bill("C", LocalDate.of(2026, 3, 1), 300.0, 300.0)
        )
        val payments = listOf(
            // A: part on day 10, rest (with a cash discount) on day 40 — settled on day 40.
            Payment("A", LocalDate.of(2026, 1, 11), 600.0),
            Payment("A", LocalDate.of(2026, 2, 10), 400.0),
            Payment("B", LocalDate.of(2026, 3, 3), 500.0),
            Payment("C", LocalDate.of(2026, 5, 30), 300.0)
        )
        val h = PaymentHabits.of(bills, payments, today)
        assertEquals(40, h.medianDays) // 40, 30, 90
        assertEquals(3, h.basedOn)
        assertNull(h.oldestOpenDays)
        assertFalse(h.slow)
    }

    @Test
    fun partlyPaidAndAmountlessBillsDontCountUntilSettled() {
        val bills = listOf(
            bill("P", LocalDate.of(2026, 1, 1), 1000.0, 600.0),
            bill("N", LocalDate.of(2026, 1, 1), null, 200.0),
            bill("S", LocalDate.of(2026, 4, 1), 100.0, 100.0),
            bill("T", LocalDate.of(2026, 4, 1), 100.0, 100.0)
        )
        val payments = listOf(
            Payment("P", LocalDate.of(2026, 2, 1), 600.0),
            Payment("N", LocalDate.of(2026, 2, 1), 200.0),
            Payment("S", LocalDate.of(2026, 4, 11), 100.0),
            Payment("T", LocalDate.of(2026, 4, 22), 100.0)
        )
        val h = PaymentHabits.of(bills, payments, today)
        assertEquals(16, h.medianDays) // mean of 10 and 21, rounded
        assertEquals(2, h.basedOn)
        assertEquals(180, h.oldestOpenDays) // the partly paid bill, 1 Jan → 30 Jun
        assertEquals("P", h.oldestOpenBillNo)
        assertTrue(h.slow)
    }

    @Test
    fun onlySettlementsInTheLastYearAndSlowByMedian() {
        val bills = listOf(
            bill("OLD", LocalDate.of(2024, 1, 1), 100.0, 100.0),
            bill("X", LocalDate.of(2025, 9, 1), 100.0, 100.0)
        )
        val payments = listOf(
            Payment("OLD", LocalDate.of(2024, 2, 1), 100.0),
            Payment("X", LocalDate.of(2025, 12, 5), 100.0)
        )
        val h = PaymentHabits.of(bills, payments, today)
        assertEquals(95, h.medianDays)
        assertEquals(1, h.basedOn)
        assertTrue(h.slow)
        assertTrue(PaymentHabits.of(emptyList(), emptyList(), today).isEmpty)
    }
}
