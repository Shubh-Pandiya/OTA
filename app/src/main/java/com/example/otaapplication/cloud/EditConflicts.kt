package com.example.otaapplication.cloud

import com.example.otaapplication.AdviceNumber
import com.example.otaapplication.OrderFormData
import com.example.otaapplication.OrderItem
import com.example.otaapplication.data.AdviceLineValue
import com.example.otaapplication.data.AdviceValue
import com.example.otaapplication.data.BillValue
import com.example.otaapplication.data.DeleteCascade
import com.example.otaapplication.data.Deletion
import com.example.otaapplication.data.LinkValue
import com.example.otaapplication.data.PendingRow
import com.example.otaapplication.data.RemoteRow
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/*
 * Edit conflicts (supabase/migrations/20261228184334_edit_conflict_revisions.sql). Every cloud row of
 * orders, bills, advices and their links / lines carries a revision the server bumps on each write.
 * A device remembers the revision it last saw per row and sends its edit only "if the row is still at
 * that revision". When it isn't (another device saved first, or deleted the record), nothing is
 * overwritten: the record is set aside as a conflict that shows both versions until someone chooses.
 * Rows whose revision this device doesn't know yet (data from before this version) and apps from
 * before it still sync by edit time (last write wins).
 */

/** A row or tombstone as the cloud has it now. */
data class CloudVersion(val table: String, val id: String, val row: JSONObject?, val deletion: JSONObject?) {
    val live: Boolean get() = row != null
    val rev: Long get() = (row ?: deletion)?.optLong("rev", 0) ?: 0
    val updatedBy: String? get() = (row ?: deletion)?.let { if (it.isNull("updated_by")) null else it.optString("updated_by").ifBlank { null } }
    val editedAt: Long get() = (row ?: deletion)?.optLong("client_updated_at", 0) ?: 0

    fun toRecordRow() = RecordRow(table, id, row?.let(EditRecords::syncFields), rev, updatedBy, editedAt)

    companion object {
        fun list(array: JSONArray?): List<CloudVersion> = (0 until (array?.length() ?: 0)).map { i ->
            val json = array!!.getJSONObject(i)
            CloudVersion(json.getString("table"), json.getString("id"), json.optJSONObject("current"), json.optJSONObject("deletion"))
        }
    }
}

/** One row of [OrderCloudApi.applyRecordEdit]: op is "upsert", "delete" or "check". */
data class RecordEdit(val table: String, val id: String, val baseRev: Long, val op: String, val values: JSONObject? = null) {
    fun toJson(): JSONObject = JSONObject().put("table", table).put("id", id).put("base_rev", baseRev).put("op", op)
        .apply { values?.let { put("values", it) } }
}

data class RecordEditResult(val applied: List<CloudVersion>, val conflicts: List<CloudVersion>)

/**
 * One row of one side of a conflict, as cloud JSON. [values] null = deleted (or never there).
 * [edited]: on "mine", a change made on this device that hasn't reached the cloud.
 */
data class RecordRow(
    val table: String,
    val id: String,
    val values: JSONObject?,
    val rev: Long = -1,
    val by: String? = null,
    val at: Long = 0,
    val edited: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().put("table", table).put("id", id).put("rev", rev).put("at", at).put("edited", edited)
        .put("values", values ?: JSONObject.NULL).put("by", by ?: JSONObject.NULL)

    companion object {
        fun fromJson(json: JSONObject) = RecordRow(
            json.getString("table"), json.getString("id"), json.optJSONObject("values"), json.optLong("rev", -1),
            if (json.isNull("by")) null else json.optString("by"), json.optLong("at"), json.optBoolean("edited")
        )
    }
}

