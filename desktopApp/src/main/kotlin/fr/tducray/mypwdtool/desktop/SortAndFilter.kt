package fr.tducray.mypwdtool.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.LockClock
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.tducray.mypwdtool.shared.resources.Res
import fr.tducray.mypwdtool.shared.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import fr.tducray.mypwdtool.vault.Entry
import fr.tducray.mypwdtool.vault.EntryType

/** Port of `Models/Entry.swift`'s `SortOption` — same four options, same default (`nameAsc`).
 * No automatic favorite-first pinning: Swift's `EntryListViewModel.sorted(_:)` doesn't do that
 * either, sorting is purely by the chosen option. `labelRes` is a plain StringResource
 * descriptor — referencing one doesn't need composition, only resolving it via
 * `stringResource(option.labelRes)` at a UI call site does. */
enum class SortOption(val labelRes: StringResource) {
    NAME_ASC(Res.string.sort_name_asc),
    NAME_DESC(Res.string.sort_name_desc),
    UPDATED_ASC(Res.string.sort_updated_asc),
    UPDATED_DESC(Res.string.sort_updated_desc);

    fun comparator(): Comparator<Entry> = when (this) {
        NAME_ASC -> compareBy { it.name.lowercase() }
        NAME_DESC -> compareByDescending { it.name.lowercase() }
        UPDATED_ASC -> compareBy { it.updatedAt }
        UPDATED_DESC -> compareByDescending { it.updatedAt }
    }
}

/** Port of `Views/EntryListView.swift`'s `EntryTypeFilter`. `LOGINS`'s label was "Passwords" in
 * Swift; per explicit direction (2026-07-24) it's renamed to "Login" there too, reusing the exact
 * same string as the entry-type picker's own "Login" case (localized "Connexion" in French)
 * instead of a separate, inconsistent term. `TOTP` added per explicit direction (2026-07-24) so
 * entries with a 2FA secret set can be found instantly instead of scanning the whole list — added
 * to both this and Swift's `EntryTypeFilter` at the same time. `DUPLICATES` added 2026-09-18,
 * porting Android's [fr.tducray.mypwdtool.vault.DuplicateDetector]-backed filter for platform
 * parity — see VaultScreen's displayedEntries for how membership is actually resolved (like
 * BIN, it can't be expressed as a per-entry predicate here since it depends on the whole set). */
enum class EntryTypeFilter(val labelRes: StringResource, val icon: ImageVector) {
    ALL(Res.string.filter_all, Icons.Filled.GridView),
    FAVORITES(Res.string.filter_favorites, Icons.Filled.Star),
    LOGINS(Res.string.filter_login, Icons.Filled.Key),
    CARDS(Res.string.filter_cards, Icons.Filled.CreditCard),
    TOTP(Res.string.filter_totp, Icons.Filled.LockClock),
    DUPLICATES(Res.string.filter_duplicates, Icons.Filled.Layers),
    BIN(Res.string.filter_bin, Icons.Filled.Delete);

    /** Every case except BIN and DUPLICATES is expected to be evaluated against an
     * already-Bin-excluded list (see VaultScreen's displayedEntries) — BIN is the one place a
     * soft-deleted entry is ever shown, and DUPLICATES.matches is unreachable (membership is a
     * whole-vault computation, resolved separately, exactly like Android). Matches Swift's
     * EntryTypeFilter.matches exactly. */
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

/** Port of `Views/EntryListView.swift`'s `SearchScope` — which entry field(s) the search text is
 * matched against. Displayed as a row of chips below the search field (not a filter — the type
 * filter is the separate dropdown menu, see [EntryTypeFilterMenuButton]). */
enum class SearchScope(val labelRes: StringResource) {
    ALL_FIELDS(Res.string.search_scope_all_fields),
    NAME(Res.string.search_scope_name),
    USERNAME(Res.string.search_scope_username),
    URL(Res.string.search_scope_url);

    fun matches(entry: Entry, query: String): Boolean = when (this) {
        ALL_FIELDS -> entry.name.lowercase().contains(query) ||
            (entry.username?.lowercase()?.contains(query) == true) ||
            entry.websites.any { it.lowercase().contains(query) }
        NAME -> entry.name.lowercase().contains(query)
        USERNAME -> entry.username?.lowercase()?.contains(query) == true
        URL -> entry.websites.any { it.lowercase().contains(query) }
    }
}

@Composable
internal fun SortMenuButton(current: SortOption, onChange: (SortOption) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        SmallIconButton(onClick = { expanded = true }) {
            Icon(Icons.Filled.SwapVert, contentDescription = stringResource(Res.string.common_sort), modifier = Modifier.size(16.dp))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            SortOption.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(stringResource(option.labelRes), fontSize = 13.sp) },
                    leadingIcon = if (option == current) {
                        { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    } else null,
                    onClick = { onChange(option); expanded = false },
                )
            }
        }
    }
}

/** Port of the "Type filter menu" in `EntryListView.swift` — a dropdown (not chips) showing each
 * filter's icon, name, and live entry count. */
@Composable
internal fun EntryTypeFilterMenuButton(current: EntryTypeFilter, entries: List<Entry>, duplicateCount: Int, onChange: (EntryTypeFilter) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    // Hoisted out of DropdownMenu's content lambda, which only composes while `expanded` is
    // true — closing the menu tears down that whole subtree, so a computation placed inside it
    // has nothing to compare against on the next open and always recomputes from scratch. This
    // button itself stays composed regardless of the dropdown's open/closed state, so remember()
    // here is correctly preserved across opens. Same bug found and fixed in Android's
    // TypeFilterMenuButton (2026-09-17, reported as "the filters button is really slow on big
    // vaults"). duplicateCount is computed by the caller (VaultScreen), off the main thread —
    // same DuplicateDetector-based O(n²) scan Android moved off the main thread on 2026-09-18.
    val activeEntries = remember(entries) { entries.filter { it.deletedAt == null } }
    val counts = remember(entries, activeEntries, duplicateCount) {
        EntryTypeFilter.entries.associateWith { filter ->
            when (filter) {
                EntryTypeFilter.BIN -> entries.count { it.deletedAt != null }
                EntryTypeFilter.DUPLICATES -> duplicateCount
                else -> activeEntries.count { filter.matches(it) }
            }
        }
    }
    Box {
        SmallIconButton(onClick = { expanded = true }) {
            Icon(
                current.icon,
                contentDescription = stringResource(Res.string.common_filter),
                tint = if (current == EntryTypeFilter.ALL) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            EntryTypeFilter.entries.forEach { filter ->
                val count = counts.getValue(filter)
                DropdownMenuItem(
                    text = { val label = stringResource(filter.labelRes); Text(if (count > 0) "$label  ($count)" else label, fontSize = 13.sp) },
                    leadingIcon = { Icon(filter.icon, contentDescription = null, modifier = Modifier.size(16.dp)) },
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
internal fun SearchScopeChipsRow(current: SearchScope, onChange: (SearchScope) -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
    ) {
        SearchScope.entries.forEachIndexed { index, scope ->
            val isSelected = scope == current
            Box(
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isSelected) MaterialTheme.colorScheme.primary else Color.White)
                    .clickable { onChange(scope) }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text(
                    stringResource(scope.labelRes),
                    fontSize = 12.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurface,
                )
            }
            if (index != SearchScope.entries.lastIndex) Spacer(Modifier.width(6.dp))
        }
    }
}
