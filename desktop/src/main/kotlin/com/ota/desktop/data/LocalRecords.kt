package com.ota.desktop.data

import com.example.otaapplication.OrderFormData
import com.example.otaapplication.cloud.EditConflict
import com.example.otaapplication.cloud.EditRecords
import com.example.otaapplication.cloud.LocalRow
import com.example.otaapplication.cloud.RecordRow
import com.example.otaapplication.cloud.RecordStore
import com.example.otaapplication.cloud.RowState
import com.example.otaapplication.data.AdviceDraft
import com.example.otaapplication.data.AdviceLineValue
import com.example.otaapplication.data.AdviceValue
import com.example.otaapplication.data.BalanceSide
import com.example.otaapplication.data.Deletion
import com.example.otaapplication.data.PaymentMode
import com.ota.desktop.db.Db
import com.ota.desktop.db.one
import com.ota.desktop.db.query
import com.ota.desktop.db.update
import com.ota.desktop.db.uuidArray
import org.json.JSONObject
import java.time.LocalDate

/** The laptop side of [com.example.otaapplication.cloud.EditGuard], over the local sync tables. */
class LocalRecords(private val db: Db, private val orders: OrderStore, private val payments: PaymentStore) : RecordStore {

    private fun local(table: String) = LocalSyncTable.of(table).local

    override fun states(table: String, ids: Collection<String>): Map<String, RowState> {
        if (ids.isEmpty()) return emptyMap()
        return db.read { c ->
            val out = HashMap<String, RowState>()
            Deletions.queued(c, ids).forEach { out[it.id] = RowState(true, it.baseRev, deletedHere = true) }
            c.query("select id, sync_pending, cloud_rev from ${local(table)} where id = any(?) and not deleted", uuidArray(ids.distinct())) {
                it.getObject(1).toString() to RowState(it.getBoolean(2), it.getLong(3))
            }.forEach { (id, s) -> out[id] = s }
            out
        }
    }

    override fun localRows(table: String, column: String, value: String): List<LocalRow> =
        db.read { c -> LocalSyncTable.of(table).localRows(c, column, value) }

    override fun queuedDeletions(rootId: String): List<Deletion> = db.read { c -> Deletions.queuedUnder(c, rootId) }

    override fun setRevs(table: String, revs: Map<String, Long>, onlySynced: Boolean) = db.tx { c ->
        val extra = if (onlySynced) " and not sync_pending" else ""
        revs.forEach { (id, rev) -> c.update("update ${local(table)} set cloud_rev = ? where id = ?::uuid$extra", rev, id) }
    }

    override fun markForPush(table: String, id: String, baseRev: Long) {
        db.tx { c -> c.update("update ${local(table)} set cloud_rev = ?, sync_pending = true where id = ?::uuid", baseRev, id) }
    }

    override fun queueDeletion(deletion: Deletion) = db.tx { c -> Deletions.enqueue(c, deletion) }

    override fun dropDeletions(ids: Collection<String>) = db.tx { c -> Deletions.drop(c, ids) }

    override fun clearPending(table: String, ids: Collection<String>) = db.tx { c ->
        // server_updated_at too: the cloud's version must be applied over these rows even if it didn't change.
        if (ids.isNotEmpty()) c.update("update ${local(table)} set sync_pending = false, server_updated_at = null where id = any(?)", uuidArray(ids.distinct()))
    }

    override fun applyCloudRows(table: String, rows: List<JSONObject>) {
        fun <T> apply(t: LocalSyncTable<T>) = t.applyPulled(db, rows.map { t.cloud.parse(it) })
        apply(LocalSyncTable.of(table))
    }

    override fun removeLocal(table: String, id: String) {
        // As a tombstone newer than any edit: gone here, nothing queued for the cloud.
        db.tx { c -> Deletions.applyRemote(c, table, id, Long.MAX_VALUE) }
    }

    override fun copyAsNew(table: String, mine: List<RecordRow>): String? {
        val root = mine.firstOrNull { it.table == table && it.values != null } ?: return null
        return when (val value = EditRecords.decode(table, root.values!!)) {
            is OrderFormData -> {
                orders.create(value.copy(offerNo = ""), "")
                "your version is saved as a new order and gets its number on the next sync."
            }
            is AdviceValue -> {
                val lines = mine.filter { it.table == "advice_lines" && it.values != null }
                    .mapNotNull { EditRecords.decode(it.table, it.values!!) as? AdviceLineValue }
                    .filter { orders.bill(it.billId) != null }
                if (lines.isEmpty()) return null
                // Cheque images never sync: the copy takes this laptop's files before the original row can go.
                val images = db.read { c -> c.one("select images from ${local(table)} where id = ?::uuid", root.id) { AdviceImages.split(it.getString(1)) } }.orEmpty()
                val (imageKey, imageIds) = AdviceImages.copyToDraft(root.id, images)
                payments.save(
                    AdviceDraft(
                        payDate = value.payDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: LocalDate.now(),
                        buyer = value.buyer, supplier = value.supplier, mode = PaymentMode.parse(value.mode), reference = value.reference,
                        balanceAmount = value.balanceAmount, balanceSide = BalanceSide.parse(value.balanceSide), remarks = value.remarks,
                        lines = lines.map { it.billId to it.amounts }, images = imageIds, chequeDetails = value.chequeDetails
                    ),
                    imageDraftKey = imageKey
                )
                "your version is saved as a new payment advice and gets its number on the next sync."
            }
            else -> null
        }
    }

    override fun saveConflict(conflict: EditConflict) {
        db.tx { c ->
            c.update(
            "insert into sync_conflicts (id, tbl, data, detected_at) values (?::uuid, ?, ?, ?) " +
                "on conflict (id) do update set tbl = excluded.tbl, data = excluded.data, detected_at = excluded.detected_at",
                conflict.id, conflict.table, conflict.toJson(), conflict.detectedAt
            )
        }
    }

    override fun conflicts(): List<EditConflict> = db.read { c ->
        c.query("select data from sync_conflicts order by detected_at") { runCatching { EditConflict.fromJson(it.getString(1)) }.getOrNull() }.filterNotNull()
    }

    override fun deleteConflict(id: String) {
        db.tx { c -> c.update("delete from sync_conflicts where id = ?::uuid", id) }
    }

    fun count(): Int = db.read { c -> c.one("select count(*) from sync_conflicts") { it.getInt(1) } ?: 0 }

    /** "Bill 4471" for a line or link, for display. */
    fun billLabel(billId: String): String? = runCatching { orders.bill(billId)?.let { "Bill ${it.billNo}" } }.getOrNull()
}
