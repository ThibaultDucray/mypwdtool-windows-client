package fr.tducray.mypwdtool.backup

import fr.tducray.mypwdtool.crypto.CryptoManager
import fr.tducray.mypwdtool.sync.SyncManager
import fr.tducray.mypwdtool.vault.Entry
import fr.tducray.mypwdtool.vault.EntryType
import fr.tducray.mypwdtool.vault.PasswordHistoryEntry
import fr.tducray.mypwdtool.vault.VaultStorage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.util.Base64
import java.util.UUID

/**
 * Port of `Services/BackupManager.swift` — handles encrypted (.mptbak) and plain (.json)
 * backup/export/import. Wire-format-compatible with Swift (same JSON shape, same field names,
 * same AES-256-GCM/PBKDF2 scheme), so a backup taken on one platform restores cleanly on another.
 *
 * Format — Encrypted (.mptbak):
 * ```json
 * {
 *   "format": "mypwdtool-backup", "version": 1, "created_at": "ISO8601", "entry_count": 42,
 *   "kdf_algorithm": "PBKDF2_SHA256", "kdf_salt": "<base64>", "kdf_iterations": 400000,
 *   "payload": "<base64: 0x01 | nonce(12) | ciphertext | tag(16)>"
 * }
 * ```
 * The payload is AES-256-GCM with AAD = "mypwdtool-backup-v1", decrypting to `{"entries":[…]}`.
 * Key = PBKDF2-SHA256(backupPassword, kdf_salt, kdf_iterations).
 *
 * Format — Plain (.json): same entry shape, without encryption, all fields in cleartext.
 */
object BackupManager {
    const val ENCRYPTED_EXTENSION = "mptbak"
    const val PLAIN_EXTENSION = "json"

    private const val BACKUP_FORMAT = "mypwdtool-backup"
    private const val EXPORT_FORMAT = "mypwdtool-export"
    private const val CURRENT_VERSION = 1
    private const val KDF_ITERATIONS = 400_000
    private val AAD = "mypwdtool-backup-v1".toByteArray(Charsets.UTF_8)

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    // MARK: - Export encrypted (.mptbak)

    /** Encrypts all entries with a key derived from [password]. A fresh KDF salt is generated
     * every call so successive exports produce distinct files even with the same password. */
    fun exportEncrypted(db: VaultStorage, dek: ByteArray, password: String): ByteArray {
        val (entries, _) = gatherEntries(db, dek)

        val salt = CryptoManager.generateSalt()
        val backupKey = CryptoManager.deriveKey(password, salt, KDF_ITERATIONS)

        val payloadJson = json.encodeToString(EncryptedPayload.serializer(), EncryptedPayload(entries))
        val encryptedPayload = CryptoManager.encrypt(payloadJson, backupKey, AAD)

        val envelope = buildString {
            append("{\n")
            append("  \"format\": \"$BACKUP_FORMAT\",\n")
            append("  \"version\": $CURRENT_VERSION,\n")
            append("  \"created_at\": \"${Instant.now()}\",\n")
            append("  \"entry_count\": ${entries.size},\n")
            append("  \"kdf_algorithm\": \"PBKDF2_SHA256\",\n")
            append("  \"kdf_salt\": \"${Base64.getEncoder().encodeToString(salt)}\",\n")
            append("  \"kdf_iterations\": $KDF_ITERATIONS,\n")
            append("  \"payload\": \"$encryptedPayload\"\n")
            append("}\n")
        }
        return envelope.toByteArray(Charsets.UTF_8)
    }

    // MARK: - Export plain (.json)

    /** Exports all entries as cleartext JSON. Should only be called after the user has explicitly
     * confirmed they understand the file is unencrypted. */
    fun exportPlain(db: VaultStorage, dek: ByteArray): ByteArray {
        val (entries, vaultId) = gatherEntries(db, dek)
        val envelope = PlainEnvelope(
            format = EXPORT_FORMAT, version = CURRENT_VERSION, created_at = Instant.now().toString(),
            vault_id = vaultId, entries = entries,
        )
        return json.encodeToString(PlainEnvelope.serializer(), envelope).toByteArray(Charsets.UTF_8)
    }

