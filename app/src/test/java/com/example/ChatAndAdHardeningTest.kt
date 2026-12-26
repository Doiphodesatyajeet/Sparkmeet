package com.example

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.ads.AdEntitlementStatus
import com.example.ads.AdMobManager
import com.example.ads.AdSlotType
import com.example.ads.AdState
import com.example.ads.AdaptiveBannerAdView
import com.example.ads.NativeAdCardView
import com.example.data.model.AdEntitlementState
import com.example.data.model.EntitlementResolutionState
import com.example.data.model.LimitPopupTrigger
import com.example.data.model.PremiumEntitlementState
import com.example.data.model.QuotaExhaustedException
import com.example.data.model.QuotaStatus
import com.example.data.model.SendMessageSecureResult
import com.example.data.model.UserProfile
import com.example.data.repository.ChatRepository
import com.example.data.repository.FirebaseIdTokenProvider
import com.example.data.repository.MonetizationRepository
import com.example.ui.screens.ChatScreen
import com.example.ui.theme.SparkMeetTheme
import com.example.ui.viewmodel.MessagingViewModel
import com.example.ui.viewmodel.PremiumViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class ChatAndAdHardeningTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private fun buildClient(handler: (Request, String, JSONObject) -> Response): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val rawBody = Buffer().use { buf ->
                    req.body?.writeTo(buf)
                    buf.readUtf8()
                }
                val json = if (rawBody.isBlank()) JSONObject() else JSONObject(rawBody)
                handler(req, req.url.encodedPath, json)
            })
            .build()
    }

    private fun jsonResponse(req: Request, code: Int, body: String): Response {
        return Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("HTTP $code")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
    }

    @Test
    fun chatRepository_textAndImage_routeThroughWorkerWithAuthAndIdempotency_noFirestoreFallbackOnFailure() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val seenClientIds = mutableListOf<String>()
        val seenPaths = mutableListOf<String>()
        var attempts = 0

        val client = buildClient { req, path, body ->
            attempts++
            seenPaths.add(path)
            seenClientIds.add(body.optString("clientMessageId", ""))
            assertEquals("Bearer jwt_token_fresh", req.header("Authorization"))
            when (attempts) {
                1 -> jsonResponse(req, 500, """{"success":false,"error":"Worker unavailable"}""")
                else -> jsonResponse(
                    req,
                    200,
                    """
                    {
                      "success": true,
                      "duplicate": false,
                      "messageId": "cm_u1_abc",
                      "conversationId": "u1_u2",
                      "isPremium": false,
                      "dailyMessagesLimit": 20,
                      "dailyMessagesSentCount": 1,
                      "bonusMessagesCount": 0,
                      "remainingMessages": 19
                    }
                    """.trimIndent()
                )
            }
        }

        val monetizationRepo = MonetizationRepository(
            workerBaseUrl = "https://worker.test.invalid",
            httpClient = client,
            ioDispatcher = Dispatchers.Unconfined,
            idTokenProvider = FirebaseIdTokenProvider { "jwt_token_fresh" }
        )
        val chatRepo = ChatRepository(
            context = context,
            monetizationRepository = monetizationRepo
        ).apply {
            mutualConnectionOverride = { _, _ -> true }
        }
        val sender = UserProfile(userId = "u1", name = "Aarav")

        // Failure returns Result.failure (no local Firestore fallback)
        val failRes = chatRepo.sendTextMessage(sender, "u2", "Hello!", clientMessageId = "cmsg_fixed_001")
        assertTrue(failRes.isFailure)

        // Image send routes through /api/v1/sendChatMessageSecure with clientMessageId and quota callback
        val imageRes = monetizationRepo.sendChatMessageSecure(
            targetUserId = "u2",
            text = "Sent a photo",
            type = "IMAGE",
            mediaUrl = "https://res.cloudinary.com/demo/image/upload/v1/pic.jpg",
            clientMessageId = "cmsg_img_002"
        )
        assertTrue(imageRes.isSuccess)
        val quotaUpdated = imageRes.getOrNull()
        assertEquals(19, quotaUpdated?.remainingMessages)
        assertEquals(listOf("/api/v1/sendChatMessageSecure", "/api/v1/sendChatMessageSecure"), seenPaths)
        assertEquals(listOf("cmsg_fixed_001", "cmsg_img_002"), seenClientIds)
    }

    @Test
    fun messagingViewModel_guardsDuplicateTaps_andDoesNotInvokeOnSuccessWhenWorkerFails() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = MessagingViewModel(app)
        val sender = UserProfile(userId = "me", name = "Me")
        val inFlightGate = CompletableDeferred<Unit>()
        var workerCallCount = 0
        var shouldFailNext = true

        val client = buildClient { req, _, body ->
            workerCallCount++
            assertTrue(body.optString("clientMessageId", "").isNotBlank())
            if (shouldFailNext) {
                jsonResponse(
                    req,
                    429,
                    """
                    {
                      "success": false,
                      "code": "CHAT_QUOTA_EXCEEDED",
                      "error": "Daily message limit reached.",
                      "details": { "quotaType": "MESSAGES", "dailyLimit": 20, "dailyUsed": 20, "bonusRemaining": 0, "remainingMessages": 0 }
                    }
                    """.trimIndent()
                )
            } else {
                runBlocking { inFlightGate.await() }
                jsonResponse(
                    req,
                    200,
                    """
                    {
                      "success": true,
                      "messageId": "m_ok",
                      "conversationId": "me_partner",
                      "isPremium": false,
                      "dailyMessagesLimit": 20,
                      "dailyMessagesSentCount": 1,
                      "bonusMessagesCount": 0,
                      "remainingMessages": 19
                    }
                    """.trimIndent()
                )
            }
        }
        val monetizationRepo = MonetizationRepository(
            workerBaseUrl = "https://worker.test.invalid",
            httpClient = client,
            ioDispatcher = Dispatchers.IO,
            idTokenProvider = FirebaseIdTokenProvider { "jwt_test" }
        )
        vm.chatRepository = ChatRepository(
            context = app,
            monetizationRepository = monetizationRepo
        ).apply {
            mutualConnectionOverride = { _, _ -> true }
        }

        var successCount = 0
        var quotaExhaustedCount = 0

        // 1. Quota exhausted failure does NOT trigger onSuccess
        vm.sendText(
            sender = sender,
            partnerUid = "partner",
            text = "Draft message",
            onQuotaExhausted = { quotaExhaustedCount++ },
            onSuccess = { successCount++ },
            onError = {}
        )
        val deadline1 = System.currentTimeMillis() + 5_000L
        while (vm.isSendingText.value && System.currentTimeMillis() < deadline1) {
            Thread.sleep(20L)
            ShadowLooper.idleMainLooper(50L, TimeUnit.MILLISECONDS)
        }
        assertEquals(1, workerCallCount)
        assertEquals(1, quotaExhaustedCount)
        assertEquals(0, successCount)
        assertFalse(vm.isSendingText.value)

        // 2. Rapid duplicate taps while send is in flight only allow 1 Worker call
        shouldFailNext = false
        vm.sendText(
            sender = sender,
            partnerUid = "partner",
            text = "Tap once",
            onSuccess = { successCount++ },
            onError = {}
        )
        assertTrue(vm.isSendingText.value)
        vm.sendText(
            sender = sender,
            partnerUid = "partner",
            text = "Tap twice",
            onSuccess = { successCount++ },
            onError = {}
        )
        val gateReachedDeadline = System.currentTimeMillis() + 5_000L
        while (workerCallCount < 2 && System.currentTimeMillis() < gateReachedDeadline) {
            Thread.sleep(10L)
        }
        inFlightGate.complete(Unit)
        val deadline2 = System.currentTimeMillis() + 5_000L
        while (vm.isSendingText.value && System.currentTimeMillis() < deadline2) {
            Thread.sleep(20L)
            ShadowLooper.idleMainLooper(50L, TimeUnit.MILLISECONDS)
        }

        assertEquals(2, workerCallCount)
        assertEquals(1, successCount)
        assertFalse(vm.isSendingText.value)
    }

    @Test
    fun chatScreen_preservesDraftWhenSendFails_andClearsDraftWhenSendSucceeds() {
        val me = UserProfile(userId = "me", name = "Me")
        val partner = UserProfile(userId = "p1", name = "Partner")
        var failNextSend = true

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
                    onSendTextWithResult = { _, onSuccess ->
                        if (!failNextSend) onSuccess()
                    }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("chat_message_input").performTextInput("Keep this draft")
        composeTestRule.onNodeWithTag("chat_send_button").performClick()
        composeTestRule.waitForIdle()

        // Failed send must preserve user draft
        composeTestRule.onNodeWithTag("chat_message_input").assertTextContains("Keep this draft")

        // Successful send clears draft
        failNextSend = false
        composeTestRule.onNodeWithTag("chat_send_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("chat_message_input").assertTextContains("")
    }

    @Test
    fun entitlementResolution_downgradeAndAccountSwitch_failClosedUntilFreshServerConfirmation() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = PremiumViewModel(app)
        val shortExpiry = System.currentTimeMillis() + 200L

        // 1. Live expiry downgrade must enter LOADING / UNRESOLVED until fresh server verification confirms Free
        vm.seedStateForTesting(
            uid = "u_exp",
            entitlement = PremiumEntitlementState(
                userId = "u_exp",
                isPremiumFlag = true,
                premiumStatusFlag = true,
                premiumType = "MONTHLY",
                premiumExpiryDateMs = shortExpiry,
                isLoaded = true,
                isFromCache = false
            ),
            quotaStatus = QuotaStatus(isPremium = true, premiumExpiryDateMs = shortExpiry, isLoaded = true)
        )
        assertEquals(EntitlementResolutionState.RESOLVED_PREMIUM, vm.entitlementResolutionState.value)
        assertEquals(AdEntitlementState.PREMIUM, vm.adEntitlementState.value)

        Thread.sleep(320L)
        ShadowLooper.idleMainLooper(350L, TimeUnit.MILLISECONDS)

        // Immediately after expiry, BEFORE server confirms downgrade, ads MUST STILL BE BLOCKED
        assertFalse(vm.isPremiumActiveFlow.value)
        assertEquals(EntitlementResolutionState.LOADING, vm.entitlementResolutionState.value)
        assertEquals(AdEntitlementState.UNRESOLVED, vm.adEntitlementState.value)

        // Once server confirms Free, ads become allowed cleanly
        vm.applyServerRefreshedEntitlement(
            PremiumEntitlementState(
                userId = "u_exp",
                isPremiumFlag = false,
                premiumStatusFlag = false,
                isLoaded = true,
                verificationError = false,
                isFromCache = false
            )
        )
        assertEquals(EntitlementResolutionState.RESOLVED_FREE, vm.entitlementResolutionState.value)
        assertEquals(AdEntitlementState.FREE, vm.adEntitlementState.value)

        // 2. Account switch immediately resets entitlement to LOADING/UNRESOLVED & drops old user delayed quota responses
        val delayedGate = CompletableDeferred<Unit>()
        var delayedQuotaCalls = 0
        val quotaClient = buildClient { req, _, _ ->
            delayedQuotaCalls++
            if (delayedQuotaCalls == 1) {
                runBlocking { delayedGate.await() }
                // Old user A returns FREE quota late; must be ignored after switching to user_B
                jsonResponse(
                    req,
                    200,
                    """
                    {
                      "success": true,
                      "isPremium": false,
                      "dailySwipesLimit": 50,
                      "dailySwipesCount": 5,
                      "remainingSwipes": 45,
                      "dailyMessagesLimit": 20,
                      "dailyMessagesSentCount": 2,
                      "remainingMessages": 18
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
                      "isPremium": true,
                      "premiumExpiryDate": ${System.currentTimeMillis() + 86_400_000L},
                      "remainingSwipes": -1,
                      "remainingMessages": -1
                    }
                    """.trimIndent()
                )
            }
        }
        vm.monetizationRepository = MonetizationRepository(
            workerBaseUrl = "https://worker.test.invalid",
            httpClient = quotaClient,
            ioDispatcher = Dispatchers.IO,
            idTokenProvider = FirebaseIdTokenProvider { "jwt_switch" }
        )
        vm.seedStateForTesting(
            uid = "user_A",
            entitlement = PremiumEntitlementState(userId = "user_A", isLoaded = true, isFromCache = false)
        )
        vm.refreshQuotaStatus()
        val callStartedDeadline = System.currentTimeMillis() + 5_000L
        while (delayedQuotaCalls < 1 && System.currentTimeMillis() < callStartedDeadline) {
            Thread.sleep(10L)
        }
        // Switch bound UID while user_A quota call is still in flight
        vm.seedStateForTesting(
            uid = "user_B",
            entitlement = PremiumEntitlementState(userId = "user_B", isLoaded = false)
        )
        assertEquals(EntitlementResolutionState.LOADING, vm.entitlementResolutionState.value)
        assertEquals(AdEntitlementState.UNRESOLVED, vm.adEntitlementState.value)
        delayedGate.complete(Unit)
        Thread.sleep(100L)
        ShadowLooper.idleMainLooper(150L, TimeUnit.MILLISECONDS)
        // User A's late FREE response must NOT pollute User B into RESOLVED_FREE
        assertEquals(EntitlementResolutionState.LOADING, vm.entitlementResolutionState.value)
        assertEquals(AdEntitlementState.UNRESOLVED, vm.adEntitlementState.value)

        // Error state blocks ads
        assertEquals(
            EntitlementResolutionState.ERROR,
            PremiumViewModel.resolveEntitlementResolutionState(
                boundUid = "u_exp",
                entitlement = PremiumEntitlementState(userId = "u_exp", isLoaded = true, verificationError = true),
                quotaStatus = QuotaStatus(isLoaded = true, isPremium = false)
            )
        )
    }

    @Test
    fun adMobManager_blocksInitializeAndAllAdActionsUntilResolvedFree_andHidesComposeAdViews() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val adMobManager = AdMobManager.getInstance(context)
        val prevStatus = adMobManager.currentEntitlementStatus()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).create().get()

        try {
            adMobManager.updateEntitlementStatus(AdEntitlementStatus.UNRESOLVED)
            assertFalse(adMobManager.isAdLoadingAllowed())
            adMobManager.initialize()
            adMobManager.preloadSecondaryRewardedAd()
            assertEquals(AdState.NOT_AVAILABLE, adMobManager.slotStateForTesting(AdSlotType.REWARDED))
            assertEquals(AdState.NOT_AVAILABLE, adMobManager.slotStateForTesting(AdSlotType.REWARDED_INTERSTITIAL))
            assertEquals(AdState.NOT_AVAILABLE, adMobManager.slotStateForTesting(AdSlotType.INTERSTITIAL))
            assertEquals(AdState.NOT_AVAILABLE, adMobManager.slotStateForTesting(AdSlotType.APP_OPEN))

            composeTestRule.setContent {
                SparkMeetTheme(darkTheme = true) {
                    AdaptiveBannerAdView(isPremium = false, isAdAllowed = false)
                    NativeAdCardView(isPremium = false, isAdAllowed = false)
                }
            }
            composeTestRule.waitForIdle()
            assertTrue(composeTestRule.onAllNodesWithTag("native_ad_card").fetchSemanticsNodes().isEmpty())

            // Premium destroys everything & blocks show
            adMobManager.updateEntitlementStatus(AdEntitlementStatus.PREMIUM)
            assertFalse(adMobManager.isAdLoadingAllowed())
            assertTrue(adMobManager.isPremiumAdFree())
            adMobManager.showInterstitialAd(activity)
            adMobManager.showAppOpenAdIfAvailable(activity, isAuthOrOnboarding = false)
            assertEquals(AdState.NOT_AVAILABLE, adMobManager.slotStateForTesting(AdSlotType.INTERSTITIAL))
            assertEquals(AdState.NOT_AVAILABLE, adMobManager.slotStateForTesting(AdSlotType.APP_OPEN))
        } finally {
            adMobManager.updateEntitlementStatus(prevStatus)
        }
    }

    @Test
    fun sendText_timeoutAfterWorkerSave_reusesClientMessageId_deduplicatesAndAllocatesNewIdForNewMessage() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = MessagingViewModel(app)
        val sender = UserProfile(userId = "u_retry", name = "Aarav")

        var remainingQuota = 20
        var dailySent = 0
        var quotaDeductions = 0
        val savedMessagesByClientId = linkedMapOf<String, String>()
        val seenClientIds = mutableListOf<String>()
        var failWithTimeoutOnNextCall = true

        val client = buildClient { req, _, body ->
            val clientMsgId = body.optString("clientMessageId", "")
            val text = body.optString("text", "")
            assertTrue(clientMsgId.isNotBlank())
            seenClientIds.add(clientMsgId)

            val alreadySaved = savedMessagesByClientId.containsKey(clientMsgId)
            if (!alreadySaved) {
                savedMessagesByClientId[clientMsgId] = text
                dailySent += 1
                remainingQuota -= 1
                quotaDeductions += 1
            }

            if (failWithTimeoutOnNextCall) {
                failWithTimeoutOnNextCall = false
                throw SocketTimeoutException("Simulated lost response after Worker save")
            }

            jsonResponse(
                req,
                200,
                """
                {
                  "success": true,
                  "duplicate": $alreadySaved,
                  "messageId": "cm_u_retry_$clientMsgId",
                  "conversationId": "partner_u_retry",
                  "isPremium": false,
                  "dailyMessagesLimit": 20,
                  "dailyMessagesSentCount": $dailySent,
                  "bonusMessagesCount": 0,
                  "remainingMessages": $remainingQuota
                }
                """.trimIndent()
            )
        }

        val monetizationRepo = MonetizationRepository(
            workerBaseUrl = "https://worker.test.invalid",
            httpClient = client,
            ioDispatcher = Dispatchers.IO,
            idTokenProvider = FirebaseIdTokenProvider { "jwt_retry" }
        )
        vm.chatRepository = ChatRepository(
            context = app,
            monetizationRepository = monetizationRepo
        ).apply {
            mutualConnectionOverride = { _, _ -> true }
        }

        fun awaitTextIdle() {
            val deadline = System.currentTimeMillis() + 5_000L
            while (vm.isSendingText.value && System.currentTimeMillis() < deadline) {
                Thread.sleep(20L)
                ShadowLooper.idleMainLooper(50L, TimeUnit.MILLISECONDS)
            }
            assertFalse(vm.isSendingText.value)
        }

        val errors = mutableListOf<String>()
        var successCount = 0
        var lastQuotaResult: SendMessageSecureResult? = null

        // 1. Worker saves the message + deducts quota, but client receives timeout
        vm.sendText(
            sender = sender,
            partnerUid = "partner",
            text = "Hello there",
            onQuotaUpdated = { lastQuotaResult = it },
            onSuccess = { successCount++ },
            onError = { errors.add(it) }
        )
        awaitTextIdle()
        assertEquals(1, errors.size)
        assertEquals(0, successCount)
        assertEquals(1, savedMessagesByClientId.size)
        assertEquals(1, quotaDeductions)
        assertEquals(19, remainingQuota)

        // 2. Retry same pending message -> must reuse the same clientMessageId, return duplicate=true, no extra message/quota deduction
        vm.sendText(
            sender = sender,
            partnerUid = "partner",
            text = "Hello there",
            onQuotaUpdated = { lastQuotaResult = it },
            onSuccess = { successCount++ },
            onError = { errors.add(it) }
        )
        awaitTextIdle()
        assertEquals(1, successCount)
        assertEquals(2, seenClientIds.size)
        assertEquals(seenClientIds[0], seenClientIds[1])
        assertEquals(1, savedMessagesByClientId.size)
        assertEquals(1, quotaDeductions)
        assertEquals(19, remainingQuota)
        assertEquals(true, lastQuotaResult?.duplicate)
        assertEquals(19, lastQuotaResult?.remainingMessages)

        // 3. After confirmed success, composing a new message (even identical text) must allocate a fresh clientMessageId
        vm.sendText(
            sender = sender,
            partnerUid = "partner",
            text = "Hello there",
            onQuotaUpdated = { lastQuotaResult = it },
            onSuccess = { successCount++ },
            onError = { errors.add(it) }
        )
        awaitTextIdle()
        assertEquals(2, successCount)
        assertEquals(3, seenClientIds.size)
        assertNotEquals(seenClientIds[0], seenClientIds[2])
        assertEquals(2, savedMessagesByClientId.size)
        assertEquals(2, quotaDeductions)
        assertEquals(18, remainingQuota)

        // 4. Timeout followed by user clearing/editing draft via onDraftTextChanged generates a new clientMessageId
        failWithTimeoutOnNextCall = true
        vm.sendText(
            sender = sender,
            partnerUid = "partner",
            text = "Temporary draft",
            onQuotaUpdated = { lastQuotaResult = it },
            onSuccess = { successCount++ },
            onError = { errors.add(it) }
        )
        awaitTextIdle()
        assertEquals(4, seenClientIds.size)

        vm.onDraftTextChanged(sender.userId, "")
        vm.onDraftTextChanged(sender.userId, "Temporary draft")
        vm.sendText(
            sender = sender,
            partnerUid = "partner",
            text = "Temporary draft",
            onQuotaUpdated = { lastQuotaResult = it },
            onSuccess = { successCount++ },
            onError = { errors.add(it) }
        )
        awaitTextIdle()
        assertEquals(5, seenClientIds.size)
        assertNotEquals(seenClientIds[3], seenClientIds[4])
    }

    @Test
    fun sendImage_timeoutAfterWorkerSave_reusesClientMessageId_deduplicatesAndAllocatesNewIdForNewImage() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = MessagingViewModel(app)
        val sender = UserProfile(userId = "u_img", name = "Aarav")
        val photoUri1 = Uri.parse("content://media/picker/101")
        val photoUri2 = Uri.parse("content://media/picker/202")

        var remainingQuota = 20
        var dailySent = 0
        var quotaDeductions = 0
        val savedMessagesByClientId = linkedMapOf<String, String>()
        val seenClientIds = mutableListOf<String>()
        var failWithTimeoutOnNextCall = true

        val client = buildClient { req, _, body ->
            val clientMsgId = body.optString("clientMessageId", "")
            val mediaUrl = body.optString("mediaUrl", "")
            assertEquals("IMAGE", body.optString("type", ""))
            assertTrue(clientMsgId.isNotBlank())
            seenClientIds.add(clientMsgId)

            val alreadySaved = savedMessagesByClientId.containsKey(clientMsgId)
            if (!alreadySaved) {
                savedMessagesByClientId[clientMsgId] = mediaUrl
                dailySent += 1
                remainingQuota -= 1
                quotaDeductions += 1
            }

            if (failWithTimeoutOnNextCall) {
                failWithTimeoutOnNextCall = false
                throw SocketTimeoutException("Simulated lost response after Worker image save")
            }

            jsonResponse(
                req,
                200,
                """
                {
                  "success": true,
                  "duplicate": $alreadySaved,
                  "messageId": "cm_u_img_$clientMsgId",
                  "conversationId": "partner_u_img",
                  "isPremium": false,
                  "dailyMessagesLimit": 20,
                  "dailyMessagesSentCount": $dailySent,
                  "bonusMessagesCount": 0,
                  "remainingMessages": $remainingQuota
                }
                """.trimIndent()
            )
        }

        val monetizationRepo = MonetizationRepository(
            workerBaseUrl = "https://worker.test.invalid",
            httpClient = client,
            ioDispatcher = Dispatchers.IO,
            idTokenProvider = FirebaseIdTokenProvider { "jwt_img_retry" }
        )
        vm.chatRepository = ChatRepository(
            context = app,
            monetizationRepository = monetizationRepo
        ).apply {
            mutualConnectionOverride = { _, _ -> true }
            imageUploadOverride = { uri, _, _ ->
                "https://res.cloudinary.com/demo/image/upload/${uri.lastPathSegment}.jpg"
            }
        }

        fun awaitMediaIdle() {
            val deadline = System.currentTimeMillis() + 5_000L
            while (vm.isSendingMedia.value && System.currentTimeMillis() < deadline) {
                Thread.sleep(20L)
                ShadowLooper.idleMainLooper(50L, TimeUnit.MILLISECONDS)
            }
            assertFalse(vm.isSendingMedia.value)
        }

        var successCount = 0
        val errors = mutableListOf<String>()

        // 1. Worker saves image message, client times out
        vm.sendImage(
            sender = sender,
            partnerUid = "partner",
            imageUri = photoUri1,
            onSuccess = { successCount++ },
            onError = { errors.add(it) }
        )
        awaitMediaIdle()
        assertEquals(1, errors.size)
        assertEquals(0, successCount)
        assertEquals(1, savedMessagesByClientId.size)
        assertEquals(1, quotaDeductions)

        // 2. Retry same image -> reuses same clientMessageId, no duplicate message or quota deduction
        vm.sendImage(
            sender = sender,
            partnerUid = "partner",
            imageUri = photoUri1,
            onSuccess = { successCount++ },
            onError = { errors.add(it) }
        )
        awaitMediaIdle()
        assertEquals(1, successCount)
        assertEquals(2, seenClientIds.size)
        assertEquals(seenClientIds[0], seenClientIds[1])
        assertEquals(1, savedMessagesByClientId.size)
        assertEquals(1, quotaDeductions)
        assertEquals(19, remainingQuota)

        // 3. New image after confirmed success -> gets a new clientMessageId
        vm.sendImage(
            sender = sender,
            partnerUid = "partner",
            imageUri = photoUri2,
            onSuccess = { successCount++ },
            onError = { errors.add(it) }
        )
        awaitMediaIdle()
        assertEquals(2, successCount)
        assertEquals(3, seenClientIds.size)
        assertNotEquals(seenClientIds[0], seenClientIds[2])
        assertEquals(2, savedMessagesByClientId.size)
        assertEquals(2, quotaDeductions)
        assertEquals(18, remainingQuota)
    }
}
