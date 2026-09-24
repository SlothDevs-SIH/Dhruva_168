package com.dhruvaapp.kt.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "dhruva_prefs")

private val KEY_DARK_MODE = booleanPreferencesKey("dark_mode")
private val KEY_LANGUAGE = stringPreferencesKey("language")

/**
 * DataStore-backed persistence for theme/language selection. The RN app
 * has no local persistence at all (no AsyncStorage/MMKV dependency,
 * confirmed by grep) — both reset to their defaults on every restart.
 * This is a deliberate improvement over that gap, not a port of existing
 * behavior — see the migration plan's scope table.
 */
class PrefsRepository(private val context: Context) {
    val isDarkMode: Flow<Boolean> = context.dataStore.data.map { it[KEY_DARK_MODE] ?: true }
    val languageCode: Flow<String> = context.dataStore.data.map { it[KEY_LANGUAGE] ?: "en" }

    suspend fun setDarkMode(value: Boolean) {
        context.dataStore.edit { it[KEY_DARK_MODE] = value }
    }

    suspend fun setLanguageCode(code: String) {
        context.dataStore.edit { it[KEY_LANGUAGE] = code }
    }
}
