package com.example.billing

import android.app.Activity
import android.content.Context
import android.util.Log
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.android.billingclient.api.acknowledgePurchase
import com.android.billingclient.api.queryProductDetails
import com.android.billingclient.api.queryPurchasesAsync
import com.example.data.model.BillingConstants
import com.example.data.model.PremiumPlanDuration
import com.example.data.model.PremiumPlanOption
import com.example.data.model.PurchaseFlowState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

data class SubscriptionVerificationResult(
    val isActive: Boolean,
    val productId: String = "",
    val subscriptionType: String = "",
    val expiryTimeMs: Long = 0L,
    val message: String = ""
)

interface SubscriptionVerifier {
    suspend fun verifyAndActivatePurchase(
        purchaseToken: String,
        packageName: String
    ): Result<SubscriptionVerificationResult>
}

data class PlayPurchaseRecord(
    val purchaseToken: String,
    val productIds: List<String>,
    val purchaseState: Int,
    val isAcknowledged: Boolean
)

interface BillingGateway {
    val purchasesEvents: StateFlow<Pair<Int, List<PlayPurchaseRecord>>?>
    suspend fun ensureConnected(): Boolean
    suspend fun fetchSubscriptionOffers(): List<PremiumPlanOption>
    suspend fun queryActiveSubscriptions(): Pair<Int, List<PlayPurchaseRecord>>
    suspend fun launchSubscriptionPurchase(
        activity: Activity,
        plan: PremiumPlanDuration,
        obfuscatedUserId: String
    ): BillingLaunchOutcome
    suspend fun acknowledgeIfNeeded(purchaseToken: String): Boolean
    fun endConnection()
}

sealed class BillingLaunchOutcome {
    data object Launched : BillingLaunchOutcome()
    data class Unavailable(val reason: String) : BillingLaunchOutcome()
}

/**
 * Coordinates Google Play Billing Library v8.0.0 purchases and restoration against
 * server-side verification (`verifyAndActivateSubscription`). Never grants Premium locally.
 */