/** A record (an order, bill or advice with its lines / links) edited both here and elsewhere. */
data class EditConflict(
    val table: String,
    val id: String,
    val mine: List<RecordRow>,
    val theirs: List<RecordRow>,
    /** Who made the other version, for display ("Varun", "You, on another device"). */
    val theirsBy: String,
    val detectedAt: Long
) {
    val mineRoot: RecordRow? get() = mine.firstOrNull { it.id == id }
    val theirsRoot: RecordRow? get() = theirs.firstOrNull { it.id == id }
    val mineDeleted: Boolean get() = mineRoot?.values == null
    val theirsDeleted: Boolean get() = theirsRoot?.values == null
    val mineAt: Long get() = mine.filter { it.edited }.maxOfOrNull { it.at } ?: mine.maxOfOrNull { it.at } ?: 0
    val theirsAt: Long get() = theirs.maxOfOrNull { it.at } ?: 0

    fun toJson(): String = JSONObject().put("table", table).put("id", id).put("by", theirsBy).put("detected_at", detectedAt)
        .put("mine", JSONArray().apply { mine.forEach { put(it.toJson()) } })
        .put("theirs", JSONArray().apply { theirs.forEach { put(it.toJson()) } }).toString()

    companion object {
        fun fromJson(text: String): EditConflict {
            val json = JSONObject(text)
            fun rows(key: String) = json.optJSONArray(key)?.let { a -> (0 until a.length()).map { RecordRow.fromJson(a.getJSONObject(it)) } }.orEmpty()
            return EditConflict(json.getString("table"), json.getString("id"), rows("mine"), rows("theirs"), json.optString("by"), json.optLong("detected_at"))
        }
    }
}

/** A local row's sync state. [deletedHere]: the row is gone here and its delete waits to be sent. */
data class RowState(val pending: Boolean, val baseRev: Long, val deletedHere: Boolean = false)

/** A local row with its sync state, as cloud JSON. */
data class LocalRow(val table: String, val id: String, val values: JSONObject, val updatedAt: Long, val baseRev: Long, val pending: Boolean)

/** What each platform's local database does for [EditGuard]. Table names are the cloud's. */
interface RecordStore {
    /** Live rows and queued deletes among [ids]. */
    fun states(table: String, ids: Collection<String>): Map<String, RowState>
    /** Live local rows of [table] where [column] = [value] ("id" for one row). */
    fun localRows(table: String, column: String, value: String): List<LocalRow>
    /** Deletes waiting to be sent for the record [rootId] (its own and its rows'). */
    fun queuedDeletions(rootId: String): List<Deletion>
    /** Records the cloud revision of rows (with [onlySynced], only of rows with no local edit). */
    fun setRevs(table: String, revs: Map<String, Long>, onlySynced: Boolean)
    /** The row will be sent again as edited on [baseRev]. */
    fun markForPush(table: String, id: String, baseRev: Long)
    fun queueDeletion(deletion: Deletion)
    fun dropDeletions(ids: Collection<String>)
    fun clearPending(table: String, ids: Collection<String>)
    /** Writes cloud rows here as synced (rows are the cloud's JSON). */
    fun applyCloudRows(table: String, rows: List<JSONObject>)
    /** Removes a row and its children here without telling the cloud. */
    fun removeLocal(table: String, id: String)
    /** Saves [mine] as a new record (new id, number from the cloud later); returns what was made, or null. */
    fun copyAsNew(table: String, mine: List<RecordRow>): String?
    fun saveConflict(conflict: EditConflict)
    fun conflicts(): List<EditConflict>
    fun deleteConflict(id: String)
}

/** Pure rules, unit-tested. */
object EditRecords {
    enum class Pull { APPLY, SKIP, CONFLICT }

    val TABLES = listOf("orders", "bills", "order_bills", "payment_advices", "advice_lines")

    /** A pulled row against the local one: apply it, ignore it (already seen / set aside), or a conflict. */
    fun onPulled(local: RowState?, remoteRev: Long, setAside: Boolean): Pull = when {
        setAside -> Pull.SKIP
        local == null || remoteRev < 0 -> Pull.APPLY
        local.deletedHere -> when {
            local.baseRev < 0 -> Pull.APPLY
            remoteRev == local.baseRev -> Pull.SKIP
            else -> Pull.CONFLICT
        }
        !local.pending || local.baseRev < 0 -> Pull.APPLY
        remoteRev == local.baseRev -> Pull.SKIP
        else -> Pull.CONFLICT
    }

    /**
     * A tombstone from another device: a local edit (of the row or a row that goes with it) is a conflict.
     * [tombRev]: the tombstone's revision; a row kept over exactly that delete is being restored, not a new conflict.
     */
    fun onTombstone(local: RowState?, childEdited: Boolean, setAside: Boolean, tombRev: Long = -1): Pull = when {
        setAside -> Pull.SKIP
        local == null || local.deletedHere -> Pull.APPLY
        local.pending && tombRev >= 0 && local.baseRev == tombRev -> Pull.SKIP
        // Made here and never uploaded (a bill added again with a deleted one's number): a new record.
        local.pending && local.baseRev == 0L -> Pull.SKIP
        (local.pending && local.baseRev >= 0) || childEdited -> Pull.CONFLICT
        else -> Pull.APPLY
    }

