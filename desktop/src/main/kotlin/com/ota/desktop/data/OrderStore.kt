package com.ota.desktop.data

import com.example.otaapplication.data.BillDiscount
import com.example.otaapplication.OrderFormData
import com.example.otaapplication.cloud.OrderTable
import com.example.otaapplication.data.Bill
import com.example.otaapplication.data.BillDetails
import com.example.otaapplication.data.BillIdentity
import com.example.otaapplication.data.BillStatusFilter
import com.example.otaapplication.data.PaymentMath
import com.example.otaapplication.data.SearchText
import com.example.otaapplication.data.SyncIds
import com.ota.desktop.db.Db
import com.ota.desktop.db.Json
import com.ota.desktop.db.date
import com.ota.desktop.db.dbl
import com.ota.desktop.db.id
import com.ota.desktop.db.nextEditTime
import com.ota.desktop.db.one
import com.ota.desktop.db.query
import com.ota.desktop.db.str
import com.ota.desktop.db.update
import java.sql.Connection
import java.sql.ResultSet
import java.time.LocalDate
import java.util.UUID

data class OrderRow(
    val id: String,
    val data: OrderFormData,
    val day: LocalDate?,
    val billNos: List<String>,
    val pending: Boolean
) {
    val orderNo: String get() = data.offerNo
}

data class OrderFilter(
    val text: String = "",
    val from: LocalDate? = null,
    val to: LocalDate? = null,
    val buyer: String = "",
    val supplier: String = "",
    val staff: Int? = null,
    val bills: BillStatusFilter = BillStatusFilter.ALL
)

/** Bill select list and row mapping shared by the order and payment stores. Bills are aliased `b`. */
object BillSql {
    private const val LINE_SETTLED = "l.paid + coalesce(l.cd_amount, 0) + coalesce(l.goods_return, 0) + coalesce(l.rate_diff, 0) + coalesce(l.claim, 0) + coalesce(l.other, 0)"
    private const val LIVE_LINES = "from advice_lines l join payment_advices a on a.id = l.advice_id where l.bill_id = b.id and not l.deleted and not a.deleted"

    const val COLUMNS = """b.id, b.bill_no, b.bill_date, b.amount, b.lr_no, b.cd_percent, b.cd_amount, b.items, b.buyer, b.supplier, b.transport, b.gst_percent, b.discounts, b.local_remark,
        (select count(*) from order_bills x join orders xo on xo.id = x.order_id where x.bill_id = b.id and not x.deleted and not xo.deleted) as order_count,
        (select coalesce(sum($LINE_SETTLED), 0) $LIVE_LINES) as settled,
        (select count(*) $LIVE_LINES) as advice_count"""

    /**
     * What advices before the one of line `l` settled on its bill: dated earlier, or the same day with
     * a lower number (an advice still waiting for its number counts as the latest that day). Used by the
     * advice PDF's "Older bills settled".
     */
    val EARLIER_SETTLED = """(select coalesce(sum(${LINE_SETTLED.replace("l.", "e.")}), 0)
        from advice_lines e join payment_advices ea on ea.id = e.advice_id join payment_advices me on me.id = l.advice_id
        where e.bill_id = l.bill_id and e.advice_id <> l.advice_id and not e.deleted and not ea.deleted
          and (coalesce(ea.pay_date, '-infinity'::date), ea.advice_no = '', ea.advice_no) < (coalesce(me.pay_date, '-infinity'::date), me.advice_no = '', me.advice_no)) as earlier_settled"""

    /** Settled by advices other than the one bound to the single `?::text` parameter. */
    const val SETTLED_EXCLUDING = "(select coalesce(sum($LINE_SETTLED), 0) $LIVE_LINES and a.id::text <> ?) as settled_elsewhere"

    fun ResultSet.toBill() = Bill(
        id = id("id"), billNo = str("bill_no"), billDate = date("bill_date"), amount = dbl("amount"),
        orderCount = getInt("order_count"), lrNo = str("lr_no"), cdPercent = dbl("cd_percent"), cdAmount = dbl("cd_amount"),
        settled = PaymentMath.round2(dbl("settled") ?: 0.0), adviceCount = getInt("advice_count"),
        items = LocalSyncTable.readItems(this), buyer = str("buyer"), supplier = str("supplier"), transport = str("transport"),
        gstPercent = dbl("gst_percent"), discounts = LocalSyncTable.readDiscounts(this),
        localRemark = getString("local_remark").orEmpty()
    )

