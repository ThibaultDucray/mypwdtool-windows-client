package fr.tducray.mypwdtool.android.autofill

import android.app.Activity
import android.os.Bundle
import android.view.autofill.AutofillId
import android.view.autofill.AutofillManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import fr.tducray.mypwdtool.android.VaultRegistry
import fr.tducray.mypwdtool.android.canUnlockWithBiometrics
import fr.tducray.mypwdtool.android.setLastPasswordAuthAt
import fr.tducray.mypwdtool.crypto.CryptoManager
import fr.tducray.mypwdtool.shared.resources.Res
import fr.tducray.mypwdtool.shared.resources.*
import fr.tducray.mypwdtool.vault.VaultDatabase
import javax.crypto.AEADBadTagException
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

/**
 * Minimal trampoline shown when [MyPwdToolAutofillService] needs to unlock the vault before it
 * can fill anything — a small, focused screen (password field + biometric button), not the main
 * app's full `UnlockScreen` (which also carries vault-switching and first-run vault creation,
 * neither relevant to a quick autofill popup). Mirrors Swift's own dedicated `AutoFillUnlockView`
 * inside its credential-provider extension.
 */
class AutofillUnlockActivity : FragmentActivity() {
    companion object {
        const val EXTRA_USERNAME_ID = "usernameId"
        const val EXTRA_PASSWORD_ID = "passwordId"
        const val EXTRA_WEB_DOMAIN = "webDomain"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val usernameId = intent.getParcelableExtra<AutofillId>(EXTRA_USERNAME_ID)
        val passwordId = intent.getParcelableExtra<AutofillId>(EXTRA_PASSWORD_ID)
        val webDomain = intent.getStringExtra(EXTRA_WEB_DOMAIN)

        if (passwordId == null) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        val form = AutofillFormInfo(usernameId, passwordId, webDomain, packageName)

        val activeVault = VaultRegistry.activeVault(this)
        val db = activeVault?.let { VaultDatabase.open(this, getDatabasePath(it.filename).absolutePath) }
        if (activeVault == null || db == null || !db.isV1Schema) {
            // No vault set up yet — nothing to unlock/fill.
            setResult(RESULT_CANCELED)
            finish()
            return
        }

        fun finishWithDek(dek: ByteArray) {
            db.vaultId?.let { UnlockedVaultHolder.publish(it.toString(), db, dek) }
            setLastPasswordAuthAt(db, java.time.Instant.now())
            val response = AutofillDatasetBuilder.build(this, db, dek, form)
            val resultIntent = android.content.Intent()
            if (response != null) {
                resultIntent.putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, response)
                setResult(Activity.RESULT_OK, resultIntent)
            } else {
                setResult(RESULT_CANCELED)
            }
            finish()
        }

        setContent {
            MaterialTheme(colorScheme = lightColorScheme()) {
                AutofillUnlockScreen(
                    activity = this,
                    db = db,
                    onUnlocked = ::finishWithDek,
                    onCancel = { db.close(); setResult(RESULT_CANCELED); finish() },
                )
            }
        }
    }
}

@Composable
private fun AutofillUnlockScreen(
    activity: FragmentActivity,
    db: VaultDatabase,
    onUnlocked: (ByteArray) -> Unit,
    onCancel: () -> Unit,
) {
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var isBioLoading by remember { mutableStateOf(false) }
    val showBiometric = canUnlockWithBiometrics(activity, db)

    val wrongPasswordError = stringResource(Res.string.unlock_wrong_password)
    val vaultCorruptedError = stringResource(Res.string.unlock_vault_corrupted)
    val biometricPromptReason = stringResource(Res.string.biometric_prompt_reason)
    val biometricPromptTitle = stringResource(Res.string.biometric_prompt_title)
    val biometricUseMasterPasswordText = stringResource(Res.string.biometric_use_master_password)
    val biometricKeyNotFoundError = stringResource(Res.string.biometric_key_not_found_error)
    val biometricDecryptionFailedError = stringResource(Res.string.biometric_decryption_failed_error)

    fun submit() {
        val params = db.getKDFParams()
        val wrapped = db.getWrappedDEK()
        if (params == null || wrapped == null) {
            error = vaultCorruptedError
            return
        }
        try {
            val kek = CryptoManager.deriveKey(password, params.salt, params.iterations)
            onUnlocked(CryptoManager.unwrapDEK(wrapped, kek))
        } catch (e: AEADBadTagException) {
            error = wrongPasswordError
        } catch (e: Exception) {
            error = wrongPasswordError
        }
    }

    fun triggerBiometric() {
        val vaultId = db.vaultId?.toString() ?: return
        if (isBioLoading) return
        isBioLoading = true
        error = null
        fr.tducray.mypwdtool.android.BiometricVaultKeyStore.load(
            activity = activity,
            vaultId = vaultId,
            reason = biometricPromptReason,
            promptTitle = biometricPromptTitle,
            negativeButtonText = biometricUseMasterPasswordText,
            keyNotFoundError = biometricKeyNotFoundError,
            decryptionFailedError = biometricDecryptionFailedError,
            onSuccess = { dek -> isBioLoading = false; onUnlocked(dek) },
            onCancel = { isBioLoading = false },
            onError = { message -> isBioLoading = false; error = message },
        )
    }

    LaunchedEffect(showBiometric) {
        if (showBiometric) {
            delay(300)
            triggerBiometric()
        }
    }

    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(Res.string.app_name), fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(16.dp))

            if (showBiometric) {
                Button(onClick = ::triggerBiometric, enabled = !isBioLoading, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.Fingerprint, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (isBioLoading) stringResource(Res.string.unlock_verifying) else stringResource(Res.string.unlock_with_fingerprint))
                }
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    HorizontalDivider(Modifier.weight(1f))
                    Text(stringResource(Res.string.common_or), fontSize = 12.sp, modifier = Modifier.padding(horizontal = 8.dp))
                    HorizontalDivider(Modifier.weight(1f))
                }
                Spacer(Modifier.height(16.dp))
            }

            OutlinedTextField(
                value = password,
                onValueChange = { password = it; error = null },
                label = { Text(stringResource(Res.string.field_master_password)) },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            error?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) {
                    Text(stringResource(Res.string.common_cancel))
                }
                Button(onClick = ::submit, modifier = Modifier.weight(1f)) {
                    Text(stringResource(Res.string.common_unlock))
                }
            }
        }
    }
}
