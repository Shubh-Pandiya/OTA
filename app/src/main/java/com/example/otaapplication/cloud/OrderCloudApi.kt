package com.example.otaapplication.cloud

import com.example.otaapplication.OrderFormData
import com.example.otaapplication.OrderItem
import com.example.otaapplication.AdviceNumber
import com.example.otaapplication.OrderNumber
import com.example.otaapplication.data.AdviceLineValue
import com.example.otaapplication.data.AdviceValue
import com.example.otaapplication.data.BillDiscount
import com.example.otaapplication.data.BillValue
import com.example.otaapplication.data.ChequeDetails
import com.example.otaapplication.data.DeleteCascade
import com.example.otaapplication.data.Deletion
import com.example.otaapplication.data.LineAmounts
import com.example.otaapplication.data.LinkValue
import com.example.otaapplication.data.PaymentMath
import com.example.otaapplication.data.PaymentMode
import com.example.otaapplication.data.PendingRow
import com.example.otaapplication.data.RemoteRow
import com.example.otaapplication.data.SyncTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap

/** The staff member's order number digit, read from the cloud `staff` table. */
data class StaffInfo(val code: Int, val name: String)

/**
 * One synced order table: its name, the columns read on pull (only what the phone needs) and
 * the JSON mapping. See supabase/migrations/20261108000000_orders.sql.
 */