class PlayBillingCoordinator(
    private val packageName: String,
    private val gateway: BillingGateway,
    private val verifier: SubscriptionVerifier,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val onEntitlementUpdated: suspend () -> Unit = {},
    private val onVerifiedSubscriptionActivated: suspend (SubscriptionVerificationResult) -> Unit = {}
) {
    private val _planOptions = MutableStateFlow(defaultPlanOptions())
    val planOptions: StateFlow<List<PremiumPlanOption>> = _planOptions.asStateFlow()

    private val _purchaseState = MutableStateFlow<PurchaseFlowState>(PurchaseFlowState.Idle)
    val purchaseState: StateFlow<PurchaseFlowState> = _purchaseState.asStateFlow()

    private val _isPlayStoreReady = MutableStateFlow(false)
    val isPlayStoreReady: StateFlow<Boolean> = _isPlayStoreReady.asStateFlow()

    @Volatile
    private var activeUid: String = ""

    init {
        scope.launch {
            gateway.purchasesEvents.collect { event ->
                if (event != null) {
                    handlePurchasesUpdate(event.first, event.second)
                }
            }
        }
    }

    fun bindUser(uid: String) {
        activeUid = uid
    }

    fun clearPurchaseFeedback() {
        _purchaseState.value = PurchaseFlowState.Idle
    }

    suspend fun loadCatalog() {
        val connected = gateway.ensureConnected()
        _isPlayStoreReady.value = connected
        if (!connected) {
            _planOptions.value = defaultPlanOptions()
            return
        }
        val liveOffers = gateway.fetchSubscriptionOffers()
        if (liveOffers.isNotEmpty()) {
            _planOptions.value = liveOffers
        }
    }

    suspend fun startSubscriptionPurchase(
        activity: Activity,
        plan: PremiumPlanDuration,
        uid: String
    ) {
        if (uid.isBlank()) {
            _purchaseState.value = PurchaseFlowState.Error("Please sign in before subscribing.")
            return
        }
        activeUid = uid
        _purchaseState.value = PurchaseFlowState.Processing

        val connected = gateway.ensureConnected()
        _isPlayStoreReady.value = connected
        if (!connected) {
            _purchaseState.value = PurchaseFlowState.Error(
                "Google Play Billing is unavailable on this device. Please ensure Google Play Store is updated and signed in."
            )
            return
        }

        if (_planOptions.value.none { it.isPlayStoreOfferAvailable }) {
            loadCatalog()
        }

        when (val outcome = gateway.launchSubscriptionPurchase(activity, plan, uid)) {
            is BillingLaunchOutcome.Launched -> {
                // Result arrives asynchronously in purchasesEvents
            }
            is BillingLaunchOutcome.Unavailable -> {
                _purchaseState.value = PurchaseFlowState.Error(outcome.reason)
            }
        }
    }

    suspend fun restorePurchases(uid: String): Result<String> {
        if (uid.isBlank()) {
            val msg = "Please sign in to restore your subscription."
            _purchaseState.value = PurchaseFlowState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }
        activeUid = uid
        _purchaseState.value = PurchaseFlowState.Processing

        val connected = gateway.ensureConnected()
        _isPlayStoreReady.value = connected
        if (!connected) {
            val msg = "Could not connect to Google Play Store. Please check your connection and try again."
            _purchaseState.value = PurchaseFlowState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }

        val (responseCode, purchases) = gateway.queryActiveSubscriptions()
        if (responseCode != BillingClient.BillingResponseCode.OK) {
            val msg = "Unable to query Google Play purchases (code $responseCode)."
            _purchaseState.value = PurchaseFlowState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }

        val matchingPurchases = purchases.filter { purchase ->
            purchase.productIds.any { it in BillingConstants.RESTORABLE_PRODUCT_IDS }
        }

        if (matchingPurchases.isEmpty()) {
            onEntitlementUpdated()
            val msg = "No active Play Store subscription found for SparkMeet."
            _purchaseState.value = PurchaseFlowState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }

        if (matchingPurchases.all { it.purchaseState == Purchase.PurchaseState.PENDING }) {
            val msg = "Your subscription payment is pending confirmation from Google Play."
            _purchaseState.value = PurchaseFlowState.Pending(msg)
            return Result.success(msg)
        }

        var verifiedCount = 0
        var bestVerified: SubscriptionVerificationResult? = null
        var lastError: String? = null
        val purchasedItems = matchingPurchases.filter { it.purchaseState == Purchase.PurchaseState.PURCHASED }

        for (purchase in purchasedItems) {
            val verifyResult = verifier.verifyAndActivatePurchase(
                purchaseToken = purchase.purchaseToken,
                packageName = packageName
            )
            verifyResult.fold(
                onSuccess = { verified ->
                    if (verified.isActive && (verified.expiryTimeMs <= 0L || verified.expiryTimeMs > System.currentTimeMillis())) {
                        if (!purchase.isAcknowledged) {
                            gateway.acknowledgeIfNeeded(purchase.purchaseToken)
                        }
                        verifiedCount += 1
                        if (bestVerified == null || verified.expiryTimeMs > bestVerified!!.expiryTimeMs) {
                            bestVerified = verified
                        }
                    } else {
                        lastError = "Subscription has expired or is no longer active."
                    }
                },
                onFailure = { err ->
                    lastError = err.message ?: "Subscription could not be verified."
                }
            )
        }

        if (verifiedCount > 0 && bestVerified != null) {
            onVerifiedSubscriptionActivated(bestVerified!!)
        }
        onEntitlementUpdated()

        return if (verifiedCount > 0) {
            val msg = "SparkMeet Premium restored successfully!"
            _purchaseState.value = PurchaseFlowState.Success(msg)
            Result.success(msg)
        } else {
            val msg = lastError ?: "No active non-expired subscription was found to restore."
            _purchaseState.value = PurchaseFlowState.Error(msg)
            Result.failure(IllegalStateException(msg))
        }
    }

    internal suspend fun handlePurchasesUpdate(
        responseCode: Int,
        purchases: List<PlayPurchaseRecord>
    ) {
        when (responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                if (purchases.isEmpty()) {
                    _purchaseState.value = PurchaseFlowState.Idle
                    return
                }
                for (purchase in purchases) {
                    when (purchase.purchaseState) {
                        Purchase.PurchaseState.PENDING -> {
                            _purchaseState.value = PurchaseFlowState.Pending(
                                "Payment is pending confirmation. SparkMeet Premium will activate automatically once payment clears."
                            )
                        }
                        Purchase.PurchaseState.PURCHASED -> {
                            _purchaseState.value = PurchaseFlowState.Processing
                            val result = verifier.verifyAndActivatePurchase(
                                purchaseToken = purchase.purchaseToken,
                                packageName = packageName
                            )
                            result.fold(
                                onSuccess = { verified ->
                                    if (verified.isActive) {
                                        onVerifiedSubscriptionActivated(verified)
                                        if (!purchase.isAcknowledged) {
                                            gateway.acknowledgeIfNeeded(purchase.purchaseToken)
                                        }
                                        onEntitlementUpdated()
                                        _purchaseState.value = PurchaseFlowState.Success(
                                            "Welcome to SparkMeet Premium!"
                                        )
                                    } else {
                                        _purchaseState.value = PurchaseFlowState.Error(
                                            verified.message.ifBlank { "Subscription verification did not return an active entitlement." }
                                        )
                                    }
                                },
                                onFailure = { err ->
                                    _purchaseState.value = PurchaseFlowState.Error(
                                        err.message ?: "Could not verify your purchase with the server. Please tap Restore Purchases."
                                    )
                                }
                            )
                        }
                        else -> {
                            _purchaseState.value = PurchaseFlowState.Idle
                        }
                    }
                }
            }
            BillingClient.BillingResponseCode.USER_CANCELED -> {
                _purchaseState.value = PurchaseFlowState.Idle
            }
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> {
                if (activeUid.isNotBlank()) {
                    restorePurchases(activeUid)
                } else {
                    _purchaseState.value = PurchaseFlowState.Error("You already own this subscription. Please restore purchases.")
                }
            }
            else -> {
                _purchaseState.value = PurchaseFlowState.Error(
                    "Google Play Billing could not complete the request (code $responseCode)."
                )
            }
        }
    }

    fun release() {
        gateway.endConnection()
    }

    companion object {
        fun defaultPlanOptions(
            countryCode: String? = java.util.Locale.getDefault().country
        ): List<PremiumPlanOption> {
            val indiaFallback = countryCode.equals("IN", ignoreCase = true)
            return PremiumPlanDuration.entries.map { plan ->
                PremiumPlanOption(
                    plan = plan,
                    formattedPrice = if (indiaFallback) {
                        plan.fallbackPriceDisplay
                    } else {
                        BillingConstants.UNAVAILABLE_PRICE_LABEL
                    },
                    billingPeriodLabel = if (indiaFallback) plan.fallbackPeriodLabel else "",
                    isPriceUnavailable = !indiaFallback
                )
            }
        }

        /**
         * Maps Play Store `ProductDetails` for "sparkmeet_premium" to Monthly/Quarterly/Yearly
         * options purely by Play Billing ISO-8601 billingPeriod (`P1M`, `P3M`, `P1Y`) without
         * hardcoding unverified Base Plan IDs.
         */
        fun mapOffersFromProductDetails(
            productDetails: ProductDetails?,
            countryCode: String? = java.util.Locale.getDefault().country
        ): List<PremiumPlanOption> {
            if (productDetails == null) return defaultPlanOptions(countryCode)
            val offers = productDetails.subscriptionOfferDetails.orEmpty()
            val indiaFallback = countryCode.equals("IN", ignoreCase = true)
            return PremiumPlanDuration.entries.map { plan ->
                val matchingOffer = selectOfferForBillingPeriod(offers, plan.billingPeriodIso)
                val matchingPhase = matchingOffer?.pricingPhases?.pricingPhaseList?.firstOrNull {
                    it.billingPeriod.equals(plan.billingPeriodIso, ignoreCase = true)
                } ?: matchingOffer?.pricingPhases?.pricingPhaseList?.lastOrNull()
                val livePrice = matchingPhase?.formattedPrice?.takeIf { it.isNotBlank() }

                PremiumPlanOption(
                    plan = plan,
                    productId = productDetails.productId,
                    basePlanId = matchingOffer?.basePlanId,
                    offerToken = matchingOffer?.offerToken,
                    formattedPrice = when {
                        livePrice != null -> livePrice
                        indiaFallback -> plan.fallbackPriceDisplay
                        else -> BillingConstants.UNAVAILABLE_PRICE_LABEL
                    },
                    billingPeriodLabel = if (livePrice != null || indiaFallback) plan.fallbackPeriodLabel else "",
                    isPriceUnavailable = livePrice == null && !indiaFallback
                )
            }
        }

        private fun selectOfferForBillingPeriod(
            offers: List<ProductDetails.SubscriptionOfferDetails>,
            targetBillingPeriod: String
        ): ProductDetails.SubscriptionOfferDetails? {
            val candidates = offers.filter { offer ->
                offer.pricingPhases.pricingPhaseList.any {
                    it.billingPeriod.equals(targetBillingPeriod, ignoreCase = true)
                }
            }
            // Prefer plain base plan offer (offerId == null) if available
            return candidates.firstOrNull { it.offerId.isNullOrBlank() } ?: candidates.firstOrNull()
        }
    }
}

