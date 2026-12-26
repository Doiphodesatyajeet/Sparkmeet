package com.example.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.PremiumAvatarFrame
import com.example.data.model.PremiumProfileDecoration
import com.example.data.model.PremiumThemeStyle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

enum class ThemeMode(val label: String) {
    SYSTEM("System Default"),
    LIGHT("Light Mode"),
    DARK("Dark Mode");

    companion object {
        fun fromString(value: String?): ThemeMode =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: SYSTEM
    }
}

private val Context.sparkPrefsDataStore: DataStore<Preferences> by preferencesDataStore(name = "sparkmeet_settings")

class ThemePreferenceManager(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val SOUND_ENABLED = booleanPreferencesKey("sound_enabled")
        val ONBOARDING_SEEN = booleanPreferencesKey("onboarding_seen")
        val SPOTLIGHT_UNTIL_MS = longPreferencesKey("spotlight_until_ms")
        val NOTIFICATION_PERMISSION_PROMPTED = booleanPreferencesKey("notification_permission_prompted")
        val PREMIUM_THEME_STYLE = stringPreferencesKey("premium_theme_style")
        val PREMIUM_AVATAR_FRAME = stringPreferencesKey("premium_avatar_frame")
        val PREMIUM_PROFILE_DECORATION = stringPreferencesKey("premium_profile_decoration")

        fun scopedKey(prefix: String, uid: String): Preferences.Key<String> =
            stringPreferencesKey("${prefix}_$uid")
    }

    val themeMode: Flow<ThemeMode> = context.sparkPrefsDataStore.data.map { prefs ->
        ThemeMode.fromString(prefs[Keys.THEME_MODE])
    }

    val soundEnabled: Flow<Boolean> = context.sparkPrefsDataStore.data.map { prefs ->
        prefs[Keys.SOUND_ENABLED] ?: true
    }

    val onboardingSeen: Flow<Boolean> = context.sparkPrefsDataStore.data.map { prefs ->
        prefs[Keys.ONBOARDING_SEEN] ?: false
    }

    val spotlightUntilMs: Flow<Long> = context.sparkPrefsDataStore.data.map { prefs ->
        prefs[Keys.SPOTLIGHT_UNTIL_MS] ?: 0L
    }

    val notificationPermissionPrompted: Flow<Boolean> = context.sparkPrefsDataStore.data.map { prefs ->
        prefs[Keys.NOTIFICATION_PERMISSION_PROMPTED] ?: false
    }

    val premiumThemeStyle: Flow<PremiumThemeStyle> = context.sparkPrefsDataStore.data.map { prefs ->
        PremiumThemeStyle.fromString(prefs[Keys.PREMIUM_THEME_STYLE])
    }

    val premiumAvatarFrame: Flow<PremiumAvatarFrame> = context.sparkPrefsDataStore.data.map { prefs ->
        PremiumAvatarFrame.fromString(prefs[Keys.PREMIUM_AVATAR_FRAME])
    }

    val premiumProfileDecoration: Flow<PremiumProfileDecoration> = context.sparkPrefsDataStore.data.map { prefs ->
        PremiumProfileDecoration.fromString(prefs[Keys.PREMIUM_PROFILE_DECORATION])
    }

    fun observePremiumThemeStyle(uid: String): Flow<PremiumThemeStyle> {
        val cleanUid = uid.trim()
        if (cleanUid.isBlank()) return flowOf(PremiumThemeStyle.OBSIDIAN_GOLD)
        return context.sparkPrefsDataStore.data.map { prefs ->
            PremiumThemeStyle.fromString(prefs[Keys.scopedKey("premium_theme_style", cleanUid)])
        }
    }

    fun observePremiumAvatarFrame(uid: String): Flow<PremiumAvatarFrame> {
        val cleanUid = uid.trim()
        if (cleanUid.isBlank()) return flowOf(PremiumAvatarFrame.CLASSIC_GOLD)
        return context.sparkPrefsDataStore.data.map { prefs ->
            PremiumAvatarFrame.fromString(prefs[Keys.scopedKey("premium_avatar_frame", cleanUid)])
        }
    }

    fun observePremiumProfileDecoration(uid: String): Flow<PremiumProfileDecoration> {
        val cleanUid = uid.trim()
        if (cleanUid.isBlank()) return flowOf(PremiumProfileDecoration.STANDARD)
        return context.sparkPrefsDataStore.data.map { prefs ->
            PremiumProfileDecoration.fromString(prefs[Keys.scopedKey("premium_profile_decoration", cleanUid)])
        }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.sparkPrefsDataStore.edit { prefs ->
            prefs[Keys.THEME_MODE] = mode.name
        }
    }

    suspend fun setSoundEnabled(enabled: Boolean) {
        context.sparkPrefsDataStore.edit { prefs ->
            prefs[Keys.SOUND_ENABLED] = enabled
        }
    }

    suspend fun setOnboardingSeen(seen: Boolean) {
        context.sparkPrefsDataStore.edit { prefs ->
            prefs[Keys.ONBOARDING_SEEN] = seen
        }
    }

    suspend fun activateProfileSpotlight(durationMs: Long = 30 * 60 * 1000L) {
        val until = System.currentTimeMillis() + durationMs
        context.sparkPrefsDataStore.edit { prefs ->
            prefs[Keys.SPOTLIGHT_UNTIL_MS] = until
        }
    }

    suspend fun setNotificationPermissionPrompted(prompted: Boolean) {
        context.sparkPrefsDataStore.edit { prefs ->
            prefs[Keys.NOTIFICATION_PERMISSION_PROMPTED] = prompted
        }
    }

    suspend fun setPremiumThemeStyle(style: PremiumThemeStyle, uid: String = "") {
        val cleanUid = uid.trim()
        context.sparkPrefsDataStore.edit { prefs ->
            if (cleanUid.isBlank()) {
                prefs[Keys.PREMIUM_THEME_STYLE] = style.name
            } else {
                prefs[Keys.scopedKey("premium_theme_style", cleanUid)] = style.name
            }
        }
    }

    suspend fun setPremiumAvatarFrame(frame: PremiumAvatarFrame, uid: String = "") {
        val cleanUid = uid.trim()
        context.sparkPrefsDataStore.edit { prefs ->
            if (cleanUid.isBlank()) {
                prefs[Keys.PREMIUM_AVATAR_FRAME] = frame.name
            } else {
                prefs[Keys.scopedKey("premium_avatar_frame", cleanUid)] = frame.name
            }
        }
    }

    suspend fun setPremiumProfileDecoration(decoration: PremiumProfileDecoration, uid: String = "") {
        val cleanUid = uid.trim()
        context.sparkPrefsDataStore.edit { prefs ->
            if (cleanUid.isBlank()) {
                prefs[Keys.PREMIUM_PROFILE_DECORATION] = decoration.name
            } else {
                prefs[Keys.scopedKey("premium_profile_decoration", cleanUid)] = decoration.name
            }
        }
    }
}
