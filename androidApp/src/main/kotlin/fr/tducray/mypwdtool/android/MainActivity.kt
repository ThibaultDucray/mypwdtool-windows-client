package fr.tducray.mypwdtool.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import fr.tducray.mypwdtool.crypto.CryptoManager
import fr.tducray.mypwdtool.sync.SyncManager
import fr.tducray.mypwdtool.sync.SyncStore
import fr.tducray.mypwdtool.vault.Entry
import fr.tducray.mypwdtool.vault.EntryType
import fr.tducray.mypwdtool.vault.VaultDatabase
import kotlinx.coroutines.launch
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
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Context.getDatabasePath resolves to the app's private databases/ directory —
        // inaccessible to other apps without root, matching the desktop client's own vault file
        // living under a per-user directory only that user account can read.
        val dbPath = getDatabasePath("vault.db").absolutePath
        setContent {
            // Grouped light-gray background + white section cards, matching the Swift app's
            // grouped-form look, instead of Material's default flat white-on-white.
            MaterialTheme(colorScheme = lightColorScheme(
                background = AppBackground,
                surface = androidx.compose.ui.graphics.Color.White,
                surfaceVariant = AppSectionBackground,
                outlineVariant = androidx.compose.ui.graphics.Color(0xFFDDDDE3),
            )) {
                AppRoot(dbPath = dbPath)
            }
        }
    }
}

private val AppBackground = androidx.compose.ui.graphics.Color(0xFFF2F2F7)
private val AppSectionBackground = androidx.compose.ui.graphics.Color(0xFFEDEDF2)

@Composable
private fun AppRoot(dbPath: String) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val db = remember { VaultDatabase.open(context, dbPath) }
    var dek by remember { mutableStateOf<ByteArray?>(null) }

    val currentDek = dek
    if (currentDek == null) {
        UnlockScreen(db) { newDek -> dek = newDek }
    } else {
        VaultScreen(db = db, dek = currentDek, onLock = { dek = null })
    }
}

