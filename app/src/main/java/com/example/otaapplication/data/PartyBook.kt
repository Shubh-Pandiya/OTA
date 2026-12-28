package com.example.otaapplication.data

import java.time.LocalDate

/**
 * Everything on the books with one buyer or supplier: its orders, bills and payment advices, each
 * with its status, plus what is still due. Names are matched forgivingly ([PartyMatch]), since
 * orders carry the names as typed. Kept Android-free: the desktop app compiles this file as-is.
 */
object PartyBook {
    private const val unmatchedId = "unmatched-"
    fun unmatched(type: PartyType) = Party(id = "$unmatchedId${type.name}", type = type, name = "Unmatched names")
    fun isUnmatched(party: Party) = party.id == unmatched(party.type).id

    /** An order as listed: [date] as entered, [day] (yyyymmdd) for sorting. */
    data class Order(
        val id: String, val orderNo: String, val date: String, val day: Int,
        val buyer: String, val supplier: String, val billNos: List<String>, val billIds: List<String>
    )

    /** A bill with the parties of its orders (or as typed on it). */
    data class BillItem(val bill: Bill, val buyer: String = bill.buyer, val supplier: String = bill.supplier)

    data class Advice(val id: String, val adviceNo: String, val payDate: LocalDate?, val buyer: String, val supplier: String, val paid: Double, val billNos: List<String>)

    enum class OrderState(val label: String) {
        UNBILLED("Not billed"), BILL_DUE("Bill due"), PARTLY_PAID("Partly paid"), PAID("Paid"),
        /** Billed, but the bill isn't on this device (settled history kept on the desktop). */
        BILLED("Billed")
    }

    /** [other] is the party on the other side: the supplier on a buyer's page and vice versa. */
    data class OrderEntry(val order: Order, val other: String, val bills: List<Bill>, val state: OrderState) {
        val open: Boolean get() = state == OrderState.UNBILLED || state == OrderState.BILL_DUE || state == OrderState.PARTLY_PAID
    }

    data class BillEntry(val item: BillItem, val other: String) {
        val bill: Bill get() = item.bill
        val open: Boolean get() = bill.status != PaymentStatus.PAID
    }

    /** [open]: pays at least one bill that is still due. */
    data class AdviceEntry(val advice: Advice, val other: String, val open: Boolean)

    data class Counterparty(val key: String, val name: String, val outstanding: Double, val openBills: Int)

    enum class Tab(val label: String, private val openEmpty: String, private val allEmpty: String) {
        ORDERS("Orders", "No open orders with this party", "No orders with this party"),
        BILLS("Bills", "No bills due", "No bills with this party"),
        ADVICES("Advices", "No advices on bills still due", "No payment advices with this party");

        fun emptyMessage(openOnly: Boolean) = if (openOnly) openEmpty else allEmpty
    }

    data class Book(
        val type: PartyType,
        val name: String,
        val orders: List<OrderEntry>,
        val bills: List<BillEntry>,
        val advices: List<AdviceEntry>,
        /** Everyone this party dealt with, most still due first (from the whole book, not the view). */
        val counterparties: List<Counterparty>,
        val unmatched: Boolean
    ) {
        /** Due on bills with a known amount. */
        val outstanding: Double get() = PaymentMath.round2(bills.filter { it.open }.sumOf { (it.bill.balance ?: 0.0).coerceAtLeast(0.0) })
        val openBills: Int get() = bills.count { it.open }
        val noAmountBills: Int get() = bills.count { it.bill.amount == null }
        val partlyPaidBills: Int get() = bills.count { it.bill.status == PaymentStatus.PARTLY_PAID }
        val unbilledOrders: Int get() = orders.count { it.state == OrderState.UNBILLED }
        val billed: Double get() = PaymentMath.round2(bills.sumOf { it.bill.amount ?: 0.0 })
        val received: Double get() = PaymentMath.round2(advices.sumOf { it.advice.paid })
        val defaultTab: Tab get() = if (bills.any { it.open }) Tab.BILLS else Tab.ORDERS

        fun count(tab: Tab, openOnly: Boolean): Int = when (tab) {
            Tab.ORDERS -> if (openOnly) orders.count { it.open } else orders.size
            Tab.BILLS -> if (openOnly) openBills else bills.size
            Tab.ADVICES -> if (openOnly) advices.count { it.open } else advices.size
        }

        /** Prepare only the displayed records. Stable sorting preserves the book's newest-first order. */
        fun forTab(tab: Tab, openOnly: Boolean): Book {
            fun <T> List<T>.display(open: (T) -> Boolean) = if (openOnly) filter(open) else sortedByDescending(open)
            return copy(
                orders = if (tab == Tab.ORDERS) orders.display(OrderEntry::open) else emptyList(),
                bills = if (tab == Tab.BILLS) bills.display(BillEntry::open) else emptyList(),
                advices = if (tab == Tab.ADVICES) advices.display(AdviceEntry::open) else emptyList()
            )
        }

        fun partyLabel(buyer: String, supplier: String, other: String): String {
            if (!unmatched) return other
            val own = typedName(if (type == PartyType.BUYER) buyer else supplier).ifBlank { "No ${type.label.lowercase()} name" }
            return listOf(own, other).filter(String::isNotBlank).joinToString(" / ")
        }

        /** Only open items and/or only those with one counterparty ([counterparty] is its key). */
        fun view(openOnly: Boolean, counterparty: String? = null): Book {
            if (!openOnly && counterparty == null) return this
            fun keep(other: String, open: Boolean) = (!openOnly || open) && (counterparty == null || SearchText.partyKey(other) == counterparty)
            return copy(
                orders = orders.filter { keep(it.other, it.open) },
                bills = bills.filter { keep(it.other, it.open) },
                advices = advices.filter { keep(it.other, it.open) }
            )
        }
    }

