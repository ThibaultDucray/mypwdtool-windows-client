package fr.tducray.mypwdtool.desktop

import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.util.jar.JarFile

private const val HOST_NAME = "fr.tducray.mypwdtool.chromehost"
private const val BUNDLED_RESOURCE_PREFIX = "chromehost-dist/"

/**
 * Registers `:chromeHost` as a Chrome native-messaging host on Windows — the self-registration
 * approach chosen over baking it into the MSI installer (see `desktopApp/build.gradle.kts`'s
 * `bundleChromeHost` task doc comment and `project_roadmap.md` memory's 2026-07-29 scoping note).
 *
 * Defaults to [PUBLISHED_EXTENSION_ID] — the Chrome Web Store item's ID is derived from its
 * public key and stays fixed across draft/review/publish, so it can be baked in directly, no
 * copy-paste from chrome://extensions needed anymore for the normal case. The override still
 * exists in SettingsDialog.kt for local/unpacked dev builds, whose ID differs since they aren't
 * signed with that same key.
 *
 * The native-messaging host itself is the Go binary at ../chromehost-go (built by
 * desktopApp/build.gradle.kts's bundleChromeHost task), not the old :chromeHost Kotlin/JVM
 * module — switched 2026-10-27 after that module's system-JRE dependency was confirmed live (in
 * Windows Sandbox, and by a customer report) to fail native-messaging launch on any clean Windows
 * machine with no Java installed, even though the main desktopApp itself bundles its own JRE.
 *
 * NOT tested against a real Chrome install — this repo's development happens on macOS; the
 * loopback-socket protocol and JSON action vocabulary are verified by the shared module's own
 * logic/tests and chromehost-go's own protocol-level test, but the actual "does Windows registry
 * lookup + this binary actually get Chrome to spawn it" round trip needs a real Windows + Chrome
 * test.
 */
object NativeHostInstaller {

    /** Chrome Web Store item ID (fixed once the item is created, unaffected by draft/review/publish state). */
    const val PUBLISHED_EXTENSION_ID = "bjiohdihkilmeeonjmniaajdneimfoaj"

    /** Microsoft Edge Add-ons store item's CRX ID — the identifier Edge actually uses in the
     * `chrome-extension://<id>/` origin (equivalent to Chrome's extension ID; the store's
     * separate "Store ID" is a Microsoft catalog identifier, not this). Submitted for review
     * 2026-09-03; the ID itself is fixed regardless of review outcome. */
    val PUBLISHED_EDGE_EXTENSION_ID: String? = "cdnbdaglgchhepajhknfbbhlnglpfokk"

    /** Firefox's add-on ID, unlike Chrome/Edge's, isn't assigned by the store — it's chosen by
     * the developer and baked directly into `firefox-extension/manifest.json`'s
     * `browser_specific_settings.gecko.id`, so this is fixed from day one (matches Swift's
     * `ChromeExtensionInstaller.publishedFirefoxExtensionID`). */
    val PUBLISHED_FIREFOX_EXTENSION_ID: String? = "mypwdtool@mypwdtool.com"

    /** Registered independently per browser (not one shared multi-origin manifest) — a user
     * running only Chrome shouldn't need Edge's extension ID (or vice versa) just to register
     * the one they actually use. Matches Swift's `ChromeExtensionInstaller.Browser`.
     * [usesGeckoAllowedExtensions] is Firefox-only: its native-messaging host manifest names the
     * caller via an `allowed_extensions` array of gecko add-on IDs, instead of Chrome/Edge's
     * `allowed_origins` array of `chrome-extension://<id>/` origin URLs — same idea (whitelist
     * exactly one caller), different JSON key/value shape. */
    enum class Browser(
        val displayName: String,
        val registryRoot: String,
        val publishedExtensionId: String?,
        val usesGeckoAllowedExtensions: Boolean = false,
    ) {
        CHROME("Chrome", "HKCU\\Software\\Google\\Chrome\\NativeMessagingHosts", NativeHostInstaller.PUBLISHED_EXTENSION_ID),
        EDGE("Edge", "HKCU\\Software\\Microsoft\\Edge\\NativeMessagingHosts", NativeHostInstaller.PUBLISHED_EDGE_EXTENSION_ID),
        FIREFOX(
            "Firefox", "HKCU\\Software\\Mozilla\\NativeMessagingHosts", NativeHostInstaller.PUBLISHED_FIREFOX_EXTENSION_ID,
            usesGeckoAllowedExtensions = true,
        ),
    }

    private val installDir: File
        get() = Paths.get(System.getProperty("user.home"), ".mypwdtool", "chromehost").toFile()

    val isWindows: Boolean get() = System.getProperty("os.name").lowercase().contains("win")