    /** The record a row belongs to: a line to its advice, a bill link to its order, others to themselves. */
    fun rootOf(table: String, id: String, values: JSONObject?): Pair<String, String> = when (table) {
        "advice_lines" -> values?.optString("advice_id")?.ifBlank { null }?.let { "payment_advices" to it } ?: (table to id)
        "order_bills" -> values?.optString("order_id")?.ifBlank { null }?.let { "orders" to it } ?: (table to id)
        else -> table to id
    }

    /** Rows a row hangs off (set aside together with them). */
    fun parentsOf(value: Any?): List<String> = when (value) {
        is LinkValue -> listOf(value.orderId, value.billId)
        is AdviceLineValue -> listOf(value.adviceId, value.billId)
        else -> emptyList()
    }

    fun table(name: String): OrderTable<*> = when (name) {
        "orders" -> OrderTable.ORDERS
        "bills" -> OrderTable.BILLS
        "order_bills" -> OrderTable.LINKS
        "payment_advices" -> OrderTable.ADVICES
        "advice_lines" -> OrderTable.ADVICE_LINES
        else -> throw IllegalArgumentException(name)
    }

    @Suppress("UNCHECKED_CAST")
    fun <T> toJson(table: OrderTable<T>, id: String, value: Any?): JSONObject =
        syncFields(table.toJson(PendingRow(id, value as T, false, 0)))

    /** Only the fields the user edits (no sync bookkeeping). */
    fun syncFields(json: JSONObject): JSONObject = JSONObject(json.toString()).apply {
        for (key in listOf("deleted", "client_updated_at", "updated_at", "rev", "updated_by", "archived_at", "created_at")) remove(key)
    }

    /** The row's value object, read the way a pull reads it. */
    fun decode(table: String, json: JSONObject): Any? = runCatching {
        val copy = JSONObject(json.toString()).put("updated_at", "1970-01-01T00:00:00Z").put("client_updated_at", 0)
        table(table).parse(copy).value
    }.getOrNull()

    fun <T> remoteRow(table: OrderTable<T>, json: JSONObject): RemoteRow<T> = table.parse(json)

    /** True when every row edited on this device equals the cloud's (both made the same change, or both deleted). */
    fun sameAsCloud(mine: List<RecordRow>, theirs: List<RecordRow>): Boolean {
        val cloud = theirs.associateBy { it.id }
        return mine.filter { it.edited }.all { row ->
            val other = cloud[row.id]?.values
            when {
                row.values == null -> other == null
                other == null -> false
                else -> comparable(decode(row.table, row.values)) == comparable(decode(row.table, other))
            }
        }
    }

    /** [value] without UI-only state (item row keys differ on every read). */
    private fun comparable(value: Any?): Any? = when (value) {
        is OrderFormData -> value.copy(items = value.items.map { it.copy(key = 0) })
        is BillValue -> value.copy(items = value.items.map { it.copy(key = 0) })
        else -> value
    }

    /** The rows' revisions, to notice that the cloud changed again since a conflict was shown. */
    fun revisions(rows: List<RecordRow>): Set<Pair<String, Long>> = rows.mapTo(HashSet()) { it.id to if (it.values == null) -it.rev else it.rev }
}

/** One field shown side by side. */
data class FieldDiff(val label: String, val mine: String, val theirs: String) {
    val changed: Boolean get() = mine != theirs
}

/** One row of the record shown side by side; [mineNote] / [theirsNote] replace the fields when it's missing on that side. */
data class RowDiff(val title: String, val fields: List<FieldDiff>, val mineNote: String? = null, val theirsNote: String? = null) {
    val changed: Boolean get() = mineNote != theirsNote || fields.any { it.changed }
}

/** How a conflict is shown, shared by the phone and the desktop. */
object ConflictView {
    /** "Varun", "you on another device", "another staff member": who made the other version, mid-sentence. */
    private fun actor(by: String) = when {
        by.startsWith("You") -> "you on another device"
        by.startsWith("Another") -> by.replaceFirstChar { it.lowercase() }
        else -> by
    }

