package fr.tducray.mypwdtool.desktop

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Enforces a single running instance of the app via a fixed loopback-only TCP port used purely
 * as a mutex (no protocol beyond "a connection arrived") — chosen over a lock file because it
 * also lets a second launch signal the *already-running* instance to show its window, rather
 * than the user double-clicking the desktop icon and getting nothing visible to explain why.
 *
 * Reported live (2026-09-03): closing the window hides it to the tray (by design — see `main()`
 * in Main.kt), but a user unaware of that behavior double-clicking the desktop icon again
 * launched a second full instance — second SQLite connection to the same vault file, second sync
 * engine, second Chrome-host registration — with genuinely untested consequences, so this is a
 * hard block rather than a "should be fine" assumption.
 *
 * Also now the handoff point for [UriProtocolInstaller]'s `mypwdtool://` scheme (2026-09-14):
 * clicking a Lemon Squeezy checkout redirect link launches a *new* OS process with the URI as its
 * one argv entry, but the user almost certainly triggered checkout from an already-running
 * instance — so that new process must forward the URI to the existing one via this same socket,
 * not just say "show yourself" and exit, or the license key would go nowhere.
 */
object SingleInstanceGuard {
    // Arbitrary high port, unlikely to collide with anything else on the machine. Loopback-only
    // (not 0.0.0.0) so this can never be reached from another machine on the network.
    private const val PORT = 48219

    /** Set by the listener thread when a later launch connects; polled from a `LaunchedEffect`
     * in `main()` (not touched directly from the listener thread) to bring the window to front,
     * since Compose state is meant to be mutated from the UI/applier thread. */
    val showRequested = AtomicBoolean(false)

    /** Set either by this same process's own launch args (it acquired the port, i.e. it's the
     * primary instance, and was itself launched via a `mypwdtool://...` link) or by the listener
     * thread when a later launch forwards one over the socket. Polled the same way as
     * [showRequested] — holds the raw URI string; parsing out the `key` query param is the
     * caller's job (see [parseLicenseKey]). */
    val pendingActivationUri = AtomicReference<String?>(null)

    private var serverSocket: ServerSocket? = null

    /** Call once at the very top of `main()`, before `application { }` creates any window, with
     * that same `main(args)` array — needed here (not read separately) since a `mypwdtool://...`
     * launch arg must be forwarded to an already-running instance instead of just triggering the
     * plain "show yourself" signal.
     *
     * Returns `true` when this process should keep running: either it acquired the port (it's
     * the one-and-only instance, and now owns a background listener that flips [showRequested]/
     * [pendingActivationUri] whenever a later launch connects), or acquiring failed for a reason
     * that doesn't actually indicate another live instance (see the fail-open branch below).
     *
     * Returns `false` when another instance is confirmed already running: the port was taken,
     * this process successfully notified it (forwarding its own activation URI, if it had one),
     * and the caller must exit immediately without building any UI or opening the vault database.
     */
    fun acquireOrNotifyExisting(args: Array<String>): Boolean {
        // TEMPORARY diagnostic logging (2026-09-15) — a real checkout via Edge showed its own
        // "open mypwdtool?" confirmation (proving Windows resolved the registry entry and
        // launched something) but the primary instance never reacted. Logging the raw args here
        // rules in/out a shape mismatch (extra args, different casing, etc.) that a manual
        // `start mypwdtool://...` test wouldn't have caught.
        println("[UriProtocol] acquireOrNotifyExisting args=${args.toList()}")
        val incomingUri = args.firstOrNull { it.startsWith("${UriProtocolInstaller.URI_SCHEME}://") }
        println("[UriProtocol] incomingUri=${incomingUri != null}")
        try {
            val socket = ServerSocket(PORT, 0, InetAddress.getLoopbackAddress())
            serverSocket = socket
            println("[UriProtocol] acquired port $PORT — this is the primary instance")
            // This process itself won the port (it's the primary instance) — if it was launched
            // directly via a mypwdtool:// link (no other instance was running to intercept it),
            // there's no second process to forward it here from, so handle its own args too.
            incomingUri?.let { pendingActivationUri.set(it) }
            Thread({
                while (true) {
                    try {
                        socket.accept().use { client ->
                            println("[UriProtocol] listener: connection accepted")
                            showRequested.set(true)
                            val forwardedUri = client.getInputStream().bufferedReader().readLine()
                            println("[UriProtocol] listener: forwardedUri received=${!forwardedUri.isNullOrBlank()}")
                            if (!forwardedUri.isNullOrBlank()) pendingActivationUri.set(forwardedUri)
                        }
                    } catch (e: IOException) {
                        break   // socket closed — this instance is quitting
                    }
                }
            }, "SingleInstanceGuard-listener").apply { isDaemon = true }.start()
            return true
        } catch (e: IOException) {
            // Port already bound — almost certainly another instance's guard already holds it.
            // Fall through to notify it below rather than returning here, so a genuinely stale
            // bind (see the fail-open comment below) doesn't lock the user out permanently.
            println("[UriProtocol] port $PORT already bound (${e.message}) — this is a secondary launch, notifying primary")
        }
        return try {
            Socket(InetAddress.getLoopbackAddress(), PORT).use { socket ->
                if (incomingUri != null) {
                    socket.getOutputStream().bufferedWriter().apply { write(incomingUri); newLine(); flush() }
                    println("[UriProtocol] forwarded URI to primary instance and flushed")
                } else {
                    println("[UriProtocol] no incomingUri to forward — plain second-launch notify only")
                }
            }
            false   // existing instance notified (and handed the URI, if any) — this process must exit
        } catch (e: IOException) {
            // Port was bound but nothing answered a connection attempt — some other process is
            // squatting on it, or a very unlucky timing race. Can't confirm a live MyPwdTool
            // instance either way; fail open rather than leave the user with no way to launch
            // the app at all. Worst case this matches the pre-fix behavior (two instances).
            println("[UriProtocol] connect-to-notify failed (${e.message}) — failing open as a fresh primary instance")
            true
        }
    }

    /** Extracts the `key` query parameter from a `mypwdtool://license?key=...` URI — the only
     * shape [UriProtocolInstaller]/the Lemon Squeezy checkout redirect ever produces. Returns
     * null for anything else (malformed URI, missing/empty key), so callers can fall back to the
     * manual paste field rather than assume the OS handoff always arrives clean. */
    fun parseLicenseKey(uri: String): String? =
        runCatching { java.net.URI(uri) }.getOrNull()
            ?.query
            ?.split("&")
            ?.mapNotNull { param ->
                val (name, value) = param.split("=", limit = 2).let { it.getOrElse(0) { "" } to it.getOrElse(1) { "" } }
                if (name == "key" && value.isNotBlank()) java.net.URLDecoder.decode(value, Charsets.UTF_8) else null
            }
            ?.firstOrNull()
}