class OrderTable<T>(
    val name: String,
    val columns: String,
    val toJson: (PendingRow<T>) -> JSONObject,
    val parse: (JSONObject) -> RemoteRow<T>
) {
    companion object {
        val ORDERS = OrderTable<OrderFormData>(
            name = "orders",
            columns = "id,order_no,order_date,buyer,supplier,items,remarks,delivery_ready,transport_to,cash_payment,less_disc,side,deleted,updated_at,client_updated_at,rev",
            toJson = { row ->
                // A deleted order keeps only its number and date in the cloud.
                val d = if (row.deleted) OrderFormData(date = row.value.date, offerNo = row.value.offerNo, items = emptyList()) else row.value
                JSONObject()
                    .put("id", row.id)
                    .put("order_no", d.offerNo)
                    .put("order_date", d.date)
                    .put("buyer", d.buyer)
                    .put("supplier", d.supplier)
                    .put("items", itemsToJson(d.items))
                    .put("remarks", d.remarks)
                    .put("delivery_ready", d.deliveryReady)
                    .put("transport_to", d.transportTo)
                    .put("cash_payment", d.cashPayment)
                    .put("less_disc", d.lessDisc)
                    .put("side", d.side)
                    .put("deleted", row.deleted)
                    .put("client_updated_at", row.updatedAt)
            },
            parse = { json ->
                remoteRow(json, OrderFormData(
                    date = json.text("order_date"),
                    offerNo = json.text("order_no"),
                    buyer = json.text("buyer"),
                    supplier = json.text("supplier"),
                    items = itemsFromJson(json.optJSONArray("items")),
                    remarks = json.text("remarks"),
                    deliveryReady = json.text("delivery_ready"),
                    transportTo = json.text("transport_to"),
                    cashPayment = json.text("cash_payment"),
                    lessDisc = json.text("less_disc"),
                    side = json.text("side")
                ))
            }
        )

        val BILLS = OrderTable<BillValue>(
            name = "bills",
            columns = "id,bill_no,bill_date,amount,lr_no,cd_percent,cd_amount,items,buyer,supplier,transport,gst_percent,discounts,deleted,updated_at,client_updated_at,rev",
            toJson = { row ->
                JSONObject()
                    .put("id", row.id)
                    .put("bill_no", row.value.billNo)
                    .put("bill_date", row.value.billDate ?: JSONObject.NULL)
                    .put("amount", row.value.amount ?: JSONObject.NULL)
                    .put("lr_no", row.value.lrNo)
                    .put("cd_percent", row.value.cdPercent ?: JSONObject.NULL)
                    .put("cd_amount", row.value.cdAmount ?: JSONObject.NULL)
                    .put("items", row.value.items.takeIf { it.isNotEmpty() }?.let(::itemsToJson) ?: JSONObject.NULL)
                    // Null (not "") when the parties come from the bill's orders: keeps rows small.
                    .put("buyer", row.value.buyer.ifBlank { null } ?: JSONObject.NULL)
                    .put("supplier", row.value.supplier.ifBlank { null } ?: JSONObject.NULL)
                    .put("transport", row.value.transport.ifBlank { null } ?: JSONObject.NULL)
                    .put("gst_percent", row.value.gstPercent ?: JSONObject.NULL)
                    .put("discounts", BillDiscount.toJson(row.value.discounts) ?: JSONObject.NULL)
                    .put("deleted", row.deleted)
                    .put("client_updated_at", row.updatedAt)
            },
            parse = { json ->
                remoteRow(json, BillValue(
                    billNo = json.text("bill_no"),
                    billDate = json.text("bill_date").ifBlank { null },
                    amount = json.number("amount"),
                    lrNo = json.text("lr_no"),
                    cdPercent = json.number("cd_percent"),
                    cdAmount = json.number("cd_amount"),
                    items = itemsFromJson(json.optJSONArray("items")),
                    buyer = json.text("buyer"),
                    supplier = json.text("supplier"),
                    transport = json.text("transport"),
                    gstPercent = json.number("gst_percent"),
                    discounts = BillDiscount.fromJson(json.optJSONArray("discounts"))
                ))
            }
        )

        val LINKS = OrderTable<LinkValue>(
            name = "order_bills",
            columns = "id,order_id,bill_id,deleted,updated_at,client_updated_at,rev",
            toJson = { row ->
                JSONObject()
                    .put("id", row.id)
                    .put("order_id", row.value.orderId)
                    .put("bill_id", row.value.billId)
                    .put("deleted", row.deleted)
                    .put("client_updated_at", row.updatedAt)
            },
            parse = { json -> remoteRow(json, LinkValue(json.getString("order_id"), json.getString("bill_id"))) }
        )

        /** See supabase/migrations/20261109000000_payment_advice.sql. */
        val ADVICES = OrderTable<AdviceValue>(
            name = "payment_advices",
            columns = "id,advice_no,pay_date,buyer,supplier,mode,reference,balance,balance_side,remarks,cheque_details,deleted,updated_at,client_updated_at,rev",
            toJson = { row ->
                val v = row.value
                // A deleted advice keeps only its number and date in the cloud.
                val keep = !row.deleted
                JSONObject()
                    .put("id", row.id)
                    .put("advice_no", v.adviceNo)
                    .put("pay_date", v.payDate ?: JSONObject.NULL)
                    .put("buyer", if (keep) v.buyer else "")
                    .put("supplier", if (keep) v.supplier else "")
                    .put("mode", if (keep) v.mode else "CASH")
                    .put("reference", if (keep) v.reference else "")
                    .put("balance", v.balanceAmount?.takeIf { keep } ?: JSONObject.NULL)
                    .put("balance_side", v.balanceSide?.takeIf { keep && v.balanceAmount != null } ?: JSONObject.NULL)
                    .put("remarks", if (keep) v.remarks else "")
                    .put("cheque_details", v.chequeDetails.toJson()?.takeIf { keep && v.mode == PaymentMode.CHEQUE.name } ?: JSONObject.NULL)
                    .put("deleted", row.deleted)
                    .put("client_updated_at", row.updatedAt)
            },
            parse = { json ->
                remoteRow(json, AdviceValue(
                    adviceNo = json.text("advice_no"),
                    payDate = json.text("pay_date").ifBlank { null },
                    buyer = json.text("buyer"),
                    supplier = json.text("supplier"),
                    mode = json.text("mode"),
                    reference = json.text("reference"),
                    balanceAmount = json.number("balance"),
                    balanceSide = json.text("balance_side").ifBlank { null },
                    remarks = json.text("remarks"),
                    chequeDetails = ChequeDetails.fromJson(json.optJSONObject("cheque_details").takeIf { json.text("mode") == PaymentMode.CHEQUE.name })
                ))
            }
        )

        val ADVICE_LINES = OrderTable<AdviceLineValue>(
            name = "advice_lines",
            columns = "id,advice_id,bill_id,paid,cd_percent,cd_amount,goods_return,rate_diff,claim,claim_note,other,other_note,deleted,updated_at,client_updated_at,rev",
            toJson = { row ->
                val a = row.value.amounts
                JSONObject()
                    .put("id", row.id)
                    .put("advice_id", row.value.adviceId)
                    .put("bill_id", row.value.billId)
                    .put("paid", a.paid)
                    .put("cd_percent", a.cdPercent ?: JSONObject.NULL)
                    .put("cd_amount", a.cdAmount ?: JSONObject.NULL)
                    .put("goods_return", a.goodsReturn ?: JSONObject.NULL)
                    .put("rate_diff", a.rateDiff ?: JSONObject.NULL)
                    .put("claim", a.claim ?: JSONObject.NULL)
                    .put("claim_note", a.claimNote)
                    .put("other", a.other ?: JSONObject.NULL)
                    .put("other_note", a.otherNote)
                    .put("deleted", row.deleted)
                    .put("client_updated_at", row.updatedAt)
            },
            parse = { json ->
                remoteRow(json, AdviceLineValue(
                    json.getString("advice_id"),
                    json.getString("bill_id"),
                    LineAmounts(
                        paid = json.number("paid") ?: 0.0,
                        cdPercent = json.number("cd_percent"),
                        cdAmount = json.number("cd_amount"),
                        goodsReturn = json.number("goods_return"),
                        rateDiff = json.number("rate_diff"),
                        claim = json.number("claim"),
                        claimNote = json.text("claim_note"),
                        other = json.number("other"),
                        otherNote = json.text("other_note")
                    )
                ))
            }
        )

        /** Items as compact arrays: [s.no, particulars, qty, rate] plus the unit code when set. */
        fun itemsToJson(items: List<OrderItem>) = JSONArray().apply {
            items.forEach {
                val row = JSONArray().put(it.serialNo).put(it.particulars).put(it.quantity).put(it.rate)
                if (it.unit.isNotEmpty()) row.put(it.unit)
                put(row)
            }
        }

        fun itemsFromJson(array: JSONArray?): List<OrderItem> {
            if (array == null) return emptyList()
            return (0 until array.length()).mapNotNull { i ->
                val item = array.optJSONArray(i) ?: return@mapNotNull null
                OrderItem(item.optString(0, ""), item.optString(1, ""), item.optString(2, ""), item.optString(3, ""), item.optString(4, ""))
            }
        }

        private fun <T> remoteRow(json: JSONObject, value: T): RemoteRow<T> {
            val serverUpdatedAt = json.getString("updated_at")
            return RemoteRow(
                id = json.getString("id"),
                value = value,
                deleted = json.optBoolean("deleted", false),
                clientUpdatedAt = if (json.isNull("client_updated_at")) SyncTime.toMillis(serverUpdatedAt) else json.getLong("client_updated_at"),
                serverUpdatedAt = serverUpdatedAt,
                rev = if (json.isNull("rev")) -1 else json.optLong("rev", -1)
            )
        }

        private fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key)

        /** Postgres numeric arrives as a JSON number (or a string for very large values). */
        private fun JSONObject.number(key: String): Double? =
            if (isNull(key)) null else optDouble(key).takeUnless { it.isNaN() || it.isInfinite() }
    }
}

