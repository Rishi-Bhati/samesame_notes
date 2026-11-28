package org.samesame.notes.core.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import org.samesame.notes.core.data.Clock
import org.samesame.notes.core.model.ThemeMode

// The app's DataStore files (`files/datastore/<name>.preferences_pb`); names unchanged since they lived next to each
// repository. One delegate per file per process, as DataStore requires.
private val Context.appSettingsStore: DataStore<Preferences> by preferencesDataStore(name = "app_settings")
private val Context.editorPreferencesStore: DataStore<Preferences> by preferencesDataStore(name = "editor_preferences")
private val Context.searchHistoryStore: DataStore<Preferences> by preferencesDataStore(name = "search_history")
private val Context.userPreferencesStore: DataStore<Preferences> by preferencesDataStore(name = "user_preferences")

/** The DataStore-backed repositories on Android, for the Hilt module in :core:data-android. */
object AndroidDataStores {
    fun appSettings(context: Context): AppSettingsRepository {
        val app = context.applicationContext ?: context
        return DataStoreAppSettingsRepository(app.appSettingsStore) { ThemeModeCache.write(app, it) }
    }

    fun editorPreferences(context: Context): EditorPreferencesRepository =
        DataStoreEditorPreferencesRepository((context.applicationContext ?: context).editorPreferencesStore)

    fun searchHistory(context: Context, clock: Clock): SearchHistoryRepository =
        DataStoreSearchHistoryRepository((context.applicationContext ?: context).searchHistoryStore, clock)

    fun userPreferences(context: Context): UserPreferencesRepository =
        DataStoreUserPreferencesRepository((context.applicationContext ?: context).userPreferencesStore)
}

/**
 * Synchronous copy of the theme choice. DataStore is async, but an activity must know the theme before its first frame
 * (otherwise the window shows the system theme's background for a moment). Written whenever the setting changes.
 */
object ThemeModeCache {
    private const val PREFS = "theme_mode_prefs"
    private const val KEY = "theme_mode"

    fun read(context: Context): ThemeMode {
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        return ThemeMode.entries.firstOrNull { it.name == stored } ?: ThemeMode.System
    }

    internal fun write(context: Context, mode: ThemeMode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, mode.name).apply()
    }
}