class PlayBillingClientBackend(
    context: Context
) : BillingGateway {

    companion object {
        private const val TAG = "PlayBillingBackend"
    }

    private val appContext = context.applicationContext
    private val _purchasesEvents = MutableStateFlow<Pair<Int, List<PlayPurchaseRecord>>?>(null)
    override val purchasesEvents: StateFlow<Pair<Int, List<PlayPurchaseRecord>>?> = _purchasesEvents.asStateFlow()

    @Volatile
    private var cachedProductDetails: ProductDetails? = null

    private val purchasesUpdatedListener = PurchasesUpdatedListener { billingResult, purchases ->
        val records = purchases.orEmpty().map { it.toRecord() }
        _purchasesEvents.value = billingResult.responseCode to records
    }

    private val billingClient: BillingClient by lazy {
        BillingClient.newBuilder(appContext)
            .setListener(purchasesUpdatedListener)
            .enablePendingPurchases(
                PendingPurchasesParams.newBuilder()
                    .enableOneTimeProducts()
                    .enablePrepaidPlans()
                    .build()
            )
            .build()
    }

    override suspend fun ensureConnected(): Boolean {
        if (billingClient.isReady) return true
        return suspendCancellableCoroutine { cont ->
            try {
                billingClient.startConnection(object : BillingClientStateListener {
                    override fun onBillingSetupFinished(billingResult: BillingResult) {
                        if (cont.isActive) {
                            cont.resume(billingResult.responseCode == BillingClient.BillingResponseCode.OK)
                        }
                    }

                    override fun onBillingServiceDisconnected() {
                        if (cont.isActive) {
                            cont.resume(false)
                        }
                    }
                })
            } catch (e: Exception) {
                Log.w(TAG, "Billing startConnection failed: ${e.message}")
                if (cont.isActive) cont.resume(false)
            }
        }
    }

    override suspend fun fetchSubscriptionOffers(): List<PremiumPlanOption> {
        return withContext(Dispatchers.IO) {
            try {
                val productList = listOf(
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(BillingConstants.PREMIUM_PRODUCT_ID)
                        .setProductType(BillingClient.ProductType.SUBS)
                        .build()
                )
                val params = QueryProductDetailsParams.newBuilder()
                    .setProductList(productList)
                    .build()
                val result = billingClient.queryProductDetails(params)
                if (result.billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                    val details = result.productDetailsList?.firstOrNull {
                        it.productId == BillingConstants.PREMIUM_PRODUCT_ID
                    }
                    cachedProductDetails = details
                    PlayBillingCoordinator.mapOffersFromProductDetails(details)
                } else {
                    Log.w(TAG, "queryProductDetails failed: ${result.billingResult.debugMessage}")
                    PlayBillingCoordinator.defaultPlanOptions()
                }
            } catch (e: Exception) {
                Log.w(TAG, "fetchSubscriptionOffers error: ${e.message}")
                PlayBillingCoordinator.defaultPlanOptions()
            }
        }
    }

    override suspend fun queryActiveSubscriptions(): Pair<Int, List<PlayPurchaseRecord>> {
        return withContext(Dispatchers.IO) {
            try {
                val params = QueryPurchasesParams.newBuilder()
                    .setProductType(BillingClient.ProductType.SUBS)
                    .build()
                val result = billingClient.queryPurchasesAsync(params)
                result.billingResult.responseCode to result.purchasesList.map { it.toRecord() }
            } catch (e: Exception) {
                Log.w(TAG, "queryActiveSubscriptions error: ${e.message}")
                BillingClient.BillingResponseCode.ERROR to emptyList()
            }
        }
    }

    override suspend fun launchSubscriptionPurchase(
        activity: Activity,
        plan: PremiumPlanDuration,
        obfuscatedUserId: String
    ): BillingLaunchOutcome {
        var details = cachedProductDetails
        if (details == null) {
            fetchSubscriptionOffers()
            details = cachedProductDetails
        }
        val productDetails = details ?: return BillingLaunchOutcome.Unavailable(
            "Subscription product '${BillingConstants.PREMIUM_PRODUCT_ID}' is not yet available from Google Play Console."
        )
        val matchedOption = PlayBillingCoordinator.mapOffersFromProductDetails(productDetails)
            .firstOrNull { it.plan == plan }
        val offerToken = matchedOption?.offerToken
            ?: return BillingLaunchOutcome.Unavailable(
                "The ${plan.title} base plan for '${BillingConstants.PREMIUM_PRODUCT_ID}' is not yet configured in Google Play Console."
            )

        val productParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(productDetails)
            .setOfferToken(offerToken)
            .build()
        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productParams))
            .setObfuscatedAccountId(obfuscatedUserId)
            .build()

        val result = withContext(Dispatchers.Main.immediate) {
            billingClient.launchBillingFlow(activity, flowParams)
        }
        return if (result.responseCode == BillingClient.BillingResponseCode.OK) {
            BillingLaunchOutcome.Launched
        } else {
            BillingLaunchOutcome.Unavailable(
                result.debugMessage.ifBlank { "Unable to launch Google Play checkout (code ${result.responseCode})." }
            )
        }
    }

    override suspend fun acknowledgeIfNeeded(purchaseToken: String): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val params = AcknowledgePurchaseParams.newBuilder()
                    .setPurchaseToken(purchaseToken)
                    .build()
                val result = billingClient.acknowledgePurchase(params)
                result.responseCode == BillingClient.BillingResponseCode.OK
            } catch (e: Exception) {
                Log.w(TAG, "acknowledgePurchase error: ${e.message}")
                false
            }
        }
    }

    override fun endConnection() {
        try {
            if (billingClient.isReady) {
                billingClient.endConnection()
            }
        } catch (_: Exception) {}
    }

    private fun Purchase.toRecord(): PlayPurchaseRecord = PlayPurchaseRecord(
        purchaseToken = purchaseToken,
        productIds = products,
        purchaseState = purchaseState,
        isAcknowledged = isAcknowledged
    )
}
