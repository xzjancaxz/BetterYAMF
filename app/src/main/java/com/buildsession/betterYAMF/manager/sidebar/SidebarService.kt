package com.buildsession.betterYAMF.manager.sidebar

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.res.Configuration
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.app.NotificationCompat
import androidx.core.graphics.toColorInt
import com.juanarton.batterysense.batterymonitorservice.ServiceState
import com.juanarton.batterysense.batterymonitorservice.setServiceState
import com.buildsession.betterYAMF.R
import com.buildsession.betterYAMF.common.ConfigStore
import com.buildsession.betterYAMF.databinding.SidebarLayoutBinding
import com.buildsession.betterYAMF.manager.broadcastreceiver.SidebarRestoreReceiver
import com.buildsession.betterYAMF.manager.services.YAMFManagerProxy
import com.buildsession.betterYAMF.manager.sidebar.SidebarMenuService.Companion.SERVICE_NOTIFICATION_ID
import com.buildsession.betterYAMF.manager.sidebar.SidebarMenuService.Companion.SERVICE_NOTIF_CHANNEL_ID
import com.buildsession.betterYAMF.xposed.utils.dpToPx
import com.buildsession.betterYAMF.xposed.utils.vibratePhone
import com.buildsession.betterYAMF.common.model.Config as YAMFConfig
import java.util.Locale

/** Lets the menu service show the bar again without restarting the service. */
object SidebarBarBridge {
    @Volatile
    var showBar: (() -> Unit)? = null

    /** Called once the menu window is actually attached and opening. */
    @Volatile
    var menuShown: (() -> Unit)? = null
}

class SidebarService : Service() {

    companion object {
        /* Sent while the sliders move so the bar changes without a restart. */
        const val ACTION_APPLY_CONFIG = "com.buildsession.betterYAMF.action.APPLY_SIDEBAR_CONFIG"
        const val EXTRA_WIDTH = "sidebarWidth"
        const val EXTRA_TRANSPARENCY = "sidebarTransparency"
        const val EXTRA_BAR_HEIGHT = "sidebarBarHeight"
        const val EXTRA_OPEN_MODE = "sidebarOpenMode"
        private const val MENU_OPEN_TIMEOUT_MS = 1500L
        private const val RESTORE_ALARM_REQUEST_CODE = 4127
        private const val RESTORE_DELAY_MS = 2500L
    }

    lateinit var config: YAMFConfig
    private lateinit var binding: SidebarLayoutBinding
    private lateinit var params : WindowManager.LayoutParams
    private lateinit var windowManager: WindowManager
    private var isServiceRunning = false
    private var isDestroyedService = false
    private var barAttached = false
    private var menuOpenRequested = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var menuWatchdog: Runnable? = null

    var userId = 0
    private var orientation = 0

