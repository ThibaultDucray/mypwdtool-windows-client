package fr.tducray.mypwdtool.health

import fr.tducray.mypwdtool.crypto.CryptoManager
import fr.tducray.mypwdtool.vault.Entry
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Port of `ViewModels/AuditEngine.swift`'s `buildPasswordIssues` — a pure function, no DB/network
 * access, safe to call from any thread/coroutine. Decrypts every login entry's password, builds
 * a reuse map, and flags weak/reused/outdated passwords. Entries with no password (empty/null)
 * score `null` strength and are never flagged.
 */
object AuditEngine {
    /** Passwords not rotated in this many days are flagged "outdated". */
    const val OUTDATED_DAYS = 365L

    fun buildPasswordIssues(
        entries: List<Entry>,
        dek: ByteArray,
        vaultId: String,
        rotationDates: Map<UUID, Instant>,
    ): List<PasswordIssue> {
        // 1. Decrypt all passwords.
        val decrypted = entries.map { entry ->
            val plain = entry.encryptedPassword?.let {
                runCatching { CryptoManager.decrypt(it, dek, CryptoManager.aad(vaultId, entry.id.toString(), "password")) }.getOrNull()
            }
            entry to plain
        }

        // 2. Build reuse map.
        val passwordToEntries = mutableMapOf<String, MutableList<Pair<UUID, String>>>()
        for ((entry, plain) in decrypted) {
            if (plain.isNullOrEmpty()) continue
            passwordToEntries.getOrPut(plain) { mutableListOf() }.add(entry.id to entry.name)
        }
        val reusedPasswords = passwordToEntries.filterValues { it.size > 1 }.keys

        // 3. Build issues.
        val now = Instant.now()
        return decrypted.map { (entry, plain) ->
            val strength = plain?.let { PasswordStrength.score(it) }
            val isWeak = strength?.let { it < PasswordStrength.AUDIT_THRESHOLD } ?: false
            val isReused = plain != null && reusedPasswords.contains(plain)
            val reusedWith = if (plain != null) {
                passwordToEntries[plain]?.filter { it.first != entry.id } ?: emptyList()
            } else emptyList()

            val rotationDate = rotationDates[entry.id] ?: entry.createdAt
            val daysSince = ChronoUnit.DAYS.between(rotationDate, now).toInt()
            val isOutdated = daysSince > OUTDATED_DAYS

            PasswordIssue(
                entryId = entry.id, entryName = entry.name, username = entry.username,
                strength = strength, isWeak = isWeak, isReused = isReused, isOutdated = isOutdated,
                daysSinceRotation = daysSince, reusedWith = reusedWith,
            )
        }.sortedWith(compareByDescending<PasswordIssue> { it.hasAnyIssue }.thenBy { it.entryName.lowercase() })
    }
}
