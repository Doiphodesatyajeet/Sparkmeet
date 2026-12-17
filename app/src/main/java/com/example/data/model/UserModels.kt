package com.example.data.model

import androidx.annotation.Keep
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.IgnoreExtraProperties
import java.util.Date

@Keep
@IgnoreExtraProperties
@Entity(tableName = "user_profiles")
data class UserProfile(
    @PrimaryKey
    val userId: String = "",
    val username: String = "",
    val name: String = "",
    val firstName: String = "",
    val email: String = "",
    val photoUrl: String = "",
    val profileImage: String = "",
    val photoUrls: List<String> = emptyList(),
    val bio: String = "",
    val aboutMe: String = "",
    val city: String = "",
    val country: String = "",
    val location: String = "",
    val interests: List<String> = emptyList(),
    val hobbies: List<String> = emptyList(),
    val languages: List<String> = emptyList(),
    val occupation: String = "",
    val education: String = "",
    val lookingFor: String = "Friendship",
    val relationshipGoal: String = "Friendship",
    val gender: String = "",
    val birthDate: String = "",
    val birthday: String = "",
    val age: Int = 0,
    val isVerified: Boolean = false,
    val isOnline: Boolean = false,
    val isPremium: Boolean = false,
    val isAdmin: Boolean = false,
    val role: String = "user",
    val isBanned: Boolean = false,
    val isSuspended: Boolean = false,
    val verificationStatus: String = STATUS_NOT_SUBMITTED,
    val onboardingCompleted: Boolean = false,
    val profileCompleted: Boolean = false,
    val isProfileComplete: Boolean = false,
    val hasExplicitIncompleteOnboarding: Boolean = false,
    val connectionsCount: Int = 0,
    val postsCount: Int = 0,
    val createdAt: Long = 0L,
    val lastLogin: Long = 0L,
    val lastSeen: Long = 0L,
    val updatedAt: Long = 0L,
    val spotlightUntil: Long = 0L
) {
    val displayName: String
        get() = name.ifBlank { firstName }.ifBlank { username }.ifBlank { "Matang Connect Member" }

    val primaryPhotoUrl: String
        get() = photoUrl.ifBlank { profileImage }.ifBlank { photoUrls.firstOrNull().orEmpty() }

    val displayHandle: String
        get() = if (username.isNotBlank()) {
            "@${username.removePrefix("@")}"
        } else {
            "@${displayName.lowercase().replace(Regex("[^a-z0-9]"), "").take(14).ifBlank { "spark" }}"
        }

    val displayLocation: String
        get() = when {
            city.isNotBlank() && country.isNotBlank() -> "$city, $country"
            city.isNotBlank() -> city
            location.isNotBlank() -> location
            else -> ""
        }

    val effectiveBio: String
        get() = bio.ifBlank { aboutMe }

    val effectiveBirthDate: String
        get() = birthDate.ifBlank { birthday }

    val allInterests: List<String>
        get() = (interests + hobbies).map { it.trim() }.filter { it.isNotBlank() }.distinct()

    val isFullyCompleted: Boolean
        get() {
            if (hasExplicitIncompleteOnboarding) return false
            if (onboardingCompleted || profileCompleted || isProfileComplete) return true
            return evaluateSocialOnboardingCompletion(
                explicitCompleteFlag = false,
                explicitIncompleteFlag = hasExplicitIncompleteOnboarding,
                name = name,
                firstName = firstName,
                city = city,
                country = country,
                location = location,
                bio = effectiveBio,
                interests = allInterests
            ).isCompleted
        }

    val isApprovedForCommunication: Boolean
        get() = !isBanned && !isSuspended

    companion object {
        const val STATUS_NOT_SUBMITTED = "not_submitted"
        const val STATUS_PENDING = "pending"
        const val STATUS_NEEDS_RESUBMISSION = "needs_resubmission"
        const val STATUS_REJECTED = "rejected"
        const val STATUS_APPROVED = "approved"
    }
}

data class OnboardingCompletionEvaluation(
    val isCompleted: Boolean,
    val hasExplicitIncompleteFlag: Boolean
)

fun isPlaceholderSparkName(rawName: String): Boolean {
    val normalized = rawName.trim().lowercase()
    return normalized.isBlank() ||
        normalized == "spark user" ||
        normalized == "sparkmeet member" ||
        normalized == "matang connect member" ||
        normalized == "user" ||
        normalized == "guest"
}

/**
 * Evaluates whether a Firestore or in-memory profile has completed social onboarding.
 * Backward-compatible with legacy production profiles while never treating stub presence
 * records or placeholder names as completed.
 */
fun evaluateSocialOnboardingCompletion(
    explicitCompleteFlag: Boolean,
    explicitIncompleteFlag: Boolean,
    name: String,
    firstName: String,
    city: String,
    country: String,
    location: String,
    bio: String,
    interests: List<String>
): OnboardingCompletionEvaluation {
    if (explicitIncompleteFlag) {
        return OnboardingCompletionEvaluation(
            isCompleted = false,
            hasExplicitIncompleteFlag = true
        )
    }
    if (explicitCompleteFlag) {
        return OnboardingCompletionEvaluation(
            isCompleted = true,
            hasExplicitIncompleteFlag = false
        )
    }
    val effectiveName = name.ifBlank { firstName }.trim()
    val hasRealName = !isPlaceholderSparkName(effectiveName)
    val hasLocation = city.isNotBlank() || country.isNotBlank() || location.isNotBlank()
    val hasSocialIdentity = bio.isNotBlank() || interests.isNotEmpty()
    val completed = hasRealName && hasLocation && hasSocialIdentity
    return OnboardingCompletionEvaluation(
        isCompleted = completed,
        hasExplicitIncompleteFlag = false
    )
}

