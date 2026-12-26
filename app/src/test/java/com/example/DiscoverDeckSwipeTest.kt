package com.example

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.LimitPopupTrigger
import com.example.data.model.PremiumEntitlementState
import com.example.data.model.QuotaStatus
import com.example.data.model.UserProfile
import com.example.data.repository.FirebaseIdTokenProvider
import com.example.data.repository.MonetizationRepository
import com.example.ui.components.DiscoverSwipeAction
import com.example.ui.screens.DiscoverScreen
import com.example.ui.theme.SparkMeetTheme
import com.example.ui.viewmodel.PremiumViewModel
import com.example.ui.viewmodel.SocialHubViewModel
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class DiscoverDeckSwipeTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private val viewer = UserProfile(
        userId = "me_uid",
        username = "aarav",
        name = "Aarav",
        gender = "Male",
        interestedIn = "Everyone",
        onboardingCompleted = true
    )

    private val deckUsers = listOf(
        UserProfile(
            userId = "u1",
            name = "Ananya",
            gender = "Female",
            birthDate = "1998-04-12",
            city = "Pune",
            bio = "Coffee & architecture",
            interests = listOf("Coffee", "Travel")
        ),
        UserProfile(
            userId = "u2",
            name = "Meera",
            gender = "Female",
            birthDate = "1997-08-21",
            city = "Mumbai",
            bio = "Live jazz & books",
            interests = listOf("Music", "Reading")
        ),
        UserProfile(
            userId = "u3",
            name = "Kavya",
            gender = "Female",
            birthDate = "1999-01-19",
            city = "Bengaluru",
            bio = "Trail runner",
            interests = listOf("Fitness", "Outdoors")
        ),
        UserProfile(
            userId = "u4",
            name = "Riya",
            gender = "Female",
            birthDate = "1996-11-05",
            city = "Delhi",
            bio = "Design & ceramics",
            interests = listOf("Art", "Design")
        )
    )

    private fun jsonResponse(request: Request, code: Int, jsonBody: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Error")
            .body(jsonBody.toResponseBody("application/json; charset=utf-8".toMediaType()))
            .build()

    private fun waitUntilWithLooper(timeoutMs: Long = 4000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            if (System.currentTimeMillis() > deadline) {
                throw AssertionError("Condition not satisfied within ${timeoutMs}ms")
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeTestRule.waitForIdle()
            Thread.sleep(15L)
        }
    }

    @Test
    fun discoverDeck_displaysOneCardAtATime_andPreventsVerticalFeedScrolling() {
        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                DiscoverScreen(
                    currentUser = viewer,
                    users = deckUsers,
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
                    onSwipeActionResult = { _, _, onComplete -> onComplete(true) },
                    onSwipeExitComplete = { _, _ -> }
                )
            }
        }
        composeTestRule.waitForIdle()

        // Only u1 is active; u2 is behind as non-interactive preview; u3/u4 are not rendered in a vertical list
        composeTestRule.onNodeWithTag("discover_user_u1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("discover_user_u2").assertDoesNotExist()
        composeTestRule.onNodeWithTag("discover_user_u3").assertDoesNotExist()
        composeTestRule.onNodeWithTag("discover_next_preview_u2").assertExists()

        // Vertical swipe up and down must NOT scroll through profiles
        composeTestRule.onNodeWithTag("discover_user_u1").performTouchInput { swipeUp() }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("discover_user_u1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("discover_user_u2").assertDoesNotExist()

        composeTestRule.onNodeWithTag("discover_card_deck").performTouchInput { swipeDown() }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("discover_user_u1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("discover_user_u2").assertDoesNotExist()
    }

    @Test
    fun discoverDeck_swipeRightSwipeLeftAndButtons_advanceThroughProfilesInOrder() {
        var remainingUsers by mutableStateOf(deckUsers)
        val recordedActions = mutableListOf<Pair<String, DiscoverSwipeAction>>()

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                DiscoverScreen(
                    currentUser = viewer,
                    users = remainingUsers,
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
                    onSwipeActionResult = { target, action, onComplete ->
                        recordedActions.add(target.userId to action)
                        onComplete(true)
                    },
                    onSwipeExitComplete = { target, _ ->
                        remainingUsers = remainingUsers.filterNot { it.userId == target.userId }
                    }
                )
            }
        }
        composeTestRule.waitForIdle()

        // 1. Swipe RIGHT on u1 -> LIKE -> advances to u2
        composeTestRule.onNodeWithTag("discover_user_u1").performTouchInput { swipeRight() }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("discover_user_u1").assertDoesNotExist()
        composeTestRule.onNodeWithTag("discover_user_u2").assertIsDisplayed()

        // 2. Swipe LEFT on u2 -> PASS -> advances to u3
        composeTestRule.onNodeWithTag("discover_user_u2").performTouchInput { swipeLeft() }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("discover_user_u2").assertDoesNotExist()
        composeTestRule.onNodeWithTag("discover_user_u3").assertIsDisplayed()

        // 3. Super Like button on u3 -> SUPER_LIKE -> advances to u4
        composeTestRule.onNodeWithTag("discover_super_like_u3").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("discover_user_u3").assertDoesNotExist()
        composeTestRule.onNodeWithTag("discover_user_u4").assertIsDisplayed()

        // 4. Pass button on u4 -> PASS -> reaches empty state cleanly
        composeTestRule.onNodeWithTag("discover_pass_u4").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("discover_user_u4").assertDoesNotExist()

        assertEquals(
            listOf(
                "u1" to DiscoverSwipeAction.LIKE,
                "u2" to DiscoverSwipeAction.PASS,
                "u3" to DiscoverSwipeAction.SUPER_LIKE,
                "u4" to DiscoverSwipeAction.PASS
            ),
            recordedActions
        )
    }

    @Test
    fun discoverDeck_quotaBlockedOrFailedSwipe_keepsCurrentCardAndBlocksDuplicateRequests() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = PremiumViewModel(app)
        val swipeCalls = AtomicInteger(0)
        val gateLatch = CountDownLatch(1)
        var shouldFailNextCall = false

        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                if (path == "/api/v1/performSwipeAction") {
                    swipeCalls.incrementAndGet()
                    gateLatch.await(2, TimeUnit.SECONDS)
                    val buffer = Buffer()
                    req.body?.writeTo(buffer)
                    val body = JSONObject(buffer.readUtf8())
                    if (shouldFailNextCall) {
                        jsonResponse(req, 500, """{"success":false,"error":"Temporary server error"}""")
                    } else {
                        val action = body.optString("action", "LIKE")
                        jsonResponse(
                            req,
                            200,
                            """
                            {
                              "success": true,
                              "isMutual": false,
                              "matchId": "",
                              "isPremium": false,
                              "dailySwipesLimit": 50,
                              "dailySwipesCount": 49,
                              "dailyLikesCount": ${if (action == "PASS") 10 else 11},
                              "bonusSwipesCount": 0,
                              "remainingSwipes": 1
                            }
                            """.trimIndent()
                        )
                    }
                } else {
                    jsonResponse(req, 404, """{"success":false}""")
                }
            })
            .build()

        vm.monetizationRepository = MonetizationRepository(
            workerBaseUrl = "https://discover-deck-test.invalid",
            httpClient = client,
            idTokenProvider = FirebaseIdTokenProvider { "jwt_free" }
        )
        vm.seedStateForTesting(
            uid = viewer.userId,
            entitlement = PremiumEntitlementState(userId = viewer.userId, isLoaded = true, isFromCache = false),
            quotaStatus = QuotaStatus(
                isPremium = false,
                dailySwipesLimit = 50,
                dailySwipesCount = 48,
                bonusSwipesCount = 0,
                remainingSwipes = 2,
                isLoaded = true
            )
        )

        var remainingUsers by mutableStateOf(deckUsers.take(3))
        var quotaBlockedCount = 0

        composeTestRule.setContent {
            val quota by vm.quotaStatus.collectAsStateWithLifecycle()
            SparkMeetTheme(darkTheme = true) {
                DiscoverScreen(
                    currentUser = viewer,
                    users = remainingUsers,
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
                    remainingSwipes = quota.remainingSwipes,
                    isSwipeExhausted = quota.isLoaded && quota.isSwipeExhausted,
                    onSwipeQuotaBlocked = {
                        quotaBlockedCount++
                        vm.showLimitPopup(LimitPopupTrigger.SWIPE)
                    },
                    onSwipeActionResult = { target, action, onComplete ->
                        vm.performDiscoverSwipe(
                            target = target,
                            action = action.name,
                            onSuccess = { onComplete(true) },
                            onQuotaBlocked = { onComplete(false) },
                            onError = { onComplete(false) },
                            onDuplicate = { onComplete(false) }
                        )
                    },
                    onSwipeExitComplete = { target, _ ->
                        remainingUsers = remainingUsers.filterNot { it.userId == target.userId }
                    }
                )
            }
        }
        composeTestRule.waitForIdle()

        // Tap Like rapidly + swipe while first request is held in flight -> only 1 backend call fires
        composeTestRule.onNodeWithTag("discover_like_u1").performClick()
        composeTestRule.onNodeWithTag("discover_pass_u1").performClick()
        composeTestRule.onNodeWithTag("discover_like_u1").performClick()
        gateLatch.countDown()

        waitUntilWithLooper {
            remainingUsers.firstOrNull()?.userId == "u2"
        }
        composeTestRule.waitForIdle()
        assertEquals(1, swipeCalls.get())
        assertEquals(1, vm.quotaStatus.value.remainingSwipes)
        composeTestRule.onNodeWithTag("discover_user_u2").assertIsDisplayed()

        // Next swipe fails on server -> u2 must remain visible (never skipped on error)
        shouldFailNextCall = true
        composeTestRule.onNodeWithTag("discover_user_u2").performTouchInput { swipeLeft() }
        waitUntilWithLooper {
            swipeCalls.get() >= 2
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        composeTestRule.waitForIdle()
        assertEquals("u2", remainingUsers.first().userId)
        composeTestRule.onNodeWithTag("discover_user_u2").assertIsDisplayed()

        // When quota is exhausted (0 remaining), swiping u2 blocks immediately and opens quota popup
        vm.seedStateForTesting(
            uid = viewer.userId,
            entitlement = PremiumEntitlementState(userId = viewer.userId, isLoaded = true, isFromCache = false),
            quotaStatus = QuotaStatus(
                isPremium = false,
                dailySwipesLimit = 50,
                dailySwipesCount = 50,
                bonusSwipesCount = 0,
                remainingSwipes = 0,
                isLoaded = true
            )
        )
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("discover_user_u2").performTouchInput { swipeRight() }
        composeTestRule.waitForIdle()

        assertEquals(1, quotaBlockedCount)
        assertEquals(2, swipeCalls.get()) // No extra backend swipe attempted when exhausted
        assertEquals(LimitPopupTrigger.SWIPE, vm.activeLimitPopup.value)
        assertEquals("u2", remainingUsers.first().userId)
        composeTestRule.onNodeWithTag("discover_user_u2").assertIsDisplayed()
    }

    @Test
    fun discoverDeck_premiumUser_swipesUnlimitedWithoutQuotaEnforcement() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = PremiumViewModel(app)
        val swipeCalls = AtomicInteger(0)

        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                swipeCalls.incrementAndGet()
                jsonResponse(
                    req,
                    200,
                    """
                    {
                      "success": true,
                      "isMutual": false,
                      "matchId": "",
                      "isPremium": true,
                      "dailySwipesLimit": -1,
                      "dailySwipesCount": ${swipeCalls.get()},
                      "dailyLikesCount": ${swipeCalls.get()},
                      "bonusSwipesCount": 0,
                      "remainingSwipes": -1
                    }
                    """.trimIndent()
                )
            })
            .build()

        vm.monetizationRepository = MonetizationRepository(
            workerBaseUrl = "https://discover-premium-test.invalid",
            httpClient = client,
            idTokenProvider = FirebaseIdTokenProvider { "jwt_premium" }
        )
        val futureExpiry = System.currentTimeMillis() + 86_400_000L
        vm.seedStateForTesting(
            uid = viewer.userId,
            entitlement = PremiumEntitlementState(
                userId = viewer.userId,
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
                dailySwipesLimit = -1,
                dailySwipesCount = 120,
                bonusSwipesCount = 0,
                remainingSwipes = -1,
                isLoaded = true
            )
        )

        var remainingUsers by mutableStateOf(deckUsers)
        var quotaBlockedCount = 0

        composeTestRule.setContent {
            val quota by vm.quotaStatus.collectAsStateWithLifecycle()
            SparkMeetTheme(darkTheme = true, isPremiumActive = true) {
                DiscoverScreen(
                    currentUser = viewer.copy(isPremium = true, premiumStatus = true),
                    users = remainingUsers,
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
                    canShowAds = false,
                    remainingSwipes = null,
                    isSwipeExhausted = quota.isSwipeExhausted,
                    onSwipeQuotaBlocked = { quotaBlockedCount++ },
                    onSwipeActionResult = { target, action, onComplete ->
                        vm.performDiscoverSwipe(
                            target = target,
                            action = action.name,
                            onSuccess = { onComplete(true) },
                            onQuotaBlocked = { onComplete(false) },
                            onError = { onComplete(false) },
                            onDuplicate = { onComplete(false) }
                        )
                    },
                    onSwipeExitComplete = { target, _ ->
                        remainingUsers = remainingUsers.filterNot { it.userId == target.userId }
                    }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("discover_quota_badge").assertDoesNotExist()

        composeTestRule.onNodeWithTag("discover_user_u1").performTouchInput { swipeRight() }
        waitUntilWithLooper {
            remainingUsers.firstOrNull()?.userId == "u2"
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("discover_user_u2").performTouchInput { swipeLeft() }
        waitUntilWithLooper {
            remainingUsers.firstOrNull()?.userId == "u3"
        }
        composeTestRule.waitForIdle()

        assertEquals(2, swipeCalls.get())
        assertEquals(0, quotaBlockedCount)
        assertNull(vm.activeLimitPopup.value)
        assertTrue(vm.quotaStatus.value.isPremium)
        composeTestRule.onNodeWithTag("discover_user_u3").assertIsDisplayed()
    }

    @Test
    fun discoverDeck_navigatingAwayDuringInFlightLikeSuperLikeAndPass_commitsOutcomeAndUpdatesDeckOnReturn() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val premiumVm = PremiumViewModel(app)
        val socialVm = SocialHubViewModel(app)
        val swipeCalls = AtomicInteger(0)
        val inFlightLatchRef = AtomicReference(CountDownLatch(1))

        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                if (req.url.encodedPath == "/api/v1/performSwipeAction") {
                    val callNumber = swipeCalls.incrementAndGet()
                    inFlightLatchRef.get().await(3, TimeUnit.SECONDS)
                    val buffer = Buffer()
                    req.body?.writeTo(buffer)
                    val body = JSONObject(buffer.readUtf8())
                    val action = body.optString("action", "LIKE")
                    jsonResponse(
                        req,
                        200,
                        """
                        {
                          "success": true,
                          "isMutual": false,
                          "matchId": "",
                          "isPremium": false,
                          "dailySwipesLimit": 50,
                          "dailySwipesCount": $callNumber,
                          "dailyLikesCount": ${if (action == "PASS") 0 else callNumber},
                          "bonusSwipesCount": 0,
                          "remainingSwipes": ${50 - callNumber}
                        }
                        """.trimIndent()
                    )
                } else {
                    jsonResponse(req, 404, """{"success":false}""")
                }
            })
            .build()

        premiumVm.monetizationRepository = MonetizationRepository(
            workerBaseUrl = "https://discover-nav-test.invalid",
            httpClient = client,
            idTokenProvider = FirebaseIdTokenProvider { "jwt_free" }
        )
        premiumVm.seedStateForTesting(
            uid = viewer.userId,
            entitlement = PremiumEntitlementState(userId = viewer.userId, isLoaded = true, isFromCache = false),
            quotaStatus = QuotaStatus(
                isPremium = false,
                dailySwipesLimit = 50,
                dailySwipesCount = 0,
                bonusSwipesCount = 0,
                remainingSwipes = 50,
                isLoaded = true
            )
        )
        socialVm.seedDiscoverUsersForTesting(deckUsers, viewerPreference = viewer.interestedIn)

        var showDiscover by mutableStateOf(true)

        composeTestRule.setContent {
            val users by socialVm.discoverUsers.collectAsStateWithLifecycle()
            val dismissed by socialVm.dismissedDiscoverIds.collectAsStateWithLifecycle()
            val quota by premiumVm.quotaStatus.collectAsStateWithLifecycle()
            SparkMeetTheme(darkTheme = true) {
                if (showDiscover) {
                    DiscoverScreen(
                        currentUser = viewer,
                        users = users,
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
                        passedCount = dismissed.size,
                        onResetPassedProfiles = { socialVm.resetPassedProfiles() },
                        remainingSwipes = quota.remainingSwipes,
                        isSwipeExhausted = quota.isLoaded && quota.isSwipeExhausted,
                        onSwipeActionWithLifecycle = { target, action, exitOrDisposedGate, onComplete ->
                            premiumVm.performDiscoverSwipe(
                                target = target,
                                action = action.name,
                                onSuccess = {
                                    socialVm.recordSwipeOutcome(
                                        targetUid = target.userId,
                                        isPass = action == DiscoverSwipeAction.PASS,
                                        commitGate = exitOrDisposedGate
                                    )
                                    onComplete(true)
                                },
                                onQuotaBlocked = { onComplete(false) },
                                onError = { onComplete(false) },
                                onDuplicate = { onComplete(false) }
                            )
                        }
                    )
                } else {
                    Text(
                        text = "Other Tab",
                        modifier = Modifier.testTag("other_tab_screen")
                    )
                }
            }
        }
        waitUntilWithLooper {
            socialVm.discoverUsers.value.firstOrNull()?.userId == "u1"
        }
        composeTestRule.onNodeWithTag("discover_user_u1").assertIsDisplayed()

        // 1. Swipe RIGHT (LIKE) on u1, navigate away before Worker responds, then release Worker response
        composeTestRule.onNodeWithTag("discover_user_u1").performTouchInput { swipeRight() }
        waitUntilWithLooper { swipeCalls.get() == 1 }
        showDiscover = false
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("other_tab_screen").assertIsDisplayed()
        composeTestRule.onNodeWithTag("discover_screen").assertDoesNotExist()

        inFlightLatchRef.get().countDown()
        waitUntilWithLooper { "u1" in socialVm.actedDiscoverIds.value }
        assertEquals(1, swipeCalls.get())
        assertTrue(socialVm.dismissedDiscoverIds.value.isEmpty())

        // Return to Discover -> u1 must NOT reappear, u2 is now top card, rewind count stays 0
        showDiscover = true
        waitUntilWithLooper { socialVm.discoverUsers.value.firstOrNull()?.userId == "u2" }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("discover_user_u1").assertDoesNotExist()
        composeTestRule.onNodeWithTag("discover_user_u2").assertIsDisplayed()
        assertTrue(socialVm.dismissedDiscoverIds.value.isEmpty())

        // 2. Tap SUPER_LIKE on u2, navigate away before Worker responds, then release Worker response
        inFlightLatchRef.set(CountDownLatch(1))
        composeTestRule.onNodeWithTag("discover_super_like_u2").performClick()
        waitUntilWithLooper { swipeCalls.get() == 2 }
        showDiscover = false
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("other_tab_screen").assertIsDisplayed()

        inFlightLatchRef.get().countDown()
        waitUntilWithLooper { "u2" in socialVm.actedDiscoverIds.value }
        assertEquals(2, swipeCalls.get())
        assertTrue(socialVm.dismissedDiscoverIds.value.isEmpty())

        // Return to Discover -> u2 is gone, u3 is top card, and SUPER_LIKE did NOT increment dismissed counter
        showDiscover = true
        waitUntilWithLooper { socialVm.discoverUsers.value.firstOrNull()?.userId == "u3" }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("discover_user_u2").assertDoesNotExist()
        composeTestRule.onNodeWithTag("discover_user_u3").assertIsDisplayed()
        assertTrue(socialVm.dismissedDiscoverIds.value.isEmpty())

        // 3. Swipe LEFT (PASS) on u3, navigate away before Worker responds, then release Worker response
        inFlightLatchRef.set(CountDownLatch(1))
        composeTestRule.onNodeWithTag("discover_user_u3").performTouchInput { swipeLeft() }
        waitUntilWithLooper { swipeCalls.get() == 3 }
        showDiscover = false
        composeTestRule.waitForIdle()

        inFlightLatchRef.get().countDown()
        waitUntilWithLooper { "u3" in socialVm.dismissedDiscoverIds.value }
        assertEquals(3, swipeCalls.get())
        assertEquals(setOf("u3"), socialVm.dismissedDiscoverIds.value)
        assertEquals(setOf("u1", "u2"), socialVm.actedDiscoverIds.value)

        // Return to Discover -> u3 is gone, u4 is top card, only PASS incremented dismissed counter
        showDiscover = true
        waitUntilWithLooper { socialVm.discoverUsers.value.firstOrNull()?.userId == "u4" }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("discover_user_u3").assertDoesNotExist()
        composeTestRule.onNodeWithTag("discover_user_u4").assertIsDisplayed()
    }

    @Test
    fun discoverDeck_navigatingAwayDuringFailedOrQuotaBlockedSwipe_retainsProfileOnReturn() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val premiumVm = PremiumViewModel(app)
        val socialVm = SocialHubViewModel(app)
        val swipeCalls = AtomicInteger(0)
        val inFlightLatchRef = AtomicReference(CountDownLatch(1))
        val nextStatusCode = AtomicInteger(500)
        val nextBody = AtomicReference("""{"success":false,"error":"Network timeout"}""")

        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                if (req.url.encodedPath == "/api/v1/performSwipeAction") {
                    swipeCalls.incrementAndGet()
                    inFlightLatchRef.get().await(3, TimeUnit.SECONDS)
                    jsonResponse(req, nextStatusCode.get(), nextBody.get())
                } else {
                    jsonResponse(req, 404, """{"success":false}""")
                }
            })
            .build()

        premiumVm.monetizationRepository = MonetizationRepository(
            workerBaseUrl = "https://discover-nav-fail-test.invalid",
            httpClient = client,
            idTokenProvider = FirebaseIdTokenProvider { "jwt_free" }
        )
        premiumVm.seedStateForTesting(
            uid = viewer.userId,
            entitlement = PremiumEntitlementState(userId = viewer.userId, isLoaded = true, isFromCache = false),
            quotaStatus = QuotaStatus(
                isPremium = false,
                dailySwipesLimit = 50,
                dailySwipesCount = 49,
                bonusSwipesCount = 0,
                remainingSwipes = 1,
                isLoaded = true
            )
        )
        socialVm.seedDiscoverUsersForTesting(deckUsers.take(2), viewerPreference = viewer.interestedIn)

        var showDiscover by mutableStateOf(true)
        var quotaBlockedEvents = 0

        composeTestRule.setContent {
            val users by socialVm.discoverUsers.collectAsStateWithLifecycle()
            val quota by premiumVm.quotaStatus.collectAsStateWithLifecycle()
            SparkMeetTheme(darkTheme = true) {
                if (showDiscover) {
                    DiscoverScreen(
                        currentUser = viewer,
                        users = users,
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
                        remainingSwipes = quota.remainingSwipes,
                        isSwipeExhausted = quota.isLoaded && quota.isSwipeExhausted,
                        onSwipeActionWithLifecycle = { target, action, exitOrDisposedGate, onComplete ->
                            premiumVm.performDiscoverSwipe(
                                target = target,
                                action = action.name,
                                onSuccess = {
                                    socialVm.recordSwipeOutcome(
                                        targetUid = target.userId,
                                        isPass = action == DiscoverSwipeAction.PASS,
                                        commitGate = exitOrDisposedGate
                                    )
                                    onComplete(true)
                                },
                                onQuotaBlocked = {
                                    quotaBlockedEvents++
                                    onComplete(false)
                                },
                                onError = { onComplete(false) },
                                onDuplicate = { onComplete(false) }
                            )
                        }
                    )
                } else {
                    Text(
                        text = "Other Tab",
                        modifier = Modifier.testTag("other_tab_screen")
                    )
                }
            }
        }
        waitUntilWithLooper { socialVm.discoverUsers.value.firstOrNull()?.userId == "u1" }

        // 1. Initiate LIKE on u1, navigate away, and fail with 500 -> u1 stays un-acted
        composeTestRule.onNodeWithTag("discover_user_u1").performTouchInput { swipeRight() }
        waitUntilWithLooper { swipeCalls.get() == 1 }
        showDiscover = false
        composeTestRule.waitForIdle()
        inFlightLatchRef.get().countDown()
        waitUntilWithLooper { !premiumVm.quotaStatus.value.isSwipeExhausted && swipeCalls.get() == 1 }
        // Give coroutine on Main dispatcher a cycle to process failure callback
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(40L)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        showDiscover = true
        composeTestRule.waitForIdle()
        assertEquals("u1", socialVm.discoverUsers.value.firstOrNull()?.userId)
        assertTrue(socialVm.actedDiscoverIds.value.isEmpty())
        assertTrue(socialVm.dismissedDiscoverIds.value.isEmpty())
        composeTestRule.onNodeWithTag("discover_user_u1").assertIsDisplayed()

        // 2. Initiate PASS on u1, navigate away, and fail with 429 quota block -> u1 still retained
        nextStatusCode.set(429)
        nextBody.set(
            """
            {
              "success": false,
              "code": "SWIPE_QUOTA_EXCEEDED",
              "error": "Daily swipe limit reached.",
              "dailySwipesLimit": 50,
              "dailySwipesCount": 50,
              "bonusSwipesCount": 0,
              "remainingSwipes": 0
            }
            """.trimIndent()
        )
        inFlightLatchRef.set(CountDownLatch(1))
        composeTestRule.onNodeWithTag("discover_user_u1").performTouchInput { swipeLeft() }
        waitUntilWithLooper { swipeCalls.get() == 2 }
        showDiscover = false
        composeTestRule.waitForIdle()
        inFlightLatchRef.get().countDown()
        waitUntilWithLooper { quotaBlockedEvents == 1 }

        showDiscover = true
        composeTestRule.waitForIdle()
        assertEquals("u1", socialVm.discoverUsers.value.firstOrNull()?.userId)
        assertTrue(socialVm.actedDiscoverIds.value.isEmpty())
        assertTrue(socialVm.dismissedDiscoverIds.value.isEmpty())
        composeTestRule.onNodeWithTag("discover_user_u1").assertIsDisplayed()
    }
}
