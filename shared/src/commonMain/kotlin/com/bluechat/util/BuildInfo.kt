package com.bluechat.util

/**
 * Whether this is a debug build: what the developer runs, never what users get.
 *
 * Android: the shared library's own `BuildConfig.DEBUG`, which Gradle builds in the same
 * variant as the app. iOS: whether Kotlin/Native compiled a debug binary, which is what
 * Xcode's Debug configuration asks for.
 *
 * For anything that must never reach users: demo mode now, and at F0 the database's
 * wipe-on-schema-change (see `DatabaseFactory`).
 */
expect val isDebugBuild: Boolean
