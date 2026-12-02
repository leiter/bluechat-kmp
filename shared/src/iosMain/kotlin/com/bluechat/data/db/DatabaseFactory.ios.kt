package com.bluechat.data.db

import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSUserDomainMask

/**
 * The database lives in `Library/Application Support`, which is the place Apple intends for
 * app-owned data files: it is backed up and never shown to the user.
 *
 * It used to sit at `NSHomeDirectory()/bluechat.db`, the root of the app container. The
 * simulator lets you write there, but a device's sandbox only allows writes inside
 * `Documents`, `Library` and `tmp`, so that path was not safe to rely on outside the simulator.
 * `Application Support` does not exist on a fresh install, so it is created here.
 */
@OptIn(ExperimentalForeignApi::class)
fun getDatabaseBuilder(): RoomDatabase.Builder<ChatDatabase> {
    val directory = NSFileManager.defaultManager.URLForDirectory(
        directory = NSApplicationSupportDirectory,
        inDomain = NSUserDomainMask,
        appropriateForURL = null,
        create = true,
        error = null,
    )
    val dbFilePath = requireNotNull(directory?.path) {
        "Could not create the Application Support directory for the database"
    } + "/bluechat.db"
    return Room.databaseBuilder<ChatDatabase>(
        name = dbFilePath,
    )
}
