package fr.tducray.mypwdtool.desktop

import java.nio.file.Files
import java.util.Locale

/**
 * App-wide language override — port of Swift's `mypwdtoolApp.applyLanguage`/`AppleLanguages`
 * mechanism. A machine-wide preference (not per-vault, matching Swift's `@AppStorage` /
 * `UserDefaults.standard`), so it's stored in its own plain-text file next to [VaultRegistry]'s
 * own JSON, not inside any vault database.
 *
 * Compose's own locale resolution isn't reactive: `androidx.compose.ui.text.intl.Locale.current`
 * (which `stringResource()` reads under the hood) is a plain, non-`State` getter over
 * `java.util.Locale.getDefault()` on desktop — mutating that alone doesn't trigger recomposition
 * of already-composed `Text(stringResource(...))` calls. The fix, matching Swift's own
 * `.id(refreshKey)` view-tree recreation exactly: mutate the JVM's default locale here, then
 * have the caller key its root composable on the language setting so the whole tree recomposes
 * from scratch and every `stringResource()` call re-resolves against the new default.
 */
object AppLanguage {
    /** The machine's own locale, captured once before any override is ever applied — needed to
     * restore it exactly when the user picks "System default" again. */
    private val systemDefault: Locale = Locale.getDefault()

    private val prefsFile by lazy { VaultRegistry.directory.resolve("app_language.txt") }

    /** Empty string means "System default", matching Swift's own `appLanguage` convention. */
    fun get(): String = runCatching { Files.readString(prefsFile).trim() }.getOrDefault("")

    fun set(code: String) {
        Files.writeString(prefsFile, code)
        apply(code)
    }

    /** Applies the given code (or the persisted one, at cold start) as the JVM-wide default
     * locale. Safe to call before any UI is composed. */
    fun apply(code: String) {
        Locale.setDefault(if (code.isEmpty()) systemDefault else Locale(code))
    }
}
