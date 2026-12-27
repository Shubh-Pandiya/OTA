package com.ota.desktop.data

import com.example.otaapplication.data.RemoteScanProfile
import com.example.otaapplication.data.ScanProfile
import com.example.otaapplication.data.ScanProfileLocal
import com.example.otaapplication.data.StoredScanProfile
import com.ota.desktop.db.Db
import com.ota.desktop.db.one
import com.ota.desktop.db.update

/**
 * This laptop's copy of the phones' bill-scan learning (cloud table scan_profiles). Pull only: the
 * laptop never learns, so nothing here is ever dirty or sent.
 */
class ScanProfileCopy(private val db: Db) : ScanProfileLocal {
    override fun get(supplierId: String): StoredScanProfile? = db.read { c ->
        c.one("select profile, rev from scan_profiles where supplier_id = ?", supplierId) { rs ->
            ScanProfile.fromJson(supplierId, rs.getString(1))?.let { StoredScanProfile(supplierId, it, rs.getLong(2), dirty = false) }
        }
    }

    override fun dirty(): List<StoredScanProfile> = emptyList()

    override fun applyRemote(rows: List<RemoteScanProfile>): Int = if (rows.isEmpty()) 0 else db.tx { c ->
        rows.sumOf { r ->
            c.update(
                "insert into scan_profiles (supplier_id, profile, rev, updated_at) values (?, ?, ?, ?) " +
                    "on conflict (supplier_id) do update set profile = excluded.profile, rev = excluded.rev, updated_at = excluded.updated_at " +
                    "where scan_profiles.rev <> excluded.rev or scan_profiles.profile <> excluded.profile",
                r.supplierId, r.json, r.rev, r.updatedAt
            )
        }
    }

    override fun markPushed(supplierId: String, sentJson: String, rev: Long) = Unit

    override fun remove(supplierId: String) {
        db.read { c -> c.update("delete from scan_profiles where supplier_id = ?", supplierId) }
    }

    fun count(): Int = db.read { c -> c.one("select count(*) from scan_profiles") { it.getInt(1) } ?: 0 }
}
