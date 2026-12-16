package com.buildsession.betterYAMF.manager.broadcastreceiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import com.buildsession.betterYAMF.common.gson
import com.buildsession.betterYAMF.common.model.Config
import com.buildsession.betterYAMF.manager.services.YAMFManagerProxy
import com.buildsession.betterYAMF.manager.sidebar.SidebarService

class BootReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_RESTORE_SIDEBAR = "com.buildsession.betterYAMF.action.RESTORE_SIDEBAR"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val isBoot = intent.action == Intent.ACTION_BOOT_COMPLETED
        val isRestore = intent.action == ACTION_RESTORE_SIDEBAR
        if (!isBoot && !isRestore) return
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) return

        // At boot the app process can be started before UserService has linked
        // the binder to system_server. Do not parse "{}" as a default config
        // (it would enable and start the sidebar even when disabled): retry
        // briefly for the real config, then decide.
        val pending = goAsync()
        val handler = Handler(Looper.getMainLooper())
        val runnable = object : Runnable {
            private var attempts = 0
            override fun run() {
                val json = runCatching { YAMFManagerProxy.configJson }.getOrNull()
                if (json.isNullOrBlank() || json == "{}") {
                    if (attempts++ < 10) {
                        handler.postDelayed(this, 500L)
                    } else {
                        pending.finish()
                    }
                    return
                }
                val config = runCatching { gson.fromJson(json, Config::class.java) }.getOrNull()
                if (config != null && config.enableSidebar &&
                    (isRestore || config.launchSideBarAtBoot)
                ) {
                    runCatching {
                        app.startService(Intent(app, SidebarService::class.java))
                    }.onFailure { Log.w("BetterYAMFBoot", "Unable to start sidebar", it) }
                }
                pending.finish()
            }
        }
        handler.post(runnable)
    }
}