/** Cloud database size against the plan quota, plus the agency-wide GST %. */
data class CloudUsage(
    val usedBytes: Long,
    val limitMb: Int,
    val warnPercent: Int,
    val percent: Double,
    /** Agency-wide GST % added to new bills (app_settings). */
    val gstPercent: Double = PaymentMath.DEFAULT_GST_PERCENT
) {
    val warning: Boolean get() = percent >= warnPercent
    val usedMb: Double get() = usedBytes / 1_048_576.0

    fun toJson(): String = JSONObject()
        .put("used_bytes", usedBytes).put("limit_mb", limitMb).put("warn_percent", warnPercent)
        .put("percent", percent).put("gst_percent", gstPercent).toString()

    companion object {
        fun parse(text: String?): CloudUsage? {
            val json = text?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
            if (!json.has("used_bytes")) return null
            return CloudUsage(
                usedBytes = json.optLong("used_bytes"),
                limitMb = json.optInt("limit_mb", 500),
                warnPercent = json.optInt("warn_percent", 80),
                percent = json.optDouble("percent", 0.0),
                gstPercent = json.optDouble("gst_percent", PaymentMath.DEFAULT_GST_PERCENT)
                    .takeIf { it.isFinite() && it in 0.0..100.0 } ?: PaymentMath.DEFAULT_GST_PERCENT
            )
        }
    }
}

/** Cloud side of orders, bills and bill links. */
interface OrderCloudApi {
    /** Rows changed after the cursor, oldest first. [afterId] breaks ties between equal timestamps. */
    suspend fun <T> pull(table: OrderTable<T>, after: String?, afterId: String?, limit: Int): List<RemoteRow<T>>

