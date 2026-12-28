package com.example.otaapplication.data

import com.example.otaapplication.cloud.EditRecords
import net.zetetic.database.sqlcipher.SQLiteDatabase

/**
 * Hard deletes on this phone (docs/desktop-sync-contract.md, "Deleting"). A delete removes the row
 * and the rows that only make sense with it ([DeleteCascade]) at once, and queues a small note in
 * `pending_deletions` until the cloud has it (ota_delete_rows). Deletes made on other devices
 * arrive as tombstones and remove the local row unless it was edited here after the delete.
 * Nothing deleted is ever kept as a row.
 */
object LocalDeletions {
    const val TABLE = "pending_deletions"

    const val CREATE = "CREATE TABLE IF NOT EXISTS $TABLE (id TEXT PRIMARY KEY NOT NULL, tbl TEXT NOT NULL, deleted_at INTEGER NOT NULL)"

    /**
     * Deletes [id] from [table] with its children. With [queue] the cloud is told on the next sync
     * (not for rows that never reached it, e.g. an order still waiting for its number).
     * Returns false if there was no such row.
     */
    fun delete(db: SQLiteDatabase, table: String, id: String, now: Long, queue: Boolean = true): Boolean {
        val edited = editedAt(db, table, id) ?: return false
        val at = maxOf(now, edited)
        if (queue) {
            val rev = cloudRev(db, table, id)
            val (rootTable, rootId) = recordOf(db, table, id)
            enqueue(db, table, id, at, rev, rootTable, rootId)
            // With a known revision the cloud is asked to delete exactly what this phone had (see EditGuard).
            if (rev >= 0) for ((child, column) in DeleteCascade.children(table)) {
                db.rawQuery("SELECT id, cloud_rev FROM $child WHERE $column = ? AND cloud_rev <> 0", arrayOf(id)).use { c ->
                    while (c.moveToNext()) enqueue(db, child, c.getString(0), at, c.getLong(1), table, id)
                }
            }
        }
        removeLocal(db, table, id)
        return true
    }

    /**
     * Queues a delete for a row this phone no longer has (e.g. removed from the order history file).
     * [baseRev] is the cloud revision it had (-1 unknown); [rootTable] / [rootId] the record it was part of.
     */
    fun enqueue(db: SQLiteDatabase, table: String, id: String, at: Long, baseRev: Long = -1, rootTable: String? = null, rootId: String? = null) {
        require(table in DeleteCascade.TABLES) { "Unknown table $table" }
        db.execSQL(
            "INSERT INTO $TABLE (id, tbl, deleted_at, base_rev, root_tbl, root_id) VALUES (?, ?, ?, ?, ?, ?) " +
                "ON CONFLICT(id) DO UPDATE SET tbl = excluded.tbl, deleted_at = max($TABLE.deleted_at, excluded.deleted_at), " +
                "base_rev = excluded.base_rev, root_tbl = excluded.root_tbl, root_id = excluded.root_id",
            arrayOf<Any?>(id, table, at, baseRev, rootTable ?: table, rootId ?: id)
        )
    }

    /** The record a row is part of: a line its advice, a bill link its order, others themselves. */
    fun recordOf(db: SQLiteDatabase, table: String, id: String): Pair<String, String> = when (table) {
        "advice_lines" -> db.rawQuery("SELECT advice_id FROM advice_lines WHERE id = ?", arrayOf(id)).use { c -> if (c.moveToFirst()) "payment_advices" to c.getString(0) else null }
        "order_bills" -> db.rawQuery("SELECT order_id FROM order_bills WHERE id = ?", arrayOf(id)).use { c -> if (c.moveToFirst()) "orders" to c.getString(0) else null }
        else -> null
    } ?: (table to id)

    private fun cloudRev(db: SQLiteDatabase, table: String, id: String): Long =
        if (table !in EditRecords.TABLES) -1
        else db.rawQuery("SELECT cloud_rev FROM $table WHERE id = ?", arrayOf(id)).use { c -> if (c.moveToFirst()) c.getLong(0) else -1 }

    /** Deletes queued for the record [rootId]: its own and its rows'. */
    fun queuedUnder(db: SQLiteDatabase, rootId: String): List<Deletion> =
        db.rawQuery("SELECT $COLUMNS FROM $TABLE WHERE id = ? OR root_id = ?", arrayOf(rootId, rootId)).use(::read)

    fun queued(db: SQLiteDatabase, ids: Collection<String>): List<Deletion> = ids.distinct().chunked(500).flatMap { chunk ->
        db.rawQuery("SELECT $COLUMNS FROM $TABLE WHERE id IN (${chunk.joinToString(",") { "?" }})", chunk.toTypedArray()).use(::read)
    }

    fun drop(db: SQLiteDatabase, ids: Collection<String>) = ids.forEach { db.delete(TABLE, "id = ?", arrayOf(it)) }

    private const val COLUMNS = "id, tbl, deleted_at, base_rev, root_tbl, root_id"

    private fun read(c: android.database.Cursor): List<Deletion> = buildList {
        while (c.moveToNext()) add(Deletion(c.getString(1), c.getString(0), c.getLong(2), "", c.getLong(3), c.getString(4), c.getString(5)))
    }

    fun removeLocal(db: SQLiteDatabase, table: String, id: String) {
        require(table in DeleteCascade.TABLES) { "Unknown table $table" }
        for ((child, column) in DeleteCascade.children(table)) db.delete(child, "$column = ?", arrayOf(id))
        db.delete(table, "id = ?", arrayOf(id))
    }

    /**
     * A delete made on another device (or an old app's deleted = true row): removes the local row
     * unless it was edited here after [at] (that edit wins and is uploaded). Returns true if removed.
     */
    fun applyRemote(db: SQLiteDatabase, table: String, id: String, at: Long): Boolean {
        if (table !in DeleteCascade.TABLES) return false
        val edited = editedAt(db, table, id) ?: return false
        if (edited > at) return false
        removeLocal(db, table, id)
        return true
    }

    /** True when this phone deleted [id] at or after [editedAt]: a pulled copy must not bring it back. */
    fun blocks(db: SQLiteDatabase, id: String, editedAt: Long): Boolean =
        db.rawQuery("SELECT 1 FROM $TABLE WHERE id = ? AND deleted_at >= ?", arrayOf(id, editedAt.toString())).use { it.moveToFirst() }

    fun pending(db: SQLiteDatabase, limit: Int): List<Deletion> =
        db.rawQuery("SELECT $COLUMNS FROM $TABLE ORDER BY deleted_at, id LIMIT $limit", null).use(::read)

    fun pendingCount(db: SQLiteDatabase): Int =
        db.rawQuery("SELECT COUNT(*) FROM $TABLE", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    /** The cloud has these deletes; ones made again meanwhile stay queued. */
    fun markSent(db: SQLiteDatabase, rows: List<Deletion>) {
        db.beginTransaction()
        try {
            rows.forEach { db.delete(TABLE, "id = ? AND deleted_at = ?", arrayOf(it.id, it.at.toString())) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun editedAt(db: SQLiteDatabase, table: String, id: String): Long? {
        require(table in DeleteCascade.TABLES) { "Unknown table $table" }
        return db.rawQuery("SELECT updated_at FROM $table WHERE id = ?", arrayOf(id)).use { c -> if (c.moveToFirst()) c.getLong(0) else null }
    }
}
