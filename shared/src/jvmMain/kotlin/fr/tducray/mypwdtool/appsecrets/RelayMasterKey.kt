package fr.tducray.mypwdtool.appsecrets

// MARK: - RelayMasterKey
//
// Port of `AppSecrets/RelayMasterKey.swift` (the macOS/iOS app) — same obfuscated byte array,
// same XOR scheme, so this decodes to the exact same real key without ever needing the plaintext
// value to pass through this port at all.
//
// Deliberately kept in its own package, outside `crypto`/`relay`: unlike the Swift project, the
// plan here isn't to open-source this whole repo — but *if* the crypto/relay packages ever get
// shared the way `Sync/`/`Crypto/` might on the Swift side, physically separating this value
// means "copy those packages" naturally excludes it, with no risk of forgetting to scrub a
// literal out of an otherwise-shareable file. This file itself is fine to commit normally to this
// private repo — it isn't being kept out of *this* git history, just out of that hypothetical
// future share.
//
// This still compiles directly into the built artifact as Kotlin source, not a resource file —
// storing the bytes XOR-obfuscated means a plain binary/resource scan doesn't show the key in
// cleartext. Be clear-eyed about what this does and doesn't achieve: it is NOT real secrecy.
// Anyone with the built artifact and a decompiler (or a breakpoint on `base64Url`) can recover
// the key deterministically — no client-embedded secret can be truly hidden from the app that
// embeds it. This matches the honest framing already documented in the relay API spec: the key
// proves "this request came from a legitimate app build," not a user identity — it's anti-abuse
// gating on the registration endpoint, not authentication. The obfuscation here just raises the
// bar above "grep/strings the artifact," nothing more.
object RelayMasterKey {

    private const val OBFUSCATION_BYTE: Int = 0x5A

    /**
     * XOR-obfuscated UTF-8 bytes of the base64url-encoded master key (must match the relay's own
     * RELAY_MASTER_KEY — same value the Swift apps use). To regenerate after rotating the key on
     * the server, in Kotlin:
     *   val raw = "<new base64url key>".encodeToByteArray()
     *   raw.map { (it.toInt() xor 0x5A).toByte() }   // paste the resulting bytes below
     * (Or just re-run the equivalent Swift snippet in `AppSecrets/RelayMasterKey.swift` and copy
     * the same obfuscated bytes here — the scheme is identical, so the arrays match byte for byte.)
     */
    private val obfuscatedBytes: IntArray = intArrayOf(
        0x0F, 0x16, 0x62, 0x68, 0x19, 0x38, 0x6A, 0x77, 0x2F, 0x08, 0x6A, 0x08,
        0x08, 0x1F, 0x08, 0x0E, 0x12, 0x09, 0x31, 0x62, 0x62, 0x0C, 0x29, 0x1E,
        0x20, 0x1D, 0x31, 0x63, 0x2C, 0x29, 0x0C, 0x09, 0x62, 0x2F, 0x3B, 0x02,
        0x31, 0x0B, 0x36, 0x3C, 0x12, 0x69, 0x1B,
    )

    val base64Url: String by lazy {
        val bytes = ByteArray(obfuscatedBytes.size) { i -> (obfuscatedBytes[i] xor OBFUSCATION_BYTE).toByte() }
        bytes.decodeToString()
    }
}
