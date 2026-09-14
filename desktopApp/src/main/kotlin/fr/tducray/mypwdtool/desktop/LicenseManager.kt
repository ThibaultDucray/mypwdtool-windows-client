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
        // TEST MODE — created via a one-off POST /v1/checkouts call (redirect_url can't be set
        // from the dashboard UI at all, confirmed via Lemon Squeezy's own docs and an open
        // feature request for exactly this — it's an API-only field on the Checkout resource,
        // which itself has no update/PATCH endpoint, only create/retrieve/list — so a new
        // checkout resource id is minted every time these options need to change, not edited in
        // place). This URL has no expires_at and is freely reusable by any number of customers,
        // so a single one-time API call is enough per revision — no server component needed to
        // keep making them. MUST be regenerated (same API call, live-mode key) before shipping to
        // real customers — this one only charges Lemon Squeezy's test-mode fake cards.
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
        const val CHECKOUT_URL = "https://mypwdtool.lemonsqueezy.com/checkout/custom/d198e529-7594-44b2-9d32-e8673271a248?signature=f696e6c1ef96e708eb6e2078bc860dcfa6f0d0391bf8c4db897720058bf20042"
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
            // TEMPORARY diagnostic logging (2026-09-15) — a real checkout's OS URI handoff
            // delivered the key correctly (confirmed via SingleInstanceGuard's own logging) but
            // the app never showed the license as activated; this call's actual result was never
            // logged, so there was no way to tell whether Lemon Squeezy accepted or rejected it.
            println("[License] activate response: activated=${response.activated} error=${response.error} status=${response.licenseKey?.status} instanceId=${response.instance?.id}")
            if (response.activated && response.licenseKey?.status != "expired" && response.licenseKey?.status != "disabled") {
                syncStore.licenseKey = trimmedKey
                syncStore.licenseInstanceId = response.instance?.id
                syncStore.isSyncPurchased = true
                _isPurchased.value = true
            } else {
                _errorMessage.value = response.error ?: "Activation failed"
            }
        } catch (e: Exception) {
            println("[License] activate threw: ${e.javaClass.simpleName}: ${e.message}")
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
