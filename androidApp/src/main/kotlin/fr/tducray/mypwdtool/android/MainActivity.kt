package fr.tducray.mypwdtool.android

import android.content.Context
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.fragment.app.FragmentActivity
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.tducray.mypwdtool.android.autofill.UnlockedVaultHolder
import fr.tducray.mypwdtool.crypto.CryptoManager
import fr.tducray.mypwdtool.shared.resources.*
import org.jetbrains.compose.resources.stringResource
import fr.tducray.mypwdtool.sync.SyncManager
import fr.tducray.mypwdtool.sync.SyncStore
import fr.tducray.mypwdtool.vault.DuplicateDetector
import fr.tducray.mypwdtool.vault.Entry
import fr.tducray.mypwdtool.vault.EntryType
import fr.tducray.mypwdtool.vault.VaultDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.crypto.AEADBadTagException

/**
 * First Android beta (v1 scope, added 2026-09-04) — mirrors the Windows desktop client's own v1
 * cut: single vault, join-only sync, no Chrome/Edge extension (desktop-only, no Android browser
 * extension host exists). No TOTP/passkey display, no password-health/breach-check, no multi-
 * vault, no purchase flow — same gaps as documented in project_windows_client_gaps.md for
 * Windows v1. A single Activity/file, matching desktopApp's own pragmatic single-file Main.kt
 * style rather than a multi-screen navigation library, for the same reason: fewer moving parts
 * for a first pass, easy to split up later once the UI actually grows past this.
 */
// FragmentActivity (not plain ComponentActivity) because androidx.biometric.BiometricPrompt
// requires one — see BiometricVaultKeyStore.kt.
class MainActivity : FragmentActivity() {
    // See CameraPermissionBridge's doc comment in QrScanner.kt for why this bypasses the
    // standard rememberLauncherForActivityResult path.
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        fr.tducray.mypwdtool.android.CameraPermissionBridge.onResult(requestCode, grantResults)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Registers the pre-existing single-vault-era "vault.db" as this device's first vault —
        // see VaultRegistry.kt. Safe to call on every launch.
        VaultRegistry.migrateDefaultVaultIfNeeded(this)
        // Applied before the first composition so stringResource() resolves against the right
        // language from the very first frame — matches Swift's own applyLanguage() call in
        // mypwdtoolApp.init(), before RootView is ever built.
        AppLanguage.apply(AppLanguage.get(this))
        setContent {
            // Recomposes the whole tree from scratch on a language change (see AppLanguage.kt's
            // doc comment for why this is needed) — matches Swift's `.id(refreshKey)`.
            var appLanguage by remember { mutableStateOf(AppLanguage.get(this@MainActivity)) }
            key(appLanguage) {
                // Grouped light-gray background + white section cards, matching the Swift app's
                // grouped-form look, instead of Material's default flat white-on-white.
                MaterialTheme(colorScheme = lightColorScheme(
                    background = AppBackground,
                    surface = androidx.compose.ui.graphics.Color.White,
                    surfaceVariant = AppSectionBackground,
                    outlineVariant = androidx.compose.ui.graphics.Color(0xFFDDDDE3),
                )) {
                    AppRoot(activity = this@MainActivity, onLanguageChanged = { appLanguage = it })
                }
            }
        }
    }
}

private val AppBackground = androidx.compose.ui.graphics.Color(0xFFF2F2F7)
private val AppSectionBackground = androidx.compose.ui.graphics.Color(0xFFEDEDF2)

@Composable
private fun AppRoot(activity: FragmentActivity, onLanguageChanged: (String) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    // `activeVault` drives which file `db` opens — reassigning it (via switchToVault below)
    // closes the old DB and opens the new one, and always relocks (a different vault always
    // means a different DEK, so there's nothing meaningful to carry over).
    var activeVault by remember { mutableStateOf(requireNotNull(VaultRegistry.activeVault(context))) }
    val db = remember(activeVault.id) { VaultDatabase.open(context, context.getDatabasePath(activeVault.filename).absolutePath) }
    DisposableEffect(db) { onDispose { db.close() } }
    var dek by remember(activeVault.id) { mutableStateOf<ByteArray?>(null) }
    var hasAcceptedTerms by remember { mutableStateOf(getAcceptedTermsVersion(db) == APP_VERSION) }

    if (!hasAcceptedTerms) {
        TermsAcceptanceScreen(
            onAccept = { setAcceptedTermsVersion(db, APP_VERSION); hasAcceptedTerms = true },
            onQuit = { activity.finish() },
        )
        return
    }

    fun switchToVault(vault: VaultRecord) {
        // isEnabled/peers are plaintext (not DEK-encrypted), so this works even while the vault
        // being left is locked — unlike isConfigured, which needs the SGK decrypted.
        val leavingHasPairedDevices = SyncStore(db, ByteArray(0)).let { it.isEnabled && it.peers.isNotEmpty() }
        VaultRegistry.activateVault(context, vault, leavingHasPairedDevices)
        activeVault = vault
        UnlockedVaultHolder.clear()
    }

    // Deleting the *active* vault (as opposed to some other, non-active one — see
    // VaultManagerDialog's "Force delete" path) is safe to do directly: this db is the one
    // that's actually open, so it's closed explicitly right here before the file disappears,
    // rather than relying on the DisposableEffect below (which will still also fire on the old,
    // now-orphaned `db` once `activeVault` changes below — closing an already-closed
    // SQLiteOpenHelper is a documented no-op, not an error). Leaving the sync group first (if
    // configured) is the caller's responsibility — VaultScreen does that with the live
    // syncManager before invoking this, since a closed db can no longer read its own sync config.
    fun deleteActiveVaultAndSwitchAway() {
        db.close()
        UnlockedVaultHolder.clear()
        VaultRegistry.deleteVault(context, activeVault)
        activeVault = requireNotNull(VaultRegistry.activeVault(context))
    }

    // Enforces `biometricExpiryHours` (SettingsScreen) — the general auto-relock timer that
    // applies after *any* unlock, password or biometric, matching Swift's scheduleExpiryTimer.
    // Android has no long-running foreground process to poll like desktopApp's Main.kt loop, so
    // this reacts to ON_STOP/ON_START instead: remember when the app left the foreground, and
    // re-lock on return if enough time passed. No effect while unlocked-and-foregrounded, or
    // while already locked.
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    // Keyed on `db` as well as `lifecycleOwner` — not just the latter. A DisposableEffect's
    // lambda only re-runs when one of its keys changes, so if this were keyed on lifecycleOwner
    // alone (which never changes across the Activity's life), the observer installed here would
    // permanently close over whichever `db`/`dek` existed at the moment of the *first*
    // composition. If a later recomposition ever produces a new `db`/`dek` pair (switchToVault
    // reassigning `activeVault`, which reruns `remember(activeVault.id)`) without this effect
    // also re-running, the observer keeps calling getBiometricExpiryHours() on the OLD, since
    // discarded `db` — which by then has already had close() called on it by its own
    // DisposableEffect(db) above, crashing with "attempt to re-open an already-closed object" the
    // next time ON_START fires. Reproduced live 2026-09-18. The `db.isOpen` check below is a
    // second, independent line of defense against the same crash class, in case `db` is ever
    // stale here for a reason other than this specific one.
    DisposableEffect(lifecycleOwner, db) {
        var backgroundedAtMillis: Long? = null
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> backgroundedAtMillis = System.currentTimeMillis()
                androidx.lifecycle.Lifecycle.Event.ON_START -> {
                    val bg = backgroundedAtMillis
                    if (bg != null && dek != null && db.isOpen) {
                        val elapsedHours = (System.currentTimeMillis() - bg) / 3_600_000.0
                        if (elapsedHours >= getBiometricExpiryHours(db)) {
                            dek = null
                            UnlockedVaultHolder.clear()
                        }
                    }
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val currentDek = dek
    if (currentDek == null) {
        UnlockScreen(
            activity = activity, db = db, activeVault = activeVault,
            onSwitchVault = ::switchToVault,
            onUnlocked = { newDek ->
                dek = newDek
                db.vaultId?.let { UnlockedVaultHolder.publish(it.toString(), db, newDek) }
                fr.tducray.mypwdtool.security.SecurityEventLogger(db, newDek).log(fr.tducray.mypwdtool.security.SecurityEventType.VAULT_UNLOCKED)
            },
        )
    } else {
        VaultScreen(
            db = db, dek = currentDek, activeVault = activeVault,
            onSwitchVault = ::switchToVault,
            onDeleteActiveVault = ::deleteActiveVaultAndSwitchAway,
            onLanguageChanged = onLanguageChanged,
            onLock = {
                fr.tducray.mypwdtool.security.SecurityEventLogger(db, currentDek).log(fr.tducray.mypwdtool.security.SecurityEventType.VAULT_LOCKED)
                dek = null
                UnlockedVaultHolder.clear()
            },
        )
    }
}

@Composable
private fun UnlockScreen(
    activity: FragmentActivity,
    db: VaultDatabase,
    activeVault: VaultRecord,
    onSwitchVault: (VaultRecord) -> Unit,
    onUnlocked: (ByteArray) -> Unit,
) {
    val isNewVault = !db.isV1Schema
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var passwordRevealed by remember { mutableStateOf(false) }
    var confirmPasswordRevealed by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var isBioLoading by remember { mutableStateOf(false) }
    var showVaultPicker by remember { mutableStateOf(false) }

    // Re-checked on every recomposition (cheap: SharedPreferences + one setting read) rather
    // than computed once, so it reacts immediately if e.g. the biometric key gets invalidated
    // mid-session (enrollment changed) without needing a full screen re-entry.
    val showBiometric = !isNewVault && canUnlockWithBiometrics(activity, db)

    // stringResource() only works inside composition — submit()/triggerBiometric() below are
    // plain functions invoked from onClick handlers, not @Composable themselves, so these are
    // resolved once here and captured, matching the pattern already used for desktop's Chrome
    // extension registration status text.
    val passwordEmptyError = stringResource(Res.string.unlock_password_empty)
    val passwordsMismatchError = stringResource(Res.string.unlock_passwords_dont_match)
    val vaultCorruptedError = stringResource(Res.string.unlock_vault_corrupted)
    val wrongPasswordError = stringResource(Res.string.unlock_wrong_password)
    val biometricPromptReason = stringResource(Res.string.biometric_prompt_reason)
    val biometricPromptTitle = stringResource(Res.string.biometric_prompt_title)
    val biometricUseMasterPasswordText = stringResource(Res.string.biometric_use_master_password)
    val biometricKeyNotFoundError = stringResource(Res.string.biometric_key_not_found_error)
    val biometricDecryptionFailedError = stringResource(Res.string.biometric_decryption_failed_error)

    fun onPasswordUnlockSucceeded(dek: ByteArray) {
        setLastPasswordAuthAt(db, java.time.Instant.now())
        // Best-effort: a Keystore hiccup saving the biometric key must never block an otherwise
        // correct password unlock — see the caller's own comment on why this used to happen.
        runCatching {
            if (BiometricVaultKeyStore.isAvailable(activity)) {
                db.vaultId?.let { BiometricVaultKeyStore.save(activity, it.toString(), dek) }
            }
        }
        onUnlocked(dek)
    }

    fun submit() {
        if (isNewVault) {
            when {
                password.isEmpty() -> error = passwordEmptyError
                password != confirmPassword -> error = passwordsMismatchError
                else -> {
                    val salt = CryptoManager.generateSalt()
                    val kek = CryptoManager.deriveKey(password, salt, 400_000)
                    val dek = CryptoManager.generateDEK()
                    val wrapped = CryptoManager.wrapDEK(dek, kek)
                    db.saveV1Keys(UUID.randomUUID(), salt, 400_000, wrapped)
                    onPasswordUnlockSucceeded(dek)
                }
            }
        } else {
            val params = db.getKDFParams()
            val wrapped = db.getWrappedDEK()
            if (params == null || wrapped == null) {
                error = vaultCorruptedError
            } else {
                // Only the actual decryption is inside this try — onPasswordUnlockSucceeded
                // (which touches the Android Keystore to save the biometric key) must run
                // outside it. It used to run inside, so any exception there — e.g. a Keystore
                // hiccup unrelated to the password at all — was swallowed by the catch-all below
                // and misreported as "Wrong password" even though decryption had already
                // succeeded. Reproduced live (2026-09-05) right after enrolling a fingerprint.
                val dek = try {
                    val kek = CryptoManager.deriveKey(password, params.salt, params.iterations)
                    CryptoManager.unwrapDEK(wrapped, kek)
                } catch (e: AEADBadTagException) {
                    error = wrongPasswordError
                    null
                } catch (e: Exception) {
                    error = wrongPasswordError
                    null
                }
                dek?.let(::onPasswordUnlockSucceeded)
            }
        }
    }

    fun triggerBiometric() {
        val vaultId = db.vaultId?.toString() ?: return
        if (isBioLoading) return
        isBioLoading = true
        error = null
        BiometricVaultKeyStore.load(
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

    // Auto-trigger on first composition, like Swift's `.task` — a short delay lets the screen
    // settle first. On cancel/failure the user just sees the password field ready to type.
    LaunchedEffect(showBiometric) {
        if (showBiometric) {
            kotlinx.coroutines.delay(400)
            triggerBiometric()
        }
    }

    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(Res.string.app_name), style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(12.dp))
            // Vaults can have different master passwords, so being explicit about which one is
            // being unlocked here matters — matches Swift's MasterPasswordView. Always shown
            // (not just once 2+ vaults exist): a device with only one vault still needs a way to
            // create a fresh one if its password is forgotten, and this is the only entry point
            // to that on a locked screen.
            TextButton(onClick = { showVaultPicker = true }) {
                Text(activeVault.name, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(4.dp))
                Icon(Icons.Filled.UnfoldMore, contentDescription = null, modifier = Modifier.size(16.dp))
            }
            Spacer(Modifier.height(12.dp))
            Text(stringResource(if (isNewVault) Res.string.unlock_create_master_password else Res.string.unlock_enter_master_password), style = MaterialTheme.typography.bodyMedium)
            if (isNewVault) {
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(Res.string.unlock_no_recovery_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
            if (!isNewVault) {
                Spacer(Modifier.height(4.dp))
                val days = getPasswordExpiryDays(db)
                val dayPart = if (days == 1) stringResource(Res.string.unlock_master_password_required_every_day) else stringResource(Res.string.unlock_master_password_required_every_days, days)
                val hourPart = if (BiometricVaultKeyStore.isAvailable(activity)) {
                    val hours = getBiometricExpiryHours(db)
                    if (hours == 1) stringResource(Res.string.unlock_fingerprint_accepted_every_hour) else stringResource(Res.string.unlock_fingerprint_accepted_every_hours, hours)
                } else ""
                Text(
                    dayPart + hourPart,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }

            if (showBiometric) {
                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = ::triggerBiometric,
                    enabled = !isBioLoading,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.Fingerprint, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (isBioLoading) stringResource(Res.string.unlock_verifying) else stringResource(Res.string.unlock_with_fingerprint))
                }
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(Modifier.weight(1f))
                    Text(stringResource(Res.string.common_or), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp))
                    HorizontalDivider(Modifier.weight(1f))
                }
            }

            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = password,
                onValueChange = { password = it; error = null },
                label = { Text(stringResource(Res.string.field_master_password)) },
                visualTransformation = if (passwordRevealed) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { passwordRevealed = !passwordRevealed }) {
                        Icon(
                            if (passwordRevealed) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            contentDescription = stringResource(Res.string.common_toggle_visibility_cd),
                        )
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (isNewVault) {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = { confirmPassword = it; error = null },
                    label = { Text(stringResource(Res.string.field_confirm_password)) },
                    visualTransformation = if (confirmPasswordRevealed) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { confirmPasswordRevealed = !confirmPasswordRevealed }) {
                            Icon(
                                if (confirmPasswordRevealed) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = stringResource(Res.string.common_toggle_visibility_cd),
                            )
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            error?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(16.dp))
            if (showBiometric) {
                OutlinedButton(onClick = ::submit, modifier = Modifier.fillMaxWidth()) {
                    Text(if (isNewVault) stringResource(Res.string.unlock_create_vault_button) else stringResource(Res.string.common_unlock))
                }
            } else {
                Button(onClick = ::submit, modifier = Modifier.fillMaxWidth()) {
                    Text(if (isNewVault) stringResource(Res.string.unlock_create_vault_button) else stringResource(Res.string.common_unlock))
                }
            }
        }
    }

    if (showVaultPicker) {
        QuickSwitchVaultDialog(
            context = androidx.compose.ui.platform.LocalContext.current,
            activeVault = activeVault,
            onDismiss = { showVaultPicker = false },
            onSwitch = { vault -> showVaultPicker = false; onSwitchVault(vault) },
        )
    }
}

