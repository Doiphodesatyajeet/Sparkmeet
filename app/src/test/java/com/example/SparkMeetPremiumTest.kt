package com.example

import android.app.Activity
import android.app.Application
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.Purchase
import com.example.billing.BillingGateway
import com.example.billing.BillingLaunchOutcome
import com.example.billing.PlayBillingCoordinator
import com.example.billing.PlayPurchaseRecord
import com.example.billing.SubscriptionVerificationResult
import com.example.billing.SubscriptionVerifier
import com.example.data.model.AdEntitlementState
import com.example.data.model.BillingConstants
import com.example.data.model.LimitPopupTrigger
import com.example.data.model.PremiumAvatarFrame
import com.example.data.model.PremiumCustomizationResolver
import com.example.data.model.PremiumEntitlementEvaluator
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
import com.example.data.repository.PremiumSocialPrivacyFilter
import com.example.ui.screens.SparkMeetPremiumScreen
import com.example.ui.screens.ProfileScreen
import com.example.ui.screens.ProfileVisitorsScreen
import com.example.ui.screens.WhoLikedMeScreen
import com.example.ui.theme.SparkMeetTheme
import com.example.ui.viewmodel.PremiumViewModel
import org.robolectric.shadows.ShadowLooper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
class SparkMeetPremiumTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private class FakeBillingGateway : BillingGateway {
        private val _events = MutableStateFlow<Pair<Int, List<PlayPurchaseRecord>>?>(null)
        override val purchasesEvents: StateFlow<Pair<Int, List<PlayPurchaseRecord>>?> = _events

        var isConnected = true
        var activeSubscriptionsResponse: Pair<Int, List<PlayPurchaseRecord>> =
            BillingClient.BillingResponseCode.OK to emptyList()
        var acknowledgedTokens = mutableListOf<String>()

        override suspend fun ensureConnected(): Boolean = isConnected

        override suspend fun fetchSubscriptionOffers(): List<PremiumPlanOption> =
            PlayBillingCoordinator.defaultPlanOptions(countryCode = "IN")

        override suspend fun queryActiveSubscriptions(): Pair<Int, List<PlayPurchaseRecord>> =
            activeSubscriptionsResponse

        override suspend fun launchSubscriptionPurchase(
            activity: Activity,
            plan: PremiumPlanDuration,
            obfuscatedUserId: String
        ): BillingLaunchOutcome = BillingLaunchOutcome.Launched

        override suspend fun acknowledgeIfNeeded(purchaseToken: String): Boolean {
            acknowledgedTokens += purchaseToken
            return true
        }

        override fun endConnection() {}

