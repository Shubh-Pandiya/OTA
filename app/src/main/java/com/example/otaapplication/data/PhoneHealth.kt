package com.example.otaapplication.data

import com.example.otaapplication.cloud.CatalogJson
import com.example.otaapplication.cloud.EditRecords
import com.example.otaapplication.cloud.HealthLocal
import com.example.otaapplication.cloud.LocalStamp
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.json.JSONObject

/**
 * The phone side of the sync health check ([com.example.otaapplication.cloud.SyncHealth]). A phone
 * can't know which settled records the laptop archived, so any settled record missing from the
 * cloud counts as cleaned up there (the phone keeps its copy).
 */
class PhoneHealth(
    private val helper: OtaDatabase,
    private val orders: LocalOrders,
    private val catalog: CatalogRepository,
    private val records: LocalRecords
) : HealthLocal {
    private val db: SQLiteDatabase get() = helper.writableDatabase
    private val parties = PartyType.entries.associateBy { it.table }

    override fun stamps(table: String): Map<String, LocalStamp> {
        val out = HashMap<String, LocalStamp>()
        val sql = if (table in parties) "SELECT id, updated_at, sync_pending FROM $table WHERE is_deleted = 0"
        else "SELECT id, cloud_rev, sync_pending FROM ${BillSql.syncTable(table)} WHERE is_deleted = 0" + if (table == "orders") " AND length(id) = 36" else ""
        db.rawQuery(sql, null).use { c -> while (c.moveToNext()) out[c.getString(0)] = LocalStamp(c.getLong(1), c.getInt(2) != 0) }
        return out
    }

    override fun queuedDeletes(): Set<String> =
        db.rawQuery("SELECT id FROM ${LocalDeletions.TABLE}", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }

    override fun open(): OpenRecords.Keep {
        fun ids(sql: String) = db.rawQuery(sql, null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
        fun links(sql: String) = db.rawQuery(sql, null).use { c ->
            buildList { while (c.moveToNext()) add(OpenRecords.Link(c.getString(0), c.getString(1), c.getString(2))) }
        }
        val orders = ids("SELECT id FROM orders WHERE is_deleted = 0 AND length(id) = 36 AND offer_no <> ''")
        val bills = db.rawQuery("SELECT id, amount FROM bills WHERE is_deleted = 0", null).use { c ->
            buildMap { while (c.moveToNext()) put(c.getString(0), if (c.isNull(1)) null else c.getDouble(1)) }
        }
        val settled = db.rawQuery(
            "SELECT l.bill_id, SUM(l.paid + COALESCE(l.cd_amount, 0) + COALESCE(l.goods_return, 0) + COALESCE(l.rate_diff, 0) + COALESCE(l.claim, 0) + COALESCE(l.other, 0)) " +
                "FROM advice_lines l JOIN payment_advices a ON a.id = l.advice_id WHERE l.is_deleted = 0 AND a.is_deleted = 0 GROUP BY l.bill_id",
            null
        ).use { c -> buildMap { while (c.moveToNext()) put(c.getString(0), c.getDouble(1)) } }
        return OpenRecords.keep(
            orders, bills, settled,
            links("SELECT id, order_id, bill_id FROM order_bills WHERE is_deleted = 0"),
            ids("SELECT id FROM payment_advices WHERE is_deleted = 0 AND advice_no <> ''"),
            links("SELECT id, advice_id, bill_id FROM advice_lines WHERE is_deleted = 0")
        )
    }

    override fun archived(table: String): Set<String>? = null

    override fun restoreMissing(table: String, rows: List<JSONObject>): Set<String> {
        if (rows.isEmpty()) return emptySet()
        return if (table == "orders") orders.history.locked { restore(table, rows) } else restore(table, rows)
    }

    private fun restore(table: String, rows: List<JSONObject>): Set<String> {
        val type = parties[table]
        val name = type?.table ?: BillSql.syncTable(table)
        db.beginTransaction()
        try {
            val ids = rows.map { it.getString("id") }
            val queued = LocalDeletions.queued(db, ids).mapTo(HashSet()) { it.id }
            fun exists(id: String) = db.rawQuery("SELECT 1 FROM $name WHERE id = ?", arrayOf(id)).use { it.moveToFirst() }
            val inHistory = if (table == "orders") orders.contentOf(ids).keys else emptySet()
            val absent = rows.filter { row ->
                val id = row.getString("id")
                !row.optBoolean("deleted") && id !in queued && id !in inHistory && !exists(id)
            }
            if (type != null) {
                catalog.mergePulled(type, absent.map { CatalogJson.parse(it, type) })
            } else {
                records.applyCloudRows(table, absent)
                records.setRevs(table, absent.associate { it.getString("id") to it.getLong("rev") }, onlySynced = true)
            }
            val restored = absent.map { it.getString("id") }.filterTo(HashSet(), ::exists)
            db.setTransactionSuccessful()
            return restored
        } finally {
            db.endTransaction()
        }
    }
}
