package com.example.data.model

import androidx.annotation.Keep
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.IgnoreExtraProperties

@Keep
enum class MessageType {
    TEXT,
    IMAGE
}

@Keep
@IgnoreExtraProperties
@Entity(tableName = "posts")
data class Post(
    @PrimaryKey
    val postId: String = "",
    val authorId: String = "",
    val authorName: String = "",
    val authorUsername: String = "",
    val authorPhotoUrl: String = "",
    val authorCity: String = "",
    val caption: String = "",
    val imageUrl: String = "",
    val tags: List<String> = emptyList(),
    val likesCount: Int = 0,
    val commentsCount: Int = 0,
    val isLikedByMe: Boolean = false,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L
)

@Keep
@IgnoreExtraProperties
data class PostComment(
    val commentId: String = "",
    val postId: String = "",
    val authorId: String = "",
    val authorName: String = "",
    val authorPhotoUrl: String = "",
    val text: String = "",
    val createdAt: Long = 0L
)

@Keep
@IgnoreExtraProperties
data class FriendRequest(
    val requestId: String = "",
    val senderId: String = "",
    val senderName: String = "",
    val senderPhotoUrl: String = "",
    val senderCity: String = "",
    val receiverId: String = "",
    val receiverName: String = "",
    val receiverPhotoUrl: String = "",
    val status: String = STATUS_PENDING,
    val note: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L
) {
    companion object {
        const val STATUS_PENDING = "pending"
        const val STATUS_ACCEPTED = "accepted"
        const val STATUS_DECLINED = "declined"
        const val STATUS_CANCELLED = "cancelled"
    }
}

@Keep
@IgnoreExtraProperties
data class Connection(
    val connectionId: String = "",
    val users: List<String> = emptyList(),
    val user1Id: String = "",
    val user2Id: String = "",
    val connectedAt: Long = 0L,
    val lastInteractionAt: Long = 0L,
    val source: String = "friend_request"
) {
    fun partnerIdFor(myUid: String): String =
        users.firstOrNull { it.isNotBlank() && it != myUid }
            ?: if (user1Id == myUid) user2Id else user1Id
}

@Keep
@IgnoreExtraProperties
@Entity(tableName = "chat_messages")
data class ChatMessage(
    @PrimaryKey
    val messageId: String = "",
    val conversationId: String = "",
    val senderId: String = "",
    val receiverId: String = "",
    val messageText: String = "",
    val timestamp: Long = 0L,
    val mediaUrl: String? = null,
    val type: MessageType = MessageType.TEXT,
    val isDelivered: Boolean = true,
    val isRead: Boolean = false,
    val isUnsent: Boolean = false,
    val deletedForUsers: List<String> = emptyList()
)

data class ConversationSummary(
    val conversationId: String,
    val partnerUser: UserProfile,
    val lastMessage: String,
    val lastMessageTime: Long,
    val lastSenderId: String,
    val unreadCount: Int = 0
)

@Keep
@IgnoreExtraProperties
data class AppNotification(
    val notificationId: String = "",
    val userId: String = "",
    val actorId: String = "",
    val actorName: String = "",
    val actorPhotoUrl: String = "",
    val type: String = TYPE_FRIEND_REQUEST,
    val title: String = "",
    val body: String = "",
    val targetId: String = "",
    val isRead: Boolean = false,
    val createdAt: Long = 0L
) {
    companion object {
        const val TYPE_FRIEND_REQUEST = "FRIEND_REQUEST"
        const val TYPE_REQUEST_ACCEPTED = "REQUEST_ACCEPTED"
        const val TYPE_POST_LIKE = "POST_LIKE"
        const val TYPE_POST_COMMENT = "POST_COMMENT"
        const val TYPE_MESSAGE = "MESSAGE"
    }
}

@Keep
@IgnoreExtraProperties
data class UserReport(
    val reportId: String = "",
    val reporterId: String = "",
    val reportedUserId: String = "",
    val reportedPostId: String = "",
    val targetType: String = "USER",
    val reason: String = "",
    val details: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val isResolved: Boolean = false
)

data class UserPresence(
    val isOnline: Boolean = false,
    val lastSeen: Long = 0L
)