    fun byId(c: Connection, id: String): Bill? = c.one("select $COLUMNS from bills b where b.id = ?::uuid", id) { it.toBill() }
}

/** Orders, their bills and bill links. */
class OrderStore(private val db: Db, private val onChange: () -> Unit = {}, private val onLocalChange: () -> Unit = onChange) {

    fun list(filter: OrderFilter = OrderFilter(), limit: Int = 5000): List<OrderRow> {
        val where = StringBuilder("not o.deleted")
        val args = ArrayList<Any?>()
        for (token in SearchText.tokens(filter.text)) {
            where.append(" and lower(o.order_no || ' ' || o.order_date || ' ' || o.buyer || ' ' || o.supplier || ' ' || o.items::text || ' ' || o.remarks || ' ' || o.transport_to || ' ' || o.bill_nos) like ? escape '\\'")
            args += SearchText.containsPattern(token)
        }
        filter.from?.let { where.append(" and o.order_day >= ?"); args += it }
        filter.to?.let { where.append(" and o.order_day <= ?"); args += it }
        if (filter.buyer.isNotBlank()) { where.append(" and ota_party_key(o.buyer) = ?"); args += SearchText.partyKey(filter.buyer) }
        if (filter.supplier.isNotBlank()) { where.append(" and ota_party_key(o.supplier) = ?"); args += SearchText.partyKey(filter.supplier) }
        filter.staff?.let { where.append(" and o.order_no ~ '^[1-9]20[0-9]{6}[0-9]+$' and left(o.order_no, 1) = ?"); args += it.toString() }
        when (filter.bills) {
            BillStatusFilter.PENDING -> where.append(" and o.bill_nos = ''")
            BillStatusFilter.RECEIVED -> where.append(" and o.bill_nos <> ''")
            BillStatusFilter.ALL -> Unit
        }
        return db.read { c ->
            c.query(
                """
                with o as (
                  select o.*, coalesce((select string_agg(b.bill_no, E'\u001f' order by b.bill_no) from order_bills l join bills b on b.id = l.bill_id
                                        where l.order_id = o.id and not l.deleted and not b.deleted), '') as bill_nos
                  from orders o
                )
                select o.* from o where $where
                order by o.order_day desc nulls last, o.order_no desc limit $limit
                """.trimIndent(), *args.toTypedArray()
            ) { it.toOrderRow() }
        }
    }

    fun get(id: String): OrderRow? = db.read { c ->
        c.one(
            """select o.*, coalesce((select string_agg(b.bill_no, E'\u001f' order by b.bill_no) from order_bills l join bills b on b.id = l.bill_id
               where l.order_id = o.id and not l.deleted and not b.deleted), '') as bill_nos from orders o where o.id = ?::uuid and not o.deleted""",
            id
        ) { it.toOrderRow() }
    }

    /**
     * Saves a new order under [orderNo]: the agency-wide FY number the cloud allocated, or blank when
     * the laptop is offline ("Pending number"; the next sync numbers it before uploading it).
     */
    fun create(data: OrderFormData, orderNo: String): OrderRow {
        val id = UUID.randomUUID().toString()
        db.tx { c ->
            require(orderNo.isBlank() || c.one("select 1 from orders where order_no = ?", orderNo) { 1 } == null) { "Order $orderNo already exists" }
            val d = data.copy(offerNo = orderNo)
            c.update(
                "insert into orders (id, order_no, order_date, order_day, buyer, supplier, items, remarks, delivery_ready, transport_to, cash_payment, less_disc, side, " +
                    "deleted, client_updated_at, sync_pending) values (?::uuid, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, false, ?, true)",
                id, d.offerNo, d.date, LocalSyncTable.orderDay(d.date), d.buyer, d.supplier, Json(OrderTable.itemsToJson(d.items).toString()),
                d.remarks, d.deliveryReady, d.transportTo, d.cashPayment, d.lessDisc, d.side, System.currentTimeMillis()
            )
        }
        onChange()
        return get(id)!!
    }

