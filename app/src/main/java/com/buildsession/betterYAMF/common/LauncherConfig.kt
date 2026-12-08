package com.buildsession.betterYAMF.common

import android.content.Context
import android.content.Intent
import com.buildsession.betterYAMF.xposed.hook.HookLauncher
import com.buildsession.betterYAMF.xposed.services.YAMFManager

private val LAUNCHER_PACKAGES = listOf(
    "com.motorola.launcher3",
    "com.android.launcher3",
    "com.google.android.apps.nexuslauncher"
)

/**
 * Pushes the live settings to the launcher process.
 *
 * The launcher is not the module itself, so the values it needs for the corner
 * gesture have to be sent explicitly whenever one of them changes.
 */
fun Context.pushLauncherConfig() {
    val live = ConfigStore.read()

    val payload = Intent(HookLauncher.ACTION_RECEIVE_LAUNCHER_CONFIG).apply {
        putExtra(HookLauncher.EXTRA_HOOK_RECENT, live.hookLauncher.hookRecents)
        putExtra(HookLauncher.EXTRA_WINDOW_WIDTH, live.defaultWindowWidth)
        putExtra(HookLauncher.EXTRA_WINDOW_HEIGHT, live.defaultWindowHeight)
        putExtra(HookLauncher.EXTRA_HOOK_TASKBAR, live.hookLauncher.hookTaskbar)
        putExtra(HookLauncher.EXTRA_HOOK_POPUP, live.hookLauncher.hookPopup)
        putExtra(HookLauncher.EXTRA_HOOK_TRANSIENT_TASKBAR, live.hookLauncher.hookTransientTaskbar)
        putExtra(HookLauncher.EXTRA_DROP_CORNER, live.dropCorner)
        putExtra(HookLauncher.EXTRA_GESTURE_UP, live.gestureUpPercent)
        putExtra(HookLauncher.EXTRA_GESTURE_SIDE, live.gestureSidePercent)
    }

    LAUNCHER_PACKAGES.forEach { pkg ->
        runCatching { sendBroadcast(Intent(payload).apply { `package` = pkg }) }
    }
}
