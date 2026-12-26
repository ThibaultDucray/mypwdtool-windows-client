package fr.tducray.mypwdtool.desktop

import fr.tducray.mypwdtool.shared.resources.*
import org.jetbrains.compose.resources.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.Image
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.MenuBar
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import fr.tducray.mypwdtool.crypto.CryptoManager
import fr.tducray.mypwdtool.favicon.FaviconService
import fr.tducray.mypwdtool.favicon.extractDomain
import fr.tducray.mypwdtool.security.SecurityEventLogger
import fr.tducray.mypwdtool.security.SecurityEventType
import fr.tducray.mypwdtool.sync.SyncManager
import fr.tducray.mypwdtool.sync.SyncPeer
import fr.tducray.mypwdtool.sync.SyncStore
import fr.tducray.mypwdtool.vault.DuplicateDetector
import fr.tducray.mypwdtool.vault.Entry
import fr.tducray.mypwdtool.vault.EntryType
import fr.tducray.mypwdtool.vault.PasswordHistoryEntry
import fr.tducray.mypwdtool.vault.VaultDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
fun main(args: Array<String>) {
    // Hiding to the tray on close (see below) means a user unaware of that behavior can launch
    // the app a second time (e.g. double-clicking the desktop icon) while the first instance is
    // still running in the background — a second full instance against the same vault DB is
    // untested and not something to risk. Must run before `application { }` builds any window or
    // opens the vault, and must actually stop the process (`return`) rather than merely skip UI.
    // Also the handoff point for a `mypwdtool://license?key=...` launch (see
    // UriProtocolInstaller/SingleInstanceGuard's 2026-09-14 doc comments) — args must be passed
    // through here since a second launch needs to forward its URI to the primary instance rather
    // than just notifying it to show its window.
    if (!SingleInstanceGuard.acquireOrNotifyExisting(args)) return
    // Idempotent and cheap — claims mypwdtool:// for this app on every launch, not gated behind a
    // Settings button the way the Chrome/Edge native-messaging host registration is (no per-site
    // approval step applies here, so there's no reason to make the user opt in explicitly).
    UriProtocolInstaller.register()
    // Applied before the first composition so stringResource() resolves against the right
    // language from the very first frame — matches Swift's own applyLanguage() call in
    // mypwdtoolApp.init(), before RootView is ever built.
    AppLanguage.apply(AppLanguage.get())
    application { mainWindow() }
}

@Composable
private fun ApplicationScope.mainWindow() {
    // Password managers conventionally hide to a tray/menu-bar icon on close rather than quitting
    // outright (per explicit direction, 2026-07-24) — the window's close button hides it, and
    // "Quit" in the tray menu is the only way to actually exit.
    var isWindowVisible by remember { mutableStateOf(true) }
    // Matches Swift's window title = active vault name — AppRoot reports it up here since the
    // Window composable (not AppRoot itself) owns the OS-level title.
    var windowTitle by remember { mutableStateOf("MyPwdTool") }
    // Recomposes the whole tree from scratch on a language change (see AppLanguage.kt's doc
    // comment for why this is needed) — matches Swift's `.id(refreshKey)`.
    var appLanguage by remember { mutableStateOf(AppLanguage.get()) }

    // Bumped (not just a Boolean) every time the window should be surfaced AND focused, not just
    // made visible — a plain `visible = true` doesn't bring an already-visible-but-behind-other-
    // windows (e.g. the browser mid-checkout) window to the front on Windows. Read inside the
    // Window content block below, which is the only place with access to the real AWT window to
    // call toFront()/requestFocus() on.
    var bringToFrontTick by remember { mutableStateOf(0) }

    // A later launch (blocked by SingleInstanceGuard from ever opening its own window) connects
    // to this instance's guard socket instead, which flips `showRequested` from a background
    // thread — polled here rather than mutated directly from that thread, since Compose state is
    // meant to be touched from the UI/applier thread. Covers both the plain second-launch case
    // and the Lemon Squeezy checkout mypwdtool:// handoff (the listener sets this flag on every
    // forwarded connection, this URI case included) — reported live 2026-09-15: after a real
    // checkout, the browser stayed the focused/topmost window even once activation completed, so
    // this now also requests focus, not just visibility.
    LaunchedEffect(Unit) {
        while (true) {
            delay(300)
            if (SingleInstanceGuard.showRequested.getAndSet(false)) {
                isWindowVisible = true
                bringToFrontTick++
            }
        }
    }

    // NOTE: the Lemon Squeezy checkout handoff's actual pendingActivationUri consumer lives in
    // LicensePaywallDialog (Main.kt), not here — this used to be a standalone diagnostic-only
    // loop (a TODO stub predating that dialog's existence), but leaving it in place created a
    // real bug once the real consumer was built: both loops called getAndSet(null) on the same
    // AtomicReference every 300ms, so they raced for the value — whichever loop's timer happened
    // to fire first "won" it and the other silently saw null. Reproduced live 2026-09-15: this
    // loop kept winning the race, logging "received activation key" and discarding it, so
    // LicensePaywallDialog's own loop never got a chance to call licenseManager.activate() at
    // all — the license appeared to just do nothing after a real checkout. Removed entirely
    // rather than fixed in place: window-focus-on-handoff is already covered by showRequested
    // above (the listener thread sets it on every forwarded connection, this URI case included).

    Tray(
        icon = appLogo,
        tooltip = "MyPwdTool",
        menu = {
            Item("Show MyPwdTool", onClick = { isWindowVisible = true })
            Separator()
            // Added per explicit direction (2026-12) — there's deliberately no MenuBar (see
            // comment below), so the tray's own context menu is "the menu" for this platform.
            Item(
                "Help",
                onClick = {
                    runCatching {
                        java.awt.Desktop.getDesktop().browse(
                            java.net.URI(fr.tducray.mypwdtool.web.WebsiteLink.url("using-mypwdtool/", appLanguage)),
                        )
                    }
                },
            )
            Separator()
            Item("Quit", onClick = ::exitApplication)
        },
    )

    // `visible = isWindowVisible` (NOT wrapping this whole Window in `if (isWindowVisible)`)
    // is what makes hiding to tray actually behave like hiding: the Window and everything inside
    // it — AppRoot's vault handle, unlocked dek, running SyncManager — stays composed and alive
    // the whole time, only the OS-level window visibility toggles. Conditionally including the
    // Window in composition instead would dispose that whole subtree on hide, forcing a full
    // re-unlock on every show — confirmed live: that's exactly what "hide" looked like before
    // this fix (indistinguishable from quitting and relaunching).
    // No MenuBar — a single-item "Help" menu just for About wasn't worth it (per explicit
    // direction); About is now a section inside the Settings dialog (gear icon) instead.
    Window(
        onCloseRequest = { isWindowVisible = false },
        visible = isWindowVisible,
        title = windowTitle,
        icon = appLogo,
    ) {
        // `visible = true` alone doesn't steal focus from another already-focused window (the
        // browser, mid-checkout) on Windows — only actually bringing the AWT window to front and
        // requesting focus does. `window` here is `WindowScope.window`, the real
        // ComposeWindow/java.awt.Frame — only reachable from inside this content block.
        LaunchedEffect(bringToFrontTick) {
            if (bringToFrontTick > 0) {
                window.toFront()
                window.requestFocus()
            }
        }
        key(appLanguage) {
            MaterialTheme(colorScheme = appColorScheme) {
                AppRoot(
                    onVaultNameChanged = { windowTitle = it },
                    onLanguageChanged = { appLanguage = it },
                )
            }
        }
    }
}

/** Same shield+padlock mark as the Swift app's `Assets.xcassets/AppIcon.appiconset` — used as the
 * running app's window/dock/taskbar/tray icon and on the unlock/about screens. Packaged-installer
 * icons live separately at `desktopApp/icons/` (.icns/.ico/.png), wired into
 * `nativeDistributions` in `build.gradle.kts`. */
internal val appLogo: Painter by lazy {
    val bytes = object {}.javaClass.classLoader.getResourceAsStream("mypwdtool-logo.png")!!.readBytes()
    BitmapPainter(org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap())
}

// lightColorScheme() only overriding primary/surfaceVariant/background/surface leaves every other
// role — notably surfaceContainerHigh (what AlertDialog's default containerColor actually reads)
// and surfaceTint (blended into any Surface/Card's tonal-elevation background) — at Compose
// Material3's own baseline purple palette, not derived from our indigo primary. That originally
// gave every dialog (Settings, Sync) a pink/lavender cast the rest of the app, which explicitly
// sets background/surface to white, never showed (2026-07-30). surfaceContainerHigh was then
// pinned to a gray as the fix — but that gave every AlertDialog-based screen a *gray page*
// background, inconsistent with the Swift app's actual model (white page, gray SectionCard
// frames on top of it) and with this app's own non-AlertDialog screens (NewEntryDialog's
// DialogWindow, the main vault window), which are white pages with the same gray SectionCards.
// Pinned to white instead (2026-09-10) so every dialog matches that model exactly — the gray
// still shows up, just from SectionCard/SettingsCard's own surfaceVariant background, not the
// page underneath it.
private val appColorScheme = lightColorScheme(
    primary = Color(0xFF5457E6),
    surfaceVariant = Color(0xFFF3F3F6),
    background = Color.White,
    surface = Color.White,
    surfaceTint = Color.Transparent,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF7F7F8),
    surfaceContainer = Color(0xFFF3F3F5),
    surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xFFE8E8EB),
    onSurface = Color(0xFF1C1C1E),
    onSurfaceVariant = Color(0xFF5C5C63),
    outline = Color(0xFFD0D0D5),
    outlineVariant = Color(0xFFE4E4E8),
)

