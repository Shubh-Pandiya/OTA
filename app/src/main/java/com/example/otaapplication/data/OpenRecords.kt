package com.example.otaapplication.data

/**
 * What the cloud keeps however old it is (supabase/migrations/20261122000000_keep_open_items.sql):
 * open bills (no amount, or amount - settled >= 0.005), unbilled orders, and everything linked to
 * them: an order with all its bills, a bill with its orders and advices, an advice with all its bills.
 * Everything else is settled and may be removed from the cloud once the laptop has archived it.
 * Shared by the laptop (restoring open items, the sync health check) and the phone (health check).
 */
object OpenRecords {
    private const val EPSILON = 0.005

    data class Link(val id: String, val parent: String, val billId: String)

    /** Ids to keep, per table name (the local and cloud names are the same). */
    data class Keep(val orders: Set<String>, val bills: Set<String>, val links: Set<String>, val advices: Set<String>, val lines: Set<String>) {
        fun of(table: String): Set<String> = when (table) {
            "orders" -> orders
            "bills" -> bills
            "order_bills" -> links
            "payment_advices" -> advices
            "advice_lines" -> lines
            else -> emptySet()
        }
    }

    /**
     * [bills]: id to amount; [settled]: bill id to what its advices settle; [links]: order links
     * (parent = order id); [lines]: advice lines (parent = advice id).
     */
    fun keep(orders: Set<String>, bills: Map<String, Double?>, settled: Map<String, Double>, links: List<Link>, advices: Set<String>, lines: List<Link>): Keep {
        val billsOfOrder = links.groupBy({ it.parent }, { it.billId })
        return connected(
            orders, bills.keys, links, advices, lines,
            seedOrders = orders.filter { billsOfOrder[it].isNullOrEmpty() },
            seedBills = bills.filter { (id, amount) -> amount == null || amount - (settled[id] ?: 0.0) >= EPSILON }.keys
        )
    }

    /**
     * Everything connected to the seeds: an order with all its bills, a bill with its orders and advices,
     * an advice with all its bills (and the links and lines between kept rows). The laptop uses it to put
     * back the rest of a group when part of it is in the cloud again (a late payment on a settled bill).
     */
    fun connected(
        orders: Set<String>, bills: Set<String>, links: List<Link>, advices: Set<String>, lines: List<Link>,
        seedOrders: Collection<String> = emptyList(), seedBills: Collection<String> = emptyList(), seedAdvices: Collection<String> = emptyList()
    ): Keep {
        val billsOfOrder = links.groupBy({ it.parent }, { it.billId })
        val ordersOfBill = links.groupBy({ it.billId }, { it.parent })
        val billsOfAdvice = lines.groupBy({ it.parent }, { it.billId })
        val advicesOfBill = lines.groupBy({ it.billId }, { it.parent })

        val keptOrders = HashSet<String>()
        val keptBills = HashSet<String>()
        val keptAdvices = HashSet<String>()
        val queue = ArrayDeque<Pair<Char, String>>()
        fun add(kind: Char, id: String) {
            val set = when (kind) { 'o' -> keptOrders; 'b' -> keptBills; else -> keptAdvices }
            if (set.add(id)) queue.addLast(kind to id)
        }
        seedBills.forEach { add('b', it) }
        seedOrders.forEach { add('o', it) }
        seedAdvices.forEach { add('a', it) }
        while (queue.isNotEmpty()) {
            val (kind, id) = queue.removeFirst()
            when (kind) {
                'o' -> billsOfOrder[id].orEmpty().forEach { add('b', it) }
                'a' -> billsOfAdvice[id].orEmpty().forEach { add('b', it) }
                else -> {
                    ordersOfBill[id].orEmpty().forEach { add('o', it) }
                    advicesOfBill[id].orEmpty().forEach { add('a', it) }
                }
            }
        }
        return Keep(
            orders = keptOrders.filterTo(HashSet()) { it in orders },
            bills = keptBills.filterTo(HashSet()) { it in bills },
            links = links.filter { it.parent in keptOrders || it.billId in keptBills }.mapTo(HashSet()) { it.id },
            advices = keptAdvices.filterTo(HashSet()) { it in advices },
            lines = lines.filter { it.parent in keptAdvices || it.billId in keptBills }.mapTo(HashSet()) { it.id }
        )
    }
}