    private var colorString = "#FFFFFF"

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_APPLY_CONFIG && this::binding.isInitialized) {
            config.sidebarWidth =
                intent.getIntExtra(EXTRA_WIDTH, config.sidebarWidth).coerceIn(2, 16)
            config.sidebarTransparency =
                intent.getIntExtra(EXTRA_TRANSPARENCY, config.sidebarTransparency).coerceIn(30, 100)
            config.sidebarBarHeight =
                intent.getIntExtra(EXTRA_BAR_HEIGHT, config.sidebarBarHeight).coerceIn(40, 200)
            config.sidebarOpenMode =
                if (intent.getIntExtra(EXTRA_OPEN_MODE, config.sidebarOpenMode) == 1) 1 else 0

            colorString = sidebarColor(config.sidebarTransparency)
            binding.cvSideBar.setCardBackgroundColor(colorString.toColorInt())
            applyBarWidth()
            applyBarHeight()
            applyOpenMode()
            if (barAttached) {
                binding.root.post { applyStoredPosition() }
            }
        }
        return START_STICKY
    }

    /**
     * A destroyed service only detaches its window when the whole process goes
     * away. The app usually stays alive, so the bar has to be removed here or
     * it keeps floating (and a second one stacks on top when it is re-enabled).
     */
    override fun onDestroy() {
        isDestroyedService = true
        cancelMenuWatchdog()
        SidebarBarBridge.showBar = null
        SidebarBarBridge.menuShown = null
        val hadAttachedBar = this::binding.isInitialized && barAttached
        if (hadAttachedBar) {
            runCatching { windowManager.removeView(binding.root) }
            barAttached = false
        }
        setServiceState(this, ServiceState.STOPPED)
        isServiceRunning = false
        // Some OEMs kill the app process when its task is swiped from recents
        // and do not restart sticky services. If the sidebar is still enabled,
        // schedule a wake-up broadcast that starts it again after the process
        // is recreated. A service that never managed to attach its window
        // (permission/overlay failure) must not re-arm the alarm every 2.5 s.
        if (hadAttachedBar) scheduleRestoreIfEnabled()
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (!isDestroyedService) scheduleRestoreIfEnabled()
    }

    private fun scheduleRestoreIfEnabled() {
        val live = runCatching { ConfigStore.read() }.getOrNull() ?: return
        if (!live.enableSidebar) return
        if (!Settings.canDrawOverlays(this)) return
        runCatching {
            val intent = Intent(this, SidebarRestoreReceiver::class.java).setAction(
                SidebarRestoreReceiver.ACTION_RESTORE_SIDEBAR
            )
            val pending = PendingIntent.getBroadcast(
                this,
                RESTORE_ALARM_REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val alarm = getSystemService(AlarmManager::class.java) ?: return
            alarm.set(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + RESTORE_DELAY_MS,
                pending
            )
        }.onFailure { Log.w("reYAMF", "Unable to schedule sidebar restore", it) }
    }

    private fun sidebarColor(transparency: Int): String {
        val clamped = transparency.coerceIn(0, 100)
        if (clamped == 100) return "#AAAAAA"
        val alpha = (clamped * 255 / 100).coerceIn(0, 255)
        return String.format(Locale.US, "#%02XAAAAAA", alpha)
    }

    private fun sanitizeConfig() {
        config.sidebarWidth = config.sidebarWidth.coerceIn(2, 16)
        config.sidebarTransparency = config.sidebarTransparency.coerceIn(30, 100)
        config.sidebarBarHeight = config.sidebarBarHeight.coerceIn(40, 200)
        config.sidebarOpenMode = if (config.sidebarOpenMode == 1) 1 else 0
    }

    override fun onCreate() {
        super.onCreate()

        if (!isServiceRunning) {
            isServiceRunning = true
            initSidebar()
        }
    }

    private fun initSidebar() {
        val themedContext = ContextThemeWrapper(this, R.style.Theme_Reyamf)
        val inflater = LayoutInflater.from(themedContext)
        binding = SidebarLayoutBinding.inflate(inflater)

        config = ConfigStore.read()
        sanitizeConfig()

        if (!Settings.canDrawOverlays(this)) {
            Log.w("reYAMF", "SidebarService: overlay permission missing")
            isServiceRunning = false
            setServiceState(this, ServiceState.STOPPED)
            stopSelf()
            return
        }

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        )

        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS

        // TOP|START makes params.x/y absolute from the display corner;
        // NO_GRAVITY made the window manager centre it instead.
        params.gravity = Gravity.TOP or Gravity.START

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        // Stay invisible until the bar is on its edge, otherwise it flashes at
        // the left corner for a frame while the layout settles.
        binding.root.alpha = 0f
        runCatching { windowManager.addView(binding.root, params) }.onFailure { error ->
            Log.w("reYAMF", "SidebarService: unable to add bar window", error)
            isServiceRunning = false
            setServiceState(this, ServiceState.STOPPED)
            stopSelf()
            return
        }
        barAttached = true

        orientation = if (isLandscape()) 1 else 0

        colorString = sidebarColor(config.sidebarTransparency)

        handleSidebar()
        applyBarWidth()
        applyBarHeight()
        applyOpenMode()

        SidebarBarBridge.showBar = { showBarFromMenu() }
        SidebarBarBridge.menuShown = { onMenuShownFromMenu() }

        // Both offsets need a measured view, so place the bar once it has one.
        binding.root.post { applyStoredPosition() }

        setServiceState(this, ServiceState.STARTED)
//        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
//            // Android 14 / API 34 ke atas, wajib serviceType
//            startForeground(
//                SERVICE_NOTIFICATION_ID,
//                createNotification(),
//                ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
//            )
//        } else {
//            // Android 13 ke bawah, cukup notification saja
//            startForeground(
//                SERVICE_NOTIFICATION_ID,
//                createNotification()
//            )
//        }
    }

    private fun handleSidebar() {
        binding.rootSidebar.post {
            binding.cvSideBar.setCardBackgroundColor(colorString.toColorInt())
            applyMirror()
        }

        binding.root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val newOrientation = if (isLandscape()) 1 else 0
            if (orientation != newOrientation) {
                orientation = newOrientation
                binding.root.post { applyStoredPosition() }
            }
            applyGestureExclusion()
        }
    }

    /**
     * The bar and its touch target grow together, otherwise a wide bar would
     * still be grabbed through the old narrow mask.
     */
    private fun applyBarWidth() {
        val density = resources.displayMetrics.density
        val barWidth = (config.sidebarWidth * density).toInt().coerceAtLeast(1)
        val maskWidth = barWidth + (16 * density).toInt()

        binding.cvSideBar.layoutParams = binding.cvSideBar.layoutParams.apply { width = barWidth }
        binding.clickMask.layoutParams = binding.clickMask.layoutParams.apply { width = maskWidth }
        binding.root.requestLayout()
    }

    /** Applies the configured collapsed bar height (only the edge handle). */
    private fun applyBarHeight() {
        val density = resources.displayMetrics.density
        val barHeight = (config.sidebarBarHeight.coerceIn(40, 200) * density).toInt().coerceAtLeast(1)
        binding.cvSideBar.layoutParams = binding.cvSideBar.layoutParams.apply { height = barHeight }
        binding.clickMask.layoutParams = binding.clickMask.layoutParams.apply { height = barHeight }
        binding.root.requestLayout()
    }

    /** 0: tap the bar to open; 1: swipe inward from the edge. */
    private fun applyOpenMode() {
        val mask = binding.clickMask
        mask.setOnClickListener(null)
        mask.setOnTouchListener(null)
        if (config.sidebarOpenMode == 1) {
            val threshold = 24.dpToPx()
            val verticalTolerance = 80.dpToPx()
            mask.setOnTouchListener(object : View.OnTouchListener {
                var downX = 0f
                var downY = 0f
                var tracking = false

                override fun onTouch(v: View, event: MotionEvent): Boolean {
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            downX = event.rawX
                            downY = event.rawY
                            tracking = true
                            return true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            if (!tracking) return true
                            val dx = event.rawX - downX
                            val dy = event.rawY - downY
                            val inward = if (config.sidebarOnRight) -dx else dx
                            // Early open once the swipe is clearly inward.
                            if (inward >= threshold && kotlin.math.abs(dy) <= verticalTolerance) {
                                tracking = false
                                binding.root.post { openSidebarMenu() }
                            }
                            return true
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            if (tracking) {
                                val dx = event.rawX - downX
                                val dy = event.rawY - downY
                                val inward = if (config.sidebarOnRight) -dx else dx
                                if (event.actionMasked == MotionEvent.ACTION_UP &&
                                    inward >= threshold &&
                                    kotlin.math.abs(dy) <= verticalTolerance
                                ) {
                                    binding.root.post { openSidebarMenu() }
                                }
                                tracking = false
                            }
                            return true
                        }
                    }
                    return false
                }
            })
        } else {
            mask.setOnClickListener { binding.root.post { openSidebarMenu() } }
        }
    }

    private fun openSidebarMenu() {
        if (menuOpenRequested || isDestroyedService || !this::binding.isInitialized) return
        menuOpenRequested = true
        vibratePhone(this)
        // Keep the bar window attached while the menu service creates its own
        // full-screen window. Removing the bar first left a short moment with
        // zero overlay windows; on this ROM a task-removed app got killed right
        // there ("remove task"), which made the sidebar disappear until it was
        // toggled off and on. The bar is detached only from
        // onMenuShownFromMenu(), after the menu window is attached.
        scheduleMenuWatchdog()
        runCatching {
            startService(Intent(this, SidebarMenuService::class.java))
        }.onFailure { error ->
            Log.w("reYAMF", "SidebarService: unable to start menu service", error)
            menuOpenRequested = false
            cancelMenuWatchdog()
            showBarFromMenu()
        }
    }

    /** Menu window is attached now; detach the bar without a zero-overlay gap. */
    private fun onMenuShownFromMenu() {
        mainHandler.post {
            cancelMenuWatchdog()
            if (isDestroyedService || !menuOpenRequested || !barAttached) return@post
            runCatching { windowManager.removeView(binding.root) }
            barAttached = false
        }
    }

    private fun scheduleMenuWatchdog() {
        cancelMenuWatchdog()
        val watchdog = Runnable {
            menuWatchdog = null
            if (isDestroyedService || !menuOpenRequested) return@Runnable
            // The menu never confirmed that its window was attached (for
            // example a stale service instance was still shutting down, or the
            // background start was dropped). The bar stayed attached as a
            // safety net; stop a stale menu service and refresh the bar.
            Log.w("reYAMF", "SidebarService: menu did not appear; keeping bar")
            runCatching { stopService(Intent(this, SidebarMenuService::class.java)) }
            showBarFromMenu()
        }
        menuWatchdog = watchdog
        mainHandler.postDelayed(watchdog, MENU_OPEN_TIMEOUT_MS)
    }

    private fun cancelMenuWatchdog() {
        menuWatchdog?.let { mainHandler.removeCallbacks(it) }
        menuWatchdog = null
    }

    private fun showBarFromMenu() {
        val action = Runnable {
            cancelMenuWatchdog()
            if (isDestroyedService || !this::binding.isInitialized) return@Runnable
            menuOpenRequested = false
            runCatching { ConfigStore.read() }.getOrNull()?.let { config = it }
            sanitizeConfig()
            if (!Settings.canDrawOverlays(this)) {
                stopSelf()
                return@Runnable
            }
            colorString = sidebarColor(config.sidebarTransparency)
            binding.cvSideBar.setCardBackgroundColor(colorString.toColorInt())
            applyBarWidth()
            applyBarHeight()
            applyOpenMode()
            if (!barAttached) {
                binding.root.alpha = 0f
                runCatching { windowManager.addView(binding.root, params) }
                    .onSuccess { barAttached = true }
                    .onFailure {
                        binding.root.alpha = 1f
                        Log.w("reYAMF", "SidebarService: unable to show bar again", it)
                        scheduleRestoreIfEnabled()
                    }
            } else {
                binding.root.visibility = View.VISIBLE
            }
            binding.root.post { applyStoredPosition() }
        }
        // Run immediately when already on the main thread so the bar can be
        // re-added before SidebarMenuService removes its own window.
        if (Looper.myLooper() == Looper.getMainLooper()) action.run() else mainHandler.post(action)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!this::binding.isInitialized) return
        orientation = if (newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE) 1 else 0
        if (!barAttached) return
        binding.root.post { applyStoredPosition() }
    }

    private fun isLandscape(): Boolean =
        resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun configY(landscape: Boolean): Int =
        if (landscape) config.landscapeY else config.portraitY

    /**
     * Puts the bar back where the user left it. A bar that was never moved
     * starts against the right edge of the display.
     */
    private fun applyStoredPosition() {
        val landscape = isLandscape()
        val (screenWidth, screenHeight) = SidebarGeometry.fullScreenSize(this)
        val viewWidth = binding.root.width
        val viewHeight = binding.root.height

        params.x = SidebarGeometry.sideX(config.sidebarOnRight, viewWidth, screenWidth)
        params.y = SidebarGeometry.clampY(configY(landscape), viewHeight, screenHeight)

        runCatching { windowManager.updateViewLayout(binding.root, params) }
        applyMirror()
        binding.root.alpha = 1f
        applyGestureExclusion()
    }

    /**
     * The bar sits on the screen edge, exactly where the system back gesture
     * lives. Exclude this small bar from that gesture so swiping inward can
     * open the sidebar instead of being stolen by SystemUI.
     */
    private fun applyGestureExclusion() {
        if (!this::binding.isInitialized || !barAttached) return
        val w = binding.root.width
        val h = binding.root.height
        if (w <= 0 || h <= 0) return
        runCatching {
            binding.root.setSystemGestureExclusionRects(listOf(Rect(0, 0, w, h)))
        }
    }

    private fun applyMirror() {
        binding.rootSidebar.scaleX = if (config.sidebarOnRight) -1f else 1f
    }

    private fun createNotification(): Notification {
        val channelId = SERVICE_NOTIF_CHANNEL_ID
        val channel = NotificationChannel(
            channelId,
            "reYAMF Sidebar Service",
            NotificationManager.IMPORTANCE_LOW
        )
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(channel)

        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("Sidebar Service Running")
            .setContentText("reYAMF Sidebar Service")
            .build()
    }

    private fun stopService() {
        try {
            windowManager.removeView(binding.root)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } catch (e: Exception) {
            Log.d("reYAMF", "Sidebar killed")
        }
        setServiceState(this, ServiceState.STOPPED)
    }
}