    /** Upserts rows (the server keeps a newer copy if it has one). */
    suspend fun <T> push(table: OrderTable<T>, rows: List<PendingRow<T>>)

    /** The signed-in user's staff code, or null when the owner hasn't added one. */
    suspend fun staff(userId: String): StaffInfo?

    /** Storage use and GST % (ota_cloud_status); null when not available. */
    suspend fun usage(): CloudUsage? = null

    /** Sets the agency-wide GST % for new bills (admins only; throws otherwise). */
    suspend fun updateGstPercent(percent: Double): Unit = throw UnsupportedOperationException("updateGstPercent")

    /**
     * The next agency-wide order number for the financial year of [orderDate] (e.g. 26270001).
     * Each call uses up a number. Throws [OrderLimitReached] once the year's 9999 are used.
     */
    suspend fun allocateOrderNo(orderDate: LocalDate): String = throw UnsupportedOperationException("allocateOrderNo")

    /**
     * The next agency-wide payment advice number for the financial year of [payDate], e.g. "26270001",
     * from the advices' own counter. Throws [AdviceLimitReached] once the year's 9999 are used.
     */
    suspend fun allocateAdviceNo(payDate: LocalDate): String = throw UnsupportedOperationException("allocateAdviceNo")

    /** Test account only: deletes all its cloud rows (ota_clear_test_data); returns rows removed per table. */
    suspend fun clearTestData(): Map<String, Int> = throw UnsupportedOperationException("clearTestData")

    /**
     * Hard-deletes rows in the cloud (ota_delete_rows): each row goes with its links / advice lines
     * and leaves a small tombstone so other devices remove it too, unless the cloud copy was edited
     * after the delete. Returns the ids the cloud kept for that reason.
     */
    suspend fun deleteRows(rows: List<Deletion>): Set<String> = throw UnsupportedOperationException("deleteRows")

    /** Tombstones logged after the cursor (ota_deletions), oldest first. */
    suspend fun pullDeletions(after: String?, afterId: String?, limit: Int): List<Deletion> = emptyList()

    /** The cloud's clock, no later than when the next call is served; null when unknown. See [DeltaPull]. */
    fun serverTime(): String? = null

    /**
     * One atomic compare-and-write (ota_apply_record_edit): every row is written only if each still has
     * the revision it was edited on; otherwise nothing is written and the current cloud rows come back
     * as conflicts. See supabase/migrations/20261228184334_edit_conflict_revisions.sql.
     */
    suspend fun applyRecordEdit(rows: List<RecordEdit>): RecordEditResult = throw UnsupportedOperationException("applyRecordEdit")

    /**
     * A record as the cloud has it now: the root row and the rows that go with it ([DeleteCascade]),
     * plus tombstones for the root and [ids] (rows this device has or deleted).
     */
    /** Cloud revision and edit time of each live row in [ids] (to learn the revision of a row uploaded the old way). */
    suspend fun revisions(table: String, ids: Collection<String>): Map<String, Pair<Long, Long>> = emptyMap()

    suspend fun fetchRecord(table: String, id: String, ids: Collection<Pair<String, String>>): List<CloudVersion> =
        throw UnsupportedOperationException("fetchRecord")

    /**
     * The sync health check's compact snapshot of [table]: every live row's id and revision (-1 when
     * [withRev] is false, use the client edit stamp), read in id pages.
     */
    suspend fun stamps(table: String, withRev: Boolean): Map<String, Long> = throw UnsupportedOperationException("stamps")

    /** [columns] of the live rows of [table] among [ids] (to download missing or outdated rows again). */
    suspend fun rowsById(table: String, columns: String, ids: Collection<String>): List<JSONObject> = throw UnsupportedOperationException("rowsById")

    /** Which of [ids] were deleted (have a tombstone in ota_deletions). */
    suspend fun tombstoned(ids: Collection<String>): Set<String> = throw UnsupportedOperationException("tombstoned")

    /**
     * Tells the cloud this device has read every order table and tombstone up to [through]
     * (ota_report_pull), so a purge waits for it. True when this device had been silent for over 60 days
     * (records settled meanwhile may have left the cloud unseen); null when the cloud lacks the call.
     */
    suspend fun reportPull(deviceId: String, through: String): Boolean? = null
}