    /** "Order 26270012", "Bill 4471", "Payment advice PA 26270003". */
    fun title(c: EditConflict): String {
        val values = (c.mineRoot?.values ?: c.theirsRoot?.values)?.let { EditRecords.decode(c.table, it) }
        return when (values) {
            is OrderFormData -> "Order ${values.offerNo.ifBlank { "(no number yet)" }}"
            is BillValue -> "Bill ${values.billNo}" + values.supplier.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
            is AdviceValue -> "Payment advice ${AdviceNumber.display(values.adviceNo)}"
            else -> kind(c.table)
        }
    }

    fun kind(table: String) = when (table) {
        "orders" -> "Order"
        "bills" -> "Bill"
        "payment_advices" -> "Payment advice"
        "order_bills" -> "Bill on order"
        "advice_lines" -> "Advice line"
        else -> table
    }

    /** What happened, in a line. */
    fun summary(c: EditConflict): String = when {
        c.mineDeleted && !c.theirsDeleted -> "Deleted here, but changed by ${actor(c.theirsBy)} before this device synced."
        c.theirsDeleted && !c.mineDeleted -> "Deleted by ${actor(c.theirsBy)}, but changed here."
        else -> "Changed here and by ${actor(c.theirsBy)} before this device synced."
    }

    /** The record's rows side by side: the main row first, then lines / links that differ. */
    fun rows(c: EditConflict, label: (table: String, id: String, values: JSONObject?) -> String? = { _, _, _ -> null }): List<RowDiff> {
        val mine = c.mine.associateBy { it.id }
        val theirs = c.theirs.associateBy { it.id }
        val ids = (listOf(c.id) + c.mine.map { it.id } + c.theirs.map { it.id }).distinct()
        return ids.mapNotNull { id ->
            val m = mine[id]
            val t = theirs[id]
            val table = m?.table ?: t?.table ?: c.table
            val root = id == c.id
            val mv = m?.values?.let { EditRecords.decode(table, it) }
            val tv = t?.values?.let { EditRecords.decode(table, it) }
            val mf = mv?.let(::fields).orEmpty()
            val tf = tv?.let(::fields).orEmpty()
            val labels = (mf.map { it.first } + tf.map { it.first }).distinct()
            val fields = labels.map { l -> FieldDiff(l, mf.firstOrNull { it.first == l }?.second.orEmpty(), tf.firstOrNull { it.first == l }?.second.orEmpty()) }
            val diff = RowDiff(
                title = if (root) title(c) else (label(table, id, m?.values ?: t?.values) ?: kind(table)),
                fields = fields,
                mineNote = if (mv == null) (if (m?.edited == true || root) "Deleted here" else "Not on this device") else null,
                theirsNote = if (tv == null) (if (root || t != null) "Deleted" else "Not in the cloud") else null
            )
            diff.takeIf { root || it.changed }
        }
    }

    /** "Keep theirs + copy mine to a new order"; null when a copy can't be made (bills are one per supplier number). */
    fun copyLabel(c: EditConflict): String? = when {
        c.mineDeleted -> null
        c.table == "orders" -> "Keep theirs + copy mine to a new order"
        c.table == "payment_advices" -> "Keep theirs + copy mine to a new advice"
        else -> null
    }

    fun keepMineLabel(c: EditConflict) = when {
        c.mineDeleted -> "Keep mine: delete it"
        c.theirsDeleted -> "Keep mine: bring it back"
        else -> "Keep mine"
    }

    fun keepTheirsLabel(c: EditConflict) = when {
        c.theirsDeleted -> "Keep theirs: delete it"
        c.mineDeleted -> "Keep theirs: undo my delete"
        else -> "Keep theirs"
    }

    /** The choice deletes the record everywhere, so it is confirmed first. */
    fun deletes(c: EditConflict, choice: EditGuard.Choice) = when (choice) {
        EditGuard.Choice.KEEP_MINE -> c.mineDeleted
        else -> c.theirsDeleted
    }

