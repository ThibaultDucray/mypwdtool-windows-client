# My Pwd Tool — Windows client

Kotlin Multiplatform desktop client (roadmap item 5 — see `MyPwdTool-doc.md` and memory's
`project_roadmap.md` in the main `mypwdtool` project for full context).

## Website

For information, downloads, and the user manual, see **[mypwdtool.com](https://mypwdtool.com)**.

## Open source

This entire repository is open source under the **MIT license** — see [`LICENSE`](LICENSE). The
sync protocol and encryption design are documented on the website at
[mypwdtool.com/open-source](https://mypwdtool.com/open-source/) and
[mypwdtool.com/security](https://mypwdtool.com/security/).

The relay server these clients talk to is also open source:
[github.com/ThibaultDucray/e2eerelay](https://github.com/ThibaultDucray/e2eerelay).

## Related repository

- **[mypwdtool-swift-client](https://github.com/ThibaultDucray/mypwdtool-swift-client)** — the
  Swift/SwiftUI client (macOS, iOS). Both clients implement the same wire format and
  cryptographic protocol, cross-verified byte-for-byte against each other, so devices on either
  platform can sync in the same group.

The real, independent vault-holding backend for Windows (and later Linux desktop, and Android via
the same shared module's JVM target): unlocks a vault, registers as a relay sync device, holds an
SGK, runs the full sync protocol. This is the piece that justifies KMP — one shared module instead
of reimplementing KDF/DEK handling, per-field AAD, SGK management, and the relay client protocol
(registration-challenge HMAC, poll/ack) for each platform separately.

Planned sequencing (agreed 2026-07-24): core logic first (crypto primitives, relay client),
validated with local/manual testing, *before* the Windows Chrome/Edge native-messaging host and
its IPC layer — mirroring how the macOS Safari/Chrome extension work went, where decoupling core
functionality from the IPC layer made both much easier to get right.

**Guiding principle for every platform decision (agreed 2026-07-24):** stay as close to plain JVM
APIs as possible, not KMP/multiplatform abstractions over them. Windows, Linux, and Android are all
"just a JVM" from this code's point of view — the less this relies on per-platform expect/actual
plumbing, the more of it runs completely unmodified across all three.

## v1 scope

See `project_windows_client_scope.md` in the main `mypwdtool` project's memory — summary: single
vault, join sync groups only (no creation — that stays Apple-only, which is also what keeps this
client free of any payment-handling code), entry types login+card, sort/filter/favorite, activity
log, favicon-based entry icons. Explicitly not planned: multi-vault, password health/breach audit,
duplicate detection. Deferred but architected for: biometrics, i18n, import/export/backup.

## Status (2026-07-24)

- Gradle/KMP scaffold set up, `jvm()` target (simplest to get right first — buildable and testable
  identically on macOS and Windows; a true native Windows target or Compose Multiplatform Desktop
  UI comes once the core is solid).
- **`CryptoManager`** (`shared/src/jvmMain/.../crypto/`) — PBKDF2-HMAC-SHA256 key derivation,
  AES-GCM field encryption/DEK wrapping, matching `Crypto/CryptoManager.swift`'s wire format
  byte-for-byte.
- **Relay client** (`shared/src/{commonMain,jvmMain}/.../relay/`) — base64url helpers, JSON data
  models (`kotlinx.serialization`), `RelayError`, the registration-challenge HMAC
  (`ChallengeResponse`), and the full HTTP client (`RelayAPIClient`, `java.net.http.HttpClient`) —
  register/deregister device, send/poll/ack messages, fetch limits, health check.
- **`RelayMasterKey`** (`shared/src/jvmAndAndroidMain/.../appsecrets/`) — same XOR-obfuscation
  scheme as `AppSecrets/RelayMasterKey.swift`. Now that this whole repo is open source, the real
  obfuscated key bytes live in a git-ignored `RelayMasterKeyData.kt` (see that file's
  `.kt.template` for the structure), so the committed source never carries any part of the key.
- **Verification methodology** (worth repeating for every future port): don't just write a
  Kotlin-only round-trip test — generate a **real test vector by actually running the Swift
  implementation** (`swift <file>.swift` works directly on macOS, no need to build the whole Xcode
  project) and assert the Kotlin port produces/consumes byte-identical output. A Kotlin-only
  self-consistency test would stay green even if the wire format quietly drifted from Swift.
  `ChallengeResponse`'s vector used a **dummy, non-production master key** — the test only needs
  to verify the HMAC chaining logic, not exercise the real secret.
- `RelayAPIClient` confirmed working against the **real, live production relay**
  (`https://relay.tducray.fr/relay/v3`) via a manual smoke test (health check, fetch limits, fetch
  challenge — read-only calls only, nothing that registers a device or has a side effect).
- Build environment note: the Kotlin compiler doesn't yet support bleeding-edge JDKs (hit a real
  internal compiler crash on JDK 26, not just a warning) — use JDK 17 or 21 to run Gradle itself
  (`JAVA_HOME=/opt/homebrew/opt/openjdk@21` on macOS with this setup; Temurin 21 on the Windows
  side). The *target* bytecode level is pinned separately in `shared/build.gradle.kts` and isn't
  affected by this. Also: Gradle/Kotlin daemons persist across invocations using whatever JDK they
  were first started with — `./gradlew --stop` (and killing any lingering `KotlinCompileDaemon`)
  after changing `JAVA_HOME` if a build still misbehaves.
- See `project_windows_client_progress.md` in the main project's memory for the full toolchain
  troubleshooting log.

- **`VaultDatabase`** (`shared/src/jvmMain/.../vault/`) — SQLite vault layer (`sqlite-jdbc`),
  schema ported from `Database/DatabaseManager.swift` (settings, vault, vault_kdf, vault_keys,
  entries, password_history, security_events, favicons — no health-check/duplicate/pending-sync
  tables, out of v1 scope). Vault setup/unlock, entries CRUD, activity log, favicon storage.
  Verified with 7 passing integration tests including a full `CryptoManager`-backed round trip
  (derive → wrap DEK → store → fetch → unwrap → encrypt field → store entry → decrypt field).

- **Sync engine** (`shared/src/{commonMain,jvmMain}/.../sync/`) — join-only port of
  `Sync/SyncManager.swift`. Decodes a pairing code → registers the device → joins the group;
  polls/decrypts/applies inbound messages (`upsert`/`delete`/`device_hello`/`device_leave`/
  `device_revoke`/`key_rotate`/`heartbeat`, last-write-wins by `updated_at`); drains an in-memory
  outbox of local vault changes into encrypted relay messages. `SyncCrypto`'s AES-GCM envelope
  verified byte-for-byte against a real Swift-generated vector. Group *creation* and revocation
  *initiation* stay Apple-only per v1 scope — this client only joins, but fully handles being on
  the receiving end of any protocol message. 31 tests passing across the whole build.

- **UI scaffold** (`desktopApp/`, Compose Multiplatform Desktop, new Gradle module depending on
  `:shared`) — restyled after real macOS/iOS screenshots of `EntryListView`/`EntryDetailView`
  (per explicit user direction — see `feedback_windows_ui_style.md` in memory): sidebar list
  (gradient-tile icon, bold name, secondary subtitle, trailing favorite star) next to an inline
  detail pane (Login/Card segmented pills, icon+name header, flat borderless fields grouped in
  light-grey cards, Note as the one field with a distinct white box, Save/favorite star top-right,
  Delete at the bottom). Create/unlock vault screen (master password → KDF → DEK, wrong-password
  detection via AEAD tag failure). Confirmed working: builds clean, launches a real window, and
  creates/reads a real SQLite vault at `~/.mypwdtool/vault.sqlite` end-to-end — not a mock.
  Deliberately minimal for this pass: no favicon fetching (gradient fallback tile only, matching
  the Swift `FaviconView`'s own fallback), no activity log, no sync UI yet.

- **Sync wired into the UI** — `SyncManager` starts on unlock (if a group was already joined) and
  stops on lock via `rememberCoroutineScope()`'s automatic cancellation. A sidebar cloud icon
  opens a join-group dialog when not yet configured, or a status dialog (peer list +
  "Disconnect & Revoke") once it is. Entry save, favorite toggle, and delete all enqueue the
  change via `enqueueUpsert`/`enqueueDelete`, matching `EntryDetailViewModel.swift`'s own call
  sites exactly. Inbound sync changes refresh the entry list and the sidebar's sync-status icon
  via `SyncManager.onVaultChanged` (the JVM equivalent of Swift's `.databaseDidOpen`
  notification). `leaveGroup()` sends `device_leave` *and* rotates the group's SGK for the
  remaining peers before deregistering — stronger than Swift's current `disableSync()`, which
  only leaves without rotating (worth porting back into Swift for parity, not done yet).

- **UI restyled after real macOS screenshots** — flat borderless fields on a light-grey card
  (matching macOS's `.textFieldStyle(.plain)` + adaptive background, which got the same fix
  applied to `FieldForm.swift` in this pass), white field backgrounds, capped field-row width
  fixed to actually stretch with the window, dirty-state tracking gating the Save button,
  discard-changes confirmation when navigating away from unsaved edits, and the app's real
  shield+padlock icon as the window/dock/taskbar icon instead of the default Java one.

- **Live-verified working across a real 4-device mesh** (2026-07-24): Kotlin (macOS) + Swift
  (macOS) + Kotlin (Windows) + Swift (iOS) in one sync group — join, full-mesh peer-introduction
  bootstrap, bidirectional entry sync, and both directions of revocation (this device revoking a
  peer, and being revoked by a peer — the latter wipes the local vault and disconnects) all
  confirmed working live, not just in unit tests. Getting here caught several real bugs a
  live test needed to surface (unit tests / field-name inspection alone weren't enough):
  - `SyncPayload.schema` was silently omitted from every outbound message — Swift's `Decodable`
    requires the key present despite its Swift-side default value, while `kotlinx.serialization`
    omits fields equal to their default by default. Every message was rejected with
    `keyNotFound: schema`, acked to clear it from the relay, but never applied. Fixed with
    `@EncodeDefault(EncodeDefault.Mode.ALWAYS)`.
  - `device_revoke` read a Kotlin-only `target_inbox_id` field that doesn't exist on the wire —
    Swift reuses `inbox_id`/`device_name` (the `device_hello` fields) for the revoke target. A
    real Swift-originated revoke would never have matched, so self-revocation would never have
    triggered. Fixed to read `payload.inboxId`.
  - The sidebar sync-status icon (backed by a plain DB-read property, not Compose `State`) didn't
    update on background sync events — fixed by mirroring it into real `State`, refreshed via
    `onVaultChanged`.

- **Favicons and activity log** — `FaviconService` (DuckDuckGo icon service + memory/DB cache)
  replaces the gradient fallback tile with a real favicon when one loads; `SecurityEventLogger`
  records unlock/lock, entry create/update/delete/favorite, password reveal/copy, and sync join/
  leave/revoke/key-rotation events to a local, per-device activity log (entry-name details
  encrypted at rest under the vault DEK), viewable via a sidebar history icon. Packaged-installer
  icons (`.icns`/`.ico`/`.png`) are wired up too.

- **Sort and filter** — a sort dropdown (Name A→Z/Z→A, Updated ↑/↓, matching
  `Models/Entry.swift`'s `SortOption` exactly, no automatic favorite-pinning) and filter chips
  (All/Favorites/Passwords/Cards — `.duplicates` skipped, no duplicate detection in v1 scope)
  above the entry list.

- **Tray icon, About box, .exe packaging** — closing the window now hides it to a tray icon
  instead of quitting (conventional for password managers); tray menu has Show/About/Quit. Help →
  About in the window's menu bar too. Windows packaging now targets both `.msi` and a standalone
  `.exe` (`TargetFormat.Exe`). Swift side got a matching visual touch-up (logo added to Settings'
  existing About section, which already had richer technical detail than the new Kotlin dialog).

- **Settings dialog, auto-lock, change master password** — gear icon opens a consolidated
  Settings dialog: "Require master password every" (1h–7 days, default 4h, drives a real
  auto-lock timer), Change master password, Lock vault, Activity Log, Sync, and an About section.
  Top bar trimmed to Sort/+/Cloud/Settings; search-scope chips hidden by default, shown via a
  filter-toggle icon next to search (matches the real app's `showAdvancedSearch` behavior).
  Biometrics deliberately not implemented — would be the first real deviation from the "stay
  JVM" principle (Windows Hello, etc. all need native interop).

## Status: v1 feature-complete (2026-07-24)

All items in `project_windows_client_scope.md`'s v1 list are shipped and live-tested. See
`project_windows_client_gaps.md` in memory for what's still open before a real public release —
in priority order: Linux has never actually been run on a real Linux machine (only configured as
a `.deb` build target), no code signing (Windows SmartScreen will warn on an unsigned .exe/.msi)
or auto-update mechanism, no automated UI tests (manual smoke-testing only), and no viewing UI for
TOTP/passkey fields (the data model carries them for sync fidelity but there's nothing to display
them). None of these block continuing to roadmap items 6 (Windows Chrome extension) and 7
(Android app), which reuse this module's `:shared` core as-is.

Smaller polish items, not blocking: delete-propagation and key-rotation-on-leave have unit
coverage but haven't been exercised in a live multi-device test yet; the peer-introduction
relaying simplification vs. Swift's exact behavior is unverified on edge cases; no dark theme.

## Status (2026-07-30)

- **Windows Chrome extension IPC** — live-tested and working end-to-end. `:chromeHost` (new
  Gradle module, JVM console app, `application` plugin) is bundled into `desktopApp`'s own jar as
  a resource (`bundleChromeHost` Gradle task) and extracted to disk on first launch;
  `NativeHostInstaller.kt` self-registers it with Chrome via the Windows registry
  (`HKCU\Software\Google\Chrome\NativeMessagingHosts\<id>`, shelling out to `reg.exe`). IPC is a
  loopback-only TCP socket (`NativeHostSocketServer`, 127.0.0.1:51837,
  `NativeHostProtocol.AUTH_TOKEN` shared secret + a first-connection pairing-approval dialog) —
  `NativeMessageRouter` (in `:shared`) runs in-process against the already-open vault, mirroring
  the same action vocabulary as Swift's `NativeMessageRouter.swift`/
  `SafariWebExtensionHandler.swift` (getMatches/unlock/getCredential/checkSaveCandidate/
  savePassword/getLockState). The extension's own JS lives in `chrome-extension/` (copied from
  the macOS `Chrome Extension/` folder, since the Windows dev machine only has this repo cloned).
- **Bin-exclusion fix** — `NativeMessageRouter.kt`'s three entry-lookup paths
  (`entriesMatching`/`handleGetCredential`/`handleSavePassword`'s update branch) now funnel
  through `VaultDatabase.fetchActiveEntries()` (excludes `deletedAt != null`), so a soft-deleted
  entry can no longer be autofilled, revealed, or silently updated via the extension. Mirrors the
  equivalent Swift fix across `NativeMessageRouter.swift`, `SafariWebExtensionHandler.swift`, and
  the AutoFill credential provider (all funneled through `DatabaseManager.fetchActiveEntries()`).
- **Password History now syncs** — `SyncPayload` gained a `passwordHistory` array (full history,
  not just the latest change, so a device joining late or catching up after being offline still
  gets the complete trail) — well within the relay's 262144-byte message cap. Receiving side
  merges it via `insertPasswordHistory`, now `INSERT OR IGNORE` on id so re-applying the same
  message is a no-op.
- **Sync IAP anti-abuse: one-shot pairing code** — Windows/Linux has no purchase flow, so
  `SyncManager.currentPairingCode()` now throws `SyncError.OneShotInviteAlreadyUsed` after its
  first use per vault (tracked via the existing settings table), with the remaining count shown
  on the "Add a device…" button. Mirrors Swift, where the same limit applies to any device
  without an active sync subscription (`StoreManager.isSyncPurchased`) — a subscribed device has
  no limit. Client-side only, by design (the relay stays deliberately blind) — see memory's
  `project_sync_iap_antiabuse.md` for the full design discussion/rationale.
- **UI fixes** — dialogs (Settings, Sync) had a pink/lavender cast because `lightColorScheme()`
  only overrode `primary`/`surfaceVariant`/`background`/`surface`, leaving `surfaceContainerHigh`
  (what `AlertDialog`'s default background actually reads) and `surfaceTint` at Compose
  Material3's baseline purple palette — fixed by pinning the full `surfaceContainer*`/
  `surfaceTint`/`onSurface`/`outline` role set to neutral grays. Also fixed a clipped descender on
  the "Copy code" button text (`fontSize` alone without an explicit `lineHeight`).
- **Build note**: this machine's `java`/`javac` aren't on PATH, but
  `JAVA_HOME=/opt/homebrew/opt/openjdk@21` (Homebrew) builds this project cleanly — IntelliJ's
  bundled JBR (JBR 25) crashes this project's Kotlin compiler with
  `IllegalArgumentException: 25.0.3` in `JavaVersion.parse`, so don't use it for this repo.

## Status (2026-08-31)

- **First-launch Terms and Conditions acceptance gate** — mirrors the same gate added to the
  Swift app. `AppRoot()` (`Main.kt`) shows `TermsAcceptanceScreen` before `UnlockScreen`/
  `VaultScreen` until accepted; the flag is persisted via `getHasAcceptedTerms`/
  `setHasAcceptedTerms` (`AppSettings.kt`), following the existing `RequirePasswordInterval`
  convention of storing simple settings as key/value strings in the vault DB's `settings` table
  (there's no DataStore/SharedPreferences layer in this app). Links to the (currently placeholder)
  `https://tducray.fr/mypwdtool/terms-and-conditions/` page.
- **Decrypted-field memory hygiene, ported from Swift** — two gaps closed, matching the security
  documentation on the website (`/mypwdtool/security/`):
  - `EntryDetailPane` (`Main.kt`) now clears its decrypted password/note/card/TOTP/passkey fields
    and password history via a `DisposableEffect(key) { onDispose { ... } }` block when the pane
    closes or the user switches to a different entry — port of Swift's
    `EntryDetailViewModel.clearSensitiveFields()`.
  - `CopyIconButton` (`Main.kt`) — the single shared component every entry-secret copy (password,
    username, card number, TOTP code, passkey fields) already routed through — now schedules a
    ~45s clipboard auto-clear after each copy, only wiping it if it still holds exactly what was
    copied (so it never clobbers something copied from elsewhere afterward). Port of Swift's
    `ClipboardClearGuard`.
  - Confirmed (not changed): the entry list already only ever touches plaintext metadata
    (name/username/website) — decryption happens strictly per-opened-entry in `EntryDetailPane`,
    no bulk/eager decrypt anywhere. This already matched the website's description before this
    pass.
- **Intel (x86_64) macOS DMG via Rosetta** — `scripts/package-macos-intel-dmg.sh` builds an Intel
  DMG on an Apple Silicon Mac, for older Intel Macs (e.g. Monterey). Requires an Intel Homebrew
  prefix at `/usr/local` (`arch -x86_64 /bin/bash -c "$(curl -fsSL
  https://raw.githubusercontent.com/Homebrew/install/HEAD/install.sh)"`, run interactively — it
  needs `sudo`) with `openjdk@21` installed under it (`arch -x86_64 /usr/local/bin/brew install
  openjdk@21`, landing at `/usr/local/opt/openjdk@21`). Gradle's own `packageDmg` task doesn't
  work on newer macOS: jpackage tags every `.app` bundle with a `com.apple.FinderInfo` extended
  attribute (regardless of whether a custom icon is set), and this OS's `codesign` now rejects
  that outright — a jpackage/codesign incompatibility, not a project or JDK-vendor issue. The
  script works around it: runs `createDistributable` (builds the full `.app`, only fails at
  jpackage's own internal codesign step at the very end), strips the offending attribute with
  `xattr -cr`, re-signs ad hoc with `codesign`, then packages the DMG with `hdiutil` instead of
  Gradle's `packageDmg`. Confirmed working end-to-end (verified the resulting `.app`'s binary is
  genuinely `x86_64`, and it previously installed and ran correctly on a real Intel MacBook
  running Monterey).

## Status (2026-09-10) — Android closed testing submitted, free tester-only group creation

- **Android closed testing is live**: `androidApp` was submitted to Google Play Console's Closed
  Testing track (package `fr.tducray.mypwdtool.android`); testers are being onboarded toward the
  mandatory 12-tester/14-continuous-day tenure before production access unlocks. `compileSdk`/
  `targetSdk` bumped to 36, AGP bumped to 8.13.0, Gradle wrapper pinned to 8.13 (AGP 8.13 is
  incompatible with Gradle ≥9.6 — see `scripts/clean-rebuild.sh` for the recurring stale-dex
  workaround this cascade of bumps exposed). `androidApp/build.gradle.kts` has extensive comments
  on which dependency bumps are safe vs. which require a `compose-bom` bump in lockstep
  (`activity-compose` 1.13.0 caused a real `NoSuchMethodError` crash post-unlock — reverted to
  1.9.3, documented so it isn't repeated).
- **Free tester-only sync-group creation, gated by a hardcoded expiry** — Android's v1 scope was
  join-only (group *creation* stays Apple-IAP-only, see `project_sync_model.md`), which left
  closed testers with no Apple device unable to exercise the create/invite/revoke side of sync at
  all. Rather than block testing on Play Billing first, `SyncManager.createGroup()` was ported to
  Kotlin (assembly only — the relay has zero server-side entitlement enforcement for group
  creation) and wired into a new "Create a group" flow on the Sync screen, gated by
  `canCreateGroup()` (`BuildConfig.FLAVOR == "beta"` AND before a hardcoded 2027-03-15 cutoff).
  This is **explicitly temporary testing scaffolding, not the production entitlement model** — see
  the "Next: Play Billing" note below.
- **Sync-screen fast-poll gap fixed**: the inviting/creator device never fast-polled after
  generating a pairing code (only the joiner did) — `currentPairingCode()`/`createGroup()` now
  call `startEngine()` + `enableFastPoll()` like `joinGroup()` already did. Ported the identical
  fix into Swift's `SyncManager.swift` too (that repo isn't committed by this tool, edit-only).
  Also fixed: the device-name field on the Sync screen reverted to the system name after scanning
  a QR code (state was scoped to the wrong composable, destroyed on screen swap — lifted to the
  parent `SyncScreen`), and the "Create a group" explanation/help-link initially landed one screen
  too late (on `CreateGroupScreen` instead of next to the link on `JoinSyncScreen` itself) before
  being corrected.
- **Cosmetic fixes found via Play Console prep and live device testing**: reordered Android's
  password-field trailing icons to eye-copy-dice (matching every other platform, was
  dice-eye-copy); removed 8 unnecessary `\'` escapes from `strings.xml` (Compose Multiplatform
  doesn't honor Android XML's apostrophe-escaping convention — renders as a literal backslash);
  added a persistent "Device name" label above the always-empty-looking device-name field (its
  placeholder text disappears once filled in).
- **Next: Google Play Billing (the sync paywall)** — the hard prerequisite for a public Android
  release (see `project_roadmap.md`'s "Android publish blocker" note — most Android users have no
  Apple device, so join-only-via-Apple-IAP leaves them with no way to ever create a group). Planned
  while testers exercise the free tester-only path above: implement real Play Billing group
  creation, replacing/superseding the hardcoded-expiry tester flavor once it ships.
