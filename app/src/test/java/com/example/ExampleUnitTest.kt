package com.example

import com.example.data.model.Connection
import com.example.data.model.UserProfile
import com.example.data.model.canonicalPairId
import com.example.data.preferences.ThemeMode
import com.example.service.SparkNotificationHelper
import org.junit.Assert.*
import org.junit.Test

class ExampleUnitTest {

    @Test
    fun newGoogleUser_withoutLocationOrSocialIdentity_needsSetup() {
        val newGoogleUser = UserProfile(
            userId = "test_google_uid",
            name = "Test Google User",
            firstName = "Test",
            email = "test@example.com",
            photoUrl = "https://example.com/photo.jpg",
            city = "",
            bio = "",
            interests = emptyList(),
            onboardingCompleted = false,
            profileCompleted = false
        )

        assertFalse(newGoogleUser.isFullyCompleted)
        assertTrue(newGoogleUser.isApprovedForCommunication)
        assertEquals("Test Google User", newGoogleUser.displayName)
    }

    @Test
    fun completedSocialUser_isFullyCompleted() {
        val completedUser = UserProfile(
            userId = "completed_uid",
            username = "jane_social",
            name = "Jane Doe",
            city = "Mumbai",
            country = "India",
            bio = "Coffee, photography, and weekend hikes.",
            interests = listOf("Photography", "Coffee"),
            lookingFor = "Friendship",
            photoUrl = "https://example.com/photo.jpg",
            onboardingCompleted = true,
            profileCompleted = true
        )

        assertTrue(completedUser.isFullyCompleted)
        assertEquals("Mumbai, India", completedUser.displayLocation)
        assertEquals("@jane_social", completedUser.displayHandle)
    }

    @Test
    fun legacyUserWithoutFlags_butWithNameLocationAndSocialIdentity_isCompleted() {
        val legacyUser = UserProfile(
            userId = "legacy_uid",
            name = "John Smith",
            city = "New York",
            bio = "Always down for live music and tech meetups.",
            interests = listOf("Music", "Tech"),
            onboardingCompleted = false,
            profileCompleted = false,
            isProfileComplete = false
        )

        assertTrue(legacyUser.isFullyCompleted)
    }

    @Test
    fun bannedOrSuspendedUser_isBlockedFromCommunication() {
        val bannedUser = UserProfile(userId = "u1", isBanned = true)
        val suspendedUser = UserProfile(userId = "u2", isSuspended = true)
        val activeUser = UserProfile(userId = "u3", isBanned = false, isSuspended = false)

        assertFalse(bannedUser.isApprovedForCommunication)
        assertFalse(suspendedUser.isApprovedForCommunication)
        assertTrue(activeUser.isApprovedForCommunication)
    }

    @Test
    fun notificationChannel_constantsAreValid() {
        assertEquals("spark_chat_channel", SparkNotificationHelper.CHANNEL_CHAT)
        assertEquals("spark_social_channel", SparkNotificationHelper.CHANNEL_SOCIAL)
        assertEquals("spark_updates_channel", SparkNotificationHelper.CHANNEL_UPDATES)
    }

    @Test
    fun canonicalPairIdAndPartnerResolution_areDeterministic() {
        assertEquals("alice_bob", canonicalPairId("alice", "bob"))
        assertEquals("alice_bob", canonicalPairId("bob", "alice"))

        val connection = Connection(
            connectionId = "alice_bob",
            users = listOf("alice", "bob"),
            user1Id = "alice",
            user2Id = "bob"
        )
        assertEquals("bob", connection.partnerIdFor("alice"))
        assertEquals("alice", connection.partnerIdFor("bob"))
    }

    @Test
    fun themeModeParsing_handlesAllValuesSafely() {
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromString("LIGHT"))
        assertEquals(ThemeMode.DARK, ThemeMode.fromString("dark"))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromString("SYSTEM"))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromString(null))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromString("unknown"))
    }
}