    /** Orders saved offline, still waiting for their number, oldest first: (id, order date text). Deleted ones included. */
    fun numberPending(): List<Triple<String, String, Boolean>> = db.read { c ->
        c.query("select id, order_date, deleted from orders where order_no = '' order by client_updated_at, id") {
            Triple(it.id(), it.getString(2), it.getBoolean(3))
        }
    }

    /** Gives a pending order the number the cloud allocated (not an edit: the order uploads as it is). */
    fun assignNumber(id: String, orderNo: String): Boolean = db.tx { c ->
        c.update("update orders set order_no = ? where id = ?::uuid and order_no = ''", orderNo, id) > 0
    }.also { if (it) onChange() }

    /** A pending order deleted before it got a number never reaches the cloud. */
    fun dropUnnumbered(id: String) = db.tx { c ->
        c.update("update orders set sync_pending = false where id = ?::uuid and order_no = '' and deleted", id)
    }

    /** Replaces an order's content; its number stays. */
    fun update(id: String, data: OrderFormData): OrderRow {
        db.tx { c ->
            val prev = c.one("select order_no, client_updated_at from orders where id = ?::uuid", id) { it.getString(1) to it.getLong(2) }
                ?: error("This order no longer exists")
            c.update(
                "update orders set order_date = ?, order_day = ?, buyer = ?, supplier = ?, items = ?, remarks = ?, delivery_ready = ?, transport_to = ?, " +
                    "cash_payment = ?, less_disc = ?, side = ?, deleted = false, client_updated_at = ?, sync_pending = true where id = ?::uuid",
                data.date, LocalSyncTable.orderDay(data.date), data.buyer, data.supplier, Json(OrderTable.itemsToJson(data.items).toString()),
                data.remarks, data.deliveryReady, data.transportTo, data.cashPayment, data.lessDisc, data.side, nextEditTime(prev.second), id
            )
        }
        onChange()
        return get(id)!!
    }

    fun delete(id: String) {
        val done = db.tx { c ->
            // An order still waiting for its number never reached the cloud: nothing to tell it.
            val numbered = c.one("select order_no <> '' from orders where id = ?::uuid", id) { it.getBoolean(1) } ?: return@tx false
            val bills = c.query("select bill_id from order_bills where order_id = ?::uuid", id) { it.id("bill_id") }
            Deletions.delete(c, "orders", id, queue = numbered)
            retireOrphanBills(c, bills)
            true
        }
        if (done) onChange()
    }

    // ------------------------------------------------------------------ bills

    fun liveBillIdsByOrder(): Map<String, List<String>> = db.read { c ->
        c.query(
            """select l.order_id, l.bill_id from order_bills l
                join orders o on o.id = l.order_id join bills b on b.id = l.bill_id
                where not l.deleted and not o.deleted and not b.deleted"""
        ) { it.id("order_id") to it.id("bill_id") }.groupBy({ it.first }, { it.second })
    }

    fun billsForOrder(orderId: String): List<Bill> = db.read { c ->
        c.query(
            "select ${BillSql.COLUMNS} from bills b join order_bills l on l.bill_id = b.id where l.order_id = ?::uuid and not l.deleted and not b.deleted order by b.bill_no",
            orderId
        ) { with(BillSql) { it.toBill() } }
    }

    fun bill(billId: String): Bill? = db.read { c -> BillSql.byId(c, billId) }

    /** The live bill numbered [billNo] of [supplier] in the financial year of [billDate] (blank/null = any), see [BillIdentity]. */
    fun billByNumber(billNo: String, supplier: String = "", billDate: LocalDate? = null): Bill? = db.read { c ->
        BillIdentity.pick(billCandidates(c, SearchText.billKey(billNo)).filterNot { it.deleted }, supplier, billDate)?.let { BillSql.byId(c, it.id) }
    }

    /** Supplier of the first of [orderIds] that has one; blank when none do. */
    fun ordersSupplier(orderIds: Collection<String>): String = db.read { c -> ordersSupplier(c, orderIds) }

