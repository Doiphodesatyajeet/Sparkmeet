package com.example.data.repository

import android.util.Log
import com.example.billing.BillingGateway
import com.example.billing.SubscriptionVerificationResult
import com.example.billing.SubscriptionVerifier
import com.example.config.WorkerBillingConfig
import com.example.data.model.PremiumEntitlementState
import com.example.data.model.readEpochMillis
import com.example.data.model.readString
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Source
import com.google.firebase.functions.FirebaseFunctions
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.TimeUnit

fun interface FirebaseIdTokenProvider {
    suspend fun getIdToken(forceRefresh: Boolean): String?
}

class FirebaseAuthIdTokenProvider(
    private val authProvider: () -> FirebaseAuth = { FirebaseAuth.getInstance() }
) : FirebaseIdTokenProvider {
    override suspend fun getIdToken(forceRefresh: Boolean): String? {
        val user = authProvider().currentUser ?: return null
        return user.getIdToken(forceRefresh).await().token?.takeIf { it.isNotBlank() }
    }
}

/**
 * Verifies Google Play purchase tokens against the SparkMeet Cloudflare Worker
 * endpoint (`/api/v1/verifyAndActivateSubscription`) using Firebase ID token Bearer auth.
 * Never grants Premium locally and never logs purchase tokens or auth tokens.
 */
