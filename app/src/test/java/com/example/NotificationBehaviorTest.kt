package com.example

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.example.service.NotificationPermissionCoordinator
import com.example.service.SparkMessagingService
import com.example.service.SparkNotificationHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NotificationBehaviorTest {

    @Before
    fun setUp() {
        SparkMessagingService.clearSeenMessageIdsForTesting()
    }

    @Test
    fun permissionPrompt_requestsOnceImmediatelyAfterLoginOnAndroid13PlusOnly() {
        assertFalse(
            NotificationPermissionCoordinator.shouldRequestNotificationPermissionAfterLogin(
                sdkInt = Build.VERSION_CODES.S_V2,
                isAuthenticated = true,
                isAuthCheckCompleted = true,
                isOnAuthenticatedRoute = true,
                isPermissionGranted = false,
                hasAlreadyPrompted = false
            )
        )

        assertFalse(
            NotificationPermissionCoordinator.shouldRequestNotificationPermissionAfterLogin(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isAuthenticated = false,
                isAuthCheckCompleted = true,
                isOnAuthenticatedRoute = true,
                isPermissionGranted = false,
                hasAlreadyPrompted = false
            )
        )

        assertFalse(
            NotificationPermissionCoordinator.shouldRequestNotificationPermissionAfterLogin(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isAuthenticated = true,
                isAuthCheckCompleted = true,
                isOnAuthenticatedRoute = false,
                isPermissionGranted = false,
                hasAlreadyPrompted = false
            )
        )

        assertFalse(
            NotificationPermissionCoordinator.shouldRequestNotificationPermissionAfterLogin(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isAuthenticated = true,
                isAuthCheckCompleted = true,
                isOnAuthenticatedRoute = true,
                isPermissionGranted = false,
                hasAlreadyPrompted = null
            )
        )

        assertFalse(
            NotificationPermissionCoordinator.shouldRequestNotificationPermissionAfterLogin(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isAuthenticated = true,
                isAuthCheckCompleted = true,
                isOnAuthenticatedRoute = true,
                isPermissionGranted = true,
                hasAlreadyPrompted = false
            )
        )

        assertFalse(
            NotificationPermissionCoordinator.shouldRequestNotificationPermissionAfterLogin(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isAuthenticated = true,
                isAuthCheckCompleted = true,
                isOnAuthenticatedRoute = true,
                isPermissionGranted = false,
                hasAlreadyPrompted = true
            )
        )

        assertTrue(
            NotificationPermissionCoordinator.shouldRequestNotificationPermissionAfterLogin(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isAuthenticated = true,
                isAuthCheckCompleted = true,
                isOnAuthenticatedRoute = true,
                isPermissionGranted = false,
                hasAlreadyPrompted = false
            )
        )
    }

    @Test
    fun incomingFcmSuppression_blocksSelfAccountMismatchActiveChatAndDuplicates() {
        assertTrue(
            SparkMessagingService.shouldSuppressIncomingNotification(
                type = "CHAT",
                senderId = "userA",
                receiverId = "userA",
                myUid = "userA",
                messageId = "msg_self",
                isAppInForeground = false,
                activeChatUserId = null
            )
        )

        assertTrue(
            SparkMessagingService.shouldSuppressIncomingNotification(
                type = "CHAT",
                senderId = "userB",
                receiverId = "userOldAccount",
                myUid = "userCurrentAccount",
                messageId = "msg_mismatch",
                isAppInForeground = false,
                activeChatUserId = null
            )
        )

        listOf("CHAT", "CHAT_MESSAGE", "MESSAGE").forEachIndexed { idx, typeName ->
            assertTrue(
                SparkMessagingService.shouldSuppressIncomingNotification(
                    type = typeName,
                    senderId = "partner_1",
                    receiverId = "userA",
                    myUid = "userA",
                    messageId = "msg_fg_$idx",
                    isAppInForeground = true,
                    activeChatUserId = "partner_1"
                )
            )
        }

        // First background message from partner_1 is shown
        assertFalse(
            SparkMessagingService.shouldSuppressIncomingNotification(
                type = "CHAT",
                senderId = "partner_1",
                receiverId = "userA",
                myUid = "userA",
                messageId = "msg_unique_1",
                isAppInForeground = false,
                activeChatUserId = "partner_1"
            )
        )

        // Duplicate delivery of the exact same messageId is suppressed
        assertTrue(
            SparkMessagingService.shouldSuppressIncomingNotification(
                type = "CHAT",
                senderId = "partner_1",
                receiverId = "userA",
                myUid = "userA",
                messageId = "msg_unique_1",
                isAppInForeground = false,
                activeChatUserId = null
            )
        )

        // Different conversation in foreground still notifies
        assertFalse(
            SparkMessagingService.shouldSuppressIncomingNotification(
                type = "CHAT",
                senderId = "partner_2",
                receiverId = "userA",
                myUid = "userA",
                messageId = "msg_unique_2",
                isAppInForeground = true,
                activeChatUserId = "partner_1"
            )
        )
    }

    @Test
    fun showNotification_replacesWithinSameConversationAndAttachesLockscreenPublicFallback() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = Shadows.shadowOf(nm)

        SparkNotificationHelper.showNotification(
            context = context,
            title = "Message from Priya",
            body = "Hello!",
            type = "CHAT",
            targetUid = "priya_1",
            conversationId = "me_priya_1"
        )
        SparkNotificationHelper.showNotification(
            context = context,
            title = "Message from Priya",
            body = "Are you free?",
            type = "CHAT",
            targetUid = "priya_1",
            conversationId = "me_priya_1"
        )

        assertEquals(1, shadowNm.allNotifications.size)
        val firstNotification = shadowNm.allNotifications.first()
        assertEquals(Notification.VISIBILITY_PRIVATE, firstNotification.visibility)
        assertNotNull(firstNotification.publicVersion)

        SparkNotificationHelper.showNotification(
            context = context,
            title = "Message from Kabir",
            body = "See you soon",
            type = "CHAT",
            targetUid = "kabir_2",
            conversationId = "kabir_2_me"
        )

        assertEquals(2, shadowNm.allNotifications.size)
        assertNotEquals(
            SparkNotificationHelper.stableNotificationIdForKey("chat_me_priya_1"),
            SparkNotificationHelper.stableNotificationIdForKey("chat_kabir_2_me")
        )
    }
}
