package fr.tducray.mypwdtool.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import fr.tducray.mypwdtool.crypto.CryptoManager
import fr.tducray.mypwdtool.vault.Entry
import fr.tducray.mypwdtool.vault.EntryType
import fr.tducray.mypwdtool.vault.VaultDatabase
import java.nio.file.Files
import java.nio.file.Paths
import java.time.Instant
import java.util.UUID
import javax.crypto.AEADBadTagException

/**
 * Compose Multiplatform Desktop UI, styled after the macOS/iOS app's `EntryListView`/
 * `EntryDetailView` (per explicit user direction — see `feedback_windows_ui_style.md` in memory):
 * a sidebar list (favicon-style rounded icon, bold name, secondary subtitle, trailing favorite
 * star) next to an inline detail pane (segmented Login/Card pills, name+icon header, grouped
 * field cards, Save/favorite in the top-right) — not a full-screen push navigation. Deliberately
 * minimal for this pass: no TOTP/passkey/health-check/breach-check/vault-transfer (all out of v1
 * scope, see `project_windows_client_scope.md`), no real favicon fetching yet (gradient fallback
 * tile only, see [EntryIcon]).
 */
fun main() = application {
    Window(onCloseRequest = ::exitApplication, title = "MyPwdTool") {
        MaterialTheme(colorScheme = appColorScheme) {
            AppRoot()
        }
    }
}

private val appColorScheme = lightColorScheme(
    primary = Color(0xFF5457E6),
    surfaceVariant = Color(0xFFF3F3F6),
    background = Color.White,
    surface = Color.White,
)

private val vaultPath: String by lazy {
    val dir = Paths.get(System.getProperty("user.home"), ".mypwdtool")
    Files.createDirectories(dir)
    dir.resolve("vault.sqlite").toString()
}

