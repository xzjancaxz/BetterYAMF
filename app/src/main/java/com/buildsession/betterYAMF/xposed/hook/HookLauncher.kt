package com.buildsession.betterYAMF.xposed.hook

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.AndroidAppHelper
import android.app.PendingIntent
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Resources
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.Build
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import android.view.MotionEvent
import android.view.Gravity
import android.graphics.PixelFormat
import android.view.View
import android.view.WindowManager
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.drawable.toBitmap
import com.github.kyuubiran.ezxhelper.init.EzXHelperInit
import com.github.kyuubiran.ezxhelper.init.InitFields.moduleRes
import com.github.kyuubiran.ezxhelper.utils.argTypes
import com.github.kyuubiran.ezxhelper.utils.args
import com.github.kyuubiran.ezxhelper.utils.findAllMethods
import com.github.kyuubiran.ezxhelper.utils.findConstructor
import com.github.kyuubiran.ezxhelper.utils.findField
import com.github.kyuubiran.ezxhelper.utils.findMethod
import com.github.kyuubiran.ezxhelper.utils.findMethodOrNull
import com.github.kyuubiran.ezxhelper.utils.getObject
import com.github.kyuubiran.ezxhelper.utils.hookAfter
import com.github.kyuubiran.ezxhelper.utils.hookBefore
import com.github.kyuubiran.ezxhelper.utils.hookReplace
import com.github.kyuubiran.ezxhelper.utils.hookReturnConstant
import com.github.kyuubiran.ezxhelper.utils.invokeMethod
import com.github.kyuubiran.ezxhelper.utils.invokeMethodAuto
import com.github.kyuubiran.ezxhelper.utils.invokeMethodAutoAs
import com.github.kyuubiran.ezxhelper.utils.loadClass
import com.github.kyuubiran.ezxhelper.utils.loadClassOrNull
import com.github.kyuubiran.ezxhelper.utils.newInstance
import com.github.kyuubiran.ezxhelper.utils.paramCount
import com.buildsession.betterYAMF.BuildConfig
import com.buildsession.betterYAMF.R
import com.buildsession.betterYAMF.xposed.services.YAMFManager
import com.buildsession.betterYAMF.xposed.utils.dpToPx
import com.buildsession.betterYAMF.xposed.utils.log
import com.buildsession.betterYAMF.xposed.utils.registerReceiver
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.IXposedHookZygoteInit
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.lang.reflect.Proxy
import java.security.MessageDigest
import java.util.concurrent.Executors
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.min


class HookLauncher : IXposedHookLoadPackage, IXposedHookZygoteInit {
    companion object {
        const val TAG = "BetterYAMF_HookLauncher"
        const val ACTION_RECEIVE_LAUNCHER_CONFIG =
            "com.buildsession.betterYAMF.ACTION_RECEIVE_LAUNCHER_CONFIG"
        const val ACTION_FORCE_LAUNCHER_NORMAL =
            "com.buildsession.betterYAMF.ACTION_FORCE_LAUNCHER_NORMAL"

        const val EXTRA_HOOK_RECENT = "hookRecent"
        const val EXTRA_HOOK_TASKBAR = "hookTaskbar"
        const val EXTRA_HOOK_POPUP = "hookPopup"
        const val EXTRA_HOOK_TRANSIENT_TASKBAR = "hookTransientTaskbar"
        const val EXTRA_DROP_CORNER = "dropCorner"
        const val EXTRA_GESTURE_UP = "gestureUpPercent"
        const val EXTRA_GESTURE_SIDE = "gestureSidePercent"
        const val EXTRA_WINDOW_WIDTH = "gestureWindowWidth"
        const val EXTRA_WINDOW_HEIGHT = "gestureWindowHeight"
    }

