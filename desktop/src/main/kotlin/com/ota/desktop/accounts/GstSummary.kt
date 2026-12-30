package com.ota.desktop.accounts

import com.example.otaapplication.data.PaymentMath
import com.example.otaapplication.data.SearchText
import com.ota.desktop.data.BillListItem
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter

/** A GST return period: a calendar month, an Indian FY quarter (Apr–Jun …) or a financial year. */
data class GstPeriod(val kind: Kind, val start: LocalDate) {
    enum class Kind(val label: String, val months: Long) { MONTH("Month", 1), QUARTER("Quarter", 3), FY("Financial year", 12) }

    val end: LocalDate get() = start.plusMonths(kind.months).minusDays(1)
    fun previous() = GstPeriod(kind, start.minusMonths(kind.months))
    fun next() = GstPeriod(kind, start.plusMonths(kind.months))
    fun withKind(k: Kind) = of(k, start)

    val label: String get() = when (kind) {
        Kind.MONTH -> start.format(MONTH_YEAR)
        Kind.QUARTER -> "Q${(start.monthValue + 8) % 12 / 3 + 1} FY ${fyLabel(start)} (${start.format(MON)}–${end.format(MON_YEAR)})"
        Kind.FY -> "FY ${fyLabel(start)}"
    }

    companion object {
        private val MONTH_YEAR = DateTimeFormatter.ofPattern("MMMM yyyy")
        private val MON = DateTimeFormatter.ofPattern("MMM")
        private val MON_YEAR = DateTimeFormatter.ofPattern("MMM yyyy")

        /** The period of [kind] that holds [day]. */
        fun of(kind: Kind, day: LocalDate): GstPeriod = when (kind) {
            Kind.MONTH -> GstPeriod(kind, day.withDayOfMonth(1))
            Kind.QUARTER -> GstPeriod(kind, day.withDayOfMonth(1).withMonth((day.monthValue - 1) / 3 * 3 + 1))
            Kind.FY -> GstPeriod(kind, fyStart(day))
        }

        /** Last month: the one whose returns are due now. */
        fun default(today: LocalDate = LocalDate.now()) = of(Kind.MONTH, YearMonth.from(today).minusMonths(1).atDay(1))

        private fun fyLabel(day: LocalDate) = fyStart(day).year.let { "%d-%02d".format(it, (it + 1) % 100) }
    }
}

/** One bill in the GST summary. Amounts in paise; null when the bill doesn't give them. */
data class GstBill(
    val id: String,
    val billNo: String,
    val date: LocalDate?,
    val buyer: String,
    val taxable: Long?,
    val gst: Long?,
    val total: Long?
)

/** A supplier's bills at one GST rate ([rate] null = GST % not recorded on the bill). */
data class GstGroup(val supplier: String, val rate: Double?, val bills: List<GstBill>) {
    val taxable: Long get() = bills.sumOf { it.taxable ?: 0L }
    val gst: Long get() = bills.sumOf { it.gst ?: 0L }
    val total: Long get() = bills.sumOf { it.total ?: 0L }
}

/**
 * Monthly (or quarterly / yearly) GST totals by supplier from the bills, to check against what the
 * suppliers filed. Each bill keeps its own GST %; a supplier with mixed rates gets a row per rate.
 */
data class GstSummary(val from: LocalDate?, val to: LocalDate?, val groups: List<GstGroup>) {
    val bills: Int get() = groups.sumOf { it.bills.size }
    val unrecorded: Int get() = groups.filter { it.rate == null }.sumOf { it.bills.size }

    private val subtitle: String
        get() = listOfNotNull(
            period(from, to),
            "by bill date · taxable value is items less discounts, before GST",
            "$unrecorded bill${if (unrecorded == 1) "" else "s"} without a GST % (not counted in taxable value or GST)".takeIf { unrecorded > 0 }
        ).joinToString(" · ")

    /** Supplier × rate rows, totals per rate when there are several, and a grand total. */
    fun table(): ReportTable {
        val rows = groups.map { g ->
            RRow(listOf(g.supplier, rateText(g.rate), g.bills.size, g.rate?.let { money(g.taxable) }, g.rate?.let { money(g.gst) }, money(g.total)))
        }.toMutableList()
        val byRate = groups.groupBy { it.rate }.toSortedMap(nullsLast())
        if (byRate.size > 1) byRate.forEach { (rate, list) ->
            val label = if (rate == null) "GST % not recorded" else "Total at ${rateText(rate)}"
            rows += RRow(listOf(label, rateText(rate), list.sumOf { it.bills.size }, rate?.let { money(list.sumOf { it.taxable }) }, rate?.let { money(list.sumOf { it.gst }) }, money(list.sumOf { it.total })), RowStyle.TOTAL)
        }
        rows += RRow(listOf("All suppliers", "", bills, money(groups.sumOf { it.taxable }), money(groups.sumOf { it.gst }), money(groups.sumOf { it.total })), RowStyle.TOTAL)
        return ReportTable(
            TITLE, subtitle,
            listOf(
                RCol("Supplier", weight = 2.4f), RCol("GST %", weight = 0.6f), RCol("Bills", ColKind.NUMBER, 0.5f),
                RCol("Taxable value (₹)", ColKind.MONEY), RCol("GST (₹)", ColKind.MONEY), RCol("Bill total (₹)", ColKind.MONEY)
            ),
            rows
        )
    }

