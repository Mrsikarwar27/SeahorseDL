package com.seahorsedl.app.data.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.seahorsedl.app.data.model.QualityPreset
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

private val Context.seahorseDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "seahorse_settings"
)

enum class ThemeMode { SYSTEM, LIGHT, DARK }

enum class EngineChannel { NIGHTLY, STABLE }

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val downloadFolderUri: String? = null,
    val defaultPreset: QualityPreset = QualityPreset.VIDEO_720,
    val lastPreset: QualityPreset = QualityPreset.VIDEO_720,
    val engineChannel: EngineChannel = EngineChannel.NIGHTLY,
    val lastEngineUpdateCheck: Long = 0L,
    val lastAppUpdateCheck: Long = 0L,
    val dismissedUpdateVersion: String? = null,
    val dismissedUpdateAt: Long = 0L,
    val cachedUpdateVersion: String? = null,
    val cachedUpdateNotes: String? = null,
    val cachedUpdateApkUrl: String? = null,
    val cachedUpdateSize: Long = 0L,
    val notificationPromptShown: Boolean = false,
    val batteryPromptShown: Boolean = false,
    val batteryPromptPending: Boolean = false
)

@Singleton
class SettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DOWNLOAD_FOLDER = stringPreferencesKey("download_folder_uri")
        val DEFAULT_PRESET = stringPreferencesKey("default_preset")
        val LAST_PRESET = stringPreferencesKey("last_preset")
        val ENGINE_CHANNEL = stringPreferencesKey("engine_channel")
        val LAST_ENGINE_CHECK = longPreferencesKey("last_engine_update_check")
        val LAST_APP_CHECK = longPreferencesKey("last_app_update_check")
        val DISMISSED_UPDATE_VERSION = stringPreferencesKey("dismissed_update_version")
        val DISMISSED_UPDATE_AT = longPreferencesKey("dismissed_update_at")
        val CACHED_UPDATE_VERSION = stringPreferencesKey("cached_update_version")
        val CACHED_UPDATE_NOTES = stringPreferencesKey("cached_update_notes")
        val CACHED_UPDATE_APK_URL = stringPreferencesKey("cached_update_apk_url")
        val CACHED_UPDATE_SIZE = longPreferencesKey("cached_update_size")
        val NOTIFICATION_PROMPT = booleanPreferencesKey("notification_prompt_shown")
        val BATTERY_PROMPT_SHOWN = booleanPreferencesKey("battery_prompt_shown")
        val BATTERY_PROMPT_PENDING = booleanPreferencesKey("battery_prompt_pending")
    }

    val settings: Flow<AppSettings> = context.seahorseDataStore.data
        .catch { throwable ->
            if (throwable is IOException) emit(emptyPreferences()) else throw throwable
        }
        .map { preferences ->
            val defaultPreset = QualityPreset.fromKey(preferences[Keys.DEFAULT_PRESET])
            AppSettings(
                themeMode = runCatching {
                    ThemeMode.valueOf(preferences[Keys.THEME_MODE] ?: ThemeMode.SYSTEM.name)
                }.getOrDefault(ThemeMode.SYSTEM),
                downloadFolderUri = preferences[Keys.DOWNLOAD_FOLDER],
                defaultPreset = defaultPreset,
                lastPreset = preferences[Keys.LAST_PRESET]
                    ?.let { QualityPreset.fromKey(it) }
                    ?: defaultPreset,
                engineChannel = runCatching {
                    EngineChannel.valueOf(
                        preferences[Keys.ENGINE_CHANNEL] ?: EngineChannel.NIGHTLY.name
                    )
                }.getOrDefault(EngineChannel.NIGHTLY),
                lastEngineUpdateCheck = preferences[Keys.LAST_ENGINE_CHECK] ?: 0L,
                lastAppUpdateCheck = preferences[Keys.LAST_APP_CHECK] ?: 0L,
                dismissedUpdateVersion = preferences[Keys.DISMISSED_UPDATE_VERSION],
                dismissedUpdateAt = preferences[Keys.DISMISSED_UPDATE_AT] ?: 0L,
                cachedUpdateVersion = preferences[Keys.CACHED_UPDATE_VERSION],
                cachedUpdateNotes = preferences[Keys.CACHED_UPDATE_NOTES],
                cachedUpdateApkUrl = preferences[Keys.CACHED_UPDATE_APK_URL],
                cachedUpdateSize = preferences[Keys.CACHED_UPDATE_SIZE] ?: 0L,
                notificationPromptShown = preferences[Keys.NOTIFICATION_PROMPT] ?: false,
                batteryPromptShown = preferences[Keys.BATTERY_PROMPT_SHOWN] ?: false,
                batteryPromptPending = preferences[Keys.BATTERY_PROMPT_PENDING] ?: false
            )
        }

    suspend fun current(): AppSettings = settings.first()

    suspend fun setThemeMode(mode: ThemeMode) {
        context.seahorseDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setDownloadFolder(uri: String?) {
        context.seahorseDataStore.edit { preferences ->
            if (uri == null) {
                preferences.remove(Keys.DOWNLOAD_FOLDER)
            } else {
                preferences[Keys.DOWNLOAD_FOLDER] = uri
            }
        }
    }

    suspend fun setDefaultPreset(preset: QualityPreset) {
        context.seahorseDataStore.edit { it[Keys.DEFAULT_PRESET] = preset.key }
    }

    /** The preset used by the most recent download, pre-selected in the bottom sheet. */
    suspend fun setLastPreset(preset: QualityPreset) {
        context.seahorseDataStore.edit { it[Keys.LAST_PRESET] = preset.key }
    }

    suspend fun setEngineChannel(channel: EngineChannel) {
        context.seahorseDataStore.edit { it[Keys.ENGINE_CHANNEL] = channel.name }
    }

    suspend fun setLastEngineUpdateCheck(epochMillis: Long) {
        context.seahorseDataStore.edit { it[Keys.LAST_ENGINE_CHECK] = epochMillis }
    }

    suspend fun setLastAppUpdateCheck(epochMillis: Long) {
        context.seahorseDataStore.edit { it[Keys.LAST_APP_CHECK] = epochMillis }
    }

    suspend fun setDismissedUpdate(version: String, atMillis: Long) {
        context.seahorseDataStore.edit {
            it[Keys.DISMISSED_UPDATE_VERSION] = version
            it[Keys.DISMISSED_UPDATE_AT] = atMillis
        }
    }

    suspend fun setCachedUpdate(
        version: String,
        notes: String,
        apkUrl: String,
        sizeBytes: Long
    ) {
        context.seahorseDataStore.edit {
            it[Keys.CACHED_UPDATE_VERSION] = version
            it[Keys.CACHED_UPDATE_NOTES] = notes
            it[Keys.CACHED_UPDATE_APK_URL] = apkUrl
            it[Keys.CACHED_UPDATE_SIZE] = sizeBytes
        }
    }

    suspend fun setNotificationPromptShown(shown: Boolean) {
        context.seahorseDataStore.edit { it[Keys.NOTIFICATION_PROMPT] = shown }
    }

    suspend fun setBatteryPromptPending(pending: Boolean) {
        context.seahorseDataStore.edit {
            it[Keys.BATTERY_PROMPT_PENDING] = pending
            if (pending) it[Keys.BATTERY_PROMPT_SHOWN] = false
        }
    }

    suspend fun setBatteryPromptShown(shown: Boolean) {
        context.seahorseDataStore.edit {
            it[Keys.BATTERY_PROMPT_SHOWN] = shown
            it[Keys.BATTERY_PROMPT_PENDING] = false
        }
    }
}
