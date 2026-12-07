package com.bluechat.presentation.settings

import com.bluechat.domain.repository.ThemePreference

data class SettingsUiState(
    val displayName: String = "Bluechat",
    val themePreference: ThemePreference = ThemePreference.System,
    /** Debug builds only: whether to show the demo-mode section at all. */
    val demoModeAvailable: Boolean = false,
    /** The stored choice, applied at the next app start. */
    val demoModeEnabled: Boolean = false,
    /** Whether this run is in demo mode. Differs from [demoModeEnabled] until a restart. */
    val demoModeActive: Boolean = false,
    /** M3: this install's key fingerprint, to compare before there is any contact to compare with. */
    val ownFingerprint: String = "",
)
