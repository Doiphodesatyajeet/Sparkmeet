package com.example.data.repository

import android.util.Log
import com.example.data.model.AppNotification
import com.example.data.model.readEpochMillis
import com.example.data.model.readString
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await

class NotificationRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance()
) {
    companion object {
        private const val TAG = "NotificationRepository"
    }

    fun observeNotifications(uid: String): Flow<List<AppNotification>> = callbackFlow {
        val reg = firestore.collection("notifications")
            .document(uid)
            .collection("items")
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .limit(50)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w(TAG, "observeNotifications error: ${error.message}")
                    return@addSnapshotListener
                }
                val list = snapshot?.documents?.mapNotNull { doc ->
                    val data = doc.data ?: return@mapNotNull null
                    AppNotification(
                        notificationId = data.readString("notificationId").ifBlank { doc.id },
                        userId = data.readString("userId").ifBlank { uid },
                        actorId = data.readString("actorId"),
                        actorName = data.readString("actorName").ifBlank { "Matang Connect" },
                        actorPhotoUrl = data.readString("actorPhotoUrl"),
                        type = data.readString("type"),
                        title = data.readString("title"),
                        body = data.readString("body"),
                        targetId = data.readString("targetId"),
                        isRead = data["isRead"] as? Boolean ?: false,
                        createdAt = data.readEpochMillis("createdAt")
                    )
                } ?: emptyList()
                trySend(list)
            }
        awaitClose { reg.remove() }
    }

    suspend fun markAllRead(uid: String) {
        try {
            val unread = firestore.collection("notifications")
                .document(uid)
                .collection("items")
                .whereEqualTo("isRead", false)
                .get()
                .await()
            if (!unread.isEmpty) {
                val batch = firestore.batch()
                unread.documents.forEach { batch.update(it.reference, "isRead", true) }
                batch.commit().await()
            }
        } catch (e: Exception) {
            Log.w(TAG, "markAllRead error: ${e.message}")
        }
    }

    suspend fun markRead(uid: String, notificationId: String) {
        try {
            firestore.collection("notifications")
                .document(uid)
                .collection("items")
                .document(notificationId)
                .update("isRead", true)
                .await()
        } catch (_: Exception) {}
    }
}
