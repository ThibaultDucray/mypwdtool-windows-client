package fr.tducray.mypwdtool.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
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

    // Enforces "Require master password every" (SettingsScreen) — Android has no long-running
    // foreground process to poll like desktopApp's Main.kt loop, so this reacts to ON_STOP/ON_START
    // instead: remember when the app left the foreground, and re-lock on return if enough time
    // passed. No effect while unlocked-and-foregrounded, or while already locked.
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        var backgroundedAtMillis: Long? = null
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> backgroundedAtMillis = System.currentTimeMillis()
                androidx.lifecycle.Lifecycle.Event.ON_START -> {
                    val bg = backgroundedAtMillis
                    if (bg != null && dek != null) {
                        val elapsedMinutes = (System.currentTimeMillis() - bg) / 60_000
                        if (elapsedMinutes >= getRequirePasswordInterval(db).minutes) dek = null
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
        UnlockScreen(db) { newDek ->
            dek = newDek
            fr.tducray.mypwdtool.security.SecurityEventLogger(db, newDek).log(fr.tducray.mypwdtool.security.SecurityEventType.VAULT_UNLOCKED)
        }
    } else {
        VaultScreen(
            db = db, dek = currentDek,
            onLock = {
                fr.tducray.mypwdtool.security.SecurityEventLogger(db, currentDek).log(fr.tducray.mypwdtool.security.SecurityEventType.VAULT_LOCKED)
                dek = null
            },
        )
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
    data object Settings : VaultRoute()
    data object ActivityLog : VaultRoute()
    data object Sync : VaultRoute()
}

/** Port of desktopApp's SortAndFilter.kt SortOption — same four options, same default. */
private enum class SortOption(val displayName: String) {
    NAME_ASC("Name A→Z"), NAME_DESC("Name Z→A"), UPDATED_ASC("Updated ↑"), UPDATED_DESC("Updated ↓");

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
private enum class EntryTypeFilter(val displayName: String, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    ALL("All", Icons.Filled.GridView),
    FAVORITES("Favorites", Icons.Filled.Star),
    LOGINS("Login", Icons.Filled.Key),
    CARDS("Cards", Icons.Filled.CreditCard),
    TOTP("2FA", Icons.Filled.LockClock),
    DUPLICATES("Duplicates", Icons.Filled.Layers),
    BIN("Bin", Icons.Filled.Delete);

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
private enum class SearchScope(val displayName: String) {
    ALL_FIELDS("All fields"), NAME("Name"), USERNAME("Username"), URL("URL");

    fun matches(entry: Entry, query: String): Boolean = when (this) {
        ALL_FIELDS -> entry.name.lowercase().contains(query) || (entry.username?.lowercase()?.contains(query) == true) || entry.websites.any { it.lowercase().contains(query) }
        NAME -> entry.name.lowercase().contains(query)
        USERNAME -> entry.username?.lowercase()?.contains(query) == true
        URL -> entry.websites.any { it.lowercase().contains(query) }
    }
}

@Composable
private fun VaultScreen(db: VaultDatabase, dek: ByteArray, onLock: () -> Unit) {
    // Includes soft-deleted (Bin) entries — the active/Bin split happens in displayedEntries
    // below, matching desktopApp's own VaultScreen (`typeFilter == BIN || it.deletedAt == null`).
    var entries by remember { mutableStateOf(db.fetchAllEntries()) }
    fun refresh() { entries = db.fetchAllEntries() }

    var route by remember { mutableStateOf<VaultRoute>(VaultRoute.List) }
    var showChangePassword by remember { mutableStateOf(false) }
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
    val syncStore = remember { SyncStore(db, dek) }
    val syncManager = remember {
        SyncManager(
            db, syncStore, dek, platform = "Android", clientVersion = "1.1",
            securityLogger = securityLogger,
            onVaultChanged = { refresh() },
        ).also { if (syncStore.isConfigured) it.startEngine() }
    }
    DisposableEffect(Unit) { onDispose { syncManager.stopEngine() } }

    // Once per unlock session — matches desktopApp's own "on every app foreground" equivalent.
    LaunchedEffect(Unit) {
        fr.tducray.mypwdtool.vault.BinPurger.purgeExpiredEntries(db, syncManager, securityLogger)
        refresh()
    }

    // Battery/network discipline matching the iOS client's explicit choice (2026-09-04): don't
    // fight the OS to keep polling while backgrounded (no foreground service, no WorkManager
    // force-run) — just stop the engine on ON_STOP and pick back up on ON_START, where
    // resumeIfNeeded()'s pollLoop polls immediately on entry, giving the same "poll again on
    // appear" behavior as iOS without paying for a background wake in between.
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, syncManager) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> syncManager.stopEngine()
                androidx.lifecycle.Lifecycle.Event.ON_START -> syncManager.resumeIfNeeded()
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
    val displayedEntries = remember(entries, query, searchScope, typeFilter, sortOption) {
        val q = query.trim().lowercase()
        val duplicateIds = if (typeFilter == EntryTypeFilter.DUPLICATES) {
            DuplicateDetector.detect(entries.filter { it.deletedAt == null }).flatMap { it.entries }.map { it.id }.toSet()
        } else emptySet()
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
            query = query, onQueryChange = { query = it },
            searchScope = searchScope, onSearchScopeChange = { searchScope = it },
            typeFilter = typeFilter, onTypeFilterChange = { typeFilter = it },
            sortOption = sortOption, onSortChange = { sortOption = it },
            onEntryClick = { route = VaultRoute.Detail(it) },
            onAdd = { route = VaultRoute.New },
            onSettings = { route = VaultRoute.Settings },
            onLock = onLock,
        )
        is VaultRoute.Detail -> {
            val entry = entries.firstOrNull { it.id == current.id }
            if (entry == null) {
                route = VaultRoute.List
            } else {
                EntryFormScreen(
                    db = db, dek = dek, existing = entry, securityLogger = securityLogger, syncManager = syncManager,
                    onBack = { route = VaultRoute.List },
                    onSaved = { refresh(); route = VaultRoute.List },
                    onDeleted = { refresh(); route = VaultRoute.List },
                )
            }
        }
        is VaultRoute.New -> EntryFormScreen(
            db = db, dek = dek, existing = null, securityLogger = securityLogger, syncManager = syncManager,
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
            onChangePassword = { showChangePassword = true },
        )
        is VaultRoute.ActivityLog -> ActivityLogScreen(db = db, dek = dek, onBack = { route = VaultRoute.Settings })
        is VaultRoute.Sync -> SyncScreen(syncStore = syncStore, syncManager = syncManager, onBack = { route = VaultRoute.Settings })
    }

    if (showChangePassword) {
        ChangeMasterPasswordDialog(db = db, dek = dek, securityLogger = securityLogger, onDismiss = { showChangePassword = false })
    }
}

@Composable
private fun EntryListScreen(
    entries: List<Entry>,
    allEntries: List<Entry>,
    query: String, onQueryChange: (String) -> Unit,
    searchScope: SearchScope, onSearchScopeChange: (SearchScope) -> Unit,
    typeFilter: EntryTypeFilter, onTypeFilterChange: (EntryTypeFilter) -> Unit,
    sortOption: SortOption, onSortChange: (SortOption) -> Unit,
    onEntryClick: (UUID) -> Unit, onAdd: () -> Unit, onSettings: () -> Unit, onLock: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("My Passwords", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = onLock) { Icon(Icons.Filled.Lock, contentDescription = "Lock vault") }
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

            var showAdvancedSearch by rememberSaveable { mutableStateOf(false) }
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                TextField(
                    value = query, onValueChange = onQueryChange,
                    placeholder = { Text("Search…") },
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
                        Icons.Filled.FilterList, contentDescription = "Advanced search",
                        tint = if (showAdvancedSearch) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                SortMenuButton(sortOption, onSortChange)
                TypeFilterMenuButton(typeFilter, allEntries, onTypeFilterChange)
            }
            if (showAdvancedSearch) {
                Spacer(Modifier.height(6.dp))
                SearchScopeChipsRow(searchScope, onSearchScopeChange)
            }
            Spacer(Modifier.height(8.dp))

            if (entries.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        if (allEntries.isEmpty()) "No entries yet — tap + to add one." else "No entries match.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(entries, key = { it.id }) { entry ->
                            ListItem(
                                headlineContent = { Text(entry.name, fontWeight = FontWeight.Bold) },
                                supportingContent = entry.username?.let { { Text(it) } },
                                leadingContent = { Icon(if (entry.entryType == EntryType.CARD) Icons.Filled.CreditCard else Icons.Filled.Lock, contentDescription = null) },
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
        IconButton(onClick = { expanded = true }) { Icon(Icons.Filled.SwapVert, contentDescription = "Sort") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            SortOption.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.displayName) },
                    leadingIcon = if (option == current) { { Icon(Icons.Filled.Check, contentDescription = null) } } else null,
                    onClick = { onChange(option); expanded = false },
                )
            }
        }
    }
}

