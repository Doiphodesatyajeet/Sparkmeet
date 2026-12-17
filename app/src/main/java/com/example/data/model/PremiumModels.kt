package com.example.data.model

import androidx.annotation.Keep

object BillingConstants {
    const val PREMIUM_PRODUCT_ID = "sparkmeet_premium"

    // Legacy product IDs preserved for existing subscribers during purchase restoration.
    val RESTORABLE_PRODUCT_IDS: Set<String> = setOf(
        PREMIUM_PRODUCT_ID,
        "monthly",
        "premiumyearly",
        "spark_premium_monthly",
        "spark_premium_yearly",
        "spark_plus_monthly",
        "spark_gold_monthly",
        "spark_platinum_monthly",
        "plus",
        "gold",
        "platinum",
        "premium_monthly",
        "premium_yearly"
    )
}

@Keep
enum class PremiumPlanDuration(
    val billingPeriodIso: String,
    val title: String,
    val subtitle: String,
    val fallbackPriceDisplay: String,
    val fallbackPeriodLabel: String,
    val badgeText: String? = null
) {
    MONTHLY(
        billingPeriodIso = "P1M",
        title = "Monthly",
        subtitle = "1 Month Access",
        fallbackPriceDisplay = "₹149",
        fallbackPeriodLabel = "/month"
    ),
    QUARTERLY(
        billingPeriodIso = "P3M",
        title = "Quarterly",
        subtitle = "3 Months Access",
        fallbackPriceDisplay = "₹299",
        fallbackPeriodLabel = "/3 months",
        badgeText = "POPULAR"
    ),
    YEARLY(
        billingPeriodIso = "P1Y",
        title = "Yearly",
        subtitle = "12 Months Access",
        fallbackPriceDisplay = "₹799",
        fallbackPeriodLabel = "/year",
        badgeText = "BEST VALUE"
    )
}

@Keep
data class PremiumPlanOption(
    val plan: PremiumPlanDuration,
    val productId: String = BillingConstants.PREMIUM_PRODUCT_ID,
    val basePlanId: String? = null,
    val offerToken: String? = null,
    val formattedPrice: String = plan.fallbackPriceDisplay,
    val billingPeriodLabel: String = plan.fallbackPeriodLabel
) {
    val isPlayStoreOfferAvailable: Boolean
        get() = !offerToken.isNullOrBlank()
}

@Keep
data class PremiumEntitlementState(
    val userId: String = "",
    val isPremiumFlag: Boolean = false,
    val premiumStatusFlag: Boolean = false,
    val premiumType: String = "",
    val premiumExpiryDateMs: Long = 0L,
    val isLoaded: Boolean = false
) {
    fun isActiveAt(nowMs: Long = System.currentTimeMillis()): Boolean =
        PremiumEntitlementEvaluator.hasActivePremiumAccess(
            isPremiumFlag = isPremiumFlag,
            premiumStatusFlag = premiumStatusFlag,
            premiumExpiryDateMs = premiumExpiryDateMs,
            nowMs = nowMs
        )

    val isActive: Boolean
        get() = isActiveAt(System.currentTimeMillis())

    val isExpired: Boolean
        get() = (isPremiumFlag || premiumStatusFlag) &&
            premiumExpiryDateMs > 0L &&
            premiumExpiryDateMs <= System.currentTimeMillis()
}

object PremiumEntitlementEvaluator {
    /**
     * Evaluates server-verified Premium entitlement.
     * Fails closed whenever expiry is missing/zero or already elapsed.
     */
    fun hasActivePremiumAccess(
        isPremiumFlag: Boolean,
        premiumStatusFlag: Boolean,
        premiumExpiryDateMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (!isPremiumFlag && !premiumStatusFlag) return false
        if (premiumExpiryDateMs <= 0L) return false
        return premiumExpiryDateMs > nowMs
    }
}

sealed class PurchaseFlowState {
    data object Idle : PurchaseFlowState()
    data object Processing : PurchaseFlowState()
    data class Pending(val message: String) : PurchaseFlowState()
    data class Success(val message: String) : PurchaseFlowState()
    data class Error(val message: String) : PurchaseFlowState()
}

/**
 * Public-only Profile Visitor record for Matang Connect Premium.
 * Intentionally excludes email, phone number, birth date, FCM tokens, and private fields.
 */
@Keep
data class ProfileVisitor(
    val visitorId: String = "",
    val targetUserId: String = "",
    val visitorName: String = "",
    val visitorUsername: String = "",
    val visitorPhotoUrl: String = "",
    val visitedAt: Long = 0L
) {
    val displayName: String
        get() = visitorName.ifBlank { visitorUsername.removePrefix("@") }.ifBlank { "Matang Connect Member" }
}

/**
 * Public-only Who Liked Me record for Matang Connect Premium.
 * Intentionally excludes email, phone number, birth date, FCM tokens, and private fields.
 */
@Keep
data class ProfileLike(
    val likerId: String = "",
    val targetUserId: String = "",
    val likerName: String = "",
    val likerUsername: String = "",
    val likerPhotoUrl: String = "",
    val likerCity: String = "",
    val createdAt: Long = 0L
) {
    val displayName: String
        get() = likerName.ifBlank { likerUsername.removePrefix("@") }.ifBlank { "Matang Connect Member" }
}
