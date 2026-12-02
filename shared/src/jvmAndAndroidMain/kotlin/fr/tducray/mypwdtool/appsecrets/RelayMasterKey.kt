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
//
// The actual obfuscated bytes live in RelayMasterKeyData.kt, which is git-ignored (see
// RelayMasterKeyData.kt.template for the file to copy and fill in locally, using
// scripts/generate-relay-master-key.py). This file stays committed and never carries a real
// key value.
object RelayMasterKey {

    val base64Url: String by lazy {
        val bytes = ByteArray(RelayMasterKeyData.obfuscatedBytes.size) { i ->
            (RelayMasterKeyData.obfuscatedBytes[i] xor RelayMasterKeyData.obfuscationByte).toByte()
        }
        bytes.decodeToString()
    }
}
