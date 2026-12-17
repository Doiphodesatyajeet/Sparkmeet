package com.example

import com.example.data.model.UserProfile
import com.example.data.model.evaluateSocialOnboardingCompletion
import com.example.ui.navigation.SparkRouteGuard
import com.example.ui.navigation.SparkRoutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingNavigationTest {

    @Test
    fun newUserWithNullProfile_routesToProfileSetup() {
        val nextRoute = SparkRouteGuard.resolvePostAuthRoute(null)
        assertEquals(SparkRoutes.PROFILE_SETUP, nextRoute)
    }

    @Test
    fun newGoogleUserWithOnlyDisplayNameAndPhoto_isIncompleteAndRoutesToProfileSetup() {
        val googleOnlyUser = UserProfile(
            userId = "google_new_uid",
            name = "Aarav Sharma",
            email = "aarav@example.com",
            photoUrl = "https://lh3.googleusercontent.com/avatar.jpg"
        )

        assertFalse(googleOnlyUser.isFullyCompleted)
        assertEquals(SparkRoutes.PROFILE_SETUP, SparkRouteGuard.resolvePostAuthRoute(googleOnlyUser))
    }

    @Test
    fun presenceStubFieldsOnly_doNotCompleteOnboarding() {
        val stubEval = evaluateSocialOnboardingCompletion(
            explicitCompleteFlag = false,
            explicitIncompleteFlag = false,
            name = "",
            firstName = "",
            city = "",
            country = "",
            location = "",
            bio = "",
            interests = emptyList()
        )

        assertFalse(stubEval.isCompleted)
        assertFalse(stubEval.hasExplicitIncompleteFlag)

        val stubProfile = UserProfile(userId = "stub_uid", isOnline = true)
        assertFalse(stubProfile.isFullyCompleted)
        assertEquals(SparkRoutes.PROFILE_SETUP, SparkRouteGuard.resolvePostAuthRoute(stubProfile))
    }

    @Test
    fun placeholderSparkUserName_doesNotTriggerLegacyCompletion() {
        val placeholderEval = evaluateSocialOnboardingCompletion(
            explicitCompleteFlag = false,
            explicitIncompleteFlag = false,
            name = "Spark User",
            firstName = "Spark User",
            city = "Pune",
            country = "India",
            location = "Pune, India",
            bio = "Looking to meet friends",
            interests = listOf("Coffee")
        )
        assertFalse(placeholderEval.isCompleted)

        val placeholderProfile = UserProfile(
            userId = "placeholder_uid",
            name = "Spark User",
            firstName = "User",
            city = "Pune",
            bio = "Hello",
            interests = listOf("Music")
        )
        assertFalse(placeholderProfile.isFullyCompleted)
    }

    @Test
    fun explicitOnboardingCompletedFalse_overridesPopulatedProfileFields() {
        val eval = evaluateSocialOnboardingCompletion(
            explicitCompleteFlag = false,
            explicitIncompleteFlag = true,
            name = "Rohan",
            firstName = "Rohan",
            city = "Delhi",
            country = "India",
            location = "Delhi, India",
            bio = "Love tech and weekend cricket.",
            interests = listOf("Tech", "Sports")
        )
        assertFalse(eval.isCompleted)
        assertTrue(eval.hasExplicitIncompleteFlag)

        val profileWithExplicitFalse = UserProfile(
            userId = "partial_uid",
            name = "Rohan",
            city = "Delhi",
            bio = "Love tech and weekend cricket.",
            interests = listOf("Tech", "Sports"),
            onboardingCompleted = false,
            profileCompleted = false,
            isProfileComplete = false,
            hasExplicitIncompleteOnboarding = eval.hasExplicitIncompleteFlag
        )
        assertFalse(profileWithExplicitFalse.isFullyCompleted)
        assertEquals(SparkRoutes.PROFILE_SETUP, SparkRouteGuard.resolvePostAuthRoute(profileWithExplicitFalse))
    }

    @Test
    fun routeGuard_holdsProtectedRoutesAtSplashUntilAuthCheckCompletes() {
        val protectedBeforeCheck = listOf(
            SparkRoutes.PROFILE_SETUP,
            SparkRoutes.HOME,
            SparkRoutes.DISCOVER,
            SparkRoutes.CONNECTIONS,
            SparkRoutes.MESSAGES,
            SparkRoutes.PROFILE
        )
        protectedBeforeCheck.forEach { route ->
            assertEquals(
                SparkRoutes.SPLASH,
                SparkRouteGuard.resolveGuardedRoute(
                    requestedRoute = route,
                    isAuthenticated = true,
                    isAuthCheckCompleted = false,
                    currentProfile = null
                )
            )
        }
        assertEquals(
            SparkRoutes.AUTH,
            SparkRouteGuard.resolveGuardedRoute(
                requestedRoute = SparkRoutes.AUTH,
                isAuthenticated = false,
                isAuthCheckCompleted = false,
                currentProfile = null
            )
        )
    }

    @Test
    fun routeGuard_redirectsUnauthenticatedProtectedRoutesToAuth() {
        val protectedRoutes = listOf(
            SparkRoutes.PROFILE_SETUP,
            SparkRoutes.HOME,
            SparkRoutes.DISCOVER,
            SparkRoutes.CONNECTIONS,
            SparkRoutes.MESSAGES,
            SparkRoutes.PROFILE,
            SparkRoutes.CREATE_POST,
            SparkRoutes.NOTIFICATIONS,
            SparkRoutes.EDIT_PROFILE,
            SparkRoutes.SETTINGS
        )
        protectedRoutes.forEach { route ->
            assertEquals(
                SparkRoutes.AUTH,
                SparkRouteGuard.resolveGuardedRoute(
                    requestedRoute = route,
                    isAuthenticated = false,
                    isAuthCheckCompleted = true,
                    currentProfile = null
                )
            )
        }
    }

    @Test
    fun routeGuard_redirectsIncompleteAuthenticatedUserToProfileSetup() {
        val incompleteUser = UserProfile(
            userId = "new_user",
            name = "New User",
            email = "new@example.com",
            onboardingCompleted = false,
            profileCompleted = false,
            isProfileComplete = false
        )
        val postOnboardingRoutes = listOf(
            SparkRoutes.HOME,
            SparkRoutes.DISCOVER,
            SparkRoutes.CONNECTIONS,
            SparkRoutes.MESSAGES,
            SparkRoutes.PROFILE,
            SparkRoutes.CREATE_POST,
            SparkRoutes.NOTIFICATIONS,
            SparkRoutes.EDIT_PROFILE,
            SparkRoutes.SETTINGS
        )

        postOnboardingRoutes.forEach { route ->
            assertEquals(
                SparkRoutes.PROFILE_SETUP,
                SparkRouteGuard.resolveGuardedRoute(
                    requestedRoute = route,
                    isAuthenticated = true,
                    isAuthCheckCompleted = true,
                    currentProfile = incompleteUser
                )
            )
        }
    }

    @Test
    fun completedAndLegacyUsers_routeToHomeAndAllowSocialRoutes() {
        val completedUser = UserProfile(
            userId = "completed_uid",
            name = "Priya",
            city = "Bengaluru",
            country = "India",
            bio = "Design & coffee enthusiast",
            interests = listOf("Art & Design", "Coffee"),
            onboardingCompleted = true,
            profileCompleted = true,
            isProfileComplete = true
        )
        assertTrue(completedUser.isFullyCompleted)
        assertEquals(SparkRoutes.HOME, SparkRouteGuard.resolvePostAuthRoute(completedUser))
        assertEquals(
            SparkRoutes.DISCOVER,
            SparkRouteGuard.resolveGuardedRoute(
                requestedRoute = SparkRoutes.DISCOVER,
                isAuthenticated = true,
                isAuthCheckCompleted = true,
                currentProfile = completedUser
            )
        )
    }
}
