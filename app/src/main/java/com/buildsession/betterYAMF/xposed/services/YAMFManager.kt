package com.buildsession.betterYAMF.xposed.services

import android.annotation.SuppressLint
import android.app.AndroidAppHelper
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.IPackageManagerHidden
import android.content.pm.PackageManagerHidden
import android.content.pm.UserInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import com.github.kyuubiran.ezxhelper.utils.argTypes
import com.github.kyuubiran.ezxhelper.utils.args
import com.github.kyuubiran.ezxhelper.utils.invokeMethod
import com.github.kyuubiran.ezxhelper.utils.invokeMethodAs
import com.buildsession.betterYAMF.BuildConfig
import com.buildsession.betterYAMF.common.gson
import com.buildsession.betterYAMF.common.model.AppInfo
import com.buildsession.betterYAMF.common.model.Config
import com.buildsession.betterYAMF.common.model.ConfigValidator
import com.buildsession.betterYAMF.common.model.StartCmd
import com.buildsession.betterYAMF.common.runMain
import com.buildsession.betterYAMF.xposed.IAppIconCallback
import com.buildsession.betterYAMF.xposed.IAppListCallback
import com.buildsession.betterYAMF.xposed.IOpenCountListener
import com.buildsession.betterYAMF.xposed.IYAMFManager
import com.buildsession.betterYAMF.xposed.hook.HookLauncher
import com.buildsession.betterYAMF.xposed.ui.window.AppWindow
import com.buildsession.betterYAMF.xposed.utils.Instances
import com.buildsession.betterYAMF.xposed.utils.Instances.systemContext
import com.buildsession.betterYAMF.xposed.utils.Instances.systemUiContext
import com.buildsession.betterYAMF.xposed.utils.componentName
import com.buildsession.betterYAMF.xposed.utils.createContext
import com.buildsession.betterYAMF.xposed.utils.dpToPx
import com.buildsession.betterYAMF.xposed.utils.getActivityInfoCompat
import com.buildsession.betterYAMF.xposed.utils.getTopRootTask
import com.buildsession.betterYAMF.xposed.utils.log
import com.buildsession.betterYAMF.xposed.utils.startAuto
import com.qauxv.ui.CommonContextWrapper
import de.robv.android.xposed.XposedHelpers
import rikka.hidden.compat.ActivityManagerApis
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec


@SuppressLint("MissingPermission")
object YAMFManager : IYAMFManager.Stub() {
    private data class SyntheticBackMark(
        val displayId: Int,
        val taskId: Int,
        val timestamp: Long
    )

    private val syntheticBackMarks =
        ConcurrentHashMap<Int, SyntheticBackMark>()

    /**
     * Marks a synthetic Back key injected by the floating window on
     * [displayId] for [taskId]. The marker is per display and consumed by the
     * first matching finish attempt, so two windows cannot interfere and a
     * later legitimate finish is not cancelled by a stale global flag.
     */
    fun markSyntheticBack(displayId: Int, taskId: Int = -1) {
        if (displayId <= 0) return
        syntheticBackMarks[displayId] = SyntheticBackMark(
            displayId = displayId,
            taskId = taskId,
            timestamp = SystemClock.uptimeMillis()
        )
    }

    fun clearSyntheticBack(displayId: Int, taskId: Int = -1) {
        if (displayId <= 0) return
        syntheticBackMarks.computeIfPresent(displayId) { _, mark ->
            if (taskId <= 0 || mark.taskId == taskId) null else mark
        }
    }

    /**
     * Consumes a recent synthetic back marker for [displayId]/[taskId].
     * Returns true only on the first eligible finish attempt for the exact
     * injected task inside the correlation window. The window is generous
     * enough for a slow/blocked app to process the injected Back (3 s), and a
     * wildcard is never used when either task id is unknown: letting a
     * legitimate root close proceed is safer than cancelling an unrelated
     * finish. Cancelling a root close without in-app history is then decided by
     * the caller.
     */
    fun consumeSyntheticBackForRoot(
        displayId: Int,
        taskId: Int,
        windowMs: Long = 3000L
    ): Boolean {
        if (displayId <= 0) return false
        val now = SystemClock.uptimeMillis()
        var matched = false
        syntheticBackMarks.computeIfPresent(displayId) { _, mark ->
            val fresh = now >= mark.timestamp && now - mark.timestamp <= windowMs
            val taskMatches = mark.taskId > 0 && taskId > 0 && mark.taskId == taskId
            if (fresh && taskMatches) {
                matched = true
                null
            } else if (!fresh) {
                null
            } else {
                mark
            }
        }
        return matched
    }

    private const val TAG = "BetterYAMFManager"

    const val ACTION_GET_LAUNCHER_CONFIG = "com.buildsession.betterYAMF.ACTION_GET_LAUNCHER_CONFIG"
    const val ACTION_OPEN_APP = "com.buildsession.betterYAMF.action.OPEN_APP"
    const val ACTION_OPEN_IN_YAMF = "com.buildsession.betterYAMF.ACTION_OPEN_IN_YAMF"

    const val EXTRA_COMPONENT_NAME = "componentName"
    const val EXTRA_USER_ID = "userId"
    const val EXTRA_TASK_ID = "taskId"
    const val EXTRA_SOURCE = "source"

    const val EXTRA_BRIDGE_TOKEN = "yamfBridgeToken"
    const val EXTRA_BRIDGE_SIGNATURE = "yamfBridgeSignature"
    const val EXTRA_BRIDGE_TIMESTAMP = "yamfBridgeTimestamp"
    const val EXTRA_BRIDGE_NONCE = "yamfBridgeNonce"

    /** Random per-boot capability shared only with the Launcher via the app provider. */
    private val launcherBridgeToken: String = java.util.UUID.randomUUID().toString()
    private val usedLauncherNonces: MutableMap<String, Long> =
        java.util.Collections.synchronizedMap(LinkedHashMap())
    private var ownAppUid: Int = -1

    private const val SOURCE_UNSPECIFIED = 0
    const val SOURCE_RECENT = 1
    const val SOURCE_TASKBAR = 2
    const val SOURCE_POPUP = 3
    const val SOURCE_GESTURE = 4

    @Volatile private var appListCache: List<AppInfo>? = null
    private val appListExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    private val LAUNCHER_PACKAGES = listOf(
        "com.motorola.launcher3",
        "com.android.launcher3",
        "com.google.android.apps.nexuslauncher"
    )

    private val defaultHomePackage: String? by lazy {
        runCatching {
            Instances.systemContext.packageManager.resolveActivity(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                android.content.pm.PackageManager.MATCH_DEFAULT_ONLY
            )?.activityInfo?.packageName
        }.getOrNull()
    }

