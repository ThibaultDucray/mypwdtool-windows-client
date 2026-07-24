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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.tducray.mypwdtool.vault.Entry
import fr.tducray.mypwdtool.vault.EntryType

/** Port of `Models/Entry.swift`'s `SortOption` — same four options, same default (`nameAsc`).
 * No automatic favorite-first pinning: Swift's `EntryListViewModel.sorted(_:)` doesn't do that
 * either, sorting is purely by the chosen option. */
enum class SortOption(val displayName: String) {
    NAME_ASC("Name A→Z"),
    NAME_DESC("Name Z→A"),
    UPDATED_ASC("Updated ↑"),
    UPDATED_DESC("Updated ↓");

    fun comparator(): Comparator<Entry> = when (this) {
        NAME_ASC -> compareBy { it.name.lowercase() }
        NAME_DESC -> compareByDescending { it.name.lowercase() }
        UPDATED_ASC -> compareBy { it.updatedAt }
        UPDATED_DESC -> compareByDescending { it.updatedAt }
    }
}

/** Port of `Views/EntryListView.swift`'s `EntryTypeFilter` — minus `.duplicates`, which requires
 * duplicate detection (explicitly out of v1 scope, see `project_windows_client_scope.md`). */
enum class EntryTypeFilter(val displayName: String) {
    ALL("All"),
    FAVORITES("Favorites"),
    LOGINS("Passwords"),
    CARDS("Cards");

    fun matches(entry: Entry): Boolean = when (this) {
        ALL -> true
        FAVORITES -> entry.isFavorite
        LOGINS -> entry.entryType == EntryType.LOGIN
        CARDS -> entry.entryType == EntryType.CARD
    }
}

@Composable
internal fun SortMenuButton(current: SortOption, onChange: (SortOption) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        SmallIconButton(onClick = { expanded = true }) {
            Icon(Icons.Filled.SwapVert, contentDescription = "Sort", modifier = Modifier.size(16.dp))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            SortOption.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.displayName, fontSize = 13.sp) },
                    leadingIcon = if (option == current) {
                        { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    } else null,
                    onClick = { onChange(option); expanded = false },
                )
            }
        }
    }
}

@Composable
internal fun FilterChipsRow(current: EntryTypeFilter, onChange: (EntryTypeFilter) -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
    ) {
        EntryTypeFilter.entries.forEachIndexed { index, filter ->
            val isSelected = filter == current
            Box(
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isSelected) MaterialTheme.colorScheme.primary else Color.White)
                    .clickable { onChange(filter) }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text(
                    filter.displayName,
                    fontSize = 12.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurface,
                )
            }
            if (index != EntryTypeFilter.entries.lastIndex) Spacer(Modifier.width(6.dp))
        }
    }
}
