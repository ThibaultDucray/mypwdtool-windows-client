package fr.tducray.mypwdtool.android

/** Single source of truth for the running app's own version — shown in Settings' About section
 * (`AboutRow("Version", ...)`) and passed as `clientVersion` to `SyncManager`. Mirrors
 * desktopApp's own `APP_VERSION` in VersionCheck.kt exactly, including the reason it's a
 * hand-kept constant rather than something read from the Gradle-generated `BuildConfig`: keeping
 * it as a plain, greppable string makes "is this in sync with the other platforms" a one-line
 * check across all of them, not a build-variant-dependent lookup. Keep this in sync with
 * `versionName` in this module's own `build.gradle.kts` (also "1.8.4") — see VersionCheck.kt's
 * own doc comment for why all platforms normally carry the same version number. Platform versions
 * started diverging 2026-10-27; by 1.8.4 the four platforms' numbers are coincidentally aligned
 * again (Swift app also bumped to 1.8.4 for the new-languages App Store listing work — see
 * project_release_1_8_status.md memory), but that's not guaranteed to stay true going forward.
 * Bumped to 1.2 on 2026-09-07 (multi-vault + biometric unlock); bumped to 1.3 on 2026-09-16 (live
 * Lemon Squeezy payments on Windows, MSIX Store packaging); bumped to 1.5 (build 13) on
 * 2026-09-18 to align with the Swift app's own version bump; bumped to 1.7 (build 15) on
 * 2026-10-01 for the 55s long-poll switch (see SyncManager.kt's poll-loop doc comment); bumped to
 * 1.8 (build 16) on 2026-10-27 for the relay-inbox self-heal (see VersionCheck.kt's own doc
 * comment); bumped to 1.8.1 (build 17) on 2026-10-27 for the self-heal duplicate-peer fix
 * (previousInboxId — see SyncManager.kt's applyDeviceHello doc comment); bumped to 1.8.2 (build
 * 18) on 2026-10-29 after pinning androidx.fragment to 1.8.9 (build.gradle.kts) to fix a real
 * crash on BackupScreen's Import button; bumped to 1.8.4 (build 19, skipping 1.8.3 to stay
 * aligned with the other platforms' own skip) on 2026-10-30 for the new App Store/Play Store
 * metadata languages (es-MX, it, nl-NL, pt-PT) — no code change, version-only bump requested
 * alongside that listing work; bumped to 1.8.6 (build 20, skipping 1.8.5 to realign with the
 * other platforms) on 2026-11-24 for the password generator's dialog-parenting fix, wrapping
 * segmented-label fix, and oversized-control fix (see NewEntryDialog.kt/PasswordGeneratorDialog.kt
 * in desktopApp, mirrored here); bumped to 1.8.7 (build 21) on 2026-12-02 for the relay master
 * key rotation (obfuscated key moved out of the committed RelayMasterKey.kt into a git-ignored
 * RelayMasterKeyData.kt); bumped to 1.8.9 (build 22, skipping 1.8.8 to realign with the Swift
 * app's own version) on 2026-12-26 for the empty-vault messaging/filter-greying/reveal-toggle
 * fixes and the new Help settings entry (see MainActivity.kt). */
internal const val APP_VERSION = "1.8.9"
