package com.buildsession.betterYAMF.manager.broadcastreceiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val pending = goAsync()
        SidebarBootLauncher.launch(context.applicationContext, pending, isRestore = false)
    }
}
