package com.bikefit.ai.data.settings

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "bikefit_settings")

class SettingsDataStore(private val context: Context) {

    companion object {
        private val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        private val DISCLAIMER_ACCEPTED = booleanPreferencesKey("disclaimer_accepted")
        private val DARK_THEME = booleanPreferencesKey("dark_theme")
    }

    val onboardingCompleted: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[ONBOARDING_COMPLETED] ?: false
    }

    val disclaimerAccepted: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[DISCLAIMER_ACCEPTED] ?: false
    }

    /** Спортивная тёмная тема включена по умолчанию. */
    val darkTheme: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[DARK_THEME] ?: true
    }

    suspend fun setDarkTheme(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[DARK_THEME] = enabled
        }
    }

    suspend fun completeOnboarding(disclaimerAcceptedValue: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[ONBOARDING_COMPLETED] = true
            prefs[DISCLAIMER_ACCEPTED] = disclaimerAcceptedValue
        }
    }
}
