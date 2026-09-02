package fr.tducray.mypwdtool.desktop

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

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
 */
object SingleInstanceGuard {
    // Arbitrary high port, unlikely to collide with anything else on the machine. Loopback-only
    // (not 0.0.0.0) so this can never be reached from another machine on the network.
    private const val PORT = 48219

    /** Set by the listener thread when a later launch connects; polled from a `LaunchedEffect`
     * in `main()` (not touched directly from the listener thread) to bring the window to front,
     * since Compose state is meant to be mutated from the UI/applier thread. */
    val showRequested = AtomicBoolean(false)

    private var serverSocket: ServerSocket? = null

    /** Call once at the very top of `main()`, before `application { }` creates any window.
     *
     * Returns `true` when this process should keep running: either it acquired the port (it's
     * the one-and-only instance, and now owns a background listener that flips [showRequested]
     * whenever a later launch connects), or acquiring failed for a reason that doesn't actually
     * indicate another live instance (see the fail-open branch below).
     *
     * Returns `false` when another instance is confirmed already running: the port was taken,
     * this process successfully notified it, and the caller must exit immediately without
     * building any UI or opening the vault database.
     */
    fun acquireOrNotifyExisting(): Boolean {
        try {
            val socket = ServerSocket(PORT, 0, InetAddress.getLoopbackAddress())
            serverSocket = socket
            Thread({
                while (true) {
                    try {
                        socket.accept().close()
                        showRequested.set(true)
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
        }
        return try {
            Socket(InetAddress.getLoopbackAddress(), PORT).use { }
            false   // existing instance notified — this process must exit
        } catch (e: IOException) {
            // Port was bound but nothing answered a connection attempt — some other process is
            // squatting on it, or a very unlucky timing race. Can't confirm a live MyPwdTool
            // instance either way; fail open rather than leave the user with no way to launch
            // the app at all. Worst case this matches the pre-fix behavior (two instances).
            true
        }
    }
}