/** Lock-screen vault picker — matches Swift's LockedVaultPickerView: pick a different vault to
 * unlock, or create a fresh one, without needing this vault's own master password first. No
 * rename/delete here (that's [VaultManagerDialog], reachable once unlocked) — a locked screen
 * should only let you pick or create, not manage. */
@Composable
private fun QuickSwitchVaultDialog(
    context: Context,
    activeVault: VaultRecord,
    onDismiss: () -> Unit,
    onSwitch: (VaultRecord) -> Unit,
) {
    var vaults by remember { mutableStateOf(VaultRegistry.loadVaults(context)) }
    var showCreate by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (showCreate) stringResource(Res.string.vault_new_title) else stringResource(Res.string.vault_switch_title)) },
        text = {
            if (showCreate) {
                Column {
                    OutlinedTextField(
                        value = newName, onValueChange = { newName = it },
                        label = { Text(stringResource(Res.string.field_vault_name)) }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(Res.string.vault_separate_file_note),
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Column {
                    val currentText = stringResource(Res.string.vault_current_cd)
                    vaults.forEach { vault ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable(enabled = vault.id != activeVault.id) { onSwitch(vault) }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(vault.name, style = MaterialTheme.typography.bodyLarge)
                                Text(vault.filename, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (vault.id == activeVault.id) {
                                Icon(Icons.Filled.Check, contentDescription = currentText, tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                        HorizontalDivider()
                    }
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = { showCreate = true; newName = "" }) {
                        Icon(Icons.Filled.AddCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(Res.string.vault_create_new))
                    }
                }
            }
        },
        confirmButton = {
            if (showCreate) {
                TextButton(
                    enabled = newName.isNotBlank(),
                    onClick = {
                        val vault = VaultRegistry.createVault(context, newName.trim())
                        onSwitch(vault)
                    },
                ) { Text(stringResource(Res.string.common_create)) }
            }
        },
        dismissButton = {
            TextButton(onClick = { if (showCreate) showCreate = false else onDismiss() }) {
                Text(if (showCreate) stringResource(Res.string.common_cancel) else stringResource(Res.string.common_close))
            }
        },
    )
}

/** Which full-screen destination is currently pushed, mirroring the Swift app's push navigation. */
private sealed class VaultRoute {
    data object List : VaultRoute()
    data class Detail(val id: UUID) : VaultRoute()
    data object New : VaultRoute()
    data object Settings : VaultRoute()
    data object ActivityLog : VaultRoute()
    data object Sync : VaultRoute()
    data object PasswordHealth : VaultRoute()
    data object Backup : VaultRoute()
    data object DataProtection : VaultRoute()
}

/** Port of desktopApp's SortAndFilter.kt SortOption — same four options, same default.
 * `labelRes` is a plain [org.jetbrains.compose.resources.StringResource] descriptor, not a
 * resolved string — referencing one doesn't need composition, only resolving it via
 * `stringResource(option.labelRes)` at a UI call site does. */
private enum class SortOption(val labelRes: org.jetbrains.compose.resources.StringResource) {
    NAME_ASC(Res.string.sort_name_asc), NAME_DESC(Res.string.sort_name_desc),
    UPDATED_ASC(Res.string.sort_updated_asc), UPDATED_DESC(Res.string.sort_updated_desc);

    fun comparator(): Comparator<Entry> = when (this) {
        NAME_ASC -> compareBy { it.name.lowercase() }
        NAME_DESC -> compareByDescending { it.name.lowercase() }
        UPDATED_ASC -> compareBy { it.updatedAt }
        UPDATED_DESC -> compareByDescending { it.updatedAt }
    }
}

/** Port of desktopApp's EntryTypeFilter, now including FAVORITES and BIN (desktop has both) plus
 * DUPLICATES (not on desktop yet — added here per direct request, 2026-09-04). DUPLICATES.matches
 * always returns false since duplicate membership needs the whole entries list, not just one
 * entry — VaultScreen's displayedEntries computes it separately via [DuplicateDetector]. */
private enum class EntryTypeFilter(val labelRes: org.jetbrains.compose.resources.StringResource, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    ALL(Res.string.filter_all, Icons.Filled.GridView),
    FAVORITES(Res.string.filter_favorites, Icons.Filled.Star),
    LOGINS(Res.string.filter_login, Icons.Filled.Key),
    CARDS(Res.string.filter_cards, Icons.Filled.CreditCard),
    TOTP(Res.string.filter_totp, Icons.Filled.LockClock),
    DUPLICATES(Res.string.filter_duplicates, Icons.Filled.Layers),
    BIN(Res.string.filter_bin, Icons.Filled.Delete);

    fun matches(entry: Entry): Boolean = when (this) {
        ALL -> true
        FAVORITES -> entry.isFavorite
        LOGINS -> entry.entryType == EntryType.LOGIN
        CARDS -> entry.entryType == EntryType.CARD
        TOTP -> !entry.encryptedTOTPSecret.isNullOrBlank()
        DUPLICATES -> false
        BIN -> entry.deletedAt != null
    }
}

/** Port of desktopApp's SearchScope — which entry field(s) the search text is matched against. */
private enum class SearchScope(val labelRes: org.jetbrains.compose.resources.StringResource) {
    ALL_FIELDS(Res.string.search_scope_all_fields), NAME(Res.string.search_scope_name),
    USERNAME(Res.string.search_scope_username), URL(Res.string.search_scope_url);

    fun matches(entry: Entry, query: String): Boolean = when (this) {
        ALL_FIELDS -> entry.name.lowercase().contains(query) || (entry.username?.lowercase()?.contains(query) == true) || entry.websites.any { it.lowercase().contains(query) }
        NAME -> entry.name.lowercase().contains(query)
        USERNAME -> entry.username?.lowercase()?.contains(query) == true
        URL -> entry.websites.any { it.lowercase().contains(query) }
    }
}

@Composable
private fun VaultScreen(
    db: VaultDatabase,
    dek: ByteArray,
    activeVault: VaultRecord,
    onSwitchVault: (VaultRecord) -> Unit,
    onDeleteActiveVault: () -> Unit,
    onLanguageChanged: (String) -> Unit,
    onLock: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val vaultScreenScope = rememberCoroutineScope()
    // Includes soft-deleted (Bin) entries — the active/Bin split happens in displayedEntries
    // below, matching desktopApp's own VaultScreen (`typeFilter == BIN || it.deletedAt == null`).
    var entries by remember { mutableStateOf(db.fetchAllEntries()) }
    fun refresh() { entries = db.fetchAllEntries() }

    var route by remember { mutableStateOf<VaultRoute>(VaultRoute.List) }
    var showChangePassword by remember { mutableStateOf(false) }
    var showVaultManager by remember { mutableStateOf(false) }
    val securityLogger = remember { fr.tducray.mypwdtool.security.SecurityEventLogger(db, dek) }

    // One live SyncManager per unlocked session, matching desktopApp's Main.kt pattern exactly
    // (construct once right after unlock, auto-start its poll loop if already joined, wire
    // onVaultChanged to refresh the list). Previously Android only ever built a SyncManager
    // inside the Join-a-group button's own click handler — so once already joined, no engine
    // ever ran again after an app restart, and even while it did run, nothing told the UI a
    // background poll had written new rows: entries/deletes only became visible on the next full
    // VaultScreen recomposition (i.e. an app restart), matching every symptom reported live
    // (2026-09-04): sync only "arriving after restart", a second entry never showing up, and
    // deletes never appearing to take effect.
    val faviconService = remember { fr.tducray.mypwdtool.favicon.FaviconService(db) }
    val syncStore = remember { SyncStore(db, dek) }
    // Only the production flavor ever needs a real purchase flow — the beta flavor's free
    // tester-only group creation (canCreateGroup()) never reads billingManager at all, so it's
    // left null there rather than spinning up a Play Billing connection for nothing.
    // Mirrors syncStore.isSyncPurchased into real Compose State (same reasoning as
    // isSyncConfigured just below) so CreateGroupScreen's paywall transitions to the create-group
    // form the moment a purchase is confirmed, instead of only on the next unrelated recomposition.
    var isSyncPurchased by remember { mutableStateOf(syncStore.isSyncPurchased) }
    val billingManager = remember {
        if (BuildConfig.FLAVOR == "beta") null
        else BillingManager(context, onEntitlementChanged = { purchased -> syncStore.isSyncPurchased = purchased; isSyncPurchased = purchased })
    }
    DisposableEffect(Unit) {
        billingManager?.startConnection()
        onDispose { billingManager?.endConnection() }
    }
    // Mirrored into actual Compose state (not just read once) so the toolbar's cloud icon
    // updates immediately when a background sync event changes it (e.g. being revoked by another
    // device), instead of only on the next unrelated recomposition — matches desktopApp's own
    // isSyncConfigured mirroring in Main.kt.
    var isSyncConfigured by remember { mutableStateOf(syncStore.isConfigured) }
    fun refreshSyncConfigured() { isSyncConfigured = syncStore.isConfigured }
    val syncManager = remember {
        SyncManager(
            db, syncStore, dek, platform = "Android", clientVersion = APP_VERSION,
            securityLogger = securityLogger,
            onVaultChanged = { refresh(); refreshSyncConfigured() },
            onSelfRevoked = {
                // Matches Swift's performSelfRevocation clearing the biometric key alongside the
                // vault wipe — otherwise a revoked device's stored fingerprint key would still
                // decrypt to the just-deleted (now stale) DEK bytes.
                db.vaultId?.let { BiometricVaultKeyStore.clear(context, it.toString()) }
                onLock()
            },
        ).also { if (syncStore.isConfigured) it.startEngine() }
    }
    val passwordHealthController = remember { PasswordHealthController(db, dek) }
    DisposableEffect(Unit) { onDispose { syncManager.stopEngine(); passwordHealthController.dispose() } }

    fun purgeBin() {
        fr.tducray.mypwdtool.vault.BinPurger.purgeExpiredEntries(db, syncManager, securityLogger)
        refresh()
    }
    LaunchedEffect(Unit) { purgeBin() }
    // Mirrors the real-world case this same canCreateGroup() check will handle once Play Billing
    // exists: a device that created a group loses its entitlement (subscription lapses, or here,
    // the beta build's hardcoded window closes) → leave the group, non-destructively (leaveGroup,
    // not performSelfRevocation — no vault wipe, just disconnect).
    LaunchedEffect(Unit) {
        if (syncStore.createdByThisDevice && !canCreateGroup(syncStore)) {
            try {
                syncManager.leaveGroup()
                securityLogger.log(fr.tducray.mypwdtool.security.SecurityEventType.SYNC_GROUP_CREATION_EXPIRED)
            } catch (e: fr.tducray.mypwdtool.sync.SyncError.LeaveRequiresConnection) {
                // Offline right now — leaveGroup() itself already queued a same-session retry
                // (see its own doc comment); if that doesn't land before the app quits, this
                // check just runs again on next launch. Not logged as expired until it actually
                // leaves.
            } catch (e: fr.tducray.mypwdtool.sync.SyncError.DisableRequiresConnection) {
                // Relay deregistration failed (offline/transient) — same as above, this check
                // just runs again next launch until it actually succeeds.
            }
        }
    }

    // Battery/network discipline matching the iOS client's explicit choice (2026-09-04, confirmed
    // by reading mypwdtoolApp.swift's scenePhase handler): iOS stops the engine on `.background`
    // (iOS only — macOS keeps polling, no OS battery restriction there) and on `.active` calls
    // both SyncManager.resumeIfNeeded() and BinPurger.purgeExpiredEntries() again — not just once
    // per unlock. Mirrored exactly here: stop on ON_STOP, and on ON_START resume the poll loop
    // (which polls immediately on entry, same "poll again on appear" behavior as iOS) and re-run
    // the Bin purge.
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, syncManager) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> syncManager.stopEngine()
                // Also re-verifies the Play Billing entitlement on every resume, not just once at
                // BillingManager's construction — otherwise a subscription cancelled/lapsed while
                // the app was already running (or between one launch and the next, if the
                // one-time startConnection() query raced app backgrounding) leaves
                // syncStore.isSyncPurchased stuck at its last cached value indefinitely, letting
                // canCreateGroup() keep returning true for a device that's no longer entitled.
                androidx.lifecycle.Lifecycle.Event.ON_START -> { syncManager.resumeIfNeeded(); purgeBin(); billingManager?.queryExistingPurchases() }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var query by remember { mutableStateOf("") }
    var searchScope by remember { mutableStateOf(SearchScope.ALL_FIELDS) }
    var typeFilter by remember { mutableStateOf(EntryTypeFilter.ALL) }
    var sortOption by remember { mutableStateOf(SortOption.NAME_ASC) }
    // Hoisted up here (VaultScreen's own body, not EntryListScreen's) so it survives navigating
    // to VaultRoute.Detail and back — EntryListScreen (and its LazyColumn) is entirely removed
    // from composition while a detail screen is showing, so a LazyListState created by an
    // unhoisted `rememberLazyListState()` inside EntryListScreen would be torn down and recreated
    // from scratch on every return, resetting scroll to the top. On an 800+ entry vault this
    // meant losing your place in the list every single time you opened and closed an entry.
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    // Computed once here (off the main thread) and shared by both the filter-menu badge count
    // and displayedEntries below, instead of each running its own separate O(n²)
    // DuplicateDetector scan. produceState's block runs in a coroutine, so `entries` changing
    // (edit, sync, import) no longer risks a synchronous scan blocking a composition/recomposition
    // pass on a large vault — only the final `duplicateGroups`/`duplicateIds` write triggers
    // recomposition, and that stays cheap (a Set/Int, not the scan itself).
    val duplicateGroups by produceState(initialValue = emptyList<DuplicateDetector.DuplicateGroup>(), entries) {
        value = withContext(Dispatchers.Default) { DuplicateDetector.detect(entries.filter { it.deletedAt == null }) }
    }
    val duplicateIds = remember(duplicateGroups) { duplicateGroups.flatMap { it.entries }.map { it.id }.toSet() }
    val duplicateCount = remember(duplicateGroups) { duplicateGroups.sumOf { it.entries.size } }
    val displayedEntries = remember(entries, query, searchScope, typeFilter, sortOption, duplicateIds) {
        val q = query.trim().lowercase()
        entries
            .filter { typeFilter == EntryTypeFilter.BIN || it.deletedAt == null }
            .filter { if (typeFilter == EntryTypeFilter.DUPLICATES) it.id in duplicateIds else typeFilter.matches(it) }
            .filter { q.isEmpty() || searchScope.matches(it, q) }
            .sortedWith(sortOption.comparator())
    }

    when (val current = route) {
        is VaultRoute.List -> EntryListScreen(
            entries = displayedEntries,
            allEntries = entries,
            duplicateCount = duplicateCount,
            listState = listState,
            faviconService = faviconService,
            query = query, onQueryChange = { query = it },
            searchScope = searchScope, onSearchScopeChange = { searchScope = it },
            typeFilter = typeFilter, onTypeFilterChange = { typeFilter = it },
            sortOption = sortOption, onSortChange = { sortOption = it },
            onEntryClick = { route = VaultRoute.Detail(it) },
            onAdd = { route = VaultRoute.New },
            onSettings = { route = VaultRoute.Settings },
            onOpenVaults = { showVaultManager = true },
            onOpenSync = { route = VaultRoute.Sync },
            isSyncConfigured = isSyncConfigured,
            vaultName = activeVault.name,
        )
        is VaultRoute.Detail -> {
            val entry = entries.firstOrNull { it.id == current.id }
            if (entry == null) {
                route = VaultRoute.List
            } else {
                EntryFormScreen(
                    db = db, dek = dek, existing = entry, activeVault = activeVault, securityLogger = securityLogger, syncManager = syncManager,
                    faviconService = faviconService,
                    onBack = { route = VaultRoute.List },
                    onSaved = { refresh(); route = VaultRoute.List },
                    onDeleted = { refresh(); route = VaultRoute.List },
                )
            }
        }
        is VaultRoute.New -> EntryFormScreen(
            db = db, dek = dek, existing = null, activeVault = activeVault, securityLogger = securityLogger, syncManager = syncManager,
            faviconService = faviconService,
            onBack = { route = VaultRoute.List },
            onSaved = { refresh(); route = VaultRoute.List },
            onDeleted = {},
        )
        is VaultRoute.Settings -> SettingsScreen(
            db = db,
            onBack = { route = VaultRoute.List },
            onLock = onLock,
            onShowActivityLog = { route = VaultRoute.ActivityLog },
            onShowSync = { route = VaultRoute.Sync },
            onShowPasswordHealth = { route = VaultRoute.PasswordHealth },
            onShowBackup = { route = VaultRoute.Backup },
            onShowDataProtection = { route = VaultRoute.DataProtection },
            onChangePassword = { showChangePassword = true },
            onLanguageChanged = onLanguageChanged,
        )
        is VaultRoute.ActivityLog -> ActivityLogScreen(db = db, dek = dek, onBack = { route = VaultRoute.Settings })
        is VaultRoute.DataProtection -> DataProtectionScreen(
            isSyncConfigured = isSyncConfigured,
            deviceCount = if (isSyncConfigured) syncStore.peers.size + 1 else 1,
            onBack = { route = VaultRoute.Settings },
        )
        is VaultRoute.Sync -> SyncScreen(
            syncStore = syncStore, syncManager = syncManager, billingManager = billingManager, isSyncPurchased = isSyncPurchased,
            onBack = { refreshSyncConfigured(); route = VaultRoute.List },
        )
        is VaultRoute.PasswordHealth -> PasswordHealthScreen(
            db = db, dek = dek, controller = passwordHealthController,
            onSelectEntry = { route = VaultRoute.Detail(it) },
            onBack = { route = VaultRoute.Settings },
        )
        is VaultRoute.Backup -> BackupScreen(
            db = db, dek = dek, syncManager = syncManager, securityLogger = securityLogger,
            onImported = { refresh() },
            onBack = { route = VaultRoute.Settings },
        )
    }

    if (showChangePassword) {
        ChangeMasterPasswordDialog(db = db, dek = dek, securityLogger = securityLogger, onDismiss = { showChangePassword = false })
    }

    if (showVaultManager) {
        VaultManagerDialog(
            context = context,
            activeVault = activeVault,
            isActiveVaultSyncConfigured = isSyncConfigured,
            onSwitchVault = { vault -> showVaultManager = false; onSwitchVault(vault) },
            // Leaving the sync group (if configured) needs the live syncManager/syncStore for
            // THIS vault, which is only available while it's still open — done here, before
            // handing off to onDeleteActiveVault, which closes that same db as its first step.
            onDeleteActiveVault = {
                showVaultManager = false
                vaultScreenScope.launch {
                    if (syncStore.isConfigured) {
                        try { syncManager.leaveGroup() } catch (e: Exception) { /* best-effort, matches leaveGroup()'s own internal fallbacks */ }
                    }
                    onDeleteActiveVault()
                }
            },
            onDismiss = { showVaultManager = false },
        )
    }
}

/** Full vault management — switch/rename/delete any vault, create a new one. Matches Swift's
 * VaultManagerView, reachable once unlocked (the toolbar's vault-switcher icon) — the lock
 * screen only gets the simpler [QuickSwitchVaultDialog] (switch/create only, no rename/delete). */
@Composable
private fun VaultManagerDialog(
    context: Context,
    activeVault: VaultRecord,
    isActiveVaultSyncConfigured: Boolean,
    onSwitchVault: (VaultRecord) -> Unit,
    onDeleteActiveVault: () -> Unit,
    onDismiss: () -> Unit,
) {
    var vaults by remember { mutableStateOf(VaultRegistry.loadVaults(context)) }
    var showCreate by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var vaultToRename by remember { mutableStateOf<VaultRecord?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var vaultToDelete by remember { mutableStateOf<VaultRecord?>(null) }
    // Second, harder confirmation for force-deleting a *non-active* vault — the one whose sync
    // peers (if any) won't be notified, since we don't have its DEK to even check. Not needed
    // for the active vault: that path leaves the sync group properly first (see
    // VaultScreen.onDeleteActiveVault), so there's nothing silently skipped to double-warn about.
    var vaultToForceDeleteConfirm by remember { mutableStateOf<VaultRecord?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var menuForVault by remember { mutableStateOf<VaultRecord?>(null) }

    fun refresh() { vaults = VaultRegistry.loadVaults(context) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (showCreate) stringResource(Res.string.vault_new_title) else stringResource(Res.string.vault_manager_title)) },
        text = {
            if (showCreate) {
                Column {
                    OutlinedTextField(
                        value = newName, onValueChange = { newName = it },
                        label = { Text(stringResource(Res.string.field_vault_name)) }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(Res.string.vault_separate_file_note),
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Column {
                    val activeBadgeText = stringResource(Res.string.vault_active_badge)
                    val syncAttentionText = stringResource(Res.string.vault_sync_attention)
                    val staleIds = remember(vaults, activeVault.id) { VaultRegistry.staleVaultIds(vaults, activeVault.id) }
                    val moreOptionsTemplate = stringResource(Res.string.vault_more_options_cd)
                    val switchToThisText = stringResource(Res.string.vault_switch_to_this)
                    val renameEllipsisText = stringResource(Res.string.vault_rename_ellipsis)
                    val deleteEllipsisText = stringResource(Res.string.vault_delete_ellipsis)
                    val forceDeleteEllipsisText = stringResource(Res.string.vault_force_delete_ellipsis)
                    vaults.forEach { vault ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(vault.name, style = MaterialTheme.typography.bodyLarge)
                                    if (vault.id == activeVault.id) {
                                        Spacer(Modifier.width(6.dp))
                                        Box(
                                            Modifier.clip(RoundedCornerShape(4.dp))
                                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f))
                                                .padding(horizontal = 5.dp, vertical = 1.dp),
                                        ) {
                                            Text(activeBadgeText, fontSize = 10.sp, color = MaterialTheme.colorScheme.primary)
                                        }
                                    }
                                    if (vault.id in staleIds) {
                                        Spacer(Modifier.width(6.dp))
                                        Box(
                                            Modifier.clip(RoundedCornerShape(4.dp))
                                                .background(MaterialTheme.colorScheme.error.copy(alpha = 0.12f))
                                                .padding(horizontal = 5.dp, vertical = 1.dp),
                                        ) {
                                            Text(syncAttentionText, fontSize = 10.sp, color = MaterialTheme.colorScheme.error)
                                        }
                                    }
                                }
                                Text(vault.filename, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Box {
                                IconButton(onClick = { menuForVault = vault }) {
                                    Icon(Icons.Filled.MoreVert, contentDescription = moreOptionsTemplate.format(vault.name))
                                }
                                DropdownMenu(expanded = menuForVault?.id == vault.id, onDismissRequest = { menuForVault = null }) {
                                    if (vault.id != activeVault.id) {
                                        DropdownMenuItem(
                                            text = { Text(switchToThisText) },
                                            leadingIcon = { Icon(Icons.Filled.ArrowForward, contentDescription = null) },
                                            onClick = { menuForVault = null; onSwitchVault(vault) },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(renameEllipsisText) },
                                        leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                                        onClick = { menuForVault = null; vaultToRename = vault; renameDraft = vault.name },
                                    )
                                    // The active vault can be deleted cleanly (it's open, so it
                                    // can properly leave any sync group first — see
                                    // onDeleteActiveVault) and calls it "Delete". Any other vault
                                    // is "Force delete": its DEK isn't available to leave its
                                    // sync group properly, so that path warns harder and asks
                                    // twice — see the two dialogs below.
                                    DropdownMenuItem(
                                        text = { Text(if (vault.id == activeVault.id) deleteEllipsisText else forceDeleteEllipsisText, color = MaterialTheme.colorScheme.error) },
                                        leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                                        enabled = vaults.size > 1,
                                        onClick = { menuForVault = null; vaultToDelete = vault },
                                    )
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = {
            if (showCreate) {
                TextButton(
                    enabled = newName.isNotBlank(),
                    onClick = {
                        val vault = VaultRegistry.createVault(context, newName.trim())
                        onSwitchVault(vault)
                    },
                ) { Text(stringResource(Res.string.common_create)) }
            } else {
                Button(onClick = { showCreate = true; newName = "" }) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(Res.string.vault_new_button))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = { if (showCreate) showCreate = false else onDismiss() }) {
                Text(if (showCreate) stringResource(Res.string.common_cancel) else stringResource(Res.string.common_close))
            }
        },
    )

    vaultToRename?.let { vault ->
        AlertDialog(
            onDismissRequest = { vaultToRename = null },
            title = { Text(stringResource(Res.string.vault_rename_title)) },
            text = {
                OutlinedTextField(
                    value = renameDraft, onValueChange = { renameDraft = it },
                    label = { Text(stringResource(Res.string.field_vault_name)) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = renameDraft.isNotBlank(),
                    onClick = {
                        VaultRegistry.renameVault(context, vault, renameDraft.trim())
                        refresh()
                        vaultToRename = null
                    },
                ) { Text(stringResource(Res.string.common_save)) }
            },
            dismissButton = { TextButton(onClick = { vaultToRename = null }) { Text(stringResource(Res.string.common_cancel)) } },
        )
    }

    vaultToDelete?.let { vault ->
        val isActive = vault.id == activeVault.id
        AlertDialog(
            onDismissRequest = { vaultToDelete = null },
            title = { Text(stringResource(if (isActive) Res.string.vault_delete_title else Res.string.vault_force_delete_title, vault.name)) },
            text = {
                Text(
                    if (isActive) {
                        // We actually know whether this vault is configured for sync (it's the
                        // open one) — no need to hedge with "if" the way the force-delete path
                        // below has to for a vault we can't check.
                        stringResource(Res.string.vault_delete_body_active) +
                            (if (isActiveVaultSyncConfigured) stringResource(Res.string.vault_delete_body_active_sync_suffix) else "")
                    } else {
                        stringResource(Res.string.vault_force_delete_body)
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = {
                TextButton(
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        vaultToDelete = null
                        if (isActive) {
                            onDeleteActiveVault()
                        } else {
                            // A harder second confirmation for a non-active ("force") delete —
                            // see vaultToForceDeleteConfirm's own doc comment for why this one
                            // gets an extra step the active-vault path doesn't need.
                            vaultToForceDeleteConfirm = vault
                        }
                    },
                ) { Text(if (isActive) stringResource(Res.string.common_delete) else stringResource(Res.string.vault_force_delete_button)) }
            },
            dismissButton = { TextButton(onClick = { vaultToDelete = null }) { Text(stringResource(Res.string.common_cancel)) } },
        )
    }

    vaultToForceDeleteConfirm?.let { vault ->
        AlertDialog(
            onDismissRequest = { vaultToForceDeleteConfirm = null },
            title = { Text(stringResource(Res.string.vault_really_sure_title)) },
            confirmButton = {
                TextButton(
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        try {
                            VaultRegistry.deleteVault(context, vault)
                            refresh()
                        } catch (e: VaultRegistry.CannotDeleteLastVaultException) {
                            errorMessage = e.message
                        }
                        vaultToForceDeleteConfirm = null
                    },
                ) { Text(stringResource(Res.string.vault_confirm_force_delete)) }
            },
            dismissButton = { TextButton(onClick = { vaultToForceDeleteConfirm = null }) { Text(stringResource(Res.string.common_cancel)) } },
        )
    }

    errorMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { errorMessage = null },
            title = { Text(stringResource(Res.string.common_error)) },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { errorMessage = null }) { Text(stringResource(Res.string.common_ok)) } },
        )
    }
}

@Composable
private fun EntryListScreen(
    entries: List<Entry>,
    allEntries: List<Entry>,
    duplicateCount: Int,
    listState: androidx.compose.foundation.lazy.LazyListState,
    faviconService: fr.tducray.mypwdtool.favicon.FaviconService,
    query: String, onQueryChange: (String) -> Unit,
    searchScope: SearchScope, onSearchScopeChange: (SearchScope) -> Unit,
    typeFilter: EntryTypeFilter, onTypeFilterChange: (EntryTypeFilter) -> Unit,
    sortOption: SortOption, onSortChange: (SortOption) -> Unit,
    onEntryClick: (UUID) -> Unit, onAdd: () -> Unit, onSettings: () -> Unit,
    onOpenVaults: () -> Unit, onOpenSync: () -> Unit, isSyncConfigured: Boolean,
    vaultName: String,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val hasStaleVaults = remember(vaultName) {
        VaultRegistry.staleVaultIds(VaultRegistry.loadVaults(ctx), VaultRegistry.activeVaultId(ctx)).isNotEmpty()
    }
    Scaffold(
        topBar = {
            TopAppBar(
                // Matches Swift's window title = active vault name — the closest Android
                // equivalent, since there's no OS-level window chrome to put it in here.
                title = { Text(vaultName, fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = onOpenVaults) {
                        Box {
                            Icon(Icons.Filled.UnfoldMore, contentDescription = stringResource(Res.string.switch_vault_cd))
                            if (hasStaleVaults) {
                                Box(
                                    Modifier.align(Alignment.TopEnd).size(8.dp).clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.error),
                                )
                            }
                        }
                    }
                    IconButton(onClick = onOpenSync) {
                        Icon(
                            if (isSyncConfigured) Icons.Filled.Cloud else Icons.Filled.CloudOff,
                            contentDescription = stringResource(if (isSyncConfigured) Res.string.sync_active_cd else Res.string.sync_not_configured_cd),
                        )
                    }
                    IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, contentDescription = stringResource(Res.string.common_settings)) }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = onAdd) { Icon(Icons.Filled.Add, contentDescription = stringResource(Res.string.add_entry_cd)) }
        },
    ) { padding ->
        // A visible gap (app background showing through) between the header pane and the list,
        // rather than the list sitting flush under the title/settings row.
        Column(Modifier.fillMaxSize().padding(padding).background(MaterialTheme.colorScheme.background)) {
            Spacer(Modifier.height(12.dp))

            var showAdvancedSearch by rememberSaveable { mutableStateOf(false) }
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                TextField(
                    value = query, onValueChange = onQueryChange,
                    placeholder = { Text(stringResource(Res.string.search_placeholder)) },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                        focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                        unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                    ),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(4.dp))
                IconButton(onClick = { showAdvancedSearch = !showAdvancedSearch }) {
                    Icon(
                        Icons.Filled.FilterList, contentDescription = stringResource(Res.string.advanced_search_cd),
                        tint = if (showAdvancedSearch) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                SortMenuButton(sortOption, onSortChange)
                TypeFilterMenuButton(typeFilter, allEntries, duplicateCount, onTypeFilterChange)
            }
            if (showAdvancedSearch) {
                Spacer(Modifier.height(6.dp))
                SearchScopeChipsRow(searchScope, onSearchScopeChange)
            }
            Spacer(Modifier.height(8.dp))

            if (entries.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(if (allEntries.isEmpty()) Res.string.no_entries_yet else Res.string.no_entries_match),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
                    LazyColumn(Modifier.fillMaxSize(), state = listState) {
                        items(entries, key = { it.id }) { entry ->
                            ListItem(
                                headlineContent = { Text(entry.name, fontWeight = FontWeight.Bold) },
                                supportingContent = entry.username?.let { { Text(it) } },
                                leadingContent = {
                                    EntryIcon(
                                        entryType = entry.entryType, size = 32.dp,
                                        domain = entry.website?.let { fr.tducray.mypwdtool.favicon.extractDomain(it) },
                                        faviconService = faviconService,
                                    )
                                },
                                trailingContent = if (entry.isFavorite) {
                                    { Icon(Icons.Filled.Star, contentDescription = null, tint = androidx.compose.ui.graphics.Color(0xFFFFC107)) }
                                } else null,
                                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
                                modifier = Modifier.clickable { onEntryClick(entry.id) },
                            )
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SortMenuButton(current: SortOption, onChange: (SortOption) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) { Icon(Icons.Filled.SwapVert, contentDescription = stringResource(Res.string.common_sort)) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            SortOption.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(stringResource(option.labelRes)) },
                    leadingIcon = if (option == current) { { Icon(Icons.Filled.Check, contentDescription = null) } } else null,
                    onClick = { onChange(option); expanded = false },
                )
            }
        }
    }
}

@Composable
private fun TypeFilterMenuButton(current: EntryTypeFilter, entries: List<Entry>, duplicateCount: Int, onChange: (EntryTypeFilter) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    // duplicateCount is computed once by the caller (VaultScreen), off the main thread — see its
    // produceState comment. Everything else here is still cheap (linear filters/counts over the
    // vault), so it stays a plain remember, but it must live here in the button's own body (not
    // inside DropdownMenu's content lambda below) — that lambda only composes while `expanded` is
    // true, so closing the menu tears down that subtree and a `remember` placed inside it has
    // nothing to compare against on the next open, recomputing from scratch every single tap.
    // Found live 2026-09-17 (reported as "the filters button is really slow on big vaults").
    val activeEntries = remember(entries) { entries.filter { it.deletedAt == null } }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(current.icon, contentDescription = stringResource(Res.string.common_filter), tint = if (current == EntryTypeFilter.ALL) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            EntryTypeFilter.entries.forEach { filter ->
                val count = when (filter) {
                    EntryTypeFilter.BIN -> entries.count { it.deletedAt != null }
                    EntryTypeFilter.DUPLICATES -> duplicateCount
                    else -> activeEntries.count { filter.matches(it) }
                }
                DropdownMenuItem(
                    text = { val label = stringResource(filter.labelRes); Text(if (count > 0) "$label  ($count)" else label) },
                    leadingIcon = { Icon(filter.icon, contentDescription = null) },
                    // A category with nothing in it was just as clickable as a populated one,
                    // which is exactly what confused a first-time user into thinking the filter
                    // button was broken (feedback 2026-12). "All" stays enabled even at 0.
                    enabled = count > 0 || filter == EntryTypeFilter.ALL,
                    onClick = { onChange(filter); expanded = false },
                )
            }
        }
    }
}

@Composable
private fun SearchScopeChipsRow(current: SearchScope, onChange: (SearchScope) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        SearchScope.entries.forEachIndexed { index, scope ->
            val isSelected = scope == current
            Box(
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface)
                    .clickable { onChange(scope) }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text(
                    stringResource(scope.labelRes),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isSelected) androidx.compose.ui.graphics.Color.White else MaterialTheme.colorScheme.onSurface,
                )
            }
            if (index != SearchScope.entries.lastIndex) Spacer(Modifier.width(6.dp))
        }
    }
}

