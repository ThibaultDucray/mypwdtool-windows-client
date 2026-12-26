package fr.tducray.mypwdtool.desktop

import fr.tducray.mypwdtool.shared.resources.*
import org.jetbrains.compose.resources.stringResource
import androidx.compose.foundation.Image
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Storage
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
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
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsDialog(
    db: VaultDatabase,
    dek: ByteArray,
    securityLogger: SecurityEventLogger,
    onShowActivityLog: () -> Unit,
    onShowSync: () -> Unit,
    onShowPasswordHealth: () -> Unit,
    onShowBackup: () -> Unit,
    onShowDataProtection: () -> Unit,
    onLockVault: () -> Unit,
    onLanguageChanged: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var interval by remember { mutableStateOf(getRequirePasswordInterval(db)) }
    var showIntervalMenu by remember { mutableStateOf(false) }
    var appLanguage by remember { mutableStateOf(AppLanguage.get()) }
    var showLanguageMenu by remember { mutableStateOf(false) }
    var showChangePassword by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.settings_title)) },
        text = {
            val scrollState = rememberScrollState()
            Box(Modifier.heightIn(max = 480.dp)) {
            Column(Modifier.verticalScroll(scrollState).padding(end = 8.dp)) {
                SectionLabel(stringResource(Res.string.settings_security_section))
                SettingsCard {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(Res.string.settings_require_master_password_every), fontSize = 13.sp, modifier = Modifier.weight(1f))
                        Box {
                            TextButton(onClick = { showIntervalMenu = true }) {
                                Text(interval.displayLabel(), fontSize = 13.sp)
                            }
                            DropdownMenu(expanded = showIntervalMenu, onDismissRequest = { showIntervalMenu = false }) {
                                RequirePasswordInterval.entries.forEach { option ->
                                    DropdownMenuItem(
                                        text = { Text(option.displayLabel(), fontSize = 13.sp) },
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
                    SettingsRow(icon = Icons.Filled.Key, label = stringResource(Res.string.settings_change_master_password), onClick = { showChangePassword = true })
                    SettingsDivider()
                    SettingsRow(icon = Icons.Filled.Lock, label = stringResource(Res.string.settings_lock_vault), onClick = onLockVault, destructive = true)
                }

                Spacer(Modifier.height(16.dp))
                SectionLabel(stringResource(Res.string.settings_language_section))
                SettingsCard {
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(Res.string.settings_language_label), fontSize = 13.sp, modifier = Modifier.weight(1f))
                        Box {
                            TextButton(onClick = { showLanguageMenu = true }) {
                                Text(
                                    APP_LANGUAGE_OPTIONS.firstOrNull { it.first == appLanguage }?.second ?: stringResource(Res.string.settings_system_language),
                                    fontSize = 13.sp,
                                )
                            }
                            DropdownMenu(expanded = showLanguageMenu, onDismissRequest = { showLanguageMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(Res.string.settings_system_language), fontSize = 13.sp) },
                                    leadingIcon = if (appLanguage.isEmpty()) { { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) } } else null,
                                    onClick = {
                                        appLanguage = ""; AppLanguage.set(""); showLanguageMenu = false; onLanguageChanged("")
                                    },
                                )
                                APP_LANGUAGE_OPTIONS.forEach { (code, label) ->
                                    DropdownMenuItem(
                                        text = { Text(label, fontSize = 13.sp) },
                                        leadingIcon = if (code == appLanguage) { { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) } } else null,
                                        onClick = {
                                            appLanguage = code; AppLanguage.set(code); showLanguageMenu = false; onLanguageChanged(code)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
                SettingsCard {
                    SettingsRow(icon = Icons.Filled.History, label = stringResource(Res.string.settings_activity_log), onClick = onShowActivityLog)
                    SettingsDivider()
                    SettingsRow(icon = Icons.Filled.HealthAndSafety, label = stringResource(Res.string.settings_password_health), onClick = onShowPasswordHealth)
                    SettingsDivider()
                    SettingsRow(icon = Icons.Filled.Security, label = stringResource(Res.string.settings_data_protection), onClick = onShowDataProtection)
                    SettingsDivider()
                    SettingsRow(icon = Icons.Filled.CloudQueue, label = stringResource(Res.string.settings_sync), onClick = onShowSync)
                }

                Spacer(Modifier.height(16.dp))
                SettingsCard {
                    SettingsRow(icon = Icons.Filled.Storage, label = stringResource(Res.string.settings_backup_export), onClick = onShowBackup)
                }

                Spacer(Modifier.height(16.dp))
                SectionLabel(stringResource(Res.string.settings_chrome_edge_extension))
                SettingsCard {
                    // Keyed by Browser.name rather than one remembered var per browser, so a new
                    // enum entry (e.g. Firefox) needs no new state/UI here — matches Swift's
                    // SettingsView equivalent.
                    var showAdvanced by remember { mutableStateOf(false) }
                    val customIds = remember {
                        mutableStateMapOf<String, String>().apply {
                            NativeHostInstaller.Browser.entries.forEach {
                                put(it.name, db.getSetting("${it.name.lowercase()}_extension_id") ?: "")
                            }
                        }
                    }
                    val statuses = remember { mutableStateMapOf<String, String>() }

                    val registeredText = stringResource(Res.string.extension_registered)
                    val failedTemplate = stringResource(Res.string.extension_failed)
                    fun register(browser: NativeHostInstaller.Browser) {
                        val customId = customIds[browser.name].orEmpty()
                        db.setSetting("${browser.name.lowercase()}_extension_id", customId)
                        statuses[browser.name] = NativeHostInstaller.install(browser, customId.ifBlank { null }).fold(
                            onSuccess = { registeredText },
                            // Res.string.extension_failed is "Failed: %1$s" (a real positional
                            // format placeholder, not a literal "%s" substring) — .format() is
                            // required to substitute it; .replace("%s", ...) silently no-ops
                            // since "%s" never actually occurs in "%1$s", leaving the raw
                            // template literally shown to the user ("Failed: %1$s"). Reproduced
                            // live 2026-10-30 registering the Firefox extension in Windows
                            // Sandbox. Matches MainActivity.kt's correct sync_join_failed usage.
                            onFailure = { failedTemplate.format(it.message ?: "") },
                        )
                    }

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        NativeHostInstaller.Browser.entries.forEach { browser ->
                            Button(onClick = { register(browser) }) { Text(stringResource(Res.string.extension_register, browser.displayName), fontSize = 13.sp) }
                        }
                    }
                    NativeHostInstaller.Browser.entries.forEach { browser ->
                        statuses[browser.name]?.let {
                            Spacer(Modifier.height(2.dp))
                            Text("${browser.displayName}: $it", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    // A user who's already registered the native host still has to find the
                    // browser's own extensions page to actually enable/pin it — worth a direct
                    // shortcut rather than making them hunt for it, per explicit direction
                    // (2026-12). Mirrors Swift's SettingsView equivalent.
                    var showOpenExtensionsMenu by remember { mutableStateOf(false) }
                    Box {
                        SettingsRow(
                            icon = Icons.AutoMirrored.Filled.OpenInNew,
                            label = stringResource(Res.string.extension_open_extensions_page),
                            onClick = { showOpenExtensionsMenu = true },
                        )
                        DropdownMenu(expanded = showOpenExtensionsMenu, onDismissRequest = { showOpenExtensionsMenu = false }) {
                            NativeHostInstaller.Browser.entries.forEach { browser ->
                                DropdownMenuItem(
                                    text = { Text(browser.displayName) },
                                    onClick = { showOpenExtensionsMenu = false; openExtensionsPage(browser) },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    SettingsRow(
                        icon = Icons.Filled.Build,
                        label = stringResource(if (showAdvanced) Res.string.extension_hide_advanced else Res.string.extension_advanced_different_id),
                        onClick = { showAdvanced = !showAdvanced },
                    )
                    if (showAdvanced) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            stringResource(Res.string.extension_advanced_hint),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(6.dp))
                        NativeHostInstaller.Browser.entries.forEach { browser ->
                            OutlinedTextField(
                                value = customIds[browser.name].orEmpty(),
                                onValueChange = { customIds[browser.name] = it; statuses.remove(browser.name) },
                                label = { Text(stringResource(Res.string.extension_id_label, browser.displayName), fontSize = 12.sp) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(6.dp))
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        stringResource(Res.string.extension_install_hint),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Spacer(Modifier.height(16.dp))
                SectionLabel(stringResource(Res.string.settings_about_section))
                SettingsCard {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Image(appLogo, contentDescription = stringResource(Res.string.app_name), modifier = Modifier.size(48.dp))
                        Spacer(Modifier.height(6.dp))
                        Text("MyPwdTool", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    }
                    Spacer(Modifier.height(10.dp))
                    AboutRow(stringResource(Res.string.about_version), APP_VERSION)
                    AboutRow(stringResource(Res.string.about_encryption), stringResource(Res.string.about_encryption_value))
                    AboutRow(stringResource(Res.string.about_key_derivation), stringResource(Res.string.about_key_derivation_value))
                    AboutRow(stringResource(Res.string.about_associated_data), stringResource(Res.string.about_associated_data_value))
                    AboutRow(stringResource(Res.string.about_storage), stringResource(Res.string.about_storage_value))
                    SettingsDivider()
                    SettingsRow(icon = Icons.AutoMirrored.Filled.Help, label = stringResource(Res.string.common_help), onClick = {
                        runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI("https://mypwdtool.com/")) }
                    })
                    SettingsDivider()
                    UpdateCheckRow()
                }
            }
            VerticalScrollbar(
                adapter = rememberScrollbarAdapter(scrollState),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
            )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.common_close)) } },
    )

    if (showChangePassword) {
        ChangeMasterPasswordDialog(db, dek, securityLogger, onDismiss = { showChangePassword = false })
    }
}

/** Chrome and Edge both register themselves as the external protocol handler for their own
 * internal-page scheme on Windows (same trick 1Password etc. use), so `start`-ing it jumps
 * straight to the extensions list instead of just launching the browser. Firefox's
 * "about:addons" has no externally-registered scheme — just bring Firefox to the front via its
 * App Paths registry entry and let the user take the one extra click (≡ menu → Add-ons and
 * themes), rather than guessing its install path. Mirrors Swift's SettingsView equivalent. */
private fun openExtensionsPage(browser: NativeHostInstaller.Browser) {
    val target = when (browser) {
        NativeHostInstaller.Browser.CHROME -> "chrome://extensions/"
        NativeHostInstaller.Browser.EDGE -> "microsoft-edge:extensions"
        NativeHostInstaller.Browser.FIREFOX -> "firefox"
    }
    runCatching { ProcessBuilder("cmd", "/c", "start", "", target).start() }
}

@Composable
internal fun SettingsCard(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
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
internal fun SettingsDivider() {
    Spacer(Modifier.height(4.dp))
}

@Composable
internal fun SettingsRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit, destructive: Boolean = false, enabled: Boolean = true) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val color = when {
            !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
            destructive -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.onSurface
        }
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(10.dp))
        Text(label, fontSize = 13.sp, color = color)
    }
}

/** Manual "Check for updates" — no background/periodic check, and no silent self-update: on a
 * newer version, this just opens the download page in the system browser for the user to fetch
 * and run by hand. Deliberately minimal (see the update-check design discussion, 2026-07-30) —
 * a real silent updater would need to replace a running .exe via a separate helper process and
 * verify the downloaded binary's signature first, not worth building before real code signing
 * exists (Azure Trusted Signing, parked pending community signal). */
@Composable
private fun UpdateCheckRow() {
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf<UpdateCheckResult?>(null) }
    var checking by remember { mutableStateOf(false) }

    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(
            onClick = {
                checking = true
                result = null
                scope.launch {
                    result = checkForUpdate()
                    checking = false
                }
            },
            enabled = !checking,
        ) { Text(stringResource(if (checking) Res.string.update_checking else Res.string.update_check), fontSize = 12.sp) }

        when (val r = result) {
            is UpdateCheckResult.UpToDate -> Text(stringResource(Res.string.update_up_to_date), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            is UpdateCheckResult.Error -> Text(stringResource(Res.string.update_check_failed, r.message), fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
            is UpdateCheckResult.UpdateAvailable -> TextButton(onClick = {
                runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(r.info.url)) }
            }) { Text(stringResource(Res.string.update_available_download, r.info.latest), fontSize = 12.sp) }
            null -> {}
        }
    }
}

@Composable
private fun AboutRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface)
    }
}
