package com.example.config

import android.content.Context
import android.util.Log
import com.example.BuildConfig
import com.example.R
import com.google.firebase.FirebaseApp
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.google.firebase.remoteconfig.FirebaseRemoteConfigSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await

data class DevNoticeValues(
    val isEnabled: Boolean = false,
    val title: String = DevNoticeManager.DEFAULT_TITLE,
    val message: String = DevNoticeManager.DEFAULT_MESSAGE
)

data class DevNoticeUiState(
    val isEnabled: Boolean = false,
    val title: String = DevNoticeManager.DEFAULT_TITLE,
    val message: String = DevNoticeManager.DEFAULT_MESSAGE,
    val isDismissed: Boolean = false
) {
    val shouldShow: Boolean
        get() = isEnabled && !isDismissed && (title.isNotBlank() || message.isNotBlank())
}

interface DevNoticeRemoteSource {
    fun getCurrentValues(): DevNoticeValues
    suspend fun fetchAndActivate(): DevNoticeValues
}

interface DevNoticeDismissStore {
    fun isDismissed(): Boolean
    fun setDismissed(dismissed: Boolean)
}

class SharedPreferencesDevNoticeDismissStore(context: Context) : DevNoticeDismissStore {
    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    override fun isDismissed(): Boolean = prefs.getBoolean(KEY_DISMISSED, false)

    override fun setDismissed(dismissed: Boolean) {
        prefs.edit().putBoolean(KEY_DISMISSED, dismissed).apply()
    }

    companion object {
        const val PREFS_NAME = "spark_dev_notice_prefs"
        const val KEY_DISMISSED = "dev_notice_dismissed"
    }
}

class FirebaseDevNoticeRemoteSource(
    context: Context,
    private val minimumFetchIntervalSeconds: Long = if (BuildConfig.DEBUG) 0L else DEFAULT_RELEASE_FETCH_INTERVAL_SECONDS,
    private val fetchTimeoutMillis: Long = FETCH_TIMEOUT_SECONDS * 1000L
) : DevNoticeRemoteSource {

    private val appContext = context.applicationContext
    private val fallbackTitle: String = try {
        appContext.getString(R.string.dev_notice_default_title)
    } catch (_: Throwable) {
        DevNoticeManager.DEFAULT_TITLE
    }
    private val fallbackMessage: String = try {
        appContext.getString(R.string.dev_notice_default_message)
    } catch (_: Throwable) {
        DevNoticeManager.DEFAULT_MESSAGE
    }

    @Volatile
    private var configured = false

    private fun getOrConfigureRemoteConfig(): FirebaseRemoteConfig? {
        return try {
            if (FirebaseApp.getApps(appContext).isEmpty()) {
                FirebaseApp.initializeApp(appContext)
            }
            val rc = FirebaseRemoteConfig.getInstance()
            if (!configured) {
                synchronized(this) {
                    if (!configured) {
                        val settings = FirebaseRemoteConfigSettings.Builder()
                            .setMinimumFetchIntervalInSeconds(minimumFetchIntervalSeconds)
                            .setFetchTimeoutInSeconds(FETCH_TIMEOUT_SECONDS)
                            .build()
                        rc.setConfigSettingsAsync(settings)
                        rc.setDefaultsAsync(
                            mapOf(
                                DevNoticeManager.KEY_ENABLED to false,
                                DevNoticeManager.KEY_TITLE to fallbackTitle,
                                DevNoticeManager.KEY_MESSAGE to fallbackMessage
                            )
                        )
                        configured = true
                    }
                }
            }
            rc
        } catch (t: Throwable) {
            Log.w(TAG, "Firebase Remote Config unavailable: ${t.message}")
            null
        }
    }

    override fun getCurrentValues(): DevNoticeValues {
        val rc = getOrConfigureRemoteConfig()
            ?: return DevNoticeValues(isEnabled = false, title = fallbackTitle, message = fallbackMessage)
        return try {
            readValues(rc)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed reading cached Remote Config values: ${t.message}")
            DevNoticeValues(isEnabled = false, title = fallbackTitle, message = fallbackMessage)
        }
    }

    override suspend fun fetchAndActivate(): DevNoticeValues {
        val rc = getOrConfigureRemoteConfig()
            ?: return DevNoticeValues(isEnabled = false, title = fallbackTitle, message = fallbackMessage)
        return try {
            val activated = kotlinx.coroutines.withTimeout(fetchTimeoutMillis) {
                rc.fetchAndActivate().await()
            }
            Log.d(TAG, "Remote Config fetchAndActivate completed (activated=$activated)")
            readValues(rc)
        } catch (t: Throwable) {
            Log.w(TAG, "Remote Config fetchAndActivate failed cleanly: ${t.message}")
            getCurrentValues()
        }
    }

    private fun readValues(rc: FirebaseRemoteConfig): DevNoticeValues {
        val enabled = rc.getBoolean(DevNoticeManager.KEY_ENABLED)
        val rawTitle = rc.getString(DevNoticeManager.KEY_TITLE).trim()
        val rawMessage = rc.getString(DevNoticeManager.KEY_MESSAGE).trim()
        return DevNoticeValues(
            isEnabled = enabled,
            title = rawTitle.ifEmpty { fallbackTitle },
            message = rawMessage.ifEmpty { fallbackMessage }
        )
    }

    companion object {
        private const val TAG = "FirebaseDevNoticeSource"
        const val DEFAULT_RELEASE_FETCH_INTERVAL_SECONDS = 3600L // 1 hour
        const val FETCH_TIMEOUT_SECONDS = 15L
    }
}