/**
 * Full-screen entry form, used both for creation (existing == null, Cancel/Save top bar like the
 * Swift "New entry" sheet) and for viewing/editing (existing != null, back-arrow + Save-when-dirty
 * top bar, pushed from the list like the Swift detail screen) — the Swift app never splits view
 * and edit into separate screens, so this doesn't either.
 */
@Composable
private fun EntryFormScreen(db: VaultDatabase, dek: ByteArray, existing: Entry?, activeVault: VaultRecord, securityLogger: fr.tducray.mypwdtool.security.SecurityEventLogger, syncManager: SyncManager, faviconService: fr.tducray.mypwdtool.favicon.FaviconService, onBack: () -> Unit, onSaved: () -> Unit, onDeleted: () -> Unit) {
    val vaultId = db.vaultId?.toString() ?: "unknown-vault"
    val entryId = existing?.id ?: UUID.randomUUID()
    val clipboard = LocalClipboardManager.current
    fun dec(field: String, blob: String?): String =
        blob?.let { runCatching { CryptoManager.decrypt(it, dek, CryptoManager.aad(vaultId, entryId.toString(), field)) }.getOrNull() } ?: ""

    var entryType by remember { mutableStateOf(existing?.entryType ?: EntryType.LOGIN) }
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var username by remember { mutableStateOf(existing?.username ?: "") }
    var password by remember { mutableStateOf(dec("password", existing?.encryptedPassword)) }
    // Was `existing == null` — showed a brand-new entry's password unmasked by default (the
    // eye icon looked "un-struck" from the very first frame). Reported live 2026-09-15; every
    // other platform/field defaults to masked regardless of new-vs-existing.
    var passwordRevealed by remember { mutableStateOf(false) }
    var showPasswordGenerator by remember { mutableStateOf(false) }
    var website by remember { mutableStateOf(existing?.website ?: "") }
    var note by remember { mutableStateOf(dec("note", existing?.encryptedNote)) }
    var cardNumber by remember { mutableStateOf(dec("cardNumber", existing?.encryptedCardNumber)) }
    var cardExpiry by remember { mutableStateOf(dec("cardExpiry", existing?.encryptedCardExpiry)) }
    var cardCvv by remember { mutableStateOf(dec("cardCvv", existing?.encryptedCardCVV)) }
    var cardPin by remember { mutableStateOf(dec("cardPin", existing?.encryptedCardPin)) }
    // Same fix as passwordRevealed above — defaults masked regardless of new-vs-existing.
    var cardPinRevealed by remember { mutableStateOf(false) }
    var totpSecret by remember { mutableStateOf(dec("totpSecret", existing?.encryptedTOTPSecret)) }
    var isFavorite by remember(existing?.id) { mutableStateOf(existing?.isFavorite ?: false) }
    val isInBin = existing?.deletedAt != null
    var showConfirmDelete by remember { mutableStateOf(false) }
    var passwordHistory by remember(existing?.id) {
        mutableStateOf(
            existing?.let { e ->
                db.fetchPasswordHistory(e.id).mapNotNull { h ->
                    runCatching { CryptoManager.decrypt(h.encryptedPassword, dek, CryptoManager.aad(vaultId, e.id.toString(), "password")) }
                        .getOrNull()?.let { h.changedAt to it }
                }.sortedByDescending { it.first }
            } ?: emptyList()
        )
    }

    val isDirty = existing == null ||
        entryType != existing.entryType || name != existing.name || username != (existing.username ?: "") ||
        website != (existing.website ?: "") || password != dec("password", existing.encryptedPassword) ||
        note != dec("note", existing.encryptedNote) || cardNumber != dec("cardNumber", existing.encryptedCardNumber) ||
        cardExpiry != dec("cardExpiry", existing.encryptedCardExpiry) || cardCvv != dec("cardCvv", existing.encryptedCardCVV) ||
        cardPin != dec("cardPin", existing.encryptedCardPin) ||
        totpSecret != dec("totpSecret", existing.encryptedTOTPSecret) ||
        isFavorite != existing.isFavorite
    val canSave = name.isNotBlank() && isDirty

    fun enc(field: String, value: String): String? =
        value.takeIf { it.isNotEmpty() }?.let { CryptoManager.encrypt(it, dek, CryptoManager.aad(vaultId, entryId.toString(), field)) }

    fun save() {
        if (!canSave) return
        val now = java.time.Instant.now()
        val saved = if (existing == null) {
            Entry(
                id = entryId, name = name, username = username.ifBlank { null }, websites = listOfNotNull(website.ifBlank { null }),
                encryptedPassword = enc("password", password), encryptedNote = enc("note", note),
                encryptedCardNumber = enc("cardNumber", cardNumber), encryptedCardExpiry = enc("cardExpiry", cardExpiry), encryptedCardCVV = enc("cardCvv", cardCvv), encryptedCardPin = enc("cardPin", cardPin),
                encryptedTOTPSecret = enc("totpSecret", totpSecret),
                entryType = entryType, isFavorite = isFavorite, createdAt = now, updatedAt = now,
            ).also { db.insertEntry(it) }.also {
                securityLogger.log(fr.tducray.mypwdtool.security.SecurityEventType.ENTRY_CREATED, detail = name)
            }
        } else {
            // Archive the outgoing password into Password History before overwriting it — matches
            // desktopApp/Swift, skipped when the password didn't actually change.
            val oldEncryptedPassword = existing.encryptedPassword
            if (oldEncryptedPassword != null && dec("password", oldEncryptedPassword) != password) {
                db.insertPasswordHistory(fr.tducray.mypwdtool.vault.PasswordHistoryEntry(entryId = entryId, encryptedPassword = oldEncryptedPassword))
            }
            existing.copy(
                name = name, username = username.ifBlank { null }, websites = listOfNotNull(website.ifBlank { null }),
                encryptedPassword = enc("password", password), encryptedNote = enc("note", note),
                encryptedCardNumber = enc("cardNumber", cardNumber), encryptedCardExpiry = enc("cardExpiry", cardExpiry), encryptedCardCVV = enc("cardCvv", cardCvv), encryptedCardPin = enc("cardPin", cardPin),
                encryptedTOTPSecret = enc("totpSecret", totpSecret),
                entryType = entryType, isFavorite = isFavorite, updatedAt = now,
            ).also { db.updateEntry(it) }.also {
                securityLogger.log(fr.tducray.mypwdtool.security.SecurityEventType.ENTRY_UPDATED, detail = name)
                if (isFavorite && !existing.isFavorite) securityLogger.log(fr.tducray.mypwdtool.security.SecurityEventType.ENTRY_FAVORITED, detail = name)
                passwordHistory = db.fetchPasswordHistory(entryId).mapNotNull { h ->
                    runCatching { CryptoManager.decrypt(h.encryptedPassword, dek, CryptoManager.aad(vaultId, entryId.toString(), "password")) }
                        .getOrNull()?.let { h.changedAt to it }
                }.sortedByDescending { it.first }
            }
        }
        // Pushes this change out to other synced devices — previously missing entirely on
        // Android, so entries/edits made here never left the device except via the one-time
        // bulk sync at join time.
        syncManager.enqueueUpsert(saved)
        onSaved()
    }

    // Unlike desktopApp/Swift (which write it immediately), this just flips local state and goes
    // through the normal Save flow like every other field — an immediate write here bypassed
    // isDirty/canSave entirely (Save never lit up) and, since it wrote via `existing.copy(...)`
    // without calling onSaved()/refresh(), the list never picked up the change until something
    // else happened to refresh it — reported live as "favorite isn't saved" (it was, just never
    // reflected after leaving the entry, 2026-09-04).
    fun toggleFavorite() {
        if (existing == null) return
        isFavorite = !isFavorite
    }

    // Soft delete — reversible via restoreEntry, purged after BinPurger.RETENTION_DAYS.
    fun trashEntry() {
        if (existing == null) return
        val updated = existing.copy(deletedAt = java.time.Instant.now(), updatedAt = java.time.Instant.now())
        db.updateEntry(updated)
        syncManager.enqueueUpsert(updated)
        securityLogger.log(fr.tducray.mypwdtool.security.SecurityEventType.ENTRY_TRASHED, detail = existing.name)
        onDeleted()
    }

    fun restoreEntry() {
        if (existing == null) return
        val updated = existing.copy(deletedAt = null, updatedAt = java.time.Instant.now())
        db.updateEntry(updated)
        syncManager.enqueueUpsert(updated)
        securityLogger.log(fr.tducray.mypwdtool.security.SecurityEventType.ENTRY_RESTORED, detail = existing.name)
        onSaved()
    }

    // The real, irreversible removal — the user emptying an entry out of the Bin (BinPurger's
    // 30-day auto-purge uses the same db.deleteEntry + syncManager.enqueueDelete path directly).
    fun permanentlyDeleteEntry() {
        if (existing == null) return
        db.deleteEntry(existing.id)
        syncManager.enqueueDelete(existing.id)
        securityLogger.log(fr.tducray.mypwdtool.security.SecurityEventType.ENTRY_DELETED, detail = existing.name)
        onDeleted()
    }

    // Matches desktopApp's pendingSelectionChange guard — missing here entirely before
    // (2026-09-04): leaving an edited-but-unsaved entry via back/Cancel silently discarded it,
    // with no warning. Covers both the toolbar back arrow and the system back gesture/button.
    var showDiscardConfirm by remember { mutableStateOf(false) }
    fun requestBack() { if (isDirty) showDiscardConfirm = true else onBack() }
    androidx.activity.compose.BackHandler(enabled = isDirty) { showDiscardConfirm = true }

    val context = androidx.compose.ui.platform.LocalContext.current
    var showVaultTransfer by remember { mutableStateOf(false) }
    val otherVaults = remember { VaultRegistry.loadVaults(context).filter { it.id != activeVault.id } }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = ::requestBack) {
                        Icon(if (existing == null) Icons.Filled.Close else Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(if (existing == null) Res.string.common_cancel else Res.string.common_back))
                    }
                },
                title = { Text(if (existing == null) stringResource(Res.string.entry_new_title) else name.ifBlank { stringResource(Res.string.entry_default_title) }, fontWeight = if (existing == null) FontWeight.Normal else FontWeight.Bold) },
                actions = {
                    if (existing != null && !isInBin) {
                        IconButton(onClick = ::toggleFavorite) {
                            Icon(
                                if (isFavorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                                contentDescription = stringResource(Res.string.entry_favorite_cd),
                                tint = if (isFavorite) androidx.compose.ui.graphics.Color(0xFFFFC107) else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (existing != null && isInBin) {
                        IconButton(onClick = ::restoreEntry) {
                            Icon(Icons.Filled.RestoreFromTrash, contentDescription = stringResource(Res.string.entry_restore_cd))
                        }
                    }
                    if (existing != null) {
                        // Moving to Bin is reversible, so it acts immediately (no confirm) —
                        // matches desktopApp/Swift; only the irreversible permanent delete confirms.
                        IconButton(onClick = { if (isInBin) showConfirmDelete = true else trashEntry() }) {
                            Icon(Icons.Filled.Delete, contentDescription = stringResource(if (isInBin) Res.string.entry_delete_permanently_cd else Res.string.entry_move_to_bin_cd), tint = MaterialTheme.colorScheme.error)
                        }
                    }
                    if (!isInBin) {
                        TextButton(onClick = ::save, enabled = canSave) { Text(stringResource(Res.string.common_save)) }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            // Matches Swift's binBanner / desktopApp's equivalent notice — previously missing on
            // Android entirely, leaving no indication in the entry form of when it was deleted or
            // that the Bin auto-purges after 30 days (BinPurger.kt already enforces that silently).
            existing?.deletedAt?.let { deletedAt ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(androidx.compose.ui.graphics.Color(0xFFEA4335).copy(alpha = 0.08f))
                        .padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(Res.string.entry_in_bin_notice, deletedAt.toString()),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(10.dp))
            }

            EntryTypeSegmentedControl(entryType, { entryType = it })
            Spacer(Modifier.height(12.dp))
            // Icon + name preview below the Login/Card toggle — matches Swift/desktop/macOS,
            // which all show this same card; Android previously just went straight to the
            // "General" fields with no visual identity for the entry being edited.
            FormSection {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    EntryIcon(
                        entryType = entryType, size = 32.dp,
                        domain = website.takeIf { it.isNotBlank() }?.let { fr.tducray.mypwdtool.favicon.extractDomain(it) },
                        faviconService = faviconService,
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        name.ifBlank { stringResource(Res.string.field_unnamed) },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Spacer(Modifier.height(20.dp))

            FormSectionLabel(stringResource(Res.string.section_general))
            FormSection {
                FormField(name, { name = it }, stringResource(Res.string.field_name))
                if (entryType == EntryType.LOGIN) {
                    FormField(username, { username = it }, stringResource(Res.string.field_username))
                    FormField(website, { website = it }, stringResource(Res.string.field_website))
                }
            }

            if (entryType == EntryType.LOGIN) {
                Spacer(Modifier.height(20.dp))
                FormSectionLabel(stringResource(Res.string.field_password))
                FormSection {
                    FormField(
                        password, { password = it }, stringResource(Res.string.field_password),
                        visualTransformation = if (passwordRevealed) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            Row {
                                RevealCopyIcons(
                                    passwordRevealed,
                                    {
                                        if (!passwordRevealed) securityLogger.log(fr.tducray.mypwdtool.security.SecurityEventType.PASSWORD_REVEALED, detail = name)
                                        passwordRevealed = !passwordRevealed
                                    },
                                    password, clipboard,
                                    onCopy = { securityLogger.log(fr.tducray.mypwdtool.security.SecurityEventType.PASSWORD_COPIED, detail = name) },
                                )
                                IconButton(onClick = { showPasswordGenerator = true }) {
                                    Icon(Icons.Filled.Casino, contentDescription = stringResource(Res.string.entry_generate_password_cd))
                                }
                            }
                        },
                    )
                }

                Spacer(Modifier.height(20.dp))
                TotpSection(existing?.id, totpSecret, { totpSecret = it }, clipboard)

                if (existing != null && passwordHistory.isNotEmpty()) {
                    Spacer(Modifier.height(20.dp))
                    PasswordHistorySection(passwordHistory, clipboard)
                }
            } else {
                // Cards carry no password/TOTP — CVV and PIN instead, matching the Swift app's
                // Credit Card section exactly (2026-09-04 screenshot).
                Spacer(Modifier.height(20.dp))
                FormSectionLabel(stringResource(Res.string.section_credit_card))
                FormSection {
                    FormField(
                        cardNumber, { cardNumber = it }, stringResource(Res.string.field_card_number), keyboardType = KeyboardType.Number,
                        visualTransformation = CreditCardVisualTransformation,
                    )
                    FormField(cardExpiry, { cardExpiry = it }, stringResource(Res.string.field_card_expires))
                    FormField(
                        cardCvv, { cardCvv = it }, stringResource(Res.string.field_card_cvv), keyboardType = KeyboardType.Number,
                        visualTransformation = if (passwordRevealed) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = { RevealCopyIcons(passwordRevealed, { passwordRevealed = !passwordRevealed }, cardCvv, clipboard) },
                    )
                    FormField(
                        cardPin, { cardPin = it }, stringResource(Res.string.field_card_pin), keyboardType = KeyboardType.Number,
                        visualTransformation = if (cardPinRevealed) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = { RevealCopyIcons(cardPinRevealed, { cardPinRevealed = !cardPinRevealed }, cardPin, clipboard) },
                        showDivider = false,
                    )
                }
            }

            Spacer(Modifier.height(20.dp))
            FormSectionLabel(stringResource(Res.string.section_note))
            FormSection {
                FormField(note, { note = it }, placeholder = stringResource(Res.string.section_note), minLines = 3, showDivider = false)
            }

            if (existing != null) {
                Spacer(Modifier.height(20.dp))
                FormSectionLabel(stringResource(Res.string.entry_information))
                FormSection {
                    Text(
                        stringResource(Res.string.entry_created, existing.createdAt.toString()),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                    Text(
                        stringResource(Res.string.entry_updated, existing.updatedAt.toString()),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
            }

            if (existing != null && !isInBin) {
                Spacer(Modifier.height(20.dp))
                OutlinedButton(
                    onClick = { showVaultTransfer = true },
                    enabled = otherVaults.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.AutoMirrored.Filled.DriveFileMove, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(Res.string.vault_transfer_cd))
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showConfirmDelete) {
        AlertDialog(
            onDismissRequest = { showConfirmDelete = false },
            title = { Text(stringResource(Res.string.entry_delete_permanently_title, name)) },
            text = { Text(stringResource(Res.string.entry_cannot_be_undone)) },
            confirmButton = {
                TextButton(onClick = { showConfirmDelete = false; permanentlyDeleteEntry() }) { Text(stringResource(Res.string.common_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { showConfirmDelete = false }) { Text(stringResource(Res.string.common_cancel)) } },
        )
    }

    if (showDiscardConfirm) {
        AlertDialog(
            onDismissRequest = { showDiscardConfirm = false },
            title = { Text(stringResource(Res.string.entry_discard_changes_title)) },
            text = { Text(stringResource(Res.string.entry_discard_changes_body)) },
            confirmButton = {
                TextButton(onClick = { showDiscardConfirm = false; onBack() }) { Text(stringResource(Res.string.common_discard), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { showDiscardConfirm = false }) { Text(stringResource(Res.string.common_cancel)) } },
        )
    }

    if (showVaultTransfer && existing != null) {
        VaultTransferDialog(
            entry = existing,
            otherVaults = otherVaults,
            onDismiss = { showVaultTransfer = false },
            onTransfer = { targetVault, targetPassword, isMove ->
                VaultTransferService.transfer(
                    context = context, entryId = existing.id, sourceDb = db, sourceDek = dek,
                    sourceVaultName = activeVault.name, sourceSecurityLogger = securityLogger, sourceSyncManager = syncManager,
                    targetVault = targetVault, targetPassword = targetPassword, deleteFromSource = isMove,
                )
                showVaultTransfer = false
                if (isMove) onDeleted() else onBack()
            },
        )
    }

    if (showPasswordGenerator) {
        PasswordGeneratorDialog(
            onDismiss = { showPasswordGenerator = false },
            onUse = { password = it; passwordRevealed = true; showPasswordGenerator = false },
        )
    }
}

@Composable
private fun VaultTransferDialog(entry: Entry, otherVaults: List<VaultRecord>, onDismiss: () -> Unit, onTransfer: (VaultRecord, String, Boolean) -> Unit) {
    var selectedVault by remember { mutableStateOf<VaultRecord?>(otherVaults.firstOrNull()) }
    var targetPassword by remember { mutableStateOf("") }
    var isMove by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var isTransferring by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = { if (!isTransferring) onDismiss() },
        title = { Text(stringResource(if (isMove) Res.string.vault_transfer_move_title else Res.string.vault_transfer_copy_title)) },
        text = {
            Column {
                otherVaults.forEach { vault ->
                    Row(
                        Modifier.fillMaxWidth().clickable { selectedVault = vault }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selectedVault?.id == vault.id, onClick = { selectedVault = vault })
                        Spacer(Modifier.width(8.dp))
                        Text(vault.name)
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = targetPassword, onValueChange = { targetPassword = it; error = null },
                    label = { Text(stringResource(Res.string.vault_transfer_password_hint, selectedVault?.name.orEmpty())) },
                    visualTransformation = PasswordVisualTransformation(), singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(4.dp))
                Text(stringResource(Res.string.vault_transfer_password_footer), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.fillMaxWidth().clickable { isMove = !isMove }.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = isMove, onCheckedChange = { isMove = it })
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(Res.string.vault_transfer_move_checkbox), style = MaterialTheme.typography.bodySmall)
                }
                error?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            if (isTransferring) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp))
            } else {
                TextButton(
                    enabled = selectedVault != null && targetPassword.isNotEmpty(),
                    onClick = {
                        val vault = selectedVault ?: return@TextButton
                        isTransferring = true
                        scope.launch {
                            try {
                                onTransfer(vault, targetPassword, isMove)
                            } catch (e: Exception) {
                                error = e.message ?: e.javaClass.simpleName
                                isTransferring = false
                            }
                        }
                    },
                ) { Text(stringResource(if (isMove) Res.string.vault_transfer_move_button else Res.string.vault_transfer_copy_button)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !isTransferring) { Text(stringResource(Res.string.common_cancel)) } },
    )
}

@Composable
private fun EntryTypeSegmentedControl(selected: EntryType, onSelect: (EntryType) -> Unit) {
    // iOS-style pill segmented control (Swift's Connexion/Carte bancaire toggle) rather than
    // Material's default filter chips — a single rounded track with a white selected segment.
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        SegmentedButton(
            selected = selected == EntryType.LOGIN,
            onClick = { onSelect(EntryType.LOGIN) },
            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
            border = SegmentedButtonDefaults.borderStroke(color = MaterialTheme.colorScheme.outlineVariant),
            label = { Text(stringResource(Res.string.tab_login)) },
        )
        SegmentedButton(
            selected = selected == EntryType.CARD,
            onClick = { onSelect(EntryType.CARD) },
            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
            border = SegmentedButtonDefaults.borderStroke(color = MaterialTheme.colorScheme.outlineVariant),
            label = { Text(stringResource(Res.string.tab_card)) },
        )
    }
}

@Composable
internal fun FormSectionLabel(text: String) {
    Text(
        text.uppercase(), style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
    )
}

/** A grouped white-on-gray card, matching the Swift app's rounded form sections. */
@Composable
internal fun FormSection(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 4.dp), content = content)
    }
}

/** Formats a card number into 4-digit groups for display only — the underlying stored value
 * (encrypted, saved) is untouched, just what's rendered/typed into the field.
 *
 * The offset mapping is built as a lookup table directly from the actual transformed output,
 * not derived from a hand-rolled arithmetic formula — a first attempt using fixed
 * offset+1/+2/+3 breakpoints crashed live (2026-09-14) with
 * `OffsetMapping.originalToTransformed returned invalid mapping: 4 -> 5 is not in range of
 * transformed text [0, 4]`: right after typing exactly 4 digits, no space has been inserted yet
 * (a space only appears once a 5th character justifies one), so the fixed "+1 past offset 3"
 * rule pointed one character past the end of a 4-character string. Building the table by
 * actually walking the same loop that produces the output guarantees every entry stays in
 * bounds, by construction, for any length. */
internal object CreditCardVisualTransformation : VisualTransformation {
    override fun filter(text: androidx.compose.ui.text.AnnotatedString): androidx.compose.ui.text.input.TransformedText {
        val trimmed = if (text.text.length > 16) text.text.substring(0, 16) else text.text
        // transformedOffsetAt[o] = transformed-string offset corresponding to original offset o
        // (0..trimmed.length inclusive — a cursor position, not a character index).
        val transformedOffsetAt = IntArray(trimmed.length + 1)
        val out = StringBuilder()
        for (i in trimmed.indices) {
            if (i > 0 && i % 4 == 0) out.append(' ')
            transformedOffsetAt[i] = out.length
            out.append(trimmed[i])
        }
        transformedOffsetAt[trimmed.length] = out.length

        val offsetMapping = object : androidx.compose.ui.text.input.OffsetMapping {
            override fun originalToTransformed(offset: Int): Int =
                transformedOffsetAt[offset.coerceIn(0, trimmed.length)]
            override fun transformedToOriginal(offset: Int): Int {
                val target = offset.coerceIn(0, out.length)
                return transformedOffsetAt.indexOfFirst { it >= target }.let { if (it == -1) trimmed.length else it }
            }
        }
        return androidx.compose.ui.text.input.TransformedText(androidx.compose.ui.text.AnnotatedString(out.toString()), offsetMapping)
    }
}

/** A borderless white field inside a [FormSection], mirroring the Swift grouped-row style. */
@Composable
internal fun FormField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    keyboardType: KeyboardType = KeyboardType.Text,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailingIcon: (@Composable () -> Unit)? = null,
    minLines: Int = 1,
    showDivider: Boolean = true,
    enabled: Boolean = true,
) {
    TextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = { Text(placeholder, color = MaterialTheme.colorScheme.onSurfaceVariant) },
        singleLine = minLines == 1,
        minLines = minLines,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        visualTransformation = visualTransformation,
        trailingIcon = trailingIcon,
        shape = RoundedCornerShape(10.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surface,
            unfocusedContainerColor = MaterialTheme.colorScheme.surface,
            disabledContainerColor = MaterialTheme.colorScheme.surface,
            disabledTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
            focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
            unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
    )
    if (showDivider) Spacer(Modifier.height(1.dp))
}

/**
 * Port of desktopApp's TotpPasskeySections.kt TotpSection — collapsed "Add TOTP 2FA" button when
 * empty, live countdown + 6-digit code when a secret is present, no QR-scan (matches desktop;
 * Android camera-scan is a further step, not v0).
 */
@Composable
private fun TotpSection(key: Any?, secret: String, onSecretChange: (String) -> Unit, clipboard: androidx.compose.ui.platform.ClipboardManager) {
    var expanded by remember(key) { mutableStateOf(secret.isNotBlank()) }
    var showClearConfirm by remember(key) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    FormSectionLabel(stringResource(Res.string.section_two_factor_auth))
    if (!expanded) {
        TextButton(onClick = { expanded = true }) {
            Icon(Icons.Filled.AddCircle, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text(stringResource(Res.string.totp_add_authenticator))
        }
        return
    }

    FormSection {
        if (secret.isNotBlank()) {
            var code by remember(secret) { mutableStateOf(fr.tducray.mypwdtool.totp.TOTPGenerator.generate(secret)) }
            var secondsRemaining by remember { mutableStateOf(fr.tducray.mypwdtool.totp.TOTPGenerator.secondsRemaining()) }
            var progress by remember { mutableStateOf(fr.tducray.mypwdtool.totp.TOTPGenerator.progress()) }
            LaunchedEffect(secret) {
                while (true) {
                    code = fr.tducray.mypwdtool.totp.TOTPGenerator.generate(secret)
                    secondsRemaining = fr.tducray.mypwdtool.totp.TOTPGenerator.secondsRemaining()
                    progress = fr.tducray.mypwdtool.totp.TOTPGenerator.progress()
                    kotlinx.coroutines.delay(1000)
                }
            }
            val animatedProgress by animateFloatAsState(progress.toFloat(), animationSpec = tween(900, easing = LinearEasing), label = "totp")
            val ringColor = MaterialTheme.colorScheme.primary
            val currentCode = code
            val invalidSecretText = stringResource(Res.string.totp_invalid_secret)
            val copyCodeText = stringResource(Res.string.common_copy_code)
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.size(28.dp)) {
                        drawArc(
                            color = androidx.compose.ui.graphics.Color(0xFFE0E0E0),
                            startAngle = -90f, sweepAngle = 360f, useCenter = false,
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.5.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round),
                        )
                        drawArc(
                            color = ringColor,
                            startAngle = -90f, sweepAngle = 360f * (1f - animatedProgress), useCenter = false,
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.5.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round),
                        )
                    }
                    Text("$secondsRemaining", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    currentCode?.let { it.take(3) + " " + it.drop(3) } ?: invalidSecretText,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                if (currentCode != null) {
                    IconButton(onClick = { copyWithAutoClear(clipboard, currentCode, scope) }) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = copyCodeText)
                    }
                }
            }
        }
        val clearCdText = stringResource(Res.string.common_clear_cd)
        FormField(
            secret, onSecretChange, stringResource(Res.string.field_totp_secret),
            visualTransformation = PasswordVisualTransformation(),
            trailingIcon = if (secret.isNotBlank()) {
                { IconButton(onClick = { showClearConfirm = true }) { Icon(Icons.Filled.Close, contentDescription = clearCdText, tint = MaterialTheme.colorScheme.error) } }
            } else null,
            showDivider = false,
        )
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text(stringResource(Res.string.totp_remove_confirm_title)) },
            confirmButton = { TextButton(onClick = { onSecretChange(""); expanded = false; showClearConfirm = false }) { Text(stringResource(Res.string.common_remove)) } },
            dismissButton = { TextButton(onClick = { showClearConfirm = false }) { Text(stringResource(Res.string.common_cancel)) } },
        )
    }
}

