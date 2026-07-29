package fr.tducray.mypwdtool.nativehost

import fr.tducray.mypwdtool.vault.VaultDatabase
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

private const val SETTING_PAIRED = "chromehost_paired"

/**
 * Loopback-only counterpart to `ChromeHostSocketListener.swift`, for the same reason described
 * in `NativeHostProtocol`'s doc comment: Java has no first-class named-pipe API, and adding one
 * would mean JNI, at odds with this client's "stay plain JVM" principle (see
 * `project_windows_client_progress.md`). A loopback TCP socket needs no native interop at all,
 * at the cost of no OS-level peer restriction — security here rests on the shared auth token
 * plus first-connection pairing approval, not on the transport itself.
 *
 * Runs app-wide, independent of lock state — same as Swift's `ChromeHostSocketListener.shared`,
 * started unconditionally in app init. Individual actions check `sessionProvider()` themselves
 * (see `NativeMessageRouter`) and report `{"locked": true}`-shaped responses rather than the
 * server refusing the connection outright.
 */
class NativeHostSocketServer(
    private val db: VaultDatabase,
    private val router: NativeMessageRouter,
    /** Called (on a background thread) the first time ever a correctly-authed request arrives
     * before the user has approved pairing — the UI should show an approve/deny prompt and call
     * `approvePairing()` if the user accepts. The triggering request itself is answered with
     * `{"error": "pairing_required"}`; the extension's next attempt (e.g. the user clicking fill
     * again) succeeds once approved. */
    private val onPairingRequired: () -> Unit,
) {
    private var serverSocket: ServerSocket? = null
    @Volatile private var running = false

    val isPaired: Boolean get() = db.getSetting(SETTING_PAIRED) == "true"

    fun approvePairing() {
        db.setSetting(SETTING_PAIRED, "true")
    }

    fun start() {
        if (running) return
        running = true
        Thread({ runServer() }, "chromehost-socket-server").apply { isDaemon = true }.start()
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
    }

    private fun runServer() {
        val socket = try {
            // Loopback only — never bind 0.0.0.0, this must not be reachable from the network.
            ServerSocket(NativeHostProtocol.PORT, 8, InetAddress.getLoopbackAddress())
        } catch (e: Exception) {
            println("[ChromeHost] failed to bind loopback socket on port ${NativeHostProtocol.PORT}: $e")
            running = false
            return
        }
        serverSocket = socket
        while (running) {
            val client = try {
                socket.accept()
            } catch (e: Exception) {
                if (running) println("[ChromeHost] accept failed: $e")
                continue
            }
            Thread({ handleClient(client) }, "chromehost-client").apply { isDaemon = true }.start()
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use {
            val requestBytes = NativeHostFraming.readMessage(it.getInputStream()) ?: return
            val message = runCatching { NativeHostJson.decode(requestBytes) }.getOrNull() ?: return
            if (message[NativeHostProtocol.AUTH_TOKEN_KEY] != NativeHostProtocol.AUTH_TOKEN) return
            val payload = message - NativeHostProtocol.AUTH_TOKEN_KEY

            val response = if (!isPaired) {
                onPairingRequired()
                mapOf("error" to "pairing_required")
            } else {
                runCatching { router.handle(payload) }.getOrElse { mapOf("error" to "internal_error") }
            }
            NativeHostFraming.writeMessage(it.getOutputStream(), NativeHostJson.encode(response))
        }
    }
}
