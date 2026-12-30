package com.example.otaapplication.cloud

import com.example.otaapplication.data.OpenRecords
import com.example.otaapplication.data.PartyType
import org.json.JSONArray
import org.json.JSONObject

data class LocalStamp(val stamp: Long, val pending: Boolean)

enum class HealthKind(val title: String, val fixed: Boolean = false) {
    DIFFERENT("Versions differ"),
    MISSING_HERE("Missing here; not restored"),
    MISSING_IN_CLOUD("Missing from cloud; not restored"),
    DELETED_ELSEWHERE("Deleted elsewhere; local copy untouched"),
    LOCAL_ONLY("Settled; cloud copy not found"),
    NOT_IN_CLOUD("Unpaid here; not in the cloud (may be settled on the laptop)"),
    DOWNLOADED("Downloaded again", true),
    UPLOADED("Uploaded again", true)
}

data class HealthItem(val kind: HealthKind, val table: String, val id: String, val label: String)

data class HealthReport(
    val at: Long,
    val checked: Int = 0,
    val cleanedUp: Int = 0,
    val items: List<HealthItem> = emptyList(),
    val more: Int = 0,
    val error: String? = null,
    val needsLook: Int = items.count { !it.kind.fixed } + more,
    val downloaded: Int = items.count { it.kind == HealthKind.DOWNLOADED },
    val uploaded: Int = items.count { it.kind == HealthKind.UPLOADED }
) {
    fun summary(): String = if (error != null) "Check incomplete: $error" else if (needsLook + downloaded + uploaded == 0) {
        "No discrepancies found across $checked records."
    } else {
        "Checked $checked records: $downloaded downloaded, $uploaded uploaded, $needsLook to review."
    }

    fun toJson(): String = JSONObject().put("at", at).put("checked", checked).put("cleaned_up", cleanedUp)
        .put("more", more).put("error", error ?: JSONObject.NULL).put("needs_look", needsLook)
        .put("downloaded", downloaded).put("uploaded", uploaded)
        .put("items", JSONArray().apply {
            items.forEach { put(JSONObject().put("kind", it.kind.name).put("table", it.table).put("id", it.id).put("label", it.label)) }
        }).toString()

    companion object {
        const val EVERY_MS = 30L * 24 * 60 * 60 * 1000
        private const val RETRY_MS = 24L * 60 * 60 * 1000
        const val MAX_ITEMS = 200

        fun due(last: HealthReport?, now: Long): Boolean =
            last == null || now - last.at !in 0 until (if (last.error != null) RETRY_MS else EVERY_MS)

        fun parse(text: String?): HealthReport? = text?.let {
            runCatching {
                val json = JSONObject(it)
                val array = json.getJSONArray("items")
                HealthReport(json.getLong("at"), json.getInt("checked"), json.getInt("cleaned_up"),
                    List(array.length()) { i ->
                        val row = array.getJSONObject(i)
                        HealthItem(HealthKind.valueOf(row.getString("kind")), row.getString("table"), row.getString("id"), row.getString("label"))
                    }, json.getInt("more"), if (json.isNull("error")) null else json.getString("error"),
                    json.getInt("needs_look"), json.getInt("downloaded"), json.getInt("uploaded"))
            }.getOrNull()
        }
    }
}

interface HealthLocal {
    fun stamps(table: String): Map<String, LocalStamp>
    fun queuedDeletes(): Set<String>
    fun open(): OpenRecords.Keep
    /**
     * Rows this device archived in the cloud; null when it does not archive (phones, and laptops
     * not signed in as an admin). Only an archiving laptop holds every record, so only it uploads an
     * open record the cloud lacks; any other device may simply have missed its payment.
     */
    fun archived(table: String): Set<String>?
    /** Inserts only absent rows; returns the ids actually inserted. */
    fun restoreMissing(table: String, rows: List<JSONObject>): Set<String>
}