fun canonicalPairId(uidA: String, uidB: String): String =
    if (uidA <= uidB) "${uidA}_${uidB}" else "${uidB}_${uidA}"

fun DocumentSnapshot.toPostSafe(): Post? {
    val data = data ?: return null
    return Post(
        postId = data.readString("postId").ifBlank { id },
        authorId = data.readString("authorId"),
        authorName = data.readString("authorName").ifBlank { "Matang Connect Member" },
        authorUsername = data.readString("authorUsername"),
        authorPhotoUrl = data.readString("authorPhotoUrl"),
        authorCity = data.readString("authorCity"),
        caption = data.readString("caption"),
        imageUrl = data.readString("imageUrl"),
        tags = data.readStringList("tags"),
        likesCount = data.readInt("likesCount").coerceAtLeast(0),
        commentsCount = data.readInt("commentsCount").coerceAtLeast(0),
        isLikedByMe = false,
        createdAt = data.readEpochMillis("createdAt"),
        updatedAt = data.readEpochMillis("updatedAt")
    )
}

fun DocumentSnapshot.toFriendRequestSafe(): FriendRequest? {
    val data = data ?: return null
    return FriendRequest(
        requestId = data.readString("requestId").ifBlank { id },
        senderId = data.readString("senderId"),
        senderName = data.readString("senderName").ifBlank { "Matang Connect Member" },
        senderPhotoUrl = data.readString("senderPhotoUrl"),
        senderCity = data.readString("senderCity"),
        receiverId = data.readString("receiverId"),
        receiverName = data.readString("receiverName"),
        receiverPhotoUrl = data.readString("receiverPhotoUrl"),
        status = data.readString("status").ifBlank { FriendRequest.STATUS_PENDING },
        note = data.readString("note"),
        createdAt = data.readEpochMillis("createdAt"),
        updatedAt = data.readEpochMillis("updatedAt")
    )
}

fun DocumentSnapshot.toConnectionSafe(): Connection? {
    val data = data ?: return null
    val users = data.readStringList("users")
    val u1 = data.readString("user1Id").ifBlank { users.getOrNull(0).orEmpty() }
    val u2 = data.readString("user2Id").ifBlank { users.getOrNull(1).orEmpty() }
    val resolvedUsers = if (users.size >= 2) users else listOf(u1, u2).filter { it.isNotBlank() }
    if (resolvedUsers.size < 2) return null
    val ts = data.readEpochMillis("connectedAt")
        .takeIf { it > 0L }
        ?: data.readEpochMillis("matchedAt")
        .takeIf { it > 0L }
        ?: data.readEpochMillis("createdAt")
    return Connection(
        connectionId = data.readString("connectionId").ifBlank { id },
        users = resolvedUsers,
        user1Id = u1,
        user2Id = u2,
        connectedAt = ts,
        lastInteractionAt = data.readEpochMillis("lastInteractionAt").takeIf { it > 0L } ?: ts,
        source = data.readString("source").ifBlank { "friend_request" }
    )
}

fun DocumentSnapshot.toChatMessageSafe(): ChatMessage? {
    val data = data ?: return null
    val rawType = data.readString("type").uppercase()
    val parsedType = when (rawType) {
        "IMAGE", "PHOTO" -> MessageType.IMAGE
        else -> MessageType.TEXT
    }
    return ChatMessage(
        messageId = data.readString("messageId").ifBlank { id },
        conversationId = data.readString("conversationId"),
        senderId = data.readString("senderId"),
        receiverId = data.readString("receiverId"),
        messageText = data.readString("messageText").ifBlank { data.readString("text") },
        timestamp = data.readEpochMillis("timestamp").takeIf { it > 0L } ?: data.readEpochMillis("createdAt"),
        mediaUrl = data["mediaUrl"] as? String,
        type = parsedType,
        isDelivered = data["isDelivered"] as? Boolean ?: true,
        isRead = data["isRead"] as? Boolean ?: false,
        isUnsent = data["isUnsent"] as? Boolean ?: false,
        deletedForUsers = data.readStringList("deletedForUsers")
    )
}
