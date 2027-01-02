package com.example.otaapplication.data

import com.example.otaapplication.cloud.EditRecords
import android.content.ContentValues
import android.content.Context
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteOpenHelper
import com.example.otaapplication.security.EncryptedDb

/**
 * Local-first store for the catalog, bills, payment advices and the order search index.
 *
 * Every synced table follows the same contract so it can later be mirrored to the cloud:
 * UUID text primary key, `created_at`/`updated_at` (epoch millis) and a dirty marker
 * (`sync_pending` = 1 until pushed to the server). Deletes are hard ([LocalDeletions]): the row
 * goes at once and a note waits in `pending_deletions` until the cloud has it. `is_deleted` is
 * legacy and always 0.
 * Orders themselves remain stored as the existing JSON/PDF files; `orders` is an index of them.
 */
class OtaDatabase(context: Context, name: String? = DB_NAME) :
    SQLiteOpenHelper(context.applicationContext, name, EncryptedDb.keyFor(context, name), null, VERSION, 0, null, null, false) {

    init {
        // Party matching keeps catalog parties apart; it reads this data set's live names.
        PartyMatch.useCatalog { type ->
            readableDatabase.rawQuery("SELECT name FROM ${type.table} WHERE is_deleted = 0", null)
                .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        for (party in PartyType.entries) {
            db.execSQL(
                """
                CREATE TABLE ${party.table} (
                    id TEXT PRIMARY KEY NOT NULL,
                    name TEXT NOT NULL,
                    name_key TEXT NOT NULL,
                    address TEXT NOT NULL DEFAULT '',
                    city TEXT NOT NULL DEFAULT '',
                    phone TEXT NOT NULL DEFAULT '',
                    gstin TEXT NOT NULL DEFAULT '',
                    $BANK_COLUMNS,
                    search_key TEXT NOT NULL DEFAULT '',
                    $SYNC_COLUMNS
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX idx_${party.table}_name ON ${party.table}(is_deleted, name_key)")
        }
        createOrderTables(db)
        createPaymentTables(db)
        addBillLinesClaimsImages(db)
        addBillParties(db)
        addBillTransport(db)
        hardDeletes(db)
        addBillGst(db)
        addBillDiscounts(db)
        addBillRemark(db)
        addBillNumberKey(db)
        addEditRevisions(db)
        addChequeDetails(db)
        addAdviceOthers(db)
    }

    private fun addChequeDetails(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE payment_advices ADD COLUMN cheque_details TEXT")
    }

    /** v15: the "Others" adjustment on advice lines and its remark (e.g. "Older bill settlement"). */
    private fun addAdviceOthers(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE advice_lines ADD COLUMN other REAL")
        db.execSQL("ALTER TABLE advice_lines ADD COLUMN other_note TEXT NOT NULL DEFAULT ''")
    }

    /** Orders index, bills and their links (as of v4; later versions add columns). */
    private fun createOrderTables(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS orders (
                id TEXT PRIMARY KEY NOT NULL,
                uuid TEXT,
                offer_no TEXT NOT NULL,
                order_date TEXT NOT NULL,
                day_key INTEGER NOT NULL,
                seq INTEGER NOT NULL,
                buyer TEXT NOT NULL DEFAULT '',
                supplier TEXT NOT NULL DEFAULT '',
                particulars TEXT NOT NULL DEFAULT '',
                json_path TEXT NOT NULL DEFAULT '',
                pdf_file_name TEXT,
                search_text TEXT NOT NULL,
                fingerprint TEXT NOT NULL,
                $SYNC_COLUMNS
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_orders_day ON orders(is_deleted, day_key, seq)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS bills (
                id TEXT PRIMARY KEY NOT NULL,
                bill_no TEXT NOT NULL,
                bill_key TEXT NOT NULL UNIQUE,
                bill_date TEXT,
                amount REAL,
                lr_no TEXT NOT NULL DEFAULT '',
                cd_percent REAL,
                cd_amount REAL,
                $SYNC_COLUMNS
            )
            """.trimIndent()
        )
        // Many-to-many: an order can have several bills and a bill can cover several orders.
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS order_bills (
                id TEXT PRIMARY KEY NOT NULL,
                order_id TEXT NOT NULL REFERENCES orders(id),
                bill_id TEXT NOT NULL REFERENCES bills(id),
                $SYNC_COLUMNS,
                UNIQUE(order_id, bill_id)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_order_bills_bill ON order_bills(bill_id)")
    }

    /**
     * v8: hard deletes. Soft-deleted rows that never reached the cloud as deleted are queued in
     * pending_deletions (rows that never reached the cloud at all are not), then every soft-deleted
     * row and everything hanging off it is removed.
     */
    private fun hardDeletes(db: SQLiteDatabase) {
        db.execSQL(LocalDeletions.CREATE)
        val queued = listOf(
            "orders" to " AND length(id) = 36 AND offer_no <> ''",
            "bills" to "",
            "payment_advices" to " AND advice_no <> ''",
            "order_bills" to " AND order_id NOT IN (SELECT id FROM orders WHERE is_deleted = 1) AND bill_id NOT IN (SELECT id FROM bills WHERE is_deleted = 1)",
            "advice_lines" to " AND advice_id NOT IN (SELECT id FROM payment_advices WHERE is_deleted = 1) AND bill_id NOT IN (SELECT id FROM bills WHERE is_deleted = 1)"
        ) + PartyType.entries.map { it.table to "" }
        for ((table, extra) in queued) {
            db.execSQL(
                "INSERT OR REPLACE INTO ${LocalDeletions.TABLE} (id, tbl, deleted_at) " +
                    "SELECT id, '$table', updated_at FROM $table WHERE is_deleted = 1 AND sync_pending = 1$extra"
            )
        }
        db.execSQL("DELETE FROM advice_lines WHERE is_deleted = 1 OR advice_id IN (SELECT id FROM payment_advices WHERE is_deleted = 1) OR bill_id IN (SELECT id FROM bills WHERE is_deleted = 1)")
        db.execSQL("DELETE FROM order_bills WHERE is_deleted = 1 OR order_id IN (SELECT id FROM orders WHERE is_deleted = 1) OR bill_id IN (SELECT id FROM bills WHERE is_deleted = 1)")
        for (table in listOf("payment_advices", "bills", "orders") + PartyType.entries.map { it.table }) {
            db.execSQL("DELETE FROM $table WHERE is_deleted = 1")
        }
    }

    /**
     * v12: two suppliers may use the same bill number ([BillIdentity]). The number is matched by
     * number_key; the old UNIQUE bill_key (a table rebuild to drop it would fight the foreign keys)
     * now just holds the bill's id.
     */
    private fun addBillNumberKey(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE bills ADD COLUMN number_key TEXT NOT NULL DEFAULT ''")
        db.execSQL("UPDATE bills SET number_key = bill_key, bill_key = id")
        db.execSQL("CREATE INDEX idx_bills_number ON bills(number_key)")
    }

    /**
     * v13: edit conflicts ([com.example.otaapplication.cloud.EditGuard]). cloud_rev is the cloud revision
     * a row was last seen at: 0 for rows made here, -1 for rows from before (unknown until pulled
     * again, so they sync by edit time meanwhile). Queued deletes remember theirs and their record.
     * sync_conflicts holds records set aside until the user picks a version (local only).
     */
    private fun addEditRevisions(db: SQLiteDatabase) {
        for (table in EditRecords.TABLES) {
            db.execSQL("ALTER TABLE $table ADD COLUMN cloud_rev INTEGER NOT NULL DEFAULT 0")
            db.execSQL("UPDATE $table SET cloud_rev = -1")
        }
        db.execSQL("ALTER TABLE ${LocalDeletions.TABLE} ADD COLUMN base_rev INTEGER NOT NULL DEFAULT -1")
        db.execSQL("ALTER TABLE ${LocalDeletions.TABLE} ADD COLUMN root_tbl TEXT")
        db.execSQL("ALTER TABLE ${LocalDeletions.TABLE} ADD COLUMN root_id TEXT")
        db.execSQL(LocalRecords.CREATE_CONFLICTS)
    }

    /** v11: a remark on the whole bill that stays on this phone (never synced or printed). */
    private fun addBillRemark(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE bills ADD COLUMN local_remark TEXT")
    }

    /** v10: discount lines taken off a bill's items total before GST (compact JSON, null = none). */
    private fun addBillDiscounts(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE bills ADD COLUMN discounts TEXT")
    }

    /** v9: GST % included in a bill's amount (null = entered before GST was recorded). */
    private fun addBillGst(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE bills ADD COLUMN gst_percent REAL")
    }

    /** v7: transport company on a bill (the supplier may send goods by another transport). */
    private fun addBillTransport(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE bills ADD COLUMN transport TEXT NOT NULL DEFAULT ''")
    }

    /** v6: buyer and supplier stored on a bill, for bills added without orders. */
    private fun addBillParties(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE bills ADD COLUMN buyer TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE bills ADD COLUMN supplier TEXT NOT NULL DEFAULT ''")
    }

    /**
     * v5: bill item lines (bills.items, the compact JSON used for order items), the claim /
     * defect deduction on advice lines, and advice images. An advice lists its image ids in
     * page order; the files live in [AdviceImageFiles] and never leave this phone.
     */
    private fun addBillLinesClaimsImages(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE bills ADD COLUMN items TEXT")
        db.execSQL("ALTER TABLE advice_lines ADD COLUMN claim REAL")
        db.execSQL("ALTER TABLE advice_lines ADD COLUMN claim_note TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE payment_advices ADD COLUMN images TEXT NOT NULL DEFAULT ''")
    }

    /**
     * v4: bill details (LR number, cash discount) and payment advices. An advice is one buyer
     * paying one supplier; its lines say how much of each bill it settles (many-to-many).
     */
    private fun createPaymentTables(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE payment_advices (
                id TEXT PRIMARY KEY NOT NULL,
                advice_no TEXT NOT NULL,
                pay_date TEXT,
                buyer TEXT NOT NULL DEFAULT '',
                supplier TEXT NOT NULL DEFAULT '',
                mode TEXT NOT NULL DEFAULT 'CASH',
                reference TEXT NOT NULL DEFAULT '',
                balance_amount REAL,
                balance_side TEXT,
                remarks TEXT NOT NULL DEFAULT '',
                search_text TEXT NOT NULL DEFAULT '',
                $SYNC_COLUMNS
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_advices_date ON payment_advices(is_deleted, pay_date)")
        db.execSQL(
            """
            CREATE TABLE advice_lines (
                id TEXT PRIMARY KEY NOT NULL,
                advice_id TEXT NOT NULL,
                bill_id TEXT NOT NULL,
                paid REAL NOT NULL DEFAULT 0,
                cd_percent REAL,
                cd_amount REAL,
                goods_return REAL,
                rate_diff REAL,
                $SYNC_COLUMNS,
                UNIQUE(advice_id, bill_id)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_advice_lines_bill ON advice_lines(bill_id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            // v2: bank details on buyers and suppliers.
            for (party in PartyType.entries) {
                for (column in BANK_COLUMN_NAMES) {
                    db.execSQL("ALTER TABLE ${party.table} ADD COLUMN $column TEXT NOT NULL DEFAULT ''")
                }
            }
        }
        if (oldVersion < 3) rekeyBills(db)
        if (oldVersion < 4) {
            val hasBills = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'bills'", null).use { it.moveToFirst() }
            if (hasBills) {
                db.execSQL("ALTER TABLE bills ADD COLUMN lr_no TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE bills ADD COLUMN cd_percent REAL")
                db.execSQL("ALTER TABLE bills ADD COLUMN cd_amount REAL")
            } else {
                // A catalog-only database from v1 never had the order tables.
                createOrderTables(db)
            }
            createPaymentTables(db)
        }
        if (oldVersion < 5) addBillLinesClaimsImages(db)
        if (oldVersion < 6) addBillParties(db)
        if (oldVersion < 7) addBillTransport(db)
        if (oldVersion < 8) hardDeletes(db)
        if (oldVersion < 9) addBillGst(db)
        if (oldVersion < 10) addBillDiscounts(db)
        if (oldVersion < 11) addBillRemark(db)
        if (oldVersion < 12) addBillNumberKey(db)
        if (oldVersion < 13) addEditRevisions(db)
        if (oldVersion < 14) addChequeDetails(db)
        if (oldVersion < 15) addAdviceOthers(db)
    }

    /**
     * v3: bills and bill links get ids derived from their content ([SyncIds]) so the same bill
     * entered on two phones syncs as one row. Everything re-keyed is marked for upload.
     */
    private fun rekeyBills(db: SQLiteDatabase) {
        val hasBillTables = db.rawQuery(
            "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name IN ('bills', 'order_bills')", null
        ).use { it.moveToFirst() && it.getInt(0) == 2 }
        if (!hasBillTables) return
        val links = db.rawQuery("SELECT order_id, bill_id, created_at, updated_at, is_deleted FROM order_bills", null).use { c ->
            buildList { while (c.moveToNext()) add(ContentValues().apply {
                put("order_id", c.getString(0)); put("bill_id", c.getString(1)); put("created_at", c.getLong(2))
                put("updated_at", c.getLong(3)); put("is_deleted", c.getInt(4)); put("sync_pending", 1)
            }) }
        }
        db.delete("order_bills", null, null)
        val newIds = HashMap<String, String>()
        db.rawQuery("SELECT id, bill_key FROM bills", null).use { c ->
            while (c.moveToNext()) newIds[c.getString(0)] = SyncIds.legacyBill(c.getString(1))
        }
        for ((oldId, newId) in newIds) {
            db.execSQL("UPDATE bills SET id = ?, sync_pending = 1 WHERE id = ?", arrayOf(newId, oldId))
        }
        for (link in links) {
            val billId = newIds[link.getAsString("bill_id")] ?: continue
            link.put("bill_id", billId)
            link.put("id", SyncIds.link(link.getAsString("order_id"), billId))
            db.insertWithOnConflict("order_bills", null, link, SQLiteDatabase.CONFLICT_IGNORE)
        }
    }

    /** Orders, bills, advices and catalog entries on this phone. */
    fun liveSyncedRows(): Int {
        val db = readableDatabase
        return (listOf("orders", "bills", "payment_advices") + PartyType.entries.map { it.table }).sumOf { table ->
            db.rawQuery("SELECT COUNT(*) FROM $table WHERE is_deleted = 0", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
        }
    }

    /**
     * Empties every synced table (catalog, order index, bills, advices) in one transaction, for a
     * switch between the test account and real data. Tables that never sync are left alone.
     */
    fun clearSyncedData() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (table in listOf("advice_lines", "payment_advices", "order_bills", "bills", "orders", LocalDeletions.TABLE, LocalRecords.CONFLICTS)) db.delete(table, null, null)
            for (party in PartyType.entries) db.delete(party.table, null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
            PartyMatch.catalogChanged()
        }
    }

    companion object {
        const val DB_NAME = "ota_local.db"
        const val VERSION = 15
        val BANK_COLUMN_NAMES = listOf(
            "bank_account_name", "bank_name", "bank_account_no", "bank_ifsc", "bank_branch", "bank_upi"
        )
        private val BANK_COLUMNS = BANK_COLUMN_NAMES.joinToString(",\n") { "$it TEXT NOT NULL DEFAULT ''" }
        private const val SYNC_COLUMNS = """
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                is_deleted INTEGER NOT NULL DEFAULT 0,
                sync_pending INTEGER NOT NULL DEFAULT 1"""

        @Volatile private var instance: OtaDatabase? = null

        fun get(context: Context): OtaDatabase =
            instance ?: synchronized(this) { instance ?: OtaDatabase(context, DataSet.databaseName(context)).also { instance = it } }
    }
}
