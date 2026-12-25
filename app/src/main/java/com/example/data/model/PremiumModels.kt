package com.example.data.model

import androidx.annotation.Keep

import java.util.Locale

object BillingConstants {
    const val PREMIUM_PRODUCT_ID = "sparkmeet_premium"
    const val UNAVAILABLE_PRICE_LABEL = "Price unavailable"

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
        fallbackPriceDisplay = "₹207",
        fallbackPeriodLabel = "/month"
    ),
    QUARTERLY(
        billingPeriodIso = "P3M",
        title = "Quarterly",
        subtitle = "3 Months Access",
        fallbackPriceDisplay = "₹415",
        fallbackPeriodLabel = "/3 months",
        badgeText = "POPULAR"
    ),
    YEARLY(
        billingPeriodIso = "P1Y",
        title = "Yearly",
        subtitle = "12 Months Access",
        fallbackPriceDisplay = "₹1,109",
        fallbackPeriodLabel = "/year",
        badgeText = "BEST VALUE"
    );

    fun fallbackPriceForCountry(countryCode: String? = Locale.getDefault().country): String? =
        if (countryCode.equals("IN", ignoreCase = true)) fallbackPriceDisplay else null
}

@Keep
data class PremiumPlanOption(
    val plan: PremiumPlanDuration,
    val productId: String = BillingConstants.PREMIUM_PRODUCT_ID,
    val basePlanId: String? = null,
    val offerToken: String? = null,
    val formattedPrice: String = plan.fallbackPriceDisplay,
    val billingPeriodLabel: String = plan.fallbackPeriodLabel,
    val isPriceUnavailable: Boolean = false
) {
    val isPlayStoreOfferAvailable: Boolean
        get() = !offerToken.isNullOrBlank()

    val hasDisplayablePrice: Boolean
        get() = !isPriceUnavailable &&
            formattedPrice.isNotBlank() &&
            formattedPrice != BillingConstants.UNAVAILABLE_PRICE_LABEL
}

@Keep
enum class AdEntitlementState {
    UNRESOLVED,
    FREE,
    PREMIUM
}

@Keep
enum class EntitlementResolutionState {
    UNKNOWN,
    LOADING,
    RESOLVED_FREE,
    RESOLVED_PREMIUM,
    ERROR
}

@Keep
data class PremiumEntitlementState(
    val userId: String = "",
    val isPremiumFlag: Boolean = false,
    val premiumStatusFlag: Boolean = false,
    val premiumType: String = "",
    val premiumExpiryDateMs: Long = 0L,
    val isLoaded: Boolean = false,
    val verificationError: Boolean = false,
    val isFromCache: Boolean = false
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
 * Public-only Profile Visitor record for SparkMeet Premium.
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
        get() = visitorName.ifBlank { visitorUsername.removePrefix("@") }.ifBlank { "SparkMeet Member" }
}

