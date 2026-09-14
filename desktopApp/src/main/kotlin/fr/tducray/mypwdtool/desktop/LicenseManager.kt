package fr.tducray.mypwdtool.desktop

import fr.tducray.mypwdtool.sync.SyncStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Orchestrates [LemonSqueezyLicenseClient] against [SyncStore]'s persisted license fields — the
 * desktop counterpart to Android's `BillingManager` (`canCreateGroup()`/`isSyncPurchased` in
 * MainActivity.kt). One instance per unlocked vault session (constructed alongside `syncStore`/
 * `syncManager` in `VaultScreen`), since the entitlement lives in the vault's own settings table.
 */
class LicenseManager(private val syncStore: SyncStore) {

    private val client = LemonSqueezyLicenseClient()

    private val _isPurchased = MutableStateFlow(syncStore.isSyncPurchased)
    val isPurchased: StateFlow<Boolean> = _isPurchased

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage

    /** Activates [licenseKey] against this device ([deviceName] becomes the activation's label in
     * Lemon Squeezy's own dashboard). On success, persists the key and the returned instance id
     * so future launches can [revalidate] without asking the user to paste it again. */
    suspend fun activate(licenseKey: String, deviceName: String) {
        val trimmedKey = licenseKey.trim()
        if (trimmedKey.isEmpty()) {
            _errorMessage.value = "Enter a license key"
            return
        }
        _isBusy.value = true
        _errorMessage.value = null
        try {
            val response = client.activate(trimmedKey, deviceName)
            if (response.activated && response.licenseKey?.status != "expired" && response.licenseKey?.status != "disabled") {
                syncStore.licenseKey = trimmedKey
                syncStore.licenseInstanceId = response.instance?.id
                syncStore.isSyncPurchased = true
                _isPurchased.value = true
            } else {
                _errorMessage.value = response.error ?: "Activation failed"
            }
        } catch (e: Exception) {
            _errorMessage.value = e.message ?: e.javaClass.simpleName
        } finally {
            _isBusy.value = false
        }
    }

    /** Re-verifies the previously-activated key's status against Lemon Squeezy — same "don't
     * cache forever" discipline as Android's Play Billing fix (2026-09-12): must be called on
     * every app resume and before allowing group creation, not just once after activation, so a
     * cancelled/expired subscription actually revokes the ability to create a group. A network
     * failure deliberately does NOT flip [isPurchased] to false — an offline device shouldn't lose
     * its entitlement just because it can't currently reach Lemon Squeezy. */
    suspend fun revalidate() {
        val key = syncStore.licenseKey
        if (key == null) {
            syncStore.isSyncPurchased = false
            _isPurchased.value = false
            return
        }
        try {
            val response = client.validate(key, syncStore.licenseInstanceId)
            val active = response.valid && response.licenseKey?.status == "active"
            syncStore.isSyncPurchased = active
            _isPurchased.value = active
        } catch (e: Exception) {
            println("[License] revalidate failed (keeping last known state): ${e.message}")
        }
    }
}
