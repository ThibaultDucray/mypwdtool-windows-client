package fr.tducray.mypwdtool.backup

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

sealed class BackupError(message: String) : Exception(message) {
    object NotUnlocked : BackupError("Vault is locked")
    object InvalidFile : BackupError("Invalid or unrecognised backup file")
    object UnsupportedVersion : BackupError("Unsupported backup format version")
    object WrongPassword : BackupError("Wrong password — cannot decrypt backup")
}

/** Port of Swift's `BackupPasswordHistoryEntry` — snake_case keys match the JSON output. */
@Serializable
data class BackupPasswordHistoryEntry(
    val password: String,
    val changed_at: String,
)

/** Port of Swift's `BackupEntry` — plaintext model used inside the backup payload. */
@Serializable
data class BackupEntry(
    val id: String,
    val name: String,
    val type: String,
    val username: String? = null,
    val website: String? = null, // legacy — kept for backward compat when reading old backups
    val websites: List<String>? = null,
    val password: String? = null,
    val previous_password: String? = null,
    val note: String? = null,
    val card_number: String? = null,
    val card_expiry: String? = null,
    val card_cvv: String? = null,
    val card_pin: String? = null,
    val totp_secret: String? = null,
    val password_history: List<BackupPasswordHistoryEntry>? = null,
    val created_at: String,
    val updated_at: String,
    // Both added 2026-09-05 — backward compatible with older backups that predate them: missing
    // keys decode as false/null (kotlinx.serialization applies the default when the JSON key is
    // absent), matching Swift's equivalent `Bool?`/`String?` decode-as-nil behavior.
    val is_favorite: Boolean = false,
    val deleted_at: String? = null,
)

@Serializable
internal data class EncryptedPayload(val entries: List<BackupEntry>)

@Serializable
internal data class PlainEnvelope(
    val format: String,
    val version: Int,
    val created_at: String,
    val vault_id: String,
    val entries: List<BackupEntry>,
)

data class BackupImportResult(val imported: Int, val skipped: Int)

data class CSVImportResult(val entries: List<fr.tducray.mypwdtool.vault.Entry>, val skipped: Int, val totpImported: Int) {
    val imported: Int get() = entries.size
}
