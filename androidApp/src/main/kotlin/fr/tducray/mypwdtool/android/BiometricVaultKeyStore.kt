package fr.tducray.mypwdtool.android

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Android Keystore-backed equivalent of Swift's Services/BiometricKeyStore.swift: stores the
 * vault's DEK so future unlocks can use fingerprint/face instead of the master password.
 *
 * Security model mirrors Swift's:
 * - The wrapping key lives in the Android Keystore (hardware-backed where available), generated
 *   with `setUserAuthenticationRequired(true)` and the default -1 validity duration — the OS
 *   itself refuses to use the key without a fresh biometric check tied to a live
 *   `BiometricPrompt.CryptoObject`, not just an app-level gate (matches Swift's `LAContext`
 *   evaluation gating every Keychain read).
 * - The wrapped DEK ciphertext + IV are stored in regular SharedPreferences; they're useless
 *   without the Keystore key, so no extra at-rest protection is needed there.
 * - `setInvalidatedByBiometricEnrollment(true)` (enrolling/removing a fingerprint invalidates the
 *   key) matches Swift's "wiped when the device is restored" note — the closest Android
 *   equivalent of a real biometric-set change, since Android has no exact analogue of iOS's
 *   Secure Enclave enrollment wipe.
 */
object BiometricVaultKeyStore {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val PREFS_NAME = "biometric_vault_keys"
    private const val ALIAS_PREFIX = "vault_key_"

    private fun alias(vaultId: String) = "$ALIAS_PREFIX$vaultId"
    private fun dataKey(vaultId: String) = "data_$vaultId"
    private fun ivKey(vaultId: String) = "iv_$vaultId"
    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isAvailable(context: Context): Boolean =
        BiometricManager.from(context).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            BiometricManager.BIOMETRIC_SUCCESS

    /** True if a wrapped key is stored for this vault — no biometric prompt triggered. */
    fun hasKey(context: Context, vaultId: String): Boolean {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        return ks.containsAlias(alias(vaultId)) && prefs(context).contains(dataKey(vaultId))
    }

    /** Persists the DEK so future unlocks can use biometrics. Call immediately after every
     * successful password-based unlock — never after a biometric one (that would silently
     * extend the key's own lifetime and defeat `passwordExpiryDays`'s point). */
    fun save(context: Context, vaultId: String, dek: ByteArray) {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val a = alias(vaultId)
        runCatching { ks.deleteEntry(a) } // stale key from a previous save, if any

        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        keyGen.init(
            KeyGenParameterSpec.Builder(a, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setUserAuthenticationRequired(true)
                .setInvalidatedByBiometricEnrollment(true)
                .build()
        )
        val key = keyGen.generateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val ciphertext = cipher.doFinal(dek)
        prefs(context).edit()
            .putString(dataKey(vaultId), Base64.encodeToString(ciphertext, Base64.NO_WRAP))
            .putString(ivKey(vaultId), Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()
    }

    /** Shows the system biometric prompt, then returns the decrypted DEK via [onSuccess]. A
     * user-initiated cancel (back/negative button) reports via [onCancel] rather than
     * [onError] so callers can stay silent on it — matches Swift not surfacing an error message
     * for the automatic on-appear attempt's cancellation. */
    fun load(
        activity: FragmentActivity,
        vaultId: String,
        reason: String,
        onSuccess: (ByteArray) -> Unit,
        onCancel: () -> Unit,
        onError: (String) -> Unit,
    ) {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val key = runCatching { ks.getKey(alias(vaultId), null) as? SecretKey }.getOrNull()
        val ivB64 = prefs(activity).getString(ivKey(vaultId), null)
        val dataB64 = prefs(activity).getString(dataKey(vaultId), null)
        if (key == null || ivB64 == null || dataB64 == null) {
            onError("Key not found — re-enter your master password")
            return
        }

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        try {
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, Base64.decode(ivB64, Base64.NO_WRAP)))
        } catch (e: Exception) {
            // Key invalidated (e.g. biometric enrollment changed since it was saved) or
            // otherwise unusable — clear it so hasKey() stops offering biometric unlock.
            clear(activity, vaultId)
            onError("Biometric key no longer valid — re-enter your master password")
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(activity, executor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                try {
                    val decryptCipher = result.cryptoObject?.cipher ?: cipher
                    onSuccess(decryptCipher.doFinal(Base64.decode(dataB64, Base64.NO_WRAP)))
                } catch (e: Exception) {
                    onError(e.message ?: "Decryption failed")
                }
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                if (errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                    errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                    errorCode == BiometricPrompt.ERROR_CANCELED
                ) {
                    onCancel()
                } else {
                    onError(errString.toString())
                }
            }

            override fun onAuthenticationFailed() {
                // A single failed attempt (e.g. wrong finger) — the prompt stays open for
                // another try, matching the system's own default UX. No callback needed.
            }
        })

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock My Pwd Tool")
            .setSubtitle(reason)
            .setNegativeButtonText("Use master password")
            .build()

        prompt.authenticate(promptInfo, BiometricPrompt.CryptoObject(cipher))
    }

    /** Removes the stored key for the given vault — e.g. when the master password changes, or
     * after [load] finds the key invalidated. */
    fun clear(context: Context, vaultId: String) {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        runCatching { ks.deleteEntry(alias(vaultId)) }
        prefs(context).edit().remove(dataKey(vaultId)).remove(ivKey(vaultId)).apply()
    }
}
