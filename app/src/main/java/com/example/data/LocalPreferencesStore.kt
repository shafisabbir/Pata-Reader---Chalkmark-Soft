package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.i18n.AppLanguage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.readerPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "pata_reader_prefs"
)

data class LocalReaderPrefs(
    val language: AppLanguage = AppLanguage.EN,
    val readingTheme: ReadingTheme = ReadingTheme.DARK,
    val pageFlipStyle: PageFlipStyle = PageFlipStyle.CURL_3D,
    val brightness: Float = 1.0f,
    val keepScreenOn: Boolean = true
)

class LocalPreferencesStore(private val context: Context) {
    private object Keys {
        val LANGUAGE = stringPreferencesKey("language")
        val READING_THEME = stringPreferencesKey("reading_theme")
        val PAGE_FLIP_STYLE = stringPreferencesKey("page_flip_style")
        val BRIGHTNESS = doublePreferencesKey("brightness")
        val KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
    }

    val prefsFlow: Flow<LocalReaderPrefs> = context.readerPrefsDataStore.data.map { prefs ->
        LocalReaderPrefs(
            language = AppLanguage.fromCode(prefs[Keys.LANGUAGE]),
            readingTheme = ReadingTheme.fromKey(prefs[Keys.READING_THEME]),
            pageFlipStyle = PageFlipStyle.fromKey(prefs[Keys.PAGE_FLIP_STYLE]),
            brightness = (prefs[Keys.BRIGHTNESS] ?: 1.0).toFloat().coerceIn(0.15f, 1.0f),
            keepScreenOn = prefs[Keys.KEEP_SCREEN_ON] ?: true
        )
    }

    suspend fun saveLanguage(language: AppLanguage) {
        context.readerPrefsDataStore.edit { it[Keys.LANGUAGE] = language.code }
    }

    suspend fun saveReadingTheme(theme: ReadingTheme) {
        context.readerPrefsDataStore.edit { it[Keys.READING_THEME] = theme.key }
    }

    suspend fun savePageFlipStyle(style: PageFlipStyle) {
        context.readerPrefsDataStore.edit { it[Keys.PAGE_FLIP_STYLE] = style.key }
    }

    suspend fun saveBrightness(brightness: Float) {
        context.readerPrefsDataStore.edit { it[Keys.BRIGHTNESS] = brightness.toDouble().coerceIn(0.15, 1.0) }
    }

    suspend fun saveKeepScreenOn(keepOn: Boolean) {
        context.readerPrefsDataStore.edit { it[Keys.KEEP_SCREEN_ON] = keepOn }
    }

    suspend fun syncFromProfile(profile: ReaderProfile) {
        context.readerPrefsDataStore.edit {
            it[Keys.LANGUAGE] = AppLanguage.fromCode(profile.language).code
            it[Keys.READING_THEME] = ReadingTheme.fromKey(profile.readingTheme).key
            it[Keys.PAGE_FLIP_STYLE] = PageFlipStyle.fromKey(profile.pageFlipStyle).key
            it[Keys.BRIGHTNESS] = profile.brightness.coerceIn(0.15, 1.0)
            it[Keys.KEEP_SCREEN_ON] = profile.keepScreenOn
        }
    }
}