@Composable
private fun PasswordHistorySection(history: List<Pair<java.time.Instant, String>>, clipboard: androidx.compose.ui.platform.ClipboardManager) {
    var expanded by remember { mutableStateOf(false) }
    val formatter = remember { java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(java.time.ZoneId.systemDefault()) }

    FormSectionLabel(stringResource(Res.string.password_history_title, history.size))
    if (!expanded) {
        TextButton(onClick = { expanded = true }) { Text(stringResource(Res.string.password_history_show)) }
        return
    }
    val passwordPlaceholder = stringResource(Res.string.field_password)
    FormSection {
        history.forEachIndexed { index, (changedAt, pwd) ->
            var revealed by remember(changedAt) { mutableStateOf(false) }
            Text(
                formatter.format(changedAt), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp, top = 6.dp),
            )
            FormField(
                value = pwd, onValueChange = {}, placeholder = passwordPlaceholder,
                visualTransformation = if (revealed) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = { RevealCopyIcons(revealed, { revealed = !revealed }, pwd, clipboard) },
                showDivider = index != history.lastIndex,
            )
        }
    }
}

@Composable
private fun RevealCopyIcons(revealed: Boolean, onToggleReveal: () -> Unit, value: String, clipboard: androidx.compose.ui.platform.ClipboardManager, onCopy: (() -> Unit)? = null) {
    val scope = rememberCoroutineScope()
    Row {
        IconButton(onClick = onToggleReveal) {
            Icon(if (revealed) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = stringResource(Res.string.common_toggle_visibility_cd))
        }
        IconButton(onClick = { copyWithAutoClear(clipboard, value, scope); onCopy?.invoke() }) {
            Icon(Icons.Filled.ContentCopy, contentDescription = stringResource(Res.string.common_copy_cd))
        }
    }
}

