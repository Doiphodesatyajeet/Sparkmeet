package com.example

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.example.config.DevNoticeUiState
import com.example.data.model.UserProfile
import com.example.ui.screens.DiscoverScreen
import com.example.ui.theme.SparkMeetTheme
import com.example.ui.viewmodel.SocialHubViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class DiscoverSearchHeaderTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun discoverHeader_placesSearchIconBesideNotificationBell_andHidesSearchBarByDefault() {
        val viewer = UserProfile(
            userId = "me",
            name = "Aarav",
            interestedIn = "Everyone",
            onboardingCompleted = true
        )
        val users = listOf(
            UserProfile(userId = "u1", name = "Ananya", gender = "Female", city = "Pune"),
            UserProfile(userId = "u2", name = "Rohan", gender = "Male", city = "Mumbai")
        )

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                DiscoverScreen(
                    currentUser = viewer,
                    users = users,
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
                    onShowMessage = {},
                    unreadNotificationsCount = 2,
                    devNoticeState = DevNoticeUiState(
                        isEnabled = true,
                        isDismissed = false,
                        title = "We're Making SparkMeet Better!",
                        message = "Notice body"
                    ),
                    onOpenNotifications = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Discover").assertIsDisplayed()
        composeTestRule.onNodeWithTag("discover_search_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("home_notifications_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("dev_notice_banner").assertIsDisplayed()
        composeTestRule.onNodeWithTag("discover_search_input").assertDoesNotExist()

        val searchBounds = composeTestRule.onNodeWithTag("discover_search_button").getUnclippedBoundsInRoot()
        val bellBounds = composeTestRule.onNodeWithTag("home_notifications_button").getUnclippedBoundsInRoot()
        assertTrue(searchBounds.right.value <= bellBounds.left.value + 0.5f)
        val searchCenterY = (searchBounds.top.value + searchBounds.bottom.value) / 2f
        val bellCenterY = (bellBounds.top.value + bellBounds.bottom.value) / 2f
        assertTrue(abs(searchCenterY - bellCenterY) < 2f)
    }

    @Test
    fun discoverSearchIcon_opensExistingSearchAndFiltersProfilesLive() {
        val viewer = UserProfile(
            userId = "me",
            name = "Aarav",
            interestedIn = "Everyone",
            onboardingCompleted = true
        )
        val pool = listOf(
            UserProfile(userId = "u1", name = "Ananya", gender = "Female", city = "Pune"),
            UserProfile(userId = "u2", name = "Vikram", gender = "Male", city = "Delhi")
        )

        composeTestRule.setContent {
            var query by remember { mutableStateOf("") }
            val filtered = remember(query) {
                SocialHubViewModel.filterDiscoverProfiles(
                    users = pool,
                    blockedIds = emptySet(),
                    searchQuery = query,
                    selectedInterest = null,
                    viewerPreference = viewer.interestedIn
                )
            }
            SparkMeetTheme(darkTheme = true) {
                DiscoverScreen(
                    currentUser = viewer,
                    users = filtered,
                    searchQuery = query,
                    selectedInterest = null,
                    spotlightUntilMs = 0L,
                    isConnectedWith = { false },
                    hasSentRequestTo = { false },
                    incomingRequestFrom = { null },
                    onSearchChange = { query = it },
                    onSelectInterest = {},
                    onOpenUserDetail = {},
                    onSendFriendRequest = {},
                    onCancelRequest = {},
                    onAcceptRequest = {},
                    onOpenChat = {},
                    onSpotlightUnlocked = {},
                    onShowMessage = {},
                    onOpenNotifications = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("discover_user_u1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("discover_user_u2").assertDoesNotExist()
        composeTestRule.onNodeWithTag("discover_next_preview_u2").assertExists()

        // Tap Search icon to open existing search bar
        composeTestRule.onNodeWithTag("discover_search_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("discover_search_input").assertIsDisplayed()

        // Type query and confirm existing SocialHubViewModel filter works
        composeTestRule.onNodeWithTag("discover_search_input").performTextInput("Delhi")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("discover_user_u2").assertIsDisplayed()
        composeTestRule.onNodeWithTag("discover_user_u1").assertDoesNotExist()

        // Tap header close/search button to collapse and reset query
        composeTestRule.onNodeWithTag("discover_search_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("discover_search_input").assertDoesNotExist()
        composeTestRule.onNodeWithTag("discover_user_u1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("discover_user_u2").assertDoesNotExist()
        assertEquals(2, pool.size)
    }
}