@Composable
private fun TypeFilterMenuButton(current: EntryTypeFilter, entries: List<Entry>, onChange: (EntryTypeFilter) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(current.icon, contentDescription = "Filter", tint = if (current == EntryTypeFilter.ALL) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            val activeEntries = entries.filter { it.deletedAt == null }
            val duplicateCount = remember(activeEntries) { DuplicateDetector.detect(activeEntries).sumOf { it.entries.size } }
            EntryTypeFilter.entries.forEach { filter ->
                val count = when (filter) {
                    EntryTypeFilter.BIN -> entries.count { it.deletedAt != null }
                    EntryTypeFilter.DUPLICATES -> duplicateCount
                    else -> activeEntries.count { filter.matches(it) }
                }
                DropdownMenuItem(
                    text = { Text(if (count > 0) "${filter.displayName}  ($count)" else filter.displayName) },
                    leadingIcon = { Icon(filter.icon, contentDescription = null) },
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
                    scope.displayName,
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
private fun EntryFormScreen(db: VaultDatabase, dek: ByteArray, existing: Entry?, securityLogger: fr.tducray.mypwdtool.security.SecurityEventLogger, syncManager: SyncManager, onBack: () -> Unit, onSaved: () -> Unit, onDeleted: () -> Unit) {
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
        totpSecret != dec("totpSecret", existing.encryptedTOTPSecret)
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
                encryptedCardNumber = enc("cardNumber", cardNumber), encryptedCardExpiry = enc("cardExpiry", cardExpiry), encryptedCardCVV = enc("cardCvv", cardCvv),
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
                encryptedCardNumber = enc("cardNumber", cardNumber), encryptedCardExpiry = enc("cardExpiry", cardExpiry), encryptedCardCVV = enc("cardCvv", cardCvv),
                encryptedTOTPSecret = enc("totpSecret", totpSecret),
                entryType = entryType, isFavorite = isFavorite, updatedAt = now,
            ).also { db.updateEntry(it) }.also {
                securityLogger.log(fr.tducray.mypwdtool.security.SecurityEventType.ENTRY_UPDATED, detail = name)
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

    // Immediate, independent of Save — matches desktopApp/Swift's toggleFavorite().
    fun toggleFavorite() {
        if (existing == null) return
        val newValue = !isFavorite
        isFavorite = newValue
        val updated = existing.copy(isFavorite = newValue, updatedAt = java.time.Instant.now())
        db.updateEntry(updated)
        syncManager.enqueueUpsert(updated)
        if (newValue) securityLogger.log(fr.tducray.mypwdtool.security.SecurityEventType.ENTRY_FAVORITED, detail = existing.name)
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
                    if (existing != null && !isInBin) {
                        IconButton(onClick = ::toggleFavorite) {
                            Icon(
                                if (isFavorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                                contentDescription = "Favorite",
                                tint = if (isFavorite) androidx.compose.ui.graphics.Color(0xFFFFC107) else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (existing != null && isInBin) {
                        IconButton(onClick = ::restoreEntry) {
                            Icon(Icons.Filled.RestoreFromTrash, contentDescription = "Restore")
                        }
                    }
                    if (existing != null) {
                        // Moving to Bin is reversible, so it acts immediately (no confirm) —
                        // matches desktopApp/Swift; only the irreversible permanent delete confirms.
                        IconButton(onClick = { if (isInBin) showConfirmDelete = true else trashEntry() }) {
                            Icon(Icons.Filled.Delete, contentDescription = if (isInBin) "Delete permanently" else "Move to Bin", tint = MaterialTheme.colorScheme.error)
                        }
                    }
                    if (!isInBin) {
                        TextButton(onClick = ::save, enabled = canSave) { Text("Save") }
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
                    trailingIcon = {
                        RevealCopyIcons(
                            passwordRevealed,
                            {
                                if (!passwordRevealed) securityLogger.log(fr.tducray.mypwdtool.security.SecurityEventType.PASSWORD_REVEALED, detail = name)
                                passwordRevealed = !passwordRevealed
                            },
                            password, clipboard,
                            onCopy = { securityLogger.log(fr.tducray.mypwdtool.security.SecurityEventType.PASSWORD_COPIED, detail = name) },
                        )
                    },
                )
            }

            Spacer(Modifier.height(20.dp))
            TotpSection(existing?.id, totpSecret, { totpSecret = it }, clipboard)

            if (existing != null && passwordHistory.isNotEmpty()) {
                Spacer(Modifier.height(20.dp))
                PasswordHistorySection(passwordHistory, clipboard)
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
            title = { Text("Permanently delete \"${name}\"?") },
            text = { Text("This can't be undone.") },
            confirmButton = {
                TextButton(onClick = { showConfirmDelete = false; permanentlyDeleteEntry() }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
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

/**
 * Port of desktopApp's TotpPasskeySections.kt TotpSection — collapsed "Add TOTP 2FA" button when
 * empty, live countdown + 6-digit code when a secret is present, no QR-scan (matches desktop;
 * Android camera-scan is a further step, not v0).
 */
@Composable
private fun TotpSection(key: Any?, secret: String, onSecretChange: (String) -> Unit, clipboard: androidx.compose.ui.platform.ClipboardManager) {
    var expanded by remember(key) { mutableStateOf(secret.isNotBlank()) }
    var showClearConfirm by remember(key) { mutableStateOf(false) }

    FormSectionLabel("Two-Factor Auth")
    if (!expanded) {
        TextButton(onClick = { expanded = true }) {
            Icon(Icons.Filled.AddCircle, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("Add TOTP 2FA authenticator")
        }
        return
    }

    FormSection {
        if (secret.isNotBlank()) {
            var code by remember(secret) { mutableStateOf(fr.tducray.mypwdtool.totp.TOTPGenerator.generate(secret)) }
            var secondsRemaining by remember { mutableStateOf(fr.tducray.mypwdtool.totp.TOTPGenerator.secondsRemaining()) }
            LaunchedEffect(secret) {
                while (true) {
                    code = fr.tducray.mypwdtool.totp.TOTPGenerator.generate(secret)
                    secondsRemaining = fr.tducray.mypwdtool.totp.TOTPGenerator.secondsRemaining()
                    kotlinx.coroutines.delay(1000)
                }
            }
            val currentCode = code
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("$secondsRemaining s", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(28.dp))
                Text(
                    currentCode?.let { it.take(3) + " " + it.drop(3) } ?: "Invalid secret",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                if (currentCode != null) {
                    IconButton(onClick = { clipboard.setText(AnnotatedString(currentCode)) }) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = "Copy code")
                    }
                }
            }
        }
        FormField(
            secret, onSecretChange, "TOTP secret (base32)",
            visualTransformation = PasswordVisualTransformation(),
            trailingIcon = if (secret.isNotBlank()) {
                { IconButton(onClick = { showClearConfirm = true }) { Icon(Icons.Filled.Close, contentDescription = "Clear", tint = MaterialTheme.colorScheme.error) } }
            } else null,
            showDivider = false,
        )
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("Remove this authenticator?") },
            confirmButton = { TextButton(onClick = { onSecretChange(""); expanded = false; showClearConfirm = false }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { showClearConfirm = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun PasswordHistorySection(history: List<Pair<java.time.Instant, String>>, clipboard: androidx.compose.ui.platform.ClipboardManager) {
    var expanded by remember { mutableStateOf(false) }
    val formatter = remember { java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(java.time.ZoneId.systemDefault()) }

    FormSectionLabel("Password history (${history.size})")
    if (!expanded) {
        TextButton(onClick = { expanded = true }) { Text("Show previous passwords") }
        return
    }
    FormSection {
        history.forEachIndexed { index, (changedAt, pwd) ->
            var revealed by remember(changedAt) { mutableStateOf(false) }
            Text(
                formatter.format(changedAt), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp, top = 6.dp),
            )
            FormField(
                value = pwd, onValueChange = {}, placeholder = "Password",
                visualTransformation = if (revealed) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = { RevealCopyIcons(revealed, { revealed = !revealed }, pwd, clipboard) },
                showDivider = index != history.lastIndex,
            )
        }
    }
}

@Composable
private fun RevealCopyIcons(revealed: Boolean, onToggleReveal: () -> Unit, value: String, clipboard: androidx.compose.ui.platform.ClipboardManager, onCopy: (() -> Unit)? = null) {
    Row {
        IconButton(onClick = onToggleReveal) {
            Icon(if (revealed) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = "Toggle visibility")
        }
        IconButton(onClick = { clipboard.setText(AnnotatedString(value)); onCopy?.invoke() }) {
            Icon(Icons.Filled.ContentCopy, contentDescription = "Copy")
        }
    }
}

/**
 * "Require master password every" — matches desktopApp's AppSettings.kt/RequirePasswordInterval
 * exactly (same setting key, same default), enforced in [AppRoot] via a lifecycle observer since
 * Android has no long-running foreground process to poll like the desktop client's Main.kt loop.
 */
private enum class RequirePasswordInterval(val minutes: Int, val displayName: String) {
    ONE_HOUR(60, "1 hour"),
    TWO_HOURS(120, "2 hours"),
    FOUR_HOURS(240, "4 hours"),
    EIGHT_HOURS(480, "8 hours"),
    ONE_DAY(1440, "1 day"),
    TWO_DAYS(2880, "2 days"),
    SEVEN_DAYS(10080, "7 days");

    companion object {
        val DEFAULT = FOUR_HOURS
        fun fromMinutes(minutes: Int): RequirePasswordInterval = entries.firstOrNull { it.minutes == minutes } ?: DEFAULT
    }
}

private const val REQUIRE_PASSWORD_INTERVAL_KEY = "require_password_every_minutes"

private fun getRequirePasswordInterval(db: VaultDatabase): RequirePasswordInterval =
    db.getSetting(REQUIRE_PASSWORD_INTERVAL_KEY)?.toIntOrNull()?.let { RequirePasswordInterval.fromMinutes(it) }
        ?: RequirePasswordInterval.DEFAULT

private fun setRequirePasswordInterval(db: VaultDatabase, interval: RequirePasswordInterval) {
    db.setSetting(REQUIRE_PASSWORD_INTERVAL_KEY, interval.minutes.toString())
}

@Composable
private fun SettingsScreen(
    db: VaultDatabase,
    onBack: () -> Unit,
    onLock: () -> Unit,
    onShowActivityLog: () -> Unit,
    onShowSync: () -> Unit,
    onChangePassword: () -> Unit,
) {
    var interval by remember { mutableStateOf(getRequirePasswordInterval(db)) }
    var showIntervalMenu by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
                title = { Text("Settings", fontWeight = FontWeight.Bold) },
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
            FormSectionLabel("Security")
            FormSection {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Require master password every", modifier = Modifier.weight(1f))
                    Box {
                        TextButton(onClick = { showIntervalMenu = true }) { Text(interval.displayName) }
                        DropdownMenu(expanded = showIntervalMenu, onDismissRequest = { showIntervalMenu = false }) {
                            RequirePasswordInterval.entries.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(option.displayName) },
                                    leadingIcon = if (option == interval) { { Icon(Icons.Filled.Check, contentDescription = null) } } else null,
                                    onClick = { interval = option; setRequirePasswordInterval(db, option); showIntervalMenu = false },
                                )
                            }
                        }
                    }
                }
                SettingsRow(Icons.Filled.Key, "Change master password", onChangePassword)
                SettingsRow(Icons.Filled.Lock, "Lock vault", onLock, destructive = true)
            }

            Spacer(Modifier.height(20.dp))
            FormSectionLabel("Vault")
            FormSection {
                SettingsRow(Icons.Filled.History, "Activity Log", onShowActivityLog)
                SettingsRow(Icons.Filled.CloudQueue, "Sync", onShowSync)
            }

            Spacer(Modifier.height(20.dp))
            FormSectionLabel("About")
            FormSection {
                Column(Modifier.padding(12.dp)) {
                    AboutRow("Version", "1.1")
                    AboutRow("Encryption", "AES-256-GCM (DEK + KEK)")
                    AboutRow("Key derivation", "PBKDF2-SHA256 · 400k iter.")
                    AboutRow("Storage", "SQLite (local)")
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SettingsRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit, destructive: Boolean = false) {
    val color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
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
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
                title = { Text("Activity Log", fontWeight = FontWeight.Bold) },
            )
        },
    ) { padding ->
        if (events.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text("No activity yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(padding)) {
                items(events, key = { it.id }) { event ->
                    val type = fr.tducray.mypwdtool.security.SecurityEventType.entries.firstOrNull { it.rawValue == event.eventType }
                    val detail = event.encryptedDetail?.let {
                        runCatching { CryptoManager.decrypt(it, dek, CryptoManager.aad(vaultId, event.id.toString(), "security_event")) }.getOrNull()
                    }
                    val label = type?.displayName ?: event.eventType
                    ListItem(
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

@Composable
private fun SyncScreen(syncStore: SyncStore, syncManager: SyncManager, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var syncStatus by remember { mutableStateOf<String?>(null) }
    var pairingCode by remember { mutableStateOf("") }
    var deviceName by remember { mutableStateOf(android.os.Build.MODEL ?: "Android") }
    var joined by remember { mutableStateOf(syncStore.isConfigured) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
                title = { Text("Sync", fontWeight = FontWeight.Bold) },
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
            if (joined) {
                Text("Sync is enabled on this device.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                FormSectionLabel("Join a sync group")
                FormSection {
                    FormField(deviceName, { deviceName = it }, "This device's name")
                    FormField(pairingCode, { pairingCode = it }, "Pairing code")
                }
                syncStatus?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(12.dp))
                Button(onClick = {
                    scope.launch {
                        try {
                            syncManager.joinGroup(pairingCode.trim(), deviceName.trim())
                            syncStatus = null
                            joined = true
                        } catch (e: Exception) {
                            syncStatus = "Failed: ${e.message}"
                        }
                    }
                }) { Text("Join") }
            }
        }
    }
}

/** Change-master-password flow: verify the current password actually unwraps the existing DEK,
 * then rewrap that *same* DEK under a freshly-derived KEK — matches desktopApp's
 * ChangeMasterPasswordDialog.kt exactly (entries never get re-encrypted). */
@Composable
private fun ChangeMasterPasswordDialog(db: VaultDatabase, dek: ByteArray, securityLogger: fr.tducray.mypwdtool.security.SecurityEventLogger, onDismiss: () -> Unit) {
    var currentPassword by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var success by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Change master password") },
        text = {
            if (success) {
                Text("Master password changed.", color = MaterialTheme.colorScheme.primary)
            } else {
                Column {
                    OutlinedTextField(value = currentPassword, onValueChange = { currentPassword = it; error = null }, label = { Text("Current password") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(value = newPassword, onValueChange = { newPassword = it; error = null }, label = { Text("New password") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(value = confirmPassword, onValueChange = { confirmPassword = it; error = null }, label = { Text("Confirm new password") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                    error?.let { Spacer(Modifier.height(8.dp)); Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            if (success) {
                TextButton(onClick = onDismiss) { Text("Close") }
            } else {
                TextButton(onClick = {
                    val params = db.getKDFParams()
                    val wrapped = db.getWrappedDEK()
                    val vaultId = db.vaultId
                    when {
                        params == null || wrapped == null || vaultId == null -> error = "Vault is corrupted — missing keys"
                        newPassword.isEmpty() -> error = "New password can't be empty"
                        newPassword != confirmPassword -> error = "Passwords don't match"
                        else -> {
                            try {
                                val currentKek = CryptoManager.deriveKey(currentPassword, params.salt, params.iterations)
                                val unwrapped = CryptoManager.unwrapDEK(wrapped, currentKek)
                                if (!unwrapped.contentEquals(dek)) {
                                    error = "Wrong current password"
                                } else {
                                    val newSalt = CryptoManager.generateSalt()
                                    val newKek = CryptoManager.deriveKey(newPassword, newSalt, params.iterations)
                                    val newWrapped = CryptoManager.wrapDEK(dek, newKek)
                                    db.rewrapDEK(vaultId, newSalt, params.iterations, newWrapped)
                                    securityLogger.log(fr.tducray.mypwdtool.security.SecurityEventType.MASTER_PASSWORD_CHANGED)
                                    success = true
                                }
                            } catch (e: AEADBadTagException) {
                                error = "Wrong current password"
                            } catch (e: Exception) {
                                error = "Wrong current password"
                            }
                        }
                    }
                }) { Text("Change") }
            }
        },
        dismissButton = { if (!success) TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
