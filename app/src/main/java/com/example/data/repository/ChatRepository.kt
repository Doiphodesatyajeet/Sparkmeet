package com.example.data.repository

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.data.local.SparkDatabase
import com.example.data.model.AppNotification
import com.example.data.model.ChatMessage
import com.example.data.model.ConversationSummary
import com.example.data.model.MessageType
import com.example.data.model.UserProfile
import com.example.data.model.canonicalPairId
import com.example.data.model.readEpochMillis
import com.example.data.model.readInt
import com.example.data.model.readString
import com.example.data.model.toChatMessageSafe
import com.example.util.MediaUploadHelper
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import java.util.UUID

class ChatRepository(
    private val context: Context,
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val rtdb: FirebaseDatabase = FirebaseDatabase.getInstance(),
    private val database: SparkDatabase = SparkDatabase.getDatabase(context),
    private val userRepository: UserRepository = UserRepository(context, firestore, rtdb, database)
) {
    companion object {
        private const val TAG = "ChatRepository"
    }

    data class RawConversation(
        val conversationId: String,
        val partnerId: String,
        val lastMessage: String,
        val lastMessageTime: Long,
        val lastSenderId: String,
        val unreadCount: Int
    )

    fun observeConversations(myUid: String): Flow<List<RawConversation>> = callbackFlow {
        val reg = firestore.collection("conversations")
            .whereArrayContains("participantIds", myUid)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w(TAG, "observeConversations error: ${error.message}")
                    return@addSnapshotListener
                }
                val list = snapshot?.documents?.mapNotNull { doc ->
                    val data = doc.data ?: return@mapNotNull null
                    val participants = (data["participantIds"] as? List<*>)
                        ?.mapNotNull { it as? String }
                        ?: (data["participants"] as? List<*>)?.mapNotNull { it as? String }
                        ?: emptyList()
                    val partnerId = participants.firstOrNull { it.isNotBlank() && it != myUid }.orEmpty()
                    if (partnerId.isBlank()) return@mapNotNull null
                    val unreadMap = data["unreadCounts"] as? Map<*, *>
                    val unread = (unreadMap?.get(myUid) as? Number)?.toInt() ?: 0
                    RawConversation(
                        conversationId = doc.id,
                        partnerId = partnerId,
                        lastMessage = data.readString("lastMessage"),
                        lastMessageTime = data.readEpochMillis("lastMessageTime"),
                        lastSenderId = data.readString("lastSenderId"),
                        unreadCount = unread
                    )
                }?.sortedByDescending { it.lastMessageTime } ?: emptyList()
                trySend(list)
            }
        awaitClose { reg.remove() }
    }

    suspend fun buildSummaries(
        rawList: List<RawConversation>,
        blockedIds: Set<String>
    ): List<ConversationSummary> {
        return rawList
            .filter { it.partnerId !in blockedIds }
            .mapNotNull { raw ->
                val partner = userRepository.getUserProfile(raw.partnerId)
                    ?: UserProfile(userId = raw.partnerId, name = "Matang Connect Member")
                ConversationSummary(
                    conversationId = raw.conversationId,
                    partnerUser = partner,
                    lastMessage = raw.lastMessage,
                    lastMessageTime = raw.lastMessageTime,
                    lastSenderId = raw.lastSenderId,
                    unreadCount = raw.unreadCount
                )
            }
    }

    fun observeMessages(conversationId: String): Flow<List<ChatMessage>> = callbackFlow {
        val reg = firestore.collection("conversations")
            .document(conversationId)
            .collection("messages")
            .orderBy("timestamp", Query.Direction.ASCENDING)
            .limit(150)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w(TAG, "observeMessages error: ${error.message}")
                    return@addSnapshotListener
                }
                val messages = snapshot?.documents?.mapNotNull { it.toChatMessageSafe() } ?: emptyList()
                trySend(messages)
            }
        awaitClose { reg.remove() }
    }

    suspend fun ensureConversationExists(myUid: String, partnerUid: String): String {
        val convId = canonicalPairId(myUid, partnerUid)
        val participants = listOf(myUid, partnerUid).sorted()
        val convRef = firestore.collection("conversations").document(convId)
        val snap = convRef.get().await()
        if (!snap.exists()) {
            val now = System.currentTimeMillis()
            convRef.set(
                mapOf(
                    "conversationId" to convId,
                    "participantIds" to participants,
                    "participants" to participants,
                    "user1Id" to participants[0],
                    "user2Id" to participants[1],
                    "lastMessage" to "",
                    "lastMessageTime" to now,
                    "lastSenderId" to "",
                    "unreadCounts" to mapOf(participants[0] to 0, participants[1] to 0),
                    "createdAt" to now,
                    "updatedAt" to now
                ),
                SetOptions.merge()
            ).await()
        }
        return convId
    }

    suspend fun sendTextMessage(
        sender: UserProfile,
        receiverId: String,
        text: String
    ): Result<Unit> {
        val clean = text.trim()
        if (clean.isBlank()) return Result.failure(IllegalArgumentException("Empty message"))
        return sendMessageInternal(
            sender = sender,
            receiverId = receiverId,
            text = clean,
            mediaUrl = null,
            type = MessageType.TEXT
        )
    }

    suspend fun sendImageMessage(
        sender: UserProfile,
        receiverId: String,
        imageUri: Uri,
        caption: String = ""
    ): Result<Unit> {
        val convId = canonicalPairId(sender.userId, receiverId)
        val uploadedUrl = MediaUploadHelper.uploadChatImage(
            context = context,
            imageUri = imageUri,
            conversationId = convId,
            userId = sender.userId
        ) ?: return Result.failure(IllegalStateException("Could not upload photo. Please try again."))

        return sendMessageInternal(
            sender = sender,
            receiverId = receiverId,
            text = caption.trim().ifBlank { "Sent a photo" },
            mediaUrl = uploadedUrl,
            type = MessageType.IMAGE
        )
    }

    private suspend fun sendMessageInternal(
        sender: UserProfile,
        receiverId: String,
        text: String,
        mediaUrl: String?,
        type: MessageType
    ): Result<Unit> {
        return try {
            val convId = ensureConversationExists(sender.userId, receiverId)
            val msgId = "msg_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"
            val now = System.currentTimeMillis()
            val participants = listOf(sender.userId, receiverId).sorted()

            val msgPayload = mutableMapOf<String, Any>(
                "messageId" to msgId,
                "id" to msgId,
                "conversationId" to convId,
                "senderId" to sender.userId,
                "receiverId" to receiverId,
                "messageText" to text,
                "text" to text,
                "type" to type.name,
                "timestamp" to now,
                "createdAt" to now,
                "isDelivered" to true,
                "isRead" to false,
                "isUnsent" to false,
                "deletedForUsers" to emptyList<String>()
            )
            if (!mediaUrl.isNullOrBlank()) {
                msgPayload["mediaUrl"] = mediaUrl
            }

            val convRef = firestore.collection("conversations").document(convId)
            val msgRef = convRef.collection("messages").document(msgId)

            val batch = firestore.batch()
            batch.set(msgRef, msgPayload)
            batch.set(
                convRef,
                mapOf(
                    "conversationId" to convId,
                    "participantIds" to participants,
                    "participants" to participants,
                    "lastMessage" to if (type == MessageType.IMAGE) "Photo" else text,
                    "lastMessageTime" to now,
                    "lastSenderId" to sender.userId,
                    "updatedAt" to now,
                    "unreadCounts.$receiverId" to FieldValue.increment(1)
                ),
                SetOptions.merge()
            )
            batch.commit().await()

            val notifId = "notif_${now}_${UUID.randomUUID().toString().take(6)}"
            firestore.collection("notifications")
                .document(receiverId)
                .collection("items")
                .document(notifId)
                .set(
                    mapOf(
                        "notificationId" to notifId,
                        "userId" to receiverId,
                        "actorId" to sender.userId,
                        "actorName" to sender.displayName,
                        "actorPhotoUrl" to sender.primaryPhotoUrl,
                        "type" to AppNotification.TYPE_MESSAGE,
                        "title" to "Message from ${sender.displayName}",
                        "body" to if (type == MessageType.IMAGE) "Sent you a photo" else text.take(80),
                        "targetId" to sender.userId,
                        "isRead" to false,
                        "createdAt" to now
                    )
                )

            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "sendMessageInternal failed", e)
            Result.failure(e)
        }
    }

    suspend fun markConversationRead(conversationId: String, myUid: String) {
        try {
            firestore.collection("conversations").document(conversationId)
                .set(mapOf("unreadCounts.$myUid" to 0), SetOptions.merge())
                .await()

            val unread = firestore.collection("conversations")
                .document(conversationId)
                .collection("messages")
                .whereEqualTo("receiverId", myUid)
                .whereEqualTo("isRead", false)
                .get()
                .await()

            if (!unread.isEmpty) {
                val batch = firestore.batch()
                val now = System.currentTimeMillis()
                unread.documents.forEach { doc ->
                    batch.update(doc.reference, mapOf("isRead" to true, "seen" to true, "seenAt" to now))
                }
                batch.commit().await()
            }
        } catch (e: Exception) {
            Log.w(TAG, "markConversationRead error: ${e.message}")
        }
    }

    suspend fun unsendMessage(conversationId: String, messageId: String): Result<Unit> {
        return try {
            firestore.collection("conversations")
                .document(conversationId)
                .collection("messages")
                .document(messageId)
                .update(
                    mapOf(
                        "isUnsent" to true,
                        "messageText" to "This message was unsent",
                        "text" to "This message was unsent"
                    )
                )
                .await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun deleteMessageForMe(conversationId: String, messageId: String, myUid: String): Result<Unit> {
        return try {
            firestore.collection("conversations")
                .document(conversationId)
                .collection("messages")
                .document(messageId)
                .update("deletedForUsers", FieldValue.arrayUnion(myUid))
                .await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun setTyping(conversationId: String, myUid: String, isTyping: Boolean) {
        if (conversationId.isBlank() || myUid.isBlank()) return
        try {
            val ref = rtdb.getReference("typing").child(conversationId).child(myUid)
            if (isTyping) {
                ref.onDisconnect().removeValue()
                ref.setValue(true).addOnFailureListener { e ->
                    Log.w(TAG, "setTyping(true) failed for $conversationId/$myUid: ${e.message}")
                }
            } else {
                ref.onDisconnect().cancel()
                ref.removeValue().addOnFailureListener { e ->
                    Log.w(TAG, "setTyping(false) failed for $conversationId/$myUid: ${e.message}")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "setTyping error: ${e.message}")
        }
    }

    fun observePartnerTyping(conversationId: String, partnerUid: String): Flow<Boolean> = callbackFlow {
        if (conversationId.isBlank() || partnerUid.isBlank()) {
            trySend(false)
            awaitClose {}
            return@callbackFlow
        }
        val ref = rtdb.getReference("typing").child(conversationId).child(partnerUid)
        val listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val raw = snapshot.value
                val typing = when (raw) {
                    is Boolean -> raw
                    is Map<*, *> -> (raw["isTyping"] as? Boolean) == true
                    else -> snapshot.child("isTyping").getValue(Boolean::class.java) == true
                }
                trySend(typing)
            }

            override fun onCancelled(error: DatabaseError) {
                Log.w(TAG, "observePartnerTyping cancelled for $conversationId/$partnerUid: ${error.message}")
                trySend(false)
            }
        }
        ref.addValueEventListener(listener)
        awaitClose { ref.removeEventListener(listener) }
    }
}
