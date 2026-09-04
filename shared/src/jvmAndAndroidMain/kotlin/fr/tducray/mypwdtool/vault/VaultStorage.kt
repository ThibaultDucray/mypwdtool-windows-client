package fr.tducray.mypwdtool.vault

import fr.tducray.mypwdtool.health.AuditRecord
import java.time.Instant
import java.util.UUID

/** The subset of [VaultDatabase]'s API that platform-agnostic logic (`SyncManager`,
 * `FaviconService`) needs — extracted so those two files can be shared verbatim between the
 * desktop (JDBC/sqlite-jdbc) and Android (`android.database.sqlite`) targets, each of which needs
 * a genuinely different storage implementation (Android has no `java.sql`/JDBC at all), while
 * everything that talks *to* storage rather than *implementing* it stays platform-agnostic. Lives
 * in jvmMain by Gradle source-set naming convention only — shared into androidMain via the
 * jvmMain->androidMain dependency edge in build.gradle.kts, not desktop-specific despite the
 * folder name. Desktop code outside this interface's callers (desktopApp's UI, mainly) keeps
 * using the concrete `VaultDatabase` type directly and unchanged — this interface only exists at
 * the SyncManager/FaviconService boundary, not as a universal replacement. */
/** Shared ISO-8601 instant formatting for the vault's TEXT-stored timestamps. `VaultDatabase`
 * delegates its own `formatInstant`/`parseInstant` companion members to this, and `SyncManager`
 * (which needs the same format for sync payload date fields but has no reason to touch storage
 * for that) calls it directly, so it isn't tied to any one [VaultStorage] implementation. */
object VaultInstantFormat {
    fun format(instant: Instant): String = instant.toString()
    fun parse(s: String): Instant = Instant.parse(s)
}

interface VaultStorage {
    val vaultId: UUID?
    fun getSetting(key: String): String?
    fun setSetting(key: String, value: String)
    fun insertEntry(entry: Entry)
    fun updateEntry(entry: Entry)
    fun deleteEntry(id: UUID)
    fun deleteAllEntries()
    fun fetchEntry(id: UUID): Entry?
    fun fetchAllEntries(): List<Entry>
    fun insertPasswordHistory(history: PasswordHistoryEntry)
    fun fetchPasswordHistory(entryId: UUID): List<PasswordHistoryEntry>
    fun getFavicon(domain: String): ByteArray?
    fun setFavicon(domain: String, data: ByteArray, fetchedAt: Instant = Instant.now())
    fun logSecurityEvent(
        id: UUID = UUID.randomUUID(),
        eventType: String,
        occurredAt: Instant = Instant.now(),
        deviceName: String? = null,
        detail: String? = null,
        encryptedDetail: String? = null,
    )
    fun fetchSecurityEvents(limit: Int = 200): List<SecurityEventRow>

    // Password health audit — port of DatabaseManager.swift's password_audit table access.
    /** Most recent `changedAt` per entry from password history — used to determine rotation age
     * (falls back to the entry's own createdAt when it has no history yet). */
    fun fetchLatestPasswordChangeDates(): Map<UUID, Instant>
    fun upsertAuditRecords(records: List<AuditRecord>)
    fun fetchAllAuditRecords(): List<AuditRecord>
    fun fetchAuditRecord(entryId: UUID): AuditRecord?
    /** Deletes audit rows whose entry no longer exists — cross-vault contamination guard, same
     * as Swift's purgeOrphanedAuditRecords, called once per load. */
    fun purgeOrphanedAuditRecords()
    /** Persists an HIBP check result, creating a stub audit row first if none exists yet (so the
     * result is stored even before a full audit runs). */
    fun saveHIBPResult(entryId: UUID, breachCount: Int)
    fun deleteAuditRecord(entryId: UUID)
}

data class KDFParams(val salt: ByteArray, val iterations: Int, val algorithm: String)

data class SecurityEventRow(
    val id: UUID,
    val eventType: String,
    val occurredAt: Instant,
    val deviceName: String?,
    val detail: String?,
    val encryptedDetail: String?,
)