/** Port of Swift's ClipboardClearGuard / desktopApp's CopyIconButton: clears the clipboard ~45s
 * after a copy, but only if it still holds exactly what was put there (so a copy from elsewhere
 * in the meantime isn't silently wiped). Every clipboard write of decrypted vault content on
 * Android should go through this, not `clipboard.setText` directly. */
private fun copyWithAutoClear(clipboard: androidx.compose.ui.platform.ClipboardManager, value: String, scope: kotlinx.coroutines.CoroutineScope) {
    clipboard.setText(AnnotatedString(value))
    scope.launch {
        kotlinx.coroutines.delay(45_000)
        if (clipboard.getText()?.text == value) {
            clipboard.setText(AnnotatedString(""))
        }
    }
}

/**
 * The two independent reprompt timers — matches Swift's MasterPasswordManager exactly (same
 * option lists, same defaults, same semantics): [PASSWORD_EXPIRY_DAYS_KEY] is the hard gate that
 * disables biometric unlock entirely once it elapses since the last PASSWORD (not biometric)
 * unlock, forcing the master password again; [BIOMETRIC_EXPIRY_HOURS_KEY] is the general
 * auto-relock timer that applies after *any* unlock, password or biometric. Both enforced in
 * [AppRoot] via a lifecycle observer, since Android has no long-running foreground process to
 * poll like the desktop client's Main.kt loop.
 */
