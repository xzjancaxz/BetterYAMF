package com.buildsession.betterYAMF.manager.broadcastreceiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import com.buildsession.betterYAMF.common.ConfigStore
import com.buildsession.betterYAMF.common.gson
import com.buildsession.betterYAMF.common.model.Config
import com.buildsession.betterYAMF.manager.services.YAMFManagerProxy
import com.buildsession.betterYAMF.manager.sidebar.SidebarService

object SidebarBootLauncher {
    private const val TAG = "BetterYAMFBoot"
    private const val MAX_ATTEMPTS = 10
    private const val RETRY_DELAY_MS = 500L
    private const val CACHE_ATTEMPTS = 3

    fun launch(app: Context, pending: BroadcastReceiver.PendingResult?, isRestore: Boolean) {
        if (!Settings.canDrawOverlays(app)) {
            runCatching { pending?.finish() }
            return
        }
        val handler = Handler(Looper.getMainLooper())
        val runnable = object : Runnable {
            private var retries = 0
            private var finished = false

            private fun finish() {
                if (finished) return
                finished = true
                runCatching { pending?.finish() }
            }

            private fun startWith(config: Config, source: String) {
                if (config.enableSidebar && (isRestore || config.launchSideBarAtBoot)) {
                    runCatching {
                        app.startService(Intent(app, SidebarService::class.java))
                    }.onFailure { Log.w(TAG, "Unable to start sidebar ($source)", it) }
                }
                finish()
            }

            override fun run() {
                val json = runCatching { YAMFManagerProxy.configJson }.getOrNull()
                if (!json.isNullOrBlank() && json != "{}") {
                    val config = runCatching { gson.fromJson(json, Config::class.java) }.getOrNull()
                    if (config != null) {
                        startWith(config, "module")
                        return
                    }
                }
                // If the module binder is slow, fall back to the last config the
                // module successfully accepted instead of giving up silently.
                val cached = ConfigStore.readCached()
                if (cached != null && retries >= CACHE_ATTEMPTS - 1) {
                    startWith(cached, "cache")
                    return
                }
                if (retries++ < MAX_ATTEMPTS) {
                    handler.postDelayed(this, RETRY_DELAY_MS)
                } else if (cached != null) {
                    startWith(cached, "cache")
                } else {
                    finish()
                }
            }
        }
        handler.post(runnable)
    }
}
