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
 * NOT tested against a real Chrome install — this repo's development happens on macOS; the
 * loopback-socket protocol and JSON action vocabulary are verified by the shared module's own
 * logic/tests, but the actual "does Windows registry lookup + this .bat launcher actually get
 * Chrome to spawn :chromeHost" round trip needs a real Windows + Chrome test.
 */
object NativeHostInstaller {

    /** Chrome Web Store item ID (fixed once the item is created, unaffected by draft/review/publish state). */
    const val PUBLISHED_EXTENSION_ID = "bjiohdihkilmeeonjmniaajdneimfoaj"

    /** Microsoft Edge Add-ons store item ID — Edge has its own store (separate from the Chrome
     * Web Store), so a Chromium-based extension published to both gets two different IDs. Null
     * until that listing exists; `install()` simply skips Edge's `allowed_origins` entry and
     * registry key while this is null, so v1.1 ships with Chrome-only registration and Edge
     * support is a one-line fill-in once the listing is live (see project_roadmap.md's Edge
     * extension entry, added 2026-09-02). */
    val PUBLISHED_EDGE_EXTENSION_ID: String? = null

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

    private fun hostBinaryPath(distDir: File): File =
        File(distDir, if (isWindows) "bin/chromeHost.bat" else "bin/chromeHost")

    /** Both browsers read the exact same native-messaging manifest shape and can share one file
     * on disk — only the registry location each browser scans differs (see
     * [registerWindowsHost]). `allowed_origins` lists every extension ID (Chrome + Edge) allowed
     * to talk to this host; a blank/null ID is dropped rather than emitted as an empty entry. */
    fun writeManifest(distDir: File, extensionIds: List<String>): File {
        val origins = extensionIds.filter { it.isNotBlank() }
            .joinToString(", ") { "\"chrome-extension://$it/\"" }
        val manifest = """
            {
              "name": "$HOST_NAME",
              "description": "My Pwd Tool native messaging host",
              "path": "${hostBinaryPath(distDir).absolutePath.replace("\\", "\\\\")}",
              "type": "stdio",
              "allowed_origins": [$origins]
            }
        """.trimIndent()
        val manifestFile = File(distDir, "$HOST_NAME.json")
        manifestFile.writeText(manifest)
        return manifestFile
    }

    /** Registry roots each Chromium browser scans for native-messaging hosts. Both point at the
     * same manifest file — Edge is just Chromium with its own browser-specific registry subtree,
     * not a different host protocol, so registering it is "one more `reg add` call," not a
     * separate binary/manifest (see the 2026-09-02 Edge-support scoping discussion). */
    private val nativeMessagingHostRoots = listOf(
        "HKCU\\Software\\Google\\Chrome\\NativeMessagingHosts",
        "HKCU\\Software\\Microsoft\\Edge\\NativeMessagingHosts",
    )

    /** Writes `<root>\<host>` → manifest path under every root in [nativeMessagingHostRoots], via
     * `reg.exe` — the only way to reach these exact registry locations from pure JVM without JNI
     * (`java.util.prefs.Preferences` writes under a fixed `JavaSoft\Prefs` subtree it doesn't
     * let callers escape, so it can't target these keys). No-ops with a log line on non-Windows.
     * Registering Edge's key is harmless even before an Edge Add-ons listing exists — an unused
     * registry entry pointing at a host no Edge extension is yet allowed to reach. */
    fun registerWindowsHost(manifestFile: File): Result<Unit> {
        if (!isWindows) {
            println("[ChromeHost] registerWindowsHost: not Windows, skipping (manifest written to ${manifestFile.absolutePath})")
            return Result.success(Unit)
        }
        return runCatching {
            for (root in nativeMessagingHostRoots) {
                val process = ProcessBuilder(
                    "reg", "add", "$root\\$HOST_NAME",
                    "/ve", "/d", manifestFile.absolutePath, "/f",
                ).redirectErrorStream(true).start()
                val exitCode = process.waitFor()
                if (exitCode != 0) {
                    val output = process.inputStream.bufferedReader().readText()
                    error("reg.exe exited $exitCode for $root: $output")
                }
            }
        }
    }

    /** Full one-shot flow: extract distribution, write one manifest allowing both the Chrome and
     * Edge extension IDs, register the registry key under both browsers' roots. Called from
     * SettingsDialog.kt once the user pastes their extension ID(s). */
    fun install(
        extensionId: String = PUBLISHED_EXTENSION_ID,
        edgeExtensionId: String? = PUBLISHED_EDGE_EXTENSION_ID,
    ): Result<Unit> = runCatching {
        val distDir = extractDistribution()
        val manifest = writeManifest(distDir, listOfNotNull(extensionId, edgeExtensionId))
        registerWindowsHost(manifest).getOrThrow()
    }
}
