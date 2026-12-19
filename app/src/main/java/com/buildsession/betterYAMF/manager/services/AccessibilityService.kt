package com.buildsession.betterYAMF.manager.services

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import com.buildsession.betterYAMF.common.ConfigStore
import com.buildsession.betterYAMF.manager.sidebar.SidebarService

/**
 * Empty, self-scoped accessibility service used only as a system-bound
 * keep-alive for the sidebar process (same approach as YAMFsquared/reYAMF).
 * It never reads window content and only listens to its own package.
 */
class AccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        val config = ConfigStore.readCached()
            ?: runCatching { ConfigStore.read() }.getOrNull()
        if (config?.enableSidebar == true) {
            runCatching {
                startService(Intent(this, SidebarService::class.java))
            }.onFailure {
                Log.w("BetterYAMF", "Unable to start sidebar from accessibility service", it)
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}
}
