package fr.tducray.mypwdtool.desktop

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.UUID

/** Registry-level record — deliberately a *different* id from the vault's own internal
 * `VaultDatabase.vaultId` (used for sync/crypto AAD scoping), matching Swift's own
 * `VaultRecord`/in-file `vault_id` split exactly: this id only identifies a row in the registry
 * list, generated before the vault file (and its own internal id) even exists yet. */
@Serializable
data class VaultRecord(
    val id: String,
    val name: String,
    val filename: String,
    val createdAt: String,
    val lastActiveAt: String? = null,
    /** Whether this vault had sync peers the last time it was left — recorded at switch-away
     * time (see [VaultRegistry.activateVault]) since a non-active vault's sync config can't be
     * read without unlocking it. Drives the "hasn't synced in a while" indicator. */
    val hasPairedDevices: Boolean = false,
) {
    /** True for the original single-vault-era file — matches Swift's `isDefault`. */
    val isDefault: Boolean get() = filename == VaultRegistry.LEGACY_DEFAULT_FILENAME
}

/**
 * JVM/desktop port of Swift's Models/VaultRegistry.swift: manages the list of vault database
 * files and tracks which one is active. Persisted as a small JSON file next to the vault files
 * themselves (`~/.mypwdtool/vault_registry.json`) — the desktop analogue of Swift's UserDefaults
 * / Android's SharedPreferences, since there's no platform key-value store to lean on generically
 * here. Each vault is a separate SQLite file under the same directory, matching the "one file per
 * vault" model on every other platform. Sync is naturally scoped per-vault already — `SyncStore`
 * reads/writes settings inside whichever `VaultDatabase` instance it's given — so switching the
 * active vault switches its sync configuration for free, no separate per-vault sync registry
 * needed.
 */
object VaultRegistry {
    const val LEGACY_DEFAULT_FILENAME = "vault.sqlite"

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    val directory: Path by lazy {
        java.nio.file.Paths.get(System.getProperty("user.home"), ".mypwdtool").also { Files.createDirectories(it) }
    }

    private val registryFile: Path by lazy { directory.resolve("vault_registry.json") }

    private data class State(val vaults: List<VaultRecord>, val activeVaultId: String?)

    @Serializable
    private data class StateJson(val vaults: List<VaultRecord> = emptyList(), val activeVaultId: String? = null)

    private fun loadState(): State {
        if (!Files.exists(registryFile)) return State(emptyList(), null)
        val parsed = runCatching { json.decodeFromString<StateJson>(Files.readString(registryFile)) }
            .getOrDefault(StateJson())
        return State(parsed.vaults, parsed.activeVaultId)
    }

    private fun saveState(state: State) {
        Files.writeString(registryFile, json.encodeToString(StateJson.serializer(), StateJson(state.vaults, state.activeVaultId)))
    }

    fun loadVaults(): List<VaultRecord> = loadState().vaults

    fun activeVaultId(): String? = loadState().activeVaultId

    fun activeVault(): VaultRecord? {
        val state = loadState()
        return state.vaults.firstOrNull { it.id == state.activeVaultId } ?: state.vaults.firstOrNull()
    }

    /** Registers the pre-existing single-vault-era "vault.sqlite" as "Personal" — matches
     * Swift's `migrateDefaultVaultIfNeeded()`. Safe to call on every launch: no-ops once any
     * vault is already registered, whether that's this legacy one or a fresh install's very
     * first vault. */
    fun migrateDefaultVaultIfNeeded() {
        if (loadVaults().isNotEmpty()) return
        val now = Instant.now().toString()
        val record = VaultRecord(
            id = UUID.randomUUID().toString(),
            name = "Personal",
            filename = LEGACY_DEFAULT_FILENAME,
            createdAt = now,
            lastActiveAt = now,
        )
        saveState(State(listOf(record), record.id))
    }

    fun createVault(name: String): VaultRecord {
        val state = loadState()
        val now = Instant.now().toString()
        val record = VaultRecord(
            id = UUID.randomUUID().toString(),
            name = name,
            filename = sanitizedFilename(name, state.vaults),
            createdAt = now,
            lastActiveAt = now,
        )
        saveState(state.copy(vaults = state.vaults + record))
        return record
    }

