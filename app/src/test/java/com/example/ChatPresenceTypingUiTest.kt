package com.example

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import com.example.data.model.ChatMessage
import com.example.data.model.MessageType
import com.example.data.model.UserPresence
import com.example.data.model.UserProfile
import com.example.ui.screens.ChatScreen
import com.example.ui.screens.UserProfileDetailScreen
import com.example.ui.theme.SparkMeetTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class ChatPresenceTypingUiTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private val me = UserProfile(userId = "user_me", name = "Aarav")
    private val partner = UserProfile(userId = "user_riya", name = "Riya", city = "Mumbai")

    private fun sampleMessage() = ChatMessage(
        messageId = "msg_1",
        conversationId = "user_me_user_riya",
        senderId = partner.userId,
        receiverId = me.userId,
        messageText = "Hey there!",
        timestamp = 1_765_000_000_000L,
        type = MessageType.TEXT
    )

    @Test
    fun lightMode_displaysLiveOfflineOnlineAndTypingStatesBelowPartnerName() {
        var presence by mutableStateOf(UserPresence(isOnline = false, lastSeen = 100L))
        var isTyping by mutableStateOf(false)

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = false) {
                ChatScreen(
                    partnerId = partner.userId,
                    currentUser = me,
                    partner = partner,
                    partnerPresence = presence,
                    messages = listOf(sampleMessage()),
                    isPartnerTyping = isTyping,
                    isSendingMedia = false,
                    onOpenChat = {},
                    onCloseChat = {},
                    onBack = {},
                    onOpenPartnerProfile = {},
                    onSendText = {},
                    onSendImage = {},
                    onTypingChanged = {},
                    onUnsendMessage = {},
                    onDeleteForMe = {},
                    onBlockUser = {},
                    onReportUser = { _, _ -> }
                )
            }
        }

        composeTestRule.onNodeWithTag("chat_partner_name", useUnmergedTree = true).assertTextEquals("Riya")
        composeTestRule.onNodeWithTag("chat_partner_status", useUnmergedTree = true).assertTextEquals("Offline")
        composeTestRule.onNodeWithContentDescription("Back").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Chat options").assertIsDisplayed()

        // Partner comes online
        presence = UserPresence(isOnline = true, lastSeen = 200L)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("chat_partner_status", useUnmergedTree = true).assertTextEquals("Online")

        // Partner starts typing -> overrides Online
        isTyping = true
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("chat_partner_status", useUnmergedTree = true).assertTextEquals("Typing...")

        // Partner stops typing while still online -> reverts to Online
        isTyping = false
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("chat_partner_status", useUnmergedTree = true).assertTextEquals("Online")

        // Partner goes offline -> updates to Offline
        presence = UserPresence(isOnline = false, lastSeen = 300L)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("chat_partner_status", useUnmergedTree = true).assertTextEquals("Offline")
    }

    @Test
    fun darkMode_displaysLiveStatusCorrectly_andSwitchingPartnerResetsDraft() {
        var currentPartnerId by mutableStateOf("user_riya")
        val draftCallbacks = mutableListOf<String>()
        var openCount = 0
        var closeCount = 0

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                ChatScreen(
                    partnerId = currentPartnerId,
                    currentUser = me,
                    partner = partner.copy(userId = currentPartnerId, name = if (currentPartnerId == "user_riya") "Riya" else "Kabir"),
                    partnerPresence = UserPresence(isOnline = true, lastSeen = 500L),
                    messages = emptyList(),
                    isPartnerTyping = currentPartnerId == "user_riya",
                    isSendingMedia = false,
                    onOpenChat = { openCount++ },
                    onCloseChat = { closeCount++ },
                    onBack = {},
                    onOpenPartnerProfile = {},
                    onSendText = {},
                    onSendImage = {},
                    onTypingChanged = {},
                    onDraftChanged = { draftCallbacks.add("$currentPartnerId:$it") },
                    onUnsendMessage = {},
                    onDeleteForMe = {},
                    onBlockUser = {},
                    onReportUser = { _, _ -> }
                )
            }
        }

        composeTestRule.onNodeWithTag("chat_partner_status", useUnmergedTree = true).assertTextEquals("Typing...")
        composeTestRule.onNodeWithTag("chat_message_input").performTextInput("Hello Riya")
        composeTestRule.waitForIdle()
        assertEquals(listOf("user_riya:Hello Riya"), draftCallbacks)

        // Switch conversation -> previous chat closes, new chat opens cleanly with Online status and empty draft
        currentPartnerId = "user_kabir"
        composeTestRule.waitForIdle()
        assertEquals(1, closeCount)
        assertEquals(2, openCount)
        composeTestRule.onNodeWithTag("chat_partner_name", useUnmergedTree = true).assertTextEquals("Kabir")
        composeTestRule.onNodeWithTag("chat_partner_status", useUnmergedTree = true).assertTextEquals("Online")
        composeTestRule.onNodeWithTag("chat_message_input").performTextInput("Hi Kabir")
        composeTestRule.waitForIdle()
        assertEquals("user_kabir:Hi Kabir", draftCallbacks.last())
    }

    @Test
    fun profileDetail_hidesPresenceForNonFriends_andShowsLivePresenceWhenConnected() {
        var connected by mutableStateOf(false)
        var livePresence by mutableStateOf<UserPresence?>(null)
        val staleFirestorePartner = partner.copy(isOnline = true, lastSeen = 9_999L)

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = false) {
                UserProfileDetailScreen(
                    userId = partner.userId,
                    currentUser = me,
                    allPosts = emptyList(),
                    loadUser = { staleFirestorePartner },
                    partnerPresence = livePresence,
                    isConnected = connected,
                    isRequestSent = false,
                    incomingRequest = null,
                    onBack = {},
                    onSendRequest = {},
                    onAcceptRequest = {},
                    onCancelRequest = {},
                    onRemoveFriend = {},
                    onOpenChat = {},
                    onBlockUser = {},
                    onReportUser = { _, _, _ -> },
                    onToggleLike = {}
                )
            }
        }

        composeTestRule.waitForIdle()
        // Non-friend: even with stale partner.isOnline == true, presence status is hidden
        composeTestRule.onNodeWithTag("user_detail_presence_status", useUnmergedTree = true).assertDoesNotExist()

        // Once connected, live presence (Offline -> Online) is shown
        connected = true
        livePresence = UserPresence(isOnline = false, lastSeen = 100L)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("user_detail_presence_status", useUnmergedTree = true).assertTextEquals("Offline")

        livePresence = UserPresence(isOnline = true, lastSeen = 200L)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("user_detail_presence_status", useUnmergedTree = true).assertTextEquals("Online")
    }
}
