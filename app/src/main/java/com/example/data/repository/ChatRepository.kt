package com.example.data.repository

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.data.local.SparkDatabase
import com.example.data.model.ChatMessage
import com.example.data.model.ConversationSummary
import com.example.data.model.MessageType
import com.example.data.model.SendMessageSecureResult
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

class ChatRepository(
    private val context: Context,
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val rtdb: FirebaseDatabase = FirebaseDatabase.getInstance(),
    private val database: SparkDatabase = SparkDatabase.getDatabase(context),
    private val userRepository: UserRepository = UserRepository(context, firestore, rtdb, database),
    private val monetizationRepository: MonetizationRepository = MonetizationRepository()
) {
    companion object {
        private const val TAG = "ChatRepository"
    }

    internal var mutualConnectionOverride: (suspend (String, String) -> Boolean)? = null
    internal var imageUploadOverride: (suspend (Uri, String, String) -> String?)? = null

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
                    ?: UserProfile(userId = raw.partnerId, name = "SparkMeet Member")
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

    suspend fun hasMutualConnection(myUid: String, partnerUid: String): Boolean {
        if (myUid.isBlank() || partnerUid.isBlank() || myUid == partnerUid) return false
        mutualConnectionOverride?.let { return it(myUid, partnerUid) }
        val pairId = canonicalPairId(myUid, partnerUid)
        val hasConn = runCatching {
            firestore.collection("connections").document(pairId).get().await().exists()
        }.getOrDefault(false)
        if (hasConn) return true
        return runCatching {
            firestore.collection("matches").document(pairId).get().await().exists()
        }.getOrDefault(false)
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
        text: String,
        clientMessageId: String? = null,
        onQuotaResult: (SendMessageSecureResult) -> Unit = {}
    ): Result<Unit> {
        val clean = text.trim()
        if (clean.isBlank()) return Result.failure(IllegalArgumentException("Empty message"))
        return sendMessageInternal(
            sender = sender,
            receiverId = receiverId,
            text = clean,
            mediaUrl = null,
            type = MessageType.TEXT,
            clientMessageId = clientMessageId,
            onQuotaResult = onQuotaResult
        )
    }

    suspend fun sendImageMessage(
        sender: UserProfile,
        receiverId: String,
        imageUri: Uri,
        caption: String = "",
        clientMessageId: String? = null,
        onQuotaResult: (SendMessageSecureResult) -> Unit = {}
    ): Result<Unit> {
        val convId = canonicalPairId(sender.userId, receiverId)
        if (!hasMutualConnection(sender.userId, receiverId)) {
            return Result.failure(IllegalStateException("Connect with this member first before sending a photo."))
        }
        val uploadedUrl = (imageUploadOverride?.invoke(imageUri, convId, sender.userId)
            ?: MediaUploadHelper.uploadChatImage(
                context = context,
                imageUri = imageUri,
                conversationId = convId,
                userId = sender.userId
            )) ?: return Result.failure(IllegalStateException("Could not upload photo. Please try again."))

        return sendMessageInternal(
            sender = sender,
            receiverId = receiverId,
            text = caption.trim().ifBlank { "Sent a photo" },
            mediaUrl = uploadedUrl,
            type = MessageType.IMAGE,
            clientMessageId = clientMessageId,
            onQuotaResult = onQuotaResult
        )
    }

    private suspend fun sendMessageInternal(
        sender: UserProfile,
        receiverId: String,
        text: String,
        mediaUrl: String?,
        type: MessageType,
        clientMessageId: String? = null,
        onQuotaResult: (SendMessageSecureResult) -> Unit
    ): Result<Unit> {
        return try {
            if (!hasMutualConnection(sender.userId, receiverId)) {
                return Result.failure(IllegalStateException("Connect with this member first before sending a private message."))
            }
            val result = monetizationRepository.sendChatMessageSecure(
                targetUserId = receiverId,
                text = text,
                type = type.name,
                mediaUrl = mediaUrl,
                clientMessageId = clientMessageId
            )
            result.fold(
                onSuccess = { sendResult ->
                    onQuotaResult(sendResult)
                    Result.success(Unit)
                },
                onFailure = { err ->
                    Result.failure(err)
                }
            )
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
