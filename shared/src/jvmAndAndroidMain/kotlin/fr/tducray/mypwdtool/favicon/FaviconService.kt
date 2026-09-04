package fr.tducray.mypwdtool.favicon

import fr.tducray.mypwdtool.vault.VaultStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/** Port of `Services/DuplicateDetector.swift`'s `extractDomain` — strips scheme/userinfo/path/
 * port/`www.`, keeps the last two dot-separated components (drops subdomains). */
fun extractDomain(url: String): String? {
    var s = url.lowercase().trim()
    if (s.isEmpty()) return null
    s.indexOf("://").let { if (it >= 0) s = s.substring(it + 3) }
    s.indexOf('@').let { if (it >= 0) s = s.substring(it + 1) }
    for (ch in charArrayOf('/', '?', '#')) {
        val idx = s.indexOf(ch)
        if (idx >= 0) s = s.substring(0, idx)
    }
    val colon = s.lastIndexOf(':')
    if (colon >= 0 && s.substring(colon + 1).all(Char::isDigit) && s.substring(colon + 1).isNotEmpty()) {
        s = s.substring(0, colon)
    }
    if (s.startsWith("www.")) s = s.substring(4)
    if (!s.contains('.') || s.isEmpty() || s.startsWith(".") || s.endsWith(".")) return null
    val parts = s.split(".")
    if (parts.size < 2) return null
    return parts.takeLast(2).joinToString(".")
}

/** Port of `Services/FaviconService.swift` — fetches favicons from DuckDuckGo's privacy-friendly
 * icon service, caching in memory and in [VaultDatabase]'s `favicons` table. Concurrent requests
 * for the same domain are deduplicated via [inflight]. */
class FaviconService(private val db: VaultStorage) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val memoryCache = ConcurrentHashMap<String, ByteArray>()
    private val inflight = ConcurrentHashMap<String, Deferred<ByteArray?>>()

    suspend fun faviconData(domain: String): ByteArray? {
        memoryCache[domain]?.let { return it }
        db.getFavicon(domain)?.let { memoryCache[domain] = it; return it }

        val deferred = inflight.computeIfAbsent(domain) { scope.async { fetch(domain) } }
        return try {
            deferred.await()
        } finally {
            inflight.remove(domain, deferred)
        }
    }

    private suspend fun fetch(domain: String): ByteArray? = withContext(Dispatchers.IO) {
        val url = "https://icons.duckduckgo.com/ip3/$domain.ico"
        try {
            // DuckDuckGo's icon endpoint 403s a bare-JDK default (Java/x.y) User-Agent —
            // presumably basic bot filtering, since Swift's URLSession sends its own
            // client-identifying UA and isn't blocked. A generic browser-like UA sidesteps it
            // without needing to spoof anything more specific.
            val connection = (URI.create(url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Accept", "image/*")
                setRequestProperty("User-Agent", "Mozilla/5.0 (compatible; MyPwdTool/1.0)")
                connectTimeout = 10_000
                readTimeout = 10_000
            }
            val statusCode = connection.responseCode
            val body = if (statusCode == 200) connection.inputStream.use { it.readBytes() } else null
            if (statusCode == 200 && body != null && body.size > 64) {
                memoryCache[domain] = body
                db.setFavicon(domain, body)
                body
            } else {
                println("[Favicon] no icon for $domain (status=$statusCode, bytes=${body?.size ?: 0}) — $url")
                null
            }
        } catch (e: Exception) {
            println("[Favicon] fetch failed for $domain: $e — $url")
            null
        }
    }
}