/**
 * The pull watermark a device reports after a completed round: every listed table (the order tables
 * and the tombstones) has been read up to the oldest cursor, less the overlap a cursor allows for.
 * Null while any of them has not been read yet.
 */
object PullWatermark {
    fun through(cursors: List<String?>): String? {
        if (cursors.isEmpty() || cursors.any { it == null }) return null
        val oldest = cursors.filterNotNull().reduce { a, b -> if (SyncTime.later(a, b) == a) b else a }
        return SyncTime.minusSeconds(oldest, DeltaPull.OVERLAP_SECONDS)
    }

    /**
     * A report every [EVERY_MS] is enough: a late watermark only keeps settled groups in the cloud a
     * few hours longer, and quiet rounds stay one request per table.
     */
    const val EVERY_MS = 6 * 60 * 60 * 1000L

    fun due(lastReportedMillis: Long?, nowMillis: Long): Boolean =
        lastReportedMillis == null || nowMillis - lastReportedMillis >= EVERY_MS || nowMillis < lastReportedMillis
}

/**
 * One table's delta pull, page by page in (updated_at, id) order, so a slow link makes progress
 * and memory stays bounded. The cursor is saved after every applied page: an interrupted pull
 * resumes there instead of starting over.
 *
 * A saved cursor C means every row changed at or before C minus [OVERLAP_SECONDS] has been read
 * (the next pull starts there; the overlap covers transactions that commit out of order, up to a
 * minute, and rows sharing a timestamp across a page boundary). With [serverStart], the cloud's
 * clock before the first page was asked for, a finished pull moves C up to that time (less
 * [CLOCK_SLACK_SECONDS]) instead of to the newest row read: then a bulk change (an import, archive
 * marking) isn't downloaded again by every later round. Without it, C is the newest row read.
 */
object DeltaPull {
    const val OVERLAP_SECONDS = 60L
    /** Allowance for the HTTP `Date` clock running ahead of the database's. */
    const val CLOCK_SLACK_SECONDS = 60L
    const val MAX_PAGES = 100
    /**
     * Rows per pull request. Never above the cloud API's "max rows" (1000 on this project): a shorter
     * page than asked for means the end of the table.
     */
    const val PAGE_SIZE = 1000

    /** Where a pull from [saved] starts. */
    fun firstAfter(saved: String?): String? = saved?.let { SyncTime.minusSeconds(it, OVERLAP_SECONDS) }

    /** Pulls, applies and saves page by page; returns what [apply] reported changed. */
    suspend fun <R> run(
        saved: String?,
        serverStart: String?,
        pageSize: Int,
        fetch: suspend (after: String?, afterId: String?) -> List<R>,
        updatedAt: (R) -> String,
        id: (R) -> String,
        apply: suspend (List<R>) -> Int,
        save: suspend (String) -> Unit
    ): Int {
        val settled = serverStart?.let { SyncTime.minusSeconds(it, CLOCK_SLACK_SECONDS) }
        var after = firstAfter(saved)
        var afterId: String? = null
        var cursor = saved
        var changed = 0
        var pages = 0
        while (pages++ < MAX_PAGES) {
            val page = fetch(after, afterId)
            changed += apply(page)
            val complete = page.size < pageSize
            val newest = page.fold(null as String?) { acc, row -> SyncTime.later(acc, updatedAt(row)) }
            val reach = when {
                settled != null && complete -> settled
                newest == null -> null
                // Rows up to the settled time were all committed before the first page, so none is missed below it.
                settled != null -> if (SyncTime.later(newest, settled) == settled) newest else settled
                else -> newest
            }
            val next = reach?.let { SyncTime.later(cursor, it) }
            // Saved only after the page's rows were applied, so a failed round reads them again.
            if (next != null && next != cursor) {
                save(next)
                cursor = next
            }
            if (complete) break
            after = updatedAt(page.last())
            afterId = id(page.last())
        }
        return changed
    }
}

/**
 * Reads tables' pages ahead while a sync round applies them one table at a time, so on a slow
 * link the round trips overlap instead of queuing (at most [parallel] at once, within the
 * keep-alive pool). Each table streams its pages in order; [fetch] hands over a page read ahead
 * when it is the one asked for, otherwise (the cursor changed meanwhile) drops the stream and
 * reads directly. A failed read surfaces when its page is asked for, as a direct read would.
 * Start it only after the round's deletes are done, so a row pulled ahead can't bring back one
 * that was just deleted. [serverStart] is the cloud's clock before anything was read ahead.
 */
