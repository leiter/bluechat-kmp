package com.bluechat.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluechat.demo.DemoModeSettings
import com.bluechat.domain.identity.LocalIdentity
import com.bluechat.domain.repository.AppPreferences
import com.bluechat.domain.repository.ThemePreference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SettingsViewModel(
    private val appPreferences: AppPreferences,
    private val demoMode: DemoModeSettings,
    private val identity: LocalIdentity,
) : ViewModel() {

    private val demoModeEnabled = MutableStateFlow(demoMode.isEnabled)

    val state = combine(
        appPreferences.displayName,
        appPreferences.themePreference,
        demoModeEnabled,
    ) { name, theme, demoEnabled ->
        SettingsUiState(
            displayName = name,
            themePreference = theme,
            demoModeAvailable = demoMode.isAvailable,
            demoModeEnabled = demoEnabled,
            demoModeActive = demoMode.isActive,
            ownFingerprint = identity.fingerprint,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SettingsUiState(ownFingerprint = identity.fingerprint))

    /** Stored now, applied at the next app start: the Bluetooth objects are created once. */
    fun setDemoMode(enabled: Boolean) {
        if (!demoMode.isAvailable) return
        demoMode.setEnabled(enabled)
        demoModeEnabled.value = enabled
    }

    fun updateDisplayName(name: String) {
        viewModelScope.launch {
            appPreferences.setDisplayName(name)
        }
    }

    fun updateThemePreference(theme: ThemePreference) {
        viewModelScope.launch {
            appPreferences.setThemePreference(theme)
        }
    }
}
