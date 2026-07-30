package fr.tducray.mypwdtool.desktop

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI

/** Single source of truth for the running app's own version — also shown in Settings' About
 * section (`AboutRow("Version", ...)`). Plain string compared field-by-field against
 * [VersionInfo.latest] by [compareVersions]; keep this in sync with `packageVersion` in
 * `build.gradle.kts` only loosely — that one is installer-metadata (MSI/.dmg require numeric
 * MAJOR>0, no suffix), this one is the human-facing "beta 0.9.1" shown to the user and compared
 * against the update-check endpoint. */
internal const val APP_VERSION = "0.9.1"

/** TODO before any real release: point this at the real hosted endpoint (a plain static JSON
 * file on tducray.fr, no PHP — see the update-check design discussion, 2026-07-30) instead of
 * this local-filesystem placeholder. Using a `file://` URL for now purely so the whole
 * check→compare→prompt flow is exercisable without that hosting existing yet — the fetch code
 * itself (`URI(...).toURL().openStream()`) works identically for `file://` and `https://`, so
 * swapping this one constant is the entire migration once real hosting exists. */
internal const val VERSION_CHECK_URL_PLACEHOLDER =
    "file://\${HOME}/.mypwdtool/version-check-placeholder.json"

private fun resolvedVersionCheckUrl(): String =
    VERSION_CHECK_URL_PLACEHOLDER.replace("\${HOME}", System.getProperty("user.home"))

@Serializable
data class VersionInfo(
    val latest: String,
    val url: String,
    @SerialName("notes_url") val notesUrl: String? = null,
)

sealed class UpdateCheckResult {
    data object UpToDate : UpdateCheckResult()
    data class UpdateAvailable(val info: VersionInfo) : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

/** Naive dotted-integer version compare (e.g. "0.9.1" vs "0.9.2") — good enough for this app's
 * own straightforward MAJOR.MINOR.PATCH scheme; not a general semver parser (no pre-release/
 * build-metadata handling). Missing trailing components are treated as 0, so "1.2" > "1.2.0" ==
 * false as expected. */
internal fun isNewerVersion(latest: String, current: String): Boolean {
    val l = latest.trim().split(".").map { it.toIntOrNull() ?: 0 }
    val c = current.trim().split(".").map { it.toIntOrNull() ?: 0 }
    for (i in 0 until maxOf(l.size, c.size)) {
        val lv = l.getOrElse(i) { 0 }
        val cv = c.getOrElse(i) { 0 }
        if (lv != cv) return lv > cv
    }
    return false
}

/** Fetches the update-check JSON and compares it against [APP_VERSION]. Runs the blocking
 * URLConnection read on Dispatchers.IO — deliberately plain `java.net.URI`/`URLConnection`
 * rather than `java.net.http.HttpClient` (already used elsewhere, e.g. RelayAPIClient) because
 * HttpClient has no `file://` scheme support at all, and this needs to work against both the
 * local-filesystem placeholder today and a real `https://` URL later without two code paths. */
suspend fun checkForUpdate(): UpdateCheckResult = withContext(Dispatchers.IO) {
    try {
        val json = URI(resolvedVersionCheckUrl()).toURL().openStream().use { it.readBytes() }
            .toString(Charsets.UTF_8)
        val info = Json { ignoreUnknownKeys = true }.decodeFromString(VersionInfo.serializer(), json)
        if (isNewerVersion(info.latest, APP_VERSION)) UpdateCheckResult.UpdateAvailable(info)
        else UpdateCheckResult.UpToDate
    } catch (e: Exception) {
        UpdateCheckResult.Error(e.message ?: e.javaClass.simpleName)
    }
}
