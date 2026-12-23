package com.example.data.repository

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.data.local.SparkDatabase
import com.example.data.model.UserPresence
import com.example.data.model.UserProfile
import com.example.data.model.readString
import com.example.data.model.sanitizedForPublicSearch
import com.example.data.model.toUserProfileSafe
import com.example.data.presence.PresenceBackend
import com.example.data.presence.PresenceSubscription
import com.example.util.MediaUploadHelper
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ServerValue
import com.google.firebase.database.ValueEventListener
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import java.util.concurrent.ConcurrentHashMap

class UserRepository(
    private val context: Context,
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val rtdb: FirebaseDatabase = FirebaseDatabase.getInstance(),
    private val database: SparkDatabase = SparkDatabase.getDatabase(context)
) {
    companion object {
        private const val TAG = "UserRepository"
    }

    fun observeUserProfile(uid: String): Flow<UserProfile?> = callbackFlow {
        val registration = firestore.collection("users").document(uid)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w(TAG, "observeUserProfile error: ${error.message}")
                    return@addSnapshotListener
                }
                val profile = snapshot?.toUserProfileSafe()
                trySend(profile)
            }
        awaitClose { registration.remove() }
    }

    suspend fun getUserProfile(uid: String): UserProfile? {
        return try {
            val cached = database.userProfileDao().getUser(uid)
            val snap = firestore.collection("users").document(uid).get().await()
            val remote = snap.toUserProfileSafe()
            if (remote != null) {
                database.userProfileDao().upsertUser(remote)
                remote
            } else {
                cached
            }
        } catch (e: Exception) {
            Log.w(TAG, "getUserProfile fallback to cache for $uid: ${e.message}")
            database.userProfileDao().getUser(uid)
        }
    }

    fun observeDiscoverUsers(currentUserId: String): Flow<List<UserProfile>> = callbackFlow {
        val registration = firestore.collection("users")
            .orderBy("updatedAt", Query.Direction.DESCENDING)
            .limit(80)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w(TAG, "observeDiscoverUsers error: ${error.message}")
                    return@addSnapshotListener
                }
                val users = snapshot?.documents
                    ?.mapNotNull { it.toUserProfileSafe() }
                    ?.filter {
                        it.userId.isNotBlank() &&
                            it.userId != currentUserId &&
                            !it.isBanned &&
                            !it.isSuspended &&
                            it.displayName != "SparkMeet Member"
                    }
                    ?: emptyList()
                trySend(users)
            }
        awaitClose { registration.remove() }
    }

    suspend fun searchUsersByExactUsernameOrId(
        rawQuery: String,
        currentUserId: String
    ): List<UserProfile> {
        val trimmed = rawQuery.trim()
        if (trimmed.isBlank()) return emptyList()

        val resultsById = linkedMapOf<String, UserProfile>()

        fun acceptCandidate(profile: UserProfile?) {
            if (profile == null) return
            if (profile.userId.isBlank() || profile.userId == currentUserId) return
            if (profile.isBanned || profile.isSuspended) return
            if (profile.displayName == "SparkMeet Member" && profile.username.isBlank()) return
            resultsById[profile.userId] = profile.sanitizedForPublicSearch()
        }

        // 1. Exact unique User ID lookup (Firestore doc ID, plus userId field fallback)
        if (!trimmed.startsWith("@") && !trimmed.contains(" ") && !trimmed.contains("/")) {
            val byDocId = runCatching {
                firestore.collection("users").document(trimmed).get().await()
                    .takeIf { it.exists() }
                    ?.toUserProfileSafe()
            }.getOrNull()
            if (byDocId != null) {
                acceptCandidate(byDocId)
            } else {
                runCatching {
                    firestore.collection("users")
                        .whereEqualTo("userId", trimmed)
                        .limit(5)
                        .get()
                        .await()
                        .documents
                        .mapNotNull { it.toUserProfileSafe() }
                }.getOrDefault(emptyList()).forEach(::acceptCandidate)
            }
        }

        // 2. Exact username / handle lookup (normalized lowercase without '@', plus exact-case legacy check)
        val rawHandle = trimmed.removePrefix("@").trim()
        val normalizedHandle = rawHandle.lowercase()
        if (normalizedHandle.isNotBlank() && !normalizedHandle.contains(" ")) {
            runCatching {
                firestore.collection("users")
                    .whereEqualTo("username", normalizedHandle)
                    .limit(10)
                    .get()
                    .await()
                    .documents
                    .mapNotNull { it.toUserProfileSafe() }
            }.getOrDefault(emptyList()).forEach(::acceptCandidate)

            if (rawHandle != normalizedHandle) {
                runCatching {
                    firestore.collection("users")
                        .whereEqualTo("username", rawHandle)
                        .limit(5)
                        .get()
                        .await()
                        .documents
                        .mapNotNull { it.toUserProfileSafe() }
                }.getOrDefault(emptyList()).forEach(::acceptCandidate)
            }
        }

        return resultsById.values.toList()
    }

    suspend fun getPrivateBirthDate(uid: String): String {
        return try {
            val snap = firestore.collection("users").document(uid)
                .collection("private").document("details")
                .get()
                .await()
            val data = snap.data
            if (data != null) {
                data.readString("birthDate")
                    .ifBlank { data.readString("birthday") }
                    .ifBlank { data.readString("dateOfBirth") }
            } else {
                database.userProfileDao().getUser(uid)?.effectiveBirthDate.orEmpty()
            }
        } catch (e: Exception) {
            Log.w(TAG, "getPrivateBirthDate fallback to cache for $uid: ${e.message}")
            database.userProfileDao().getUser(uid)?.effectiveBirthDate.orEmpty()
        }
    }

    suspend fun saveOnboardingStepProgress(
        uid: String,
        currentProfile: UserProfile,
        stepCompleted: Int,
        name: String = currentProfile.name.ifBlank { currentProfile.firstName },
        username: String = currentProfile.username,
        birthDate: String = currentProfile.effectiveBirthDate,
        gender: String = currentProfile.gender,
        interestedIn: String = currentProfile.interestedIn,
        city: String = currentProfile.city,
        country: String = currentProfile.country,
        interests: List<String> = currentProfile.allInterests,
        bio: String = currentProfile.effectiveBio,
        newPhotoUri: Uri? = null,
        clearPhoto: Boolean = false
    ): Result<UserProfile> {
        return try {
            var resolvedPhotoUrl = if (clearPhoto) "" else currentProfile.primaryPhotoUrl
            if (newPhotoUri != null) {
                val uploaded = MediaUploadHelper.uploadProfileOrPostImage(context, newPhotoUri, uid)
                if (!uploaded.isNullOrBlank()) {
                    resolvedPhotoUrl = uploaded
                } else {
                    return Result.failure(IllegalStateException("Could not upload profile photo. Please check your connection."))
                }
            }

            val cleanName = name.trim()
            val cleanUsername = username.trim().removePrefix("@").lowercase().replace(Regex("[^a-z0-9._]"), "")
                .ifBlank { cleanName.lowercase().replace(Regex("[^a-z0-9]"), "").take(16) }
            val cleanCity = city.trim()
            val cleanCountry = country.trim()
            val cleanLocation = listOf(cleanCity, cleanCountry).filter { it.isNotBlank() }.joinToString(", ")
            val cleanBio = bio.trim()
            val cleanInterests = interests.map { it.trim() }.filter { it.isNotBlank() }.distinct()
            val cleanGender = gender.trim()
            val cleanInterestedIn = interestedIn.trim()
            val cleanBirthDate = birthDate.trim()
            val computedAge = com.example.data.model.calculateAgeFromBirthDate(cleanBirthDate)
                ?: currentProfile.age.takeIf { it > 0 }
                ?: 0
            val nextStep = maxOf(currentProfile.onboardingStep, stepCompleted)
            val now = System.currentTimeMillis()

            val payload = mutableMapOf<String, Any>(
                "userId" to uid,
                "uid" to uid,
                "name" to cleanName,
                "firstName" to cleanName.substringBefore(" ").ifBlank { cleanName },
                "displayName" to cleanName,
                "username" to cleanUsername,
                "city" to cleanCity,
                "country" to cleanCountry,
                "location" to cleanLocation,
                "bio" to cleanBio,
                "aboutMe" to cleanBio,
                "interests" to cleanInterests,
                "hobbies" to cleanInterests,
                "gender" to cleanGender,
                "interestedIn" to cleanInterestedIn,
                "age" to computedAge,
                "photoUrl" to resolvedPhotoUrl,
                "photoURL" to resolvedPhotoUrl,
                "profileImage" to resolvedPhotoUrl,
                "photoUrls" to if (resolvedPhotoUrl.isNotBlank()) listOf(resolvedPhotoUrl) else emptyList<String>(),
                "onboardingStep" to nextStep,
                "onboardingCompleted" to false,
                "profileCompleted" to false,
                "isProfileComplete" to false,
                "updatedAt" to now
            )

            firestore.collection("users").document(uid)
                .set(payload, SetOptions.merge())
                .await()

            if (cleanBirthDate.isNotBlank()) {
                firestore.collection("users").document(uid)
                    .collection("private").document("details")
                    .set(
                        mapOf(
                            "userId" to uid,
                            "birthDate" to cleanBirthDate,
                            "updatedAt" to now
                        ),
                        SetOptions.merge()
                    )
                    .await()
            }

            val updatedProfile = currentProfile.copy(
                name = cleanName,
                firstName = cleanName.substringBefore(" ").ifBlank { cleanName },
                username = cleanUsername,
                city = cleanCity,
                country = cleanCountry,
                location = cleanLocation,
                bio = cleanBio,
                aboutMe = cleanBio,
                interests = cleanInterests,
                hobbies = cleanInterests,
                gender = cleanGender,
                interestedIn = cleanInterestedIn,
                birthDate = cleanBirthDate,
                birthday = cleanBirthDate,
                age = computedAge,
                photoUrl = resolvedPhotoUrl,
                profileImage = resolvedPhotoUrl,
                photoUrls = if (resolvedPhotoUrl.isNotBlank()) listOf(resolvedPhotoUrl) else emptyList(),
                onboardingStep = nextStep,
                onboardingCompleted = false,
                profileCompleted = false,
                isProfileComplete = false,
                hasExplicitIncompleteOnboarding = true,
                updatedAt = now
            )
            database.userProfileDao().upsertUser(updatedProfile)
            Result.success(updatedProfile)
        } catch (e: Exception) {
            Log.e(TAG, "saveOnboardingStepProgress failed", e)
            Result.failure(e)
        }
    }

    suspend fun saveProfile(
        uid: String,
        name: String,
        username: String,
        city: String,
        country: String,
        bio: String,
        interests: List<String>,
        occupation: String,
        education: String,
        existingPhotoUrl: String,
        newPhotoUri: Uri?,
        gender: String = "",
        birthDate: String = "",
        interestedIn: String = "",
        clearPhoto: Boolean = false
    ): Result<UserProfile> {
        return try {
            var resolvedPhotoUrl = if (clearPhoto) "" else existingPhotoUrl
            if (newPhotoUri != null) {
                val uploaded = MediaUploadHelper.uploadProfileOrPostImage(context, newPhotoUri, uid)
                if (!uploaded.isNullOrBlank()) {
                    resolvedPhotoUrl = uploaded
                } else {
                    return Result.failure(IllegalStateException("Could not upload profile photo. Please check your connection."))
                }
            }

            val cleanName = name.trim()
            val cleanUsername = username.trim().removePrefix("@").lowercase().replace(Regex("[^a-z0-9._]"), "")
                .ifBlank { cleanName.lowercase().replace(Regex("[^a-z0-9]"), "").take(16) }
            val cleanCity = city.trim()
            val cleanCountry = country.trim()
            val cleanLocation = listOf(cleanCity, cleanCountry).filter { it.isNotBlank() }.joinToString(", ")
            val cleanBio = bio.trim()
            val cleanInterests = interests.map { it.trim() }.filter { it.isNotBlank() }.distinct()
            val cleanOccupation = occupation.trim()
            val cleanEducation = education.trim()
            val cleanGender = gender.trim()
            val cleanInterestedIn = interestedIn.trim()
            val cleanBirthDate = birthDate.trim()
            val existingCached = getUserProfile(uid)
            val computedAge = com.example.data.model.calculateAgeFromBirthDate(cleanBirthDate)
                ?: existingCached?.age?.takeIf { it > 0 }
                ?: 0
            val now = System.currentTimeMillis()

            val updatePayload = mutableMapOf<String, Any>(
                "userId" to uid,
                "uid" to uid,
                "name" to cleanName,
                "firstName" to cleanName.substringBefore(" ").ifBlank { cleanName },
                "displayName" to cleanName,
                "username" to cleanUsername,
                "city" to cleanCity,
                "country" to cleanCountry,
                "location" to cleanLocation,
                "bio" to cleanBio,
                "aboutMe" to cleanBio,
                "interests" to cleanInterests,
                "hobbies" to cleanInterests,
                "occupation" to cleanOccupation,
                "education" to cleanEducation,
                "gender" to cleanGender,
                "interestedIn" to cleanInterestedIn,
                "age" to computedAge,
                "lookingFor" to (existingCached?.lookingFor?.ifBlank { "Friendship" } ?: "Friendship"),
                "relationshipGoal" to (existingCached?.relationshipGoal?.ifBlank { "Friendship" } ?: "Friendship"),
                "photoUrl" to resolvedPhotoUrl,
                "photoURL" to resolvedPhotoUrl,
                "profileImage" to resolvedPhotoUrl,
                "photoUrls" to if (resolvedPhotoUrl.isNotBlank()) listOf(resolvedPhotoUrl) else emptyList<String>(),
                "onboardingStep" to 9,
                "onboardingCompleted" to true,
                "profileCompleted" to true,
                "isProfileComplete" to true,
                "updatedAt" to now
            )

            firestore.collection("users").document(uid)
                .set(updatePayload, SetOptions.merge())
                .await()

            val privateRef = firestore.collection("users").document(uid)
                .collection("private").document("details")
            if (cleanBirthDate.isNotBlank()) {
                privateRef.set(
                    mapOf(
                        "userId" to uid,
                        "birthDate" to cleanBirthDate,
                        "updatedAt" to now
                    ),
                    SetOptions.merge()
                ).await()
            } else {
                val existingPrivate = runCatching { privateRef.get().await() }.getOrNull()
                val hadBirthDate = existingPrivate != null && existingPrivate.exists() && (
                    existingPrivate.contains("birthDate") ||
                        existingPrivate.contains("birthday") ||
                        existingPrivate.contains("dateOfBirth")
                    )
                if (hadBirthDate) {
                    privateRef.set(
                        mapOf(
                            "birthDate" to FieldValue.delete(),
                            "birthday" to FieldValue.delete(),
                            "dateOfBirth" to FieldValue.delete(),
                            "updatedAt" to now
                        ),
                        SetOptions.merge()
                    ).await()
                }
            }

            val updatedProfile = (existingCached ?: UserProfile(userId = uid)).copy(
                name = cleanName,
                firstName = cleanName.substringBefore(" "),
                username = cleanUsername,
                city = cleanCity,
                country = cleanCountry,
                location = cleanLocation,
                bio = cleanBio,
                aboutMe = cleanBio,
                interests = cleanInterests,
                hobbies = cleanInterests,
                occupation = cleanOccupation,
                education = cleanEducation,
                gender = cleanGender,
                interestedIn = cleanInterestedIn,
                birthDate = cleanBirthDate,
                birthday = cleanBirthDate,
                age = computedAge,
                photoUrl = resolvedPhotoUrl,
                profileImage = resolvedPhotoUrl,
                photoUrls = if (resolvedPhotoUrl.isNotBlank()) listOf(resolvedPhotoUrl) else emptyList(),
                onboardingStep = 9,
                onboardingCompleted = true,
                profileCompleted = true,
                isProfileComplete = true,
                hasExplicitIncompleteOnboarding = false,
                updatedAt = now
            )
            database.userProfileDao().upsertUser(updatedProfile)
            Result.success(updatedProfile)
        } catch (e: Exception) {
            Log.e(TAG, "saveProfile failed", e)
            Result.failure(e)
        }
    }

    fun createPresenceBackend(): PresenceBackend = object : PresenceBackend {
        override fun observeConnectionState(onConnectedChanged: (Boolean) -> Unit): PresenceSubscription {
            return try {
                val connectedRef = rtdb.getReference(".info/connected")
                val listener = object : ValueEventListener {
                    override fun onDataChange(snapshot: DataSnapshot) {
                        onConnectedChanged(snapshot.getValue(Boolean::class.java) == true)
                    }

                    override fun onCancelled(error: DatabaseError) {
                        Log.w(TAG, ".info/connected listener cancelled: ${error.message}")
                        onConnectedChanged(false)
                    }
                }
                connectedRef.addValueEventListener(listener)
                PresenceSubscription { connectedRef.removeEventListener(listener) }
            } catch (e: Exception) {
                Log.w(TAG, "Failed observing .info/connected: ${e.message}")
                PresenceSubscription { }
            }
        }

        override fun observeRemotePresence(uid: String, onPresenceChanged: (UserPresence) -> Unit): PresenceSubscription {
            if (uid.isBlank()) return PresenceSubscription { }
            return try {
                val statusRef = rtdb.getReference("status").child(uid)
                val listener = object : ValueEventListener {
                    override fun onDataChange(snapshot: DataSnapshot) {
                        onPresenceChanged(snapshot.toUserPresence())
                    }

                    override fun onCancelled(error: DatabaseError) {
                        Log.w(TAG, "Self presence listener cancelled for $uid: ${error.message}")
                    }
                }
                statusRef.addValueEventListener(listener)
                PresenceSubscription { statusRef.removeEventListener(listener) }
            } catch (e: Exception) {
                Log.w(TAG, "Failed observing self presence for $uid: ${e.message}")
                PresenceSubscription { }
            }
        }

        override fun armOnDisconnectOffline(uid: String) {
            if (uid.isBlank()) return
            try {
                rtdb.getReference("status")
                    .child(uid)
                    .onDisconnect()
                    .setValue(rtdbPresencePayload(online = false))
                    .addOnFailureListener { e ->
                        Log.w(TAG, "Failed arming onDisconnect for $uid: ${e.message}")
                    }
            } catch (e: Exception) {
                Log.w(TAG, "armOnDisconnectOffline error: ${e.message}")
            }
        }

        override fun cancelOnDisconnect(uid: String) {
            if (uid.isBlank()) return
            try {
                rtdb.getReference("status").child(uid).onDisconnect().cancel()
            } catch (_: Exception) {}
        }

        override fun writeOnline(uid: String, onComplete: ((Boolean) -> Unit)?) {
            writePresenceStatus(uid = uid, online = true, onComplete = onComplete)
        }

        override fun writeOffline(uid: String, onComplete: ((Boolean) -> Unit)?) {
            writePresenceStatus(uid = uid, online = false, onComplete = onComplete)
        }
    }

    fun setPresenceOnline(uid: String, online: Boolean) {
        if (uid.isBlank()) return
        if (online) {
            try {
                rtdb.getReference("status").child(uid).onDisconnect().setValue(rtdbPresencePayload(online = false))
            } catch (_: Exception) {}
        }
        writePresenceStatus(uid = uid, online = online, onComplete = null)
    }

    private fun writePresenceStatus(
        uid: String,
        online: Boolean,
        onComplete: ((Boolean) -> Unit)?
    ) {
        if (uid.isBlank()) {
            onComplete?.invoke(false)
            return
        }
        try {
            rtdb.getReference("status").child(uid)
                .setValue(rtdbPresencePayload(online = online))
                .addOnCompleteListener { task ->
                    if (!task.isSuccessful) {
                        Log.w(TAG, "RTDB presence write($online) failed for $uid: ${task.exception?.message}")
                    }
                    onComplete?.invoke(task.isSuccessful)
                }
        } catch (e: Exception) {
            Log.w(TAG, "RTDB presence write($online) threw for $uid: ${e.message}")
            onComplete?.invoke(false)
        }
    }

    private fun rtdbPresencePayload(online: Boolean): Map<String, Any> = mapOf(
        "isOnline" to online,
        "online" to online,
        "lastSeen" to ServerValue.TIMESTAMP
    )

    private fun DataSnapshot.toUserPresence(): UserPresence {
        val online = child("online").getValue(Boolean::class.java)
            ?: child("isOnline").getValue(Boolean::class.java)
            ?: false
        val lastSeen = child("lastSeen").getValue(Long::class.java) ?: 0L
        return UserPresence(isOnline = online, lastSeen = lastSeen)
    }

    fun observeUserPresence(uid: String): Flow<UserPresence> = callbackFlow {
        if (uid.isBlank()) {
            trySend(UserPresence())
            awaitClose {}
            return@callbackFlow
        }
        val ref = rtdb.getReference("status").child(uid)
        val listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                trySend(snapshot.toUserPresence())
            }

            override fun onCancelled(error: DatabaseError) {
                Log.w(TAG, "observeUserPresence cancelled for $uid: ${error.message}")
                trySend(UserPresence())
            }
        }
        ref.addValueEventListener(listener)
        awaitClose { ref.removeEventListener(listener) }
    }

    fun observeUsersPresence(uids: List<String>): Flow<Map<String, UserPresence>> = callbackFlow {
        val cleanUids = uids.filter { it.isNotBlank() }.distinct().take(60)
        if (cleanUids.isEmpty()) {
            trySend(emptyMap())
            awaitClose {}
            return@callbackFlow
        }
        val state = ConcurrentHashMap<String, UserPresence>()
        val listeners = mutableListOf<Pair<DatabaseReference, ValueEventListener>>()
        cleanUids.forEach { targetUid ->
            val ref = rtdb.getReference("status").child(targetUid)
            val listener = object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    state[targetUid] = snapshot.toUserPresence()
                    trySend(state.toMap())
                }

                override fun onCancelled(error: DatabaseError) {
                    Log.w(TAG, "observeUsersPresence cancelled for $targetUid: ${error.message}")
                    state[targetUid] = UserPresence()
                    trySend(state.toMap())
                }
            }
            ref.addValueEventListener(listener)
            listeners.add(ref to listener)
        }
        trySend(state.toMap())
        awaitClose {
            listeners.forEach { (ref, listener) -> ref.removeEventListener(listener) }
        }
    }
}
