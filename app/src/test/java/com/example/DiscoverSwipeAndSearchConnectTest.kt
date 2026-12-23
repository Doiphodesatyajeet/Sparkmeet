package com.example

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import com.example.data.model.Connection
import com.example.data.model.FriendRequest
import com.example.data.model.UserProfile
import com.example.data.model.matchesExactUsernameOrUserId
import com.example.data.model.sanitizedForPublicSearch
import com.example.data.repository.FriendAccessBackend
import com.example.data.repository.FriendAccessCoordinator
import com.example.ui.screens.ConnectionsScreen
import com.example.ui.screens.DiscoverScreen
import com.example.ui.screens.UserProfileDetailScreen
import com.example.ui.theme.SparkMeetTheme
import com.example.ui.viewmodel.SocialHubViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class DiscoverSwipeAndSearchConnectTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private val viewer = UserProfile(
        userId = "me_uid",
        username = "aarav",
        name = "Aarav",
        gender = "Male",
        interestedIn = "Everyone",
        onboardingCompleted = true
    )

    private val candidate = UserProfile(
        userId = "u_ananya",
        username = "ananya.k",
        name = "Ananya Kapoor",
        gender = "Female",
        birthDate = "1998-04-12",
        email = "private_ananya@example.com",
        city = "Pune",
        country = "India",
        bio = "Coffee and photography",
        interests = listOf("Coffee", "Photography", "Travel")
    )

    @Test
    fun discoverCard_hasNoConnectButton_keepsPassLikeSuperLike_andTapOpensProfile() {
        var openedDetailId = ""
        var superLikeCount = 0
        var likeClicks = 0
        var passClicks = 0

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                DiscoverScreen(
                    currentUser = viewer,
                    users = listOf(candidate),
                    searchQuery = "",
                    selectedInterest = null,
                    spotlightUntilMs = 0L,
                    isConnectedWith = { false },
                    hasSentRequestTo = { false },
                    incomingRequestFrom = { null },
                    onSearchChange = {},
                    onSelectInterest = {},
                    onOpenUserDetail = { openedDetailId = it },
                    onSendFriendRequest = {},
                    onCancelRequest = {},
                    onAcceptRequest = {},
                    onOpenChat = {},
                    onSpotlightUnlocked = {},
                    onShowMessage = {},
                    onToggleProfileLike = { likeClicks++ },
                    onSwipeLike = { likeClicks++ },
                    onSuperLike = { superLikeCount++ },
                    onPassUser = { passClicks++ }
                )
            }
        }
        composeTestRule.waitForIdle()

        // Only Pass, Like, and Super Like appear on Discover card; no Connect button exists.
        composeTestRule.onNodeWithTag("discover_pass_u_ananya").assertIsDisplayed()
        composeTestRule.onNodeWithTag("discover_like_u_ananya").assertIsDisplayed()
        composeTestRule.onNodeWithTag("discover_super_like_u_ananya").assertIsDisplayed()
        composeTestRule.onNodeWithTag("search_connect_u_ananya").assertDoesNotExist()
        composeTestRule.onNodeWithTag("discover_primary_u_ananya").assertDoesNotExist()
        composeTestRule.onNodeWithText("Connect").assertDoesNotExist()

        // Super Like remains independent
        composeTestRule.onNodeWithTag("discover_super_like_u_ananya").performClick()
        assertEquals(1, superLikeCount)
        assertEquals(0, likeClicks)
        assertEquals(0, passClicks)

        // Tapping card still opens profile detail
        composeTestRule.onNodeWithTag("discover_user_u_ananya").performClick()
        assertEquals("u_ananya", openedDetailId)
    }

    @Test
    fun discoverCard_swipeLeftTriggersPassOnce_andPreventsDuplicateSubmissions() {
        val passedIds = mutableListOf<String>()
        var usersState by mutableStateOf(listOf(candidate))

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                DiscoverScreen(
                    currentUser = viewer,
                    users = usersState,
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
                    onToggleProfileLike = {},
                    onSuperLike = {},
                    onPassUser = { target ->
                        passedIds.add(target.userId)
                        usersState = usersState.filterNot { it.userId == target.userId }
                    }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("discover_user_u_ananya").performTouchInput {
            swipeLeft()
        }
        composeTestRule.waitForIdle()

        assertEquals(listOf("u_ananya"), passedIds)
        composeTestRule.onNodeWithTag("discover_user_u_ananya").assertDoesNotExist()
    }

    @Test
    fun discoverCard_swipeRightTriggersLikeOnce_andPreventsDuplicateLikeOrUnlike() {
        val likedIds = mutableStateOf(emptySet<String>())
        var likeSwipeSubmissions = 0

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                DiscoverScreen(
                    currentUser = viewer,
                    users = listOf(candidate),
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
                    likedUserIds = likedIds.value,
                    onToggleProfileLike = { target ->
                        likedIds.value = if (target.userId in likedIds.value) {
                            likedIds.value - target.userId
                        } else {
                            likedIds.value + target.userId
                        }
                    },
                    onSwipeLike = { target ->
                        if (target.userId !in likedIds.value) {
                            likeSwipeSubmissions++
                            likedIds.value = likedIds.value + target.userId
                        }
                    },
                    onSuperLike = {},
                    onPassUser = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("discover_user_u_ananya").performTouchInput {
            swipeRight()
        }
        composeTestRule.waitForIdle()

        assertEquals(1, likeSwipeSubmissions)
        assertTrue("u_ananya" in likedIds.value)

        // Second right swipe on already-liked card must NOT re-submit or unlike
        composeTestRule.onNodeWithTag("discover_user_u_ananya").performTouchInput {
            swipeRight()
        }
        composeTestRule.waitForIdle()

        assertEquals(1, likeSwipeSubmissions)
        assertTrue("u_ananya" in likedIds.value)
    }

    @Test
    fun exactUsernameAndUserIdSearch_returnsRealSanitizedUserOnly_withoutPrivateFields() {
        val remoteTarget = UserProfile(
            userId = "uid_special_99",
            username = "ananya.k",
            name = "Ananya Kapoor",
            gender = "Female",
            birthDate = "1998-04-12",
            email = "secret@example.com",
            city = "Pune",
            country = "India"
        )
        val bannedUser = UserProfile(
            userId = "uid_banned",
            username = "banned_handle",
            name = "Banned Member",
            isBanned = true
        )
        val selfUser = viewer.copy(email = "me_private@example.com")

        assertTrue(matchesExactUsernameOrUserId(remoteTarget, "@ananya.k"))
        assertTrue(matchesExactUsernameOrUserId(remoteTarget, "ANANYA.K"))
        assertTrue(matchesExactUsernameOrUserId(remoteTarget, "uid_special_99"))
        assertFalse(matchesExactUsernameOrUserId(remoteTarget, "@wrong_handle"))

        // Even if viewer preference is "Men", exact @username / userId lookup returns real user and strips private fields
        val byHandle = SocialHubViewModel.mergeSearchResults(
            cachedUsers = emptyList(),
            remoteExactMatches = listOf(remoteTarget, bannedUser, selfUser),
            currentUserId = viewer.userId,
            blockedIds = emptySet(),
            searchQuery = "@ananya.k",
            selectedInterest = null,
            viewerPreference = "Men"
        )
        assertEquals(listOf("uid_special_99"), byHandle.map { it.userId })
        assertEquals("", byHandle.first().email)
        assertEquals("", byHandle.first().birthDate)
        assertEquals("", byHandle.first().birthday)
        assertTrue((byHandle.first().effectiveAge ?: 0) >= 18)

        val byId = SocialHubViewModel.mergeSearchResults(
            cachedUsers = emptyList(),
            remoteExactMatches = listOf(remoteTarget),
            currentUserId = viewer.userId,
            blockedIds = emptySet(),
            searchQuery = "uid_special_99",
            selectedInterest = null,
            viewerPreference = "Men"
        )
        assertEquals(listOf("uid_special_99"), byId.map { it.userId })

        val blockedExcluded = SocialHubViewModel.mergeSearchResults(
            cachedUsers = listOf(remoteTarget),
            remoteExactMatches = listOf(remoteTarget),
            currentUserId = viewer.userId,
            blockedIds = setOf("uid_special_99"),
            searchQuery = "uid_special_99",
            selectedInterest = null,
            viewerPreference = "Everyone"
        )
        assertTrue(blockedExcluded.isEmpty())

        val sanitized = remoteTarget.sanitizedForPublicSearch()
        assertEquals("", sanitized.email)
        assertEquals("", sanitized.birthDate)
    }

    @Test
    fun searchResultCard_handlesConnectPendingCancelAcceptAndMessageTransitions() {
        var connected by mutableStateOf(false)
        var sent by mutableStateOf(false)
        var incoming by mutableStateOf<FriendRequest?>(null)
        val sentLog = mutableListOf<String>()
        val cancelledLog = mutableListOf<String>()
        val acceptedLog = mutableListOf<String>()
        var openedChatUid = ""

        val searchTarget = candidate.sanitizedForPublicSearch()

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                DiscoverScreen(
                    currentUser = viewer,
                    users = emptyList(),
                    searchQuery = "@ananya.k",
                    selectedInterest = null,
                    spotlightUntilMs = 0L,
                    isConnectedWith = { connected },
                    hasSentRequestTo = { sent },
                    incomingRequestFrom = { incoming },
                    onSearchChange = {},
                    onSelectInterest = {},
                    onOpenUserDetail = {},
                    onSendFriendRequest = { target ->
                        if (!sent && !connected && incoming == null) {
                            sentLog.add(target.userId)
                            sent = true
                        }
                    },
                    onCancelRequest = { reqId ->
                        cancelledLog.add(reqId)
                        sent = false
                    },
                    onAcceptRequest = { req ->
                        acceptedLog.add(req.requestId)
                        incoming = null
                        connected = true
                    },
                    onOpenChat = { uid -> openedChatUid = uid },
                    onSpotlightUnlocked = {},
                    onShowMessage = {},
                    searchResults = listOf(searchTarget)
                )
            }
        }
        composeTestRule.waitForIdle()

        // Search result card renders Connect button (Discover Pass/Like/Super Like dock is not shown)
        composeTestRule.onNodeWithTag("discover_user_u_ananya").assertIsDisplayed()
        composeTestRule.onNodeWithTag("search_connect_u_ananya").assertTextContains("Connect")
        composeTestRule.onNodeWithTag("discover_pass_u_ananya").assertDoesNotExist()

        // Tap Connect -> sends request and enters Requested (pending) state
        composeTestRule.onNodeWithTag("search_connect_u_ananya").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf("u_ananya"), sentLog)
        composeTestRule.onNodeWithTag("search_connect_u_ananya").assertTextContains("Requested")

        // Tap Requested -> cancels request and returns to Connect state
        composeTestRule.onNodeWithTag("search_connect_u_ananya").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf("me_uid_u_ananya"), cancelledLog)
        composeTestRule.onNodeWithTag("search_connect_u_ananya").assertTextContains("Connect")

        // Incoming request from target -> Accept -> becomes Connected -> Message opens chat
        incoming = FriendRequest(
            requestId = "u_ananya_me_uid",
            senderId = "u_ananya",
            senderName = "Ananya Kapoor",
            receiverId = "me_uid",
            status = FriendRequest.STATUS_PENDING
        )
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("search_connect_u_ananya").assertTextContains("Accept")
        composeTestRule.onNodeWithTag("search_connect_u_ananya").performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf("u_ananya_me_uid"), acceptedLog)
        assertTrue(connected)
        composeTestRule.onNodeWithTag("search_connect_u_ananya").assertTextContains("Message")

        composeTestRule.onNodeWithTag("search_connect_u_ananya").performClick()
        assertEquals("u_ananya", openedChatUid)
    }

    @Test
    fun connectionsScreen_receivesRequestAndAllowsAcceptOrDecline() {
        val incoming = FriendRequest(
            requestId = "aarav_ananya",
            senderId = "aarav_uid",
            senderName = "Aarav",
            senderCity = "Mumbai, India",
            receiverId = "u_ananya",
            status = FriendRequest.STATUS_PENDING
        )
        var acceptedId = ""
        var declinedId = ""

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                ConnectionsScreen(
                    isPremium = false,
                    incomingRequests = listOf(incoming),
                    sentRequests = emptyList(),
                    friends = emptyList(),
                    onAcceptRequest = { acceptedId = it.requestId },
                    onDeclineRequest = { declinedId = it },
                    onCancelSentRequest = {},
                    onOpenUserDetail = {},
                    onOpenChat = {},
                    onExplorePeople = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Requests (1)").assertIsDisplayed()
        composeTestRule.onNodeWithText("Aarav").assertIsDisplayed()
        composeTestRule.onNodeWithText("Decline").performClick()
        assertEquals("aarav_ananya", declinedId)

        composeTestRule.onNodeWithText("Accept").performClick()
        assertEquals("aarav_ananya", acceptedId)
    }

    @Test
    fun nonConnectedUsersCannotAccessChat_andAcceptedConnectionEnablesChatAndPresence() {
        var connected by mutableStateOf(false)
        var chatOpens = 0

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                UserProfileDetailScreen(
                    userId = candidate.userId,
                    currentUser = viewer,
                    loadUser = { candidate },
                    isConnected = connected,
                    isRequestSent = false,
                    incomingRequest = null,
                    onBack = {},
                    onSendRequest = {},
                    onAcceptRequest = {},
                    onCancelRequest = {},
                    onRemoveFriend = {},
                    onOpenChat = { chatOpens++ },
                    onBlockUser = {},
                    onReportUser = { _, _, _ -> }
                )
            }
        }
        composeTestRule.waitForIdle()

        // Before acceptance: Message button is NOT available for non-connected user
        composeTestRule.onNodeWithText("Message").assertDoesNotExist()
        composeTestRule.onNodeWithText("Connect").assertIsDisplayed()

        // After acceptance: mutual connection grants access and enables Message
        connected = true
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Message").assertIsDisplayed().performClick()
        assertEquals(1, chatOpens)

        // Verify FriendAccessCoordinator grants RTDB chat/presence access ONLY for mutual non-blocked connections
        val fakeBackend = object : FriendAccessBackend {
            override suspend fun readGrantedViewerIds(myUid: String) = emptySet<String>()
            override suspend fun updateViewerGrants(myUid: String, updates: Map<String, Any?>) {}
            override suspend fun grantAccess(ownerUid: String, viewerUid: String) {}
            override suspend fun revokeAccess(ownerUid: String, viewerUid: String) {}
        }
        val coordinator = FriendAccessCoordinator(fakeBackend)
        assertEquals(
            emptySet<String>(),
            coordinator.computeActiveFriendIds(viewer.userId, emptyList(), emptySet())
        )
        assertEquals(
            setOf("u_ananya"),
            coordinator.computeActiveFriendIds(
                viewer.userId,
                listOf(Connection(connectionId = "me_uid_u_ananya", users = listOf("me_uid", "u_ananya"))),
                emptySet()
            )
        )
    }
}