fun DocumentSnapshot.toUserProfileSafe(): UserProfile? {
    val data = data ?: return null
    val uid = getString("userId")?.takeIf { it.isNotBlank() } ?: id
    val name = data.readString("name")
    val firstName = data.readString("firstName")
    val username = data.readString("username")
    val email = data.readString("email")
    val photoUrl = data.readString("photoUrl")
    val profileImage = data.readString("profileImage")
    val photoUrls = data.readStringList("photoUrls")
    val bio = data.readString("bio")
    val aboutMe = data.readString("aboutMe")
    val city = data.readString("city")
    val country = data.readString("country")
    val location = data.readString("location")
    val interests = data.readStringList("interests")
    val hobbies = data.readStringList("hobbies")
    val languages = data.readStringList("languages")

    val explicitOnboarding = data["onboardingCompleted"] as? Boolean
    val explicitProfileCompleted = data["profileCompleted"] as? Boolean
    val explicitIsProfileComplete = data["isProfileComplete"] as? Boolean
    val explicitIncomplete = (explicitOnboarding == false) &&
        (explicitProfileCompleted != true) &&
        (explicitIsProfileComplete != true)
    val explicitComplete = (explicitOnboarding == true) ||
        (explicitProfileCompleted == true) ||
        (explicitIsProfileComplete == true)

    val eval = evaluateSocialOnboardingCompletion(
        explicitCompleteFlag = explicitComplete,
        explicitIncompleteFlag = explicitIncomplete,
        name = name,
        firstName = firstName,
        city = city,
        country = country,
        location = location,
        bio = bio.ifBlank { aboutMe },
        interests = (interests + hobbies).distinct()
    )

    return UserProfile(
        userId = uid,
        username = username,
        name = name,
        firstName = firstName,
        email = email,
        photoUrl = photoUrl.ifBlank { profileImage }.ifBlank { photoUrls.firstOrNull().orEmpty() },
        profileImage = profileImage,
        photoUrls = photoUrls,
        bio = bio,
        aboutMe = aboutMe,
        city = city,
        country = country,
        location = location,
        interests = interests,
        hobbies = hobbies,
        languages = languages,
        occupation = data.readString("occupation"),
        education = data.readString("education"),
        lookingFor = data.readString("lookingFor").ifBlank { "Friendship" },
        relationshipGoal = data.readString("relationshipGoal").ifBlank { "Friendship" },
        gender = data.readString("gender"),
        birthDate = data.readString("birthDate"),
        birthday = data.readString("birthday"),
        age = data.readInt("age"),
        isVerified = data["isVerified"] as? Boolean ?: false,
        isOnline = false,
        isPremium = data["isPremium"] as? Boolean ?: false,
        isAdmin = data["isAdmin"] as? Boolean ?: false,
        role = data.readString("role").ifBlank { "user" },
        isBanned = data["isBanned"] as? Boolean ?: false,
        isSuspended = data["isSuspended"] as? Boolean ?: false,
        verificationStatus = data.readString("verificationStatus").ifBlank { UserProfile.STATUS_NOT_SUBMITTED },
        onboardingCompleted = eval.isCompleted,
        profileCompleted = eval.isCompleted,
        isProfileComplete = eval.isCompleted,
        hasExplicitIncompleteOnboarding = eval.hasExplicitIncompleteFlag,
        connectionsCount = data.readInt("connectionsCount"),
        postsCount = data.readInt("postsCount"),
        createdAt = data.readEpochMillis("createdAt"),
        lastLogin = data.readEpochMillis("lastLogin"),
        lastSeen = 0L,
        updatedAt = data.readEpochMillis("updatedAt"),
        spotlightUntil = data.readEpochMillis("spotlightUntil")
    )
}

internal fun Map<String, Any?>.readString(key: String): String =
    (this[key] as? String)?.trim().orEmpty()

internal fun Map<String, Any?>.readInt(key: String, default: Int = 0): Int =
    when (val v = this[key]) {
        is Number -> v.toInt()
        is String -> v.toIntOrNull() ?: default
        else -> default
    }

internal fun Map<String, Any?>.readEpochMillis(key: String, default: Long = 0L): Long =
    when (val v = this[key]) {
        is Number -> v.toLong()
        is Timestamp -> v.toDate().time
        is Date -> v.time
        else -> default
    }

internal fun Map<String, Any?>.readStringList(key: String): List<String> =
    (this[key] as? List<*>)?.mapNotNull { it as? String }?.filter { it.isNotBlank() } ?: emptyList()

val SOCIAL_INTEREST_OPTIONS = listOf(
    "Photography", "Music", "Travel", "Tech", "Coffee", "Fitness",
    "Books", "Gaming", "Art & Design", "Movies", "Foodie", "Nature",
    "Podcasts", "Startups", "Volunteering", "Sports",
    "Education", "Social Work", "Culture"
)

val PROFESSION_OPTIONS = listOf(
    "Student",
    "Business Owner",
    "Farmer",
    "Government Employee",
    "Private Job",
    "Teacher",
    "Doctor",
    "Engineer",
    "Self Employed",
    "Other"
)

val EDUCATION_OPTIONS = listOf(
    "10th",
    "12th",
    "Diploma",
    "Graduate",
    "Postgraduate",
    "Other",
    "Prefer not to say"
)

val GENDER_OPTIONS = listOf(
    "Male",
    "Female",
    "Other",
    "Prefer not to say"
)

