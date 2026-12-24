package com.example

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.ads.AdEntitlementStatus
import com.example.ads.AdMobManager
import com.example.billing.PlayBillingCoordinator
import com.google.android.gms.ads.rewarded.RewardItem
import com.example.data.model.BillingConstants
import com.example.data.model.LimitPopupTrigger
import com.example.data.model.PremiumAvatarFrame
import com.example.data.model.PremiumCustomizationResolver
import com.example.data.model.PremiumEntitlementState
import com.example.data.model.PremiumPlanDuration
import com.example.data.model.PremiumProfileDecoration
import com.example.data.model.PremiumThemeStyle
import com.example.data.model.PurchaseFlowState
import com.example.data.model.QuotaExhaustedException
import com.example.data.model.QuotaStatus
import com.example.data.model.RewardVerificationPendingException
import com.example.data.model.RewardedAdPurpose
import com.example.data.model.RewardedAdSessionResult
import com.example.data.model.RewardedVerificationState
import com.example.data.model.UserProfile
import com.example.data.repository.FirebaseIdTokenProvider
import com.example.data.repository.MonetizationRepository
import com.example.ui.components.PremiumUpgradePopup
import com.example.ui.screens.ChatScreen
import com.example.ui.screens.DiscoverScreen
import com.example.ui.screens.ProfileScreen
import com.example.ui.screens.SparkMeetPremiumScreen
import com.example.ui.screens.UserProfileDetailScreen
import com.example.ui.theme.SparkMeetTheme
import com.example.ui.theme.resolveSparkColorScheme
import com.example.ui.viewmodel.PremiumViewModel
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class MonetizationSystemTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private companion object {
        const val TEST_WORKER_URL = "https://monetization-test.invalid"
    }

    private fun buildMockClient(
        handler: (Request, String, JSONObject) -> Response
    ): OkHttpClient {
        val interceptor = Interceptor { chain ->
            val request = chain.request()
            val buffer = Buffer()
            request.body?.writeTo(buffer)
            val bodyString = buffer.readUtf8()
            val json = if (bodyString.isBlank()) JSONObject() else JSONObject(bodyString)
            handler(request, request.url.encodedPath, json)
        }
        return OkHttpClient.Builder()
            .addInterceptor(interceptor)
            .build()
    }

    private fun jsonResponse(request: Request, code: Int, jsonBody: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Error")
            .body(jsonBody.toResponseBody("application/json; charset=utf-8".toMediaType()))
            .build()

    @Test
    fun repository_getQuotaStatusAndSwipeExhaustion_parseServerTruth() = runBlocking {
        var swipeCalls = 0
        val client = buildMockClient { req, path, body ->
            when (path) {
                "/api/v1/getQuotaStatus" -> jsonResponse(
                    req,
                    200,
                    """
                    {
                      "success": true,
                      "isPremium": false,
                      "premiumExpiryDate": 0,
                      "dailyMessagesLimit": 20,
                      "dailyMessagesSentCount": 4,
                      "bonusMessagesCount": 5,
                      "remainingMessages": 21,
                      "dailySwipesLimit": 50,
                      "dailySwipesCount": 50,
                      "dailyLikesCount": 22,
                      "bonusSwipesCount": 0,
                      "remainingSwipes": 0
                    }
                    """.trimIndent()
                )
                "/api/v1/performSwipeAction" -> {
                    swipeCalls++
                    if (swipeCalls == 1) {
                        jsonResponse(
                            req,
                            200,
                            """
                            {
                              "success": true,
                              "isMutual": true,
                              "matchId": "u1_u2",
                              "isPremium": false,
                              "dailySwipesLimit": 50,
                              "dailySwipesCount": 50,
                              "dailyLikesCount": 23,
                              "bonusSwipesCount": 0,
                              "remainingSwipes": 0
                            }
                            """.trimIndent()
                        )
                    } else {
                        assertEquals("u3", body.getString("targetUserId"))
                        jsonResponse(
                            req,
                            400,
                            """
                            {
                              "success": false,
                              "code": "SWIPE_QUOTA_EXCEEDED",
                              "error": "Daily swipe limit reached.",
                              "details": {
                                "quotaType": "SWIPES",
                                "dailyLimit": 50,
                                "dailyUsed": 50,
                                "bonusRemaining": 0,
                                "remainingSwipes": 0
                              }
                            }
                            """.trimIndent()
                        )
                    }
                }
                else -> jsonResponse(req, 404, """{"success":false,"error":"Not found"}""")
            }
        }
        val repo = MonetizationRepository(
            workerBaseUrl = TEST_WORKER_URL,
            httpClient = client,
            idTokenProvider = FirebaseIdTokenProvider { "jwt_free" }
        )

        val quota = repo.getQuotaStatus().getOrThrow()
        assertFalse(quota.isPremium)
        assertEquals(20, quota.dailyMessagesLimit)
        assertEquals(21, quota.remainingMessages)
        assertEquals(0, quota.remainingSwipes)
        assertTrue(quota.isSwipeExhausted)
        assertFalse(quota.isChatExhausted)

        val firstSwipe = repo.performSwipeAction("u2", "LIKE").getOrThrow()
        assertTrue(firstSwipe.isMutual)
        assertEquals("u1_u2", firstSwipe.matchId)
        assertEquals(0, firstSwipe.remainingSwipes)

        val exhaustedRes = repo.performSwipeAction("u3", "PASS")
        assertTrue(exhaustedRes.isFailure)
        val err = exhaustedRes.exceptionOrNull() as QuotaExhaustedException
        assertEquals(LimitPopupTrigger.SWIPE, err.trigger)
        assertEquals(0, err.quotaStatus?.remainingSwipes)
    }

    @Test
    fun repository_sendChatMessageSecure_rejectsVoiceAndMapsChatQuotaExhaustion() = runBlocking {
        var chatCalls = 0
        val client = buildMockClient { req, _, body ->
            chatCalls++
            assertEquals("TEXT", body.getString("type"))
            if (chatCalls == 1) {
                jsonResponse(
                    req,
                    200,
                    """
                    {
                      "success": true,
                      "messageId": "m_20",
                      "conversationId": "u1_u2",
                      "isPremium": false,
                      "dailyMessagesLimit": 20,
                      "dailyMessagesSentCount": 20,
                      "bonusMessagesCount": 0,
                      "remainingMessages": 0
                    }
                    """.trimIndent()
                )
            } else {
                jsonResponse(
                    req,
                    429,
                    """
                    {
                      "success": false,
                      "code": "CHAT_QUOTA_EXCEEDED",
                      "error": "Daily message limit reached.",
                      "details": {
                        "quotaType": "MESSAGES",
                        "dailyLimit": 20,
                        "dailyUsed": 20,
                        "bonusRemaining": 0,
                        "remainingMessages": 0
                      }
                    }
                    """.trimIndent()
                )
            }
        }
        val repo = MonetizationRepository(
            workerBaseUrl = TEST_WORKER_URL,
            httpClient = client,
            idTokenProvider = FirebaseIdTokenProvider { "jwt_free" }
        )

        val voiceRes = repo.sendChatMessageSecure("u2", "voice note", type = "VOICE", mediaUrl = "https://cdn.example/a.mp3")
        assertTrue(voiceRes.isFailure)
        assertEquals(0, chatCalls)

        val okSend = repo.sendChatMessageSecure("u2", "Hello!", type = "TEXT").getOrThrow()
        assertEquals("m_20", okSend.messageId)
        assertEquals(0, okSend.remainingMessages)

        val overLimit = repo.sendChatMessageSecure("u2", "Another!", type = "TEXT")
        assertTrue(overLimit.isFailure)
        val err = overLimit.exceptionOrNull() as QuotaExhaustedException
        assertEquals(LimitPopupTrigger.CHAT, err.trigger)
        assertEquals(0, err.quotaStatus?.remainingMessages)
    }

    @Test
    fun repository_rewardedAdSession_blocksPremiumAndVerifiesSsvPolling() = runBlocking {
        var pollCount = 0
        val client = buildMockClient { req, path, body ->
            when (path) {
                "/api/v1/createRewardedAdSession" -> {
                    val token = req.header("Authorization")
                    if (token == "Bearer jwt_vip") {
                        jsonResponse(
                            req,
                            403,
                            """{"success":false,"code":"PREMIUM_AD_FREE","error":"Active Premium members already have unlimited messages and swipes."}"""
                        )
                    } else {
                        assertEquals("MESSAGES", body.getString("purpose"))
                        jsonResponse(
                            req,
                            200,
                            """
                            {
                              "success": true,
                              "sessionId": "ssv_101",
                              "status": "PENDING",
                              "userId": "free_u",
                              "purpose": "MESSAGES",
                              "rewardAmount": 5,
                              "expiresAt": 9999999999999
                            }
                            """.trimIndent()
                        )
                    }
                }
                "/api/v1/getRewardedAdSessionStatus" -> {
                    pollCount++
                    val status = if (pollCount < 2) "PENDING" else "REWARDED"
                    val bonus = if (status == "REWARDED") 5 else 0
                    jsonResponse(
                        req,
                        200,
                        """
                        {
                          "success": true,
                          "sessionId": "ssv_101",
                          "status": "$status",
                          "purpose": "MESSAGES",
                          "userId": "free_u",
                          "rewardAmount": 5,
                          "dailyMessagesLimit": 20,
                          "dailyMessagesSentCount": 20,
                          "bonusMessagesCount": $bonus,
                          "remainingMessages": $bonus,
                          "dailySwipesLimit": 50,
                          "dailySwipesCount": 10,
                          "bonusSwipesCount": 0,
                          "remainingSwipes": 40
                        }
                        """.trimIndent()
                    )
                }
                else -> jsonResponse(req, 404, """{"success":false,"error":"Not found"}""")
            }
        }

        // 1. Active Premium blocked from Rewarded Ad session
        val vipRepo = MonetizationRepository(
            workerBaseUrl = TEST_WORKER_URL,
            httpClient = client,
            idTokenProvider = FirebaseIdTokenProvider { "jwt_vip" },
            pollDelayMs = 1L,
            maxPollAttempts = 3
        )
        val vipCreate = vipRepo.createRewardedAdSession(RewardedAdPurpose.MESSAGES)
        assertTrue(vipCreate.isFailure)

        // 2. Free user gets PENDING session -> polls -> REWARDED updates bonusMessagesCount
        val freeRepo = MonetizationRepository(
            workerBaseUrl = TEST_WORKER_URL,
            httpClient = client,
            idTokenProvider = FirebaseIdTokenProvider { "jwt_free" },
            pollDelayMs = 1L,
            maxPollAttempts = 3
        )
        val session = freeRepo.createRewardedAdSession(RewardedAdPurpose.MESSAGES).getOrThrow()
        assertEquals("ssv_101", session.sessionId)
        val verified = freeRepo.pollRewardedSessionForReward(session.sessionId).getOrThrow()
        assertEquals("REWARDED", verified.status)
        assertEquals(5, verified.quotaStatus?.bonusMessagesCount)
        assertEquals(5, verified.quotaStatus?.remainingMessages)
        assertEquals(2, pollCount)

        // 3. Polling fails closed if server keeps returning PENDING
        val neverRewardedClient = buildMockClient { req, _, _ ->
            jsonResponse(
                req,
                200,
                """{"success":true,"sessionId":"ssv_never","status":"PENDING","purpose":"SWIPES","rewardAmount":5}"""
            )
        }
        val timeoutRepo = MonetizationRepository(
            workerBaseUrl = TEST_WORKER_URL,
            httpClient = neverRewardedClient,
            idTokenProvider = FirebaseIdTokenProvider { "jwt_free" },
            pollDelayMs = 1L,
            maxPollAttempts = 2
        )
        assertTrue(timeoutRepo.pollRewardedSessionForReward("ssv_never").isFailure)
    }

    @Test
    fun customizationAndTheme_applyForActivePremiumAndRevertOnExpiry() {
        val activeResolved = PremiumCustomizationResolver.resolve(
            selectedTheme = PremiumThemeStyle.IMPERIAL_EMERALD,
            selectedFrame = PremiumAvatarFrame.SOVEREIGN_HALO,
            selectedDecoration = PremiumProfileDecoration.FILIGREE_CREST,
            isPremiumActive = true
        )
        assertEquals(PremiumThemeStyle.IMPERIAL_EMERALD, activeResolved.themeStyle)
        assertEquals(PremiumAvatarFrame.SOVEREIGN_HALO, activeResolved.avatarFrame)
        assertEquals(PremiumProfileDecoration.FILIGREE_CREST, activeResolved.profileDecoration)

        val revertedResolved = PremiumCustomizationResolver.resolve(
            selectedTheme = PremiumThemeStyle.IMPERIAL_EMERALD,
            selectedFrame = PremiumAvatarFrame.SOVEREIGN_HALO,
            selectedDecoration = PremiumProfileDecoration.FILIGREE_CREST,
            isPremiumActive = false
        )
        assertEquals(PremiumThemeStyle.OBSIDIAN_GOLD, revertedResolved.themeStyle)
        assertEquals(PremiumAvatarFrame.CLASSIC_GOLD, revertedResolved.avatarFrame)
        assertEquals(PremiumProfileDecoration.STANDARD, revertedResolved.profileDecoration)

        val activeScheme = resolveSparkColorScheme(PremiumThemeStyle.IMPERIAL_EMERALD, isPremiumActive = true)
        val revertedScheme = resolveSparkColorScheme(PremiumThemeStyle.IMPERIAL_EMERALD, isPremiumActive = false)
        assertFalse(activeScheme.tertiary == revertedScheme.tertiary)
    }

    @Test
    fun adMobManager_togglesAdFreeStrictlyWithPremiumStatus() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val adMobManager = AdMobManager.getInstance(context)
        try {
            adMobManager.updatePremiumStatus(true)
            assertTrue(adMobManager.isPremiumAdFree())

            adMobManager.updatePremiumStatus(false)
            assertFalse(adMobManager.isPremiumAdFree())
        } finally {
            adMobManager.updatePremiumStatus(false)
        }
    }

    @Test
    fun premiumUpgradePopup_showsPlansRewardedAdAndDismissForChatAndSwipe() {
        var dismissed = false
        var watchedAd = false
        var upgraded = false

        composeTestRule.setContent {
            SparkMeetTheme(isPremiumActive = false) {
                PremiumUpgradePopup(
                    trigger = LimitPopupTrigger.CHAT,
                    planOptions = PlayBillingCoordinator.defaultPlanOptions(countryCode = "IN"),
                    isPremiumActive = false,
                    onUpgrade = { upgraded = true },
                    onWatchRewardedAd = { watchedAd = true },
                    onDismiss = { dismissed = true }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("premium_upgrade_popup").assertIsDisplayed()
        composeTestRule.onNodeWithText("Daily Chat Limit Reached").assertIsDisplayed()
        composeTestRule.onNodeWithText("₹207").assertIsDisplayed()
        composeTestRule.onNodeWithText("₹415").assertIsDisplayed()
        composeTestRule.onNodeWithText("₹1,109").assertIsDisplayed()
        composeTestRule.onNodeWithText("Watch Ad & Get +5 Messages").performScrollTo().assertIsDisplayed()

        composeTestRule.onNodeWithTag("limit_popup_watch_ad_button").performClick()
        assertTrue(watchedAd)

        composeTestRule.onNodeWithTag("limit_popup_upgrade_button").performScrollTo().performClick()
        assertTrue(upgraded)

        composeTestRule.onNodeWithTag("limit_popup_dismiss_button").performScrollTo().performClick()
        assertTrue(dismissed)
    }

    @Test
    fun premiumUpgradePopup_hidesCompletelyWhenPremiumIsActive() {
        composeTestRule.setContent {
            SparkMeetTheme(isPremiumActive = true) {
                PremiumUpgradePopup(
                    trigger = LimitPopupTrigger.SWIPE,
                    planOptions = PlayBillingCoordinator.defaultPlanOptions(countryCode = "IN"),
                    isPremiumActive = true,
                    onUpgrade = {},
                    onWatchRewardedAd = {},
                    onDismiss = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("premium_upgrade_popup").assertDoesNotExist()
    }

    @Test
    fun discoverScreen_freeVsPremiumBehaviorAndSwipeExhaustionBlock() {
        val viewer = UserProfile(userId = "me", name = "Me", interestedIn = "Everyone", onboardingCompleted = true)
        val candidate = UserProfile(userId = "u2", name = "Rhea", city = "Mumbai", gender = "Female")
        var blockedCalls = 0
        var likeCalls = 0

        // Free user with 0 remaining swipes sees quota badge, Spotlight card, and gets blocked on Like tap
        composeTestRule.setContent {
            SparkMeetTheme(isPremiumActive = false) {
                DiscoverScreen(
                    currentUser = viewer,
                    users = listOf(candidate),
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
                    onToggleProfileLike = { likeCalls++ },
                    isPremium = false,
                    remainingSwipes = 0,
                    isSwipeExhausted = true,
                    onSwipeQuotaBlocked = { blockedCalls++ }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("discover_quota_badge").assertIsDisplayed()
        composeTestRule.onNodeWithText("Profile Spotlight").assertIsDisplayed()
        composeTestRule.onNodeWithTag("discover_like_u2").performClick()
        assertEquals(1, blockedCalls)
        assertEquals(0, likeCalls)
    }

    @Test
    fun discoverScreen_hidesQuotaAndSpotlightAdsForPremiumUser() {
        val viewer = UserProfile(
            userId = "vip",
            name = "VIP",
            isPremium = true,
            premiumStatus = true,
            interestedIn = "Everyone",
            onboardingCompleted = true
        )
        val candidate = UserProfile(userId = "u2", name = "Rhea", city = "Mumbai", gender = "Female")

        composeTestRule.setContent {
            SparkMeetTheme(isPremiumActive = true) {
                DiscoverScreen(
                    currentUser = viewer,
                    users = listOf(candidate),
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
                    isPremium = true,
                    remainingSwipes = -1,
                    isSwipeExhausted = false
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("discover_quota_badge").assertDoesNotExist()
        composeTestRule.onNodeWithText("Profile Spotlight").assertDoesNotExist()
    }

    @Test
    fun chatScreen_showsQuotaBadgeForFreeAndHidesForPremium() {
        val me = UserProfile(userId = "me", name = "Me")
        val partner = UserProfile(userId = "p1", name = "Partner")

        composeTestRule.setContent {
            SparkMeetTheme(isPremiumActive = false) {
                ChatScreen(
                    partnerId = "p1",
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
                    onReportUser = { _, _ -> },
                    isPremium = false,
                    remainingMessages = 5,
                    onUpgradePrompt = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("chat_quota_badge").assertIsDisplayed()
        composeTestRule.onNodeWithText("5 free messages left today").assertIsDisplayed()
    }

    @Test
    fun chatScreen_hidesQuotaBadgeForPremium() {
        val me = UserProfile(userId = "me", name = "Me", isPremium = true)
        val partner = UserProfile(userId = "p1", name = "Partner")

        composeTestRule.setContent {
            SparkMeetTheme(isPremiumActive = true) {
                ChatScreen(
                    partnerId = "p1",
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
                    onReportUser = { _, _ -> },
                    isPremium = true,
                    remainingMessages = -1
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("chat_quota_badge").assertDoesNotExist()
    }

    @Test
    fun profileAndPremiumScreens_enforceVipBadgeAndStyleStudioGating() {
        val user = UserProfile(userId = "u1", name = "Aarav", username = "aarav", city = "Pune")
        val pastMs = System.currentTimeMillis() - 86_400_000L
        val futureMs = System.currentTimeMillis() + 86_400_000L

        // Expired entitlement locks VIP customization even though stale flag was true
        val expiredEntitlement = PremiumEntitlementState(
            userId = "u1",
            isPremiumFlag = true,
            premiumStatusFlag = true,
            premiumExpiryDateMs = pastMs,
            isLoaded = true
        )
        assertFalse(expiredEntitlement.isActive)
        assertTrue(expiredEntitlement.isExpired)

        composeTestRule.setContent {
            SparkMeetTheme(isPremiumActive = false) {
                SparkMeetPremiumScreen(
                    entitlement = expiredEntitlement,
                    planOptions = PlayBillingCoordinator.defaultPlanOptions(countryCode = "IN"),
                    purchaseState = PurchaseFlowState.Idle,
                    onBack = {},
                    onSubscribe = {},
                    onRestorePurchases = {},
                    onOpenVisitors = {},
                    onOpenWhoLikedMe = {},
                    onDismissFeedback = {},
                    selectedThemeStyle = PremiumThemeStyle.IMPERIAL_EMERALD,
                    selectedAvatarFrame = PremiumAvatarFrame.SOVEREIGN_HALO,
                    selectedProfileDecoration = PremiumProfileDecoration.FILIGREE_CREST
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("premium_expired_notice").assertIsDisplayed()
        composeTestRule.onNodeWithTag("premium_customization_section").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("theme_option_imperial_emerald").performScrollTo().assertIsNotEnabled()
        composeTestRule.onNodeWithTag("frame_option_sovereign_halo").performScrollTo().assertIsNotEnabled()
        composeTestRule.onNodeWithTag("decoration_option_filigree_crest").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun profileScreen_displaysVipBadgeAndCrestOnlyWhenActivePremium() {
        val user = UserProfile(userId = "u1", name = "Aarav", username = "aarav", city = "Pune", isPremium = true)

        composeTestRule.setContent {
            SparkMeetTheme(
                premiumThemeStyle = PremiumThemeStyle.IMPERIAL_EMERALD,
                isPremiumActive = true
            ) {
                ProfileScreen(
                    currentUser = user,
                    friendsCount = 8,
                    onEditProfile = {},
                    onOpenSettings = {},
                    isPremiumActive = true,
                    avatarFrame = PremiumAvatarFrame.CROWN_CREST,
                    profileDecoration = PremiumProfileDecoration.FILIGREE_CREST
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("profile_decoration_crest").assertIsDisplayed()
        composeTestRule.onNodeWithText("SPARKMEET VIP").assertIsDisplayed()
        composeTestRule.onNodeWithText("ROYAL CREST MEMBER").assertIsDisplayed()
    }

    @Test
    fun premiumScreen_unlocksStyleStudioForActiveSubscriber() {
        val activeEntitlement = PremiumEntitlementState(
            userId = "u1",
            isPremiumFlag = true,
            premiumStatusFlag = true,
            premiumExpiryDateMs = System.currentTimeMillis() + 7 * 86_400_000L,
            isLoaded = true
        )
        assertTrue(activeEntitlement.isActive)

        composeTestRule.setContent {
            SparkMeetTheme(isPremiumActive = true) {
                SparkMeetPremiumScreen(
                    entitlement = activeEntitlement,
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
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("premium_active_expiry").assertIsDisplayed()
        composeTestRule.onNodeWithTag("theme_option_imperial_emerald").performScrollTo().assertIsEnabled()
        composeTestRule.onNodeWithTag("frame_option_sovereign_halo").performScrollTo().assertIsEnabled()
        composeTestRule.onNodeWithTag("decoration_option_filigree_crest").performScrollTo().assertIsEnabled()
    }

    @Test
    fun pricingFallback_indiaUsesUpdatedPricesAndNonIndiaUsesPriceUnavailable() {
        assertEquals("₹207", PremiumPlanDuration.MONTHLY.fallbackPriceForCountry("IN"))
        assertEquals("₹415", PremiumPlanDuration.QUARTERLY.fallbackPriceForCountry("in"))
        assertEquals("₹1,109", PremiumPlanDuration.YEARLY.fallbackPriceForCountry("IN"))
        assertNull(PremiumPlanDuration.MONTHLY.fallbackPriceForCountry("US"))
        assertNull(PremiumPlanDuration.QUARTERLY.fallbackPriceForCountry("GB"))
        assertNull(PremiumPlanDuration.YEARLY.fallbackPriceForCountry(""))

        val usPlans = PlayBillingCoordinator.defaultPlanOptions(countryCode = "US")
        assertEquals(3, usPlans.size)
        assertTrue(usPlans.all { it.isPriceUnavailable && !it.hasDisplayablePrice })

        composeTestRule.setContent {
            SparkMeetTheme(isPremiumActive = false) {
                PremiumUpgradePopup(
                    trigger = LimitPopupTrigger.SWIPE,
                    planOptions = usPlans,
                    isPremiumActive = false,
                    onUpgrade = {},
                    onWatchRewardedAd = {},
                    onDismiss = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onAllNodesWithText(BillingConstants.UNAVAILABLE_PRICE_LABEL).assertCountEquals(3)
        composeTestRule.onNodeWithText("₹207").assertDoesNotExist()
        composeTestRule.onNodeWithText("₹415").assertDoesNotExist()
        composeTestRule.onNodeWithText("₹1,109").assertDoesNotExist()
        composeTestRule.onNodeWithText("Upgrade Now").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun repository_spotlightSessionAndQuotaStatus_parseServerBoostEndTime() = runBlocking {
        val futureBoostEndMs = System.currentTimeMillis() + 30L * 60_000L
        val client = buildMockClient { req, path, body ->
            when (path) {
                "/api/v1/createRewardedAdSession" -> {
                    assertEquals("SPOTLIGHT", body.getString("purpose"))
                    jsonResponse(
                        req,
                        200,
                        """
                        {
                          "success": true,
                          "sessionId": "ssv_spot_1",
                          "status": "PENDING",
                          "userId": "free_u",
                          "purpose": "SPOTLIGHT",
                          "rewardAmount": 30,
                          "expiresAt": 9999999999999
                        }
                        """.trimIndent()
                    )
                }
                "/api/v1/getRewardedAdSessionStatus" -> jsonResponse(
                    req,
                    200,
                    """
                    {
                      "success": true,
                      "sessionId": "ssv_spot_1",
                      "status": "REWARDED",
                      "purpose": "SPOTLIGHT",
                      "userId": "free_u",
                      "rewardAmount": 30,
                      "boostEndTime": $futureBoostEndMs,
                      "spotlightUntil": $futureBoostEndMs,
                      "isBoostActive": true,
                      "dailyMessagesLimit": 20,
                      "dailyMessagesSentCount": 1,
                      "bonusMessagesCount": 0,
                      "remainingMessages": 19,
                      "dailySwipesLimit": 50,
                      "dailySwipesCount": 2,
                      "bonusSwipesCount": 0,
                      "remainingSwipes": 48
                    }
                    """.trimIndent()
                )
                "/api/v1/getQuotaStatus" -> jsonResponse(
                    req,
                    200,
                    """
                    {
                      "success": true,
                      "isPremium": false,
                      "boostEndTime": $futureBoostEndMs,
                      "spotlightUntil": $futureBoostEndMs,
                      "isBoostActive": true,
                      "remainingMessages": 19,
                      "remainingSwipes": 48
                    }
                    """.trimIndent()
                )
                else -> jsonResponse(req, 404, """{"success":false,"error":"Not found"}""")
            }
        }
        val repo = MonetizationRepository(
            workerBaseUrl = TEST_WORKER_URL,
            httpClient = client,
            idTokenProvider = FirebaseIdTokenProvider { "jwt_free" },
            pollDelayMs = 1L,
            maxPollAttempts = 2
        )

        val session = repo.createRewardedAdSession(RewardedAdPurpose.SPOTLIGHT).getOrThrow()
        assertEquals(RewardedAdPurpose.SPOTLIGHT, session.purpose)

        val verified = repo.pollRewardedSessionForReward(session.sessionId).getOrThrow()
        assertEquals(RewardedAdPurpose.SPOTLIGHT, verified.purpose)
        assertEquals(futureBoostEndMs, verified.boostEndTimeMs)
        assertTrue(verified.isBoostActive)
        assertEquals(futureBoostEndMs, verified.quotaStatus?.spotlightUntilMs)
        assertTrue(verified.quotaStatus?.isSpotlightActive == true)

        val quota = repo.getQuotaStatus().getOrThrow()
        assertEquals(futureBoostEndMs, quota.spotlightUntilMs)
        assertTrue(quota.isSpotlightActive)
    }

    @Test
    fun userProfileDetailScreen_enforcesSwipeQuotaOnLikeAndSuperLikeAndAllowsUnlike() {
        val viewer = UserProfile(userId = "me", name = "Me")
        val target = UserProfile(userId = "u2", name = "Rhea", city = "Mumbai", bio = "Coffee & hikes")
        var blockedCount = 0
        var toggleLikeCount = 0
        var superLikeCount = 0

        composeTestRule.setContent {
            SparkMeetTheme(isPremiumActive = false) {
                UserProfileDetailScreen(
                    userId = "u2",
                    currentUser = viewer,
                    loadUser = { target },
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
                    isProfileLiked = false,
                    onToggleProfileLike = { toggleLikeCount++ },
                    onSuperLike = { superLikeCount++ },
                    isSwipeExhausted = true,
                    onSwipeQuotaBlocked = { blockedCount++ }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("user_detail_like_profile_button").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("user_detail_super_like_button").performScrollTo().performClick()
        assertEquals(2, blockedCount)
        assertEquals(0, toggleLikeCount)
        assertEquals(0, superLikeCount)
    }

    @Test
    fun userProfileDetailScreen_allowsUnlikeEvenWhenSwipeQuotaExhausted() {
        val viewer = UserProfile(userId = "me", name = "Me")
        val target = UserProfile(userId = "u2", name = "Rhea", city = "Mumbai")
        var blockedCount = 0
        var toggleLikeCount = 0

        composeTestRule.setContent {
            SparkMeetTheme(isPremiumActive = false) {
                UserProfileDetailScreen(
                    userId = "u2",
                    currentUser = viewer,
                    loadUser = { target },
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
                    isProfileLiked = true,
                    onToggleProfileLike = { toggleLikeCount++ },
                    onSuperLike = {},
                    isSwipeExhausted = true,
                    onSwipeQuotaBlocked = { blockedCount++ }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("user_detail_like_profile_button").performScrollTo().performClick()
        assertEquals(0, blockedCount)
        assertEquals(1, toggleLikeCount)
    }

    @Test
    fun discoverScreen_spotlightBoostUsesServerVerificationAndHidesButtonWhenServerActive() {
        val viewer = UserProfile(userId = "me", name = "Me", interestedIn = "Everyone", onboardingCompleted = true)
        val candidate = UserProfile(userId = "u2", name = "Rhea", city = "Mumbai", gender = "Female")
        var serverBoostRequests = 0
        var legacyUnlockedCalls = 0

        composeTestRule.setContent {
            SparkMeetTheme(isPremiumActive = false) {
                DiscoverScreen(
                    currentUser = viewer,
                    users = listOf(candidate),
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
                    onSpotlightUnlocked = { legacyUnlockedCalls++ },
                    onShowMessage = {},
                    isPremium = false,
                    remainingSwipes = 10,
                    isSwipeExhausted = false,
                    onRequestSpotlightBoost = { serverBoostRequests++ }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("discover_spotlight_boost_button").performClick()
        assertEquals(1, serverBoostRequests)
        assertEquals(0, legacyUnlockedCalls)
    }

    @Test
    fun discoverScreen_spotlightShowsActiveWhenServerTimestampInFuture() {
        val viewer = UserProfile(userId = "me", name = "Me", interestedIn = "Everyone", onboardingCompleted = true)
        val candidate = UserProfile(userId = "u2", name = "Rhea", city = "Mumbai", gender = "Female")

        composeTestRule.setContent {
            SparkMeetTheme(isPremiumActive = false) {
                DiscoverScreen(
                    currentUser = viewer,
                    users = listOf(candidate),
                    searchQuery = "",
                    selectedInterest = null,
                    spotlightUntilMs = System.currentTimeMillis() + 1_800_000L,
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
                    isPremium = false,
                    remainingSwipes = 10,
                    isSwipeExhausted = false,
                    onRequestSpotlightBoost = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Spotlight Active").assertIsDisplayed()
        composeTestRule.onNodeWithTag("discover_spotlight_boost_button").assertDoesNotExist()
    }

    @Test
    fun repository_pollRewardedSessionForReward_clearsTransientErrorWhenPendingAndSurfacesPendingException() = runBlocking {
        var pollCalls = 0
        val client = buildMockClient { req, path, _ ->
            if (path == "/api/v1/getRewardedAdSessionStatus") {
                pollCalls++
                if (pollCalls == 1) {
                    jsonResponse(req, 502, """{"success":false,"error":"Transient gateway timeout"}""")
                } else {
                    jsonResponse(
                        req,
                        200,
                        """
                        {
                          "success": true,
                          "sessionId": "ssv_pending_1",
                          "status": "PENDING",
                          "purpose": "SWIPES",
                          "rewardAmount": 5
                        }
                        """.trimIndent()
                    )
                }
            } else {
                jsonResponse(req, 404, """{"success":false}""")
            }
        }
        val repo = MonetizationRepository(
            workerBaseUrl = TEST_WORKER_URL,
            httpClient = client,
            idTokenProvider = FirebaseIdTokenProvider { "jwt_free" },
            pollDelayMs = 1L,
            maxPollAttempts = 2
        )

        val res = repo.pollRewardedSessionForReward("ssv_pending_1")
        assertTrue(res.isFailure)
        val err = res.exceptionOrNull()
        assertTrue(err is RewardVerificationPendingException)
        assertEquals("ssv_pending_1", (err as RewardVerificationPendingException).sessionId)
    }

    @Test
    fun premiumViewModel_pendingRewardAutoRecheck_stopsBusySpinnerAndCreditsFiveSwipesOnceVerified() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = PremiumViewModel(app)
        var statusPolls = 0
        val client = buildMockClient { req, path, body ->
            when (path) {
                "/api/v1/getRewardedAdSessionStatus" -> {
                    statusPolls++
                    assertEquals("ssv_delay_1", body.optString("sessionId"))
                    if (statusPolls <= 2) {
                        jsonResponse(
                            req,
                            200,
                            """
                            {
                              "success": true,
                              "sessionId": "ssv_delay_1",
                              "status": "PENDING",
                              "purpose": "SWIPES",
                              "rewardAmount": 5,
                              "dailySwipesLimit": 50,
                              "dailySwipesCount": 50,
                              "bonusSwipesCount": 0,
                              "remainingSwipes": 0
                            }
                            """.trimIndent()
                        )
                    } else {
                        jsonResponse(
                            req,
                            200,
                            """
                            {
                              "success": true,
                              "sessionId": "ssv_delay_1",
                              "status": "REWARDED",
                              "purpose": "SWIPES",
                              "rewardAmount": 5,
                              "dailySwipesLimit": 50,
                              "dailySwipesCount": 50,
                              "bonusSwipesCount": 5,
                              "remainingSwipes": 5
                            }
                            """.trimIndent()
                        )
                    }
                }
                "/api/v1/getQuotaStatus" -> jsonResponse(
                    req,
                    200,
                    """
                    {
                      "success": true,
                      "isPremium": false,
                      "dailySwipesLimit": 50,
                      "dailySwipesCount": 50,
                      "bonusSwipesCount": 0,
                      "remainingSwipes": 0
                    }
                    """.trimIndent()
                )
                else -> jsonResponse(req, 404, """{"success":false}""")
            }
        }
        vm.monetizationRepository = MonetizationRepository(
            workerBaseUrl = TEST_WORKER_URL,
            httpClient = client,
            idTokenProvider = FirebaseIdTokenProvider { "jwt_free" },
            pollDelayMs = 1L,
            maxPollAttempts = 2
        )
        vm.pendingRecheckDelaysMs = listOf(10L, 10L)
        vm.seedStateForTesting(
            uid = "u_free_1",
            entitlement = PremiumEntitlementState(userId = "u_free_1", isLoaded = true, isFromCache = false),
            quotaStatus = QuotaStatus(
                isPremium = false,
                dailySwipesLimit = 50,
                dailySwipesCount = 50,
                bonusSwipesCount = 0,
                remainingSwipes = 0,
                isLoaded = true
            )
        )
        vm.showLimitPopup(LimitPopupTrigger.SWIPE)

        val feedbackMessages = mutableListOf<String>()
        vm.handleRewardEarnedForSession(
            session = RewardedAdSessionResult(
                sessionId = "ssv_delay_1",
                userId = "u_free_1",
                purpose = RewardedAdPurpose.SWIPES,
                status = "PENDING",
                rewardAmount = 5
            ),
            purpose = RewardedAdPurpose.SWIPES,
            onFeedback = { feedbackMessages.add(it) }
        )

        // Immediately after initial poll times out, loading spinner stops so popup never hangs
        assertFalse(vm.isRewardedFlowBusy.value)
        assertTrue(vm.rewardedVerificationState.value is RewardedVerificationState.PendingRetry)

        // Drain bounded background rechecks across Dispatchers.IO and Robolectric MainLooper
        repeat(60) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25))
            if (vm.quotaStatus.value.remainingSwipes == 5) return@repeat
            Thread.sleep(15L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(3, statusPolls)
        assertEquals(5, vm.quotaStatus.value.bonusSwipesCount)
        assertEquals(5, vm.quotaStatus.value.remainingSwipes)
        assertFalse(vm.quotaStatus.value.isSwipeExhausted)
        assertFalse(vm.isRewardedFlowBusy.value)
        assertNull(vm.activeLimitPopup.value)
        assertEquals(RewardedVerificationState.Idle, vm.rewardedVerificationState.value)
        assertTrue(feedbackMessages.last().contains("+5 bonus swipes"))
    }

    @Test
    fun premiumViewModel_pendingRewardExhausted_transitionsToFailedWithManualSessionRecheck() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = PremiumViewModel(app)
        var shouldReturnRewarded = false
        val client = buildMockClient { req, path, body ->
            when (path) {
                "/api/v1/getRewardedAdSessionStatus" -> {
                    assertEquals("ssv_manual_1", body.optString("sessionId"))
                    if (!shouldReturnRewarded) {
                        jsonResponse(
                            req,
                            200,
                            """
                            {
                              "success": true,
                              "sessionId": "ssv_manual_1",
                              "status": "PENDING",
                              "purpose": "SWIPES",
                              "rewardAmount": 5,
                              "dailySwipesLimit": 50,
                              "dailySwipesCount": 50,
                              "bonusSwipesCount": 0,
                              "remainingSwipes": 0
                            }
                            """.trimIndent()
                        )
                    } else {
                        jsonResponse(
                            req,
                            200,
                            """
                            {
                              "success": true,
                              "sessionId": "ssv_manual_1",
                              "status": "REWARDED",
                              "purpose": "SWIPES",
                              "rewardAmount": 5,
                              "dailySwipesLimit": 50,
                              "dailySwipesCount": 50,
                              "bonusSwipesCount": 5,
                              "remainingSwipes": 5
                            }
                            """.trimIndent()
                        )
                    }
                }
                "/api/v1/getQuotaStatus" -> jsonResponse(
                    req,
                    200,
                    """
                    {
                      "success": true,
                      "isPremium": false,
                      "dailySwipesLimit": 50,
                      "dailySwipesCount": 50,
                      "bonusSwipesCount": 0,
                      "remainingSwipes": 0
                    }
                    """.trimIndent()
                )
                else -> jsonResponse(req, 404, """{"success":false}""")
            }
        }
        vm.monetizationRepository = MonetizationRepository(
            workerBaseUrl = TEST_WORKER_URL,
            httpClient = client,
            idTokenProvider = FirebaseIdTokenProvider { "jwt_free" },
            pollDelayMs = 1L,
            maxPollAttempts = 2
        )
        vm.pendingRecheckDelaysMs = listOf(10L)
        vm.seedStateForTesting(
            uid = "u_free_2",
            entitlement = PremiumEntitlementState(userId = "u_free_2", isLoaded = true, isFromCache = false),
            quotaStatus = QuotaStatus(
                isPremium = false,
                dailySwipesLimit = 50,
                dailySwipesCount = 50,
                bonusSwipesCount = 0,
                remainingSwipes = 0,
                isLoaded = true
            )
        )
        vm.showLimitPopup(LimitPopupTrigger.SWIPE)

        val feedback = mutableListOf<String>()
        vm.handleRewardEarnedForSession(
            session = RewardedAdSessionResult(
                sessionId = "ssv_manual_1",
                userId = "u_free_2",
                purpose = RewardedAdPurpose.SWIPES,
                status = "PENDING",
                rewardAmount = 5
            ),
            purpose = RewardedAdPurpose.SWIPES,
            onFeedback = { feedback.add(it) }
        )

        repeat(60) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25))
            if (vm.rewardedVerificationState.value is RewardedVerificationState.Failed) return@repeat
            Thread.sleep(15L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val failedState = vm.rewardedVerificationState.value
        assertTrue(failedState is RewardedVerificationState.Failed)
        assertTrue((failedState as RewardedVerificationState.Failed).canRecheckSession)
        assertEquals("ssv_manual_1", failedState.sessionId)
        assertFalse(vm.isRewardedFlowBusy.value)
        // Must NEVER grant unverified swipes while still PENDING
        assertEquals(0, vm.quotaStatus.value.remainingSwipes)

        // Now AdMob SSV arrives on server and user taps Retry Verification on the same session
        shouldReturnRewarded = true
        vm.recheckPendingRewardedSession { feedback.add(it) }
        repeat(60) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25))
            if (vm.quotaStatus.value.remainingSwipes == 5) return@repeat
            Thread.sleep(15L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(5, vm.quotaStatus.value.bonusSwipesCount)
        assertEquals(5, vm.quotaStatus.value.remainingSwipes)
        assertNull(vm.activeLimitPopup.value)
        assertEquals(RewardedVerificationState.Idle, vm.rewardedVerificationState.value)
        assertFalse(vm.isRewardedFlowBusy.value)
    }

    @Test
    fun premiumUpgradePopup_displaysRetryVerificationBannerAndInvokesRecheckCallback() {
        var recheckClicked = 0
        var watchAdClicked = 0

        composeTestRule.setContent {
            SparkMeetTheme(isPremiumActive = false) {
                PremiumUpgradePopup(
                    trigger = LimitPopupTrigger.SWIPE,
                    planOptions = PlayBillingCoordinator.defaultPlanOptions(countryCode = "IN"),
                    isPremiumActive = false,
                    isUpgradeBusy = false,
                    isRewardedAdBusy = false,
                    rewardedVerificationState = RewardedVerificationState.Failed(
                        sessionId = "ssv_retry_ui",
                        purpose = RewardedAdPurpose.SWIPES,
                        message = "AdMob verification timed out. Tap Retry Verification to recheck without rewatching.",
                        canRecheckSession = true
                    ),
                    onUpgrade = {},
                    onWatchRewardedAd = { watchAdClicked++ },
                    onRecheckPendingReward = { recheckClicked++ },
                    onViewAllPlans = {},
                    onDismiss = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("limit_popup_reward_status_banner").assertIsDisplayed()
        composeTestRule.onNodeWithTag("limit_popup_watch_ad_button").assertIsEnabled()
        composeTestRule.onNodeWithTag("limit_popup_dismiss_button").assertIsEnabled()
        composeTestRule.onNodeWithText("Retry Verification").assertIsDisplayed().performClick()

        assertEquals(1, recheckClicked)
        assertEquals(0, watchAdClicked)
    }

    @Test
    fun premiumViewModel_swipeRewardedAd_grantsFiveSwipesOnceOnlyWhenOnUserEarnedRewardFires() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val adMobManager = AdMobManager.getInstance(app)
        adMobManager.updateEntitlementStatus(AdEntitlementStatus.FREE)
        val vm = PremiumViewModel(app)
        var ssvBackendCalls = 0
        val client = buildMockClient { req, path, _ ->
            if (path.contains("RewardedAdSession")) {
                ssvBackendCalls++
            }
            jsonResponse(req, 500, """{"success":false,"error":"Should not call SSV"}""")
        }
        vm.monetizationRepository = MonetizationRepository(
            workerBaseUrl = TEST_WORKER_URL,
            httpClient = client,
            idTokenProvider = FirebaseIdTokenProvider { "jwt_free" }
        )
        vm.seedStateForTesting(
            uid = "u_client_reward_1",
            entitlement = PremiumEntitlementState(userId = "u_client_reward_1", isLoaded = true, isFromCache = false),
            quotaStatus = QuotaStatus(
                isPremium = false,
                dailySwipesLimit = 50,
                dailySwipesCount = 50,
                bonusSwipesCount = 0,
                remainingSwipes = 0,
                isLoaded = true
            )
        )
        vm.showLimitPopup(LimitPopupTrigger.SWIPE)

        val rewardItem = object : RewardItem {
            override fun getAmount(): Int = 5
            override fun getType(): String = "swipes"
        }
        val feedback = mutableListOf<String>()
        try {
            adMobManager.testRewardedAdLauncher = { listener, onAdClosed, _ ->
                // Simulate duplicate SDK callback + close on the same ad impression.
                listener.onUserEarnedReward(rewardItem)
                listener.onUserEarnedReward(rewardItem)
                onAdClosed()
            }

            vm.startRewardedAdForQuota(
                activity = composeTestRule.activity,
                adMobManager = adMobManager,
                purpose = RewardedAdPurpose.SWIPES,
                onFeedback = { feedback.add(it) }
            )
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertEquals(0, ssvBackendCalls)
            assertEquals(5, vm.quotaStatus.value.bonusSwipesCount)
            assertEquals(5, vm.quotaStatus.value.remainingSwipes)
            assertFalse(vm.quotaStatus.value.isSwipeExhausted)
            assertFalse(vm.isRewardedFlowBusy.value)
            assertEquals(RewardedVerificationState.Idle, vm.rewardedVerificationState.value)
            assertNull(vm.activeLimitPopup.value)
            assertEquals(1, feedback.size)
            assertTrue(feedback.single().contains("+5 bonus swipes"))
        } finally {
            adMobManager.testRewardedAdLauncher = null
        }
    }

    @Test
    fun premiumViewModel_swipeRewardedAd_grantsZeroWhenDismissedFailedOrNotReady() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val adMobManager = AdMobManager.getInstance(app)
        adMobManager.updateEntitlementStatus(AdEntitlementStatus.FREE)
        val vm = PremiumViewModel(app)
        vm.seedStateForTesting(
            uid = "u_client_reward_zero",
            entitlement = PremiumEntitlementState(userId = "u_client_reward_zero", isLoaded = true, isFromCache = false),
            quotaStatus = QuotaStatus(
                isPremium = false,
                dailySwipesLimit = 50,
                dailySwipesCount = 50,
                bonusSwipesCount = 0,
                remainingSwipes = 0,
                isLoaded = true
            )
        )
        vm.showLimitPopup(LimitPopupTrigger.SWIPE)

        val feedback = mutableListOf<String>()
        try {
            // 1. Ad closed/dismissed early before OnUserEarnedRewardListener fired.
            adMobManager.testRewardedAdLauncher = { _, onAdClosed, _ ->
                onAdClosed()
            }
            vm.startRewardedAdForQuota(
                activity = composeTestRule.activity,
                adMobManager = adMobManager,
                purpose = RewardedAdPurpose.SWIPES,
                onFeedback = { feedback.add(it) }
            )
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertEquals(0, vm.quotaStatus.value.remainingSwipes)
            assertEquals(0, vm.quotaStatus.value.bonusSwipesCount)
            assertFalse(vm.isRewardedFlowBusy.value)
            assertEquals(RewardedVerificationState.Idle, vm.rewardedVerificationState.value)

            // 2. Ad failed to show.
            adMobManager.testRewardedAdLauncher = { _, _, onAdFailedToShow ->
                onAdFailedToShow()
            }
            vm.startRewardedAdForQuota(
                activity = composeTestRule.activity,
                adMobManager = adMobManager,
                purpose = RewardedAdPurpose.SWIPES,
                onFeedback = { feedback.add(it) }
            )
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertEquals(0, vm.quotaStatus.value.remainingSwipes)
            assertEquals(0, vm.quotaStatus.value.bonusSwipesCount)
            assertFalse(vm.isRewardedFlowBusy.value)
            assertEquals(RewardedVerificationState.Idle, vm.rewardedVerificationState.value)

            // 3. Ad failed to load / not ready (no loaded ad in AdMobManager).
            adMobManager.testRewardedAdLauncher = null
            vm.startRewardedAdForQuota(
                activity = composeTestRule.activity,
                adMobManager = adMobManager,
                purpose = RewardedAdPurpose.SWIPES,
                onFeedback = { feedback.add(it) }
            )
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertEquals(0, vm.quotaStatus.value.remainingSwipes)
            assertEquals(0, vm.quotaStatus.value.bonusSwipesCount)
            assertFalse(vm.isRewardedFlowBusy.value)
            assertEquals(RewardedVerificationState.Idle, vm.rewardedVerificationState.value)
        } finally {
            adMobManager.testRewardedAdLauncher = null
        }

        // Direct AdMobManager OnUserEarnedRewardListener guard check
        val fired = AtomicBoolean(false)
        var calls = 0
        val listener = adMobManager.buildRewardEarnedListener(fired) { calls++ }
        val rewardItem = object : RewardItem {
            override fun getAmount(): Int = 5
            override fun getType(): String = "swipes"
        }
        listener.onUserEarnedReward(rewardItem)
        listener.onUserEarnedReward(rewardItem)
        assertEquals(1, calls)
    }

    @Test
    fun premiumViewModel_swipeRewardedAd_consumesFiveSwipesCleanlyAndReopensLimitOnSixth() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val adMobManager = AdMobManager.getInstance(app)
        adMobManager.updateEntitlementStatus(AdEntitlementStatus.FREE)
        val vm = PremiumViewModel(app)
        val client = buildMockClient { req, path, _ ->
            when (path) {
                "/api/v1/performSwipeAction" -> jsonResponse(
                    req,
                    429,
                    """
                    {
                      "success": false,
                      "code": "SWIPE_QUOTA_EXCEEDED",
                      "error": "Daily swipe limit reached.",
                      "details": {
                        "quotaType": "SWIPES",
                        "dailyLimit": 50,
                        "dailyUsed": 50,
                        "bonusRemaining": 0,
                        "remainingSwipes": 0
                      }
                    }
                    """.trimIndent()
                )
                "/api/v1/getQuotaStatus" -> jsonResponse(
                    req,
                    200,
                    """
                    {
                      "success": true,
                      "isPremium": false,
                      "dailySwipesLimit": 50,
                      "dailySwipesCount": 50,
                      "bonusSwipesCount": 0,
                      "remainingSwipes": 0
                    }
                    """.trimIndent()
                )
                else -> jsonResponse(req, 404, """{"success":false}""")
            }
        }
        vm.monetizationRepository = MonetizationRepository(
            workerBaseUrl = TEST_WORKER_URL,
            httpClient = client,
            idTokenProvider = FirebaseIdTokenProvider { "jwt_free" }
        )
        vm.seedStateForTesting(
            uid = "u_client_swipe_consume",
            entitlement = PremiumEntitlementState(userId = "u_client_swipe_consume", isLoaded = true, isFromCache = false),
            quotaStatus = QuotaStatus(
                isPremium = false,
                dailySwipesLimit = 50,
                dailySwipesCount = 50,
                bonusSwipesCount = 0,
                remainingSwipes = 0,
                isLoaded = true
            )
        )
        vm.showLimitPopup(LimitPopupTrigger.SWIPE)

        val rewardItem = object : RewardItem {
            override fun getAmount(): Int = 5
            override fun getType(): String = "swipes"
        }
        try {
            adMobManager.testRewardedAdLauncher = { listener, onAdClosed, _ ->
                listener.onUserEarnedReward(rewardItem)
                onAdClosed()
            }
            vm.startRewardedAdForQuota(
                activity = composeTestRule.activity,
                adMobManager = adMobManager,
                purpose = RewardedAdPurpose.SWIPES,
                onFeedback = {}
            )
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        } finally {
            adMobManager.testRewardedAdLauncher = null
        }

        assertEquals(5, vm.quotaStatus.value.remainingSwipes)

        // Swipes 1 & 2 succeed via client-side bonus
        var swipeSuccessCount = 0
        repeat(2) { idx ->
            vm.performDiscoverSwipe(
                target = UserProfile(userId = "target_$idx", name = "User $idx"),
                action = "LIKE",
                onSuccess = { swipeSuccessCount++ }
            )
            repeat(20) {
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
                Thread.sleep(5L)
            }
        }
        assertEquals(2, swipeSuccessCount)
        assertEquals(3, vm.quotaStatus.value.remainingSwipes)

        // Background quota refresh must preserve the remaining 3 client-granted swipes
        vm.refreshQuotaStatus()
        repeat(20) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            Thread.sleep(5L)
        }
        assertEquals(3, vm.quotaStatus.value.remainingSwipes)
        assertNull(vm.activeLimitPopup.value)

        // Swipes 3..5 consume the remaining 3 bonus swipes
        for (idx in 2..4) {
            vm.performDiscoverSwipe(
                target = UserProfile(userId = "target_$idx", name = "User $idx"),
                action = "PASS",
                onSuccess = { swipeSuccessCount++ }
            )
            repeat(20) {
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
                Thread.sleep(5L)
            }
        }
        assertEquals(5, swipeSuccessCount)
        assertEquals(0, vm.quotaStatus.value.remainingSwipes)
        assertTrue(vm.quotaStatus.value.isSwipeExhausted)

        // 6th swipe must block and reopen the swipe limit popup
        var blockedCount = 0
        vm.performDiscoverSwipe(
            target = UserProfile(userId = "target_5", name = "User 5"),
            action = "LIKE",
            onSuccess = { swipeSuccessCount++ },
            onQuotaBlocked = { blockedCount++ }
        )
        assertEquals(5, swipeSuccessCount)
        assertEquals(1, blockedCount)
        assertEquals(LimitPopupTrigger.SWIPE, vm.activeLimitPopup.value)
    }
}
