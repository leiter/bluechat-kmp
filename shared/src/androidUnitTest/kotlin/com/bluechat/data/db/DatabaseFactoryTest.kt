package com.bluechat.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The F0 tripwire (decided 2026-12-28).
 *
 * Here rather than in `commonTest` for the same reason as the DAO tests: Room's Android builder
 * needs a `Context`, and this has to use the real builder -- the point is what `createDatabase`
 * does with it, so a fake would test nothing.
 */
@RunWith(RobolectricTestRunner::class)
class DatabaseFactoryTest {

    private fun builder() = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        ChatDatabase::class.java,
    )

    @Test
    fun `a debug build is let through`() {
        // Only that it gets *past* the tripwire. Actually opening it is not testable here:
        // `createDatabase` installs `BundledSQLiteDriver`, whose native library Robolectric on
        // this machine cannot load (`UnsatisfiedLinkError: no sqliteJni`), which is why the DAO
        // tests build Room directly instead of going through this function. Room builds lazily,
        // so reaching `build()` without the F0 error is the whole of what this can assert --
        // said plainly, because an assertion on `isOpen` would have passed for the wrong reason
        // (it is false until something queries).
        createDatabase(builder(), isDebug = true)
    }

    @Test
    fun `a release build refuses to open it at all`() {
        // Not "wipes less" -- refuses. While the chain is deferred the only safe release
        // behaviour is not to run, because the alternative is erasing somebody's history on
        // their next upgrade, with no warning and nothing to recover from.
        val failure = assertFailsWith<IllegalStateException> {
            createDatabase(builder(), isDebug = false)
        }
        assertTrue(
            failure.message?.contains("F0") == true,
            "the message must name what has to be done, got: ${failure.message}",
        )
    }

    @Test
    fun `the refusal says why, not just that`() {
        // Whoever meets this will be mid-release and under time pressure. The message has to
        // carry the reason and where to look, or it reads as a bug in the build.
        val message = assertFailsWith<IllegalStateException> {
            createDatabase(builder(), isDebug = false)
        }.message.orEmpty()

        assertTrue(message.contains("erase"), "says what would happen: $message")
        assertTrue(message.contains("roadmap"), "says where to look: $message")
    }
}