class DevNoticeManager(
    private val remoteSource: DevNoticeRemoteSource,
    private val dismissStore: DevNoticeDismissStore
) {
    constructor(context: Context) : this(
        remoteSource = FirebaseDevNoticeRemoteSource(context),
        dismissStore = SharedPreferencesDevNoticeDismissStore(context)
    )

    private val _uiState = MutableStateFlow(buildInitialState())
    val uiState: StateFlow<DevNoticeUiState> = _uiState.asStateFlow()

    private fun buildInitialState(): DevNoticeUiState {
        val current = try {
            remoteSource.getCurrentValues()
        } catch (_: Throwable) {
            DevNoticeValues()
        }
        val dismissed = try {
            dismissStore.isDismissed()
        } catch (_: Throwable) {
            false
        }
        return DevNoticeUiState(
            isEnabled = current.isEnabled,
            title = current.title,
            message = current.message,
            isDismissed = dismissed
        )
    }

    suspend fun refresh() {
        val values = try {
            remoteSource.fetchAndActivate()
        } catch (t: Throwable) {
            Log.w(TAG, "Dev notice refresh fallback due to error: ${t.message}")
            try {
                remoteSource.getCurrentValues()
            } catch (_: Throwable) {
                DevNoticeValues()
            }
        }
        val dismissed = try {
            dismissStore.isDismissed()
        } catch (_: Throwable) {
            _uiState.value.isDismissed
        }
        _uiState.value = DevNoticeUiState(
            isEnabled = values.isEnabled,
            title = values.title,
            message = values.message,
            isDismissed = dismissed
        )
    }

    fun dismiss() {
        try {
            dismissStore.setDismissed(true)
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to persist dev notice dismissal: ${t.message}")
        }
        _uiState.value = _uiState.value.copy(isDismissed = true)
    }

    companion object {
        private const val TAG = "DevNoticeManager"
        const val KEY_ENABLED = "dev_notice_enabled"
        const val KEY_TITLE = "dev_notice_title"
        const val KEY_MESSAGE = "dev_notice_message"
        const val DEFAULT_TITLE = "We're Making Matang Connect Better!"
        const val DEFAULT_MESSAGE = "We're working on improvements to give you a better experience. Thank you for being with us!"
    }
}