/** Separate from normal sync: no cursor resets, deletes, upserts of existing rows, or pending edits sent. */
class SyncHealth(
    private val api: OrderCloudApi,
    private val local: HealthLocal,
    private val records: RecordStore,
    private val clock: () -> Long = System::currentTimeMillis
) {
    suspend fun run(): HealthReport {
        val items = ArrayList<HealthItem>()
        var checked = 0
        var cleaned = 0
        val conflictIds = records.conflicts().flatMapTo(HashSet()) { listOf(it.id) + it.mine.map { r -> r.id } + it.theirs.map { r -> r.id } }
        val queued = local.queuedDeletes()
        val open = local.open()
        val tables = PartyType.entries.map { it.table } + EditRecords.TABLES
        for (table in tables) {
            val revised = table in EditRecords.TABLES
            val cloud = api.stamps(table, withRev = revised)
            val here = local.stamps(table)
            val missingHere = cloud.keys - here.keys
            val missingCloud = here.keys - cloud.keys
            checked += here.size + missingHere.size
            fun add(kind: HealthKind, id: String, row: JSONObject? = null) {
                val label = row?.let {
                    listOf("order_no", "bill_no", "advice_no", "name").firstNotNullOfOrNull { key ->
                        it.optString(key).takeIf { value -> !it.isNull(key) && value.isNotBlank() }
                    }
                }
                items += HealthItem(kind, table, id, label ?: id)
            }
            for ((id, stamp) in here) {
                val theirs = cloud[id] ?: continue
                if (stamp.stamp != theirs || stamp.pending || id in conflictIds) add(HealthKind.DIFFERENT, id)
            }
            for (chunk in missingHere.chunked(100)) {
                val eligible = chunk.filterNot { it in queued || it in conflictIds }
                val rows = if (eligible.isEmpty()) emptyList() else {
                    val columns = if (revised) EditRecords.table(table).columns else CatalogJson.COLUMNS
                    val deleted = api.tombstoned(eligible)
                    api.rowsById(table, columns, eligible.filterNot { it in deleted })
                }
                val restored = local.restoreMissing(table, rows)
                val byId = rows.associateBy { it.getString("id") }
                chunk.forEach { add(if (it in restored) HealthKind.DOWNLOADED else HealthKind.MISSING_HERE, it, byId[it]) }
            }
            if (missingCloud.isEmpty()) continue
            val archived = if (revised) local.archived(table) else emptySet()
            val deleted = api.tombstoned(missingCloud)
            for (id in missingCloud) {
                when {
                    id in deleted -> add(HealthKind.DELETED_ELSEWHERE, id)
                    id in conflictIds || id in queued || here.getValue(id).pending -> add(HealthKind.MISSING_IN_CLOUD, id)
                    !revised -> add(HealthKind.MISSING_IN_CLOUD, id)
                    id !in open.of(table) -> if (archived == null || id in archived) cleaned++ else add(HealthKind.LOCAL_ONLY, id)
                    archived == null -> add(HealthKind.NOT_IN_CLOUD, id, records.localRows(table, "id", id).singleOrNull()?.values)
                    else -> {
                        val row = records.localRows(table, "id", id).singleOrNull()
                        val restored = row != null && !row.pending && row.baseRev == here.getValue(id).stamp &&
                            EditRecords.parentsOf(EditRecords.decode(table, row.values)).none { it in queued || it in conflictIds } &&
                            restoreCloud(row)
                        add(if (restored) HealthKind.UPLOADED else HealthKind.MISSING_IN_CLOUD, id, row?.values)
                    }
                }
            }
        }
        items.sortWith(compareBy({ it.kind }, { it.table }, { it.label }))
        return HealthReport(clock(), checked, cleaned, items.take(HealthReport.MAX_ITEMS),
            (items.size - HealthReport.MAX_ITEMS).coerceAtLeast(0), needsLook = items.count { !it.kind.fixed },
            downloaded = items.count { it.kind == HealthKind.DOWNLOADED }, uploaded = items.count { it.kind == HealthKind.UPLOADED })
    }

    private suspend fun restoreCloud(row: LocalRow): Boolean {
        // Revision zero means neither a row nor a tombstone may exist when the server locks the tables.
        // Do not retry on a newer or deleted revision.
        return try {
            val result = api.applyRecordEdit(listOf(RecordEdit(row.table, row.id, 0, "upsert",
                JSONObject(row.values.toString()).put("client_updated_at", row.updatedAt))))
            result.conflicts.isEmpty() && result.applied.any { it.table == row.table && it.id == row.id && it.live }
        } catch (e: CloudException) {
            if (!e.duplicateKey && e.code != "23503") throw e
            false
        }
    }
}