// Endonyms (each language's own name for itself), matching Swift's SettingsView.languages exactly
// — not translated per-current-UI-language, since these are proper nouns naming the languages
// themselves, same in every locale.
private val APP_LANGUAGE_OPTIONS = listOf(
    "en" to "English",
    "fr" to "Français",
    "de" to "Deutsch",
    "es" to "Español",
    "it" to "Italiano",
    "nl" to "Nederlands",
    "pt" to "Português",
)

private val PASSWORD_EXPIRY_DAY_OPTIONS = listOf(1, 3, 7, 14, 30, 60, 90)
private val BIOMETRIC_EXPIRY_HOUR_OPTIONS = listOf(1, 2, 4, 8, 12, 24, 48)
private const val PASSWORD_EXPIRY_DAYS_DEFAULT = 7
private const val BIOMETRIC_EXPIRY_HOURS_DEFAULT = 4

private const val PASSWORD_EXPIRY_DAYS_KEY = "password_expiry_days"
private const val BIOMETRIC_EXPIRY_HOURS_KEY = "biometric_expiry_hours"
private const val LAST_PASSWORD_AUTH_AT_KEY = "password_last_auth_at"

private fun getPasswordExpiryDays(db: VaultDatabase): Int =
    db.getSetting(PASSWORD_EXPIRY_DAYS_KEY)?.toIntOrNull() ?: PASSWORD_EXPIRY_DAYS_DEFAULT

private fun setPasswordExpiryDays(db: VaultDatabase, days: Int) {
    db.setSetting(PASSWORD_EXPIRY_DAYS_KEY, days.toString())
}

internal fun getBiometricExpiryHours(db: VaultDatabase): Int =
    db.getSetting(BIOMETRIC_EXPIRY_HOURS_KEY)?.toIntOrNull() ?: BIOMETRIC_EXPIRY_HOURS_DEFAULT

private fun setBiometricExpiryHours(db: VaultDatabase, hours: Int) {
    db.setSetting(BIOMETRIC_EXPIRY_HOURS_KEY, hours.toString())
}

// Versioned (not a plain accepted/not-accepted flag) so an app update re-prompts automatically
// — matches Swift's and desktopApp's own acceptedTermsVersion gate (added 2026-09-08): terms
// may have changed between versions, so acceptance under an older version shouldn't silently
// carry forward.
private const val ACCEPTED_TERMS_VERSION_KEY = "accepted_terms_version"

private fun getAcceptedTermsVersion(db: VaultDatabase): String? =
    db.getSetting(ACCEPTED_TERMS_VERSION_KEY)

private fun setAcceptedTermsVersion(db: VaultDatabase, version: String) {
    db.setSetting(ACCEPTED_TERMS_VERSION_KEY, version)
}

private fun getLastPasswordAuthAt(db: VaultDatabase): java.time.Instant? =
    db.getSetting(LAST_PASSWORD_AUTH_AT_KEY)?.let { runCatching { java.time.Instant.parse(it) }.getOrNull() }

internal fun setLastPasswordAuthAt(db: VaultDatabase, instant: java.time.Instant) {
    db.setSetting(LAST_PASSWORD_AUTH_AT_KEY, instant.toString())
}

/** Matches Swift's `canUnlockWithBiometrics`: only offered once a key exists AND the hard
 * `passwordExpiryDays` gate hasn't elapsed since the last *password* unlock. */
internal fun canUnlockWithBiometrics(context: Context, db: VaultDatabase): Boolean {
    val vaultId = db.vaultId?.toString() ?: return false
    if (!BiometricVaultKeyStore.isAvailable(context) || !BiometricVaultKeyStore.hasKey(context, vaultId)) return false
    val last = getLastPasswordAuthAt(db) ?: return false
    val daysSince = java.time.Duration.between(last, java.time.Instant.now()).toDays()
    return daysSince < getPasswordExpiryDays(db)
}

@Composable
private fun SettingsScreen(
    db: VaultDatabase,
    onBack: () -> Unit,
    onLock: () -> Unit,
    onShowActivityLog: () -> Unit,
    onShowSync: () -> Unit,
    onShowPasswordHealth: () -> Unit,
    onShowBackup: () -> Unit,
    onShowDataProtection: () -> Unit,
    onChangePassword: () -> Unit,
    onLanguageChanged: (String) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var passwordExpiryDays by remember { mutableStateOf(getPasswordExpiryDays(db)) }
    var biometricExpiryHours by remember { mutableStateOf(getBiometricExpiryHours(db)) }
    var appLanguage by remember { mutableStateOf(AppLanguage.get(context)) }
    var showLanguageMenu by remember { mutableStateOf(false) }
    var showPasswordExpiryMenu by remember { mutableStateOf(false) }
    var showBiometricExpiryMenu by remember { mutableStateOf(false) }
    val biometricsAvailable = BiometricVaultKeyStore.isAvailable(context)

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.common_back)) } },
                title = { Text(stringResource(Res.string.settings_title), fontWeight = FontWeight.Bold) },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            FormSectionLabel(stringResource(Res.string.settings_security_section))
            FormSection {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(Res.string.settings_require_master_password_every), modifier = Modifier.weight(1f))
                    Box {
                        TextButton(onClick = { showPasswordExpiryMenu = true }) {
                            Text(if (passwordExpiryDays == 1) stringResource(Res.string.unit_day_singular) else stringResource(Res.string.unit_day_plural, passwordExpiryDays))
                        }
                        DropdownMenu(expanded = showPasswordExpiryMenu, onDismissRequest = { showPasswordExpiryMenu = false }) {
                            PASSWORD_EXPIRY_DAY_OPTIONS.forEach { days ->
                                DropdownMenuItem(
                                    text = { Text(if (days == 1) stringResource(Res.string.unit_day_singular) else stringResource(Res.string.unit_day_plural, days)) },
                                    leadingIcon = if (days == passwordExpiryDays) { { Icon(Icons.Filled.Check, contentDescription = null) } } else null,
                                    onClick = { passwordExpiryDays = days; setPasswordExpiryDays(db, days); showPasswordExpiryMenu = false },
                                )
                            }
                        }
                    }
                }
                if (biometricsAvailable) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(Res.string.settings_require_fingerprint_every), modifier = Modifier.weight(1f))
                        Box {
                            TextButton(onClick = { showBiometricExpiryMenu = true }) {
                                Text(if (biometricExpiryHours == 1) stringResource(Res.string.unit_hour_singular) else stringResource(Res.string.unit_hour_plural, biometricExpiryHours))
                            }
                            DropdownMenu(expanded = showBiometricExpiryMenu, onDismissRequest = { showBiometricExpiryMenu = false }) {
                                BIOMETRIC_EXPIRY_HOUR_OPTIONS.forEach { hours ->
                                    DropdownMenuItem(
                                        text = { Text(if (hours == 1) stringResource(Res.string.unit_hour_singular) else stringResource(Res.string.unit_hour_plural, hours)) },
                                        leadingIcon = if (hours == biometricExpiryHours) { { Icon(Icons.Filled.Check, contentDescription = null) } } else null,
                                        onClick = { biometricExpiryHours = hours; setBiometricExpiryHours(db, hours); showBiometricExpiryMenu = false },
                                    )
                                }
                            }
                        }
                    }
                }
                SettingsRow(Icons.Filled.Key, stringResource(Res.string.settings_change_master_password), onChangePassword)
                SettingsRow(Icons.Filled.Lock, stringResource(Res.string.settings_lock_vault), onLock, destructive = true)
                // Standard way apps prompt the user to pick them as the system Autofill provider
                // — same role as the iOS/macOS AutoFill credential-provider extension. Always
                // shown (no capability check like the biometric row above): every device on the
                // app's minSdk (26) supports the Autofill framework, unlike biometrics which
                // depends on enrolled hardware.
                SettingsRow(Icons.Filled.AutoAwesome, stringResource(Res.string.settings_enable_autofill), {
                    runCatching {
                        context.startActivity(
                            android.content.Intent(android.provider.Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE)
                                .setData(android.net.Uri.parse("package:${context.packageName}"))
                        )
                    }
                })
            }

            Spacer(Modifier.height(20.dp))
            FormSectionLabel(stringResource(Res.string.settings_language_section))
            FormSection {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(Res.string.settings_language_label), modifier = Modifier.weight(1f))
                    Box {
                        TextButton(onClick = { showLanguageMenu = true }) {
                            Text(APP_LANGUAGE_OPTIONS.firstOrNull { it.first == appLanguage }?.second ?: stringResource(Res.string.settings_system_language))
                        }
                        DropdownMenu(expanded = showLanguageMenu, onDismissRequest = { showLanguageMenu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.settings_system_language)) },
                                leadingIcon = if (appLanguage.isEmpty()) { { Icon(Icons.Filled.Check, contentDescription = null) } } else null,
                                onClick = {
                                    appLanguage = ""; AppLanguage.set(context, ""); showLanguageMenu = false; onLanguageChanged("")
                                },
                            )
                            APP_LANGUAGE_OPTIONS.forEach { (code, label) ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    leadingIcon = if (code == appLanguage) { { Icon(Icons.Filled.Check, contentDescription = null) } } else null,
                                    onClick = {
                                        appLanguage = code; AppLanguage.set(context, code); showLanguageMenu = false; onLanguageChanged(code)
                                    },
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            FormSection {
                SettingsRow(Icons.Filled.History, stringResource(Res.string.settings_activity_log), onShowActivityLog)
                SettingsRow(Icons.Filled.HealthAndSafety, stringResource(Res.string.settings_password_health), onShowPasswordHealth)
                SettingsRow(Icons.Filled.Security, stringResource(Res.string.settings_data_protection), onShowDataProtection)
                SettingsRow(Icons.Filled.CloudQueue, stringResource(Res.string.settings_sync), onShowSync)
                run {
                    val helpContext = androidx.compose.ui.platform.LocalContext.current
                    SettingsRow(
                        icon = Icons.AutoMirrored.Filled.HelpOutline,
                        label = stringResource(Res.string.common_help),
                        onClick = {
                            runCatching {
                                helpContext.startActivity(
                                    android.content.Intent(
                                        android.content.Intent.ACTION_VIEW,
                                        android.net.Uri.parse(fr.tducray.mypwdtool.web.WebsiteLink.url("using-mypwdtool/", appLanguage)),
                                    ),
                                )
                            }
                        },
                    )
                }
            }

            Spacer(Modifier.height(20.dp))
            FormSection {
                SettingsRow(Icons.Filled.Storage, stringResource(Res.string.settings_backup_export), onShowBackup)
            }

            Spacer(Modifier.height(20.dp))
            FormSectionLabel(stringResource(Res.string.settings_about_section))
            FormSection {
                Column(Modifier.padding(12.dp)) {
                    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        androidx.compose.foundation.Image(
                            painter = androidx.compose.ui.res.painterResource(R.drawable.ic_launcher),
                            contentDescription = null,
                            modifier = Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)),
                        )
                        Spacer(Modifier.height(8.dp))
                        Text("MyPwdTool", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    }
                    HorizontalDivider()
                    Spacer(Modifier.height(3.dp))
                    AboutRow(stringResource(Res.string.about_version), if (BuildConfig.FLAVOR == "beta") "$APP_VERSION - testers" else APP_VERSION)
                    AboutRow(stringResource(Res.string.about_encryption), stringResource(Res.string.about_encryption_value))
                    AboutRow(stringResource(Res.string.about_key_derivation), stringResource(Res.string.about_key_derivation_value))
                    AboutRow(stringResource(Res.string.about_storage), stringResource(Res.string.about_storage_value))
                    HorizontalDivider(Modifier.padding(top = 3.dp))
                    val context = androidx.compose.ui.platform.LocalContext.current
                    TextButton(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://mypwdtool.com/")),
                                )
                            }
                        },
                        modifier = Modifier.padding(top = 6.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.HelpOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(Res.string.common_help))
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
internal fun SettingsRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit, destructive: Boolean = false, enabled: Boolean = true) {
    val color = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
        destructive -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = color)
        Spacer(Modifier.width(12.dp))
        Text(label, color = color)
    }
}

@Composable
private fun AboutRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value)
    }
}

