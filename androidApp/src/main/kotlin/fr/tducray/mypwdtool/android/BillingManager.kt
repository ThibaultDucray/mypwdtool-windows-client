package fr.tducray.mypwdtool.android

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Thin Play Billing wrapper — the "production" flavor's counterpart to Swift's `StoreManager`
 * (`Services/StoreManager.swift`). Only ever constructed/connected on the production flavor; the
 * "beta" flavor's free tester-only group creation (see `canCreateGroup()` in MainActivity.kt) has
 * no purchase flow at all and never touches this class.
 *
 * Unlike StoreKit's `Transaction.currentEntitlements` async sequence, Play Billing has no
 * always-current in-memory entitlement snapshot to read synchronously — [SyncStore.isSyncPurchased]
 * is the cached, synchronously-readable mirror of whatever this class last confirmed via
 * [queryExistingPurchases]/[handlePurchase], exactly the role `StoreManager.isSyncPurchased`
 * (a `@Published var`, but still just a cached mirror of the last `updateEntitlement()` call)
 * plays on the Swift side.
 */
class BillingManager(
    context: Context,
    private val onEntitlementChanged: (Boolean) -> Unit,
) : PurchasesUpdatedListener {

    companion object {
        /** Matches the naming convention of Swift's `StoreManager.syncYearlyID` — Play Console
         * subscription IDs are scoped per-app, so reusing the exact same string as the App Store
         * product is fine (no collision) and keeps cross-platform docs/screenshots consistent. */
        const val SYNC_YEARLY_SUBSCRIPTION_ID = "fr.tducray.mypwdtool.subscription.yearly"
    }

    private val _productDetails = MutableStateFlow<ProductDetails?>(null)
    val productDetails: StateFlow<ProductDetails?> = _productDetails

    private val _isPurchasing = MutableStateFlow(false)
    val isPurchasing: StateFlow<Boolean> = _isPurchasing

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage

    private val client = BillingClient.newBuilder(context)
        .setListener(this)
        // v8.0.0 requires explicitly declaring pending-purchase support for one-time products
        // even though this app only ever sells the sync subscription — omitting this throws
        // IllegalArgumentException("Pending purchases for one-time products must be supported.")
        // at PendingPurchasesParams.Builder.build(), crashing on every launch. No real one-time
        // products exist, so this is a no-op declaration, not an actual feature being added.
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .build()

    fun startConnection() {
        client.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    queryProductDetails()
                    queryExistingPurchases()
                } else {
                    println("[Billing] setup failed: ${result.debugMessage}")
                }
            }

            override fun onBillingServiceDisconnected() {
                println("[Billing] service disconnected")
            }
        })
    }

    fun endConnection() = client.endConnection()

    private fun queryProductDetails() {
        val product = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(SYNC_YEARLY_SUBSCRIPTION_ID)
            .setProductType(BillingClient.ProductType.SUBS)
            .build()
        val params = QueryProductDetailsParams.newBuilder().setProductList(listOf(product)).build()
        // v8 changed the second callback param from a plain List<ProductDetails> (v7) to a
        // QueryProductDetailsResult wrapper (also exposing unfetchedProductList for diagnosing
        // a not-yet-created/misspelled product id) — confirmed by the v7->v8 bump breaking the
        // direct .firstOrNull() call this used to be.
        client.queryProductDetailsAsync(params) { result, productDetailsResult ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                _productDetails.value = productDetailsResult.productDetailsList.firstOrNull()
            } else {
                println("[Billing] queryProductDetails failed: ${result.debugMessage}")
            }
        }
    }

    /** Launches the Play purchase sheet. No-op (with a logged reason) if product details haven't
     * loaded yet — mirrors Swift's `purchase()` guarding on `syncProduct` being non-nil. */
    fun launchPurchaseFlow(activity: Activity) {
        val details = _productDetails.value
        if (details == null) {
            println("[Billing] launchPurchaseFlow called before product details loaded")
            return
        }
        val offerToken = details.subscriptionOfferDetails?.firstOrNull()?.offerToken
        if (offerToken == null) {
            println("[Billing] no subscription offer token available")
            return
        }
        _errorMessage.value = null
        val productDetailsParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details)
            .setOfferToken(offerToken)
            .build()
        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productDetailsParams))
            .build()
        val result = client.launchBillingFlow(activity, flowParams)
        if (result.responseCode != BillingClient.BillingResponseCode.OK) {
            _errorMessage.value = result.debugMessage
        }
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: MutableList<Purchase>?) {
        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> purchases?.forEach { handlePurchase(it) }
            BillingClient.BillingResponseCode.USER_CANCELED -> println("[Billing] purchase cancelled by user")
            else -> {
                println("[Billing] onPurchasesUpdated: ${result.debugMessage}")
                _errorMessage.value = result.debugMessage
            }
        }
    }

    /** Restores/refreshes entitlement from Play's own purchase records — called on every billing
     * connection (app launch) so a reinstall or a second device on the same Play account picks up
     * an existing subscription without the user doing anything, matching Swift's `restore()`. */
    fun queryExistingPurchases() {
        val params = QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build()
        client.queryPurchasesAsync(params) { result, purchases ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                println("[Billing] queryPurchasesAsync failed: ${result.debugMessage}")
                return@queryPurchasesAsync
            }
            // Logged unconditionally (not just on failure) so a live "why is the paywall not
            // showing after unsubscribing" report can be root-caused from actual Play data
            // instead of guessed at — e.g. distinguishing "Play still reports this PURCHASED
            // because auto-renew-off hasn't reached period end yet" (expected, same as any real
            // subscription) from "Play already dropped it but the app isn't reacting" (a bug).
            println(
                "[Billing] queryPurchasesAsync: ${purchases.size} purchase(s): " +
                    purchases.joinToString { "products=${it.products} state=${it.purchaseState} acknowledged=${it.isAcknowledged} autoRenewing=${it.isAutoRenewing}" },
            )
            val active = purchases.any {
                it.products.contains(SYNC_YEARLY_SUBSCRIPTION_ID) && it.purchaseState == Purchase.PurchaseState.PURCHASED
            }
            purchases.forEach { if (it.purchaseState == Purchase.PurchaseState.PURCHASED) handlePurchase(it) }
            if (!active) onEntitlementChanged(false)
        }
    }

    private fun handlePurchase(purchase: Purchase) {
        if (purchase.purchaseState != Purchase.PurchaseState.PURCHASED) return
        if (!purchase.products.contains(SYNC_YEARLY_SUBSCRIPTION_ID)) return
        if (!purchase.isAcknowledged) {
            val ackParams = AcknowledgePurchaseParams.newBuilder().setPurchaseToken(purchase.purchaseToken).build()
            client.acknowledgePurchase(ackParams) { ackResult ->
                if (ackResult.responseCode == BillingClient.BillingResponseCode.OK) {
                    println("[Billing] purchase acknowledged: ${purchase.orderId}")
                } else {
                    println("[Billing] acknowledgePurchase failed: ${ackResult.debugMessage}")
                }
            }
        }
        _isPurchasing.value = false
        onEntitlementChanged(true)
    }
}
