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
 * Requires the Chrome extension ID, which — same as the existing macOS
 * `Chrome Extension/native-messaging-host/install.sh` — can only be known once the user has
 * loaded the (currently unpacked, pre-Web-Store) extension and copied its ID from
 * chrome://extensions. Wired into SettingsDialog.kt as a one-time paste-and-register step.
 *
 * NOT tested against a real Chrome install — this repo's development happens on macOS; the
 * loopback-socket protocol and JSON action vocabulary are verified by the shared module's own
 * logic/tests, but the actual "does Windows registry lookup + this .bat launcher actually get
 * Chrome to spawn :chromeHost" round trip needs a real Windows + Chrome test.
 */
object NativeHostInstaller {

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

    fun writeManifest(distDir: File, extensionId: String): File {
        val manifest = """
            {
              "name": "$HOST_NAME",
              "description": "My Pwd Tool native messaging host",
              "path": "${hostBinaryPath(distDir).absolutePath.replace("\\", "\\\\")}",
              "type": "stdio",
              "allowed_origins": ["chrome-extension://$extensionId/"]
            }
        """.trimIndent()
        val manifestFile = File(distDir, "$HOST_NAME.json")
        manifestFile.writeText(manifest)
        return manifestFile
    }

    /** Writes `HKCU\Software\Google\Chrome\NativeMessagingHosts\<host>` → manifest path, via
     * `reg.exe` — the only way to reach that exact registry location from pure JVM without JNI
     * (`java.util.prefs.Preferences` writes under a fixed `JavaSoft\Prefs` subtree it doesn't
     * let callers escape, so it can't target this key). No-ops with a log line on non-Windows. */
    fun registerWindowsHost(manifestFile: File): Result<Unit> {
        if (!isWindows) {
            println("[ChromeHost] registerWindowsHost: not Windows, skipping (manifest written to ${manifestFile.absolutePath})")
            return Result.success(Unit)
        }
        return runCatching {
            val process = ProcessBuilder(
                "reg", "add",
                "HKCU\\Software\\Google\\Chrome\\NativeMessagingHosts\\$HOST_NAME",
                "/ve", "/d", manifestFile.absolutePath, "/f",
            ).redirectErrorStream(true).start()
            val exitCode = process.waitFor()
            if (exitCode != 0) {
                val output = process.inputStream.bufferedReader().readText()
                error("reg.exe exited $exitCode: $output")
            }
        }
    }

    /** Full one-shot flow: extract distribution, write manifest for `extensionId`, register the
     * registry key. Called from SettingsDialog.kt once the user pastes their extension ID. */
    fun install(extensionId: String): Result<Unit> = runCatching {
        val distDir = extractDistribution()
        val manifest = writeManifest(distDir, extensionId)
        registerWindowsHost(manifest).getOrThrow()
    }
}
