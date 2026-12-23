package com.example.data.repository

import android.util.Log
import com.example.data.model.AppNotification
import com.example.data.model.Connection
import com.example.data.model.FriendRequest
import com.example.data.model.UserProfile
import com.example.data.model.canonicalPairId
import com.example.data.model.toConnectionSafe
import com.example.data.model.toFriendRequestSafe
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import java.util.UUID

interface FriendAccessBackend {
    suspend fun readGrantedViewerIds(myUid: String): Set<String>
    suspend fun updateViewerGrants(myUid: String, updates: Map<String, Any?>)
    suspend fun grantAccess(ownerUid: String, viewerUid: String)
    suspend fun revokeAccess(ownerUid: String, viewerUid: String)
}

class RtdbFriendAccessBackend(
    private val rtdbProvider: () -> FirebaseDatabase = { FirebaseDatabase.getInstance() }
) : FriendAccessBackend {

    override suspend fun readGrantedViewerIds(myUid: String): Set<String> {
        if (myUid.isBlank()) return emptySet()
        val snap = rtdbProvider().getReference("friend_access").child(myUid).get().await()
        return snap.children.mapNotNull { child ->
            val key = child.key.orEmpty()
            if (key.isNotBlank() && child.getValue(Boolean::class.java) == true) key else null
        }.toSet()
    }

    override suspend fun updateViewerGrants(myUid: String, updates: Map<String, Any?>) {
        if (myUid.isBlank() || updates.isEmpty()) return
        rtdbProvider().getReference("friend_access").child(myUid).updateChildren(updates).await()
    }

    override suspend fun grantAccess(ownerUid: String, viewerUid: String) {
        if (ownerUid.isBlank() || viewerUid.isBlank() || ownerUid == viewerUid) return
        rtdbProvider().getReference("friend_access").child(ownerUid).child(viewerUid).setValue(true).await()
    }

    override suspend fun revokeAccess(ownerUid: String, viewerUid: String) {
        if (ownerUid.isBlank() || viewerUid.isBlank() || ownerUid == viewerUid) return
        rtdbProvider().getReference("friend_access").child(ownerUid).child(viewerUid).removeValue().await()
    }
}

class FriendAccessCoordinator(
    private val backend: FriendAccessBackend
) {
    fun computeActiveFriendIds(
        myUid: String,
        connections: List<Connection>,
        blockedIds: Set<String>
    ): Set<String> {
        if (myUid.isBlank()) return emptySet()
        return connections.asSequence()
            .map { it.partnerIdFor(myUid) }
            .filter { it.isNotBlank() && it != myUid && it !in blockedIds }
            .toSet()
    }

    suspend fun syncFriendAccess(
        myUid: String,
        connections: List<Connection>,
        blockedIds: Set<String>
    ) {
        if (myUid.isBlank()) return
        val desiredIds = computeActiveFriendIds(myUid, connections, blockedIds)
        val snap = backend.readGrantedViewerIds(myUid)
        val updates = linkedMapOf<String, Any?>()
        desiredIds.forEach { friendId ->
            if (friendId !in snap) {
                updates[friendId] = true
            }
        }
        snap.forEach { existingId ->
            if (existingId !in desiredIds) {
                updates[existingId] = null
            }
        }
        if (updates.isNotEmpty()) {
            backend.updateViewerGrants(myUid, updates)
        }
    }

    suspend fun onFriendshipAccepted(acceptorUid: String, partnerUid: String) {
        if (acceptorUid.isBlank() || partnerUid.isBlank() || acceptorUid == partnerUid) return
        backend.grantAccess(acceptorUid, partnerUid)
    }

    suspend fun onConnectionRemovedOrBlocked(myUid: String, partnerUid: String) {
        if (myUid.isBlank() || partnerUid.isBlank() || myUid == partnerUid) return
        runCatching { backend.revokeAccess(myUid, partnerUid) }
        runCatching { backend.revokeAccess(partnerUid, myUid) }
    }
}

class ConnectionRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val friendAccessBackend: FriendAccessBackend = RtdbFriendAccessBackend()
) {
    companion object {
        private const val TAG = "ConnectionRepository"
    }

    private val friendAccessCoordinator = FriendAccessCoordinator(friendAccessBackend)

    fun observeIncomingRequests(uid: String): Flow<List<FriendRequest>> = callbackFlow {
        val reg = firestore.collection("friend_requests")
            .whereEqualTo("receiverId", uid)
            .whereEqualTo("status", FriendRequest.STATUS_PENDING)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w(TAG, "observeIncomingRequests error: ${error.message}")
                    return@addSnapshotListener
                }
                val list = snapshot?.documents
                    ?.mapNotNull { it.toFriendRequestSafe() }
                    ?.sortedByDescending { it.createdAt }
                    ?: emptyList()
                trySend(list)
            }
        awaitClose { reg.remove() }
    }

    fun observeSentRequests(uid: String): Flow<List<FriendRequest>> = callbackFlow {
        val reg = firestore.collection("friend_requests")
            .whereEqualTo("senderId", uid)
            .whereEqualTo("status", FriendRequest.STATUS_PENDING)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w(TAG, "observeSentRequests error: ${error.message}")
                    return@addSnapshotListener
                }
                val list = snapshot?.documents
                    ?.mapNotNull { it.toFriendRequestSafe() }
                    ?.sortedByDescending { it.createdAt }
                    ?: emptyList()
                trySend(list)
            }
        awaitClose { reg.remove() }
    }

    fun observeConnections(uid: String): Flow<List<Connection>> = callbackFlow {
        var newConnections = emptyList<Connection>()
        var legacyMatches = emptyList<Connection>()
        var connReady = false
        var legacyReady = false

        fun emitMerged() {
            if (!connReady || !legacyReady) return
            val byPair = linkedMapOf<String, Connection>()
            (newConnections + legacyMatches).forEach { conn ->
                val partnerId = conn.partnerIdFor(uid)
                if (partnerId.isNotBlank()) {
                    val key = canonicalPairId(uid, partnerId)
                    if (!byPair.containsKey(key)) {
                        byPair[key] = conn
                    }
                }
            }
            trySend(byPair.values.sortedByDescending { it.lastInteractionAt })
        }

        val connReg = firestore.collection("connections")
            .whereArrayContains("users", uid)
            .addSnapshotListener { snapshot, error ->
                connReady = true
                if (error == null) {
                    newConnections = snapshot?.documents?.mapNotNull { it.toConnectionSafe() } ?: emptyList()
                } else {
                    Log.w(TAG, "observeConnections error: ${error.message}")
                }
                emitMerged()
            }

        val legacyReg = firestore.collection("matches")
            .whereArrayContains("participantIds", uid)
            .addSnapshotListener { snapshot, error ->
                legacyReady = true
                if (error == null) {
                    legacyMatches = snapshot?.documents?.mapNotNull { doc ->
                        val data = doc.data ?: return@mapNotNull null
                        val participants = (data["participantIds"] as? List<*>)
                            ?.mapNotNull { it as? String }
                            ?: emptyList()
                        if (participants.size < 2) return@mapNotNull null
                        Connection(
                            connectionId = doc.id,
                            users = participants,
                            user1Id = participants[0],
                            user2Id = participants[1],
                            connectedAt = (data["matchedAt"] as? Number)?.toLong() ?: 0L,
                            lastInteractionAt = (data["lastMessageTime"] as? Number)?.toLong()
                                ?: (data["matchedAt"] as? Number)?.toLong()
                                ?: 0L,
                            source = "legacy_match"
                        )
                    } ?: emptyList()
                } else {
                    Log.w(TAG, "observeConnections(legacy matches) error: ${error.message}")
                }
                emitMerged()
            }

        awaitClose {
            connReg.remove()
            legacyReg.remove()
        }
    }

    suspend fun syncFriendAccess(myUid: String, connections: List<Connection>, blockedIds: Set<String>) {
        try {
            friendAccessCoordinator.syncFriendAccess(myUid, connections, blockedIds)
        } catch (e: Exception) {
            Log.w(TAG, "syncFriendAccess failed for $myUid: ${e.message}")
        }
    }

    fun observeBlockedUserIds(uid: String): Flow<Set<String>> = callbackFlow {
        val reg = firestore.collection("users")
            .document(uid)
            .collection("hiddenUsers")
            .addSnapshotListener { snapshot, _ ->
                val ids = snapshot?.documents?.map { it.id }?.toSet() ?: emptySet()
                trySend(ids)
            }
        awaitClose { reg.remove() }
    }

    suspend fun hasMutualConnection(uid1: String, uid2: String): Boolean {
        if (uid1.isBlank() || uid2.isBlank() || uid1 == uid2) return false
        val pairId = canonicalPairId(uid1, uid2)
        val hasConnection = runCatching {
            firestore.collection("connections").document(pairId).get().await().exists()
        }.getOrDefault(false)
        if (hasConnection) return true
        return runCatching {
            firestore.collection("matches").document(pairId).get().await().exists()
        }.getOrDefault(false)
    }

    suspend fun sendFriendRequest(sender: UserProfile, receiver: UserProfile, note: String = ""): Result<Unit> {
        if (sender.userId.isBlank() || receiver.userId.isBlank() || sender.userId == receiver.userId) {
            return Result.failure(IllegalArgumentException("Invalid friend request target"))
        }
        return try {
            if (hasMutualConnection(sender.userId, receiver.userId)) {
                return Result.failure(IllegalStateException("You are already connected with ${receiver.displayName}."))
            }

            val requestId = "${sender.userId}_${receiver.userId}"
            val existingOutgoing = runCatching {
                firestore.collection("friend_requests").document(requestId).get().await()
            }.getOrNull()
            if (existingOutgoing != null && existingOutgoing.exists() &&
                existingOutgoing.getString("status") == FriendRequest.STATUS_PENDING
            ) {
                return Result.failure(IllegalStateException("Connection request is already pending."))
            }

            val reverseRequestId = "${receiver.userId}_${sender.userId}"
            val existingIncoming = runCatching {
                firestore.collection("friend_requests").document(reverseRequestId).get().await()
            }.getOrNull()
            if (existingIncoming != null && existingIncoming.exists() &&
                existingIncoming.getString("status") == FriendRequest.STATUS_PENDING
            ) {
                return Result.failure(IllegalStateException("${receiver.displayName} has already sent you a request."))
            }

            val now = System.currentTimeMillis()
            val payload = mapOf(
                "requestId" to requestId,
                "senderId" to sender.userId,
                "senderName" to sender.displayName,
                "senderPhotoUrl" to sender.primaryPhotoUrl,
                "senderCity" to sender.displayLocation,
                "receiverId" to receiver.userId,
                "receiverName" to receiver.displayName,
                "receiverPhotoUrl" to receiver.primaryPhotoUrl,
                "status" to FriendRequest.STATUS_PENDING,
                "note" to note.trim(),
                "createdAt" to now,
                "updatedAt" to now
            )
            firestore.collection("friend_requests").document(requestId).set(payload).await()

            val notifId = "notif_${now}_${UUID.randomUUID().toString().take(6)}"
            firestore.collection("notifications")
                .document(receiver.userId)
                .collection("items")
                .document(notifId)
                .set(
                    mapOf(
                        "notificationId" to notifId,
                        "userId" to receiver.userId,
                        "actorId" to sender.userId,
                        "actorName" to sender.displayName,
                        "actorPhotoUrl" to sender.primaryPhotoUrl,
                        "type" to AppNotification.TYPE_FRIEND_REQUEST,
                        "title" to "${sender.displayName} sent you a friend request",
                        "body" to (note.ifBlank { "Tap to view profile and connect" }),
                        "targetId" to sender.userId,
                        "isRead" to false,
                        "createdAt" to now
                    )
                )
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "sendFriendRequest failed", e)
            Result.failure(e)
        }
    }

    suspend fun acceptFriendRequest(request: FriendRequest, currentUser: UserProfile): Result<Unit> {
        return try {
            val pairId = canonicalPairId(request.senderId, request.receiverId)
            val sortedUsers = listOf(request.senderId, request.receiverId).sorted()
            val now = System.currentTimeMillis()

            val batch = firestore.batch()
            val reqRef = firestore.collection("friend_requests").document(request.requestId)
            batch.update(
                reqRef,
                mapOf("status" to FriendRequest.STATUS_ACCEPTED, "updatedAt" to now)
            )

            val connRef = firestore.collection("connections").document(pairId)
            batch.set(
                connRef,
                mapOf(
                    "connectionId" to pairId,
                    "users" to sortedUsers,
                    "user1Id" to sortedUsers[0],
                    "user2Id" to sortedUsers[1],
                    "connectedAt" to now,
                    "lastInteractionAt" to now,
                    "source" to "friend_request"
                )
            )

            // Also delete reverse pending request if both sent simultaneously
            val reverseReqRef = firestore.collection("friend_requests")
                .document("${request.receiverId}_${request.senderId}")
            batch.delete(reverseReqRef)

            batch.commit().await()

            val myUid = currentUser.userId.ifBlank { request.receiverId }
            val partnerUid = if (request.senderId == myUid) request.receiverId else request.senderId
            try {
                friendAccessCoordinator.onFriendshipAccepted(myUid, partnerUid)
            } catch (e: Exception) {
                Log.w(TAG, "Non-fatal friend_access grant failed on accept: ${e.message}")
            }

            val notifId = "notif_${now}_${UUID.randomUUID().toString().take(6)}"
            firestore.collection("notifications")
                .document(request.senderId)
                .collection("items")
                .document(notifId)
                .set(
                    mapOf(
                        "notificationId" to notifId,
                        "userId" to request.senderId,
                        "actorId" to currentUser.userId,
                        "actorName" to currentUser.displayName,
                        "actorPhotoUrl" to currentUser.primaryPhotoUrl,
                        "type" to AppNotification.TYPE_REQUEST_ACCEPTED,
                        "title" to "${currentUser.displayName} accepted your friend request",
                        "body" to "You are now friends! Say hello in Messages.",
                        "targetId" to currentUser.userId,
                        "isRead" to false,
                        "createdAt" to now
                    )
                )
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "acceptFriendRequest failed", e)
            Result.failure(e)
        }
    }

    suspend fun declineOrCancelRequest(requestId: String): Result<Unit> {
        return try {
            firestore.collection("friend_requests").document(requestId).delete().await()
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "declineOrCancelRequest failed", e)
            Result.failure(e)
        }
    }

    suspend fun removeConnection(myUid: String, partnerUid: String): Result<Unit> {
        return try {
            val pairId = canonicalPairId(myUid, partnerUid)
            try { firestore.collection("connections").document(pairId).delete().await() } catch (_: Exception) {}
            try { firestore.collection("matches").document(pairId).delete().await() } catch (_: Exception) {}
            try { firestore.collection("friend_requests").document("${myUid}_$partnerUid").delete().await() } catch (_: Exception) {}
            try { firestore.collection("friend_requests").document("${partnerUid}_$myUid").delete().await() } catch (_: Exception) {}
            friendAccessCoordinator.onConnectionRemovedOrBlocked(myUid, partnerUid)
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun blockUser(myUid: String, targetUid: String, reason: String = "User blocked"): Result<Unit> {
        if (myUid.isBlank() || targetUid.isBlank() || myUid == targetUid) {
            return Result.failure(IllegalArgumentException("Invalid block target"))
        }
        return try {
            val now = System.currentTimeMillis()
            firestore.collection("users").document(myUid)
                .collection("hiddenUsers").document(targetUid)
                .set(mapOf("blockedAt" to now, "reason" to reason))
                .await()

            try {
                firestore.collection("blocks").document("${myUid}_$targetUid")
                    .set(
                        mapOf(
                            "blockerId" to myUid,
                            "blockedUserId" to targetUid,
                            "createdAt" to now,
                            "reason" to reason
                        )
                    )
                    .await()
            } catch (_: Exception) {}

            removeConnection(myUid, targetUid)
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "blockUser failed", e)
            Result.failure(e)
        }
    }

    suspend fun unblockUser(myUid: String, targetUid: String): Result<Unit> {
        return try {
            firestore.collection("users").document(myUid)
                .collection("hiddenUsers").document(targetUid)
                .delete()
                .await()
            try {
                firestore.collection("blocks").document("${myUid}_$targetUid").delete().await()
            } catch (_: Exception) {}
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
