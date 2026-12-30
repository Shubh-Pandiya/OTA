package com.ota.desktop.data

import com.example.otaapplication.cloud.CatalogJson
import com.example.otaapplication.cloud.HealthLocal
import com.example.otaapplication.cloud.LocalStamp
import com.example.otaapplication.data.OpenRecords
import com.example.otaapplication.data.PartyType
import com.ota.desktop.db.Db
import com.ota.desktop.db.one
import com.ota.desktop.db.query
import com.ota.desktop.db.update
import org.json.JSONObject

/** The laptop side of the sync health check ([com.example.otaapplication.cloud.SyncHealth]), on the data set in use. */
/** [archives]: this laptop archives in the cloud (an admin, or the test login on its own data). */
class LocalHealth(private val db: Db, private val catalog: CatalogStore, private val archives: Boolean = true) : HealthLocal {
    private val parties = PartyType.entries.associateBy { it.table }

    override fun stamps(table: String): Map<String, LocalStamp> = db.read { c ->
        if (table in parties) {
            c.query("select id, client_updated_at, sync_pending from ${safe(table)} where not deleted") { it.getString(1) to LocalStamp(it.getLong(2), it.getBoolean(3)) }.toMap()
        } else {
            c.query("select id, cloud_rev, sync_pending from ${safe(table)} where not deleted") { it.getString(1) to LocalStamp(it.getLong(2), it.getBoolean(3)) }.toMap()
        }
    }

    override fun queuedDeletes(): Set<String> = db.read { c -> c.query("select id from pending_deletions") { it.getString(1) }.toHashSet() }

    override fun open(): OpenRecords.Keep = OpenItems.keep(db)

    override fun archived(table: String): Set<String>? = if (!archives) null else db.read { c ->
        c.query("select id from ${safe(table)} where archived_updated_at = server_updated_at and not sync_pending") { it.getString(1) }.toHashSet()
    }

    override fun restoreMissing(table: String, rows: List<JSONObject>): Set<String> {
        if (rows.isEmpty()) return emptySet()
        parties[table]?.let { type -> return catalog.restoreMissing(type, rows.map { CatalogJson.parse(it, type) }) }
        return restoreMissing(LocalSyncTable.of(table), rows)
    }

    private fun <T> restoreMissing(table: LocalSyncTable<T>, rows: List<JSONObject>): Set<String> = db.tx { c ->
        val name = table.local
        c.update("lock table $name, pending_deletions in share row exclusive mode")
        val remote = rows.map(table.cloud.parse)
        val queued = Deletions.queued(c, remote.map { it.id }).mapTo(HashSet()) { it.id }
        buildSet {
            for (row in remote) {
                if (row.deleted || row.id in queued || c.one("select 1 from $name where id = ?::uuid", row.id) { true } == true) continue
                val savepoint = c.setSavepoint()
                try {
                    if (table.applyOne(c, row)) {
                        c.update("update $name set cloud_rev = ? where id = ?::uuid", row.rev, row.id)
                        add(row.id)
                    }
                } catch (e: java.sql.SQLException) {
                    if (e.sqlState !in setOf("23503", "23505")) throw e
                    c.rollback(savepoint)
                }
                c.releaseSavepoint(savepoint)
            }
        }
    }

    private fun safe(table: String): String {
        require(table in parties || LocalSyncTable.ALL.any { it.local == table }) { "Unknown table $table" }
        return table
    }
}
