package fr.tducray.mypwdtool.security

import fr.tducray.mypwdtool.crypto.CryptoManager
import fr.tducray.mypwdtool.vault.VaultDatabase
import java.util.UUID

/**
 * Port of `Services/SecurityEventLogger.swift`, trimmed to the event types this client has.
 * `detail` (typically an entry name) is encrypted at rest the same way vault fields are — same
 * AAD field-name convention (`"security_event"`) as `ActivityLogView.swift` uses to decrypt it,
 * so the encrypted blob this writes would be readable by the Swift app's own activity log too if
 * the same vault were ever opened there (it can't be — different local DB files — but the
 * convention match costs nothing and avoids a divergent AAD scheme for no reason).
 */
class SecurityEventLogger(private val db: VaultDatabase, private val dek: ByteArray) {
    fun log(type: SecurityEventType, detail: String? = null, deviceName: String? = null) {
        val id = UUID.randomUUID()
        val vaultId = db.vaultId?.toString() ?: "unknown-vault"
        val encryptedDetail = detail?.takeIf { it.isNotEmpty() }?.let {
            CryptoManager.encrypt(it, dek, CryptoManager.aad(vaultId, id.toString(), "security_event"))
        }
        db.logSecurityEvent(id = id, eventType = type.rawValue, deviceName = deviceName, encryptedDetail = encryptedDetail)
    }
}
