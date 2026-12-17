package com.example

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.example.data.model.ChatMessage
import com.example.data.model.MessageType
import com.example.data.model.UserProfile
import com.example.ui.screens.ChatScreen
import com.example.ui.theme.SparkMeetTheme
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
class ChatScreenKeyboardLayoutTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private val currentUser = UserProfile(
        userId = "user_me",
        name = "Aarav",
        city = "Pune"
    )

    private val partnerUser = UserProfile(
        userId = "user_partner",
        name = "Riya",
        city = "Mumbai",
        isOnline = true
    )

    private fun buildMessages(count: Int): List<ChatMessage> {
        val baseTime = 1_765_000_000_000L
        return List(count) { idx ->
            val fromMe = idx % 2 == 0
            ChatMessage(
                messageId = "msg_$idx",
                conversationId = "user_me_user_partner",
                senderId = if (fromMe) currentUser.userId else partnerUser.userId,
                receiverId = if (fromMe) partnerUser.userId else currentUser.userId,
                messageText = "Hello message #$idx in Matang Connect chat",
                timestamp = baseTime + idx * 60_000L,
                type = MessageType.TEXT,
                isDelivered = true,
                isRead = idx < count - 1
            )
        }
    }

    private fun dispatchInsets(
        statusBarPx: Int = 72,
        navBarPx: Int = 144,
        imePx: Int = 0
    ) {
        composeTestRule.runOnUiThread {
            val window = composeTestRule.activity.window
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, statusBarPx, 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, navBarPx))
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, imePx))
                .setVisible(WindowInsetsCompat.Type.ime(), imePx > 0)
                .build()
            ViewCompat.dispatchApplyWindowInsets(window.decorView, insets)
        }
        composeTestRule.waitForIdle()
    }

    private fun setChatContent(messagesState: List<ChatMessage>) {
        composeTestRule.setContent {
            SparkMeetTheme {
                // Mirror MainActivity's outer Scaffold wrapping NavHost when bottom bar is hidden
                Scaffold(
                    contentWindowInsets = WindowInsets(0, 0, 0, 0)
                ) { outerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(outerPadding)
                            .consumeWindowInsets(outerPadding)
                    ) {
                        ChatScreen(
                            partnerId = partnerUser.userId,
                            currentUser = currentUser,
                            partner = partnerUser,
                            messages = messagesState,
                            isPartnerTyping = false,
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
            }
        }
    }

    @Test
    fun emptyChat_composerTracksKeyboardOpenAndCloseWithZeroExtraGap() {
        val navBarPx = 144
        val imePx = 900

        setChatContent(emptyList())
        dispatchInsets(navBarPx = navBarPx, imePx = 0)

        val rootBoundsClosed = composeTestRule.onNodeWithTag("chat_screen").fetchSemanticsNode().boundsInRoot
        val composerRowClosed = composeTestRule.onNodeWithTag("chat_composer_row").fetchSemanticsNode().boundsInRoot
        val listClosed = composeTestRule.onNodeWithTag("chat_message_list").fetchSemanticsNode().boundsInRoot

        // Closed: composer row sits directly above navigation bar (zero extra gap)
        assertTrue(
            "Expected composer bottom (${composerRowClosed.bottom}) to sit flush above navBar (${rootBoundsClosed.bottom - navBarPx})",
            abs(composerRowClosed.bottom - (rootBoundsClosed.bottom - navBarPx)) <= 2f
        )
        assertTrue(listClosed.bottom <= composerRowClosed.top + 1f)

        // Open keyboard
        dispatchInsets(navBarPx = navBarPx, imePx = imePx)
        val composerRowOpen = composeTestRule.onNodeWithTag("chat_composer_row").fetchSemanticsNode().boundsInRoot
        val listOpen = composeTestRule.onNodeWithTag("chat_message_list").fetchSemanticsNode().boundsInRoot

        // Open: composer row sits directly above IME (NO doubled ime+navBar gap)
        assertTrue(
            "Expected composer bottom (${composerRowOpen.bottom}) directly above IME (${rootBoundsClosed.bottom - imePx})",
            abs(composerRowOpen.bottom - (rootBoundsClosed.bottom - imePx)) <= 2f
        )
        assertTrue("Message list should shrink when keyboard opens", listOpen.height < listClosed.height)
        assertTrue(listOpen.bottom <= composerRowOpen.top + 1f)

        // Close keyboard again
        dispatchInsets(navBarPx = navBarPx, imePx = 0)
        val composerRowReclosed = composeTestRule.onNodeWithTag("chat_composer_row").fetchSemanticsNode().boundsInRoot
        val listReclosed = composeTestRule.onNodeWithTag("chat_message_list").fetchSemanticsNode().boundsInRoot

        assertTrue(abs(composerRowReclosed.bottom - composerRowClosed.bottom) <= 2f)
        assertTrue(abs(listReclosed.height - listClosed.height) <= 2f)
    }

    @Test
    fun multipleMessages_latestRemainsVisibleWithoutOverlapAcrossKeyboardToggle() {
        val navBarPx = 144
        val imePx = 900
        val messages = buildMessages(25)

        setChatContent(messages)
        dispatchInsets(navBarPx = navBarPx, imePx = 0)

        // Latest message must be visible in initial position
        composeTestRule.onNodeWithTag("chat_message_item_msg_24").assertIsDisplayed()
        composeTestRule.onNodeWithTag("chat_message_time_msg_24", useUnmergedTree = true).assertIsDisplayed()

        // Verify ordering and zero overlap between text & timestamp, and between consecutive visible items
        val msg23Closed = composeTestRule.onNodeWithTag("chat_message_item_msg_23").fetchSemanticsNode().boundsInRoot
        val msg24Closed = composeTestRule.onNodeWithTag("chat_message_item_msg_24").fetchSemanticsNode().boundsInRoot
        val text24Closed = composeTestRule.onNodeWithTag("chat_message_text_msg_24", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val time24Closed = composeTestRule.onNodeWithTag("chat_message_time_msg_24", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

        assertTrue("Older message must be above newer message", msg23Closed.bottom <= msg24Closed.top)
        assertTrue("Message text must be above timestamp without overlap", text24Closed.bottom <= time24Closed.top)

        // Open keyboard
        dispatchInsets(navBarPx = navBarPx, imePx = imePx)

        val rootBounds = composeTestRule.onNodeWithTag("chat_screen").fetchSemanticsNode().boundsInRoot
        val composerRowOpen = composeTestRule.onNodeWithTag("chat_composer_row").fetchSemanticsNode().boundsInRoot
        val listOpen = composeTestRule.onNodeWithTag("chat_message_list").fetchSemanticsNode().boundsInRoot

        // Composer sits directly above keyboard
        assertTrue(abs(composerRowOpen.bottom - (rootBounds.bottom - imePx)) <= 2f)

        // Latest message remains visible & inside the resized message list without overlapping composer or sibling
        composeTestRule.onNodeWithTag("chat_message_item_msg_24").assertIsDisplayed()
        composeTestRule.onNodeWithTag("chat_message_time_msg_24", useUnmergedTree = true).assertIsDisplayed()

        val msg23Open = composeTestRule.onNodeWithTag("chat_message_item_msg_23").fetchSemanticsNode().boundsInRoot
        val msg24Open = composeTestRule.onNodeWithTag("chat_message_item_msg_24").fetchSemanticsNode().boundsInRoot
        val text24Open = composeTestRule.onNodeWithTag("chat_message_text_msg_24", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val time24Open = composeTestRule.onNodeWithTag("chat_message_time_msg_24", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

        assertTrue(msg23Open.bottom <= msg24Open.top)
        assertTrue(text24Open.bottom <= time24Open.top)
        assertTrue(msg24Open.bottom <= listOpen.bottom + 1f)
        assertTrue(listOpen.bottom <= composerRowOpen.top + 1f)

        // Close keyboard
        dispatchInsets(navBarPx = navBarPx, imePx = 0)
        composeTestRule.onNodeWithTag("chat_message_item_msg_24").assertIsDisplayed()
        val msg23Reclosed = composeTestRule.onNodeWithTag("chat_message_item_msg_23").fetchSemanticsNode().boundsInRoot
        val msg24Reclosed = composeTestRule.onNodeWithTag("chat_message_item_msg_24").fetchSemanticsNode().boundsInRoot
        assertTrue(msg23Reclosed.bottom <= msg24Reclosed.top)
    }

    @Test
    fun scrolledUpUser_keyboardToggleDoesNotCorruptReadingPosition_andNewSentMessageScrollsToBottom() {
        val navBarPx = 144
        val imePx = 900
        var messages by mutableStateOf(buildMessages(25))

        composeTestRule.setContent {
            SparkMeetTheme {
                Scaffold(contentWindowInsets = WindowInsets(0, 0, 0, 0)) { outerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(outerPadding)
                            .consumeWindowInsets(outerPadding)
                    ) {
                        ChatScreen(
                            partnerId = partnerUser.userId,
                            currentUser = currentUser,
                            partner = partnerUser,
                            messages = messages,
                            isPartnerTyping = false,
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
            }
        }
        dispatchInsets(navBarPx = navBarPx, imePx = 0)

        // User scrolls up to read older message #2
        composeTestRule.onNodeWithTag("chat_message_list").performScrollToIndex(2)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("chat_message_item_msg_2").assertIsDisplayed()

        // Open and close keyboard: reading position around msg_2 must stay intact
        dispatchInsets(navBarPx = navBarPx, imePx = imePx)
        composeTestRule.onNodeWithTag("chat_message_item_msg_2").assertIsDisplayed()

        dispatchInsets(navBarPx = navBarPx, imePx = 0)
        composeTestRule.onNodeWithTag("chat_message_item_msg_2").assertIsDisplayed()

        // Sending a new message scrolls back down to the new latest message
        val sentMsg = ChatMessage(
            messageId = "msg_25",
            conversationId = "user_me_user_partner",
            senderId = currentUser.userId,
            receiverId = partnerUser.userId,
            messageText = "New outgoing message",
            timestamp = 1_765_005_000_000L,
            type = MessageType.TEXT
        )
        messages = messages + sentMsg
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("chat_message_item_msg_25").assertIsDisplayed()
        assertEquals(26, messages.size)
    }

    @Test
    fun asyncLoadedMessages_andShortChat_preserveTopBarAndLatestVisibilityAcrossKeyboardToggle() {
        val statusBarPx = 72
        val navBarPx = 144
        val imePx = 900
        var messages by mutableStateOf<List<ChatMessage>>(emptyList())

        composeTestRule.setContent {
            SparkMeetTheme {
                Scaffold(contentWindowInsets = WindowInsets(0, 0, 0, 0)) { outerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(outerPadding)
                            .consumeWindowInsets(outerPadding)
                    ) {
                        ChatScreen(
                            partnerId = partnerUser.userId,
                            currentUser = currentUser,
                            partner = partnerUser,
                            messages = messages,
                            isPartnerTyping = false,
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
            }
        }
        dispatchInsets(statusBarPx = statusBarPx, navBarPx = navBarPx, imePx = 0)

        // Simulate async Firestore load of 4 short messages first
        messages = buildMessages(4)
        composeTestRule.waitForIdle()

        dispatchInsets(statusBarPx = statusBarPx, navBarPx = navBarPx, imePx = imePx)
        composeTestRule.onNodeWithTag("chat_topbar").assertIsDisplayed()
        val topBarShortOpen = composeTestRule.onNodeWithTag("chat_topbar").fetchSemanticsNode().boundsInRoot
        val listShortOpen = composeTestRule.onNodeWithTag("chat_message_list").fetchSemanticsNode().boundsInRoot
        val msg0ShortOpen = composeTestRule.onNodeWithTag("chat_message_item_msg_0").fetchSemanticsNode().boundsInRoot
        val msg3ShortOpen = composeTestRule.onNodeWithTag("chat_message_item_msg_3").fetchSemanticsNode().boundsInRoot
        assertTrue("TopAppBar must remain anchored at screen top (not panned off-screen)", abs(topBarShortOpen.top) <= 1f)
        assertTrue("TopAppBar must include status bar inset height", topBarShortOpen.bottom > statusBarPx)
        assertTrue("Message list must stay below TopAppBar", listShortOpen.top >= topBarShortOpen.bottom - 1f)
        assertTrue("First message must not overlap TopAppBar or status bar", msg0ShortOpen.top >= topBarShortOpen.bottom)
        assertTrue("Latest message must remain visible", msg3ShortOpen.bottom <= listShortOpen.bottom + 1f)

        // Close keyboard, then load 25 messages asynchronously and re-open keyboard
        dispatchInsets(statusBarPx = statusBarPx, navBarPx = navBarPx, imePx = 0)
        messages = buildMessages(25)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("chat_message_item_msg_24").assertIsDisplayed()

        dispatchInsets(statusBarPx = statusBarPx, navBarPx = navBarPx, imePx = imePx)
        composeTestRule.onNodeWithTag("chat_topbar").assertIsDisplayed()
        val rootBounds = composeTestRule.onNodeWithTag("chat_screen").fetchSemanticsNode().boundsInRoot
        val topBarLongOpen = composeTestRule.onNodeWithTag("chat_topbar").fetchSemanticsNode().boundsInRoot
        val composerLongOpen = composeTestRule.onNodeWithTag("chat_composer_row").fetchSemanticsNode().boundsInRoot
        val listLongOpen = composeTestRule.onNodeWithTag("chat_message_list").fetchSemanticsNode().boundsInRoot

        assertTrue("TopAppBar must remain anchored at screen top (not panned off-screen)", abs(topBarLongOpen.top) <= 1f)
        assertTrue(topBarLongOpen.bottom > statusBarPx)
        assertTrue(abs(composerLongOpen.bottom - (rootBounds.bottom - imePx)) <= 2f)
        assertTrue(listLongOpen.top >= topBarLongOpen.bottom - 1f)
        assertTrue(listLongOpen.bottom <= composerLongOpen.top + 1f)
        composeTestRule.onNodeWithTag("chat_message_item_msg_24").assertIsDisplayed()
    }
}
