package com.example.otaapplication.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import com.example.otaapplication.security.EncryptedDb
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteOpenHelper

/**
 * Bill-scan learning per supplier (see [ScanProfile]), shared with the other devices through the
 * cloud's scan_profiles table. Kept in its own small encrypted database per data set, apart from
 * the order database. Profiles are keyed by the catalog supplier's id; one whose supplier is no
 * longer in the catalog is simply not used ([forSuppliers]).
 */
class ScanProfileStore private constructor(context: Context, name: String) :
    SQLiteOpenHelper(context, name, EncryptedDb.keyFor(context, name), null, 1, 0, null, null, false), ScanProfileLocal {

    private val _changes = MutableStateFlow(0)
    val changes: StateFlow<Int> = _changes

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE profiles (supplier_id TEXT PRIMARY KEY, json TEXT NOT NULL, rev INTEGER NOT NULL DEFAULT 0, " +
                "dirty INTEGER NOT NULL DEFAULT 0)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    @Synchronized
    override fun get(supplierId: String): StoredScanProfile? =
        readableDatabase.rawQuery("SELECT * FROM profiles WHERE supplier_id = ?", arrayOf(supplierId)).use { c ->
            if (c.moveToFirst()) c.toStored() else null
        }

    @Synchronized
    fun all(): List<StoredScanProfile> = query("SELECT * FROM profiles")

    @Synchronized
    override fun dirty(): List<StoredScanProfile> = query("SELECT * FROM profiles WHERE dirty = 1")

    /** Learned profiles of the suppliers still in the catalog (id → name). */
    fun forSuppliers(suppliers: Map<String, String>): List<ScanProfile> =
        all().filter { it.supplierId in suppliers && !it.profile.isEmpty }.map { it.profile }

    /** Changes a supplier's profile on this phone (learning, reset); sent to the cloud on the next sync. */
    @Synchronized
    fun update(supplierId: String, change: (ScanProfile) -> ScanProfile): ScanProfile {
        val old = get(supplierId)
        val new = change(old?.profile ?: ScanProfile(supplierId)).copy(supplier = supplierId)
        if (old?.profile != new) {
            write(StoredScanProfile(supplierId, new, old?.rev ?: 0, dirty = true))
            changed()
        }
        return new
    }

    /** "Reset learning": every supplier's profile starts over, on every device once synced. */
    @Synchronized
    fun resetAll(): Int {
        val reset = all().filterNot { it.profile.isEmpty && it.profile.gen > 0 }
        writableDatabase.beginTransaction()
        try {
            reset.forEach { write(it.copy(profile = it.profile.reset(), dirty = true)) }
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
        if (reset.isNotEmpty()) changed()
        return reset.size
    }

    @Synchronized
    override fun applyRemote(rows: List<RemoteScanProfile>): Int {
        var changed = 0
        writableDatabase.beginTransaction()
        try {
            for (row in rows) {
                val old = get(row.supplierId)
                val new = ScanProfileLocal.merged(old, row) ?: continue
                if (new != old) {
                    write(new)
                    if (new.profile != old?.profile) changed++
                }
            }
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
        if (changed > 0) changed()
        return changed
    }

    @Synchronized
    override fun markPushed(supplierId: String, sentJson: String, rev: Long) {
        val now = get(supplierId) ?: return
        val same = ScanProfile.fromJson(supplierId, sentJson) == now.profile
        write(now.copy(rev = rev, dirty = !same))
    }

    @Synchronized
    override fun remove(supplierId: String) {
        if (writableDatabase.delete("profiles", "supplier_id = ?", arrayOf(supplierId)) > 0) changed()
    }

    @Synchronized
    fun clear() {
        writableDatabase.delete("profiles", null, null)
        changed()
    }

    private fun write(row: StoredScanProfile) {
        writableDatabase.insertWithOnConflict("profiles", null, ContentValues().apply {
            put("supplier_id", row.supplierId)
            put("json", row.profile.toJson())
            put("rev", row.rev)
            put("dirty", if (row.dirty) 1 else 0)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun query(sql: String): List<StoredScanProfile> = readableDatabase.rawQuery(sql, null).use { c ->
        buildList { while (c.moveToNext()) c.toStored()?.let(::add) }
    }

    private fun Cursor.toStored(): StoredScanProfile? {
        val id = getString(getColumnIndexOrThrow("supplier_id"))
        val profile = ScanProfile.fromJson(id, getString(getColumnIndexOrThrow("json"))) ?: return null
        return StoredScanProfile(id, profile, getLong(getColumnIndexOrThrow("rev")), getInt(getColumnIndexOrThrow("dirty")) == 1)
    }

    private fun changed() = _changes.update { it + 1 }

    companion object {
        private const val DB_NAME = "scan_profiles.db"
        private const val TEST_DB_NAME = "scan_profiles_test.db"
        @Volatile private var instance: ScanProfileStore? = null

        fun get(context: Context): ScanProfileStore = instance ?: synchronized(this) {
            instance ?: ScanProfileStore(context.applicationContext, if (DataSet.isTest(context)) TEST_DB_NAME else DB_NAME)
                .also { instance = it }
        }
    }
}