@Composable
private fun AppRoot(onVaultNameChanged: (String) -> Unit = {}, onLanguageChanged: (String) -> Unit = {}) {
    // Registers the pre-existing single-vault-era "vault.sqlite" as this machine's first vault —
    // see VaultRegistry.kt. Safe to call on every launch.
    LaunchedEffect(Unit) { VaultRegistry.migrateDefaultVaultIfNeeded() }
    var activeVault by remember {
        mutableStateOf(VaultRegistry.activeVault() ?: run { VaultRegistry.migrateDefaultVaultIfNeeded(); VaultRegistry.activeVault()!! })
    }
    LaunchedEffect(activeVault.name) { onVaultNameChanged(activeVault.name) }
    // Reassigning `activeVault` (via switchToVault) closes the old DB and opens the new one, and
    // always relocks — a different vault always means a different DEK, so there's nothing
    // meaningful to carry over.
    val db = remember(activeVault.id) { VaultDatabase.open(VaultRegistry.directory.resolve(activeVault.filename).toString()) }
    DisposableEffect(db) { onDispose { db.close() } }
    var dek by remember(activeVault.id) { mutableStateOf<ByteArray?>(null) }
    var unlockTime by remember(activeVault.id) { mutableStateOf<Instant?>(null) }
    var hasAcceptedTerms by remember { mutableStateOf(getAcceptedTermsVersion(db) == APP_VERSION) }

    fun switchToVault(vault: VaultRecord) {
        // isEnabled/peers are plaintext (not DEK-encrypted), so this works even while the vault
        // being left is locked — unlike isConfigured, which needs the SGK decrypted.
        val leavingHasPairedDevices = SyncStore(db, ByteArray(0)).let { it.isEnabled && it.peers.isNotEmpty() }
        VaultRegistry.activateVault(vault, leavingHasPairedDevices)
        activeVault = vault
    }

    // Deleting the *active* vault (as opposed to some other, non-active one — see
    // VaultManagerDialog's "Force delete" path) is safe to do directly: this db is the one
    // that's actually open, so it's closed explicitly right here before the file disappears,
    // rather than relying on the DisposableEffect above (which will still also fire on the old,
    // now-orphaned `db` once `activeVault` changes below — closing an already-closed connection
    // is harmless). Leaving the sync group first (if configured) is the caller's responsibility —
    // VaultScreen does that with the live syncManager before invoking this, since a closed db
    // can no longer read its own sync config.
    fun deleteActiveVaultAndSwitchAway() {
        db.close()
        VaultRegistry.deleteVault(activeVault)
        activeVault = requireNotNull(VaultRegistry.activeVault())
    }

    if (!hasAcceptedTerms) {
        TermsAcceptanceScreen(
            onAccept = {
                setAcceptedTermsVersion(db, APP_VERSION)
                hasAcceptedTerms = true
            },
            onQuit = { kotlin.system.exitProcess(0) },
        )
        return
    }

    // Startup update check — Settings' "Check for updates" (VersionCheck.kt) is manual-only by
    // design, but a user has no reason to go looking for it unprompted; reported live
    // (2026-07-30) as "no message about update when starting app." Runs once per app launch
    // (LaunchedEffect(Unit), not tied to lock state, since checking for updates doesn't need the
    // vault open), and — same principle as the manual button — only ever shows a dismissible
    // banner linking to a browser download, never silently replaces anything.
    var updateInfo by remember { mutableStateOf<VersionInfo?>(null) }
    var updateBannerDismissed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val result = checkForUpdate()
        if (result is UpdateCheckResult.UpdateAvailable) updateInfo = result.info
    }

    // Chrome-extension IPC — runs app-wide, independent of lock state (matches Swift's
    // ChromeHostSocketListener.shared.start(), called unconditionally in app init). The router
    // reads `chromeHostSession.value` fresh on every request rather than being reconstructed per
    // unlock, so it stays a single long-lived instance while VaultScreen supplies/clears the
    // session as the user unlocks/locks.
    var chromeHostSession by remember(activeVault.id) { mutableStateOf<fr.tducray.mypwdtool.nativehost.UnlockedSession?>(null) }
    var showPairingDialog by remember { mutableStateOf(false) }
    // Keyed on the active vault (not just constructed once) — a vault switch means autofill
    // should now serve entries from the newly active vault's db, not whichever one was active
    // when the app launched.
    val chromeHostServer = remember(activeVault.id) {
        val router = fr.tducray.mypwdtool.nativehost.NativeMessageRouter(db) { chromeHostSession }
        fr.tducray.mypwdtool.nativehost.NativeHostSocketServer(
            db = db,
            router = router,
            onPairingRequired = { showPairingDialog = true },
        ).also { it.start() }
    }
    DisposableEffect(chromeHostServer) { onDispose { chromeHostServer.stop() } }
    if (showPairingDialog) {
        AlertDialog(
            onDismissRequest = { showPairingDialog = false },
            title = { Text(stringResource(Res.string.chrome_pairing_title)) },
            text = { Text(stringResource(Res.string.chrome_pairing_body)) },
            confirmButton = {
                TextButton(onClick = { chromeHostServer.approvePairing(); showPairingDialog = false }) { Text(stringResource(Res.string.common_allow)) }
            },
            dismissButton = { TextButton(onClick = { showPairingDialog = false }) { Text(stringResource(Res.string.common_deny)) } },
        )
    }

    Column(Modifier.fillMaxSize()) {
        val info = updateInfo
        if (info != null && !updateBannerDismissed) {
            UpdateBanner(
                info = info,
                onDismiss = { updateBannerDismissed = true },
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val currentDek = dek
            if (currentDek == null) {
                UnlockScreen(
                    db = db, activeVault = activeVault, onSwitchVault = ::switchToVault,
                    onUnlocked = { dek = it; unlockTime = Instant.now() },
                )
            } else {
                // "Require master password every" (Settings) — port of the auto-lock timer Swift
                // drives via biometricExpiryHours (checkAndLockIfExpired/scheduleExpiryTimer);
                // this client has no biometric layer to separate it from, so one setting covers
                // it. Re-reads the setting each tick rather than capturing it once, so changing it
                // in Settings takes effect without needing to relock/unlock first.
                LaunchedEffect(currentDek) {
                    while (true) {
                        delay(60_000)
                        val startedAt = unlockTime ?: break
                        val elapsedMinutes = java.time.Duration.between(startedAt, Instant.now()).toMinutes()
                        if (elapsedMinutes >= getRequirePasswordInterval(db).minutes) {
                            dek = null
                            unlockTime = null
                            break
                        }
                    }
                }
                VaultScreen(
                    db = db,
                    dek = currentDek,
                    activeVault = activeVault,
                    onSwitchVault = ::switchToVault,
                    onDeleteActiveVault = ::deleteActiveVaultAndSwitchAway,
                    onLanguageChanged = onLanguageChanged,
                    onLock = { dek = null; unlockTime = null },
                    onSessionChanged = { chromeHostSession = it },
                )
            }
        }
    }
}

@Composable
private fun UpdateBanner(info: VersionInfo, onDismiss: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.primary)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(Res.string.update_banner_notice, info.latest),
            color = MaterialTheme.colorScheme.onPrimary,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = {
            runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(downloadUrlFor(info))) }
        }) {
            Text(stringResource(Res.string.update_download), color = MaterialTheme.colorScheme.onPrimary, fontSize = 13.sp)
        }
        SmallIconButton(onClick = onDismiss) {
            Icon(Icons.Filled.Close, contentDescription = stringResource(Res.string.common_dismiss_cd), tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(16.dp))
        }
    }
}

