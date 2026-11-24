package fr.tducray.mypwdtool.password

import java.security.SecureRandom

/** Port of `Services/PasswordGenerator.swift` — keep the two in sync. */
enum class PasswordMode { RANDOM, NUMERIC, PASSPHRASE }

/** "SIMPLE" is the set most websites accept without complaint; "COMPLEX" adds brackets/quotes/
 * pipe/backslash characters that a surprising number of login forms still reject outright —
 * kept as an opt-in rather than the default after the recurring "special characters not
 * allowed" complaint pattern (German user feedback 2026-11-23 among others). */
enum class SpecialCharsLevel { NONE, SIMPLE, COMPLEX }

/** Languages with a bundled passphrase wordlist. Other UI languages (it/nl/pt) fall back to
 * English until a vetted wordlist is sourced for them too (feedback 2026-11-24). Keep in sync
 * with `PassphraseLanguage` in the Swift app's `Services/PasswordGenerator.swift`. */
enum class PassphraseLanguage(val code: String, val displayName: String) {
    EN("en", "English"),
    FR("fr", "Français"),
    DE("de", "Deutsch"),
    ES("es", "Español"),
    ;

    val words: List<String>
        get() = when (this) {
            EN -> PassphraseWordList.words
            FR -> PassphraseWordListFR.words
            DE -> PassphraseWordListDE.words
            ES -> PassphraseWordListES.words
        }

    companion object {
        fun fromCode(code: String): PassphraseLanguage = entries.firstOrNull { it.code == code } ?: EN

        /** Picks the passphrase language matching the app's UI language ("" meaning "system
         * default", matching both apps' own `AppLanguage.get()` convention), falling back to
         * English when there's no wordlist for that language yet. */
        fun matchingUI(appLanguageCode: String): PassphraseLanguage {
            val code = appLanguageCode.ifEmpty { java.util.Locale.getDefault().language }
            return fromCode(code)
        }
    }
}

data class PasswordGeneratorOptions(
    val mode: PasswordMode = PasswordMode.RANDOM,

    // RANDOM / NUMERIC
    val length: Int = 16,
    val includeUppercase: Boolean = true,
    val includeLowercase: Boolean = true,
    val includeDigits: Boolean = true,
    val specialLevel: SpecialCharsLevel = SpecialCharsLevel.SIMPLE,

    // PASSPHRASE
    val wordCount: Int = 4,
    val capitalizeWords: Boolean = true,
    val includeNumber: Boolean = true,
    val separator: String = "-",
    val language: PassphraseLanguage = PassphraseLanguage.EN,
)

object PasswordGenerator {

    private const val LOWERCASE = "abcdefghijklmnopqrstuvwxyz"
    private const val UPPERCASE = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private const val DIGITS = "0123456789"
    // Common, broadly-accepted special characters — avoids brackets/quotes/pipe/backslash/caret
    // that some login forms (especially banking) silently reject or mis-escape. "Complex" is a
    // superset of "simple" plus the rest (feedback 2026-11-24: the original simple set still had
    // a couple of characters, like `$` and `%`, that users ran into rejections with). Keep in
    // sync with Services/PasswordGenerator.swift.
    private const val SPECIALS_SIMPLE = "!?.@+-/=_"
    private const val SPECIALS_COMPLEX_EXTRA = "#\$%^&*()[]{}|;:,<>~`\"'\\"
    private val SPECIALS_COMPLEX = SPECIALS_SIMPLE + SPECIALS_COMPLEX_EXTRA

    private val random = SecureRandom()

    /** Backwards-compatible entry point matching the two call sites this replaces
     * (`desktopApp`'s and `androidApp`'s old local `generatePassword(length)` functions). */
    fun generate(length: Int = 20): String =
        generate(PasswordGeneratorOptions(length = length))

    fun generate(options: PasswordGeneratorOptions): String = when (options.mode) {
        PasswordMode.RANDOM -> generateRandom(options)
        PasswordMode.NUMERIC -> generateNumeric(options.length)
        PasswordMode.PASSPHRASE -> generatePassphrase(options)
    }

    private fun generateRandom(options: PasswordGeneratorOptions): String {
        val pools = buildList {
            if (options.includeLowercase) add(LOWERCASE)
            if (options.includeUppercase) add(UPPERCASE)
            if (options.includeDigits) add(DIGITS)
            when (options.specialLevel) {
                SpecialCharsLevel.NONE -> {}
                SpecialCharsLevel.SIMPLE -> add(SPECIALS_SIMPLE)
                SpecialCharsLevel.COMPLEX -> add(SPECIALS_COMPLEX)
            }
        }.ifEmpty { listOf(LOWERCASE, DIGITS) }

        val length = maxOf(options.length, pools.size)
        val combined = pools.joinToString("")

        // Guarantee at least one character from each selected class, then fill the rest from the
        // combined pool, then shuffle.
        val chars = pools.map { it[random.nextInt(it.length)] }.toMutableList()
        while (chars.size < length) {
            chars.add(combined[random.nextInt(combined.length)])
        }
        chars.shuffle(random.asKotlinRandom())
        return chars.joinToString("")
    }

    /** All-digits password — the format some banking/card sites still require instead of a
     * normal alphanumeric password. */
    private fun generateNumeric(length: Int): String {
        val len = maxOf(length, 1)
        return (1..len).map { DIGITS[random.nextInt(DIGITS.length)] }.joinToString("")
    }

    private fun generatePassphrase(options: PasswordGeneratorOptions): String {
        val count = maxOf(options.wordCount, 1)
        val pool = options.language.words
        var words = (1..count).map { pool[random.nextInt(pool.size)] }
        if (options.capitalizeWords) {
            words = words.map { it.replaceFirstChar(Char::uppercase) }
        }
        val parts = words.toMutableList()
        if (options.includeNumber) {
            parts.add(random.nextInt(100).toString())
        }
        return parts.joinToString(options.separator)
    }
}

private fun SecureRandom.asKotlinRandom(): kotlin.random.Random =
    object : kotlin.random.Random() {
        override fun nextBits(bitCount: Int): Int =
            this@asKotlinRandom.nextInt().ushr(32 - bitCount)
    }
