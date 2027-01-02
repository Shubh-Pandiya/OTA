package com.ota.desktop.sync

import com.example.otaapplication.AdviceNumber
import com.example.otaapplication.OrderNumber
import com.example.otaapplication.cloud.AdviceLimitReached
import com.example.otaapplication.cloud.CatalogCloudApi
import com.example.otaapplication.cloud.CloudException
import com.example.otaapplication.cloud.CloudUsage
import com.example.otaapplication.cloud.DeltaPull
import com.example.otaapplication.cloud.OrderCloudApi
import com.example.otaapplication.cloud.OrderLimitReached
import com.example.otaapplication.cloud.PostgrestCatalogApi
import com.example.otaapplication.cloud.PostgrestClient
import com.example.otaapplication.cloud.PostgrestOrderApi
import com.example.otaapplication.cloud.PullAhead
import com.example.otaapplication.cloud.SupabaseAuth
import com.example.otaapplication.data.GstSetting
import com.example.otaapplication.data.OtaAccounts
import com.example.otaapplication.data.PartyType
import com.example.otaapplication.data.PaymentAdvice
import com.example.otaapplication.data.PendingRow
import com.example.otaapplication.data.PartyMatch
import com.example.otaapplication.data.SyncIds
import com.ota.desktop.data.CatalogStore
import com.ota.desktop.data.Deletions
import com.ota.desktop.data.LocalHealth
import com.ota.desktop.data.LocalSyncTable
import com.ota.desktop.data.Numbers
import com.ota.desktop.data.OpenItems
import com.ota.desktop.data.OrderStore
import com.ota.desktop.data.PaymentStore
import com.ota.desktop.db.Db
import com.ota.desktop.db.Kv
import com.ota.desktop.db.one
import com.ota.desktop.db.query
import com.ota.desktop.db.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.example.otaapplication.cloud.PostgrestScanProfileApi
import com.example.otaapplication.cloud.ScanProfileSync
import com.ota.desktop.data.ScanProfileCopy
import com.ota.desktop.data.LocalRecords
import com.example.otaapplication.cloud.EditConflict
import com.example.otaapplication.cloud.EditGuard
import com.example.otaapplication.cloud.PullWatermark
import com.example.otaapplication.cloud.HealthReport
import com.example.otaapplication.cloud.SyncHealth
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/** The signed-in staff member as stored in the cloud's staff table. */
data class StaffProfile(val code: Int, val name: String, val admin: Boolean)

data class SyncStatus(
    val running: Boolean = false,
    val lastSyncAt: Long? = null,
    val error: String? = null,
    val storageFull: Boolean = false,
    val usage: CloudUsage? = null,
    val notices: List<String> = emptyList(),
    val pending: Int = 0,
    val lastMaintenanceAt: Long? = null,
    val lastPurge: String? = null,
    /** Records edited here and elsewhere, set aside until someone picks a version. */
    val conflicts: Int = 0,
    /** The last sync health check (this data set's), and whether one is running. */
    val health: HealthReport? = null,
    val healthRunning: Boolean = false
)

/**
 * Desktop sync, following docs/desktop-sync-contract.md:
 * - a round pulls every table (delta, paged, by the server updated_at cursor) and pushes local edits;
 * - maintenance (admins only) also marks the exact cloud versions stored here as archived and then
 *   asks the cloud to purge archived, settled rows 7 days after settling. A row is never archived
 *   unless its current cloud version is committed in the local database.
 */
