package fr.tducray.mypwdtool.desktop

/**
 * Registers this app as the OS handler for the `mypwdtool://` custom URI scheme on Windows — lets
 * the Lemon Squeezy checkout's `redirect_url` (set to `mypwdtool://license?key=[license_key]`,
 * see project_roadmap.md's 2026-09-14 "buy a group" plan) hand the license key straight back to
 * the app after purchase, instead of the customer having to copy-paste it manually.
 *
 * Same self-registration approach as [NativeHostInstaller] (reaching `HKCU\Software\Classes`
 * needs `reg.exe`, since `java.util.prefs.Preferences` can't get there from plain JVM without
 * JNI) — but via `reg import` of a generated `.reg` file, not `reg add` per value. Confirmed live
 * 2026-09-14: `reg add`'s value for `shell\open\command` must itself contain literal embedded
 * double-quotes (`"C:\...\MyPwdTool.exe" "%1"`, both the exe path and `%1` need quoting since the
 * path contains spaces) — passing that as one `ProcessBuilder` argv element hits a well-known
 * Windows Java quirk where `ProcessBuilder`'s own command-line quoting mangles an argument that
 * already contains embedded quotes, and `reg.exe` is notoriously strict about the result
 * (`reg.exe exited 1: ERROR: Invalid syntax`, reproduced exactly). The base key and `URL
 * Protocol` marker (no embedded quotes in their values) wrote fine via plain `reg add` first,
 * confirming the quoting mismatch is specifically about values containing `"`. A `.reg` file's
 * own text-based escaping (`\"` for a literal quote, `\\` for a literal backslash) is simple and
 * well-defined regardless of how many quotes a value needs, so importing one sidesteps the whole
 * class of bug rather than working around this one instance of it.
 *
 * Unlike the Chrome/Edge native-messaging host, this is claimed automatically on every launch
 * rather than behind a Settings "Register" button: there's no per-browser approval step here, and
 * no reason a user would ever want the app to *not* own its own protocol.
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
            regImport(buildRegFile(exePath))
            println("[UriProtocol] registered $URI_SCHEME:// -> $exePath")
        }.onFailure { println("[UriProtocol] register() failed: ${it.message}") }
    }

    /** `.reg` file escaping is plain text, not shell/argv quoting: a literal backslash is written
     * as `\\` and a literal double-quote as `\"`. Building this by hand (rather than, say,
     * `java.util.Properties`-style escaping) since `.reg` format's rules are simple and fixed —
     * no library needed for two substitutions. */
    private fun buildRegFile(exePath: String): String {
        val escapedPath = exePath.replace("\\", "\\\\")
        val commandValue = "\\\"$escapedPath\\\" \\\"%1\\\""
        return """
            Windows Registry Editor Version 5.00

            [HKEY_CURRENT_USER\Software\Classes\$URI_SCHEME]
            @="URL:MyPwdTool Protocol"
            "URL Protocol"=""

            [HKEY_CURRENT_USER\Software\Classes\$URI_SCHEME\shell\open\command]
            @="$commandValue"
        """.trimIndent()
    }

    /** `.reg` files are conventionally UTF-16LE with a byte-order mark — matching that exactly
     * rather than writing plain UTF-8, since `regedit`'s own import has historically been strict
     * about it (this app's `reg import` via the CLI tool is more lenient in practice, but there's
     * no reason to rely on that leniency when the correct format costs nothing extra here). */
    private fun regImport(content: String) {
        val regFile = java.io.File.createTempFile("mypwdtool-uri-protocol", ".reg")
        try {
            java.io.FileOutputStream(regFile).use { out ->
                out.write(byteArrayOf(0xFF.toByte(), 0xFE.toByte())) // UTF-16LE BOM
                out.write(content.toByteArray(Charsets.UTF_16LE))
            }
            val process = ProcessBuilder("reg", "import", regFile.absolutePath)
                .redirectErrorStream(true).start()
            val exitCode = process.waitFor()
            if (exitCode != 0) {
                val output = process.inputStream.bufferedReader().readText()
                error("reg import exited $exitCode: $output")
            }
        } finally {
            regFile.delete()
        }
    }
}
