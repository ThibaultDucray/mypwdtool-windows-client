package fr.tducray.mypwdtool.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.Key
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import fr.tducray.mypwdtool.vault.EntryType

/**
 * Port of `Services/FaviconService.swift`'s `FaviconView` fallback tile — gradient colors match
 * exactly (`(0.33,0.34,0.98)→(0.18,0.55,0.98)` for login, `(0.98,0.55,0.18)→(0.98,0.80,0.10)` for
 * card). No favicon fetching yet (out of scope for this UI pass, see
 * `project_windows_client_progress.md` in memory) — always renders the fallback icon tile.
 */
@Composable
fun EntryIcon(entryType: EntryType, size: androidx.compose.ui.unit.Dp = 32.dp) {
    val (start, end) = when (entryType) {
        EntryType.LOGIN -> Color(0.33f, 0.34f, 0.98f) to Color(0.18f, 0.55f, 0.98f)
        EntryType.CARD -> Color(0.98f, 0.55f, 0.18f) to Color(0.98f, 0.80f, 0.10f)
    }
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.25f))
            .background(Brush.linearGradient(listOf(start, end), start = Offset(0f, 0f), end = Offset.Infinite)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (entryType == EntryType.LOGIN) Icons.Filled.Key else Icons.Filled.CreditCard,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(size * 0.5f),
        )
    }
}
