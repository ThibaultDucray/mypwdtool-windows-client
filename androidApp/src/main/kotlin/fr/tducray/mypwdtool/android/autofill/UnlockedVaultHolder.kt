package fr.tducray.mypwdtool.android.autofill

import fr.tducray.mypwdtool.android.getBiometricExpiryHours
import fr.tducray.mypwdtool.vault.VaultDatabase
import java.time.Duration
import java.time.Instant

/**
 * Process-wide holder for the currently-unlocked vault, written to by `MainActivity`'s `AppRoot`
 * on every unlock/lock, and read by [MyPwdToolAutofillService] — since the autofill service runs
 * in the same process as the main Activity (no `android:process` override), this lets autofill
 * fill instantly with no second prompt at all when the user already has the app open and
 * unlocked, rather than the "extension always re-derives its own key independently" model Swift
 * uses (there, the extension is a genuinely separate process — see `AutoFillProvider`'s
 * `CredentialProviderViewController`, which shares only the wrapped-key material and DB file via
 * an App Group, not a live in-memory DEK).
 *
 * Expiry mirrors `AppRoot`'s own ON_STOP/ON_START relock timer exactly (same
 * `getBiometricExpiryHours` setting) — autofill must never outlive the session length the user
 * configured for the app itself, whether or not the app happens to still be in memory.
 */
internal object UnlockedVaultHolder {
    private var activeVaultId: String? = null
    private var db: VaultDatabase? = null
    private var dek: ByteArray? = null
    private var unlockedAt: Instant? = null

    @Synchronized
    fun publish(vaultId: String, db: VaultDatabase, dek: ByteArray) {
        this.activeVaultId = vaultId
        this.db = db
        this.dek = dek
        this.unlockedAt = Instant.now()
    }

    @Synchronized
    fun clear() {
        activeVaultId = null
        db = null
        dek = null
        unlockedAt = null
    }

    /** Returns the live `(db, dek)` pair only if still within this vault's configured
     * `biometricExpiryHours` window — `null` otherwise (including when nothing is unlocked, or
     * the held `db` has since been closed by `AppRoot` switching/deleting vaults). */
    @Synchronized
    fun currentIfValid(): Pair<VaultDatabase, ByteArray>? {
        val db = this.db ?: return null
        val dek = this.dek ?: return null
        val unlockedAt = this.unlockedAt ?: return null
        val elapsedHours = Duration.between(unlockedAt, Instant.now()).toMinutes() / 60.0
        if (elapsedHours >= getBiometricExpiryHours(db)) {
            clear()
            return null
        }
        return db to dek
    }
}
