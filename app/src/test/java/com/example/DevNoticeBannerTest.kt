package com.example

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.config.DevNoticeManager
import com.example.config.DevNoticeRemoteSource
import com.example.config.DevNoticeValues
import com.example.config.FirebaseDevNoticeRemoteSource
import com.example.config.SharedPreferencesDevNoticeDismissStore
import com.example.ui.components.DevNoticeBanner
import com.example.ui.theme.SparkMeetTheme
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DevNoticeBannerTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context

    private class FakeRemoteSource(
        var current: DevNoticeValues = DevNoticeValues(isEnabled = false),
        var fetched: DevNoticeValues = DevNoticeValues(
            isEnabled = true,
            title = DevNoticeManager.DEFAULT_TITLE,
            message = DevNoticeManager.DEFAULT_MESSAGE
        ),
        var shouldThrowOnFetch: Boolean = false
    ) : DevNoticeRemoteSource {
        override fun getCurrentValues(): DevNoticeValues = current
        override suspend fun fetchAndActivate(): DevNoticeValues {
            if (shouldThrowOnFetch) {
                throw RuntimeException("Simulated Remote Config network timeout")
            }
            current = fetched
            return fetched
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(SharedPreferencesDevNoticeDismissStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun enabledState_displaysBannerWithTitleAndMessage() = runTest {
        val fakeRemote = FakeRemoteSource(
            fetched = DevNoticeValues(
                isEnabled = true,
                title = "We're Making Matang Connect Better!",
                message = "We're working on improvements to give you a better experience. Thank you for being with us!"
            )
        )
        val manager = DevNoticeManager(fakeRemote, SharedPreferencesDevNoticeDismissStore(context))
        manager.refresh()

        composeTestRule.setContent {
            val state by manager.uiState.collectAsState()
            SparkMeetTheme {
                DevNoticeBanner(state = state, onDismiss = { manager.dismiss() })
            }
        }
        composeTestRule.waitForIdle()

        assertTrue(manager.uiState.value.shouldShow)
        composeTestRule.onNodeWithTag("dev_notice_banner").assertIsDisplayed()
        composeTestRule.onNodeWithTag("dev_notice_title")
            .assertIsDisplayed()
            .assertTextEquals("We're Making Matang Connect Better!")
        composeTestRule.onNodeWithTag("dev_notice_message")
            .assertIsDisplayed()
            .assertTextEquals("We're working on improvements to give you a better experience. Thank you for being with us!")
    }

    @Test
    fun disabledState_hidesBanner() = runTest {
        val fakeRemote = FakeRemoteSource(
            fetched = DevNoticeValues(
                isEnabled = false,
                title = "We're Making Matang Connect Better!",
                message = "We're working on improvements to give you a better experience. Thank you for being with us!"
            )
        )
        val manager = DevNoticeManager(fakeRemote, SharedPreferencesDevNoticeDismissStore(context))
        manager.refresh()

        composeTestRule.setContent {
            val state by manager.uiState.collectAsState()
            SparkMeetTheme {
                DevNoticeBanner(state = state, onDismiss = { manager.dismiss() })
            }
        }
        composeTestRule.waitForIdle()

        assertFalse(manager.uiState.value.shouldShow)
        composeTestRule.onNodeWithTag("dev_notice_banner").assertDoesNotExist()
    }

    @Test
    fun titleAndMessageUpdate_refreshesDisplayedText() = runTest {
        val fakeRemote = FakeRemoteSource(
            fetched = DevNoticeValues(
                isEnabled = true,
                title = "We're Making Matang Connect Better!",
                message = "Initial notice body"
            )
        )
        val manager = DevNoticeManager(fakeRemote, SharedPreferencesDevNoticeDismissStore(context))
        manager.refresh()

        composeTestRule.setContent {
            val state by manager.uiState.collectAsState()
            SparkMeetTheme {
                DevNoticeBanner(state = state, onDismiss = { manager.dismiss() })
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("dev_notice_title").assertTextEquals("We're Making Matang Connect Better!")
        composeTestRule.onNodeWithTag("dev_notice_message").assertTextEquals("Initial notice body")

        fakeRemote.fetched = DevNoticeValues(
            isEnabled = true,
            title = "Matang Connect Update in Progress",
            message = "Matching speed and call stability improvements are rolling out."
        )
        manager.refresh()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("dev_notice_title").assertTextEquals("Matang Connect Update in Progress")
        composeTestRule.onNodeWithTag("dev_notice_message")
            .assertTextEquals("Matching speed and call stability improvements are rolling out.")
    }

    @Test
    fun dismissButton_hidesBannerAndPersistsAcrossAppRestart() = runTest {
        val fakeRemote = FakeRemoteSource(
            fetched = DevNoticeValues(
                isEnabled = true,
                title = "We're Making Matang Connect Better!",
                message = "We're working on improvements to give you a better experience. Thank you for being with us!"
            )
        )
        val firstSessionManager = DevNoticeManager(fakeRemote, SharedPreferencesDevNoticeDismissStore(context))
        firstSessionManager.refresh()

        composeTestRule.setContent {
            val state by firstSessionManager.uiState.collectAsState()
            SparkMeetTheme {
                DevNoticeBanner(state = state, onDismiss = { firstSessionManager.dismiss() })
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("dev_notice_banner").assertIsDisplayed()

        // Click Close (X) button
        composeTestRule.onNodeWithTag("dev_notice_dismiss_button").performClick()
        composeTestRule.waitForIdle()

        assertTrue(firstSessionManager.uiState.value.isDismissed)
        assertFalse(firstSessionManager.uiState.value.shouldShow)
        composeTestRule.onNodeWithTag("dev_notice_banner").assertDoesNotExist()

        // Simulate full app restart with a fresh DevNoticeManager + SharedPreferences store
        val restartedManager = DevNoticeManager(fakeRemote, SharedPreferencesDevNoticeDismissStore(context))
        restartedManager.refresh()

        assertTrue(restartedManager.uiState.value.isEnabled)
        assertTrue(restartedManager.uiState.value.isDismissed)
        assertFalse(restartedManager.uiState.value.shouldShow)
    }

    @Test
    fun remoteConfigFetchFailure_doesNotCrashAndKeepsFallbackState() = runTest {
        val fakeRemote = FakeRemoteSource(
            current = DevNoticeValues(
                isEnabled = false,
                title = DevNoticeManager.DEFAULT_TITLE,
                message = DevNoticeManager.DEFAULT_MESSAGE
            ),
            shouldThrowOnFetch = true
        )
        val manager = DevNoticeManager(fakeRemote, SharedPreferencesDevNoticeDismissStore(context))
        manager.refresh()

        assertFalse(manager.uiState.value.shouldShow)
        assertEquals(DevNoticeManager.DEFAULT_TITLE, manager.uiState.value.title)
        assertEquals(DevNoticeManager.DEFAULT_MESSAGE, manager.uiState.value.message)
    }

    @Test
    fun firebaseRemoteSource_handlesUnavailableFirebaseWithoutCrashing() = kotlinx.coroutines.runBlocking {
        val source = FirebaseDevNoticeRemoteSource(
            context = context,
            minimumFetchIntervalSeconds = 3600L,
            fetchTimeoutMillis = 500L
        )
        val current = source.getCurrentValues()
        val fetched = source.fetchAndActivate()

        assertFalse(current.isEnabled)
        assertFalse(fetched.isEnabled)
        assertEquals("We're Making Matang Connect Better!", fetched.title)
        assertEquals(
            "We're working on improvements to give you a better experience. Thank you for being with us!",
            fetched.message
        )
    }
}
