package com.bluechat.domain.repository

/**
 * Starting the app over, after its identity has been imported or removed (design §6.3, M5).
 *
 * The identity is read once, at startup: `KeyPairIdentity` holds the private key in a field and
 * Koin hands out one instance for the life of the process. Replacing the stored key therefore
 * changes nothing that is already running -- the handshake would keep announcing the old peer id
 * while the database described the new one. Rather than make every holder of an identity
 * re-read it, and drop every live link to match, the app starts over.
 */
interface AppRestarter {
    /**
     * Whether [restart] can do it. False on iOS, which gives an app no way to relaunch itself:
     * calling `exit` there looks like a crash to the person and is grounds for rejection. The
     * screen must then ask them to close and reopen the app.
     */
    val canRestart: Boolean

    /** Does not return when [canRestart]. */
    fun restart()
}
