package com.example.service

import android.os.Build
import com.example.ui.navigation.SparkRoutes

object NotificationPermissionCoordinator {

    private val contextualTriggerRoutes = setOf(
        SparkRoutes.MESSAGES,
        SparkRoutes.CONNECTIONS,
        SparkRoutes.CHAT_DETAIL
    )

    /**
     * Determines whether to show the friendly in-app notification explanation dialog on Android 13+.
     *
     * Rules:
     * - Never request immediately after Google login or during onboarding setup.
     * - Only on Android 13+ (API 33+).
     * - User must be authenticated, auth check completed, and onboarding completed.
     * - Permission must NOT already be granted.
     * - [hasAlreadyPrompted] must be explicitly `false` (Wait while `null` / loading from DataStore)
     *   so users who already granted or declined are never asked repeatedly.
     * - Requires a contextual trigger: user is viewing Matches/Messages/Chat OR already has
     *   a match, sent/incoming request, or conversation.
     */
    fun shouldShowNotificationRationale(
        sdkInt: Int,
        isAuthenticated: Boolean,
        isAuthCheckCompleted: Boolean,
        isProfileCompleted: Boolean,
        currentRoute: String?,
        isPermissionGranted: Boolean,
        hasAlreadyPrompted: Boolean?,
        hasContextualEngagement: Boolean
    ): Boolean {
        if (sdkInt < Build.VERSION_CODES.TIRAMISU) return false
        if (!isAuthCheckCompleted || !isAuthenticated || !isProfileCompleted) return false
        if (currentRoute == null ||
            currentRoute in SparkRoutes.preOnboardingRoutes ||
            currentRoute == SparkRoutes.PROFILE_SETUP ||
            currentRoute == SparkRoutes.WELCOME_CARD
        ) {
            return false
        }
        if (isPermissionGranted) return false
        if (hasAlreadyPrompted != false) return false
        return hasContextualEngagement || currentRoute in contextualTriggerRoutes
    }
}
