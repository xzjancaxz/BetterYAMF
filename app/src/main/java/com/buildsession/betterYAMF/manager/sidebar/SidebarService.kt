package com.buildsession.betterYAMF.manager.sidebar

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.res.Configuration
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.WindowManager
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.app.NotificationCompat
import androidx.core.graphics.toColorInt
import com.juanarton.batterysense.batterymonitorservice.ServiceState
import com.juanarton.batterysense.batterymonitorservice.setServiceState
import com.buildsession.betterYAMF.R
import com.buildsession.betterYAMF.common.gson
import com.buildsession.betterYAMF.databinding.SidebarLayoutBinding
import com.buildsession.betterYAMF.manager.services.YAMFManagerProxy
import com.buildsession.betterYAMF.manager.sidebar.SidebarMenuService.Companion.SERVICE_NOTIFICATION_ID
import com.buildsession.betterYAMF.manager.sidebar.SidebarMenuService.Companion.SERVICE_NOTIF_CHANNEL_ID
import com.buildsession.betterYAMF.xposed.utils.vibratePhone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.buildsession.betterYAMF.common.model.Config as YAMFConfig

class SidebarService : Service() {

    companion object {
        /* Sent while the sliders move so the bar changes without a restart. */
        const val ACTION_APPLY_CONFIG = "com.buildsession.betterYAMF.action.APPLY_SIDEBAR_CONFIG"
        const val EXTRA_WIDTH = "sidebarWidth"
        const val EXTRA_TRANSPARENCY = "sidebarTransparency"
    }

    lateinit var config: YAMFConfig
    private lateinit var binding: SidebarLayoutBinding
    private lateinit var params : WindowManager.LayoutParams
    private lateinit var windowManager: WindowManager
    private var isServiceRunning = false

    private var initialX: Int = 0
    private var initialY: Int = 0
    private var initialTouchX: Float = 0.toFloat()
    private var initialTouchY: Float = 0.toFloat()
    private var job: Job? = null
    private var movable = false
    private var swipeX = 0
    private var dragging = false
    private var dragFromHandle = false

    var userId = 0
    private var orientation = 0
    private var isShown = false

    private var colorString = "#FFFFFF"

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_APPLY_CONFIG && this::binding.isInitialized) {
            config.sidebarWidth = intent.getIntExtra(EXTRA_WIDTH, config.sidebarWidth)
            config.sidebarTransparency =
                intent.getIntExtra(EXTRA_TRANSPARENCY, config.sidebarTransparency)

            colorString = sidebarColor(config.sidebarTransparency)
            binding.cvSideBar.setCardBackgroundColor(colorString.toColorInt())
            applyBarWidth()
        }
        return START_STICKY
    }

    /**
     * A destroyed service only detaches its window when the whole process goes
     * away. The app usually stays alive, so the bar has to be removed here or
     * it keeps floating (and a second one stacks on top when it is re-enabled).
     */
    override fun onDestroy() {
        if (this::binding.isInitialized) {
            runCatching { windowManager.removeView(binding.root) }
        }
        setServiceState(this, ServiceState.STOPPED)
        isServiceRunning = false
        super.onDestroy()
    }

    private fun sidebarColor(transparency: Int): String =
        if (transparency == 100) {
            "#AAAAAA"
        } else {
            val alpha = (transparency * 255 / 100)
            "#${String.format("%02X", alpha)}AAAAAA"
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

        config = gson.fromJson(YAMFManagerProxy.configJson, YAMFConfig::class.java)

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        )

        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS

        params.gravity = Gravity.NO_GRAVITY

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        windowManager.addView(binding.root, params)

        orientation = if (isLandscape()) 1 else 0

        colorString = sidebarColor(config.sidebarTransparency)

        handleSidebar()

        applyBarWidth()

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
        binding.clickMask.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    dragging = false
                    // Only the handle on top moves the bar. The rest of it is a
                    // button, so touching it never shifts the window by accident.
                    dragFromHandle = event.y <= handleZonePx()
                    storeTouchs(event)
                    if (dragFromHandle) startCounter()
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (dragFromHandle && movable) {
                        moveSidebar(event)
                        dragging = true
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!dragging) openApp(event)
                    dragging = false
                    dragFromHandle = false
                    v.performClick()
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    dragFromHandle = false
                    true
                }

                else -> false
            }
        }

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
        val metrics = resources.displayMetrics
        val viewWidth = binding.root.width
        val viewHeight = binding.root.height

        val savedX = SidebarGeometry.savedX(config, landscape)
        val maxX = (metrics.widthPixels - viewWidth).coerceAtLeast(0)
        params.x = if (savedX == SidebarGeometry.UNSET) maxX else savedX.coerceIn(0, maxX)
        params.y = SidebarGeometry.clampY(configY(landscape), viewHeight, metrics.heightPixels)

        runCatching { windowManager.updateViewLayout(binding.root, params) }
        applyMirror()
    }

    private fun applyMirror() {
        val mirrored = SidebarGeometry.isMirrored(
            params.x,
            binding.rootSidebar.width,
            resources.displayMetrics.widthPixels
        )
        binding.rootSidebar.scaleX = if (mirrored) -1f else 1f
    }

    /** Top strip of the bar that works as a drag handle. */
    private fun handleZonePx(): Float = 28 * resources.displayMetrics.density

    private fun openApp(event: MotionEvent): Boolean {
        job?.cancel()
        movable = false
        vibratePhone(this)
        startService(Intent(this, SidebarMenuService::class.java))
        stopService()
        isShown = false
        swipeX = 0
        return true
    }

    private fun moveSidebar(event: MotionEvent): Boolean {
        swipeX = event.rawX.toInt()
        val metrics = resources.displayMetrics
        val maxX = (metrics.widthPixels - binding.root.width).coerceAtLeast(0)

        params.x = (initialX + (event.rawX - initialTouchX).toInt()).coerceIn(0, maxX)
        params.y = SidebarGeometry.clampY(
            initialY + (event.rawY - initialTouchY).toInt(),
            binding.root.height,
            metrics.heightPixels
        )

        if (movable) {
            windowManager.updateViewLayout(binding.root, params)

            if (isLandscape()) {
                config.landscapeX = params.x
                config.landscapeY = params.y
            } else {
                config.portraitX = params.x
                config.portraitY = params.y
            }

            applyMirror()
            YAMFManagerProxy.updateConfig(gson.toJson(config))
        }
        return true
    }


    private fun storeTouchs(event: MotionEvent): Boolean {
        startCounter()
        initialX = params.x
        initialY = params.y
        initialTouchX = (event.rawX)
        initialTouchY = (event.rawY)
        return true
    }

    private fun startCounter() {
        job = CoroutineScope(Dispatchers.IO).launch {
            delay(200)
            movable = true
            vibratePhone(this@SidebarService)
        }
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
