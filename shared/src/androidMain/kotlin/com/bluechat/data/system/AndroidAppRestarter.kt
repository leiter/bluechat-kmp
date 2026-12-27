package com.bluechat.data.system

import android.content.Context
import android.content.Intent
import com.bluechat.domain.repository.AppRestarter
import kotlin.system.exitProcess

/**
 * Relaunches through the launcher intent and ends the process, so every singleton -- the
 * identity above all -- is built again from what is now on disk.
 */
class AndroidAppRestarter(private val context: Context) : AppRestarter {

    override val canRestart = true

    override fun restart() {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        if (intent != null) context.startActivity(intent)
        // Not finishAffinity: the point is to lose the process, and with it the loaded key.
        exitProcess(0)
    }
}