    // MARK: - Import (auto-detect)

    /** Reads the "format" field and dispatches to the right importer. [password] is required for
     * encrypted files, ignored for plain files. */
    fun importBackup(db: VaultStorage, dek: ByteArray, syncManager: SyncManager?, data: ByteArray, password: String? = null): BackupImportResult {
        val text = data.toString(Charsets.UTF_8)
        val root = runCatching { Json.parseToJsonElement(text).let { it as? JsonObject } }.getOrNull() ?: throw BackupError.InvalidFile
        val format = root["format"]?.jsonPrimitive?.content ?: throw BackupError.InvalidFile

        return when (format) {
            BACKUP_FORMAT -> {
                if (password.isNullOrEmpty()) throw BackupError.WrongPassword
                importEncrypted(db, dek, syncManager, root, password)
            }
            EXPORT_FORMAT -> importPlain(db, dek, syncManager, text)
            else -> throw BackupError.InvalidFile
        }
    }

    /** Returns true if [data] is an encrypted `.mptbak` file. */
    fun isEncrypted(data: ByteArray): Boolean {
        val root = runCatching { Json.parseToJsonElement(data.toString(Charsets.UTF_8)) as? JsonObject }.getOrNull() ?: return false
        return root["format"]?.jsonPrimitive?.content == BACKUP_FORMAT
    }

    // MARK: - Private: gather entries from vault

    private fun gatherEntries(db: VaultStorage, dek: ByteArray): Pair<List<BackupEntry>, String> {
        val vaultId = db.vaultId?.toString() ?: throw BackupError.NotUnlocked
        val entries = db.fetchAllEntries()

        val result = entries.map { entry ->
            fun dec(blob: String?, field: String): String? =
                blob?.let { runCatching { CryptoManager.decrypt(it, dek, CryptoManager.aad(vaultId, entry.id.toString(), field)) }.getOrNull() }

            val historyRows = db.fetchPasswordHistory(entry.id)
            val passwordHistory = historyRows.mapNotNull { row ->
                val plain = runCatching { CryptoManager.decrypt(row.encryptedPassword, dek, CryptoManager.aad(vaultId, entry.id.toString(), "password")) }.getOrNull()
                    ?: return@mapNotNull null
                BackupPasswordHistoryEntry(password = plain, changed_at = row.changedAt.toString())
            }.takeIf { it.isNotEmpty() }

            BackupEntry(
                id = entry.id.toString(), name = entry.name, type = entry.entryType.rawValue,
                username = entry.username, website = null,
                websites = entry.websites.takeIf { it.isNotEmpty() },
                password = dec(entry.encryptedPassword, "password"),
                previous_password = dec(entry.encryptedPreviousPassword, "previousPassword"),
                note = dec(entry.encryptedNote, "note"),
                card_number = dec(entry.encryptedCardNumber, "cardNumber"),
                card_expiry = dec(entry.encryptedCardExpiry, "cardExpiry"),
                card_cvv = dec(entry.encryptedCardCVV, "cardCvv"),
                card_pin = dec(entry.encryptedCardPin, "cardPin"),
                totp_secret = dec(entry.encryptedTOTPSecret, "totpSecret"),
                password_history = passwordHistory,
                created_at = entry.createdAt.toString(), updated_at = entry.updatedAt.toString(),
                is_favorite = entry.isFavorite, deleted_at = entry.deletedAt?.toString(),
            )
        }
        return result to vaultId
    }

    // MARK: - Private: decrypt + import