    /** Extracts the bundled chromeHost distribution (see `bundleChromeHost` Gradle task) to
     * `~/.mypwdtool/chromehost/`, overwriting on every call — cheap, and keeps it in sync with
     * whatever version of :chromeHost shipped with the currently-running app. */
    fun extractDistribution(): File {
        installDir.mkdirs()
        val classLoader = NativeHostInstaller::class.java.classLoader
        val codeSourceUrl = NativeHostInstaller::class.java.protectionDomain?.codeSource?.location

        if (codeSourceUrl != null && codeSourceUrl.path.endsWith(".jar")) {
            // Packaged run: read entries straight out of this app's own jar.
            JarFile(File(codeSourceUrl.toURI())).use { jar ->
                val entries = jar.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (!entry.name.startsWith(BUNDLED_RESOURCE_PREFIX) || entry.isDirectory) continue
                    val relative = entry.name.removePrefix(BUNDLED_RESOURCE_PREFIX)
                    val target = File(installDir, relative)
                    target.parentFile.mkdirs()
                    jar.getInputStream(entry).use { input ->
                        Files.copy(input, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                }
            }
        } else {
            // Dev run (./gradlew :desktopApp:run) — resources sit in an exploded classes dir,
            // walk it directly via the classloader's resource URL instead of a jar.
            val resourceUrl = classLoader.getResource(BUNDLED_RESOURCE_PREFIX)
                ?: error("chromehost-dist resources not found — did bundleChromeHost run?")
            val sourceDir = File(URI(resourceUrl.toString().removeSuffix("/")))
            sourceDir.copyRecursively(installDir, overwrite = true)
        }

        // The launcher scripts need to be executable on macOS/Linux dev runs (Windows ignores
        // the executable bit entirely, so this is a no-op there, not a Windows-only concern).
        File(installDir, "bin").listFiles()?.forEach { it.setExecutable(true) }
        return installDir
    }

    // Points at the Go-built static binary (see desktopApp/build.gradle.kts's bundleChromeHost
    // task) — no launcher script, no JVM, no JAVA_HOME/PATH lookup needed to start it.
    private fun hostBinaryPath(distDir: File): File =
        File(distDir, if (isWindows) "bin/chromeHost.exe" else "bin/chromeHost")

    /** Writes a manifest naming exactly `extensionId` as the allowed caller — one file per
     * browser (named distinctly per browser so a Chrome install and an Edge install don't
     * overwrite each other's manifest on disk), matching Swift's per-browser
     * `ChromeExtensionInstaller.install`. Firefox uses `allowed_extensions` (gecko add-on IDs);
     * Chrome/Edge use `allowed_origins` (`chrome-extension://<id>/` origin URLs). */
    private fun writeManifest(distDir: File, browser: Browser, extensionId: String): File {
        val allowedField = if (browser.usesGeckoAllowedExtensions) {
            """"allowed_extensions": ["$extensionId"]"""
        } else {
            """"allowed_origins": ["chrome-extension://$extensionId/"]"""
        }
        val manifest = """
            {
              "name": "$HOST_NAME",
              "description": "My Pwd Tool native messaging host",
              "path": "${hostBinaryPath(distDir).absolutePath.replace("\\", "\\\\")}",
              "type": "stdio",
              $allowedField
            }
        """.trimIndent()
        val manifestFile = File(distDir, "$HOST_NAME.${browser.name.lowercase()}.json")
        manifestFile.writeText(manifest)
        return manifestFile
    }

    /** Writes `<browser.registryRoot>\<host>` → manifest path via `reg.exe` — the only way to
     * reach this exact registry location from pure JVM without JNI (`java.util.prefs.Preferences`
     * writes under a fixed `JavaSoft\Prefs` subtree it doesn't let callers escape, so it can't
     * target this key). No-ops with a log line on non-Windows. */
    private fun registerWindowsHost(browser: Browser, manifestFile: File): Result<Unit> {
        if (!isWindows) {
            println("[ChromeHost] registerWindowsHost(${browser.displayName}): not Windows, skipping (manifest written to ${manifestFile.absolutePath})")
            return Result.success(Unit)
        }
        return runCatching {
            val process = ProcessBuilder(
                "reg", "add", "${browser.registryRoot}\\$HOST_NAME",
                "/ve", "/d", manifestFile.absolutePath, "/f",
            ).redirectErrorStream(true).start()
            val exitCode = process.waitFor()
            if (exitCode != 0) {
                val output = process.inputStream.bufferedReader().readText()
                error("reg.exe exited $exitCode for ${browser.registryRoot}: $output")
            }
        }
    }

    /** Full one-shot flow for one browser: extract distribution, write its manifest, register its
     * registry key. Pass `extensionId` to override [Browser.publishedExtensionId] (e.g. a locally
     * loaded unpacked dev build's ID) — called from SettingsDialog.kt's per-browser Register
     * button. */
    fun install(browser: Browser, extensionId: String? = null): Result<Unit> = runCatching {
        val resolvedId = extensionId?.takeIf { it.isNotBlank() } ?: browser.publishedExtensionId
        requireNotNull(resolvedId) { "${browser.displayName}'s extension isn't published yet — enter its ID manually." }
        val distDir = extractDistribution()
        val manifest = writeManifest(distDir, browser, resolvedId)
        registerWindowsHost(browser, manifest).getOrThrow()
    }
}
