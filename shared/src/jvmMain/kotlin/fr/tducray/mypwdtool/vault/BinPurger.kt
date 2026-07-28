package fr.tducray.mypwdtool.vault

import fr.tducray.mypwdtool.security.SecurityEventLogger
import fr.tducray.mypwdtool.security.SecurityEventType
import fr.tducray.mypwdtool.sync.SyncManager
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Permanently removes entries that have sat in the Bin (see `Entry.deletedAt`,
 * `EntryTypeFilter.BIN`) longer than the retention period. Called once per unlock session (see
 * `VaultScreen`'s `LaunchedEffect(Unit)`), which for a desktop app is the natural equivalent of
 * Swift's "on every app foreground" hook — both fire once near app start.
 *
 * Matches `BinPurger.swift` exactly.
 */
object BinPurger {
    const val RETENTION_DAYS = 30L

    /** Removal goes through the same `deleteEntry` + `enqueueDelete` path the user's own
     * "Delete Permanently" button uses, so it converges to every other device via the ordinary
     * sync protocol, not a new mechanism. */
    fun purgeExpiredEntries(db: VaultDatabase, syncManager: SyncManager, securityLogger: SecurityEventLogger) {
        val cutoff = Instant.now().minus(RETENTION_DAYS, ChronoUnit.DAYS)
        for (entry in db.fetchAllEntries()) {
            val deletedAt = entry.deletedAt ?: continue
            if (deletedAt.isAfter(cutoff)) continue
            db.deleteEntry(entry.id)
            syncManager.enqueueDelete(entry.id)
            securityLogger.log(SecurityEventType.ENTRY_DELETED, detail = entry.name)
        }
    }
}
