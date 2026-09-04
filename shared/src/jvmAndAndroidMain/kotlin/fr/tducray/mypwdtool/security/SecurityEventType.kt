package fr.tducray.mypwdtool.security

/**
 * Trimmed port of `Models/SecurityEvent.swift`'s `SecurityEventType` — only the cases this
 * client actually has code paths for (no CSV import, backup, breach-check, vault-transfer, or
 * biometric variants; those features aren't in v1 scope, see `project_windows_client_scope.md`).
 * Password history was added 2026-07-30. Raw values match Swift's exactly even though this table
 * is purely local/per-device (never synced) — no wire-compat requirement, just consistency.
 */
enum class SecurityEventType(val rawValue: String, val displayName: String) {
    VAULT_UNLOCKED("vault_unlock", "Vault unlocked"),
    VAULT_LOCKED("vault_lock", "Vault locked"),
    MASTER_PASSWORD_CHANGED("master_password_changed", "Master password changed"),
    ENTRY_CREATED("entry_created", "Entry created"),
    ENTRY_UPDATED("entry_updated", "Entry updated"),
    ENTRY_DELETED("entry_deleted", "Entry deleted"),
    ENTRY_TRASHED("entry_trashed", "Entry moved to Bin"),
    ENTRY_RESTORED("entry_restored", "Entry restored from Bin"),
    ENTRY_FAVORITED("entry_favorited", "Entry favorited"),
    PASSWORD_REVEALED("password_revealed", "Password revealed"),
    PASSWORD_HISTORY_REVEALED("password_history_revealed", "Password history revealed"),
    PASSWORD_COPIED("password_copied", "Password copied"),
    SYNC_GROUP_JOINED("sync_group_joined", "Sync group joined"),
    DEVICE_REVOKED("device_revoked", "Device revoked"),
    SELF_REVOKED("self_revoked", "Device revoked (self-wipe)"),
    SYNC_KEY_ROTATED("sync_key_rotated", "Sync key rotated"),
    PEER_LEFT_SYNC_GROUP("peer_left_sync_group", "Device left sync group"),
    SYNC_MESSAGE_UNDECRYPTABLE("sync_message_undecryptable", "Sync message lost (undecryptable)"),
    BACKUP_EXPORTED("backup_exported", "Backup exported"),
    BACKUP_IMPORTED("backup_imported", "Backup imported"),
    CSV_IMPORTED("csv_imported", "CSV imported");

    companion object {
        fun fromRawValue(value: String): SecurityEventType? = entries.firstOrNull { it.rawValue == value }
    }
}
