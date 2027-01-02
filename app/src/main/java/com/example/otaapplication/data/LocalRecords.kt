package com.example.otaapplication.data

import android.content.ContentValues
import android.database.Cursor
import com.example.otaapplication.AdviceNumber
import com.example.otaapplication.OrderFormData
import com.example.otaapplication.cloud.EditConflict
import com.example.otaapplication.cloud.EditRecords
import com.example.otaapplication.cloud.LocalRow
import com.example.otaapplication.cloud.OrderTable
import com.example.otaapplication.cloud.RecordRow
import com.example.otaapplication.cloud.RecordStore
import com.example.otaapplication.cloud.RowState
import com.example.otaapplication.data.BillSql.doubleOrNull
import com.example.otaapplication.data.BillSql.stringOrNull
import org.json.JSONObject
import java.time.LocalDate
import java.util.UUID

/** The phone side of [com.example.otaapplication.cloud.EditGuard]: orders (history file + index), bills, advices. */
class LocalRecords(
    private val helper: OtaDatabase,
    private val orders: LocalOrders,
    private val payments: PaymentRepository
) : RecordStore {
    private val db get() = helper.writableDatabase

    override fun states(table: String, ids: Collection<String>): Map<String, RowState> {
        if (ids.isEmpty()) return emptyMap()
        val out = HashMap<String, RowState>()
        LocalDeletions.queued(db, ids).forEach { out[it.id] = RowState(true, it.baseRev, deletedHere = true) }
        ids.distinct().chunked(500).forEach { chunk ->
            db.rawQuery(
                "SELECT id, sync_pending, cloud_rev FROM ${BillSql.syncTable(table)} WHERE id IN (${chunk.joinToString(",") { "?" }})",
                chunk.toTypedArray()
            ).use { c -> while (c.moveToNext()) out[c.getString(0)] = RowState(c.getInt(1) != 0, c.getLong(2)) }
        }
        return out
    }

    override fun localRows(table: String, column: String, value: String): List<LocalRow> {
        require(column in setOf("id", "order_id", "bill_id", "advice_id")) { column }
        val t = BillSql.syncTable(table)
        val meta = "updated_at, cloud_rev, sync_pending"
        fun <T> rows(cloud: OrderTable<T>, sql: String, read: (Cursor) -> T): List<LocalRow> =
            db.rawQuery("SELECT id, $meta, $sql FROM $t WHERE $column = ?", arrayOf(value)).use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val id = c.getString(0)
                        add(LocalRow(table, id, EditRecords.toJson(cloud, id, read(c)), c.getLong(1), c.getLong(2), c.getInt(3) != 0))
                    }
                }
            }
        return when (table) {
            "orders" -> {
                val refs = db.rawQuery("SELECT id, $meta FROM orders WHERE $column = ? AND length(id) = 36", arrayOf(value)).use { c ->
                    buildList { while (c.moveToNext()) add(listOf(c.getString(0), c.getLong(1), c.getLong(2), c.getInt(3))) }
                }
                val content = orders.contentOf(refs.map { it[0] as String })
                refs.mapNotNull { r ->
                    val id = r[0] as String
                    content[id]?.let { LocalRow(table, id, EditRecords.toJson(OrderTable.ORDERS, id, it), r[1] as Long, r[2] as Long, r[3] != 0) }
                }
            }
            "bills" -> rows(OrderTable.BILLS, "bill_no, bill_date, amount, lr_no, cd_percent, cd_amount, items, buyer, supplier, transport, gst_percent, discounts") { c ->
                BillValue(
                    c.getString(4), c.stringOrNull(5), c.doubleOrNull(6), c.stringOrNull(7).orEmpty(), c.doubleOrNull(8), c.doubleOrNull(9),
                    BillSql.itemsFromText(c.stringOrNull(10)), c.stringOrNull(11).orEmpty(), c.stringOrNull(12).orEmpty(), c.stringOrNull(13).orEmpty(),
                    c.doubleOrNull(14), BillDiscount.fromText(c.stringOrNull(15))
                )
            }
            "order_bills" -> rows(OrderTable.LINKS, "order_id, bill_id") { c -> LinkValue(c.getString(4), c.getString(5)) }
            "payment_advices" -> rows(OrderTable.ADVICES, "advice_no, pay_date, buyer, supplier, mode, reference, balance_amount, balance_side, remarks, cheque_details") { c ->
                AdviceValue(c.getString(4), c.stringOrNull(5), c.getString(6), c.getString(7), c.getString(8), c.getString(9), c.doubleOrNull(10), c.stringOrNull(11), c.getString(12),
                    ChequeDetails.fromStorage(c.stringOrNull(13)))
            }
            "advice_lines" -> rows(OrderTable.ADVICE_LINES, "advice_id, bill_id, paid, cd_percent, cd_amount, goods_return, rate_diff, claim, claim_note, other, other_note") { c ->
                AdviceLineValue(
                    c.getString(4), c.getString(5),
                    LineAmounts(c.getDouble(6), c.doubleOrNull(7), c.doubleOrNull(8), c.doubleOrNull(9), c.doubleOrNull(10), c.doubleOrNull(11), c.stringOrNull(12).orEmpty(),
                        c.doubleOrNull(13), c.stringOrNull(14).orEmpty())
                )
            }
            else -> emptyList()
        }
    }

    override fun queuedDeletions(rootId: String): List<Deletion> = LocalDeletions.queuedUnder(db, rootId)

    override fun setRevs(table: String, revs: Map<String, Long>, onlySynced: Boolean) = tx {
        val extra = if (onlySynced) " AND sync_pending = 0" else ""
        revs.forEach { (id, rev) -> db.execSQL("UPDATE ${BillSql.syncTable(table)} SET cloud_rev = ? WHERE id = ?$extra", arrayOf<Any>(rev, id)) }
    }

    override fun markForPush(table: String, id: String, baseRev: Long) {
        db.update(BillSql.syncTable(table), ContentValues().apply { put("cloud_rev", baseRev); put("sync_pending", 1) }, "id = ?", arrayOf(id))
    }

    override fun queueDeletion(deletion: Deletion) =
        LocalDeletions.enqueue(db, deletion.table, deletion.id, deletion.at, deletion.baseRev, deletion.rootTable, deletion.rootId)

    override fun dropDeletions(ids: Collection<String>) = LocalDeletions.drop(db, ids)

    override fun clearPending(table: String, ids: Collection<String>) = tx {
        ids.forEach { db.update(BillSql.syncTable(table), ContentValues().apply { put("sync_pending", 0) }, "id = ?", arrayOf(it)) }
    }

    override fun applyCloudRows(table: String, rows: List<JSONObject>) {
        fun <T> parse(t: OrderTable<T>): List<RemoteRow<T>> = rows.map { t.parse(it) }
        when (table) {
            "orders" -> orders.applyPulled(parse(OrderTable.ORDERS))
            "bills" -> orders.index.applyRemoteBills(parse(OrderTable.BILLS))
            "order_bills" -> orders.index.applyRemoteLinks(parse(OrderTable.LINKS))
            "payment_advices" -> payments.applyRemoteAdvices(parse(OrderTable.ADVICES))
            "advice_lines" -> payments.applyRemoteLines(parse(OrderTable.ADVICE_LINES))
        }
    }

    override fun removeLocal(table: String, id: String) {
        // As a tombstone newer than any edit: gone here, nothing queued for the cloud.
        val gone = listOf(Deletion(table, id, Long.MAX_VALUE))
        when (table) {
            "orders" -> orders.applyDeletions(gone)
            "bills", "order_bills" -> orders.index.applyDeletions(gone)
            "payment_advices", "advice_lines" -> payments.applyDeletions(gone)
        }
    }

    override fun copyAsNew(table: String, mine: List<RecordRow>): String? {
        val root = mine.firstOrNull { it.table == table && it.values != null } ?: return null
        return when (val value = EditRecords.decode(table, root.values!!)) {
            is OrderFormData -> {
                val uuid = UUID.randomUUID().toString()
                orders.history.locked {
                    orders.history.upsert(OrderJson.historyEntry(value.copy(offerNo = ""), uuid, "", null))
                    orders.reindex()
                }
                "your version is saved as a new order and gets its number on the next sync."
            }
            is AdviceValue -> {
                val lines = mine.filter { it.table == "advice_lines" && it.values != null }
                    .mapNotNull { EditRecords.decode(it.table, it.values!!) as? AdviceLineValue }
                    .filter { BillSql.billById(db, it.billId) != null }
                if (lines.isEmpty()) return null
                payments.save(
                    AdviceDraft(
                        payDate = value.payDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: LocalDate.now(),
                        buyer = value.buyer, supplier = value.supplier, mode = PaymentMode.parse(value.mode), reference = value.reference,
                        balanceAmount = value.balanceAmount, balanceSide = BalanceSide.parse(value.balanceSide), remarks = value.remarks,
                        lines = lines.map { it.billId to it.amounts }, chequeDetails = value.chequeDetails
                    ),
                    AdviceNumber.PENDING
                )
                "your version is saved as a new payment advice and gets its number on the next sync."
            }
            else -> null
        }
    }

    override fun saveConflict(conflict: EditConflict) {
        db.insertWithOnConflict(CONFLICTS, null, ContentValues().apply {
            put("id", conflict.id); put("tbl", conflict.table); put("data", conflict.toJson()); put("detected_at", conflict.detectedAt)
        }, net.zetetic.database.sqlcipher.SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun conflicts(): List<EditConflict> =
        helper.readableDatabase.rawQuery("SELECT data FROM $CONFLICTS ORDER BY detected_at", null).use { c ->
            buildList { while (c.moveToNext()) runCatching { EditConflict.fromJson(c.getString(0)) }.getOrNull()?.let(::add) }
        }

    override fun deleteConflict(id: String) {
        db.delete(CONFLICTS, "id = ?", arrayOf(id))
    }

    fun conflictCount(): Int =
        helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM $CONFLICTS", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    /** Bill number for a line or link, for display. */
    fun billLabel(billId: String): String? = BillSql.billById(helper.readableDatabase, billId)?.let { "Bill ${it.billNo}" }

    private fun tx(block: () -> Unit) {
        db.beginTransaction()
        try {
            block()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    companion object {
        const val CONFLICTS = "sync_conflicts"
        const val CREATE_CONFLICTS =
            "CREATE TABLE IF NOT EXISTS $CONFLICTS (id TEXT PRIMARY KEY NOT NULL, tbl TEXT NOT NULL, data TEXT NOT NULL, detected_at INTEGER NOT NULL)"
    }
}
