package com.buildsession.betterYAMF.xposed.hook

import android.content.Context
import android.content.Intent
import android.content.pm.IPackageManager
import android.os.Build
import android.os.IBinder
import com.buildsession.betterYAMF.BuildConfig
import com.buildsession.betterYAMF.xposed.services.UserService
import com.buildsession.betterYAMF.xposed.services.YAMFManager
import com.buildsession.betterYAMF.xposed.utils.Instances
import com.buildsession.betterYAMF.xposed.utils.log
import com.github.kyuubiran.ezxhelper.init.EzXHelperInit
import com.github.kyuubiran.ezxhelper.utils.findMethod
import com.github.kyuubiran.ezxhelper.utils.hookAfter
import com.github.kyuubiran.ezxhelper.utils.hookBefore
import com.qauxv.util.Initiator
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.IXposedHookZygoteInit
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.XposedHelpers.findAndHookMethod
import de.robv.android.xposed.callbacks.XC_LoadPackage
import kotlin.concurrent.thread


class HookSystem : IXposedHookZygoteInit, IXposedHookLoadPackage {
    companion object {
        private const val TAG = "reYAMF_HookSystem"
        private const val API_37 = 37

        // The InputMonitor callback runs on every focus change. If mDisplayId is
        // missing on a given ROM, log the first failure only instead of flooding
        // the Xposed log on each requestFocus().
        private var requestFocusErrorLogged = false
        // Set by WindowManagerService.setHideOverlayWindows for the duration of
        // that call: true only when the app asking to hide overlays lives on a
        // YAMF-managed virtual display. Prevents exempting YAMF overlays from
        // main-display apps while keeping the sidebar visible over hosted apps.
        private val overlayHideFromManagedDisplay = ThreadLocal<Boolean?>()
        @Volatile
        private var wmsHideOverlayHookInstalled = false

        private fun windowDisplayId(windowState: Any): Int {
            runCatching {
                val dc = XposedHelpers.getObjectField(windowState, "mDisplayContent")
                XposedHelpers.getIntField(dc, "mDisplayId")
            }.onSuccess { return it }
            runCatching {
                XposedHelpers.callMethod(windowState, "getDisplayId") as? Int
            }.onSuccess { if (it != null) return it }
            return -1
        }

        private fun ownAppUid(): Int = runCatching {
            Instances.systemContext.packageManager
                .getPackageInfo(BuildConfig.APPLICATION_ID, 0).applicationInfo?.uid ?: -1
        }.getOrDefault(-1)

        private fun hidingOverlayWindows(wms: Any): List<Any?> = runCatching {
            (XposedHelpers.getObjectField(wms, "mHidingNonSystemOverlayWindows") as? Collection<*>)
                ?.toList() ?: emptyList()
        }.getOrDefault(emptyList())

        private fun isManagedHidingWindow(windowState: Any?): Boolean {
            if (windowState == null) return false
            val displayId = windowDisplayId(windowState)
            return displayId > 0 && YAMFManager.isManagedDisplay(displayId)
        }
    }

    override fun initZygote(startupParam: IXposedHookZygoteInit.StartupParam) {
        // This runs in the zygote: an exception escaping here would break every
        // process forked afterwards, so it must always be contained.
        runCatching {
            EzXHelperInit.initZygote(startupParam)
        }.onFailure {
            log(TAG, "EzXHelperInit.initZygote failed; hooks may miss helper state", it)
        }
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != "android") return

