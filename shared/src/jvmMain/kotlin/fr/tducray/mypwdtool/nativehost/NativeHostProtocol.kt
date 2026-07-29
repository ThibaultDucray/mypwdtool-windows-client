package fr.tducray.mypwdtool.nativehost

/**
 * Shared constants both sides of the loopback IPC channel need to agree on: the desktopApp's
 * socket server (`NativeHostSocketServer`) and the `:chromeHost` native-messaging host process.
 *
 * `AUTH_TOKEN` is a compile-time shared secret, not a cryptographic identity check — same honest
 * caveat as Swift's `ChromeHostSocketListener.sharedAuthToken`: it stops a same-machine process
 * that doesn't know this string from silently proxying requests, nothing more. The real boundary
 * against a *malicious* same-user process is the first-connection pairing approval the desktopApp
 * shows the first time any request arrives (see `NativeHostSocketServer`'s `onPairingRequired`) —
 * a static token alone can't distinguish the real Chrome extension from anything else on the
 * machine that happened to read this same open-source file.
 */
object NativeHostProtocol {
    const val PORT = 51837
    const val AUTH_TOKEN_KEY = "_authToken"
    const val AUTH_TOKEN = "mypwdtool-kotlin-chromehost-v1-3e91fa7c"

    const val MAX_MESSAGE_BYTES = 10 * 1024 * 1024
}