    /** Every bill behind the summary, grouped as in [table], with a grand total. */
    fun billsTable(): ReportTable {
        val rows = groups.flatMap { g ->
            g.bills.map { b ->
                RRow(listOf(g.supplier, rateText(g.rate), b.date, b.billNo, b.buyer, b.taxable?.let(Paise::rupees), b.gst?.let(Paise::rupees), b.total?.let(Paise::rupees)), link = RLink.Bill(b.id))
            }
        }.toMutableList()
        rows += RRow(listOf("All suppliers", "", null, "$bills bills", "", money(groups.sumOf { it.taxable }), money(groups.sumOf { it.gst }), money(groups.sumOf { it.total })), RowStyle.TOTAL)
        return ReportTable(
            "$TITLE — bills", subtitle,
            listOf(
                RCol("Supplier", weight = 1.8f), RCol("GST %", weight = 0.6f), RCol("Bill date", ColKind.DATE, 0.8f), RCol("Bill no", weight = 0.9f),
                RCol("Buyer", weight = 1.6f), RCol("Taxable value (₹)", ColKind.MONEY), RCol("GST (₹)", ColKind.MONEY), RCol("Bill total (₹)", ColKind.MONEY)
            ),
            rows
        )
    }

    companion object {
        const val TITLE = "GST summary by supplier"
        private val DMY = DateTimeFormatter.ofPattern("dd-MM-yyyy")

        fun rateText(rate: Double?): String = rate?.let { AccountsStore.pct(it) + "%" } ?: "Not recorded"
        private fun money(paise: Long) = Paise.rupees(paise)

        private fun period(from: LocalDate?, to: LocalDate?): String = when {
            from == null && to == null -> "All dates"
            from == null -> "Up to ${to!!.format(DMY)}"
            to == null -> "From ${from.format(DMY)}"
            else -> "${from.format(DMY)} to ${to.format(DMY)}"
        }

        /**
         * Builds the summary from [bills] dated within [from]..[to]. Taxable value is the items total less
         * discounts (or the amount worked back from the GST %), GST is that value at the bill's rate, and the
         * bill total is its recorded amount. Bills without a GST % keep only their total.
         */
        fun of(bills: List<BillListItem>, from: LocalDate?, to: LocalDate?): GstSummary {
            val inRange = bills.filter { b ->
                val d = b.bill.billDate
                (from == null || (d != null && d >= from)) && (to == null || (d != null && d <= to))
            }
            val groups = inRange
                .groupBy { SearchText.partyKey(it.supplier) to it.bill.gstPercent }
                .map { (_, list) ->
                    val sorted = list.sortedWith(compareBy<BillListItem>({ it.bill.billDate ?: LocalDate.MIN }, { it.bill.billNo }))
                    GstGroup(
                        sorted.first().supplier.ifBlank { "—" },
                        sorted.first().bill.gstPercent,
                        sorted.map { item ->
                            val b = item.bill
                            val rate = b.gstPercent
                            val taxable = if (rate == null) null else b.taxableValue
                            val gst = if (rate == null || taxable == null) null else PaymentMath.gstOf(taxable, rate)
                            val total = b.amount ?: if (taxable != null && gst != null) PaymentMath.round2(taxable + gst) else null
                            GstBill(b.id, b.billNo, b.billDate, item.buyer, taxable?.let(Paise::of), gst?.let(Paise::of), total?.let(Paise::of))
                        }
                    )
                }
                .sortedWith(compareBy<GstGroup>({ it.supplier.lowercase() }, { it.rate == null }, { it.rate ?: 0.0 }))
            return GstSummary(from, to, groups)
        }
    }
}

/** The bills a GST summary reads, narrowed by an export's [ReportFilter]. */
internal fun gstBills(all: List<BillListItem>, store: AccountsStore, f: ReportFilter): List<BillListItem> {
    val picked = if (f.accounts.isEmpty()) null else store.accounts().filter { it.id in f.accounts && it.isParty }.takeIf { it.isNotEmpty() }
    val buyers = picked?.filter { it.party == PartyKind.BUYER }?.mapNotNull { it.partyKey }?.toSet().orEmpty()
    val suppliers = picked?.filter { it.party == PartyKind.SUPPLIER }?.mapNotNull { it.partyKey }?.toSet().orEmpty()
    return all
        .filter { f.billStatus.isEmpty() || it.bill.status in f.billStatus }
        .filter { picked == null || SearchText.partyKey(it.buyer) in buyers || SearchText.partyKey(it.supplier) in suppliers }
        .filter { f.allowsText(it.bill.billNo, it.buyer, it.supplier) && (it.bill.amount == null || f.allowsAmount(Paise.of(it.bill.amount!!))) }
}