    private var isRegistered = false
    private var currentLauncherRef: java.lang.ref.WeakReference<Any>? = null
    private var pendingForceNormal = false
    @Volatile private var bridgeToken: String? = null
    @Volatile private var bridgeConnecting = false
    private var bridgeAttempts = 0
    private val bridgeExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "yamf-launcher-bridge").apply { isDaemon = true }
    }
    private var configReceiverReady = false
    private var forceNormalReceiverReady = false
    private var hookRecentsEnabled = false
    private var hookPopupEnabled = false
    private var hookTaskbarEnabled = false
    private var hookTransientTaskbarEnabled = false
    private var taskbarHookInstalled = false
    private var currentLpparam: XC_LoadPackage.LoadPackageParam? = null
    private var recentHookErrorLogged = false
    private var popupHookErrorLogged = false
    private var lastConfigRequestAt = 0L
    private var popupFactory: Any? = null
    private val popupShortcutInstances: MutableSet<Any> =
        java.util.Collections.newSetFromMap(java.util.WeakHashMap<Any, Boolean>())

    private val mDropZoneRect = Rect()
    private val mMainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private var mScreenHeight = 0
    private var mScreenWidth = 0
    private var mStartX = 0f
    private var mStartY = 0f
    private var mGestureDownTime = 0L
    private var mCurrentTaskId = -1
    private var mDropZoneView: WindowDropZoneView? = null
    private var mDropZoneWindowManager: WindowManager? = null
    @Volatile private var mDropZoneEpoch = 0
    @Volatile private var mDropZoneShowRequested = false
    @Volatile private var mDropZoneLastMove = 0L
    @Volatile private var mDropZoneHighlightRequested: Boolean? = null
    private var mDropZoneWatchdog: Runnable? = null
    private var nativeAvailable = false
    // Rotation may restore Quickstep's cached Overview state after the normal
    // configuration callback. Keep a short-lived cleanup flag for that window.
    @Volatile private var mRotationCleanupPending = false
    @Volatile private var rotationCleanupGeneration = 0
    private var gestureWindowWidth = 280
    private var gestureWindowHeight = 380
    private var dropCorner = 0
    private var gestureUpPercent = 20
    private var gestureSidePercent = 35
    private var lastCorner = -1
    // Until the settings actually arrive the corner is unknown: aiming at a
    // fixed default made the gesture impossible to arm after a cold boot.
    @Volatile private var configReceived = false
    private val nativeTransition = QuickstepWindowTransition { taskId ->
        val app = AndroidAppHelper.currentApplication() ?: return@QuickstepWindowTransition
        sendSignedBridgeBroadcast(
            app,
            Intent(YAMFManager.ACTION_OPEN_IN_YAMF).apply {
                setPackage("android")
                putExtra(YAMFManager.EXTRA_TASK_ID, taskId)
                putExtra(YAMFManager.EXTRA_SOURCE, YAMFManager.SOURCE_GESTURE)
            }
        )
    }

    private var mCurrentRotation = 0
    private var mIsAlreadyVisual = true
    private var mIsPotentialSwipeUp = false

    @Suppress("DEPRECATION")
    private fun captureTopTask(context: android.content.Context): Int {
        val activityManager = context.getSystemService(android.content.Context.ACTIVITY_SERVICE) as ActivityManager
        val keyguard = context.getSystemService(android.app.KeyguardManager::class.java)
        if (keyguard.isKeyguardLocked) return -1
        val task = activityManager.getRunningTasks(1).firstOrNull() ?: return -1
        if (XposedHelpers.getIntField(task, "displayId") != android.view.Display.DEFAULT_DISPLAY) return -1
        val mode = runCatching { XposedHelpers.callMethod(task, "getWindowingMode") as Int }.getOrDefault(1)
        if (mode != 1) return -1
        val packageName = task.topActivity?.packageName ?: task.baseActivity?.packageName
        if (task.taskId <= 0 || packageName == context.packageName ||
            packageName == "com.android.launcher3" ||
            packageName == "com.google.android.apps.nexuslauncher" ||
            packageName?.contains("launcher", ignoreCase = true) == true
        ) return -1
        return task.taskId
    }

    private fun updateDimensions(context: android.content.Context) {
        val wm = context.getSystemService(android.content.Context.WINDOW_SERVICE) as WindowManager
        val display = wm.defaultDisplay
        val displayMetrics = android.util.DisplayMetrics()
        display.getRealMetrics(displayMetrics)
        
        val newWidth = displayMetrics.widthPixels
        val newHeight = displayMetrics.heightPixels
        
        if (newWidth != mScreenWidth || newHeight != mScreenHeight || lastCorner != dropCorner) {
            mScreenWidth = newWidth
            mScreenHeight = newHeight
            lastCorner = dropCorner

            // Compact quarter circle anchored to the corner picked in the app.
            val zoneSize = (96 * context.resources.displayMetrics.density).toInt()
                .coerceAtMost((min(mScreenWidth, mScreenHeight) * .28f).toInt())

            val onLeft = dropCorner == 1 || dropCorner == 3
            val onBottom = dropCorner >= 2
            mDropZoneRect.set(
                if (onLeft) 0 else mScreenWidth - zoneSize,
                if (onBottom) mScreenHeight - zoneSize else 0,
                if (onLeft) zoneSize else mScreenWidth,
                if (onBottom) mScreenHeight else zoneSize
            )
        }
    }

    override fun initZygote(startupParam: IXposedHookZygoteInit.StartupParam) {
        runCatching { EzXHelperInit.initZygote(startupParam) }
            .onFailure { log(TAG, "EzXHelperInit.initZygote failed in launcher", it) }
    }

    private fun hmacSha256Hex(secret: String, payload: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(payload.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    /**
     * Obtains the per-boot bridge token from the BetterYAMF provider. The
     * provider only answers launcher UIDs and returns the token through the
     * already authenticated app<->system_server binder, so a third-party app
     * cannot obtain it. Retries briefly while the app process starts.
     */
    private fun ensureBridge(app: android.app.Application, resetAttempts: Boolean = false) {
        if (bridgeToken != null || bridgeConnecting) return
        if (resetAttempts) bridgeAttempts = 0
        if (bridgeAttempts >= 30) return
        bridgeConnecting = true
        bridgeExecutor.execute {
            val token = runCatching {
                val uri = android.net.Uri.parse(
                    "content://com.buildsession.betterYAMF.ServiceProvider"
                )
                val bundle = app.contentResolver.call(uri, "launcher_link", null, null)
                bundle?.getString("token")?.takeIf { it.isNotBlank() }
            }.getOrNull()
            mMainHandler.post {
                bridgeConnecting = false
                if (token != null) {
                    bridgeToken = token
                    bridgeAttempts = 0
                    log(TAG, "Launcher bridge connected")
                    runCatching { requestLauncherConfig(app, force = true) }
                        .onFailure { log(TAG, "bridge config request failed", it) }
                } else {
                    bridgeAttempts++
                    if (bridgeAttempts < 30) {
                        mMainHandler.postDelayed({ ensureBridge(app) }, 500L)
                    }
                }
            }
        }
    }

    private fun isTrustedSystemBroadcast(intent: Intent): Boolean {
        val expected = bridgeToken ?: return false
        val received = intent.getStringExtra(YAMFManager.EXTRA_BRIDGE_TOKEN) ?: return false
        return MessageDigest.isEqual(
            received.toByteArray(Charsets.UTF_8),
            expected.toByteArray(Charsets.UTF_8)
        )
    }

    private fun signLauncherIntent(intent: Intent, token: String): Boolean {
        return runCatching {
            val timestamp = System.currentTimeMillis()
            val nonce = java.util.UUID.randomUUID().toString()
            val component = intent.getParcelableExtra(
                YAMFManager.EXTRA_COMPONENT_NAME, ComponentName::class.java
            )?.flattenToShortString() ?: ""
            val userId = intent.getIntExtra(YAMFManager.EXTRA_USER_ID, 0)
            val taskId = intent.getIntExtra(YAMFManager.EXTRA_TASK_ID, 0)
            val source = intent.getIntExtra(YAMFManager.EXTRA_SOURCE, 0)
            val payload = "${intent.action}|$component|$userId|$taskId|$source|$timestamp|$nonce"
            val signature = hmacSha256Hex(token, payload)
            intent.putExtra(YAMFManager.EXTRA_BRIDGE_TIMESTAMP, timestamp)
            intent.putExtra(YAMFManager.EXTRA_BRIDGE_NONCE, nonce)
            intent.putExtra(YAMFManager.EXTRA_BRIDGE_SIGNATURE, signature)
            true
        }.getOrDefault(false)
    }

    private fun sendSignedBridgeBroadcast(app: android.app.Application, intent: Intent): Boolean {
        val token = bridgeToken
        if (token == null) {
            ensureBridge(app)
            return false
        }
        if (!signLauncherIntent(intent, token)) return false
        return runCatching { app.sendBroadcast(intent) }.isSuccess
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        runCatching { handleLoadPackageInner(lpparam) }
            .onFailure { log(TAG, "Unexpected failure installing launcher hooks", it) }
    }

    private fun handleLoadPackageInner(lpparam: XC_LoadPackage.LoadPackageParam) {
        runCatching { EzXHelperInit.initHandleLoadPackage(lpparam) }
            .onFailure { log(TAG, "EzXHelperInit.initHandleLoadPackage failed", it) }
        
        // Pixel Launcher: com.google.android.apps.nexuslauncher
        // Launcher3: com.android.launcher3
        val isLauncher = lpparam.packageName == "com.android.launcher3" || 
                        lpparam.packageName == "com.google.android.apps.nexuslauncher" ||
                        lpparam.packageName.contains("launcher")
        
        if (!isLauncher) return
        currentLpparam = lpparam
        // log(TAG, "Handling package: ${lpparam.packageName} (Process: ${lpparam.processName})")

        // 尝试加载 TouchInteractionService，Pixel Launcher 可能会继承或直接使用该类
        val tisClass = loadClassOrNull("com.android.quickstep.TouchInteractionService")
        if (tisClass != null) {
            nativeAvailable = nativeTransition.install(lpparam.classLoader)
            // Register the settings receiver and ask for the config as soon as
            // the service exists. Waiting for the first onInputEvent was not
            // reliable on this launcher when the process restarted, which left
            // the hooks disabled until a settings change arrived.
            XposedBridge.hookAllMethods(tisClass, "onCreate", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val service = param.thisObject as? android.app.Service ?: return
                    val app = service.application ?: return
                    runCatching {
                        ensureBridge(app, resetAttempts = true)
                        ensureConfigReceiver(app)
                        ensureForceNormalReceiver(app)
                        if (!configReceived) requestLauncherConfig(app, force = true)
                    }.onFailure { error -> log(TAG, "service config init failed", error) }
                }
            })
            // Android 17 moved input dispatch out of TouchInteractionService.
            val inputOwnerClass = loadClassOrNull("com.android.quickstep.TouchInteractionHandler") ?: tisClass
            XposedBridge.hookAllMethods(inputOwnerClass, "onInputEvent", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val event = param.args[0] as? MotionEvent ?: return
                    val action = event.actionMasked

                    // This launcher has no com.android.launcher3.Launcher to hook,
                    // so the settings receiver is installed on first input.
                    if (!configReceiverReady || !forceNormalReceiverReady || !configReceived) {
                        val app = AndroidAppHelper.currentApplication()
                        if (app != null) {
                            ensureBridge(app)
                            ensureConfigReceiver(app)
                            ensureForceNormalReceiver(app)
                            if (!configReceived) requestLauncherConfig(app)
                        }
                    }

                    if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_MOVE &&
                        action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL &&
                        action != MotionEvent.ACTION_POINTER_DOWN) return

                    val context = AndroidAppHelper.currentApplication() ?: return
                    if (action == MotionEvent.ACTION_DOWN) {
                        // A real touch cancels any delayed rotation cleanup so it
                        // cannot close an Overview/menu the user just opened.
                        if (mRotationCleanupPending) {
                            rotationCleanupGeneration++
                            mRotationCleanupPending = false
                        }
                        updateDimensions(context)
                        val wm = context.getSystemService(android.content.Context.WINDOW_SERVICE) as WindowManager
                        mCurrentRotation = wm.defaultDisplay.rotation
                        // Determine the coordinate convention per touch instead
                        // of trusting an SDK assumption: landscape input may be
                        // already rotated (visual) or in natural display axes.
                        // A coordinate set that only fits inside the visual
                        // bounds is visual; a bottom-edge touch whose rotated
                        // candidate is near the bottom (and whose visual reading
                        // is not) is natural. Default to visual for ambiguous
                        // points, which matches this ROM's InputMonitor events.
                        if (Build.VERSION.SDK_INT >= 35 || mCurrentRotation == 0) {
                            mIsAlreadyVisual = true
                        } else {
                            val downX = event.rawX
                            val downY = event.rawY
                            val visualWidth = mScreenWidth.toFloat()
                            val visualHeight = mScreenHeight.toFloat()
                            val inVisualBounds = downX in 0f..visualWidth &&
                                downY in 0f..visualHeight
                            val inNaturalBounds = downX in 0f..visualHeight &&
                                downY in 0f..visualWidth
                            val naturalY = if (mCurrentRotation == 1) {
                                mScreenHeight - downX
                            } else {
                                downX
                            }
                            val bottomThreshold = mScreenHeight * .90f
                            val visualBottom = inVisualBounds && downY > bottomThreshold
                            val naturalBottom = inNaturalBounds && naturalY > bottomThreshold
                            mIsAlreadyVisual = !(naturalBottom && !visualBottom)
                        }
                    }

                    val rawX = event.rawX
                    val rawY = event.rawY
                    val correctedX: Float
                    val correctedY: Float
                    if (mIsAlreadyVisual) { correctedX = rawX; correctedY = rawY }
                    else if (mCurrentRotation == 1) { correctedX = rawY; correctedY = mScreenHeight - rawX }
                    else if (mCurrentRotation == 3) { correctedX = mScreenWidth - rawY; correctedY = rawX }
                    else { correctedX = rawX; correctedY = rawY }

                    when (action) {
                        MotionEvent.ACTION_DOWN -> {
                            hideDropZone()
                            nativeTransition.abort()
                            mStartX = correctedX
                            mStartY = correctedY
                            mGestureDownTime = event.eventTime
                            val landscape = mScreenWidth > mScreenHeight
                            val nearBottom = correctedY > mScreenHeight *
                                (if (landscape) .90f else .94f)
                            // Avoid a binder IPC (getRunningTasks) on every touch:
                            // only a touch near the bottom can start the gesture.
                            mCurrentTaskId = if (nearBottom) {
                                runCatching { captureTopTask(context) }.getOrDefault(-1)
                            } else {
                                -1
                            }
                            mIsPotentialSwipeUp = nativeAvailable && mCurrentTaskId != -1 &&
                                event.pointerCount == 1 && nearBottom
                            if (mIsPotentialSwipeUp) {
                                val topInset = (context.getSystemService(android.content.Context.WINDOW_SERVICE) as WindowManager)
                                    .currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
                                        android.view.WindowInsets.Type.statusBars()).top
                                nativeTransition.begin(mCurrentTaskId, mScreenWidth, mScreenHeight,
                                    context.resources.displayMetrics.density, gestureWindowWidth,
                                    gestureWindowHeight, topInset, dropCorner,
                                    gestureUpPercent, gestureSidePercent)
                            }
                        }
                        MotionEvent.ACTION_MOVE -> if (mIsPotentialSwipeUp) {
                            val upward = mStartY - correctedY
                            val progress = (upward / (mScreenHeight * .60f)).coerceIn(0f, 1f)
                            val paused = nativeTransition.isMotionPaused()
                            // Do not wait for Quickstep's internal pause callback.
                            // That callback can arrive several frames late (and on
                            // landscape it is especially inconsistent), which left
                            // the task card playing a canned animation instead of
                            // following the finger. A clear upward + rightward
                            // intent is enough to take ownership of the leash.
                            // Aim towards the chosen corner, otherwise a left
                            // corner needed a pause before it reacted at all.
                            val dx = correctedX - mStartX
                            val dy = correctedY - mStartY
                            val towardX = when {
                                !configReceived -> kotlin.math.abs(dx)
                                dropCorner == 1 || dropCorner == 3 -> -dx
                                else -> dx
                            }
                            val towardY = when {
                                !configReceived -> kotlin.math.abs(dy)
                                dropCorner >= 2 -> -dy
                                else -> dy
                            }
                            // Only take the gesture once the swipe has climbed
                            // about a fifth of the screen AND the finger is
                            // heading sideways. A straight swipe is left to the
                            // system so Recents still open as usual.
                            // Compare the sideways move against what the finger
                            // has climbed. A straight swipe drifts a little, but
                            // it never drifts a third of the distance travelled.
                            val climbed = (mStartY - correctedY).coerceAtLeast(1f)
                            val sideRatio = gestureSidePercent / 100f
                            val sideways = towardX > mScreenWidth * .02f &&
                                towardX > climbed * sideRatio
                            // progress is measured over 60% of the display
                            val needed = (gestureUpPercent / 100f) / .60f
                            val allowClaim = sideways && progress >= needed
                            nativeTransition.update(
                                progress,
                                correctedX - mStartX,
                                allowClaim,
                                correctedX,
                                correctedY
                            )
                            // Only expose the target after the native leash is ours. This
                            // prevents a launcher-owned gesture from leaving the corner UI up.
                            if (nativeTransition.claimed) showDropZone(context)
                            updateDropZone(nativeTransition.targetReached)
                        }
                        MotionEvent.ACTION_UP -> if (mIsPotentialSwipeUp) {
                            val upward = mStartY - correctedY
                            // Refresh the hit test at the release coordinates, but
                            // never claim a previously unclaimed stream on UP.
                            nativeTransition.update(
                                (upward / (mScreenHeight * .60f)).coerceIn(0f, 1f),
                                correctedX - mStartX, false, correctedX, correctedY
                            )
                            // Releasing inside the painted zone only counts once the
                            // gesture is actually armed. Without this the corner fired
                            // after a minimum climb, because the hit test alone was
                            // treated as a complete gesture.
                            val progressUp = (upward / (mScreenHeight * .60f)).coerceIn(0f, 1f)
                            val neededUp = (gestureUpPercent / 100f) / .60f
                            val dxUp = correctedX - mStartX
                            val towardXUp = when {
                                !configReceived -> kotlin.math.abs(dxUp)
                                dropCorner == 1 || dropCorner == 3 -> -dxUp
                                else -> dxUp
                            }
                            val sidewaysUp = towardXUp > mScreenWidth * .02f &&
                                towardXUp > upward.coerceAtLeast(1f) * (gestureSidePercent / 100f)
                            val armed = nativeTransition.claimed ||
                                (progressUp >= neededUp && sidewaysUp)
                            val insideZone = armed && mDropZoneRect.contains(
                                correctedX.toInt(), correctedY.toInt()
                            )
                            nativeTransition.setCommit(
                                insideZone || nativeTransition.canCommit(
                                    correctedX - mStartX, upward,
                                    event.eventTime - mGestureDownTime
                                )
                            )
                            hideDropZone()
                            resetGestureTracking(false)
                        }
                        MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> if (mIsPotentialSwipeUp) {
                            nativeTransition.setCommit(false)
                            hideDropZone()
                            resetGestureTracking(false)
                        }
                    }
                    // Quickstep always receives the complete stream. Non-target release
                    // therefore finishes its stock overview animation.
                }
            })

            findMethod(tisClass) { name == "onDestroy" }.hookBefore {
                nativeTransition.abort()
                resetGestureTracking(removeZone = true)
            }
        }

        // Rotation is delivered as a Launcher configuration change. Quickstep
        // can keep a cached Overview state through that transition, then redraw
        // the full task carousel behind the floating window. Drop the stale
        // gesture and restore NORMAL for the duration of the rotation settle.
        runCatching {
            val launcherClass = XposedHelpers.findClass("com.android.launcher3.Launcher", lpparam.classLoader)
            XposedBridge.hookAllMethods(launcherClass, "onHandleConfigurationChanged", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    rotationCleanupGeneration++
                    mRotationCleanupPending = true
                    nativeTransition.abort()
                    resetGestureTracking(removeZone = true)
                }
                override fun afterHookedMethod(param: MethodHookParam) {
                    val launcher = param.thisObject
                    val generation = rotationCleanupGeneration
                    log(TAG, "Launcher configuration changed; resetting Quickstep state")
                    forceLauncherNormal(launcher)
                    // The platform rotation transition can re-apply its cached
                    // Overview state near the end of the ~700 ms display change.
                    // Timers carry a generation token and are cancelled as soon as
                    // the user touches the launcher, so they cannot close a view
                    // the user opened during the cleanup window.
                    mMainHandler.postDelayed({
                        if (generation == rotationCleanupGeneration && mRotationCleanupPending) {
                            forceLauncherNormal(launcher)
                        }
                    }, 140L)
                    mMainHandler.postDelayed({
                        if (generation == rotationCleanupGeneration && mRotationCleanupPending) {
                            forceLauncherNormal(launcher)
                            mRotationCleanupPending = false
                        }
                    }, 760L)
                }
            })
            // Some Launcher3 builds dispatch rotation through Activity.onResume
            // without invoking the override above.  Re-apply NORMAL there too;
            // the guard keeps ordinary app launches and recents unaffected.
            XposedBridge.hookAllMethods(launcherClass, "onResume", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val launcher = param.thisObject
                    if (!mRotationCleanupPending) return
                    val generation = rotationCleanupGeneration
                    log(TAG, "Launcher resumed during rotation; restoring NORMAL")
                    forceLauncherNormal(launcher)
                    mMainHandler.postDelayed({
                        if (generation == rotationCleanupGeneration && mRotationCleanupPending) {
                            forceLauncherNormal(launcher)
                        }
                    }, 180L)
                    mMainHandler.postDelayed({
                        if (generation == rotationCleanupGeneration && mRotationCleanupPending) {
                            forceLauncherNormal(launcher)
                        }
                    }, 900L)
                }
            })
        }.onFailure { log(TAG, "Unable to hook Launcher configuration changes", it) }
        // Install the recents and popup shortcut hooks at package load. They
        // must not depend on Launcher.onCreate: with a third-party home launcher
        // only RecentsActivity / TouchInteractionService run in the
        // com.motorola.launcher3 process, and that lifecycle never fires there.
        // The hooks are installed once and each checks its live config flag, so
        // enabling a switch in Settings takes effect through the config
        // broadcast without restarting the launcher.
        runCatching { hookRecent(lpparam) }.onFailure { log(TAG, "hook recent failed", it) }
        runCatching { hookPopup(lpparam) }.onFailure { log(TAG, "hook popup failed", it) }
        runCatching { hookTransientTaskbar(lpparam) }
            .onFailure { log(TAG, "hook transient failed", it) }

        runCatching {
            findMethod("com.android.launcher3.Launcher") {
                name == "onCreate"
            }.hookAfter {
                if (!isRegistered) {
                    val activity = it.thisObject as Activity
                    currentLauncherRef = java.lang.ref.WeakReference(activity)
                    if (pendingForceNormal) {
                        pendingForceNormal = false
                        runCatching { forceLauncherNormal(activity) }
                            .onFailure { error -> log(TAG, "pending forceLauncherNormal failed", error) }
                    }
                    val app = activity.application
                    runCatching {
                        ensureBridge(app, resetAttempts = true)
                        ensureConfigReceiver(app)
                        ensureForceNormalReceiver(app)
                        if (!configReceived) requestLauncherConfig(app)
                    }.onFailure { error -> log(TAG, "launcher config receiver failed", error) }
                    isRegistered = true
                }
            }
        }.onFailure { log(TAG, "Unable to hook Launcher.onCreate", it) }
    }

    private fun hasValidBridgeToken(intent: Intent): Boolean = isTrustedSystemBroadcast(intent)

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun ensureConfigReceiver(app: android.app.Application) {
        if (configReceiverReady) return
        runCatching {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    if (intent == null || !hasValidBridgeToken(intent)) return
                    applyLauncherConfig(intent)
                }
            }
            app.registerReceiver(
                receiver,
                IntentFilter(ACTION_RECEIVE_LAUNCHER_CONFIG),
                Context.RECEIVER_EXPORTED
            )
            configReceiverReady = true
        }.onFailure { log(TAG, "config receiver failed", it) }
        if (!configReceiverReady) return
        requestLauncherConfig(app, force = true)
    }

    private fun requestLauncherConfig(app: android.app.Application, force: Boolean = false) {
        val now = SystemClock.uptimeMillis()
        if (!force && now - lastConfigRequestAt < 1500L) return
        lastConfigRequestAt = now
        val token = bridgeToken
        if (token == null) {
            ensureBridge(app)
            return
        }
        val intent = Intent(YAMFManager.ACTION_GET_LAUNCHER_CONFIG)
        if (!signLauncherIntent(intent, token)) return
        runCatching {
            app.sendBroadcast(intent)
        }.onFailure { log(TAG, "config request failed", it) }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun ensureForceNormalReceiver(app: android.app.Application) {
        if (forceNormalReceiverReady) return
        runCatching {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    if (intent == null || !hasValidBridgeToken(intent)) return
                    val launcher = currentLauncherRef?.get()
                    if (launcher == null) {
                        pendingForceNormal = true
                        return
                    }
                    runCatching { forceLauncherNormal(launcher) }
                        .onFailure { log(TAG, "forceLauncherNormal failed", it) }
                }
            }
            app.registerReceiver(
                receiver,
                IntentFilter(ACTION_FORCE_LAUNCHER_NORMAL),
                Context.RECEIVER_EXPORTED
            )
            forceNormalReceiverReady = true
        }.onFailure { log(TAG, "force-normal receiver failed", it) }
    }

    private fun applyLauncherConfig(intent: Intent) {
        if (!hasValidBridgeToken(intent)) return
        gestureWindowWidth = intent.getIntExtra(EXTRA_WINDOW_WIDTH, 280).coerceIn(100, 2000)
        gestureWindowHeight = intent.getIntExtra(EXTRA_WINDOW_HEIGHT, 380).coerceIn(100, 4000)
        dropCorner = intent.getIntExtra(EXTRA_DROP_CORNER, 0).coerceIn(0, 3)
        gestureUpPercent = intent.getIntExtra(EXTRA_GESTURE_UP, 20).coerceIn(1, 100)
        gestureSidePercent = intent.getIntExtra(EXTRA_GESTURE_SIDE, 35).coerceIn(1, 100)
        hookRecentsEnabled = intent.getBooleanExtra(EXTRA_HOOK_RECENT, false)
        hookPopupEnabled = intent.getBooleanExtra(EXTRA_HOOK_POPUP, false)
        hookTaskbarEnabled = intent.getBooleanExtra(EXTRA_HOOK_TASKBAR, false)
        hookTransientTaskbarEnabled =
            intent.getBooleanExtra(EXTRA_HOOK_TRANSIENT_TASKBAR, false)
        configReceived = true
        log(TAG, "Launcher config applied")
        val lpparam = currentLpparam
        if (lpparam != null) {
            if (hookTaskbarEnabled && !taskbarHookInstalled) {
                runCatching { hookTaskbar(lpparam) }
                    .onSuccess { taskbarHookInstalled = true }
                    .onFailure { error -> log(TAG, "hook taskbar failed", error) }
            }
        }
    }

    private fun forceLauncherNormal(launcher: Any) {
        closeLauncherFloatingViews(launcher)
        runCatching {
            val manager = runCatching { XposedHelpers.callMethod(launcher, "getStateManager") }
                .getOrElse { XposedHelpers.getObjectField(launcher, "mStateManager") }
            val state = XposedHelpers.findClass(
                "com.android.launcher3.LauncherState", launcher.javaClass.classLoader
            )
            XposedHelpers.callMethod(manager, "goToState",
                XposedHelpers.getStaticObjectField(state, "NORMAL"), false)
            LauncherOverviewCleanup.finishHome(launcher)
        }.onFailure { log(TAG, "Unable to restore Launcher normal state after rotation", it) }
        // AOSP/Quickstep may keep the RecentsView visible while a rotation
        // transition is settling.  Dispatching the same back action as the
        // stock system gesture clears that visual state even when goToState()
        // only updated the target state asynchronously.
        runCatching { XposedHelpers.callMethod(launcher, "onBackPressed") }
            .onFailure { log(TAG, "Unable to dismiss Launcher overview after rotation", it) }
    }

    private fun closeLauncherFloatingViews(launcher: Any) {
        runCatching {
            val floatingView = XposedHelpers.findClass(
                "com.android.launcher3.AbstractFloatingView", launcher.javaClass.classLoader
            )
            XposedHelpers.callStaticMethod(floatingView, "closeAllOpenViews", launcher, false)
        }.recoverCatching {
            // Older Launcher3 branches expose the same operation on Launcher itself.
            XposedHelpers.callMethod(launcher, "closeOpenViews", false)
        }.onFailure { log(TAG, "Unable to close Launcher floating views", it) }
    }

    private fun hookRecent(lpparam: XC_LoadPackage.LoadPackageParam) {
        val classLoader = lpparam.classLoader
        val factoryClass = XposedHelpers.findClass(
            "com.android.quickstep.TaskOverlayFactory", classLoader
        )
        val remoteActionShortcutClass = XposedHelpers.findClass(
            "com.android.launcher3.popup.RemoteActionShortcut", classLoader
        )
        val shortcutConstructor = remoteActionShortcutClass.constructors.firstOrNull {
            it.parameterCount == 4
        } ?: remoteActionShortcutClass.constructors.firstOrNull {
            it.parameterCount == 3
        } ?: return
        shortcutConstructor.isAccessible = true
        val moduleIcon = runCatching {
            moduleRes.getDrawable(R.drawable.ic_picture_in_picture_alt_24, null).toBitmap()
        }.getOrNull() ?: return
        val label = moduleRes.getString(R.string.open_with_yamf)

        XposedBridge.hookAllMethods(factoryClass, "getEnabledShortcuts", object : XC_MethodHook() {
            @Suppress("UNCHECKED_CAST")
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!hookRecentsEnabled) return
                runCatching {
                    val shortcuts = param.result as? MutableList<Any> ?: return
                    // Empty list means the recents menu is not being shown
                    // (e.g. while scrolling); do not create one just for us.
                    if (shortcuts.isEmpty()) return
                    val taskView = param.args.getOrNull(0) as? View ?: return
                    val container = param.args.getOrNull(2)
                    val task = runCatching { XposedHelpers.callMethod(taskView, "getTask") }
                        .getOrNull()
                        ?: container?.let {
                            runCatching { XposedHelpers.callMethod(it, "getTask") }.getOrNull()
                        }
                        ?: return
                    val key = runCatching { XposedHelpers.getObjectField(task, "key") }
                        .getOrNull() ?: return
                    val taskId = runCatching { XposedHelpers.getIntField(key, "id") }
                        .getOrDefault(0)
                    val userId = runCatching { XposedHelpers.getIntField(key, "userId") }
                        .getOrDefault(0)
                    if (taskId <= 0) return
                    val itemInfo = container?.let {
                        runCatching { XposedHelpers.callMethod(it, "getItemInfo") }.getOrNull()
                    } ?: runCatching {
                        XposedHelpers.getObjectField(shortcuts.first(), "mItemInfo")
                    }.getOrNull() ?: return
                    val component = runCatching {
                        XposedHelpers.callMethod(itemInfo, "getTargetComponent") as? ComponentName
                    }.getOrNull() ?: runCatching {
                        XposedHelpers.getObjectField(task, "topActivity") as? ComponentName
                    }.getOrNull() ?: return
                    val activity = taskView.context
                    val originalView = container?.let {
                        runCatching {
                            XposedHelpers.callMethod(it, "getIconView") as? View
                        }.getOrNull()
                    }
                    // Do not set a package or data URI on this intent. A
                    // PendingIntent broadcast restricted with setPackage("android")
                    // is never delivered to the module receiver (verified from a
                    // normal app: the same broadcast without it arrives and opens
                    // the window). The action alone reaches the system receiver;
                    // the request code keeps one PendingIntent per task.
                    val app = AndroidAppHelper.currentApplication() ?: return@runCatching
                    val token = bridgeToken
                    if (token == null) {
                        ensureBridge(app)
                        return@runCatching
                    }
                    val intent = Intent(YAMFManager.ACTION_OPEN_IN_YAMF).apply {
                        putExtra(YAMFManager.EXTRA_COMPONENT_NAME, component)
                        putExtra(YAMFManager.EXTRA_TASK_ID, taskId)
                        putExtra(YAMFManager.EXTRA_USER_ID, userId)
                        putExtra(YAMFManager.EXTRA_SOURCE, YAMFManager.SOURCE_RECENT)
                    }
                    if (!signLauncherIntent(intent, token)) return@runCatching
                    val action = RemoteAction(
                        Icon.createWithBitmap(moduleIcon),
                        label,
                        "",
                        PendingIntent.getBroadcast(
                            app,
                            taskId,
                            intent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                        )
                    )
                    val shortcut = if (shortcutConstructor.parameterCount == 4) {
                        shortcutConstructor.newInstance(action, activity, itemInfo, originalView)
                    } else {
                        shortcutConstructor.newInstance(action, activity, itemInfo)
                    }
                    shortcuts.add(shortcut)
                }.onFailure { error ->
                    if (!recentHookErrorLogged) {
                        recentHookErrorLogged = true
                        log(TAG, "recent menu shortcut failed", error)
                    }
                }
            }
        })
    }

    private fun hookTaskbar(lpparam: XC_LoadPackage.LoadPackageParam) {
        // log(TAG, "hooking taskbar ${lpparam.packageName}")
        loadClass("com.android.launcher3.taskbar.TaskbarActivityContext").apply {
            findMethodOrNull { name == "startItemInfoActivity" }
                ?.hookBefore {
                    runCatching {
                        if (!hookTaskbarEnabled) return@runCatching
                        val infoIntent = it.args.getOrNull(0)
                            ?.invokeMethodAutoAs<Intent>("getIntent")
                            ?: return@runCatching
                        val component = infoIntent.component ?: return@runCatching
                        val app = AndroidAppHelper.currentApplication() ?: return@runCatching
                        val intent = Intent(YAMFManager.ACTION_OPEN_IN_YAMF).apply {
                            setPackage("android")
                            putExtra(YAMFManager.EXTRA_COMPONENT_NAME, component)
                            putExtra(YAMFManager.EXTRA_SOURCE, YAMFManager.SOURCE_TASKBAR)
                        }
                        // Only swallow the original click when the signed request
                        // was actually delivered; otherwise let the normal action run.
                        if (sendSignedBridgeBroadcast(app, intent)) {
                            it.result = Unit
                        }
                    }.onFailure { error -> log(TAG, "taskbar item click failed", error) }
                }
            val classWorkspaceiteminfo =
                loadClass("com.android.launcher3.model.data.WorkspaceItemInfo")
            findMethod { name == "onTaskbarIconClicked" }
                .hookBefore {
                    runCatching {
                        if (!hookTaskbarEnabled) return@runCatching
                        val tag = it.args.getOrNull(0)?.invokeMethodAuto("getTag")
                            ?: return@runCatching
                        if (classWorkspaceiteminfo.isInstance(tag)) {
                            val infoIntent = tag.invokeMethodAutoAs<Intent>("getIntent")
                                ?: return@runCatching
                            val component = infoIntent.component ?: return@runCatching
                            val app = AndroidAppHelper.currentApplication()
                                ?: return@runCatching
                            val intent = Intent(YAMFManager.ACTION_OPEN_IN_YAMF).apply {
                                setPackage("android")
                                putExtra(YAMFManager.EXTRA_COMPONENT_NAME, component)
                                putExtra(YAMFManager.EXTRA_SOURCE, YAMFManager.SOURCE_TASKBAR)
                            }
                            if (sendSignedBridgeBroadcast(app, intent)) {
                                it.result = Unit
                            }
                        }
                    }.onFailure { error -> log(TAG, "taskbar icon click failed", error) }
                }
        }

    }

    private fun hookPopup(lpparam: XC_LoadPackage.LoadPackageParam) {
        val classLoader = lpparam.classLoader
        val systemShortcut = XposedHelpers.findClass(
            "com.android.launcher3.popup.SystemShortcut", classLoader
        )
        val installClass = XposedHelpers.findClass(
            "com.android.launcher3.popup.SystemShortcut\$Install", classLoader
        )
        val factoryClass = XposedHelpers.findClass(
            "com.android.launcher3.popup.SystemShortcut\$Factory", classLoader
        )
        val installConstructor = installClass.constructors.firstOrNull {
            it.parameterCount == 3
        } ?: return
        installConstructor.isAccessible = true

        fun hookShortcutMethods(clazz: Class<*>) {
            clazz.declaredMethods.forEach { method ->
                if (java.lang.reflect.Modifier.isStatic(method.modifiers)) return@forEach
                if (method.name != "onClick" &&
                    method.name != "setIconAndContentDescriptionFor" &&
                    method.name != "setIconAndLabelFor"
                ) return@forEach
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val shortcut = param.thisObject ?: return
                        if (!popupShortcutInstances.contains(shortcut)) return
                        if (!hookPopupEnabled) return
                        runCatching {
                            when (param.method.name) {
                                "onClick" -> {
                                    val itemInfo = XposedHelpers.getObjectField(
                                        shortcut, "mItemInfo"
                                    )
                                    val component = XposedHelpers.callMethod(
                                        itemInfo, "getTargetComponent"
                                    ) as? ComponentName ?: return@runCatching
                                    val user = runCatching {
                                        XposedHelpers.getObjectField(
                                            itemInfo, "user"
                                        ) as? UserHandle
                                    }.getOrNull()
                                    val userId = user?.let {
                                        runCatching {
                                            XposedHelpers.callMethod(it, "getIdentifier") as Int
                                        }.getOrDefault(0)
                                    } ?: 0
                                    val intent = Intent(YAMFManager.ACTION_OPEN_APP).apply {
                                        setPackage("android")
                                        putExtra(YAMFManager.EXTRA_COMPONENT_NAME, component)
                                        putExtra(YAMFManager.EXTRA_USER_ID, userId)
                                        putExtra(YAMFManager.EXTRA_SOURCE, YAMFManager.SOURCE_POPUP)
                                    }
                                    val app = AndroidAppHelper.currentApplication()
                                        ?: return@runCatching
                                    if (!sendSignedBridgeBroadcast(app, intent)) {
                                        // Let the original shortcut launch the app
                                        // normally instead of losing the click.
                                        return@runCatching
                                    }
                                    val target = XposedHelpers.getObjectField(
                                        shortcut, "mTarget"
                                    )
                                    XposedHelpers.callStaticMethod(
                                        systemShortcut, "dismissTaskMenuView", target
                                    )
                                    param.result = null
                                }
                                "setIconAndContentDescriptionFor" -> {
                                    val view = param.args.getOrNull(0) as? ImageView
                                        ?: return@runCatching
                                    view.setImageDrawable(
                                        moduleRes.getDrawable(
                                            R.drawable.ic_picture_in_picture_alt_24, null
                                        )
                                    )
                                    view.contentDescription = moduleRes.getString(
                                        R.string.open_with_yamf
                                    )
                                    param.result = null
                                }
                                "setIconAndLabelFor" -> {
                                    val iconView = param.args.getOrNull(0) as? View
                                        ?: return@runCatching
                                    val labelView = param.args.getOrNull(1) as? TextView
                                        ?: return@runCatching
                                    iconView.background = moduleRes.getDrawable(
                                        R.drawable.ic_picture_in_picture_alt_24, null
                                    )
                                    iconView.isEnabled = true
                                    labelView.text = moduleRes.getString(
                                        R.string.open_with_yamf
                                    )
                                    labelView.isEnabled = true
                                    param.result = null
                                }
                            }
                        }.onFailure { error ->
                            if (!popupHookErrorLogged) {
                                popupHookErrorLogged = true
                                log(TAG, "popup hook failed", error)
                            }
                        }
                    }
                })
            }
        }
        hookShortcutMethods(systemShortcut)
        hookShortcutMethods(installClass)

        val factory = Proxy.newProxyInstance(
            classLoader, arrayOf(factoryClass)
        ) { proxy, method, args ->
            when (method.name) {
                "getShortcut" -> {
                    if (!hookPopupEnabled || args == null || args.size < 3) {
                        null
                    } else {
                        runCatching {
                            val shortcut = installConstructor.newInstance(
                                args[0], args[1], args[2]
                            )
                            popupShortcutInstances.add(shortcut)
                            shortcut
                        }.getOrNull()
                    }
                }
                "toString" -> "BetterYAMFShortcutFactory"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.getOrNull(0)
                else -> null
            }
        }
        popupFactory = factory

        val launcherClass = runCatching {
            XposedHelpers.findClass("com.android.launcher3.Launcher", classLoader)
        }.getOrNull() ?: return
        XposedBridge.hookAllMethods(
            launcherClass, "getSupportedShortcuts", object : XC_MethodHook() {
                @Suppress("UNCHECKED_CAST")
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!hookPopupEnabled) return
                    val factory = popupFactory ?: return
                    val stream = param.result as? java.util.stream.Stream<*> ?: return
                    runCatching {
                        val base = stream as java.util.stream.Stream<Any?>
                        param.result = java.util.stream.Stream.concat(
                            base,
                            java.util.stream.Stream.of<Any?>(factory)
                        )
                    }
                }
            }
        )
    }

    private fun hookTransientTaskbar(lpparam: XC_LoadPackage.LoadPackageParam) {
        // Same approach as reYAMF/YAMFsquared: force Launcher3's transient
        // taskbar mode by making DisplayController.isTransientTaskbar() return
        // true. Both the static(Context) and instance overloads exist on some
        // builds, so hook every overload and gate the result with the live
        // config flag.
        val displayController = runCatching {
            XposedHelpers.findClass(
                "com.android.launcher3.util.DisplayController", lpparam.classLoader
            )
        }.getOrNull() ?: return
        XposedBridge.hookAllMethods(
            displayController, "isTransientTaskbar", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (hookTransientTaskbarEnabled) param.result = true
                }
            }
        )
    }

    private fun showDropZone(context: android.content.Context) {
        mDropZoneLastMove = SystemClock.uptimeMillis()
        // MOVE may arrive more often than the display refresh rate. Do not enqueue
        // a window operation and a watchdog reset for every input sample.
        if (mDropZoneShowRequested) return
        mDropZoneShowRequested = true
        val epoch = mDropZoneEpoch
        mMainHandler.post {
            if (epoch != mDropZoneEpoch) return@post
            scheduleDropZoneWatchdog(epoch)
            if (mDropZoneView != null) return@post
            val wm = context.getSystemService(android.content.Context.WINDOW_SERVICE) as? WindowManager
            if (wm == null) {
                mDropZoneShowRequested = false
                return@post
            }
            val view = WindowDropZoneView(context)
            view.corner = dropCorner
            view.alpha = 0f
            view.scaleX = .78f
            view.scaleY = .78f
            val onLeft = dropCorner == 1 || dropCorner == 3
            val onBottom = dropCorner >= 2
            view.pivotX = if (onLeft) 0f else mDropZoneRect.width().toFloat()
            view.pivotY = if (onBottom) mDropZoneRect.height().toFloat() else 0f
            val lp = WindowManager.LayoutParams().apply {
                type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                format = PixelFormat.TRANSLUCENT
                flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                width = mDropZoneRect.width()
                height = mDropZoneRect.height()
                gravity = (if (onBottom) Gravity.BOTTOM else Gravity.TOP) or
                    (if (onLeft) Gravity.START else Gravity.END)
            }
            runCatching { wm.addView(view, lp) }.onSuccess {
                if (epoch != mDropZoneEpoch) {
                    runCatching { wm.removeViewImmediate(view) }
                    return@onSuccess
                }
                mDropZoneView = view
                mDropZoneWindowManager = wm
                view.animate().alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(180L)
                    .setInterpolator(android.view.animation.PathInterpolator(.16f, .84f, .24f, 1f))
                    .start()
            }.onFailure {
                mDropZoneShowRequested = false
                log(TAG, "Unable to show window drop zone", it)
            }
        }
    }

    private fun scheduleDropZoneWatchdog(epoch: Int) {
        mDropZoneWatchdog?.let(mMainHandler::removeCallbacks)
        mDropZoneWatchdog = Runnable {
            if (epoch != mDropZoneEpoch) return@Runnable
            val idle = SystemClock.uptimeMillis() - mDropZoneLastMove
            if (idle >= 700L) hideDropZone()
            else mDropZoneWatchdog?.let { mMainHandler.postDelayed(it, 700L - idle) }
        }.also { mMainHandler.postDelayed(it, 700L) }
    }

    private fun updateDropZone(highlighted: Boolean) {
        if (mDropZoneHighlightRequested == highlighted) return
        mDropZoneHighlightRequested = highlighted
        val epoch = mDropZoneEpoch
        mMainHandler.post {
            if (epoch == mDropZoneEpoch) mDropZoneView?.highlighted = highlighted
        }
    }

    private fun hideDropZone() {
        // Invalidate show requests synchronously. ACTION_UP/CANCEL can otherwise
        // race an already-posted MOVE and add the overlay after cleanup ran.
        mDropZoneEpoch++
        mDropZoneShowRequested = false
        mDropZoneHighlightRequested = null
        mMainHandler.post {
            mDropZoneWatchdog?.let(mMainHandler::removeCallbacks)
            mDropZoneWatchdog = null
            val view = mDropZoneView ?: return@post
            mDropZoneView = null
            val wm = mDropZoneWindowManager
            mDropZoneWindowManager = null
            view.animate().cancel()
            runCatching { wm?.removeViewImmediate(view) }
        }
    }

    private fun resetGestureTracking(removeZone: Boolean) {
        mIsPotentialSwipeUp = false
        mCurrentTaskId = -1
        if (removeZone) hideDropZone()
    }

    private fun extractComponentInfo(input: String): ComponentName? {
        val regex = Regex("""ComponentInfo\{([^/]+)/([^}]+)\}""")
        val matchResult = regex.find(input)
        return if (matchResult != null) {
            val (packageName, className) = matchResult.destructured
            ComponentName(packageName, className)
        } else {
            null
        }
    }
}
