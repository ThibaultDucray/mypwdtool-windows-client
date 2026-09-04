package fr.tducray.mypwdtool.android

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import fr.tducray.mypwdtool.backup.BackupError
import fr.tducray.mypwdtool.backup.BackupManager
import fr.tducray.mypwdtool.backup.CSVImporter
import fr.tducray.mypwdtool.security.SecurityEventLogger
import fr.tducray.mypwdtool.security.SecurityEventType
import fr.tducray.mypwdtool.sync.SyncManager
import fr.tducray.mypwdtool.vault.VaultDatabase
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Port of `Views/BackupView.swift` — same three sections as desktopApp's BackupDialog.kt
 * (encrypted .mptbak export, plain .json export, CSV/backup import with auto-detection), using
 * Android's Storage Access Framework (CreateDocument/OpenDocument) instead of java.awt.FileDialog.
 */
@Composable
fun BackupScreen(db: VaultDatabase, dek: ByteArray, syncManager: SyncManager, securityLogger: SecurityEventLogger, onImported: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    var encPassword by remember { mutableStateOf("") }
    var encPasswordConfirm by remember { mutableStateOf("") }
    var plainConfirmed by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var successMessage by remember { mutableStateOf<String?>(null) }
    var pendingExportData by remember { mutableStateOf<ByteArray?>(null) }
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var pendingImportExtension by remember { mutableStateOf("") }
    var showImportPassword by remember { mutableStateOf(false) }
    var importPassword by remember { mutableStateOf("") }
    var showFormatInfo by remember { mutableStateOf(false) }

    fun isoDate(): String = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)

    fun readBytes(uri: Uri): ByteArray? =
        runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()

    fun extensionOf(uri: Uri): String {
        val displayName = runCatching {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment
        return displayName?.substringAfterLast('.', "")?.lowercase() ?: ""
    }

    fun runImport(data: ByteArray, extension: String, password: String?) {
        try {
            if (extension == "csv") {
                val vaultId = db.vaultId?.toString() ?: throw BackupError.NotUnlocked
                val result = CSVImporter.importEntries(data, dek, vaultId)
                result.entries.forEach { db.insertEntry(it); syncManager.enqueueUpsert(it) }
                securityLogger.log(SecurityEventType.CSV_IMPORTED, detail = "${result.imported}")
                onImported()
                successMessage = buildString {
                    append("${result.imported} entries imported.")
                    if (result.totpImported > 0) append(" ${result.totpImported} with 2FA.")
                    if (result.skipped > 0) append(" ${result.skipped} rows skipped (empty).")
                }
            } else {
                val result = BackupManager.importBackup(db, dek, syncManager, data, password)
                securityLogger.log(SecurityEventType.BACKUP_IMPORTED, detail = "${result.imported} imported, ${result.skipped} skipped")
                onImported()
                successMessage = "${result.imported} entries imported, ${result.skipped} skipped."
            }
        } catch (e: Exception) {
            errorMessage = e.message ?: e.javaClass.simpleName
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val data = pendingExportData
        pendingExportData = null
        if (uri != null && data != null) {
            runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(data) } }
                .onFailure { errorMessage = it.message ?: it.javaClass.simpleName }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val data = readBytes(uri) ?: run { errorMessage = "Couldn't read file"; return@rememberLauncherForActivityResult }
        val extension = extensionOf(uri)
        if (extension == "csv") {
            runImport(data, "csv", null)
        } else if (BackupManager.isEncrypted(data)) {
            pendingImportUri = uri
            pendingImportExtension = extension
            importPassword = ""
            showImportPassword = true
        } else {
            runImport(data, extension, null)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
                title = { Text("Backup & Export", fontWeight = FontWeight.Bold) },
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
            FormSectionLabel("Encrypted backup (.mptbak)")
            FormSection {
                FormField(
                    encPassword, { encPassword = it }, "Password",
                    visualTransformation = PasswordVisualTransformation(),
                )
                FormField(
                    encPasswordConfirm, { encPasswordConfirm = it }, "Confirm password",
                    visualTransformation = PasswordVisualTransformation(), showDivider = false,
                )
            }
            Spacer(Modifier.height(8.dp))
            Button(
                enabled = encPassword.isNotEmpty() && encPassword == encPasswordConfirm,
                onClick = {
                    try {
                        val data = BackupManager.exportEncrypted(db, dek, encPassword)
                        pendingExportData = data
                        exportLauncher.launch("mypwdtool-backup-${isoDate()}.mptbak")
                        securityLogger.log(SecurityEventType.BACKUP_EXPORTED, detail = "encrypted")
                        encPassword = ""; encPasswordConfirm = ""
                    } catch (e: Exception) {
                        errorMessage = e.message ?: e.javaClass.simpleName
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Export encrypted backup")
            }
            Text(
                "Protected with AES-256-GCM. You will need this password to restore.",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp, start = 4.dp),
            )

            Spacer(Modifier.height(20.dp))
            FormSectionLabel("Unencrypted export (.json)")
            FormSection {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Warning, contentDescription = null, tint = Color(0xFFFF9800), modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "This file will contain all your passwords in plain text. Store it in a secure location immediately after export.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("I understand this is an unencrypted file", modifier = Modifier.weight(1f))
                    Switch(checked = plainConfirmed, onCheckedChange = { plainConfirmed = it })
                }
                Spacer(Modifier.height(8.dp))
            }
            Spacer(Modifier.height(8.dp))
            Button(
                enabled = plainConfirmed,
                onClick = {
                    try {
                        val data = BackupManager.exportPlain(db, dek)
                        pendingExportData = data
                        exportLauncher.launch("mypwdtool-export-${isoDate()}.json")
                        securityLogger.log(SecurityEventType.BACKUP_EXPORTED, detail = "plain")
                        plainConfirmed = false
                    } catch (e: Exception) {
                        errorMessage = e.message ?: e.javaClass.simpleName
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.InsertDriveFile, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Export plain JSON")
            }

            Spacer(Modifier.height(20.dp))
            FormSectionLabel("Import")
            OutlinedButton(
                onClick = { importLauncher.launch(arrayOf("*/*")) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Import backup or export file")
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "CSV — auto-detects Chrome, Firefox, Safari, 1Password, Bitwarden exports, or use: Title, URL, Username, Password, Notes",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "Accepts .mptbak (encrypted), .json (plain), and .csv. Existing entries are never overwritten.",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )

            Spacer(Modifier.height(20.dp))
            FormSection {
                SettingsRow(Icons.Filled.InsertDriveFile, "About the backup format", { showFormatInfo = true })
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showImportPassword) {
        AlertDialog(
            onDismissRequest = { showImportPassword = false; pendingImportUri = null },
            title = { Text("Encrypted backup") },
            text = {
                Column {
                    Text("Enter the password used when the backup was created.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = importPassword, onValueChange = { importPassword = it }, label = { Text("Backup password") },
                        visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = importPassword.isNotEmpty(),
                    onClick = {
                        val uri = pendingImportUri
                        val extension = pendingImportExtension
                        showImportPassword = false
                        if (uri != null) {
                            val data = readBytes(uri)
                            if (data != null) runImport(data, extension, importPassword)
                        }
                        pendingImportUri = null
                    },
                ) { Text("Import") }
            },
            dismissButton = { TextButton(onClick = { showImportPassword = false; pendingImportUri = null }) { Text("Cancel") } },
        )
    }

    errorMessage?.let { msg ->
        AlertDialog(
            onDismissRequest = { errorMessage = null },
            title = { Text("Error") },
            text = { Text(msg) },
            confirmButton = { TextButton(onClick = { errorMessage = null }) { Text("OK") } },
        )
    }

    successMessage?.let { msg ->
        AlertDialog(
            onDismissRequest = { successMessage = null },
            title = { Text("Import complete") },
            text = { Text(msg) },
            confirmButton = { TextButton(onClick = { successMessage = null }) { Text("OK") } },
        )
    }

    if (showFormatInfo) {
        BackupFormatInfoDialog(onDismiss = { showFormatInfo = false })
    }
}

/** Trimmed port of Swift's BackupFormatInfoView — structure + AAD/KDF facts, matching
 * desktopApp's own trim (the Python decrypt snippet and per-source CSV breakdown are reference
 * material better suited to the website's docs). */
@Composable
private fun BackupFormatInfoDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Backup format") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text("Encrypted backup (.mptbak)", fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "A standard JSON file with one AES-256-GCM encrypted field (payload). The key is derived from your password using PBKDF2-SHA256 (400,000 iterations). Decryptable with any language supporting these primitives — no special software needed.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(8.dp))
                Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp)).padding(8.dp)) {
                    Text(
                        "payload bytes: 0x01 | nonce(12 B) | ciphertext | GCM tag(16 B)\nAAD: \"mypwdtool-backup-v1\"",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text("Plain export (.json)", fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Identical outer structure, but payload is replaced by a vault_id field and a cleartext entries array. Open with any text editor.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(12.dp))
                Text("Generic CSV", fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Any CSV with a header row containing: Title (or Name), URL, Username, Password, Notes. Chrome, Firefox, Safari, 1Password, and Bitwarden exports are auto-detected by their own column names.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