@Composable
private fun ActivityLogScreen(db: VaultDatabase, dek: ByteArray, onBack: () -> Unit) {
    val events = remember { db.fetchSecurityEvents(200) }
    val vaultId = db.vaultId?.toString() ?: "unknown-vault"
    val formatter = remember { java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(java.time.ZoneId.systemDefault()) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.common_back)) } },
                title = { Text(stringResource(Res.string.activity_title), fontWeight = FontWeight.Bold) },
            )
        },
    ) { padding ->
        if (events.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text(stringResource(Res.string.activity_none_yet_android), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(padding)) {
                items(events, key = { it.id }) { event ->
                    val type = fr.tducray.mypwdtool.security.SecurityEventType.entries.firstOrNull { it.rawValue == event.eventType }
                    val detail = event.encryptedDetail?.let {
                        runCatching { CryptoManager.decrypt(it, dek, CryptoManager.aad(vaultId, event.id.toString(), "security_event")) }.getOrNull()
                    }
                    val label = type?.let { stringResource(it.labelRes) } ?: event.eventType
                    val (icon, tint) = activityLogAppearance(type)
                    ListItem(
                        leadingContent = {
                            Box(
                                Modifier.size(32.dp).clip(RoundedCornerShape(50)).background(tint.copy(alpha = 0.15f)),
                                contentAlignment = Alignment.Center,
                            ) { Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(15.dp)) }
                        },
                        headlineContent = { Text(if (detail.isNullOrEmpty()) label else "$label — $detail") },
                        supportingContent = { Text(formatter.format(event.occurredAt)) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}

/** Port of desktopApp's Main.kt activityLogAppearance — same icon/color per event type. */
private fun activityLogAppearance(type: fr.tducray.mypwdtool.security.SecurityEventType?): Pair<androidx.compose.ui.graphics.vector.ImageVector, androidx.compose.ui.graphics.Color> {
    fun c(hex: Long) = androidx.compose.ui.graphics.Color(hex)
    return when (type) {
        fr.tducray.mypwdtool.security.SecurityEventType.VAULT_UNLOCKED -> Icons.Filled.LockOpen to c(0xFF34A853)
        fr.tducray.mypwdtool.security.SecurityEventType.VAULT_LOCKED -> Icons.Filled.Lock to c(0xFF4285F4)
        fr.tducray.mypwdtool.security.SecurityEventType.MASTER_PASSWORD_CHANGED -> Icons.Filled.Key to c(0xFFFF9800)
        fr.tducray.mypwdtool.security.SecurityEventType.ENTRY_CREATED -> Icons.Filled.AddCircle to c(0xFF5457E6)
        fr.tducray.mypwdtool.security.SecurityEventType.ENTRY_UPDATED -> Icons.Filled.Edit to c(0xFF5457E6)
        fr.tducray.mypwdtool.security.SecurityEventType.ENTRY_DELETED -> Icons.Filled.Delete to c(0xFFEA4335)
        fr.tducray.mypwdtool.security.SecurityEventType.ENTRY_TRASHED -> Icons.Filled.Delete to c(0xFFEA4335)
        fr.tducray.mypwdtool.security.SecurityEventType.ENTRY_RESTORED -> Icons.Filled.RestoreFromTrash to c(0xFF34A853)
        fr.tducray.mypwdtool.security.SecurityEventType.ENTRY_FAVORITED -> Icons.Filled.Star to c(0xFFFFC107)
        fr.tducray.mypwdtool.security.SecurityEventType.PASSWORD_REVEALED -> Icons.Filled.Visibility to c(0xFF9C27B0)
        fr.tducray.mypwdtool.security.SecurityEventType.PASSWORD_HISTORY_REVEALED -> Icons.Filled.History to c(0xFF9C27B0)
        fr.tducray.mypwdtool.security.SecurityEventType.PASSWORD_COPIED -> Icons.Filled.ContentCopy to c(0xFF9C27B0)
        fr.tducray.mypwdtool.security.SecurityEventType.SYNC_GROUP_JOINED -> Icons.Filled.CloudDone to c(0xFF009688)
        fr.tducray.mypwdtool.security.SecurityEventType.SYNC_GROUP_CREATED -> Icons.Filled.CloudDone to c(0xFF009688)
        fr.tducray.mypwdtool.security.SecurityEventType.SYNC_GROUP_CREATION_EXPIRED -> Icons.Filled.CloudOff to c(0xFFFF9800)
        fr.tducray.mypwdtool.security.SecurityEventType.DEVICE_REVOKED -> Icons.Filled.GppBad to c(0xFFEA4335)
        fr.tducray.mypwdtool.security.SecurityEventType.SELF_REVOKED -> Icons.Filled.Warning to c(0xFFEA4335)
        fr.tducray.mypwdtool.security.SecurityEventType.SYNC_KEY_ROTATED -> Icons.Filled.Autorenew to c(0xFF009688)
        fr.tducray.mypwdtool.security.SecurityEventType.PEER_LEFT_SYNC_GROUP -> Icons.Filled.GroupRemove to c(0xFF9E9E9E)
        fr.tducray.mypwdtool.security.SecurityEventType.SYNC_INBOX_RECREATED -> Icons.Filled.Autorenew to c(0xFFFF9800)
        fr.tducray.mypwdtool.security.SecurityEventType.SYNC_MESSAGE_UNDECRYPTABLE -> Icons.Filled.Warning to c(0xFFFF9800)
        fr.tducray.mypwdtool.security.SecurityEventType.BACKUP_EXPORTED -> Icons.Filled.Upload to c(0xFF009688)
        fr.tducray.mypwdtool.security.SecurityEventType.BACKUP_IMPORTED -> Icons.Filled.Download to c(0xFF009688)
        fr.tducray.mypwdtool.security.SecurityEventType.CSV_IMPORTED -> Icons.Filled.Download to c(0xFF009688)
        fr.tducray.mypwdtool.security.SecurityEventType.ENTRY_IMPORTED_FROM_VAULT -> Icons.Filled.Inbox to c(0xFF009688)
        fr.tducray.mypwdtool.security.SecurityEventType.ENTRY_EXPORTED_TO_VAULT -> Icons.AutoMirrored.Filled.Send to c(0xFF009688)
        null -> Icons.Filled.History to c(0xFF9E9E9E)
    }
}

/** Port of Swift's `DataProtectionView` — a static info page explaining the encryption model,
 * with a live sync-status banner at the top. No ProtectionBlock helper composable (unlike Swift)
 * since each block here is a plain FormSection with a title Text above it. */
@Composable
private fun DataProtectionScreen(isSyncConfigured: Boolean, deviceCount: Int, onBack: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.common_back)) } },
                title = { Text(stringResource(Res.string.settings_data_protection), fontWeight = FontWeight.Bold) },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            FormSection {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(44.dp).clip(RoundedCornerShape(12.dp))
                            .background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(androidx.compose.ui.graphics.Color(0xFF2E8CFA), androidx.compose.ui.graphics.Color(0xFF5457E6)))),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Filled.Lock, contentDescription = null, tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(20.dp)) }
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Text(stringResource(Res.string.data_protection_vault_encrypted), fontWeight = FontWeight.SemiBold)
                        Text(
                            if (!isSyncConfigured) stringResource(Res.string.data_protection_sync_local_only)
                            else if (deviceCount == 1) stringResource(Res.string.data_protection_sync_one_device)
                            else stringResource(Res.string.data_protection_sync_multi_devices, deviceCount),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            FormSectionLabel(stringResource(Res.string.data_protection_crypto_section))
            FormSection {
                DataProtectionRow(stringResource(Res.string.data_protection_row_encryption), "AES-256-GCM")
                DataProtectionRow(stringResource(Res.string.data_protection_row_key_derivation), "PBKDF2-SHA256")
                DataProtectionRow(stringResource(Res.string.data_protection_row_iterations), "400 000")
                DataProtectionRow(stringResource(Res.string.data_protection_row_architecture), "DEK + KEK")
                DataProtectionRow(stringResource(Res.string.data_protection_row_aad), "vault · entry · field", showDivider = false)
            }

            Spacer(Modifier.height(20.dp))
            DataProtectionBlock(
                Icons.Filled.PhoneAndroid, stringResource(Res.string.data_protection_on_devices_title),
                listOf(
                    stringResource(Res.string.data_protection_on_devices_1), stringResource(Res.string.data_protection_on_devices_2),
                    stringResource(Res.string.data_protection_on_devices_3), stringResource(Res.string.data_protection_on_devices_4),
                    stringResource(Res.string.data_protection_on_devices_5),
                ),
            )

            Spacer(Modifier.height(20.dp))
            DataProtectionBlock(
                Icons.Filled.Sync, stringResource(Res.string.data_protection_during_sync_title),
                listOf(
                    stringResource(Res.string.data_protection_during_sync_1), stringResource(Res.string.data_protection_during_sync_2),
                    stringResource(Res.string.data_protection_during_sync_3), stringResource(Res.string.data_protection_during_sync_4),
                ),
            )

            Spacer(Modifier.height(20.dp))
            DataProtectionBlock(
                Icons.Filled.Dns, stringResource(Res.string.data_protection_on_server_title),
                listOf(
                    stringResource(Res.string.data_protection_on_server_1), stringResource(Res.string.data_protection_on_server_2),
                    stringResource(Res.string.data_protection_on_server_3), stringResource(Res.string.data_protection_on_server_4),
                    stringResource(Res.string.data_protection_on_server_5),
                ),
            )

            Spacer(Modifier.height(20.dp))
            DataProtectionBlock(
                Icons.Filled.GppMaybe, stringResource(Res.string.data_protection_device_lost_title),
                listOf(
                    stringResource(Res.string.data_protection_device_lost_1), stringResource(Res.string.data_protection_device_lost_2),
                    stringResource(Res.string.data_protection_device_lost_3), stringResource(Res.string.data_protection_device_lost_4),
                ),
            )

            Spacer(Modifier.height(20.dp))
            DataProtectionBlock(
                Icons.Filled.GppBad, stringResource(Res.string.data_protection_not_do_title),
                listOf(
                    stringResource(Res.string.data_protection_not_do_1), stringResource(Res.string.data_protection_not_do_2),
                    stringResource(Res.string.data_protection_not_do_3),
                ),
                iconColor = androidx.compose.ui.graphics.Color(0xFFFF9800),
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun DataProtectionRow(label: String, value: String, showDivider: Boolean = true) {
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, modifier = Modifier.weight(1f))
            Text(value, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (showDivider) HorizontalDivider()
    }
}

@Composable
private fun DataProtectionBlock(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    items: List<String>,
    iconColor: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color(0xFF5457E6),
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = iconColor, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(title, fontWeight = FontWeight.SemiBold, color = iconColor)
        }
        Spacer(Modifier.height(10.dp))
        items.forEach { item ->
            Row(Modifier.padding(bottom = 8.dp)) {
                Icon(Icons.Filled.Check, contentDescription = null, tint = iconColor, modifier = Modifier.size(13.dp).padding(top = 2.dp))
                Spacer(Modifier.width(8.dp))
                Text(item, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** Single source of truth for "can this device create a brand-new sync group" — the direct
 * equivalent of Swift's `StoreManager.shared.isSyncPurchased`. On the beta flavor this is the
 * free tester path (before a hardcoded cutoff); on production it's the real Play Billing
 * subscription entitlement, mirrored locally into [SyncStore.isSyncPurchased] by
 * [BillingManager] so this stays a plain synchronous check. Every call site that decides whether
 * group creation is actually *allowed* (CreateGroupScreen's Create button, VaultScreen's expiry
 * self-revoke) reads through this one function. See [canShowCreateGroupEntryPoint] for whether
 * the entry point should even be *visible* — on production it always is, so a non-subscribed
 * user can discover and buy the subscription; only the beta flavor hides it once expired. */
internal fun canCreateGroup(syncStore: SyncStore): Boolean = when (BuildConfig.FLAVOR) {
    "beta" -> java.time.Instant.now().isBefore(TESTER_GROUP_CREATION_EXPIRES_AT)
    else -> syncStore.isSyncPurchased
}

/** Whether the "Create a group" entry point should be shown at all — distinct from
 * [canCreateGroup] because on production it must stay visible even when not yet entitled, so a
 * user can tap it, see the paywall, and subscribe. Only the beta flavor hides it outright once
 * its free tester window has expired (that build is never publicly distributed, so there's no
 * discovery value in still showing it). */
internal fun canShowCreateGroupEntryPoint(): Boolean = when (BuildConfig.FLAVOR) {
    "beta" -> java.time.Instant.now().isBefore(TESTER_GROUP_CREATION_EXPIRES_AT)
    else -> true
}

/** Hardcoded, not install-date-based, so it's trivially auditable by reading one line — see
 * project_windows_client_gaps.md / the 2026-09-08 tester-build decision. */
private val TESTER_GROUP_CREATION_EXPIRES_AT: java.time.Instant = java.time.Instant.parse("2027-03-15T00:00:00Z")

@Composable
private fun SyncScreen(syncStore: SyncStore, syncManager: SyncManager, billingManager: BillingManager?, isSyncPurchased: Boolean, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var joined by remember { mutableStateOf(syncStore.isConfigured) }
    var showCreate by remember { mutableStateOf(false) }
    var showJoin by remember { mutableStateOf(false) }
    var showScanner by remember { mutableStateOf(false) }
    var scannedCode by remember { mutableStateOf<String?>(null) }
    // Lifted up from JoinSyncScreen (rather than that screen's own remember state): switching to
    // QrScannerScreen and back tears down and recreates JoinSyncScreen's composition entirely, so
    // a device name the user had already typed in was silently lost the moment a scan completed —
    // reproduced live, 2026-09-10. Living here instead survives that round trip.
    var joinDeviceName by remember { mutableStateOf(android.os.Build.MODEL ?: "Android") }

    if (joined) {
        SyncStatusScreen(
            syncStore = syncStore, syncManager = syncManager, billingManager = billingManager,
            scope = scope, onDisabled = { joined = false }, onBack = onBack,
        )
    } else if (showCreate) {
        CreateGroupScreen(
            syncManager = syncManager, syncStore = syncStore, billingManager = billingManager, isSyncPurchased = isSyncPurchased,
            scope = scope, onCreated = { joined = true }, onBack = { showCreate = false },
        )
    } else if (showScanner) {
        QrScannerScreen(
            onScanned = { code -> scannedCode = code; showScanner = false },
            onBack = { showScanner = false },
        )
    } else if (showJoin) {
        JoinSyncScreen(
            syncManager = syncManager, scope = scope, onJoined = { joined = true }, onBack = { showJoin = false },
            onScanQr = { showScanner = true },
            scannedCode = scannedCode, onScannedCodeConsumed = { scannedCode = null },
            deviceName = joinDeviceName, onDeviceNameChange = { joinDeviceName = it },
        )
    } else {
        SyncChooserScreen(
            onBack = onBack,
            onCreateGroup = { showCreate = true },
            onJoinGroup = { showJoin = true },
        )
    }
}

/** Top-level "not yet configured" entry point — matches the macOS app's own "Synchronisation"
 * screen exactly (Create/Join as two equally-weighted choices), replacing the previous design
 * where "Create a group" was a secondary link embedded below the Join form. Requested 2026-09-15
 * so both Kotlin platforms mirror this reference layout. */
@Composable
private fun SyncChooserScreen(onBack: () -> Unit, onCreateGroup: () -> Unit, onJoinGroup: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.common_back)) } },
                title = { Text(stringResource(Res.string.settings_sync), fontWeight = FontWeight.Bold) },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(padding)
                .padding(16.dp),
        ) {
            FormSectionLabel(stringResource(Res.string.sync_choose_section_label))
            Spacer(Modifier.height(4.dp))
            // Hidden outright once the beta flavor's free tester window expires (matches the old
            // canShowCreateGroupEntryPoint() gating on JoinSyncScreen's onCreateGroup) — that
            // build is never publicly distributed, so there's no discovery value in still
            // offering it; production always shows it (tapping it is what surfaces the paywall).
            if (canShowCreateGroupEntryPoint()) {
                OutlinedButton(onClick = onCreateGroup, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(if (BuildConfig.FLAVOR == "beta") Res.string.sync_create_group_tab else Res.string.sync_create_group_tab_production))
                }
                Spacer(Modifier.height(8.dp))
            }
            OutlinedButton(onClick = onJoinGroup, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.QrCode, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(Res.string.sync_choose_join_button))
            }
            Spacer(Modifier.height(16.dp))
            Text(
                stringResource(Res.string.sync_choose_explanation),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun JoinSyncScreen(
    syncManager: SyncManager,
    scope: kotlinx.coroutines.CoroutineScope,
    onJoined: () -> Unit,
    onBack: () -> Unit,
    onScanQr: (() -> Unit)? = null,
    scannedCode: String? = null,
    onScannedCodeConsumed: () -> Unit = {},
    deviceName: String,
    onDeviceNameChange: (String) -> Unit,
) {
    var syncStatus by remember { mutableStateOf<String?>(null) }
    var pairingCode by remember { mutableStateOf("") }
    var isJoining by remember { mutableStateOf(false) }

    LaunchedEffect(scannedCode) {
        scannedCode?.let { pairingCode = it; syncStatus = null; onScannedCodeConsumed() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack, enabled = !isJoining) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.common_back)) } },
                title = { Text(stringResource(Res.string.sync_join_group_title), fontWeight = FontWeight.Bold) },
            )
        },
    ) { padding ->
        val failedTemplate = stringResource(Res.string.sync_join_failed)
        Column(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(padding)
                .padding(16.dp),
        ) {
            Text(
                stringResource(Res.string.field_device_name_label),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, bottom = 2.dp),
            )
            FormSection {
                FormField(deviceName, onDeviceNameChange, stringResource(Res.string.field_device_name), showDivider = false)
            }
            Spacer(Modifier.height(12.dp))
            FormSectionLabel(stringResource(Res.string.field_pairing_code))
            FormSection {
                FormField(
                    pairingCode, { pairingCode = it; syncStatus = null }, stringResource(Res.string.field_pairing_code), minLines = 3, showDivider = false,
                    trailingIcon = onScanQr?.let { scan ->
                        {
                            IconButton(onClick = scan) {
                                Icon(Icons.Filled.CameraAlt, contentDescription = stringResource(Res.string.sync_scan_qr_cd))
                            }
                        }
                    },
                )
            }
            Text(
                stringResource(Res.string.sync_join_hint_android),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp, start = 4.dp),
            )
            syncStatus?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(12.dp))
            Button(
                enabled = !isJoining && pairingCode.isNotBlank() && deviceName.isNotBlank(),
                onClick = {
                    isJoining = true
                    scope.launch {
                        try {
                            syncManager.joinGroup(pairingCode.trim(), deviceName.trim())
                            syncStatus = null
                            onJoined()
                        } catch (e: Exception) {
                            syncStatus = failedTemplate.format(e.message)
                        } finally {
                            isJoining = false
                        }
                    }
                },
            ) { Text(if (isJoining) stringResource(Res.string.sync_joining) else stringResource(Res.string.sync_join)) }
        }
    }
}

/** Counterpart to [JoinSyncScreen]: starts a brand-new sync group with this device as the first
 * member, instead of joining an existing one — see [canCreateGroup]. On production, a
 * non-subscribed device sees [SyncPaywallSection] first (this screen's counterpart to Swift's
 * `SyncPaywallView`); the beta flavor (always entitled while [canShowCreateGroupEntryPoint] is
 * true, since that's the only way this screen gets reached there) skips straight to the form. */
