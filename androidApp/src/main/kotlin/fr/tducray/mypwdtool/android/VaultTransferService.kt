package fr.tducray.mypwdtool.android

import android.content.Context
import fr.tducray.mypwdtool.crypto.CryptoManager
import fr.tducray.mypwdtool.security.SecurityEventLogger
import fr.tducray.mypwdtool.security.SecurityEventType
import fr.tducray.mypwdtool.sync.SyncManager
import fr.tducray.mypwdtool.sync.SyncStore
import fr.tducray.mypwdtool.vault.Entry
import fr.tducray.mypwdtool.vault.PasswordHistoryEntry
import fr.tducray.mypwdtool.vault.VaultDatabase
import java.util.UUID

/**
 * Android port of Swift's `Services/VaultTransferService.swift`: copies (or moves) a single entry
 * from the currently unlocked vault to a different, inactive vault, re-encrypting every field
 * under the target vault's own DEK. See `feedback_git_commit_scope.md`-adjacent memory on the
 * 2026-09 Swift bugfix this deliberately avoids: that version scoped its pending-sync marker by
 * the vault *file's own internal* id, but `SyncStore.shared` there is keyed by the *registry*
 * id — two independently-generated UUIDs — so a copied entry silently never synced. This client's
 * `SyncStore` has no such split: it's constructed directly against whichever [VaultDatabase] you
 * hand it and persists inside that same file's settings table, so there is no second id to get
 * wrong (see `SyncStore.addPendingTransferEntryID`'s doc comment).
 */
sealed class VaultTransferError(message: String) : Exception(message) {
    object CannotOpenTarget : VaultTransferError("Cannot open the target vault file")
    object TargetVaultNotSetUp : VaultTransferError("Target vault has not been set up yet — unlock it at least once first")
    object WrongPassword : VaultTransferError("Wrong password for the target vault")
    object EntryNotFound : VaultTransferError("Entry not found in source vault")
}

object VaultTransferService {
    fun transfer(
        context: Context,
        entryId: UUID,
        sourceDb: VaultDatabase,
        sourceDek: ByteArray,
        sourceVaultName: String,
        sourceSecurityLogger: SecurityEventLogger,
        sourceSyncManager: SyncManager,
        targetVault: VaultRecord,
        targetPassword: String,
        deleteFromSource: Boolean,
    ) {
        val sourceVaultId = sourceDb.vaultId?.toString() ?: "unknown-vault"
        val entry = sourceDb.fetchAllEntries().firstOrNull { it.id == entryId } ?: throw VaultTransferError.EntryNotFound

        val targetPath = context.getDatabasePath(targetVault.filename).absolutePath
        val targetDb = runCatching { VaultDatabase.open(context, targetPath) }.getOrElse { throw VaultTransferError.CannotOpenTarget }
        targetDb.use {
            val kdfParams = targetDb.getKDFParams() ?: throw VaultTransferError.TargetVaultNotSetUp
            val wrappedDek = targetDb.getWrappedDEK() ?: throw VaultTransferError.TargetVaultNotSetUp
            val targetVaultId = targetDb.vaultId?.toString() ?: throw VaultTransferError.TargetVaultNotSetUp

            val targetKek = runCatching { CryptoManager.deriveKey(targetPassword, kdfParams.salt, kdfParams.iterations) }
                .getOrElse { throw VaultTransferError.WrongPassword }
            val targetDek = runCatching { CryptoManager.unwrapDEK(wrappedDek, targetKek) }
                .getOrElse { throw VaultTransferError.WrongPassword }

            fun transcode(blob: String?, field: String): String? = blob?.let {
                val plain = CryptoManager.decrypt(it, sourceDek, CryptoManager.aad(sourceVaultId, entryId.toString(), field))
                CryptoManager.encrypt(plain, targetDek, CryptoManager.aad(targetVaultId, entryId.toString(), field))
            }

            val transcoded = Entry(
                id = entry.id, name = entry.name, username = entry.username, websites = entry.websites,
                encryptedPassword = transcode(entry.encryptedPassword, "password"),
                encryptedPreviousPassword = transcode(entry.encryptedPreviousPassword, "previous_password"),
                encryptedNote = transcode(entry.encryptedNote, "note"),
                encryptedCardNumber = transcode(entry.encryptedCardNumber, "card_number"),
                encryptedCardExpiry = transcode(entry.encryptedCardExpiry, "card_expiry"),
                encryptedCardCVV = transcode(entry.encryptedCardCVV, "card_cvv"),
                encryptedCardPin = transcode(entry.encryptedCardPin, "card_pin"),
                encryptedTOTPSecret = transcode(entry.encryptedTOTPSecret, "totp_secret"),
                passkeyRelyingPartyId = entry.passkeyRelyingPartyId,
                encryptedPasskeyCredentialId = transcode(entry.encryptedPasskeyCredentialId, "passkey_credential_id"),
                encryptedPasskeyUserHandle = transcode(entry.encryptedPasskeyUserHandle, "passkey_user_handle"),
                entryType = entry.entryType, isFavorite = entry.isFavorite,
                createdAt = entry.createdAt, updatedAt = entry.updatedAt,
            )
            targetDb.upsertEntry(transcoded)

            sourceDb.fetchPasswordHistory(entryId).forEach { row ->
                runCatching {
                    val plain = CryptoManager.decrypt(row.encryptedPassword, sourceDek, CryptoManager.aad(sourceVaultId, entryId.toString(), "password"))
                    val reEncrypted = CryptoManager.encrypt(plain, targetDek, CryptoManager.aad(targetVaultId, entryId.toString(), "password"))
                    targetDb.insertPasswordHistory(PasswordHistoryEntry(id = row.id, entryId = entryId, encryptedPassword = reEncrypted, changedAt = row.changedAt))
                }
            }

            SecurityEventLogger(targetDb, targetDek).log(SecurityEventType.ENTRY_IMPORTED_FROM_VAULT, detail = "${entry.name} ← $sourceVaultName")

            // Enqueue the copy for sync in the target vault, drained the next time it's unlocked
            // (see SyncManager.startEngine and SyncStore.addPendingTransferEntryID).
            val targetSyncStore = SyncStore(targetDb, targetDek)
            if (targetSyncStore.isConfigured) targetSyncStore.addPendingTransferEntryID(entryId)
        }

        sourceSecurityLogger.log(SecurityEventType.ENTRY_EXPORTED_TO_VAULT, detail = "${entry.name} → ${targetVault.name}")
        if (deleteFromSource) {
            sourceDb.deleteEntry(entryId)
            sourceSyncManager.enqueueDelete(entryId)
        }
    }
}
