package com.bluechat.data.system

import com.bluechat.domain.repository.AppRestarter

/** iOS gives an app no supported way to relaunch itself, so the person is asked to. */
class IosAppRestarter : AppRestarter {
    override val canRestart = false
    override fun restart() = Unit
}
