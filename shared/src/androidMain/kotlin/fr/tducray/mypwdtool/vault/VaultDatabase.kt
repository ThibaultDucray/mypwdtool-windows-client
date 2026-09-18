package fr.tducray.mypwdtool.vault

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import fr.tducray.mypwdtool.health.AuditRecord
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.time.Instant
import java.util.UUID

/**
 * Android counterpart of the desktop `VaultDatabase` (jvmMain, JDBC/sqlite-jdbc) — same schema,
 * same table/column names, same query semantics, so entries stay byte-for-byte compatible with
 * every other platform's vault via sync. Android has no `java.sql`/JDBC at all, so this is a
 * genuinely separate implementation on `android.database.sqlite.SQLiteDatabase`/`Cursor` rather
 * than shared code — both implement [VaultStorage], which is what `SyncManager`/`FaviconService`/
 * `SecurityEventLogger`/`BinPurger` (all in the shared jvmAndAndroidMain source set) actually
 * depend on, so none of that logic needed to change for this to exist.
 */
class VaultDatabase private constructor(context: Context, path: String) : VaultStorage, AutoCloseable {

    // Same reentrant-lock rationale as the desktop version's own `lock` — SQLiteDatabase permits
    // concurrent reads but serializes writes internally with its own lock, which is not the same
    // guarantee as "this read-modify-write sequence is atomic against another thread's own
    // read-modify-write on the same row." See desktop VaultDatabase's doc comment for the
    // 2026-07-29 corruption bug this pattern was introduced to prevent.
    private val lock = Any()

    private val helper = object : SQLiteOpenHelper(context, path, null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            for (stmt in createStatements) db.execSQL(stmt)
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
    }
    private val db: SQLiteDatabase by lazy { helper.writableDatabase }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** [path] should be an absolute file path (e.g. under `Context.filesDir`), matching the
         * desktop version's own `open(path: String)` — same call shape, different backing store. */
        fun open(context: Context, path: String): VaultDatabase {
            val instance = VaultDatabase(context, path)
            // onCreate only runs for a brand-new database file — an existing install (any vault.db
            // created before a table was added here, e.g. password_audit added 2026-09-04) would
            // never get it, crashing the first time something queried it ("no such table"),
            // reproduced live. CREATE TABLE IF NOT EXISTS is idempotent, so just run every
            // statement on every open — matches desktop VaultDatabase's own createTables(), which
            // already does this unconditionally rather than relying on a one-time hook.
            for (stmt in createStatements) instance.db.execSQL(stmt)
            return instance
        }

        internal fun formatInstant(instant: Instant): String = VaultInstantFormat.format(instant)
        internal fun parseInstant(s: String): Instant = VaultInstantFormat.parse(s)

