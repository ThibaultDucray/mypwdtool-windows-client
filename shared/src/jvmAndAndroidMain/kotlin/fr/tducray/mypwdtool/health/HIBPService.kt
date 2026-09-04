package fr.tducray.mypwdtool.health

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant

sealed class HIBPError(message: String) : Exception(message) {
    data class NetworkError(val cause2: Throwable) : HIBPError("Network error: ${cause2.message}")
    data class UnexpectedResponse(val code: Int) : HIBPError("HIBP returned HTTP $code")
    object NoPassword : HIBPError("No password to check")
}

/**
 * Port of `Services/HIBPService.swift` — checks whether a plaintext password appears in
 * HaveIBeenPwned using the k-anonymity range API: only the first 5 hex chars of the SHA-1 hash
 * are ever sent over the network, so the password itself never leaves the device.
 */
object HIBPService {
    private val staleWindow: Duration = Duration.ofDays(7)

    /** Returns the breach count for [password] (0 = clean, >0 = found in breaches). */
    suspend fun checkPassword(password: String): Int = withContext(Dispatchers.IO) {
        if (password.isEmpty()) throw HIBPError.NoPassword

        val sha1 = sha1Hex(password).uppercase()
        val prefix = sha1.take(5)
        val suffix = sha1.drop(5)

        val url = "https://api.pwnedpasswords.com/range/$prefix"
        val connection = try {
            (URI.create(url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("User-Agent", "mypwdtool-android")
                setRequestProperty("Add-Padding", "true") // mitigates traffic analysis
                connectTimeout = 15_000
                readTimeout = 15_000
                useCaches = false
            }
        } catch (e: Exception) {
            throw HIBPError.NetworkError(e)
        }

        val statusCode = try {
            connection.responseCode
        } catch (e: Exception) {
            throw HIBPError.NetworkError(e)
        }
        if (statusCode != 200) throw HIBPError.UnexpectedResponse(statusCode)

        val body = connection.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
        parseResponse(body, suffix)
    }

    /** Returns true if the cached result is still fresh (< 7 days old). */
    fun isFresh(checkedAt: Instant?): Boolean {
        if (checkedAt == null) return false
        return Duration.between(checkedAt, Instant.now()) < staleWindow
    }

    private fun sha1Hex(s: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(s.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02X".format(it) }
    }

    /** Parses HIBP range response lines ("SUFFIX:COUNT\r\n") and returns the count for our
     * suffix, or 0 if not found. */
    private fun parseResponse(text: String, suffix: String): Int {
        for (line in text.split("\n")) {
            val parts = line.trim().split(":")
            if (parts.size != 2) continue
            if (parts[0].uppercase() == suffix) return parts[1].toIntOrNull() ?: 0
        }
        return 0
    }
}
