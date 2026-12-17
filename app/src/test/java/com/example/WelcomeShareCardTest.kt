package com.example

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.UserProfile
import com.example.ui.screens.WelcomeShareCardScreen
import com.example.ui.theme.SparkMeetTheme
import com.example.util.WelcomeCardGenerator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class WelcomeShareCardTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun clearFileProviderStaticCache() {
        runCatching {
            val field = FileProvider::class.java.getDeclaredField("sCache")
            field.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            (field.get(null) as? MutableMap<*, *>)?.clear()
        }
    }

    private fun createSampleAvatarBitmap(): Bitmap {
        return Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(245, 158, 11))
        }
    }

    @Test
    fun welcomeCard_withProfilePhoto_displaysPhotoActualNameUsernameAndPlayStoreCta() {
        val userWithPhoto = UserProfile(
            userId = "uid_photo_1",
            name = "Satyajeet Doiphode",
            username = "satya_connect",
            photoUrl = "https://example.com/avatar.jpg"
        )
        val avatarBitmap = createSampleAvatarBitmap()

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = false) {
                WelcomeShareCardScreen(
                    currentUser = userWithPhoto,
                    preloadedAvatarBitmap = avatarBitmap,
                    onContinueToHome = {},
                    onShowMessage = {},
                    onLaunchShareIntent = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("welcome_share_card_screen").assertIsDisplayed()
        composeTestRule.onNodeWithTag("welcome_card_photo_avatar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("welcome_card_default_avatar").assertDoesNotExist()

        composeTestRule.onNodeWithTag("welcome_card_name")
            .assertIsDisplayed()
            .assertTextContains("Satyajeet Doiphode")
        composeTestRule.onNodeWithTag("welcome_card_username")
            .assertIsDisplayed()
            .assertTextContains("@satya_connect")
        composeTestRule.onNodeWithTag("welcome_card_tagline")
            .assertIsDisplayed()
            .assertTextContains("आपला समाज, आपली ओळख")
        composeTestRule.onNodeWithTag("welcome_card_community_message")
            .assertIsDisplayed()
            .assertTextContains("समाज से जुड़ें, आगे बढ़ें!")
        composeTestRule.onNodeWithTag("welcome_card_cta")
            .assertIsDisplayed()
            .assertTextContains("Join Matang Connect")
        composeTestRule.onNodeWithTag("welcome_card_play_store_link")
            .assertIsDisplayed()
            .assertTextContains("https://play.google.com/store/apps/details?id=com.aistudio.sparkmeet.app")
    }

    @Test
    fun welcomeCard_withoutProfilePhoto_displaysDefaultPurpleAvatarAndCompleteCard() {
        val userWithoutPhoto = UserProfile(
            userId = "uid_no_photo_1",
            name = "Aarav Kamble",
            username = "aarav.k",
            photoUrl = ""
        )

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = false) {
                WelcomeShareCardScreen(
                    currentUser = userWithoutPhoto,
                    preloadedAvatarBitmap = null,
                    onContinueToHome = {},
                    onShowMessage = {},
                    onLaunchShareIntent = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("welcome_card_default_avatar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("welcome_card_photo_avatar").assertDoesNotExist()

        composeTestRule.onNodeWithTag("welcome_card_name")
            .assertIsDisplayed()
            .assertTextContains("Aarav Kamble")
        composeTestRule.onNodeWithTag("welcome_card_username")
            .assertIsDisplayed()
            .assertTextContains("@aarav.k")
        composeTestRule.onNodeWithTag("welcome_card_tagline")
            .assertTextContains("आपला समाज, आपली ओळख")
        composeTestRule.onNodeWithTag("welcome_card_community_message")
            .assertTextContains("समाज से जुड़ें, आगे बढ़ें!")
        composeTestRule.onNodeWithTag("welcome_card_cta")
            .assertTextContains("Join Matang Connect")
        composeTestRule.onNodeWithTag("welcome_card_play_store_link")
            .assertTextContains("https://play.google.com/store/apps/details?id=com.aistudio.sparkmeet.app")
    }

    @Test
    fun welcomeCard_shareAndSkipActions_doNotAutoShareAndBuildNativeShareChooserIntent() {
        val user = UserProfile(
            userId = "uid_share_1",
            name = "Sneha Jadhav",
            username = "sneha_j",
            photoUrl = ""
        )
        var continuedToHome = false
        val launchedIntents = mutableListOf<Intent>()
        val messages = mutableListOf<String>()

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = false) {
                WelcomeShareCardScreen(
                    currentUser = user,
                    preloadedAvatarBitmap = null,
                    onContinueToHome = { continuedToHome = true },
                    onShowMessage = { messages.add(it) },
                    onLaunchShareIntent = { launchedIntents.add(it) }
                )
            }
        }

        // Must never auto-share on launch
        assertTrue(launchedIntents.isEmpty())
        assertFalse(continuedToHome)

        // Click Share Now -> prepares PNG via FileProvider and opens Android Sharesheet chooser
        composeTestRule.onNodeWithTag("welcome_card_share_button")
            .performScrollTo()
            .performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            launchedIntents.isNotEmpty() || messages.isNotEmpty()
        }

        assertTrue("Unexpected error message: $messages", messages.isEmpty())
        assertEquals(1, launchedIntents.size)

        val chooserIntent = launchedIntents.single()
        assertEquals(Intent.ACTION_CHOOSER, chooserIntent.action)
        @Suppress("DEPRECATION")
        val targetIntent = chooserIntent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(targetIntent)
        assertEquals(Intent.ACTION_SEND, targetIntent!!.action)
        assertEquals("image/png", targetIntent.type)
        assertTrue((targetIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)

        @Suppress("DEPRECATION")
        val streamUri = targetIntent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        assertNotNull(streamUri)
        assertEquals("content", streamUri!!.scheme)
        assertTrue(
            "Expected FileProvider authority for app package, got: ${streamUri.authority}",
            streamUri.authority?.endsWith(".fileprovider") == true
        )

        val sharedText = targetIntent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        assertTrue(sharedText.contains("Sneha Jadhav"))
        assertTrue(sharedText.contains("@sneha_j"))
        assertTrue(sharedText.contains("Matang Connect"))
        assertTrue(sharedText.contains("आपला समाज, आपली ओळख"))
        assertTrue(sharedText.contains("समाज से जुड़ें, आगे बढ़ें!"))
        assertTrue(sharedText.contains("Join Matang Connect"))
        assertTrue(sharedText.contains("https://play.google.com/store/apps/details?id=com.aistudio.sparkmeet.app"))

        // Skip cleanly navigates to Home
        composeTestRule.onNodeWithTag("welcome_card_skip_button")
            .performScrollTo()
            .performClick()
        assertTrue(continuedToHome)
    }

    @Test
    fun welcomeCardGenerator_renders1080x1350Bitmaps_andSavesValidPngToFileProvider() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val user = UserProfile(
            userId = "uid_render_1",
            name = "Rohan Pawar",
            username = "rohan_p",
            photoUrl = ""
        )
        val photoBitmap = createSampleAvatarBitmap()

        val withPhoto = WelcomeCardGenerator.renderWelcomeCardBitmap(context, user, photoBitmap)
        val withoutPhoto = WelcomeCardGenerator.renderWelcomeCardBitmap(context, user, null)

        assertEquals(1080, withPhoto.width)
        assertEquals(1350, withPhoto.height)
        assertEquals(1080, withoutPhoto.width)
        assertEquals(1350, withoutPhoto.height)

        // Avatar ring pixel at (450, 508): uploaded amber photo vs purple default avatar must differ
        val photoPixel = withPhoto.getPixel(450, 508)
        val defaultPixel = withoutPhoto.getPixel(450, 508)
        assertNotEquals(defaultPixel, photoPixel)
        assertEquals(Color.rgb(245, 158, 11), photoPixel)

        val savedFile = WelcomeCardGenerator.saveWelcomeCardPng(context, withoutPhoto)
        assertTrue(savedFile.exists())
        assertTrue(savedFile.length() > 1_000L)

        val contentUri = WelcomeCardGenerator.getShareableCardUri(context, savedFile)
        assertEquals("content", contentUri.scheme)
        assertEquals("${context.packageName}.fileprovider", contentUri.authority)
    }
}
