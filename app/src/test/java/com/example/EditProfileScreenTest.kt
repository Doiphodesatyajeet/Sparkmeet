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
        val birthDate: String
    )

    private val existingUser = UserProfile(
        userId = "user_matang_1",
        name = "Satyajeet Doiphode",
        username = "satya",
        city = "Pune",
        country = "India",
        bio = "Building meaningful community connections.",
        occupation = "Software Engineer",
        education = "Pune University",
        gender = "Male",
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
    fun editProfile_displaysMatangIdentityLabelAllFieldsAndLegacyValues_withoutCollegeSchoolField() {
        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = false) {
                EditProfileScreen(
                    currentUser = existingUser,
                    isSaving = false,
                    onBack = {},
                    onSave = { _, _, _, _, _, _, _, _, _, _, _ -> },
                    onShowMessage = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("edit_profile_app_brand", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains("Matang Connect")

        composeTestRule.onNodeWithTag("edit_profile_community_label", useUnmergedTree = true)
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Matang Samaj Community").assertIsDisplayed()

        // Existing saved profile fields (including legacy occupation/education, DOB, gender) remain populated
        composeTestRule.onNodeWithTag("edit_profile_name_input").assertTextContains("Satyajeet Doiphode")
        composeTestRule.onNodeWithTag("edit_profile_username_input").assertTextContains("satya")
        composeTestRule.onNodeWithTag("edit_profile_dob_input").assertTextContains("1996-08-15")
        composeTestRule.onNodeWithTag("edit_profile_gender_input").assertTextContains("Male")
        composeTestRule.onNodeWithTag("edit_profile_city_input").assertTextContains("Pune")
        composeTestRule.onNodeWithTag("edit_profile_country_input").assertTextContains("India")
        composeTestRule.onNodeWithTag("edit_profile_bio_input").assertTextContains("Building meaningful community connections.")
        composeTestRule.onNodeWithTag("edit_profile_occupation_input").assertTextContains("Software Engineer")
        composeTestRule.onNodeWithTag("edit_profile_education_input").assertTextContains("Pune University")

        // College / School field was removed
        composeTestRule.onNodeWithText("College / School").assertDoesNotExist()
        composeTestRule.onNodeWithText("College / School Name").assertDoesNotExist()

        // All existing interests + Education, Social Work, Culture + legacy saved interests are present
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
    fun editProfile_requiresOnlyNameAndUsername_andSavesDropdownSelectionsAndOptionalFields() {
        val savedCalls = mutableListOf<SavedProfileCall>()
        val messages = mutableListOf<String>()

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                EditProfileScreen(
                    currentUser = existingUser,
                    isSaving = false,
                    onBack = {},
                    onSave = { name, username, city, country, bio, interests, occ, edu, photoUri, gender, birthDate ->
                        savedCalls.add(
                            SavedProfileCall(name, username, city, country, bio, interests, occ, edu, photoUri, gender, birthDate)
                        )
                    },
                    onShowMessage = { messages.add(it) }
                )
            }
        }

        // Verify validation if name is invalid
        composeTestRule.onNodeWithTag("edit_profile_name_input").performScrollTo().performTextReplacement("A")
        composeTestRule.onNodeWithTag("save_profile_changes_button").performScrollTo().performClick()
        assertEquals(listOf("Please enter your name."), messages)
        assertTrue(savedCalls.isEmpty())

        // Verify validation if username is cleared
        composeTestRule.onNodeWithTag("edit_profile_name_input").performScrollTo().performTextReplacement("Satyajeet D")
        composeTestRule.onNodeWithTag("edit_profile_username_input").performScrollTo().performTextReplacement("")
        composeTestRule.onNodeWithTag("save_profile_changes_button").performScrollTo().performClick()
        assertEquals(listOf("Please enter your name.", "Please choose a username."), messages)
        assertTrue(savedCalls.isEmpty())

        // Update required fields and clear optional City
        composeTestRule.onNodeWithTag("edit_profile_username_input").performScrollTo().performTextReplacement("Satyajeet_99!")
        composeTestRule.onNodeWithTag("edit_profile_city_input").performScrollTo().performTextReplacement("")
        composeTestRule.onNodeWithTag("edit_profile_country_input").performScrollTo().performTextReplacement("India")
        composeTestRule.onNodeWithTag("edit_profile_bio_input").performScrollTo().performTextReplacement("Passionate about community upliftment and education.")

        // Select Gender from dropdown
        composeTestRule.onNodeWithTag("edit_profile_gender_input").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Prefer not to say").performClick()

        // Select Profession / Occupation from dropdown
        composeTestRule.onNodeWithTag("edit_profile_occupation_input").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Engineer").performClick()

        // Select Education from dropdown
        composeTestRule.onNodeWithTag("edit_profile_education_input").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Postgraduate").performClick()

        // Toggle interests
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
        assertEquals("1996-08-15", saved.birthDate)
        assertNull(saved.photoUri)
        assertTrue(saved.interests.containsAll(listOf("Photography", "LegacyCustom", "Education", "Social Work", "Culture")))
        assertFalse(saved.interests.contains("Music"))
    }

    @Test
    fun profileSetup_allowsCompletingOnboardingWithOnlyFullNameAndUsername() {
        val savedCalls = mutableListOf<SavedProfileCall>()
        val messages = mutableListOf<String>()
        val blankNewUser = UserProfile(userId = "new_matang_user")

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = false) {
                ProfileSetupScreen(
                    currentUser = blankNewUser,
                    isSaving = false,
                    onSaveProfile = { name, username, city, country, bio, interests, occ, edu, photoUri, gender, birthDate ->
                        savedCalls.add(
                            SavedProfileCall(name, username, city, country, bio, interests, occ, edu, photoUri, gender, birthDate)
                        )
                    },
                    onShowMessage = { messages.add(it) }
                )
            }
        }

        // College / School field must not exist
        composeTestRule.onNodeWithText("College / School").assertDoesNotExist()
        composeTestRule.onNodeWithText("College / School Name").assertDoesNotExist()

        // Blank name rejected
        composeTestRule.onNodeWithTag("setup_complete_button").performScrollTo().performClick()
        assertEquals(listOf("Please enter your name."), messages)
        assertTrue(savedCalls.isEmpty())

        // Name filled but username blank rejected
        composeTestRule.onNodeWithTag("setup_name_input").performScrollTo().performTextReplacement("Aarav Kamble")
        composeTestRule.onNodeWithTag("setup_complete_button").performScrollTo().performClick()
        assertEquals(listOf("Please enter your name.", "Please choose a username."), messages)
        assertTrue(savedCalls.isEmpty())

        // With ONLY Full Name and Username filled (all optional fields empty), onboarding completes
        composeTestRule.onNodeWithTag("setup_username_input").performScrollTo().performTextReplacement("aarav.kamble")
        composeTestRule.onNodeWithTag("setup_complete_button").performScrollTo().performClick()

        assertEquals(1, savedCalls.size)
        val saved = savedCalls.single()
        assertEquals("Aarav Kamble", saved.name)
        assertEquals("aarav.kamble", saved.username)
        assertEquals("", saved.city)
        assertEquals("", saved.country)
        assertEquals("", saved.bio)
        assertEquals("", saved.occupation)
        assertEquals("", saved.education)
        assertEquals("", saved.gender)
        assertEquals("", saved.birthDate)
        assertTrue(saved.interests.isEmpty())
        assertNull(saved.photoUri)
    }

    @Test
    fun profileSetup_supportsOptionalProfessionEducationAndGenderDropdowns() {
        val savedCalls = mutableListOf<SavedProfileCall>()
        val blankNewUser = UserProfile(userId = "new_matang_user_2")

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = false) {
                ProfileSetupScreen(
                    currentUser = blankNewUser,
                    isSaving = false,
                    onSaveProfile = { name, username, city, country, bio, interests, occ, edu, photoUri, gender, birthDate ->
                        savedCalls.add(
                            SavedProfileCall(name, username, city, country, bio, interests, occ, edu, photoUri, gender, birthDate)
                        )
                    },
                    onShowMessage = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("setup_name_input").performScrollTo().performTextReplacement("Sneha Jadhav")
        composeTestRule.onNodeWithTag("setup_username_input").performScrollTo().performTextReplacement("sneha_j")

        composeTestRule.onNodeWithTag("setup_gender_input").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Female").performClick()

        composeTestRule.onNodeWithTag("setup_occupation_input").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Government Employee").performClick()

        composeTestRule.onNodeWithTag("setup_education_input").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Diploma").performClick()

        composeTestRule.onNodeWithTag("setup_complete_button").performScrollTo().performClick()

        assertEquals(1, savedCalls.size)
        val saved = savedCalls.single()
        assertEquals("Sneha Jadhav", saved.name)
        assertEquals("sneha_j", saved.username)
        assertEquals("Female", saved.gender)
        assertEquals("Government Employee", saved.occupation)
        assertEquals("Diploma", saved.education)
    }
}
