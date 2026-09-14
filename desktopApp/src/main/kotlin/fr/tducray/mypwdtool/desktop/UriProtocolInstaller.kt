package fr.tducray.mypwdtool.desktop

/**
 * Registers this app as the OS handler for the `mypwdtool://` custom URI scheme on Windows — lets
 * the Lemon Squeezy checkout's `redirect_url` (set to `mypwdtool://license?key=[license_key]`,
 * see project_roadmap.md's 2026-09-14 "buy a group" plan) hand the license key straight back to
 * the app after purchase, instead of the customer having to copy-paste it manually.
 *
 * Same self-registration approach as [NativeHostInstaller] — writes the registry key directly via
 * `reg.exe`, since `java.util.prefs.Preferences` can't reach `HKCU\Software\Classes` from plain
 * JVM without JNI. Unlike the Chrome/Edge native-messaging host, though, this is claimed
 * automatically on every launch rather than behind a Settings "Register" button: there's no
 * per-browser approval step here, and no reason a user would ever want the app to *not* own its
 * own protocol.
 */
object UriProtocolInstaller {

    /** Matches the scheme [SingleInstanceGuard] looks for in launch args. */
    const val URI_SCHEME = "mypwdtool"

    val isWindows: Boolean get() = System.getProperty("os.name").lowercase().contains("win")

    /** The currently running native launcher's own path (e.g. `...\MyPwdTool\MyPwdTool.exe`) —
     * resolved via [ProcessHandle] rather than derived from the app's own jar location, since
     * jpackage bundles the jar under `Contents\app\`, not next to the actual native `.exe`
     * Windows needs to relaunch when a `mypwdtool://` link is clicked. */
    private fun launcherExePath(): String? = ProcessHandle.current().info().command().orElse(null)

    /** Idempotent — safe to call on every launch. No-ops (with a log line) on non-Windows or if
     * this process can't report its own executable path. */
    fun register() {
        if (!isWindows) {
            println("[UriProtocol] register(): not Windows, skipping")
            return
        }
        val exePath = launcherExePath()
        if (exePath == null) {
            println("[UriProtocol] register(): couldn't resolve this process's own executable path, skipping")
            return
        }
        runCatching {
            val command = "\"$exePath\" \"%1\""
            regAdd("HKCU\\Software\\Classes\\$URI_SCHEME", "/ve", "/d", "URL:MyPwdTool Protocol")
            regAdd("HKCU\\Software\\Classes\\$URI_SCHEME", "/v", "URL Protocol", "/d", "")
            regAdd("HKCU\\Software\\Classes\\$URI_SCHEME\\shell\\open\\command", "/ve", "/d", command)
            println("[UriProtocol] registered $URI_SCHEME:// -> $exePath")
        }.onFailure { println("[UriProtocol] register() failed: ${it.message}") }
    }

    private fun regAdd(key: String, vararg valueArgs: String) {
        val process = ProcessBuilder(listOf("reg", "add", key) + valueArgs + "/f")
            .redirectErrorStream(true).start()
        val exitCode = process.waitFor()
        if (exitCode != 0) {
            val output = process.inputStream.bufferedReader().readText()
            error("reg.exe exited $exitCode for $key: $output")
        }
    }
}