    private fun importEncrypted(db: VaultStorage, dek: ByteArray, syncManager: SyncManager?, root: JsonObject, password: String): BackupImportResult {
        val version = root["version"]?.jsonPrimitive?.content?.toIntOrNull()
        if (version != CURRENT_VERSION) throw BackupError.UnsupportedVersion

        val saltB64 = root["kdf_salt"]?.jsonPrimitive?.content ?: throw BackupError.InvalidFile
        val iterations = root["kdf_iterations"]?.jsonPrimitive?.content?.toIntOrNull() ?: throw BackupError.InvalidFile
        val payload = root["payload"]?.jsonPrimitive?.content ?: throw BackupError.InvalidFile
        val salt = runCatching { Base64.getDecoder().decode(saltB64) }.getOrNull() ?: throw BackupError.InvalidFile

        val backupKey = runCatching { CryptoManager.deriveKey(password, salt, iterations) }.getOrNull() ?: throw BackupError.WrongPassword
        val payloadJson = runCatching { CryptoManager.decrypt(payload, backupKey, AAD) }.getOrNull() ?: throw BackupError.WrongPassword

        val decoded = runCatching { json.decodeFromString(EncryptedPayload.serializer(), payloadJson) }.getOrNull() ?: throw BackupError.InvalidFile
        return insertEntries(db, dek, syncManager, decoded.entries)
    }

    private fun importPlain(db: VaultStorage, dek: ByteArray, syncManager: SyncManager?, text: String): BackupImportResult {
        val envelope = runCatching { json.decodeFromString(PlainEnvelope.serializer(), text) }.getOrNull() ?: throw BackupError.InvalidFile
        if (envelope.format != EXPORT_FORMAT) throw BackupError.InvalidFile
        if (envelope.version != CURRENT_VERSION) throw BackupError.UnsupportedVersion
        return insertEntries(db, dek, syncManager, envelope.entries)
    }

    // MARK: - Private: insert entries into vault

    /** Existing entries (matched by ID) are never overwritten — matches Swift exactly. */
    private fun insertEntries(db: VaultStorage, dek: ByteArray, syncManager: SyncManager?, entries: List<BackupEntry>): BackupImportResult {
        val vaultId = db.vaultId?.toString() ?: throw BackupError.NotUnlocked
        val existingIds = db.fetchAllEntries().map { it.id }.toSet()
        var imported = 0
        var skipped = 0

        for (be in entries) {
            val entryId = runCatching { UUID.fromString(be.id) }.getOrNull()
            val type = EntryType.entries.firstOrNull { it.rawValue == be.type }
            if (entryId == null || type == null || be.name.isBlank()) {
                skipped++
                continue
            }
            if (entryId in existingIds) {
                skipped++
                continue
            }

            fun enc(plain: String?, field: String): String? =
                plain?.takeIf { it.isNotEmpty() }?.let { CryptoManager.encrypt(it, dek, CryptoManager.aad(vaultId, entryId.toString(), field)) }

            val resolvedWebsites = be.websites ?: be.website?.let { listOf(it) } ?: emptyList()

            val entry = Entry(
                id = entryId, name = be.name, username = be.username, websites = resolvedWebsites,
                encryptedPassword = enc(be.password, "password"),
                encryptedPreviousPassword = enc(be.previous_password, "previousPassword"),
                encryptedNote = enc(be.note, "note"),
                encryptedCardNumber = enc(be.card_number, "cardNumber"),
                encryptedCardExpiry = enc(be.card_expiry, "cardExpiry"),
                encryptedCardCVV = enc(be.card_cvv, "cardCvv"),
                encryptedCardPin = enc(be.card_pin, "cardPin"),
                encryptedTOTPSecret = enc(be.totp_secret, "totpSecret"),
                entryType = type,
                createdAt = runCatching { Instant.parse(be.created_at) }.getOrDefault(Instant.now()),
                updatedAt = runCatching { Instant.parse(be.updated_at) }.getOrDefault(Instant.now()),
                isFavorite = be.is_favorite,
                deletedAt = be.deleted_at?.let { runCatching { Instant.parse(it) }.getOrNull() },
            )
            db.insertEntry(entry)
            syncManager?.enqueueUpsert(entry)

            be.password_history?.forEach { h ->
                val encPwd = enc(h.password, "password") ?: return@forEach
                val changedAt = runCatching { Instant.parse(h.changed_at) }.getOrDefault(Instant.now())
                db.insertPasswordHistory(PasswordHistoryEntry(entryId = entryId, encryptedPassword = encPwd, changedAt = changedAt))
            }

            imported++
        }
        return BackupImportResult(imported = imported, skipped = skipped)
    }
}
