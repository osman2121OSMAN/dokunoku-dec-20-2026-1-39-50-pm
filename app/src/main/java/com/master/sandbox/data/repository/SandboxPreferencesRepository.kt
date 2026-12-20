package com.master.sandbox.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.master.sandbox.domain.model.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.sandboxDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "sandbox_preferences"
)

class SandboxPreferencesRepository(context: Context) {

    private val dataStore = context.applicationContext.sandboxDataStore

    val themeModeFlow: Flow<ThemeMode> = dataStore.data.map { prefs ->
        ThemeMode.fromString(prefs[KEY_THEME_MODE])
    }

    val defaultIterationsFlow: Flow<Int> = dataStore.data.map { prefs ->
        prefs[KEY_DEFAULT_ITERATIONS] ?: DEFAULT_BENCHMARK_ITERATIONS
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { prefs ->
            prefs[KEY_THEME_MODE] = mode.name
        }
    }

    suspend fun setDefaultIterations(iterations: Int) {
        dataStore.edit { prefs ->
            prefs[KEY_DEFAULT_ITERATIONS] = iterations
        }
    }

    companion object {
        private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        private val KEY_DEFAULT_ITERATIONS = intPreferencesKey("default_iterations")
        const val DEFAULT_BENCHMARK_ITERATIONS = 500_000
    }
}
