package com.example.data.repository

import android.content.Context
import android.util.Log
import com.example.data.local.SparkDatabase
import com.example.data.model.UserProfile
import com.example.data.model.toUserProfileSafe
import com.example.service.SparkMessagingService
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await

class AuthRepository(
    private val context: Context,
    private val auth: FirebaseAuth = FirebaseAuth.getInstance(),
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val database: SparkDatabase = SparkDatabase.getDatabase(context)
) {
    companion object {
        private const val TAG = "AuthRepository"
    }

    val currentFirebaseUser: FirebaseUser?
        get() = auth.currentUser

    val currentUserId: String?
        get() = auth.currentUser?.uid

    fun observeAuthUser(): Flow<FirebaseUser?> = callbackFlow {
        val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
            trySend(firebaseAuth.currentUser)
        }
        auth.addAuthStateListener(listener)
        trySend(auth.currentUser)
        awaitClose { auth.removeAuthStateListener(listener) }
    }

    suspend fun signInWithGoogleIdToken(idToken: String): Result<UserProfile> {
        return try {
            val credential = GoogleAuthProvider.getCredential(idToken, null)
            val result = auth.signInWithCredential(credential).await()
            val firebaseUser = result.user
                ?: return Result.failure(IllegalStateException("Google sign-in returned no user."))
            val profile = ensureUserRecordOnSignIn(firebaseUser)
            syncFcmToken(firebaseUser.uid, firebaseUser.email.orEmpty())
            Result.success(profile)
        } catch (e: Exception) {
            Log.e(TAG, "Google sign-in failed", e)
            Result.failure(e)
        }
    }

    suspend fun ensureUserRecordOnSignIn(firebaseUser: FirebaseUser): UserProfile {
        val uid = firebaseUser.uid
        val docRef = firestore.collection("users").document(uid)
        val snapshot = docRef.get().await()
        val now = System.currentTimeMillis()

        val profile = if (snapshot.exists()) {
            val existing = snapshot.toUserProfileSafe() ?: UserProfile(userId = uid)
            try {
                docRef.set(
                    mapOf(
                        "userId" to uid,
                        "uid" to uid,
                        "lastLogin" to now,
                        "updatedAt" to now
                    ),
                    SetOptions.merge()
                ).await()
            } catch (e: Exception) {
                Log.w(TAG, "Non-fatal profile timestamp update failed: ${e.message}")
            }
            existing.copy(isOnline = false, lastLogin = now, lastSeen = 0L)
        } else {
            val googleName = firebaseUser.displayName?.trim().orEmpty()
            val googlePhoto = firebaseUser.photoUrl?.toString().orEmpty()
            val usernameSlug = googleName.lowercase()
                .replace(Regex("[^a-z0-9]"), "")
                .take(16)
                .ifBlank { "user_${uid.take(6)}" }

            val newUserMap = mutableMapOf<String, Any>(
                "userId" to uid,
                "uid" to uid,
                "name" to googleName,
                "firstName" to googleName.substringBefore(" ").ifBlank { googleName },
                "displayName" to googleName,
                "username" to usernameSlug,
                "photoUrl" to googlePhoto,
                "photoURL" to googlePhoto,
                "profileImage" to googlePhoto,
                "photoUrls" to if (googlePhoto.isNotBlank()) listOf(googlePhoto) else emptyList<String>(),
                "lookingFor" to "Friendship",
                "relationshipGoal" to "Friendship",
                "interestedIn" to "",
                "onboardingStep" to 0,
                "onboardingCompleted" to false,
                "profileCompleted" to false,
                "isProfileComplete" to false,
                "role" to "user",
                "isAdmin" to false,
                "isVerified" to false,
                "verificationStatus" to UserProfile.STATUS_NOT_SUBMITTED,
                "isBanned" to false,
                "isSuspended" to false,
                "isPremium" to false,
                "premiumStatus" to false,
                "premiumType" to "",
                "createdAt" to now,
                "lastLogin" to now,
                "updatedAt" to now
            )
            docRef.set(newUserMap, SetOptions.merge()).await()
            UserProfile(
                userId = uid,
                username = usernameSlug,
                name = googleName,
                firstName = googleName.substringBefore(" "),
                email = firebaseUser.email.orEmpty(),
                photoUrl = googlePhoto,
                profileImage = googlePhoto,
                photoUrls = if (googlePhoto.isNotBlank()) listOf(googlePhoto) else emptyList(),
                isOnline = false,
                onboardingCompleted = false,
                profileCompleted = false,
                isProfileComplete = false,
                hasExplicitIncompleteOnboarding = true,
                onboardingStep = 0,
                createdAt = now,
                lastLogin = now,
                lastSeen = 0L,
                updatedAt = now
            )
        }

        database.userProfileDao().upsertUser(profile)
        return profile
    }

    fun syncFcmToken(uid: String, email: String = "") {
        try {
            val cached = SparkMessagingService.getCachedToken(context)
            if (!cached.isNullOrBlank()) {
                writePrivateDetailsToken(uid, cached, email)
            }
            FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
                if (!token.isNullOrBlank()) {
                    val changed = token != cached
                    SparkMessagingService.saveCachedToken(context, token)
                    if (changed) {
                        writePrivateDetailsToken(uid, token, email)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to sync FCM token: ${e.message}")
        }
    }

    private fun writePrivateDetailsToken(uid: String, token: String, email: String) {
        val now = System.currentTimeMillis()
        val payload = mutableMapOf<String, Any>(
            "userId" to uid,
            "fcmToken" to token,
            "fcmTokens" to FieldValue.arrayUnion(token),
            "fcmTokenUpdatedAt" to now,
            "updatedAt" to now
        )
        if (email.isNotBlank()) {
            payload["email"] = email
        }
        firestore.collection("users")
            .document(uid)
            .collection("private")
            .document("details")
            .set(payload, SetOptions.merge())
            .addOnFailureListener { e ->
                Log.w(TAG, "Failed saving token in private/details: ${e.message}")
            }
    }

    suspend fun signOut() {
        val uid = auth.currentUser?.uid
        if (!uid.isNullOrBlank()) {
            try {
                val cachedToken = SparkMessagingService.getCachedToken(context)
                if (!cachedToken.isNullOrBlank()) {
                    val detailsRef = firestore.collection("users")
                        .document(uid)
                        .collection("private")
                        .document("details")
                    val snap = detailsRef.get().await()
                    if (snap.exists()) {
                        val updates = mutableMapOf<String, Any>(
                            "fcmTokens" to FieldValue.arrayRemove(cachedToken),
                            "updatedAt" to System.currentTimeMillis()
                        )
                        if (snap.getString("fcmToken") == cachedToken) {
                            val remainingToken = (snap.get("fcmTokens") as? List<*>)
                                ?.filterIsInstance<String>()
                                ?.firstOrNull { it != cachedToken && it.isNotBlank() }
                            updates["fcmToken"] = remainingToken ?: FieldValue.delete()
                        }
                        detailsRef.set(updates, SetOptions.merge()).await()
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Non-fatal FCM token cleanup failed during signOut: ${e.message}")
            }
            try {
                com.google.firebase.database.FirebaseDatabase.getInstance()
                    .getReference("status")
                    .child(uid)
                    .setValue(
                        mapOf(
                            "isOnline" to false,
                            "online" to false,
                            "lastSeen" to com.google.firebase.database.ServerValue.TIMESTAMP
                        )
                    )
                    .await()
            } catch (_: Exception) {}
        }
        try {
            database.userProfileDao().clearAll()
            database.postDao().clearAll()
            database.chatDao().clearAll()
        } catch (_: Exception) {}
        auth.signOut()
    }

    suspend fun deleteAccount(): Result<Unit> {
        val user = auth.currentUser
            ?: return Result.failure(IllegalStateException("No signed-in user"))
        val uid = user.uid
        return try {
            // 1. Delete user's posts
            try {
                val myPosts = firestore.collection("posts").whereEqualTo("authorId", uid).get().await()
                for (doc in myPosts.documents) {
                    doc.reference.delete().await()
                }
            } catch (_: Exception) {}

            // 2. Delete friend requests sent or received
            try {
                val sent = firestore.collection("friend_requests").whereEqualTo("senderId", uid).get().await()
                sent.documents.forEach { it.reference.delete().await() }
                val received = firestore.collection("friend_requests").whereEqualTo("receiverId", uid).get().await()
                received.documents.forEach { it.reference.delete().await() }
            } catch (_: Exception) {}

            // 3. Delete connections and legacy matches
            try {
                val conns = firestore.collection("connections").whereArrayContains("users", uid).get().await()
                conns.documents.forEach { it.reference.delete().await() }
                val legacyMatches = firestore.collection("matches").whereArrayContains("participantIds", uid).get().await()
                legacyMatches.documents.forEach { it.reference.delete().await() }
            } catch (_: Exception) {}

            // 4. Delete notifications & hiddenUsers subcollections
            try {
                val notifs = firestore.collection("notifications").document(uid).collection("items").get().await()
                notifs.documents.forEach { it.reference.delete().await() }
                val hidden = firestore.collection("users").document(uid).collection("hiddenUsers").get().await()
                hidden.documents.forEach { it.reference.delete().await() }
            } catch (_: Exception) {}

            // 5. Delete public user doc
            try {
                firestore.collection("users").document(uid).delete().await()
            } catch (_: Exception) {}

            // 6. Clear local caches
            try {
                database.userProfileDao().clearAll()
                database.postDao().clearAll()
                database.chatDao().clearAll()
            } catch (_: Exception) {}

            // 7. Delete Firebase Auth account
            user.delete().await()
            Result.success(Unit)
        } catch (e: FirebaseAuthRecentLoginRequiredException) {
            Result.failure(
                IllegalStateException("For security, please sign out and sign in with Google again before deleting your account.")
            )
        } catch (e: Exception) {
            Log.e(TAG, "Account deletion failed", e)
            Result.failure(e)
        }
    }
}
