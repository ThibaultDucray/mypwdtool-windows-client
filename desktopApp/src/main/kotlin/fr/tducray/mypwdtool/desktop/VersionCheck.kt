package fr.tducray.mypwdtool.desktop

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI

/** Single source of truth for the running app's own version — also shown in Settings' About
 * section (`AboutRow("Version", ...)`). Plain string compared field-by-field against
 * [VersionInfo.latest] by [compareVersions]; keep this in sync with `appVersion` in
 * `build.gradle.kts` (already "1.8.4") — decided 2026-08-10 that all platforms should normally
 * carry the same version number rather than Windows trailing behind at "0.9.1" while macOS/iOS
 * show "1.0". That held through 1.8; 1.8.1/1.8.2 diverged across platforms on patch releases that
 * only touched platform-specific code (see each bump's own note below) — by 1.8.4 all four
 * platforms happen to be aligned again (Swift also bumped to 1.8.4, skipping 1.8.3, for the new
 * App Store listing languages — see project_release_1_8_status.md memory), though that's
 * incidental, not a restored guarantee. Bumped to 1.2 on 2026-09-07 (multi-vault + biometric
 * unlock on Android, multi-vault on desktop); bumped to 1.3 on 2026-09-16 (live Lemon Squeezy
 * payments on Windows, MSIX Store packaging); bumped to 1.6 (build 14) on 2026-09-25 to align
 * with the Swift app's own version bump; bumped to 1.7 on 2026-10-01 for the 55s long-poll switch
 * (see SyncManager.kt's poll-loop doc comment); bumped to 1.8 on 2026-10-27 for the relay-inbox
 * self-heal (NotFound/TokenExpired/Unauthorized now re-register instead of requiring a manual
 * re-pair — see SyncManager.kt's selfHealInbox doc comment); bumped to 1.8.1 the same day for the
 * self-heal duplicate-peer fix (previousInboxId — see SyncManager.kt's applyDeviceHello doc
 * comment); bumped to 1.8.2 the same day for the Go chromeHost rewrite (fixes native-messaging
 * host launch failing on machines with no system-installed Java); bumped to 1.8.4 on 2026-10-30
 * for the new App Store/Play Store metadata languages (es-MX, it, nl-NL, pt-PT) — no code change,
 * version-only bump requested alongside that listing work; bumped to 1.8.5 on 2026-10-31 for the
 * sync dialog's device-name rename fix (visible confirm button + Enter-key commit, see
 * SyncStatusDialog's FieldBox call); bumped to 1.8.6 on 2026-11-24 for the password generator's
 * dialog-parenting fix, wrapping segmented-label fix, and oversized-control fix (see
 * NewEntryDialog.kt/PasswordGeneratorDialog.kt); bumped to 1.8.7 on 2026-12-02 for the relay
 * master key rotation (obfuscated key moved out of the committed RelayMasterKey.kt into a
 * git-ignored RelayMasterKeyData.kt — see that file's own doc comment); bumped to 1.8.9 on
 * 2026-12-26 (skipping 1.8.8 to realign with the Swift app's own version) for the empty-vault
 * messaging/filter-greying/reveal-toggle fixes and the new Help/AutoFill/extensions-page settings
 * entries (see SettingsDialog.kt, Main.kt, SortAndFilter.kt). */
internal const val APP_VERSION = "1.8.9"

/** Plain static JSON file, committed at `siteMypwdtool/static/version.json` in the new dedicated
 * mypwdtool.com Hugo site's own repo (no PHP, no manual server upload) — publishing a new site
 * build republishes this automatically along with everything else, same as any other static
 * asset. Previously a manually-uploaded file at a `-placeholder` URL while that Hugo integration
 * didn't exist yet; swapping the URL needed no other code change, since
 * `URI(...).toURL().openStream()` works identically for `file://` and `https://`. */
internal const val VERSION_CHECK_URL = "https://mypwdtool.com/version.json"

private val versionCheckJson = Json { ignoreUnknownKeys = true }

@Serializable
data class VersionInfo(
    val latest: String,
    val url: String,
    @SerialName("notes_url") val notesUrl: String? = null,
    // Separate download for the Intel-Mac DMG (scripts/package-macos-intel-dmg.sh) — the plain
    // Homebrew-built x86_64 JVM inside it can't run the Windows .msi that [url] otherwise points
    // to, and there's no single URL that's correct for both. Falls back to [url] via
    // [downloadUrlFor] when absent, so an old cached version.json with no such key yet still
    // works (just points Intel-Mac users at the .msi, same as before this field existed).
    @SerialName("mac_intel_url") val macIntelUrl: String? = null,
)

/** Picks [VersionInfo.macIntelUrl] only when actually running as an x86_64 JVM on macOS —
 * checked via the JVM's own os.name/os.arch system properties (set correctly regardless of
 * Rosetta, since Rosetta translates code but doesn't lie to a running JVM about its own
 * architecture) rather than a build-time flavor/flag, since this app has no separate Intel-Mac
 * build target — createDistributable + package-macos-intel-dmg.sh just packages the exact same
 * compiled classes with a different bundled JVM. */
internal fun downloadUrlFor(info: VersionInfo): String {
    val isIntelMac = System.getProperty("os.name", "").contains("Mac", ignoreCase = true) &&
        System.getProperty("os.arch", "").let { it == "x86_64" || it == "amd64" }
    return if (isIntelMac) info.macIntelUrl ?: info.url else info.url
}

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
 * rather than `java.net.http.HttpClient` (already used elsewhere, e.g. RelayAPIClient), which
 * has no `file://` scheme support at all; kept even now that [VERSION_CHECK_URL] is a real
 * `https://` URL, since local-filesystem testing (e.g. against a not-yet-deployed version.json)
 * is still occasionally useful and costs nothing extra to support. */
suspend fun checkForUpdate(): UpdateCheckResult = withContext(Dispatchers.IO) {
    try {
        val json = URI(VERSION_CHECK_URL).toURL().openStream().use { it.readBytes() }
            .toString(Charsets.UTF_8)
        val info = versionCheckJson.decodeFromString(VersionInfo.serializer(), json)
        if (isNewerVersion(info.latest, APP_VERSION)) UpdateCheckResult.UpdateAvailable(info)
        else UpdateCheckResult.UpToDate
    } catch (e: Exception) {
        UpdateCheckResult.Error(e.message ?: e.javaClass.simpleName)
    }
}
