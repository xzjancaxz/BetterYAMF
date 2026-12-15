package com.buildsession.betterYAMF.xposed.hook

import android.content.res.Configuration
import android.graphics.Rect
import android.view.SurfaceControl
import com.buildsession.betterYAMF.xposed.services.YAMFManager
import com.buildsession.betterYAMF.xposed.utils.log
import com.github.kyuubiran.ezxhelper.utils.*
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers

object FreeformHook {
    private const val TAG = "reYAMF_FreeformHook"
    private const val WINDOWING_MODE_FULLSCREEN = 1
    private const val WINDOWING_MODE_FREEFORM = 5
    private val scaledSurfaceTasks = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
    private val scaledInputTasks = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()

    fun init(classLoader: ClassLoader) {
        runCatching { hookRelaunch(classLoader) }.onFailure { log(TAG, "hookRelaunch failed", it) }
        runCatching { hookAdditionalRelaunchPoints(classLoader) }.onFailure { log(TAG, "hookAdditionalRelaunchPoints failed", it) }
        // The fullscreen-config spoofing/scaling path relies on newer WMS
        // behaviour. On Android 14 it makes the hosted task render fullscreen
        // behind the overlay instead of inside its freeform bounds, so keep the
        // real freeform window there and only use spoofing on newer releases.
        if (android.os.Build.VERSION.SDK_INT >= 35) {
            runCatching { hookConfigSpoofing(classLoader) }.onFailure { log(TAG, "hookConfigSpoofing failed", it) }
            runCatching { hookSurfaceScaling(classLoader) }.onFailure { log(TAG, "hookSurfaceScaling failed", it) }
            runCatching { hookInputScaling(classLoader) }.onFailure { log(TAG, "hookInputScaling failed", it) }
        }
    }

    private fun shouldForcePreventRelaunch(activityRecord: Any): Boolean {
        return runCatching {
            val task = XposedHelpers.callMethod(activityRecord, "getTask") ?: return false
            val taskId = XposedHelpers.getIntField(task, "mTaskId")

            val isSmoothTask = YAMFManager.smoothFreeformTasks.contains(taskId)
            val isForcePrevent = runCatching { YAMFManager.config.forcePreventRelaunch }.getOrDefault(false)
            
            if (isSmoothTask) return true
            
            if (isForcePrevent) {
                val windowingMode = XposedHelpers.callMethod(task, "getWindowingMode") as Int
                val displayId = XposedHelpers.callMethod(task, "getDisplayId") as Int
                
                // 1. 丝滑模式 (Freeform)
                // 2. Legacy 模式 (处于虚拟显示器上)
                if (windowingMode == WINDOWING_MODE_FREEFORM || YAMFManager.isManagedDisplay(displayId)) {
                    return true
                }
            }
            false
        }.getOrElse {
            // log(TAG, "Error in shouldForcePreventRelaunch", it)
            false
        }
    }

