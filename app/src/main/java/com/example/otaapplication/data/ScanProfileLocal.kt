package com.example.otaapplication.data

/** A supplier's scan profile as kept on this phone: [rev] is the cloud row's revision it builds on (0 = not in the cloud yet). */
data class StoredScanProfile(val supplierId: String, val profile: ScanProfile, val rev: Long, val dirty: Boolean)

/** A scan profile row as the cloud has it. */
data class RemoteScanProfile(val supplierId: String, val json: String, val rev: Long, val updatedAt: String)

/** This phone's copy of the shared scan profiles, as [com.example.otaapplication.cloud.ScanProfileSync] needs it. */
interface ScanProfileLocal {
    fun get(supplierId: String): StoredScanProfile?
    fun dirty(): List<StoredScanProfile>

    /** Takes in rows from the cloud, merged with unsent local learning; returns profiles that changed. */
    fun applyRemote(rows: List<RemoteScanProfile>): Int

    /** [sentJson] was stored in the cloud as revision [rev]; it stays dirty if it was learned on meanwhile. */
    fun markPushed(supplierId: String, sentJson: String, rev: Long)

    /** The cloud row is gone (its supplier was deleted). */
    fun remove(supplierId: String)

    companion object {
        /**
         * What a phone keeps after reading [remote] over [local]: the cloud's copy, merged with
         * local learning not sent yet. Null when the cloud's copy is from a newer app (kept as is).
         */
        fun merged(local: StoredScanProfile?, remote: RemoteScanProfile): StoredScanProfile? {
            val theirs = ScanProfile.fromJson(remote.supplierId, remote.json) ?: return null
            if (local == null || !local.dirty) return StoredScanProfile(remote.supplierId, theirs, remote.rev, dirty = false)
            val both = local.profile.merge(theirs)
            return StoredScanProfile(remote.supplierId, both, remote.rev, dirty = both != theirs)
        }
    }
}
