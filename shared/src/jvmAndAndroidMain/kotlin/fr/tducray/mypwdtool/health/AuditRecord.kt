package fr.tducray.mypwdtool.health

import java.time.Instant
import java.util.UUID

/**
 * Port of `Models/AuditRecord.swift` — one row in the `password_audit` DB table. Produced by a
 * full audit pass ([AuditEngine.buildPasswordIssues]) and read back for the per-entry health
 * badge and the Password Health screen.
 */
data class AuditRecord(
    val entryId: UUID,
    val isWeak: Boolean,
    val isReused: Boolean,
    val isOutdated: Boolean,
    val strengthRaw: Int?,
    val daysSinceRotation: Int?,
    val reuseCount: Int,
    val reusedEntryIds: List<UUID>,
    val reusedEntryNames: List<String>,
    val auditedAt: Instant,
    val hibpBreachCount: Int? = null,
    val hibpCheckedAt: Instant? = null,
) {
    val strength: PasswordStrength? get() = strengthRaw?.let { PasswordStrength.fromRawValue(it) }
    val isBreached: Boolean get() = (hibpBreachCount ?: 0) > 0
    val hasAnyIssue: Boolean get() = isWeak || isReused || isOutdated || isBreached
    val reusedWith: List<Pair<UUID, String>> get() = reusedEntryIds.zip(reusedEntryNames)
}

/** In-memory audit result for one entry — mirrors [AuditRecord] but built fresh from decrypted
 * data, before it's persisted. Port of Swift's `PasswordIssue`. */
data class PasswordIssue(
    val entryId: UUID,
    val entryName: String,
    val username: String?,
    val strength: PasswordStrength?,
    val isWeak: Boolean,
    val isReused: Boolean,
    val isOutdated: Boolean,
    val daysSinceRotation: Int?,
    val reusedWith: List<Pair<UUID, String>>,
    val hibpBreachCount: Int? = null,
    val hibpCheckedAt: Instant? = null,
) {
    val isBreached: Boolean get() = (hibpBreachCount ?: 0) > 0
    val hasAnyIssue: Boolean get() = isWeak || isReused || isOutdated || isBreached
}