class SyncEngine(
    private val db: Db,
    private val kv: Kv,
    private val auth: SupabaseAuth,
    private val client: PostgrestClient,
    private val catalog: CatalogStore,
    private val orders: OrderStore,
    private val payments: PaymentStore,
    private val numbers: Numbers,
    private val orderApi: OrderCloudApi = PostgrestOrderApi(client),
    private val catalogApi: CatalogCloudApi = PostgrestCatalogApi(client),
    private val pageSize: Int = DeltaPull.PAGE_SIZE,
    private val pushBatch: Int = 200,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Called once an offline advice gets its number (the app writes its PDF then). */
    private val onAdviceNumbered: (PaymentAdvice) -> Unit = {}
) {
    private val mutex = Mutex()
    /** The phones' bill-scan learning: pulled into this laptop's copy, never sent (the laptop doesn't scan). */
    private val scanProfiles = ScanProfileSync(
        ScanProfileCopy(db), PostgrestScanProfileApi(client),
        { kv["cursor.${ScanProfileSync.TABLE}"] }, { kv["cursor.${ScanProfileSync.TABLE}"] = it },
        pageSize, client::serverTime
    )
    /** Edit conflicts: this laptop's records and the rules every round applies (see [EditGuard]). */
    val records = LocalRecords(db, orders, payments)
    private val guard = EditGuard(orderApi, records, myUserId = { auth.session.value?.userId }, clock = clock)

    private val _status = MutableStateFlow(
        SyncStatus(
            lastSyncAt = kv.long(KEY_LAST_SYNC), lastMaintenanceAt = kv.long(KEY_LAST_MAINTENANCE), lastPurge = kv[KEY_LAST_PURGE],
            usage = CloudUsage.parse(kv[KEY_USAGE]), health = HealthReport.parse(kv[KEY_HEALTH])
        )
    )
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    init {
        _status.value.usage?.let { GstSetting.percent = it.gstPercent }
    }
    /** Pages being read ahead during a round's pulls (after its deletes); null otherwise. */
    @Volatile private var ahead: PullAhead? = null

    fun cachedStaff(): StaffProfile? {
        val code = kv.int(KEY_STAFF_CODE) ?: return null
        return StaffProfile(code, kv[KEY_STAFF_NAME].orEmpty(), isAdmin())
    }

    /** Admins (archive, purge, cloud settings, Accounts) are fixed by sign-in email, the same rule the cloud enforces. */
    fun isAdmin(): Boolean = OtaAccounts.isAdmin(auth.session.value?.email)

    /** Which data set is in use (the last login's); installs from before 1.5.0 hold real data. */
    fun dataMode(): String = kv[KEY_DATA_MODE] ?: OtaAccounts.MODE_PRODUCTION

    /** The test login on its own data set: it archives and purges its own test_ tables. */
    private fun testBooks(): Boolean = OtaAccounts.isTest(auth.session.value?.email) && dataMode() == OtaAccounts.MODE_TEST && db.schema == Db.TEST

    /** On start: picks up the data set in use, so queries, ids and PDF folders follow it. */
    fun loadDataMode() {
        if (kv[KEY_DATA_MODE] == null) auth.session.value?.let { kv[KEY_DATA_MODE] = OtaAccounts.dataMode(it.email) }
        useDataMode(dataMode())
        _status.update { it.copy(health = HealthReport.parse(kv[KEY_HEALTH])) }
    }

    private fun useDataMode(mode: String) {
        val test = mode == OtaAccounts.MODE_TEST
        db.schema = if (test) Db.TEST else Db.PRODUCTION
        SyncIds.testMode = test
        if (test) splitTestTables()
        PartyMatch.catalogChanged()
    }

    /**
     * Once, on 1.10.0: the test account's cloud data moved to its own tables and was renumbered
     * (T26270001), so the laptop's old test copy is dropped and pulled again from there. Only the
     * test schema is touched; its own books (acc_*) stay.
     */
    private fun splitTestTables() {
        db.tx { c ->
            if (c.query("select 1 from ${Db.TEST}.kv where key = '$KEY_TEST_SPLIT'") { true }.isNotEmpty()) return@tx
            for (t in listOf("advice_lines", "payment_advices", "order_bills", "bills", "orders", "buyers", "suppliers", "pending_deletions", "sync_conflicts")) {
                c.update("delete from ${Db.TEST}.$t")
            }
            c.update("delete from ${Db.TEST}.kv where key like 'cursor.%' or key like 'counter.%' or key = 'sync.last'")
            c.update("insert into ${Db.TEST}.kv(key, value) values ('$KEY_TEST_SPLIT', '1')")
        }
    }

    /**
     * After a sign-in: switches to [email]'s data set. Real and test data live side by side in
     * separate schemas, so switching never deletes or mixes anything; each set keeps its own
     * unsynced changes, which go up the next time its account signs in.
     */
    suspend fun adoptDataMode(email: String) = mutex.withLock { adoptDataModeLocked(email) }

    suspend fun signIn(email: String, password: String) = mutex.withLock {
        adoptDataModeLocked(auth.signIn(email, password).email)
    }

    suspend fun signOut() = mutex.withLock { auth.signOut() }

    private suspend fun adoptDataModeLocked(email: String) {
        withContext(Dispatchers.IO) {
            val mode = OtaAccounts.dataMode(email)
            kv[KEY_DATA_MODE] = mode
            useDataMode(mode)
            _status.update { it.copy(lastSyncAt = kv.long(KEY_LAST_SYNC), error = null, notices = emptyList(), health = HealthReport.parse(kv[KEY_HEALTH])) }
        }
        refreshPending()
    }

    /** Test account only: deletes its rows in the cloud, then this laptop's test copy, test books and PDFs. */
    suspend fun clearTestData(): Map<String, Int> = mutex.withLock {
        check(OtaAccounts.isTest(auth.session.value?.email) && dataMode() == OtaAccounts.MODE_TEST && db.schema == Db.TEST) { "Only the test account can clear test data" }
        val counts = orderApi.clearTestData()
        withContext(Dispatchers.IO) {
            db.tx { c ->
                // Schema-qualified: whatever happens to the pool, this only ever touches the test data set.
                for (t in listOf("advice_lines", "payment_advices", "order_bills", "bills", "orders", "buyers", "suppliers", "pending_deletions", "sync_conflicts", "scan_profiles", "acc_vouchers", "acc_audit")) {
                    c.update("delete from ${Db.TEST}.$t")
                }
                c.update("delete from ${Db.TEST}.kv where key like 'cursor.%' or key like 'counter.%' or key = 'sync.last' or key like 'health.%'")
            }
            com.ota.desktop.AppPaths.testDocuments.deleteRecursively()
        }
        _status.update { it.copy(lastSyncAt = null, error = null, notices = emptyList(), pending = pendingCount(), health = null) }
        counts
    }

    /** Reads the staff row for the signed-in user and caches it, so numbering works offline. */
    suspend fun refreshStaff(): StaffProfile? {
        val userId = auth.session.value?.userId ?: return cachedStaff()
        val body = client.call("GET", "staff?select=code,name,is_admin&user_id=eq.$userId")
        val array = JSONArray(body)
        val profile = if (array.length() == 0) null else array.getJSONObject(0).let {
            StaffProfile(it.getInt("code"), if (it.isNull("name")) "" else it.optString("name"), isAdmin())
        }
        withContext(Dispatchers.IO) {
            if (profile == null) clearStaff()
            else {
                kv[KEY_STAFF_CODE] = profile.code.toString()
                kv[KEY_STAFF_NAME] = profile.name
                kv[KEY_STAFF_ADMIN] = profile.admin.toString()
                kv[KEY_STAFF_USER] = userId
                kv[KEY_STAFF_CHECKED] = clock().toString()
            }
        }
        return profile
    }

    /** The staff row for a sync round: the cached one when it is this user's and was read within [STAFF_RECHECK_MS]. */
    private suspend fun staffForRound(): StaffProfile? {
        val userId = auth.session.value?.userId
        val fresh = withContext(Dispatchers.IO) {
            kv[KEY_STAFF_USER] == userId && clock() - (kv.long(KEY_STAFF_CHECKED) ?: 0) in 0 until STAFF_RECHECK_MS
        }
        return cachedStaff()?.takeIf { fresh } ?: refreshStaff()
    }

    fun clearStaff() = kv.remove(KEY_STAFF_CODE, KEY_STAFF_NAME, KEY_STAFF_ADMIN, KEY_STAFF_USER, KEY_STAFF_CHECKED)

    fun refreshPending() {
        _status.update { it.copy(pending = pendingCount(), conflicts = records.count()) }
    }

    /** Records set aside as edit conflicts, oldest first. */
    fun conflicts(): List<EditConflict> = guard.conflicts()

    /**
     * Applies the user's choice for a conflict (reads the record from the cloud again first) and
     * returns a message; the chosen version uploads with the next round.
     */
    suspend fun resolveConflict(id: String, choice: EditGuard.Choice): String {
        if (auth.session.value == null) throw CloudException("Sign in to resolve conflicts")
        val message = mutex.withLock { withContext(Dispatchers.IO) { guard.resolve(id, choice) } }
        refreshPending()
        return message
    }

    /**
     * Once per data set after updating to edit conflicts: reads the order tables again so every row
     * learns its cloud revision (until then, edits of older rows sync by edit time as before).
     */
    private fun learnRevisions() {
        if (kv[KEY_REVISIONS] != null) return
        for (t in LocalSyncTable.ALL) kv.remove("cursor.${t.cloud.name}")
        kv[KEY_REVISIONS] = "1"
    }

    private fun pendingCount() = catalog.pendingCount() + orders.pendingCount() + db.read { c -> Deletions.pendingCount(c) }

    /**
     * One sync round; with [maintenance] (admins only) also archives and purges. Single flight:
     * a call while another round runs waits for it and then runs its own.
     */
    suspend fun sync(maintenance: Boolean = false): SyncStatus = mutex.withLock {
        if (auth.session.value == null) return@withLock _status.value
        _status.update { it.copy(running = true, error = null) }
        val notices = ArrayList<String>()
        var full = false
        var error: String? = null
        // Only uploads grow the cloud database, so storage use is read again when there are any.
        val hadPending = withContext(Dispatchers.IO) { pendingCount() } > 0
        try {
            try {
                staffForRound()
            } catch (e: CloudException) {
                if (e.authFailed) throw e
                cachedStaff()
            }
            withContext(Dispatchers.IO) {
                guard.begin()
                learnRevisions()
            }
            syncDeletions()
            coroutineScope {
                // Deletes are done: now every table's changes are read in parallel and applied in order.
                val pulls = PullAhead(this, client.serverTime())
                ahead = pulls
                try {
                    withContext(Dispatchers.IO) {
                        for (type in PartyType.entries) {
                            pulls.start("cursor.${type.table}", kv["cursor.${type.table}"], pageSize, { after, afterId -> catalogApi.pull(type, after, afterId, pageSize) }, { it.serverUpdatedAt }, { it.party.id })
                        }
                        for (t in LocalSyncTable.ALL) readAhead(pulls, t)
                    }
                    syncCatalog()
                    syncOrders(notices)
                } finally {
                    ahead = null
                    pulls.stop()
                }
            }
            scanProfiles.sync()
            // Images stay on this laptop; those of advices deleted elsewhere go with them.
            withContext(Dispatchers.IO) { runCatching { payments.pruneImages() } }
            reportPull(notices)
            if (maintenance && (isAdmin() || testBooks())) maintain(notices)
        } catch (e: CloudException) {
            full = e.storageFull
            error = when {
                e.storageFull -> STORAGE_FULL
                e.authFailed -> "Signed out: ${e.message}"
                else -> e.message
            }
        } catch (e: java.io.IOException) {
            error = "Offline: changes are kept on this laptop and upload automatically later."
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
        val now = clock()
        val cached = _status.value.usage
        val due = hadPending || maintenance || error != null || cached == null || cached.warning || _status.value.storageFull ||
            now - (withContext(Dispatchers.IO) { kv.long(KEY_USAGE_CHECKED) } ?: 0) !in 0 until USAGE_RECHECK_MS
        val usage = if (auth.session.value != null && due) runCatching { orderApi.usage() }.getOrNull() else null
        withContext(Dispatchers.IO) {
            usage?.let { kv[KEY_USAGE] = it.toJson(); kv[KEY_USAGE_CHECKED] = now.toString(); GstSetting.percent = it.gstPercent }
            if (error == null) kv[KEY_LAST_SYNC] = now.toString()
        }
        _status.update {
            it.copy(
                running = false, error = error, storageFull = full || ((usage ?: it.usage)?.let { u -> u.percent >= 100.0 } ?: false),
                usage = usage ?: it.usage, lastSyncAt = if (error == null) now else it.lastSyncAt,
                notices = (notices + it.notices).take(20), pending = pendingCount(), conflicts = records.count(),
                lastMaintenanceAt = kv.long(KEY_LAST_MAINTENANCE), lastPurge = kv[KEY_LAST_PURGE]
            )
        }
        _status.value
    }

    /** True when the sync health check is due (about monthly; a failed one again the next day). */
    fun healthDue(): Boolean = auth.session.value != null && !_status.value.healthRunning && HealthReport.due(_status.value.health, clock())

    /**
     * The sync health check runs independently of normal sync and stores one report per data set.
     */
    suspend fun healthCheck(force: Boolean = true): HealthReport? = mutex.withLock {
        val session = auth.session.value ?: return@withLock null
        val mode = OtaAccounts.dataMode(session.email)
        if (mode != dataMode() || db.schema != (if (OtaAccounts.isTest(session.email)) Db.TEST else Db.PRODUCTION)) return@withLock null
        if (!force && !healthDue()) return@withLock _status.value.health
        _status.update { it.copy(healthRunning = true) }
        try {
            val report = try {
                withContext(Dispatchers.IO) {
                    SyncHealth(orderApi, LocalHealth(db, catalog, archives = isAdmin() || testBooks()), records, clock).run()
                }
            } catch (e: CloudException) {
                HealthReport(clock(), error = if (e.storageFull) STORAGE_FULL else e.message)
            } catch (e: java.io.IOException) {
                HealthReport(clock(), error = "Offline: try again when connected.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                HealthReport(clock(), error = e.message ?: e.javaClass.simpleName)
            }
            withContext(Dispatchers.IO) { kv[KEY_HEALTH] = report.toJson() }
            _status.update { it.copy(health = report) }
            report
        } finally {
            _status.update { it.copy(healthRunning = false) }
        }
    }

    /** True when maintenance has not run for [everyMillis]. */
    fun maintenanceDue(everyMillis: Long): Boolean = clock() - (kv.long(KEY_LAST_MAINTENANCE) ?: 0) >= everyMillis

    // ------------------------------------------------------------------ deletes

    /**
     * Hard deletes, before any rows move: deletes made elsewhere (tombstones) are applied first, so a
     * deleted row is never uploaded again; then this laptop's deletes go up. Where the cloud kept a
     * row because it was edited after the delete, that table is pulled again from the start to bring
     * the newer row back. Until the cloud has the hard-delete migration, deletes simply wait.
     */
    private suspend fun syncDeletions() {
        try {
            pullPages(DELETIONS_CURSOR, { after, afterId -> orderApi.pullDeletions(after, afterId, pageSize) }, { it.serverUpdatedAt }, { it.id }) { page ->
                Deletions.applyPulled(db, guard.screenDeletions(page))
            }
            guard.recordFound()
            var previous: Set<Pair<String, Long>>? = null
            var batches = 0
            while (batches++ < MAX_PAGES) {
                val batch = withContext(Dispatchers.IO) { Deletions.pending(db, pushBatch) }
                val keys = batch.mapTo(HashSet()) { it.id to it.at }
                if (batch.isEmpty() || keys == previous) break
                previous = keys
                val (done, kept) = guard.pushDeletions(batch)
                withContext(Dispatchers.IO) {
                    Deletions.markSent(db, done)
                    done.filter { it.id in kept }.mapTo(HashSet()) { it.table }.forEach { kv.remove("cursor.$it") }
                }
            }
            guard.recordFound()
        } catch (e: CloudException) {
            if (!e.missingInCloud) throw e
        }
    }

    // ------------------------------------------------------------------ catalog

    private suspend fun syncCatalog() {
        for (type in PartyType.entries) {
            pullPages("cursor.${type.table}", { after, afterId -> catalogApi.pull(type, after, afterId, pageSize) }, { it.serverUpdatedAt }, { it.party.id }) { page ->
                catalog.mergePulled(type, page)
            }
            var previous: Set<String>? = null
            var batches = 0
            while (batches++ < MAX_PAGES) {
                val batch = withContext(Dispatchers.IO) { catalog.pendingRows(type, pushBatch) }
                val ids = batch.mapTo(HashSet()) { it.party.id }
                if (batch.isEmpty() || ids == previous) break
                previous = ids
                val returned = catalogApi.push(type, batch)
                withContext(Dispatchers.IO) { catalog.applyPushResult(type, batch, returned) }
            }
        }
    }

    // ------------------------------------------------------------------ orders, bills, advices

    private suspend fun syncOrders(notices: MutableList<String>) {
        pullAll()
        // Conflicts found by the pull are stored before anything is uploaded, so none of it is sent.
        guard.recordFound()
        numberPendingOrders(notices)
        pushNumbered(LocalSyncTable.ORDERS, notices) { row ->
            resolveDuplicate(row, row.value.offerNo, Numbers.Kind.ORDER, LocalSyncTable.ORDERS) { OrderNumber.parseOrderDate(row.value.date) }
        }
        push(LocalSyncTable.BILLS)
        push(LocalSyncTable.LINKS)
        numberPendingAdvices(notices)
        pushNumbered(LocalSyncTable.ADVICES, notices) { row ->
            resolveDuplicate(row, row.value.adviceNo, Numbers.Kind.ADVICE, LocalSyncTable.ADVICES) { row.value.payDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() } }
        }
        push(LocalSyncTable.ADVICE_LINES)
        guard.recordFound()
    }

    /**
     * The agency-wide number for a new order dated [orderDate], from the cloud; null when the laptop
     * is offline or not signed in (the order is saved as "Pending number" and numbered by the next
     * sync). Throws [OrderLimitReached] once the financial year's 9999 numbers are used.
     */
    suspend fun allocateOrderNo(orderDate: LocalDate): String? {
        if (auth.session.value == null) return null
        return try {
            orderApi.allocateOrderNo(orderDate)
        } catch (e: OrderLimitReached) {
            throw e
        } catch (e: CloudException) {
            null
        } catch (e: java.io.IOException) {
            null
        }
    }

    /**
     * Same as the phone: orders saved offline get the next number from the cloud before anything is
     * uploaded (an order never reaches the cloud without its number). Deleted before they were
     * numbered, they never existed anywhere else, so they are simply dropped.
     */
    private suspend fun numberPendingOrders(notices: MutableList<String>) {
        val refs = withContext(Dispatchers.IO) { orders.numberPending() }
        for ((id, dateText, deleted) in refs) {
            if (deleted) {
                withContext(Dispatchers.IO) { orders.dropUnnumbered(id) }
                continue
            }
            val date = OrderNumber.parseOrderDate(dateText) ?: LocalDate.now()
            val number = try {
                orderApi.allocateOrderNo(date)
            } catch (e: OrderLimitReached) {
                notices += e.message.orEmpty()
                return
            } catch (e: CloudException) {
                if (e.authFailed || e.storageFull) throw e
                notices += "Orders saved offline could not get a number yet: ${e.message}"
                return
            }
            if (withContext(Dispatchers.IO) { orders.assignNumber(id, number) }) notices += "An order saved offline is now order $number."
        }
    }

    /**
     * A new payment advice's FY number (PA-26270001), from the cloud's own advice counter; null when
     * offline or signed out (saved as "Pending number"). Throws [AdviceLimitReached] after 9999 a year.
     */
    suspend fun allocateAdviceNo(payDate: LocalDate): String? {
        if (auth.session.value == null) return null
        return try {
            orderApi.allocateAdviceNo(payDate)
        } catch (e: AdviceLimitReached) {
            throw e
        } catch (e: CloudException) {
            null
        } catch (e: java.io.IOException) {
            null
        }
    }

    /** Advices saved offline get their number before anything about them uploads; same as orders. */
    private suspend fun numberPendingAdvices(notices: MutableList<String>) {
        val refs = withContext(Dispatchers.IO) { payments.numberPending() }
        for ((id, payDate, deleted) in refs) {
            if (deleted) {
                withContext(Dispatchers.IO) { payments.dropUnnumbered(id) }
                continue
            }
            val number = try {
                orderApi.allocateAdviceNo(payDate ?: LocalDate.now())
            } catch (e: AdviceLimitReached) {
                notices += e.message.orEmpty()
                return
            } catch (e: CloudException) {
                if (e.authFailed || e.storageFull) throw e
                notices += "Payment advices saved offline could not get a number yet: ${e.message}"
                return
            }
            if (withContext(Dispatchers.IO) { payments.assignNumber(id, number) }) {
                withContext(Dispatchers.IO) { payments.advice(id)?.let { a -> runCatching { onAdviceNumbered(a) } } }
                notices += "A payment advice saved offline is now ${AdviceNumber.display(number)}."
            }
        }
    }

    private suspend fun pullAll() {
        for (t in LocalSyncTable.ALL) pullTable(t)
    }

    private suspend fun <T> pullTable(t: LocalSyncTable<T>) =
        pullPages("cursor.${t.cloud.name}", { after, afterId -> orderApi.pull(t.cloud, after, afterId, pageSize) }, { it.serverUpdatedAt }, { it.id }) { page ->
            val pass = guard.screenPulled(t.cloud, page)
            t.applyPulled(db, pass).also { guard.pulledApplied(t.cloud, pass) }
        }

    private fun <T> readAhead(pulls: PullAhead, t: LocalSyncTable<T>) =
        pulls.start("cursor.${t.cloud.name}", kv["cursor.${t.cloud.name}"], pageSize, { after, afterId -> orderApi.pull(t.cloud, after, afterId, pageSize) }, { it.serverUpdatedAt }, { it.id })

    /** A delta pull of one table (see [DeltaPull]); its cursor is saved after each page is committed. */
    private suspend fun <R> pullPages(
        cursorKey: String,
        fetch: suspend (String?, String?) -> List<R>,
        updatedAt: (R) -> String,
        id: (R) -> String,
        apply: (List<R>) -> Int
    ): Int {
        val pulls = ahead
        return DeltaPull.run(
            saved = withContext(Dispatchers.IO) { kv[cursorKey] },
            serverStart = pulls?.serverStart ?: client.serverTime(),
            pageSize = pageSize,
            fetch = { after, afterId -> pulls?.fetch(cursorKey, after, afterId, fetch) ?: fetch(after, afterId) },
            updatedAt = updatedAt,
            id = id,
            apply = { page -> withContext(Dispatchers.IO) { apply(page) } },
            save = { cursor -> withContext(Dispatchers.IO) { kv[cursorKey] = cursor } }
        )
    }

    private suspend fun <T> push(t: LocalSyncTable<T>): Int {
        var sent = 0
        var previous: Set<Pair<String, Long>>? = null
        var batches = 0
        while (batches++ < MAX_PAGES) {
            val batch = withContext(Dispatchers.IO) { t.pending(db, pushBatch) }
            val keys = batch.mapTo(HashSet()) { it.id to it.updatedAt }
            if (batch.isEmpty() || keys == previous) break
            previous = keys
            val done = guard.push(t.cloud, batch)
            withContext(Dispatchers.IO) { t.markPushed(db, done) }
            sent += done.size
        }
        return sent
    }

    /** Same as the phone: on a duplicate number, rows go one by one and the clashing one is renumbered. */
    private suspend fun <T> pushNumbered(t: LocalSyncTable<T>, notices: MutableList<String>, resolve: suspend (PendingRow<T>) -> Pair<String?, Boolean>): Int {
        var sent = 0
        var batches = 0
        var progress = true
        while (progress && batches++ < MAX_PAGES) {
            val batch = withContext(Dispatchers.IO) { t.pending(db, pushBatch) }
            if (batch.isEmpty()) break
            progress = false
            try {
                val done = guard.push(t.cloud, batch)
                withContext(Dispatchers.IO) { t.markPushed(db, done) }
                sent += done.size
                progress = done.isNotEmpty()
            } catch (e: CloudException) {
                if (!e.duplicateKey) throw e
                for (row in batch) {
                    try {
                        val done = guard.push(t.cloud, listOf(row))
                        withContext(Dispatchers.IO) { t.markPushed(db, done) }
                        sent += done.size
                        if (done.isNotEmpty()) progress = true
                    } catch (e: CloudException) {
                        if (!e.duplicateKey) throw e
                        val (notice, renumbered) = resolve(row)
                        notice?.let(notices::add)
                        if (renumbered) progress = true
                    }
                }
            }
        }
        return sent
    }

    /**
     * The cloud already has another row with [old]'s number. A per-staff number is replaced locally;
     * an FY number (26270001) gets a fresh one from the cloud counter, which never hands one out twice.
     */
    private suspend fun <T> resolveDuplicate(
        row: PendingRow<T>, old: String, kind: Numbers.Kind, t: LocalSyncTable<T>, date: () -> LocalDate?
    ): Pair<String?, Boolean> {
        if (row.deleted) {
            // Deleted before it ever reached the cloud; there is nothing to keep there.
            withContext(Dispatchers.IO) { t.markPushed(db, listOf(row)) }
            return null to true
        }
        val isOrder = kind == Numbers.Kind.ORDER
        val label = if (isOrder) "Order" else "Payment advice"
        val replacement = if (OrderNumber.isFy(old)) {
            val day = date() ?: LocalDate.now()
            try {
                if (isOrder) orderApi.allocateOrderNo(day) else orderApi.allocateAdviceNo(day)
            } catch (e: CloudException) {
                if (e.authFailed || e.storageFull) throw e
                null
            } catch (e: OrderLimitReached) {
                null
            } catch (e: AdviceLimitReached) {
                null
            }
        } else {
            val parsable = if (isOrder) OrderNumber.prefixOf(old) != null else AdviceNumber.prefixOf(old) != null
            if (parsable) withContext(Dispatchers.IO) { numbers.replacementFor(kind, old) } else null
        }
        val done = replacement != null && withContext(Dispatchers.IO) {
            if (isOrder) orders.renumber(row.id, replacement) else payments.renumber(row.id, replacement)
        }
        if (done && !isOrder) withContext(Dispatchers.IO) { payments.advice(row.id)?.let { a -> runCatching { onAdviceNumbered(a) } } }
        val shown = { no: String -> if (isOrder) no else AdviceNumber.display(no) }
        return if (done) "$label ${shown(old)} was also used on another device; this copy is now ${shown(replacement!!)}." to true
        else "$label $old could not be uploaded: the cloud already has another one with that number." to false
    }

    // ------------------------------------------------------------------ maintenance

    /**
     * Archive then purge. Pulls again first so rows pushed in this round get their final cloud
     * version stored locally; only those exact versions are marked archived.
     */
    private suspend fun maintain(notices: MutableList<String>) {
        pullAll()
        guard.recordFound()
        var marked = 0
        for (t in LocalSyncTable.ALL) {
            var rounds = 0
            while (rounds++ < MAX_PAGES) {
                val batch = withContext(Dispatchers.IO) { t.toArchive(db, ARCHIVE_BATCH) }
                if (batch.isEmpty()) break
                val rows = JSONArray().apply { batch.forEach { (id, at) -> put(JSONObject().put("id", id).put("updated_at", at)) } }
                val acked = markArchived(t.cloud.name, rows, batch.map { it.first })
                marked += acked.size
                // A receipt only for rows the cloud really marked (a row edited meanwhile comes back in the next pull).
                withContext(Dispatchers.IO) { t.markArchived(db, batch.filter { it.first in acked }) }
                if (acked.isEmpty()) break
            }
        }
        val purged = JSONObject(client.call("POST", "rpc/ota_purge_archived_orders", body = "{}"))
        val openItems = purged.optString("rule") == "open_items"
        val restored = if (openItems) completeGroups(notices) else 0
        val summary = buildString {
            append("Archived ").append(marked).append(" row(s); removed from cloud: ")
            append(listOf("orders", "bills", "payment_advices").joinToString(", ") { "${purged.optInt(it)} ${it.replace('_', ' ')}" })
            if (purged.has("cutoff")) append(if (openItems) " (first archived before " else " (dated before ").append(purged.optString("cutoff")).append(")")
            if (purged.optBoolean("held_by_devices")) append("; some kept until every phone has synced")
            if (restored > 0) append("; ").append(restored).append(" row(s) uploaded again to complete their groups")
        }
        withContext(Dispatchers.IO) {
            kv[KEY_LAST_MAINTENANCE] = clock().toString()
            kv[KEY_LAST_PURGE] = summary
        }
    }

    /**
     * Reports how far this laptop has read every order table and the tombstones, so a purge waits for
     * it ([PullWatermark]); after more than 60 days away it says that records settled meanwhile may be missing.
     */
    private suspend fun reportPull(notices: MutableList<String>) {
        val cursors = withContext(Dispatchers.IO) { LocalSyncTable.ALL.map { kv["cursor.${it.cloud.name}"] } + kv[DELETIONS_CURSOR] }
        val through = PullWatermark.through(cursors) ?: return
        val now = clock()
        if (!PullWatermark.due(withContext(Dispatchers.IO) { kv[KEY_PULL_REPORTED]?.toLongOrNull() }, now)) return
        val device = withContext(Dispatchers.IO) { kv[KEY_DEVICE_ID] ?: java.util.UUID.randomUUID().toString().also { kv[KEY_DEVICE_ID] = it } }
        val expired = try {
            orderApi.reportPull(device, through).also { if (it != null) withContext(Dispatchers.IO) { kv[KEY_PULL_REPORTED] = now.toString() } }
        } catch (e: CloudException) {
            if (e.authFailed) throw e
            null
        } catch (e: java.io.IOException) {
            null
        }
        if (expired == true) notices += "This laptop was not synced for over 60 days: records settled on other devices meanwhile may be missing here. Restore a recent backup from the admin's laptop if any look unpaid."
    }

    /**
     * The cloud's archive acknowledgement: the ids it marked ([ota_mark_archived_ids]); with a cloud
     * from before it, the old count, trusted only when every row was marked.
     */
    private suspend fun markArchived(table: String, rows: JSONArray, ids: List<String>): Set<String> {
        val body = JSONObject().put("p_table", table).put("p_rows", rows).toString()
        return try {
            val acked = JSONArray(client.call("POST", "rpc/ota_mark_archived_ids", body = body).trim())
            (0 until acked.length()).mapTo(HashSet()) { acked.getString(it) }
        } catch (e: CloudException) {
            if (!e.missingInCloud) throw e
            val count = client.call("POST", "rpc/ota_mark_archived", body = body).trim().toIntOrNull() ?: 0
            if (count == ids.size) ids.toHashSet() else emptySet()
        }
    }

    /**
     * Uploads what the cloud should hold but lacks ([OpenItems.wanted]): open items, and the rest of any
     * group partly in the cloud (a late payment, edit or bill on a settled record brought part of it back).
     * Rows go as they are (same edit time), so a delete made elsewhere still wins. Returns how many were queued.
     */
    private suspend fun completeGroups(notices: MutableList<String>): Int {
        val inCloud = LocalSyncTable.ALL.associate { it.local to cloudIds(it.cloud.name) }
        val wanted = withContext(Dispatchers.IO) { OpenItems.wanted(db, inCloud) }
        var queued = 0
        for (t in LocalSyncTable.ALL) {
            val missing = wanted.of(t.local) - inCloud[t.local].orEmpty()
            if (missing.isNotEmpty()) withContext(Dispatchers.IO) { t.markPending(db, missing) }
            queued += missing.size
        }
        if (queued > 0) {
            pushNumbered(LocalSyncTable.ORDERS, notices) { row ->
                resolveDuplicate(row, row.value.offerNo, Numbers.Kind.ORDER, LocalSyncTable.ORDERS) { OrderNumber.parseOrderDate(row.value.date) }
            }
            push(LocalSyncTable.BILLS)
            push(LocalSyncTable.LINKS)
            pushNumbered(LocalSyncTable.ADVICES, notices) { row ->
                resolveDuplicate(row, row.value.adviceNo, Numbers.Kind.ADVICE, LocalSyncTable.ADVICES) { row.value.payDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() } }
            }
            push(LocalSyncTable.ADVICE_LINES)
        }
        return queued
    }

    /** Every id in a cloud table (keyset pages; the test login's path goes to its test_ table). */
    private suspend fun cloudIds(table: String): Set<String> {
        val ids = HashSet<String>()
        var after: String? = null
        var pages = 0
        while (pages++ < MAX_PAGES * 10) {
            val path = "$table?select=id&order=id.asc&limit=$ID_PAGE" + (after?.let { "&id=gt.$it" } ?: "")
            val page = JSONArray(client.call("GET", path))
            if (page.length() == 0) break
            for (i in 0 until page.length()) ids += page.getJSONObject(i).getString("id")
            after = page.getJSONObject(page.length() - 1).getString("id")
            if (page.length() < ID_PAGE) break
        }
        return ids
    }

    companion object {
        private const val DELETIONS_CURSOR = "cursor.ota_deletions"
        /** This installation's id for its pull watermark (per data set). */
        private const val KEY_DEVICE_ID = "sync.device_id"
        private const val KEY_PULL_REPORTED = "sync.pull_reported_at"
        private const val KEY_TEST_SPLIT = "test_tables_split"
        private const val MAX_PAGES = 100
        private const val ARCHIVE_BATCH = 500
        private const val ID_PAGE = 1000
        const val STORAGE_FULL = "Cloud storage is full. Changes are kept on this laptop and upload once space is freed " +
            "(run cloud clean-up)."
        private const val KEY_STAFF_CODE = "staff.code"
        private const val KEY_STAFF_NAME = "staff.name"
        private const val KEY_STAFF_ADMIN = "staff.admin"
        private const val KEY_STAFF_USER = "staff.user"
        private const val KEY_STAFF_CHECKED = "staff.checked"
        /** How often a sync round reads the staff row again (it rarely changes; sign-in always reads it). */
        private const val STAFF_RECHECK_MS = 6 * 60 * 60 * 1000L
        /** How often storage use is read when nothing was uploaded. */
        private const val USAGE_RECHECK_MS = 10 * 60 * 1000L
        private const val KEY_USAGE_CHECKED = "cloud.usage.checked"
        private const val KEY_LAST_SYNC = "sync.last"
        private const val KEY_LAST_MAINTENANCE = "maintenance.last"
        private const val KEY_LAST_PURGE = "maintenance.summary"
        private const val KEY_HEALTH = "health.report"
        private const val KEY_USAGE = "cloud.usage"
        private const val KEY_DATA_MODE = "data.mode"
        /** Per data set: its rows have been read again to learn their cloud revisions. */
        private const val KEY_REVISIONS = "cursor.edit_revisions_learned"
    }
}