    private fun ordersSupplier(c: Connection, orderIds: Collection<String>): String {
        if (orderIds.isEmpty()) return ""
        return c.one(
            "select supplier from orders where supplier <> '' and id::text = any(?) limit 1", c.createArrayOf("text", orderIds.distinct().toTypedArray())
        ) { it.str("supplier") }.orEmpty()
    }

    /** Bills numbered [numberKey] with their own supplier, else their orders'. */
    private fun billCandidates(c: Connection, numberKey: String): List<BillIdentity.Candidate> = c.query(
        """select b.id, coalesce(nullif(b.supplier, ''), (select o.supplier from order_bills l join orders o on o.id = l.order_id
               where l.bill_id = b.id and not l.deleted and not o.deleted order by l.client_updated_at limit 1), '') as who, b.bill_date, b.deleted
           from bills b where b.bill_key = ?""",
        numberKey
    ) { BillIdentity.Candidate(it.id(), it.str("who"), it.date("bill_date"), it.getBoolean("deleted")) }

    fun ordersForBill(billId: String): List<OrderRow> = db.read { c ->
        c.query(
            """select o.*, '' as bill_nos from order_bills l join orders o on o.id = l.order_id
               where l.bill_id = ?::uuid and not l.deleted and not o.deleted order by o.order_day nulls last, o.order_no""",
            billId
        ) { it.toOrderRow() }
    }

    /**
     * Marks each order as "bill received" with [billNo]. A known bill number is reused (one bill can
     * cover many orders); [details], when given, update only the details that are filled in.
     */
    fun attachBill(orderIds: Collection<String>, billNo: String, details: BillDetails? = null): Bill {
        val display = billNo.trim().replace(Regex("\\s+"), " ")
        require(display.isNotEmpty()) { "Bill number is required" }
        require(orderIds.isNotEmpty()) { "Select at least one order" }
        val key = SearchText.billKey(display)
        val bill = db.tx { c ->
            requireNumbered(c, orderIds)
            val supplier = details?.supplier?.takeIf { it.isNotBlank() } ?: ordersSupplier(c, orderIds)
            val existing = BillIdentity.pick(billCandidates(c, key), supplier, details?.billDate)?.let { found ->
                found.id to c.one("select client_updated_at from bills where id = ?::uuid", found.id) { it.getLong(1) }!!
            }
            val billId = if (existing != null) {
                // Uploaded again even when unchanged: the cloud may have purged an old bill.
                c.update("update bills set deleted = false, client_updated_at = ?, sync_pending = true where id = ?::uuid", nextEditTime(existing.second), existing.first)
                details?.let { writeDetails(c, existing.first, it, onlyGiven = true) }
                existing.first
            } else {
                SyncIds.bill(key, supplier, details?.billDate).also { id ->
                    c.update(
                        "insert into bills (id, bill_no, bill_key, deleted, client_updated_at, sync_pending) values (?::uuid, ?, ?, false, ?, true) " +
                            "on conflict (id) do update set deleted = false, bill_no = excluded.bill_no, bill_key = excluded.bill_key, " +
                            "client_updated_at = greatest(bills.client_updated_at + 1, excluded.client_updated_at), sync_pending = true",
                        id, display, key, System.currentTimeMillis()
                    )
                    details?.let { writeDetails(c, id, it, onlyGiven = false) }
                }
            }
            for (orderId in orderIds.distinct()) linkOrder(c, orderId, billId)
            BillSql.byId(c, billId)!!
        }
        onChange()
        return bill
    }

    /** Transport companies used on earlier bills that contain [text], most used first. */
    fun transports(text: String, limit: Int = 6): List<String> {
        val where = StringBuilder("not deleted and transport <> ''")
        val tokens = SearchText.tokens(text)
        tokens.forEach { _ -> where.append(" and lower(transport) like ? escape '\\'") }
        return db.read { c ->
            c.query(
                "select (array_agg(transport order by client_updated_at desc))[1] as t from bills where $where group by lower(trim(transport)) order by count(*) desc, max(client_updated_at) desc limit $limit",
                *tokens.map(SearchText::containsPattern).toTypedArray()
            ) { it.str("t").trim() }
        }
    }

