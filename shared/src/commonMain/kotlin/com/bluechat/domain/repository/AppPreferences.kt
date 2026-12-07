package com.bluechat.domain.repository

import kotlinx.coroutines.flow.Flow

/**
 * The user's settings. This install's identity is not one of them: it is a key pair since M3,
 * see [com.bluechat.domain.identity.LocalIdentity].
 */
interface AppPreferences {

    val displayName: Flow<String>
    val themePreference: Flow<ThemePreference>
    suspend fun setDisplayName(name: String)
    suspend fun setThemePreference(theme: ThemePreference)
}

enum class ThemePreference {
    System,
    Light,
    Dark,
}
