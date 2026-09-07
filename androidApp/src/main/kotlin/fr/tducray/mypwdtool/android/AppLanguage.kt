package fr.tducray.mypwdtool.android

import android.content.Context
import android.os.LocaleList
import java.util.Locale

/**
 * App-wide language override — port of Swift's `mypwdtoolApp.applyLanguage`/`AppleLanguages`
 * mechanism. A device-wide preference (not per-vault, matching Swift's `@AppStorage` /
 * `UserDefaults.standard`), so it's stored in its own SharedPreferences, separate from
 * [VaultRegistry]'s per-device vault list.
 *
 * Compose's own locale resolution isn't reactive: `androidx.compose.ui.text.intl.Locale.current`
 * (which `stringResource()` reads under the hood) is a plain, non-`State` getter over
 * `android.os.LocaleList.getDefault()` — mutating that alone doesn't trigger recomposition of
 * already-composed `Text(stringResource(...))` calls. The fix, matching Swift's own
 * `.id(refreshKey)` view-tree recreation exactly: mutate the process-wide default locale here,
 * then have the caller key its root composable on the language setting so the whole tree
 * recomposes from scratch and every `stringResource()` call re-resolves against the new default.
 */
object AppLanguage {
    private const val PREFS_NAME = "app_prefs"
    private const val LANGUAGE_KEY = "app_language"

    /** The device's own locale list, captured once before any override is ever applied — needed
     * to restore it exactly when the user picks "System default" again. */
    private val systemDefault: LocaleList = LocaleList.getDefault()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Empty string means "System default", matching Swift's own `appLanguage` convention. */
    fun get(context: Context): String = prefs(context).getString(LANGUAGE_KEY, "") ?: ""

    fun set(context: Context, code: String) {
        prefs(context).edit().putString(LANGUAGE_KEY, code).apply()
        apply(code)
    }

    /** Applies the given code (or the persisted one, at cold start) as the process-wide default
     * locale. Safe to call before any UI is composed. */
    fun apply(code: String) {
        val localeList = if (code.isEmpty()) systemDefault else LocaleList(Locale(code))
        LocaleList.setDefault(localeList)
        Locale.setDefault(localeList[0])
    }
}