    private fun typedName(text: String) = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()

    /** A null [name] collects records with no unique catalog owner. Feed the same live rows as the history screens. */
    fun build(
        type: PartyType, name: String?, orders: List<Order>, bills: List<BillItem>, advices: List<Advice>,
        catalogNames: Map<PartyType, Collection<String>>
    ): Book {
        val buyerSide = type == PartyType.BUYER
        fun own(buyer: String, supplier: String) = if (buyerSide) buyer else supplier
        fun other(buyer: String, supplier: String) = typedName(if (buyerSide) supplier else buyer)
        val otherType = if (buyerSide) PartyType.SUPPLIER else PartyType.BUYER
        val catalogs = PartyType.entries.associateWith { PartyMatch.Catalog(catalogNames[it].orEmpty()) }
        val catalog = catalogs.getValue(type)
        val key = name?.let(SearchText::partyKey)
        fun matches(buyer: String, supplier: String) =
            (catalog.statementOwner(own(buyer, supplier)) as? PartyMatch.Owner.Party)?.key == key

        fun partyName(side: PartyType, typed: String, linked: List<String>): String {
            if (typed.isNotBlank()) return typed
            val names = linked.filter(String::isNotBlank)
            // Inherit only from original linked fields, never transitively or from a bill number.
            return names.distinctBy { value ->
                val owner = catalogs.getValue(side).statementOwner(value)
                (owner as? PartyMatch.Owner.Party)?.key ?: SearchText.partyKey(value)
            }.singleOrNull().orEmpty()
        }
        val ordersByBill = orders.flatMap { order -> order.billIds.map { it to order } }
            .groupBy({ it.first }, { it.second })
        val resolvedBills = bills.map { item ->
            val linked = ordersByBill[item.bill.id]
            if (linked == null) item else item.copy(
                buyer = partyName(PartyType.BUYER, item.bill.buyer, linked.map { it.buyer }),
                supplier = partyName(PartyType.SUPPLIER, item.bill.supplier, linked.map { it.supplier })
            )
        }
        val billsById = resolvedBills.associateBy { it.bill.id }

        val billEntries = resolvedBills.filter { matches(it.buyer, it.supplier) }
            .map { BillEntry(it, other(it.buyer, it.supplier)) }
            .sortedWith(compareByDescending<BillEntry> { it.bill.billDate ?: LocalDate.MIN }.thenByDescending { it.bill.billNo })
        val byNumber = billEntries.groupBy { SearchText.billKey(it.bill.billNo) }
        // A bill number is the supplier's own: when two suppliers used the same one, take the one with this counterparty.
        fun billsFor(numbers: List<String>, other: String): List<BillEntry> = numbers.mapNotNull { no ->
            val same = byNumber[SearchText.billKey(no)].orEmpty()
            same.firstOrNull { PartyMatch.matches(it.other, other, otherType) }
                ?: same.singleOrNull()?.takeUnless { PartyMatch.separateParties(it.other, other, otherType) }
        }.distinctBy { it.bill.id }

        val orderEntries = orders.map { order ->
            val linked = order.billIds.mapNotNull(billsById::get)
            order.copy(
                buyer = partyName(PartyType.BUYER, order.buyer, linked.map { it.bill.buyer }),
                supplier = partyName(PartyType.SUPPLIER, order.supplier, linked.map { it.bill.supplier })
            )
        }.filter { matches(it.buyer, it.supplier) }.map { o ->
            val otherName = other(o.buyer, o.supplier)
            val found = o.billIds.mapNotNull { billsById[it]?.bill }
            val state = when {
                o.billNos.isEmpty() -> OrderState.UNBILLED
                found.isEmpty() -> OrderState.BILLED
                found.all { it.status == PaymentStatus.PAID } -> OrderState.PAID
                found.all { it.status == PaymentStatus.UNPAID } -> OrderState.BILL_DUE
                else -> OrderState.PARTLY_PAID
            }
            OrderEntry(o, otherName, found, state)
        }.sortedWith(compareByDescending<OrderEntry> { it.order.day }.thenByDescending { it.order.orderNo })

        val adviceEntries = advices.filter { matches(it.buyer, it.supplier) }.map { a ->
            val otherName = other(a.buyer, a.supplier)
            AdviceEntry(a, otherName, billsFor(a.billNos, otherName).any { it.open })
        }.sortedWith(compareByDescending<AdviceEntry> { it.advice.payDate ?: LocalDate.MIN }.thenByDescending { it.advice.adviceNo })

        val names = LinkedHashMap<String, String>()
        (billEntries.map { it.other } + orderEntries.map { it.other } + adviceEntries.map { it.other })
            .forEach { if (it.isNotBlank()) names.putIfAbsent(SearchText.partyKey(it), it) }
        val counterparties = names.map { (key, display) ->
            val theirs = billEntries.filter { SearchText.partyKey(it.other) == key && it.open }
            Counterparty(key, display, PaymentMath.round2(theirs.sumOf { (it.bill.balance ?: 0.0).coerceAtLeast(0.0) }), theirs.size)
        }.sortedWith(compareByDescending<Counterparty> { it.outstanding }.thenByDescending { it.openBills }.thenBy { it.name.lowercase() })

        return Book(type, name ?: unmatched(type).name, orderEntries, billEntries, adviceEntries, counterparties, name == null)
    }
}
