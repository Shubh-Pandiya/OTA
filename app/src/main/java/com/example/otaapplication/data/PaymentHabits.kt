package com.example.otaapplication.data

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * How a buyer usually pays: the median number of days from a bill's date to the date of the advice
 * that settled it in full, over bills settled in the last 12 months, and the age of their oldest
 * open bill. Bills without an amount (or a date) are left out; a partly paid bill counts only once
 * it is settled. Kept Android-free: the desktop app compiles this file as-is.
 */
object PaymentHabits {
    const val WINDOW_MONTHS = 12L
    /** "Slow payer" when bills usually take longer than this to settle… */
    const val SLOW_MEDIAN_DAYS = 90
    /** …or a bill has been open longer than this. */
    const val SLOW_OPEN_DAYS = 120

    /** What one advice line settled on a bill (paid plus discounts, returns and claims). */
    data class Payment(val billId: String, val payDate: LocalDate?, val settled: Double)

    data class Habits(
        /** Median days to settle in full; null when no bill was settled in the window. */
        val medianDays: Int?,
        /** Bills the median is based on. */
        val basedOn: Int,
        /** Days since the oldest open bill's date; null when nothing with an amount is open. */
        val oldestOpenDays: Int?,
        val oldestOpenBillNo: String?
    ) {
        val slow: Boolean
            get() = (medianDays ?: 0) > SLOW_MEDIAN_DAYS || (oldestOpenDays ?: 0) > SLOW_OPEN_DAYS
        val isEmpty: Boolean get() = medianDays == null && oldestOpenDays == null
    }

    /** The date the bill's settled total first reached its amount, or null if it hasn't (or isn't known). */
    fun settledOn(bill: Bill, payments: List<Payment>): LocalDate? {
        val amount = bill.amount ?: return null
        if (bill.status != PaymentStatus.PAID) return null
        var total = 0.0
        for (p in payments.filter { it.billId == bill.id && it.payDate != null }.sortedBy { it.payDate }) {
            total += p.settled
            if (total >= amount - 0.005) return p.payDate
        }
        return null
    }

    fun of(bills: List<Bill>, payments: List<Payment>, today: LocalDate = LocalDate.now()): Habits {
        val byBill = payments.groupBy { it.billId }
        val since = today.minusMonths(WINDOW_MONTHS)
        val days = bills.asSequence()
            .filter { it.amount != null && it.billDate != null }
            .mapNotNull { bill ->
                val paidOn = settledOn(bill, byBill[bill.id].orEmpty()) ?: return@mapNotNull null
                if (paidOn.isBefore(since) || paidOn.isAfter(today)) null
                else ChronoUnit.DAYS.between(bill.billDate, paidOn).coerceAtLeast(0).toInt()
            }
            .sorted().toList()
        val oldest = bills.filter { it.amount != null && it.billDate != null && it.status != PaymentStatus.PAID }
            .minByOrNull { it.billDate!! }
        return Habits(
            medianDays = median(days),
            basedOn = days.size,
            oldestOpenDays = oldest?.let { ChronoUnit.DAYS.between(it.billDate, today).coerceAtLeast(0).toInt() },
            oldestOpenBillNo = oldest?.billNo
        )
    }

    /** Middle value of [sorted]; the rounded mean of the two middle ones for an even count. */
    fun median(sorted: List<Int>): Int? = when {
        sorted.isEmpty() -> null
        sorted.size % 2 == 1 -> sorted[sorted.size / 2]
        else -> Math.round((sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2.0).toInt()
    }

    /** "45 days", "1 day". */
    fun days(n: Int): String = if (n == 1) "1 day" else "$n days"
}