@Composable
private fun UnlockScreen(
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
    var showVaultPicker by remember { mutableStateOf(false) }

    // stringResource() only works inside composition — submit() below is a plain function
    // invoked from onClick/key handlers, not @Composable itself, so these are resolved once
    // here and captured.
    val passwordEmptyError = stringResource(Res.string.unlock_password_empty)
    val passwordsMismatchError = stringResource(Res.string.unlock_passwords_dont_match)
    val vaultCorruptedError = stringResource(Res.string.unlock_vault_corrupted)
    val wrongPasswordError = stringResource(Res.string.unlock_wrong_password)

    fun submit() {
        if (isNewVault) {
            if (password.isEmpty()) {
                error = passwordEmptyError
            } else if (password != confirmPassword) {
                error = passwordsMismatchError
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
                error = vaultCorruptedError
            } else {
                try {
                    val kek = CryptoManager.deriveKey(password, params.salt, params.iterations)
                    val dek = CryptoManager.unwrapDEK(wrapped, kek)
                    onUnlocked(dek)
                } catch (e: AEADBadTagException) {
                    error = wrongPasswordError
                } catch (e: Exception) {
                    error = wrongPasswordError
                }
            }
        }
    }

    // Enter on either field submits, matching the OS-native expectation that a password prompt
    // responds to the physical Enter key, not just a click on the button.
    fun Modifier.submitOnEnter(): Modifier = onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown && event.key == Key.Enter) {
            submit(); true
        } else {
            false
        }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.width(360.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Image(appLogo, contentDescription = stringResource(Res.string.app_name), modifier = Modifier.size(72.dp))
            Spacer(Modifier.height(12.dp))
            // Vaults can have different master passwords, so being explicit about which one is
            // being unlocked here matters — matches Swift's MasterPasswordView. Always shown
            // (not just once 2+ vaults exist): a machine with only one vault still needs a way
            // to create a fresh one if its password is forgotten, and this is the only entry
            // point to that on a locked screen.
            TextButton(onClick = { showVaultPicker = true }) {
                Text(activeVault.name, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(4.dp))
                Icon(Icons.Filled.UnfoldMore, contentDescription = null, modifier = Modifier.size(16.dp))
            }
            Spacer(Modifier.height(8.dp))
            Text(stringResource(if (isNewVault) Res.string.unlock_create_your_vault_title else Res.string.unlock_unlock_vault_title), style = MaterialTheme.typography.headlineSmall)
            if (isNewVault) {
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(Res.string.unlock_no_recovery_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
            Spacer(Modifier.height(24.dp))
            OutlinedTextField(
                value = password,
                onValueChange = { password = it; error = null },
                label = { Text(stringResource(Res.string.field_master_password)) },
                visualTransformation = if (passwordRevealed) VisualTransformation.None else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { passwordRevealed = !passwordRevealed }) {
                        Icon(
                            if (passwordRevealed) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            contentDescription = stringResource(Res.string.common_toggle_visibility_cd),
                        )
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().submitOnEnter(),
            )
            if (isNewVault) {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = { confirmPassword = it; error = null },
                    label = { Text(stringResource(Res.string.field_confirm_password)) },
                    visualTransformation = if (confirmPasswordRevealed) VisualTransformation.None else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { confirmPasswordRevealed = !confirmPasswordRevealed }) {
                            Icon(
                                if (confirmPasswordRevealed) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = stringResource(Res.string.common_toggle_visibility_cd),
                            )
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().submitOnEnter(),
                )
            }
            error?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(16.dp))
            Button(onClick = { submit() }, modifier = Modifier.fillMaxWidth()) {
                Text(if (isNewVault) stringResource(Res.string.unlock_create_vault_button_desktop) else stringResource(Res.string.common_unlock))
            }
        }
    }

    if (showVaultPicker) {
        QuickSwitchVaultDialog(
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
    activeVault: VaultRecord,
    onDismiss: () -> Unit,
    onSwitch: (VaultRecord) -> Unit,
) {
    var vaults by remember { mutableStateOf(VaultRegistry.loadVaults()) }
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
                val currentText = stringResource(Res.string.vault_current_cd)
                Column(Modifier.width(360.dp)) {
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
                    onClick = { onSwitch(VaultRegistry.createVault(newName.trim())) },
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

/** Full vault management — switch/rename/delete any vault, create a new one. Matches Swift's
 * VaultManagerView, reachable once unlocked (the sidebar header's vault-name button) — the lock
 * screen only gets the simpler [QuickSwitchVaultDialog] (switch/create only, no rename/delete). */
@Composable
private fun VaultManagerDialog(
    activeVault: VaultRecord,
    isActiveVaultSyncConfigured: Boolean,
    onSwitchVault: (VaultRecord) -> Unit,
    onDeleteActiveVault: () -> Unit,
    onDismiss: () -> Unit,
) {
    var vaults by remember { mutableStateOf(VaultRegistry.loadVaults()) }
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

    fun refresh() { vaults = VaultRegistry.loadVaults() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (showCreate) stringResource(Res.string.vault_new_title) else stringResource(Res.string.vault_manager_title)) },
        text = {
            if (showCreate) {
                Column(Modifier.width(400.dp)) {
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
                val activeBadgeText = stringResource(Res.string.vault_active_badge)
                val syncAttentionText = stringResource(Res.string.vault_sync_attention)
                val staleIds = remember(vaults, activeVault.id) { VaultRegistry.staleVaultIds(vaults, activeVault.id) }
                val moreOptionsTemplate = stringResource(Res.string.vault_more_options_cd)
                val switchToThisText = stringResource(Res.string.vault_switch_to_this)
                val renameEllipsisText = stringResource(Res.string.vault_rename_ellipsis)
                val deleteEllipsisText = stringResource(Res.string.vault_delete_ellipsis)
                val forceDeleteEllipsisText = stringResource(Res.string.vault_force_delete_ellipsis)
                Column(Modifier.width(400.dp)) {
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
                                SmallIconButton(onClick = { menuForVault = vault }) {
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
                    onClick = { onSwitchVault(VaultRegistry.createVault(newName.trim())) },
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
                    onClick = { VaultRegistry.renameVault(vault, renameDraft.trim()); refresh(); vaultToRename = null },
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
                            VaultRegistry.deleteVault(vault)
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

// Entry creation moved to a modal NewEntryDialog (matching the real Swift app's sheet — see
// that file's doc comment for why), so the selected entry is just an id now: no more New/
// Existing split, no more of the slot-table-identity juggling that used to require here.

@Composable
private fun VaultScreen(
    db: VaultDatabase,
    dek: ByteArray,
    activeVault: VaultRecord,
    onSwitchVault: (VaultRecord) -> Unit,
    onDeleteActiveVault: () -> Unit,
    onLanguageChanged: (String) -> Unit,
    onLock: () -> Unit,
    onSessionChanged: (fr.tducray.mypwdtool.nativehost.UnlockedSession?) -> Unit = {},
) {
    var entries by remember { mutableStateOf(db.fetchAllEntries()) }
    var query by remember { mutableStateOf("") }
    var selection by remember { mutableStateOf<UUID?>(null) }
    var showNewEntryDialog by remember { mutableStateOf(false) }
    var showVaultManager by remember { mutableStateOf(false) }
    var isCurrentEntryDirty by remember { mutableStateOf(false) }
    var pendingSelectionChange by remember { mutableStateOf<(() -> Unit)?>(null) }
    var showJoinGroupDialog by remember { mutableStateOf(false) }
    var showCreateGroupDialog by remember { mutableStateOf(false) }
    var showJoinFormDialog by remember { mutableStateOf(false) }
    var showActivityLogDialog by remember { mutableStateOf(false) }
    var showPasswordHealthDialog by remember { mutableStateOf(false) }
    var showBackupDialog by remember { mutableStateOf(false) }
    var showDataProtectionDialog by remember { mutableStateOf(false) }
    val faviconService = remember { FaviconService(db) }
    val securityLogger = remember(dek) { SecurityEventLogger(db, dek) }

    fun refresh() { entries = db.fetchAllEntries() }

    // Sync engine — one per unlock session (keyed on dek since the vault could theoretically be
    // relocked/unlocked with a different key). `rememberCoroutineScope()` is cancelled
    // automatically when VaultScreen leaves composition (i.e. on lock), which is also when
    // stopEngine() cancels the poll/drain jobs — matches Swift's SyncManager observing
    // MasterPasswordManager.isUnlocked to start/stop itself. onVaultChanged fires whenever an
    // inbound sync message actually changes the vault, refreshing the entry list.
    val syncScope = rememberCoroutineScope()
    val syncStore = remember(dek) { SyncStore(db, dek) }
    // `syncStore.isConfigured` reads plain DB settings, not Compose State — mirroring it into
    // actual State is what makes the sidebar cloud icon update the instant a background sync
    // event (e.g. being revoked by another device) changes it, instead of only on the next
    // unrelated recomposition (confirmed live: without this, the icon only updated once the user
    // clicked something else first).
    var isSyncConfigured by remember(dek) { mutableStateOf(syncStore.isConfigured) }
    fun refreshSyncConfigured() { isSyncConfigured = syncStore.isConfigured }
    // Windows/Linux's counterpart to Android's BillingManager — see LicenseManager.kt. One per
    // unlock session, matching syncStore/syncManager's own lifetime (the entitlement lives in
    // this vault's settings table).
    val licenseManager = remember(dek) { LicenseManager(syncStore) }
    val syncManager = remember(dek) {
        SyncManager(
            db = db,
            store = syncStore,
            dek = dek,
            platform = "Kotlin",
            clientVersion = APP_VERSION,
            scope = syncScope,
            onVaultChanged = { refresh(); refreshSyncConfigured() },
            onSelfRevoked = onLock,
            securityLogger = securityLogger,
        ).also { if (syncStore.isConfigured) it.startEngine() }
    }
    val passwordHealthController = remember(dek) { PasswordHealthController(db, dek) }
    DisposableEffect(syncManager) {
        onDispose {
            syncManager.stopEngine()
            passwordHealthController.dispose()
            onSessionChanged(null)
        }
    }
    LaunchedEffect(syncManager) {
        onSessionChanged(fr.tducray.mypwdtool.nativehost.UnlockedSession(dek, syncManager, securityLogger, onVaultChanged = { refresh() }))
    }
    LaunchedEffect(dek) { securityLogger.log(SecurityEventType.VAULT_UNLOCKED) }
    // Once per unlock session — the desktop-app equivalent of Swift's "on every app
    // foreground" hook (see BinPurger.kt doc comment).
    LaunchedEffect(dek) {
        fr.tducray.mypwdtool.vault.BinPurger.purgeExpiredEntries(db, syncManager, securityLogger)
        refresh()
    }

    /** Moves the entry to the Bin (soft delete) — reversible via Bin's Restore, purged 30 days
     * later (see BinPurger). No confirmation dialog: matches Swift's row context-menu delete,
     * which also acts immediately now that this is reversible. */
    fun trashEntry(entry: Entry) {
        val updated = entry.copy(deletedAt = java.time.Instant.now(), updatedAt = java.time.Instant.now())
        db.updateEntry(updated)
        syncManager.enqueueUpsert(updated)
        securityLogger.log(SecurityEventType.ENTRY_TRASHED, detail = entry.name)
        if (selection == entry.id) selection = null
        refresh()
    }

    /** The real, irreversible removal — matches EntryDetailView's permanentlyDeleteEntry.
     * Only meaningful for an entry already in the Bin (deletedAt != null). */
    fun permanentlyDeleteEntry(entry: Entry) {
        db.deleteEntry(entry.id)
        syncManager.enqueueDelete(entryId = entry.id)
        securityLogger.log(SecurityEventType.ENTRY_DELETED, detail = entry.name)
        if (selection == entry.id) selection = null
        refresh()
    }

    var listEntryToDelete by remember { mutableStateOf<Entry?>(null) }
    var showListPermaDeleteConfirm by remember { mutableStateOf(false) }

    fun requestDelete(entry: Entry) {
        if (entry.deletedAt != null) {
            listEntryToDelete = entry
            showListPermaDeleteConfirm = true
        } else {
            trashEntry(entry)
        }
    }

    /** Gates any navigation away from the current entry — if it has unsaved edits, defer the
     * change behind a discard-confirm dialog instead of silently losing them. */
    fun requestSelectionChange(change: () -> Unit) {
        if (isCurrentEntryDirty) {
            pendingSelectionChange = change
        } else {
            change()
        }
    }

    var sortOption by remember { mutableStateOf(SortOption.NAME_ASC) }
    var typeFilter by remember { mutableStateOf(EntryTypeFilter.ALL) }

    // True once the vault has no live entries at all (ignoring Bin) — distinct from a search or
    // filter simply matching nothing. Drives the "create your first entry" empty state, mirroring
    // the Swift/Android fix for the same feedback (2026-12): a brand-new vault previously showed
    // "Select an entry" in the detail pane, which makes no sense when there's nothing to select.
    val vaultIsEmpty = remember(entries) { entries.none { it.deletedAt == null } }
    var searchScope by remember { mutableStateOf(SearchScope.ALL_FIELDS) }
    var showAdvancedSearch by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }

    // Computed once here (off the main thread) and shared by both the filter-menu badge count
    // and `filtered` below, instead of each running its own separate O(n²) DuplicateDetector
    // scan. produceState's block runs in a coroutine, so `entries` changing (edit, sync, import)
    // never risks a synchronous scan blocking a composition/recomposition pass on a large vault —
    // matches the fix applied to Android's VaultScreen on 2026-09-18.
    val duplicateGroups by produceState(initialValue = emptyList<DuplicateDetector.DuplicateGroup>(), entries) {
        value = withContext(Dispatchers.Default) { DuplicateDetector.detect(entries.filter { it.deletedAt == null }) }
    }
    val duplicateIds = remember(duplicateGroups) { duplicateGroups.flatMap { it.entries }.map { it.id }.toSet() }
    val duplicateCount = remember(duplicateGroups) { duplicateGroups.sumOf { it.entries.size } }

    val filtered = remember(entries, query, sortOption, typeFilter, searchScope, duplicateIds) {
        val q = query.trim().lowercase()
        val base = entries
            // Every filter except BIN/DUPLICATES operates only on active (non-Bin) entries — a
            // soft-deleted entry should never surface under All/Favorites/Login/Cards/2FA/Duplicates.
            .filter { typeFilter == EntryTypeFilter.BIN || it.deletedAt == null }
            .filter { if (typeFilter == EntryTypeFilter.DUPLICATES) it.id in duplicateIds else typeFilter.matches(it) }
            .filter { q.isEmpty() || searchScope.matches(it, q) }
        base.sortedWith(sortOption.comparator())
    }

    var sidebarWidth by remember { mutableStateOf(300.dp) } // 260dp + 15%, per explicit request
    val density = LocalDensity.current

    Row(Modifier.fillMaxSize()) {
        Column(
            Modifier.width(sidebarWidth).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val hasStaleVaults = remember(activeVault.id) {
                    VaultRegistry.staleVaultIds(VaultRegistry.loadVaults(), activeVault.id).isNotEmpty()
                }
                TextButton(onClick = { showVaultManager = true }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Text(activeVault.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.width(2.dp))
                    Box {
                        Icon(Icons.Filled.UnfoldMore, contentDescription = stringResource(Res.string.switch_vault_cd), modifier = Modifier.size(16.dp))
                        if (hasStaleVaults) {
                            Box(
                                Modifier.align(Alignment.TopEnd).size(7.dp).clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.error),
                            )
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                SortMenuButton(sortOption, onChange = { sortOption = it })
                SmallIconButton(onClick = { showNewEntryDialog = true }) {
                    Icon(Icons.Filled.Add, contentDescription = stringResource(Res.string.add_entry_cd), modifier = Modifier.size(18.dp))
                }
                SmallIconButton(onClick = { showJoinGroupDialog = true }) {
                    Icon(
                        if (isSyncConfigured) Icons.Filled.CloudDone else Icons.Filled.CloudOff,
                        contentDescription = stringResource(Res.string.settings_sync),
                        tint = if (isSyncConfigured) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
                SmallIconButton(onClick = { showSettingsDialog = true }) {
                    Icon(Icons.Filled.Settings, contentDescription = stringResource(Res.string.common_settings), modifier = Modifier.size(16.dp))
                }
            }
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    CompactTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = stringResource(Res.string.search_placeholder),
                        textStyle = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.width(4.dp))
                SmallIconButton(onClick = { showAdvancedSearch = !showAdvancedSearch }) {
                    Icon(
                        Icons.Filled.FilterList,
                        contentDescription = stringResource(Res.string.advanced_search_cd),
                        tint = if (showAdvancedSearch) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
                EntryTypeFilterMenuButton(typeFilter, entries = entries, duplicateCount = duplicateCount, onChange = { typeFilter = it })
            }
            if (showAdvancedSearch) {
                Spacer(Modifier.height(6.dp))
                SearchScopeChipsRow(searchScope, onChange = { searchScope = it })
            }
            Spacer(Modifier.height(4.dp))
            if (filtered.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(if (vaultIsEmpty && query.isEmpty() && typeFilter == EntryTypeFilter.ALL) Res.string.no_entries_yet else Res.string.desktop_no_entries_yet),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            } else {
                val listState = rememberLazyListState()
                Box(Modifier.weight(1f)) {
                    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                        items(filtered, key = { it.id }) { entry ->
                            val isSelected = selection == entry.id
                            EntryRow(
                                entry = entry,
                                isSelected = isSelected,
                                faviconService = faviconService,
                                onClick = { requestSelectionChange { selection = entry.id } },
                                onDeleteRequested = { requestDelete(entry) },
                            )
                        }
                    }
                    // Only actually visible once content overflows the pane, matching every
                    // other scrollable dialog in this app (ActivityLog, PasswordHealth, Settings).
                    VerticalScrollbar(
                        adapter = rememberScrollbarAdapter(listState),
                        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                    )
                }
            }
        }
        Box(
            Modifier
                .fillMaxHeight()
                .width(6.dp)
                .pointerHoverIcon(PointerIcon(java.awt.Cursor(java.awt.Cursor.E_RESIZE_CURSOR)))
                .draggable(
                    orientation = Orientation.Horizontal,
                    state = rememberDraggableState { delta ->
                        val newWidth = sidebarWidth + with(density) { delta.toDp() }
                        sidebarWidth = newWidth.coerceIn(200.dp, 480.dp)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            VerticalDivider()
        }
        Box(Modifier.weight(1f).fillMaxHeight()) {
            val currentEntry = selection?.let { id -> entries.firstOrNull { it.id == id } }
            if (currentEntry == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(if (vaultIsEmpty) Res.string.no_entries_yet else Res.string.entry_select_placeholder),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            } else {
                EntryDetailPane(
                    key = currentEntry.id,
                    entry = currentEntry,
                    db = db,
                    dek = dek,
                    activeVault = activeVault,
                    syncManager = syncManager,
                    faviconService = faviconService,
                    securityLogger = securityLogger,
                    onSaved = { refresh() },
                    onDeleted = { refresh(); selection = null },
                    onDirtyChanged = { isCurrentEntryDirty = it },
                )
            }
        }
    }

    if (showNewEntryDialog) {
        NewEntryDialog(
            db = db,
            dek = dek,
            syncManager = syncManager,
            securityLogger = securityLogger,
            faviconService = faviconService,
            onDismiss = { showNewEntryDialog = false },
            onSaved = { saved -> refresh(); selection = saved.id; showNewEntryDialog = false },
        )
    }

    val pending = pendingSelectionChange
    if (pending != null) {
        AlertDialog(
            onDismissRequest = { pendingSelectionChange = null },
            title = { Text(stringResource(Res.string.entry_discard_changes_title)) },
            text = { Text(stringResource(Res.string.entry_discard_changes_body)) },
            confirmButton = {
                TextButton(onClick = {
                    isCurrentEntryDirty = false
                    pendingSelectionChange = null
                    pending()
                }) { Text(stringResource(Res.string.common_discard)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingSelectionChange = null }) { Text(stringResource(Res.string.common_cancel)) }
            },
        )
    }

    if (showJoinGroupDialog) {
        if (isSyncConfigured) {
            SyncStatusDialog(
                syncStore = syncStore,
                syncManager = syncManager,
                licenseManager = licenseManager,
                scope = syncScope,
                onDismiss = { showJoinGroupDialog = false; refreshSyncConfigured() },
            )
        } else if (showCreateGroupDialog) {
            CreateGroupDialog(
                syncStore = syncStore,
                syncManager = syncManager,
                licenseManager = licenseManager,
                scope = syncScope,
                onDismiss = { showCreateGroupDialog = false; refreshSyncConfigured() },
            )
        } else if (showJoinFormDialog) {
            JoinGroupDialog(
                syncStore = syncStore,
                syncManager = syncManager,
                scope = syncScope,
                onDismiss = { showJoinFormDialog = false; refreshSyncConfigured() },
            )
        } else {
            SyncChooserDialog(
                onCreateGroup = { showCreateGroupDialog = true },
                onJoinGroup = { showJoinFormDialog = true },
                onDismiss = { showJoinGroupDialog = false },
            )
        }
    }

    if (showActivityLogDialog) {
        ActivityLogDialog(db = db, dek = dek, onDismiss = { showActivityLogDialog = false })
    }

    if (showPasswordHealthDialog) {
        PasswordHealthDialog(
            db = db, dek = dek, controller = passwordHealthController,
            onSelectEntry = { id -> showPasswordHealthDialog = false; selection = id },
            onDismiss = { showPasswordHealthDialog = false },
        )
    }

    if (showBackupDialog) {
        BackupDialog(
            db = db, dek = dek, syncManager = syncManager, securityLogger = securityLogger,
            onImported = { refresh() },
            onDismiss = { showBackupDialog = false },
        )
    }

    if (showDataProtectionDialog) {
        DataProtectionDialog(
            isSyncConfigured = isSyncConfigured,
            deviceCount = if (isSyncConfigured) syncStore.peers.size + 1 else 1,
            onDismiss = { showDataProtectionDialog = false },
        )
    }

    if (showSettingsDialog) {
        SettingsDialog(
            db = db,
            dek = dek,
            securityLogger = securityLogger,
            onShowActivityLog = { showSettingsDialog = false; showActivityLogDialog = true },
            onShowSync = { showSettingsDialog = false; showJoinGroupDialog = true },
            onShowPasswordHealth = { showSettingsDialog = false; showPasswordHealthDialog = true },
            onShowBackup = { showSettingsDialog = false; showBackupDialog = true },
            onShowDataProtection = { showSettingsDialog = false; showDataProtectionDialog = true },
            onLockVault = { securityLogger.log(SecurityEventType.VAULT_LOCKED); showSettingsDialog = false; onLock() },
            onLanguageChanged = onLanguageChanged,
            onDismiss = { showSettingsDialog = false },
        )
    }

    if (showVaultManager) {
        VaultManagerDialog(
            activeVault = activeVault,
            isActiveVaultSyncConfigured = isSyncConfigured,
            onSwitchVault = { vault -> showVaultManager = false; onSwitchVault(vault) },
            // Leaving the sync group (if configured) needs the live syncManager/syncStore for
            // THIS vault, which is only available while it's still open — done here, before
            // handing off to onDeleteActiveVault, which closes that same db as its first step.
            onDeleteActiveVault = {
                showVaultManager = false
                syncScope.launch {
                    if (syncStore.isConfigured) {
                        try { syncManager.leaveGroup() } catch (e: Exception) { /* best-effort, matches leaveGroup()'s own internal fallbacks */ }
                    }
                    onDeleteActiveVault()
                }
            },
            onDismiss = { showVaultManager = false },
        )
    }

    if (showListPermaDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showListPermaDeleteConfirm = false },
            title = { Text(stringResource(Res.string.entry_delete_permanently_title, listEntryToDelete?.name.orEmpty())) },
            confirmButton = {
                TextButton(onClick = {
                    showListPermaDeleteConfirm = false
                    listEntryToDelete?.let { permanentlyDeleteEntry(it) }
                    listEntryToDelete = null
                }) { Text(stringResource(Res.string.entry_delete_permanently_button)) }
            },
            dismissButton = {
                TextButton(onClick = { showListPermaDeleteConfirm = false; listEntryToDelete = null }) { Text(stringResource(Res.string.common_cancel)) }
            },
        )
    }
}

/** Port of Swift's SyncSettingsView "configured" state — device list with per-peer
 * suspend/resume + revoke, an "Add a device" QR/code invite, and an overall
 * "Disconnect & Revoke" for this device leaving the whole group. No "Create a sync group"
 * button here (Apple-IAP exclusive per the agreed business model — see project_sync_model.md
 * memory), matching this client's join-only v1 scope. */
/** Matches Swift's `.formatted(.relative(presentation: .named))` used for the same "Last seen"
 * row — a raw ISO timestamp ("2026-09-05T11:53:32.219396Z") isn't something a user should have
 * to parse mentally. Falls back to the raw string if it isn't parseable (defensive, shouldn't
 * happen — `lastSeenAt` is always written by `Instant.now().toString()`). */
@Composable
private fun formatRelativeTime(iso: String): String {
    val then = runCatching { java.time.Instant.parse(iso) }.getOrNull() ?: return iso
    val seconds = java.time.Duration.between(then, java.time.Instant.now()).seconds.coerceAtLeast(0)
    return when {
        seconds < 60 -> stringResource(Res.string.time_just_now)
        seconds < 3600 -> {
            val minutes = seconds / 60
            if (minutes == 1L) stringResource(Res.string.time_minute_singular_ago) else stringResource(Res.string.time_minutes_ago, minutes.toInt())
        }
        seconds < 86400 -> {
            val hours = seconds / 3600
            if (hours == 1L) stringResource(Res.string.time_hour_singular_ago) else stringResource(Res.string.time_hours_ago, hours.toInt())
        }
        else -> {
            val days = seconds / 86400
            if (days == 1L) stringResource(Res.string.time_day_singular_ago) else stringResource(Res.string.time_days_ago, days.toInt())
        }
    }
}

@Composable
private fun SyncStatusDialog(syncStore: SyncStore, syncManager: SyncManager, licenseManager: LicenseManager, scope: kotlinx.coroutines.CoroutineScope, onDismiss: () -> Unit) {
    var isLeaving by remember { mutableStateOf(false) }
    var showConfirmLeave by remember { mutableStateOf(false) }
    var showAddDevice by remember { mutableStateOf(false) }
    var peerToRevoke by remember { mutableStateOf<SyncPeer?>(null) }
    var peers by remember { mutableStateOf(syncStore.peers) }
    fun refreshPeers() { peers = syncStore.peers }
    // Committed on blur, like Swift's DeviceNameField — not on every keystroke, which used to
    // call renameDevice() (resetting lastHeartbeatSentAt and restarting the engine) per
    // character, so each new keystroke's engine restart cancelled the in-flight heartbeat send
    // from the previous one and the rename never actually reached the relay.
    var nameDraft by remember { mutableStateOf(syncStore.deviceName ?: "") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val leaveRequiresConnectionText = stringResource(Res.string.sync_leave_requires_connection)
    val disableRequiresConnectionText = stringResource(Res.string.sync_disable_relay_failed)

    AlertDialog(
        onDismissRequest = { if (!isLeaving) onDismiss() },
        title = { Text(stringResource(Res.string.settings_sync)) },
        text = {
            val syncScrollState = rememberScrollState()
            Column(Modifier.width(420.dp)) {
            Box(Modifier.heightIn(max = 480.dp)) {
            Column(Modifier.verticalScroll(syncScrollState).padding(end = 8.dp)) {
                SectionLabel(stringResource(Res.string.sync_this_device))
                SectionCard {
                    val nameDirty = nameDraft.isNotBlank() && nameDraft != syncStore.deviceName
                    val relayRenameFailedText = stringResource(Res.string.sync_rename_relay_failed)
                    fun commitName() {
                        if (nameDirty) {
                            syncManager.renameDevice(nameDraft) { _ ->
                                scope.launch { errorMessage = relayRenameFailedText }
                            }
                        }
                    }
                    FieldBox(
                        label = stringResource(Res.string.field_name),
                        value = nameDraft,
                        onValueChange = { nameDraft = it },
                        onFocusChanged = { focus -> if (!focus.isFocused) commitName() },
                        onImeDone = { commitName() },
                        trailing = if (nameDirty) {
                            {
                                SmallIconButton(onClick = { commitName() }) {
                                    Icon(Icons.Filled.Check, contentDescription = stringResource(Res.string.common_save), tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                }
                            }
                        } else null,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(Res.string.sync_server_label), style = MaterialTheme.typography.labelSmall, color = fieldLabelColor)
                    Text(SyncManager.SERVER_URL, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { syncManager.forceSyncNow() },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(Res.string.sync_now))
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(Res.string.sync_relay_open_source_note),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Spacer(Modifier.height(16.dp))
                SectionLabel(stringResource(Res.string.sync_paired_devices))
                SectionCard {
                    if (peers.isEmpty()) {
                        Text(stringResource(Res.string.sync_no_paired_devices), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        peers.forEachIndexed { index, peer ->
                            SyncPeerRow(
                                peer = peer,
                                onToggleSuspend = {
                                    syncStore.peers = syncStore.peers.map {
                                        if (it.inboxId == peer.inboxId) it.copy(isSuspended = !it.isSuspended) else it
                                    }
                                    refreshPeers()
                                },
                                onRevoke = { peerToRevoke = peer },
                            )
                            if (index != peers.lastIndex) {
                                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                            }
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                // Peer discovery relies on short-polling, not a push notification — a device
                // that just joined only becomes visible here once this device's own next poll
                // happens to pick up its announcement, up to a full poll interval away. Reported
                // live (2026-07-31) as "didn't appear" when checked before that window elapsed.
                Text(
                    stringResource(Res.string.sync_new_device_delay_note),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Spacer(Modifier.height(16.dp))
                // Always visible/clickable regardless of entitlement (option (c), decided
                // 2026-09-14) — AddDeviceDialog itself shows the license paywall when not
                // entitled, same pattern as CreateGroupDialog, rather than a disabled control or
                // a numeric "X left" label (the old one-shot-per-vault free invite no longer
                // exists on any platform now that Lemon Squeezy gives Windows/Linux a real
                // purchase flow too).
                OutlinedButton(
                    onClick = { showAddDevice = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.QrCode, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(Res.string.sync_add_a_device))
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(Res.string.sync_add_device_hint),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            VerticalScrollbar(
                adapter = rememberScrollbarAdapter(syncScrollState),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
            )
            }
            HorizontalDivider(Modifier.padding(top = 8.dp))
            }
        },
        confirmButton = {
            // Neutral, not red — matches the Swift app's own list-entry button exactly. Reported
            // live (2026-09-15): a red button here, next to the genuinely destructive (and
            // correctly red) per-peer "Revoke" button elsewhere on this same screen, read as more
            // alarming/ambiguous than intended for what's just "stop syncing," not a destructive
            // action against another device.
            TextButton(
                enabled = !isLeaving,
                onClick = { showConfirmLeave = true },
            ) { Text(if (isLeaving) stringResource(Res.string.sync_disconnecting) else stringResource(Res.string.sync_disable_sync)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isLeaving) { Text(stringResource(Res.string.common_close)) }
        },
    )

    if (showAddDevice) {
        AddDeviceDialog(syncManager = syncManager, licenseManager = licenseManager, scope = scope, onDismiss = { showAddDevice = false })
    }

    peerToRevoke?.let { peer ->
        AlertDialog(
            onDismissRequest = { peerToRevoke = null },
            title = { Text(stringResource(Res.string.sync_revoke_title, peer.deviceName)) },
            text = {
                Text(
                    stringResource(Res.string.sync_revoke_body, peer.deviceName),
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = {
                TextButton(
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        peerToRevoke = null
                        scope.launch {
                            syncManager.revokeDevice(peer)
                            refreshPeers()
                        }
                    },
                ) { Text(stringResource(Res.string.common_revoke)) }
            },
            dismissButton = { TextButton(onClick = { peerToRevoke = null }) { Text(stringResource(Res.string.common_cancel)) } },
        )
    }

    if (showConfirmLeave) {
        AlertDialog(
            onDismissRequest = { showConfirmLeave = false },
            title = { Text(stringResource(Res.string.sync_disconnect_confirm_title)) },
            text = {
                Text(
                    stringResource(Res.string.sync_disconnect_confirm_body),
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = {
                TextButton(
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        showConfirmLeave = false
                        isLeaving = true
                        scope.launch {
                            try {
                                syncManager.leaveGroup()
                                onDismiss()
                            } catch (e: fr.tducray.mypwdtool.sync.SyncError.LeaveRequiresConnection) {
                                errorMessage = leaveRequiresConnectionText
                            } catch (e: fr.tducray.mypwdtool.sync.SyncError.DisableRequiresConnection) {
                                errorMessage = disableRequiresConnectionText
                            } finally {
                                isLeaving = false
                            }
                        }
                    },
                ) { Text(stringResource(Res.string.sync_disable_sync)) }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmLeave = false }) { Text(stringResource(Res.string.common_cancel)) }
            },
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
private fun SyncPeerRow(peer: SyncPeer, onToggleSuspend: () -> Unit, onRevoke: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.Laptop, contentDescription = null,
                    modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(6.dp))
                Text(peer.deviceName, style = MaterialTheme.typography.bodyMedium)
                if (peer.isSuspended) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xFFFF9800).copy(alpha = 0.15f))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    ) {
                        Text(stringResource(Res.string.sync_suspended_badge), fontSize = 10.sp, color = Color(0xFFFF9800))
                    }
                }
            }
            peer.lastSeenAt?.let {
                Text(stringResource(Res.string.sync_last_seen, formatRelativeTime(it)), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        SmallIconButton(onClick = onToggleSuspend) {
            Icon(
                if (peer.isSuspended) Icons.Filled.PlayCircle else Icons.Filled.PauseCircle,
                contentDescription = if (peer.isSuspended) stringResource(Res.string.sync_resume_cd, peer.deviceName) else stringResource(Res.string.sync_suspend_cd, peer.deviceName),
                tint = if (peer.isSuspended) Color(0xFF34A853) else Color(0xFFFF9800),
                modifier = Modifier.size(18.dp),
            )
        }
        SmallIconButton(onClick = onRevoke) {
            Icon(
                Icons.Filled.GppBad,
                contentDescription = stringResource(Res.string.sync_revoke_cd, peer.deviceName),
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** Port of Swift's SyncShowPairingCodeView — shows this device's own pairing code (QR + text +
 * copy) so another device can join without this one needing a network round-trip. */
@Composable
private fun AddDeviceDialog(syncManager: SyncManager, licenseManager: LicenseManager, scope: kotlinx.coroutines.CoroutineScope, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var pairingCode by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val isPurchased by licenseManager.isPurchased.collectAsState()
    // Re-verifies every time this dialog opens (option (c), decided 2026-09-14: "Add a device"
    // pays for itself the same way "Create a group" does, no separate free allowance) — same
    // "don't cache forever" discipline as CreateGroupDialog/the Play Billing fix.
    LaunchedEffect(Unit) { licenseManager.revalidate() }
    LaunchedEffect(isPurchased) {
        if (!isPurchased) return@LaunchedEffect
        try {
            pairingCode = syncManager.currentPairingCode()
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
    }

    if (!isPurchased) {
        LicensePaywallDialog(licenseManager = licenseManager, scope = scope, onDismiss = onDismiss)
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.sync_add_device_title)) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    stringResource(Res.string.sync_add_device_instructions),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                val code = pairingCode
                when {
                    code != null -> {
                        Image(generateQrCodeImage(code), contentDescription = stringResource(Res.string.sync_pairing_qr_cd), modifier = Modifier.size(220.dp))
                        Spacer(Modifier.height(16.dp))
                        Text(
                            code,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.heightIn(max = 80.dp).verticalScroll(rememberScrollState()),
                        )
                        Spacer(Modifier.height(12.dp))
                        TextButton(onClick = { clipboard.setText(AnnotatedString(code)) }) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(6.dp))
                            // fontSize alone, without an explicit lineHeight, left the text's own
                            // line box too tight for its descenders ("y", "p") at this size —
                            // clipped the bottom of "Copy" live (2026-07-30 screenshot).
                            Text(stringResource(Res.string.common_copy_code), fontSize = 13.sp, lineHeight = 18.sp)
                        }
                    }
                    error != null -> Text(error!!, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                    else -> CircularProgressIndicator(modifier = Modifier.size(32.dp))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.common_close)) } },
    )
}

/** Top-level "not yet configured" entry point — matches the macOS app's own "Synchronisation"
 * screen exactly (Create/Join as two equally-weighted choices), replacing the previous design
 * where "Create a group" was a secondary link embedded below the Join form. Requested 2026-09-15
 * so both Kotlin platforms mirror this reference layout (see the Android counterpart,
 * `SyncChooserScreen`). */
@Composable
private fun SyncChooserDialog(onCreateGroup: () -> Unit, onJoinGroup: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.settings_sync)) },
        text = {
            Column {
                Text(
                    stringResource(Res.string.sync_choose_section_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onCreateGroup, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(Res.string.sync_create_group_tab_production))
                }
                Spacer(Modifier.height(8.dp))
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
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.common_close)) } },
    )
}

@Composable
private fun JoinGroupDialog(
    syncStore: SyncStore,
    syncManager: SyncManager,
    scope: kotlinx.coroutines.CoroutineScope,
    onDismiss: () -> Unit,
) {
    var pairingCode by remember { mutableStateOf("") }
    var deviceName by remember { mutableStateOf(syncStore.lastDeviceNameDraft ?: java.net.InetAddress.getLocalHost().hostName) }
    var error by remember { mutableStateOf<String?>(null) }
    var isJoining by remember { mutableStateOf(false) }

    val couldntJoinTemplate = stringResource(Res.string.sync_couldnt_join)
    AlertDialog(
        onDismissRequest = { if (!isJoining) onDismiss() },
        title = { Text(stringResource(Res.string.sync_join_group_title)) },
        text = {
            Column {
                Text(
                    stringResource(Res.string.field_device_name_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = deviceName,
                    onValueChange = { deviceName = it; syncStore.lastDeviceNameDraft = it },
                    placeholder = { Text(stringResource(Res.string.field_device_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    stringResource(Res.string.field_pairing_code),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = pairingCode,
                    onValueChange = { pairingCode = it; error = null },
                    placeholder = { Text(stringResource(Res.string.sync_paste_code_placeholder)) },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(Res.string.sync_join_hint_desktop),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = pairingCode.isNotBlank() && deviceName.isNotBlank() && !isJoining,
                onClick = {
                    isJoining = true
                    syncStore.lastDeviceNameDraft = deviceName
                    scope.launch {
                        try {
                            syncManager.joinGroup(pairingCode, deviceName)
                            isJoining = false
                            onDismiss()
                        } catch (e: Exception) {
                            isJoining = false
                            error = couldntJoinTemplate.format(e.message ?: e.javaClass.simpleName)
                        }
                    }
                },
            ) { Text(if (isJoining) stringResource(Res.string.sync_joining) else stringResource(Res.string.sync_join)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isJoining) { Text(stringResource(Res.string.common_cancel)) }
        },
    )
}

/** Gates [content] on [licenseManager]'s entitlement — shows [LicensePaywallDialog] until a
 * license is activated, then the real create-group form. Split out from [CreateGroupDialog]'s
 * body so the paywall/create-form distinction is structurally obvious, mirroring Android's
 * `CreateGroupScreen`/`SyncPaywallSection` split. */
@Composable
private fun CreateGroupDialog(
    syncStore: SyncStore,
    syncManager: SyncManager,
    licenseManager: LicenseManager,
    scope: kotlinx.coroutines.CoroutineScope,
    onDismiss: () -> Unit,
) {
    val isPurchased by licenseManager.isPurchased.collectAsState()
    // Re-verifies every time this dialog opens, not just once after activation — same "don't
    // cache forever" discipline as Android's Play Billing fix (2026-09-12): catches a
    // subscription cancelled from elsewhere (Lemon Squeezy's own customer portal) since the last
    // check.
    LaunchedEffect(Unit) { licenseManager.revalidate() }

    // A real checkout activates near-instantly and silently (via the mypwdtool:// OS handoff) —
    // reported live 2026-09-15: with no confirmation shown anywhere, it wasn't obvious the
    // paywall had actually been satisfied rather than just skipped. Shown once, briefly, the
    // first time this dialog composition observes isPurchased go from false to true. Declared
    // BEFORE the early return below (not after) — `remember`'s initial value is only ever
    // evaluated the first time this line is actually reached, and while !isPurchased that early
    // return happens first, so declaring these after it would see wasPurchasedBefore start
    // already `true` (isPurchased's own value by the time the return stops happening), and the
    // false-to-true transition would never be observed. Confirmed by reasoning through Compose's
    // remember-skip-on-early-return behavior before it shipped as a real bug, not caught live.
    var showActivatedBanner by remember { mutableStateOf(false) }
    var wasPurchasedBefore by remember { mutableStateOf(isPurchased) }
    LaunchedEffect(isPurchased) {
        if (isPurchased && !wasPurchasedBefore) {
            showActivatedBanner = true
            delay(4000)
            showActivatedBanner = false
        }
        wasPurchasedBefore = isPurchased
    }

    if (!isPurchased) {
        LicensePaywallDialog(licenseManager = licenseManager, scope = scope, onDismiss = onDismiss)
        return
    }

    var deviceName by remember { mutableStateOf(syncStore.lastDeviceNameDraft ?: java.net.InetAddress.getLocalHost().hostName) }
    var isCreating by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pairingCode by remember { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboardManager.current

    AlertDialog(
        onDismissRequest = { if (!isCreating) onDismiss() },
        title = { Text(stringResource(Res.string.sync_create_group_title)) },
        text = {
            val code = pairingCode
            if (code != null) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        stringResource(Res.string.sync_add_device_instructions),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    Image(generateQrCodeImage(code), contentDescription = stringResource(Res.string.sync_pairing_qr_cd), modifier = Modifier.size(220.dp))
                    Spacer(Modifier.height(16.dp))
                    Text(
                        code,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.heightIn(max = 80.dp).verticalScroll(rememberScrollState()),
                    )
                    Spacer(Modifier.height(12.dp))
                    TextButton(onClick = { clipboard.setText(AnnotatedString(code)) }) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(Res.string.common_copy_code), fontSize = 13.sp, lineHeight = 18.sp)
                    }
                }
            } else {
                Column {
                    if (showActivatedBanner) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = androidx.compose.ui.graphics.Color(0xFF34A853), modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                stringResource(Res.string.sync_paywall_activated_confirmation),
                                style = MaterialTheme.typography.labelSmall,
                                color = androidx.compose.ui.graphics.Color(0xFF34A853),
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                    // Read-only — unlike Swift, Kotlin has no configurable relay URL
                    // (SyncManager.SERVER_URL is a fixed constant) — shown purely so this
                    // dialog's layout matches the macOS reference (requested 2026-09-15), not
                    // because it's ever editable here.
                    OutlinedTextField(
                        value = SyncManager.SERVER_URL,
                        onValueChange = {},
                        label = { Text(stringResource(Res.string.field_relay_server_url)) },
                        singleLine = true,
                        enabled = false,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = deviceName,
                        onValueChange = { deviceName = it; syncStore.lastDeviceNameDraft = it },
                        label = { Text(stringResource(Res.string.field_device_name)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    error?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            if (pairingCode != null) {
                TextButton(onClick = onDismiss) { Text(stringResource(Res.string.common_close)) }
            } else {
                TextButton(
                    enabled = deviceName.isNotBlank() && !isCreating,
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
        },
        dismissButton = {
            if (pairingCode == null) TextButton(onClick = onDismiss, enabled = !isCreating) { Text(stringResource(Res.string.common_cancel)) }
        },
    )
}

/** Windows/Linux port of Android's `SyncPaywallSection` — shown by [CreateGroupDialog] until
 * [LicenseManager.isPurchased] is true. Two paths to get a key in: paste one manually (always
 * works), or receive it automatically via the `mypwdtool://license?key=...` OS handoff
 * ([SingleInstanceGuard.pendingActivationUri]) after completing the Lemon Squeezy checkout in the
 * system browser — polled the same way `showRequested` already is elsewhere in this file. */
@Composable
private fun LicensePaywallDialog(licenseManager: LicenseManager, scope: kotlinx.coroutines.CoroutineScope, onDismiss: () -> Unit) {
    var licenseKeyInput by remember { mutableStateOf("") }
    val isBusy by licenseManager.isBusy.collectAsState()
    val errorMessage by licenseManager.errorMessage.collectAsState()
    val deviceName = remember { java.net.InetAddress.getLocalHost().hostName }

    LaunchedEffect(Unit) {
        while (true) {
            delay(300)
            val uri = SingleInstanceGuard.pendingActivationUri.getAndSet(null)
            if (uri != null) {
                val key = SingleInstanceGuard.parseLicenseKey(uri)
                if (key != null) {
                    licenseKeyInput = key
                    licenseManager.activate(key, deviceName)
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        title = { Text(stringResource(Res.string.sync_paywall_title)) },
        text = {
            Column {
                Text(
                    stringResource(Res.string.sync_paywall_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                // Primary path: opens the Lemon Squeezy checkout in the system browser. Its
                // redirect_url (mypwdtool://license?key=[license_key], set via a one-off
                // POST /v1/checkouts call — not settable from the dashboard UI at all) hands the
                // key straight back via the OS URI handoff (SingleInstanceGuard), auto-activating
                // via the LaunchedEffect above — no manual paste needed in the common case.
                Button(
                    enabled = !isBusy,
                    onClick = {
                        runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(LicenseManager.CHECKOUT_URL)) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(Res.string.sync_paywall_subscribe_generic)) }
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(Res.string.sync_paywall_browser_notice),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(Modifier.height(16.dp))
                // Fallback path: paste a key obtained elsewhere (e.g. purchased on another
                // device, or the checkout redirect didn't make it back for some reason).
                Text(
                    stringResource(Res.string.field_license_key),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = licenseKeyInput,
                    onValueChange = { licenseKeyInput = it },
                    placeholder = { Text(stringResource(Res.string.field_license_key)) },
                    singleLine = true,
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth(),
                )
                errorMessage?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(Res.string.sync_paywall_legal_desktop),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = licenseKeyInput.isNotBlank() && !isBusy,
                onClick = { scope.launch { licenseManager.activate(licenseKeyInput, deviceName) } },
            ) { Text(if (isBusy) stringResource(Res.string.sync_paywall_activating) else stringResource(Res.string.sync_paywall_activate)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isBusy) { Text(stringResource(Res.string.common_cancel)) }
        },
    )
}

@Composable
private fun EntryRow(
    entry: Entry,
    isSelected: Boolean,
    faviconService: FaviconService,
    onClick: () -> Unit,
    onDeleteRequested: () -> Unit,
) {
    // Right-click → Delete, matching Swift's .contextMenu on each row exactly (confirm-before-
    // delete still happens one level up, in VaultScreen, same as the Swift confirmationDialog).
    androidx.compose.foundation.ContextMenuArea(
        items = {
            val label = if (entry.deletedAt != null) "Delete Permanently" else "Delete"
            listOf(androidx.compose.foundation.ContextMenuItem(label, onDeleteRequested))
        },
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent)
                .clickableRow(onClick)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            EntryIcon(entry.entryType, size = 28.dp, domain = entry.website?.let(::extractDomain), faviconService = faviconService)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    entry.name,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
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
}

private fun Modifier.clickableRow(onClick: () -> Unit): Modifier =
    this.then(Modifier.clickable(onClick = onClick))

@Composable
private fun EntryDetailPane(
    key: UUID,
    entry: Entry,
    db: VaultDatabase,
    dek: ByteArray,
    activeVault: VaultRecord,
    syncManager: SyncManager,
    faviconService: FaviconService,
    securityLogger: SecurityEventLogger,
    onSaved: (Entry) -> Unit,
    onDeleted: () -> Unit,
    onDirtyChanged: (Boolean) -> Unit = {},
) {
    var showVaultTransfer by remember { mutableStateOf(false) }
    val otherVaults = remember { VaultRegistry.loadVaults().filter { it.id != activeVault.id } }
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
    var totpSecret by remember(key) { mutableStateOf(dec(entry.encryptedTOTPSecret, "totpSecret")) }
    var passkeyRelyingPartyId by remember(key) { mutableStateOf(entry.passkeyRelyingPartyId ?: "") }
    var passkeyCredentialId by remember(key) { mutableStateOf(dec(entry.encryptedPasskeyCredentialId, "passkeyCredentialId")) }
    var passkeyUserHandle by remember(key) { mutableStateOf(dec(entry.encryptedPasskeyUserHandle, "passkeyUserHandle")) }
    var isFavorite by remember(key) { mutableStateOf(entry.isFavorite) }
    var showPassword by remember(key) { mutableStateOf(false) }
    var showPasswordGenerator by remember(key) { mutableStateOf(false) }
    var showCvv by remember(key) { mutableStateOf(false) }
    var showPin by remember(key) { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var isDirty by remember(key) { mutableStateOf(false) }
    LaunchedEffect(isDirty) { onDirtyChanged(isDirty) }

    // Port of Swift's EntryDetailViewModel.loadPasswordHistory: each row's ciphertext is the
    // entry's own former encryptedPassword, carried into password_history unchanged (still
    // decryptable under the same "password" AAD it was originally encrypted with), newest first.
    var passwordHistory by remember(key) { mutableStateOf<List<Pair<Instant, String>>>(emptyList()) }
    var showHistory by remember(key) { mutableStateOf(false) }

    // Port of Swift's EntryDetailViewModel.clearSensitiveFields(): decrypted secrets shouldn't
    // linger in memory once this entry is no longer being viewed. Keyed on `key` (not just
    // fired once on final unmount) so it also fires when the user switches to a different entry,
    // not only when the pane closes entirely.
    DisposableEffect(key) {
        onDispose {
            password = ""
            note = ""
            cardNumber = ""
            cardExpiry = ""
            cardCvv = ""
            cardPin = ""
            totpSecret = ""
            passkeyCredentialId = ""
            passkeyUserHandle = ""
            passwordHistory = emptyList()
        }
    }
    fun loadPasswordHistory() {
        passwordHistory = db.fetchPasswordHistory(entry.id).mapNotNull { h ->
            runCatching { CryptoManager.decrypt(h.encryptedPassword, dek, CryptoManager.aad(vaultId, entry.id.toString(), "password")) }
                .getOrNull()?.let { h.changedAt to it }
        }
    }
    // One-time cleanup for a legacy encryptedPreviousPassword left over from before the
    // handleSavePassword AAD-mismatch fix (2026-07-30) — this client's UI never surfaced that
    // field, but an entry synced in from a not-yet-updated device could still carry a stale
    // value. Migrate it into Password History (matching Swift's own equivalent cleanup) instead
    // of leaving it to linger forever, then clear it.
    LaunchedEffect(key) {
        val legacy = entry.encryptedPreviousPassword
        if (legacy != null) {
            val decrypted = runCatching { CryptoManager.decrypt(legacy, dek, CryptoManager.aad(vaultId, entry.id.toString(), "previousPassword")) }.getOrNull()
            if (!decrypted.isNullOrEmpty()) {
                val reEncrypted = CryptoManager.encrypt(decrypted, dek, CryptoManager.aad(vaultId, entry.id.toString(), "password"))
                db.insertPasswordHistory(PasswordHistoryEntry(entryId = entry.id, encryptedPassword = reEncrypted))
            }
            db.updateEntry(entry.copy(encryptedPreviousPassword = null))
        }
        loadPasswordHistory()
    }

    // Reloads the form fields whenever this exact entry changes underneath us — a sync message
    // applying an inbound update, or the Chrome extension writing a new password directly to the
    // DB, both refresh VaultScreen's `entries` list (see onVaultChanged), which flows a fresh
    // `entry` (newer `updatedAt`) into this same still-open pane. Without this, the pane kept
    // showing stale decrypted values until the user navigated away and back, which force-disposed
    // and recreated it — observed live (2026-07-29). Skipped while the user has unsaved local
    // edits, so an incoming external change never silently clobbers in-progress typing.
    var loadedUpdatedAt by remember(key) { mutableStateOf(entry.updatedAt) }
    LaunchedEffect(entry.updatedAt) {
        if (entry.updatedAt != loadedUpdatedAt && !isDirty) {
            entryType = entry.entryType
            name = entry.name
            username = entry.username ?: ""
            websites = entry.websites.ifEmpty { listOf("") }
            password = dec(entry.encryptedPassword, "password")
            note = dec(entry.encryptedNote, "note")
            cardNumber = dec(entry.encryptedCardNumber, "cardNumber")
            cardExpiry = dec(entry.encryptedCardExpiry, "cardExpiry")
            cardCvv = dec(entry.encryptedCardCVV, "cardCvv")
            cardPin = dec(entry.encryptedCardPin, "cardPin")
            totpSecret = dec(entry.encryptedTOTPSecret, "totpSecret")
            passkeyRelyingPartyId = entry.passkeyRelyingPartyId ?: ""
            passkeyCredentialId = dec(entry.encryptedPasskeyCredentialId, "passkeyCredentialId")
            passkeyUserHandle = dec(entry.encryptedPasskeyUserHandle, "passkeyUserHandle")
            isFavorite = entry.isFavorite
            loadedUpdatedAt = entry.updatedAt
            loadPasswordHistory()
        }
    }

    fun <T> dirty(set: (T) -> Unit): (T) -> Unit = { isDirty = true; set(it) }

    fun enc(plain: String, field: String): String? =
        plain.takeIf { it.isNotEmpty() }?.let { CryptoManager.encrypt(it, dek, CryptoManager.aad(vaultId, entry.id.toString(), field)) }

    fun save() {
        val now = Instant.now()
        // Archive the outgoing password into Password History before overwriting it — matches
        // Swift's EntryDetailViewModel.save() (compares decrypted old vs. new so a no-op edit
        // doesn't spam history with identical entries).
        val oldEncryptedPassword = entry.encryptedPassword
        if (oldEncryptedPassword != null && dec(oldEncryptedPassword, "password") != password) {
            db.insertPasswordHistory(PasswordHistoryEntry(entryId = entry.id, encryptedPassword = oldEncryptedPassword))
        }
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
            encryptedTOTPSecret = enc(totpSecret, "totpSecret"),
            passkeyRelyingPartyId = passkeyRelyingPartyId.takeIf { it.isNotEmpty() },
            encryptedPasskeyCredentialId = enc(passkeyCredentialId, "passkeyCredentialId"),
            encryptedPasskeyUserHandle = enc(passkeyUserHandle, "passkeyUserHandle"),
            entryType = entryType,
            isFavorite = isFavorite,
            updatedAt = now,
        )
        db.updateEntry(toSave)
        syncManager.enqueueUpsert(toSave)
        securityLogger.log(SecurityEventType.ENTRY_UPDATED, detail = name)
        isDirty = false
        loadedUpdatedAt = now
        loadPasswordHistory()
        onSaved(toSave)
    }

    fun toggleFavorite() {
        val newValue = !isFavorite
        isFavorite = newValue
        val updated = entry.copy(isFavorite = newValue, updatedAt = Instant.now())
        db.updateEntry(updated)
        syncManager.enqueueUpsert(updated)
        if (newValue) securityLogger.log(SecurityEventType.ENTRY_FAVORITED, detail = entry.name)
        onSaved(updated)
    }

    /** Moves the entry to the Bin (soft delete) — reversible via `restoreEntry`, purged 30 days
     * later (see BinPurger). No confirmation: matches the row context-menu delete, which also
     * acts immediately now that this is reversible — only "Delete Permanently" below still
     * confirms, since that one's genuinely irreversible. */
    fun trashEntry() {
        val updated = entry.copy(deletedAt = Instant.now(), updatedAt = Instant.now())
        db.updateEntry(updated)
        syncManager.enqueueUpsert(updated)
        securityLogger.log(SecurityEventType.ENTRY_TRASHED, detail = entry.name)
        onDeleted()
    }

    /** Clears the Bin marker — stays on the same detail view (unlike trashEntry/
     * permanentlyDeleteEntry, which both navigate away), matching Swift's restoreEntry(). */
    fun restoreEntry() {
        val updated = entry.copy(deletedAt = null, updatedAt = Instant.now())
        db.updateEntry(updated)
        syncManager.enqueueUpsert(updated)
        securityLogger.log(SecurityEventType.ENTRY_RESTORED, detail = entry.name)
        onSaved(updated)
    }

    /** The real, irreversible removal — either the user emptying an entry out of the Bin, or
     * the 30-day auto-purge (BinPurger, which operates directly against the DB). */
    fun permanentlyDeleteEntry() {
        db.deleteEntry(entry.id)
        syncManager.enqueueDelete(entry.id)
        securityLogger.log(SecurityEventType.ENTRY_DELETED, detail = entry.name)
        onDeleted()
    }

    val scrollState = rememberScrollState()
    Column(Modifier.fillMaxSize()) {
        // Sticky header — name/Save/favorite — deliberately outside the scrollable area below
        // (see Save's own comment for why: it used to live inside the scroll and could scroll
        // out of view entirely on a tall entry, observed live 2026-07-29).
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                entry.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = { save() },
                enabled = name.isNotBlank() && isDirty,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) { Text(stringResource(Res.string.common_save), fontSize = 13.sp) }
            SmallIconButton(onClick = { toggleFavorite() }) {
                Icon(
                    if (isFavorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                    contentDescription = stringResource(Res.string.entry_favorite_cd),
                    tint = if (isFavorite) Color(0xFFFFC107) else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        HorizontalDivider()
        Column(
            Modifier.weight(1f).padding(horizontal = 20.dp).verticalScroll(scrollState).padding(vertical = 16.dp),
        ) {
        if (entry.deletedAt != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFFEA4335).copy(alpha = 0.08f))
                    .padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(Res.string.entry_in_bin_notice, entry.deletedAt.toString()),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(10.dp))
        }

        SectionCard {
            SegmentedTypePicker(entryType, onChange = dirty { entryType = it })
            Spacer(Modifier.height(12.dp))
            SectionLabel(stringResource(Res.string.entry_name_label))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                EntryIcon(entryType, size = 28.dp, domain = websites.firstOrNull()?.let(::extractDomain), faviconService = faviconService)
                Spacer(Modifier.width(10.dp))
                CompactTextField(
                    value = name,
                    onValueChange = dirty { name = it },
                    placeholder = stringResource(Res.string.field_name),
                    textStyle = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
        }
        Spacer(Modifier.height(10.dp))

        if (entryType == EntryType.LOGIN) {
            SectionLabel(stringResource(Res.string.section_general))
            SectionCard {
                FieldBox(stringResource(Res.string.field_username), username, dirty { username = it }, trailing = {
                    CopyIconButton(clipboard, username)
                })
                websites.forEachIndexed { idx, url ->
                    Spacer(Modifier.height(6.dp))
                    FieldBox(stringResource(Res.string.field_website), url, dirty { newVal -> websites = websites.toMutableList().also { it[idx] = newVal } }, trailing = {
                        if (websites.size > 1) {
                            SmallIconButton(onClick = { isDirty = true; websites = websites.toMutableList().also { it.removeAt(idx) } }) {
                                Icon(Icons.Filled.RemoveCircle, contentDescription = stringResource(Res.string.common_remove), tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                            }
                        }
                    })
                }
                Spacer(Modifier.height(6.dp))
                TextButton(
                    onClick = { isDirty = true; websites = websites + "" },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                ) {
                    Icon(Icons.Filled.AddCircle, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(Res.string.entry_add_url), fontSize = 13.sp)
                }
            }
            Spacer(Modifier.height(10.dp))

            SectionLabel(stringResource(Res.string.field_password))
            SectionCard {
                val toggleVisibilityText = stringResource(Res.string.common_toggle_visibility_cd)
                val generateText = stringResource(Res.string.entry_generate_password_cd)
                FieldBox(
                    stringResource(Res.string.field_password), password, dirty { password = it },
                    isPassword = !showPassword,
                    trailing = {
                        SmallIconButton(onClick = {
                            if (!showPassword) securityLogger.log(SecurityEventType.PASSWORD_REVEALED, detail = entry.name)
                            showPassword = !showPassword
                        }) {
                            Icon(if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = toggleVisibilityText, modifier = Modifier.size(16.dp))
                        }
                        CopyIconButton(clipboard, password, onCopied = { securityLogger.log(SecurityEventType.PASSWORD_COPIED, detail = entry.name) })
                        SmallIconButton(onClick = { showPasswordGenerator = true }) {
                            Icon(Icons.Filled.Casino, contentDescription = generateText, modifier = Modifier.size(16.dp))
                        }
                    },
                )
            }
            Spacer(Modifier.height(10.dp))

            TotpSection(key, totpSecret, dirty { totpSecret = it }, clipboard)
            Spacer(Modifier.height(10.dp))

            PasskeySection(
                key,
                passkeyRelyingPartyId, dirty { passkeyRelyingPartyId = it },
                passkeyCredentialId, dirty { passkeyCredentialId = it },
                passkeyUserHandle, dirty { passkeyUserHandle = it },
                clipboard,
            )
            Spacer(Modifier.height(10.dp))

            if (passwordHistory.isNotEmpty()) {
                TextButton(onClick = { showHistory = true }) {
                    Icon(Icons.Filled.History, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(Res.string.password_history_title, passwordHistory.size), fontSize = 13.sp)
                }
                Spacer(Modifier.height(10.dp))
            }
        }

        if (entryType == EntryType.CARD) {
            SectionLabel(stringResource(Res.string.section_credit_card))
            SectionCard {
                // Matches Swift's behavior: while focused, the raw digits are shown as typed (no
                // reflowing space insertion mid-edit, which was jumping the cursor — the first
                // digit of each new group of 4 kept landing at the end instead of where typed);
                // the grouped-with-spaces display only appears once the field loses focus.
                var cardNumberFocused by remember { mutableStateOf(false) }
                val toggleVisibilityText = stringResource(Res.string.common_toggle_visibility_cd)
                FieldBox(
                    stringResource(Res.string.field_card_number),
                    if (cardNumberFocused) cardNumber else formatCardNumber(cardNumber),
                    dirty { cardNumber = it.filter(Char::isDigit).take(19) },
                    onFocusChanged = { cardNumberFocused = it.isFocused },
                    trailing = { CopyIconButton(clipboard, cardNumber) },
                )
                Spacer(Modifier.height(6.dp))
                FieldBox(stringResource(Res.string.field_card_expires), cardExpiry, dirty { cardExpiry = it })
                Spacer(Modifier.height(6.dp))
                FieldBox(stringResource(Res.string.field_card_cvv), cardCvv, dirty { cardCvv = it }, isPassword = !showCvv, trailing = {
                    SmallIconButton(onClick = { showCvv = !showCvv }) {
                        Icon(if (showCvv) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = toggleVisibilityText, modifier = Modifier.size(16.dp))
                    }
                })
                Spacer(Modifier.height(6.dp))
                FieldBox(stringResource(Res.string.field_card_pin), cardPin, dirty { cardPin = it }, isPassword = !showPin, trailing = {
                    SmallIconButton(onClick = { showPin = !showPin }) {
                        Icon(if (showPin) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = toggleVisibilityText, modifier = Modifier.size(16.dp))
                    }
                })
            }
            Spacer(Modifier.height(10.dp))
        }

        SectionLabel(stringResource(Res.string.section_note))
        SectionCard {
            BasicTextField(
                value = note,
                onValueChange = dirty { note = it },
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White)
                    .padding(8.dp),
            )
        }

        Spacer(Modifier.height(10.dp))
        SectionLabel(stringResource(Res.string.entry_information))
        SectionCard {
            Text(stringResource(Res.string.entry_created, entry.createdAt.toString()), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(Res.string.entry_updated, entry.updatedAt.toString()), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(10.dp))
        if (entry.deletedAt != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { restoreEntry() },
                    contentPadding = PaddingValues(vertical = 8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Filled.RestoreFromTrash, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(Res.string.entry_restore), fontSize = 13.sp)
                }
                OutlinedButton(
                    onClick = { showDeleteConfirm = true },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    contentPadding = PaddingValues(vertical = 8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(Res.string.entry_delete_permanently_button), fontSize = 13.sp)
                }
            }
        } else {
            OutlinedButton(
                onClick = { showVaultTransfer = true },
                enabled = otherVaults.isNotEmpty(),
                contentPadding = PaddingValues(vertical = 8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.AutoMirrored.Filled.DriveFileMove, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(Res.string.vault_transfer_cd), fontSize = 13.sp)
            }
            Spacer(Modifier.height(8.dp))
            // Reversible now (the Bin), so no confirmation needed here — the irreversible
            // action is "Delete Permanently" above, from within the Bin.
            OutlinedButton(
                onClick = { trashEntry() },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                contentPadding = PaddingValues(vertical = 8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(Res.string.entry_delete_entry), fontSize = 13.sp)
            }
        }
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text(stringResource(Res.string.entry_delete_permanently_title, name)) },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    permanentlyDeleteEntry()
                }) { Text(stringResource(Res.string.entry_delete_permanently_button)) }
            },
            dismissButton = { TextButton(onClick = { showDeleteConfirm = false }) { Text(stringResource(Res.string.common_cancel)) } },
        )
    }

    if (showHistory) {
        LaunchedEffect(Unit) { securityLogger.log(SecurityEventType.PASSWORD_HISTORY_REVEALED, detail = entry.name) }
        AlertDialog(
            onDismissRequest = { showHistory = false },
            title = { Text(stringResource(Res.string.password_history_dialog_title)) },
            text = {
                Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                    passwordHistory.forEach { (changedAt, pwd) ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Text(pwd, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                            Text(changedAt.toString(), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        HorizontalDivider()
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showHistory = false }) { Text(stringResource(Res.string.common_close)) } },
        )
    }

    if (showVaultTransfer) {
        VaultTransferDialog(
            otherVaults = otherVaults,
            onDismiss = { showVaultTransfer = false },
            onTransfer = { targetVault, targetPassword, isMove ->
                VaultTransferService.transfer(
                    entryId = entry.id, sourceDb = db, sourceDek = dek,
                    sourceVaultName = activeVault.name, sourceSecurityLogger = securityLogger, sourceSyncManager = syncManager,
                    targetVault = targetVault, targetPassword = targetPassword, deleteFromSource = isMove,
                )
                showVaultTransfer = false
                if (isMove) onDeleted() else onSaved(entry)
            },
        )
    }

    if (showPasswordGenerator) {
        PasswordGeneratorDialog(
            onDismiss = { showPasswordGenerator = false },
            onUse = { isDirty = true; password = it; showPasswordGenerator = false },
        )
    }
}

@Composable
private fun VaultTransferDialog(otherVaults: List<VaultRecord>, onDismiss: () -> Unit, onTransfer: (VaultRecord, String, Boolean) -> Unit) {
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
                        Modifier.fillMaxWidth().clickable { selectedVault = vault }.padding(vertical = 6.dp),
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
                Text(stringResource(Res.string.vault_transfer_password_footer), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.fillMaxWidth().clickable { isMove = !isMove }.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = isMove, onCheckedChange = { isMove = it })
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(Res.string.vault_transfer_move_checkbox), fontSize = 12.sp)
                }
                error?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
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
internal fun SegmentedTypePicker(selected: EntryType, onChange: (EntryType) -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(9.dp))
            // Deliberately darker than SectionCard's own surfaceVariant background: this picker
            // is now nested inside a SectionCard (see NewEntryDialog/EntryDetailPane's header),
            // and using the same tone as its parent made the toggle's own track invisible —
            // reproduced live, 2026-09-10. `outline` gives it a real frame, matching the native
            // segmented-control look on macOS/iOS this app otherwise mirrors.
            .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
            .padding(3.dp),
    ) {
        listOf(EntryType.LOGIN to stringResource(Res.string.tab_login), EntryType.CARD to stringResource(Res.string.tab_card)).forEach { (type, label) ->
            val isSelected = selected == type
            Box(
                Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (isSelected) Color.White else Color.Transparent)
                    .clickableRow { onChange(type) }
                    .padding(horizontal = 14.dp, vertical = 5.dp),
            ) {
                Text(label, fontSize = 13.sp, fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
internal fun SectionLabel(text: String) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = fieldLabelColor, modifier = Modifier.padding(bottom = 4.dp))
}

@Composable
internal fun SectionCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(10.dp),
        content = content,
    )
}

/** A minimal, chrome-free text field — no Material "outlined box" decoration, no default 56dp
 * min-height. Matches the flat iOS/macOS field style (caption above, plain text below) far more
 * closely than `OutlinedTextField`, whose fixed padding/min-height was the main reason the
 * desktop UI felt so much emptier than the native apps at the same window size. */
@Composable
internal fun CompactTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    isPassword: Boolean = false,
    textStyle: TextStyle = TextStyle.Default,
    onImeDone: (() -> Unit)? = null,
) {
    Box(modifier, contentAlignment = Alignment.CenterStart) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = textStyle.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = if (onImeDone != null) KeyboardOptions(imeAction = ImeAction.Done) else KeyboardOptions.Default,
            keyboardActions = KeyboardActions(onDone = { onImeDone?.invoke() }),
            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        )
        if (value.isEmpty() && placeholder != null) {
            Text(placeholder, style = textStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun FieldBox(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    isPassword: Boolean = false,
    onFocusChanged: ((androidx.compose.ui.focus.FocusState) -> Unit)? = null,
    onImeDone: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = fieldLabelColor)
        Spacer(Modifier.height(2.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(Color.White)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CompactTextField(
                value = value,
                onValueChange = onValueChange,
                isPassword = isPassword,
                textStyle = MaterialTheme.typography.bodyMedium,
                onImeDone = onImeDone,
                modifier = Modifier.weight(1f).let {
                    if (onFocusChanged != null) it.onFocusChanged(onFocusChanged) else it
                },
            )
            trailing?.invoke(this)
        }
    }
}

/** A lighter grey than `onSurfaceVariant` — the field-label captions were too close in weight to
 * the values themselves, making it harder to tell label from data at a glance. */
private val fieldLabelColor = Color(0xFFACACB4)

/** 28dp icon buttons instead of Material's default 48dp minimum touch target — the biggest
 * single contributor to how much taller every field row was than the native apps'. */
@Composable
internal fun SmallIconButton(onClick: () -> Unit, content: @Composable () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(28.dp), content = content)
}

@Composable
internal fun CopyIconButton(clipboard: androidx.compose.ui.platform.ClipboardManager, value: String, onCopied: () -> Unit = {}) {
    var copied by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }
    SmallIconButton(onClick = {
        clipboard.setText(AnnotatedString(value))
        copied = true
        onCopied()
        // Port of Swift's ClipboardClearGuard: clear the clipboard ~45s after a copy, but only
        // if it still holds exactly what we put there (so we don't wipe something the user
        // copied from elsewhere in the meantime).
        scope.launch {
            delay(45_000)
            if (clipboard.getText()?.text == value) {
                clipboard.setText(AnnotatedString(""))
            }
        }
    }) {
        Icon(
            if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
            contentDescription = stringResource(Res.string.common_copy_cd),
            tint = if (copied) Color(0xFF34A853) else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
    }
}

internal fun formatCardNumber(digits: String): String =
    digits.filter(Char::isDigit).chunked(4).joinToString(" ")

/** Port of `Views/ActivityLogView.swift`. Icon/color per event type mirrors
 * `SecurityEventType.swift`'s `systemImage`/`tintColor`, trimmed to the event types this client
 * actually logs (see `SecurityEventType.kt` in :shared). */
@Composable
private fun ActivityLogDialog(db: VaultDatabase, dek: ByteArray, onDismiss: () -> Unit) {
    val vaultId = remember { db.vaultId?.toString() ?: "unknown-vault" }
    val events = remember {
        db.fetchSecurityEvents().map { row ->
            val detail = row.encryptedDetail?.let {
                runCatching { CryptoManager.decrypt(it, dek, CryptoManager.aad(vaultId, row.id.toString(), "security_event")) }.getOrNull()
            } ?: row.detail
            row to detail
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.activity_title)) },
        text = {
            if (events.isEmpty()) {
                Text(
                    stringResource(Res.string.activity_none_yet_desktop),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                val scrollState = rememberScrollState()
                Column {
                Box(Modifier.heightIn(max = 420.dp)) {
                    Column(Modifier.verticalScroll(scrollState).padding(end = 8.dp)) {
                        events.forEach { (row, detail) -> ActivityLogRow(row, detail) }
                    }
                    VerticalScrollbar(
                        adapter = rememberScrollbarAdapter(scrollState),
                        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                    )
                }
                HorizontalDivider(Modifier.padding(top = 8.dp))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.common_close)) } },
    )
}

@Composable
private fun ActivityLogRow(row: fr.tducray.mypwdtool.vault.SecurityEventRow, detail: String?) {
    val type = SecurityEventType.fromRawValue(row.eventType)
    val (icon, tint) = activityLogAppearance(type)
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(32.dp).clip(RoundedCornerShape(50)).background(tint.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(15.dp))
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(type?.let { stringResource(it.labelRes) } ?: row.eventType, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            if (!detail.isNullOrEmpty()) {
                Text(detail, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
        Text(
            java.time.format.DateTimeFormatter.ofPattern("MMM d, HH:mm").format(row.occurredAt.atZone(java.time.ZoneId.systemDefault())),
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun activityLogAppearance(type: SecurityEventType?): Pair<androidx.compose.ui.graphics.vector.ImageVector, Color> = when (type) {
    SecurityEventType.VAULT_UNLOCKED -> Icons.Filled.LockOpen to Color(0xFF34A853)
    SecurityEventType.VAULT_LOCKED -> Icons.Filled.Lock to Color(0xFF4285F4)
    SecurityEventType.MASTER_PASSWORD_CHANGED -> Icons.Filled.Key to Color(0xFFFF9800)
    SecurityEventType.ENTRY_CREATED -> Icons.Filled.AddCircle to Color(0xFF5457E6)
    SecurityEventType.ENTRY_UPDATED -> Icons.Filled.Edit to Color(0xFF5457E6)
    SecurityEventType.ENTRY_DELETED -> Icons.Filled.Delete to Color(0xFFEA4335)
    SecurityEventType.ENTRY_TRASHED -> Icons.Filled.Delete to Color(0xFFEA4335)
    SecurityEventType.ENTRY_RESTORED -> Icons.Filled.RestoreFromTrash to Color(0xFF34A853)
    SecurityEventType.ENTRY_FAVORITED -> Icons.Filled.Star to Color(0xFFFFC107)
    SecurityEventType.PASSWORD_REVEALED -> Icons.Filled.Visibility to Color(0xFF9C27B0)
    SecurityEventType.PASSWORD_HISTORY_REVEALED -> Icons.Filled.History to Color(0xFF9C27B0)
    SecurityEventType.PASSWORD_COPIED -> Icons.Filled.ContentCopy to Color(0xFF9C27B0)
    SecurityEventType.SYNC_GROUP_JOINED -> Icons.Filled.CloudDone to Color(0xFF009688)
    // Android tester-flavor-only events — never actually logged on desktop, but SecurityEventType
    // is a shared enum with an exhaustive `when` here, so both branches must exist regardless.
    SecurityEventType.SYNC_GROUP_CREATED -> Icons.Filled.CloudDone to Color(0xFF009688)
    SecurityEventType.SYNC_GROUP_CREATION_EXPIRED -> Icons.Filled.CloudOff to Color(0xFFFF9800)
    SecurityEventType.DEVICE_REVOKED -> Icons.Filled.GppBad to Color(0xFFEA4335)
    SecurityEventType.SELF_REVOKED -> Icons.Filled.Warning to Color(0xFFEA4335)
    SecurityEventType.SYNC_KEY_ROTATED -> Icons.Filled.Autorenew to Color(0xFF009688)
    SecurityEventType.PEER_LEFT_SYNC_GROUP -> Icons.Filled.GroupRemove to Color(0xFF9E9E9E)
    SecurityEventType.SYNC_INBOX_RECREATED -> Icons.Filled.Autorenew to Color(0xFFFF9800)
    SecurityEventType.SYNC_MESSAGE_UNDECRYPTABLE -> Icons.Filled.Warning to Color(0xFFFF9800)
    SecurityEventType.BACKUP_EXPORTED -> Icons.Filled.Upload to Color(0xFF009688)
    SecurityEventType.BACKUP_IMPORTED -> Icons.Filled.Download to Color(0xFF009688)
    SecurityEventType.CSV_IMPORTED -> Icons.Filled.Download to Color(0xFF009688)
    SecurityEventType.ENTRY_IMPORTED_FROM_VAULT -> Icons.Filled.Inbox to Color(0xFF009688)
    SecurityEventType.ENTRY_EXPORTED_TO_VAULT -> Icons.AutoMirrored.Filled.Send to Color(0xFF009688)
    null -> Icons.Filled.History to Color(0xFF9E9E9E)
}

/** Port of Swift's `DataProtectionView` — a static info page explaining the encryption model,
 * with a live sync-status banner at the top. */
@Composable
private fun DataProtectionDialog(isSyncConfigured: Boolean, deviceCount: Int, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.settings_data_protection)) },
        text = {
            val scrollState = rememberScrollState()
            Column(Modifier.width(480.dp)) {
            Box(Modifier.heightIn(max = 520.dp)) {
                Column(Modifier.verticalScroll(scrollState).padding(end = 8.dp)) {
                    SettingsCard {
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(40.dp).clip(RoundedCornerShape(10.dp))
                                    .background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color(0xFF2E8CFA), Color(0xFF5457E6)))),
                                contentAlignment = Alignment.Center,
                            ) { Icon(Icons.Filled.Lock, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp)) }
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(stringResource(Res.string.data_protection_vault_encrypted), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                Text(
                                    if (!isSyncConfigured) stringResource(Res.string.data_protection_sync_local_only)
                                    else if (deviceCount == 1) stringResource(Res.string.data_protection_sync_one_device)
                                    else stringResource(Res.string.data_protection_sync_multi_devices, deviceCount),
                                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    SectionLabel(stringResource(Res.string.data_protection_crypto_section))
                    SettingsCard {
                        DataProtectionRow(stringResource(Res.string.data_protection_row_encryption), "AES-256-GCM")
                        DataProtectionRow(stringResource(Res.string.data_protection_row_key_derivation), "PBKDF2-SHA256")
                        DataProtectionRow(stringResource(Res.string.data_protection_row_iterations), "400 000")
                        DataProtectionRow(stringResource(Res.string.data_protection_row_architecture), "DEK + KEK")
                        DataProtectionRow(stringResource(Res.string.data_protection_row_aad), "vault · entry · field")
                    }

                    Spacer(Modifier.height(16.dp))
                    DataProtectionBlock(
                        Icons.Filled.Computer, stringResource(Res.string.data_protection_on_devices_title),
                        listOf(
                            stringResource(Res.string.data_protection_on_devices_1), stringResource(Res.string.data_protection_on_devices_2),
                            stringResource(Res.string.data_protection_on_devices_3), stringResource(Res.string.data_protection_on_devices_4),
                            stringResource(Res.string.data_protection_on_devices_5),
                        ),
                    )

                    Spacer(Modifier.height(16.dp))
                    DataProtectionBlock(
                        Icons.Filled.Sync, stringResource(Res.string.data_protection_during_sync_title),
                        listOf(
                            stringResource(Res.string.data_protection_during_sync_1), stringResource(Res.string.data_protection_during_sync_2),
                            stringResource(Res.string.data_protection_during_sync_3), stringResource(Res.string.data_protection_during_sync_4),
                        ),
                    )

                    Spacer(Modifier.height(16.dp))
                    DataProtectionBlock(
                        Icons.Filled.Dns, stringResource(Res.string.data_protection_on_server_title),
                        listOf(
                            stringResource(Res.string.data_protection_on_server_1), stringResource(Res.string.data_protection_on_server_2),
                            stringResource(Res.string.data_protection_on_server_3), stringResource(Res.string.data_protection_on_server_4),
                            stringResource(Res.string.data_protection_on_server_5),
                        ),
                    )

                    Spacer(Modifier.height(16.dp))
                    DataProtectionBlock(
                        Icons.Filled.GppMaybe, stringResource(Res.string.data_protection_device_lost_title),
                        listOf(
                            stringResource(Res.string.data_protection_device_lost_1), stringResource(Res.string.data_protection_device_lost_2),
                            stringResource(Res.string.data_protection_device_lost_3), stringResource(Res.string.data_protection_device_lost_4),
                        ),
                    )

                    Spacer(Modifier.height(16.dp))
                    DataProtectionBlock(
                        Icons.Filled.GppBad, stringResource(Res.string.data_protection_not_do_title),
                        listOf(
                            stringResource(Res.string.data_protection_not_do_1), stringResource(Res.string.data_protection_not_do_2),
                            stringResource(Res.string.data_protection_not_do_3),
                        ),
                        iconColor = Color(0xFFFF9800),
                    )
                }
                VerticalScrollbar(
                    adapter = rememberScrollbarAdapter(scrollState),
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                )
            }
            HorizontalDivider(Modifier.padding(top = 8.dp))
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.common_close)) } },
    )
}

@Composable
private fun DataProtectionRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(value, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun DataProtectionBlock(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    items: List<String>,
    iconColor: Color = Color(0xFF5457E6),
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = iconColor, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = iconColor)
        }
        Spacer(Modifier.height(8.dp))
        items.forEach { item ->
            Row(Modifier.padding(bottom = 6.dp)) {
                Icon(Icons.Filled.Check, contentDescription = null, tint = iconColor, modifier = Modifier.size(12.dp).padding(top = 2.dp))
                Spacer(Modifier.width(8.dp))
                Text(item, fontSize = 12.sp)
            }
        }
    }
}
