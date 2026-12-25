package com.example

import android.app.Activity
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.example.ads.AdEntitlementStatus
import com.example.ads.AdMobManager
import com.example.ads.AdSlotType
import com.example.ads.AdState
import com.example.ads.AdaptiveBannerAdView
import com.example.ads.NativeAdCardView
import com.example.ads.RewardedAdState
import com.example.data.model.AdEntitlementState
import com.example.data.model.PremiumEntitlementState
import com.example.data.model.QuotaStatus
import com.example.data.model.UserProfile
import com.example.data.repository.FirebaseIdTokenProvider
import com.example.data.repository.MonetizationRepository
import com.example.ui.screens.DiscoverScreen
import com.example.ui.theme.SparkMeetTheme
import com.example.ui.viewmodel.PremiumViewModel
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class P1SecurityHardeningTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun resolveAdEntitlementState_failsClosedUntilConfirmedFreeOrPremium() {
        val now = System.currentTimeMillis()
        val activeEnt = PremiumEntitlementState(
            userId = "u1",
            isPremiumFlag = true,
            premiumStatusFlag = true,
            premiumType = "MONTHLY",
            premiumExpiryDateMs = now + 3_600_000L,
            isLoaded = true,
            verificationError = false
        )

        // Blank UID -> UNRESOLVED
        assertEquals(
            AdEntitlementState.UNRESOLVED,
            PremiumViewModel.resolveAdEntitlementState(
                boundUid = "",
                entitlement = activeEnt.copy(userId = "", isPremiumFlag = false, premiumStatusFlag = false, isLoaded = true),
                quotaStatus = QuotaStatus()
            )
        )

        // Cold start / slow network (isLoaded = false) -> UNRESOLVED
        assertEquals(
            AdEntitlementState.UNRESOLVED,
            PremiumViewModel.resolveAdEntitlementState(
                boundUid = "u1",
                entitlement = PremiumEntitlementState(userId = "u1", isLoaded = false, verificationError = false),
                quotaStatus = QuotaStatus(isLoaded = false, isPremium = false)
            )
        )

        // Listener / fetch error (verificationError = true) -> UNRESOLVED (even if isLoaded = true)
        assertEquals(
            AdEntitlementState.UNRESOLVED,
            PremiumViewModel.resolveAdEntitlementState(
                boundUid = "u1",
                entitlement = PremiumEntitlementState(userId = "u1", isLoaded = true, verificationError = true),
                quotaStatus = QuotaStatus(isLoaded = true, isPremium = false)
            )
        )

        // Mismatched UID emission -> UNRESOLVED
        assertEquals(
            AdEntitlementState.UNRESOLVED,
            PremiumViewModel.resolveAdEntitlementState(
                boundUid = "u1",
                entitlement = PremiumEntitlementState(userId = "u2", isLoaded = true, verificationError = false),
                quotaStatus = QuotaStatus(isLoaded = true, isPremium = false)
            )
        )

        // Confirmed FREE user -> FREE
        assertEquals(
            AdEntitlementState.FREE,
            PremiumViewModel.resolveAdEntitlementState(
                boundUid = "u1",
                entitlement = PremiumEntitlementState(
                    userId = "u1",
                    isPremiumFlag = false,
                    premiumStatusFlag = false,
                    isLoaded = true,
                    verificationError = false
                ),
                quotaStatus = QuotaStatus(isLoaded = false, isPremium = false)
            )
        )

        // Confirmed PREMIUM from entitlement -> PREMIUM
        assertEquals(
            AdEntitlementState.PREMIUM,
            PremiumViewModel.resolveAdEntitlementState(
                boundUid = "u1",
                entitlement = activeEnt,
                quotaStatus = QuotaStatus()
            )
        )

        // Confirmed PREMIUM from Worker quota even before Firestore listener emits -> PREMIUM
        assertEquals(
            AdEntitlementState.PREMIUM,
            PremiumViewModel.resolveAdEntitlementState(
                boundUid = "u1",
                entitlement = PremiumEntitlementState(userId = "u1", isLoaded = false),
                quotaStatus = QuotaStatus(isLoaded = true, isPremium = true)
            )
        )
    }

    @Test
    fun adMobManager_blocksAllAdRequestsWhenUnresolvedOrPremium_andResetsOnTransition() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val adMobManager = AdMobManager.getInstance(context)
        val previousStatus = adMobManager.currentEntitlementStatus()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).create().get()
        try {
            // Unresolved must fail closed (cannot load or initialize ads)
            adMobManager.updateEntitlementStatus(AdEntitlementStatus.UNRESOLVED)
            assertFalse(adMobManager.isAdLoadingAllowed())
            assertFalse(adMobManager.isPremiumAdFree())
            assertEquals(AdEntitlementStatus.UNRESOLVED, adMobManager.entitlementStatusFlow.value)
            assertEquals(RewardedAdState.AD_NOT_AVAILABLE, adMobManager.rewardedAdState.value)

            var nativeLoadedUnresolved = false
            var nativeFailedUnresolved = false
            adMobManager.loadNativeAd(
                onAdLoaded = { nativeLoadedUnresolved = true },
                onAdFailed = { nativeFailedUnresolved = true }
            )
            assertFalse(nativeLoadedUnresolved)
            assertTrue(nativeFailedUnresolved)

            var rewardEarnedUnresolved = false
            var adNotReadyUnresolved = false
            adMobManager.showRewardedAd(
                activity = activity,
                onRewardEarned = { rewardEarnedUnresolved = true },
                onAdNotReady = { adNotReadyUnresolved = true }
            )
            assertFalse(rewardEarnedUnresolved)
            assertTrue(adNotReadyUnresolved)

            // Transition to confirmed FREE enables ad loading
            adMobManager.updateEntitlementStatus(AdEntitlementStatus.FREE)
            assertTrue(adMobManager.isAdLoadingAllowed())
            assertFalse(adMobManager.isPremiumAdFree())
            assertEquals(AdEntitlementStatus.FREE, adMobManager.entitlementStatusFlow.value)

            // Transition to PREMIUM destroys/disables all ads immediately
            adMobManager.updateEntitlementStatus(AdEntitlementStatus.PREMIUM)
            assertFalse(adMobManager.isAdLoadingAllowed())
            assertTrue(adMobManager.isPremiumAdFree())
            assertEquals(AdEntitlementStatus.PREMIUM, adMobManager.entitlementStatusFlow.value)
            assertEquals(RewardedAdState.AD_NOT_AVAILABLE, adMobManager.rewardedAdState.value)

            var nativeLoadedPremium = false
            var nativeFailedPremium = false
            adMobManager.loadNativeAd(
                onAdLoaded = { nativeLoadedPremium = true },
                onAdFailed = { nativeFailedPremium = true }
            )
            assertFalse(nativeLoadedPremium)
            assertTrue(nativeFailedPremium)

            var rewardEarnedPremium = false
            var adNotReadyPremium = false
            adMobManager.showRewardedAd(
                activity = activity,
                onRewardEarned = { rewardEarnedPremium = true },
                onAdNotReady = { adNotReadyPremium = true }
            )
            assertFalse(rewardEarnedPremium)
            assertTrue(adNotReadyPremium)

            // Transitioning back to UNRESOLVED (e.g., sign-out / account switch) stays fail-closed
            adMobManager.updateEntitlementStatus(AdEntitlementStatus.UNRESOLVED)
            assertFalse(adMobManager.isAdLoadingAllowed())
            assertEquals(RewardedAdState.AD_NOT_AVAILABLE, adMobManager.rewardedAdState.value)
        } finally {
            adMobManager.updateEntitlementStatus(previousStatus)
        }
    }

    @Test
    fun composeAdViewsAndDiscover_hideAdsWhenEntitlementIsUnresolvedOrPremium() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val adMobManager = AdMobManager.getInstance(context)
        val previousStatus = adMobManager.currentEntitlementStatus()
        var currentEntitlement by mutableStateOf(AdEntitlementStatus.UNRESOLVED)
        var canShowAds by mutableStateOf(false)
        var isPremium by mutableStateOf(false)

        adMobManager.updateEntitlementStatus(AdEntitlementStatus.UNRESOLVED)
        try {
            composeTestRule.setContent {
                SparkMeetTheme(darkTheme = true) {
                    AdaptiveBannerAdView(isPremium = isPremium, isAdAllowed = canShowAds)
                    NativeAdCardView(isPremium = isPremium, isAdAllowed = canShowAds)
                    DiscoverScreen(
                        currentUser = UserProfile(
                            userId = "me_1",
                            name = "Aarav",
                            isPremium = isPremium
                        ),
                        users = listOf(
                            UserProfile(
                                userId = "target_1",
                                name = "Meera",
                                username = "meera",
                                gender = "Female",
                                city = "Pune"
                            )
                        ),
                        searchQuery = "",
                        selectedInterest = null,
                        spotlightUntilMs = 0L,
                        isConnectedWith = { false },
                        hasSentRequestTo = { false },
                        incomingRequestFrom = { null },
                        onSearchChange = {},
                        onSelectInterest = {},
                        onOpenUserDetail = {},
                        onSendFriendRequest = {},
                        onCancelRequest = {},
                        onAcceptRequest = {},
                        onOpenChat = {},
                        onSpotlightUnlocked = {},
                        onShowMessage = {},
                        isPremium = isPremium,
                        canShowAds = canShowAds
                    )
                }
            }
            composeTestRule.waitForIdle()

            // When unresolved, neither NativeAdCard nor Spotlight ad card renders
            assertEquals(0, composeTestRule.onAllNodesWithTag("native_ad_card").fetchSemanticsNodes().size)
            composeTestRule.onNodeWithText("Profile Spotlight").assertDoesNotExist()
            composeTestRule.onNodeWithTag("discover_spotlight_boost_button").assertDoesNotExist()

            // Transition to confirmed FREE -> Spotlight card appears
            adMobManager.updateEntitlementStatus(AdEntitlementStatus.FREE)
            currentEntitlement = AdEntitlementStatus.FREE
            canShowAds = true
            isPremium = false
            composeTestRule.waitForIdle()
            assertEquals(AdEntitlementStatus.FREE, currentEntitlement)
            composeTestRule.onNodeWithText("Profile Spotlight").assertIsDisplayed()
            composeTestRule.onNodeWithTag("discover_spotlight_boost_button").assertIsDisplayed()

            // Transition to PREMIUM -> all ad surfaces disappear immediately
            adMobManager.updateEntitlementStatus(AdEntitlementStatus.PREMIUM)
            currentEntitlement = AdEntitlementStatus.PREMIUM
            canShowAds = false
            isPremium = true
            composeTestRule.waitForIdle()
            assertEquals(0, composeTestRule.onAllNodesWithTag("native_ad_card").fetchSemanticsNodes().size)
            composeTestRule.onNodeWithText("Profile Spotlight").assertDoesNotExist()
            composeTestRule.onNodeWithTag("discover_spotlight_boost_button").assertDoesNotExist()
        } finally {
            adMobManager.updateEntitlementStatus(previousStatus)
        }
    }

    @Test
    fun monetizationRepository_performSwipeAction_parsesIdempotentAndSuperLikeFlags() = runBlocking {
        var callCount = 0
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req: Request = chain.request()
                callCount++
                val body = if (callCount == 1) {
                    """
                    {
                      "success": true,
                      "duplicate": true,
                      "alreadyLiked": true,
                      "alreadyPending": true,
                      "alreadyConnected": false,
                      "acceptedIncoming": false,
                      "isMutual": false,
                      "matchId": "",
                      "isPremium": false,
                      "dailySwipesLimit": 50,
                      "dailySwipesCount": 12,
                      "dailyLikesCount": 7,
                      "bonusSwipesCount": 0,
                      "remainingSwipes": 38
                    }
                    """.trimIndent()
                } else {
                    """
                    {
                      "success": true,
                      "duplicate": false,
                      "alreadyLiked": false,
                      "alreadyPending": false,
                      "alreadyConnected": false,
                      "acceptedIncoming": true,
                      "isMutual": true,
                      "matchId": "me_target",
                      "isPremium": false,
                      "dailySwipesLimit": 50,
                      "dailySwipesCount": 13,
                      "dailyLikesCount": 8,
                      "bonusSwipesCount": 0,
                      "remainingSwipes": 37
                    }
                    """.trimIndent()
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
                    .build()
            })
            .build()

        val repo = MonetizationRepository(
            workerBaseUrl = "https://monetization-p1.invalid",
            httpClient = client,
            idTokenProvider = object : FirebaseIdTokenProvider {
                override suspend fun getIdToken(forceRefresh: Boolean): String = "mock_firebase_jwt"
            }
        )

        val dupResult = repo.performSwipeAction("target_1", "LIKE").getOrThrow()
        assertTrue(dupResult.duplicate)
        assertTrue(dupResult.alreadyLiked)
        assertTrue(dupResult.alreadyPending)
        assertFalse(dupResult.alreadyConnected)
        assertFalse(dupResult.acceptedIncoming)
        assertEquals(38, dupResult.remainingSwipes)

        val acceptResult = repo.performSwipeAction("target_2", "SUPER_LIKE").getOrThrow()
        assertFalse(acceptResult.duplicate)
        assertTrue(acceptResult.acceptedIncoming)
        assertTrue(acceptResult.isMutual)
        assertEquals("me_target", acceptResult.matchId)
        assertEquals(37, acceptResult.remainingSwipes)
    }

    @Test
    fun cachedFirestoreFreeSnapshot_isBlockedWhileStaleCachedPremiumRemainsPremium() {
        val now = System.currentTimeMillis()

        // 1. Unverified cached Firestore Free snapshot without Worker server confirmation -> UNRESOLVED (no ads)
        assertEquals(
            AdEntitlementState.UNRESOLVED,
            PremiumViewModel.resolveAdEntitlementState(
                boundUid = "u1",
                entitlement = PremiumEntitlementState(
                    userId = "u1",
                    isPremiumFlag = false,
                    premiumStatusFlag = false,
                    isLoaded = true,
                    verificationError = false,
                    isFromCache = true
                ),
                quotaStatus = QuotaStatus(isLoaded = false, isPremium = false)
            )
        )

        // 2. Stale cached unexpired Premium entitlement must NEVER expose ads even offline
        assertEquals(
            AdEntitlementState.PREMIUM,
            PremiumViewModel.resolveAdEntitlementState(
                boundUid = "u1",
                entitlement = PremiumEntitlementState(
                    userId = "u1",
                    isPremiumFlag = true,
                    premiumStatusFlag = true,
                    premiumType = "YEARLY",
                    premiumExpiryDateMs = now + 86_400_000L,
                    isLoaded = true,
                    verificationError = false,
                    isFromCache = true
                ),
                quotaStatus = QuotaStatus(isLoaded = false, isPremium = false)
            )
        )

        // 3. Stale cached EXPIRED Premium entitlement stays UNRESOLVED (does not auto-flip to FREE offline)
        assertEquals(
            AdEntitlementState.UNRESOLVED,
            PremiumViewModel.resolveAdEntitlementState(
                boundUid = "u1",
                entitlement = PremiumEntitlementState(
                    userId = "u1",
                    isPremiumFlag = true,
                    premiumStatusFlag = true,
                    premiumExpiryDateMs = now - 60_000L,
                    isLoaded = true,
                    verificationError = false,
                    isFromCache = true
                ),
                quotaStatus = QuotaStatus(isLoaded = false, isPremium = false)
            )
        )

        // 4. Worker server confirmation unlocks FREE cleanly when Firestore cache is still loading
        assertEquals(
            AdEntitlementState.FREE,
            PremiumViewModel.resolveAdEntitlementState(
                boundUid = "u1",
                entitlement = PremiumEntitlementState(
                    userId = "u1",
                    isPremiumFlag = false,
                    isLoaded = true,
                    verificationError = false,
                    isFromCache = true
                ),
                quotaStatus = QuotaStatus(isLoaded = true, isPremium = false)
            )
        )
    }

    @Test
    fun resumeVerification_gatesAppOpenAdsAsync_preservesOfflinePremium_andDropsStaleCallbacks() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val vm = PremiumViewModel(app)
        val futureExpiry = System.currentTimeMillis() + 3_600_000L

        // Case A: Offline/failed server verification when cached FREE -> transitions to UNRESOLVED, never FREE
        vm.seedStateForTesting(
            uid = "u_free",
            entitlement = PremiumEntitlementState(
                userId = "u_free",
                isLoaded = true,
                verificationError = false,
                isFromCache = false
            ),
            quotaStatus = QuotaStatus(isLoaded = true, isPremium = false)
        )
        assertEquals(AdEntitlementState.FREE, vm.adEntitlementState.value)

        var offlineResult: AdEntitlementState? = null
        val seqA = vm.currentResumeGenerationForTesting()
        vm.applyResumeVerificationResult(
            uid = "u_free",
            checkSeq = seqA,
            refreshed = PremiumEntitlementState(
                userId = "u_free",
                isLoaded = false,
                verificationError = true,
                isFromCache = true
            )
        ) { offlineResult = it }
        assertEquals(AdEntitlementState.UNRESOLVED, offlineResult)
        assertEquals(AdEntitlementState.UNRESOLVED, vm.adEntitlementState.value)

        // Case B: Offline/failed server verification when stale cached PREMIUM -> stays PREMIUM (never exposes ads)
        vm.seedStateForTesting(
            uid = "u_vip",
            entitlement = PremiumEntitlementState(
                userId = "u_vip",
                isPremiumFlag = true,
                premiumStatusFlag = true,
                premiumExpiryDateMs = futureExpiry,
                isLoaded = true,
                verificationError = false,
                isFromCache = true
            )
        )
        var vipOfflineResult: AdEntitlementState? = null
        val seqB = vm.currentResumeGenerationForTesting()
        vm.applyResumeVerificationResult(
            uid = "u_vip",
            checkSeq = seqB,
            refreshed = PremiumEntitlementState(
                userId = "u_vip",
                isLoaded = false,
                verificationError = true,
                isFromCache = true
            )
        ) { vipOfflineResult = it }
        assertEquals(AdEntitlementState.PREMIUM, vipOfflineResult)
        assertEquals(AdEntitlementState.PREMIUM, vm.adEntitlementState.value)

        // Case C: Server confirms upgrade to PREMIUM -> suppresses ad immediately
        vm.seedStateForTesting(
            uid = "u_upgrade",
            entitlement = PremiumEntitlementState(
                userId = "u_upgrade",
                isLoaded = true,
                isFromCache = true
            )
        )
        var upgradeResult: AdEntitlementState? = null
        val seqC = vm.currentResumeGenerationForTesting()
        vm.applyResumeVerificationResult(
            uid = "u_upgrade",
            checkSeq = seqC,
            refreshed = PremiumEntitlementState(
                userId = "u_upgrade",
                isPremiumFlag = true,
                premiumStatusFlag = true,
                premiumExpiryDateMs = futureExpiry,
                isLoaded = true,
                verificationError = false,
                isFromCache = false
            )
        ) { upgradeResult = it }
        assertEquals(AdEntitlementState.PREMIUM, upgradeResult)

        // Case D: Stale generation cancelled onPause -> callback is ignored
        vm.seedStateForTesting(
            uid = "u_cancel",
            entitlement = PremiumEntitlementState(userId = "u_cancel", isLoaded = true, isFromCache = false)
        )
        val staleSeq = vm.currentResumeGenerationForTesting()
        vm.cancelPendingResumeVerification()
        var staleCallbackFired = false
        vm.applyResumeVerificationResult(
            uid = "u_cancel",
            checkSeq = staleSeq,
            refreshed = PremiumEntitlementState(userId = "u_cancel", isLoaded = true, isFromCache = false)
        ) { staleCallbackFired = true }
        assertFalse(staleCallbackFired)
    }

    @Test
    fun adMobManager_blocksAllSixAdFormatsWhenUnresolvedOrPremium() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val adMobManager = AdMobManager.getInstance(context)
        val previousStatus = adMobManager.currentEntitlementStatus()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).create().get()

        try {
            listOf(AdEntitlementStatus.UNRESOLVED, AdEntitlementStatus.PREMIUM).forEach { blockedStatus ->
                adMobManager.updateEntitlementStatus(blockedStatus)
                assertFalse(adMobManager.isAdLoadingAllowed())

                // 1. Banner (gated via isAdLoadingAllowed inside AdaptiveBannerAdView)
                assertEquals(AdState.NOT_AVAILABLE, adMobManager.slotStateForTesting(AdSlotType.BANNER))

                // 2. Native
                var nativeLoaded = false
                var nativeFailed = false
                adMobManager.loadNativeAd(
                    onAdLoaded = { nativeLoaded = true },
                    onAdFailed = { nativeFailed = true }
                )
                assertFalse(nativeLoaded)
                assertTrue(nativeFailed)

                // 3. Interstitial (preload, direct show, and social-transition counter)
                adMobManager.preloadInterstitialAd()
                assertEquals(AdState.NOT_AVAILABLE, adMobManager.slotStateForTesting(AdSlotType.INTERSTITIAL))
                assertFalse(adMobManager.isInterstitialAdValid())
                repeat(6) { adMobManager.onSocialTransition(activity) }
                adMobManager.showInterstitialAd(activity)
                assertEquals(AdState.NOT_AVAILABLE, adMobManager.slotStateForTesting(AdSlotType.INTERSTITIAL))

                // 4. Rewarded
                adMobManager.preloadRewardedAd()
                assertEquals(AdState.NOT_AVAILABLE, adMobManager.slotStateForTesting(AdSlotType.REWARDED))
                assertFalse(adMobManager.isRewardedAdValid())
                var rewardedNotReady = false
                adMobManager.showRewardedAd(
                    activity = activity,
                    onRewardEarned = { error("Rewarded ad must never earn under $blockedStatus") },
                    onAdNotReady = { rewardedNotReady = true }
                )
                assertTrue(rewardedNotReady)

                // 5. Rewarded Interstitial
                adMobManager.preloadRewardedInterstitialAd()
                assertEquals(AdState.NOT_AVAILABLE, adMobManager.slotStateForTesting(AdSlotType.REWARDED_INTERSTITIAL))
                assertFalse(adMobManager.isRewardedInterstitialAdValid())
                var rewardedIntNotReady = false
                adMobManager.showRewardedInterstitialAd(
                    activity = activity,
                    onRewardEarned = { error("Rewarded interstitial must never earn under $blockedStatus") },
                    onAdNotReady = { rewardedIntNotReady = true }
                )
                assertTrue(rewardedIntNotReady)

                // 6. App Open
                adMobManager.preloadAppOpenAd()
                assertEquals(AdState.NOT_AVAILABLE, adMobManager.slotStateForTesting(AdSlotType.APP_OPEN))
                assertFalse(adMobManager.isAppOpenAdValid())
                adMobManager.showAppOpenAdIfAvailable(activity, isAuthOrOnboarding = false)
                assertEquals(AdState.NOT_AVAILABLE, adMobManager.slotStateForTesting(AdSlotType.APP_OPEN))
            }
        } finally {
            adMobManager.updateEntitlementStatus(previousStatus)
        }
    }
}