    /**
     * Saves a bill entered from the Bills section: a new one when [billId] is null (its number must not
     * belong to another live bill), otherwise the bill's details (the number stays). Its live order links
     * become exactly [orderIds]; a bill without orders must name its buyer and supplier, which are kept
     * on the bill so it can still be paid through an advice. Same rules as the phone.
     */
    fun saveBill(billId: String?, billNo: String, details: BillDetails, orderIds: Collection<String>): Bill {
        val wanted = orderIds.distinct()
        require(wanted.isNotEmpty() || (details.buyer.isNotBlank() && details.supplier.isNotBlank())) {
            "Enter the buyer and supplier, or link an order"
        }
        val bill = db.tx { c ->
            requireNumbered(c, wanted)
            val id = if (billId == null) {
                val display = billNo.trim().replace(Regex("\\s+"), " ")
                require(display.isNotEmpty()) { "Bill number is required" }
                val key = SearchText.billKey(display)
                val supplier = details.supplier.takeIf { it.isNotBlank() } ?: ordersSupplier(c, wanted)
                val existing = BillIdentity.pick(billCandidates(c, key), supplier, details.billDate)?.let { found ->
                    Triple(found.id, found.deleted, c.one("select client_updated_at from bills where id = ?::uuid", found.id) { it.getLong(1) }!!)
                }
                require(existing == null || existing.second) { "Bill $display of this supplier already exists" }
                if (existing != null) {
                    c.update(
                        "update bills set bill_no = ?, deleted = false, client_updated_at = ?, sync_pending = true where id = ?::uuid",
                        display, nextEditTime(existing.third), existing.first
                    )
                    existing.first
                } else {
                    SyncIds.bill(key, supplier, details.billDate).also { newId ->
                        c.update(
                            "insert into bills (id, bill_no, bill_key, deleted, client_updated_at, sync_pending) values (?::uuid, ?, ?, false, ?, true)",
                            newId, display, key, System.currentTimeMillis()
                        )
                    }
                }.also { writeDetails(c, it, details, onlyGiven = false) }
            } else {
                val prev = c.one("select client_updated_at from bills where id = ?::uuid and not deleted", billId) { it.getLong(1) }
                    ?: throw IllegalArgumentException("This bill was removed")
                writeDetails(c, billId, details, onlyGiven = false)
                c.update("update bills set client_updated_at = ?, sync_pending = true where id = ?::uuid", nextEditTime(prev), billId)
                billId
            }
            val live = c.query("select order_id from order_bills where bill_id = ?::uuid and not deleted", id) { it.id("order_id") }.toSet()
            for (orderId in live - wanted.toSet()) Deletions.delete(c, "order_bills", SyncIds.link(orderId, id))
            for (orderId in wanted.filterNot(live::contains)) linkOrder(c, orderId, id)
            BillSql.byId(c, id)!!
        }
        onChange()
        return bill
    }

    /** Deletes a bill and its order links. A bill already on a payment advice must be taken off it first. */
    fun deleteBill(billId: String) {
        val done = db.tx { c ->
            val bill = BillSql.byId(c, billId) ?: return@tx false
            require(bill.adviceCount == 0) { "Bill ${bill.billNo} is on a payment advice. Remove it from the advice first." }
            Deletions.delete(c, "bills", billId)
            true
        }
        if (done) onChange()
    }

    private fun requireNumbered(c: Connection, orderIds: Collection<String>) {
        if (orderIds.isEmpty()) return
        val waiting = c.one(
            "select count(*) from orders where order_no = '' and id::text = any(?)", c.createArrayOf("text", orderIds.toTypedArray())
        ) { it.getInt(1) } ?: 0
        require(waiting == 0) { "An order is still waiting for its number. Sync first, then add its bill." }
    }

    private fun linkOrder(c: Connection, orderId: String, billId: String) {
        val prev = c.one("select client_updated_at, deleted from order_bills where order_id = ?::uuid and bill_id = ?::uuid order by deleted limit 1", orderId, billId) {
            it.getLong(1) to it.getBoolean(2)
        }
        when {
            prev == null -> c.update(
                "insert into order_bills (id, order_id, bill_id, deleted, client_updated_at, sync_pending) values (?::uuid, ?::uuid, ?::uuid, false, ?, true) on conflict (id) do nothing",
                SyncIds.link(orderId, billId), orderId, billId, System.currentTimeMillis()
            )
            prev.second -> c.update(
                "update order_bills set deleted = false, client_updated_at = ?, sync_pending = true where order_id = ?::uuid and bill_id = ?::uuid and deleted",
                nextEditTime(prev.first), orderId, billId
            )
        }
    }

