package com.example.otaapplication.cloud

import com.example.otaapplication.data.RemoteScanProfile
import com.example.otaapplication.data.ScanProfileLocal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Cloud side of the shared bill-scan learning (table scan_profiles, see supabase/migrations). */
interface ScanProfileApi {
    suspend fun pull(after: String?, afterId: String?, limit: Int): List<RemoteScanProfile>
    suspend fun get(supplierId: String): RemoteScanProfile?

    /** Null when the supplier already has a row (another device created it first). */
    suspend fun insert(supplierId: String, json: String): RemoteScanProfile?

    /** Null when the row is no longer at revision [rev] (another device wrote first) or is gone. */
    suspend fun update(supplierId: String, rev: Long, json: String): RemoteScanProfile?
}

class PostgrestScanProfileApi(private val client: PostgrestClient) : ScanProfileApi {
    override suspend fun pull(after: String?, afterId: String?, limit: Int): List<RemoteScanProfile> {
        val filter = when {
            after == null -> ""
            afterId == null -> "&updated_at=gt.${Http.encode(after)}"
            else -> "&or=" + Http.encode("(updated_at.gt.\"$after\",and(updated_at.eq.\"$after\",supplier_id.gt.$afterId))")
        }
        return parse(client.call("GET", "$TABLE?select=$COLUMNS&order=updated_at.asc,supplier_id.asc&limit=$limit$filter"))
    }

    override suspend fun get(supplierId: String): RemoteScanProfile? =
        parse(client.call("GET", "$TABLE?select=$COLUMNS&supplier_id=eq.$supplierId")).firstOrNull()

    override suspend fun insert(supplierId: String, json: String): RemoteScanProfile? = try {
        parse(
            client.call(
                "POST", "$TABLE?select=$COLUMNS", RETURN,
                JSONObject().put("supplier_id", supplierId).put("profile", JSONObject(json)).toString()
            )
        ).firstOrNull()
    } catch (e: CloudException) {
        if (e.duplicateKey) null else throw e
    }

    override suspend fun update(supplierId: String, rev: Long, json: String): RemoteScanProfile? = parse(
        client.call(
            "PATCH", "$TABLE?supplier_id=eq.$supplierId&rev=eq.$rev&select=$COLUMNS", RETURN,
            JSONObject().put("profile", JSONObject(json)).toString()
        )
    ).firstOrNull()

    private fun parse(body: String): List<RemoteScanProfile> {
        val array = JSONArray(body)
        return List(array.length()) { i ->
            val o = array.getJSONObject(i)
            RemoteScanProfile(o.getString("supplier_id"), o.getJSONObject("profile").toString(), o.getLong("rev"), o.getString("updated_at"))
        }
    }

    private companion object {
        const val TABLE = ScanProfileSync.TABLE
        const val COLUMNS = "supplier_id,profile,rev,updated_at"
        val RETURN = mapOf("Prefer" to "return=representation")
    }
}

/**
 * One round of scan-learning sync: pull profiles changed elsewhere (merged with what this phone
 * learned meanwhile), then send this phone's changed profiles. A send only lands on the revision
 * it was merged with; when another device wrote first, its copy is read, merged in and sent again,
 * so no device's learning is lost. Until the cloud has the table (its migration not run yet)
 * learning just stays on the phone.
 */
class ScanProfileSync(
    private val local: ScanProfileLocal,
    private val api: ScanProfileApi,
    /** This table's pull cursor (see [DeltaPull]), kept with the data set's other cursors. */
    private val loadCursor: () -> String?,
    private val saveCursor: (String) -> Unit,
    private val pageSize: Int = DeltaPull.PAGE_SIZE,
    private val serverTime: () -> String? = { null }
) {
    /** Profiles changed on this phone by the round. */
    suspend fun sync(): Int = try {
        val pulled = DeltaPull.run(
            saved = io { loadCursor() },
            serverStart = serverTime(),
            pageSize = pageSize,
            fetch = { after, afterId -> api.pull(after, afterId, pageSize) },
            updatedAt = { it.updatedAt },
            id = { it.supplierId },
            apply = { page -> io { local.applyRemote(page) } },
            save = { io { saveCursor(it) } }
        )
        pulled + push()
    } catch (e: CloudException) {
        if (e.missingInCloud || e.code == "PGRST204" || e.code == "42703") 0 else throw e
    }

    private suspend fun push(): Int {
        var changed = 0
        for (start in io { local.dirty() }) {
            var row = start
            for (attempt in 1..MAX_ATTEMPTS) {
                val json = row.profile.toJson()
                val stored = try {
                    if (row.rev == 0L) api.insert(row.supplierId, json) else api.update(row.supplierId, row.rev, json)
                } catch (e: CloudException) {
                    // 23503: the supplier isn't in the cloud (not sent yet, or deleted): try again next round.
                    if (e.code == "23503") break else throw e
                }
                if (stored != null) {
                    io { local.markPushed(row.supplierId, json, stored.rev) }
                    break
                }
                val theirs = api.get(row.supplierId)
                if (theirs == null) {
                    if (row.rev == 0L) break
                    // The row went with its supplier.
                    io { local.remove(row.supplierId) }
                    changed++
                    break
                }
                changed += io { local.applyRemote(listOf(theirs)) }
                row = io { local.get(row.supplierId) }?.takeIf { it.dirty } ?: break
            }
        }
        return changed
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    companion object {
        const val TABLE = "scan_profiles"
        private const val MAX_ATTEMPTS = 3
    }
}
