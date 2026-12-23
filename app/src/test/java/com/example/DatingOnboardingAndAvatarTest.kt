package com.example

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.example.data.model.OnboardingStep
import com.example.data.model.UserProfile
import com.example.data.model.resolveAvatarPlaceholder
import com.example.ui.components.DiscoverUserCard
import com.example.ui.screens.DiscoverScreen
import com.example.ui.screens.ProfileScreen
import com.example.ui.screens.ProfileSetupScreen
import com.example.ui.theme.SparkMeetTheme
import com.example.ui.viewmodel.SocialHubViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class DatingOnboardingAndAvatarTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun resumeFromGenderStep_completesSteps3Through9AndFinishesWithGoldenAvatar() {
        val savedSteps = mutableListOf<Int>()
        var completedUserName = ""
        var completedGender = ""
        var completedPref = ""
        var completedCity = ""
        var completedCountry = ""
        var completedInterests = emptyList<String>()
        var completedBio = ""

        val resumedUser = UserProfile(
            userId = "resume_uid",
            name = "Meera Joshi",
            username = "meeraj",
            birthDate = "1998-06-20",
            hasExplicitIncompleteOnboarding = true,
            onboardingStep = 2
        )

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                ProfileSetupScreen(
                    currentUser = resumedUser,
                    isSaving = false,
                    onSaveStepProgress = { step, _, _, _, _, _, _, _, _, _, _, _, onResult ->
                        savedSteps.add(step)
                        onResult(true)
                    },
                    onCompleteProfile = { name, _, city, country, bio, interests, _, _, _, gender, _, interestedIn, _ ->
                        completedUserName = name
                        completedCity = city
                        completedCountry = country
                        completedBio = bio
                        completedInterests = interests
                        completedGender = gender
                        completedPref = interestedIn
                    },
                    onShowMessage = {}
                )
            }
        }

        // Step 3: Gender
        composeTestRule.onNodeWithTag("setup_step_indicator").assertTextContains("Step 3 of 9")
        composeTestRule.onNodeWithTag("setup_gender_option_Female").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("setup_next_button").performClick()

        // Step 4: Dating Preference
        composeTestRule.onNodeWithTag("setup_step_indicator").assertTextContains("Step 4 of 9")
        composeTestRule.onNodeWithTag("setup_pref_option_Men").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("setup_next_button").performClick()

        // Step 5: Location (Manual entry, no auto permission request; rationale dialog opens only on tap)
        composeTestRule.onNodeWithTag("setup_step_indicator").assertTextContains("Step 5 of 9")
        composeTestRule.onNodeWithTag("setup_use_location_button").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("location_rationale_cancel_button").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("setup_city_input").performTextReplacement("Pune")
        composeTestRule.onNodeWithTag("setup_country_input").performTextReplacement("India")
        composeTestRule.onNodeWithTag("setup_next_button").performClick()

        // Step 6: Interests (>= 3 required)
        composeTestRule.onNodeWithTag("setup_step_indicator").assertTextContains("Step 6 of 9")
        composeTestRule.onNodeWithTag("setup_next_button").assertDoesNotExist()
        composeTestRule.onNodeWithText("Coffee").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Music").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("setup_next_button").assertDoesNotExist()
        composeTestRule.onNodeWithText("Travel").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("setup_next_button").assertIsDisplayed().performClick()

        // Step 7: Bio (Skip option works)
        composeTestRule.onNodeWithTag("setup_step_indicator").assertTextContains("Step 7 of 9")
        composeTestRule.onNodeWithTag("setup_skip_button").assertIsDisplayed().performClick()

        // Step 8: Photo / Golden Avatar (Take Photo asks rationale first; Continue without personal photo uses Female Golden Avatar)
        composeTestRule.onNodeWithTag("setup_step_indicator").assertTextContains("Step 8 of 9")
        composeTestRule.onNodeWithTag("setup_avatar_status_label", useUnmergedTree = true)
            .assertTextContains("Female Golden Avatar Active")
        composeTestRule.onNodeWithTag("setup_next_button").assertIsDisplayed().performClick()

        // Step 9: Preview & Finish
        composeTestRule.onNodeWithTag("setup_step_indicator").assertTextContains("Step 9 of 9")
        composeTestRule.onNodeWithTag("setup_preview_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("setup_complete_button").performClick()

        assertEquals(listOf(3, 4, 5, 6, 7, 8), savedSteps)
        assertEquals("Meera Joshi", completedUserName)
        assertEquals("Female", completedGender)
        assertEquals("Men", completedPref)
        assertEquals("Pune", completedCity)
        assertEquals("India", completedCountry)
        assertEquals("", completedBio)
        assertEquals(setOf("Coffee", "Music", "Travel"), completedInterests.toSet())
    }

    @Test
    fun goldenAvatars_resolveCorrectDrawablesAcrossGendersAndScreens() {
        assertEquals(R.drawable.ic_avatar_male, resolveAvatarPlaceholder("Male"))
        assertEquals(R.drawable.ic_avatar_female, resolveAvatarPlaceholder("Female"))
        assertEquals(R.drawable.ic_avatar_neutral, resolveAvatarPlaceholder("Other"))
        assertEquals(R.drawable.ic_avatar_neutral, resolveAvatarPlaceholder("Prefer not to say"))
        assertEquals(R.drawable.ic_avatar_neutral, resolveAvatarPlaceholder(""))

        val maleNoPhoto = UserProfile(
            userId = "m1",
            name = "Rohan Verma",
            gender = "Male",
            birthDate = "1996-05-15",
            city = "Mumbai",
            country = "India",
            interests = listOf("Music", "Coffee", "Tech"),
            photoUrl = ""
        )

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                ProfileScreen(
                    currentUser = maleNoPhoto,
                    friendsCount = 4,
                    onEditProfile = {},
                    onOpenSettings = {}
                )
            }
        }
        composeTestRule.onNodeWithContentDescription("Rohan Verma").assertIsDisplayed()
    }

    @Test
    fun discoverScreen_displaysActivePreferenceAndFilteredGoldenAvatarCards() {
        val viewer = UserProfile(
            userId = "viewer_1",
            name = "Aarav",
            gender = "Male",
            interestedIn = "Women",
            onboardingCompleted = true
        )
        val pool = listOf(
            UserProfile(userId = "w1", name = "Ananya", gender = "Female", birthDate = "1998-03-10", city = "Pune"),
            UserProfile(userId = "m1", name = "Vikram", gender = "Male", birthDate = "1995-07-02", city = "Delhi"),
            UserProfile(userId = "o1", name = "Sam", gender = "Other", birthDate = "1997-01-19", city = "Bengaluru")
        )
        val filtered = SocialHubViewModel.filterDiscoverProfiles(
            users = pool,
            blockedIds = emptySet(),
            searchQuery = "",
            selectedInterest = null,
            viewerPreference = viewer.interestedIn
        )
        assertEquals(listOf("w1"), filtered.map { it.userId })

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                DiscoverScreen(
                    currentUser = viewer,
                    users = filtered,
                    searchQuery = "",
                    selectedInterest = null,
                    spotlightUntilMs = 0L,
                    isConnectedWith = { false },
                    hasSentRequestTo = { false },
                    incomingRequestFrom = { null },
                    onSearchChange = {},
                    onSelectInterest = {},
                    onOpenUserDetail = {},
                    onSendFriendRequest = {},
                    onCancelRequest = {},
                    onAcceptRequest = {},
                    onOpenChat = {},
                    onSpotlightUnlocked = {},
                    onShowMessage = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("discover_preference_subtitle")
            .assertTextContains("Showing: Women", substring = true)
        composeTestRule.onNodeWithTag("discover_user_w1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("discover_user_m1").assertDoesNotExist()
        assertTrue(OnboardingStep.entries.size == 9)
    }
}
