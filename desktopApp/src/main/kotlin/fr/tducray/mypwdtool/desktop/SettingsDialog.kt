package fr.tducray.mypwdtool.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.tducray.mypwdtool.security.SecurityEventLogger
import fr.tducray.mypwdtool.vault.VaultDatabase

/**
 * Port of `Views/SettingsView.swift`'s "Security" + "About" sections, consolidated into one
 * dialog (per explicit direction, 2026-07-24) reachable via the sidebar gear icon — Activity Log
 * and Sync, previously their own top-bar icons, are entries here instead, along with the Help
 * menu's former "About MyPwdTool" (removed as a separate menu — not worth a whole menu bar for
 * one item).
 */
@Composable
fun SettingsDialog(
    db: VaultDatabase,
    dek: ByteArray,
    securityLogger: SecurityEventLogger,
    onShowActivityLog: () -> Unit,
    onShowSync: () -> Unit,
    onLockVault: () -> Unit,
    onDismiss: () -> Unit,
) {
    var interval by remember { mutableStateOf(getRequirePasswordInterval(db)) }
    var showIntervalMenu by remember { mutableStateOf(false) }
    var showChangePassword by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Settings") },
        text = {
            val scrollState = rememberScrollState()
            Box(Modifier.heightIn(max = 480.dp)) {
            Column(Modifier.verticalScroll(scrollState).padding(end = 8.dp)) {
                SectionLabel("Security")
                SettingsCard {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Require master password every", fontSize = 13.sp, modifier = Modifier.weight(1f))
                        Box {
                            TextButton(onClick = { showIntervalMenu = true }) {
                                Text(interval.displayName, fontSize = 13.sp)
                            }
                            DropdownMenu(expanded = showIntervalMenu, onDismissRequest = { showIntervalMenu = false }) {
                                RequirePasswordInterval.entries.forEach { option ->
                                    DropdownMenuItem(
                                        text = { Text(option.displayName, fontSize = 13.sp) },
                                        leadingIcon = if (option == interval) {
                                            { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                        } else null,
                                        onClick = {
                                            interval = option
                                            setRequirePasswordInterval(db, option)
                                            showIntervalMenu = false
                                        },
                                    )
                                }
                            }
                        }
                    }
                    SettingsDivider()
                    SettingsRow(icon = Icons.Filled.Key, label = "Change master password", onClick = { showChangePassword = true })
                    SettingsDivider()
                    SettingsRow(icon = Icons.Filled.Lock, label = "Lock vault", onClick = onLockVault, destructive = true)
                }

                Spacer(Modifier.height(16.dp))
                SectionLabel("Vault")
                SettingsCard {
                    SettingsRow(icon = Icons.Filled.History, label = "Activity Log", onClick = onShowActivityLog)
                    SettingsDivider()
                    SettingsRow(icon = Icons.Filled.CloudQueue, label = "Sync", onClick = onShowSync)
                }

                Spacer(Modifier.height(16.dp))
                SectionLabel("Chrome Extension (Windows)")
                SettingsCard {
                    var extensionId by remember { mutableStateOf(db.getSetting("chrome_extension_id") ?: "") }
                    var status by remember { mutableStateOf<String?>(null) }
                    Text(
                        "Load the extension unpacked from chrome://extensions (Developer mode), copy its ID, paste it here, then Register.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = extensionId,
                        onValueChange = { extensionId = it; status = null },
                        label = { Text("Extension ID", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = {
                                db.setSetting("chrome_extension_id", extensionId)
                                status = NativeHostInstaller.install(extensionId).fold(
                                    onSuccess = { "Registered." },
                                    onFailure = { "Failed: ${it.message}" },
                                )
                            },
                            enabled = extensionId.isNotBlank(),
                        ) { Text("Register", fontSize = 13.sp) }
                        status?.let {
                            Spacer(Modifier.width(8.dp))
                            Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
                SectionLabel("About")
                SettingsCard {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Image(appLogo, contentDescription = "MyPwdTool", modifier = Modifier.size(48.dp))
                        Spacer(Modifier.height(6.dp))
                        Text("MyPwdTool", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    }
                    Spacer(Modifier.height(10.dp))
                    AboutRow("Version", "beta 0.9.1")
                    AboutRow("Encryption", "AES-256-GCM (DEK + KEK)")
                    AboutRow("Key derivation", "PBKDF2-SHA256 · 400k iter.")
                    AboutRow("Associated data", "vault - entry - field")
                    AboutRow("Storage", "SQLite (local)")
                }
            }
            VerticalScrollbar(
                adapter = rememberScrollbarAdapter(scrollState),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
            )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )

    if (showChangePassword) {
        ChangeMasterPasswordDialog(db, dek, securityLogger, onDismiss = { showChangePassword = false })
    }
}

@Composable
private fun SettingsCard(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(10.dp),
        content = content,
    )
}

@Composable
private fun SettingsDivider() {
    Spacer(Modifier.height(4.dp))
}

@Composable
private fun SettingsRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit, destructive: Boolean = false) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(10.dp))
        Text(label, fontSize = 13.sp, color = color)
    }
}

@Composable
private fun AboutRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface)
    }
}
