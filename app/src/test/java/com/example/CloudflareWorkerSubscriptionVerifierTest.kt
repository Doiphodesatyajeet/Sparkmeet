package com.example

import android.app.Activity
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.Purchase
import com.example.billing.BillingGateway
import com.example.billing.BillingLaunchOutcome
import com.example.billing.PlayBillingCoordinator
import com.example.billing.PlayPurchaseRecord
import com.example.config.WorkerBillingConfig
import com.example.data.model.BillingConstants
import com.example.data.model.PremiumPlanDuration
import com.example.data.model.PremiumPlanOption
import com.example.data.model.PurchaseFlowState
import com.example.data.repository.CloudflareWorkerSubscriptionVerifier
import com.example.data.repository.FirebaseIdTokenProvider
import com.example.data.repository.ServerAwareBillingGateway
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.SocketTimeoutException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CloudflareWorkerSubscriptionVerifierTest {

    private companion object {
        const val TEST_WORKER_URL = "https://billing-test.invalid"
        const val TEST_PACKAGE = "com.aistudio.sparkmeet.app"
    }

    private data class CapturedCall(
        val method: String,
        val url: String,
        val authHeader: String?,
        val contentType: String?,
        val bodyJson: JSONObject
    )

    private class FakeBillingGateway : BillingGateway {
        private val _events = MutableStateFlow<Pair<Int, List<PlayPurchaseRecord>>?>(null)
        override val purchasesEvents: StateFlow<Pair<Int, List<PlayPurchaseRecord>>?> = _events

        var activeSubscriptionsResponse: Pair<Int, List<PlayPurchaseRecord>> =
            BillingClient.BillingResponseCode.OK to emptyList()
        val acknowledgedTokens = mutableListOf<String>()

        override suspend fun ensureConnected(): Boolean = true
        override suspend fun fetchSubscriptionOffers(): List<PremiumPlanOption> =
            PlayBillingCoordinator.defaultPlanOptions()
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
    }

    private fun buildMockClient(
        handler: (Request, CapturedCall) -> Response
    ): OkHttpClient {
        val interceptor = Interceptor { chain ->
            val request = chain.request()
            val buffer = Buffer()
            request.body?.writeTo(buffer)
            val bodyString = buffer.readUtf8()
            val captured = CapturedCall(
                method = request.method,
                url = request.url.toString(),
                authHeader = request.header("Authorization"),
                contentType = request.body?.contentType()?.toString(),
                bodyJson = JSONObject(bodyString)
            )
            handler(request, captured)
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
    fun missingFirebaseUser_failsClosedWithoutNetworkCall() = runBlocking {
        var httpCalls = 0
        val client = buildMockClient { req, _ ->
            httpCalls++
            jsonResponse(req, 200, "{}")
        }
        val verifier = CloudflareWorkerSubscriptionVerifier(
            workerBaseUrl = TEST_WORKER_URL,
            httpClient = client,
            idTokenProvider = FirebaseIdTokenProvider { null }
        )

        val result = verifier.verifyAndActivatePurchase("tok_missing_user_123456", TEST_PACKAGE)

        assertTrue(result.isFailure)
        assertEquals(0, httpCalls)
        assertFalse(verifier.isAcknowledgedByServer("tok_missing_user_123456"))
    }

    @Test
    fun placeholderWorkerUrl_failsClosedWithoutNetworkCall() = runBlocking {
        var httpCalls = 0
        val client = buildMockClient { req, _ ->
            httpCalls++
            jsonResponse(req, 200, "{}")
        }
        val verifier = CloudflareWorkerSubscriptionVerifier(
            workerBaseUrl = WorkerBillingConfig.WORKER_BASE_URL_PLACEHOLDER,
            httpClient = client,
            idTokenProvider = FirebaseIdTokenProvider { "valid_firebase_jwt" }
        )

        val result = verifier.verifyAndActivatePurchase("tok_placeholder_123456", TEST_PACKAGE)

        assertTrue(result.isFailure)
        assertEquals(0, httpCalls)
    }

    @Test
    fun successfulActiveSubscription_sendsExpectedRequestAndMarksAcknowledged() = runBlocking {
        val fixedNow = 1_765_000_000_000L
        val futureExpiry = fixedNow + 30L * 86_400_000L
        var capturedCall: CapturedCall? = null
        val client = buildMockClient { req, captured ->
            capturedCall = captured
            jsonResponse(
                req,
                200,
                """
                {
                  "success": true,
                  "status": "active",
                  "userId": "uid_123",
                  "productId": "sparkmeet_premium",
                  "subscriptionType": "MATANG_PREMIUM",
                  "expiryTime": $futureExpiry,
                  "isAutoRenewing": true,
                  "subscriptionState": "SUBSCRIPTION_STATE_ACTIVE",
                  "acknowledgementState": "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED"
                }
                """.trimIndent()
            )
        }
        val verifier = CloudflareWorkerSubscriptionVerifier(
            workerBaseUrl = TEST_WORKER_URL,
            httpClient = client,
            idTokenProvider = FirebaseIdTokenProvider { "firebase_id_token_abc" },
            nowProvider = { fixedNow }
        )

        val token = "tok_active_purchase_1234567890"
        val result = verifier.verifyAndActivatePurchase(token, TEST_PACKAGE)

        assertTrue(result.isSuccess)
        val verified = result.getOrThrow()
        assertTrue(verified.isActive)
        assertEquals("sparkmeet_premium", verified.productId)
        assertEquals("MATANG_PREMIUM", verified.subscriptionType)
        assertEquals(futureExpiry, verified.expiryTimeMs)
        assertTrue(verifier.isAcknowledgedByServer(token))

        val call = capturedCall!!
        assertEquals("POST", call.method)
        assertEquals("$TEST_WORKER_URL/api/v1/verifyAndActivateSubscription", call.url)
        assertEquals("Bearer firebase_id_token_abc", call.authHeader)
        assertTrue(call.contentType!!.startsWith("application/json"))
        assertEquals(token, call.bodyJson.getString("purchaseToken"))
        assertEquals(TEST_PACKAGE, call.bodyJson.getString("packageName"))
    }

    @Test
    fun canceledSubscriptionWithFutureExpiry_remainsActiveUntilExpiry() = runBlocking {
        val fixedNow = 1_765_000_000_000L
        val futureExpiry = fixedNow + 10L * 86_400_000L
        val client = buildMockClient { req, _ ->
            jsonResponse(
                req,
                200,
                """
                {
                  "success": true,
                  "status": "active",
                  "userId": "uid_123",
                  "productId": "sparkmeet_premium",
                  "subscriptionType": "MATANG_PREMIUM",
                  "expiryTime": $futureExpiry,
                  "isAutoRenewing": false,
                  "subscriptionState": "SUBSCRIPTION_STATE_CANCELED",
                  "acknowledgementState": "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED"
                }
                """.trimIndent()
            )
        }
        val verifier = CloudflareWorkerSubscriptionVerifier(
            workerBaseUrl = TEST_WORKER_URL,
            httpClient = client,
            idTokenProvider = FirebaseIdTokenProvider { "firebase_id_token_abc" },
            nowProvider = { fixedNow }
        )

        val result = verifier.verifyAndActivatePurchase("tok_canceled_future_123456", TEST_PACKAGE)

        assertTrue(result.isSuccess)
        val verified = result.getOrThrow()
        assertTrue(verified.isActive)
        assertEquals(futureExpiry, verified.expiryTimeMs)
        assertEquals("MATANG_PREMIUM", verified.subscriptionType)
        assertTrue(verifier.isAcknowledgedByServer("tok_canceled_future_123456"))
    }

    @Test
    fun http401_refreshesFirebaseTokenOnceAndRetriesOnce() = runBlocking {
        val fixedNow = 1_765_000_000_000L
        val futureExpiry = fixedNow + 86_400_000L
        val forceRefreshCalls = mutableListOf<Boolean>()
        val authHeadersSeen = mutableListOf<String?>()

        val client = buildMockClient { req, captured ->
            authHeadersSeen += captured.authHeader
            if (authHeadersSeen.size == 1) {
                jsonResponse(req, 401, """{"success":false,"error":"Token has expired."}""")
            } else {
                jsonResponse(
                    req,
                    200,
                    """
                    {
                      "success": true,
                      "status": "active",
                      "productId": "sparkmeet_premium",
                      "subscriptionType": "MATANG_PREMIUM",
                      "expiryTime": $futureExpiry,
                      "acknowledgementState": "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED"
                    }
                    """.trimIndent()
                )
            }
        }
        val verifier = CloudflareWorkerSubscriptionVerifier(
            workerBaseUrl = TEST_WORKER_URL,
            httpClient = client,
            idTokenProvider = FirebaseIdTokenProvider { forceRefresh ->
                forceRefreshCalls += forceRefresh
                if (forceRefresh) "refreshed_jwt" else "stale_jwt"
            },
            nowProvider = { fixedNow }
        )

        val result = verifier.verifyAndActivatePurchase("tok_retry_401_123456", TEST_PACKAGE)

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().isActive)
        assertEquals(listOf(false, true), forceRefreshCalls)
        assertEquals(listOf("Bearer stale_jwt", "Bearer refreshed_jwt"), authHeadersSeen)

        // Persistent 401 retries at most once and then fails closed
        var persistentAttempts = 0
        val always401Client = buildMockClient { req, _ ->
            persistentAttempts++
            jsonResponse(req, 401, """{"success":false,"error":"Authentication failed."}""")
        }
        val always401Verifier = CloudflareWorkerSubscriptionVerifier(
            workerBaseUrl = TEST_WORKER_URL,
            httpClient = always401Client,
            idTokenProvider = FirebaseIdTokenProvider { refresh -> if (refresh) "jwt_2" else "jwt_1" }
        )
        val failRes = always401Verifier.verifyAndActivatePurchase("tok_persistent_401_123", TEST_PACKAGE)
        assertTrue(failRes.isFailure)
        assertEquals(2, persistentAttempts)
    }

    @Test
    fun httpErrorCodes_403_409_412_429_503_failClosedWithParsedErrors() = runBlocking {
        val codesAndMessages = listOf(
            403 to "Purchase ownership verification failed.",
            409 to "This purchase has been superseded by a newer subscription.",
            412 to "Subscription cannot be activated (state=SUBSCRIPTION_STATE_ON_HOLD).",
            429 to "Too many subscription verification requests.",
            503 to "Network error while acknowledging Google Play subscription."
        )

        for ((code, serverMessage) in codesAndMessages) {
            val token = "tok_err_${code}_1234567890"
            val client = buildMockClient { req, _ ->
                jsonResponse(req, code, """{"success":false,"error":"$serverMessage"}""")
            }
            val verifier = CloudflareWorkerSubscriptionVerifier(
                workerBaseUrl = TEST_WORKER_URL,
                httpClient = client,
                idTokenProvider = FirebaseIdTokenProvider { "valid_jwt" }
            )

            val result = verifier.verifyAndActivatePurchase(token, TEST_PACKAGE)

            assertTrue("Expected failure for HTTP $code", result.isFailure)
            assertEquals(serverMessage, result.exceptionOrNull()?.message)
            assertFalse(verifier.isAcknowledgedByServer(token))
        }
    }

    @Test
    fun networkTimeoutAndMalformedJson_failClosed() = runBlocking {
        val timeoutClient = buildMockClient { _, _ ->
            throw SocketTimeoutException("Read timed out")
        }
        val timeoutVerifier = CloudflareWorkerSubscriptionVerifier(
            workerBaseUrl = TEST_WORKER_URL,
            httpClient = timeoutClient,
            idTokenProvider = FirebaseIdTokenProvider { "valid_jwt" }
        )
        val timeoutRes = timeoutVerifier.verifyAndActivatePurchase("tok_timeout_1234567890", TEST_PACKAGE)
        assertTrue(timeoutRes.isFailure)
        assertTrue(timeoutRes.exceptionOrNull()?.message?.contains("timed out", ignoreCase = true) == true)
        assertFalse(timeoutVerifier.isAcknowledgedByServer("tok_timeout_1234567890"))

        val malformedClient = buildMockClient { req, _ ->
            jsonResponse(req, 200, "{not-valid-json")
        }
        val malformedVerifier = CloudflareWorkerSubscriptionVerifier(
            workerBaseUrl = TEST_WORKER_URL,
            httpClient = malformedClient,
            idTokenProvider = FirebaseIdTokenProvider { "valid_jwt" }
        )
        val malformedRes = malformedVerifier.verifyAndActivatePurchase("tok_bad_json_1234567890", TEST_PACKAGE)
        assertTrue(malformedRes.isFailure)
        assertFalse(malformedVerifier.isAcknowledgedByServer("tok_bad_json_1234567890"))
    }

    @Test
    fun coordinator_skipsDuplicateAckAfterServerAckAndNeverActivatesOnFailure() = runBlocking {
        val fixedNow = System.currentTimeMillis()
        val futureExpiry = fixedNow + 30L * 86_400_000L

        // 1. Verification failure -> no Premium activation, no acknowledgement
        val failClient = buildMockClient { req, _ ->
            jsonResponse(req, 412, """{"success":false,"error":"Subscription expired."}""")
        }
        val failVerifier = CloudflareWorkerSubscriptionVerifier(
            workerBaseUrl = TEST_WORKER_URL,
            httpClient = failClient,
            idTokenProvider = FirebaseIdTokenProvider { "valid_jwt" },
            nowProvider = { fixedNow }
        )
        val failRawGateway = FakeBillingGateway()
        var failEntitlementUpdates = 0
        val failCoordinator = PlayBillingCoordinator(
            packageName = TEST_PACKAGE,
            gateway = ServerAwareBillingGateway(failRawGateway, failVerifier::isAcknowledgedByServer),
            verifier = failVerifier,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            onEntitlementUpdated = { failEntitlementUpdates++ }
        )

        failCoordinator.handlePurchasesUpdate(
            BillingClient.BillingResponseCode.OK,
            listOf(
                PlayPurchaseRecord(
                    purchaseToken = "tok_fail_no_grant_123456",
                    productIds = listOf(BillingConstants.PREMIUM_PRODUCT_ID),
                    purchaseState = Purchase.PurchaseState.PURCHASED,
                    isAcknowledged = false
                )
            )
        )
        assertTrue(failCoordinator.purchaseState.value is PurchaseFlowState.Error)
        assertEquals(0, failEntitlementUpdates)
        assertTrue(failRawGateway.acknowledgedTokens.isEmpty())

        // 2. Server succeeds and returns ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED ->
        //    Android avoids duplicate client acknowledgement even when Play Purchase.isAcknowledged is still false.
        val okClient = buildMockClient { req, _ ->
            jsonResponse(
                req,
                200,
                """
                {
                  "success": true,
                  "status": "active",
                  "productId": "sparkmeet_premium",
                  "subscriptionType": "MATANG_PREMIUM",
                  "expiryTime": $futureExpiry,
                  "acknowledgementState": "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED"
                }
                """.trimIndent()
            )
        }
        val okVerifier = CloudflareWorkerSubscriptionVerifier(
            workerBaseUrl = TEST_WORKER_URL,
            httpClient = okClient,
            idTokenProvider = FirebaseIdTokenProvider { "valid_jwt" },
            nowProvider = { fixedNow }
        )
        val okRawGateway = FakeBillingGateway()
        var okEntitlementUpdates = 0
        val okCoordinator = PlayBillingCoordinator(
            packageName = TEST_PACKAGE,
            gateway = ServerAwareBillingGateway(okRawGateway, okVerifier::isAcknowledgedByServer),
            verifier = okVerifier,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            onEntitlementUpdated = { okEntitlementUpdates++ }
        )

        okCoordinator.handlePurchasesUpdate(
            BillingClient.BillingResponseCode.OK,
            listOf(
                PlayPurchaseRecord(
                    purchaseToken = "tok_server_acked_123456",
                    productIds = listOf(BillingConstants.PREMIUM_PRODUCT_ID),
                    purchaseState = Purchase.PurchaseState.PURCHASED,
                    isAcknowledged = false
                )
            )
        )
        assertTrue(okCoordinator.purchaseState.value is PurchaseFlowState.Success)
        assertEquals(1, okEntitlementUpdates)
        assertTrue(
            "Expected no duplicate Android acknowledgement when Worker already acknowledged",
            okRawGateway.acknowledgedTokens.isEmpty()
        )

        // 3. Idempotent restore when purchase is already acknowledged on Play
        okRawGateway.activeSubscriptionsResponse = BillingClient.BillingResponseCode.OK to listOf(
            PlayPurchaseRecord(
                purchaseToken = "tok_server_acked_123456",
                productIds = listOf(BillingConstants.PREMIUM_PRODUCT_ID),
                purchaseState = Purchase.PurchaseState.PURCHASED,
                isAcknowledged = true
            )
        )
        val restoreResult = okCoordinator.restorePurchases("uid_123")
        assertTrue(restoreResult.isSuccess)
        assertTrue(okCoordinator.purchaseState.value is PurchaseFlowState.Success)
        assertEquals(2, okEntitlementUpdates)
        assertTrue(okRawGateway.acknowledgedTokens.isEmpty())
    }

    @Test
    fun missingOrBlankStatus_failsClosed() = runBlocking {
        val fixedNow = 1_765_000_000_000L
        val futureExpiry = fixedNow + 30L * 86_400_000L

        val responses = listOf(
            """{"success":true,"productId":"sparkmeet_premium","subscriptionType":"MATANG_PREMIUM","expiryTime":$futureExpiry}""",
            """{"success":true,"status":"","productId":"sparkmeet_premium","subscriptionType":"MATANG_PREMIUM","expiryTime":$futureExpiry}"""
        )

        responses.forEachIndexed { index, response ->
            val client = buildMockClient { req, _ ->
                jsonResponse(req, 200, response)
            }
            val verifier = CloudflareWorkerSubscriptionVerifier(
                workerBaseUrl = TEST_WORKER_URL,
                httpClient = client,
                idTokenProvider = FirebaseIdTokenProvider { "valid_jwt" },
                nowProvider = { fixedNow }
            )
            val token = "tok_missing_status_$index"
            val result = verifier.verifyAndActivatePurchase(token, TEST_PACKAGE)

            assertTrue(result.isSuccess)
            assertFalse(result.getOrNull()?.isActive ?: true)
            assertFalse(verifier.isAcknowledgedByServer(token))
        }
    }

}