    /** Removes a wrong bill link from an order. A bill left with no orders (and no parties of its own) is retired too. */
    fun detachBill(orderId: String, billId: String) {
        db.tx { c ->
            Deletions.delete(c, "order_bills", SyncIds.link(orderId, billId))
            retireOrphanBills(c, listOf(billId))
        }
        onChange()
    }

    /**
     * Deletes bills left with no order and no parties of their own: nothing could find or pay them.
     * A bill still on an advice stays (deleting it would take the advice's line with it).
     */
    private fun retireOrphanBills(c: Connection, billIds: Collection<String>) {
        for (billId in billIds.distinct()) {
            val orphan = c.one(
                "select 1 from bills b where b.id = ?::uuid and (b.buyer = '' or b.supplier = '') " +
                    "and not exists (select 1 from order_bills l where l.bill_id = b.id) " +
                    "and not exists (select 1 from advice_lines a where a.bill_id = b.id)", billId
            ) { true } ?: false
            if (orphan) Deletions.delete(c, "bills", billId)
        }
    }

    private fun writeDetails(c: Connection, billId: String, d: BillDetails, onlyGiven: Boolean) {
        val sets = ArrayList<String>()
        val args = ArrayList<Any?>()
        fun put(col: String, value: Any?, given: Boolean) {
            if (!onlyGiven || given) { sets += "$col = ?"; args += value }
        }
        put("bill_date", d.billDate, d.billDate != null)
        put("amount", d.amount, d.amount != null)
        put("lr_no", d.lrNo.trim(), d.lrNo.isNotBlank())
        put("transport", d.transport.trim(), d.transport.isNotBlank())
        put("cd_percent", d.cdPercent, d.cdPercent != null)
        put("cd_amount", d.cdAmount, d.cdAmount != null)
        put("items", Json(OrderTable.itemsToJson(d.items).toString()), d.items.isNotEmpty())
        put("buyer", d.buyer.trim(), d.buyer.isNotBlank())
        put("supplier", d.supplier.trim(), d.supplier.isNotBlank())
        put("gst_percent", d.gstPercent, d.gstPercent != null)
        put("discounts", BillDiscount.toText(d.discounts)?.let(::Json), d.discounts.isNotEmpty())
        // Local only: never pushed, and a pulled bill doesn't touch it.
        d.localRemark?.let { put("local_remark", it.trim().ifEmpty { null }, it.isNotBlank()) }
        if (sets.isEmpty()) return
        c.update("update bills set ${sets.joinToString(", ")} where id = ?::uuid", *args.toTypedArray(), billId)
    }

    /**
     * Sets this laptop's remark on a bill. It never leaves the laptop, so the bill is not queued for
     * upload and its edit time stays as it is.
     */
    fun setBillRemark(billId: String, remark: String) {
        db.tx { c -> c.update("update bills set local_remark = ? where id = ?::uuid", remark.trim().ifEmpty { null }, billId) }
        onLocalChange()
    }

    fun pendingCount(): Int = db.read { c -> LocalSyncTable.ALL.sumOf { it.pendingCount(c) } }

    /** Gives an order a new number after the cloud reported its number as taken. */
    fun renumber(id: String, orderNo: String): Boolean = db.tx { c ->
        val prev = c.one("select client_updated_at from orders where id = ?::uuid", id) { it.getLong(1) } ?: return@tx false
        c.update("update orders set order_no = ?, client_updated_at = ?, sync_pending = true where id = ?::uuid", orderNo, nextEditTime(prev), id) > 0
    }.also { if (it) onChange() }

    private fun ResultSet.toOrderRow() = OrderRow(
        id = id("id"), data = LocalSyncTable.readOrder(this), day = date("order_day"),
        billNos = str("bill_nos").split('\u001f').filter { it.isNotEmpty() }, pending = getBoolean("sync_pending")
    )
}
