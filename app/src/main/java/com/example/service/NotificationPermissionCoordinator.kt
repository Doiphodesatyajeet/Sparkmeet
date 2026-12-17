package com.example.service

import android.os.Build

object NotificationPermissionCoordinator {

    /**
     * Determines whether Android 13+ POST_NOTIFICATIONS should be requested immediately after login.
     *
     * Rules:
     * - Only on Android 13+ (API 33+).
     * - User must have completed auth check, be authenticated, and be on a post-login route.
     * - Permission must NOT already be granted.
     * - [hasAlreadyPrompted] must be explicitly `false` (Wait while `null` / loading from DataStore)
     *   so users who already granted or denied the prompt are never asked repeatedly.
     */
    fun shouldRequestNotificationPermissionAfterLogin(
        sdkInt: Int,
        isAuthenticated: Boolean,
        isAuthCheckCompleted: Boolean,
        isOnAuthenticatedRoute: Boolean,
        isPermissionGranted: Boolean,
        hasAlreadyPrompted: Boolean?
    ): Boolean {
        if (sdkInt < Build.VERSION_CODES.TIRAMISU) return false
        if (!isAuthCheckCompleted || !isAuthenticated || !isOnAuthenticatedRoute) return false
        if (isPermissionGranted) return false
        return hasAlreadyPrompted == false
    }
}
