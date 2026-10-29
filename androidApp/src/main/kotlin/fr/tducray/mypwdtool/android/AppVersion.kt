package fr.tducray.mypwdtool.android

/** Single source of truth for the running app's own version — shown in Settings' About section
 * (`AboutRow("Version", ...)`) and passed as `clientVersion` to `SyncManager`. Mirrors
 * desktopApp's own `APP_VERSION` in VersionCheck.kt exactly, including the reason it's a
 * hand-kept constant rather than something read from the Gradle-generated `BuildConfig`: keeping
 * it as a plain, greppable string makes "is this in sync with the other platforms" a one-line
 * check across all of them, not a build-variant-dependent lookup. Keep this in sync with
 * `versionName` in this module's own `build.gradle.kts` (also "1.8.2") — see VersionCheck.kt's
 * own doc comment for why all platforms normally carry the same version number. Platform versions
 * started diverging 2026-10-27: this 1.8.2 is Android-only (desktopApp is ALSO 1.8.2, but for an
 * unrelated Windows-only chromeHost fix — coincidence, not a synchronized bump; see
 * project_release_1_8_status.md memory). Bumped to 1.2 on 2026-09-07 (multi-vault + biometric
 * unlock); bumped to 1.3 on 2026-09-16 (live Lemon Squeezy payments on Windows, MSIX Store
 * packaging); bumped to 1.5 (build 13) on 2026-09-18 to align with the Swift app's own version
 * bump; bumped to 1.7 (build 15) on 2026-10-01 for the 55s long-poll switch (see SyncManager.kt's
 * poll-loop doc comment); bumped to 1.8 (build 16) on 2026-10-27 for the relay-inbox self-heal
 * (see VersionCheck.kt's own doc comment); bumped to 1.8.1 (build 17) on 2026-10-27 for the
 * self-heal duplicate-peer fix (previousInboxId — see SyncManager.kt's applyDeviceHello doc
 * comment); bumped to 1.8.2 (build 18) on 2026-10-29 after pinning androidx.fragment to 1.8.9
 * (build.gradle.kts) to fix a real crash on BackupScreen's Import button — a stale transitive
 * androidx.fragment:1.2.5 (from biometric:1.1.0) predated the upstream fix for
 * FragmentActivity.checkForValidRequestCode() rejecting request codes >= 0x10000, which
 * androidx.activity's ActivityResultRegistry generates for any launcher after the first one
 * registered in the same FragmentActivity instance. */
internal const val APP_VERSION = "1.8.2"
