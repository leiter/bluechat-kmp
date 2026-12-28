package com.bluechat.data.db

import androidx.room.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import com.bluechat.util.isDebugBuild
import kotlinx.coroutines.IO

/**
 * No migrations are registered, by design -- see the schema policy on [ChatDatabase].
 *
 * `dropAllTables = true` makes the wipe total rather than leaving orphaned tables behind,
 * which matters because tables get *removed* in this phase (B1 absorbs `favorite_devices`).
 *
 * This single call also covers downgrades, and it must stay a single call. Adding
 * `fallbackToDestructiveMigrationOnDowngrade` alongside it looks additive but is not: both
 * write Room's one `requireMigration` flag, and the downgrade variant sets it back to `true`.
 * Having both silently disabled the fallback entirely, and the app died on launch with
 * "A migration from 6 to 7 was required but not found" -- the very error this is here to
 * prevent. Caught on a device, not by the test suite, which never opens an older database.
 *
 * TODO(F0, release prep only): the wipe is still unconditional *for debug builds*, which is the
 *  intention. A release build no longer reaches it -- [refuseToWipeARelease] stops first (the
 *  tripwire decided on 2026-12-28). What remains for F0 is the actual chain: the wipe must
 *  become debug-only in the sense of release builds *migrating* rather than refusing to start.
 *  The build-variant value this needs now exists: `com.bluechat.util.isDebugBuild` (shared
 *  library's `BuildConfig.DEBUG` on Android, `Platform.isDebugBinary` on iOS). It is not
 *  applied here yet, because until the migration chain starts a release build would then
 *  crash on any schema bump instead of wiping. At F0:
 *
 *    - debug   -> `fallbackToDestructiveMigration`, as now;
 *    - release -> `addMigrations(...)` only, with a **missing migration failing the build**
 *                 rather than degrading into a wipe.
 *
 *  Tracked in claude-mem `deferred-debts`, and in the roadmap's Deferred section as a
 *  release gate.
 *
 * TODO(F0, release prep only): keep a populated `.db` snapshot per schema version alongside the exported
 *  JSON in `shared/schemas/`. Two jobs: migrating a real old database forward is the only
 *  honest test of a chain, and a ready-made database saves every test from seeding by hand.
 *  Snapshots must come from a reproducible fixture builder, not be pulled off a phone -- and
 *  a database copied off a device reads empty unless its `-wal` is checkpointed in first.
 */
fun createDatabase(
    builder: RoomDatabase.Builder<ChatDatabase>,
    isDebug: Boolean = isDebugBuild,
): ChatDatabase {
    refuseToWipeARelease(isDebug)
    return builder
        .fallbackToDestructiveMigration(dropAllTables = true)
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .build()
}

/**
 * The F0 tripwire (decided 2026-12-28): a release build refuses to open the database at all,
 * rather than wiping somebody's conversations on the next schema bump.
 *
 * **This deliberately does nothing today.** There is no release configuration, so every build
 * that exists is a debug build and takes the wipe as before. It exists because the rest of F0 --
 * the migration chain, the snapshots -- is waiting for release *and should be*: a migration from
 * 16 to 17 can only ever run on a device that was once on 16, and none outside the three test
 * phones ever will be, so every migration written before the schema settles is dead code. The
 * schema moved 15 -> 16 -> 17 in two days this week.
 *
 * What is not safe to defer is *remembering*. "Before release" is not a date, and the failure
 * being deferred is the worst one here: a release APK erasing a real person's history as
 * silently as it erases ours. So the deferral is enforced instead of noted -- the first release
 * build anybody runs stops here, with the thing that must be done named in the message.
 *
 * Remove this when `addMigrations(...)` is registered for release builds, not before, and not by
 * passing `isDebug = true` from anything that ships.
 */
private fun refuseToWipeARelease(isDebug: Boolean) {
    if (isDebug) return
    error(
        "F0 is not done: this build is not a debug build, and the database is still configured " +
            "to wipe itself on a schema change (fallbackToDestructiveMigration). Shipping it " +
            "would erase a real user's conversations on the next schema bump, silently. " +
            "Register a migration chain for release builds before building one -- see " +
            "doc/roadmap.md, F0."
    )
}
