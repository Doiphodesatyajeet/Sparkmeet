package com.example

import com.example.data.model.AppNotification
import com.example.data.model.ChatMessage
import com.example.data.model.FriendRequest
import com.example.data.model.MessageType
import com.example.data.model.Post
import com.example.data.model.PostComment
import com.example.data.model.SOCIAL_INTEREST_OPTIONS
import com.example.data.model.UserProfile
import com.example.data.model.UserReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SparkSocialModelTest {

    @Test
    fun postAndCommentModels_preserveSocialDefaults() {
        val post = Post(
            postId = "post_1",
            authorId = "alice",
            authorName = "Alice",
            authorCity = "Pune",
            caption = "Evening coffee meetup anyone?",
            tags = listOf("Coffee", "Meetup"),
            likesCount = 3,
            commentsCount = 1,
            isLikedByMe = true
        )
        assertEquals("post_1", post.postId)
        assertTrue(post.isLikedByMe)
        assertEquals(3, post.likesCount)

        val comment = PostComment(
            commentId = "c_1",
            postId = "post_1",
            authorId = "bob",
            authorName = "Bob",
            text = "Count me in!"
        )
        assertEquals("post_1", comment.postId)
        assertEquals("Count me in!", comment.text)
    }

    @Test
    fun friendRequestAndChatModels_preserveIntegrity() {
        val req = FriendRequest(
            requestId = "req_1",
            senderId = "alice",
            senderName = "Alice",
            receiverId = "bob",
            receiverName = "Bob",
            status = FriendRequest.STATUS_PENDING
        )
        assertEquals(FriendRequest.STATUS_PENDING, req.status)

        val msg = ChatMessage(
            messageId = "msg_1",
            conversationId = "alice_bob",
            senderId = "alice",
            receiverId = "bob",
            messageText = "Hey, glad we connected!",
            type = MessageType.TEXT
        )
        assertEquals(MessageType.TEXT, msg.type)
        assertFalse(msg.isUnsent)
        assertFalse(msg.isRead)
    }

    @Test
    fun notificationsReportsAndInterestOptions_areConsistent() {
        val notif = AppNotification(
            notificationId = "n_1",
            userId = "bob",
            actorId = "alice",
            actorName = "Alice",
            type = AppNotification.TYPE_FRIEND_REQUEST,
            title = "New friend request",
            body = "Alice wants to connect with you"
        )
        assertFalse(notif.isRead)
        assertEquals("FRIEND_REQUEST", notif.type)

        val report = UserReport(
            reportId = "rep_1",
            reporterId = "alice",
            reportedUserId = "spammer",
            reportedPostId = "post_bad",
            targetType = "POST",
            reason = "Spam"
        )
        assertFalse(report.isResolved)
        assertEquals("POST", report.targetType)

        assertTrue(SOCIAL_INTEREST_OPTIONS.contains("Photography"))
        assertTrue(SOCIAL_INTEREST_OPTIONS.contains("Tech"))
        assertTrue(UserProfile(userId = "u1").allInterests.isEmpty())
    }
}