@Composable
private fun AppRoot() {
    val db = remember { VaultDatabase.open(vaultPath) }
    var dek by remember { mutableStateOf<ByteArray?>(null) }

    val currentDek = dek
    if (currentDek == null) {
        UnlockScreen(db = db, onUnlocked = { dek = it })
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

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.width(360.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(if (isNewVault) "Create your vault" else "Unlock your vault", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(24.dp))
            OutlinedTextField(
                value = password,
                onValueChange = { password = it; error = null },
                label = { Text("Master password") },
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (isNewVault) {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = { confirmPassword = it; error = null },
                    label = { Text("Confirm password") },
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            error?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = {
                    if (isNewVault) {
                        if (password.isEmpty()) {
                            error = "Password can't be empty"
                        } else if (password != confirmPassword) {
                            error = "Passwords don't match"
                        } else {
                            val salt = CryptoManager.generateSalt()
                            val kek = CryptoManager.deriveKey(password, salt, 400_000)
                            val dek = CryptoManager.generateDEK()
                            val wrapped = CryptoManager.wrapDEK(dek, kek)
                            db.saveV1Keys(UUID.randomUUID(), salt, 400_000, wrapped)
                            onUnlocked(dek)
                        }
                    } else {
                        val params = db.getKDFParams()
                        val wrapped = db.getWrappedDEK()
                        if (params == null || wrapped == null) {
                            error = "Vault is corrupted — missing keys"
                        } else {
                            try {
                                val kek = CryptoManager.deriveKey(password, params.salt, params.iterations)
                                val dek = CryptoManager.unwrapDEK(wrapped, kek)
                                onUnlocked(dek)
                            } catch (e: AEADBadTagException) {
                                error = "Wrong password"
                            } catch (e: Exception) {
                                error = "Wrong password"
                            }
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (isNewVault) "Create vault" else "Unlock")
            }
        }
    }
}

/**
 * A single shape for both "editing an existing entry" and "creating a new one" — deliberately
 * NOT a sealed class with separate New/Existing branches rendered from different `when` arms.
 * Two different call sites for [EntryDetailPane] would put it in two different Compose slot-table
 * groups, so saving a new entry (which flips `isNew` false but keeps the same `id`, see
 * `EntryDetailPane.save()`) would force a full dispose+recreate of that subtree — including the
 * Save button that's still mid-click. On macOS that trips a real Compose Desktop bug
 * (`LayoutNode should be attached to an owner`, from the accessibility bridge querying a node
 * that's being torn down). One call site + a stable `id` across the New→Existing transition
 * avoids the remount entirely.
 */
private data class Selection(val id: UUID, val isNew: Boolean, val draft: Entry? = null)

@Composable
private fun VaultScreen(db: VaultDatabase, dek: ByteArray, onLock: () -> Unit) {
    var entries by remember { mutableStateOf(db.fetchAllEntries()) }
    var query by remember { mutableStateOf("") }
    var selection by remember { mutableStateOf<Selection?>(null) }
    var isCurrentEntryDirty by remember { mutableStateOf(false) }
    var pendingSelectionChange by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun refresh() { entries = db.fetchAllEntries() }

    /** Gates any navigation away from the current entry — if it has unsaved edits, defer the
     * change behind a discard-confirm dialog instead of silently losing them. */
    fun requestSelectionChange(change: () -> Unit) {
        if (isCurrentEntryDirty) {
            pendingSelectionChange = change
        } else {
            change()
        }
    }

    val filtered = remember(entries, query) {
        val q = query.trim().lowercase()
        val base = if (q.isEmpty()) entries else entries.filter {
            it.name.lowercase().contains(q) ||
                (it.username?.lowercase()?.contains(q) == true) ||
                it.websites.any { w -> w.lowercase().contains(q) }
        }
        base.sortedWith(compareByDescending<Entry> { it.isFavorite }.thenBy { it.name.lowercase() })
    }

    Row(Modifier.fillMaxSize()) {
        Column(
            Modifier.width(320.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("MyPwdTool", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = {
                    requestSelectionChange {
                        val draft = Entry(name = "", createdAt = Instant.now(), updatedAt = Instant.now())
                        selection = Selection(id = draft.id, isNew = true, draft = draft)
                    }
                }) { Icon(Icons.Filled.Add, contentDescription = "Add entry") }
                TextButton(onClick = onLock) { Text("Lock") }
            }
            Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(4.dp))
            if (filtered.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text("No entries yet", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            } else {
                LazyColumn {
                    items(filtered, key = { it.id }) { entry ->
                        val isSelected = selection?.let { !it.isNew && it.id == entry.id } == true
                        EntryRow(
                            entry = entry,
                            isSelected = isSelected,
                            onClick = { requestSelectionChange { selection = Selection(id = entry.id, isNew = false) } },
                        )
                    }
                }
            }
        }
        VerticalDivider()
        Box(Modifier.weight(1f).fillMaxHeight()) {
            val sel = selection
            val currentEntry = when {
                sel == null -> null
                sel.isNew -> sel.draft
                else -> entries.firstOrNull { it.id == sel.id }
            }
            if (sel == null || currentEntry == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Select an entry", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                EntryDetailPane(
                    key = sel.id,
                    entry = currentEntry,
                    db = db,
                    dek = dek,
                    isNew = sel.isNew,
                    onSaved = { saved -> refresh(); selection = Selection(id = saved.id, isNew = false) },
                    onDeleted = { refresh(); selection = null },
                    onDirtyChanged = { isCurrentEntryDirty = it },
                )
            }
        }
    }

    val pending = pendingSelectionChange
    if (pending != null) {
        AlertDialog(
            onDismissRequest = { pendingSelectionChange = null },
            title = { Text("Discard changes?") },
            text = { Text("This entry has unsaved changes that will be lost.") },
            confirmButton = {
                TextButton(onClick = {
                    isCurrentEntryDirty = false
                    pendingSelectionChange = null
                    pending()
                }) { Text("Discard") }
            },
            dismissButton = {
                TextButton(onClick = { pendingSelectionChange = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun EntryRow(entry: Entry, isSelected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent)
            .clickableRow(onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EntryIcon(entry.entryType)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                entry.name,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
            val subtitle = entry.username ?: entry.website
            if (!subtitle.isNullOrEmpty()) {
                Text(
                    subtitle,
                    fontSize = 12.sp,
                    color = if (isSelected) Color.White.copy(alpha = 0.85f) else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        if (entry.isFavorite) {
            Icon(
                Icons.Filled.Star,
                contentDescription = null,
                tint = if (isSelected) Color.White else Color(0xFFFFC107),
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

private fun Modifier.clickableRow(onClick: () -> Unit): Modifier =
    this.then(Modifier.clickable(onClick = onClick))

@Composable
private fun EntryDetailPane(
    key: UUID,
    entry: Entry,
    db: VaultDatabase,
    dek: ByteArray,
    isNew: Boolean,
    onSaved: (Entry) -> Unit,
    onDeleted: () -> Unit,
    onDirtyChanged: (Boolean) -> Unit = {},
) {
    val clipboard = LocalClipboardManager.current
    val vaultId = db.vaultId?.toString() ?: "unknown-vault"

    fun dec(blob: String?, field: String): String =
        blob?.let { CryptoManager.decrypt(it, dek, CryptoManager.aad(vaultId, entry.id.toString(), field)) } ?: ""

    var entryType by remember(key) { mutableStateOf(entry.entryType) }
    var name by remember(key) { mutableStateOf(entry.name) }
    var username by remember(key) { mutableStateOf(entry.username ?: "") }
    var websites by remember(key) { mutableStateOf(entry.websites.ifEmpty { listOf("") }) }
    var password by remember(key) { mutableStateOf(dec(entry.encryptedPassword, "password")) }
    var note by remember(key) { mutableStateOf(dec(entry.encryptedNote, "note")) }
    var cardNumber by remember(key) { mutableStateOf(dec(entry.encryptedCardNumber, "cardNumber")) }
    var cardExpiry by remember(key) { mutableStateOf(dec(entry.encryptedCardExpiry, "cardExpiry")) }
    var cardCvv by remember(key) { mutableStateOf(dec(entry.encryptedCardCVV, "cardCvv")) }
    var cardPin by remember(key) { mutableStateOf(dec(entry.encryptedCardPin, "cardPin")) }
    var isFavorite by remember(key) { mutableStateOf(entry.isFavorite) }
    var showPassword by remember(key) { mutableStateOf(false) }
    var showCvv by remember(key) { mutableStateOf(false) }
    var showPin by remember(key) { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var isDirty by remember(key) { mutableStateOf(isNew) }
    LaunchedEffect(isDirty) { onDirtyChanged(isDirty) }

    fun <T> dirty(set: (T) -> Unit): (T) -> Unit = { isDirty = true; set(it) }

    fun enc(plain: String, field: String): String? =
        plain.takeIf { it.isNotEmpty() }?.let { CryptoManager.encrypt(it, dek, CryptoManager.aad(vaultId, entry.id.toString(), field)) }

    fun save() {
        val now = Instant.now()
        val toSave = entry.copy(
            name = name,
            username = username.takeIf { it.isNotEmpty() },
            websites = websites.map { it.trim() }.filter { it.isNotEmpty() },
            encryptedPassword = enc(password, "password"),
            encryptedNote = enc(note, "note"),
            encryptedCardNumber = enc(cardNumber, "cardNumber"),
            encryptedCardExpiry = enc(cardExpiry, "cardExpiry"),
            encryptedCardCVV = enc(cardCvv, "cardCvv"),
            encryptedCardPin = enc(cardPin, "cardPin"),
            entryType = entryType,
            isFavorite = isFavorite,
            updatedAt = now,
        )
        if (isNew) db.insertEntry(toSave) else db.updateEntry(toSave)
        isDirty = false
        onSaved(toSave)
    }

    fun toggleFavorite() {
        val newValue = !isFavorite
        isFavorite = newValue
        if (!isNew) {
            val updated = entry.copy(isFavorite = newValue, updatedAt = Instant.now())
            db.updateEntry(updated)
            onSaved(updated)
        }
    }

    val scrollState = rememberScrollState()
    Column(Modifier.fillMaxSize().padding(24.dp).verticalScroll(scrollState)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (isNew) "New entry" else entry.name,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { save() }, enabled = name.isNotBlank() && isDirty) { Text("Save") }
            if (!isNew) {
                IconButton(onClick = { toggleFavorite() }) {
                    Icon(
                        if (isFavorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                        contentDescription = "Favorite",
                        tint = if (isFavorite) Color(0xFFFFC107) else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))

        SegmentedTypePicker(entryType, onChange = dirty { entryType = it })
        Spacer(Modifier.height(16.dp))

        SectionCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                EntryIcon(entryType)
                Spacer(Modifier.width(12.dp))
                BasicFieldBox(value = name, onValueChange = dirty { name = it }, placeholder = "Name", modifier = Modifier.weight(1f))
            }
        }
        Spacer(Modifier.height(16.dp))

        if (entryType == EntryType.LOGIN) {
            SectionLabel("General")
            SectionCard {
                FieldBox("Username", username, dirty { username = it }, trailing = {
                    CopyIconButton(clipboard, username)
                })
                websites.forEachIndexed { idx, url ->
                    Spacer(Modifier.height(8.dp))
                    FieldBox("URL", url, dirty { newVal -> websites = websites.toMutableList().also { it[idx] = newVal } }, trailing = {
                        if (websites.size > 1) {
                            IconButton(onClick = { isDirty = true; websites = websites.toMutableList().also { it.removeAt(idx) } }) {
                                Icon(Icons.Filled.RemoveCircle, contentDescription = "Remove", tint = MaterialTheme.colorScheme.error)
                            }
                        }
                    })
                }
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = { isDirty = true; websites = websites + "" }) {
                    Icon(Icons.Filled.AddCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Add URL")
                }
            }
            Spacer(Modifier.height(16.dp))

            SectionLabel("Password")
            SectionCard {
                FieldBox(
                    "Password", password, dirty { password = it },
                    isPassword = !showPassword,
                    trailing = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = "Toggle visibility")
                        }
                        CopyIconButton(clipboard, password)
                        IconButton(onClick = { isDirty = true; password = generatePassword() }) {
                            Icon(Icons.Filled.Casino, contentDescription = "Generate")
                        }
                    },
                )
            }
            Spacer(Modifier.height(16.dp))
        }

        if (entryType == EntryType.CARD) {
            SectionLabel("Credit Card")
            SectionCard {
                FieldBox("Number", formatCardNumber(cardNumber), dirty { cardNumber = it.filter(Char::isDigit).take(19) }, trailing = {
                    CopyIconButton(clipboard, cardNumber)
                })
                Spacer(Modifier.height(8.dp))
                FieldBox("Expires", cardExpiry, dirty { cardExpiry = it })
                Spacer(Modifier.height(8.dp))
                FieldBox("CVV", cardCvv, dirty { cardCvv = it }, isPassword = !showCvv, trailing = {
                    IconButton(onClick = { showCvv = !showCvv }) {
                        Icon(if (showCvv) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = "Toggle visibility")
                    }
                })
                Spacer(Modifier.height(8.dp))
                FieldBox("PIN", cardPin, dirty { cardPin = it }, isPassword = !showPin, trailing = {
                    IconButton(onClick = { showPin = !showPin }) {
                        Icon(if (showPin) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = "Toggle visibility")
                    }
                })
            }
            Spacer(Modifier.height(16.dp))
        }

        SectionLabel("Note")
        SectionCard {
            OutlinedTextField(
                value = note,
                onValueChange = dirty { note = it },
                modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp),
                colors = noteFieldColors(),
            )
        }

        if (!isNew) {
            Spacer(Modifier.height(16.dp))
            SectionLabel("Information")
            SectionCard {
                Text("Created: ${entry.createdAt}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Updated: ${entry.updatedAt}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(16.dp))
            OutlinedButton(
                onClick = { showDeleteConfirm = true },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Delete Entry")
            }
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete this entry?") },
            confirmButton = {
                TextButton(onClick = { db.deleteEntry(entry.id); showDeleteConfirm = false; onDeleted() }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { showDeleteConfirm = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SegmentedTypePicker(selected: EntryType, onChange: (EntryType) -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(4.dp),
    ) {
        listOf(EntryType.LOGIN to "Login", EntryType.CARD to "Card").forEach { (type, label) ->
            val isSelected = selected == type
            Box(
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isSelected) Color.White else Color.Transparent)
                    .clickableRow { onChange(type) }
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            ) {
                Text(label, fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 6.dp))
}

@Composable
private fun SectionCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(16.dp),
        content = content,
    )
}

@Composable
private fun BasicFieldBox(value: String, onValueChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = { Text(placeholder) },
        textStyle = MaterialTheme.typography.titleMedium,
        singleLine = true,
        shape = RoundedCornerShape(8.dp),
        colors = fieldColors(),
        modifier = modifier,
    )
}

@Composable
private fun FieldBox(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    isPassword: Boolean = false,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Column {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                shape = RoundedCornerShape(8.dp),
                colors = fieldColors(),
                visualTransformation = if (isPassword) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                modifier = Modifier.weight(1f),
            )
            trailing?.invoke(this)
        }
    }
}

/** Flat, borderless — fields sit directly on the surrounding [SectionCard]'s grey background,
 * matching the iOS/macOS style (no per-field white box, just a caption above plain text). */
@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    unfocusedContainerColor = Color.Transparent,
    focusedContainerColor = Color.Transparent,
    unfocusedBorderColor = Color.Transparent,
    focusedBorderColor = Color.Transparent,
)

/** The Note field is the one exception — it keeps a distinct white bordered box in both the
 * macOS and iOS screenshots. */
@Composable
private fun noteFieldColors() = OutlinedTextFieldDefaults.colors(
    unfocusedContainerColor = Color.White,
    focusedContainerColor = Color.White,
    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
    focusedBorderColor = MaterialTheme.colorScheme.primary,
)

@Composable
private fun CopyIconButton(clipboard: androidx.compose.ui.platform.ClipboardManager, value: String) {
    var copied by remember { mutableStateOf(false) }
    IconButton(onClick = {
        clipboard.setText(AnnotatedString(value))
        copied = true
    }) {
        Icon(if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy, contentDescription = "Copy", tint = if (copied) Color(0xFF34A853) else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun formatCardNumber(digits: String): String =
    digits.filter(Char::isDigit).chunked(4).joinToString(" ")

private fun generatePassword(length: Int = 20): String {
    val chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789!@#$%^&*-_=+"
    val random = java.security.SecureRandom()
    return (1..length).map { chars[random.nextInt(chars.length)] }.joinToString("")
}
