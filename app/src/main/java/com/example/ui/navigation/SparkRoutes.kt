package com.example.ui.navigation

import android.net.Uri
import com.example.data.model.UserProfile

object SparkRoutes {
    const val SPLASH = "splash"
    const val ONBOARDING = "onboarding"
    const val AUTH = "auth"
    const val PROFILE_SETUP = "profile_setup"
    const val WELCOME_CARD = "welcome_card"

    const val HOME = "home"
    const val DISCOVER = "discover"
    const val CONNECTIONS = "connections"
    const val MESSAGES = "messages"
    const val PROFILE = "profile"

    const val CREATE_POST = "create_post"
    const val NOTIFICATIONS = "notifications"
    const val EDIT_PROFILE = "edit_profile"
    const val SETTINGS = "settings"
    const val PREMIUM = "premium"
    const val PROFILE_VISITORS = "profile_visitors"
    const val WHO_LIKED_ME = "who_liked_me"

    const val USER_DETAIL = "user_detail/{userId}"
    const val CHAT_DETAIL = "chat_detail/{userId}"

    fun userDetail(userId: String): String = "user_detail/${Uri.encode(userId)}"
    fun chatDetail(userId: String): String = "chat_detail/${Uri.encode(userId)}"

    val bottomTabRoutes = setOf(HOME, DISCOVER, CONNECTIONS, MESSAGES, PROFILE)
    val preOnboardingRoutes = setOf(SPLASH, ONBOARDING, AUTH)
}

object SparkRouteGuard {
    fun resolvePostAuthRoute(profile: UserProfile?): String {
        return if (profile != null && profile.isFullyCompleted) {
            SparkRoutes.HOME
        } else {
            SparkRoutes.PROFILE_SETUP
        }
    }

    fun resolveGuardedRoute(
        requestedRoute: String,
        isAuthenticated: Boolean,
        isAuthCheckCompleted: Boolean,
        currentProfile: UserProfile?
    ): String {
        if (requestedRoute in SparkRoutes.preOnboardingRoutes) {
            return requestedRoute
        }
        if (!isAuthCheckCompleted) {
            return SparkRoutes.SPLASH
        }
        if (!isAuthenticated) {
            return SparkRoutes.AUTH
        }
        if (requestedRoute == SparkRoutes.PROFILE_SETUP) {
            return SparkRoutes.PROFILE_SETUP
        }
        if (currentProfile == null || !currentProfile.isFullyCompleted) {
            return SparkRoutes.PROFILE_SETUP
        }
        return requestedRoute
    }
}