        // Last-resort safety net: hooks run inside system_server, where any
        // uncaught Throwable can take the whole phone down. Each step below is
        // already wrapped on its own, so one broken reflection lookup only
        // disables that hook and never the remaining ones.
        runCatching {
            installSystemHooks(lpparam)
        }.onFailure {
            log(TAG, "Unexpected failure while installing system_server hooks; continuing", it)
        }
    }

    private fun installSystemHooks(lpparam: XC_LoadPackage.LoadPackageParam) {
        runCatching {
            EzXHelperInit.initHandleLoadPackage(lpparam)
        }.onFailure {
            log(TAG, "EzXHelperInit.initHandleLoadPackage failed; continuing", it)
        }

        runCatching {
            Initiator.init(lpparam.classLoader)
        }.onFailure {
            log(TAG, "Initiator.init failed; hidden-API helpers may be unavailable", it)
        }

        // The UI fixes now contain only conservative config/icon handling and are safe on API 37.
        runCatching {
            WindowUiFixes.init()
        }.onFailure {
            log(TAG, "WindowUiFixes init failed, continuing without optional UI fixes", it)
        }

        // Android 17/API 37: do not install Smooth Native Freeform WMS hooks.
        // Legacy VirtualDisplay keeps AppWindow's direct HyperOS-like drag/swipe/resize gestures.
        if (Build.VERSION.SDK_INT < API_37) {
            runCatching {
                FreeformHook.init(lpparam.classLoader)
            }.onFailure {
                log(TAG, "FreeformHook init failed, but continuing for legacy support", it)
            }
        } else {
            XposedBridge.log("$TAG: API ${Build.VERSION.SDK_INT}: safe legacy mode; native-freeform hooks disabled")
        }

        var serviceManagerHook: XC_MethodHook.Unhook? = null
        runCatching {
            serviceManagerHook = findMethod("android.os.ServiceManager") {
                name == "addService"
            }.hookBefore { param ->
                runCatching {
                    if (param.args.getOrNull(0) != "package") return@runCatching

                    // addService(String, IBinder): args[1] is normally the local
                    // PackageManagerService instance, but it is not guaranteed to be
                    // an IPackageManager (test/alternate services are not). The old
                    // hard cast could throw inside system_server, so look it up safely.
                    val pms = param.args.getOrNull(1) as? IPackageManager
                    // "package" is registered exactly once during boot: drop the hook
                    // now, even if the service object is unexpected.
                    serviceManagerHook?.unhook()
                    if (pms == null) {
                        log(TAG, "ServiceManager.addService(\"package\") had an unexpected service object; UserService not started")
                        return@runCatching
                    }

                    thread {
                        runCatching {
                            UserService.register(pms)
                        }.onFailure {
                            log(TAG, "UserService failed to start", it)
                        }
                    }
                }.onFailure {
                    log(TAG, "ServiceManager.addService hook failed; continuing", it)
                }
            }
        }.onFailure {
            log(TAG, "Unable to hook ServiceManager.addService; UserService will not start", it)
        }

        var activityManagerServiceSystemReadyHook: XC_MethodHook.Unhook? = null
        runCatching {
            activityManagerServiceSystemReadyHook = findMethod("com.android.server.am.ActivityManagerService") {
                name == "systemReady"
            }.hookAfter { param ->
                // The whole callback is guarded: during AMS.systemReady() a throw
                // means a boot loop, no matter how optional the failing step is.
                runCatching {
                    activityManagerServiceSystemReadyHook?.unhook()
                    YAMFManager.activityManagerService = param.thisObject

                    // YAMFManager.systemReady() includes Instances.init(): protect it
                    // separately so a single missing service does not skip the rest of
                    // this callback (version guard, API 37 safe mode, final log).
                    val systemReadySucceeded = runCatching {
                        YAMFManager.systemReady()
                    }.onFailure {
                        log(TAG, "YAMFManager.systemReady failed; continuing with degraded YAMF services", it)
                    }.isSuccess

                    // After Instances.init() (inside systemReady), warn if the app was
                    // updated while system_server kept running the old injected code.
                    warnIfInjectedVersionMismatch()

                    // An older saved Smooth Native Freeform selection must not reactivate the unsafe API 37
                    // path. Persist VirtualDisplay mode before any window is opened.
                    if (systemReadySucceeded && Build.VERSION.SDK_INT >= API_37 && YAMFManager.config.windowMode != 0) {
                        YAMFManager.config.windowMode = 0
                        runCatching { YAMFManager.persistCurrentConfig() }.onFailure { error ->
                            log(TAG, "Unable to persist API 37 safe legacy mode", error)
                        }
                    }

                    XposedBridge.log("$TAG: System ready, reYAMF services initialized.")
                }.onFailure {
                    log(TAG, "ActivityManagerService.systemReady post-hook failed; continuing", it)
                }
            }
        }.onFailure {
            log(TAG, "Unable to hook ActivityManagerService.systemReady; YAMF services will not start", it)
        }

        runCatching {
            findMethod("com.android.server.am.ActivityManagerService") {
                name == "checkBroadcastFromSystem"
            }.hookBefore { param ->
                runCatching {
                    // Keep the neutralization of the reYAMF-only launcher config
                    // broadcast, but never assume args[0] is an Intent: a signature
                    // change used to throw a ClassCastException inside system_server.
                    val intent = param.args.getOrNull(0) as? Intent ?: return@runCatching
                    if (intent.action == HookLauncher.ACTION_RECEIVE_LAUNCHER_CONFIG)
                        param.result = Unit
                }.onFailure {
                    log(TAG, "ActivityManagerService checkBroadcastFromSystem hook failed", it)
                }
            }
        }.onFailure {
            log(TAG, "Unable to hook ActivityManagerService.checkBroadcastFromSystem", it)
        }

        runCatching {
            findMethod("com.android.server.am.BroadcastController") {
                name == "checkBroadcastFromSystem"
            }.hookBefore { param ->
                runCatching {
                    val intent = param.args.getOrNull(0) as? Intent ?: return@runCatching
                    if (intent.action == HookLauncher.ACTION_RECEIVE_LAUNCHER_CONFIG)
                        param.result = Unit
                }.onFailure {
                    log(TAG, "BroadcastController checkBroadcastFromSystem hook failed", it)
                }
            }
        }.onFailure {
            log(TAG, "Unable to hook BroadcastController.checkBroadcastFromSystem", it)
        }

        runCatching {
            // Android 14 WMS tracks apps that set HIDE_NON_SYSTEM_OVERLAY_WINDOWS
            // in mHidingNonSystemOverlayWindows and calls
            // setForceHideNonSystemOverlayWindowIfNeeded() for every window. Hook
            // the real WMS methods that decide this so the exemption can be scoped
            // to apps hosted on a managed YAMF virtual display instead of being
            // applied globally by owning package (which defeated main-display
            // anti-overlay protection).
            runCatching {
                val wmsClass = XposedHelpers.findClass(
                    "com.android.server.wm.WindowManagerService",
                    lpparam.classLoader
                )

                val updateHooks = XposedBridge.hookAllMethods(
                    wmsClass,
                    "updateNonSystemOverlayWindowsVisibilityIfNeeded",
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            runCatching {
                                val wms = param.thisObject
                                val changedWindow = param.args.getOrNull(0)
                                val hideNow = changedWindow != null && runCatching {
                                    XposedHelpers.callMethod(
                                        changedWindow, "hideNonSystemOverlayWindowsWhenVisible"
                                    ) as? Boolean ?: false
                                }.getOrDefault(false)
                                val existing = hidingOverlayWindows(wms)
                                val effective = ArrayList<Any?>()
                                existing.forEach { if (it !== changedWindow) effective.add(it) }
                                if (hideNow && changedWindow != null) effective.add(changedWindow)
                                overlayHideFromManagedDisplay.set(
                                    effective.isNotEmpty() && effective.all(::isManagedHidingWindow)
                                )
                            }.onFailure {
                                overlayHideFromManagedDisplay.set(false)
                                log(TAG, "updateNonSystemOverlayWindowsVisibilityIfNeeded hook failed", it)
                            }
                        }

                        override fun afterHookedMethod(param: MethodHookParam) {
                            overlayHideFromManagedDisplay.remove()
                        }
                    }
                )

                val addHooks = XposedBridge.hookAllMethods(
                    wmsClass,
                    "addWindow",
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            runCatching {
                                val hidden = hidingOverlayWindows(param.thisObject)
                                overlayHideFromManagedDisplay.set(
                                    hidden.isNotEmpty() && hidden.all(::isManagedHidingWindow)
                                )
                            }.onFailure {
                                overlayHideFromManagedDisplay.set(false)
                                log(TAG, "addWindow overlay scope hook failed", it)
                            }
                        }

                        override fun afterHookedMethod(param: MethodHookParam) {
                            overlayHideFromManagedDisplay.remove()
                        }
                    }
                )

                wmsHideOverlayHookInstalled = updateHooks.isNotEmpty()
                if (wmsHideOverlayHookInstalled) {
                    log(TAG, "Overlay scope hooks installed (addWindow=${addHooks.isNotEmpty()})")
                } else {
                    log(TAG, "WMS.updateNonSystemOverlayWindowsVisibilityIfNeeded not found; overlay scope fallback")
                }
            }.onFailure {
                wmsHideOverlayHookInstalled = false
                log(TAG, "Unable to hook WMS overlay visibility scoping", it)
            }

            // Apps like Settings set HIDE_NON_SYSTEM_OVERLAY_WINDOWS, which makes
            // WMS hide every third-party overlay globally, including the YAMF
            // sidebar. Keep the app's flag active for third-party overlays and
            // exempt only YAMF's own overlay windows, only when the hide request
            // came from an app hosted on a managed virtual display. Main-display
            // apps therefore keep the anti-overlay protection they requested.
            val windowStateClass = XposedHelpers.findClass(
                "com.android.server.wm.WindowState",
                lpparam.classLoader
            )
            XposedBridge.hookAllMethods(
                windowStateClass,
                "setForceHideNonSystemOverlayWindowIfNeeded",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        runCatching {
                            if (param.args.getOrNull(0) != true) return@runCatching
                            val windowState = param.thisObject ?: return@runCatching
                            val attrs = runCatching {
                                XposedHelpers.getObjectField(windowState, "mAttrs")
                            }.getOrNull()
                            val owningPackage = runCatching {
                                XposedHelpers.callMethod(windowState, "getOwningPackage") as? String
                            }.getOrNull() ?: attrs?.let {
                                runCatching {
                                    XposedHelpers.getObjectField(it, "packageName") as? String
                                }.getOrNull()
                            }
                            val owningUid = runCatching {
                                XposedHelpers.callMethod(windowState, "getOwningUid") as? Int
                            }.getOrNull() ?: attrs?.let {
                                runCatching { XposedHelpers.getIntField(it, "uid") }.getOrNull()
                            }
                            val ownUid = ownAppUid()
                            val isOwn = if (ownUid > 0 && owningUid != null) {
                                owningUid == ownUid
                            } else {
                                owningPackage == BuildConfig.APPLICATION_ID
                            }
                            if (!isOwn) return@runCatching
                            val scope = overlayHideFromManagedDisplay.get()
                            val allowed = scope == true ||
                                (scope == null && !wmsHideOverlayHookInstalled)
                            if (allowed) param.args[0] = false
                        }.onFailure {
                            log(TAG, "setForceHideNonSystemOverlayWindowIfNeeded hook failed", it)
                        }
                    }
                }
            )
        }.onFailure {
            log(TAG, "Unable to hook WindowState.setForceHideNonSystemOverlayWindowIfNeeded", it)
        }

        runCatching {
            val activityTaskManagerServiceClass = XposedHelpers.findClass(
                "com.android.server.wm.ActivityTaskManagerService",
                lpparam.classLoader
            )
            val hooks = XposedBridge.hookAllMethods(
                activityTaskManagerServiceClass,
                "startActivityAsUser",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        runCatching {
                            val args = param.args
                            val types = (param.method as? java.lang.reflect.Method)?.parameterTypes
                                ?: return@runCatching
                            var intent: Intent? = null
                            var callingPackage: String? = null
                            var resultTo: IBinder? = null
                            var requestCode = -1
                            var userId = 0
                            var stringCount = 0
                            var intCount = 0
                            for (i in types.indices) {
                                val value = args.getOrNull(i)
                                when (types[i]) {
                                    Intent::class.java -> intent = value as? Intent
                                    String::class.java -> {
                                        if (stringCount == 0) callingPackage = value as? String
                                        stringCount++
                                    }
                                    IBinder::class.java -> resultTo = value as? IBinder
                                    Int::class.javaPrimitiveType -> {
                                        when (intCount) {
                                            0 -> requestCode = (value as? Int) ?: -1
                                            2 -> userId = (value as? Int) ?: 0
                                        }
                                        intCount++
                                    }
                                }
                            }
                            if (intent != null && callingPackage != null && resultTo != null &&
                                YAMFManager.handleExternalActivityStart(
                                    intent, callingPackage, resultTo, requestCode, userId
                                )
                            ) {
                                // URL/activity link from a hosted app: return
                                // START_SUCCESS without entering ActivityStarter at all.
                                param.result = 0
                            }
                        }.onFailure {
                            log(TAG, "External launch service hook failed", it)
                        }
                    }
                }
            )
            log(TAG, "ActivityTaskManagerService.startActivityAsUser external link hook installed=${hooks.isNotEmpty()} (${hooks.size})")
        }.onFailure {
            log(TAG, "Unable to hook ActivityTaskManagerService.startActivityAsUser for external links", it)
        }

        runCatching {
            val activityRecordClass = XposedHelpers.findClass(
                "com.android.server.wm.ActivityRecord",
                lpparam.classLoader
            )
            XposedBridge.hookAllMethods(
                activityRecordClass,
                "finishIfPossible",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        runCatching {
                            val record = param.thisObject ?: return@runCatching
                            val displayId = XposedHelpers.callMethod(record, "getDisplayId") as? Int
                                ?: return@runCatching
                            val taskId = runCatching {
                                XposedHelpers.callMethod(record, "getRootTaskId") as? Int
                            }.getOrNull() ?: -1
                            if (!YAMFManager.consumeSyntheticBackForRoot(displayId, taskId)) {
                                return@runCatching
                            }
                            val task = XposedHelpers.callMethod(record, "getTask")
                                ?: return@runCatching
                            // Walk activities below this one and check whether any
                            // non-finishing activity would remain after this finish.
                            var below = XposedHelpers.callMethod(task, "getActivityBelow", record)
                            var hasLiveBelow = false
                            var guard = 0
                            while (below != null && guard++ < 32) {
                                val finishing = runCatching {
                                    XposedHelpers.getBooleanField(below, "finishing")
                                }.getOrDefault(false)
                                if (!finishing) {
                                    hasLiveBelow = true
                                    break
                                }
                                below = XposedHelpers.callMethod(task, "getActivityBelow", below)
                            }
                            if (!hasLiveBelow) {
                                // No more in-app history: keep the hosted activity
                                // and the floating window alive.
                                param.result = 0 // ActivityRecord.FINISH_RESULT_CANCELLED
                            }
                        }.onFailure {
                            log(TAG, "Back-finish suppression hook failed", it)
                        }
                    }
                }
            )
        }.onFailure {
            log(TAG, "Unable to hook ActivityRecord.finishIfPossible; back button may close apps", it)
        }

        runCatching {
            val clazz = XposedHelpers.findClass(
                "com.android.server.wm.InputMonitor",
                lpparam.classLoader
            )

            findAndHookMethod(
                clazz,
                "requestFocus",
                android.os.IBinder::class.java,
                String::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        runCatching {
                            val displayId = XposedHelpers.getIntField(param.thisObject, "mDisplayId")
                            YAMFManager.onFocusedDisplayChanged(displayId)
                        }.onFailure {
                            if (!requestFocusErrorLogged) {
                                requestFocusErrorLogged = true
                                log(TAG, "InputMonitor.requestFocus pre-hook failed; focus tracking degraded (logged once)", it)
                            }
                        }
                    }
                }
            )
        }.onFailure {
            log(TAG, "Unable to hook InputMonitor.requestFocus; focus tracking disabled", it)
        }
    }

    /**
     * Guards case (a) of audit section 2.3: the app is updated while system_server
     * keeps running the previously injected module code. The comparison is made
     * with the *installed* package (PackageManager), not with the module on disk,
     * so no extra I/O happens during boot.
     *
     * A mismatch is only logged: hooking the old code is still better than
     * aborting systemReady or leaving the system without YAMF services.
     */
    private fun warnIfInjectedVersionMismatch() {
        val systemContext = runCatching {
            if (Instances.isInitialized) {
                Instances.systemContext
            } else {
                // Instances.init() threw halfway: fall back to the AMS context so the
                // guard still runs. If even this fails, skip the check (never abort).
                XposedHelpers.getObjectField(YAMFManager.activityManagerService, "mContext") as? Context
            }
        }.getOrNull()

        if (systemContext == null) {
            XposedBridge.log("$TAG: WARNING could not resolve the system context; skipping module version check")
            return
        }

        runCatching {
            // The installed side gives the real APK version. `PackageInfo.versionCode`
            // is deprecated since API 28 and minSdk is 33, so `longVersionCode` is the
            // safe accessor here; the injected side is compared against
            // BuildConfig.VERSION_CODE, which this module generates (buildConfig = true,
            // already exposed through IYAMFManager.getVersionCode()).
            val packageInfo = systemContext.packageManager.getPackageInfo(BuildConfig.APPLICATION_ID, 0)
            val installedVersionCode = packageInfo.longVersionCode
            val installedVersionName = packageInfo.versionName
            val injectedVersionCode = BuildConfig.VERSION_CODE.toLong()

            // PackageManager exposes no build-time field, so BuildConfig.BUILD_TIME
            // cannot be compared directly with the installed APK (it is only compiled
            // into the injected code). It is logged for diagnosis; versionCode/versionName
            // are the canonical mismatch signals and are bumped by CI on every release.
            if (installedVersionCode != injectedVersionCode || installedVersionName != BuildConfig.VERSION_NAME) {
                XposedBridge.log(
                    "$TAG: WARNING module version mismatch: injected code is " +
                        "${BuildConfig.VERSION_NAME} (code=$injectedVersionCode, buildTime=${BuildConfig.BUILD_TIME}) " +
                        "but the installed app is $installedVersionName (code=$installedVersionCode, " +
                        "lastUpdateTime=${packageInfo.lastUpdateTime}). The app was updated without " +
                        "restarting system_server, so old hooks stay active until reboot; rebooting is recommended."
                )
            } else {
                XposedBridge.log(
                    "$TAG: module version check OK: injected ${BuildConfig.VERSION_NAME} " +
                        "(code=$injectedVersionCode) matches the installed app"
                )
            }
        }.onFailure {
            XposedBridge.log("$TAG: WARNING module version check failed; continuing: ${it.message}")
        }
    }
}
