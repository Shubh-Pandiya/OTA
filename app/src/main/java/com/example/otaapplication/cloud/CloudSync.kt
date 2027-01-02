package com.example.otaapplication.cloud

import com.example.otaapplication.widget.HomeWidget
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import androidx.core.content.edit
import com.example.otaapplication.AdviceNumberAllocator
import com.example.otaapplication.AdvicePdf
import com.example.otaapplication.OrderFiles
import com.example.otaapplication.OrderNumberAllocator
import com.example.otaapplication.data.CatalogRepository
import com.example.otaapplication.data.PartyMatch
import com.example.otaapplication.data.DataSet
import com.example.otaapplication.data.ScanProfileStore
import com.example.otaapplication.data.GstSetting
import com.example.otaapplication.data.HistoryTransfer
import com.example.otaapplication.data.PaymentMath
import com.example.otaapplication.data.AdviceImageFiles
import com.example.otaapplication.data.LocalOrders
import com.example.otaapplication.data.OtaAccounts
import com.example.otaapplication.data.Deletion
import com.example.otaapplication.data.LocalDeletions
import com.example.otaapplication.data.LocalRecords
import com.example.otaapplication.data.OtaDatabase
import com.example.otaapplication.data.PartyType
import com.example.otaapplication.data.PaymentRepository
import com.example.otaapplication.data.PhoneHealth
import com.example.otaapplication.data.SyncIds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

data class CloudStatus(
    val configured: Boolean,
    val email: String? = null,
    val syncing: Boolean = false,
    val lastSyncAt: Long? = null,
    val lastError: String? = null,
    /** The last attempt failed only because there was no network; edits upload when it returns. */
    val offline: Boolean = false,
    val pending: Int = 0,
    /** Something from the last order sync the user should know (e.g. an order got a new number). */
    val notice: String? = null,
    /** Cloud database use and the GST % from the last successful check. */
    val usage: CloudUsage? = null,
    /** The cloud refused writes because it is out of space; edits stay pending on the phone. */
    val storageFull: Boolean = false,
    /** Records edited here and elsewhere, set aside until the user picks a version. */
    val conflicts: Int = 0,
    /** The last sync health check of this data set, and whether one is running. */
    val health: HealthReport? = null,
    val healthRunning: Boolean = false
) {
    val signedIn: Boolean get() = email != null
}

enum class SyncOutcome { SKIPPED, SUCCESS, OFFLINE, FAILED, SIGNED_OUT }