class CloudflareWorkerSubscriptionVerifier(
    private val workerBaseUrl: String = WorkerBillingConfig.WORKER_BASE_URL,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val idTokenProvider: FirebaseIdTokenProvider = FirebaseAuthIdTokenProvider(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowProvider: () -> Long = { System.currentTimeMillis() }
) : SubscriptionVerifier {

    private val acknowledgedTokenDigests: MutableSet<String> =
        Collections.synchronizedSet(linkedSetOf())

    companion object {
        private const val TAG = "WorkerSubVerifier"
        private const val ACKNOWLEDGED_STATE = "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED"
        private const val MAX_TRACKED_DIGESTS = 128
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()

        private fun sha256Hex(value: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(value.toByteArray(Charsets.UTF_8))
            return digest.joinToString(separator = "") { byte -> "%02x".format(byte) }
        }

        private fun defaultHttpErrorMessage(statusCode: Int): String = when (statusCode) {
            400 -> "Invalid subscription verification request."
            401 -> "Authentication failed. Please sign in again to verify your subscription."
            403 -> "Subscription ownership or app verification failed."
            404 -> "Account profile not found. Please try signing in again."
            409 -> "This subscription belongs to another account or has already been replaced."
            412 -> "Subscription is not active or has expired in Google Play."
            429 -> "Too many verification requests. Please wait a minute and try again."
            502, 503, 504 -> "Verification server is temporarily unavailable. Please try again."
            else -> "Subscription verification failed (HTTP $statusCode)."
        }
    }

    fun isAcknowledgedByServer(purchaseToken: String): Boolean {
        val clean = purchaseToken.trim()
        if (clean.isEmpty()) return false
        return acknowledgedTokenDigests.contains(sha256Hex(clean))
    }

    private fun markAcknowledgedByServer(purchaseToken: String) {
        val digest = sha256Hex(purchaseToken)
        synchronized(acknowledgedTokenDigests) {
            if (acknowledgedTokenDigests.size >= MAX_TRACKED_DIGESTS) {
                val first = acknowledgedTokenDigests.firstOrNull()
                if (first != null) acknowledgedTokenDigests.remove(first)
            }
            acknowledgedTokenDigests.add(digest)
        }
    }

    override suspend fun verifyAndActivatePurchase(
        purchaseToken: String,
        packageName: String
    ): Result<SubscriptionVerificationResult> = withContext(ioDispatcher) {
        val cleanToken = purchaseToken.trim()
        if (cleanToken.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Purchase token is missing."))
        }
        val cleanPackageName = packageName.trim()
        if (cleanPackageName.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Application package name is missing."))
        }

        val endpointUrl = WorkerBillingConfig.resolveVerifySubscriptionUrl(workerBaseUrl)
            ?: return@withContext Result.failure(
                IllegalStateException(
                    "Subscription verification URL is not configured. Set WorkerBillingConfig.WORKER_BASE_URL before release."
                )
            )

        val initialToken = try {
            idTokenProvider.getIdToken(false)?.trim()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to obtain Firebase ID token: ${e.javaClass.simpleName}")
            return@withContext Result.failure(
                IllegalStateException("Unable to authenticate your session. Please try again.")
            )
        }

        if (initialToken.isNullOrEmpty()) {
            return@withContext Result.failure(
                IllegalStateException("Please sign in before verifying your subscription.")
            )
        }

        var responseOutcome = executeVerifyRequest(
            endpointUrl = endpointUrl,
            idToken = initialToken,
            purchaseToken = cleanToken,
            packageName = cleanPackageName
        )

        if (responseOutcome is HttpAttempt.HttpError && responseOutcome.code == 401) {
            val refreshedToken = try {
                idTokenProvider.getIdToken(true)?.trim()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to refresh Firebase ID token: ${e.javaClass.simpleName}")
                return@withContext Result.failure(
                    IllegalStateException("Session expired. Please sign in again to verify your subscription.")
                )
            }

            if (refreshedToken.isNullOrEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException("Session expired. Please sign in again to verify your subscription.")
                )
            }

            responseOutcome = executeVerifyRequest(
                endpointUrl = endpointUrl,
                idToken = refreshedToken,
                purchaseToken = cleanToken,
                packageName = cleanPackageName
            )
        }

        when (responseOutcome) {
            is HttpAttempt.TransportFailure -> Result.failure(responseOutcome.error)
            is HttpAttempt.HttpError -> Result.failure(IllegalStateException(responseOutcome.message))
            is HttpAttempt.HttpSuccess -> parseSuccessBody(cleanToken, responseOutcome.body)
        }
    }

    private sealed interface HttpAttempt {
        data class HttpSuccess(val body: String) : HttpAttempt
        data class HttpError(val code: Int, val message: String) : HttpAttempt
        data class TransportFailure(val error: Exception) : HttpAttempt
    }

    private fun executeVerifyRequest(
        endpointUrl: String,
        idToken: String,
        purchaseToken: String,
        packageName: String
    ): HttpAttempt {
        val payloadJson = JSONObject().apply {
            put("purchaseToken", purchaseToken)
            put("packageName", packageName)
        }.toString()

        val request = Request.Builder()
            .url(endpointUrl)
            .header("Authorization", "Bearer $idToken")
            .header("Accept", "application/json")
            .post(payloadJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return try {
            httpClient.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val serverError = extractErrorMessage(rawBody)
                    val message = serverError ?: defaultHttpErrorMessage(response.code)
                    Log.w(TAG, "Worker verification HTTP ${response.code}")
                    HttpAttempt.HttpError(response.code, message)
                } else {
                    HttpAttempt.HttpSuccess(rawBody)
                }
            }
        } catch (e: SocketTimeoutException) {
            Log.w(TAG, "Worker verification timed out")
            HttpAttempt.TransportFailure(
                IllegalStateException("Subscription verification timed out. Please check your connection and try again.", e)
            )
        } catch (e: InterruptedIOException) {
            Log.w(TAG, "Worker verification interrupted/timed out")
            HttpAttempt.TransportFailure(
                IllegalStateException("Subscription verification timed out. Please try again.", e)
            )
        } catch (e: IOException) {
            Log.w(TAG, "Worker verification network error: ${e.javaClass.simpleName}")
            HttpAttempt.TransportFailure(
                IllegalStateException("Network error while verifying subscription. Please check your connection.", e)
            )
        } catch (e: Exception) {
            Log.w(TAG, "Worker verification unexpected error: ${e.javaClass.simpleName}")
            HttpAttempt.TransportFailure(
                IllegalStateException("Unable to verify subscription with server.", e)
            )
        }
    }

    private fun extractErrorMessage(rawBody: String): String? {
        if (rawBody.isBlank()) return null
        return try {
            val json = JSONObject(rawBody)
            json.optString("error", "").trim().takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    private fun parseSuccessBody(
        cleanToken: String,
        rawBody: String
    ): Result<SubscriptionVerificationResult> {
        if (rawBody.isBlank()) {
            return Result.failure(IllegalStateException("Empty verification response from server."))
        }
        val json = try {
            JSONObject(rawBody)
        } catch (e: JSONException) {
            Log.w(TAG, "Worker verification returned malformed JSON")
            return Result.failure(IllegalStateException("Invalid verification response from server.", e))
        }

        val success = json.optBoolean("success", false)
        val status = json.optString("status", "")
        val expiryTime = when (val rawExpiry = json.opt("expiryTime")) {
            is Number -> rawExpiry.toLong()
            is String -> rawExpiry.toLongOrNull() ?: 0L
            else -> 0L
        }
        val productId = json.optString("productId", "")
        val subscriptionType = json.optString("subscriptionType", "")
        val acknowledgementState = json.optString("acknowledgementState", "")

        val now = nowProvider()
        val isEntitledStatus = status.equals("active", ignoreCase = true)
        val active = success && isEntitledStatus && expiryTime > now

        return if (active) {
            if (acknowledgementState == ACKNOWLEDGED_STATE) {
                markAcknowledgedByServer(cleanToken)
            }
            Result.success(
                SubscriptionVerificationResult(
                    isActive = true,
                    productId = productId,
                    subscriptionType = subscriptionType,
                    expiryTimeMs = expiryTime
                )
            )
        } else {
            val errorMsg = json.optString("error", "").trim()
            Result.success(
                SubscriptionVerificationResult(
                    isActive = false,
                    productId = productId,
                    subscriptionType = subscriptionType,
                    expiryTimeMs = expiryTime,
                    message = when {
                        errorMsg.isNotEmpty() -> errorMsg
                        success && expiryTime <= now -> "Your subscription has expired."
                        else -> "Subscription verification failed."
                    }
                )
            )
        }
    }
}

/**
 * Prevents redundant client-side `BillingClient.acknowledgePurchase` calls when the
 * Worker has already acknowledged the subscription on Google Play Developer API.
 */
class ServerAwareBillingGateway(
    private val delegate: BillingGateway,
    private val isServerAcknowledged: (String) -> Boolean
) : BillingGateway by delegate {
    override suspend fun acknowledgeIfNeeded(purchaseToken: String): Boolean {
        if (isServerAcknowledged(purchaseToken)) {
            return true
        }
        return delegate.acknowledgeIfNeeded(purchaseToken)
    }
}

/**
 * Legacy Cloud Function verifier retained for compatibility.
 * Active Premium verification now uses [CloudflareWorkerSubscriptionVerifier].
 */
class FirebaseFunctionsSubscriptionVerifier(
    private val functions: FirebaseFunctions = FirebaseFunctions.getInstance()
) : SubscriptionVerifier {

    companion object {
        private const val TAG = "FunctionsSubVerifier"
        private const val CALLABLE_NAME = "verifyAndActivateSubscription"
    }

    override suspend fun verifyAndActivatePurchase(
        purchaseToken: String,
        packageName: String
    ): Result<SubscriptionVerificationResult> {
        if (purchaseToken.isBlank()) {
            return Result.failure(IllegalArgumentException("Purchase token is missing."))
        }
        return try {
            val payload = hashMapOf(
                "purchaseToken" to purchaseToken.trim(),
                "packageName" to packageName.trim()
            )
            val result = functions
                .getHttpsCallable(CALLABLE_NAME)
                .call(payload)
                .await()

            val data = result.data as? Map<*, *>
            val success = data?.get("success") as? Boolean == true
            val expiryTime = when (val rawExpiry = data?.get("expiryTime")) {
                is Number -> rawExpiry.toLong()
                is String -> rawExpiry.toLongOrNull() ?: 0L
                else -> 0L
            }
            val productId = (data?.get("productId") as? String).orEmpty()
            val subscriptionType = (data?.get("subscriptionType") as? String).orEmpty()
            val now = System.currentTimeMillis()
            val active = success && expiryTime > now

            if (active) {
                Result.success(
                    SubscriptionVerificationResult(
                        isActive = true,
                        productId = productId,
                        subscriptionType = subscriptionType,
                        expiryTimeMs = expiryTime
                    )
                )
            } else {
                Result.success(
                    SubscriptionVerificationResult(
                        isActive = false,
                        productId = productId,
                        subscriptionType = subscriptionType,
                        expiryTimeMs = expiryTime,
                        message = if (success && expiryTime <= now) {
                            "Your subscription has expired."
                        } else {
                            "Subscription verification failed."
                        }
                    )
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "verifyAndActivateSubscription failed: ${e.message}")
            Result.failure(
                IllegalStateException(
                    e.message ?: "Unable to verify subscription with server."
                )
            )
        }
    }
}

/**
 * Observes server-verified Premium state from `/users/{uid}` and `/users/{uid}/private/details`.
 */
class PremiumRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance()
) {
    companion object {
        private const val TAG = "PremiumRepository"
    }

    fun observePremiumEntitlement(uid: String): Flow<PremiumEntitlementState> {
        if (uid.isBlank()) return flowOf(PremiumEntitlementState())
        return callbackFlow {
            var isPremiumFlag = false
            var premiumStatusFlag = false
            var premiumType = ""
            var expiryMs = 0L
            var userDocVerified = false
            var privateDocVerified = false
            var userDocFromCache = true
            var privateDocFromCache = true
            var userDocError = false
            var privateDocError = false

            fun emitIfReady() {
                if (!userDocVerified && !privateDocVerified && !userDocError && !privateDocError) return
                val hasError = userDocError || privateDocError
                val combinedFromCache = userDocFromCache || privateDocFromCache
                trySend(
                    PremiumEntitlementState(
                        userId = uid,
                        isPremiumFlag = isPremiumFlag,
                        premiumStatusFlag = premiumStatusFlag,
                        premiumType = premiumType,
                        premiumExpiryDateMs = expiryMs,
                        isLoaded = !hasError && userDocVerified && privateDocVerified,
                        verificationError = hasError,
                        isFromCache = combinedFromCache
                    )
                )
            }

            val userReg = firestore.collection("users").document(uid)
                .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                    if (error != null) {
                        Log.w(TAG, "observePremium user listener error: ${error.message}")
                        userDocError = true
                        userDocVerified = false
                        emitIfReady()
                        return@addSnapshotListener
                    }
                    val data = snapshot?.data
                    isPremiumFlag = data?.get("isPremium") as? Boolean ?: false
                    premiumStatusFlag = data?.get("premiumStatus") as? Boolean ?: false
                    premiumType = data?.readString("premiumType").orEmpty()
                    userDocFromCache = snapshot?.metadata?.isFromCache ?: true
                    userDocError = false
                    userDocVerified = true
                    emitIfReady()
                }

            val privateReg = firestore.collection("users").document(uid)
                .collection("private").document("details")
                .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                    if (error != null) {
                        Log.w(TAG, "observePremium private listener error: ${error.message}")
                        privateDocError = true
                        privateDocVerified = false
                        emitIfReady()
                        return@addSnapshotListener
                    }
                    val data = snapshot?.data
                    expiryMs = data?.readEpochMillis("premiumExpiryDate") ?: 0L
                    privateDocFromCache = snapshot?.metadata?.isFromCache ?: true
                    privateDocError = false
                    privateDocVerified = true
                    emitIfReady()
                }

            awaitClose {
                userReg.remove()
                privateReg.remove()
            }
        }
    }

    suspend fun refreshPremiumEntitlement(uid: String): PremiumEntitlementState {
        if (uid.isBlank()) return PremiumEntitlementState()
        return try {
            val userSnap = firestore.collection("users").document(uid)
                .get(Source.SERVER)
                .await()
            val privateSnap = firestore.collection("users").document(uid)
                .collection("private").document("details")
                .get(Source.SERVER)
                .await()
            val userData = userSnap.data
            val privateData = privateSnap.data
            val fromCache = userSnap.metadata.isFromCache || privateSnap.metadata.isFromCache
            PremiumEntitlementState(
                userId = uid,
                isPremiumFlag = userData?.get("isPremium") as? Boolean ?: false,
                premiumStatusFlag = userData?.get("premiumStatus") as? Boolean ?: false,
                premiumType = userData?.readString("premiumType").orEmpty(),
                premiumExpiryDateMs = privateData?.readEpochMillis("premiumExpiryDate") ?: 0L,
                isLoaded = !fromCache,
                verificationError = fromCache,
                isFromCache = fromCache
            )
        } catch (e: Exception) {
            Log.w(TAG, "refreshPremiumEntitlement error: ${e.message}")
            PremiumEntitlementState(
                userId = uid,
                isLoaded = false,
                verificationError = true,
                isFromCache = true
            )
        }
    }
}