@Composable
private fun CreateGroupScreen(
    syncManager: SyncManager,
    syncStore: SyncStore,
    billingManager: BillingManager?,
    isSyncPurchased: Boolean,
    scope: kotlinx.coroutines.CoroutineScope,
    onCreated: () -> Unit,
    onBack: () -> Unit,
) {
    var deviceName by remember { mutableStateOf(android.os.Build.MODEL ?: "Android") }
    var isCreating by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pairingCode by remember { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboardManager.current
    // Re-verifies entitlement every time this screen is opened, not just relying on the
    // ON_START-triggered query in VaultScreen — catches the case where a subscription is
    // cancelled from elsewhere (Play Store app, another device) while this screen's own session
    // never leaves the foreground, so no ON_START ever fires to re-check it.
    LaunchedEffect(Unit) { billingManager?.queryExistingPurchases() }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack, enabled = !isCreating) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.common_back)) } },
                title = { Text(stringResource(Res.string.sync_create_group_title), fontWeight = FontWeight.Bold) },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(padding)
                .padding(16.dp),
        ) {
            val code = pairingCode
            if (billingManager != null && !isSyncPurchased) {
                SyncPaywallSection(billingManager = billingManager, modifier = Modifier.weight(1f))
            } else if (code != null) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        stringResource(Res.string.sync_add_device_instructions),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    androidx.compose.foundation.Image(generateQrCodeImage(code), contentDescription = stringResource(Res.string.sync_pairing_qr_cd), modifier = Modifier.size(220.dp))
                    Spacer(Modifier.height(16.dp))
                    Text(
                        code,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.heightIn(max = 80.dp).verticalScroll(rememberScrollState()),
                    )
                    Spacer(Modifier.height(12.dp))
                    TextButton(onClick = { clipboard.setText(AnnotatedString(code)) }) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(Res.string.common_copy_code))
                    }
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = onCreated) { Text(stringResource(Res.string.common_close)) }
                }
            } else {
                Column(Modifier.weight(1f)) {
                    // Read-only — unlike Swift, Kotlin has no configurable relay URL
                    // (SyncManager.SERVER_URL is a fixed constant) — shown purely so this screen's
                    // layout matches the macOS reference (requested 2026-09-15), not because it's
                    // ever editable here.
                    Text(
                        stringResource(Res.string.field_relay_server_url),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, bottom = 2.dp),
                    )
                    FormSection {
                        FormField(SyncManager.SERVER_URL, {}, stringResource(Res.string.field_relay_server_url), showDivider = false, enabled = false)
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        stringResource(Res.string.field_device_name_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, bottom = 2.dp),
                    )
                    FormSection {
                        FormField(deviceName, { deviceName = it }, stringResource(Res.string.field_device_name), showDivider = false)
                    }
                    error?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onBack, enabled = !isCreating) { Text(stringResource(Res.string.common_cancel)) }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        enabled = !isCreating && deviceName.isNotBlank(),
                        onClick = {
                            isCreating = true
                            scope.launch {
                                try {
                                    pairingCode = syncManager.createGroup(deviceName.trim())
                                    error = null
                                } catch (e: Exception) {
                                    error = e.message ?: e.javaClass.simpleName
                                } finally {
                                    isCreating = false
                                }
                            }
                        },
                    ) { Text(if (isCreating) stringResource(Res.string.sync_creating) else stringResource(Res.string.sync_create)) }
                }
            }
        }
    }
}

/** Production-flavor paywall shown inside [CreateGroupScreen] before a non-subscribed device is
 * allowed to create a group — Android's counterpart to Swift's `SyncPaywallView.swift`, trimmed
 * to fit inside the same screen (rather than its own sheet) and without a separate feature list,
 * since [Res.string.sync_create_group_explanation] already covers that one line above the link
 * on the Sync screen the user came from. */
/** Unwraps a `ContextThemeWrapper` (what `LocalContext.current` resolves to inside a Compose
 * `AlertDialog`'s own window, e.g. [SyncPaywallSection] shown from [AddDeviceDialog]) down to the
 * real hosting Activity that Play Billing's `launchBillingFlow` requires. A direct
 * `as Activity` cast crashed with `ClassCastException` here — it only happened to work from
 * [CreateGroupScreen], which hosts this same composable directly in the Activity's own content,
 * not inside a dialog window. */
private tailrec fun Context.findActivity(): android.app.Activity = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> error("SyncPaywallSection requires an Activity somewhere in its Context chain")
}

@Composable
private fun SyncPaywallSection(billingManager: BillingManager, modifier: Modifier = Modifier) {
    val productDetails by billingManager.productDetails.collectAsState()
    val isPurchasing by billingManager.isPurchasing.collectAsState()
    val errorMessage by billingManager.errorMessage.collectAsState()
    val activity = androidx.compose.ui.platform.LocalContext.current.findActivity()

    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(8.dp))
        Icon(
            Icons.Filled.Sync,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(48.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(stringResource(Res.string.sync_paywall_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(Res.string.sync_paywall_description),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        val price = productDetails?.subscriptionOfferDetails?.firstOrNull()
            ?.pricingPhases?.pricingPhaseList?.firstOrNull()?.formattedPrice
        Button(
            onClick = { billingManager.launchPurchaseFlow(activity) },
            enabled = !isPurchasing && productDetails != null,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (price != null) stringResource(Res.string.sync_paywall_subscribe_price, price) else stringResource(Res.string.sync_paywall_subscribe_generic))
        }
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = { billingManager.queryExistingPurchases() }, enabled = !isPurchasing) {
            Text(stringResource(Res.string.sync_paywall_restore), style = MaterialTheme.typography.labelSmall)
        }
        errorMessage?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        Spacer(Modifier.height(24.dp))
        Text(
            stringResource(Res.string.sync_paywall_legal),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

/**
 * Port of `Views/SyncSettingsView.swift`'s configured state — "This device" (rename, read-only
 * server URL, force sync), "Paired devices" (per-peer suspend/resume + revoke), "Add a device"
 * (pairing QR), and "Disable sync". Matches desktopApp's SyncStatusDialog/SyncPeerRow/
 * AddDeviceDialog one-to-one, restyled as a full-screen destination instead of a dialog.
 */
@Composable
private fun SyncStatusScreen(
    syncStore: SyncStore,
    syncManager: SyncManager,
    billingManager: BillingManager?,
    scope: kotlinx.coroutines.CoroutineScope,
    onDisabled: () -> Unit,
    onBack: () -> Unit,
) {
    var renameDraft by remember { mutableStateOf(syncStore.deviceName ?: "") }
    val isRenameDirty = renameDraft.isNotBlank() && renameDraft != syncStore.deviceName
    var peers by remember { mutableStateOf(syncStore.peers) }
    fun refreshPeers() { peers = syncStore.peers }
    var showAddDevice by remember { mutableStateOf(false) }
    var peerToRevoke by remember { mutableStateOf<fr.tducray.mypwdtool.sync.SyncPeer?>(null) }
    var showConfirmDisable by remember { mutableStateOf(false) }
    var isDisabling by remember { mutableStateOf(false) }
    var isSyncing by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val leaveRequiresConnectionText = stringResource(Res.string.sync_leave_requires_connection)
    val disableRequiresConnectionText = stringResource(Res.string.sync_disable_relay_failed)

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack, enabled = !isDisabling) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.common_back)) } },
                title = { Text(stringResource(Res.string.settings_sync), fontWeight = FontWeight.Bold) },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            FormSectionLabel(stringResource(Res.string.sync_this_device))
            val nameLabel = stringResource(Res.string.field_name)
            FormSection {
                FormField(renameDraft, { renameDraft = it }, nameLabel, showDivider = false)
                if (isRenameDirty) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { renameDraft = syncStore.deviceName ?: "" }) { Text(stringResource(Res.string.common_cancel)) }
                        TextButton(onClick = { syncManager.renameDevice(renameDraft) }) { Text(stringResource(Res.string.common_save)) }
                    }
                }
                Text(
                    stringResource(Res.string.sync_server_label), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 12.dp, top = 4.dp),
                )
                Text(
                    SyncManager.SERVER_URL, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 12.dp, bottom = 8.dp),
                )
                Button(
                    enabled = !isSyncing,
                    onClick = {
                        isSyncing = true
                        syncManager.forceSyncNow()
                        scope.launch { kotlinx.coroutines.delay(1500); isSyncing = false; refreshPeers() }
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                ) {
                    Icon(Icons.Filled.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (isSyncing) stringResource(Res.string.sync_syncing) else stringResource(Res.string.sync_now))
                }
            }
            Text(
                stringResource(Res.string.sync_relay_open_source_note),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp, start = 4.dp),
            )

            Spacer(Modifier.height(20.dp))
            FormSectionLabel(stringResource(Res.string.sync_paired_devices))
            if (peers.isEmpty()) {
                Text(stringResource(Res.string.sync_no_paired_devices), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp))
            } else {
                FormSection {
                    peers.forEachIndexed { index, peer ->
                        SyncPeerRow(
                            peer = peer,
                            onToggleSuspend = {
                                syncStore.peers = syncStore.peers.map { if (it.inboxId == peer.inboxId) it.copy(isSuspended = !it.isSuspended) else it }
                                refreshPeers()
                            },
                            onRevoke = { peerToRevoke = peer },
                        )
                        if (index != peers.lastIndex) HorizontalDivider()
                    }
                }
            }
            Text(
                stringResource(Res.string.sync_new_device_delay_note_android),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp, start = 4.dp),
            )

            Spacer(Modifier.height(20.dp))
            // Always visible/clickable regardless of entitlement (option (c), decided
            // 2026-09-14) — AddDeviceDialog itself shows the paywall when not entitled, same
            // pattern as CreateGroupScreen, rather than a disabled control or a numeric "X left"
            // label (the old one-shot-per-vault free invite no longer exists on any platform).
            OutlinedButton(onClick = { showAddDevice = true }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.QrCode, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(Res.string.sync_add_a_device))
            }
            Text(
                stringResource(Res.string.sync_add_device_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp, start = 4.dp),
            )

            Spacer(Modifier.height(20.dp))
            OutlinedButton(
                enabled = !isDisabling,
                onClick = { showConfirmDisable = true },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (isDisabling) stringResource(Res.string.sync_disabling) else stringResource(Res.string.sync_disable), modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Start)
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showAddDevice) {
        AddDeviceDialog(syncStore = syncStore, syncManager = syncManager, billingManager = billingManager, onDismiss = { showAddDevice = false })
    }

    peerToRevoke?.let { peer ->
        AlertDialog(
            onDismissRequest = { peerToRevoke = null },
            title = { Text(stringResource(Res.string.sync_revoke_title, peer.deviceName)) },
            text = { Text(stringResource(Res.string.sync_revoke_body, peer.deviceName)) },
            confirmButton = {
                TextButton(onClick = {
                    peerToRevoke = null
                    scope.launch { syncManager.revokeDevice(peer); refreshPeers() }
                }) { Text(stringResource(Res.string.common_revoke), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { peerToRevoke = null }) { Text(stringResource(Res.string.common_cancel)) } },
        )
    }

    if (showConfirmDisable) {
        AlertDialog(
            onDismissRequest = { showConfirmDisable = false },
            title = { Text(stringResource(Res.string.sync_disable_confirm_title)) },
            text = { Text(stringResource(Res.string.sync_disable_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showConfirmDisable = false
                    isDisabling = true
                    scope.launch {
                        try {
                            syncManager.leaveGroup()
                            onDisabled()
                        } catch (e: fr.tducray.mypwdtool.sync.SyncError.LeaveRequiresConnection) {
                            errorMessage = leaveRequiresConnectionText
                        } catch (e: fr.tducray.mypwdtool.sync.SyncError.DisableRequiresConnection) {
                            errorMessage = disableRequiresConnectionText
                        } finally {
                            isDisabling = false
                        }
                    }
                }) { Text(stringResource(Res.string.sync_disable), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { showConfirmDisable = false }) { Text(stringResource(Res.string.common_cancel)) } },
        )
    }

    errorMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { errorMessage = null },
            title = { Text(stringResource(Res.string.common_error)) },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { errorMessage = null }) { Text(stringResource(Res.string.common_ok)) } },
        )
    }
}

@Composable
private fun SyncPeerRow(peer: fr.tducray.mypwdtool.sync.SyncPeer, onToggleSuspend: () -> Unit, onRevoke: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(peer.deviceName)
                if (peer.isSuspended) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(androidx.compose.ui.graphics.Color(0xFFFF9800).copy(alpha = 0.15f))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    ) {
                        Text(stringResource(Res.string.sync_suspended_badge), style = MaterialTheme.typography.labelSmall, color = androidx.compose.ui.graphics.Color(0xFFFF9800))
                    }
                }
            }
            peer.lastSeenAt?.let {
                // Shown in the device's own local timezone rather than the raw UTC ISO instant
                // the relay stores it as — matching the rest of the app's timestamp formatting
                // (ActivityLogScreen, PasswordHistorySection). Falls back to the raw string on a
                // parse failure rather than showing nothing.
                val formatted = runCatching {
                    java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                        .withZone(java.time.ZoneId.systemDefault())
                        .format(java.time.Instant.parse(it))
                }.getOrDefault(it)
                Text(stringResource(Res.string.sync_last_seen, formatted), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        IconButton(onClick = onToggleSuspend) {
            Icon(
                if (peer.isSuspended) Icons.Filled.PlayCircle else Icons.Filled.PauseCircle,
                contentDescription = if (peer.isSuspended) stringResource(Res.string.sync_resume_cd, peer.deviceName) else stringResource(Res.string.sync_suspend_cd, peer.deviceName),
                tint = if (peer.isSuspended) androidx.compose.ui.graphics.Color(0xFF34A853) else androidx.compose.ui.graphics.Color(0xFFFF9800),
            )
        }
        IconButton(onClick = onRevoke) {
            Icon(Icons.Filled.GppBad, contentDescription = stringResource(Res.string.sync_revoke_cd, peer.deviceName), tint = MaterialTheme.colorScheme.error)
        }
    }
}

/** Port of Swift's SyncShowPairingCodeView / desktopApp's AddDeviceDialog — this device's own
 * pairing code as a QR + copyable text. Gated on [canCreateGroup] exactly like
 * [CreateGroupScreen] (option (c), decided 2026-09-14: this dialog is always reachable, but shows
 * the same paywall as group creation instead of a pairing code when not entitled — "Add a
 * device" pays for itself the same way "Create a group" does, no separate free allowance). */
@Composable
private fun AddDeviceDialog(syncStore: SyncStore, syncManager: SyncManager, billingManager: BillingManager?, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var pairingCode by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val isEntitled = canCreateGroup(syncStore)
    LaunchedEffect(isEntitled) {
        if (!isEntitled) return@LaunchedEffect
        try {
            pairingCode = syncManager.currentPairingCode()
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.sync_add_device_title)) },
        text = {
            if (!isEntitled) {
                if (billingManager != null) {
                    Column { SyncPaywallSection(billingManager = billingManager) }
                } else {
                    // Beta flavor past its free tester window with no billingManager to show a
                    // purchase flow at all — VaultScreen's own expiry check already leaves the
                    // group automatically in this case, so this branch should be unreachable in
                    // practice; kept as a safe fallback rather than a crash if it somehow isn't.
                    Text("Sync is no longer available on this device.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        stringResource(Res.string.sync_add_device_instructions),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    val code = pairingCode
                    when {
                        code != null -> {
                            androidx.compose.foundation.Image(generateQrCodeImage(code), contentDescription = stringResource(Res.string.sync_pairing_qr_cd), modifier = Modifier.size(220.dp))
                            Spacer(Modifier.height(16.dp))
                            Text(
                                code,
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.heightIn(max = 80.dp).verticalScroll(rememberScrollState()),
                            )
                            Spacer(Modifier.height(12.dp))
                            TextButton(onClick = { clipboard.setText(AnnotatedString(code)) }) {
                                Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(Res.string.common_copy_code))
                            }
                        }
                        error != null -> Text(error!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        else -> CircularProgressIndicator(modifier = Modifier.size(32.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.common_close)) } },
    )
}

/** Change-master-password flow: verify the current password actually unwraps the existing DEK,
 * then rewrap that *same* DEK under a freshly-derived KEK — matches desktopApp's
 * ChangeMasterPasswordDialog.kt exactly (entries never get re-encrypted). */
@Composable
private fun ChangeMasterPasswordDialog(db: VaultDatabase, dek: ByteArray, securityLogger: fr.tducray.mypwdtool.security.SecurityEventLogger, onDismiss: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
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
                    OutlinedTextField(value = currentPassword, onValueChange = { currentPassword = it; error = null }, label = { Text(stringResource(Res.string.field_current_password)) }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(value = newPassword, onValueChange = { newPassword = it; error = null }, label = { Text(stringResource(Res.string.field_new_password)) }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(value = confirmPassword, onValueChange = { confirmPassword = it; error = null }, label = { Text(stringResource(Res.string.field_confirm_new_password)) }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                    error?.let { Spacer(Modifier.height(8.dp)); Text(it, color = MaterialTheme.colorScheme.error) }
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
                                    securityLogger.log(fr.tducray.mypwdtool.security.SecurityEventType.MASTER_PASSWORD_CHANGED)
                                    // Matches Swift's changeMasterPassword: clear + re-save under
                                    // the fresh password auth, and refresh lastPasswordAuthAt —
                                    // a password change re-establishes the passwordExpiryDays
                                    // window same as any other password-based unlock would.
                                    BiometricVaultKeyStore.clear(context, vaultId.toString())
                                    setLastPasswordAuthAt(db, java.time.Instant.now())
                                    if (BiometricVaultKeyStore.isAvailable(context)) {
                                        BiometricVaultKeyStore.save(context, vaultId.toString(), dek)
                                    }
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
