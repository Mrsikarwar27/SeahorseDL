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

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = false,
    val downloadFolderUri: String? = null,
    val defaultPreset: QualityPreset = QualityPreset.VIDEO_720,
    val lastEngineUpdateCheck: Long = 0L,
    val notificationPromptShown: Boolean = false
)

@Singleton
class SettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val DOWNLOAD_FOLDER = stringPreferencesKey("download_folder_uri")
        val DEFAULT_PRESET = stringPreferencesKey("default_preset")
        val LAST_ENGINE_CHECK = longPreferencesKey("last_engine_update_check")
        val NOTIFICATION_PROMPT = booleanPreferencesKey("notification_prompt_shown")
    }

    val settings: Flow<AppSettings> = context.seahorseDataStore.data
        .catch { throwable ->
            if (throwable is IOException) emit(emptyPreferences()) else throw throwable
        }
        .map { preferences ->
            AppSettings(
                themeMode = runCatching {
                    ThemeMode.valueOf(preferences[Keys.THEME_MODE] ?: ThemeMode.SYSTEM.name)
                }.getOrDefault(ThemeMode.SYSTEM),
                dynamicColor = preferences[Keys.DYNAMIC_COLOR] ?: false,
                downloadFolderUri = preferences[Keys.DOWNLOAD_FOLDER],
                defaultPreset = QualityPreset.fromKey(preferences[Keys.DEFAULT_PRESET]),
                lastEngineUpdateCheck = preferences[Keys.LAST_ENGINE_CHECK] ?: 0L,
                notificationPromptShown = preferences[Keys.NOTIFICATION_PROMPT] ?: false
            )
        }

    suspend fun current(): AppSettings = settings.first()

    suspend fun setThemeMode(mode: ThemeMode) {
        context.seahorseDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        context.seahorseDataStore.edit { it[Keys.DYNAMIC_COLOR] = enabled }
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

    suspend fun setLastEngineUpdateCheck(epochMillis: Long) {
        context.seahorseDataStore.edit { it[Keys.LAST_ENGINE_CHECK] = epochMillis }
    }

    suspend fun setNotificationPromptShown(shown: Boolean) {
        context.seahorseDataStore.edit { it[Keys.NOTIFICATION_PROMPT] = shown }
    }
}
