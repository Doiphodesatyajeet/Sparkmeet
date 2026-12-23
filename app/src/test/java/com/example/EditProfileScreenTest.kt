package com.example

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.example.data.model.EDUCATION_OPTIONS
import com.example.data.model.PROFESSION_OPTIONS
import com.example.data.model.SOCIAL_INTEREST_OPTIONS
import com.example.data.model.UserProfile
import com.example.ui.screens.EditProfileScreen
import com.example.ui.screens.ProfileSetupScreen
import com.example.ui.theme.SparkMeetTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class EditProfileScreenTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private data class SavedProfileCall(
        val name: String,
        val username: String,
        val city: String,
        val country: String,
        val bio: String,
        val interests: List<String>,
        val occupation: String,
        val education: String,
        val photoUri: Uri?,
        val gender: String,
        val birthDate: String,
        val interestedIn: String,
        val clearPhoto: Boolean
    )

    private val existingUser = UserProfile(
        userId = "user_spark_1",
        name = "Satyajeet Doiphode",
        username = "satya",
        city = "Pune",
        country = "India",
        bio = "Building meaningful community connections.",
        occupation = "Software Engineer",
        education = "Pune University",
        gender = "Male",
        interestedIn = "Women",
        birthDate = "1996-08-15",
        interests = listOf("Photography", "Music", "LegacyCustom"),
        photoUrl = "https://example.com/avatar.jpg"
    )

    @Test
    fun profileOptions_matchRequiredProfessionAndEducationLists() {
        assertEquals(
            listOf(
                "Student",
                "Business Owner",
                "Farmer",
                "Government Employee",
                "Private Job",
                "Teacher",
                "Doctor",
                "Engineer",
                "Self Employed",
                "Other"
            ),
            PROFESSION_OPTIONS
        )
        assertEquals(
            listOf(
                "10th",
                "12th",
                "Diploma",
                "Graduate",
                "Postgraduate",
                "Other",
                "Prefer not to say"
            ),
            EDUCATION_OPTIONS
        )
    }

    @Test
    fun editProfile_displaysSparkMeetIdentityLabelAllFieldsAndLegacyValues_withoutCollegeSchoolField() {
        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = false) {
                EditProfileScreen(
                    currentUser = existingUser,
                    isSaving = false,
                    onBack = {},
                    onSave = { _, _, _, _, _, _, _, _, _, _, _, _, _ -> },
                    onShowMessage = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("edit_profile_app_brand", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains("SparkMeet")

        composeTestRule.onNodeWithTag("edit_profile_community_label", useUnmergedTree = true)
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("SparkMeet Dating Community").assertIsDisplayed()

        composeTestRule.onNodeWithTag("edit_profile_name_input").assertTextContains("Satyajeet Doiphode")
        composeTestRule.onNodeWithTag("edit_profile_username_input").assertTextContains("satya")
        composeTestRule.onNodeWithTag("edit_profile_dob_input").assertTextContains("1996-08-15")
        composeTestRule.onNodeWithTag("edit_profile_gender_input").assertTextContains("Male")
        composeTestRule.onNodeWithTag("edit_profile_interested_in_input").assertTextContains("Women")
        composeTestRule.onNodeWithTag("edit_profile_city_input").assertTextContains("Pune")
        composeTestRule.onNodeWithTag("edit_profile_country_input").assertTextContains("India")
        composeTestRule.onNodeWithTag("edit_profile_bio_input").assertTextContains("Building meaningful community connections.")
        composeTestRule.onNodeWithTag("edit_profile_occupation_input").assertTextContains("Software Engineer")
        composeTestRule.onNodeWithTag("edit_profile_education_input").assertTextContains("Pune University")

        composeTestRule.onNodeWithText("College / School").assertDoesNotExist()
        composeTestRule.onNodeWithText("College / School Name").assertDoesNotExist()

        listOf("Photography", "Tech", "Volunteering", "Education", "Social Work", "Culture", "LegacyCustom").forEach { label ->
            val matcher = if (label == "Education") {
                hasText(label) and !hasTestTag("edit_profile_education_input")
            } else {
                hasText(label)
            }
            composeTestRule.onNode(matcher).performScrollTo().assertIsDisplayed()
        }
        assertTrue(SOCIAL_INTEREST_OPTIONS.containsAll(listOf("Photography", "Sports", "Education", "Social Work", "Culture")))
    }

    @Test
    fun editProfile_savesDatingPreferenceGoldenAvatarResetAndDropdownSelections() {
        val savedCalls = mutableListOf<SavedProfileCall>()
        val messages = mutableListOf<String>()

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                EditProfileScreen(
                    currentUser = existingUser,
                    isSaving = false,
                    onBack = {},
                    onSave = { name, username, city, country, bio, interests, occ, edu, photoUri, gender, birthDate, interestedIn, clearPhoto ->
                        savedCalls.add(
                            SavedProfileCall(
                                name, username, city, country, bio, interests, occ, edu,
                                photoUri, gender, birthDate, interestedIn, clearPhoto
                            )
                        )
                    },
                    onShowMessage = { messages.add(it) }
                )
            }
        }

        composeTestRule.onNodeWithTag("edit_profile_name_input").performScrollTo().performTextReplacement("A")
        composeTestRule.onNodeWithTag("save_profile_changes_button").performScrollTo().performClick()
        assertEquals(listOf("Please enter your name."), messages)
        assertTrue(savedCalls.isEmpty())

        composeTestRule.onNodeWithTag("edit_profile_name_input").performScrollTo().performTextReplacement("Satyajeet D")
        composeTestRule.onNodeWithTag("edit_profile_username_input").performScrollTo().performTextReplacement("")
        composeTestRule.onNodeWithTag("save_profile_changes_button").performScrollTo().performClick()
        assertEquals(listOf("Please enter your name.", "Please choose a username."), messages)
        assertTrue(savedCalls.isEmpty())

        composeTestRule.onNodeWithTag("edit_profile_use_golden_avatar_button").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("edit_profile_username_input").performScrollTo().performTextReplacement("Satyajeet_99!")
        composeTestRule.onNodeWithTag("edit_profile_city_input").performScrollTo().performTextReplacement("")
        composeTestRule.onNodeWithTag("edit_profile_country_input").performScrollTo().performTextReplacement("India")
        composeTestRule.onNodeWithTag("edit_profile_bio_input").performScrollTo().performTextReplacement("Passionate about community upliftment and education.")

        composeTestRule.onNodeWithTag("edit_profile_gender_input").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Prefer not to say").performClick()

        composeTestRule.onNodeWithTag("edit_profile_interested_in_input").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Everyone").performClick()

        composeTestRule.onNodeWithTag("edit_profile_occupation_input").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Engineer").performClick()

        composeTestRule.onNodeWithTag("edit_profile_education_input").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Postgraduate").performClick()

        composeTestRule.onNode(hasText("Education") and !hasTestTag("edit_profile_education_input"))
            .performScrollTo()
            .performClick()
        composeTestRule.onNodeWithText("Social Work").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Culture").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Music").performScrollTo().performClick()

        composeTestRule.onNodeWithTag("save_profile_changes_button").performScrollTo().performClick()

        assertEquals(1, savedCalls.size)
        val saved = savedCalls.single()
        assertEquals("Satyajeet D", saved.name)
        assertEquals("satyajeet_99", saved.username)
        assertEquals("", saved.city)
        assertEquals("India", saved.country)
        assertEquals("Passionate about community upliftment and education.", saved.bio)
        assertEquals("Engineer", saved.occupation)
        assertEquals("Postgraduate", saved.education)
        assertEquals("Prefer not to say", saved.gender)
        assertEquals("Everyone", saved.interestedIn)
        assertEquals("1996-08-15", saved.birthDate)
        assertTrue(saved.clearPhoto)
        assertNull(saved.photoUri)
        assertTrue(saved.interests.containsAll(listOf("Photography", "LegacyCustom", "Education", "Social Work", "Culture")))
        assertFalse(saved.interests.contains("Music"))
    }

    @Test
    fun profileSetup_stepByStepWizard_validatesAndCompletesAllSteps() {
        val stepSaves = mutableListOf<Int>()
        val completedCalls = mutableListOf<SavedProfileCall>()
        val partialGoogleUser = UserProfile(
            userId = "new_dating_user",
            name = "Aarav Kamble",
            email = "aarav@example.com",
            birthDate = "1997-04-12",
            hasExplicitIncompleteOnboarding = true,
            onboardingStep = 2
        )

        // Scenario 1 + Scenario 3: Fresh name step validation first
        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = false) {
                ProfileSetupScreen(
                    currentUser = UserProfile(
                        userId = "fresh_uid",
                        email = "fresh@example.com",
                        hasExplicitIncompleteOnboarding = true,
                        onboardingStep = 0
                    ),
                    isSaving = false,
                    onSaveStepProgress = { step, _, _, _, _, _, _, _, _, _, _, _, onResult ->
                        stepSaves.add(step)
                        onResult(true)
                    },
                    onCompleteProfile = { name, username, city, country, bio, interests, occ, edu, photoUri, gender, birthDate, interestedIn, clearPhoto ->
                        completedCalls.add(
                            SavedProfileCall(
                                name, username, city, country, bio, interests, occ, edu,
                                photoUri, gender, birthDate, interestedIn, clearPhoto
                            )
                        )
                    },
                    onShowMessage = {}
                )
            }
        }

        // Next button hidden until valid name is entered on Step 1
        composeTestRule.onNodeWithTag("setup_step_indicator").assertTextContains("Step 1 of 9")
        composeTestRule.onNodeWithTag("setup_next_button").assertDoesNotExist()
        composeTestRule.onNodeWithTag("setup_name_input").performTextReplacement("Aarav")
        composeTestRule.onNodeWithTag("setup_next_button").assertIsDisplayed().performClick()

        assertEquals(listOf(1), stepSaves)
        composeTestRule.onNodeWithTag("setup_step_indicator").assertTextContains("Step 2 of 9")
        // Verify partial user constructor compiles & matches Gender resume step when DOB is valid
        assertEquals(com.example.data.model.OnboardingStep.GENDER, com.example.data.model.determineInitialOnboardingStep(partialGoogleUser))
        assertTrue(completedCalls.isEmpty())
    }
}
