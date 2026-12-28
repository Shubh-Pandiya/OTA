package com.ota.desktop.data

import com.example.otaapplication.cloud.EditRecords
import com.example.otaapplication.data.DeleteCascade
import com.example.otaapplication.data.Deletion
import com.ota.desktop.db.Db
import com.ota.desktop.db.one
import com.ota.desktop.db.query
import com.ota.desktop.db.update
import java.sql.Connection

/**
 * Hard deletes (docs/desktop-sync-contract.md, "Deleting"). A delete removes the row and the rows
 * that only make sense with it ([DeleteCascade]) at once, and queues a small note in
 * pending_deletions until the cloud has it (ota_delete_rows). Deletes made elsewhere arrive as
 * tombstones and remove the local row unless it was edited here after the delete.
 */
object Deletions {
    /**
     * Deletes [id] from [table] with its children. With [queue] the cloud is told on the next sync
     * (not for rows that never reached it, e.g. an order still waiting for its number).
     */
    fun delete(c: Connection, table: String, id: String, queue: Boolean = true): Boolean {
        require(table in DeleteCascade.TABLES) { "Unknown table $table" }
        val edited = c.one("select client_updated_at from $table where id = ?::uuid", id) { it.getLong(1) }
        if (queue) {
            // Never older than the row's last edit, so the cloud lets this delete win over it.
            val at = maxOf(System.currentTimeMillis(), edited ?: 0L)
            val rev = cloudRev(c, table, id)
            val (rootTable, rootId) = recordOf(c, table, id)
            enqueue(c, Deletion(table, id, at, baseRev = rev, rootTable = rootTable, rootId = rootId))
            // With a known revision the cloud is asked to delete exactly what this laptop had (see EditGuard).
            if (rev >= 0) for ((child, column) in DeleteCascade.children(table)) {
                c.query("select id, cloud_rev from $child where $column = ?::uuid and cloud_rev <> 0", id) { it.getObject(1).toString() to it.getLong(2) }
                    .forEach { (childId, childRev) -> enqueue(c, Deletion(child, childId, at, baseRev = childRev, rootTable = table, rootId = id)) }
            }
        }
        removeLocal(c, table, id)
        return edited != null
    }

    /** Queues (or re-queues) a delete; a later delete time wins, the revision and record are replaced. */
    fun enqueue(c: Connection, d: Deletion) {
        c.update(
            "insert into pending_deletions (id, tbl, deleted_at, base_rev, root_tbl, root_id) values (?::uuid, ?, ?, ?, ?, ?::uuid) " +
                "on conflict (id) do update set tbl = excluded.tbl, deleted_at = greatest(pending_deletions.deleted_at, excluded.deleted_at), " +
                "base_rev = excluded.base_rev, root_tbl = excluded.root_tbl, root_id = excluded.root_id",
            d.id, d.table, d.at, d.baseRev, d.rootTable ?: d.table, d.rootId ?: d.id
        )
    }

    /** The record a row is part of: a line its advice, a bill link its order, others themselves. */
    fun recordOf(c: Connection, table: String, id: String): Pair<String, String> = when (table) {
        "advice_lines" -> c.one("select advice_id from advice_lines where id = ?::uuid", id) { "payment_advices" to it.getObject(1).toString() }
        "order_bills" -> c.one("select order_id from order_bills where id = ?::uuid", id) { "orders" to it.getObject(1).toString() }
        else -> null
    } ?: (table to id)

    private fun cloudRev(c: Connection, table: String, id: String): Long =
        if (table !in EditRecords.TABLES) -1 else c.one("select cloud_rev from $table where id = ?::uuid", id) { it.getLong(1) } ?: -1

    /** Deletes queued for the record [rootId]: its own and its rows'. */
    fun queuedUnder(c: Connection, rootId: String): List<Deletion> =
        c.query("select $COLUMNS from pending_deletions where id = ?::uuid or root_id = ?::uuid", rootId, rootId, map = ::read)

    fun queued(c: Connection, ids: Collection<String>): List<Deletion> =
        if (ids.isEmpty()) emptyList() else c.query("select $COLUMNS from pending_deletions where id = any(?)", com.ota.desktop.db.uuidArray(ids.distinct()), map = ::read)

    fun drop(c: Connection, ids: Collection<String>) = ids.forEach { c.update("delete from pending_deletions where id = ?::uuid", it) }

    private const val COLUMNS = "id, tbl, deleted_at, base_rev, root_tbl, root_id"

    private fun read(rs: java.sql.ResultSet) = Deletion(
        rs.getString("tbl"), rs.getObject("id").toString(), rs.getLong("deleted_at"), "", rs.getLong("base_rev"),
        rs.getString("root_tbl"), rs.getObject("root_id")?.toString()
    )

    private fun removeLocal(c: Connection, table: String, id: String) {
        for ((child, column) in DeleteCascade.children(table)) c.update("delete from $child where $column = ?::uuid", id)
        c.update("delete from $table where id = ?::uuid", id)
    }

    /**
     * A delete made on another device (or an old app's deleted = true row): removes the local row
     * unless it was edited here after [at] (that edit wins and is uploaded). Returns true if removed.
     */
    fun applyRemote(c: Connection, table: String, id: String, at: Long): Boolean {
        if (table !in DeleteCascade.TABLES) return false
        val edited = c.one("select client_updated_at from $table where id = ?::uuid", id) { it.getLong(1) } ?: return false
        if (edited > at) return false
        removeLocal(c, table, id)
        return true
    }

    fun applyPulled(db: Db, rows: List<Deletion>): Int = db.tx { c -> rows.count { applyRemote(c, it.table, it.id, it.at) } }

    /** True when this device deleted [id] at or after [editedAt]: a pulled copy must not bring it back. */
    fun blocks(c: Connection, id: String, editedAt: Long): Boolean =
        c.one("select 1 from pending_deletions where id = ?::uuid and deleted_at >= ?", id, editedAt) { true } ?: false

    fun pending(db: Db, limit: Int): List<Deletion> = db.read { c ->
        c.query("select $COLUMNS from pending_deletions order by deleted_at, id limit $limit", map = ::read)
    }

    fun pendingCount(c: Connection): Int = c.one("select count(*) from pending_deletions") { it.getInt(1) } ?: 0

    /** The cloud has these deletes; ones made again meanwhile stay queued. */
    fun markSent(db: Db, rows: List<Deletion>) = db.tx { c ->
        rows.forEach { c.update("delete from pending_deletions where id = ?::uuid and deleted_at = ?", it.id, it.at) }
    }
}