        private val createStatements = listOf(
            """CREATE TABLE IF NOT EXISTS settings (
                key   TEXT PRIMARY KEY,
                value TEXT NOT NULL
            );""",
            """CREATE TABLE IF NOT EXISTS vault (
                vault_id       TEXT PRIMARY KEY,
                schema_version INTEGER NOT NULL DEFAULT 1,
                created_at     TEXT NOT NULL,
                updated_at     TEXT NOT NULL
            );""",
            """CREATE TABLE IF NOT EXISTS vault_kdf (
                vault_id       TEXT NOT NULL PRIMARY KEY,
                kdf_algorithm  TEXT NOT NULL DEFAULT 'PBKDF2_SHA256',
                kdf_salt       BLOB NOT NULL,
                kdf_iterations INTEGER NOT NULL DEFAULT 400000,
                FOREIGN KEY (vault_id) REFERENCES vault(vault_id)
            );""",
            """CREATE TABLE IF NOT EXISTS vault_keys (
                vault_id    TEXT NOT NULL PRIMARY KEY,
                wrapped_dek BLOB NOT NULL,
                updated_at  TEXT NOT NULL,
                FOREIGN KEY (vault_id) REFERENCES vault(vault_id)
            );""",
            """CREATE TABLE IF NOT EXISTS entries (
                id                              TEXT PRIMARY KEY,
                name                            TEXT NOT NULL,
                username                        TEXT,
                website                         TEXT,
                encrypted_password              TEXT,
                encrypted_note                  TEXT,
                encrypted_card_number           TEXT,
                encrypted_card_expiry           TEXT,
                encrypted_card_cvv              TEXT,
                entry_type                      TEXT NOT NULL DEFAULT 'login',
                created_at                      TEXT NOT NULL,
                updated_at                      TEXT NOT NULL,
                websites                        TEXT,
                encrypted_previous_password     TEXT,
                encrypted_totp_secret           TEXT,
                is_favorite                     INTEGER NOT NULL DEFAULT 0,
                passkey_rp_id                   TEXT,
                encrypted_passkey_credential_id TEXT,
                encrypted_passkey_user_handle   TEXT,
                encrypted_card_pin              TEXT,
                deleted_at                      TEXT
            );""",
            """CREATE TABLE IF NOT EXISTS password_history (
                id                 TEXT PRIMARY KEY,
                entry_id           TEXT NOT NULL,
                encrypted_password TEXT NOT NULL,
                changed_at         TEXT NOT NULL,
                FOREIGN KEY (entry_id) REFERENCES entries(id) ON DELETE CASCADE
            );""",
            """CREATE TABLE IF NOT EXISTS security_events (
                id               TEXT PRIMARY KEY,
                event_type       TEXT NOT NULL,
                occurred_at      TEXT NOT NULL,
                device_name      TEXT,
                detail           TEXT,
                encrypted_detail TEXT
            );""",
            """CREATE TABLE IF NOT EXISTS favicons (
                domain     TEXT PRIMARY KEY,
                data       BLOB NOT NULL,
                fetched_at TEXT NOT NULL
            );""",
            """CREATE TABLE IF NOT EXISTS password_audit (
                entry_id             TEXT PRIMARY KEY,
                is_weak              INTEGER NOT NULL DEFAULT 0,
                is_reused            INTEGER NOT NULL DEFAULT 0,
                is_outdated          INTEGER NOT NULL DEFAULT 0,
                strength_raw         INTEGER,
                days_since_rotation  INTEGER,
                reuse_count          INTEGER NOT NULL DEFAULT 0,
                reused_entry_ids     TEXT,
                reused_entry_names   TEXT,
                audited_at           TEXT NOT NULL,
                hibp_breach_count    INTEGER,
                hibp_checked_at      TEXT
            );""",
        )
    }

    override fun close() = helper.close()

    /** SQLiteDatabase.isOpen() is a plain flag check (unlike every query method below, it does
     * not call acquireReference/re-open the connection), so it's safe to call even after
     * close(). Lets callers that hold onto a `db` reference across an unpredictable lifecycle
     * (e.g. a lifecycle-event observer) check before querying instead of crashing with
     * "attempt to re-open an already-closed object". */
    val isOpen: Boolean get() = db.isOpen

    // MARK: - Settings

    override fun getSetting(key: String): String? = synchronized(lock) {
        db.rawQuery("SELECT value FROM settings WHERE key = ?;", arrayOf(key)).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }

    override fun setSetting(key: String, value: String): Unit = synchronized(lock) {
        val values = ContentValues().apply { put("key", key); put("value", value) }
        db.insertWithOnConflict("settings", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        Unit
    }

    // MARK: - Vault / KDF / keys

    override val vaultId: UUID?
        get() = synchronized(lock) {
            db.rawQuery("SELECT vault_id FROM vault LIMIT 1;", null).use { c ->
                if (c.moveToFirst()) UUID.fromString(c.getString(0)) else null
            }
        }

    val isV1Schema: Boolean get() = vaultId != null

    val hasWrappedDEK: Boolean
        get() = synchronized(lock) {
            db.rawQuery("SELECT COUNT(*) FROM vault_keys;", null).use { c ->
                c.moveToFirst() && c.getInt(0) > 0
            }
        }

    fun getKDFParams(): KDFParams? = synchronized(lock) {
        db.rawQuery("SELECT kdf_salt, kdf_iterations, kdf_algorithm FROM vault_kdf LIMIT 1;", null).use { c ->
            if (c.moveToFirst()) {
                KDFParams(salt = c.getBlob(0), iterations = c.getInt(1), algorithm = c.getString(2) ?: "PBKDF2_SHA256")
            } else null
        }
    }

    fun getWrappedDEK(): ByteArray? = synchronized(lock) {
        db.rawQuery("SELECT wrapped_dek FROM vault_keys LIMIT 1;", null).use { c ->
            if (c.moveToFirst()) c.getBlob(0) else null
        }
    }

    /** Creates the vault row and stores KDF params + wrapped DEK (first v1 setup). */
    fun saveV1Keys(vaultId: UUID, kdfSalt: ByteArray, kdfIterations: Int, wrappedDek: ByteArray) = synchronized(lock) {
        val now = formatInstant(Instant.now())
        db.beginTransaction()
        try {
            db.insertWithOnConflict("vault", null, ContentValues().apply {
                put("vault_id", vaultId.toString()); put("schema_version", 1); put("created_at", now); put("updated_at", now)
            }, SQLiteDatabase.CONFLICT_REPLACE)
            db.insertWithOnConflict("vault_kdf", null, ContentValues().apply {
                put("vault_id", vaultId.toString()); put("kdf_algorithm", "PBKDF2_SHA256"); put("kdf_salt", kdfSalt); put("kdf_iterations", kdfIterations)
            }, SQLiteDatabase.CONFLICT_REPLACE)
            db.insertWithOnConflict("vault_keys", null, ContentValues().apply {
                put("vault_id", vaultId.toString()); put("wrapped_dek", wrappedDek); put("updated_at", now)
            }, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Rewraps the DEK under a new KEK (master password change). */
    fun rewrapDEK(vaultId: UUID, newKdfSalt: ByteArray, newIterations: Int, newWrappedDek: ByteArray) = synchronized(lock) {
        val now = formatInstant(Instant.now())
        db.beginTransaction()
        try {
            db.insertWithOnConflict("vault_kdf", null, ContentValues().apply {
                put("vault_id", vaultId.toString()); put("kdf_algorithm", "PBKDF2_SHA256"); put("kdf_salt", newKdfSalt); put("kdf_iterations", newIterations)
            }, SQLiteDatabase.CONFLICT_REPLACE)
            db.insertWithOnConflict("vault_keys", null, ContentValues().apply {
                put("vault_id", vaultId.toString()); put("wrapped_dek", newWrappedDek); put("updated_at", now)
            }, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // MARK: - Entries CRUD

    override fun insertEntry(entry: Entry): Unit = synchronized(lock) {
        db.insertWithOnConflict("entries", null, entryToValues(entry), SQLiteDatabase.CONFLICT_ABORT)
        Unit
    }

    fun upsertEntry(entry: Entry): Unit = synchronized(lock) {
        db.insertWithOnConflict("entries", null, entryToValues(entry), SQLiteDatabase.CONFLICT_REPLACE)
        Unit
    }

    override fun updateEntry(entry: Entry): Unit = synchronized(lock) {
        val values = entryToValues(entry).apply { remove("id") }
        db.update("entries", values, "id = ?", arrayOf(entry.id.toString()))
        Unit
    }

    override fun deleteEntry(id: UUID): Unit = synchronized(lock) {
        db.delete("entries", "id = ?", arrayOf(id.toString()))
        Unit
    }

    override fun deleteAllEntries(): Unit = synchronized(lock) {
        db.delete("entries", null, null)
        Unit
    }

    override fun fetchEntry(id: UUID): Entry? = synchronized(lock) {
        db.rawQuery("SELECT * FROM entries WHERE id = ?;", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) rowToEntry(c) else null
        }
    }

    override fun fetchAllEntries(): List<Entry> = synchronized(lock) {
        val result = mutableListOf<Entry>()
        db.rawQuery("SELECT * FROM entries ORDER BY updated_at DESC;", null).use { c ->
            while (c.moveToNext()) result.add(rowToEntry(c))
        }
        result
    }

    /** [fetchAllEntries] minus anything in the Bin — matches the desktop/Swift equivalents. */
    fun fetchActiveEntries(): List<Entry> = fetchAllEntries().filter { it.deletedAt == null }

    // MARK: - Security events (activity log)

    override fun logSecurityEvent(
        id: UUID,
        eventType: String,
        occurredAt: Instant,
        deviceName: String?,
        detail: String?,
        encryptedDetail: String?,
    ): Unit = synchronized(lock) {
        val values = ContentValues().apply {
            put("id", id.toString())
            put("event_type", eventType)
            put("occurred_at", formatInstant(occurredAt))
            put("device_name", deviceName)
            put("detail", detail)
            put("encrypted_detail", encryptedDetail)
        }
        db.insert("security_events", null, values)
        Unit
    }

    override fun fetchSecurityEvents(limit: Int): List<SecurityEventRow> = synchronized(lock) {
        val result = mutableListOf<SecurityEventRow>()
        db.rawQuery("SELECT * FROM security_events ORDER BY occurred_at DESC LIMIT ?;", arrayOf(limit.toString())).use { c ->
            while (c.moveToNext()) {
                result.add(
                    SecurityEventRow(
                        id = UUID.fromString(c.getString(c.getColumnIndexOrThrow("id"))),
                        eventType = c.getString(c.getColumnIndexOrThrow("event_type")),
                        occurredAt = parseInstant(c.getString(c.getColumnIndexOrThrow("occurred_at"))),
                        deviceName = c.getString(c.getColumnIndexOrThrow("device_name")),
                        detail = c.getString(c.getColumnIndexOrThrow("detail")),
                        encryptedDetail = c.getString(c.getColumnIndexOrThrow("encrypted_detail")),
                    )
                )
            }
        }
        result
    }

    // MARK: - Password history

    // OR IGNORE: sync re-sends the full history on every upsert (see SyncManager.applyUpsert) so
    // the same id can legitimately arrive more than once — matches desktop/Swift.
    override fun insertPasswordHistory(history: PasswordHistoryEntry): Unit = synchronized(lock) {
        val values = ContentValues().apply {
            put("id", history.id.toString())
            put("entry_id", history.entryId.toString())
            put("encrypted_password", history.encryptedPassword)
            put("changed_at", formatInstant(history.changedAt))
        }
        db.insertWithOnConflict("password_history", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        Unit
    }

    override fun fetchPasswordHistory(entryId: UUID): List<PasswordHistoryEntry> = synchronized(lock) {
        val result = mutableListOf<PasswordHistoryEntry>()
        db.rawQuery(
            "SELECT * FROM password_history WHERE entry_id = ? ORDER BY changed_at DESC;",
            arrayOf(entryId.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                result.add(
                    PasswordHistoryEntry(
                        id = UUID.fromString(c.getString(c.getColumnIndexOrThrow("id"))),
                        entryId = UUID.fromString(c.getString(c.getColumnIndexOrThrow("entry_id"))),
                        encryptedPassword = c.getString(c.getColumnIndexOrThrow("encrypted_password")),
                        changedAt = parseInstant(c.getString(c.getColumnIndexOrThrow("changed_at"))),
                    )
                )
            }
        }
        result
    }

    // MARK: - Favicons

    override fun getFavicon(domain: String): ByteArray? = synchronized(lock) {
        db.rawQuery("SELECT data FROM favicons WHERE domain = ?;", arrayOf(domain)).use { c ->
            if (c.moveToFirst()) c.getBlob(0) else null
        }
    }

    override fun setFavicon(domain: String, data: ByteArray, fetchedAt: Instant): Unit = synchronized(lock) {
        val values = ContentValues().apply {
            put("domain", domain); put("data", data); put("fetched_at", formatInstant(fetchedAt))
        }
        db.insertWithOnConflict("favicons", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        Unit
    }

    // MARK: - Password health audit

    override fun fetchLatestPasswordChangeDates(): Map<UUID, Instant> = synchronized(lock) {
        val result = mutableMapOf<UUID, Instant>()
        db.rawQuery("SELECT entry_id, MAX(changed_at) FROM password_history GROUP BY entry_id;", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: continue
                val date = c.getString(1)?.let { runCatching { parseInstant(it) }.getOrNull() } ?: continue
                result[id] = date
            }
        }
        result
    }

    override fun upsertAuditRecords(records: List<AuditRecord>): Unit = synchronized(lock) {
        db.beginTransaction()
        try {
            for (r in records) {
                val values = ContentValues().apply {
                    put("entry_id", r.entryId.toString())
                    put("is_weak", if (r.isWeak) 1 else 0)
                    put("is_reused", if (r.isReused) 1 else 0)
                    put("is_outdated", if (r.isOutdated) 1 else 0)
                    if (r.strengthRaw != null) put("strength_raw", r.strengthRaw) else putNull("strength_raw")
                    if (r.daysSinceRotation != null) put("days_since_rotation", r.daysSinceRotation) else putNull("days_since_rotation")
                    put("reuse_count", r.reuseCount)
                    put("reused_entry_ids", if (r.reusedEntryIds.isEmpty()) null else json.encodeToString(ListSerializer(String.serializer()), r.reusedEntryIds.map { it.toString() }))
                    put("reused_entry_names", if (r.reusedEntryNames.isEmpty()) null else json.encodeToString(ListSerializer(String.serializer()), r.reusedEntryNames))
                    put("audited_at", formatInstant(r.auditedAt))
                }
                db.insertWithOnConflict("password_audit", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun fetchAllAuditRecords(): List<AuditRecord> = synchronized(lock) {
        val result = mutableListOf<AuditRecord>()
        db.rawQuery(
            """SELECT entry_id, is_weak, is_reused, is_outdated, strength_raw, days_since_rotation,
                      reuse_count, reused_entry_ids, reused_entry_names, audited_at,
                      hibp_breach_count, hibp_checked_at
               FROM password_audit;""",
            null,
        ).use { c -> while (c.moveToNext()) result.add(cursorToAuditRecord(c)) }
        result
    }

    override fun fetchAuditRecord(entryId: UUID): AuditRecord? = synchronized(lock) {
        db.rawQuery(
            """SELECT entry_id, is_weak, is_reused, is_outdated, strength_raw, days_since_rotation,
                      reuse_count, reused_entry_ids, reused_entry_names, audited_at,
                      hibp_breach_count, hibp_checked_at
               FROM password_audit WHERE entry_id = ?;""",
            arrayOf(entryId.toString()),
        ).use { c -> if (c.moveToFirst()) cursorToAuditRecord(c) else null }
    }

    override fun purgeOrphanedAuditRecords(): Unit = synchronized(lock) {
        db.execSQL("DELETE FROM password_audit WHERE entry_id NOT IN (SELECT id FROM entries);")
    }

    override fun saveHIBPResult(entryId: UUID, breachCount: Int): Unit = synchronized(lock) {
        val now = formatInstant(Instant.now())
        db.execSQL(
            """INSERT INTO password_audit
                (entry_id, is_weak, is_reused, is_outdated, reuse_count, audited_at, hibp_breach_count, hibp_checked_at)
               VALUES (?, 0, 0, 0, 0, ?, ?, ?)
               ON CONFLICT(entry_id) DO UPDATE SET hibp_breach_count = excluded.hibp_breach_count, hibp_checked_at = excluded.hibp_checked_at;""",
            arrayOf(entryId.toString(), now, breachCount, now),
        )
    }

    override fun deleteAuditRecord(entryId: UUID): Unit = synchronized(lock) {
        db.execSQL("DELETE FROM password_audit WHERE entry_id = ?;", arrayOf(entryId.toString()))
    }

    private fun cursorToAuditRecord(c: Cursor): AuditRecord {
        fun colIdx(name: String) = c.getColumnIndexOrThrow(name)
        fun intOrNull(name: String): Int? {
            val idx = colIdx(name)
            return if (c.isNull(idx)) null else c.getInt(idx)
        }
        val reusedIds = c.getString(colIdx("reused_entry_ids"))?.let { s ->
            runCatching { json.decodeFromString(ListSerializer(String.serializer()), s).map(UUID::fromString) }.getOrDefault(emptyList())
        } ?: emptyList()
        val reusedNames = c.getString(colIdx("reused_entry_names"))?.let { s ->
            runCatching { json.decodeFromString(ListSerializer(String.serializer()), s) }.getOrDefault(emptyList())
        } ?: emptyList()
        return AuditRecord(
            entryId = UUID.fromString(c.getString(colIdx("entry_id"))),
            isWeak = c.getInt(colIdx("is_weak")) != 0,
            isReused = c.getInt(colIdx("is_reused")) != 0,
            isOutdated = c.getInt(colIdx("is_outdated")) != 0,
            strengthRaw = intOrNull("strength_raw"),
            daysSinceRotation = intOrNull("days_since_rotation"),
            reuseCount = c.getInt(colIdx("reuse_count")),
            reusedEntryIds = reusedIds,
            reusedEntryNames = reusedNames,
            auditedAt = parseInstant(c.getString(colIdx("audited_at"))),
            hibpBreachCount = intOrNull("hibp_breach_count"),
            hibpCheckedAt = c.getString(colIdx("hibp_checked_at"))?.let(::parseInstant),
        )
    }

    // MARK: - Row <-> Entry mapping

    private fun entryToValues(entry: Entry): ContentValues = ContentValues().apply {
        put("id", entry.id.toString())
        put("name", entry.name)
        put("username", entry.username)
        put("website", entry.website)
        put("encrypted_password", entry.encryptedPassword)
        put("encrypted_note", entry.encryptedNote)
        put("encrypted_card_number", entry.encryptedCardNumber)
        put("encrypted_card_expiry", entry.encryptedCardExpiry)
        put("encrypted_card_cvv", entry.encryptedCardCVV)
        put("entry_type", entry.entryType.rawValue)
        put("created_at", formatInstant(entry.createdAt))
        put("updated_at", formatInstant(entry.updatedAt))
        put("websites", encodeWebsites(entry.websites))
        put("encrypted_previous_password", entry.encryptedPreviousPassword)
        put("encrypted_totp_secret", entry.encryptedTOTPSecret)
        put("is_favorite", if (entry.isFavorite) 1 else 0)
        put("passkey_rp_id", entry.passkeyRelyingPartyId)
        put("encrypted_passkey_credential_id", entry.encryptedPasskeyCredentialId)
        put("encrypted_passkey_user_handle", entry.encryptedPasskeyUserHandle)
        put("encrypted_card_pin", entry.encryptedCardPin)
        put("deleted_at", entry.deletedAt?.let(::formatInstant))
    }

    private fun rowToEntry(c: Cursor): Entry {
        fun str(col: String): String? = c.getString(c.getColumnIndexOrThrow(col))
        val websites = str("websites")?.let { decodeWebsites(it) }
            ?: str("website")?.let { listOf(it) }
            ?: emptyList()
        return Entry(
            id = UUID.fromString(str("id")!!),
            name = str("name")!!,
            username = str("username"),
            websites = websites,
            encryptedPassword = str("encrypted_password"),
            encryptedPreviousPassword = str("encrypted_previous_password"),
            encryptedNote = str("encrypted_note"),
            encryptedCardNumber = str("encrypted_card_number"),
            encryptedCardExpiry = str("encrypted_card_expiry"),
            encryptedCardCVV = str("encrypted_card_cvv"),
            encryptedCardPin = str("encrypted_card_pin"),
            encryptedTOTPSecret = str("encrypted_totp_secret"),
            passkeyRelyingPartyId = str("passkey_rp_id"),
            encryptedPasskeyCredentialId = str("encrypted_passkey_credential_id"),
            encryptedPasskeyUserHandle = str("encrypted_passkey_user_handle"),
            entryType = EntryType.fromRawValue(str("entry_type")!!),
            isFavorite = c.getInt(c.getColumnIndexOrThrow("is_favorite")) != 0,
            createdAt = parseInstant(str("created_at")!!),
            updatedAt = parseInstant(str("updated_at")!!),
            deletedAt = str("deleted_at")?.let(::parseInstant),
        )
    }

    /** Matches desktop `VaultDatabase.encodeWebsites` — a plain JSON array, empty entries dropped. */
    private fun encodeWebsites(websites: List<String>): String? {
        val nonEmpty = websites.map { it.trim() }.filter { it.isNotEmpty() }
        if (nonEmpty.isEmpty()) return null
        return json.encodeToString(ListSerializer(String.serializer()), nonEmpty)
    }

    private fun decodeWebsites(jsonString: String): List<String> =
        try {
            json.decodeFromString(ListSerializer(String.serializer()), jsonString)
        } catch (e: Exception) {
            emptyList()
        }
}
