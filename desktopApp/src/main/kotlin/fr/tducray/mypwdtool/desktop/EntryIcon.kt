package fr.tducray.mypwdtool.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.Key
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import fr.tducray.mypwdtool.favicon.FaviconService
import fr.tducray.mypwdtool.vault.EntryType
import org.jetbrains.skia.Image as SkiaImage

/** Neutral background shown behind a loaded favicon — matches `FaviconService.swift`'s
 * `Color.faviconBackground` (`#E4E4E4`, the system button fill on macOS). */
private val faviconBackground = Color(0xFFE4E4E4)

/**
 * Port of `Services/FaviconService.swift`'s `FaviconView` — renders a fetched favicon when
 * available (neutral grey background, matching the Swift fallback-vs-loaded background switch),
 * or the gradient fallback tile otherwise (colors match exactly: `(0.33,0.34,0.98)→(0.18,0.55,
 * 0.98)` for login, `(0.98,0.55,0.18)→(0.98,0.80,0.10)` for card).
 *
 * [domain]/[faviconService] are optional so call sites that don't have a website yet (a brand
 * new entry) or aren't wired to a service can still render the plain fallback tile.
 */
@Composable
fun EntryIcon(
    entryType: EntryType,
    size: Dp = 32.dp,
    domain: String? = null,
    faviconService: FaviconService? = null,
) {
    var faviconBytes by remember(domain) { mutableStateOf<ByteArray?>(null) }

    LaunchedEffect(domain, faviconService) {
        faviconBytes = null
        if (faviconService != null) {
            if (domain == null) {
                println("[Favicon] no domain to look up (entry has no website, or extractDomain() returned null)")
            } else {
                val result = faviconService.faviconData(domain)
                if (result == null) println("[Favicon] falling back to gradient tile for domain=$domain")
                faviconBytes = result
            }
        }
    }

    val (start, end) = when (entryType) {
        EntryType.LOGIN -> Color(0.33f, 0.34f, 0.98f) to Color(0.18f, 0.55f, 0.98f)
        EntryType.CARD -> Color(0.98f, 0.55f, 0.18f) to Color(0.98f, 0.80f, 0.10f)
    }
    val bytes = faviconBytes

    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.25f))
            .background(
                if (bytes != null) {
                    Brush.linearGradient(listOf(faviconBackground, faviconBackground))
                } else {
                    Brush.linearGradient(listOf(start, end), start = Offset(0f, 0f), end = Offset.Infinite)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (bytes != null) {
            val bitmap = remember(bytes) { runCatching { SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull() }
            if (bitmap != null) {
                Image(bitmap, contentDescription = null, modifier = Modifier.padding(size * 0.1f))
            } else {
                FallbackGlyph(entryType, size)
            }
        } else {
            FallbackGlyph(entryType, size)
        }
    }
}

@Composable
private fun FallbackGlyph(entryType: EntryType, size: Dp) {
    Icon(
        imageVector = if (entryType == EntryType.LOGIN) Icons.Filled.Key else Icons.Filled.CreditCard,
        contentDescription = null,
        tint = Color.White,
        modifier = Modifier.size(size * 0.5f),
    )
}
