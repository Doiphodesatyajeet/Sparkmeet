package com.example

import android.app.Activity
import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.Purchase
import com.example.ads.AdEntitlementStatus
import com.example.ads.AdMobManager
import com.example.billing.BillingGateway
import com.example.billing.BillingLaunchOutcome
import com.example.billing.PlayBillingCoordinator
import com.example.billing.PlayPurchaseRecord
import com.example.billing.SubscriptionVerificationResult
import com.example.billing.SubscriptionVerifier
import com.example.data.model.AdEntitlementState
import com.example.data.model.BillingConstants
import com.example.data.model.EntitlementResolutionState
import com.example.data.model.PremiumAvatarFrame
import com.example.data.model.PremiumCustomizationResolver
import com.example.data.model.PremiumEntitlementState
import com.example.data.model.PremiumPlanDuration
import com.example.data.model.PremiumPlanOption
import com.example.data.model.PremiumProfileDecoration
import com.example.data.model.PremiumThemeStyle
import com.example.data.model.ProfileLike
import com.example.data.model.ProfileVisitor
import com.example.data.model.PurchaseFlowState
import com.example.data.model.QuotaStatus
import com.example.data.model.UserProfile
import com.example.data.preferences.ThemePreferenceManager
import com.example.ui.screens.ChatScreen
import com.example.ui.screens.ProfileScreen
import com.example.ui.screens.ProfileVisitorsScreen
import com.example.ui.screens.UserProfileDetailScreen
import com.example.ui.screens.WhoLikedMeScreen
import com.example.ui.theme.SparkMeetTheme
import com.example.ui.viewmodel.PremiumViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class PremiumCompletenessTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private class StubBillingGateway : BillingGateway {
        private val _events = MutableStateFlow<Pair<Int, List<PlayPurchaseRecord>>?>(null)
        override val purchasesEvents: StateFlow<Pair<Int, List<PlayPurchaseRecord>>?> = _events

        override suspend fun ensureConnected(): Boolean = true

        override suspend fun fetchSubscriptionOffers(): List<PremiumPlanOption> =
            PlayBillingCoordinator.defaultPlanOptions(countryCode = "IN")

        override suspend fun queryActiveSubscriptions(): Pair<Int, List<PlayPurchaseRecord>> =
            BillingClient.BillingResponseCode.OK to emptyList()

        override suspend fun launchSubscriptionPurchase(
            activity: Activity,
            plan: PremiumPlanDuration,
            obfuscatedUserId: String
        ): BillingLaunchOutcome = BillingLaunchOutcome.Launched

        override suspend fun acknowledgeIfNeeded(purchaseToken: String): Boolean = true

        override fun endConnection() {}
    }

    private class CountingVerifier : SubscriptionVerifier {
        var calls = 0
        override suspend fun verifyAndActivatePurchase(
            purchaseToken: String,
            packageName: String
        ): Result<SubscriptionVerificationResult> {
            calls++
            return Result.success(
                SubscriptionVerificationResult(
                    isActive = true,
                    productId = BillingConstants.PREMIUM_PRODUCT_ID,
                    subscriptionType = "MATANG_PREMIUM",
                    expiryTimeMs = System.currentTimeMillis() + 86_400_000L
                )
            )
        }
    }

    @Test
    fun billingCoordinator_cancelledAndFailedPurchases_neverVerifyOrGrantPremium() = runBlocking {
        val gateway = StubBillingGateway()
        val verifier = CountingVerifier()
        var activationCallbacks = 0
        val coordinator = PlayBillingCoordinator(
            packageName = "com.aistudio.sparkmeet.app",
            gateway = gateway,
            verifier = verifier,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            onEntitlementUpdated = { activationCallbacks++ },
            onVerifiedSubscriptionActivated = { activationCallbacks++ }
        )

        coordinator.handlePurchasesUpdate(
            BillingClient.BillingResponseCode.USER_CANCELED,
            emptyList()
        )
        assertTrue(coordinator.purchaseState.value is PurchaseFlowState.Idle)
        assertEquals(0, verifier.calls)
        assertEquals(0, activationCallbacks)

        coordinator.handlePurchasesUpdate(
            BillingClient.BillingResponseCode.ERROR,
            listOf(
                PlayPurchaseRecord(
                    purchaseToken = "tok_failed_1234567890",
                    productIds = listOf(BillingConstants.PREMIUM_PRODUCT_ID),
                    purchaseState = Purchase.PurchaseState.UNSPECIFIED_STATE,
                    isAcknowledged = false
                )
            )
        )
        assertTrue(coordinator.purchaseState.value is PurchaseFlowState.Error)
        assertEquals(0, verifier.calls)
        assertEquals(0, activationCallbacks)
    }

    @Test
    fun whoLikedMeScreen_showsLoadingInsteadOfGateWhileEntitlementLoading() {
        val sampleLikes = listOf(
            ProfileLike(
                likerId = "l_secret",
                targetUserId = "me",
                likerName = "Hidden Admirer",
                createdAt = System.currentTimeMillis()
            )
        )

        composeTestRule.setContent {
            SparkMeetTheme(isPremiumActive = false) {
                WhoLikedMeScreen(
                    isPremiumActive = false,
                    isPremiumExpired = false,
                    likes = sampleLikes,
                    onBack = {},
                    onOpenUserDetail = {},
                    onUpgradeClick = {},
                    onRestoreClick = {},
                    isEntitlementLoading = true
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("who_liked_me_entitlement_loading").assertIsDisplayed()
        composeTestRule.onNodeWithTag("premium_feature_gate").assertDoesNotExist()
        composeTestRule.onNodeWithTag("like_item_l_secret").assertDoesNotExist()
    }

    @Test
    fun profileVisitorsScreen_showsLoadingInsteadOfGateWhileEntitlementLoading() {
        val sampleVisitors = listOf(
            ProfileVisitor(
                visitorId = "v_secret",
                targetUserId = "me",
                visitorName = "Hidden Visitor",
                visitedAt = System.currentTimeMillis()
            )
        )

        composeTestRule.setContent {
            SparkMeetTheme(isPremiumActive = false) {
                ProfileVisitorsScreen(
                    isPremiumActive = false,
                    isPremiumExpired = false,
                    visitors = sampleVisitors,
                    onBack = {},
                    onOpenUserDetail = {},
                    onUpgradeClick = {},
                    onRestoreClick = {},
                    isEntitlementLoading = true
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("profile_visitors_entitlement_loading").assertIsDisplayed()
        composeTestRule.onNodeWithTag("premium_feature_gate").assertDoesNotExist()
        composeTestRule.onNodeWithTag("visitor_item_v_secret").assertDoesNotExist()
    }

    @Test
    fun profileScreen_hidesVipBadgeWhenAuthoritativePremiumIsFalse() {
        val stalePremiumSelf = UserProfile(
            userId = "u_self",
            name = "Aarav",
            username = "aarav",
            city = "Pune",
            isPremium = true,
            premiumStatus = true
        )

        composeTestRule.setContent {
            SparkMeetTheme(isPremiumActive = false) {
                ProfileScreen(
                    currentUser = stalePremiumSelf,
                    friendsCount = 2,
                    onEditProfile = {},
                    onOpenSettings = {},
                    isPremiumActive = false
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("spark_premium_badge_chip").assertDoesNotExist()
    }

    @Test
    fun userProfileDetailScreen_usesAuthoritativeSelfPremiumAndHidesStaleBadge() {
        val stalePremiumSelf = UserProfile(
            userId = "u_self",
            name = "Aarav",
            username = "aarav",
            city = "Pune",
            isPremium = true,
            premiumStatus = true
        )

        composeTestRule.setContent {
            SparkMeetTheme(isPremiumActive = false) {
                UserProfileDetailScreen(
                    userId = "u_self",
                    currentUser = stalePremiumSelf,
                    loadUser = { stalePremiumSelf },
                    isConnected = false,
                    isRequestSent = false,
                    incomingRequest = null,
                    onBack = {},
                    onSendRequest = {},
                    onAcceptRequest = {},
                    onCancelRequest = {},
                    onRemoveFriend = {},
                    onOpenChat = {},
                    onBlockUser = {},
                    onReportUser = { _, _, _ -> },
                    isCurrentUserPremium = false
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodesWithText("Aarav").onFirst().assertIsDisplayed()
        composeTestRule.onNodeWithTag("spark_premium_badge_chip").assertDoesNotExist()
    }

    @Test
    fun chatScreen_hidesVipBadgeForFreePartnerAndShowsForPremiumPartner() {
        val me = UserProfile(userId = "u_self", name = "Aarav")
        val freePartner = UserProfile(userId = "u_partner", name = "Meera", isPremium = false)
        var partner by mutableStateOf(freePartner)

        composeTestRule.setContent {
            SparkMeetTheme(isPremiumActive = false) {
                ChatScreen(
                    partnerId = "u_partner",
                    currentUser = me,
                    partner = partner,
                    messages = emptyList(),
                    isPartnerTyping = false,
                    isSendingMedia = false,
                    onOpenChat = {},
                    onCloseChat = {},
                    onBack = {},
                    onOpenPartnerProfile = {},
                    onSendText = {},
                    onSendImage = {},
                    onTypingChanged = {},
                    onUnsendMessage = {},
                    onDeleteForMe = {},
                    onBlockUser = {},
                    onReportUser = { _, _ -> }
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("spark_premium_badge_chip").assertDoesNotExist()

        composeTestRule.runOnIdle {
            partner = freePartner.copy(isPremium = true, premiumStatus = true)
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("spark_premium_badge_chip", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun vipCustomization_persistsAcrossManagerRestartPerUserAndIsolatesAccounts() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager1 = ThemePreferenceManager(context)

        manager1.setPremiumThemeStyle(PremiumThemeStyle.IMPERIAL_EMERALD, uid = "user_alpha")
        manager1.setPremiumAvatarFrame(PremiumAvatarFrame.SOVEREIGN_HALO, uid = "user_alpha")
        manager1.setPremiumProfileDecoration(PremiumProfileDecoration.FILIGREE_CREST, uid = "user_alpha")

        val restartedManager = ThemePreferenceManager(context)
        assertEquals(PremiumThemeStyle.IMPERIAL_EMERALD, restartedManager.observePremiumThemeStyle("user_alpha").first())
        assertEquals(PremiumAvatarFrame.SOVEREIGN_HALO, restartedManager.observePremiumAvatarFrame("user_alpha").first())
        assertEquals(PremiumProfileDecoration.FILIGREE_CREST, restartedManager.observePremiumProfileDecoration("user_alpha").first())

        assertEquals(PremiumThemeStyle.OBSIDIAN_GOLD, restartedManager.observePremiumThemeStyle("user_beta").first())
        assertEquals(PremiumAvatarFrame.CLASSIC_GOLD, restartedManager.observePremiumAvatarFrame("user_beta").first())
        assertEquals(PremiumProfileDecoration.STANDARD, restartedManager.observePremiumProfileDecoration("user_beta").first())

        assertEquals(PremiumThemeStyle.OBSIDIAN_GOLD, restartedManager.observePremiumThemeStyle("").first())
        assertEquals(PremiumAvatarFrame.CLASSIC_GOLD, restartedManager.observePremiumAvatarFrame("").first())
        assertEquals(PremiumProfileDecoration.STANDARD, restartedManager.observePremiumProfileDecoration("").first())

        val reverted = PremiumCustomizationResolver.resolve(
            selectedTheme = restartedManager.observePremiumThemeStyle("user_alpha").first(),
            selectedFrame = restartedManager.observePremiumAvatarFrame("user_alpha").first(),
            selectedDecoration = restartedManager.observePremiumProfileDecoration("user_alpha").first(),
            isPremiumActive = false
        )
        assertEquals(PremiumThemeStyle.OBSIDIAN_GOLD, reverted.themeStyle)
        assertEquals(PremiumAvatarFrame.CLASSIC_GOLD, reverted.avatarFrame)
        assertEquals(PremiumProfileDecoration.STANDARD, reverted.profileDecoration)
    }

    @Test
    fun premiumViewModel_andAdMobManager_syncRestartRevocationAndRestoreFreeAdsCleanly() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = PremiumViewModel(app)
        val adMobManager = AdMobManager.getInstance(app)
        val previousAdStatus = adMobManager.currentEntitlementStatus()
        val futureExpiry = System.currentTimeMillis() + 3_600_000L

        try {
            assertEquals(EntitlementResolutionState.UNKNOWN, vm.entitlementResolutionState.value)
            assertEquals(AdEntitlementState.UNRESOLVED, vm.adEntitlementState.value)
            adMobManager.updateEntitlementStatus(AdEntitlementStatus.UNRESOLVED)
            assertFalse(adMobManager.isAdLoadingAllowed())

            vm.seedStateForTesting(
                uid = "u_sync",
                entitlement = PremiumEntitlementState(
                    userId = "u_sync",
                    isPremiumFlag = true,
                    premiumStatusFlag = true,
                    premiumType = "MONTHLY",
                    premiumExpiryDateMs = futureExpiry,
                    isLoaded = true,
                    isFromCache = false
                ),
                quotaStatus = QuotaStatus(
                    isPremium = true,
                    premiumExpiryDateMs = futureExpiry,
                    remainingSwipes = -1,
                    remainingMessages = -1,
                    isLoaded = true
                )
            )
            assertEquals(EntitlementResolutionState.RESOLVED_PREMIUM, vm.entitlementResolutionState.value)
            assertEquals(AdEntitlementState.PREMIUM, vm.adEntitlementState.value)
            adMobManager.updateEntitlementStatus(AdEntitlementStatus.PREMIUM)
            assertTrue(adMobManager.isPremiumAdFree())
            assertFalse(adMobManager.isAdLoadingAllowed())

            vm.applyServerRefreshedEntitlement(
                PremiumEntitlementState(
                    userId = "u_sync",
                    isPremiumFlag = false,
                    premiumStatusFlag = false,
                    premiumExpiryDateMs = System.currentTimeMillis() - 5_000L,
                    isLoaded = true,
                    verificationError = false,
                    isFromCache = false
                )
            )
            assertFalse(vm.isPremiumActiveFlow.value)
            assertFalse(vm.quotaStatus.value.isPremium)
            assertEquals(EntitlementResolutionState.RESOLVED_FREE, vm.entitlementResolutionState.value)
            assertEquals(AdEntitlementState.FREE, vm.adEntitlementState.value)

            adMobManager.updateEntitlementStatus(AdEntitlementStatus.FREE)
            assertFalse(adMobManager.isPremiumAdFree())
            assertTrue(adMobManager.isAdLoadingAllowed())
        } finally {
            adMobManager.updateEntitlementStatus(previousAdStatus)
        }
    }
}