        fun emitPurchases(responseCode: Int, records: List<PlayPurchaseRecord>) {
            _events.value = responseCode to records
        }
    }

    private class FakeVerifier(
        var handler: (String, String) -> Result<SubscriptionVerificationResult>
    ) : SubscriptionVerifier {
        var callCount = 0
        override suspend fun verifyAndActivatePurchase(
            purchaseToken: String,
            packageName: String
        ): Result<SubscriptionVerificationResult> {
            callCount++
            return handler(purchaseToken, packageName)
        }
    }

    @Test
    fun entitlementEvaluator_enforcesActiveFutureExpiryAndFailsClosed() {
        val now = 1_700_000_000_000L
        assertTrue(
            PremiumEntitlementEvaluator.hasActivePremiumAccess(
                isPremiumFlag = true,
                premiumStatusFlag = true,
                premiumExpiryDateMs = now + 60_000L,
                nowMs = now
            )
        )
        assertFalse(
            PremiumEntitlementEvaluator.hasActivePremiumAccess(
                isPremiumFlag = false,
                premiumStatusFlag = false,
                premiumExpiryDateMs = now + 60_000L,
                nowMs = now
            )
        )
        assertFalse(
            PremiumEntitlementEvaluator.hasActivePremiumAccess(
                isPremiumFlag = true,
                premiumStatusFlag = true,
                premiumExpiryDateMs = now - 1_000L,
                nowMs = now
            )
        )
        assertFalse(
            PremiumEntitlementEvaluator.hasActivePremiumAccess(
                isPremiumFlag = true,
                premiumStatusFlag = false,
                premiumExpiryDateMs = 0L,
                nowMs = now
            )
        )
    }

    @Test
    fun billingCoordinator_pendingPurchaseDoesNotVerifyOrGrant() = runBlocking {
        val gateway = FakeBillingGateway()
        val verifier = FakeVerifier { _, _ ->
            Result.success(SubscriptionVerificationResult(isActive = true, expiryTimeMs = Long.MAX_VALUE))
        }
        var entitlementRefreshes = 0
        val coordinator = PlayBillingCoordinator(
            packageName = "com.aistudio.sparkmeet.app",
            gateway = gateway,
            verifier = verifier,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            onEntitlementUpdated = { entitlementRefreshes++ }
        )

        coordinator.handlePurchasesUpdate(
            BillingClient.BillingResponseCode.OK,
            listOf(
                PlayPurchaseRecord(
                    purchaseToken = "tok_pending_1234567890",
                    productIds = listOf(BillingConstants.PREMIUM_PRODUCT_ID),
                    purchaseState = Purchase.PurchaseState.PENDING,
                    isAcknowledged = false
                )
            )
        )

        assertTrue(coordinator.purchaseState.value is PurchaseFlowState.Pending)
        assertEquals(0, verifier.callCount)
        assertEquals(0, gateway.acknowledgedTokens.size)
        assertEquals(0, entitlementRefreshes)
    }

    @Test
    fun billingCoordinator_purchasedVerifiesServerSideBeforeAcknowledge() = runBlocking {
        val gateway = FakeBillingGateway()
        val verifier = FakeVerifier { token, pkg ->
            assertEquals("com.aistudio.sparkmeet.app", pkg)
            Result.success(
                SubscriptionVerificationResult(
                    isActive = true,
                    productId = BillingConstants.PREMIUM_PRODUCT_ID,
                    subscriptionType = "MATANG_PREMIUM",
                    expiryTimeMs = System.currentTimeMillis() + 86_400_000L
                )
            )
        }
        var refreshed = 0
        val coordinator = PlayBillingCoordinator(
            packageName = "com.aistudio.sparkmeet.app",
            gateway = gateway,
            verifier = verifier,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            onEntitlementUpdated = { refreshed++ }
        )

        coordinator.handlePurchasesUpdate(
            BillingClient.BillingResponseCode.OK,
            listOf(
                PlayPurchaseRecord(
                    purchaseToken = "tok_active_1234567890",
                    productIds = listOf(BillingConstants.PREMIUM_PRODUCT_ID),
                    purchaseState = Purchase.PurchaseState.PURCHASED,
                    isAcknowledged = false
                )
            )
        )

        assertTrue(coordinator.purchaseState.value is PurchaseFlowState.Success)
        assertEquals(1, verifier.callCount)
        assertEquals(listOf("tok_active_1234567890"), gateway.acknowledgedTokens)
        assertEquals(1, refreshed)
    }

    @Test
    fun billingCoordinator_serverRejectionDoesNotAcknowledge() = runBlocking {
        val gateway = FakeBillingGateway()
        val verifier = FakeVerifier { _, _ ->
            Result.failure(IllegalStateException("Subscription expired on server"))
        }
        val coordinator = PlayBillingCoordinator(
            packageName = "com.aistudio.sparkmeet.app",
            gateway = gateway,
            verifier = verifier,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        )

        coordinator.handlePurchasesUpdate(
            BillingClient.BillingResponseCode.OK,
            listOf(
                PlayPurchaseRecord(
                    purchaseToken = "tok_invalid_1234567890",
                    productIds = listOf(BillingConstants.PREMIUM_PRODUCT_ID),
                    purchaseState = Purchase.PurchaseState.PURCHASED,
                    isAcknowledged = false
                )
            )
        )

        assertTrue(coordinator.purchaseState.value is PurchaseFlowState.Error)
        assertEquals(0, gateway.acknowledgedTokens.size)
    }

    @Test
    fun billingCoordinator_restoreSupportsLegacyAndNewProductsAndRejectsExpired() = runBlocking {
        val gateway = FakeBillingGateway()
        gateway.activeSubscriptionsResponse = BillingClient.BillingResponseCode.OK to listOf(
            PlayPurchaseRecord(
                purchaseToken = "tok_legacy_1234567890",
                productIds = listOf("premiumyearly"),
                purchaseState = Purchase.PurchaseState.PURCHASED,
                isAcknowledged = true
            )
        )
        val activeVerifier = FakeVerifier { _, _ ->
            Result.success(
                SubscriptionVerificationResult(
                    isActive = true,
                    productId = "premiumyearly",
                    expiryTimeMs = System.currentTimeMillis() + 86_400_000L
                )
            )
        }
        val coordinator = PlayBillingCoordinator(
            packageName = "com.aistudio.sparkmeet.app",
            gateway = gateway,
            verifier = activeVerifier,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        )

        val okRestore = coordinator.restorePurchases("user_1")
        assertTrue(okRestore.isSuccess)
        assertTrue(coordinator.purchaseState.value is PurchaseFlowState.Success)

        val expiredVerifier = FakeVerifier { _, _ ->
            Result.success(
                SubscriptionVerificationResult(
                    isActive = false,
                    productId = "premiumyearly",
                    expiryTimeMs = System.currentTimeMillis() - 10_000L
                )
            )
        }
        val expiredCoordinator = PlayBillingCoordinator(
            packageName = "com.aistudio.sparkmeet.app",
            gateway = gateway,
            verifier = expiredVerifier,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        )
        val expiredRestore = expiredCoordinator.restorePurchases("user_1")
        assertTrue(expiredRestore.isFailure)
        assertTrue(expiredCoordinator.purchaseState.value is PurchaseFlowState.Error)
    }

    @Test
    fun privacyFilter_ignoresSelfViewsEnforcesCooldownAndRemovesBlockedBannedDeleted() {
        val now = 1_700_000_000_000L
        assertFalse(
            PremiumSocialPrivacyFilter.shouldRecordVisit(
                visitorUid = "u1",
                targetUid = "u1",
                blockedIds = emptySet(),
                lastRecordedVisitMs = null,
                nowMs = now
            )
        )
        assertFalse(
            PremiumSocialPrivacyFilter.shouldRecordVisit(
                visitorUid = "u1",
                targetUid = "u2",
                blockedIds = setOf("u2"),
                lastRecordedVisitMs = null,
                nowMs = now
            )
        )
        assertFalse(
            PremiumSocialPrivacyFilter.shouldRecordVisit(
                visitorUid = "u1",
                targetUid = "u2",
                blockedIds = emptySet(),
                lastRecordedVisitMs = now - 60_000L,
                nowMs = now
            )
        )
        assertTrue(
            PremiumSocialPrivacyFilter.shouldRecordVisit(
                visitorUid = "u1",
                targetUid = "u2",
                blockedIds = emptySet(),
                lastRecordedVisitMs = now - (31 * 60 * 1000L),
                nowMs = now
            )
        )

        val rawVisitors = listOf(
            ProfileVisitor(visitorId = "me", visitorName = "Self", visitedAt = now),
            ProfileVisitor(visitorId = "blocked_user", visitorName = "Blocked", visitedAt = now - 10),
            ProfileVisitor(visitorId = "banned_user", visitorName = "Banned", visitedAt = now - 20),
            ProfileVisitor(visitorId = "deleted_user", visitorName = "Deleted", visitedAt = now - 30),
            ProfileVisitor(
                visitorId = "valid_user",
                visitorName = "Aarav",
                visitorUsername = "aarav",
                visitorPhotoUrl = "https://example.com/aarav.jpg",
                visitedAt = now - 5
            )
        )
        val publicMap = mapOf(
            "blocked_user" to UserProfile(userId = "blocked_user", name = "Blocked"),
            "banned_user" to UserProfile(userId = "banned_user", name = "Banned", isBanned = true),
            "deleted_user" to null,
            "valid_user" to UserProfile(userId = "valid_user", name = "Aarav Kamble", username = "aarav")
        )
        val filteredVisitors = PremiumSocialPrivacyFilter.filterVisitors(
            visitors = rawVisitors,
            myUid = "me",
            blockedIds = setOf("blocked_user"),
            publicProfilesById = publicMap
        )
        assertEquals(listOf("valid_user"), filteredVisitors.map { it.visitorId })

        val rawLikes = listOf(
            ProfileLike(likerId = "blocked_user", likerName = "Blocked", createdAt = now),
            ProfileLike(likerId = "valid_user", likerName = "Aarav", likerPhotoUrl = "http://insecure.example/x.jpg", createdAt = now)
        )
        val filteredLikes = PremiumSocialPrivacyFilter.filterProfileLikes(
            likes = rawLikes,
            myUid = "me",
            blockedIds = setOf("blocked_user"),
            publicProfilesById = publicMap
        )
        assertEquals(listOf("valid_user"), filteredLikes.map { it.likerId })
        assertEquals("", filteredLikes.first().likerPhotoUrl)
    }

    @Test
    fun matangPremiumScreen_displaysBrandingAndAllThreePlans() {
        composeTestRule.setContent {
            SparkMeetTheme {
                SparkMeetPremiumScreen(
                    entitlement = PremiumEntitlementState(),
                    planOptions = PlayBillingCoordinator.defaultPlanOptions(countryCode = "IN"),
                    purchaseState = PurchaseFlowState.Idle,
                    onBack = {},
                    onSubscribe = {},
                    onRestorePurchases = {},
                    onOpenVisitors = {},
                    onOpenWhoLikedMe = {},
                    onDismissFeedback = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("sparkmeet_premium_screen").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("SparkMeet Premium").assertCountEquals(2)
        composeTestRule.onAllNodesWithText("SparkMeet Premium").onFirst().assertIsDisplayed()
        composeTestRule.onNodeWithText("Profile Visitors").assertIsDisplayed()
        composeTestRule.onNodeWithText("Who Liked Me").assertIsDisplayed()
        composeTestRule.onNodeWithTag("sparkmeet_premium_list")
            .performScrollToNode(hasTestTag("premium_plan_monthly"))
        composeTestRule.onNodeWithText("₹207").assertIsDisplayed()
        composeTestRule.onNodeWithTag("sparkmeet_premium_list")
            .performScrollToNode(hasTestTag("premium_plan_quarterly"))
        composeTestRule.onNodeWithText("₹415").assertIsDisplayed()
        composeTestRule.onNodeWithTag("sparkmeet_premium_list")
            .performScrollToNode(hasTestTag("premium_plan_yearly"))
        composeTestRule.onNodeWithText("₹1,109").assertIsDisplayed()
        composeTestRule.onNodeWithTag("sparkmeet_premium_list")
            .performScrollToNode(hasTestTag("premium_subscribe_button"))
        composeTestRule.onNodeWithTag("premium_subscribe_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("sparkmeet_premium_list")
            .performScrollToNode(hasTestTag("premium_restore_button"))
        composeTestRule.onNodeWithTag("premium_restore_button").assertIsDisplayed()
    }

    @Test
    fun matangPremiumScreen_nonIndiaCatalogUnavailable_showsPriceUnavailableAndHidesInrFallback() {
        val usFallback = PlayBillingCoordinator.mapOffersFromProductDetails(
            productDetails = null,
            countryCode = "US"
        )
        assertTrue(usFallback.all { it.isPriceUnavailable && it.formattedPrice == BillingConstants.UNAVAILABLE_PRICE_LABEL })

        composeTestRule.setContent {
            SparkMeetTheme {
                SparkMeetPremiumScreen(
                    entitlement = PremiumEntitlementState(),
                    planOptions = usFallback,
                    purchaseState = PurchaseFlowState.Idle,
                    onBack = {},
                    onSubscribe = {},
                    onRestorePurchases = {},
                    onOpenVisitors = {},
                    onOpenWhoLikedMe = {},
                    onDismissFeedback = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("sparkmeet_premium_list")
            .performScrollToNode(hasTestTag("premium_plan_yearly"))
        composeTestRule.onAllNodesWithText(BillingConstants.UNAVAILABLE_PRICE_LABEL).assertCountEquals(3)
        composeTestRule.onNodeWithText("₹207").assertDoesNotExist()
        composeTestRule.onNodeWithText("₹415").assertDoesNotExist()
        composeTestRule.onNodeWithText("₹1,109").assertDoesNotExist()
        composeTestRule.onNodeWithTag("sparkmeet_premium_list")
            .performScrollToNode(hasTestTag("premium_subscribe_button"))
        composeTestRule.onNodeWithText("Subscribe via Google Play").assertIsDisplayed()
    }

    @Test
    fun profileVisitorsScreen_gatesFreeUsers() {
        val sampleVisitors = listOf(
            ProfileVisitor(
                visitorId = "v1",
                targetUserId = "me",
                visitorName = "Sneha Jadhav",
                visitorUsername = "sneha",
                visitedAt = System.currentTimeMillis() - 120_000L
            )
        )

        composeTestRule.setContent {
            SparkMeetTheme {
                ProfileVisitorsScreen(
                    isPremiumActive = false,
                    isPremiumExpired = false,
                    visitors = sampleVisitors,
                    onBack = {},
                    onOpenUserDetail = {},
                    onUpgradeClick = {},
                    onRestoreClick = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("premium_feature_gate").assertIsDisplayed()
        composeTestRule.onNodeWithTag("visitor_item_v1").assertDoesNotExist()
    }

    @Test
    fun profileVisitorsScreen_showsVisitorsForActivePremiumUsers() {
        val sampleVisitors = listOf(
            ProfileVisitor(
                visitorId = "v1",
                targetUserId = "me",
                visitorName = "Sneha Jadhav",
                visitorUsername = "sneha",
                visitedAt = System.currentTimeMillis() - 120_000L
            )
        )

        composeTestRule.setContent {
            SparkMeetTheme {
                ProfileVisitorsScreen(
                    isPremiumActive = true,
                    isPremiumExpired = false,
                    visitors = sampleVisitors,
                    onBack = {},
                    onOpenUserDetail = {},
                    onUpgradeClick = {},
                    onRestoreClick = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("visitor_item_v1").assertIsDisplayed()
        composeTestRule.onNodeWithText("Sneha Jadhav").assertIsDisplayed()
    }

    @Test
    fun whoLikedMeScreen_gatesExpiredUsers() {
        val sampleLikes = listOf(
            ProfileLike(
                likerId = "l1",
                targetUserId = "me",
                likerName = "Rohan Shinde",
                likerUsername = "rohan",
                likerCity = "Pune",
                createdAt = System.currentTimeMillis() - 60_000L
            )
        )

        composeTestRule.setContent {
            SparkMeetTheme {
                WhoLikedMeScreen(
                    isPremiumActive = false,
                    isPremiumExpired = true,
                    likes = sampleLikes,
                    onBack = {},
                    onOpenUserDetail = {},
                    onUpgradeClick = {},
                    onRestoreClick = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("premium_feature_gate").assertIsDisplayed()
        composeTestRule.onNodeWithTag("like_item_l1").assertDoesNotExist()
        composeTestRule.onNodeWithText("Renew SparkMeet Premium").assertIsDisplayed()
    }

    @Test
    fun whoLikedMeScreen_showsLikesForActivePremiumUsers() {
        val sampleLikes = listOf(
            ProfileLike(
                likerId = "l1",
                targetUserId = "me",
                likerName = "Rohan Shinde",
                likerUsername = "rohan",
                likerCity = "Pune",
                createdAt = System.currentTimeMillis() - 60_000L
            )
        )

        composeTestRule.setContent {
            SparkMeetTheme {
                WhoLikedMeScreen(
                    isPremiumActive = true,
                    isPremiumExpired = false,
                    likes = sampleLikes,
                    onBack = {},
                    onOpenUserDetail = {},
                    onUpgradeClick = {},
                    onRestoreClick = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("like_item_l1").assertIsDisplayed()
        composeTestRule.onNodeWithText("Rohan Shinde").assertIsDisplayed()
    }

    @Test
    fun profileScreen_showsSparkMeetPremiumVisitorsAndWhoLikedMeEntryPoints() {
        val user = UserProfile(
            userId = "u_me",
            name = "Priya Kamble",
            username = "priya",
            city = "Mumbai",
            onboardingCompleted = true
        )

        composeTestRule.setContent {
            SparkMeetTheme {
                ProfileScreen(
                    currentUser = user,
                    friendsCount = 4,
                    onEditProfile = {},
                    onOpenSettings = {},
                    isPremiumActive = false
                )
            }
        }

        composeTestRule.onNodeWithTag("profile_premium_section").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("profile_visitors_entry_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("profile_who_liked_me_entry_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("edit_profile_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun billingCoordinator_forwardsVerifiedSubscriptionResultImmediatelyOnPurchaseAndRestore() = runBlocking {
        val gateway = FakeBillingGateway()
        val futureExpiry = System.currentTimeMillis() + 86_400_000L
        val verifiedResults = mutableListOf<SubscriptionVerificationResult>()

        val verifier = FakeVerifier { _, _ ->
            Result.success(
                SubscriptionVerificationResult(
                    isActive = true,
                    productId = BillingConstants.PREMIUM_PRODUCT_ID,
                    subscriptionType = "MONTHLY",
                    expiryTimeMs = futureExpiry
                )
            )
        }
        val coordinator = PlayBillingCoordinator(
            packageName = "com.aistudio.sparkmeet.app",
            gateway = gateway,
            verifier = verifier,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            onVerifiedSubscriptionActivated = { verifiedResults += it }
        )

        coordinator.handlePurchasesUpdate(
            BillingClient.BillingResponseCode.OK,
            listOf(
                PlayPurchaseRecord(
                    purchaseToken = "tok_instant_1234567890",
                    productIds = listOf(BillingConstants.PREMIUM_PRODUCT_ID),
                    purchaseState = Purchase.PurchaseState.PURCHASED,
                    isAcknowledged = false
                )
            )
        )

        assertEquals(1, verifiedResults.size)
        assertEquals("MONTHLY", verifiedResults.first().subscriptionType)
        assertEquals(futureExpiry, verifiedResults.first().expiryTimeMs)

        // Restore also forwards the best verified active subscription immediately
        gateway.activeSubscriptionsResponse = BillingClient.BillingResponseCode.OK to listOf(
            PlayPurchaseRecord(
                purchaseToken = "tok_restore_1234567890",
                productIds = listOf(BillingConstants.PREMIUM_PRODUCT_ID),
                purchaseState = Purchase.PurchaseState.PURCHASED,
                isAcknowledged = true
            )
        )
        val restoreOutcome = coordinator.restorePurchases("user_1")
        assertTrue(restoreOutcome.isSuccess)
        assertEquals(2, verifiedResults.size)

        // Inactive or failed server verification never triggers activation callback
        val inactiveVerifier = FakeVerifier { _, _ ->
            Result.success(SubscriptionVerificationResult(isActive = false, expiryTimeMs = 0L))
        }
        val inactiveCoordinator = PlayBillingCoordinator(
            packageName = "com.aistudio.sparkmeet.app",
            gateway = gateway,
            verifier = inactiveVerifier,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            onVerifiedSubscriptionActivated = { verifiedResults += it }
        )
        inactiveCoordinator.handlePurchasesUpdate(
            BillingClient.BillingResponseCode.OK,
            listOf(
                PlayPurchaseRecord(
                    purchaseToken = "tok_rejected_1234567890",
                    productIds = listOf(BillingConstants.PREMIUM_PRODUCT_ID),
                    purchaseState = Purchase.PurchaseState.PURCHASED,
                    isAcknowledged = false
                )
            )
        )
        assertEquals(2, verifiedResults.size)
        assertTrue(inactiveCoordinator.purchaseState.value is PurchaseFlowState.Error)
    }

    @Test
    fun premiumViewModel_verifiedPurchaseImmediatelyActivatesAllEntitlementsClearsPopupsAndResistsStaleOverwrite() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = PremiumViewModel(app)
        val futureExpiry = System.currentTimeMillis() + 3_600_000L

        vm.seedStateForTesting(
            uid = "u_upgrade_now",
            entitlement = PremiumEntitlementState(
                userId = "u_upgrade_now",
                isPremiumFlag = false,
                premiumStatusFlag = false,
                isLoaded = true,
                isFromCache = false
            ),
            quotaStatus = QuotaStatus(
                isPremium = false,
                dailySwipesLimit = 50,
                dailySwipesCount = 50,
                remainingSwipes = 0,
                dailyMessagesLimit = 20,
                dailyMessagesSentCount = 20,
                remainingMessages = 0,
                isLoaded = true
            )
        )
        vm.showLimitPopup(LimitPopupTrigger.SWIPE)
        assertEquals(LimitPopupTrigger.SWIPE, vm.activeLimitPopup.value)
        assertEquals(AdEntitlementState.FREE, vm.adEntitlementState.value)
        assertFalse(vm.isPremiumActiveFlow.value)

        // Simulate server returning HTTP 200 active=true from /api/v1/verifyAndActivateSubscription
        vm.applyVerifiedPurchaseActivation(
            SubscriptionVerificationResult(
                isActive = true,
                productId = BillingConstants.PREMIUM_PRODUCT_ID,
                subscriptionType = "YEARLY",
                expiryTimeMs = futureExpiry
            )
        )

        assertTrue(vm.isPremiumActiveFlow.value)
        assertTrue(vm.entitlementState.value.isActive)
        assertEquals("YEARLY", vm.entitlementState.value.premiumType)
        assertTrue(vm.quotaStatus.value.isPremium)
        assertEquals(-1, vm.quotaStatus.value.remainingSwipes)
        assertEquals(-1, vm.quotaStatus.value.remainingMessages)
        assertEquals(null, vm.activeLimitPopup.value)
        assertFalse(vm.isRewardedFlowBusy.value)
        assertEquals(AdEntitlementState.PREMIUM, vm.adEntitlementState.value)

        // Premium VIP customization unlocks immediately once isPremiumActiveFlow becomes true
        val resolvedCustomization = PremiumCustomizationResolver.resolve(
            selectedTheme = PremiumThemeStyle.IMPERIAL_EMERALD,
            selectedFrame = PremiumAvatarFrame.SOVEREIGN_HALO,
            selectedDecoration = PremiumProfileDecoration.GOLDEN_AURA,
            isPremiumActive = vm.isPremiumActiveFlow.value
        )
        assertEquals(PremiumThemeStyle.IMPERIAL_EMERALD, resolvedCustomization.themeStyle)
        assertEquals(PremiumAvatarFrame.SOVEREIGN_HALO, resolvedCustomization.avatarFrame)
        assertEquals(PremiumProfileDecoration.GOLDEN_AURA, resolvedCustomization.profileDecoration)

        // Stale cached Free snapshot must NOT erase the freshly verified active entitlement
        vm.applyServerRefreshedEntitlement(
            PremiumEntitlementState(
                userId = "u_upgrade_now",
                isPremiumFlag = false,
                premiumStatusFlag = false,
                isLoaded = true,
                verificationError = false,
                isFromCache = true
            )
        )
        assertTrue(vm.isPremiumActiveFlow.value)
        assertTrue(vm.entitlementState.value.isActive)
        assertEquals(AdEntitlementState.PREMIUM, vm.adEntitlementState.value)
    }

    @Test
    fun premiumViewModel_liveInSessionExpiryRevokesPremiumQuotasAndAds() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = PremiumViewModel(app)
        val shortExpiry = System.currentTimeMillis() + 200L

        vm.seedStateForTesting(
            uid = "u_expiring",
            entitlement = PremiumEntitlementState(
                userId = "u_expiring",
                isPremiumFlag = true,
                premiumStatusFlag = true,
                premiumType = "MONTHLY",
                premiumExpiryDateMs = shortExpiry,
                isLoaded = true,
                isFromCache = false
            ),
            quotaStatus = QuotaStatus(
                isPremium = true,
                premiumExpiryDateMs = shortExpiry,
                remainingSwipes = -1,
                remainingMessages = -1,
                isLoaded = true
            )
        )
        assertTrue(vm.isPremiumActiveFlow.value)
        assertEquals(AdEntitlementState.PREMIUM, vm.adEntitlementState.value)

        // Advance past expiry (wall clock + Robolectric MainLooper clock) so bounded expiryWatcherJob fires
        Thread.sleep(350L)
        ShadowLooper.idleMainLooper(400L, java.util.concurrent.TimeUnit.MILLISECONDS)

        assertFalse(vm.isPremiumActiveFlow.value)
        assertFalse(vm.quotaStatus.value.isPremium)
        assertFalse(vm.adEntitlementState.value == AdEntitlementState.PREMIUM)

        val revertedCustomization = PremiumCustomizationResolver.resolve(
            selectedTheme = PremiumThemeStyle.ROYAL_BURGUNDY,
            selectedFrame = PremiumAvatarFrame.CROWN_CREST,
            selectedDecoration = PremiumProfileDecoration.FILIGREE_CREST,
            isPremiumActive = vm.isPremiumActiveFlow.value
        )
        assertEquals(PremiumThemeStyle.OBSIDIAN_GOLD, revertedCustomization.themeStyle)
        assertEquals(PremiumAvatarFrame.CLASSIC_GOLD, revertedCustomization.avatarFrame)
        assertEquals(PremiumProfileDecoration.STANDARD, revertedCustomization.profileDecoration)
    }
}