    private fun hookRelaunch(classLoader: ClassLoader) {
        val activityRecordClass = classLoader.loadClass("com.android.server.wm.ActivityRecord")
        
        // Hook all overloads of shouldRelaunchLocked
        runCatching {
            activityRecordClass.declaredMethods.forEach { method ->
                if (method.name == "shouldRelaunchLocked") {
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (shouldForcePreventRelaunch(param.thisObject)) {
                                param.result = false
                            }
                        }
                    })
                }
            }
        }
    }

    private fun hookAdditionalRelaunchPoints(classLoader: ClassLoader) {
        val activityRecordClass = classLoader.loadClass("com.android.server.wm.ActivityRecord")

        // Hook all overloads of ensureActivityConfiguration
        runCatching {
            activityRecordClass.declaredMethods.forEach { method ->
                if (method.name == "ensureActivityConfiguration") {
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            if (param.result == true && shouldForcePreventRelaunch(param.thisObject)) {
                                param.result = false
                            }
                        }
                    })
                }
            }
        }

        // Hook all overloads of relaunchActivityLocked to log and potentially suppress
        runCatching {
            activityRecordClass.declaredMethods.forEach { method ->
                if (method.name == "relaunchActivityLocked") {
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (shouldForcePreventRelaunch(param.thisObject)) {
                                log(TAG, "Suppressing relaunchActivityLocked for ${param.thisObject}")
                                param.result = null // Skip original method
                            }
                        }
                    })
                }
            }
        }
    }

    private fun hookConfigSpoofing(classLoader: ClassLoader) {
        val taskFragmentClass = classLoader.loadClass("com.android.server.wm.TaskFragment")

        // Android 14 has no TaskFragment$ConfigOverrideHint parameter. The 2-arg,
        // DisplayInfo 3-arg and CompatDisplayInsets 3-arg overloads all delegate
        // to the 4-arg method (Configuration, Configuration, DisplayInfo,
        // CompatDisplayInsets), so hook every overload but only act once on the
        // final 4-arg implementation: running again on the wrapper overloads
        // would overwrite the saved physical bounds with the already-spoofed
        // parent bounds.
        XposedBridge.hookAllMethods(taskFragmentClass, "computeConfigResourceOverrides",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val method = param.method as? java.lang.reflect.Method ?: return
                    if (method.parameterCount != 4) return
                    val taskFragment = param.thisObject ?: return
                    if (!taskFragment.javaClass.name.endsWith(".Task")) return
                    val taskId = runCatching {
                        XposedHelpers.getIntField(taskFragment, "mTaskId")
                    }.getOrDefault(-1)
                    if (!YAMFManager.smoothFreeformTasks.contains(taskId)) return
                    val inOutConfig = param.args.getOrNull(0) as? Configuration ?: return
                    val parentConfig = param.args.getOrNull(1) as? Configuration ?: return

                    runCatching {
                        val inOutWindowConfig = XposedHelpers.getObjectField(inOutConfig, "windowConfiguration")
                        val parentWindowConfig = XposedHelpers.getObjectField(parentConfig, "windowConfiguration")

                        // Only spoof a real freeform task configuration; a later
                        // pass must not save the already-spoofed parent bounds as
                        // physical bounds (that would make the scale 1:1).
                        val inOutMode = XposedHelpers.callMethod(
                            inOutWindowConfig, "getWindowingMode"
                        ) as Int
                        if (inOutMode != WINDOWING_MODE_FREEFORM) return@runCatching

                        // Save physical bounds.
                        val physicalBounds = Rect(
                            XposedHelpers.callMethod(inOutWindowConfig, "getBounds") as Rect
                        )
                        if (physicalBounds.isEmpty) return@runCatching
                        val parentBounds = XposedHelpers.callMethod(
                            parentWindowConfig, "getBounds"
                        ) as Rect
                        if (parentBounds.isEmpty || physicalBounds == parentBounds) {
                            return@runCatching
                        }
                        YAMFManager.smoothFreeformBounds[taskId] = physicalBounds

                        // Spoof configuration to look fullscreen on the parent display.
                        XposedHelpers.callMethod(inOutWindowConfig, "setBounds", parentBounds)

                        val parentAppBounds = XposedHelpers.callMethod(
                            parentWindowConfig, "getAppBounds"
                        ) as? Rect
                        if (parentAppBounds != null) {
                            XposedHelpers.callMethod(inOutWindowConfig, "setAppBounds", parentAppBounds)
                        }

                        inOutConfig.screenWidthDp = parentConfig.screenWidthDp
                        inOutConfig.screenHeightDp = parentConfig.screenHeightDp
                        inOutConfig.smallestScreenWidthDp = parentConfig.smallestScreenWidthDp
                        inOutConfig.densityDpi = parentConfig.densityDpi
                        inOutConfig.orientation = parentConfig.orientation
                        XposedHelpers.callMethod(
                            inOutWindowConfig, "setWindowingMode", WINDOWING_MODE_FULLSCREEN
                        )
                    }
                }
            }
        )
    }

    private fun hookSurfaceScaling(classLoader: ClassLoader) {
        val taskClass = classLoader.loadClass("com.android.server.wm.Task")
        
        findMethod(taskClass) {
            name == "onConfigurationChanged" && paramCount == 1
        }.hookAfter { param ->
            val task = param.thisObject
            val taskId = XposedHelpers.getIntField(task, "mTaskId")
            
            if (YAMFManager.smoothFreeformTasks.contains(taskId)) {
                val physicalBounds = YAMFManager.smoothFreeformBounds[taskId] ?: return@hookAfter
                val config = XposedHelpers.callMethod(task, "getConfiguration") as Configuration
                val windowConfig = XposedHelpers.getObjectField(config, "windowConfiguration")
                val spoofedBounds = XposedHelpers.callMethod(windowConfig, "getBounds") as Rect
                
                // A zero-sized Rect would turn the scale into Infinity and corrupt
                // the task surface. Skip the frame instead of poisoning the matrix.
                if (spoofedBounds.isEmpty || spoofedBounds.width() <= 0 || spoofedBounds.height() <= 0) return@hookAfter
                if (physicalBounds.width() <= 0 || physicalBounds.height() <= 0) return@hookAfter
                if (physicalBounds == spoofedBounds) return@hookAfter

                val scaleX = (physicalBounds.width().toFloat() / spoofedBounds.width())
                    .coerceIn(0.05f, 20f)
                val scaleY = (physicalBounds.height().toFloat() / spoofedBounds.height())
                    .coerceIn(0.05f, 20f)
                
                val surfaceControl = XposedHelpers.getObjectField(task, "mSurfaceControl") as? SurfaceControl ?: return@hookAfter
                val transaction = XposedHelpers.callMethod(task, "getSyncTransaction") as SurfaceControl.Transaction
                
                XposedHelpers.callMethod(transaction, "setMatrix", surfaceControl, scaleX, 0f, 0f, scaleY)
                XposedHelpers.callMethod(transaction, "setPosition", surfaceControl, physicalBounds.left.toFloat(), physicalBounds.top.toFloat())
                scaledSurfaceTasks.add(taskId)
            } else if (scaledSurfaceTasks.remove(taskId)) {
                // Leaving smooth freeform (e.g. sent to fullscreen): undo the
                // scaled/positioned task surface so it renders normally again.
                runCatching {
                    val surfaceControl = XposedHelpers.getObjectField(task, "mSurfaceControl") as? SurfaceControl ?: return@runCatching
                    val transaction = XposedHelpers.callMethod(task, "getSyncTransaction") as SurfaceControl.Transaction
                    XposedHelpers.callMethod(transaction, "setMatrix", surfaceControl, 1f, 0f, 0f, 1f)
                    XposedHelpers.callMethod(transaction, "setPosition", surfaceControl, 0f, 0f)
                }
            }
        }
    }

    private fun hookInputScaling(classLoader: ClassLoader) {
        val inputMonitorClass = classLoader.loadClass("com.android.server.wm.InputMonitor")
        
        // populateInputWindowHandle(InputWindowHandleWrapper inputWindowHandle, WindowState w)
        XposedHelpers.findAndHookMethod(inputMonitorClass, "populateInputWindowHandle",
            "com.android.server.wm.InputWindowHandleWrapper",
            "com.android.server.wm.WindowState",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val windowState = param.args[1]
                    val task = XposedHelpers.callMethod(windowState, "getTask") ?: return
                    val taskId = XposedHelpers.getIntField(task, "mTaskId")
                    
                    if (YAMFManager.smoothFreeformTasks.contains(taskId)) {
                        val physicalBounds = YAMFManager.smoothFreeformBounds[taskId] ?: return
                        val config = XposedHelpers.callMethod(task, "getConfiguration") as Configuration
                        val windowConfig = XposedHelpers.getObjectField(config, "windowConfiguration")
                        val spoofedBounds = XposedHelpers.callMethod(windowConfig, "getBounds") as Rect
                        
                        if (spoofedBounds.isEmpty || spoofedBounds.width() <= 0 || spoofedBounds.height() <= 0) return
                        if (physicalBounds.width() <= 0 || physicalBounds.height() <= 0) return
                        
                        val scaleX = (physicalBounds.width().toFloat() / spoofedBounds.width())
                            .coerceIn(0.05f, 20f)
                        // Inverse scale for input
                        val inputScale = 1.0f / scaleX
                        
                        val inputWindowHandleWrapper = param.args[0]
                        XposedHelpers.callMethod(inputWindowHandleWrapper, "setScaleFactor", inputScale)
                        scaledInputTasks.add(taskId)
                    } else if (scaledInputTasks.remove(taskId)) {
                        runCatching {
                            XposedHelpers.callMethod(param.args[0], "setScaleFactor", 1.0f)
                        }
                    }
                }
            }
        )
    }
}