/**
 * Public-only Who Liked Me record for SparkMeet Premium.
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
        get() = likerName.ifBlank { likerUsername.removePrefix("@") }.ifBlank { "SparkMeet Member" }
}

object MonetizationLimits {
    const val FREE_DAILY_MESSAGE_LIMIT = 20
    const val FREE_DAILY_SWIPE_LIMIT = 50
    const val REWARD_AD_BONUS_AMOUNT = 5
}

@Keep
enum class RewardedAdPurpose(val apiValue: String) {
    MESSAGES("MESSAGES"),
    SWIPES("SWIPES"),
    SPOTLIGHT("SPOTLIGHT")
}

@Keep
enum class LimitPopupTrigger {
    CHAT,
    SWIPE
}

@Keep
data class QuotaStatus(
    val isPremium: Boolean = false,
    val premiumExpiryDateMs: Long = 0L,
    val dailyMessagesLimit: Int = MonetizationLimits.FREE_DAILY_MESSAGE_LIMIT,
    val dailyMessagesSentCount: Int = 0,
    val bonusMessagesCount: Int = 0,
    val remainingMessages: Int = MonetizationLimits.FREE_DAILY_MESSAGE_LIMIT,
    val dailySwipesLimit: Int = MonetizationLimits.FREE_DAILY_SWIPE_LIMIT,
    val dailySwipesCount: Int = 0,
    val dailyLikesCount: Int = 0,
    val bonusSwipesCount: Int = 0,
    val remainingSwipes: Int = MonetizationLimits.FREE_DAILY_SWIPE_LIMIT,
    val spotlightUntilMs: Long = 0L,
    val isLoaded: Boolean = false
) {
    val isChatExhausted: Boolean
        get() = !isPremium && remainingMessages <= 0

    val isSwipeExhausted: Boolean
        get() = !isPremium && remainingSwipes <= 0

    val isSpotlightActive: Boolean
        get() = spotlightUntilMs > System.currentTimeMillis()
}

@Keep
data class SwipeActionResult(
    val isMutual: Boolean = false,
    val matchId: String = "",
    val isPremium: Boolean = false,
    val dailySwipesLimit: Int = MonetizationLimits.FREE_DAILY_SWIPE_LIMIT,
    val dailySwipesCount: Int = 0,
    val dailyLikesCount: Int = 0,
    val bonusSwipesCount: Int = 0,
    val remainingSwipes: Int = MonetizationLimits.FREE_DAILY_SWIPE_LIMIT,
    val duplicate: Boolean = false,
    val alreadyLiked: Boolean = false,
    val alreadyPending: Boolean = false,
    val alreadyConnected: Boolean = false,
    val acceptedIncoming: Boolean = false
)

@Keep
data class SendMessageSecureResult(
    val messageId: String = "",
    val conversationId: String = "",
    val isPremium: Boolean = false,
    val dailyMessagesLimit: Int = MonetizationLimits.FREE_DAILY_MESSAGE_LIMIT,
    val dailyMessagesSentCount: Int = 0,
    val bonusMessagesCount: Int = 0,
    val remainingMessages: Int = MonetizationLimits.FREE_DAILY_MESSAGE_LIMIT,
    val duplicate: Boolean = false
)

@Keep
data class RewardedAdSessionResult(
    val sessionId: String = "",
    val userId: String = "",
    val purpose: RewardedAdPurpose = RewardedAdPurpose.SWIPES,
    val status: String = "",
    val rewardAmount: Int = MonetizationLimits.REWARD_AD_BONUS_AMOUNT,
    val expiresAtMs: Long = 0L,
    val boostEndTimeMs: Long = 0L,
    val isBoostActive: Boolean = false,
    val quotaStatus: QuotaStatus? = null
)

class QuotaExhaustedException(
    val trigger: LimitPopupTrigger,
    message: String,
    val quotaStatus: QuotaStatus? = null
) : IllegalStateException(message)

class RewardVerificationPendingException(
    val sessionId: String,
    message: String = "Reward is still awaiting server-side AdMob verification."
) : IllegalStateException(message)

sealed class RewardedVerificationState {
    data object Idle : RewardedVerificationState()
    data object AdLoadingOrShowing : RewardedVerificationState()
    data class Verifying(
        val sessionId: String,
        val purpose: RewardedAdPurpose
    ) : RewardedVerificationState()
    data class PendingRetry(
        val sessionId: String,
        val purpose: RewardedAdPurpose,
        val message: String,
        val isAutoRechecking: Boolean = false
    ) : RewardedVerificationState()
    data class Failed(
        val sessionId: String?,
        val purpose: RewardedAdPurpose,
        val message: String,
        val canRecheckSession: Boolean = false
    ) : RewardedVerificationState()
}

@Keep
enum class PremiumThemeStyle(
    val label: String,
    val subtitle: String,
    val isPremiumOnly: Boolean
) {
    OBSIDIAN_GOLD("Obsidian & Gold", "Signature SparkMeet black & gold", false),
    IMPERIAL_EMERALD("Obsidian Emerald", "Deep obsidian paired with emerald & gold", true),
    ROYAL_BURGUNDY("Velvet Burgundy", "Imperial burgundy trim & warm gold", true),
    MIDNIGHT_SAPPHIRE("Midnight Sapphire", "Sapphire blue luster with champagne gold", true);

    companion object {
        fun fromString(value: String?): PremiumThemeStyle =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: OBSIDIAN_GOLD
    }
}

@Keep
enum class PremiumAvatarFrame(
    val label: String,
    val subtitle: String,
    val isPremiumOnly: Boolean
) {
    CLASSIC_GOLD("Classic Ring", "Standard SparkMeet border", false),
    SOVEREIGN_HALO("Sovereign Halo", "Radiant double-tone Royal Gold halo", true),
    CROWN_CREST("Crown Crest", "VIP triple-gold luminous ring", true),
    CHAMPAGNE_DOUBLE("Champagne Crest", "Champagne gold luxury double frame", true);

    companion object {
        fun fromString(value: String?): PremiumAvatarFrame =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: CLASSIC_GOLD
    }
}

@Keep
enum class PremiumProfileDecoration(
    val label: String,
    val subtitle: String,
    val isPremiumOnly: Boolean
) {
    STANDARD("Standard", "Classic matte profile presentation", false),
    GOLDEN_AURA("Golden Aura", "Champagne-gold ambient card border", true),
    FILIGREE_CREST("Royal Crest", "VIP Crown emblem & gold trim", true);

    companion object {
        fun fromString(value: String?): PremiumProfileDecoration =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: STANDARD
    }
}

@Keep
data class EffectivePremiumCustomization(
    val themeStyle: PremiumThemeStyle = PremiumThemeStyle.OBSIDIAN_GOLD,
    val avatarFrame: PremiumAvatarFrame = PremiumAvatarFrame.CLASSIC_GOLD,
    val profileDecoration: PremiumProfileDecoration = PremiumProfileDecoration.STANDARD
)

object PremiumCustomizationResolver {
    fun resolve(
        selectedTheme: PremiumThemeStyle,
        selectedFrame: PremiumAvatarFrame,
        selectedDecoration: PremiumProfileDecoration,
        isPremiumActive: Boolean
    ): EffectivePremiumCustomization {
        if (!isPremiumActive) {
            return EffectivePremiumCustomization()
        }
        return EffectivePremiumCustomization(
            themeStyle = selectedTheme,
            avatarFrame = selectedFrame,
            profileDecoration = selectedDecoration
        )
    }
}
