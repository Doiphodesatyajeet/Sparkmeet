package com.example

import com.example.data.model.OnboardingStep
import com.example.data.model.UserProfile
import com.example.data.model.calculateAgeFromBirthDate
import com.example.data.model.determineInitialOnboardingStep
import com.example.data.model.evaluateSocialOnboardingCompletion
import com.example.data.model.isAtLeast18YearsOld
import com.example.data.model.matchesDatingPreference
import com.example.ui.navigation.SparkRouteGuard
import com.example.ui.navigation.SparkRoutes
import com.example.ui.viewmodel.SocialHubViewModel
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
            SparkRoutes.DISCOVER,
            SparkRoutes.CONNECTIONS,
            SparkRoutes.MESSAGES,
            SparkRoutes.PROFILE,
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
            SparkRoutes.DISCOVER,
            SparkRoutes.CONNECTIONS,
            SparkRoutes.MESSAGES,
            SparkRoutes.PROFILE,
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
    fun completedAndLegacyUsers_routeToDiscoverAndAllowSocialRoutes() {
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
        assertEquals(SparkRoutes.DISCOVER, SparkRouteGuard.resolvePostAuthRoute(completedUser))
        assertEquals(4, SparkRoutes.bottomTabRoutes.size)
        assertTrue(SparkRoutes.DISCOVER in SparkRoutes.bottomTabRoutes)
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

    @Test
    fun incompleteUserResumesAtFirstMissingStep_withoutErasingSavedProgress() {
        val freshGoogleUser = UserProfile(userId = "u1", name = "Aarav", hasExplicitIncompleteOnboarding = true, onboardingStep = 0)
        assertEquals(OnboardingStep.NAME, determineInitialOnboardingStep(freshGoogleUser))

        val step1Done = freshGoogleUser.copy(name = "Aarav", onboardingStep = 1)
        assertEquals(OnboardingStep.BIRTH_DATE, determineInitialOnboardingStep(step1Done))

        val underAgeUser = step1Done.copy(birthDate = "2012-01-01", onboardingStep = 2)
        assertEquals(OnboardingStep.BIRTH_DATE, determineInitialOnboardingStep(underAgeUser))

        val adultStep2Done = step1Done.copy(birthDate = "1998-05-10", onboardingStep = 2)
        assertEquals(OnboardingStep.GENDER, determineInitialOnboardingStep(adultStep2Done))

        val step3Done = adultStep2Done.copy(gender = "Male", onboardingStep = 3)
        assertEquals(OnboardingStep.DATING_PREFERENCE, determineInitialOnboardingStep(step3Done))

        val step4Done = step3Done.copy(interestedIn = "Women", onboardingStep = 4)
        assertEquals(OnboardingStep.LOCATION, determineInitialOnboardingStep(step4Done))

        val step5Done = step4Done.copy(city = "Pune", country = "India", onboardingStep = 5)
        assertEquals(OnboardingStep.INTERESTS, determineInitialOnboardingStep(step5Done))

        val tooFewInterests = step5Done.copy(interests = listOf("Music", "Coffee"), onboardingStep = 6)
        assertEquals(OnboardingStep.INTERESTS, determineInitialOnboardingStep(tooFewInterests))

        val step6Done = step5Done.copy(interests = listOf("Music", "Coffee", "Travel"), onboardingStep = 6)
        assertEquals(OnboardingStep.BIO, determineInitialOnboardingStep(step6Done))

        val step7Skipped = step6Done.copy(onboardingStep = 7)
        assertEquals(OnboardingStep.PHOTO, determineInitialOnboardingStep(step7Skipped))

        val step8Done = step7Skipped.copy(onboardingStep = 8)
        assertEquals(OnboardingStep.PREVIEW, determineInitialOnboardingStep(step8Done))
    }

    @Test
    fun dateOfBirthValidation_enforces18PlusThreshold() {
        val referenceMs = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(2026, java.util.Calendar.DECEMBER, 18, 12, 0, 0)
        }.timeInMillis

        assertEquals(17, calculateAgeFromBirthDate("2009-01-10", referenceMs))
        assertFalse(isAtLeast18YearsOld("2009-01-10", referenceMs))

        assertEquals(18, calculateAgeFromBirthDate("2008-12-18", referenceMs))
        assertTrue(isAtLeast18YearsOld("2008-12-18", referenceMs))

        assertFalse(isAtLeast18YearsOld("2008-12-19", referenceMs))
        assertFalse(isAtLeast18YearsOld("2001-02-30", referenceMs))
    }

    @Test
    fun discoverFilter_respectsMenWomenAndEveryonePreferences() {
        val maleUser = UserProfile(userId = "m1", name = "Kabir", gender = "Male")
        val femaleUser = UserProfile(userId = "f1", name = "Ananya", gender = "Female")
        val otherUser = UserProfile(userId = "o1", name = "Alex", gender = "Other")
        val allUsers = listOf(maleUser, femaleUser, otherUser)

        assertTrue(matchesDatingPreference("Men", "Male"))
        assertFalse(matchesDatingPreference("Men", "Female"))
        assertTrue(matchesDatingPreference("Women", "Female"))
        assertFalse(matchesDatingPreference("Women", "Male"))
        assertTrue(matchesDatingPreference("Everyone", "Other"))

        val menOnly = SocialHubViewModel.filterDiscoverProfiles(allUsers, emptySet(), "", null, "Men")
        assertEquals(listOf("m1"), menOnly.map { it.userId })

        val womenOnly = SocialHubViewModel.filterDiscoverProfiles(allUsers, emptySet(), "", null, "Women")
        assertEquals(listOf("f1"), womenOnly.map { it.userId })

        val everyone = SocialHubViewModel.filterDiscoverProfiles(allUsers, emptySet(), "", null, "Everyone")
        assertEquals(listOf("m1", "f1", "o1"), everyone.map { it.userId })
    }
}
