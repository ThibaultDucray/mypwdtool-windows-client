package fr.tducray.mypwdtool.security

import fr.tducray.mypwdtool.shared.resources.Res
import fr.tducray.mypwdtool.shared.resources.*
import org.jetbrains.compose.resources.StringResource

/**
 * Trimmed port of `Models/SecurityEvent.swift`'s `SecurityEventType` — only the cases this
 * client actually has code paths for (no CSV import, backup, breach-check, vault-transfer, or
 * biometric variants; those features aren't in v1 scope, see `project_windows_client_scope.md`).
 * Password history was added 2026-07-30. Raw values match Swift's exactly even though this table
 * is purely local/per-device (never synced) — no wire-compat requirement, just consistency.
 */
enum class SecurityEventType(val rawValue: String, val labelRes: StringResource) {
    VAULT_UNLOCKED("vault_unlock", Res.string.activity_vault_unlocked),
    VAULT_LOCKED("vault_lock", Res.string.activity_vault_locked),
    MASTER_PASSWORD_CHANGED("master_password_changed", Res.string.activity_master_password_changed),
    ENTRY_CREATED("entry_created", Res.string.activity_entry_created),
    ENTRY_UPDATED("entry_updated", Res.string.activity_entry_updated),
    ENTRY_DELETED("entry_deleted", Res.string.activity_entry_deleted),
    ENTRY_TRASHED("entry_trashed", Res.string.activity_entry_trashed),
    ENTRY_RESTORED("entry_restored", Res.string.activity_entry_restored),
    ENTRY_FAVORITED("entry_favorited", Res.string.activity_entry_favorited),
    PASSWORD_REVEALED("password_revealed", Res.string.activity_password_revealed),
    PASSWORD_HISTORY_REVEALED("password_history_revealed", Res.string.activity_password_history_revealed),
    PASSWORD_COPIED("password_copied", Res.string.activity_password_copied),
    SYNC_GROUP_JOINED("sync_group_joined", Res.string.activity_sync_group_joined),
    // Tester-flavor-only (Android): free group creation, gated by BuildConfig.ENABLE_TESTER_GROUP_CREATION
    // — see SyncManager.createGroup() and the hardcoded-expiry self-revoke in VaultScreen.
    SYNC_GROUP_CREATED("sync_group_created", Res.string.activity_sync_group_created),
    SYNC_GROUP_CREATION_EXPIRED("sync_group_creation_expired", Res.string.activity_sync_group_creation_expired),
    DEVICE_REVOKED("device_revoked", Res.string.activity_device_revoked),
    SELF_REVOKED("self_revoked", Res.string.activity_self_revoked),
    SYNC_KEY_ROTATED("sync_key_rotated", Res.string.activity_sync_key_rotated),
    PEER_LEFT_SYNC_GROUP("peer_left_sync_group", Res.string.activity_peer_left_sync_group),
    SYNC_INBOX_RECREATED("sync_inbox_recreated", Res.string.activity_sync_inbox_recreated),
    SYNC_MESSAGE_UNDECRYPTABLE("sync_message_undecryptable", Res.string.activity_sync_message_undecryptable),
    BACKUP_EXPORTED("backup_exported", Res.string.activity_backup_exported),
    BACKUP_IMPORTED("backup_imported", Res.string.activity_backup_imported),
    CSV_IMPORTED("csv_imported", Res.string.activity_csv_imported),
    ENTRY_IMPORTED_FROM_VAULT("entry_imported_from_vault", Res.string.activity_entry_imported_from_vault),
    ENTRY_EXPORTED_TO_VAULT("entry_exported_to_vault", Res.string.activity_entry_exported_to_vault);

    companion object {
        fun fromRawValue(value: String): SecurityEventType? = entries.firstOrNull { it.rawValue == value }
    }
}
