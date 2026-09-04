package fr.tducray.mypwdtool.android

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import fr.tducray.mypwdtool.favicon.FaviconService
import fr.tducray.mypwdtool.vault.EntryType

/** Neutral background shown behind a loaded favicon — matches desktopApp's EntryIcon.kt exactly. */
private val faviconBackground = Color(0xFFE4E4E4)

/**
 * Port of desktopApp's EntryIcon.kt (itself a port of `Services/FaviconService.swift`'s
 * FaviconView) — same gradient fallback tiles, same colors, decoding via
 * android.graphics.BitmapFactory instead of Skia since this runs on Android, not the JVM desktop
 * target.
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
        if (faviconService != null && domain != null) {
            faviconBytes = faviconService.faviconData(domain)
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
            val bitmap = remember(bytes) { runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull() }
            if (bitmap != null) {
                // Fetched favicons are tiny raster images (often 16-32px) — without fillMaxSize +
                // an explicit ContentScale, Image lays out at the bitmap's raw pixel size instead
                // of scaling up to the tile, rendering as a barely-visible speck in the corner.
                Image(
                    bitmap, contentDescription = null,
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                    modifier = Modifier.padding(size * 0.1f).fillMaxSize(),
                )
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
