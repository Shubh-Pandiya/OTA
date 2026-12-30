package com.example.otaapplication.data

import com.example.otaapplication.AdviceNumber
import com.example.otaapplication.OrderFormData
import com.example.otaapplication.OrderItem
import com.example.otaapplication.OrderNumber
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Finds saved records that look like the one about to be saved, so the user can be warned before
 * entering the same order, bill or advice twice. Only a warning: nothing is blocked, merged or
 * changed. Parties compare by [PartyMatch.identityKey], so two separate catalog parties never
 * count as the same. Kept Android-free: the desktop app compiles this file as-is.
 */
object DuplicateCheck {
    /** A saved record that looks like the new one: [title] and [detail] describe it, [reason] says why. */
    data class Match(val id: String, val title: String, val detail: String, val reason: String)

    data class SavedOrder(val id: String, val offerNo: String, val data: OrderFormData)

    data class SavedBill(val id: String, val billNo: String, val supplier: String, val billDate: LocalDate?, val amount: Double?)

    data class SavedAdvice(
        val id: String,
        val adviceNo: String,
        val payDate: LocalDate?,
        val buyer: String,
        val supplier: String,
        val mode: PaymentMode,
        val reference: String,
        val paid: Double
    )

    private val dayFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("dd-MM-yyyy")

    /** ₹1,26,403.52: Indian grouping, two decimals. */
    internal fun rupees(amount: Double): String {
        val fixed = "%.2f".format(java.util.Locale.ROOT, kotlin.math.abs(amount))
        val whole = fixed.substringBefore('.')
        val grouped = if (whole.length <= 3) whole
        else whole.dropLast(3).reversed().chunked(2).joinToString(",").reversed() + "," + whole.takeLast(3)
        return (if (amount < 0) "-₹" else "₹") + grouped + "." + fixed.substringAfter('.')
    }
    private const val EPSILON = 0.005

    private fun sameParty(a: String, b: String, type: PartyType): Boolean {
        val keyA = PartyMatch.identityKey(a, type)
        return keyA.isNotEmpty() && keyA == PartyMatch.identityKey(b, type)
    }

    private fun sameAmount(a: Double, b: Double) = kotlin.math.abs(a - b) < EPSILON

    /** Orders with the same buyer, supplier, date and item totals as [new]. */
    fun orders(new: OrderFormData, saved: List<SavedOrder>): List<Match> {
        val day = OrderNumber.parseOrderDate(new.date) ?: return emptyList()
        val totals = ItemTotals.of(new.items) ?: return emptyList()
        return saved.filter { o ->
            OrderNumber.parseOrderDate(o.data.date) == day &&
                sameParty(new.buyer, o.data.buyer, PartyType.BUYER) &&
                sameParty(new.supplier, o.data.supplier, PartyType.SUPPLIER) &&
                ItemTotals.of(o.data.items) == totals
        }.map { o ->
            Match(
                o.id,
                "Order ${OrderNumber.display(o.offerNo)}",
                listOf(o.data.date, SearchText.firstLine(o.data.buyer), SearchText.firstLine(o.data.supplier)).filter { it.isNotBlank() }.joinToString(" · "),
                "Same buyer, supplier, date and items"
            )
        }
    }

    /**
     * Item lines reduced to what a retyped order would keep: the number of lines, total quantity
     * per unit and the quantity × rate total; the particulars text only when no line has numbers.
     */
    private data class ItemTotals(val lines: Int, val qtyByUnit: Map<String, Long>, val value: Long?, val text: List<String>) {
        companion object {
            fun of(items: List<OrderItem>): ItemTotals? {
                val filled = items.filter { it.particulars.isNotBlank() || it.quantity.isNotBlank() || it.rate.isNotBlank() }
                if (filled.isEmpty()) return null
                val qty = filled.mapNotNull { i -> PaymentMath.parse(i.quantity)?.let { i.unit.trim().uppercase() to it } }
                    .groupBy({ it.first }, { it.second }).mapValues { (_, v) -> paise(v.sum()) }
                val value = PaymentMath.linesTotal(filled)?.let(::paise)
                val text = if (qty.isEmpty() && value == null) filled.map { SearchText.normalize(it.particulars) }.sorted() else emptyList()
                return ItemTotals(filled.size, qty, value, text)
            }

            private fun paise(v: Double) = Math.round(v * 100)
        }
    }

