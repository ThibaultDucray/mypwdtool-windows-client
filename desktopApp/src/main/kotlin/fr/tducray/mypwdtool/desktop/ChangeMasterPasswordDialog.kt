package fr.tducray.mypwdtool.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import fr.tducray.mypwdtool.crypto.CryptoManager
import fr.tducray.mypwdtool.security.SecurityEventLogger
import fr.tducray.mypwdtool.security.SecurityEventType
import fr.tducray.mypwdtool.shared.resources.*
import fr.tducray.mypwdtool.vault.VaultDatabase
import org.jetbrains.compose.resources.stringResource
import javax.crypto.AEADBadTagException

/** Change-master-password flow: verify the current password actually unwraps the existing DEK,
 * then rewrap that *same* DEK under a freshly-derived KEK (new salt, same 400k iterations) —
 * entries never get re-encrypted, only the KEK wrapping the DEK changes. Matches
 * `DatabaseManager.rewrapDEK`'s intended use exactly. */
@Composable
fun ChangeMasterPasswordDialog(db: VaultDatabase, dek: ByteArray, securityLogger: SecurityEventLogger, onDismiss: () -> Unit) {
    var currentPassword by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var success by remember { mutableStateOf(false) }

    val vaultCorruptedError = stringResource(Res.string.unlock_vault_corrupted)
    val newPasswordEmptyError = stringResource(Res.string.cmp_new_password_empty)
    val passwordsMismatchError = stringResource(Res.string.unlock_passwords_dont_match)
    val wrongCurrentPasswordError = stringResource(Res.string.cmp_wrong_current_password)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.settings_change_master_password)) },
        text = {
            if (success) {
                Text(stringResource(Res.string.cmp_master_password_changed), color = MaterialTheme.colorScheme.primary)
            } else {
                Column {
                    OutlinedTextField(
                        value = currentPassword,
                        onValueChange = { currentPassword = it; error = null },
                        label = { Text(stringResource(Res.string.field_current_password)) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = newPassword,
                        onValueChange = { newPassword = it; error = null },
                        label = { Text(stringResource(Res.string.field_new_password)) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = confirmPassword,
                        onValueChange = { confirmPassword = it; error = null },
                        label = { Text(stringResource(Res.string.field_confirm_new_password)) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    error?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            if (success) {
                TextButton(onClick = onDismiss) { Text(stringResource(Res.string.common_close)) }
            } else {
                TextButton(onClick = {
                    val params = db.getKDFParams()
                    val wrapped = db.getWrappedDEK()
                    val vaultId = db.vaultId
                    when {
                        params == null || wrapped == null || vaultId == null -> error = vaultCorruptedError
                        newPassword.isEmpty() -> error = newPasswordEmptyError
                        newPassword != confirmPassword -> error = passwordsMismatchError
                        else -> {
                            try {
                                val currentKek = CryptoManager.deriveKey(currentPassword, params.salt, params.iterations)
                                val unwrapped = CryptoManager.unwrapDEK(wrapped, currentKek)
                                if (!unwrapped.contentEquals(dek)) {
                                    error = wrongCurrentPasswordError
                                } else {
                                    val newSalt = CryptoManager.generateSalt()
                                    val newKek = CryptoManager.deriveKey(newPassword, newSalt, params.iterations)
                                    val newWrapped = CryptoManager.wrapDEK(dek, newKek)
                                    db.rewrapDEK(vaultId, newSalt, params.iterations, newWrapped)
                                    securityLogger.log(SecurityEventType.MASTER_PASSWORD_CHANGED)
                                    success = true
                                }
                            } catch (e: AEADBadTagException) {
                                error = wrongCurrentPasswordError
                            } catch (e: Exception) {
                                error = wrongCurrentPasswordError
                            }
                        }
                    }
                }) { Text(stringResource(Res.string.common_change)) }
            }
        },
        dismissButton = { if (!success) TextButton(onClick = onDismiss) { Text(stringResource(Res.string.common_cancel)) } },
    )
}