    fun renameVault(vault: VaultRecord, newName: String) {
        val state = loadState()
        saveState(state.copy(vaults = state.vaults.map { if (it.id == vault.id) it.copy(name = newName) else it }))
    }

    /** Switches the active vault. Caller is responsible for closing the current DB and
     * opening/unlocking the new one — same division of responsibility as Swift's own
     * `activateVault`. Stamps `lastActiveAt` on both the vault being left and the one being
     * switched into, matching Swift's own reasoning (see its doc comment) for why leaving one
     * blank would make it look falsely stale the instant it stops being active.
     * [leavingHasPairedDevices] is recorded on the vault being left (see [VaultRecord]). */
    fun activateVault(vault: VaultRecord, leavingHasPairedDevices: Boolean) {
        val state = loadState()
        val now = Instant.now().toString()
        val updated = state.vaults.map {
            when (it.id) {
                state.activeVaultId -> it.copy(lastActiveAt = now, hasPairedDevices = leavingHasPairedDevices)
                vault.id -> it.copy(lastActiveAt = now)
                else -> it
            }
        }
        saveState(State(updated, vault.id))
    }

    /** IDs of non-active vaults that have paired devices but haven't been active in
     * [staleAfterDays] days — matches Swift's `vaultsNeedingSyncAttention`. */
    fun staleVaultIds(vaults: List<VaultRecord>, activeId: String?, staleAfterDays: Long = 7): Set<String> {
        val cutoff = Instant.now().minusSeconds(staleAfterDays * 24 * 3600)
        return vaults.filter { v ->
            v.id != activeId && v.hasPairedDevices &&
                Instant.parse(v.lastActiveAt ?: v.createdAt).isBefore(cutoff)
        }.map { it.id }.toSet()
    }

    class CannotDeleteLastVaultException :
        Exception("Cannot delete the last vault. Create another vault first.")

    /** Deletes a vault's database file and its registry entry. The last remaining vault can't be
     * deleted — matches Swift's own restriction. Unlike Swift, this never attempts to notify a
     * sync group's peers before deleting: Kotlin's `SyncStore` needs the vault's DEK to read its
     * (encrypted-at-rest) sync config at all, which isn't available for a non-active vault that
     * was never unlocked this session — so a vault being deleted while still part of a sync group
     * simply leaves its peers with a stale entry, same as Swift's own "force delete" fallback,
     * without the softer "leave the group first" path Swift offers when the DEK happens to be
     * available. Callers should say as much in their confirmation UI. */
    fun deleteVault(vault: VaultRecord) {
        val state = loadState()
        if (state.vaults.size <= 1) throw CannotDeleteLastVaultException()
        val remaining = state.vaults.filter { it.id != vault.id }
        val newActiveId = if (state.activeVaultId == vault.id) remaining.firstOrNull()?.id else state.activeVaultId
        saveState(State(remaining, newActiveId))

        // Read the vault's own internal id (distinct from the registry id above — see
        // VaultRecord's doc comment) so callers can clear any biometric/session state keyed by
        // it before the file disappears. Best-effort: a vault that was never actually set up
        // (isV1Schema false) has no internal id and nothing to clear.
        val path = directory.resolve(vault.filename)
        // SQLite may have left -wal/-shm sidecar files; delete those too.
        for (suffix in listOf("", "-wal", "-shm", "-journal")) {
            Files.deleteIfExists(directory.resolve(vault.filename + suffix))
        }
        Files.deleteIfExists(path)
    }

    private fun sanitizedFilename(name: String, existing: List<VaultRecord>): String {
        val base = name.lowercase().map { if (it.isLetterOrDigit()) it else '_' }.joinToString("").trim('_')
        val safe = base.ifEmpty { "vault" }
        val existingNames = existing.map { it.filename }.toSet()
        var candidate = "$safe.sqlite"
        var suffix = 2
        while (existingNames.contains(candidate)) {
            candidate = "${safe}_$suffix.sqlite"
            suffix++
        }
        return candidate
    }
}