    /**
     * Bills of the same supplier with the same date and amount, or with the same number in another
     * financial year (the same number in the same year is the same bill and is already refused).
     */
    fun bills(billNo: String, supplier: String, billDate: LocalDate?, amount: Double?, saved: List<SavedBill>, excludeId: String? = null): List<Match> {
        if (supplier.isBlank()) return emptyList()
        val key = SearchText.billKey(billNo)
        return saved.filter { it.id != excludeId && sameParty(supplier, it.supplier, PartyType.SUPPLIER) }.mapNotNull { b ->
            val sameNumber = key.isNotEmpty() && SearchText.billKey(b.billNo) == key
            // The same number this financial year is the same bill: refused, or attached to on purpose.
            if (sameNumber && BillIdentity.same(supplier, billDate, b.supplier, b.billDate)) return@mapNotNull null
            val reason = when {
                billDate != null && b.billDate == billDate && amount != null && b.amount != null && sameAmount(amount, b.amount) ->
                    "Same supplier, date and amount"
                sameNumber ->
                    "Same supplier and bill number" + (b.billDate?.let { " (FY ${OrderNumber.fyLabel(it)})" } ?: "")
                else -> return@mapNotNull null
            }
            Match(
                b.id,
                "Bill ${b.billNo}",
                listOfNotNull(b.billDate?.format(dayFormat), SearchText.firstLine(b.supplier), b.amount?.let { rupees(it) }).joinToString(" · "),
                reason
            )
        }
    }

    /**
     * Advices for the same buyer and supplier on the same date for the same amount, or with the
     * same cheque number (same buyer) or online transaction ID.
     */
    fun advices(
        payDate: LocalDate,
        buyer: String,
        supplier: String,
        mode: PaymentMode,
        reference: String,
        paid: Double,
        saved: List<SavedAdvice>,
        excludeId: String? = null
    ): List<Match> {
        val ref = referenceKey(mode, reference)
        return saved.filter { it.id != excludeId }.mapNotNull { a ->
            val samePair = sameParty(buyer, a.buyer, PartyType.BUYER) && sameParty(supplier, a.supplier, PartyType.SUPPLIER)
            val reason = when {
                samePair && a.payDate == payDate && paid > EPSILON && sameAmount(paid, a.paid) -> "Same buyer, supplier, date and amount"
                ref != null && a.mode == mode && referenceKey(a.mode, a.reference) == ref &&
                    (mode == PaymentMode.ONLINE || sameParty(buyer, a.buyer, PartyType.BUYER)) ->
                    "Same ${mode.referenceLabel.lowercase()}"
                else -> return@mapNotNull null
            }
            Match(
                a.id,
                "Advice ${AdviceNumber.display(a.adviceNo)}",
                listOfNotNull(
                    a.payDate?.format(dayFormat), SearchText.firstLine(a.buyer), SearchText.firstLine(a.supplier),
                    rupees(a.paid), a.reference.takeIf { it.isNotBlank() }
                ).joinToString(" · "),
                reason
            )
        }
    }

    /** Cheque numbers and transaction IDs compare without spaces, dashes or case; cash notes never match. */
    private fun referenceKey(mode: PaymentMode, reference: String): String? =
        if (mode == PaymentMode.CASH) null
        else reference.uppercase().filter { it.isLetterOrDigit() }.trimStart('0').takeIf { it.length >= 3 }
}

