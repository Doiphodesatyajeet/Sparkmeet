package com.example.data.repository

import android.util.Log
import com.example.BuildConfig
import com.example.config.WorkerBillingConfig
import com.example.data.model.FeedbackCategory
import com.example.data.model.FeedbackLimits
import com.example.data.model.FeedbackReceipt
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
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

class SafetyRepository(
    private val firestoreProvider: () -> FirebaseFirestore = { FirebaseFirestore.getInstance() },
    private val workerBaseUrl: String = WorkerBillingConfig.WORKER_BASE_URL,
    private val httpClient: OkHttpClient = MonetizationRepository.defaultHttpClient(),
    private val idTokenProvider: FirebaseIdTokenProvider = FirebaseAuthIdTokenProvider(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val appVersionNameProvider: () -> String = { BuildConfig.VERSION_NAME },
    private val appVersionCodeProvider: () -> Int = { BuildConfig.VERSION_CODE }
) {
    constructor(firestore: FirebaseFirestore) : this(firestoreProvider = { firestore })

    companion object {
        private const val TAG = "SafetyRepository"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun validateFeedbackMessage(rawMessage: String): String? {
            val trimmed = rawMessage.trim()
            return when {
                trimmed.isEmpty() -> "Please enter your feedback message."
                trimmed.length < FeedbackLimits.MIN_MESSAGE_LENGTH ->
                    "Please enter at least ${FeedbackLimits.MIN_MESSAGE_LENGTH} characters."
                trimmed.length > FeedbackLimits.MAX_MESSAGE_LENGTH ->
                    "Feedback cannot exceed ${FeedbackLimits.MAX_MESSAGE_LENGTH} characters."
                else -> null
            }
        }
    }

    suspend fun submitReport(
        reporterId: String,
        reportedUserId: String,
        reportedPostId: String = "",
        reason: String,
        details: String = ""
    ): Result<Unit> {
        if (reporterId.isBlank() || reportedUserId.isBlank()) {
            return Result.failure(IllegalArgumentException("Invalid report target"))
        }
        return try {
            val reportId = "rep_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"
            val targetType = if (reportedPostId.isNotBlank()) "POST" else "USER"
            firestoreProvider().collection("reports")
                .document(reportId)
                .set(
                    mapOf(
                        "reportId" to reportId,
                        "reporterId" to reporterId,
                        "reportedUserId" to reportedUserId,
                        "reportedPostId" to reportedPostId,
                        "targetType" to targetType,
                        "reason" to reason.trim(),
                        "details" to details.trim(),
                        "createdAt" to System.currentTimeMillis(),
                        "isResolved" to false
                    )
                )
                .await()
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "submitReport failed", e)
            Result.failure(e)
        }
    }

    suspend fun submitInAppFeedback(
        category: FeedbackCategory,
        message: String,
        clientSubmissionId: String = UUID.randomUUID().toString()
    ): Result<FeedbackReceipt> = withContext(ioDispatcher) {
        val validationError = validateFeedbackMessage(message)
        if (validationError != null) {
            return@withContext Result.failure(IllegalArgumentException(validationError))
        }

        val cleanMessage = message.trim()
        val cleanSubmissionId = clientSubmissionId.trim()
            .takeIf { it.matches(Regex("^[a-zA-Z0-9_-]{8,64}$")) }
            ?: UUID.randomUUID().toString()

        val endpointUrl = WorkerBillingConfig.resolveSubmitFeedbackUrl(workerBaseUrl)
            ?: return@withContext Result.failure(
                IllegalStateException("Feedback service URL is not configured.")
            )

        val initialToken = try {
            idTokenProvider.getIdToken(false)?.trim()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to obtain Firebase ID token for feedback: ${e.javaClass.simpleName}")
            return@withContext Result.failure(
                IllegalStateException("Please sign in to submit feedback.")
            )
        }
        if (initialToken.isNullOrEmpty()) {
            return@withContext Result.failure(
                IllegalStateException("Please sign in to submit feedback.")
            )
        }

        val payload = JSONObject().apply {
            put("category", category.apiValue)
            put("message", cleanMessage)
            put("appVersionName", appVersionNameProvider().trim().take(64))
            put("appVersionCode", appVersionCodeProvider().coerceAtLeast(0))
            put("clientSubmissionId", cleanSubmissionId)
        }

        var outcome = executeFeedbackPost(endpointUrl, initialToken, payload)
        if (outcome is FeedbackHttpOutcome.HttpError && outcome.code == 401) {
            val refreshedToken = try {
                idTokenProvider.getIdToken(true)?.trim()
            } catch (_: Exception) {
                null
            }
            if (refreshedToken.isNullOrEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException("Session expired. Please sign in again and retry.")
                )
            }
            outcome = executeFeedbackPost(endpointUrl, refreshedToken, payload)
        }

        when (outcome) {
            is FeedbackHttpOutcome.TransportFailure -> Result.failure(outcome.error)
            is FeedbackHttpOutcome.HttpError -> Result.failure(IllegalStateException(outcome.message))
            is FeedbackHttpOutcome.Success -> parseFeedbackReceipt(outcome.json, category)
        }
    }

    private sealed interface FeedbackHttpOutcome {
        data class Success(val json: JSONObject) : FeedbackHttpOutcome
        data class HttpError(val code: Int, val message: String) : FeedbackHttpOutcome
        data class TransportFailure(val error: Exception) : FeedbackHttpOutcome
    }

    private fun executeFeedbackPost(
        endpointUrl: String,
        idToken: String,
        payload: JSONObject
    ): FeedbackHttpOutcome {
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
                    if (rawBody.isBlank()) null else JSONObject(rawBody)
                }.getOrNull()

                if (response.isSuccessful) {
                    if (parsed == null || !parsed.optBoolean("success", false)) {
                        val serverErr = parsed?.optString("error", "")?.trim().orEmpty()
                            .ifBlank { "Unable to confirm feedback submission." }
                        FeedbackHttpOutcome.HttpError(response.code, serverErr)
                    } else {
                        FeedbackHttpOutcome.Success(parsed)
                    }
                } else {
                    val serverErr = parsed?.optString("error", "")?.trim().orEmpty()
                    val fallback = when (response.code) {
                        400 -> "Please check your feedback category and message and try again."
                        401 -> "Please sign in again to submit feedback."
                        403 -> "Your account is not permitted to submit feedback right now."
                        429 -> "Too many feedback submissions. Please wait a moment and try again."
                        502, 503, 504 -> "Feedback server is temporarily unavailable. Please try again."
                        else -> "Failed to submit feedback (HTTP ${response.code})."
                    }
                    FeedbackHttpOutcome.HttpError(
                        response.code,
                        serverErr.ifBlank { fallback }
                    )
                }
            }
        } catch (e: SocketTimeoutException) {
            FeedbackHttpOutcome.TransportFailure(
                IllegalStateException("Request timed out. Please check your connection and try again.", e)
            )
        } catch (e: InterruptedIOException) {
            FeedbackHttpOutcome.TransportFailure(
                IllegalStateException("Request timed out. Please try again.", e)
            )
        } catch (e: IOException) {
            FeedbackHttpOutcome.TransportFailure(
                IllegalStateException("Network error while sending feedback. Please check your connection.", e)
            )
        } catch (e: Exception) {
            FeedbackHttpOutcome.TransportFailure(
                IllegalStateException(e.message ?: "Could not submit feedback.", e)
            )
        }
    }

    private fun parseFeedbackReceipt(
        json: JSONObject,
        fallbackCategory: FeedbackCategory
    ): Result<FeedbackReceipt> {
        val feedbackId = json.optString("feedbackId", "").trim()
        if (feedbackId.isEmpty()) {
            return Result.failure(IllegalStateException("Server did not return a feedback reference ID."))
        }
        val rawCategory = json.optString("category", fallbackCategory.apiValue).trim()
        val resolvedCategory = FeedbackCategory.entries.firstOrNull {
            it.apiValue.equals(rawCategory, ignoreCase = true)
        } ?: fallbackCategory
        return Result.success(
            FeedbackReceipt(
                feedbackId = feedbackId,
                category = resolvedCategory,
                status = json.optString("status", "OPEN").ifBlank { "OPEN" },
                submittedAtMs = json.optLong("submittedAt", System.currentTimeMillis()),
                duplicate = json.optBoolean("duplicate", false)
            )
        )
    }
}
