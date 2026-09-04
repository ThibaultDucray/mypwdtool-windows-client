package fr.tducray.mypwdtool.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import fr.tducray.mypwdtool.crypto.CryptoManager
import fr.tducray.mypwdtool.health.HIBPService
import fr.tducray.mypwdtool.health.PasswordIssue
import fr.tducray.mypwdtool.vault.VaultDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Owns the "Check all breaches" HIBP scan on a scope tied to the *unlock session*, not to
 * PasswordHealthDialog's own composition — so closing the dialog no longer cancels an in-progress
 * scan (reported live 2026-09-04: closing Password Health stopped the check entirely, when the
 * expectation is a "Stop breach check" button is the only thing that should stop it). Constructed
 * once per unlock in VaultScreen, disposed alongside SyncManager.
 */
class PasswordHealthController(private val db: VaultDatabase, private val dek: ByteArray) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    var isChecking by mutableStateOf(false)
        private set
    var progress by mutableStateOf(0)
        private set
    var total by mutableStateOf(0)
        private set

    /** [onEachResult] fires after every entry's result is saved, so an open dialog can refresh
     * its list live; a closed dialog simply never calls it until reopened. */
    fun checkAllBreaches(issues: List<PasswordIssue>, onEachResult: () -> Unit) {
        if (isChecking) {
            job?.cancel()
            isChecking = false
            return
        }
        val candidates = issues.filter { !HIBPService.isFresh(it.hibpCheckedAt) }
        if (candidates.isEmpty()) return
        val vaultId = db.vaultId?.toString() ?: return
        val entryMap = db.fetchAllEntries().associateBy { it.id }

        isChecking = true
        progress = 0
        total = candidates.size
        job = scope.launch {
            for ((idx, issue) in candidates.withIndex()) {
                val blob = entryMap[issue.entryId]?.encryptedPassword
                if (blob != null) {
                    val plain = runCatching {
                        CryptoManager.decrypt(blob, dek, CryptoManager.aad(vaultId, issue.entryId.toString(), "password"))
                    }.getOrNull()
                    if (!plain.isNullOrEmpty()) {
                        val count = runCatching { HIBPService.checkPassword(plain) }.getOrDefault(0)
                        db.saveHIBPResult(issue.entryId, count)
                    }
                }
                progress = idx + 1
                onEachResult()
                delay(700) // HIBP rate limit ~1.5 req/s
            }
            isChecking = false
        }
    }

    fun dispose() {
        job?.cancel()
        scope.cancel()
    }
}
