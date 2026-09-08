package fr.tducray.mypwdtool.health

import fr.tducray.mypwdtool.shared.resources.Res
import fr.tducray.mypwdtool.shared.resources.*
import org.jetbrains.compose.resources.StringResource

/** Port of `Services/PasswordStrength.swift` — same point-based scoring, same thresholds. */
enum class PasswordStrength(val rawValue: Int, val labelRes: StringResource) {
    VERY_WEAK(0, Res.string.strength_very_weak),
    WEAK(1, Res.string.strength_weak),
    FAIR(2, Res.string.strength_fair),
    STRONG(3, Res.string.strength_strong),
    VERY_STRONG(4, Res.string.strength_very_strong);

    companion object {
        /** Passwords rated below this threshold are reported as "weak" in the health audit. */
        val AUDIT_THRESHOLD = STRONG

        fun fromRawValue(value: Int): PasswordStrength? = entries.firstOrNull { it.rawValue == value }

        /** Scores a plaintext password. Returns null for an empty string (no password set). */
        fun score(password: String): PasswordStrength? {
            if (password.isEmpty()) return null

            var points = 0
            val len = password.length

            // Length
            if (len >= 8) points += 1
            if (len >= 12) points += 1
            if (len >= 16) points += 1

            // Character variety
            val hasUpper = password.any { it.isUpperCase() }
            val hasLower = password.any { it.isLowerCase() }
            val hasDigit = password.any { it.isDigit() }
            val hasSpecial = password.any { !it.isLetter() && !it.isDigit() }

            var variety = 0
            if (hasUpper) variety += 1
            if (hasLower) variety += 1
            if (hasDigit) variety += 1
            if (hasSpecial) variety += 1
            if (variety >= 3) points += 1
            if (variety == 4) points += 1

            // Penalties
            if (password.toSet().size == 1) return VERY_WEAK

            var seqRun = 0
            for (i in 1 until password.length) {
                if (password[i].code == password[i - 1].code + 1) seqRun += 1
            }
            if (seqRun >= len - 2) points = maxOf(0, points - 2)

            if (len < 6) points = maxOf(0, points - 2)

            val clamped = points.coerceIn(0, 4)
            return fromRawValue(clamped) ?: VERY_WEAK
        }
    }
}