    fun fields(value: Any): List<Pair<String, String>> = when (value) {
        is OrderFormData -> listOf(
            "Order no" to value.offerNo, "Date" to value.date, "Buyer" to value.buyer, "Supplier" to value.supplier,
            "Items" to items(value.items), "Remarks" to value.remarks, "Delivery" to value.deliveryReady,
            "Transport" to value.transportTo, "Cash payment" to value.cashPayment, "Less" to value.lessDisc, "Side" to value.side
        )
        is BillValue -> listOf(
            "Bill no" to value.billNo, "Bill date" to value.billDate.orEmpty(), "Amount (₹)" to money(value.amount),
            "Buyer" to value.buyer, "Supplier" to value.supplier, "LR no" to value.lrNo, "Transport" to value.transport,
            "CD %" to number(value.cdPercent), "CD (₹)" to money(value.cdAmount), "GST %" to number(value.gstPercent),
            "Items" to items(value.items), "Discounts" to value.discounts.joinToString("\n") { "${it.label}: ${money(it.amount)}" }
        )
        is AdviceValue -> listOf(
            "Advice no" to AdviceNumber.display(value.adviceNo), "Date" to value.payDate.orEmpty(), "Buyer" to value.buyer,
            "Supplier" to value.supplier, "Mode" to value.mode, "Reference" to value.reference,
            "Balance (₹)" to money(value.balanceAmount), "Balance side" to value.balanceSide.orEmpty(), "Remarks" to value.remarks
        ) + value.chequeDetails.displayFields()
        is AdviceLineValue -> value.amounts.let { a ->
            listOf(
                "Paid (₹)" to money(a.paid), "CD %" to number(a.cdPercent), "CD (₹)" to money(a.cdAmount),
                "Goods return (₹)" to money(a.goodsReturn), "Rate diff (₹)" to money(a.rateDiff), "Claim (₹)" to money(a.claim), "Claim note" to a.claimNote,
                "Others (₹)" to money(a.other), "Others remark" to a.otherNote
            )
        }
        is LinkValue -> listOf("Bill on order" to "Linked")
        else -> emptyList()
    }

    private fun items(items: List<OrderItem>) = items.filter { it.particulars.isNotBlank() || it.quantity.isNotBlank() }
        .joinToString("\n") { "${it.particulars} · ${it.quantity}${if (it.unit.isNotBlank()) " " + it.unit else ""} @ ${it.rate}" }

    private fun money(v: Double?) = v?.let { String.format(Locale.US, "%,.2f", it) }.orEmpty()
    private fun number(v: Double?) = v?.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() }.orEmpty()
}

/**
 * Applies the conflict rules around a sync round. Pulls go through [screenPulled] / [screenDeletions],
 * uploads through [push] / [pushDeletions]; [recordFound] (before the round's uploads) stores what
 * was found. A record set aside is skipped by pulls and uploads until resolved; everything else keeps
 * syncing. Not thread-safe: use it inside one sync round at a time.
 */
