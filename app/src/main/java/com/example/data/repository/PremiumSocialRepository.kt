package com.example.data.repository

import android.util.Log
import com.example.data.model.ProfileLike
import com.example.data.model.ProfileVisitor
import com.example.data.model.UserProfile
import com.example.data.model.readEpochMillis
import com.example.data.model.readString
import com.example.data.model.toUserProfileSafe
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure privacy, self-view, cooldown deduplication, and moderation filters for
 * SparkMeet Premium social signals (Profile Visitors & Who Liked Me).
 */
object PremiumSocialPrivacyFilter {
    const val DEFAULT_VISIT_COOLDOWN_MS = 30 * 60 * 1000L

    fun shouldRecordVisit(
        visitorUid: String,
        targetUid: String,
        blockedIds: Set<String>,
        lastRecordedVisitMs: Long?,
        nowMs: Long,
        cooldownMs: Long = DEFAULT_VISIT_COOLDOWN_MS
    ): Boolean {
        if (visitorUid.isBlank() || targetUid.isBlank()) return false
        if (visitorUid == targetUid) return false
        if (targetUid in blockedIds) return false
        if (lastRecordedVisitMs != null && (nowMs - lastRecordedVisitMs) in 0L until cooldownMs) {
            return false
        }
        return true
    }

    fun sanitizePublicPhotoUrl(url: String): String {
        val trimmed = url.trim()
        return if (trimmed.startsWith("https://", ignoreCase = true)) trimmed else ""
    }

    fun filterVisitors(
        visitors: List<ProfileVisitor>,
        myUid: String,
        blockedIds: Set<String>,
        publicProfilesById: Map<String, UserProfile?>
    ): List<ProfileVisitor> {
        return visitors
            .asSequence()
            .filter { it.visitorId.isNotBlank() && it.visitorId != myUid }
            .filter { it.visitorId !in blockedIds }
            .mapNotNull { record ->
                val profile = publicProfilesById[record.visitorId]
                if (publicProfilesById.containsKey(record.visitorId)) {
                    if (profile == null || profile.isBanned || profile.isSuspended) {
                        null
                    } else {
                        record.copy(
                            visitorName = profile.displayName,
                            visitorUsername = profile.username.ifBlank { record.visitorUsername },
                            visitorPhotoUrl = sanitizePublicPhotoUrl(
                                profile.primaryPhotoUrl.ifBlank { record.visitorPhotoUrl }
                            )
                        )
                    }
                } else {
                    record.copy(
                        visitorPhotoUrl = sanitizePublicPhotoUrl(record.visitorPhotoUrl)
                    )
                }
            }
            .distinctBy { it.visitorId }
            .sortedByDescending { it.visitedAt }
            .toList()
    }

    fun filterProfileLikes(
        likes: List<ProfileLike>,
        myUid: String,
        blockedIds: Set<String>,
        publicProfilesById: Map<String, UserProfile?>
    ): List<ProfileLike> {
        return likes
            .asSequence()
            .filter { it.likerId.isNotBlank() && it.likerId != myUid }
            .filter { it.likerId !in blockedIds }
            .mapNotNull { record ->
                val profile = publicProfilesById[record.likerId]
                if (publicProfilesById.containsKey(record.likerId)) {
                    if (profile == null || profile.isBanned || profile.isSuspended) {
                        null
                    } else {
                        record.copy(
                            likerName = profile.displayName,
                            likerUsername = profile.username.ifBlank { record.likerUsername },
                            likerPhotoUrl = sanitizePublicPhotoUrl(
                                profile.primaryPhotoUrl.ifBlank { record.likerPhotoUrl }
                            ),
                            likerCity = profile.displayLocation.ifBlank { record.likerCity }
                        )
                    }
                } else {
                    record.copy(
                        likerPhotoUrl = sanitizePublicPhotoUrl(record.likerPhotoUrl)
                    )
                }
            }
            .distinctBy { it.likerId }
            .sortedByDescending { it.createdAt }
            .toList()
    }
}

/**
 * Handles Profile Visitors and Who Liked Me data under `/users/{uid}/profile_visitors`,
 * `/users/{uid}/profile_likes`, and `/users/{uid}/sent_profile_likes`.
 *
 * Never queries incoming visitor/like lists unless `isActivePremium == true`.
 * Never reads or writes email, phone, birthDate, FCM token, or private/details fields.
 */
class PremiumSocialRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance()
) {
    companion object {
        private const val TAG = "PremiumSocialRepo"
        private const val PAGE_LIMIT = 60L
    }

    private val recentVisitCache = ConcurrentHashMap<String, Long>()

    suspend fun recordProfileVisit(
        visitor: UserProfile,
        target: UserProfile,
        blockedIds: Set<String>
    ) {
        val now = System.currentTimeMillis()
        val cacheKey = "${visitor.userId}->${target.userId}"
        val lastLocalMs = recentVisitCache[cacheKey]
        if (!PremiumSocialPrivacyFilter.shouldRecordVisit(
                visitorUid = visitor.userId,
                targetUid = target.userId,
                blockedIds = blockedIds,
                lastRecordedVisitMs = lastLocalMs,
                nowMs = now
            )
        ) {
            return
        }
        if (visitor.isBanned || visitor.isSuspended || target.isBanned || target.isSuspended) {
            return
        }

        try {
            val visitorDocRef = firestore.collection("users")
                .document(target.userId)
                .collection("profile_visitors")
                .document(visitor.userId)

            val existing = runCatching { visitorDocRef.get().await() }.getOrNull()
            val lastRemoteMs = existing?.data?.readEpochMillis("visitedAt") ?: 0L
            if (!PremiumSocialPrivacyFilter.shouldRecordVisit(
                    visitorUid = visitor.userId,
                    targetUid = target.userId,
                    blockedIds = blockedIds,
                    lastRecordedVisitMs = lastRemoteMs.takeIf { it > 0L },
                    nowMs = now
                )
            ) {
                recentVisitCache[cacheKey] = lastRemoteMs
                return
            }

            // Strictly public visitor metadata only — never write private fields.
            val payload = hashMapOf(
                "visitorId" to visitor.userId,
                "targetUserId" to target.userId,
                "visitorName" to visitor.displayName.take(80),
                "visitorUsername" to visitor.username.removePrefix("@").take(40),
                "visitorPhotoUrl" to PremiumSocialPrivacyFilter.sanitizePublicPhotoUrl(visitor.primaryPhotoUrl),
                "visitedAt" to now,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            visitorDocRef.set(payload, SetOptions.merge()).await()
            recentVisitCache[cacheKey] = now
        } catch (e: Exception) {
            Log.w(TAG, "recordProfileVisit skipped/failed cleanly: ${e.message}")
        }
    }

    fun observeProfileVisitors(
        myUid: String,
        isActivePremium: Boolean,
        blockedIds: Set<String>
    ): Flow<List<ProfileVisitor>> {
        if (myUid.isBlank() || !isActivePremium) return flowOf(emptyList())
        return callbackFlow {
            var registration: ListenerRegistration? = null
            var retryJob: Job? = null
            var retryCount = 0

            fun attach() {
                if (!isActive) return
                registration?.remove()
                registration = firestore.collection("users")
                    .document(myUid)
                    .collection("profile_visitors")
                    .orderBy("visitedAt", Query.Direction.DESCENDING)
                    .limit(PAGE_LIMIT)
                    .addSnapshotListener { snapshot, error ->
                        if (error != null) {
                            val code = (error as? FirebaseFirestoreException)?.code
                            val isTransient =
                                code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                                    code == FirebaseFirestoreException.Code.UNAVAILABLE
                            if (isTransient && retryCount < 2) {
                                retryCount += 1
                                Log.w(TAG, "observeProfileVisitors transient error ($code), retrying #$retryCount")
                                registration?.remove()
                                registration = null
                                retryJob?.cancel()
                                retryJob = launch {
                                    delay(1200L)
                                    attach()
                                }
                                return@addSnapshotListener
                            }
                            Log.w(TAG, "observeProfileVisitors error: ${error.message}")
                            trySend(emptyList())
                            return@addSnapshotListener
                        }
                        retryCount = 0
                        val raw = snapshot?.documents?.mapNotNull { doc ->
                            val data = doc.data ?: return@mapNotNull null
                            ProfileVisitor(
                                visitorId = data.readString("visitorId").ifBlank { doc.id },
                                targetUserId = data.readString("targetUserId").ifBlank { myUid },
                                visitorName = data.readString("visitorName"),
                                visitorUsername = data.readString("visitorUsername"),
                                visitorPhotoUrl = data.readString("visitorPhotoUrl"),
                                visitedAt = data.readEpochMillis("visitedAt")
                            )
                        } ?: emptyList()

                        launch {
                            val profiles = fetchPublicProfiles(raw.map { it.visitorId })
                            trySend(
                                PremiumSocialPrivacyFilter.filterVisitors(
                                    visitors = raw,
                                    myUid = myUid,
                                    blockedIds = blockedIds,
                                    publicProfilesById = profiles
                                )
                            )
                        }
                    }
            }

            attach()
            awaitClose {
                retryJob?.cancel()
                registration?.remove()
            }
        }
    }

    fun observeIncomingProfileLikes(
        myUid: String,
        isActivePremium: Boolean,
        blockedIds: Set<String>
    ): Flow<List<ProfileLike>> {
        if (myUid.isBlank() || !isActivePremium) return flowOf(emptyList())
        return callbackFlow {
            var registration: ListenerRegistration? = null
            var retryJob: Job? = null
            var retryCount = 0

            fun attach() {
                if (!isActive) return
                registration?.remove()
                registration = firestore.collection("users")
                    .document(myUid)
                    .collection("profile_likes")
                    .orderBy("createdAt", Query.Direction.DESCENDING)
                    .limit(PAGE_LIMIT)
                    .addSnapshotListener { snapshot, error ->
                        if (error != null) {
                            val code = (error as? FirebaseFirestoreException)?.code
                            val isTransient =
                                code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                                    code == FirebaseFirestoreException.Code.UNAVAILABLE
                            if (isTransient && retryCount < 2) {
                                retryCount += 1
                                Log.w(TAG, "observeIncomingProfileLikes transient error ($code), retrying #$retryCount")
                                registration?.remove()
                                registration = null
                                retryJob?.cancel()
                                retryJob = launch {
                                    delay(1200L)
                                    attach()
                                }
                                return@addSnapshotListener
                            }
                            Log.w(TAG, "observeIncomingProfileLikes error: ${error.message}")
                            trySend(emptyList())
                            return@addSnapshotListener
                        }
                        retryCount = 0
                        val raw = snapshot?.documents?.mapNotNull { doc ->
                            val data = doc.data ?: return@mapNotNull null
                            ProfileLike(
                                likerId = data.readString("likerId").ifBlank { doc.id },
                                targetUserId = data.readString("targetUserId").ifBlank { myUid },
                                likerName = data.readString("likerName"),
                                likerUsername = data.readString("likerUsername"),
                                likerPhotoUrl = data.readString("likerPhotoUrl"),
                                likerCity = data.readString("likerCity"),
                                createdAt = data.readEpochMillis("createdAt")
                            )
                        } ?: emptyList()

                        launch {
                            val profiles = fetchPublicProfiles(raw.map { it.likerId })
                            trySend(
                                PremiumSocialPrivacyFilter.filterProfileLikes(
                                    likes = raw,
                                    myUid = myUid,
                                    blockedIds = blockedIds,
                                    publicProfilesById = profiles
                                )
                            )
                        }
                    }
            }

            attach()
            awaitClose {
                retryJob?.cancel()
                registration?.remove()
            }
        }
    }

    fun observeSentProfileLikeIds(myUid: String): Flow<Set<String>> {
        if (myUid.isBlank()) return flowOf(emptySet())
        return callbackFlow {
            val registration = firestore.collection("users")
                .document(myUid)
                .collection("sent_profile_likes")
                .addSnapshotListener { snapshot, error ->
                    if (error != null) {
                        Log.w(TAG, "observeSentProfileLikeIds error: ${error.message}")
                        trySend(emptySet())
                        return@addSnapshotListener
                    }
                    val ids = snapshot?.documents?.mapNotNull { doc ->
                        doc.getString("targetUserId")?.takeIf { it.isNotBlank() } ?: doc.id
                    }?.toSet() ?: emptySet()
                    trySend(ids)
                }
            awaitClose { registration.remove() }
        }
    }

    /**
     * Deletes an existing profile like (`profile_likes` + `sent_profile_likes`).
     * Creating profile likes is performed exclusively server-side inside `performSwipeAction`
     * so clients can never bypass daily swipe quotas.
     */
    suspend fun unlikeProfile(
        currentUserId: String,
        targetUserId: String
    ): Result<Unit> {
        val cleanCurrent = currentUserId.trim()
        val cleanTarget = targetUserId.trim()
        if (cleanCurrent.isBlank() || cleanTarget.isBlank() || cleanCurrent == cleanTarget) {
            return Result.failure(IllegalArgumentException("Invalid user ID."))
        }
        return try {
            val incomingLikeRef = firestore.collection("users")
                .document(cleanTarget)
                .collection("profile_likes")
                .document(cleanCurrent)
            val sentLikeRef = firestore.collection("users")
                .document(cleanCurrent)
                .collection("sent_profile_likes")
                .document(cleanTarget)

            val batch = firestore.batch()
            batch.delete(incomingLikeRef)
            batch.delete(sentLikeRef)
            batch.commit().await()
            Result.success(Unit)
        } catch (e: Exception) {
            Log.w(TAG, "unlikeProfile failed: ${e.message}")
            Result.failure(e)
        }
    }

    private suspend fun fetchPublicProfiles(uids: List<String>): Map<String, UserProfile?> {
        val result = mutableMapOf<String, UserProfile?>()
        for (uid in uids.filter { it.isNotBlank() }.distinct().take(60)) {
            val snap = runCatching {
                firestore.collection("users").document(uid).get().await()
            }.getOrNull()
            result[uid] = if (snap != null && snap.exists()) snap.toUserProfileSafe() else null
        }
        return result
    }
}
