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
 * Security model mirrors Swift's *actual* implementation (checked directly, not assumed): the
 * Keychain item there is protected only by `kSecAttrAccessibleWhenUnlockedThisDeviceOnly`
 * (device-unlock-level) — the biometric requirement is enforced entirely at the **app level** via
 * an explicit `LAContext.evaluatePolicy()` call before every read, not via a Keychain biometric
 * access-control on the item itself. This mirrors that exactly:
 * - The wrapping key lives in the Android Keystore (hardware-backed where available) as a plain
 *   AES key with no `setUserAuthenticationRequired` — so it never itself demands a live
 *   biometric-bound `CryptoObject` for encrypt or decrypt.
 * - [load] gates its decrypt behind a real `BiometricPrompt.authenticate()` call and only
 *   proceeds to decrypt in the success callback — an app-level gate, same as Swift's.
 * - Deliberately NOT `setUserAuthenticationRequired(true)`: earlier this required a fresh
 *   biometric-authorized `CryptoObject` for *every* use of the key including the plain `encrypt`
 *   call inside [save] (which runs right after a password unlock, with no prompt at all) —
 *   reproduced live (2026-09-05) as `save()` silently failing every time (caught by a defensive
 *   `runCatching` at the call site), so the key was never actually persisted and the biometric
 *   button never appeared despite the settings/explanatory text (gated only on device capability)
 *   showing correctly.
 * - The wrapped DEK ciphertext + IV are stored in regular SharedPreferences; they're still
 *   useless without the Keystore key (which never leaves hardware), so this trade-off only gives
 *   up "OS refuses to decrypt without a live prompt" in favor of "app refuses to call decrypt
 *   without a live prompt" — the same guarantee Swift itself actually provides, not a weaker one.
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
     * extend the key's own lifetime and defeat `passwordExpiryDays`'s point). No biometric prompt
     * needed here — see the class doc comment on why the key isn't auth-gated. */
    fun save(context: Context, vaultId: String, dek: ByteArray) {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val a = alias(vaultId)
        runCatching { ks.deleteEntry(a) } // stale key from a previous save, if any

        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        keyGen.init(
            KeyGenParameterSpec.Builder(a, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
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
        promptTitle: String,
        negativeButtonText: String,
        keyNotFoundError: String,
        decryptionFailedError: String,
        onSuccess: (ByteArray) -> Unit,
        onCancel: () -> Unit,
        onError: (String) -> Unit,
    ) {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val key = runCatching { ks.getKey(alias(vaultId), null) as? SecretKey }.getOrNull()
        val ivB64 = prefs(activity).getString(ivKey(vaultId), null)
        val dataB64 = prefs(activity).getString(dataKey(vaultId), null)
        if (key == null || ivB64 == null || dataB64 == null) {
            onError(keyNotFoundError)
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(activity, executor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                try {
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, Base64.decode(ivB64, Base64.NO_WRAP)))
                    onSuccess(cipher.doFinal(Base64.decode(dataB64, Base64.NO_WRAP)))
                } catch (e: Exception) {
                    // Key unusable for some other reason (e.g. corrupted prefs entry) — clear it
                    // so hasKey() stops offering biometric unlock until the next password unlock.
                    clear(activity, vaultId)
                    onError(e.message ?: decryptionFailedError)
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
            .setTitle(promptTitle)
            .setSubtitle(reason)
            .setNegativeButtonText(negativeButtonText)
            .build()

        prompt.authenticate(promptInfo)
    }

    /** Removes the stored key for the given vault — e.g. when the master password changes, or
     * after [load] finds the key unusable. */
    fun clear(context: Context, vaultId: String) {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        runCatching { ks.deleteEntry(alias(vaultId)) }
        prefs(context).edit().remove(dataKey(vaultId)).remove(ivKey(vaultId)).apply()
    }
}
