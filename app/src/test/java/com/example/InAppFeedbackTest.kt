package com.example

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.example.config.WorkerBillingConfig
import com.example.data.model.FeedbackCategory
import com.example.data.model.FeedbackLimits
import com.example.data.model.FeedbackReceipt
import com.example.data.model.InAppFeedbackSubmissionState
import com.example.data.model.UserProfile
import com.example.data.preferences.ThemeMode
import com.example.data.repository.FirebaseIdTokenProvider
import com.example.data.repository.SafetyRepository
import com.example.ui.components.InAppFeedbackDialog
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.SparkMeetTheme
import com.example.ui.viewmodel.InAppFeedbackCoordinator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class InAppFeedbackTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun settingsScreen_helpAndSafetyOpensInAppFeedbackWithoutLeavingApp() {
        var submittedCategory: FeedbackCategory? = null
        var submittedMessage = ""
        var uiState: InAppFeedbackSubmissionState by mutableStateOf(InAppFeedbackSubmissionState.Idle)

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                SettingsScreen(
                    themeMode = ThemeMode.DARK,
                    soundEnabled = true,
                    blockedProfiles = emptyList(),
                    onBack = {},
                    onSelectThemeMode = {},
                    onToggleSound = {},
                    onUnblockUser = {},
                    onSignOut = {},
                    onDeleteAccount = {},
                    onShowMessage = {},
                    feedbackSubmissionState = uiState,
                    onSubmitFeedback = { category, message, _ ->
                        submittedCategory = category
                        submittedMessage = message
                        uiState = InAppFeedbackSubmissionState.Success(
                            FeedbackReceipt(
                                feedbackId = "fb_confirmed_101",
                                category = category,
                                status = "OPEN",
                                submittedAtMs = 1_700_000_000_000L
                            )
                        )
                    },
                    onResetFeedbackState = {
                        uiState = InAppFeedbackSubmissionState.Idle
                    }
                )
            }
        }

        // Help & Safety section is displayed inside Settings
        composeTestRule.onNodeWithTag("settings_help_safety_card").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_send_feedback").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_safety_standards").performScrollTo().assertIsDisplayed()

        // Clicking Send Feedback opens in-app dialog without launching any external Activity/Intent
        composeTestRule.onNodeWithTag("settings_send_feedback").performClick()
        composeTestRule.onNodeWithTag("in_app_feedback_dialog").assertIsDisplayed()
        assertNull(shadowOf(composeTestRule.activity).nextStartedActivity)

        // Empty message validation blocks submission and displays inline validation message
        composeTestRule.onNodeWithTag("feedback_submit_button").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("feedback_validation_error").assertIsDisplayed()
        assertEquals(0, composeTestRule.onAllNodesWithTag("feedback_success_view").fetchSemanticsNodes().size)
        assertNull(submittedCategory)

        // Select Child Safety category and enter valid message -> server confirmation view shown
        composeTestRule.onNodeWithTag("feedback_category_CHILD_SAFETY").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("feedback_message_input").performTextInput("Reporting an urgent child safety concern.")
        composeTestRule.onNodeWithTag("feedback_submit_button").performScrollTo().performClick()

        assertEquals(FeedbackCategory.CHILD_SAFETY, submittedCategory)
        assertEquals("Reporting an urgent child safety concern.", submittedMessage)
        composeTestRule.onNodeWithTag("feedback_success_view").assertIsDisplayed()
        composeTestRule.onNodeWithText("Reference ID: fb_confirmed_101").assertIsDisplayed()
        assertNull(shadowOf(composeTestRule.activity).nextStartedActivity)
    }

    @Test
    fun settingsScreen_safetyStandardsDialogLinksToChildSafetyFeedback_andBackendFailureShowsErrorWithoutConfirmation() {
        var uiState: InAppFeedbackSubmissionState by mutableStateOf(InAppFeedbackSubmissionState.Idle)

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                SettingsScreen(
                    themeMode = ThemeMode.DARK,
                    soundEnabled = true,
                    blockedProfiles = emptyList(),
                    onBack = {},
                    onSelectThemeMode = {},
                    onToggleSound = {},
                    onUnblockUser = {},
                    onSignOut = {},
                    onDeleteAccount = {},
                    onShowMessage = {},
                    feedbackSubmissionState = uiState,
                    onSubmitFeedback = { _, _, _ ->
                        uiState = InAppFeedbackSubmissionState.Error("Server unavailable. Please retry.")
                    },
                    onResetFeedbackState = {
                        uiState = InAppFeedbackSubmissionState.Idle
                    }
                )
            }
        }

        composeTestRule.onNodeWithTag("settings_safety_standards").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("safety_standards_report_button").assertIsDisplayed().performClick()

        composeTestRule.onNodeWithTag("in_app_feedback_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("feedback_message_input").performTextInput("Need help with a profile safety issue.")
        composeTestRule.onNodeWithTag("feedback_submit_button").performScrollTo().performClick()

        composeTestRule.onNodeWithTag("feedback_error_banner").assertIsDisplayed()
        composeTestRule.onNodeWithText("Server unavailable. Please retry.").assertIsDisplayed()
        assertEquals(0, composeTestRule.onAllNodesWithTag("feedback_success_view").fetchSemanticsNodes().size)
    }

    @Test
    fun feedbackDialog_disablesSubmitWhileInFlight_preventingDuplicateClicks() {
        var submitCalls = 0
        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                com.example.ui.components.InAppFeedbackDialog(
                    submissionState = InAppFeedbackSubmissionState.Submitting,
                    onSubmit = { _, _, _ -> submitCalls++ },
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("feedback_loading_indicator").assertIsDisplayed()
        composeTestRule.onNodeWithTag("feedback_submit_button").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("feedback_cancel_button").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("feedback_close_button").assertIsNotEnabled()
        assertEquals(0, submitCalls)
    }

    @Test
    fun safetyRepository_authenticatedSubmissionSendsTokenCategoryMessageAndAppVersion() = runBlocking {
        var capturedAuthHeader = ""
        var capturedUrl = ""
        var capturedBody = JSONObject()

        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                capturedAuthHeader = req.header("Authorization").orEmpty()
                capturedUrl = req.url.toString()
                val buf = Buffer()
                req.body?.writeTo(buf)
                capturedBody = JSONObject(buf.readUtf8())
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """{"success":true,"duplicate":false,"feedbackId":"fb_srv_999","category":"CHILD_SAFETY","status":"OPEN","submittedAt":1700000001234}"""
                            .toResponseBody("application/json".toMediaType())
                    )
                    .build()
            })
            .build()

        val repo = SafetyRepository(
            workerBaseUrl = WorkerBillingConfig.WORKER_BASE_URL,
            httpClient = client,
            idTokenProvider = FirebaseIdTokenProvider { "firebase_id_token_abc" },
            appVersionNameProvider = { "74.0" },
            appVersionCodeProvider = { 74 }
        )

        val result = repo.submitInAppFeedback(
            category = FeedbackCategory.CHILD_SAFETY,
            message = "  Found suspicious behavior in discover feed.  ",
            clientSubmissionId = "client_req_123456"
        )

        assertTrue(result.isSuccess)
        val receipt = result.getOrThrow()
        assertEquals("fb_srv_999", receipt.feedbackId)
        assertEquals(FeedbackCategory.CHILD_SAFETY, receipt.category)
        assertEquals("Bearer firebase_id_token_abc", capturedAuthHeader)
        assertTrue(capturedUrl.endsWith(WorkerBillingConfig.SUBMIT_FEEDBACK_PATH))
        assertEquals("CHILD_SAFETY", capturedBody.getString("category"))
        assertEquals("Found suspicious behavior in discover feed.", capturedBody.getString("message"))
        assertEquals("74.0", capturedBody.getString("appVersionName"))
        assertEquals(74, capturedBody.getInt("appVersionCode"))
        assertEquals("client_req_123456", capturedBody.getString("clientSubmissionId"))
        assertTrue(!capturedBody.has("userId"))
    }

    @Test
    fun safetyRepository_rejectsUnauthenticatedEmptyTooLongAndBackendFailures() = runBlocking {
        var httpCalls = 0
        val networkClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                httpCalls++
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(500)
                    .message("Server Error")
                    .body("""{"success":false,"error":"Database unavailable"}""".toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val unauthRepo = SafetyRepository(
            httpClient = networkClient,
            idTokenProvider = FirebaseIdTokenProvider { null }
        )
        assertTrue(unauthRepo.submitInAppFeedback(FeedbackCategory.GENERAL_FEEDBACK, "Valid feedback message").isFailure)
        assertEquals(0, httpCalls)

        val authedRepo = SafetyRepository(
            httpClient = networkClient,
            idTokenProvider = FirebaseIdTokenProvider { "valid_jwt" }
        )

        // Empty / whitespace / too short / over max rejected locally without HTTP calls
        assertTrue(authedRepo.submitInAppFeedback(FeedbackCategory.GENERAL_FEEDBACK, "").isFailure)
        assertTrue(authedRepo.submitInAppFeedback(FeedbackCategory.GENERAL_FEEDBACK, "    \n  ").isFailure)
        assertTrue(authedRepo.submitInAppFeedback(FeedbackCategory.GENERAL_FEEDBACK, "hi").isFailure)
        assertTrue(
            authedRepo.submitInAppFeedback(
                FeedbackCategory.GENERAL_FEEDBACK,
                "a".repeat(FeedbackLimits.MAX_MESSAGE_LENGTH + 1)
            ).isFailure
        )
        assertEquals(0, httpCalls)

        // Server 500 error does NOT succeed
        val serverErr = authedRepo.submitInAppFeedback(FeedbackCategory.BUG_REPORT, "App froze when scrolling.")
        assertTrue(serverErr.isFailure)
        assertEquals("Database unavailable", serverErr.exceptionOrNull()?.message)
        assertEquals(1, httpCalls)

        // Transport IOException does NOT succeed
        val failingIoClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { throw IOException("No internet connection") })
            .build()
        val offlineRepo = SafetyRepository(
            httpClient = failingIoClient,
            idTokenProvider = FirebaseIdTokenProvider { "valid_jwt" }
        )
        assertTrue(offlineRepo.submitInAppFeedback(FeedbackCategory.BUG_REPORT, "Offline submit attempt").isFailure)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun feedbackCoordinator_blocksConcurrentDuplicateSubmissionsWhileInFlight() = runBlocking {
        val gate = CompletableDeferred<Result<FeedbackReceipt>>()
        val callCount = AtomicInteger(0)
        val scope = TestScope(UnconfinedTestDispatcher())
        val coordinator = InAppFeedbackCoordinator(
            submitBlock = { _, _, _ ->
                callCount.incrementAndGet()
                gate.await()
            },
            scope = scope
        )

        coordinator.submit(FeedbackCategory.CHILD_SAFETY, "Double tap safety concern", "sub_1")
        coordinator.submit(FeedbackCategory.CHILD_SAFETY, "Double tap safety concern", "sub_1")

        assertTrue(coordinator.state.value is InAppFeedbackSubmissionState.Submitting)
        assertEquals(1, callCount.get())

        gate.complete(
            Result.success(
                FeedbackReceipt(
                    feedbackId = "fb_once_1",
                    category = FeedbackCategory.CHILD_SAFETY,
                    status = "OPEN",
                    submittedAtMs = 1_700_000_002_000L
                )
            )
        )
        assertTrue(coordinator.state.value is InAppFeedbackSubmissionState.Success)
    }

    @Test
    fun existingBlockedMembersUnblockFlow_andReportValidationRemainIntact() {
        var unblockedUserId: String? = null
        val blockedUser = UserProfile(
            userId = "blocked_u1",
            name = "Blocked Member"
        )

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                SettingsScreen(
                    themeMode = ThemeMode.DARK,
                    soundEnabled = true,
                    blockedProfiles = listOf(blockedUser),
                    onBack = {},
                    onSelectThemeMode = {},
                    onToggleSound = {},
                    onUnblockUser = { unblockedUserId = it },
                    onSignOut = {},
                    onDeleteAccount = {},
                    onShowMessage = {}
                )
            }
        }

        // Existing Blocked Members management remains intact alongside Help & Safety
        composeTestRule.onNodeWithTag("settings_blocked_users").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Blocked Member").assertIsDisplayed()
        composeTestRule.onNodeWithText("Unblock").performClick()
        assertEquals("blocked_u1", unblockedUserId)

        composeTestRule.onNodeWithText("Close").performClick()
        composeTestRule.onNodeWithTag("settings_send_feedback").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("in_app_feedback_dialog").assertIsDisplayed()

        // Existing SafetyRepository.submitReport guardrails remain intact
        runBlocking {
            val repo = SafetyRepository(idTokenProvider = FirebaseIdTokenProvider { "tok" })
            assertTrue(repo.submitReport(reporterId = "", reportedUserId = "bob", reason = "Abuse").isFailure)
            assertTrue(repo.submitReport(reporterId = "alice", reportedUserId = "", reason = "Abuse").isFailure)
        }
    }

    @Test
    fun feedbackDialog_identicalRetryAfterError_reusesSameClientSubmissionId() {
        val capturedIds = mutableListOf<String>()
        var uiState: InAppFeedbackSubmissionState by mutableStateOf(InAppFeedbackSubmissionState.Idle)

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                InAppFeedbackDialog(
                    submissionState = uiState,
                    onSubmit = { _, _, submissionId ->
                        capturedIds.add(submissionId)
                        uiState = InAppFeedbackSubmissionState.Error("Request timed out.")
                    },
                    onDismiss = {},
                    onClearState = { uiState = InAppFeedbackSubmissionState.Idle }
                )
            }
        }

        composeTestRule.onNodeWithTag("feedback_message_input").performTextInput("Initial bug report")
        composeTestRule.onNodeWithTag("feedback_submit_button").performScrollTo().performClick()

        // Draft and error banner remain visible after failure
        composeTestRule.onNodeWithTag("feedback_error_banner").assertIsDisplayed()
        composeTestRule.onNodeWithText("Initial bug report").assertIsDisplayed()

        // Retry with exact same category and message -> reuses same clientSubmissionId
        composeTestRule.onNodeWithTag("feedback_submit_button").performScrollTo().performClick()

        assertEquals(2, capturedIds.size)
        assertEquals(capturedIds[0], capturedIds[1])
    }

    @Test
    fun feedbackDialog_editedMessageAfterError_generatesFreshClientSubmissionIdBeforeSubmit() {
        val captured = mutableListOf<Pair<String, String>>()
        var uiState: InAppFeedbackSubmissionState by mutableStateOf(InAppFeedbackSubmissionState.Idle)

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                InAppFeedbackDialog(
                    submissionState = uiState,
                    onSubmit = { _, message, submissionId ->
                        captured.add(message to submissionId)
                        uiState = InAppFeedbackSubmissionState.Error("Request timed out.")
                    },
                    onDismiss = {},
                    onClearState = { uiState = InAppFeedbackSubmissionState.Idle }
                )
            }
        }

        composeTestRule.onNodeWithTag("feedback_message_input").performTextInput("Initial report")
        composeTestRule.onNodeWithTag("feedback_submit_button").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("feedback_error_banner").assertIsDisplayed()

        // Edit draft after error and resubmit
        composeTestRule.onNodeWithTag("feedback_message_input").performTextInput(" updated")
        composeTestRule.onNodeWithTag("feedback_submit_button").performScrollTo().performClick()

        assertEquals(2, captured.size)
        assertEquals("Initial report", captured[0].first)
        assertEquals("Initial report updated", captured[1].first)
        assertNotEquals(captured[0].second, captured[1].second)
    }

    @Test
    fun feedbackDialog_changedCategoryAfterError_generatesFreshClientSubmissionIdBeforeSubmit() {
        val captured = mutableListOf<Triple<FeedbackCategory, String, String>>()
        var uiState: InAppFeedbackSubmissionState by mutableStateOf(InAppFeedbackSubmissionState.Idle)

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                InAppFeedbackDialog(
                    submissionState = uiState,
                    initialCategory = FeedbackCategory.GENERAL_FEEDBACK,
                    onSubmit = { category, message, submissionId ->
                        captured.add(Triple(category, message, submissionId))
                        uiState = InAppFeedbackSubmissionState.Error("Request timed out.")
                    },
                    onDismiss = {},
                    onClearState = { uiState = InAppFeedbackSubmissionState.Idle }
                )
            }
        }

        composeTestRule.onNodeWithTag("feedback_message_input").performTextInput("Safety concern details")
        composeTestRule.onNodeWithTag("feedback_submit_button").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("feedback_error_banner").assertIsDisplayed()

        // Change category after failed attempt and resubmit without changing message
        composeTestRule.onNodeWithTag("feedback_category_CHILD_SAFETY").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("feedback_submit_button").performScrollTo().performClick()

        assertEquals(2, captured.size)
        assertEquals(FeedbackCategory.GENERAL_FEEDBACK, captured[0].first)
        assertEquals(FeedbackCategory.CHILD_SAFETY, captured[1].first)
        assertEquals("Safety concern details", captured[1].second)
        assertNotEquals(captured[0].third, captured[1].third)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun feedbackFlow_timeoutThenEditAndResubmit_createsNewBackendSubmission() {
        val persistedBySubmissionId = linkedMapOf<String, String>()
        val capturedIds = mutableListOf<String>()
        var attemptCount = 0

        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val body = JSONObject(buf.readUtf8())
                val submissionId = body.getString("clientSubmissionId")
                val category = body.getString("category")
                capturedIds.add(submissionId)
                attemptCount++

                // Simulate Attempt 1 succeeding on server then timing out before client receives response
                if (attemptCount == 1) {
                    persistedBySubmissionId[submissionId] = "fb_timeout_1"
                    throw SocketTimeoutException("Simulated client timeout after server commit")
                }

                // Worker returns existing feedbackId if clientSubmissionId matches lock, else creates new one
                val existingId = persistedBySubmissionId[submissionId]
                val resolvedId = existingId ?: "fb_new_${persistedBySubmissionId.size + 1}".also {
                    persistedBySubmissionId[submissionId] = it
                }
                val isDuplicate = existingId != null
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """{"success":true,"duplicate":$isDuplicate,"feedbackId":"$resolvedId","category":"$category","status":"OPEN","submittedAt":1700000005000}"""
                            .toResponseBody("application/json".toMediaType())
                    )
                    .build()
            })
            .build()

        val repo = SafetyRepository(
            workerBaseUrl = WorkerBillingConfig.WORKER_BASE_URL,
            httpClient = client,
            idTokenProvider = FirebaseIdTokenProvider { "valid_jwt_token" },
            ioDispatcher = UnconfinedTestDispatcher()
        )
        val coordinator = InAppFeedbackCoordinator(
            submitBlock = { category, message, submissionId ->
                repo.submitInAppFeedback(category, message, submissionId)
            },
            scope = TestScope(UnconfinedTestDispatcher())
        )

        var currentUiState: InAppFeedbackSubmissionState by mutableStateOf(InAppFeedbackSubmissionState.Idle)
        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                InAppFeedbackDialog(
                    submissionState = currentUiState,
                    onSubmit = { category, message, submissionId ->
                        coordinator.submit(category, message, submissionId)
                        currentUiState = coordinator.state.value
                    },
                    onDismiss = {},
                    onClearState = {
                        coordinator.reset()
                        currentUiState = coordinator.state.value
                    }
                )
            }
        }

        // Attempt 1: times out on client after persisting fb_timeout_1 on server
        composeTestRule.onNodeWithTag("feedback_message_input").performTextInput("Original draft")
        composeTestRule.onNodeWithTag("feedback_submit_button").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("feedback_error_banner").assertIsDisplayed()
        composeTestRule.onNodeWithText("Original draft").assertIsDisplayed()

        // Edit message and resubmit -> fresh clientSubmissionId creates brand-new fb_new_2
        composeTestRule.onNodeWithTag("feedback_message_input").performTextInput(" edited")
        composeTestRule.onNodeWithTag("feedback_submit_button").performScrollTo().performClick()

        assertEquals(2, capturedIds.size)
        assertNotEquals(capturedIds[0], capturedIds[1])
        assertEquals(2, persistedBySubmissionId.size)
        composeTestRule.onNodeWithTag("feedback_success_view").assertIsDisplayed()
        composeTestRule.onNodeWithText("Reference ID: fb_new_2").assertIsDisplayed()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun feedbackCoordinator_rotatesStaleIdOnChanges_andPreventsDoubleTap() = runBlocking {
        val gate = CompletableDeferred<Result<FeedbackReceipt>>()
        val capturedIds = mutableListOf<String>()
        val scope = TestScope(UnconfinedTestDispatcher())
        var useGate = false

        val coordinator = InAppFeedbackCoordinator(
            submitBlock = { _, _, submissionId ->
                capturedIds.add(submissionId)
                if (useGate) {
                    gate.await()
                } else {
                    Result.failure(SocketTimeoutException("Timed out"))
                }
            },
            scope = scope
        )

        // 1. Initial failure with explicit ID
        coordinator.submit(FeedbackCategory.BUG_REPORT, "Crash on discover", "stale_id_123")
        // 2. Identical retry -> reuses stale_id_123
        coordinator.submit(FeedbackCategory.BUG_REPORT, "Crash on discover", "stale_id_123")
        // 3. Edited message even with stale ID -> rotated before submitBlock
        coordinator.submit(FeedbackCategory.BUG_REPORT, "Crash on discover edited", "stale_id_123")
        // 4. Changed category even with same ID -> rotated before submitBlock
        coordinator.submit(FeedbackCategory.CHILD_SAFETY, "Crash on discover edited", capturedIds[2])

        assertEquals(4, capturedIds.size)
        assertEquals("stale_id_123", capturedIds[0])
        assertEquals("stale_id_123", capturedIds[1])
        assertNotEquals("stale_id_123", capturedIds[2])
        assertNotEquals(capturedIds[2], capturedIds[3])

        // 5. Concurrent double-tap remains blocked while in-flight
        useGate = true
        coordinator.submit(FeedbackCategory.GENERAL_FEEDBACK, "Double tap test", "concurrent_id_1")
        coordinator.submit(FeedbackCategory.GENERAL_FEEDBACK, "Double tap test", "concurrent_id_1")
        assertTrue(coordinator.state.value is InAppFeedbackSubmissionState.Submitting)
        assertEquals(5, capturedIds.size)

        gate.complete(
            Result.success(
                FeedbackReceipt(
                    feedbackId = "fb_final_5",
                    category = FeedbackCategory.GENERAL_FEEDBACK,
                    status = "OPEN",
                    submittedAtMs = 1_700_000_009_000L
                )
            )
        )
        assertTrue(coordinator.state.value is InAppFeedbackSubmissionState.Success)
    }
}
