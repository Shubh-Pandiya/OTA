package com.example.otaapplication.data

import com.example.otaapplication.AdviceNumber
import com.example.otaapplication.OrderFormData
import com.example.otaapplication.OrderItem
import com.example.otaapplication.OrderNumber
import com.example.otaapplication.Rates
import com.example.otaapplication.Units
import java.math.BigDecimal
import java.math.RoundingMode

enum class SearchKind(val title: String) {
    ORDER("Orders"), BILL("Bills"), ADVICE("Payment advices")
}

data class SearchHit(val kind: SearchKind, val id: String, val number: String, val subtitle: String)

internal data class SearchDocument(val hit: SearchHit, val fields: List<String>, val amounts: List<Double?>)

internal object SearchRecords {
    fun order(
        id: String, number: String, date: String, buyer: String, supplier: String, particulars: String,
        data: OrderFormData?
    ) = document(
        SearchKind.ORDER, id, OrderNumber.display(number), buyer, supplier, date,
        listOf(number, particulars, data?.remarks.orEmpty(), data?.transportTo.orEmpty()) + itemFields(data?.items.orEmpty()),
        itemAmounts(data?.items.orEmpty())
    )

    fun bill(
        id: String, number: String, date: String, buyer: String, supplier: String,
        lr: String, transport: String, remark: String, items: List<OrderItem>, amount: Double?, discount: Double?,
        linkedParties: List<SearchParties>
    ): SearchDocument {
        val buyers = if (buyer.isBlank()) linkedParties.map { it.buyer }.filter(String::isNotBlank) else listOf(buyer)
        val suppliers = if (supplier.isBlank()) linkedParties.map { it.supplier }.filter(String::isNotBlank) else listOf(supplier)
        return document(
            SearchKind.BILL, id, number, buyers.firstOrNull().orEmpty(), suppliers.firstOrNull().orEmpty(), date,
            listOf(lr, transport, remark) + buyers + suppliers + itemFields(items),
            listOf(amount, discount) + itemAmounts(items)
        )
    }

    fun advice(
        id: String, number: String, date: String, buyer: String, supplier: String, reference: String,
        mode: String, remarks: String, balance: Double?, lines: List<SearchAdviceLine>,
        bills: Map<String, SearchDocument>
    ): SearchDocument {
        val totals = AdviceTotals.of(lines.map { it.amounts })
        val linked = lines.mapNotNull { bills[it.billId] }
        return document(
            SearchKind.ADVICE, id, AdviceNumber.display(number).ifBlank { "Pending number" }, buyer, supplier, date,
            listOf(AdviceNumber.searchTerms(number), reference, PaymentMode.parse(mode).label, remarks) +
                lines.flatMap { listOf(it.amounts.claimNote, it.amounts.otherNote) } + linked.flatMap { it.fields },
            listOf(balance) + (if (lines.isEmpty()) emptyList() else listOf(totals.paid, totals.settled)) +
                lines.flatMap { (_, a) -> listOf(a.paid, a.cdAmount, a.goodsReturn, a.rateDiff, a.claim, a.other, a.settled) } +
                linked.flatMap { it.amounts }
        )
    }

    private fun document(
        kind: SearchKind, id: String, number: String, buyer: String, supplier: String, date: String,
        fields: List<String>, amounts: List<Double?>
    ): SearchDocument {
        val subtitle = listOf(SearchText.firstLine(buyer), SearchText.firstLine(supplier), date)
            .filter { it.isNotBlank() }.joinToString(" · ")
        return SearchDocument(SearchHit(kind, id, number, subtitle), listOf(number, buyer, supplier, date) + fields, amounts)
    }

    private fun itemFields(items: List<OrderItem>) = items.map { it.particulars }

    private fun itemAmounts(items: List<OrderItem>): List<Double> {
        val amounts = items.mapNotNull { item ->
            val quantity = Units.splitLegacy(item).quantity.trim().replace(",", "").toDoubleOrNull()
            val rate = Rates.parse(item.rate)
            if (quantity == null || rate == null) null else (quantity * rate).takeIf(Double::isFinite)
        }
        val total = amounts.takeIf { it.isNotEmpty() && it.size == items.size }?.sum()?.takeIf(Double::isFinite)
        return amounts + listOfNotNull(total)
    }
}

internal data class SearchAdviceLine(val billId: String, val amounts: LineAmounts)
internal data class SearchParties(val buyer: String, val supplier: String)