@Composable
private fun UnlockScreen(db: VaultDatabase, onUnlocked: (ByteArray) -> Unit) {
    val isNewVault = !db.isV1Schema
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    fun submit() {
        if (isNewVault) {
            when {
                password.isEmpty() -> error = "Password can't be empty"
                password != confirmPassword -> error = "Passwords don't match"
                else -> {
                    val salt = CryptoManager.generateSalt()
                    val kek = CryptoManager.deriveKey(password, salt, 400_000)
                    val dek = CryptoManager.generateDEK()
                    val wrapped = CryptoManager.wrapDEK(dek, kek)
                    db.saveV1Keys(UUID.randomUUID(), salt, 400_000, wrapped)
                    onUnlocked(dek)
                }
            }
        } else {
            val params = db.getKDFParams()
            val wrapped = db.getWrappedDEK()
            if (params == null || wrapped == null) {
                error = "Vault is corrupted — missing keys"
            } else {
                try {
                    val kek = CryptoManager.deriveKey(password, params.salt, params.iterations)
                    onUnlocked(CryptoManager.unwrapDEK(wrapped, kek))
                } catch (e: AEADBadTagException) {
                    error = "Wrong password"
                } catch (e: Exception) {
                    error = "Wrong password"
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("MyPwdTool", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(24.dp))
            Text(if (isNewVault) "Create a master password" else "Enter your master password", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = password,
                onValueChange = { password = it; error = null },
                label = { Text("Master password") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (isNewVault) {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = { confirmPassword = it; error = null },
                    label = { Text("Confirm password") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            error?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(16.dp))
            Button(onClick = ::submit, modifier = Modifier.fillMaxWidth()) {
                Text(if (isNewVault) "Create Vault" else "Unlock")
            }
        }
    }
}

/** Which full-screen destination is currently pushed, mirroring the Swift app's push navigation. */
private sealed class VaultRoute {
    data object List : VaultRoute()
    data class Detail(val id: UUID) : VaultRoute()
    data object New : VaultRoute()
}

@Composable
private fun VaultScreen(db: VaultDatabase, dek: ByteArray, onLock: () -> Unit) {
    var entries by remember { mutableStateOf(db.fetchAllEntries().filter { it.deletedAt == null }) }
    fun refresh() { entries = db.fetchAllEntries().filter { it.deletedAt == null } }

    var route by remember { mutableStateOf<VaultRoute>(VaultRoute.List) }
    var showSettings by remember { mutableStateOf(false) }

    when (val current = route) {
        is VaultRoute.List -> EntryListScreen(
            entries = entries,
            onEntryClick = { route = VaultRoute.Detail(it) },
            onAdd = { route = VaultRoute.New },
            onSettings = { showSettings = true },
        )
        is VaultRoute.Detail -> {
            val entry = entries.firstOrNull { it.id == current.id }
            if (entry == null) {
                route = VaultRoute.List
            } else {
                EntryFormScreen(
                    db = db, dek = dek, existing = entry,
                    onBack = { route = VaultRoute.List },
                    onSaved = { refresh(); route = VaultRoute.List },
                    onDeleted = { refresh(); route = VaultRoute.List },
                )
            }
        }
        is VaultRoute.New -> EntryFormScreen(
            db = db, dek = dek, existing = null,
            onBack = { route = VaultRoute.List },
            onSaved = { refresh(); route = VaultRoute.List },
            onDeleted = {},
        )
    }

    if (showSettings) {
        SettingsDialog(db = db, dek = dek, onDismiss = { showSettings = false }, onLock = onLock)
    }
}

@Composable
private fun EntryListScreen(entries: List<Entry>, onEntryClick: (UUID) -> Unit, onAdd: () -> Unit, onSettings: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("My Passwords", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, contentDescription = "Settings") }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = onAdd) { Icon(Icons.Filled.Add, contentDescription = "Add entry") }
        },
    ) { padding ->
        // A visible gap (app background showing through) between the header pane and the list,
        // rather than the list sitting flush under the title/settings row.
        Column(Modifier.fillMaxSize().padding(padding).background(MaterialTheme.colorScheme.background)) {
            Spacer(Modifier.height(12.dp))
            if (entries.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("No entries yet — tap + to add one.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(entries, key = { it.id }) { entry ->
                            ListItem(
                                headlineContent = { Text(entry.name, fontWeight = FontWeight.Bold) },
                                supportingContent = entry.username?.let { { Text(it) } },
                                leadingContent = { Icon(if (entry.entryType == EntryType.CARD) Icons.Filled.CreditCard else Icons.Filled.Lock, contentDescription = null) },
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

/**
 * Full-screen entry form, used both for creation (existing == null, Cancel/Save top bar like the
 * Swift "New entry" sheet) and for viewing/editing (existing != null, back-arrow + Save-when-dirty
 * top bar, pushed from the list like the Swift detail screen) — the Swift app never splits view
 * and edit into separate screens, so this doesn't either.
 */
@Composable
private fun EntryFormScreen(db: VaultDatabase, dek: ByteArray, existing: Entry?, onBack: () -> Unit, onSaved: () -> Unit, onDeleted: () -> Unit) {
    val vaultId = db.vaultId?.toString() ?: "unknown-vault"
    val entryId = existing?.id ?: UUID.randomUUID()
    val clipboard = LocalClipboardManager.current
    fun dec(field: String, blob: String?): String =
        blob?.let { runCatching { CryptoManager.decrypt(it, dek, CryptoManager.aad(vaultId, entryId.toString(), field)) }.getOrNull() } ?: ""

    var entryType by remember { mutableStateOf(existing?.entryType ?: EntryType.LOGIN) }
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var username by remember { mutableStateOf(existing?.username ?: "") }
    var password by remember { mutableStateOf(dec("password", existing?.encryptedPassword)) }
    var passwordRevealed by remember { mutableStateOf(existing == null) }
    var website by remember { mutableStateOf(existing?.website ?: "") }
    var note by remember { mutableStateOf(dec("note", existing?.encryptedNote)) }
    var cardNumber by remember { mutableStateOf(dec("cardNumber", existing?.encryptedCardNumber)) }
    var cardExpiry by remember { mutableStateOf(dec("cardExpiry", existing?.encryptedCardExpiry)) }
    var cardCvv by remember { mutableStateOf(dec("cardCvv", existing?.encryptedCardCVV)) }
    var showConfirmDelete by remember { mutableStateOf(false) }

    val isDirty = existing == null ||
        entryType != existing.entryType || name != existing.name || username != (existing.username ?: "") ||
        website != (existing.website ?: "") || password != dec("password", existing.encryptedPassword) ||
        note != dec("note", existing.encryptedNote) || cardNumber != dec("cardNumber", existing.encryptedCardNumber) ||
        cardExpiry != dec("cardExpiry", existing.encryptedCardExpiry) || cardCvv != dec("cardCvv", existing.encryptedCardCVV)
    val canSave = name.isNotBlank() && isDirty

    fun enc(field: String, value: String): String? =
        value.takeIf { it.isNotEmpty() }?.let { CryptoManager.encrypt(it, dek, CryptoManager.aad(vaultId, entryId.toString(), field)) }

    fun save() {
        if (!canSave) return
        val now = java.time.Instant.now()
        if (existing == null) {
            db.insertEntry(
                Entry(
                    id = entryId, name = name, username = username.ifBlank { null }, websites = listOfNotNull(website.ifBlank { null }),
                    encryptedPassword = enc("password", password), encryptedNote = enc("note", note),
                    encryptedCardNumber = enc("cardNumber", cardNumber), encryptedCardExpiry = enc("cardExpiry", cardExpiry), encryptedCardCVV = enc("cardCvv", cardCvv),
                    entryType = entryType, createdAt = now, updatedAt = now,
                )
            )
        } else {
            db.updateEntry(
                existing.copy(
                    name = name, username = username.ifBlank { null }, websites = listOfNotNull(website.ifBlank { null }),
                    encryptedPassword = enc("password", password), encryptedNote = enc("note", note),
                    encryptedCardNumber = enc("cardNumber", cardNumber), encryptedCardExpiry = enc("cardExpiry", cardExpiry), encryptedCardCVV = enc("cardCvv", cardCvv),
                    entryType = entryType, updatedAt = now,
                )
            )
        }
        onSaved()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(if (existing == null) Icons.Filled.Close else Icons.AutoMirrored.Filled.ArrowBack, contentDescription = if (existing == null) "Cancel" else "Back")
                    }
                },
                title = { Text(if (existing == null) "New entry" else name.ifBlank { "Entry" }, fontWeight = if (existing == null) FontWeight.Normal else FontWeight.Bold) },
                actions = {
                    if (existing != null) {
                        IconButton(onClick = { showConfirmDelete = true }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Delete", tint = MaterialTheme.colorScheme.error)
                        }
                    }
                    TextButton(onClick = ::save, enabled = canSave) { Text("Save") }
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
            EntryTypeSegmentedControl(entryType, { entryType = it })
            Spacer(Modifier.height(20.dp))

            FormSectionLabel("General")
            FormSection {
                FormField(name, { name = it }, "Name")
                if (entryType == EntryType.LOGIN) {
                    FormField(username, { username = it }, "Username")
                    FormField(website, { website = it }, "Website")
                } else {
                    FormField(cardNumber, { cardNumber = it }, "Card number", keyboardType = KeyboardType.Number)
                    FormField(cardExpiry, { cardExpiry = it }, "Expiry")
                    FormField(
                        cardCvv, { cardCvv = it }, "CVV", keyboardType = KeyboardType.Number,
                        visualTransformation = if (passwordRevealed) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = { RevealCopyIcons(passwordRevealed, { passwordRevealed = !passwordRevealed }, cardCvv, clipboard) },
                    )
                }
            }

            Spacer(Modifier.height(20.dp))
            FormSectionLabel("Password")
            FormSection {
                FormField(
                    password, { password = it }, "Password",
                    visualTransformation = if (passwordRevealed) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = { RevealCopyIcons(passwordRevealed, { passwordRevealed = !passwordRevealed }, password, clipboard) },
                )
            }

            Spacer(Modifier.height(20.dp))
            FormSectionLabel("Note")
            FormSection {
                FormField(note, { note = it }, placeholder = "Note", minLines = 3, showDivider = false)
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showConfirmDelete) {
        AlertDialog(
            onDismissRequest = { showConfirmDelete = false },
            title = { Text("Delete \"${name}\"?") },
            text = { Text("This can't be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    db.deleteEntry(entryId)
                    showConfirmDelete = false
                    onDeleted()
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { showConfirmDelete = false }) { Text("Cancel") } },
        )
    }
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
            label = { Text("Login") },
        )
        SegmentedButton(
            selected = selected == EntryType.CARD,
            onClick = { onSelect(EntryType.CARD) },
            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
            border = SegmentedButtonDefaults.borderStroke(color = MaterialTheme.colorScheme.outlineVariant),
            label = { Text("Card") },
        )
    }
}

@Composable
private fun FormSectionLabel(text: String) {
    Text(
        text.uppercase(), style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
    )
}

/** A grouped white-on-gray card, matching the Swift app's rounded form sections. */
@Composable
private fun FormSection(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 4.dp), content = content)
    }
}

/** A borderless white field inside a [FormSection], mirroring the Swift grouped-row style. */
@Composable
private fun FormField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    keyboardType: KeyboardType = KeyboardType.Text,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailingIcon: (@Composable () -> Unit)? = null,
    minLines: Int = 1,
    showDivider: Boolean = true,
) {
    TextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = { Text(placeholder, color = MaterialTheme.colorScheme.onSurfaceVariant) },
        singleLine = minLines == 1,
        minLines = minLines,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        visualTransformation = visualTransformation,
        trailingIcon = trailingIcon,
        shape = RoundedCornerShape(10.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surface,
            unfocusedContainerColor = MaterialTheme.colorScheme.surface,
            disabledContainerColor = MaterialTheme.colorScheme.surface,
            focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
            unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
    )
    if (showDivider) Spacer(Modifier.height(1.dp))
}

@Composable
private fun RevealCopyIcons(revealed: Boolean, onToggleReveal: () -> Unit, value: String, clipboard: androidx.compose.ui.platform.ClipboardManager) {
    Row {
        IconButton(onClick = onToggleReveal) {
            Icon(if (revealed) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = "Toggle visibility")
        }
        IconButton(onClick = { clipboard.setText(AnnotatedString(value)) }) {
            Icon(Icons.Filled.ContentCopy, contentDescription = "Copy")
        }
    }
}

@Composable
private fun SettingsDialog(db: VaultDatabase, dek: ByteArray, onDismiss: () -> Unit, onLock: () -> Unit) {
    var showJoinSync by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val securityLogger = remember { fr.tducray.mypwdtool.security.SecurityEventLogger(db, dek) }
    val store = remember { SyncStore(db, dek) }
    var syncStatus by remember { mutableStateOf<String?>(null) }
    var pairingCode by remember { mutableStateOf("") }
    var deviceName by remember { mutableStateOf(android.os.Build.MODEL ?: "Android") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Settings") },
        text = {
            Column {
                Text("Sync", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                if (store.isConfigured) {
                    Text("Sync is enabled.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (showJoinSync) {
                    OutlinedTextField(value = deviceName, onValueChange = { deviceName = it }, label = { Text("This device's name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = pairingCode, onValueChange = { pairingCode = it }, label = { Text("Pairing code") }, modifier = Modifier.fillMaxWidth())
                    syncStatus?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    Button(onClick = {
                        scope.launch {
                            try {
                                val syncManager = SyncManager(db, store, dek, platform = "Android", clientVersion = "1.1", securityLogger = securityLogger)
                                syncManager.joinGroup(pairingCode.trim(), deviceName.trim())
                                syncStatus = "Joined!"
                                showJoinSync = false
                            } catch (e: Exception) {
                                syncStatus = "Failed: ${e.message}"
                            }
                        }
                    }) { Text("Join") }
                } else {
                    TextButton(onClick = { showJoinSync = true }) { Text("Join a sync group") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onLock) { Text("Lock vault") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
