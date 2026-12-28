package com.example.otaapplication.data

import java.time.LocalDate
import java.time.temporal.ChronoUnit

data class BuyerStatement(
    val buyer: String,
    val date: LocalDate,
    val supplier: String?,
    val rows: List<Row>
) {
    data class Row(val bill: Bill, val supplier: String, val paid: Double, val days: Long?) {
        val due: Double? get() = bill.balance?.coerceAtLeast(0.0)
    }

    enum class Age(val label: String) {
        CURRENT("0–30 days"), OVER_30("31–60 days"), OVER_60("61–90 days"), OVER_90("90+ days"), UNDATED("Undated")
    }

    val ageing: Map<Age, Double> = rows.groupBy { row ->
        when (row.days) {
            null -> Age.UNDATED
            in 0L..30L -> Age.CURRENT
            in 31L..60L -> Age.OVER_30
            in 61L..90L -> Age.OVER_60
            else -> Age.OVER_90
        }
    }.mapValues { (_, rows) -> PaymentMath.round2(rows.sumOf { it.due ?: 0.0 }) }
    val totalDue: Double = PaymentMath.round2(ageing.values.sum())
    val fileName: String
        get() {
            val safe = buyer.replace(Regex("[^\\p{L}\\p{M}\\p{N}-]+"), "_").take(60).trim('_').ifBlank { "Buyer" }
            return "Statement_${safe}_$date.pdf"
        }

    companion object {
        fun from(book: PartyBook.Book, supplierKey: String?, date: LocalDate, paid: (String) -> Double): BuyerStatement {
            require(book.type == PartyType.BUYER && !book.unmatched)
            val supplier = supplierKey?.let { key -> book.counterparties.firstOrNull { it.key == key } }
            val rows = book.view(openOnly = true, counterparty = supplierKey).bills.map { entry ->
                val bill = entry.bill
                Row(bill, entry.other, PaymentMath.round2(paid(bill.id)),
                    bill.billDate?.let { ChronoUnit.DAYS.between(it, date).coerceAtLeast(0L) })
            }
            return BuyerStatement(book.name, date, supplier?.name ?: supplierKey, rows)
        }
    }
}
