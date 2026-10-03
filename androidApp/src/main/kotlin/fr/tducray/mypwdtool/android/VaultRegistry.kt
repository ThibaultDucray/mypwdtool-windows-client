package fr.tducray.mypwdtool.android

import android.content.Context
import fr.tducray.mypwdtool.vault.VaultDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.UUID

/** Registry-level record — deliberately a *different* id from the vault's own internal
 * `VaultDatabase.vaultId` (used for sync/crypto AAD scoping), matching Swift's own
 * `VaultRecord`/in-file `vault_id` split exactly: this id only identifies a row in the registry
 * list, generated before the vault file (and its own internal id) even exists yet. */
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
 * Android port of Swift's Models/VaultRegistry.swift: manages the list of vault database files
 * and tracks which one is active. Persisted in SharedPreferences (the Android analogue of
 * Swift's UserDefaults) as plain JSON via `org.json` (already built into the platform — no new
 * dependency needed just for this); each vault is a separate SQLite file under
 * `Context.getDatabasePath(filename)`, matching the "one file per vault" model on every other
 * platform. Sync is naturally scoped per-vault already — `SyncStore` reads/writes settings
 * inside whichever `VaultDatabase` instance it's given — so switching the active vault switches
 * its sync configuration for free, no separate per-vault sync registry needed.
 */
object VaultRegistry {
    const val LEGACY_DEFAULT_FILENAME = "vault.db"

    private const val PREFS_NAME = "vault_registry"
    private const val VAULTS_KEY = "vaults"
    private const val ACTIVE_ID_KEY = "active_vault_id"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun VaultRecord.toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("filename", filename)
        put("createdAt", createdAt)
        put("lastActiveAt", lastActiveAt)
        put("hasPairedDevices", hasPairedDevices)
    }

    private fun vaultFromJson(o: JSONObject): VaultRecord = VaultRecord(
        id = o.getString("id"),
        name = o.getString("name"),
        filename = o.getString("filename"),
        createdAt = o.getString("createdAt"),
        lastActiveAt = if (o.isNull("lastActiveAt")) null else o.optString("lastActiveAt", null),
        hasPairedDevices = o.optBoolean("hasPairedDevices", false),
    )

    fun loadVaults(context: Context): List<VaultRecord> {
        val raw = prefs(context).getString(VAULTS_KEY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { vaultFromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    fun activeVaultId(context: Context): String? = prefs(context).getString(ACTIVE_ID_KEY, null)

    fun activeVault(context: Context): VaultRecord? {
        val vaults = loadVaults(context)
        return vaults.firstOrNull { it.id == activeVaultId(context) } ?: vaults.firstOrNull()
    }

    private fun saveVaults(context: Context, vaults: List<VaultRecord>) {
        val arr = JSONArray()
        vaults.forEach { arr.put(it.toJson()) }
        prefs(context).edit().putString(VAULTS_KEY, arr.toString()).apply()
    }

    private fun setActiveVaultId(context: Context, id: String) {
        prefs(context).edit().putString(ACTIVE_ID_KEY, id).apply()
    }

    /** Registers the pre-existing single-vault-era "vault.db" as "Personal" — matches Swift's
     * `migrateDefaultVaultIfNeeded()`. Safe to call on every launch: no-ops once any vault is
     * already registered, whether that's this legacy one or a fresh install's very first vault. */
    fun migrateDefaultVaultIfNeeded(context: Context) {
        if (loadVaults(context).isNotEmpty()) return
        val now = Instant.now().toString()
        val record = VaultRecord(
            id = UUID.randomUUID().toString(),
            name = "Personal",
            filename = LEGACY_DEFAULT_FILENAME,
            createdAt = now,
            lastActiveAt = now,
        )
        saveVaults(context, listOf(record))
        setActiveVaultId(context, record.id)
    }

    fun createVault(context: Context, name: String): VaultRecord {
        val vaults = loadVaults(context)
        val now = Instant.now().toString()
        val record = VaultRecord(
            id = UUID.randomUUID().toString(),
            name = name,
            filename = sanitizedFilename(name, vaults),
            createdAt = now,
            lastActiveAt = now,
        )
        saveVaults(context, vaults + record)
        return record
    }

    fun renameVault(context: Context, vault: VaultRecord, newName: String) {
        saveVaults(context, loadVaults(context).map { if (it.id == vault.id) it.copy(name = newName) else it })
    }

    /** Switches the active vault. Caller is responsible for closing the current DB and
     * opening/unlocking the new one — same division of responsibility as Swift's own
     * `activateVault`. Stamps `lastActiveAt` on both the vault being left and the one being
     * switched into, matching Swift's own reasoning (see its doc comment) for why leaving one
     * blank would make it look falsely stale the instant it stops being active. */
    fun activateVault(context: Context, vault: VaultRecord, leavingHasPairedDevices: Boolean) {
        val now = Instant.now().toString()
        val previousId = activeVaultId(context)
        saveVaults(context, loadVaults(context).map {
            when (it.id) {
                previousId -> it.copy(lastActiveAt = now, hasPairedDevices = leavingHasPairedDevices)
                vault.id -> it.copy(lastActiveAt = now)
                else -> it
            }
        })
        setActiveVaultId(context, vault.id)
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
    fun deleteVault(context: Context, vault: VaultRecord) {
        val vaults = loadVaults(context)
        if (vaults.size <= 1) throw CannotDeleteLastVaultException()
        val remaining = vaults.filter { it.id != vault.id }
        saveVaults(context, remaining)
        if (activeVaultId(context) == vault.id) {
            remaining.firstOrNull()?.let { setActiveVaultId(context, it.id) }
        }
        // Read the vault's own internal id (distinct from the registry id above — see VaultRecord's
        // doc comment) to clear its biometric key before the file disappears. Best-effort: a vault
        // that was never actually set up (isV1Schema false) has no internal id and nothing to clear.
        runCatching {
            val path = context.getDatabasePath(vault.filename).absolutePath
            VaultDatabase.open(context, path).use { db ->
                db.vaultId?.let { BiometricVaultKeyStore.clear(context, it.toString()) }
            }
        }
        context.deleteDatabase(vault.filename)
    }

    private fun sanitizedFilename(name: String, existing: List<VaultRecord>): String {
        val base = name.lowercase().map { if (it.isLetterOrDigit()) it else '_' }.joinToString("").trim('_')
        val safe = base.ifEmpty { "vault" }
        val existingNames = existing.map { it.filename }.toSet()
        var candidate = "$safe.db"
        var suffix = 2
        while (existingNames.contains(candidate)) {
            candidate = "${safe}_$suffix.db"
            suffix++
        }
        return candidate
    }
}