/** Search-only projections: bulk reads, no per-result joins or queries. */
internal class SearchSql(private val live: (String) -> String, balanceColumn: String) {
    val parties = """select l.bill_id, o.buyer, o.supplier from order_bills l
        join orders o on o.id = l.order_id where ${live("l")} and ${live("o")}"""
    val bills = """select b.id, b.bill_no, b.bill_date, b.buyer, b.supplier, b.lr_no, b.transport,
        b.local_remark, b.items, b.amount, b.cd_amount from bills b where ${live("b")}
        order by case when b.bill_date is null then 1 else 0 end, b.bill_date desc, b.id"""
    val lines = """select l.advice_id, l.bill_id, l.paid, l.cd_amount, l.goods_return, l.rate_diff, l.claim, l.claim_note, l.other, l.other_note
    from advice_lines l join bills b on b.id = l.bill_id where ${live("l")} and ${live("b")}"""
    val advices = """select a.id, a.advice_no, a.pay_date, a.buyer, a.supplier, a.reference, a.mode,
        a.remarks, a.$balanceColumn from payment_advices a where ${live("a")}
        order by case when a.pay_date is null then 1 else 0 end, a.pay_date desc, a.id"""
}

/** Snapshot of one local dataset. Substring queries use the rarest trigram, then verify exact matches. */
internal class GlobalSearchIndex(documents: List<SearchDocument>) {
    private class Entry(document: SearchDocument) {
        val hit = document.hit
        val text = SearchText.normalize(document.fields.joinToString(" "))
        val amounts = document.amounts.mapNotNull { it?.takeIf(Double::isFinite)?.let(::money) }.toSet()
    }

    private class Posting {
        var ids = IntArray(4)
            private set
        var size = 0
            private set

        fun add(id: Int) {
            if (size > 0 && ids[size - 1] == id) return
            if (size == ids.size) ids = ids.copyOf(size * 2)
            ids[size++] = id
        }
    }

    private val entries = documents.map(::Entry)
    private val postings = HashMap<Long, Posting>()

    init {
        entries.forEachIndexed { id, entry ->
            for (text in sequenceOf(entry.text) + entry.amounts.asSequence()) {
                for (i in 0 until text.length - 2) postings.getOrPut(gram(text, i), ::Posting).add(id)
            }
        }
    }

    fun find(query: String, limitPerKind: Int = 50): Map<SearchKind, List<SearchHit>> {
        val phrase = SearchText.normalize(query)
        if (phrase.isEmpty()) return emptyMap()
        val formattedAmount = if (phrase.any { it in "₹,/" } || phrase.startsWith("rs") || phrase.startsWith("inr"))
            parseMoney(phrase) else null
        val terms = if (formattedAmount != null) emptyList() else SearchText.tokens(phrase).map { it to parseMoney(it) }
        var candidate: Posting? = null
        for (term in listOfNotNull(formattedAmount) + terms.map { (text, amount) ->
            if (amount != null && amount != text) "" else text
        }) {
            for (i in 0 until term.length - 2) {
                val posting = postings[gram(term, i)] ?: return emptyMap()
                if (candidate == null || posting.size < candidate.size) candidate = posting
            }
        }

        val results = linkedMapOf<SearchKind, MutableList<SearchHit>>()
        val size = candidate?.size ?: entries.size
        for (i in 0 until size) {
            val entry = entries[candidate?.ids?.get(i) ?: i]
            // One extra match tells the UI the group was capped.
            if ((results[entry.hit.kind]?.size ?: 0) > limitPerKind) continue
            if (formattedAmount != null && formattedAmount !in entry.amounts) continue
            if (!terms.all { (text, amount) -> text in entry.text || (amount != null && amount in entry.amounts) }) continue
            results.getOrPut(entry.hit.kind, ::mutableListOf).add(entry.hit)
        }
        return results
    }

    companion object {
        private fun gram(text: String, i: Int): Long =
            (text[i].code.toLong() shl 32) or (text[i + 1].code.toLong() shl 16) or text[i + 2].code.toLong()

        private fun parseMoney(text: String): String? =
            Rates.parse(text.removePrefix("-"))?.let { money(if (text.startsWith("-")) -it else it) }

        private fun money(amount: Double): String =
            BigDecimal.valueOf(amount).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    }
}
