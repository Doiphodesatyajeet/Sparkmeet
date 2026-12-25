package com.example.data.repository

import android.util.Log
import com.example.config.WorkerBillingConfig
import com.example.data.model.LimitPopupTrigger
import com.example.data.model.MonetizationLimits
import com.example.data.model.QuotaExhaustedException
import com.example.data.model.QuotaStatus
import com.example.data.model.RewardedAdPurpose
import com.example.data.model.RewardedAdSessionResult
import com.example.data.model.RewardVerificationPendingException
import com.example.data.model.SendMessageSecureResult
import com.example.data.model.SwipeActionResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Handles all server-verified SparkMeet monetization & quota calls against the
 * Cloudflare Worker backend:
 * - `/api/v1/getQuotaStatus`
 * - `/api/v1/performSwipeAction`
 * - `/api/v1/sendChatMessageSecure`
 * - `/api/v1/createRewardedAdSession`
 * - `/api/v1/cancelRewardedAdSession`
 * - `/api/v1/getRewardedAdSessionStatus`
 */
class MonetizationRepository(
    private val workerBaseUrl: String = WorkerBillingConfig.WORKER_BASE_URL,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val idTokenProvider: FirebaseIdTokenProvider = FirebaseAuthIdTokenProvider(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val pollDelayMs: Long = 2000L,
    private val maxPollAttempts: Int = 8
) {
    companion object {
        private const val TAG = "MonetizationRepo"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    suspend fun getQuotaStatus(): Result<QuotaStatus> = withContext(ioDispatcher) {
        val url = WorkerBillingConfig.resolveGetQuotaStatusUrl(workerBaseUrl)
            ?: return@withContext Result.failure(IllegalStateException("Worker URL is not configured."))

        executeAuthorizedPost(url, JSONObject()).mapCatching { json ->
            val boostEndMs = maxOf(
                json.optLong("boostEndTime", 0L),
                json.optLong("spotlightUntil", 0L)
            )
            QuotaStatus(
                isPremium = json.optBoolean("isPremium", false),
                premiumExpiryDateMs = json.optLong("premiumExpiryDate", 0L),
                dailyMessagesLimit = json.optInt(
                    "dailyMessagesLimit",
                    MonetizationLimits.FREE_DAILY_MESSAGE_LIMIT
                ),
                dailyMessagesSentCount = json.optInt("dailyMessagesSentCount", 0),
                bonusMessagesCount = json.optInt("bonusMessagesCount", 0),
                remainingMessages = json.optInt(
                    "remainingMessages",
                    MonetizationLimits.FREE_DAILY_MESSAGE_LIMIT
                ),
                dailySwipesLimit = json.optInt(
                    "dailySwipesLimit",
                    MonetizationLimits.FREE_DAILY_SWIPE_LIMIT
                ),
                dailySwipesCount = json.optInt("dailySwipesCount", 0),
                dailyLikesCount = json.optInt("dailyLikesCount", 0),
                bonusSwipesCount = json.optInt("bonusSwipesCount", 0),
                remainingSwipes = json.optInt(
                    "remainingSwipes",
                    MonetizationLimits.FREE_DAILY_SWIPE_LIMIT
                ),
                spotlightUntilMs = boostEndMs,
                isLoaded = true
            )
        }
    }

    suspend fun performSwipeAction(
        targetUserId: String,
        action: String,
        isSuperLike: Boolean = action.equals("SUPER_LIKE", ignoreCase = true)
    ): Result<SwipeActionResult> = withContext(ioDispatcher) {
        val cleanTarget = targetUserId.trim()
        val normalizedAction = action.trim().uppercase()
        if (cleanTarget.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Invalid target user ID."))
        }
        if (normalizedAction !in setOf("LIKE", "PASS", "SUPER_LIKE")) {
            return@withContext Result.failure(IllegalArgumentException("Invalid swipe action."))
        }

        val url = WorkerBillingConfig.resolvePerformSwipeActionUrl(workerBaseUrl)
            ?: return@withContext Result.failure(IllegalStateException("Worker URL is not configured."))

        val payload = JSONObject().apply {
            put("targetUserId", cleanTarget)
            put("action", normalizedAction)
            put("isSuperLike", isSuperLike)
        }

        executeAuthorizedPost(url, payload, LimitPopupTrigger.SWIPE).mapCatching { json ->
            SwipeActionResult(
                isMutual = json.optBoolean("isMutual", false),
                matchId = json.optString("matchId", ""),
                isPremium = json.optBoolean("isPremium", false),
                dailySwipesLimit = json.optInt(
                    "dailySwipesLimit",
                    MonetizationLimits.FREE_DAILY_SWIPE_LIMIT
                ),
                dailySwipesCount = json.optInt("dailySwipesCount", 0),
                dailyLikesCount = json.optInt("dailyLikesCount", 0),
                bonusSwipesCount = json.optInt("bonusSwipesCount", 0),
                remainingSwipes = json.optInt("remainingSwipes", 0),
                duplicate = json.optBoolean("duplicate", false),
                alreadyLiked = json.optBoolean("alreadyLiked", false),
                alreadyPending = json.optBoolean("alreadyPending", false),
                alreadyConnected = json.optBoolean("alreadyConnected", false),
                acceptedIncoming = json.optBoolean("acceptedIncoming", false)
            )
        }
    }

    suspend fun sendChatMessageSecure(
        targetUserId: String,
        text: String,
        type: String = "TEXT",
        mediaUrl: String? = null,
        clientMessageId: String? = null
    ): Result<SendMessageSecureResult> = withContext(ioDispatcher) {
        val cleanTarget = targetUserId.trim()
        val cleanText = text.trim()
        val normalizedType = type.trim().uppercase()
        val cleanMediaUrl = mediaUrl?.trim().orEmpty()
        val effectiveClientMessageId = clientMessageId?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "cmsg_${UUID.randomUUID().toString().replace("-", "")}"

        if (cleanTarget.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Invalid target user ID."))
        }
        if (normalizedType !in setOf("TEXT", "IMAGE")) {
            return@withContext Result.failure(
                IllegalArgumentException("Only TEXT and IMAGE messages are supported.")
            )
        }
        if (normalizedType == "TEXT" && cleanText.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Message text is required."))
        }
        if (normalizedType == "IMAGE" && cleanMediaUrl.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Media URL is required."))
        }

        val url = WorkerBillingConfig.resolveSendChatMessageUrl(workerBaseUrl)
            ?: return@withContext Result.failure(IllegalStateException("Worker URL is not configured."))

        val payload = JSONObject().apply {
            put("targetUserId", cleanTarget)
            put("text", cleanText)
            put("type", normalizedType)
            put("clientMessageId", effectiveClientMessageId)
            if (cleanMediaUrl.isNotEmpty()) {
                put("mediaUrl", cleanMediaUrl)
            }
        }

        executeAuthorizedPost(url, payload, LimitPopupTrigger.CHAT).mapCatching { json ->
            SendMessageSecureResult(
                messageId = json.optString("messageId", ""),
                conversationId = json.optString("conversationId", ""),
                isPremium = json.optBoolean("isPremium", false),
                dailyMessagesLimit = json.optInt(
                    "dailyMessagesLimit",
                    MonetizationLimits.FREE_DAILY_MESSAGE_LIMIT
                ),
                dailyMessagesSentCount = json.optInt("dailyMessagesSentCount", 0),
                bonusMessagesCount = json.optInt("bonusMessagesCount", 0),
                remainingMessages = json.optInt("remainingMessages", 0),
                duplicate = json.optBoolean("duplicate", false)
            )
        }
    }

    suspend fun createRewardedAdSession(
        purpose: RewardedAdPurpose
    ): Result<RewardedAdSessionResult> = withContext(ioDispatcher) {
        val url = WorkerBillingConfig.resolveCreateRewardedSessionUrl(workerBaseUrl)
            ?: return@withContext Result.failure(IllegalStateException("Worker URL is not configured."))

        val payload = JSONObject().apply {
            put("purpose", purpose.apiValue)
        }

        executeAuthorizedPost(url, payload).mapCatching { json ->
            RewardedAdSessionResult(
                sessionId = json.optString("sessionId", ""),
                userId = json.optString("userId", ""),
                purpose = purpose,
                status = json.optString("status", "PENDING"),
                rewardAmount = json.optInt(
                    "rewardAmount",
                    MonetizationLimits.REWARD_AD_BONUS_AMOUNT
                ),
                expiresAtMs = json.optLong("expiresAt", 0L)
            )
        }
    }

    suspend fun cancelRewardedAdSession(sessionId: String): Result<Unit> = withContext(ioDispatcher) {
        val cleanId = sessionId.trim()
        if (cleanId.isEmpty()) return@withContext Result.success(Unit)
        val url = WorkerBillingConfig.resolveCancelRewardedSessionUrl(workerBaseUrl)
            ?: return@withContext Result.failure(IllegalStateException("Worker URL is not configured."))

        val payload = JSONObject().apply {
            put("sessionId", cleanId)
        }
        executeAuthorizedPost(url, payload).map { Unit }
    }

    suspend fun getRewardedAdSessionStatus(
        sessionId: String
    ): Result<RewardedAdSessionResult> = withContext(ioDispatcher) {
        val cleanId = sessionId.trim()
        if (cleanId.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Session ID is missing."))
        }
        val url = WorkerBillingConfig.resolveGetRewardedSessionStatusUrl(workerBaseUrl)
            ?: return@withContext Result.failure(IllegalStateException("Worker URL is not configured."))

        val payload = JSONObject().apply {
            put("sessionId", cleanId)
        }

        executeAuthorizedPost(url, payload).mapCatching { json ->
            val purpose = RewardedAdPurpose.entries.firstOrNull {
                it.apiValue.equals(json.optString("purpose", "SWIPES"), ignoreCase = true)
            } ?: RewardedAdPurpose.SWIPES

            val boostEndMs = maxOf(
                json.optLong("boostEndTime", 0L),
                json.optLong("spotlightUntil", 0L)
            )
            val isBoostActive = json.optBoolean("isBoostActive", boostEndMs > System.currentTimeMillis())

            val hasQuotaFields = json.has("remainingMessages") ||
                json.has("remainingSwipes") ||
                json.has("boostEndTime")
            val quotaStatus = if (hasQuotaFields) {
                QuotaStatus(
                    isPremium = false,
                    dailyMessagesLimit = json.optInt(
                        "dailyMessagesLimit",
                        MonetizationLimits.FREE_DAILY_MESSAGE_LIMIT
                    ),
                    dailyMessagesSentCount = json.optInt("dailyMessagesSentCount", 0),
                    bonusMessagesCount = json.optInt("bonusMessagesCount", 0),
                    remainingMessages = json.optInt(
                        "remainingMessages",
                        MonetizationLimits.FREE_DAILY_MESSAGE_LIMIT
                    ),
                    dailySwipesLimit = json.optInt(
                        "dailySwipesLimit",
                        MonetizationLimits.FREE_DAILY_SWIPE_LIMIT
                    ),
                    dailySwipesCount = json.optInt("dailySwipesCount", 0),
                    bonusSwipesCount = json.optInt("bonusSwipesCount", 0),
                    remainingSwipes = json.optInt(
                        "remainingSwipes",
                        MonetizationLimits.FREE_DAILY_SWIPE_LIMIT
                    ),
                    spotlightUntilMs = boostEndMs,
                    isLoaded = true
                )
            } else {
                null
            }

            RewardedAdSessionResult(
                sessionId = json.optString("sessionId", cleanId),
                userId = json.optString("userId", ""),
                purpose = purpose,
                status = json.optString("status", ""),
                rewardAmount = json.optInt(
                    "rewardAmount",
                    MonetizationLimits.REWARD_AD_BONUS_AMOUNT
                ),
                boostEndTimeMs = boostEndMs,
                isBoostActive = isBoostActive,
                quotaStatus = quotaStatus
            )
        }
    }

    suspend fun pollRewardedSessionForReward(
        sessionId: String
    ): Result<RewardedAdSessionResult> = withContext(ioDispatcher) {
        val attempts = maxPollAttempts.coerceAtLeast(1)
        var lastError: Throwable? = null
        var sawPendingStatus = false
        for (attempt in 0 until attempts) {
            val statusResult = getRewardedAdSessionStatus(sessionId)
            statusResult.fold(
                onSuccess = { session ->
                    lastError = null
                    when {
                        session.status.equals("REWARDED", ignoreCase = true) -> {
                            return@withContext Result.success(session)
                        }
                        session.status.equals("ABANDONED", ignoreCase = true) ||
                            session.status.equals("EXPIRED", ignoreCase = true) -> {
                            return@withContext Result.failure(
                                IllegalStateException("Rewarded ad session was ${session.status.lowercase()}.")
                            )
                        }
                        session.status.equals("PENDING", ignoreCase = true) -> {
                            sawPendingStatus = true
                        }
                    }
                },
                onFailure = { err ->
                    lastError = err
                }
            )
            if (attempt < attempts - 1 && pollDelayMs > 0L) {
                delay(pollDelayMs)
            }
        }
        val finalError = if (sawPendingStatus) {
            RewardVerificationPendingException(
                sessionId = sessionId,
                message = "Reward is still awaiting server-side AdMob verification."
            )
        } else {
            lastError ?: RewardVerificationPendingException(
                sessionId = sessionId,
                message = "Reward is still awaiting server-side AdMob verification."
            )
        }
        Result.failure(finalError)
    }

    private suspend fun executeAuthorizedPost(
        endpointUrl: String,
        payload: JSONObject,
        quotaTriggerHint: LimitPopupTrigger? = null
    ): Result<JSONObject> {
        val initialToken = try {
            idTokenProvider.getIdToken(false)?.trim()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to obtain Firebase ID token: ${e.javaClass.simpleName}")
            return Result.failure(IllegalStateException("Please sign in to continue."))
        }
        if (initialToken.isNullOrEmpty()) {
            return Result.failure(IllegalStateException("Please sign in to continue."))
        }

        var attempt = performPost(endpointUrl, initialToken, payload, quotaTriggerHint)
        if (attempt is PostOutcome.HttpFailure && attempt.code == 401) {
            val refreshedToken = try {
                idTokenProvider.getIdToken(true)?.trim()
            } catch (_: Exception) {
                null
            }
            if (refreshedToken.isNullOrEmpty()) {
                return Result.failure(IllegalStateException("Session expired. Please sign in again."))
            }
            attempt = performPost(endpointUrl, refreshedToken, payload, quotaTriggerHint)
        }

        return when (attempt) {
            is PostOutcome.Success -> Result.success(attempt.json)
            is PostOutcome.HttpFailure -> Result.failure(attempt.exception)
            is PostOutcome.TransportFailure -> Result.failure(attempt.exception)
        }
    }

    private sealed interface PostOutcome {
        data class Success(val json: JSONObject) : PostOutcome
        data class HttpFailure(val code: Int, val exception: Throwable) : PostOutcome
        data class TransportFailure(val exception: Throwable) : PostOutcome
    }

    private fun performPost(
        endpointUrl: String,
        idToken: String,
        payload: JSONObject,
        quotaTriggerHint: LimitPopupTrigger?
    ): PostOutcome {
        val request = Request.Builder()
            .url(endpointUrl)
            .header("Authorization", "Bearer $idToken")
            .header("Accept", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return try {
            httpClient.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                val parsed = runCatching {
                    if (rawBody.isBlank()) JSONObject() else JSONObject(rawBody)
                }.getOrNull()

                if (response.isSuccessful) {
                    if (parsed == null) {
                        PostOutcome.HttpFailure(
                            response.code,
                            IllegalStateException("Invalid server response.")
                        )
                    } else if (parsed.has("success") && !parsed.optBoolean("success", true)) {
                        PostOutcome.HttpFailure(
                            response.code,
                            mapServerError(response.code, parsed, quotaTriggerHint)
                        )
                    } else {
                        PostOutcome.Success(parsed)
                    }
                } else {
                    PostOutcome.HttpFailure(
                        response.code,
                        mapServerError(response.code, parsed, quotaTriggerHint)
                    )
                }
            }
        } catch (e: SocketTimeoutException) {
            PostOutcome.TransportFailure(
                IllegalStateException("Request timed out. Please check your connection.", e)
            )
        } catch (e: InterruptedIOException) {
            PostOutcome.TransportFailure(
                IllegalStateException("Request timed out. Please try again.", e)
            )
        } catch (e: IOException) {
            PostOutcome.TransportFailure(
                IllegalStateException("Network error. Please check your internet connection.", e)
            )
        } catch (e: Exception) {
            PostOutcome.TransportFailure(
                IllegalStateException(e.message ?: "Request failed.", e)
            )
        }
    }

    private fun mapServerError(
        httpCode: Int,
        json: JSONObject?,
        quotaTriggerHint: LimitPopupTrigger?
    ): Throwable {
        val errorMsg = json?.optString("error", "")?.trim().orEmpty()
            .ifBlank { "Request failed (HTTP $httpCode)." }
        val code = json?.optString("code", "")?.trim().orEmpty()
        val details = json?.optJSONObject("details")

        val resolvedTrigger = when {
            code.equals("CHAT_QUOTA_EXCEEDED", ignoreCase = true) -> LimitPopupTrigger.CHAT
            code.equals("SWIPE_QUOTA_EXCEEDED", ignoreCase = true) -> LimitPopupTrigger.SWIPE
            httpCode == 429 && quotaTriggerHint != null -> quotaTriggerHint
            else -> null
        }

        if (resolvedTrigger != null) {
            val status = when (resolvedTrigger) {
                LimitPopupTrigger.CHAT -> QuotaStatus(
                    isPremium = false,
                    dailyMessagesLimit = details?.optInt(
                        "dailyLimit",
                        MonetizationLimits.FREE_DAILY_MESSAGE_LIMIT
                    ) ?: MonetizationLimits.FREE_DAILY_MESSAGE_LIMIT,
                    dailyMessagesSentCount = details?.optInt(
                        "dailyUsed",
                        MonetizationLimits.FREE_DAILY_MESSAGE_LIMIT
                    ) ?: MonetizationLimits.FREE_DAILY_MESSAGE_LIMIT,
                    bonusMessagesCount = details?.optInt("bonusRemaining", 0) ?: 0,
                    remainingMessages = details?.optInt("remainingMessages", 0) ?: 0,
                    isLoaded = true
                )
                LimitPopupTrigger.SWIPE -> QuotaStatus(
                    isPremium = false,
                    dailySwipesLimit = details?.optInt(
                        "dailyLimit",
                        MonetizationLimits.FREE_DAILY_SWIPE_LIMIT
                    ) ?: MonetizationLimits.FREE_DAILY_SWIPE_LIMIT,
                    dailySwipesCount = details?.optInt(
                        "dailyUsed",
                        MonetizationLimits.FREE_DAILY_SWIPE_LIMIT
                    ) ?: MonetizationLimits.FREE_DAILY_SWIPE_LIMIT,
                    bonusSwipesCount = details?.optInt("bonusRemaining", 0) ?: 0,
                    remainingSwipes = details?.optInt("remainingSwipes", 0) ?: 0,
                    isLoaded = true
                )
            }
            return QuotaExhaustedException(
                trigger = resolvedTrigger,
                message = errorMsg,
                quotaStatus = status
            )
        }

        return IllegalStateException(errorMsg)
    }
}
