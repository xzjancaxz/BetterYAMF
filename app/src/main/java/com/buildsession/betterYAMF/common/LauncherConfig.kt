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
 * Values adjusted in this session.
 *
 * The system process that stores the config only knows the fields of the build
 * it was started with, so a freshly added setting would be dropped on its way
 * back and the launcher would keep the old value until a reboot. Keeping the
 * last choice here lets it reach the launcher immediately.
 */
object GestureTuning {
    var upPercent: Int? = null
    var sidePercent: Int? = null
}

/**
 * Pushes the live settings to the launcher process.
 *
 * The launcher is not the module itself, so the values it needs for the corner
 * gesture have to be sent explicitly whenever one of them changes.
 */
/**
 * Launcher configuration is now pushed exclusively by system_server inside
 * [YAMFManager.updateConfig] (with the per-boot bridge token), so the app no
 * longer needs to send an unauthenticated broadcast. Kept as a no-op hook for
 * existing call sites until they are cleaned up.
 */
@Suppress("UNUSED_PARAMETER")
fun Context.pushLauncherConfig() {
    // system_server broadcasts the live config to launchers after updateConfig.
}
