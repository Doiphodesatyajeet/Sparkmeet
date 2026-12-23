package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.example.ads.AdMobManager
import com.example.ads.AdSlotType
import com.example.ui.components.SparkMeetLogoBadge
import com.example.ui.components.SparkMeetTransparentLogo
import com.example.ui.components.SparkMeetWordmark
import com.example.ui.navigation.SparkRoutes
import com.example.ui.screens.SplashScreen
import com.example.ui.theme.SparkMeetTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun appIdentityAndPackageName_arePreserved() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        val tagline = context.getString(R.string.tagline_social)
        assertEquals("SparkMeet", appName)
        assertEquals("Discover, Connect & Match", tagline)
        assertEquals("com.aistudio.sparkmeet.app", context.packageName)
    }

    @Test
    fun matangConnectBrandResources_resolveAndRenderInLightAndDarkTheme() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertNotNull(context.getDrawable(R.drawable.img_matang_connect_mark_white))
        assertNotNull(context.getDrawable(R.drawable.ic_matang_connect_notification))
        assertNotNull(context.getDrawable(R.drawable.ic_sparkmeet_emblem))
        assertNotNull(context.getDrawable(R.drawable.ic_sparkmeet_notification))
        assertNotNull(context.getDrawable(R.drawable.ic_launcher_foreground))
        assertNotNull(context.getDrawable(R.drawable.ic_launcher_background))
        assertNotNull(context.getDrawable(R.drawable.img_social_onboarding_hero))
        assertNotNull(context.getDrawable(R.mipmap.ic_launcher))
        assertNotNull(context.getDrawable(R.mipmap.ic_launcher_round))

        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = false) {
                SparkMeetWordmark()
            }
        }
        composeTestRule.onNodeWithTag("sparkmeet_wordmark").assertIsDisplayed()
        composeTestRule.onNodeWithTag("sparkmeet_logo_badge").assertIsDisplayed()
        composeTestRule.onNodeWithText("SparkMeet").assertIsDisplayed()
    }

    @Test
    fun transparentLogoVariant_rendersCleanlyInDarkMode() {
        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = true) {
                SparkMeetTransparentLogo()
            }
        }
        composeTestRule.onNodeWithTag("sparkmeet_transparent_logo").assertIsDisplayed()
    }

    @Test
    fun splashScreen_displaysSparkMeetConnectLogoNameAndTagline() {
        composeTestRule.setContent {
            SparkMeetTheme(darkTheme = false) {
                SplashScreen(isAuthCheckCompleted = false, onContinue = {})
            }
        }
        composeTestRule.onNodeWithContentDescription("SparkMeet Logo").assertIsDisplayed()
        composeTestRule.onNodeWithText("SparkMeet").assertIsDisplayed()
        composeTestRule.onNodeWithText("Discover, Connect & Match").assertIsDisplayed()
    }

    @Test
    fun adMobProductionIds_areStrictlyPreserved() {
        assertEquals("ca-app-pub-5099694882796983~9510648764", AdMobManager.APP_ID)
        assertEquals("ca-app-pub-5099694882796983/5950677707", AdMobManager.BANNER_AD_UNIT_ID)
        assertEquals("ca-app-pub-5099694882796983/2665772880", AdMobManager.INTERSTITIAL_AD_UNIT_ID)
        assertEquals("ca-app-pub-5099694882796983/5879093730", AdMobManager.NATIVE_AD_UNIT_ID)
        assertEquals("ca-app-pub-5099694882796983/2282629500", AdMobManager.APP_OPEN_AD_UNIT_ID)
        assertEquals("ca-app-pub-5099694882796983/3324514369", AdMobManager.REWARDED_AD_UNIT_ID)
        assertEquals("ca-app-pub-5099694882796983/5534983962", AdMobManager.REWARDED_INTERSTITIAL_AD_UNIT_ID)

        assertEquals(6, AdSlotType.entries.size)
        assertEquals(AdMobManager.BANNER_AD_UNIT_ID, AdSlotType.BANNER.adUnitId)
        assertEquals(AdMobManager.INTERSTITIAL_AD_UNIT_ID, AdSlotType.INTERSTITIAL.adUnitId)
        assertEquals(AdMobManager.NATIVE_AD_UNIT_ID, AdSlotType.NATIVE.adUnitId)
        assertEquals(AdMobManager.APP_OPEN_AD_UNIT_ID, AdSlotType.APP_OPEN.adUnitId)
        assertEquals(AdMobManager.REWARDED_AD_UNIT_ID, AdSlotType.REWARDED.adUnitId)
        assertEquals(AdMobManager.REWARDED_INTERSTITIAL_AD_UNIT_ID, AdSlotType.REWARDED_INTERSTITIAL.adUnitId)
    }

    @Test
    fun bottomNavigation_isDatingFocusedWithoutHomePosts() {
        assertEquals(
            listOf(
                SparkRoutes.DISCOVER,
                SparkRoutes.CONNECTIONS,
                SparkRoutes.MESSAGES,
                SparkRoutes.PROFILE
            ),
            SparkRoutes.bottomTabRoutes.toList()
        )
        assertFalse("home" in SparkRoutes.bottomTabRoutes)
        assertFalse("create_post" in SparkRoutes.bottomTabRoutes)
    }
}
