package com.example.config

/**
 * Non-secret HTTPS endpoint configuration for the Matang Connect Cloudflare Worker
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

    const val WORKER_BASE_URL: String = "https://sparkmeet.doiphodesatyajeet1.workers.dev"

    fun resolveVerifySubscriptionUrl(baseUrl: String = WORKER_BASE_URL): String? {
        val trimmed = baseUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) return null
        if (trimmed == WORKER_BASE_URL_PLACEHOLDER) return null
        if (!trimmed.startsWith("https://", ignoreCase = false)) return null
        if (trimmed.contains("REPLACE_WITH_", ignoreCase = true)) return null
        val authorityAndPath = trimmed.removePrefix("https://")
        val host = authorityAndPath.substringBefore('/')
        if (host.isBlank() || authorityAndPath.any { it.isWhitespace() }) return null
        return "$trimmed$VERIFY_SUBSCRIPTION_PATH"
    }
}
