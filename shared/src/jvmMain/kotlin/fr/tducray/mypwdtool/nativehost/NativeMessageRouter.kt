package fr.tducray.mypwdtool.nativehost

import fr.tducray.mypwdtool.crypto.CryptoManager
import fr.tducray.mypwdtool.favicon.extractDomain
import fr.tducray.mypwdtool.security.SecurityEventLogger
import fr.tducray.mypwdtool.security.SecurityEventType
import fr.tducray.mypwdtool.sync.SyncManager
import fr.tducray.mypwdtool.vault.Entry
import fr.tducray.mypwdtool.vault.VaultDatabase
import java.time.Instant
import java.util.UUID

/** Everything the router needs that's only available once the vault is unlocked. */
class UnlockedSession(
    val dek: ByteArray,
    val syncManager: SyncManager,
    val securityLogger: SecurityEventLogger,
    /** Called after a write that changed the vault (currently just savePassword) — this router
     * writes to the DB directly, bypassing whatever mechanism the Compose UI normally uses to
     * learn an entry changed (its own Save button, or SyncManager's onVaultChanged callback for
     * inbound sync messages), so nothing would otherwise tell the already-open window to
     * refresh. Observed live (2026-07-29): a password updated via the Chrome extension only
     * showed up in the running app after a full quit/restart — same shape of problem as Swift's
     * NativeMessageRouter posting `.databaseDidOpen` after handleSavePassword, for the same
     * reason. */
    val onVaultChanged: () -> Unit,
)

/**
 * Kotlin port of `NativeMessageRouter.swift` — same JSON action vocabulary
 * (getMatches/unlock/getCredential/checkSaveCandidate/savePassword/getLockState), same "runs
 * in-process against the already-open vault, no cross-process indirection" design. See that
 * file's doc comment for why this isn't shared code with anything else despite the identical
 * action set.
 *
 * `sessionProvider` is read fresh on every call rather than captured once, matching how Swift
 * reads `MasterPasswordManager.shared.isUnlocked`/`.key` live each time — this router is
 * constructed once, independent of lock state (`db` itself doesn't need the DEK to open), and
 * the caller (desktopApp's socket server) updates what the provider returns as the app
 * unlocks/locks.
 *
 * One deliberate gap vs. Swift: the `unlock` action isn't implemented here — Swift lets a user
 * type their master password directly into the extension popup without opening the main app
 * window at all. Kotlin's unlock (KEK derivation + DEK unwrap) currently lives inline in
 * UnlockScreen's Compose code, not as a reusable function; extracting it cleanly was scoped out
 * for this pass. A locked vault currently means: open the main app window and unlock there first,
 * then the extension works. Worth revisiting if that friction turns out to matter in practice.
 */
