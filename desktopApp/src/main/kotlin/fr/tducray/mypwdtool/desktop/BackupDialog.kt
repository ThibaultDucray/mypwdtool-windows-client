package fr.tducray.mypwdtool.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.tducray.mypwdtool.backup.BackupError
import fr.tducray.mypwdtool.backup.BackupManager
import fr.tducray.mypwdtool.backup.CSVImporter
import fr.tducray.mypwdtool.security.SecurityEventLogger
import fr.tducray.mypwdtool.security.SecurityEventType
import fr.tducray.mypwdtool.shared.resources.*
import fr.tducray.mypwdtool.sync.SyncManager
import fr.tducray.mypwdtool.vault.VaultDatabase
import org.jetbrains.compose.resources.stringResource
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.io.FilenameFilter
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Port of `Views/BackupView.swift` — encrypted (.mptbak) and plain (.json) export, CSV/backup
 * import with auto-format-detection. Uses `java.awt.FileDialog` for save/open (no Compose Desktop
 * built-in file picker; matches this app's existing AWT usage for the system browser/icon work).
 */
@Composable
fun BackupDialog(db: VaultDatabase, dek: ByteArray, syncManager: SyncManager, securityLogger: SecurityEventLogger, onImported: () -> Unit, onDismiss: () -> Unit) {
    var encPassword by remember { mutableStateOf("") }
    var encPasswordConfirm by remember { mutableStateOf("") }
    var plainConfirmed by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var successMessage by remember { mutableStateOf<String?>(null) }
    var pendingImportFile by remember { mutableStateOf<File?>(null) }
    var showImportPassword by remember { mutableStateOf(false) }
    var importPassword by remember { mutableStateOf("") }
    var showFormatInfo by remember { mutableStateOf(false) }

    val csvImportedTemplate = stringResource(Res.string.backup_csv_result_imported)
    val csvTotpTemplate = stringResource(Res.string.backup_csv_result_totp)
    val csvSkippedTemplate = stringResource(Res.string.backup_csv_result_skipped)
    val importedSkippedTemplate = stringResource(Res.string.backup_result_imported_skipped)

    fun isoDate(): String = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)

    fun runImport(data: ByteArray, extension: String, password: String?) {
        try {
            if (extension == "csv") {
                val vaultId = db.vaultId?.toString() ?: throw BackupError.NotUnlocked
                val result = CSVImporter.importEntries(data, dek, vaultId)
                result.entries.forEach { db.insertEntry(it); syncManager.enqueueUpsert(it) }
                securityLogger.log(SecurityEventType.CSV_IMPORTED, detail = "${result.imported}")
                onImported()
                successMessage = buildString {
                    append(csvImportedTemplate.format(result.imported))
                    if (result.totpImported > 0) append(csvTotpTemplate.format(result.totpImported))
                    if (result.skipped > 0) append(csvSkippedTemplate.format(result.skipped))
                }
            } else {
                val result = BackupManager.importBackup(db, dek, syncManager, data, password)
                securityLogger.log(SecurityEventType.BACKUP_IMPORTED, detail = "${result.imported} imported, ${result.skipped} skipped")
                onImported()
                successMessage = importedSkippedTemplate.format(result.imported, result.skipped)
            }
        } catch (e: Exception) {
            errorMessage = e.message ?: e.javaClass.simpleName
        }
    }

    fun pickImportFile() {
        val dialog = FileDialog(null as Frame?, "Import backup or export file", FileDialog.LOAD)
        dialog.filenameFilter = FilenameFilter { _, name -> name.endsWith(".mptbak") || name.endsWith(".json") || name.endsWith(".csv") }
        dialog.isVisible = true
        val fileName = dialog.file ?: return
        val file = File(dialog.directory, fileName)
        val data = file.readBytes()
        val extension = file.extension.lowercase()
        if (extension == "csv") {
            runImport(data, "csv", null)
        } else if (BackupManager.isEncrypted(data)) {
            pendingImportFile = file
            importPassword = ""
            showImportPassword = true
        } else {
            runImport(data, extension, null)
        }
    }

    fun exportToFile(data: ByteArray, defaultName: String) {
        val dialog = FileDialog(null as Frame?, "Export", FileDialog.SAVE)
        dialog.file = defaultName
        dialog.isVisible = true
        val fileName = dialog.file ?: return
        val file = File(dialog.directory, fileName)
        file.writeBytes(data)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.settings_backup_export)) },
        text = {
            val scrollState = rememberScrollState()
            Column(Modifier.width(460.dp)) {
            Box(Modifier.heightIn(max = 480.dp)) {
            Column(Modifier.verticalScroll(scrollState).padding(end = 8.dp)) {
                SectionLabel(stringResource(Res.string.backup_encrypted_section))
                SettingsCard {
                    OutlinedTextField(
                        value = encPassword, onValueChange = { encPassword = it }, label = { Text(stringResource(Res.string.field_password), fontSize = 13.sp) },
                        visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = encPasswordConfirm, onValueChange = { encPasswordConfirm = it }, label = { Text(stringResource(Res.string.field_confirm_password), fontSize = 13.sp) },
                        visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(
                        enabled = encPassword.isNotEmpty() && encPassword == encPasswordConfirm,
                        onClick = {
                            try {
                                val data = BackupManager.exportEncrypted(db, dek, encPassword)
                                exportToFile(data, "mypwdtool-backup-${isoDate()}.mptbak")
                                securityLogger.log(SecurityEventType.BACKUP_EXPORTED, detail = "encrypted")
                                encPassword = ""; encPasswordConfirm = ""
                            } catch (e: Exception) {
                                errorMessage = e.message ?: e.javaClass.simpleName
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(Res.string.backup_export_encrypted_button), fontSize = 13.sp)
                    }
                }
                Text(
                    stringResource(Res.string.backup_encrypted_note),
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, start = 4.dp),
                )

                Spacer(Modifier.height(16.dp))
                SectionLabel(stringResource(Res.string.backup_plain_section))
                SettingsCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Warning, contentDescription = null, tint = Color(0xFFFF9800), modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(Res.string.backup_plain_warning),
                            fontSize = 12.sp, modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = plainConfirmed, onCheckedChange = { plainConfirmed = it })
                        Text(stringResource(Res.string.backup_plain_confirm_checkbox), fontSize = 13.sp)
                    }
                    Spacer(Modifier.height(4.dp))
                    Button(
                        enabled = plainConfirmed,
                        onClick = {
                            try {
                                val data = BackupManager.exportPlain(db, dek)
                                exportToFile(data, "mypwdtool-export-${isoDate()}.json")
                                securityLogger.log(SecurityEventType.BACKUP_EXPORTED, detail = "plain")
                                plainConfirmed = false
                            } catch (e: Exception) {
                                errorMessage = e.message ?: e.javaClass.simpleName
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.InsertDriveFile, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(Res.string.backup_export_plain_button), fontSize = 13.sp)
                    }
                }

                Spacer(Modifier.height(16.dp))
                SectionLabel(stringResource(Res.string.backup_import_section))
                SettingsCard {
                    Button(onClick = { pickImportFile() }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(Res.string.backup_import_button), fontSize = 13.sp)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        stringResource(Res.string.backup_import_csv_hint),
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        stringResource(Res.string.backup_import_csv_columns),
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    stringResource(Res.string.backup_import_accepts_hint),
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, start = 4.dp),
                )

                Spacer(Modifier.height(16.dp))
                SettingsCard {
                    SettingsRow(icon = Icons.AutoMirrored.Filled.InsertDriveFile, label = stringResource(Res.string.backup_about_format), onClick = { showFormatInfo = true })
                }
            }
            androidx.compose.foundation.VerticalScrollbar(
                adapter = androidx.compose.foundation.rememberScrollbarAdapter(scrollState),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
            )
            }
            androidx.compose.material3.HorizontalDivider(Modifier.padding(top = 8.dp))
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.common_close)) } },
    )

    if (showImportPassword) {
        AlertDialog(
            onDismissRequest = { showImportPassword = false; pendingImportFile = null },
            title = { Text(stringResource(Res.string.backup_encrypted_dialog_title)) },
            text = {
                Column {
                    Text(stringResource(Res.string.backup_enter_password_hint), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = importPassword, onValueChange = { importPassword = it }, label = { Text(stringResource(Res.string.field_backup_password), fontSize = 13.sp) },
                        visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = importPassword.isNotEmpty(),
                    onClick = {
                        val file = pendingImportFile
                        showImportPassword = false
                        if (file != null) runImport(file.readBytes(), file.extension.lowercase(), importPassword)
                        pendingImportFile = null
                    },
                ) { Text(stringResource(Res.string.common_import)) }
            },
            dismissButton = { TextButton(onClick = { showImportPassword = false; pendingImportFile = null }) { Text(stringResource(Res.string.common_cancel)) } },
        )
    }

    errorMessage?.let { msg ->
        AlertDialog(
            onDismissRequest = { errorMessage = null },
            title = { Text(stringResource(Res.string.common_error)) },
            text = { Text(msg) },
            confirmButton = { TextButton(onClick = { errorMessage = null }) { Text(stringResource(Res.string.common_ok)) } },
        )
    }

    successMessage?.let { msg ->
        AlertDialog(
            onDismissRequest = { successMessage = null },
            title = { Text(stringResource(Res.string.backup_import_complete_title)) },
            text = { Text(msg) },
            confirmButton = { TextButton(onClick = { successMessage = null }) { Text(stringResource(Res.string.common_ok)) } },
        )
    }

    if (showFormatInfo) {
        BackupFormatInfoDialog(onDismiss = { showFormatInfo = false })
    }
}

/** Port of Swift's BackupFormatInfoView, trimmed to the essentials (structure + AAD/KDF facts) —
 * the Python decrypt-snippet and per-source CSV column breakdown are reference material better
 * suited to the website's own docs than a dialog; not reproduced here. */
@Composable
private fun BackupFormatInfoDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.backup_format_title)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).width(440.dp).verticalScroll(rememberScrollState())) {
                Text(stringResource(Res.string.backup_encrypted_section), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(Res.string.backup_format_encrypted_body),
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(8.dp))
                Column(
                    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp)).padding(8.dp),
                ) {
                    Text(
                        stringResource(Res.string.backup_format_payload_bytes),
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(stringResource(Res.string.backup_format_plain_heading), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(Res.string.backup_format_plain_body),
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(12.dp))
                Text(stringResource(Res.string.backup_format_csv_heading), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(Res.string.backup_format_csv_body),
                    fontSize = 12.sp,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.common_close)) } },
    )
}
