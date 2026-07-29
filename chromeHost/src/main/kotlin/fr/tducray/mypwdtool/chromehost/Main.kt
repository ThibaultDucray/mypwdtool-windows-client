package fr.tducray.mypwdtool.chromehost

import fr.tducray.mypwdtool.nativehost.NativeHostFraming
import fr.tducray.mypwdtool.nativehost.NativeHostJson
import fr.tducray.mypwdtool.nativehost.NativeHostProtocol
import java.net.InetAddress
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * Kotlin port of `MyPwdToolChromeHost/main.swift` — see that file's doc comment for the full
 * design rationale (thin, unsandboxed proxy Chrome launches directly, holds no key material,
 * never touches the vault itself). This one talks to `NativeHostSocketServer` over a loopback
 * TCP socket instead of a Unix domain socket, per the Windows IPC design (see
 * `project_roadmap.md` memory, 2026-07-29 scoping note, and `NativeHostSocketServer`'s own doc
 * comment for why: no first-class named-pipe API in plain Java, at odds with this client's
 * "stay plain JVM" principle).
 *
 * Chrome spawns this process fresh for each `sendNativeMessage` call (confirmed against
 * `background.js`, which never uses the persistent-port `connectNative` API) — this loop still
 * handles multiple messages defensively, exiting cleanly on EOF either way once Chrome closes
 * stdin.
 */
fun main() {
    val stdin = System.`in`
    val stdout = System.out

    while (true) {
        val requestBytes = NativeHostFraming.readMessage(stdin) ?: break
        val responseBytes = try {
            forwardToApp(requestBytes)
        } catch (e: Exception) {
            NativeHostJson.encode(mapOf("error" to "app_not_running"))
        }
        NativeHostFraming.writeMessage(stdout, responseBytes)
    }
}

/** Opens a fresh connection per request — Chrome's native-messaging protocol is itself a
 * blocking request/response loop over stdin/stdout, so nothing is gained by persisting a
 * connection across messages, and a fresh connect/close per request avoids having to handle the
 * main app restarting mid-session (same reasoning as the Swift host's `sendOverSocket`). */
private fun forwardToApp(requestBytes: ByteArray): ByteArray {
    val message = NativeHostJson.decode(requestBytes).toMutableMap()
    message[NativeHostProtocol.AUTH_TOKEN_KEY] = NativeHostProtocol.AUTH_TOKEN
    val authedBytes = NativeHostJson.encode(message)

    Socket().use { socket ->
        socket.connect(java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), NativeHostProtocol.PORT), 2000)
        socket.soTimeout = 5000
        NativeHostFraming.writeMessage(socket.getOutputStream(), authedBytes)
        return try {
            NativeHostFraming.readMessage(socket.getInputStream())
                ?: NativeHostJson.encode(mapOf("error" to "no_response"))
        } catch (e: SocketTimeoutException) {
            NativeHostJson.encode(mapOf("error" to "no_response"))
        }
    }
}