    /** True for the stock/Motorola/Pixel launcher or the resolved default home. */
    fun isLauncherPackage(pkg: String?): Boolean {
        if (pkg.isNullOrBlank()) return false
        return pkg in LAUNCHER_PACKAGES || pkg == defaultHomePackage
    }

    /**
     * Identity of a floating window, used as the key of [windowList] and
     * [activeWindows]. It is always negative, so it can never collide with a
     * real display id (which is >= 0). Keying by display id broke smooth
     * freeform: every smooth window reports displayId 0, so the second one
     * overwrote the first in the map.
     */
    private val nextWindowId = AtomicInteger(-1)
    val windowList: MutableList<Int> = Collections.synchronizedList(mutableListOf<Int>())
    private val activeWindows = ConcurrentHashMap<Int, AppWindow>()
    val smoothFreeformTasks = ConcurrentHashMap.newKeySet<Int>()
    val smoothFreeformBounds = ConcurrentHashMap<Int, android.graphics.Rect>()
    val pendingSmoothFreeformApps = ConcurrentHashMap.newKeySet<ComponentName>()
    // Tasks whose moveTaskToFront() event (still reporting FULLSCREEN) can
    // arrive after switchToSmoothFreeform() started; ignore that stale event.
    private val smoothConvertingTasks = ConcurrentHashMap.newKeySet<Int>()
    @Volatile
    var config: Config = Config()
    private val configLock = Any()
    private val configPersistExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "yamf-config").apply { isDaemon = true }
    }
    val configFile = File("/data/system/BetterYAMF.json")
    @Volatile
    private var openWindowCount = 0
    private val iOpenCountListenerSet = ConcurrentHashMap.newKeySet<IOpenCountListener>()
    private val openCountDeathRecipients = ConcurrentHashMap<IBinder, IBinder.DeathRecipient>()
    private val appIconExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "yamf-app-icon").apply { isDaemon = true }
    }
    lateinit var activityManagerService: Any
    var currentDisplayId = 0
        private set

    /**
     * Reserves a unique window id for one [AppWindow]. Ids are negative on
     * purpose: a display id is always >= 0, so a window id can never be
     * mistaken for a display id.
     */
    fun allocateWindowId(): Int = nextWindowId.getAndDecrement()

    /** True when [displayId] belongs to a window currently managed by YAMF. */
    fun isManagedDisplay(displayId: Int): Boolean =
        activeWindows.values.any { it.displayId == displayId }

    private const val WINDOWING_MODE_FULLSCREEN = 1
    private const val WINDOWING_MODE_FREEFORM = 5

    private val taskStackListener by lazy {
        android.app.ITaskStackListenerProxy.newInstance(Instances.systemContext.classLoader) { args, method ->
            runMain {
                when (method.name) {
                    "onTaskStackChanged" -> {
                        activeWindows.values.toList().forEach {
                            it.scheduleHostedTaskValidation(300L)
                        }
                    }
                    "onTaskMovedToFront" -> {
                        val taskInfo = args[0] as android.app.ActivityManager.RunningTaskInfo
                        activeWindows.values.toList().forEach { it.onTaskMovedToFront(taskInfo) }
                        
                        // Smooth freeform tracking: a newly launched freeform
                        // activity becomes the tracked task; when a tracked task
                        // leaves freeform for fullscreen, close its overlay
                        // without removing the task. Cleanup runs regardless of
                        // the current mode, so switching to legacy with a live
                        // smooth task cannot leave stale task IDs behind.
                        val windowingMode = runCatching {
                            XposedHelpers.getIntField(taskInfo, "windowingMode")
                        }.getOrElse {
                            runCatching {
                                XposedHelpers.callMethod(taskInfo, "getWindowingMode") as Int
                            }.getOrDefault(-1)
                        }
                        if (windowingMode == WINDOWING_MODE_FREEFORM) {
                            if (config.windowMode == 1) {
                                smoothConvertingTasks.remove(taskInfo.taskId)
                                val topActivity = taskInfo.topActivity
                                if (topActivity != null && pendingSmoothFreeformApps.contains(topActivity)) {
                                    smoothFreeformTasks.add(taskInfo.taskId)
                                    pendingSmoothFreeformApps.remove(topActivity)
                                    // Trigger a config change to apply spoofing/scaling immediately
                                    switchToSmoothFreeform(taskInfo.taskId)
                                }
                            } else {
                                smoothConvertingTasks.remove(taskInfo.taskId)
                            }
                        } else if (windowingMode == WINDOWING_MODE_FULLSCREEN) {
                            // A pending smooth launch that ended fullscreen
                            // will never become freeform; drop it so it cannot
                            // affect a later launch of the same component.
                            taskInfo.topActivity?.let { pendingSmoothFreeformApps.remove(it) }
                            if (smoothConvertingTasks.remove(taskInfo.taskId)) {
                                // Stale event emitted by moveTaskToFront()
                                // before the freeform WCT was applied.
                            } else if (smoothFreeformTasks.remove(taskInfo.taskId)) {
                                smoothFreeformBounds.remove(taskInfo.taskId)
                                activeWindows.values.toList().forEach { window ->
                                    if (window.currentTaskId == taskInfo.taskId) {
                                        window.onSmoothTaskLeftFreeform()
                                    }
                                }
                            }
                        }
                    }
                    "onTaskDescriptionChanged" -> {
                        val taskInfo = args[0] as android.app.ActivityManager.RunningTaskInfo
                        activeWindows.values.toList().forEach { it.onTaskDescriptionChanged(taskInfo) }
                    }
                    "onTaskRemovalStarted", "onTaskRemoved" -> {
                        val removalInfo = args.firstOrNull() as?
                            android.app.ActivityManager.RunningTaskInfo
                        val taskId = when (val value = args.firstOrNull()) {
                            is Int -> value
                            is android.app.ActivityManager.RunningTaskInfo -> value.taskId
                            else -> return@runMain
                        }
                        val removedDisplayId = removalInfo?.let {
                            runCatching { XposedHelpers.getIntField(it, "displayId") }
                                .getOrDefault(-1)
                        } ?: -1
                        smoothFreeformTasks.remove(taskId)
                        smoothFreeformBounds.remove(taskId)
                        smoothConvertingTasks.remove(taskId)
                        // 过滤：只有当被移除的任务 ID 确实属于某个小窗时才触发销
                        activeWindows.values.toList().forEach { window ->
                            runCatching {
                                window.onHostedTaskRemoval(taskId, removedDisplayId)
                            }.onFailure {
                                log(TAG, "onHostedTaskRemoval failed for task $taskId", it)
                            }
                        }
                    }
                }
            }
        }
    }
    private var isTaskStackListenerRegistered = false

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun systemReady() {
        Instances.init(activityManagerService)
        ownAppUid = runCatching {
            systemContext.packageManager.getPackageInfo(BuildConfig.APPLICATION_ID, 0)
                .applicationInfo?.uid ?: -1
        }.getOrDefault(-1)
        registerLauncherReceiver(ACTION_OPEN_IN_YAMF) { _, intent ->
            handleOpenInYamfIntent(intent)
        }
        registerLauncherReceiver(ACTION_OPEN_APP) { _, intent ->
            val componentName = intent.getParcelableExtra(
                EXTRA_COMPONENT_NAME, ComponentName::class.java
            ) ?: return@registerLauncherReceiver
            val userId = intent.getIntExtra(EXTRA_USER_ID, 0)
            if (!isLaunchableComponent(componentName, userId)) {
                log(TAG, "Rejected OPEN_APP for invalid component $componentName user $userId")
                return@registerLauncherReceiver
            }
            createWindow(StartCmd(componentName = componentName, userId = userId))
        }
        registerLauncherReceiver(ACTION_GET_LAUNCHER_CONFIG) { _, _ ->
            broadcastLauncherConfig()
        }
        registerAppListInvalidation()
        registerUnlockWatcher()

        runCatching { configFile.createNewFile() }
        val densityDpi = runCatching {
            systemContext.resources.displayMetrics.densityDpi
        }.getOrDefault(0)
        val rawConfig = runCatching {
            if (configFile.exists() && configFile.length() > 0) configFile.readText() else null
        }.getOrNull()
        val loaded = ConfigValidator.loadAndMigrate(rawConfig, densityDpi, Build.VERSION.SDK_INT)
        config = loaded.config
        if (loaded.needsWrite) {
            persistConfigAsync(gson.toJson(loaded.config))
        }
        if (loaded.migratedLegacy) {
            log(TAG, "Migrated legacy config to schema ${ConfigValidator.CURRENT_SCHEMA_VERSION}")
        }
        // log(TAG, "config: $config")
    }

    private fun hmacSha256Hex(secret: String, payload: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(payload.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    /**
     * Verifies the per-boot HMAC signature sent by the launcher for privileged
     * requests. The token is only shared through the authenticated provider
     * handshake, never put in an implicit broadcast, and each nonce is accepted
     * once so a leaked PendingIntent cannot open arbitrary windows.
     */
    private fun verifyLauncherRequest(intent: Intent): Boolean {
        return runCatching {
            val signature = intent.getStringExtra(EXTRA_BRIDGE_SIGNATURE)
                ?: return@runCatching false
            val timestamp = intent.getLongExtra(EXTRA_BRIDGE_TIMESTAMP, 0L)
            val nonce = intent.getStringExtra(EXTRA_BRIDGE_NONCE)
                ?: return@runCatching false
            val now = System.currentTimeMillis()
            if (kotlin.math.abs(now - timestamp) > 120_000L) return@runCatching false
            val component = intent.getParcelableExtra(
                EXTRA_COMPONENT_NAME, ComponentName::class.java
            )?.flattenToShortString() ?: ""
            val userId = intent.getIntExtra(EXTRA_USER_ID, 0)
            val taskId = intent.getIntExtra(EXTRA_TASK_ID, 0)
            val source = intent.getIntExtra(EXTRA_SOURCE, 0)
            val payload =
                "${intent.action}|$component|$userId|$taskId|$source|$timestamp|$nonce"
            val expected = hmacSha256Hex(launcherBridgeToken, payload)
            if (!MessageDigest.isEqual(
                    signature.toByteArray(Charsets.UTF_8),
                    expected.toByteArray(Charsets.UTF_8)
                )
            ) {
                return@runCatching false
            }
            synchronized(usedLauncherNonces) {
                val cutoff = now - 180_000L
                val iterator = usedLauncherNonces.entries.iterator()
                while (iterator.hasNext()) {
                    if (iterator.next().value < cutoff) iterator.remove()
                }
                if (usedLauncherNonces.containsKey(nonce)) return@runCatching false
                usedLauncherNonces[nonce] = now
            }
            true
        }.getOrDefault(false)
    }

    private fun registerLauncherReceiver(
        action: String,
        handler: (Context, Intent) -> Unit
    ) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent == null) return
                if (!verifyLauncherRequest(intent)) {
                    log(TAG, "Ignored $action with invalid bridge signature")
                    return
                }
                runCatching { handler(context ?: Instances.systemContext, intent) }
                    .onFailure { log(TAG, "Receiver $action failed", it) }
            }
        }
        runCatching {
            systemContext.registerReceiver(receiver, IntentFilter(action), Context.RECEIVER_EXPORTED)
        }.onFailure { log(TAG, "Unable to register receiver for $action", it) }
    }

    private fun isLaunchableComponent(component: ComponentName, userId: Int): Boolean {
        if (userId < 0) return false
        if (component.packageName.isBlank() || component.className.isBlank()) return false
        return runCatching {
            (Instances.iPackageManager as IPackageManagerHidden)
                .getActivityInfoCompat(component, 0, userId) != null
        }.getOrDefault(false)
    }

    private fun launcherConfigPayload(): Intent =
        Intent(HookLauncher.ACTION_RECEIVE_LAUNCHER_CONFIG).apply {
            putExtra(HookLauncher.EXTRA_HOOK_RECENT, config.hookLauncher.hookRecents)
            putExtra(HookLauncher.EXTRA_WINDOW_WIDTH, config.defaultWindowWidth)
            putExtra(HookLauncher.EXTRA_WINDOW_HEIGHT, config.defaultWindowHeight)
            putExtra(HookLauncher.EXTRA_HOOK_TASKBAR, config.hookLauncher.hookTaskbar)
            putExtra(HookLauncher.EXTRA_HOOK_POPUP, config.hookLauncher.hookPopup)
            putExtra(HookLauncher.EXTRA_HOOK_TRANSIENT_TASKBAR, config.hookLauncher.hookTransientTaskbar)
            putExtra(HookLauncher.EXTRA_DROP_CORNER, config.dropCorner)
            putExtra(HookLauncher.EXTRA_GESTURE_UP, config.gestureUpPercent)
            putExtra(HookLauncher.EXTRA_GESTURE_SIDE, config.gestureSidePercent)
            putExtra(EXTRA_BRIDGE_TOKEN, launcherBridgeToken)
        }

    private fun broadcastLauncherConfig() {
        val payload = launcherConfigPayload()
        LAUNCHER_PACKAGES.distinct().forEach { pkg ->
            val delivery = Intent(payload).apply { `package` = pkg }
            runCatching {
                ActivityManagerApis.broadcastIntent(delivery, 0)
            }.onFailure { log(TAG, "config broadcast failed for $pkg", it) }
        }
    }

    private fun handleOpenInYamfIntent(intent: Intent) {
        val taskId = intent.getIntExtra(EXTRA_TASK_ID, 0)
        val componentName = intent.getParcelableExtra(
            EXTRA_COMPONENT_NAME, ComponentName::class.java
        )
        val userId = intent.getIntExtra(EXTRA_USER_ID, 0)
        val source = intent.getIntExtra(EXTRA_SOURCE, SOURCE_UNSPECIFIED)
        if (taskId < 0 || userId < 0 || source !in SOURCE_UNSPECIFIED..SOURCE_GESTURE) {
            log(TAG, "Rejected OPEN_IN_YAMF with invalid extras (task=$taskId user=$userId source=$source)")
            return
        }
        if (componentName == null && taskId <= 0) {
            log(TAG, "Rejected OPEN_IN_YAMF without component or task")
            return
        }
        if (componentName != null && !isLaunchableComponent(componentName, userId)) {
            log(TAG, "Rejected OPEN_IN_YAMF for invalid component $componentName user $userId")
            return
        }

        if (source == SOURCE_RECENT) {
            // Opening from the overview: the launcher still holds the task on its
            // recents leash, and moving it right away leaves the virtual display
            // black. We must:
            // 1. Force the launcher out of OVERVIEW (broadcast to launcher process)
            // 2. Press home as a belt-and-braces fallback
            // 3. Resume the task so it has a live surface to render
            // 4. Wait for the launcher to settle before the freeform switch
            // Send through "android" so system_server redistributes to every
            // registered launcher, mirroring how the config broadcast flows.
            // Addressed to the launchers themselves: sending it to "android"
            // meant the receiver never fired, so this was a no-op.
            LAUNCHER_PACKAGES.forEach { pkg ->
                runCatching {
                    ActivityManagerApis.broadcastIntent(
                        Intent(HookLauncher.ACTION_FORCE_LAUNCHER_NORMAL).apply {
                            `package` = pkg
                            putExtra(EXTRA_BRIDGE_TOKEN, launcherBridgeToken)
                        },
                        0
                    )
                }
            }
            pressHomeKey()
            runCatching {
                Instances.activityManager.moveTaskToFront(taskId, 0)
            }
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                createWindow(StartCmd(componentName, userId, taskId, false))
            }, 800)
        } else if (source == SOURCE_GESTURE) {
            // The launcher keeps its task carousel open on builds where the
            // state classes are not reachable from the gesture hook. Going home
            // first, while the main display still has focus, closes the carousel.
            pressHomeKey()
            createWindowWhenMainDisplaySettled(
                StartCmd(componentName, userId, taskId, true)
            )
        } else {
            createWindow(StartCmd(componentName, userId, taskId, false))
        }
    }

    fun addWindow(id: Int, window: AppWindow) {
        val isNew = activeWindows.put(id, window) == null
        synchronized(windowList) {
            windowList.remove(id)
            windowList.add(0, id)
        }
        openWindowCount = activeWindows.size

        if (!isTaskStackListenerRegistered) {
            runCatching {
                Instances.activityTaskManager.registerTaskStackListener(taskStackListener)
                isTaskStackListenerRegistered = true
                // log(TAG, "Global TaskStackListener registered")
            }
        }

        if (isNew) notifyOpenCountChanged()
        // Startup can race task ownership callbacks. After the move settles,
        // remove a virtual-display shell that never received a real task.
        window.startHostedTaskWatchdog()
    }

    private fun notifyOpenCountChanged() {
        val listeners = iOpenCountListenerSet.toList()
        if (listeners.isEmpty()) return
        val toRemove = mutableSetOf<IOpenCountListener>()
        listeners.forEach { listener ->
            runCatching {
                listener.onUpdate(openWindowCount)
            }.onFailure {
                // A dead binder must not stop the other listeners, and must
                // not be retried forever: drop it after the first failure.
                toRemove.add(listener)
            }
        }
        if (toRemove.isNotEmpty()) {
            toRemove.forEach { unregisterOpenCountListener(it) }
        }
    }

    fun removeWindow(id: Int) {
        if (activeWindows.remove(id) == null) return
        synchronized(windowList) {
            windowList.remove(id)
        }
        openWindowCount = activeWindows.size
        
        if (activeWindows.isEmpty() && isTaskStackListenerRegistered) {
            runCatching {
                Instances.activityTaskManager.unregisterTaskStackListener(taskStackListener)
                isTaskStackListenerRegistered = false
                // log(TAG, "Global TaskStackListener unregistered (no active windows)")
            }
        }
        notifyOpenCountChanged()
    }

    fun onFocusedDisplayChanged(displayId: Int) {
        // InputMonitor calls from android.anim under WM's lock. Never touch Views there.
        runMain {
            if (currentDisplayId != displayId) {
                currentDisplayId = displayId
                activeWindows.values.toList().forEach { it.updateFocusedDisplay(displayId) }
            }
        }
    }

    fun isTop(id: Int): Boolean = synchronized(windowList) {
        windowList.isEmpty() || windowList[0] == id
    }

    fun moveToTop(id: Int) {
        synchronized(windowList) {
            if (!windowList.contains(id)) return
            windowList.remove(id)
            windowList.add(0, id)
        }
    }

    /** Best-effort component lookup for a task, so a gesture can open it fresh. */
    private fun resolveTaskComponent(taskId: Int): ComponentName? = runCatching {
        val tasks = XposedHelpers.callMethod(
            Instances.activityTaskManager, "getTasks",
            Int.MAX_VALUE, false, false, -1
        ) as? List<*> ?: return@runCatching null
        tasks.firstOrNull { XposedHelpers.getIntField(it, "taskId") == taskId }
            ?.let { task ->
                XposedHelpers.getObjectField(task, "topActivity") as? ComponentName
                    ?: XposedHelpers.getObjectField(task, "baseActivity") as? ComponentName
            }
    }.getOrNull()

    /**
     * Opens a link/external app launched from a hosted window in a brand-new
     * YAMF window instead of letting Android replace the activity inside the
     * source window. Runs from HookSystem before ActivityStarter starts the
     * target activity inside the old virtual display.
     */
    fun handleExternalActivityLaunch(starter: Any, target: Any?, source: Any?): Boolean {
        if (!Instances.isInitialized || target == null || source == null) return false
        return runCatching {
            val request = runCatching {
                XposedHelpers.getObjectField(starter, "mRequest")
            }.getOrNull()
            if (request != null) {
                // Activity.startActivity() also passes its window token as
                // resultTo even when no result is requested; only a non-negative
                // requestCode means the caller really expects a result.
                val requestCode = runCatching {
                    XposedHelpers.getIntField(request, "requestCode")
                }.getOrDefault(-1)
                // Result-returning flows (file pickers, OAuth, permission
                // prompts) must stay in the source window so they can return.
                if (requestCode >= 0) return@runCatching false
            }
            val sourceDisplayId = runCatching {
                XposedHelpers.callMethod(source, "getDisplayId") as? Int
            }.getOrNull() ?: return@runCatching false
            val sourceInfo = XposedHelpers.getObjectField(source, "info") as? ActivityInfo
            val sourcePkg = sourceInfo?.packageName
                ?: XposedHelpers.getObjectField(source, "packageName") as? String
                ?: return@runCatching false
            val targetInfo = XposedHelpers.getObjectField(target, "info") as? ActivityInfo
                ?: return@runCatching false
            val targetPkg = targetInfo.packageName ?: return@runCatching false
            if (sourceDisplayId <= 0 || !isManagedDisplay(sourceDisplayId)) {
                return@runCatching false
            }
            if (targetPkg.isBlank() || targetPkg == sourcePkg) return@runCatching false
            if (isProtectedExternalTarget(targetPkg)) return@runCatching false
            if (targetInfo.name == "com.android.internal.app.ChooserActivity") return@runCatching false

            val targetComponent = (XposedHelpers.getObjectField(target, "mActivityComponent") as? ComponentName)
                ?: ComponentName(targetInfo.packageName, targetInfo.name)
            val targetIntent = runCatching {
                XposedHelpers.getObjectField(target, "intent") as? Intent
            }.getOrNull() ?: runCatching {
                XposedHelpers.callMethod(target, "getIntent") as? Intent
            }.getOrNull()
            val launchIntent = Intent(targetIntent ?: Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }).apply {
                this.component = targetComponent
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // A redirected target is a fresh task in its own window.
                removeFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
            }
            val userId = runCatching {
                XposedHelpers.getIntField(target, "mUserId")
            }.getOrElse {
                runCatching {
                    if (request != null) XposedHelpers.getIntField(request, "userId") else 0
                }.getOrDefault(0)
            }
            Log.i(
                "BetterYAMF",
                "Redirecting external launch $sourcePkg -> $targetPkg from display $sourceDisplayId"
            )
            // Let the original (cancelled) activity-start transaction finish
            // its bookkeeping and transitions before starting the new window.
            // Launching immediately raced ActivityStarter's pool cleanup and
            // produced "Already in the pool!"/transition mismatches.
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                runCatching {
                    createWindow(
                        StartCmd(
                            componentName = targetComponent,
                            userId = userId,
                            launchIntent = launchIntent
                        )
                    )
                    Log.i(
                        "BetterYAMF",
                        "External launch redirected to new window: $targetComponent"
                    )
                }.onFailure {
                    log(TAG, "Unable to open external launch in a new YAMF window", it)
                }
            }, 250L)
            true
        }.onFailure {
            log(TAG, "External launch redirect failed", it)
        }.getOrDefault(false)
    }

    private fun isProtectedExternalTarget(pkg: String): Boolean =
        pkg == "android" ||
            pkg == "com.android.systemui" ||
            pkg == "com.android.permissioncontroller" ||
            pkg == "com.google.android.permissioncontroller" ||
            pkg == "com.android.packageinstaller" ||
            pkg == "com.google.android.packageinstaller" ||
            pkg == "com.android.documentsui" ||
            pkg == "com.google.android.documentsui" ||
            pkg == "com.android.phone" ||
            pkg == "com.android.server.telecom" ||
            pkg == "com.google.android.gms" ||
            pkg.startsWith("com.google.android.gms.") ||
            pkg.startsWith("com.android.providers.")

    fun createWindow(startCmd: StartCmd?) {
        if (!Instances.isInitialized) {
            log(TAG, "createWindow ignored: Instances not initialized")
            return
        }
        Instances.iStatusBarService.collapsePanels()
        
        val isSmooth = config.windowMode == 1
        val taskId = startCmd?.taskId ?: -1
        // The gesture only carries a task id. Resolve its component so the
        // window can open a fresh activity, which is the path that renders.
        val resolvedCmd = if (startCmd != null && startCmd.componentName == null && taskId > 0) {
            resolveTaskComponent(taskId)?.let { startCmd.copy(componentName = it) } ?: startCmd
        } else {
            startCmd
        }

        if (isSmooth) {
            // Smooth Freeform uses the native freeform window with its own
            // system caption bar/controls; do not create the legacy YAMF
            // overlay card (header, pin, bottom handle, resize handles...).
            launchSmoothFreeform(resolvedCmd, taskId)
            return
        }

        AppWindow(
            CommonContextWrapper.createAppCompatContext(systemUiContext.createContext()),
            config.flags,
            resolvedCmd
        ) { window, displayId ->
            addWindow(window.windowId, window)
            resolvedCmd?.startAuto(displayId)
        }
    }

    private fun defaultSmoothBounds(): android.graphics.Rect {
        val dm = Instances.systemContext.resources.displayMetrics
        val width = config.defaultWindowWidth.dpToPx().toInt()
        val height = config.defaultWindowHeight.dpToPx().toInt()
        val left = ((dm.widthPixels - width) / 2).coerceAtLeast(0)
        val top = ((dm.heightPixels - height) / 2).coerceAtLeast(0)
        return android.graphics.Rect(left, top, left + width, top + height)
    }

    private fun launchSmoothFreeform(resolvedCmd: StartCmd?, taskId: Int) {
        fun startFreshSmooth() {
            val targetComponent = resolvedCmd?.componentName ?: return
            pendingSmoothFreeformApps.add(targetComponent)
            val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
            mainHandler.postDelayed({ pendingSmoothFreeformApps.remove(targetComponent) }, 5000L)
            val options = android.app.ActivityOptions.makeBasic()
            XposedHelpers.callMethod(
                options, "setLaunchWindowingMode", WINDOWING_MODE_FREEFORM
            )
            runCatching { options.setLaunchBounds(defaultSmoothBounds()) }
            val intent = Intent(resolvedCmd?.launchIntent ?: Intent()).apply {
                component = targetComponent
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
                addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            }
            val userHandle = XposedHelpers.callStaticMethod(
                android.os.UserHandle::class.java,
                "of",
                resolvedCmd?.userId ?: 0
            )
            runCatching {
                XposedHelpers.callMethod(
                    Instances.systemContext,
                    "startActivityAsUser",
                    intent,
                    options.toBundle(),
                    userHandle
                )
            }.onFailure {
                pendingSmoothFreeformApps.remove(targetComponent)
                log(TAG, "startFreshSmooth failed", it)
            }
        }
        // Launch Method in smooth mode: Start Activity opens a fresh freeform
        // activity; Move Task / Hybrid move the existing task when known
        // (Hybrid falls back to a fresh activity).
        val startFresh = config.windowfy == 1 || taskId <= 0
        val hasComponent = resolvedCmd?.componentName != null
        when {
            !startFresh && hasComponent -> {
                if (!switchToSmoothFreeform(taskId) && config.windowfy == 2) {
                    startFreshSmooth()
                }
            }
            startFresh && hasComponent -> startFreshSmooth()
            taskId > 0 -> switchToSmoothFreeform(taskId)
        }
    }

    fun updateSmoothBounds(taskId: Int, bounds: android.graphics.Rect) {
        if (taskId <= 0 || bounds.width() <= 0 || bounds.height() <= 0) return
        smoothFreeformBounds[taskId] = bounds
        
        val classLoader = Instances.systemContext.classLoader
        val wctClass = classLoader.loadClass("android.window.WindowContainerTransaction")
        val wct = XposedHelpers.newInstance(wctClass)
        
        val runningTasks = XposedHelpers.callMethod(Instances.activityTaskManager, "getTasks", Int.MAX_VALUE, false, false, -1) as List<*>
        val taskInfo = runningTasks.find { 
            XposedHelpers.getIntField(it, "taskId") == taskId 
        } ?: return
        
        val token = XposedHelpers.getObjectField(taskInfo, "token")
        XposedHelpers.callMethod(wct, "setBounds", token, bounds)
        
        val windowOrganizerController = XposedHelpers.callMethod(Instances.activityTaskManager, "getWindowOrganizerController")
        XposedHelpers.callMethod(windowOrganizerController, "applyTransaction", wct)
    }

    fun switchToSmoothFreeform(taskId: Int): Boolean {
        if (taskId <= 0) return false
        // Resume the task before moving it to freeform. When the task is paused
        // in the recents carousel, the WCT alone cannot make it render: the
        // activity has nothing to draw. moveTaskToFront forces the system to
        // bring the task out of the stopped/paused state so the freeform switch
        // has a live surface to work with. Its queued onTaskMovedToFront event
        // still reports FULLSCREEN, so ignore one fullscreen event while the
        // conversion is in flight.
        smoothConvertingTasks.add(taskId)
        runCatching {
            Instances.activityManager.moveTaskToFront(taskId, 0)
        }
        val runningTasks = runCatching {
            XposedHelpers.callMethod(
                Instances.activityTaskManager, "getTasks", Int.MAX_VALUE, false, false, -1
            ) as List<*>
        }.getOrNull() ?: run {
            smoothConvertingTasks.remove(taskId)
            return false
        }
        val taskInfo = runningTasks.find {
            runCatching { XposedHelpers.getIntField(it, "taskId") == taskId }.getOrDefault(false)
        } ?: run {
            smoothConvertingTasks.remove(taskId)
            return false
        }
        smoothFreeformTasks.add(taskId)
        return runCatching {
            val classLoader = Instances.systemContext.classLoader
            val wctClass = classLoader.loadClass("android.window.WindowContainerTransaction")
            val wct = XposedHelpers.newInstance(wctClass)
            val token = XposedHelpers.getObjectField(taskInfo, "token")
            XposedHelpers.callMethod(wct, "setWindowingMode", token, WINDOWING_MODE_FREEFORM)
            // Initial bounds centered on the main display.
            XposedHelpers.callMethod(wct, "setBounds", token, defaultSmoothBounds())
            val controller = XposedHelpers.callMethod(
                Instances.activityTaskManager, "getWindowOrganizerController"
            )
            XposedHelpers.callMethod(controller, "applyTransaction", wct)
            true
        }.getOrElse {
            smoothFreeformTasks.remove(taskId)
            smoothConvertingTasks.remove(taskId)
            log(TAG, "switchToSmoothFreeform failed", it)
            false
        }.also {
            // Safety net: never keep ignoring real fullscreen events forever.
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                smoothConvertingTasks.remove(taskId)
            }, 3000L)
        }
    }

    fun smoothToFullscreen(taskId: Int) {
        if (taskId <= 0) return
        smoothFreeformTasks.remove(taskId)
        smoothFreeformBounds.remove(taskId)
        runCatching {
            val runningTasks = XposedHelpers.callMethod(
                Instances.activityTaskManager, "getTasks", Int.MAX_VALUE, false, false, -1
            ) as List<*>
            val taskInfo = runningTasks.find {
                XposedHelpers.getIntField(it, "taskId") == taskId
            } ?: return
            val token = XposedHelpers.getObjectField(taskInfo, "token")
            val classLoader = Instances.systemContext.classLoader
            val wctClass = classLoader.loadClass("android.window.WindowContainerTransaction")
            val wct = XposedHelpers.newInstance(wctClass)
            XposedHelpers.callMethod(wct, "setWindowingMode", token, WINDOWING_MODE_FULLSCREEN)
            val dm = Instances.systemContext.resources.displayMetrics
            XposedHelpers.callMethod(
                wct, "setBounds", token,
                android.graphics.Rect(0, 0, dm.widthPixels, dm.heightPixels)
            )
            val controller = XposedHelpers.callMethod(
                Instances.activityTaskManager, "getWindowOrganizerController"
            )
            XposedHelpers.callMethod(controller, "applyTransaction", wct)
            runCatching { Instances.activityManager.moveTaskToFront(taskId, 0) }
        }.onFailure { log(TAG, "smoothToFullscreen failed", it) }
    }

    init {
        // log(TAG, "reYAMF service initialized")
    }

    /** Writes the config atomically (same-directory temp + fsync + rename). */
    private fun persistConfigNow(json: String): Boolean {
        val dir = configFile.parentFile ?: return false
        val tmp = File(dir, configFile.name + ".tmp")
        return runCatching {
            FileOutputStream(tmp).use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            val moved = runCatching {
                Files.move(
                    tmp.toPath(),
                    configFile.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
                true
            }.getOrElse { tmp.renameTo(configFile) }
            if (!moved) {
                runCatching { tmp.delete() }
                log(TAG, "Unable to persist config atomically")
            }
            moved
        }.getOrElse { error ->
            runCatching { tmp.delete() }
            log(TAG, "Unable to persist config", error)
            false
        }
    }

    private fun persistConfigAsync(json: String) {
        runCatching {
            configPersistExecutor.execute {
                persistConfigNow(json)
            }
        }.onFailure { log(TAG, "Unable to schedule config persistence", it) }
    }

    /** Persists the current in-memory config (used by API 37 safe mode). */
    fun persistCurrentConfig() {
        persistConfigAsync(gson.toJson(config))
    }

    override fun getLauncherToken(): String? {
        val caller = Binder.getCallingUid()
        if (caller != ownAppUid && caller != Process.SYSTEM_UID) return null
        return launcherBridgeToken
    }

    override fun getVersionName(): String {
        return BuildConfig.VERSION_NAME
    }

    override fun getVersionCode(): Int {
        return BuildConfig.VERSION_CODE
    }

    override fun getUid(): Int {
        return Process.myUid()
    }

    override fun createWindow() {
        runMain {
            createWindow(null)
        }
    }

    override fun getBuildTime(): Long {
        return BuildConfig.BUILD_TIME
    }

    override fun getConfigJson(): String {
        return gson.toJson(config)
    }

    override fun updateConfig(newConfig: String) {
        val parsed = runCatching { gson.fromJson(newConfig, Config::class.java) }
            .getOrElse { error ->
                log(TAG, "updateConfig: invalid config, keeping previous one", error)
                null
            }
        if (parsed == null) {
            log(TAG, "updateConfig: null config, keeping previous one")
            return
        }
        val densityDpi = runCatching {
            Instances.systemContext.resources.displayMetrics.densityDpi
        }.getOrDefault(0)
        val normalized = ConfigValidator.normalize(parsed, densityDpi, Build.VERSION.SDK_INT)
        synchronized(configLock) {
            config = normalized
        }
        val serialized = gson.toJson(normalized)
        persistConfigAsync(serialized)
        runMain {
            runCatching { broadcastLauncherConfig() }
                .onFailure { log(TAG, "updateConfig: unable to notify launcher", it) }
        }
    }

    override fun getOpenWindowCount(): Int = openWindowCount

    override fun registerOpenCountListener(iOpenCountListener: IOpenCountListener) {
        val binder = runCatching { iOpenCountListener.asBinder() }.getOrNull()
        if (binder == null || !binder.isBinderAlive) return
        iOpenCountListenerSet.add(iOpenCountListener)
        val recipient = IBinder.DeathRecipient {
            iOpenCountListenerSet.remove(iOpenCountListener)
            openCountDeathRecipients.remove(binder)
        }
        runCatching { binder.linkToDeath(recipient, 0) }
            .onSuccess { openCountDeathRecipients[binder] = recipient }
            .onFailure {
                iOpenCountListenerSet.remove(iOpenCountListener)
                return
            }
        runCatching {
            iOpenCountListener.onUpdate(openWindowCount)
        }.onFailure { error ->
            log(TAG, "open count listener failed on registration", error)
            unregisterOpenCountListener(iOpenCountListener)
        }
    }

    override fun unregisterOpenCountListener(iOpenCountListener: IOpenCountListener?) {
        if (iOpenCountListener == null) return
        iOpenCountListenerSet.remove(iOpenCountListener)
        val binder = runCatching { iOpenCountListener.asBinder() }.getOrNull()
        val recipient = binder?.let { openCountDeathRecipients.remove(it) }
        if (binder != null && recipient != null) {
            runCatching { binder.unlinkToDeath(recipient, 0) }
        }
    }

    override fun currentToWindow() {
        runMain {
            if (!Instances.isInitialized) {
                log(TAG, "currentToWindow ignored: Instances not initialized")
                return@runMain
            }
            // Find the top non-launcher root task on the main display.
            // getTopRootTask(0) may return the launcher's Overview task when
            // the user is in recents, which must be skipped.
            val tasks = Instances.activityTaskManager.getAllRootTaskInfosOnDisplay(0)
            fun isHomeOrLauncher(task: android.app.ActivityTaskManager.RootTaskInfo?): Boolean {
                if (task == null) return true
                val topPkg = task.topActivity?.packageName
                val basePkg = task.baseActivity?.packageName
                val topHome = topPkg != null && isLauncherPackage(topPkg)
                val baseHome = basePkg != null && isLauncherPackage(basePkg)
                return topHome || baseHome
            }
            val task = tasks.firstOrNull { t ->
                val pkg = t.topActivity?.packageName ?: t.baseActivity?.packageName
                !pkg.isNullOrEmpty() && !isLauncherPackage(pkg)
            } ?: getTopRootTask(0)

            if (task != null && !isHomeOrLauncher(task) && task.taskId > 0) {
                val userId = runCatching { XposedHelpers.getIntField(task, "userId") }.getOrDefault(0)
                val componentName = task.topActivity ?: task.baseActivity ?: return@runMain
                val tid = task.taskId
                // Opening from the overview: press home to dismiss recents,
                // then resume the task (moveTaskToFront) so it is no longer
                // paused in the carousel, then wait before creating the
                // freeform window. Without resuming, the task has nothing to
                // render and the window stays black.
                pressHomeKey()
                runCatching {
                    Instances.activityManager.moveTaskToFront(tid, 0)
                }
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    createWindow(
                        StartCmd(
                            componentName = componentName,
                            userId = userId,
                            taskId = tid
                        )
                    )
                }, 600)
            }
        }
    }

    override fun resetAllWindow() {
        runMain {
            if (!Instances.isInitialized) {
                log(TAG, "resetAllWindow ignored: Instances not initialized")
                return@runMain
            }
            Instances.iStatusBarService.collapsePanels()
            activeWindows.values.toList().forEach { window ->
                runCatching { window.resetWindowSizeAndPosition() }
            }
        }
    }

    override fun getAppList(): List<AppInfo?>? {
        return listOf()
    }

    override fun createWindowUserspace(appInfo: AppInfo?) {
        runMain {
            appInfo?.let {
                createWindow(StartCmd(it.activityInfo.componentName, it.userId))
            }
        }
    }

    override fun getAppListAsync(callback: IAppListCallback) {
        // Serving from cache makes reopening the app drawer instant. Building it
        // used to run on system_server's main thread on every open, which is why
        // it crawled right after unlocking the phone.
        val cached = appListCache
        if (cached != null) {
            runCatching {
                cached.chunked(5).forEach { chunk ->
                    callback.onAppListReceived(chunk.toMutableList())
                }
                callback.onAppListFinished()
            }
            return
        }

        appListExecutor.execute {
            val list = runCatching { buildAppList() }.getOrDefault(emptyList())
            if (list.isNotEmpty()) appListCache = list
            runMain {
                runCatching {
                    list.chunked(5).forEach { chunk ->
                        callback.onAppListReceived(chunk.toMutableList())
                    }
                    callback.onAppListFinished()
                }
            }
        }
    }

    /** Enumerates every launchable activity. Runs off the main thread. */
    private fun buildAppList(): List<AppInfo> {
        val showApps = mutableListOf<AppInfo>()
        val users = mutableMapOf<Int, String>()
        Instances.userManager.invokeMethodAs<List<UserInfo>>(
            "getUsers",
            args(true, true, true),
            argTypes(java.lang.Boolean.TYPE, java.lang.Boolean.TYPE, java.lang.Boolean.TYPE)
        )!!
            .filter { it.isProfile || it.isPrimary }
            .forEach { users[it.id] = it.name }

        users.forEach { usr ->
            val apps = (Instances.packageManager as PackageManagerHidden).queryIntentActivitiesAsUser(
                Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                }, 0, usr.key
            ).map {
                (Instances.iPackageManager as IPackageManagerHidden).getActivityInfoCompat(
                    ComponentName(it.activityInfo.packageName, it.activityInfo.name),
                    0, usr.key
                )
            }

            apps.forEach { activityInfo ->
                showApps.add(AppInfo(activityInfo, usr.key, usr.value))
            }
        }
        return showApps
    }

    @Volatile private var lastUnlockHandled = 0L

    /** Redraws the open windows when the phone comes back from the lock screen. */
    private fun registerUnlockWatcher() {
        runCatching {
            // Only ACTION_USER_PRESENT on purpose. Reacting to ACTION_SCREEN_ON
            // started the hosted apps while the keyguard was still up; the
            // unlock transition that followed then waited for a window that was
            // not drawing and timed out, leaving it invisible.
            systemContext.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    val now = SystemClock.uptimeMillis()
                    // Some ROMs send USER_PRESENT more than once per unlock.
                    if (now - lastUnlockHandled < 1500L) return
                    lastUnlockHandled = now
                    // Let the keyguard transition finish before touching the
                    // virtual displays.
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        activeWindows.values.toList().forEach { window ->
                            runCatching { window.onDeviceUnlocked() }
                        }
                    }, 600L)
                }
            }, IntentFilter(Intent.ACTION_USER_PRESENT), Context.RECEIVER_NOT_EXPORTED)
        }.onFailure { log(TAG, "unlock watcher failed", it) }
    }

    /** Drops the cached catalogue when the installed apps change. */
    private fun registerAppListInvalidation() {
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
            }
            systemContext.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    appListCache = null
                }
            }, filter, Context.RECEIVER_NOT_EXPORTED)
        }.onFailure { log(TAG, "app list invalidation receiver failed", it) }
    }

    override fun getAppIcon(callback: IAppIconCallback, appInfo: AppInfo) {
        if (!Instances.isInitialized) return
        runCatching {
            appIconExecutor.execute {
                runCatching {
                    val icon = appInfo.activityInfo.loadIcon(Instances.packageManager)
                    val bitmap = when (icon) {
                        is BitmapDrawable -> icon.bitmap
                        is AdaptiveIconDrawable -> {
                            val size = 108
                            Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { bmp ->
                                val canvas = Canvas(bmp)
                                icon.setBounds(0, 0, canvas.width, canvas.height)
                                icon.draw(canvas)
                            }
                        }
                        else -> {
                            val width = icon.intrinsicWidth.takeIf { it > 0 } ?: 1
                            val height = icon.intrinsicHeight.takeIf { it > 0 } ?: 1
                            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bmp ->
                                val canvas = Canvas(bmp)
                                icon.setBounds(0, 0, canvas.width, canvas.height)
                                icon.draw(canvas)
                            }
                        }
                    }
                    val stream = ByteArrayOutputStream()
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
                    runCatching { bitmap.recycle() }
                    runCatching { callback.onResult(stream.toByteArray()) }
                        .onFailure { log(TAG, "getAppIcon callback failed", it) }
                }.onFailure { log(TAG, "getAppIcon failed", it) }
            }
        }.onFailure { log(TAG, "Unable to schedule getAppIcon", it) }
    }

    override fun collapseStatusBarPanel() {
        runMain {
            if (!Instances.isInitialized) return@runMain
            Instances.iStatusBarService.collapsePanels()
        }
    }

    /**
     * Waits for the HOME transition/rotation of the main display to finish before
     * adding the floating card. Creating the overlay window during the display
     * rotation transition left it faded out and wedged WMS for ~10 s (the injected
     * HOME key targeting display 0 while the virtual display was focused made
     * PhoneWindowManager call syncInputTransactions(true) mid-transition).
     */
    private fun createWindowWhenMainDisplaySettled(cmd: StartCmd) {
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val startedAt = SystemClock.uptimeMillis()
        var lastRotation = -1
        var stableTicks = 0
        val tick = object : Runnable {
            override fun run() {
                val rotation = runCatching {
                    Instances.displayManager.getDisplay(android.view.Display.DEFAULT_DISPLAY)
                        ?.rotation ?: android.view.Surface.ROTATION_0
                }.getOrDefault(android.view.Surface.ROTATION_0)
                if (rotation == lastRotation) {
                    stableTicks++
                } else {
                    lastRotation = rotation
                    stableTicks = 0
                }
                val elapsed = SystemClock.uptimeMillis() - startedAt
                // Rotation is applied in WMS and the transition still takes
                // ~200ms to finish; five stable ticks (~250ms) leave margin.
                if ((elapsed >= 450L && stableTicks >= 5) || elapsed >= 1200L) {
                    createWindow(cmd)
                } else {
                    handler.postDelayed(this, 50L)
                }
            }
        }
        handler.postDelayed(tick, 450L)
    }

    /** Presses home on the main display, which dismisses the open carousel. */
    fun pressHomeKeyPublic() {
        // Runs as a deferred post in system_server and injects input through a
        // binder. A dead or not-yet-initialised InputManager throws
        // (RemoteException / UninitializedPropertyAccessException): it must
        // never escape and take the system process down.
        runCatching {
            val inputManager = Instances.inputManager
            val down = KeyEvent(
                SystemClock.uptimeMillis(),
                SystemClock.uptimeMillis(),
                KeyEvent.ACTION_DOWN,
                KeyEvent.KEYCODE_HOME,
                0
            ).apply {
                this.source = InputDevice.SOURCE_KEYBOARD
                this.invokeMethod("setDisplayId", args(0), argTypes(Integer.TYPE))
            }
            inputManager.injectInputEvent(down, 0)
            val up = KeyEvent(
                SystemClock.uptimeMillis(),
                SystemClock.uptimeMillis(),
                KeyEvent.ACTION_UP,
                KeyEvent.KEYCODE_HOME,
                0
            ).apply {
                this.source = InputDevice.SOURCE_KEYBOARD
                this.invokeMethod("setDisplayId", args(0), argTypes(Integer.TYPE))
            }
            inputManager.injectInputEvent(up, 0)
        }.onFailure { error ->
            log(TAG, "pressHomeKey failed", error)
        }
    }

    /** Internal variant kept for the private callers inside this file. */
    private fun pressHomeKey() {
        pressHomeKeyPublic()
    }

}