class EditGuard(
    private val api: OrderCloudApi,
    val store: RecordStore,
    private val myUserId: () -> String?,
    private val clock: () -> Long = System::currentTimeMillis
) {
    enum class Choice { KEEP_MINE, KEEP_THEIRS, COPY_MINE }

    /** Records found this round (root id to table), stored by [recordFound]. */
    private val found = LinkedHashMap<String, String>()
    private var setAside: Set<String> = store.conflicts().mapTo(HashSet()) { it.id }

    fun count(): Int = setAside.size

    /** Starts a round: forgets what an interrupted round found and reloads what is set aside (the data set may have changed). */
    fun begin() {
        found.clear()
        setAside = store.conflicts().mapTo(HashSet()) { it.id }
    }

    private fun blocked(ids: List<String>) = ids.any { it in setAside || it in found }

    private fun note(root: Pair<String, String>) {
        if (root.second !in setAside) found.putIfAbsent(root.second, root.first)
    }

    private fun rootOfLocal(table: String, id: String): Pair<String, String> {
        if (table != "advice_lines" && table != "order_bills") return table to id
        val values = store.localRows(table, "id", id).firstOrNull()?.values
        return values?.let { EditRecords.rootOf(table, id, it) }
            ?: store.queuedDeletions(id).firstOrNull { it.id == id }?.let { d -> d.rootTable?.let { t -> d.rootId?.let { t to it } } }
            ?: (table to id)
    }

    /** Pulled rows that may be applied; the others are already seen or set aside as conflicts. */
    fun <T> screenPulled(table: OrderTable<T>, rows: List<RemoteRow<T>>): List<RemoteRow<T>> {
        if (rows.isEmpty()) return rows
        val states = store.states(table.name, rows.map { it.id })
        return rows.filter { r ->
            val parents = EditRecords.parentsOf(r.value)
            val root = EditRecords.rootOf(table.name, r.id, EditRecords.toJson(table, r.id, r.value))
            when (EditRecords.onPulled(states[r.id], r.rev, blocked(listOf(r.id, root.second) + parents))) {
                EditRecords.Pull.APPLY -> true
                EditRecords.Pull.SKIP -> false
                EditRecords.Pull.CONFLICT -> { note(root); false }
            }
        }
    }

    /** After [screenPulled] rows were applied: remember the revision of each that is now in sync here. */
    fun <T> pulledApplied(table: OrderTable<T>, rows: List<RemoteRow<T>>) {
        val revs = rows.filter { it.rev >= 0 && !it.deleted }.associate { it.id to it.rev }
        if (revs.isNotEmpty()) store.setRevs(table.name, revs, onlySynced = true)
    }

    /** Tombstones that may be applied; a delete of something edited here is set aside instead. */
    fun screenDeletions(rows: List<Deletion>): List<Deletion> = rows.filter { d ->
        if (d.table !in EditRecords.TABLES) return@filter true
        val state = store.states(d.table, listOf(d.id))[d.id]
        val root = if (state == null) d.table to d.id else rootOfLocal(d.table, d.id)
        val childEdited = state != null && DeleteCascade.children(d.table).any { (child, column) ->
            store.localRows(child, column, d.id).any { it.pending && it.baseRev >= 0 }
        }
        when (EditRecords.onTombstone(state, childEdited, blocked(listOf(d.id, root.second)), d.baseRev)) {
            EditRecords.Pull.APPLY -> true
            EditRecords.Pull.SKIP -> false
            EditRecords.Pull.CONFLICT -> { note(root); false }
        }
    }

    /**
     * Uploads [batch]: rows with a known revision through the compare-and-write, the rest the old way.
     * Returns the rows the cloud now has; rows in conflict stay pending and are set aside.
     */
    suspend fun <T> push(table: OrderTable<T>, batch: List<PendingRow<T>>): List<PendingRow<T>> {
        val rows = batch.filterNot { blocked(listOf(it.id) + EditRecords.parentsOf(it.value)) }
        val legacy = rows.filter { it.baseRev < 0 || it.deleted }
        if (legacy.isNotEmpty()) {
            api.push(table, legacy)
            learnRevisions(table, legacy.filterNot { it.deleted })
        }
        val done = ArrayList(legacy)
        var guarded = rows.filter { it.baseRev >= 0 && !it.deleted }
        // A row made here (revision 0) whose id was deleted in the cloud is a new record, not an edit
        // of the deleted one (a bill added again with the same number): it goes on the tombstone's revision.
        val recreated = HashMap<String, Long>()
        while (guarded.isNotEmpty()) {
            val result = api.applyRecordEdit(guarded.map { RecordEdit(table.name, it.id, recreated[it.id] ?: it.baseRev, "upsert", table.toJson(it)) })
            if (result.conflicts.isEmpty()) {
                store.setRevs(table.name, result.applied.associate { it.id to it.rev }, onlySynced = false)
                done += guarded
                break
            }
            val bad = HashSet<String>()
            val retries = recreated.size
            for (c in result.conflicts) {
                val row = guarded.firstOrNull { it.id == c.id && c.table == table.name }
                if (row != null && row.baseRev == 0L && !c.live && c.deletion != null && c.id !in recreated) recreated[c.id] = c.rev
                // Neither row nor tombstone: retention removed this settled version (it was never deleted),
                // so the edit brings it back; the laptop then uploads the rest of its group.
                else if (row != null && row.baseRev > 0 && !c.live && c.deletion == null && c.id !in recreated) recreated[c.id] = 0L
                else bad += c.id
            }
            guarded.filter { it.id in bad }.forEach { note(EditRecords.rootOf(table.name, it.id, table.toJson(it))) }
            val left = guarded.filterNot { it.id in bad }
            if (left.size == guarded.size && recreated.size == retries) {
                // Conflicts on rows not in this batch: set the whole batch aside rather than loop.
                guarded.forEach { note(EditRecords.rootOf(table.name, it.id, table.toJson(it))) }
                break
            }
            guarded = left
        }
        return done
    }

    /**
     * After an upload the old way: where the cloud now holds exactly what was sent, remember its revision
     * so the next edit of the row is checked again (else it would stay unknown until someone changes it).
     */
    private suspend fun <T> learnRevisions(table: OrderTable<T>, sent: List<PendingRow<T>>) {
        if (sent.isEmpty()) return
        val cloud = runCatching { api.revisions(table.name, sent.map { it.id }) }.getOrNull() ?: return
        val revs = sent.mapNotNull { row -> cloud[row.id]?.takeIf { it.second == row.updatedAt }?.let { row.id to it.first } }.toMap()
        if (revs.isNotEmpty()) store.setRevs(table.name, revs, onlySynced = false)
    }

    /**
     * Sends queued deletes. A record whose deletes all have known revisions goes through the
     * compare-and-write (with the rows deleted along with it); others the old way ([OrderCloudApi.deleteRows]).
     * Returns the deletes the cloud has and the ids it kept the old way (edited after the delete).
     */
    suspend fun pushDeletions(batch: List<Deletion>): Pair<List<Deletion>, Set<String>> {
        val groups = batch.filterNot { blocked(listOfNotNull(it.id, it.rootId)) }.groupBy { it.rootId ?: it.id }
        val legacy = groups.values.filter { g -> g.any { it.baseRev < 0 } }.flatten()
        val kept = HashSet<String>()
        if (legacy.isNotEmpty()) kept += api.deleteRows(legacy)
        val sent = ArrayList(legacy)
        for ((rootId, group) in groups) {
            if (group.any { it.baseRev < 0 }) continue
            var rows = group
            while (rows.isNotEmpty()) {
                val result = api.applyRecordEdit(rows.map { RecordEdit(it.table, it.id, it.baseRev, "delete") })
                if (result.conflicts.isEmpty()) {
                    sent += rows
                    break
                }
                if (result.conflicts.any { it.live }) {
                    val first = group.first()
                    note((first.rootTable ?: first.table) to rootId)
                    break
                }
                // Already deleted in the cloud: nothing to choose between. Gone without a tombstone means
                // retention removed it, so other devices still hold it: delete it the old way, which leaves one.
                val gone = result.conflicts.mapTo(HashSet()) { it.id }
                val purged = result.conflicts.filter { it.deletion == null }.mapTo(HashSet()) { it.id }
                rows.filter { it.id in purged }.takeIf { it.isNotEmpty() }?.let { kept += api.deleteRows(it) }
                sent += rows.filter { it.id in gone }
                rows = rows.filterNot { it.id in gone }
            }
        }
        return sent to kept
    }

    /** Stores the conflicts found so far this round (reads each record from the cloud). */
    suspend fun recordFound() {
        while (found.isNotEmpty()) {
            val (id, table) = found.entries.first()
            record(table, id)
            found.remove(id)
        }
        setAside = store.conflicts().mapTo(HashSet()) { it.id }
    }

    /** This device's version of a record, with what was edited here. */
    fun localRecord(table: String, id: String): List<RecordRow> {
        fun row(r: LocalRow) = RecordRow(r.table, r.id, r.values, r.baseRev, null, r.updatedAt, r.pending)
        val rows = ArrayList<RecordRow>()
        store.localRows(table, "id", id).forEach { rows += row(it) }
        for ((child, column) in DeleteCascade.children(table)) store.localRows(child, column, id).forEach { rows += row(it) }
        val have = rows.mapTo(HashSet()) { it.id }
        store.queuedDeletions(id).filter { it.id !in have }.forEach { rows += RecordRow(it.table, it.id, null, it.baseRev, null, it.at, true) }
        return rows
    }

    private suspend fun cloudRecord(table: String, id: String, mine: List<RecordRow>) =
        api.fetchRecord(table, id, mine.map { it.table to it.id })

    private suspend fun record(table: String, id: String) {
        val mine = localRecord(table, id)
        val cloud = cloudRecord(table, id, mine)
        val theirs = cloud.map { it.toRecordRow() }
        if (EditRecords.sameAsCloud(mine, theirs)) {
            takeCloud(table, id, mine, cloud)
            return
        }
        store.saveConflict(EditConflict(table, id, mine, theirs, who(cloud), clock()))
    }

    private suspend fun who(cloud: List<CloudVersion>): String {
        val uid = cloud.maxByOrNull { it.rev }?.updatedBy ?: return "Another device"
        if (uid == myUserId()) return "You, on another device"
        return runCatching { api.staff(uid)?.name }.getOrNull()?.ifBlank { null } ?: "Another staff member"
    }

    fun conflicts(): List<EditConflict> = store.conflicts().sortedBy { it.detectedAt }

    /**
     * Applies the user's [choice] for the conflict on record [id]. Reads the record from the cloud
     * first: if it changed again since it was shown, the conflict is updated and shown again instead.
     * Returns a message for the user.
     */
    suspend fun resolve(id: String, choice: Choice): String {
        val c = store.conflicts().firstOrNull { it.id == id } ?: return "Already resolved."
        val mine = localRecord(c.table, c.id)
        val cloud = cloudRecord(c.table, c.id, mine + c.mine + c.theirs)
        val theirs = cloud.map { it.toRecordRow() }
        if (EditRecords.revisions(theirs) != EditRecords.revisions(c.theirs)) {
            store.saveConflict(c.copy(mine = mine, theirs = theirs, theirsBy = who(cloud)))
            return "It changed again on the other device. Check both versions and choose again."
        }
        val message = when (choice) {
            Choice.KEEP_MINE -> keepMine(c, mine, cloud).let { "Your version will be sent on the next sync." }
            Choice.KEEP_THEIRS -> takeCloud(c.table, c.id, mine, cloud).let { "Kept the other version." }
            Choice.COPY_MINE -> {
                val copy = store.copyAsNew(c.table, mine) ?: return "A copy can't be made of this record."
                takeCloud(c.table, c.id, mine, cloud)
                "Kept the other version; $copy"
            }
        }
        store.deleteConflict(c.id)
        setAside = setAside - c.id
        return message
    }

    /** Mine wins: rows edited here are sent on the cloud's current revisions; a delete takes everything with it. */
    private fun keepMine(c: EditConflict, mine: List<RecordRow>, cloud: List<CloudVersion>) {
        val live = cloud.filter { it.live }.associateBy { it.id }
        val tomb = cloud.filter { !it.live }.associateBy { it.id }
        val queued = store.queuedDeletions(c.id).associateBy { it.id }
        val rootDeletedHere = mine.none { it.id == c.id && it.values != null }
        if (rootDeletedHere) {
            for (v in cloud.filter { it.live }) {
                store.queueDeletion((queued[v.id] ?: Deletion(v.table, v.id, clock())).copy(baseRev = v.rev, rootTable = c.table, rootId = c.id))
            }
            store.dropDeletions(queued.keys.filter { it !in live })
            return
        }
        val bringBack = live[c.id] == null
        for (row in mine) {
            when {
                row.values == null -> live[row.id]?.let { store.queueDeletion(queued.getValue(row.id).copy(baseRev = it.rev)) }
                    ?: store.dropDeletions(listOf(row.id))
                row.edited || bringBack || live[row.id] == null -> store.markForPush(row.table, row.id, live[row.id]?.rev ?: tomb[row.id]?.rev ?: 0)
            }
        }
        // Rows only in the cloud and rows not edited here take the cloud's version.
        val edited = mine.filter { it.edited || bringBack || live[it.id] == null }.mapTo(HashSet()) { it.id }
        applyLive(cloud.filter { it.live && it.id !in edited && it.id !in queued })
    }

    /** Theirs wins: the record here becomes exactly the cloud's (or goes, if the cloud deleted it). */
    private fun takeCloud(table: String, id: String, mine: List<RecordRow>, cloud: List<CloudVersion>) {
        store.dropDeletions(store.queuedDeletions(id).map { it.id } + mine.filter { it.values == null }.map { it.id })
        mine.filter { it.values != null }.groupBy { it.table }.forEach { (t, rows) -> store.clearPending(t, rows.map { it.id }) }
        val live = cloud.filter { it.live }
        val liveIds = live.mapTo(HashSet()) { it.id }
        if (id !in liveIds) {
            store.removeLocal(table, id)
        } else {
            mine.filter { it.values != null && it.id !in liveIds }.forEach { store.removeLocal(it.table, it.id) }
            applyLive(live)
        }
    }

    private fun applyLive(rows: List<CloudVersion>) {
        for (t in EditRecords.TABLES) {
            val list = rows.filter { it.table == t }
            if (list.isEmpty()) continue
            store.applyCloudRows(t, list.map { it.row!! })
            store.setRevs(t, list.associate { it.id to it.rev }, onlySynced = true)
        }
    }
}
