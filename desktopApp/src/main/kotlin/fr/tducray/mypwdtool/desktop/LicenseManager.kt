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

    companion object {
        // LIVE MODE (regenerated 2026-09-16 with the production API key, after the product/store
        // came out of Lemon Squeezy's own review — the prior test-mode URL charged only fake
        // cards). Created via a one-off POST /v1/checkouts call (redirect_url can't be set from
        // the dashboard UI at all, confirmed via Lemon Squeezy's own docs and an open feature
        // request for exactly this — it's an API-only field on the Checkout resource, which
        // itself has no update/PATCH endpoint, only create/retrieve/list — so a new checkout
        // resource id is minted every time these options need to change, not edited in place).
        // This URL has no expires_at and is freely reusable by any number of customers, so a
        // single one-time API call is enough per revision — no server component needed to keep
        // making them.
        //
        // Deliberately does NOT set confirmation_title/confirmation_message/
        // confirmation_button_text at the checkout level (tried 2026-09-15, reverted) — those are
        // left blank so the product's own dashboard-configured "Confirmation modal" (Products ->
        // this product -> Confirmation modal) shows through instead. Preferred over the API-set
        // per-checkout text: it's editable without minting a new checkout resource each time, and
        // critically, the "you can close this tab" instruction needs to be visible in the SAME
        // message shown alongside the Continue button, readable BEFORE clicking it — not
        // something that appears only after, which browsers don't allow a page to react to
        // anyway (see the redirect_url comment above — no page-side signal exists for "the app
        // opened successfully").
        const val CHECKOUT_URL = "https://mypwdtool.lemonsqueezy.com/checkout/custom/0bf4b1b6-f42a-4daa-96ec-4283334da221?signature=9fc6b36d4028c79ecd47614738fedf6655ec634a65370490488ec95909a2d7fa"
    }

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
