package fr.tducray.mypwdtool.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import fr.tducray.mypwdtool.crypto.CryptoManager
import fr.tducray.mypwdtool.vault.Entry
import fr.tducray.mypwdtool.vault.VaultDatabase
import java.nio.file.Files
import java.nio.file.Paths
import java.util.UUID
import javax.crypto.AEADBadTagException

/**
 * Compose Multiplatform Desktop scaffold — first UI slice, proves the vault layer end-to-end
 * (create/unlock a real vault, list/add/favorite/delete entries) rather than a "Hello World".
 * Deliberately minimal: no sync UI, no card entries, no favicons, no activity log yet — those
 * layer on top of this once the basic shell is confirmed working. See
 * `project_windows_client_scope.md` in memory for the full v1 feature list this is working
 * towards.
 */
fun main() = application {
    Window(onCloseRequest = ::exitApplication, title = "MyPwdTool") {
        MaterialTheme {
            AppRoot()
        }
    }
}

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
        Column(
            Modifier.width(360.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                if (isNewVault) "Create your vault" else "Unlock your vault",
                style = MaterialTheme.typography.headlineSmall,
            )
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

@Composable
private fun VaultScreen(db: VaultDatabase, dek: ByteArray, onLock: () -> Unit) {
    var entries by remember { mutableStateOf(db.fetchAllEntries()) }
    var query by remember { mutableStateOf("") }
    var showAddDialog by remember { mutableStateOf(false) }

    fun refresh() { entries = db.fetchAllEntries() }

    val vaultId = db.vaultId?.toString() ?: "unknown-vault"

    val filtered = remember(entries, query) {
        val q = query.trim().lowercase()
        val base = if (q.isEmpty()) entries else entries.filter {
            it.name.lowercase().contains(q) ||
                (it.username?.lowercase()?.contains(q) == true) ||
                it.websites.any { w -> w.lowercase().contains(q) }
        }
        base.sortedWith(compareByDescending<Entry> { it.isFavorite }.thenBy { it.name.lowercase() })
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("MyPwdTool") },
                actions = {
                    TextButton(onClick = onLock) { Text("Lock") }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showAddDialog = true }) {
                Icon(Icons.Filled.Add, contentDescription = "Add entry")
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().padding(16.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Search") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            if (filtered.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("No entries yet", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn {
                    items(filtered, key = { it.id }) { entry ->
                        EntryRow(
                            entry = entry,
                            onToggleFavorite = {
                                db.updateEntry(entry.copy(isFavorite = !entry.isFavorite, updatedAt = java.time.Instant.now()))
                                refresh()
                            },
                            onDelete = {
                                db.deleteEntry(entry.id)
                                refresh()
                            },
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AddEntryDialog(
            onDismiss = { showAddDialog = false },
            onSave = { name, username, website, password ->
                val id = UUID.randomUUID()
                val now = java.time.Instant.now()
                val encryptedPassword = password.takeIf { it.isNotEmpty() }?.let {
                    CryptoManager.encrypt(it, dek, CryptoManager.aad(vaultId, id.toString(), "password"))
                }
                db.insertEntry(
                    Entry(
                        id = id,
                        name = name,
                        username = username.takeIf { it.isNotEmpty() },
                        websites = website.takeIf { it.isNotEmpty() }?.let { listOf(it) } ?: emptyList(),
                        encryptedPassword = encryptedPassword,
                        createdAt = now,
                        updatedAt = now,
                    )
                )
                refresh()
                showAddDialog = false
            },
        )
    }
}

@Composable
private fun EntryRow(entry: Entry, onToggleFavorite: () -> Unit, onDelete: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onToggleFavorite) {
            Icon(
                if (entry.isFavorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                contentDescription = "Favorite",
                tint = if (entry.isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(Modifier.weight(1f)) {
            Text(entry.name, style = MaterialTheme.typography.bodyLarge)
            val subtitle = listOfNotNull(entry.username, entry.website).joinToString(" · ")
            if (subtitle.isNotEmpty()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        IconButton(onClick = onDelete) {
            Icon(Icons.Filled.Delete, contentDescription = "Delete")
        }
    }
}

@Composable
private fun AddEntryDialog(onDismiss: () -> Unit, onSave: (name: String, username: String, website: String, password: String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var website by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add entry") },
        text = {
            Column {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = username, onValueChange = { username = it }, label = { Text("Username") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = website, onValueChange = { website = it }, label = { Text("Website") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (name.isNotEmpty()) onSave(name, username, website, password) },
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