class PullAhead(private val scope: CoroutineScope, val serverStart: String?, parallel: Int = 4) {
    private class Page(val after: String?, val afterId: String?, val rows: Result<List<Any?>>)
    private class Stream(val pages: Channel<Page>, val job: Job)

    private val gate = Semaphore(parallel)
    private val streams = ConcurrentHashMap<String, Stream>()

    fun <R> start(
        key: String,
        saved: String?,
        pageSize: Int,
        read: suspend (after: String?, afterId: String?) -> List<R>,
        updatedAt: (R) -> String,
        id: (R) -> String
    ) {
        // Rendezvous: at most one page per table waits in memory.
        val pages = Channel<Page>(Channel.RENDEZVOUS)
        val job = scope.launch {
            var after = DeltaPull.firstAfter(saved)
            var afterId: String? = null
            try {
                repeat(DeltaPull.MAX_PAGES) {
                    val rows = try {
                        Result.success(gate.withPermit { read(after, afterId) })
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                    pages.send(Page(after, afterId, rows))
                    val list = rows.getOrNull() ?: return@launch
                    if (list.size < pageSize) return@launch
                    after = updatedAt(list.last())
                    afterId = id(list.last())
                }
            } finally {
                pages.close()
            }
        }
        streams.put(key, Stream(pages, job))?.cancel()
    }

    @Suppress("UNCHECKED_CAST")
    suspend fun <R> fetch(key: String, after: String?, afterId: String?, read: suspend (after: String?, afterId: String?) -> List<R>): List<R> {
        val stream = streams[key] ?: return read(after, afterId)
        val page = stream.pages.receiveCatching().getOrNull()
        if (page != null && page.after == after && page.afterId == afterId) return page.rows.getOrThrow() as List<R>
        streams.remove(key)?.cancel()
        return read(after, afterId)
    }

    /** Cancels whatever is still being read ahead. */
    fun stop() {
        streams.values.forEach { it.cancel() }
        streams.clear()
    }

    private fun Stream.cancel() {
        job.cancel()
        pages.cancel()
    }
}

/** All 9999 payment advice numbers of a financial year are used. */
class AdviceLimitReached(message: String) : Exception(message)

/** All 9999 order numbers of a financial year are used; new orders can't get a number. */
class OrderLimitReached(message: String) : Exception(message)

class PostgrestOrderApi(private val client: PostgrestClient) : OrderCloudApi {

    override suspend fun <T> pull(table: OrderTable<T>, after: String?, afterId: String?, limit: Int): List<RemoteRow<T>> {
        val filter = when {
            after == null -> ""
            afterId == null -> "&updated_at=gt.${Http.encode(after)}"
            else -> "&or=" + Http.encode("(updated_at.gt.\"$after\",and(updated_at.eq.\"$after\",id.gt.$afterId))")
        }
        val body = client.call("GET", "${table.name}?select=${table.columns}&order=updated_at.asc,id.asc&limit=$limit$filter")
        val array = JSONArray(body)
        return List(array.length()) { i -> table.parse(array.getJSONObject(i)) }
    }

    override suspend fun <T> push(table: OrderTable<T>, rows: List<PendingRow<T>>) {
        if (rows.isEmpty()) return
        client.call(
            "POST", "${table.name}?on_conflict=id",
            // Nothing is sent back: changes made elsewhere arrive with the next pull.
            mapOf("Prefer" to "resolution=merge-duplicates,return=minimal"),
            JSONArray().apply { rows.forEach { put(table.toJson(it)) } }.toString()
        )
    }

    override suspend fun staff(userId: String): StaffInfo? {
        val body = client.call("GET", "staff?select=code,name&user_id=eq.${Http.encode(userId)}")
        val array = JSONArray(body)
        if (array.length() == 0) return null
        val json = array.getJSONObject(0)
        return StaffInfo(json.getInt("code"), json.optString("name").takeUnless { json.isNull("name") }.orEmpty())
    }

    override suspend fun usage(): CloudUsage? =
        CloudUsage.parse(client.call("POST", "rpc/ota_cloud_status", body = "{}").trim().takeUnless { it == "null" })

