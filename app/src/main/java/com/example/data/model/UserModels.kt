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
    val interestedIn: String = "",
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
    val onboardingStep: Int = 0,
    val connectionsCount: Int = 0,
    val postsCount: Int = 0,
    val createdAt: Long = 0L,
    val lastLogin: Long = 0L,
    val lastSeen: Long = 0L,
    val updatedAt: Long = 0L,
    val spotlightUntil: Long = 0L,
    val premiumStatus: Boolean = false,
    val premiumType: String = ""
) {
    val effectiveAge: Int?
        get() = calculateAgeFromBirthDate(effectiveBirthDate) ?: age.takeIf { it > 0 }

    val displayName: String
        get() = name.ifBlank { firstName }.ifBlank { username }.ifBlank { "SparkMeet Member" }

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
        interestedIn = data.readString("interestedIn"),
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
        onboardingStep = data.readInt("onboardingStep"),
        connectionsCount = data.readInt("connectionsCount"),
        postsCount = data.readInt("postsCount"),
        createdAt = data.readEpochMillis("createdAt"),
        lastLogin = data.readEpochMillis("lastLogin"),
        lastSeen = 0L,
        updatedAt = data.readEpochMillis("updatedAt"),
        spotlightUntil = data.readEpochMillis("spotlightUntil"),
        premiumStatus = data["premiumStatus"] as? Boolean ?: false,
        premiumType = data.readString("premiumType")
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

val DATING_PREFERENCE_OPTIONS = listOf(
    "Men",
    "Women",
    "Everyone"
)

const val MIN_ONBOARDING_INTERESTS = 3

enum class OnboardingStep(val stepNumber: Int, val label: String) {
    NAME(1, "Name"),
    BIRTH_DATE(2, "Birthday"),
    GENDER(3, "Gender"),
    DATING_PREFERENCE(4, "Preferences"),
    LOCATION(5, "Location"),
    INTERESTS(6, "Interests"),
    BIO(7, "About You"),
    PHOTO(8, "Photo"),
    PREVIEW(9, "Preview")
}

fun calculateAgeFromBirthDate(
    rawBirthDate: String,
    referenceTimeMs: Long = System.currentTimeMillis()
): Int? {
    val clean = rawBirthDate.trim()
    val match = Regex("""^(\d{4})-(\d{2})-(\d{2})$""").matchEntire(clean) ?: return null
    val year = match.groupValues[1].toIntOrNull() ?: return null
    val month = match.groupValues[2].toIntOrNull() ?: return null
    val day = match.groupValues[3].toIntOrNull() ?: return null
    if (month !in 1..12 || day !in 1..31 || year < 1900) return null

    val dobCal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
        isLenient = false
        clear()
        set(year, month - 1, day, 0, 0, 0)
    }
    val validDob = runCatching {
        dobCal.timeInMillis
        dobCal.get(java.util.Calendar.YEAR) == year &&
            dobCal.get(java.util.Calendar.MONTH) == (month - 1) &&
            dobCal.get(java.util.Calendar.DAY_OF_MONTH) == day
    }.getOrDefault(false)
    if (!validDob) return null

    val refCal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
        timeInMillis = referenceTimeMs
    }
    if (dobCal.after(refCal)) return null

    var age = refCal.get(java.util.Calendar.YEAR) - dobCal.get(java.util.Calendar.YEAR)
    val refMonth = refCal.get(java.util.Calendar.MONTH)
    val dobMonth = dobCal.get(java.util.Calendar.MONTH)
    if (refMonth < dobMonth ||
        (refMonth == dobMonth && refCal.get(java.util.Calendar.DAY_OF_MONTH) < dobCal.get(java.util.Calendar.DAY_OF_MONTH))
    ) {
        age--
    }
    return age.takeIf { it in 0..120 }
}

fun isAtLeast18YearsOld(
    rawBirthDate: String,
    referenceTimeMs: Long = System.currentTimeMillis()
): Boolean = (calculateAgeFromBirthDate(rawBirthDate, referenceTimeMs) ?: -1) >= 18

fun matchesDatingPreference(viewerPreference: String, targetGender: String): Boolean {
    val pref = viewerPreference.trim().lowercase()
    if (pref.isBlank() || pref == "everyone" || pref == "all" || pref == "any") {
        return true
    }
    val g = targetGender.trim().lowercase()
    return when (pref) {
        "men", "male", "man" -> g == "male" || g == "man" || g == "m"
        "women", "female", "woman" -> g == "female" || g == "woman" || g == "f"
        else -> true
    }
}

fun determineInitialOnboardingStep(profile: UserProfile): OnboardingStep {
    val effectiveName = profile.name.ifBlank { profile.firstName }.trim()
    val hasPostNameData = profile.onboardingStep >= 1 ||
        profile.effectiveBirthDate.isNotBlank() ||
        profile.age >= 18 ||
        profile.gender.isNotBlank() ||
        profile.interestedIn.isNotBlank() ||
        profile.city.isNotBlank() ||
        profile.country.isNotBlank() ||
        profile.allInterests.isNotEmpty()
    if (isPlaceholderSparkName(effectiveName) || effectiveName.length < 2 || !hasPostNameData) {
        return OnboardingStep.NAME
    }
    if ((profile.effectiveAge ?: 0) < 18) {
        return OnboardingStep.BIRTH_DATE
    }
    if (profile.gender.isBlank()) {
        return OnboardingStep.GENDER
    }
    if (profile.interestedIn.isBlank()) {
        return OnboardingStep.DATING_PREFERENCE
    }
    if (profile.city.isBlank() || profile.country.isBlank()) {
        return OnboardingStep.LOCATION
    }
    if (profile.allInterests.size < MIN_ONBOARDING_INTERESTS) {
        return OnboardingStep.INTERESTS
    }
    if (profile.onboardingStep < OnboardingStep.BIO.stepNumber && profile.effectiveBio.isBlank()) {
        return OnboardingStep.BIO
    }
    if (profile.onboardingStep < OnboardingStep.PHOTO.stepNumber) {
        return OnboardingStep.PHOTO
    }
    return OnboardingStep.PREVIEW
}

fun resolveAvatarPlaceholder(gender: String?): Int {
    val g = gender?.trim()?.lowercase().orEmpty()
    return when {
        g == "male" || g == "m" || g == "man" -> com.example.R.drawable.ic_avatar_male
        g == "female" || g == "f" || g == "woman" -> com.example.R.drawable.ic_avatar_female
        else -> com.example.R.drawable.ic_avatar_neutral
    }
}

fun UserProfile.sanitizedForPublicSearch(): UserProfile {
    val resolvedAge = effectiveAge ?: 0
    return copy(
        email = "",
        birthDate = "",
        birthday = "",
        age = resolvedAge
    )
}

fun matchesExactUsernameOrUserId(user: UserProfile, rawQuery: String): Boolean {
    val trimmed = rawQuery.trim()
    if (trimmed.isBlank()) return false
    val matchesId = !trimmed.startsWith("@") && user.userId == trimmed
    val strippedHandle = trimmed.removePrefix("@").trim().lowercase()
    val userHandle = user.username.trim().removePrefix("@").lowercase()
    val matchesUsername = strippedHandle.isNotBlank() &&
        userHandle.isNotBlank() &&
        userHandle == strippedHandle
    return matchesId || matchesUsername
}

