package fr.tducray.mypwdtool.vault

import fr.tducray.mypwdtool.health.AuditRecord
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.time.Instant
import java.util.UUID

/**
 * Port of `Database/DatabaseManager.swift`, trimmed to what's in v1 scope (see
 * `project_windows_client_scope.md` in memory) — `password_audit` was added 2026-09-04 for the
 * password health feature, but still no `duplicate_pairs` table (duplicate detection lives
 * androidApp-side only for now, see DuplicateDetector.kt), no `pending_sync_entries` (that table
 * exists specifically because the Safari extension can't link `SyncManager.swift` directly —
 * doesn't apply here, since this client's sync engine runs in the same process and can enqueue
 * directly). Column names/schema otherwise match exactly — this is the same vault format shared
 * entries sync into, from Apple devices as much as this one.
 */
class VaultDatabase private constructor(private val connection: Connection) : AutoCloseable, VaultStorage {

    // A single sqlite-jdbc Connection has no built-in guarantee of being safe for concurrent use
    // from multiple threads at once — and this one genuinely is used concurrently: the Compose UI
    // thread, SyncManager's coroutine dispatcher, and (since the Chrome-extension IPC work)
    // NativeHostSocketServer's per-client background threads all call into this class. Without
    // this lock, two overlapping read-modify-write sequences (e.g. a UI-driven save() racing an
    // extension-driven password update on the same entry) can interleave: one thread's write can
    // silently be built from a stale snapshot fetched before the other thread's write landed,
    // clobbering it. Observed live (2026-07-29): an entry updated via the Chrome extension
    // permanently stopped syncing afterward, including later normal-UI edits to the same entry —
    // consistent with exactly this kind of corruption, not a sync-protocol bug. `synchronized` is
    // reentrant on the JVM, so nested calls on the same thread (e.g. saveV1Keys/rewrapDEK calling
    // withTransaction, or insertEntry/upsertEntry calling upsertEntryInternal) don't deadlock.
    private val lock = Any()

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        init {
            Class.forName("org.sqlite.JDBC")
        }

        fun open(path: String): VaultDatabase {
            val conn = DriverManager.getConnection("jdbc:sqlite:$path")
            conn.createStatement().use { stmt ->
                stmt.execute("PRAGMA journal_mode=DELETE;")
                stmt.execute("PRAGMA synchronous=FULL;")
                stmt.execute("PRAGMA foreign_keys=ON;")
            }
            val db = VaultDatabase(conn)
            db.createTables()
            return db
        }

