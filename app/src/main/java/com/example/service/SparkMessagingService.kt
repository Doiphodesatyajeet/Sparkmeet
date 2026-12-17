package com.example.service

import android.content.Context
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

class SparkMessagingService : FirebaseMessagingService() {

    companion object {
        private const val TAG = "SparkFCM"
        private const val PREFS_NAME = "spark_fcm_prefs"
        private const val KEY_CACHED_FCM_TOKEN = "cached_fcm_token"
        private const val MAX_SEEN_MESSAGE_IDS = 100

        private val CHAT_NOTIFICATION_TYPES = setOf("CHAT", "CHAT_MESSAGE", "MESSAGE")
        private val seenMessageIds = LinkedHashSet<String>()

        fun getCachedToken(context: Context): String? {
            return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_CACHED_FCM_TOKEN, null)
        }

        fun saveCachedToken(context: Context, token: String) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_CACHED_FCM_TOKEN, token)
                .apply()
        }

        internal fun shouldSuppressIncomingNotification(
            type: String,
            senderId: String,
            receiverId: String,
            myUid: String,
            messageId: String,
            isAppInForeground: Boolean,
            activeChatUserId: String?
        ): Boolean {
            if (senderId.isNotEmpty() && myUid.isNotEmpty() && senderId == myUid) return true
            if (receiverId.isNotEmpty() && myUid.isNotEmpty() && receiverId != myUid) return true

            val isChatType = type.uppercase() in CHAT_NOTIFICATION_TYPES
            if (isAppInForeground &&
                isChatType &&
                senderId.isNotEmpty() &&
                activeChatUserId == senderId
            ) {
                return true
            }

            if (messageId.isNotBlank() && !markMessageIdSeenIfNew(messageId)) {
                return true
            }
            return false
        }

        internal fun markMessageIdSeenIfNew(messageId: String): Boolean {
            synchronized(seenMessageIds) {
                if (messageId in seenMessageIds) return false
                if (seenMessageIds.size >= MAX_SEEN_MESSAGE_IDS) {
                    val oldest = seenMessageIds.iterator()
                    if (oldest.hasNext()) {
                        oldest.next()
                        oldest.remove()
                    }
                }
                seenMessageIds.add(messageId)
                return true
            }
        }

        internal fun clearSeenMessageIdsForTesting() {
            synchronized(seenMessageIds) {
                seenMessageIds.clear()
            }
        }
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        saveCachedToken(applicationContext, token)

        val uid = FirebaseAuth.getInstance().currentUser?.uid
        if (!uid.isNullOrEmpty()) {
            try {
                val now = System.currentTimeMillis()
                // Always write FCM tokens to users/{uid}/private/details per Firestore security rules
                FirebaseFirestore.getInstance()
                    .collection("users")
                    .document(uid)
                    .collection("private")
                    .document("details")
                    .set(
                        mapOf(
                            "userId" to uid,
                            "fcmToken" to token,
                            "fcmTokens" to FieldValue.arrayUnion(token),
                            "fcmTokenUpdatedAt" to now,
                            "updatedAt" to now
                        ),
                        SetOptions.merge()
                    )
                    .addOnSuccessListener {
                        Log.i(TAG, "FCM token saved in users/$uid/private/details")
                    }
                    .addOnFailureListener { e ->
                        Log.w(TAG, "Failed saving FCM token to private/details: ${e.message}")
                    }
            } catch (e: Exception) {
                Log.w(TAG, "Exception saving onNewToken", e)
            }
        }
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)

        val myUid = FirebaseAuth.getInstance().currentUser?.uid ?: ""
        val senderId = remoteMessage.data["senderId"]
            ?: remoteMessage.data["actorId"]
            ?: remoteMessage.data["extra_target_uid"]
            ?: remoteMessage.data["fromUserId"]
            ?: ""
        val receiverId = remoteMessage.data["receiverId"]
            ?: remoteMessage.data["userId"]
            ?: ""
        val type = remoteMessage.data["type"]
            ?: remoteMessage.data["notificationType"]
            ?: "CHAT"
        val conversationId = remoteMessage.data["conversationId"] ?: ""
        val messageId = remoteMessage.data["messageId"] ?: ""

        if (shouldSuppressIncomingNotification(
                type = type,
                senderId = senderId,
                receiverId = receiverId,
                myUid = myUid,
                messageId = messageId,
                isAppInForeground = SparkActiveSessionManager.isAppInForeground,
                activeChatUserId = SparkActiveSessionManager.activeChatUserId
            )
        ) {
            return
        }

        val senderName = remoteMessage.data["senderName"]
            ?: remoteMessage.data["actorName"]
            ?: "Matang Connect"
        val title = remoteMessage.notification?.title
            ?: remoteMessage.data["title"]
            ?: when (type.uppercase()) {
                "FRIEND_REQUEST" -> "New Friend Request"
                "REQUEST_ACCEPTED" -> "Friend Request Accepted"
                "POST_LIKE" -> "New Post Like"
                "POST_COMMENT" -> "New Comment"
                else -> if (senderName != "Matang Connect") "Message from $senderName" else "Matang Connect"
            }

        val body = remoteMessage.notification?.body
            ?: remoteMessage.data["body"]
            ?: remoteMessage.data["messageText"]
            ?: remoteMessage.data["text"]
            ?: "You have a new message on Matang Connect"

        SparkNotificationHelper.showNotification(
            context = this,
            title = title,
            body = body,
            type = type,
            targetUid = senderId,
            conversationId = conversationId
        )
    }
}
