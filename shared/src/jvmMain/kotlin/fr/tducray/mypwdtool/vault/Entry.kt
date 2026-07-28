package fr.tducray.mypwdtool.vault

import java.time.Instant
import java.util.UUID

/**
 * Port of `Models/Entry.swift`'s `EntryType` and `Entry`. Includes every field the Swift schema
 * has — even ones v1 of this client's UI won't expose yet (TOTP, passkey) — deliberately: this
 * entry travels through the same relay/sync payload as the Apple clients, and trimming fields
 * from the model would mean silently dropping data on a round trip through this client instead of
 * just not showing it. See project_windows_client_scope.md in memory for what the *UI* covers in
 * v1, which is narrower than what this data model carries.
 */
enum class EntryType(val rawValue: String) {
    LOGIN("login"),
    CARD("card");

    companion object {
        fun fromRawValue(value: String): EntryType =
            entries.firstOrNull { it.rawValue == value } ?: LOGIN
    }
}

data class Entry(
    val id: UUID = UUID.randomUUID(),
    var name: String,
    var username: String? = null,
    var websites: List<String> = emptyList(),
    var encryptedPassword: String? = null,
    var encryptedPreviousPassword: String? = null,
    var encryptedNote: String? = null,
    var encryptedCardNumber: String? = null,
    var encryptedCardExpiry: String? = null,
    var encryptedCardCVV: String? = null,
    var encryptedCardPin: String? = null,
    var encryptedTOTPSecret: String? = null,
    var passkeyRelyingPartyId: String? = null,
    var encryptedPasskeyCredentialId: String? = null,
    var encryptedPasskeyUserHandle: String? = null,
    var entryType: EntryType = EntryType.LOGIN,
    var isFavorite: Boolean = false,
    var createdAt: Instant = Instant.now(),
    var updatedAt: Instant = Instant.now(),
    /** Soft-delete marker — non-nil means "in the Bin" (see EntryTypeFilter.BIN). Syncs like any
     * other field via upsert, so all devices agree on Bin membership; actual row removal only
     * happens via the existing permanent-delete path, either the user emptying the Bin or the
     * 30-day auto-purge (see BinPurger). Matches Swift's Entry.deletedAt exactly. */
    var deletedAt: Instant? = null,
) {
    /** First non-empty URL — mirrors the Swift model's `website` computed property. */
    val website: String?
        get() = websites.firstOrNull { it.isNotBlank() }
}