    override suspend fun updateGstPercent(percent: Double) {
        require(percent in 0.0..100.0) { "GST must be 0 to 100 %" }
        val body = client.call(
            "PATCH", "app_settings?id=eq.true&select=gst_percent",
            mapOf("Prefer" to "return=representation"),
            JSONObject().put("gst_percent", PaymentMath.round2(percent)).toString()
        )
        // Row-level security hides the row from non-admins, so nothing is updated and nothing returned.
        if (JSONArray(body).length() == 0) throw CloudException("Only an admin can change the GST %", 403)
    }

    override suspend fun allocateOrderNo(orderDate: LocalDate): String {
        val body = try {
            client.call("POST", "rpc/ota_allocate_order_no", body = JSONObject().put("p_date", orderDate.toString()).toString())
        } catch (e: CloudException) {
            if (e.message.orEmpty().contains(ORDER_LIMIT_CODE)) {
                throw OrderLimitReached(
                    "All ${OrderNumber.FY_MAX_SERIAL} order numbers for FY ${OrderNumber.fyLabel(orderDate)} are used. " +
                        "No more orders can be numbered this financial year; contact the owner."
                )
            }
            throw e
        }
        val number = JSONTokener(body.trim()).nextValue() as? String
        if (number == null || !OrderNumber.isFy(number)) throw CloudException("Unexpected order number from the cloud: $body", 200)
        return number
    }

    override suspend fun allocateAdviceNo(payDate: LocalDate): String {
        val body = try {
            client.call("POST", "rpc/ota_allocate_advice_no", body = JSONObject().put("p_date", payDate.toString()).toString())
        } catch (e: CloudException) {
            if (e.message.orEmpty().contains(ADVICE_LIMIT_CODE)) {
                throw AdviceLimitReached(
                    "All ${OrderNumber.FY_MAX_SERIAL} payment advice numbers for FY ${OrderNumber.fyLabel(payDate)} are used. " +
                        "No more advices can be numbered this financial year; contact the owner."
                )
            }
            throw e
        }
        val number = JSONTokener(body.trim()).nextValue() as? String
        if (number == null || !AdviceNumber.isFy(number)) throw CloudException("Unexpected advice number from the cloud: $body", 200)
        return number
    }

    override suspend fun clearTestData(): Map<String, Int> {
        val json = JSONObject(client.call("POST", "rpc/ota_clear_test_data", body = "{}").trim())
        return json.keys().asSequence().associateWith { json.optInt(it) }
    }

    override suspend fun deleteRows(rows: List<Deletion>): Set<String> {
        if (rows.isEmpty()) return emptySet()
        val payload = JSONArray().apply {
            rows.forEach { put(JSONObject().put("table", it.table).put("id", it.id).put("at", it.at)) }
        }
        val json = JSONObject(client.call("POST", "rpc/ota_delete_rows", body = JSONObject().put("p_rows", payload).toString()).trim())
        val kept = json.optJSONArray("kept") ?: JSONArray()
        return (0 until kept.length()).mapTo(HashSet()) { kept.getString(it) }
    }

    override suspend fun pullDeletions(after: String?, afterId: String?, limit: Int): List<Deletion> {
        val filter = when {
            after == null -> ""
            afterId == null -> "&updated_at=gt.${Http.encode(after)}"
            else -> "&or=" + Http.encode("(updated_at.gt.\"$after\",and(updated_at.eq.\"$after\",id.gt.$afterId))")
        }
        val array = JSONArray(client.call("GET", "ota_deletions?select=id,tbl,client_updated_at,updated_at,rev&order=updated_at.asc,id.asc&limit=$limit$filter"))
        return List(array.length()) { i ->
            val json = array.getJSONObject(i)
            Deletion(json.getString("tbl"), json.getString("id"), json.optLong("client_updated_at"), json.getString("updated_at"), baseRev = json.optLong("rev", -1))
        }
    }

    override fun serverTime(): String? = client.serverTime()

    override suspend fun applyRecordEdit(rows: List<RecordEdit>): RecordEditResult {
        val payload = JSONArray().apply { rows.forEach { put(it.toJson()) } }
        val json = JSONObject(client.call("POST", "rpc/ota_apply_record_edit", body = JSONObject().put("p_rows", payload).toString()).trim())
        return RecordEditResult(CloudVersion.list(json.optJSONArray("applied")), CloudVersion.list(json.optJSONArray("conflicts")))
    }