class NativeMessageRouter(
    private val db: VaultDatabase,
    private val sessionProvider: () -> UnlockedSession?,
) {
    fun handle(message: Map<String, Any?>): Map<String, Any?> {
        return when (val action = message["action"] as? String) {
            "getMatches" -> handleGetMatches(message["domain"] as? String ?: "")
            "unlock" -> mapOf("error" to "unlock_not_supported")
            "getCredential" -> handleGetCredential(message["id"] as? String ?: "")
            "checkSaveCandidate" -> handleCheckSaveCandidate(
                domain = message["domain"] as? String ?: "",
                username = message["username"] as? String ?: "",
                password = message["password"] as? String ?: "",
            )
            "savePassword" -> handleSavePassword(
                domain = message["domain"] as? String ?: "",
                username = message["username"] as? String ?: "",
                password = message["password"] as? String ?: "",
                kind = message["kind"] as? String ?: "",
                entryIdString = message["entryId"] as? String,
            )
            "getLockState" -> mapOf("locked" to (sessionProvider() == null))
            null -> mapOf("error" to "missing_action")
            else -> mapOf("error" to "unknown_action")
        }
    }

    // MARK: - getMatches / getCredential

    private fun handleGetMatches(domain: String): Map<String, Any?> {
        if (sessionProvider() == null) return mapOf("locked" to true)
        return mapOf("matches" to matchingEntries(domain))
    }

    private fun handleGetCredential(idString: String): Map<String, Any?> {
        val session = sessionProvider() ?: return mapOf("error" to "locked")
        val entryId = runCatching { UUID.fromString(idString) }.getOrNull()
            ?: return mapOf("error" to "not_found")
        val entry = db.fetchAllEntries().firstOrNull { it.id == entryId }
            ?: return mapOf("error" to "not_found")
        val vaultId = db.vaultId?.toString() ?: return mapOf("error" to "not_found")
        val encPwd = entry.encryptedPassword ?: return mapOf("error" to "not_found")
        val password = runCatching {
            CryptoManager.decrypt(encPwd, session.dek, CryptoManager.aad(vaultId, entry.id.toString(), "password"))
        }.getOrNull() ?: return mapOf("error" to "not_found")
        session.securityLogger.log(SecurityEventType.PASSWORD_REVEALED, detail = entry.name)
        return mapOf("username" to (entry.username ?: ""), "password" to password)
    }

    // MARK: - checkSaveCandidate / savePassword

    private fun handleCheckSaveCandidate(domain: String, username: String, password: String): Map<String, Any?> {
        val session = sessionProvider() ?: return mapOf("kind" to "locked")
        val vaultId = db.vaultId?.toString() ?: return mapOf("kind" to "locked")
        val candidates = entriesMatching(domain)
        val usernameMatch = candidates.firstOrNull { (it.username ?: "").equals(username, ignoreCase = true) }
        val existing = usernameMatch ?: candidates.singleOrNull()
        if (existing == null) {
            return mapOf("kind" to if (candidates.isEmpty()) "create" else "none")
        }
        val decrypted = existing.encryptedPassword?.let {
            runCatching {
                CryptoManager.decrypt(it, session.dek, CryptoManager.aad(vaultId, existing.id.toString(), "password"))
            }.getOrNull()
        }
        if (decrypted == password) return mapOf("kind" to "none")
        return mapOf("kind" to "update", "entryId" to existing.id.toString())
    }

    private fun handleSavePassword(
        domain: String,
        username: String,
        password: String,
        kind: String,
        entryIdString: String?,
    ): Map<String, Any?> {
        val session = sessionProvider() ?: return mapOf("error" to "locked")
        val vaultId = db.vaultId?.toString() ?: return mapOf("error" to "locked")

        fun enc(field: String, plain: String, entryId: UUID) =
            CryptoManager.encrypt(plain, session.dek, CryptoManager.aad(vaultId, entryId.toString(), field))
        fun dec(field: String, blob: String, entryId: UUID) =
            CryptoManager.decrypt(blob, session.dek, CryptoManager.aad(vaultId, entryId.toString(), field))

        try {
            if (kind == "update") {
                val entryId = entryIdString?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                val existing = entryId?.let { id -> db.fetchAllEntries().firstOrNull { it.id == id } }
                if (existing != null) {
                    // AES-GCM's AAD is bound to the field name ("password" vs
                    // "previousPassword") — moving old ciphertext into the previousPassword
                    // slot as-is (as this used to do) leaves it permanently undecryptable under
                    // its new field's AAD, which silently poisons every future sync attempt for
                    // this entry (buildOutboundPayload tries to decrypt every field on every
                    // send). Must decrypt under the OLD field name, then re-encrypt under the
                    // NEW one. Observed live (2026-07-29): an entry updated this way stopped
                    // syncing forever, with a decrypt failure logged for exactly this field.
                    val oldPassword = existing.encryptedPassword?.let { dec("password", it, existing.id) }
                    val updated = existing.copy(
                        encryptedPreviousPassword = oldPassword?.let { enc("previousPassword", it, existing.id) },
                        encryptedPassword = enc("password", password, existing.id),
                        updatedAt = Instant.now(),
                    )
                    db.updateEntry(updated)
                    session.securityLogger.log(SecurityEventType.ENTRY_UPDATED, detail = updated.name)
                    session.syncManager.enqueueUpsert(updated)
                    session.onVaultChanged()
                    return mapOf("success" to true)
                }
            }
            val entryId = UUID.randomUUID()
            val entry = Entry(
                id = entryId,
                name = extractDomain(domain) ?: domain,
                username = username.ifEmpty { null },
                websites = listOf(domain),
                encryptedPassword = enc("password", password, entryId),
            )
            db.insertEntry(entry)
            session.securityLogger.log(SecurityEventType.ENTRY_CREATED, detail = entry.name)
            session.syncManager.enqueueUpsert(entry)
            session.onVaultChanged()
            return mapOf("success" to true)
        } catch (e: Exception) {
            return mapOf("error" to "write_failed")
        }
    }

    // MARK: - Helpers

    private fun entriesMatching(domain: String): List<Entry> {
        if (domain.isEmpty()) return emptyList()
        val targetDomain = extractDomain(domain) ?: domain.lowercase()
        return db.fetchAllEntries().filter { entry ->
            entry.websites.any { extractDomain(it) == targetDomain }
        }
    }

    private fun matchingEntries(domain: String): List<Map<String, Any?>> =
        entriesMatching(domain).map { mapOf("id" to it.id.toString(), "name" to it.name, "username" to (it.username ?: "")) }
}
