# My Pwd Tool — Windows client

Kotlin Multiplatform desktop client (roadmap item 5 — see `MyPwdTool-doc.md` and memory's
`project_roadmap.md` in the main `mypwdtool` project for full context).

The real, independent vault-holding backend for Windows (and later Linux desktop, and Android via
the same shared module's JVM target): unlocks a vault, registers as a relay sync device, holds an
SGK, runs the full sync protocol. This is the piece that justifies KMP — one shared module instead
of reimplementing KDF/DEK handling, per-field AAD, SGK management, and the relay client protocol
(registration-challenge HMAC, poll/ack) for each platform separately.

Planned sequencing (agreed 2026-07-24): core logic first (crypto primitives ported from
`Crypto/CryptoManager.swift`, relay client ported from `Sync/RelayAPIClient.swift`), validated with
local/manual testing, *before* the Windows Chrome/Edge native-messaging host and its IPC layer —
mirroring how the macOS Safari/Chrome extension work went, where decoupling core functionality from
the IPC layer made both much easier to get right.

Not yet started beyond this scaffold.