    override suspend fun revisions(table: String, ids: Collection<String>): Map<String, Pair<Long, Long>> {
        val out = HashMap<String, Pair<Long, Long>>()
        for (chunk in ids.distinct().chunked(100)) {
            val array = JSONArray(client.call("GET", "$table?select=id,rev,client_updated_at&id=in.(${chunk.joinToString(",")})"))
            for (i in 0 until array.length()) array.getJSONObject(i).let {
                if (it.has("rev")) out[it.getString("id")] = it.getLong("rev") to it.optLong("client_updated_at")
            }
        }
        return out
    }

    override suspend fun fetchRecord(table: String, id: String, ids: Collection<Pair<String, String>>): List<CloudVersion> {
        val out = ArrayList<CloudVersion>()
        val root = JSONArray(client.call("GET", "$table?select=*&id=eq.${Http.encode(id)}"))
        for (i in 0 until root.length()) out += CloudVersion(table, id, root.getJSONObject(i), null)
        for ((child, column) in DeleteCascade.children(table)) {
            val array = JSONArray(client.call("GET", "$child?select=*&$column=eq.${Http.encode(id)}&order=id.asc"))
            for (i in 0 until array.length()) array.getJSONObject(i).let { out += CloudVersion(child, it.getString("id"), it, null) }
        }
        val live = out.mapTo(HashSet()) { it.id }
        val wanted = (ids.map { it.second } + id).filter { it !in live }.distinct()
        for (chunk in wanted.chunked(100)) {
            val array = JSONArray(client.call("GET", "ota_deletions?select=*&id=in.(${chunk.joinToString(",")})"))
            for (i in 0 until array.length()) array.getJSONObject(i).let { out += CloudVersion(it.getString("tbl"), it.getString("id"), null, it) }
        }
        return out
    }

    override suspend fun stamps(table: String, withRev: Boolean): Map<String, Long> {
        val out = LinkedHashMap<String, Long>()
        var after: String? = null
        var pages = 0
        while (pages++ < STAMP_MAX_PAGES) {
            val columns = if (withRev) "id,rev" else "id,client_updated_at,updated_at"
            val path = "$table?select=$columns&deleted=is.false&order=id.asc&limit=${DeltaPull.PAGE_SIZE}" +
                (after?.let { "&id=gt.$it" } ?: "")
            val page = JSONArray(client.call("GET", path))
            for (i in 0 until page.length()) page.getJSONObject(i).let {
                out[it.getString("id")] = when {
                    withRev -> it.getLong("rev")
                    it.isNull("client_updated_at") -> SyncTime.toMillis(it.getString("updated_at"))
                    else -> it.getLong("client_updated_at")
                }
            }
            if (page.length() == 0) return out
            after = page.getJSONObject(page.length() - 1).getString("id")
        }
        throw CloudException("Health check could not finish reading $table", 200)
    }

    override suspend fun rowsById(table: String, columns: String, ids: Collection<String>): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        for (chunk in ids.distinct().chunked(100)) {
            val array = JSONArray(client.call("GET", "$table?select=$columns&deleted=is.false&id=in.(${chunk.joinToString(",")})"))
            for (i in 0 until array.length()) out += array.getJSONObject(i)
        }
        return out
    }

    override suspend fun tombstoned(ids: Collection<String>): Set<String> {
        val out = HashSet<String>()
        for (chunk in ids.distinct().chunked(100)) {
            val array = JSONArray(client.call("GET", "ota_deletions?select=id&id=in.(${chunk.joinToString(",")})"))
            for (i in 0 until array.length()) out += array.getJSONObject(i).getString("id")
        }
        return out
    }

    override suspend fun reportPull(deviceId: String, through: String): Boolean? = try {
        val body = JSONObject().put("p_device", deviceId).put("p_through", through).toString()
        JSONObject(client.call("POST", "rpc/ota_report_pull", body = body).trim()).optBoolean("expired")
    } catch (e: CloudException) {
        if (e.missingInCloud) null else throw e
    }

    private companion object {
        /** 1000 pages of 1000 ids: far more rows than a free-tier table holds. */
        const val STAMP_MAX_PAGES = 1000
        const val ORDER_LIMIT_CODE = "ORDER_LIMIT_REACHED"
        const val ADVICE_LIMIT_CODE = "ADVICE_LIMIT_REACHED"
    }
}
