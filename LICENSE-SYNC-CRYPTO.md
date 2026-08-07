# MIT License — Sync & Encryption Core

This license applies **only** to the specific files listed below. The rest of this repository —
the Compose Desktop UI, the Chrome extension native host, and everything else not listed here —
is proprietary and is **not** covered by this license or otherwise made available.

## Files covered by this license

- `shared/src/jvmMain/kotlin/fr/tducray/mypwdtool/crypto/CryptoManager.kt`
- `shared/src/jvmMain/kotlin/fr/tducray/mypwdtool/sync/SyncManager.kt`
- `shared/src/commonMain/kotlin/fr/tducray/mypwdtool/sync/SyncModels.kt`
- `shared/src/jvmMain/kotlin/fr/tducray/mypwdtool/sync/SyncCrypto.kt`
- `shared/src/jvmMain/kotlin/fr/tducray/mypwdtool/sync/SyncStore.kt`
- `shared/src/jvmMain/kotlin/fr/tducray/mypwdtool/sync/SyncOutbox.kt`
- `shared/src/jvmMain/kotlin/fr/tducray/mypwdtool/relay/RelayAPIClient.kt`
- `shared/src/commonMain/kotlin/fr/tducray/mypwdtool/relay/RelayError.kt`
- `shared/src/commonMain/kotlin/fr/tducray/mypwdtool/relay/RelayModels.kt`
- `shared/src/commonMain/kotlin/fr/tducray/mypwdtool/relay/Base64Url.kt`
- `shared/src/jvmMain/kotlin/fr/tducray/mypwdtool/relay/ChallengeResponse.kt`

These are the Kotlin ports of the same key derivation, per-field encryption, sync-envelope
encryption, and relay-protocol client implementations covered by the equivalent license in the
Swift app's repository — see
[tducray.fr/mypwdtool/open-source](https://tducray.fr/mypwdtool/open-source/). They're published
under this license so the design and cryptographic approach can be independently reviewed, not so
the application itself can be freely redistributed or rebuilt.

## License text

Copyright (c) 2026 Thibault Ducray

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