/** App-wide cloud state: staff sign-in and syncing the catalog, orders and bills with Supabase. */
class CloudSync private constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val config = SupabaseConfig.fromBuildConfig()
    private val repository = CatalogRepository(OtaDatabase.get(context))
    private val auth = SupabaseAuth(config, SessionStore(prefs))
    private val cursors = PrefsSyncCursors(DataSet.cursorPrefs(context))
    private val client = PostgrestClient(config, auth)
    private val engine = CatalogSync(repository, PostgrestCatalogApi(client), cursors, serverTime = client::serverTime)
    private val orders = LocalOrders.get(context)
    private val payments = PaymentRepository.get(context)
    private val orderApi = PostgrestOrderApi(client)
    private val orderCursors = PrefsCursorStore(DataSet.cursorPrefs(context))
    private val numberPrefs = context.getSharedPreferences(OrderNumberAllocator.PREFS, Context.MODE_PRIVATE)
    private val records = LocalRecords(OtaDatabase.get(context), orders, payments)
    private val guard = EditGuard(orderApi, records, myUserId = { auth.session.value?.userId })
    private val orderEngine = OrderSync(
        orders, orderApi, orderCursors,
        renumber = OrderNumberAllocator(numberPrefs, orders.history, orders.index)::replacementFor,
        payments = payments,
        renumberAdvice = AdviceNumberAllocator(numberPrefs, payments)::replacementFor,
        numberOrder = { uuid, offerNo ->
            // Saved again under its number, which also makes the order PDF it had to wait for.
            orders.get(uuid)?.let { OrderFiles(context, orders).save(it.copy(offerNo = offerNo), uuid).ok } ?: false
        },
        numberAdvice = { adviceId, adviceNo ->
            // The advice PDF waited for the number too.
            payments.assignNumber(adviceId, adviceNo).also { numbered ->
                if (numbered) payments.advice(adviceId)?.let { runCatching { AdvicePdf.write(context, it) } }
            }
        },
        adviceRenumbered = { adviceId ->
            payments.advice(adviceId)?.let { runCatching { AdvicePdf.write(context, it) } }
        },
        guard = guard
    )
    val scanProfiles = ScanProfileStore.get(context)
    private val scanSync = ScanProfileSync(
        scanProfiles, PostgrestScanProfileApi(client),
        { orderCursors.get(ScanProfileSync.TABLE) }, { orderCursors.set(ScanProfileSync.TABLE, it) },
        serverTime = client::serverTime
    )
    private val deletions = DeletionSync(
        orderApi, orderCursors,
        pending = { LocalDeletions.pending(OtaDatabase.get(context).writableDatabase, it) },
        markSent = { LocalDeletions.markSent(OtaDatabase.get(context).writableDatabase, it) },
        apply = ::applyDeletions,
        resetTable = { table ->
            // The cloud kept a row edited after this phone deleted it: read that table again.
            PartyType.entries.firstOrNull { it.table == table }?.let { cursors.set(it, null) } ?: orderCursors.set(table, null)
        },
        guard = guard
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncLock = Mutex()
    private var scheduled: Job? = null
    private var foregroundPoll: Job? = null
    @Volatile private var lastAttemptAt = 0L

    private val _status = MutableStateFlow(
        CloudStatus(
            configured = config.isConfigured,
            email = auth.session.value?.email,
            lastSyncAt = prefs.getLong(KEY_LAST_SYNC, 0).takeIf { it > 0 },
            usage = CloudUsage.parse(prefs.getString(KEY_USAGE, null)),
            storageFull = prefs.getBoolean(KEY_STORAGE_FULL, false),
            health = HealthReport.parse(DataSet.cursorPrefs(context).getString(KEY_HEALTH, null))
        )
    )
    val status: StateFlow<CloudStatus> = _status.asStateFlow()

    init {
        _status.value.usage?.let { GstSetting.percent = it.gstPercent }
        // Before 2.0.10 a pulled bill was skipped when another supplier's bill had its number here:
        // read bills and what hangs off them once more.
        val cursorPrefs = DataSet.cursorPrefs(context)
        if (!cursorPrefs.getBoolean(KEY_BILLS_REPULLED, false)) {
            listOf(OrderTable.BILLS.name, OrderTable.LINKS.name, OrderTable.ADVICE_LINES.name).forEach { orderCursors.set(it, null) }
            cursorPrefs.edit().putBoolean(KEY_BILLS_REPULLED, true).apply()
        }
    }

    private val _catalogChanges = MutableStateFlow(0)
    /** Increases whenever a sync changed the local catalog, so open screens can reload. */
    val catalogChanges: StateFlow<Int> = _catalogChanges.asStateFlow()

    private val _orderChanges = MutableStateFlow(0)
    /** Increases whenever a sync changed orders or bills on this phone. */
    val orderChanges: StateFlow<Int> = _orderChanges.asStateFlow()

    private val _staff = MutableStateFlow(loadStaff())
    /**
     * The signed-in staff member's order number digit, cached so orders can be created offline.
     * Null until fetched at sign-in, or when the owner hasn't given this login a code.
     */
    val staff: StateFlow<StaffInfo?> = _staff.asStateFlow()

    init {
        adoptDataMode()
        // Order edits (new, changed, deleted, bills) upload shortly after they are made.
        // The home-screen widget shows order and bill counts, so it refreshes too.
        orders.index.onLocalChange = { requestSync(delayMillis = 1_500); HomeWidget.refresh(context) }
        payments.onLocalChange = { requestSync(delayMillis = 1_500); HomeWidget.refresh(context) }
        scope.launch { refreshPending() }
        if (config.isConfigured && auth.session.value != null) CatalogSyncWorker.schedule(context)
        // Retry as soon as the phone is back online after an offline failure.
        context.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val s = _status.value
                    if (s.offline || s.pending > 0) requestSync(delayMillis = 2_000)
                }
            }
        )
    }

    suspend fun signIn(email: String, password: String, restartIntent: () -> Intent? = { null }) {
        check(config.isConfigured) { "Cloud is not set up in this build" }
        val session = syncLock.withLock {
            val session = auth.signIn(email, password)
            val mode = OtaAccounts.dataMode(session.email)
            if ((mode == OtaAccounts.MODE_TEST) != DataSet.isTest(context)) {
                // Real and test data live in separate sets on the phone; each keeps its own unsynced
                // changes, but they are only sent by a login of the same kind, so send them first.
                val pending = pendingCount()
                if (pending > 0) {
                    auth.signOut()
                    throw CloudException(
                        "This phone has $pending unsynced change${if (pending == 1) "" else "s"} from " +
                            (if (DataSet.isTest(context)) "the test account" else "a staff account") +
                            ". Sign in with that account and let it sync first."
                    )
                }
                // Restarts the app on the other data set; nothing below runs.
                DataSet.switchTo(context, mode, restartIntent())
            }
            prefs.edit { putString(KEY_DATA_MODE, mode) }
            session
        }
        _status.update { it.copy(email = session.email, lastError = null) }
        CatalogSyncWorker.schedule(context)
        requestSync()
    }

    suspend fun signOut() {
        scheduled?.cancel()
        CatalogSyncWorker.cancel(context)
        syncLock.withLock {
            auth.signOut()
            // Next sign-in pulls everything again; local rows and pending edits are kept.
            PartyType.entries.forEach { cursors.set(it, null) }
            ORDER_TABLES.forEach { orderCursors.set(it, null) }
            orderCursors.set(DeletionSync.CURSOR, null)
            orderCursors.set(ScanProfileSync.TABLE, null)
            saveStaff(null)
            prefs.edit { remove(KEY_LAST_SYNC).remove(KEY_USAGE).remove(KEY_USAGE_CHECKED).remove(KEY_STORAGE_FULL) }
            StorageAlert.update(context, null, full = false)
        }
        _status.update {
            it.copy(email = null, lastSyncAt = null, lastError = null, offline = false, notice = null, usage = null, storageFull = false)
        }
    }

    /**
     * "Reset learning": every supplier's bill-scan learning starts over, on this phone now and on
     * every other device after its next sync.
     */
    fun resetScanLearning(): Int = scanProfiles.resetAll().also { requestSync() }

    /** Admin only: changes the GST % new bills include, on every device (bills already saved keep theirs). */
    suspend fun setGstPercent(percent: Double) {
        orderApi.updateGstPercent(percent)
        GstSetting.percent = PaymentMath.round2(percent)
        _status.update { s -> s.copy(usage = s.usage?.copy(gstPercent = GstSetting.percent)) }
        prefs.edit { _status.value.usage?.let { putString(KEY_USAGE, it.toJson()) } }
    }

    /**
     * Test account only: deletes everything it made in the cloud, then empties this phone's copy
     * (orders and their PDFs, bills, advices, catalog). Returns the cloud's per-table counts.
     */
    suspend fun clearTestData(): Map<String, Int> {
        check(OtaAccounts.isTest(auth.session.value?.email)) { "Only the test account can clear test data" }
        scheduled?.cancel()
        val counts = syncLock.withLock {
            val counts = orderApi.clearTestData()
            wipeLocalData(deleteFiles = true)
            counts
        }
        _catalogChanges.update { it + 1 }
        _orderChanges.update { it + 1 }
        _status.update { it.copy(lastSyncAt = null, lastError = null, notice = null, pending = pendingCount()) }
        return counts
    }

    /**
     * The open data set must belong to the signed-in login (it can differ only if the app was killed
     * while switching): otherwise restart on the right one before anything syncs.
     */
    private fun adoptDataMode() {
        val email = auth.session.value?.email ?: return
        val mode = OtaAccounts.dataMode(email)
        if ((mode == OtaAccounts.MODE_TEST) != DataSet.isTest(context)) DataSet.switchTo(context, mode)
    }

    /**
     * Empties every synced table and the order history on this phone and forgets the sync cursors,
     * so the next round pulls the signed-in login's data from scratch. With [deleteFiles] the order
     * and advice PDFs made from that data go too. Reminders and settings stay. Runs under [syncLock].
     */
    private fun wipeLocalData(deleteFiles: Boolean) {
        if (deleteFiles) for (id in payments.allAdviceIds()) {
            payments.advice(id)?.let { runCatching { AdvicePdf.fileFor(it).delete() } }
        }
        orders.history.locked {
            val array = orders.history.readArray()
            if (deleteFiles) for (i in 0 until array.length()) {
                val entry = array.optJSONObject(i) ?: continue
                LocalOrders.deleteFiles(entry.optString("filePath"), entry.optString("pdfFileName").ifBlank { null })
            }
            orders.history.write(org.json.JSONArray())
            OtaDatabase.get(context).clearSyncedData()
        }
        if (deleteFiles) AdviceImageFiles.forContext(context).clear()
        PartyType.entries.forEach { cursors.set(it, null) }
        ORDER_TABLES.forEach { orderCursors.set(it, null); orderCursors.set("orphans.$it", null) }
        orderCursors.set(DeletionSync.CURSOR, null)
        orderCursors.set(ScanProfileSync.TABLE, null)
        scanProfiles.clear()
        prefs.edit { remove(KEY_LAST_SYNC) }
        DataSet.cursorPrefs(context).edit { remove(KEY_HEALTH) }
        _status.update { it.copy(health = null) }
        _catalogChanges.update { it + 1 }
        _orderChanges.update { it + 1 }
    }

    /**
     * Adds the laptop's history ([HistoryTransfer] file at [uri], opened with [code]): only records this
     * phone lacks, never over a local edit or a delete waiting here. Returns how many were added.
     */
    suspend fun importHistory(uri: android.net.Uri, code: String): Int {
        val added = syncLock.withLock {
            withContext(Dispatchers.IO) {
                val history = context.contentResolver.openInputStream(uri)?.use { HistoryTransfer.read(it, code) }
                    ?: throw IOException("Couldn't open the file")
                if (history.testData != DataSet.isTest(context)) throw IOException(
                    if (history.testData) "this file holds test data. Sign in with the test account to import it."
                    else "this file holds real data. Sign in with a staff account to import it."
                )
                val local = PhoneHealth(OtaDatabase.get(context), orders, repository, records)
                HistoryTransfer.TABLES.sumOf { table -> history.tables[table].orEmpty().chunked(500).sumOf { local.restoreMissing(table, it).size } }
            }
        }
        if (added > 0) {
            _orderChanges.update { it + 1 }
            HomeWidget.refresh(context)
        }
        return added
    }

    /** Schedules a sync; repeated requests within [delayMillis] collapse into one. */
    fun requestSync(delayMillis: Long = 0) {
        refreshPendingAsync()
        if (!config.isConfigured || auth.session.value == null) return
        scheduled?.cancel()
        scheduled = scope.launch {
            delay(delayMillis)
            // Not a child of this job: a newer request must not cancel a sync already running.
            scope.launch { healthCheckIfDue(); syncNow() }
        }
    }

    /**
     * Called when the app becomes visible: syncs right away (unless one just ran) and then keeps
     * pulling every [FOREGROUND_POLL_MS] while visible, so edits from other phones show up quickly.
     */
    fun onAppForeground() {
        if (System.currentTimeMillis() - lastAttemptAt > FOREGROUND_MIN_GAP_MS) requestSync()
        if (foregroundPoll?.isActive == true) return
        foregroundPoll = scope.launch {
            while (isActive) {
                delay(FOREGROUND_POLL_MS)
                // Skip a round if another sync (edit, reconnect, manual) ran recently.
                if (System.currentTimeMillis() - lastAttemptAt >= FOREGROUND_POLL_MS - FOREGROUND_MIN_GAP_MS) {
                    // Separate job: leaving the app must not cut a round off halfway.
                    scope.launch { healthCheckIfDue(); syncNow() }.join()
                }
            }
        }
    }

    /** Called when the app is no longer visible; background sync is left to WorkManager. */
    fun onAppBackground() {
        foregroundPoll?.cancel()
        foregroundPoll = null
    }

    /**
     * Runs one sync round. Manual, automatic and background syncs share [syncLock], so they never
     * overlap; a caller that arrives while a round is running waits and then runs its own round.
     */
    /**
     * The next agency-wide order number from the cloud, for a new order dated [orderDate].
     * Throws when offline or not signed in (the order is then saved with a pending number) and
     * [OrderLimitReached] when the financial year's numbers are used up.
     */
    suspend fun allocateOrderNo(orderDate: LocalDate): String {
        if (!config.isConfigured || auth.session.value == null) throw CloudException("Not signed in")
        return withTimeoutOrNull(ALLOCATE_TIMEOUT_MS) { orderApi.allocateOrderNo(orderDate) } ?: throw SocketTimeoutException("No answer from the cloud")
    }

    /** The next payment advice number from the cloud; throws when offline (the advice is then saved pending). */
    suspend fun allocateAdviceNo(payDate: LocalDate): String {
        if (!config.isConfigured || auth.session.value == null) throw CloudException("Not signed in")
        return withTimeoutOrNull(ALLOCATE_TIMEOUT_MS) { orderApi.allocateAdviceNo(payDate) } ?: throw SocketTimeoutException("No answer from the cloud")
    }

    /** Runs [block] while no sync round can start (e.g. copying the database files). */
    suspend fun <T> whileSyncPaused(block: suspend () -> T): T = syncLock.withLock { block() }

    suspend fun syncNow(): SyncOutcome {
        if (!config.isConfigured || auth.session.value == null) return SyncOutcome.SKIPPED
        return syncLock.withLock {
            // Signed out while waiting for the running round.
            if (auth.session.value == null) return@withLock SyncOutcome.SKIPPED
            lastAttemptAt = System.currentTimeMillis()
            _status.update { it.copy(syncing = true) }
            try {
                // A full cloud refuses uploads but still serves pulls: keep going with the other
                // tables and report it at the end. Rows that failed to upload stay pending.
                var fullError: CloudException? = null
                suspend fun <T> part(block: suspend () -> T): T? = try {
                    block()
                } catch (e: CloudException) {
                    if (!e.storageFull) throw e
                    fullError = e
                    null
                }
                withContext(Dispatchers.IO) { guard.begin() }
                learnRevisions()
                val deleted = part { deletions.syncAll() }
                val removed = deleted?.removed.orEmpty()
                if (PartyType.entries.any { (removed[it.table] ?: 0) > 0 }) {
                    PartyMatch.catalogChanged()
                    _catalogChanges.update { it + 1 }
                }
                if (removed.keys.any { it in ORDER_TABLES }) _orderChanges.update { it + 1 }
                val (result, orderResult) = coroutineScope {
                    // Deletes are done: now every table's changes are read in parallel and applied in order.
                    val ahead = PullAhead(this, client.serverTime())
                    try {
                        engine.readAhead(ahead)
                        orderEngine.readAhead(ahead)
                        val result = part { engine.syncAll(ahead) }
                        if ((result?.pulledChanges ?: 0) > 0) _catalogChanges.update { it + 1 }
                        refreshStaff()
                        result to part { orderEngine.syncAll(ahead) }
                    } finally {
                        ahead.stop()
                    }
                }
                if (orderResult != null && (orderResult.pulledChanges > 0 || orderResult.notices.isNotEmpty())) {
                    _orderChanges.update { it + 1 }
                }
                // After the catalog, so a new supplier is in the cloud before its profile.
                part { scanSync.sync() }
                // Only after every order table and the tombstones were read in full: a purge then waits for this phone.
                if (deleted != null && orderResult != null) reportPull()
                val wrote = (deleted?.pushed ?: 0) + (result?.pushed ?: 0) + (orderResult?.pushed ?: 0) > 0
                refreshUsage(full = fullError != null, wrote = wrote)
                fullError?.let { throw it }
                val now = System.currentTimeMillis()
                prefs.edit { putLong(KEY_LAST_SYNC, now) }
                _status.update {
                    it.copy(
                        lastSyncAt = now, lastError = null, offline = false,
                        notice = orderResult?.notices?.lastOrNull() ?: it.notice
                    )
                }
                SyncOutcome.SUCCESS
            } catch (e: CloudException) {
                val sessionLost = e.authFailed && auth.session.value == null
                if (e.storageFull) {
                    // Over the plan quota (402) every call fails, so the usage check above may not have run.
                    if (!_status.value.storageFull) setStorageFull(true)
                    StorageAlert.update(context, _status.value.usage, full = true)
                }
                _status.update {
                    it.copy(
                        lastError = if (e.storageFull) StorageAlert.FULL else e.message,
                        offline = false, email = if (sessionLost) null else it.email
                    )
                }
                if (sessionLost) {
                    CatalogSyncWorker.cancel(context)
                    SyncOutcome.SIGNED_OUT
                } else {
                    SyncOutcome.FAILED
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val offline = isOffline(e)
                _status.update { it.copy(lastError = friendlyError(e), offline = offline) }
                if (offline) SyncOutcome.OFFLINE else SyncOutcome.FAILED
            } finally {
                _status.update { it.copy(syncing = false, pending = pendingCount(), conflicts = records.conflictCount()) }
                HomeWidget.refresh(context)
            }
        }
    }

    /**
     * Reports how far this phone has read (see [PullWatermark]). A phone silent for over 60 days no
     * longer held the purge, so records settled meanwhile may be missing here: it says so once.
     * Never fails the round (an older cloud, a full one or a dropped link just skip it).
     */
    private suspend fun reportPull() {
        val through = PullWatermark.through((ORDER_TABLES + DeletionSync.CURSOR).map { orderCursors.get(it) }) ?: return
        val setPrefs = DataSet.cursorPrefs(context)
        val now = System.currentTimeMillis()
        if (!PullWatermark.due(setPrefs.getLong(KEY_PULL_REPORTED, -1L).takeIf { it >= 0 }, now)) return
        val device = setPrefs.getString(KEY_DEVICE_ID, null)
            ?: java.util.UUID.randomUUID().toString().also { id -> setPrefs.edit { putString(KEY_DEVICE_ID, id) } }
        val expired = try {
            orderApi.reportPull(device, through).also { if (it != null) setPrefs.edit { putLong(KEY_PULL_REPORTED, now) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: CloudException) {
            if (e.authFailed) throw e
            null
        } catch (e: IOException) {
            null
        }
        if (expired == true) _status.update { it.copy(notice = EXPIRED_NOTICE) }
    }

    /** True when the sync health check is due on this phone (about monthly; a failed one again the next day). */
    fun healthDue(): Boolean =
        config.isConfigured && auth.session.value != null && !_status.value.healthRunning && HealthReport.due(_status.value.health, System.currentTimeMillis())

    /** Runs the sync health check when it is due (called after automatic syncs). */
    suspend fun healthCheckIfDue() {
        if (healthDue()) healthCheck(force = false)
    }

    /**
     * Compares records independently of normal sync so an audit never overwrites a mismatch.
     * The report is kept per data set and shown in the sync status. Null when signed out.
     */
    suspend fun healthCheck(force: Boolean = true): HealthReport? = syncLock.withLock {
        val session = auth.session.value ?: return@withLock null
        if (!config.isConfigured || OtaAccounts.isTest(session.email) != DataSet.isTest(context)) return@withLock null
        if (!force && !healthDue()) return@withLock _status.value.health
        _status.update { it.copy(healthRunning = true) }
        try {
            val report = try {
                withContext(Dispatchers.IO) {
                    SyncHealth(orderApi, PhoneHealth(OtaDatabase.get(context), orders, repository, records), records).run()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                HealthReport(System.currentTimeMillis(), error = friendlyError(e))
            }
            DataSet.cursorPrefs(context).edit { putString(KEY_HEALTH, report.toJson()) }
            _status.update { it.copy(health = report) }
            if (report.downloaded > 0 || report.error != null) {
                _orderChanges.update { it + 1 }
                PartyMatch.catalogChanged()
                _catalogChanges.update { it + 1 }
            }
            HomeWidget.refresh(context)
            report
        } finally {
            _status.update { it.copy(healthRunning = false) }
        }
    }

    /**
     * Once per data set after updating to edit conflicts: reads the order tables again so every row
     * learns its cloud revision (until then, edits of older rows sync by edit time as before).
     */
    private fun learnRevisions() {
        if (orderCursors.get(KEY_REVISIONS) != null) return
        ORDER_TABLES.forEach { orderCursors.set(it, null) }
        orderCursors.set(KEY_REVISIONS, "1")
    }

    /** Records set aside as edit conflicts, oldest first. */
    fun conflicts(): List<EditConflict> = guard.conflicts()

    /** Bill number for a line or link in a conflict, for display. */
    fun billLabel(billId: String): String? = records.billLabel(billId)

    /**
     * Applies the user's choice for a conflict (needs the cloud: the record is read again first).
     * Returns a message for the user; the chosen version uploads with the next sync.
     */
    suspend fun resolveConflict(id: String, choice: EditGuard.Choice): String {
        if (!config.isConfigured || auth.session.value == null) throw CloudException("Sign in to resolve conflicts")
        val message = syncLock.withLock { withContext(Dispatchers.IO) { guard.resolve(id, choice) } }
        _status.update { it.copy(conflicts = records.conflictCount()) }
        _orderChanges.update { it + 1 }
        requestSync()
        return message
    }

    private fun refreshPendingAsync() = scope.launch { refreshPending() }

    private fun refreshPending() {
        val pending = pendingCount()
        val conflicts = records.conflictCount()
        _status.update { it.copy(pending = pending, conflicts = conflicts) }
    }

    private fun pendingCount() = repository.pendingCount() + orders.index.pendingCount() + payments.pendingCount() +
        LocalDeletions.pendingCount(OtaDatabase.get(context).readableDatabase)

    /** Tombstones from the cloud, each handed to the store that owns its table. Removed rows per table. */
    private fun applyDeletions(rows: List<Deletion>): Map<String, Int> =
        rows.groupBy { it.table }.mapValues { (table, list) ->
            when (table) {
                OrderTable.ORDERS.name -> orders.applyDeletions(list)
                OrderTable.BILLS.name, OrderTable.LINKS.name -> orders.index.applyDeletions(list)
                OrderTable.ADVICES.name, OrderTable.ADVICE_LINES.name -> payments.applyDeletions(list)
                else -> if (PartyType.entries.any { it.table == table }) repository.applyDeletions(list) else 0
            }
        }

    fun dismissNotice() = _status.update { it.copy(notice = null) }

    /**
     * Reads storage use and the GST % and raises or clears the alert. The small RPC runs when this
     * round uploaded something, the cloud is (nearly) full, or it hasn't run for [USAGE_RECHECK_MS];
     * otherwise the last reading stands (only uploads grow the database).
     */
    private suspend fun refreshUsage(full: Boolean, wrote: Boolean) {
        val cached = _status.value.usage
        val due = wrote || full || cached == null || cached.warning || _status.value.storageFull ||
            System.currentTimeMillis() - prefs.getLong(KEY_USAGE_CHECKED, 0) !in 0 until USAGE_RECHECK_MS
        val fresh = if (!due) null else try {
            orderApi.usage()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val usage = fresh ?: cached
        prefs.edit {
            if (usage != null) putString(KEY_USAGE, usage.toJson())
            if (fresh != null) putLong(KEY_USAGE_CHECKED, System.currentTimeMillis())
        }
        _status.update { it.copy(usage = usage) }
        usage?.let { GstSetting.percent = it.gstPercent }
        setStorageFull(full)
        StorageAlert.update(context, usage, full)
    }

    private fun setStorageFull(full: Boolean) {
        prefs.edit { putBoolean(KEY_STORAGE_FULL, full) }
        _status.update { it.copy(storageFull = full) }
    }

    /** Reads this login's staff code when unknown or not checked for a while. Runs under [syncLock]. */
    private suspend fun refreshStaff() {
        val session = auth.session.value ?: return
        val checkedAt = prefs.getLong(KEY_STAFF_CHECKED, 0)
        val fresh = prefs.getString(KEY_STAFF_USER, null) == session.userId &&
            System.currentTimeMillis() - checkedAt < STAFF_RECHECK_MS
        if (_staff.value != null && fresh) return
        val info = orderApi.staff(session.userId)
        saveStaff(info, session.userId)
    }

    private fun loadStaff(): StaffInfo? {
        val code = prefs.getInt(KEY_STAFF_CODE, 0)
        return if (code in 1..9 && auth.session.value?.userId == prefs.getString(KEY_STAFF_USER, null)) {
            StaffInfo(code, prefs.getString(KEY_STAFF_NAME, "").orEmpty())
        } else null
    }

    private fun saveStaff(info: StaffInfo?, userId: String? = null) {
        prefs.edit {
            if (info == null || userId == null) {
                listOf(KEY_STAFF_CODE, KEY_STAFF_NAME, KEY_STAFF_USER, KEY_STAFF_CHECKED).forEach(::remove)
                if (userId != null) putString(KEY_STAFF_USER, userId).putLong(KEY_STAFF_CHECKED, System.currentTimeMillis())
            } else {
                putInt(KEY_STAFF_CODE, info.code).putString(KEY_STAFF_NAME, info.name)
                    .putString(KEY_STAFF_USER, userId).putLong(KEY_STAFF_CHECKED, System.currentTimeMillis())
            }
        }
        _staff.value = info
    }

    companion object {
        private const val PREFS = "ota_cloud"
        private const val KEY_LAST_SYNC = "last_sync_at"
        private const val KEY_STAFF_CODE = "staff_code"
        private const val KEY_STAFF_NAME = "staff_name"
        private const val KEY_STAFF_USER = "staff_user_id"
        private const val KEY_STAFF_CHECKED = "staff_checked_at"
        private const val KEY_USAGE = "cloud_usage"
        private const val KEY_USAGE_CHECKED = "cloud_usage_checked_at"
        private const val KEY_STORAGE_FULL = "cloud_storage_full"
        private const val KEY_BILLS_REPULLED = "bills_repulled_2_0_10"
        /** In the data set's prefs: the last sync health check's report. */
        private const val KEY_HEALTH = "health_report"
        /** In the data set's prefs: this installation's id for its pull watermark (ota_report_pull). */
        private const val KEY_DEVICE_ID = "sync_device_id"
        private const val KEY_PULL_REPORTED = "sync_pull_reported_at"
        const val EXPIRED_NOTICE = "This phone was not synced for over 60 days, so bills settled meanwhile may still look unpaid here. " +
            "Export history from the laptop (Sync & Cloud) and import it under Sync Settings."
        /** "production" or "test": whose data this phone holds ([OtaAccounts.dataMode]). */
        private const val KEY_DATA_MODE = DataSet.KEY_DATA_MODE
        /** How often a known staff code is checked again (codes rarely change). */
        private const val ALLOCATE_TIMEOUT_MS = 10_000L
        private const val STAFF_RECHECK_MS = 6 * 60 * 60 * 1000L
        /** How often storage use is read when this phone uploaded nothing. */
        private const val USAGE_RECHECK_MS = 10 * 60 * 1000L
        /** Cursor key: this data set's rows have been read again to learn their revisions. */
        private const val KEY_REVISIONS = "edit_revisions_learned"
        private val ORDER_TABLES = listOf(
            OrderTable.ORDERS.name, OrderTable.BILLS.name, OrderTable.LINKS.name, OrderTable.ADVICES.name, OrderTable.ADVICE_LINES.name
        )
        /** A foreground sync is skipped if any sync started less than this long ago. */
        private const val FOREGROUND_MIN_GAP_MS = 5_000L
        /** Pull interval while the app is on screen (one request per table, mostly in parallel, when nothing changed). */
        private const val FOREGROUND_POLL_MS = 30_000L

        @Volatile private var instance: CloudSync? = null

        fun get(context: Context): CloudSync = instance ?: synchronized(this) {
            instance ?: CloudSync(context.applicationContext).also { instance = it }
        }

        private fun isOffline(e: Throwable) =
            e is UnknownHostException || e is ConnectException || e is SocketTimeoutException || e is NoRouteToHostException

        fun friendlyError(e: Throwable): String = when (e) {
            is CloudException -> e.message ?: "Cloud error"
            is UnknownHostException, is ConnectException, is NoRouteToHostException -> "No internet connection"
            is SocketTimeoutException -> "Connection timed out"
            is SSLException -> "Secure connection failed (${e.message})"
            is IOException -> "Network error: ${e.message ?: e.javaClass.simpleName}"
            else -> e.message ?: e.javaClass.simpleName
        }
    }
}
