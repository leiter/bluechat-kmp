package com.bluechat.util

import kotlin.test.Test
import kotlin.test.assertTrue

class BuildInfoTest {

    /** The unit tests run against the debug variant; a wrong mapping would say release. */
    @Test
    fun `the debug variant knows it is a debug build`() {
        assertTrue(isDebugBuild)
    }
}
