package com.example.config

/**
 * Non-secret HTTPS endpoint configuration for the SparkMeet Cloudflare Worker
 * subscription verification backend.
 *
 * SECURITY REQUIREMENTS:
 * - Never place Cloudflare API tokens, Worker secrets, or Google Play service-account
 *   credentials in this file or anywhere in the APK.
 * - Only HTTPS URLs are permitted; placeholder or non-HTTPS URLs fail closed.
 */
object WorkerBillingConfig {
    const val WORKER_BASE_URL_PLACEHOLDER = "https://REPLACE_WITH_DEPLOYED_CLOUDFLARE_WORKER_URL"
    const val VERIFY_SUBSCRIPTION_PATH = "/api/v1/verifyAndActivateSubscription"
    const val GENERATE_CLOUDINARY_SIGNATURE_PATH = "/api/v1/generateCloudinarySignature"
    const val PERFORM_SWIPE_ACTION_PATH = "/api/v1/performSwipeAction"
    const val SEND_CHAT_MESSAGE_PATH = "/api/v1/sendChatMessageSecure"
    const val GET_QUOTA_STATUS_PATH = "/api/v1/getQuotaStatus"
    const val CREATE_REWARDED_SESSION_PATH = "/api/v1/createRewardedAdSession"
    const val CANCEL_REWARDED_SESSION_PATH = "/api/v1/cancelRewardedAdSession"
    const val GET_REWARDED_SESSION_STATUS_PATH = "/api/v1/getRewardedAdSessionStatus"
    const val SUBMIT_FEEDBACK_PATH = "/api/v1/submitFeedback"

    const val WORKER_BASE_URL: String = "https://sparkmeet.doiphodesatyajeet1.workers.dev"

    fun resolveEndpointUrl(path: String, baseUrl: String = WORKER_BASE_URL): String? {
        val trimmed = baseUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) return null
        if (trimmed == WORKER_BASE_URL_PLACEHOLDER) return null
        if (!trimmed.startsWith("https://", ignoreCase = false)) return null
        if (trimmed.contains("REPLACE_WITH_", ignoreCase = true)) return null
        val authorityAndPath = trimmed.removePrefix("https://")
        val host = authorityAndPath.substringBefore('/')
        if (host.isBlank() || authorityAndPath.any { it.isWhitespace() }) return null
        val normalizedPath = if (path.startsWith("/")) path else "/$path"
        return "$trimmed$normalizedPath"
    }

    fun resolveVerifySubscriptionUrl(baseUrl: String = WORKER_BASE_URL): String? =
        resolveEndpointUrl(VERIFY_SUBSCRIPTION_PATH, baseUrl)

    fun resolveCloudinarySignatureUrl(baseUrl: String = WORKER_BASE_URL): String? =
        resolveEndpointUrl(GENERATE_CLOUDINARY_SIGNATURE_PATH, baseUrl)

    fun resolvePerformSwipeActionUrl(baseUrl: String = WORKER_BASE_URL): String? =
        resolveEndpointUrl(PERFORM_SWIPE_ACTION_PATH, baseUrl)

    fun resolveSendChatMessageUrl(baseUrl: String = WORKER_BASE_URL): String? =
        resolveEndpointUrl(SEND_CHAT_MESSAGE_PATH, baseUrl)

    fun resolveGetQuotaStatusUrl(baseUrl: String = WORKER_BASE_URL): String? =
        resolveEndpointUrl(GET_QUOTA_STATUS_PATH, baseUrl)

    fun resolveCreateRewardedSessionUrl(baseUrl: String = WORKER_BASE_URL): String? =
        resolveEndpointUrl(CREATE_REWARDED_SESSION_PATH, baseUrl)

    fun resolveCancelRewardedSessionUrl(baseUrl: String = WORKER_BASE_URL): String? =
        resolveEndpointUrl(CANCEL_REWARDED_SESSION_PATH, baseUrl)

    fun resolveGetRewardedSessionStatusUrl(baseUrl: String = WORKER_BASE_URL): String? =
        resolveEndpointUrl(GET_REWARDED_SESSION_STATUS_PATH, baseUrl)

    fun resolveSubmitFeedbackUrl(baseUrl: String = WORKER_BASE_URL): String? =
        resolveEndpointUrl(SUBMIT_FEEDBACK_PATH, baseUrl)
}
