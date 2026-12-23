package com.example

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.data.model.ConversationSummary
import com.example.data.model.FriendRequest
import com.example.data.model.UserPresence
import com.example.data.model.UserProfile
import com.example.ui.components.SparkBottomBar
import com.example.ui.navigation.SparkRoutes
import com.example.ui.screens.ConnectionsScreen
import com.example.ui.screens.DiscoverScreen
import com.example.ui.screens.MessagesScreen
import com.example.ui.screens.UserProfileDetailScreen
import com.example.ui.theme.SparkMeetTheme
import com.example.ui.viewmodel.MessagingViewModel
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
class SecurityAndUxFixesTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private val me = UserProfile(
        userId = "alice_uid",
        username = "alice",
        name = "Alice",
        gender = "Female",
        interestedIn = "Everyone",
        onboardingCompleted = true
    )

    private val bob = UserProfile(
        userId = "bob_uid",
        username = "bob",
        name = "Bob",
        gender = "Male",
        city = "Mumbai"
    )

    private val charlie = UserProfile(
        userId = "charlie_uid",
        username = "charlie",
        name = "Charlie",
        gender = "Male",
        city = "Delhi"
    )

    @Test
    fun messagesScreen_hidesUnmatchedConversationReactivelyWithoutDeletingHistoryAndRestoresOnRematch() {
        val bobSummary = ConversationSummary(
            conversationId = "alice_uid_bob_uid",
            partnerUser = bob,
            lastMessage = "See you at 7!",
            lastMessageTime = 2000L,
            lastSenderId = "bob_uid",
            unreadCount = 3
        )
        val charlieSummary = ConversationSummary(
            conversationId = "alice_uid_charlie_uid",
            partnerUser = charlie,
            lastMessage = "Legacy match chat",
            lastMessageTime = 1000L,
            lastSenderId = "charlie_uid",
            unreadCount = 1
        )
        val rawSummaries = listOf(bobSummary, charlieSummary)
        var connectedIds by mutableStateOf(setOf("bob_uid", "charlie_uid"))

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                val visibleConversations = MessagingViewModel.filterConnectedConversations(
                    summaries = rawSummaries,
                    connectedIds = connectedIds,
                    presenceMap = mapOf("bob_uid" to UserPresence(isOnline = true))
                )
                MessagesScreen(
                    conversations = visibleConversations,
                    onOpenChat = {},
                    onExploreFriends = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        // Both connected conversations appear initially
        composeTestRule.onNodeWithTag("conversation_bob_uid").assertIsDisplayed()
        composeTestRule.onNodeWithTag("conversation_charlie_uid").assertIsDisplayed()
        assertEquals(4, MessagingViewModel.computeConnectedUnreadTotal(rawSummaries, connectedIds))

        // Unmatch Bob: Bob disappears from Messages and unreadTotal without deleting rawSummaries
        connectedIds = setOf("charlie_uid")
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("conversation_bob_uid").assertDoesNotExist()
        composeTestRule.onNodeWithTag("conversation_charlie_uid").assertIsDisplayed()
        assertEquals(1, MessagingViewModel.computeConnectedUnreadTotal(rawSummaries, connectedIds))
        assertEquals(2, rawSummaries.size)

        // Restore Bob connection: existing conversation and message history reappear
        connectedIds = setOf("bob_uid", "charlie_uid")
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("conversation_bob_uid").assertIsDisplayed()
        composeTestRule.onNodeWithText("See you at 7!").assertIsDisplayed()
        assertEquals(4, MessagingViewModel.computeConnectedUnreadTotal(rawSummaries, connectedIds))
    }

    @Test
    fun chatSessionGate_blocksNonConnectedOrBlockedUsersAndAllowsConnected() {
        assertFalse(
            MessagingViewModel.canOpenChatSession(
                myUid = "alice_uid",
                partnerUid = "charlie_uid",
                connectedIds = setOf("bob_uid"),
                blockedIds = emptySet(),
                remoteMutualConnection = false
            )
        )
        assertFalse(
            MessagingViewModel.canOpenChatSession(
                myUid = "alice_uid",
                partnerUid = "bob_uid",
                connectedIds = setOf("bob_uid"),
                blockedIds = setOf("bob_uid"),
                remoteMutualConnection = true
            )
        )
        assertTrue(
            MessagingViewModel.canOpenChatSession(
                myUid = "alice_uid",
                partnerUid = "bob_uid",
                connectedIds = setOf("bob_uid"),
                blockedIds = emptySet(),
                remoteMutualConnection = false
            )
        )
        assertTrue(
            MessagingViewModel.canOpenChatSession(
                myUid = "alice_uid",
                partnerUid = "legacy_uid",
                connectedIds = emptySet(),
                blockedIds = emptySet(),
                remoteMutualConnection = true
            )
        )
    }

    @Test
    fun superLikePlan_isConsistentAndPreventsDuplicateSubmissions() {
        val incomingFromBob = FriendRequest(
            requestId = "bob_uid_alice_uid",
            senderId = "bob_uid",
            senderName = "Bob",
            receiverId = "alice_uid",
            status = FriendRequest.STATUS_PENDING
        )

        // Connected -> OpenChat
        assertEquals(
            SocialHubViewModel.SuperLikePlan.OpenChat("bob_uid"),
            SocialHubViewModel.resolveSuperLikePlan(
                target = bob,
                isConnected = true,
                incomingRequest = null,
                hasSentRequest = false
            )
        )

        // Incoming request exists -> AcceptIncoming
        assertEquals(
            SocialHubViewModel.SuperLikePlan.AcceptIncoming(incomingFromBob),
            SocialHubViewModel.resolveSuperLikePlan(
                target = bob,
                isConnected = false,
                incomingRequest = incomingFromBob,
                hasSentRequest = false
            )
        )

        // Outgoing request already pending -> AlreadyPending (no duplicate)
        assertEquals(
            SocialHubViewModel.SuperLikePlan.AlreadyPending("Bob"),
            SocialHubViewModel.resolveSuperLikePlan(
                target = bob,
                isConnected = false,
                incomingRequest = null,
                hasSentRequest = true
            )
        )

        // Fresh user -> SendSuperLikeRequest
        assertEquals(
            SocialHubViewModel.SuperLikePlan.SendSuperLikeRequest(bob),
            SocialHubViewModel.resolveSuperLikePlan(
                target = bob,
                isConnected = false,
                incomingRequest = null,
                hasSentRequest = false
            )
        )
    }

    @Test
    fun discoverAndProfileDetail_superLikeButtonsInvokeIdenticalFlowWithMatchAndDedup() {
        var isConnected by mutableStateOf(false)
        var hasSent by mutableStateOf(false)
        var incoming by mutableStateOf<FriendRequest?>(null)
        val sentNotes = mutableListOf<String>()
        val acceptedIds = mutableListOf<String>()
        val messages = mutableListOf<String>()
        var showDetail by mutableStateOf(false)

        fun sharedSuperLike(target: UserProfile) {
            when (
                val plan = SocialHubViewModel.resolveSuperLikePlan(
                    target = target,
                    isConnected = isConnected,
                    incomingRequest = incoming,
                    hasSentRequest = hasSent
                )
            ) {
                is SocialHubViewModel.SuperLikePlan.OpenChat -> messages.add("chat:${plan.partnerUid}")
                is SocialHubViewModel.SuperLikePlan.AcceptIncoming -> {
                    acceptedIds.add(plan.request.requestId)
                    incoming = null
                    isConnected = true
                }
                is SocialHubViewModel.SuperLikePlan.AlreadyPending -> {
                    messages.add("pending:${plan.targetName}")
                }
                is SocialHubViewModel.SuperLikePlan.SendSuperLikeRequest -> {
                    sentNotes.add("${plan.receiver.userId}:Super Like")
                    hasSent = true
                }
            }
        }

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                if (!showDetail) {
                    DiscoverScreen(
                        currentUser = me,
                        users = listOf(bob),
                        searchQuery = "",
                        selectedInterest = null,
                        spotlightUntilMs = 0L,
                        isConnectedWith = { isConnected },
                        hasSentRequestTo = { hasSent },
                        incomingRequestFrom = { incoming },
                        onSearchChange = {},
                        onSelectInterest = {},
                        onOpenUserDetail = { showDetail = true },
                        onSendFriendRequest = {},
                        onCancelRequest = {},
                        onAcceptRequest = {},
                        onOpenChat = {},
                        onSpotlightUnlocked = {},
                        onShowMessage = {},
                        onSuperLike = { sharedSuperLike(it) }
                    )
                } else {
                    UserProfileDetailScreen(
                        userId = bob.userId,
                        currentUser = me,
                        loadUser = { bob },
                        isConnected = isConnected,
                        isRequestSent = hasSent,
                        incomingRequest = incoming,
                        onBack = { showDetail = false },
                        onSendRequest = {},
                        onAcceptRequest = {},
                        onCancelRequest = {},
                        onRemoveFriend = {},
                        onOpenChat = {},
                        onBlockUser = {},
                        onReportUser = { _, _, _ -> },
                        onSuperLike = { sharedSuperLike(it) }
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        // First tap on Discover sends exactly one Super Like request
        composeTestRule.onNodeWithTag("discover_super_like_bob_uid").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf("bob_uid:Super Like"), sentNotes)

        // Second tap on Profile Detail shows AlreadyPending feedback without duplicate request
        showDetail = true
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("user_detail_super_like_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, sentNotes.size)
        assertTrue(messages.contains("pending:Bob"))

        // Incoming request present -> tapping Super Like on Profile Detail accepts & matches cleanly
        hasSent = false
        incoming = FriendRequest(
            requestId = "bob_uid_alice_uid",
            senderId = "bob_uid",
            senderName = "Bob",
            receiverId = "alice_uid",
            status = FriendRequest.STATUS_PENDING,
            note = "Super Like"
        )
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("user_detail_super_like_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf("bob_uid_alice_uid"), acceptedIds)
        assertTrue(isConnected)
    }

    @Test
    fun connectionsRequestsTab_showsIncomingOnly_hidesSentRequests_andPreservesBadgeAndActions() {
        val incomingSuperLike = FriendRequest(
            requestId = "bob_uid_alice_uid",
            senderId = "bob_uid",
            senderName = "Bob",
            senderCity = "Mumbai",
            receiverId = "alice_uid",
            status = FriendRequest.STATUS_PENDING,
            note = "Super Like"
        )
        val outgoingRequest = FriendRequest(
            requestId = "alice_uid_charlie_uid",
            senderId = "alice_uid",
            senderName = "Alice",
            receiverId = "charlie_uid",
            receiverName = "Charlie",
            status = FriendRequest.STATUS_PENDING
        )
        var incomingState by mutableStateOf(listOf(incomingSuperLike))
        var acceptedId = ""
        var declinedId = ""

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                androidx.compose.foundation.layout.Column {
                    androidx.compose.foundation.layout.Box(
                        modifier = androidx.compose.ui.Modifier.weight(1f)
                    ) {
                        ConnectionsScreen(
                            isPremium = false,
                            incomingRequests = incomingState,
                            sentRequests = listOf(outgoingRequest),
                            friends = emptyList(),
                            onAcceptRequest = { acceptedId = it.requestId },
                            onDeclineRequest = { declinedId = it },
                            onCancelSentRequest = {},
                            onOpenUserDetail = {},
                            onOpenChat = {},
                            onExplorePeople = {}
                        )
                    }
                    SparkBottomBar(
                        currentRoute = SparkRoutes.CONNECTIONS,
                        pendingRequestsCount = incomingState.size,
                        unreadMessagesCount = 0,
                        onNavigateTab = {}
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        // Only incoming request appears; Sent Requests subsection and Charlie never appear
        composeTestRule.onNodeWithText("Requests (1)").assertIsDisplayed()
        composeTestRule.onNodeWithText("Incoming Requests").assertIsDisplayed()
        composeTestRule.onNodeWithText("Bob").assertIsDisplayed()
        composeTestRule.onNodeWithText("SUPER LIKE").assertIsDisplayed()
        composeTestRule.onNodeWithText("Sent Requests").assertDoesNotExist()
        composeTestRule.onNodeWithText("Charlie").assertDoesNotExist()
        composeTestRule.onNodeWithText("1", useUnmergedTree = true).assertIsDisplayed()

        // Decline and Accept still work
        composeTestRule.onNodeWithText("Decline").performClick()
        assertEquals("bob_uid_alice_uid", declinedId)
        composeTestRule.onNodeWithText("Accept").performClick()
        assertEquals("bob_uid_alice_uid", acceptedId)

        // When incoming requests become empty, Requests (0) shows caught-up empty state even if sentRequests exist
        incomingState = emptyList()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Requests (0)").assertIsDisplayed()
        composeTestRule.onNodeWithText("All caught up").assertIsDisplayed()
        composeTestRule.onNodeWithText("Sent Requests").assertDoesNotExist()
        composeTestRule.onNodeWithText("Charlie").assertDoesNotExist()
        composeTestRule.onNodeWithText("1", useUnmergedTree = true).assertDoesNotExist()
    }
}