        internal fun formatInstant(instant: Instant): String = VaultInstantFormat.format(instant)
        internal fun parseInstant(s: String): Instant = VaultInstantFormat.parse(s)
    }

    override fun close() = connection.close()

    private fun createTables() {
        val statements = listOf(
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
        connection.createStatement().use { stmt ->
            statements.forEach { stmt.execute(it) }
        }
    }

    // MARK: - Settings

    override fun getSetting(key: String): String? = synchronized(lock) {
        connection.prepareStatement("SELECT value FROM settings WHERE key = ?;").use { ps ->
            ps.setString(1, key)
            ps.executeQuery().use { rs -> if (rs.next()) return@synchronized rs.getString(1) }
        }
        null
    }

    override fun setSetting(key: String, value: String): Unit = synchronized(lock) {
        connection.prepareStatement("INSERT OR REPLACE INTO settings (key, value) VALUES (?, ?);").use { ps ->
            ps.setString(1, key)
            ps.setString(2, value)
            ps.executeUpdate()
        }
        Unit
    }

    // MARK: - Vault / KDF / keys

    override val vaultId: UUID?
        get() = synchronized(lock) {
            connection.createStatement().use { stmt ->
                stmt.executeQuery("SELECT vault_id FROM vault LIMIT 1;").use { rs ->
                    if (rs.next()) return@synchronized UUID.fromString(rs.getString(1))
                }
            }
            null
        }

    val isV1Schema: Boolean get() = vaultId != null

    val hasWrappedDEK: Boolean
        get() = synchronized(lock) {
            connection.createStatement().use { stmt ->
                stmt.executeQuery("SELECT COUNT(*) FROM vault_keys;").use { rs ->
                    if (rs.next()) return@synchronized rs.getInt(1) > 0
                }
            }
            false
        }

    fun getKDFParams(): KDFParams? = synchronized(lock) {
        connection.createStatement().use { stmt ->
            stmt.executeQuery("SELECT kdf_salt, kdf_iterations, kdf_algorithm FROM vault_kdf LIMIT 1;").use { rs ->
                if (rs.next()) {
                    return@synchronized KDFParams(
                        salt = rs.getBytes(1),
                        iterations = rs.getInt(2),
                        algorithm = rs.getString(3) ?: "PBKDF2_SHA256",
                    )
                }
            }
        }
        null
    }

    fun getWrappedDEK(): ByteArray? = synchronized(lock) {
        connection.createStatement().use { stmt ->
            stmt.executeQuery("SELECT wrapped_dek FROM vault_keys LIMIT 1;").use { rs ->
                if (rs.next()) return@synchronized rs.getBytes(1)
            }
        }
        null
    }

    /** Creates the vault row and stores KDF params + wrapped DEK (first v1 setup). */
    fun saveV1Keys(vaultId: UUID, kdfSalt: ByteArray, kdfIterations: Int, wrappedDek: ByteArray) = synchronized(lock) {
        val now = formatInstant(Instant.now())
        withTransaction {
            connection.prepareStatement(
                "INSERT OR REPLACE INTO vault (vault_id, schema_version, created_at, updated_at) VALUES (?,1,?,?);"
            ).use { ps ->
                ps.setString(1, vaultId.toString())
                ps.setString(2, now)
                ps.setString(3, now)
                ps.executeUpdate()
            }
            connection.prepareStatement(
                "INSERT OR REPLACE INTO vault_kdf (vault_id, kdf_algorithm, kdf_salt, kdf_iterations) VALUES (?,'PBKDF2_SHA256',?,?);"
            ).use { ps ->
                ps.setString(1, vaultId.toString())
                ps.setBytes(2, kdfSalt)
                ps.setInt(3, kdfIterations)
                ps.executeUpdate()
            }
            connection.prepareStatement(
                "INSERT OR REPLACE INTO vault_keys (vault_id, wrapped_dek, updated_at) VALUES (?,?,?);"
            ).use { ps ->
                ps.setString(1, vaultId.toString())
                ps.setBytes(2, wrappedDek)
                ps.setString(3, now)
                ps.executeUpdate()
            }
        }
    }

    /** Rewraps the DEK under a new KEK (master password change). */
    fun rewrapDEK(vaultId: UUID, newKdfSalt: ByteArray, newIterations: Int, newWrappedDek: ByteArray) = synchronized(lock) {
        val now = formatInstant(Instant.now())
        withTransaction {
            connection.prepareStatement(
                "INSERT OR REPLACE INTO vault_kdf (vault_id, kdf_algorithm, kdf_salt, kdf_iterations) VALUES (?,'PBKDF2_SHA256',?,?);"
            ).use { ps ->
                ps.setString(1, vaultId.toString())
                ps.setBytes(2, newKdfSalt)
                ps.setInt(3, newIterations)
                ps.executeUpdate()
            }
            connection.prepareStatement(
                "INSERT OR REPLACE INTO vault_keys (vault_id, wrapped_dek, updated_at) VALUES (?,?,?);"
            ).use { ps ->
                ps.setString(1, vaultId.toString())
                ps.setBytes(2, newWrappedDek)
                ps.setString(3, now)
                ps.executeUpdate()
            }
        }
    }

    private fun withTransaction(block: () -> Unit) {
        val prevAutoCommit = connection.autoCommit
        connection.autoCommit = false
        try {
            block()
            connection.commit()
        } catch (e: Exception) {
            connection.rollback()
            throw e
        } finally {
            connection.autoCommit = prevAutoCommit
        }
    }

    // MARK: - Entries CRUD

    override fun insertEntry(entry: Entry) = upsertEntryInternal(entry, replace = false)

    fun upsertEntry(entry: Entry) = upsertEntryInternal(entry, replace = true)

    private fun upsertEntryInternal(entry: Entry, replace: Boolean): Unit = synchronized(lock) {
        val verb = if (replace) "INSERT OR REPLACE" else "INSERT"
        val sql = """
            $verb INTO entries
            (id, name, username, website, encrypted_password, encrypted_note,
             encrypted_card_number, encrypted_card_expiry, encrypted_card_cvv,
             entry_type, created_at, updated_at, websites, encrypted_previous_password,
             encrypted_totp_secret, is_favorite,
             passkey_rp_id, encrypted_passkey_credential_id, encrypted_passkey_user_handle,
             encrypted_card_pin, deleted_at)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?);
        """.trimIndent()
        connection.prepareStatement(sql).use { ps ->
            bindEntry(ps, entry)
            ps.executeUpdate()
        }
        Unit
    }

    override fun updateEntry(entry: Entry) = synchronized(lock) {
        val sql = """
            UPDATE entries SET
                name = ?, username = ?, website = ?,
                encrypted_password = ?, encrypted_note = ?,
                encrypted_card_number = ?, encrypted_card_expiry = ?, encrypted_card_cvv = ?,
                entry_type = ?, created_at = ?, updated_at = ?,
                websites = ?, encrypted_previous_password = ?,
                encrypted_totp_secret = ?, is_favorite = ?,
                passkey_rp_id = ?, encrypted_passkey_credential_id = ?,
                encrypted_passkey_user_handle = ?,
                encrypted_card_pin = ?, deleted_at = ?
            WHERE id = ?;
        """.trimIndent()
        connection.prepareStatement(sql).use { ps ->
            ps.setString(1, entry.name)
            ps.setStringOrNull(2, entry.username)
            ps.setStringOrNull(3, entry.website)
            ps.setStringOrNull(4, entry.encryptedPassword)
            ps.setStringOrNull(5, entry.encryptedNote)
            ps.setStringOrNull(6, entry.encryptedCardNumber)
            ps.setStringOrNull(7, entry.encryptedCardExpiry)
            ps.setStringOrNull(8, entry.encryptedCardCVV)
            ps.setString(9, entry.entryType.rawValue)
            ps.setString(10, formatInstant(entry.createdAt))
            ps.setString(11, formatInstant(entry.updatedAt))
            ps.setStringOrNull(12, encodeWebsites(entry.websites))
            ps.setStringOrNull(13, entry.encryptedPreviousPassword)
            ps.setStringOrNull(14, entry.encryptedTOTPSecret)
            ps.setInt(15, if (entry.isFavorite) 1 else 0)
            ps.setStringOrNull(16, entry.passkeyRelyingPartyId)
            ps.setStringOrNull(17, entry.encryptedPasskeyCredentialId)
            ps.setStringOrNull(18, entry.encryptedPasskeyUserHandle)
            ps.setStringOrNull(19, entry.encryptedCardPin)
            ps.setStringOrNull(20, entry.deletedAt?.let(::formatInstant))
            ps.setString(21, entry.id.toString())
            ps.executeUpdate()
        }
        Unit
    }

    override fun deleteEntry(id: UUID): Unit = synchronized(lock) {
        connection.prepareStatement("DELETE FROM entries WHERE id = ?;").use { ps ->
            ps.setString(1, id.toString())
            ps.executeUpdate()
        }
        Unit
    }

    override fun deleteAllEntries(): Unit = synchronized(lock) {
        connection.createStatement().use { it.executeUpdate("DELETE FROM entries;") }
        Unit
    }

    override fun fetchEntry(id: UUID): Entry? = synchronized(lock) {
        connection.prepareStatement("SELECT * FROM entries WHERE id = ?;").use { ps ->
            ps.setString(1, id.toString())
            ps.executeQuery().use { rs -> if (rs.next()) return@synchronized rowToEntry(rs) }
        }
        null
    }

    override fun fetchAllEntries(): List<Entry> = synchronized(lock) {
        val result = mutableListOf<Entry>()
        connection.createStatement().use { stmt ->
            stmt.executeQuery("SELECT * FROM entries ORDER BY updated_at DESC;").use { rs ->
                while (rs.next()) result.add(rowToEntry(rs))
            }
        }
        result
    }

    /** [fetchAllEntries] minus anything in the Bin — the single funnel point every
     *  autofill/extension surface (Chrome native host matching, credential reveal, update
     *  detection) must go through, mirroring Swift's DatabaseManager.fetchActiveEntries(). */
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
        connection.prepareStatement(
            "INSERT INTO security_events (id, event_type, occurred_at, device_name, detail, encrypted_detail) VALUES (?,?,?,?,?,?);"
        ).use { ps ->
            ps.setString(1, id.toString())
            ps.setString(2, eventType)
            ps.setString(3, formatInstant(occurredAt))
            ps.setStringOrNull(4, deviceName)
            ps.setStringOrNull(5, detail)
            ps.setStringOrNull(6, encryptedDetail)
            ps.executeUpdate()
        }
        Unit
    }

    override fun fetchSecurityEvents(limit: Int): List<SecurityEventRow> = synchronized(lock) {
        val result = mutableListOf<SecurityEventRow>()
        connection.prepareStatement("SELECT * FROM security_events ORDER BY occurred_at DESC LIMIT ?;").use { ps ->
            ps.setInt(1, limit)
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    result.add(
                        SecurityEventRow(
                            id = UUID.fromString(rs.getString("id")),
                            eventType = rs.getString("event_type"),
                            occurredAt = parseInstant(rs.getString("occurred_at")),
                            deviceName = rs.getString("device_name"),
                            detail = rs.getString("detail"),
                            encryptedDetail = rs.getString("encrypted_detail"),
                        )
                    )
                }
            }
        }
        result
    }

    // MARK: - Password history

    // OR IGNORE: sync re-sends the full history on every upsert (see SyncManager.applyUpsert) so
    // the same id can legitimately arrive more than once — a plain INSERT would throw on the
    // primary-key collision instead of silently no-opping. Matches Swift's DatabaseManager.
    override fun insertPasswordHistory(history: PasswordHistoryEntry): Unit = synchronized(lock) {
        connection.prepareStatement(
            "INSERT OR IGNORE INTO password_history (id, entry_id, encrypted_password, changed_at) VALUES (?,?,?,?);"
        ).use { ps ->
            ps.setString(1, history.id.toString())
            ps.setString(2, history.entryId.toString())
            ps.setString(3, history.encryptedPassword)
            ps.setString(4, formatInstant(history.changedAt))
            ps.executeUpdate()
        }
        Unit
    }

    override fun fetchPasswordHistory(entryId: UUID): List<PasswordHistoryEntry> = synchronized(lock) {
        val result = mutableListOf<PasswordHistoryEntry>()
        connection.prepareStatement(
            "SELECT * FROM password_history WHERE entry_id = ? ORDER BY changed_at DESC;"
        ).use { ps ->
            ps.setString(1, entryId.toString())
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    result.add(
                        PasswordHistoryEntry(
                            id = UUID.fromString(rs.getString("id")),
                            entryId = UUID.fromString(rs.getString("entry_id")),
                            encryptedPassword = rs.getString("encrypted_password"),
                            changedAt = parseInstant(rs.getString("changed_at")),
                        )
                    )
                }
            }
        }
        result
    }

    // MARK: - Favicons

    override fun getFavicon(domain: String): ByteArray? = synchronized(lock) {
        connection.prepareStatement("SELECT data FROM favicons WHERE domain = ?;").use { ps ->
            ps.setString(1, domain)
            ps.executeQuery().use { rs -> if (rs.next()) return@synchronized rs.getBytes(1) }
        }
        null
    }

    override fun setFavicon(domain: String, data: ByteArray, fetchedAt: Instant): Unit = synchronized(lock) {
        connection.prepareStatement(
            "INSERT OR REPLACE INTO favicons (domain, data, fetched_at) VALUES (?,?,?);"
        ).use { ps ->
            ps.setString(1, domain)
            ps.setBytes(2, data)
            ps.setString(3, formatInstant(fetchedAt))
            ps.executeUpdate()
        }
        Unit
    }

    // MARK: - Password health audit

    override fun fetchLatestPasswordChangeDates(): Map<UUID, Instant> = synchronized(lock) {
        val result = mutableMapOf<UUID, Instant>()
        connection.prepareStatement("SELECT entry_id, MAX(changed_at) FROM password_history GROUP BY entry_id;").use { ps ->
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    val id = rs.getString(1)?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: continue
                    val date = rs.getString(2)?.let { runCatching { parseInstant(it) }.getOrNull() } ?: continue
                    result[id] = date
                }
            }
        }
        result
    }

    override fun upsertAuditRecords(records: List<AuditRecord>): Unit = synchronized(lock) {
        connection.prepareStatement(
            """INSERT INTO password_audit
                (entry_id, is_weak, is_reused, is_outdated, strength_raw, days_since_rotation,
                 reuse_count, reused_entry_ids, reused_entry_names, audited_at)
               VALUES (?,?,?,?,?,?,?,?,?,?)
               ON CONFLICT(entry_id) DO UPDATE SET
                 is_weak = excluded.is_weak, is_reused = excluded.is_reused, is_outdated = excluded.is_outdated,
                 strength_raw = excluded.strength_raw, days_since_rotation = excluded.days_since_rotation,
                 reuse_count = excluded.reuse_count, reused_entry_ids = excluded.reused_entry_ids,
                 reused_entry_names = excluded.reused_entry_names, audited_at = excluded.audited_at;"""
        ).use { ps ->
            for (r in records) {
                ps.setString(1, r.entryId.toString())
                ps.setInt(2, if (r.isWeak) 1 else 0)
                ps.setInt(3, if (r.isReused) 1 else 0)
                ps.setInt(4, if (r.isOutdated) 1 else 0)
                ps.setIntOrNull(5, r.strengthRaw)
                ps.setIntOrNull(6, r.daysSinceRotation)
                ps.setInt(7, r.reuseCount)
                ps.setStringOrNull(8, if (r.reusedEntryIds.isEmpty()) null else json.encodeToString(ListSerializer(String.serializer()), r.reusedEntryIds.map { it.toString() }))
                ps.setStringOrNull(9, if (r.reusedEntryNames.isEmpty()) null else json.encodeToString(ListSerializer(String.serializer()), r.reusedEntryNames))
                ps.setString(10, formatInstant(r.auditedAt))
                ps.addBatch()
            }
            ps.executeBatch()
        }
        Unit
    }

    override fun fetchAllAuditRecords(): List<AuditRecord> = synchronized(lock) {
        val result = mutableListOf<AuditRecord>()
        connection.prepareStatement(
            """SELECT entry_id, is_weak, is_reused, is_outdated, strength_raw, days_since_rotation,
                      reuse_count, reused_entry_ids, reused_entry_names, audited_at,
                      hibp_breach_count, hibp_checked_at
               FROM password_audit;"""
        ).use { ps ->
            ps.executeQuery().use { rs -> while (rs.next()) result.add(rowToAuditRecord(rs)) }
        }
        result
    }

    override fun fetchAuditRecord(entryId: UUID): AuditRecord? = synchronized(lock) {
        connection.prepareStatement(
            """SELECT entry_id, is_weak, is_reused, is_outdated, strength_raw, days_since_rotation,
                      reuse_count, reused_entry_ids, reused_entry_names, audited_at,
                      hibp_breach_count, hibp_checked_at
               FROM password_audit WHERE entry_id = ?;"""
        ).use { ps ->
            ps.setString(1, entryId.toString())
            ps.executeQuery().use { rs -> if (rs.next()) return@synchronized rowToAuditRecord(rs) }
        }
        null
    }

    override fun purgeOrphanedAuditRecords(): Unit = synchronized(lock) {
        connection.prepareStatement("DELETE FROM password_audit WHERE entry_id NOT IN (SELECT id FROM entries);").use { it.executeUpdate() }
        Unit
    }

    override fun saveHIBPResult(entryId: UUID, breachCount: Int): Unit = synchronized(lock) {
        val now = formatInstant(Instant.now())
        connection.prepareStatement(
            """INSERT INTO password_audit
                (entry_id, is_weak, is_reused, is_outdated, reuse_count, audited_at, hibp_breach_count, hibp_checked_at)
               VALUES (?, 0, 0, 0, 0, ?, ?, ?)
               ON CONFLICT(entry_id) DO UPDATE SET hibp_breach_count = excluded.hibp_breach_count, hibp_checked_at = excluded.hibp_checked_at;"""
        ).use { ps ->
            ps.setString(1, entryId.toString())
            ps.setString(2, now)
            ps.setInt(3, breachCount)
            ps.setString(4, now)
            ps.executeUpdate()
        }
        Unit
    }

    override fun deleteAuditRecord(entryId: UUID): Unit = synchronized(lock) {
        connection.prepareStatement("DELETE FROM password_audit WHERE entry_id = ?;").use { ps ->
            ps.setString(1, entryId.toString())
            ps.executeUpdate()
        }
        Unit
    }

    private fun rowToAuditRecord(rs: ResultSet): AuditRecord {
        val reusedIds = rs.getString("reused_entry_ids")?.let { s ->
            runCatching { json.decodeFromString(ListSerializer(String.serializer()), s).map(UUID::fromString) }.getOrDefault(emptyList())
        } ?: emptyList()
        val reusedNames = rs.getString("reused_entry_names")?.let { s ->
            runCatching { json.decodeFromString(ListSerializer(String.serializer()), s) }.getOrDefault(emptyList())
        } ?: emptyList()
        val strengthRaw = rs.getInt("strength_raw").takeUnless { rs.wasNull() }
        val daysSince = rs.getInt("days_since_rotation").takeUnless { rs.wasNull() }
        val hibpCount = rs.getInt("hibp_breach_count").takeUnless { rs.wasNull() }
        return AuditRecord(
            entryId = UUID.fromString(rs.getString("entry_id")),
            isWeak = rs.getInt("is_weak") != 0,
            isReused = rs.getInt("is_reused") != 0,
            isOutdated = rs.getInt("is_outdated") != 0,
            strengthRaw = strengthRaw,
            daysSinceRotation = daysSince,
            reuseCount = rs.getInt("reuse_count"),
            reusedEntryIds = reusedIds,
            reusedEntryNames = reusedNames,
            auditedAt = parseInstant(rs.getString("audited_at")),
            hibpBreachCount = hibpCount,
            hibpCheckedAt = rs.getString("hibp_checked_at")?.let(::parseInstant),
        )
    }

    // MARK: - Row <-> Entry mapping

    private fun bindEntry(ps: PreparedStatement, entry: Entry) {
        ps.setString(1, entry.id.toString())
        ps.setString(2, entry.name)
        ps.setStringOrNull(3, entry.username)
        ps.setStringOrNull(4, entry.website)
        ps.setStringOrNull(5, entry.encryptedPassword)
        ps.setStringOrNull(6, entry.encryptedNote)
        ps.setStringOrNull(7, entry.encryptedCardNumber)
        ps.setStringOrNull(8, entry.encryptedCardExpiry)
        ps.setStringOrNull(9, entry.encryptedCardCVV)
        ps.setString(10, entry.entryType.rawValue)
        ps.setString(11, formatInstant(entry.createdAt))
        ps.setString(12, formatInstant(entry.updatedAt))
        ps.setStringOrNull(13, encodeWebsites(entry.websites))
        ps.setStringOrNull(14, entry.encryptedPreviousPassword)
        ps.setStringOrNull(15, entry.encryptedTOTPSecret)
        ps.setInt(16, if (entry.isFavorite) 1 else 0)
        ps.setStringOrNull(17, entry.passkeyRelyingPartyId)
        ps.setStringOrNull(18, entry.encryptedPasskeyCredentialId)
        ps.setStringOrNull(19, entry.encryptedPasskeyUserHandle)
        ps.setStringOrNull(20, entry.encryptedCardPin)
        ps.setStringOrNull(21, entry.deletedAt?.let(::formatInstant))
    }

    private fun rowToEntry(rs: ResultSet): Entry {
        val websites = rs.getString("websites")?.let { decodeWebsites(it) }
            ?: rs.getString("website")?.let { listOf(it) }
            ?: emptyList()
        return Entry(
            id = UUID.fromString(rs.getString("id")),
            name = rs.getString("name"),
            username = rs.getString("username"),
            websites = websites,
            encryptedPassword = rs.getString("encrypted_password"),
            encryptedPreviousPassword = rs.getString("encrypted_previous_password"),
            encryptedNote = rs.getString("encrypted_note"),
            encryptedCardNumber = rs.getString("encrypted_card_number"),
            encryptedCardExpiry = rs.getString("encrypted_card_expiry"),
            encryptedCardCVV = rs.getString("encrypted_card_cvv"),
            encryptedCardPin = rs.getString("encrypted_card_pin"),
            encryptedTOTPSecret = rs.getString("encrypted_totp_secret"),
            passkeyRelyingPartyId = rs.getString("passkey_rp_id"),
            encryptedPasskeyCredentialId = rs.getString("encrypted_passkey_credential_id"),
            encryptedPasskeyUserHandle = rs.getString("encrypted_passkey_user_handle"),
            entryType = EntryType.fromRawValue(rs.getString("entry_type")),
            isFavorite = rs.getInt("is_favorite") != 0,
            createdAt = parseInstant(rs.getString("created_at")),
            updatedAt = parseInstant(rs.getString("updated_at")),
            deletedAt = rs.getString("deleted_at")?.let(::parseInstant),
        )
    }

    /** Matches `DatabaseManager.encodeWebsites` — a plain JSON array, empty entries dropped. */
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

private fun PreparedStatement.setStringOrNull(index: Int, value: String?) {
    if (value == null) setNull(index, java.sql.Types.VARCHAR) else setString(index, value)
}

private fun PreparedStatement.setIntOrNull(index: Int, value: Int?) {
    if (value == null) setNull(index, java.sql.Types.INTEGER) else setInt(index, value)
}
