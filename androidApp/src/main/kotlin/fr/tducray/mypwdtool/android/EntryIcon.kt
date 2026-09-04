package fr.tducray.mypwdtool.android

import android.graphics.Bitmap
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
            val bitmap = remember(bytes) { runCatching { decodeFavicon(bytes)?.asImageBitmap() }.getOrNull() }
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

/**
 * FaviconService fetches from DuckDuckGo's icon proxy, which serves multi-frame Windows `.ico`
 * containers (confirmed live 2026-09-04: amazon.com.ico held three 32bpp raw-DIB frames at
 * 48/32/16px). `BitmapFactory.decodeByteArray` has no ICO container support at all — unlike
 * desktopApp's Skia decoder, which parses ICO natively — so feeding it raw bytes either fails or
 * decodes garbage from wherever it happens to land, producing a wrong-looking icon instead of a
 * clean fallback. Parses the ICONDIR ourselves, picks the largest frame, and decodes its pixels
 * directly for the common case (32bpp raw DIB); falls through to BitmapFactory for anything
 * that's actually PNG/JPEG (a plain non-ICO response, or a Vista-style PNG-embedded ICO frame).
 */
private fun decodeFavicon(bytes: ByteArray): Bitmap? {
    if (bytes.size >= 6 && bytes[0] == 0.toByte() && bytes[1] == 0.toByte() && bytes[2] == 1.toByte() && bytes[3] == 0.toByte()) {
        decodeIco(bytes)?.let { return it }
    }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}

private fun u16(b: ByteArray, off: Int): Int = (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)
private fun u32(b: ByteArray, off: Int): Int =
    (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8) or ((b[off + 2].toInt() and 0xFF) shl 16) or ((b[off + 3].toInt() and 0xFF) shl 24)

private fun decodeIco(data: ByteArray): Bitmap? {
    val count = u16(data, 4)
    if (count <= 0) return null
    data class DirEntry(val width: Int, val size: Int, val offset: Int)
    val entries = (0 until count).mapNotNull { i ->
        val base = 6 + i * 16
        if (base + 16 > data.size) return@mapNotNull null
        val w = (data[base].toInt() and 0xFF).let { if (it == 0) 256 else it }
        DirEntry(w, u32(data, base + 8), u32(data, base + 12))
    }.sortedByDescending { it.width }

    for (entry in entries) {
        val end = entry.offset + entry.size
        if (entry.offset < 0 || end > data.size) continue
        val chunk = data.copyOfRange(entry.offset, end)
        // A Vista+ large icon frame may itself be a PNG (signature 89 50 4E 47) rather than a
        // raw DIB — BitmapFactory handles that directly.
        if (chunk.size > 8 && chunk[0] == 0x89.toByte() && chunk[1] == 0x50.toByte()) {
            BitmapFactory.decodeByteArray(chunk, 0, chunk.size)?.let { return it }
            continue
        }
        decodeDib(chunk)?.let { return it }
    }
    return null
}

/** Decodes a raw ICO-embedded BITMAPINFOHEADER + pixel array (only the common 32bpp BGRA case —
 * favicon services essentially always serve that; older palette-based icons fall through to the
 * next-smaller frame, and if none decode, the caller falls back to the gradient tile). */
private fun decodeDib(dib: ByteArray): Bitmap? {
    if (dib.size < 40) return null
    val headerSize = u32(dib, 0)
    val width = u32(dib, 4)
    val height = u32(dib, 8) / 2 // ICO DIB height includes the trailing AND mask — halve it
    val bitCount = u16(dib, 14)
    if (bitCount != 32 || width <= 0 || height <= 0 || width > 512 || height > 512) return null

    val pixelsOffset = headerSize
    val rowSize = width * 4
    val pixels = IntArray(width * height)
    for (y in 0 until height) {
        val srcRow = pixelsOffset + (height - 1 - y) * rowSize // DIB rows are stored bottom-up
        for (x in 0 until width) {
            val o = srcRow + x * 4
            if (o + 3 >= dib.size) return null
            val blue = dib[o].toInt() and 0xFF
            val green = dib[o + 1].toInt() and 0xFF
            val red = dib[o + 2].toInt() and 0xFF
            val alpha = dib[o + 3].toInt() and 0xFF
            pixels[y * width + x] = (alpha shl 24) or (red shl 16) or (green shl 8) or blue
        }
    }
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
}
