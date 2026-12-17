package com.buildsession.betterYAMF.manager.broadcastreceiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Non-exported receiver for the internal restore alarm. Keeping this separate
 * from the exported BOOT_COMPLETED receiver prevents other apps from waking the
 * process or starting the sidebar.
 */
class SidebarRestoreReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_RESTORE_SIDEBAR = "com.buildsession.betterYAMF.action.RESTORE_SIDEBAR"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_RESTORE_SIDEBAR) return
        val pending = goAsync()
        SidebarBootLauncher.launch(context.applicationContext, pending, isRestore = true)
    }
}
