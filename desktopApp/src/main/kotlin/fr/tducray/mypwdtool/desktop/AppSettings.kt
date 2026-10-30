package fr.tducray.mypwdtool.desktop

import androidx.compose.runtime.Composable
import fr.tducray.mypwdtool.shared.resources.*
import fr.tducray.mypwdtool.vault.VaultDatabase
import org.jetbrains.compose.resources.stringResource

// Endonyms (each language's own name for itself), matching Swift's SettingsView.languages and
// androidApp's own APP_LANGUAGE_OPTIONS exactly — not translated per-current-UI-language, since
// these are proper nouns naming the languages themselves, same in every locale.
val APP_LANGUAGE_OPTIONS = listOf(
    "en" to "English",
    "fr" to "Français",
    "de" to "Deutsch",
    "es" to "Español",
    "it" to "Italiano",
    "nl" to "Nederlands",
    "pt" to "Português",
)

/**
 * "Require master password every" — the single combined interval this client uses to
 * auto-lock the vault (no biometrics here, see the biometrics/tray discussion 2026-07-24, so
 * unlike Swift's two-tier `passwordExpiryDays`/`biometricExpiryHours` split, one setting covers
 * it). Options and default (4 hours) per explicit direction.
 */
enum class RequirePasswordInterval(val minutes: Int) {
    ONE_HOUR(60),
    TWO_HOURS(120),
    FOUR_HOURS(240),
    EIGHT_HOURS(480),
    ONE_DAY(1440),
    TWO_DAYS(2880),
    SEVEN_DAYS(10080);

    companion object {
        val DEFAULT = FOUR_HOURS
        fun fromMinutes(minutes: Int): RequirePasswordInterval = entries.firstOrNull { it.minutes == minutes } ?: DEFAULT
    }
}

/** Renders an interval as "N hours" or "N days" via the same shared unit_hour and unit_day
 * strings the Android client's expiry dropdowns already use, rather than adding seven more
 * dedicated keys for what's really just a number + unit. */
@Composable
fun RequirePasswordInterval.displayLabel(): String {
    val hours = minutes / 60
    return if (hours % 24 == 0) {
        val days = hours / 24
        if (days == 1) stringResource(Res.string.unit_day_singular) else stringResource(Res.string.unit_day_plural, days)
    } else {
        if (hours == 1) stringResource(Res.string.unit_hour_singular) else stringResource(Res.string.unit_hour_plural, hours)
    }
}

private const val REQUIRE_PASSWORD_INTERVAL_KEY = "require_password_every_minutes"

fun getRequirePasswordInterval(db: VaultDatabase): RequirePasswordInterval =
    db.getSetting(REQUIRE_PASSWORD_INTERVAL_KEY)?.toIntOrNull()?.let { RequirePasswordInterval.fromMinutes(it) }
        ?: RequirePasswordInterval.DEFAULT

fun setRequirePasswordInterval(db: VaultDatabase, interval: RequirePasswordInterval) {
    db.setSetting(REQUIRE_PASSWORD_INTERVAL_KEY, interval.minutes.toString())
}

// Versioned (not a plain accepted/not-accepted flag) so an app update re-prompts automatically
// — matches Swift's own acceptedTermsVersion gate (added 2026-09-08): terms may have changed
// between versions, so acceptance under an older version shouldn't silently carry forward.
private const val ACCEPTED_TERMS_VERSION_KEY = "accepted_terms_version"

fun getAcceptedTermsVersion(db: VaultDatabase): String? =
    db.getSetting(ACCEPTED_TERMS_VERSION_KEY)

fun setAcceptedTermsVersion(db: VaultDatabase, version: String) {
    db.setSetting(ACCEPTED_TERMS_VERSION_KEY, version)
}
