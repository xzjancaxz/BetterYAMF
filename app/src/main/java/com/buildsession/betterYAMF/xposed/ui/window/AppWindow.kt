package com.buildsession.betterYAMF.xposed.ui.window

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.ActivityTaskManager
import android.app.ITaskStackListenerProxy
import android.content.AttributionSource
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Context.DISPLAY_SERVICE
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.IPackageManagerHidden
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SharedMemory
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Display
import android.view.GestureDetector
import android.view.Gravity
import android.view.IRotationWatcher
import android.view.InputDevice
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceControl
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.WindowManagerHidden
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.ImageButton
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.dynamicanimation.animation.FlingAnimation
import androidx.dynamicanimation.animation.flingAnimationOf
import androidx.wear.widget.RoundedDrawable
import com.github.kyuubiran.ezxhelper.utils.argTypes
import com.github.kyuubiran.ezxhelper.utils.args
import com.github.kyuubiran.ezxhelper.utils.getObject
import com.github.kyuubiran.ezxhelper.utils.getObjectAs
import com.github.kyuubiran.ezxhelper.utils.invokeMethod
import de.robv.android.xposed.XposedHelpers
import com.google.android.material.color.MaterialColors
import com.buildsession.betterYAMF.common.getAttr
import com.buildsession.betterYAMF.common.model.Config
import com.buildsession.betterYAMF.common.model.StartCmd
import com.buildsession.betterYAMF.common.onException
import com.buildsession.betterYAMF.common.runMain
import com.buildsession.betterYAMF.databinding.LeftBackGestureOverlayBinding
import com.buildsession.betterYAMF.databinding.RightBackGestureOverlayBinding
import com.buildsession.betterYAMF.databinding.WindowAppBinding
import com.buildsession.betterYAMF.xposed.services.UserService
import com.buildsession.betterYAMF.xposed.services.YAMFManager
import com.buildsession.betterYAMF.xposed.utils.AppInfoCache
import com.buildsession.betterYAMF.xposed.utils.startAuto
import com.buildsession.betterYAMF.xposed.utils.startActivity
import com.buildsession.betterYAMF.xposed.utils.Instances
import com.buildsession.betterYAMF.xposed.utils.TipUtil
import com.buildsession.betterYAMF.xposed.utils.animateAlpha
import com.buildsession.betterYAMF.xposed.utils.animateResize
import com.buildsession.betterYAMF.xposed.utils.animateScaleThenResize
import com.buildsession.betterYAMF.xposed.utils.dpToPx
import com.buildsession.betterYAMF.xposed.utils.getActivityInfoCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import rikka.hidden.compat.ActivityManagerApis
import java.lang.reflect.Method
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sqrt
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable


// Reflection to InputEvent.setDisplayId is required to inject the Back key
// into the YAMF virtual display; the public API has no displayId setter.
@SuppressLint("ClickableViewAccessibility", "SetTextI18n", "BlockedPrivateApi", "MissingPermission")
class AppWindow(
    val context: Context,
    private val flags: Int,
    private val startCmd: StartCmd?,
    private val onVirtualDisplayCreated: (AppWindow, Int) -> Unit
) :
    TextureView.SurfaceTextureListener, SurfaceHolder.Callback {
    companion object {
        const val TAG = "reYAMF_AppWindow"
        /** A cold app can take several seconds to create its task; never tear down the window before this. */
        private const val HOSTED_TASK_GRACE_MS = 5000L
        /** Dim grey for the pin button while the window is free to move. */
        private val PIN_OFF_COLOR = Color.rgb(138, 138, 138)
        private const val MIN_WINDOW_OPACITY = 0.05f
    }

    lateinit var binding: WindowAppBinding
    lateinit var bindingLeftBackGesture: LeftBackGestureOverlayBinding
    lateinit var bindingRightBackGesture: RightBackGestureOverlayBinding
    private lateinit var virtualDisplay: VirtualDisplay
    
    /**
     * Snapshot of the configuration taken when this window is created.
     * Changing Settings/Config while a window is open must not mutate a live
     * window's windowing mode, backend or geometry.
     */
    private val windowConfig: Config = YAMFManager.config.copy()

    var currentTaskId = startCmd?.taskId ?: -1
    private var isDestroyed = false
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val captureExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "yamf-capture").apply { isDaemon = true }
    }

    private val rotationWatcher = RotationWatcher()
    private val screenRotationWatcher = object : IRotationWatcher.Stub() {
        override fun onRotationChanged(rotation: Int) {
            runMain { keepInScreenAfterRotation(rotation) }
        }
    }
    private val surfaceOnTouchListener = SurfaceOnTouchListener()
    private val surfaceOnGenericMotionListener = SurfaceOnGenericMotionListener()
    var displayId = -1
    /**
     * Stable identity for the window registry. It is always negative, so it can
     * never collide with a display id; [displayId] is 0 for every smooth window
     * and therefore cannot identify a window on its own.
     */
    val windowId: Int = YAMFManager.allocateWindowId()
    var rotateLock = false
    var isMini = false
    var isCollapsed = false
    private var halfWidth = 0
    private var halfHeight = 0
    lateinit var surfaceView: View
    private var newDpi = (context.resources.displayMetrics.densityDpi - windowConfig.reduceDPI)
        .coerceAtLeast(72)
    private var textureSurface: Surface? = null
    private var bootstrapSurfaceTexture: SurfaceTexture? = null
    private var bootstrapSurface: Surface? = null
    private var originalWidth: Int = 0
    private var originalHeight: Int = 0
    private var isResize: Boolean = true
    private var orientation = 0
    /**
     * The virtual display ignores orientation requests from apps, so its rotation
     * always stays 0 and the hosted app is letterboxed upright when it asks for a
     * different orientation. We then resize the display to that orientation
     * ourselves, which avoids SurfaceFlinger rotating the content (that is what
     * left the picture sideways).
     */
    private var ignoreOrientationApplied = false
    private var orientationFollowerStarted = false
    /** Set while the user forced an orientation with the header button. */
    private var manualOrientation: Int? = null
    private var manualAppOrientation = 0
    /** True when the window is closing because the app was sent to fullscreen. */
    private var preserveHostedTaskOnDestroy = false
    /** Pinned windows cannot be moved; the bottom handle becomes an opacity slider. */
    private var isPinned = false
    private var windowOpacity = 1f
    private var opacitySliderValue = 1f
    /** True while a corner resize handle is being dragged. */
    private var isUserResizing = false
    /** Contrast color for the header icons while Colored Controller is active. */
    private var controllerContrastColor: Int? = null
    private var orientationReadErrorLogged = false
    /**
     * Resizing a window that hosts a virtual display forces the app to lay
     * itself out again, so doing it on every touch sample shakes. The drag only
     * moves the preview; the real size is applied when the finger stops for a
     * moment or is released.
     */
    /** Where the content sits inside the window root, for the size preview. */
    private var previewContentX = 0
    private var previewContentY = 0

    private val resizeCommitHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var pendingResizeCommit: (() -> Unit)? = null
    private val resizeCommitRunnable = Runnable {
        val action = pendingResizeCommit
        pendingResizeCommit = null
        runCatching { action?.invoke() }
    }

    private fun scheduleResizeCommit(delayMs: Long, block: () -> Unit) {
        pendingResizeCommit = block
        resizeCommitHandler.removeCallbacks(resizeCommitRunnable)
        resizeCommitHandler.postDelayed(resizeCommitRunnable, delayMs)
    }

    private fun cancelResizeCommit() {
        pendingResizeCommit = null
        resizeCommitHandler.removeCallbacks(resizeCommitRunnable)
    }

    /**
     * Commits the VirtualDisplay size once after a collapse/expand/mini
     * transition has finished, using the final measured surface view size.
     * Intermediate animation frames must never resize the hosted display.
     */
    private fun commitFinalVirtualDisplaySize(attempt: Int = 0) {
        binding.root.post {
            if (isDestroyed || !::virtualDisplay.isInitialized || isCollapsed) return@post
            val view = surfaceView
            val w = view.width
            val h = view.height
            if (w <= 0 || h <= 0) {
                if (attempt < 5 && !isDestroyed) {
                    binding.root.postDelayed({ commitFinalVirtualDisplaySize(attempt + 1) }, 80L)
                }
                return@post
            }
            val targetW = if (isMini) w * 2 + halfWidth else w
            val targetH = if (isMini) h * 2 + halfHeight else h
            if (targetW > 0 && targetH > 0) resizeVirtualDisplay(targetW, targetH)
        }
    }

    private fun finishWindowTransition(commitVd: Boolean = true) {
        isWindowTransitioning = false
        isResize = true
        if (commitVd) commitFinalVirtualDisplaySize()
    }

    private var params = WindowManager.LayoutParams()
    private var paramsBg = WindowManager.LayoutParams()
    private var keepInScreenAnimator: ValueAnimator? = null
    private var xFlingAnimation: FlingAnimation? = null
    private var yFlingAnimation: FlingAnimation? = null
    private var lastSurfaceWidth = 0
    private var lastSurfaceHeight = 0
    private val createdAt = SystemClock.uptimeMillis()
    @Volatile private var suppressResizeUntil = 0L
    private var lastSurfaceResizeTime = 0L
    private var lastSurfaceDpi = 0
    private var lastTaskSignature: String? = null
    private var inputForwardingErrorLogged = false
    private val homePackage: String? by lazy {
        context.packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            PackageManager.MATCH_DEFAULT_ONLY
        )?.activityInfo?.packageName
    }
    private val setInputDisplayId: Method? by lazy {
        runCatching {
            Class.forName("android.view.InputEvent")
                .getDeclaredMethod("setDisplayId", Integer.TYPE)
                .apply { isAccessible = true }
        }.getOrNull()
    }
    private var lastClickTime = 0L
    private val DOUBLE_CLICK_TIME_DELTA: Long = 300
    private var isSuperShown = false
    private var hostedTaskValidationToken = 0
    private var hostedTaskWatchdogStarted = false
    private var smoothTouchListener: Any? = null
    private val trustedOverlayPrivateFlag = 0x20000000
    private var smoothInsetX = 0
    private var smoothInsetY = 0
    private var smoothInsetReady = false
    private var raiseScheduled = false
    private var raiseInProgress = false
    @Volatile private var captureInFlight = false
    /** True while collapse/mini/expand animations are resizing the card. */
    private var isWindowTransitioning = false
    private var leftGestureWindowAdded = false
    private var legacyFrameInsetReady = false
    private var legacyFrameInsetX = 0
    private var legacyFrameInsetY = 0
    private var rightGestureWindowAdded = false
    private var rootWindowAdded = false
    private var virtualDisplayReleased = false

    /**
     * Restores this window to the configured default size, centered on screen.
     * Called directly from YAMFManager on the system_server main thread; the
     * old implicit broadcast could not target a non-exported receiver safely.
     */
    fun resetWindowSizeAndPosition() {
        // Pinned windows are locked in place and collapsed/mini windows are
        // restored by their own expand path; resetting their layout here broke
        // the pin lock or left a mini window in an inconsistent state.
        if (isDestroyed || isPinned || isCollapsed || isMini || !binding.root.isAttachedToWindow) return
        val lp = binding.root.layoutParams as? WindowManager.LayoutParams ?: return
        val (insetX, insetY) = frameInset()
        val dm = getRealScreenMetrics()
        val width = 200.dpToPx().toInt()
        val height = 300.dpToPx().toInt()
        // lp.x/y are window coordinates relative to the frame origin; raw
        // screen center must be offset by the display inset.
        lp.x = ((dm.widthPixels - width) / 2 - insetX).coerceAtLeast(0)
        lp.y = ((dm.heightPixels - height) / 2 - insetY).coerceAtLeast(0)
        runCatching { Instances.windowManager.updateViewLayout(binding.root, lp) }
        binding.vSizePreviewer.updateLayoutParams {
            this.width = width
            this.height = height
        }
        surfaceView.updateLayoutParams {
            this.width = width
            this.height = height
        }
    }

    init {
        runCatching {
            binding = WindowAppBinding.inflate(LayoutInflater.from(context))
            bindingLeftBackGesture = LeftBackGestureOverlayBinding.inflate(LayoutInflater.from(context))
            bindingRightBackGesture = RightBackGestureOverlayBinding.inflate(LayoutInflater.from(context))
        }.onException { e ->
            Log.e(TAG, "Failed to create new window, did you reboot?", e)
            TipUtil.showToast("Failed to create new window, did you reboot?")
        }.onSuccess {
            // doInit was unguarded: any platform call that this ROM does not
            // provide aborted the whole construction, leaving a virtual display
            // behind and no window at all.
            runCatching { doInit() }.onFailure { error ->
                Log.e(TAG, "doInit failed for display $displayId", error)
                rollbackFailedInit()
            }
        }
    }

    private fun doInit() {
        when(windowConfig.surfaceView) {
            0 -> {
                surfaceView = binding.viewSurface
                binding.viewTexture.visibility = View.GONE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    binding.viewSurface.setSurfaceLifecycle(
                        SurfaceView.SURFACE_LIFECYCLE_FOLLOWS_ATTACHMENT
                    )
                }
            }
            1 -> {
                surfaceView = binding.viewTexture
                binding.viewSurface.visibility = View.GONE
            }
        }
        setupTouchableRegionListener()
        applyBottomBarBackground()
        binding.root.onTouchEventListener = { event ->
            val action = event.actionMasked
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (!isDestroyed && !YAMFManager.isTop(windowId)) {
                    // Only schedule the real raise; the logical order is moved
                    // after the overlay has actually been re-added on top.
                    scheduleRaiseWindow()
                }
            }
        }

        // The size preview can stick out to the left of its original bounds
        // while the left handle is dragged. The surrounding cards clip to their
        // rounded outline, which cut the preview and made it look like it only
        // grew to the right.
        listOf(binding.cvParent, binding.cvBackground).forEach { card ->
            card.clipChildren = false
            card.clipToPadding = false
            card.clipToOutline = false
        }

        // The size preview has to live directly under the window root: inside
        // the content card it was clipped to the old window bounds, which cut
        // it off while the left handle pushed it past them.
        runCatching {
            val preview = binding.vSizePreviewer
            (preview.parent as? android.view.ViewGroup)?.removeView(preview)
            val lp = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            )
            lp.leftToLeft = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
            lp.topToTop = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
            binding.root.addView(preview, lp)
        }
        // Show the correct icon immediately. Waiting for a task-stack callback left the
        // collapsed bubble blank or displaying a previous task's icon.
        startCmd?.componentName?.let { component ->
            updateAppIcon(component, startCmd.userId ?: 0)
        }

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                    WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM,
            PixelFormat.TRANSLUCENT
        )

        val displayManager = context.getSystemService(DISPLAY_SERVICE) as DisplayManager
        val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
        val rotation = display?.rotation ?: Surface.ROTATION_0
        
        val dm = getRealScreenMetrics()
        val screenWidth = dm.widthPixels
        val screenHeight = dm.heightPixels
        val windowWidth = windowConfig.defaultWindowWidth.dpToPx().toInt()
        val windowHeight = windowConfig.defaultWindowHeight.dpToPx().toInt()

        params.apply {
            gravity = Gravity.TOP or Gravity.START
            
            // The virtual display is always created with the portrait base size;
            // the hosted app's orientation is followed by resizing the display
            // (see applyOrientation), never by rotating the window on creation.
            when (rotation) {
                Surface.ROTATION_0, Surface.ROTATION_180 -> {
                    // Center horizontally, use windowConfig.portraitY if set, else center vertically with offset
                    x = (screenWidth - windowWidth) / 2
                    y = if (windowConfig.portraitY != 0) windowConfig.portraitY else (screenHeight - windowHeight) / 2 - 80.dpToPx().toInt()
                }
                Surface.ROTATION_90, Surface.ROTATION_270 -> {
                    // Center horizontally, use windowConfig.landscapeY if set, else center vertically
                    x = (screenWidth - windowWidth) / 2
                    y = if (windowConfig.landscapeY != 0) windowConfig.landscapeY else (screenHeight - windowHeight) / 2
                }
                else -> {
                    x = 0
                    y = 0
                }
            }

            if (startCmd?.fromGesture == true) {
                val margin = 18.dpToPx().toInt()
                x = (screenWidth - windowWidth - margin).coerceAtLeast(0)
                y = 24.dpToPx().toInt().coerceAtMost((screenHeight - windowHeight).coerceAtLeast(0))
            }
        }

        // HyperOS keeps the white resize handle under the window in every
        // orientation.  The old landscape side handle was visually noisy and
        // could end up outside the rotated content bounds.
        updateBarControllerVisibility()


        paramsBg = WindowManager.LayoutParams(
            20.dpToPx().toInt(),
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        )
        paramsBg.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS

        bindingLeftBackGesture.root.let {
            paramsBg.gravity = Gravity.START or Gravity.TOP
            Instances.windowManager.addView(bindingLeftBackGesture.root, paramsBg)
            leftGestureWindowAdded = true
        }

        bindingRightBackGesture.root.let {
            val paramsBgR = WindowManager.LayoutParams(
                20.dpToPx().toInt(),
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            )
            paramsBgR.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            paramsBgR.gravity = Gravity.END or Gravity.TOP
            Instances.windowManager.addView(bindingRightBackGesture.root, paramsBgR)
            rightGestureWindowAdded = true
        }

        // Mark the overlay window as a trusted overlay so touches passing
        // through the excluded content region are not blocked by Android's
        // untrusted-touch occlusion check when the window is pinned.
        runCatching {
            val privateFlags = XposedHelpers.getIntField(params, "privateFlags")
            XposedHelpers.setIntField(params, "privateFlags", privateFlags or trustedOverlayPrivateFlag)
        }.onFailure { Log.w(TAG, "Unable to mark overlay window as trusted", it) }
        binding.root.let { layout ->
            Instances.windowManager.addView(layout, params)
            rootWindowAdded = true
        }
        binding.root.post {
            markSurfaceTrustedOverlay()
            refreshLegacyFrameInset()
        }
        runCatching {
            Instances.iWindowManager.watchRotation(screenRotationWatcher, Display.DEFAULT_DISPLAY)
        }.onFailure { error ->
            Log.w(TAG, "Unable to watch main display rotation", error)
        }

        binding.rootClickMask.setOnTouchListener { _, event ->
            moveGestureDetector.onTouchEvent(event)
            moveToTopIfNeed(event)

            finishMoveGesture(event)
            true
        }

        binding.cvBarSideClickMask.setOnClickListener {
            val clickTime = System.currentTimeMillis()
            if (clickTime - lastClickTime < DOUBLE_CLICK_TIME_DELTA) {
                isResize = false

                binding.cvappIcon.visibility = View.INVISIBLE
                animateAlpha(binding.rlBarControllerBottom, 1f, 0f) {
                    setBottomBarVisible(false)
                }

                animateScaleThenResize(
                    binding.cvParent,
                    1F, 1F,
                    0F, 0F,
                    0.5F, 0.5F,
                    0, 0,
                    context
                ) {
                    onDestroy()
                }
            }
            lastClickTime = clickTime
        }

        // The header no longer moves the window; the bottom handle is the only
        // drag handle, and it turns into the opacity slider while pinned.
        binding.cvBarClickMask.setOnTouchListener { _, event ->
            if (isPinned) return@setOnTouchListener false
            moveGestureDetector.onTouchEvent(event)
            moveToTopIfNeed(event)
            finishMoveGesture(event)
            true
        }
        binding.ibBarPin.setOnClickListener { setPinned(!isPinned) }
        binding.ibBarBack.setOnClickListener { sendBackKeyToHostedWindow() }
        binding.ibBarCapture.setOnClickListener { captureHostedWindow() }
        binding.opacitySlider.addOnChangeListener { _, value, fromUser ->
            if (fromUser) applyWindowOpacity(value / 100f)
        }
        updatePinState()

        binding.ibBarCollapse.setOnClickListener { binding.ibCollapse.performClick() }
        binding.ibBarRotate.setOnClickListener { manualRotate() }
        binding.ibBarFullscreen.setOnClickListener { binding.ibFullscreen.performClick() }
        binding.ibBarClose.setOnClickListener { binding.ibClose.performClick() }

        binding.cvBarSideClickMask.setOnTouchListener(object : View.OnTouchListener {
             private var startRawY = 0f
             private val threshold = 80.dpToPx()
             private var isSwiping = false

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                moveToTopIfNeed(event)
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startRawY = event.rawY
                        isSwiping = true
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (!isSwiping) return false
                        val diffY = event.rawY - startRawY
                        
                        if (diffY < 0) { // Swipe up - Shrink and fade
                            val progress = (-diffY / threshold).coerceIn(0f, 1f)
                            val scale = 1f - (progress * 0.3f)
                            val alpha = 1f - progress
                            binding.cvParent.scaleX = scale
                            binding.cvParent.scaleY = scale
                            binding.cvParent.alpha = alpha
                            
                            binding.viewFullScreenMask.visibility = View.GONE
                            binding.tvFullScreenPrompt.visibility = View.GONE
                        } else { // Swipe down - Enlarge and show full screen mask
                            val progress = (diffY / threshold).coerceIn(0f, 1f)
                            val scale = 1f + (progress * 0.2f)
                            binding.cvParent.scaleX = scale
                            binding.cvParent.scaleY = scale
                            binding.cvParent.alpha = 1f
                            
                            if (diffY > threshold) {
                                binding.viewFullScreenMask.visibility = View.VISIBLE
                                binding.tvFullScreenPrompt.visibility = View.VISIBLE
                            } else {
                                binding.viewFullScreenMask.visibility = View.GONE
                                binding.tvFullScreenPrompt.visibility = View.GONE
                            }
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (!isSwiping) return false
                        val diffY = event.rawY - startRawY
                        
                        if (diffY < -threshold) { // Swipe up past threshold - Close
                            animateScaleThenResize(
                                binding.cvParent,
                                binding.cvParent.scaleX, binding.cvParent.scaleY,
                                0f, 0f,
                                0.5f, 0.5f,
                                0, 0,
                                context
                            ) {
                                onDestroy()
                            }
                        } else if (diffY > threshold) { // Swipe down past threshold - Full Screen
                            val topTask = getTopRootTask()
                            if (topTask == null) {
                                // The display/task disappeared before the release:
                                // restore the window instead of swallowing the gesture.
                                resetWindow()
                            } else {
                                preserveHostedTaskOnDestroy = true
                                runCatching {
                                    Instances.activityTaskManager.moveRootTaskToDisplay(topTask.taskId, 0)
                                    Instances.activityManager.moveTaskToFront(topTask.taskId, 0)
                                }.onSuccess {
                                    onDestroy()
                                }.onFailure {
                                    preserveHostedTaskOnDestroy = false
                                    resetWindow()
                                }
                            }
                        } else {
                            resetWindow()
                        }
                        isSwiping = false
                        return true
                    }
                }
                return false
            }

            private fun resetWindow() {
                binding.cvParent.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setDuration(200)
                    .start()
                binding.viewFullScreenMask.visibility = View.GONE
                binding.tvFullScreenPrompt.visibility = View.GONE
            }
        })

        rightResize(binding.ibRightResize)
        leftResize(binding.ibLeftResize)

        surfaceView.setOnTouchListener(surfaceOnTouchListener)
        surfaceView.setOnGenericMotionListener(surfaceOnGenericMotionListener)

        binding.ibClose.setOnClickListener {
            isResize = false

            binding.cvappIcon.visibility = View.INVISIBLE
            animateAlpha(binding.rlBarControllerBottom, 1f, 0f) {
                setBottomBarVisible(false)
            }

            animateScaleThenResize(
                binding.cvParent,
                1F, 1F,
                0F, 0F,
                0.5F, 0.5F,
                0, 0,
                context
            ) {
                onDestroy()
            }
        }

        binding.ibFullscreen.setOnClickListener {
            animateAlpha(binding.clSuperLayout, 1f, 0f)
            // The task is being sent to the main display; closing the card must
            // not remove it. Set the flag only after the task was resolved and
            // moved, otherwise a missing root task left it stuck and closing
            // later never removed the hosted task.
            if (windowConfig.windowMode == 1) {
                preserveHostedTaskOnDestroy = true
                YAMFManager.smoothToFullscreen(currentTaskId)
                binding.ibClose.callOnClick()
            } else {
                val topRootTask = getTopRootTask()
                if (topRootTask != null) {
                    runCatching {
                        Instances.activityTaskManager.moveRootTaskToDisplay(topRootTask.taskId, 0)
                    }.onSuccess {
                        preserveHostedTaskOnDestroy = true
                        binding.ibClose.callOnClick()
                    }.onFailure { t ->
                        preserveHostedTaskOnDestroy = false
                        if (t is Error) throw t
                        TipUtil.showToast("${t.message}")
                    }
                } else {
                    preserveHostedTaskOnDestroy = false
                }
            }
        }

        binding.ibMinimize.setOnClickListener {
            if (isWindowTransitioning) return@setOnClickListener
            isSuperShown = false
            binding.apply {
                animateAlpha(binding.clSuperLayout, 1f, 0f)
                binding.clSuperLayout.visibility = View.GONE
                changeMini()
            }
            // Move the launcher task to front via ActivityManager instead of
            // relying on HOME key injection, which is unreliable on Android 14
            // when a virtual display owns focus. This always brings the
            // launcher to front instantly.
            runCatching {
                val tasks = Instances.activityManager.getRunningTasks(20)
                val homeTask = tasks.firstOrNull { t ->
                    val pkg = t.baseActivity?.packageName ?: t.topActivity?.packageName ?: ""
                    YAMFManager.isLauncherPackage(pkg)
                }
                if (homeTask != null) {
                    Instances.activityManager.moveTaskToFront(homeTask.taskId, 0)
                } else {
                    YAMFManager.pressHomeKeyPublic()
                }
            }.onFailure {
                // Input injection as last resort
                YAMFManager.pressHomeKeyPublic()
            }
        }

        binding.ibCollapse.setOnClickListener {
            if (isWindowTransitioning) return@setOnClickListener
            isSuperShown = false
            binding.apply {
                animateAlpha(binding.clSuperLayout, 1f, 0f)
                binding.clSuperLayout.visibility = View.GONE
                changeCollapsed()
            }
            true
        }

        binding.ibSuperClose.setOnClickListener {
            isSuperShown = false
            animateAlpha(binding.clSuperLayout, 1f, 0f)
        }

        binding.clSuperLayout.visibility = View.GONE

        if (windowConfig.windowMode == 0) { // Virtual Display
            val initialWidth = windowConfig.defaultWindowWidth.dpToPx().toInt()
            val initialHeight = windowConfig.defaultWindowHeight.dpToPx().toInt()
            // Never request system decorations on the virtual display: WMS would
            // start its secondary launcher and wallpaper there, which showed up
            // as another screen flashing behind/inside the card before the app
            // drew, and left a navigation bar window in the display.
            val effectiveFlags = flags and (1 shl 9).inv() // VIRTUAL_DISPLAY_FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS
            bootstrapSurfaceTexture = SurfaceTexture(false).apply {
                setDefaultBufferSize(initialWidth, initialHeight)
            }
            bootstrapSurface = Surface(bootstrapSurfaceTexture)
            val displayName = "yamf${System.currentTimeMillis()}"
            val baseFlags = effectiveFlags or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            fun createWith(vdFlags: Int) = Instances.displayManager.createVirtualDisplay(
                displayName,
                initialWidth,
                initialHeight,
                newDpi.coerceAtLeast(72),
                bootstrapSurface,
                vdFlags
            )
            // The PUBLIC bit is controlled by the Flags setting (enabled by
            // default, migrated from old configs). A public display is visible
            // to every app, like a real secondary screen; if the ROM refuses
            // the flag, fall back to a private one. When PUBLIC is unchecked
            // the display is created private directly.
            val wantsPublic = (flags and DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC) != 0
            val privateFlags = baseFlags and DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC.inv()
            virtualDisplay = if (wantsPublic) {
                runCatching {
                    createWith(baseFlags)
                }.getOrElse { error ->
                    Log.w(TAG, "Public virtual display not allowed, using a private one", error)
                    createWith(privateFlags)
                }
            } else {
                createWith(privateFlags)
            }
            lastSurfaceWidth = initialWidth
            lastSurfaceHeight = initialHeight
            lastSurfaceDpi = newDpi
            displayId = virtualDisplay.display.displayId
            // Freeze the display rotation and follow the hosted app's orientation
            // ourselves by resizing the display. Letting WMS rotate the virtual
            // display makes SurfaceFlinger rotate the whole frame into the base
            // surface, which is what left landscape apps sideways.
            requestIgnoreOrientation()
            startOrientationFollower()
            binding.root.post(::attachRenderingSurfaceIfReady)
            // WMS creates the DisplayContent a few frames after the virtual
            // display is created; retry the IME policy until it takes effect.
            applyImePolicy()
            
            (surfaceView as? TextureView)?.surfaceTextureListener = this
            (surfaceView as? SurfaceView)?.holder?.addCallback(this)
            runCatching {
                Instances.iWindowManager.watchRotation(rotationWatcher, displayId)
            }.onFailure { error ->
                Log.w(TAG, "Unable to watch display $displayId rotation", error)
            }
        } else { // Smooth Freeform
            displayId = 0 // Main display: the hosted task is a real freeform
            // window on the main display; this overlay only draws the chrome.
            // Keep the surface view INVISIBLE (not GONE) so it still measures
            // at the configured content width/height: the card then has real
            // content bounds for updateSmoothBounds and the resize handles, but
            // it never draws or creates a surface.
            surfaceView.visibility = View.INVISIBLE
            // Collapse/rotate/pin are legacy Virtual Display controls; in
            // native freeform they would shrink or lock only the overlay
            // chrome while leaving the task window untouched.
            binding.ibBarCollapse.visibility = View.GONE
            binding.ibBarRotate.visibility = View.GONE
            binding.ibBarPin.visibility = View.GONE
            binding.cvParent.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                if (windowConfig.windowMode == 1 && !isDestroyed) updateSmoothBounds()
            }
            binding.cvParent.post {
                refreshSmoothWindowInset()
                updateSmoothBounds()
            }
        }
        
        val width = windowConfig.defaultWindowWidth.dpToPx().toInt()
        val height = windowConfig.defaultWindowHeight.dpToPx().toInt()
        surfaceView.updateLayoutParams {
            this.width = width
            this.height = height
        }
        binding.vSizePreviewer.updateLayoutParams {
            this.width = width
            this.height = height
        }
        // INVISIBLE still takes part in measurement, and a full-size preview
        // kept the window as big as the content after collapsing: the whole
        // invisible area then swallowed touches.
        binding.vSizePreviewer.visibility = View.GONE
        // During the gesture handoff the task is moved to the virtual display by
        // onVirtualDisplayCreated().  Do not move it while cvParent is still
        // invisible: SurfaceFlinger would briefly expose the task's bootstrap
        // surface (a black/loading card) before the floating window is laid out.
        // The resulting frame looked like a second animation from the centre to
        // the corner.  Non-gesture launches retain the original ordering so the
        // normal scale-in animation is not delayed.
        val fromGesture = startCmd?.fromGesture == true
        if (!fromGesture) {
            onVirtualDisplayCreated(this, displayId)
            updateFocusedDisplay(YAMFManager.currentDisplayId)
        }

        isResize = false
        binding.cvBackground.post {
            if (isDestroyed) return@post
            originalWidth = binding.cvBackground.width
            originalHeight = binding.cvBackground.height
            binding.cvBackground.visibility = View.VISIBLE

            // The window rounded-corner setting applies to the chrome only:
            // header top corners and bottom bar. The content surface stays
            // square between them, so it never gets clipped corners, dark
            // corner fills or wallpaper leaking through native SurfaceView
            // rounding.
            binding.cvBackground.radius = 0f
            binding.cvBackground.clipToOutline = false
            binding.cvParent.clipToOutline = false
            binding.cvappIcon.radius = windowConfig.windowRoundedCorner.dpToPx()


            binding.cvParent.radius = windowConfig.windowRoundedCorner.dpToPx()
            originalWidth = binding.cvParent.width
            originalHeight = binding.cvParent.height
            binding.cvParent.visibility = View.VISIBLE
            if (windowConfig.windowMode == 1) {
                binding.root.post {
                    if (!isDestroyed) {
                        refreshSmoothWindowInset()
                        updateSmoothBounds()
                    }
                }
            }

            if (fromGesture) {
                setBackgroundWrapContent()
                binding.cvBackground.scaleX = 1f
                binding.cvBackground.scaleY = 1f
                binding.root.alpha = 1f
                binding.cvParent.strokeWidth = 1.dpToPx().toInt()
                isResize = true
            } else {
                animateScaleThenResize(
                    binding.cvBackground,
                    0F, 0F,
                    1F, 1F,
                    0.5F, 0.5F,
                    originalWidth, originalHeight,
                    context
                ) {
                    setBackgroundWrapContent()

                    mainScope.launch {
                        delay(200)
                        if (isDestroyed) return@launch
                        binding.cvParent.strokeWidth = 1.dpToPx().toInt()
                    }

                    isResize = true
                }
            }

            if (fromGesture) {
                // The window is now measured, visible and already positioned at
                // the final corner.  Only now hand the task to the virtual
                // display, keeping the compositor handoff under this surface.
                onVirtualDisplayCreated(this@AppWindow, displayId)
                updateFocusedDisplay(YAMFManager.currentDisplayId)
            }
        }

    }

    /** Updates chrome immediately when focus changes; replaces a permanent 500 ms polling loop. */
    fun updateFocusedDisplay(focusedDisplayId: Int) {
        if (isDestroyed || !::binding.isInitialized) return
        val showGestures = windowConfig.windowMode == 0 && !isMini && !isCollapsed &&
            focusedDisplayId == displayId
        bindingLeftBackGesture.root.visibility = if (showGestures) View.VISIBLE else View.GONE
        bindingRightBackGesture.root.visibility = if (showGestures) View.VISIBLE else View.GONE

        updateBarControllerVisibility()
    }

    private fun applyBottomBarBackground() {
        val radius = windowConfig.windowRoundedCorner.dpToPx().coerceAtLeast(0f)
        // Rounded corners belong to the chrome only: top corners of the header
        // (where the buttons are) and bottom corners of the footer (where the
        // handle is). Content between them stays square.
        binding.ibSuper.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(0xFF17181C.toInt())
            cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
        }
        binding.rlBarControllerBottom.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(0xFF17181C.toInt())
            cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, radius, radius, radius, radius)
        }
    }

    private fun setBottomBarVisible(show: Boolean) {
        if (!::binding.isInitialized) return
        binding.rlBarControllerBottom.visibility = if (show) View.VISIBLE else View.GONE
        if (show) updatePinState()
    }

    /** Keep the resize affordance below the content, including landscape. */
    private fun updateBarControllerVisibility() {
        if (!::binding.isInitialized) return
        val show = !isMini && !isCollapsed
        binding.rlBarControllerSide.visibility = View.GONE
        setBottomBarVisible(show)
    }

    /** Applies the pin look/behaviour: handle when free, opacity slider when fixed. */
    private fun updatePinState() {
        if (!::binding.isInitialized) return
        val iconColor = controllerContrastColor
        val pinOnColor = iconColor ?: Color.WHITE
        val pinOffColor = iconColor?.let { ColorUtils.setAlphaComponent(it, 0x80) } ?: PIN_OFF_COLOR
        binding.ibBarPin.imageTintList =
            ColorStateList.valueOf(if (isPinned) pinOnColor else pinOffColor)
        binding.ibBarPin.isSelected = isPinned
        binding.ibBarPin.contentDescription = if (isPinned) "Unpin" else "Pin"
        binding.cvBar.visibility = if (isPinned) View.GONE else View.VISIBLE
        binding.cvBarClickMask.visibility = if (isPinned) View.GONE else View.VISIBLE
        binding.opacitySlider.visibility = if (isPinned) View.VISIBLE else View.GONE
        // Back/capture only exist in the normal (unpinned) bottom bar; when
        // pinned the bar becomes the compact opacity slider.
        binding.ibBarBack.visibility = if (isPinned) View.GONE else View.VISIBLE
        binding.ibBarCapture.visibility = if (isPinned) View.GONE else View.VISIBLE
        binding.ibBarBack.isEnabled = !isPinned
        binding.ibBarCapture.isEnabled = !isPinned
        // While pinned the window is fixed: resizing, minimising, fullscreen and
        // closing are disabled and shown in dim grey.
        val headerButtons = listOf(
            binding.ibBarCollapse,
            binding.ibBarRotate,
            binding.ibBarFullscreen,
            binding.ibBarClose
        )
        headerButtons.forEach { button ->
            button.isEnabled = !isPinned
            button.imageTintList = ColorStateList.valueOf(
                if (isPinned) PIN_OFF_COLOR else (iconColor ?: Color.WHITE)
            )
            button.alpha = if (isPinned) 0.6f else 1f
        }
        binding.ibLeftResize.isEnabled = !isPinned
        binding.ibRightResize.isEnabled = !isPinned
        if (isPinned) {
            val value = (Math.round(
                opacitySliderValue.coerceIn(MIN_WINDOW_OPACITY, 1f) * 100f / 5f
            ) * 5f).coerceIn(5f, 100f)
            if (binding.opacitySlider.value != value) binding.opacitySlider.value = value
        }
    }

    private fun setPinned(pinned: Boolean) {
        if (isDestroyed || !::binding.isInitialized) return
        isPinned = pinned
        if (!pinned) {
            // The opacity slider only exists while pinned. Leaving pinned mode
            // restores normal opacity, otherwise a lowered opacity would stay
            // with no way to change it back.
            windowOpacity = 1f
            opacitySliderValue = 1f
            val params = binding.root.layoutParams as? WindowManager.LayoutParams
            if (params != null && params.alpha != 1f) {
                params.alpha = 1f
                runCatching { Instances.windowManager.updateViewLayout(binding.root, params) }
            }
        }
        updatePinState()
        binding.root.requestLayout()
    }

    private fun applyWindowOpacity(sliderValue: Float) {
        if (isDestroyed || !::binding.isInitialized) return
        opacitySliderValue = sliderValue.coerceIn(MIN_WINDOW_OPACITY, 1f)
        windowOpacity = opacitySliderValue
        val params = binding.root.layoutParams as? WindowManager.LayoutParams ?: return
        params.alpha = windowOpacity
        runCatching { Instances.windowManager.updateViewLayout(binding.root, params) }
    }

    private fun applyImePolicy(attempt: Int = 0) {
        if (isDestroyed || virtualDisplayReleased || displayId <= 0) return
        val desired = if (windowConfig.showImeInWindow) {
            WindowManagerHidden.DISPLAY_IME_POLICY_LOCAL
        } else {
            WindowManagerHidden.DISPLAY_IME_POLICY_FALLBACK_DISPLAY
        }
        val applied = runCatching {
            val wm = Instances.windowManager as WindowManagerHidden
            wm.setDisplayImePolicy(displayId, desired)
            val current = runCatching { wm.getDisplayImePolicy(displayId) }.getOrNull()
            current == null || current == desired
        }.getOrDefault(false)
        if (!applied && attempt < 16 && !isDestroyed) {
            binding.root.postDelayed({ applyImePolicy(attempt + 1) }, 80L)
        }
    }

    private fun removeWindowViews() {
        if (!::binding.isInitialized) return
        if (rootWindowAdded) {
            runCatching { Instances.windowManager.removeViewImmediate(binding.root) }
            rootWindowAdded = false
        }
        if (leftGestureWindowAdded) {
            runCatching { Instances.windowManager.removeViewImmediate(bindingLeftBackGesture.root) }
            leftGestureWindowAdded = false
        }
        if (rightGestureWindowAdded) {
            runCatching { Instances.windowManager.removeViewImmediate(bindingRightBackGesture.root) }
            rightGestureWindowAdded = false
        }
    }

    private fun rollbackFailedInit() {
        if (isDestroyed) return
        isDestroyed = true
        cancelResizeCommit()
        hostedTaskValidationToken++
        mainScope.cancel()
        runCatching { captureExecutor.shutdown() }
        keepInScreenAnimator?.cancel()
        xFlingAnimation?.cancel()
        yFlingAnimation?.cancel()
        if (::surfaceView.isInitialized) runCatching { surfaceView.animate().cancel() }
        if (::binding.isInitialized) runCatching { binding.cvParent.animate().cancel() }
        runCatching { Instances.iWindowManager.removeRotationWatcher(rotationWatcher) }
        runCatching { Instances.iWindowManager.removeRotationWatcher(screenRotationWatcher) }
        if (::binding.isInitialized) {
            smoothTouchListener?.let { listener ->
                runCatching {
                    XposedHelpers.callMethod(
                        binding.root.viewTreeObserver,
                        "removeOnComputeInternalInsetsListener",
                        listener
                    )
                }
            }
            smoothTouchListener = null
        }
        YAMFManager.removeWindow(windowId)
        releaseVirtualDisplayNow()
        runMain { removeWindowViews() }
    }

    fun onDestroy() {
        if (isDestroyed) return
        isDestroyed = true
        cancelResizeCommit()
        hostedTaskValidationToken++

        mainScope.cancel()
        runCatching { captureExecutor.shutdown() }
        keepInScreenAnimator?.cancel()
        xFlingAnimation?.cancel()
        yFlingAnimation?.cancel()
        if (::surfaceView.isInitialized) runCatching { surfaceView.animate().cancel() }
        if (::binding.isInitialized) runCatching { binding.cvParent.animate().cancel() }

        runCatching { Instances.iWindowManager.removeRotationWatcher(rotationWatcher) }
        runCatching { Instances.iWindowManager.removeRotationWatcher(screenRotationWatcher) }
        
        YAMFManager.removeWindow(windowId)
        if (windowConfig.windowMode == 0) {
            // Closing the card must close the app. Releasing the virtual display
            // alone makes WindowManager move the hosted task back to the main
            // display, so the app reappeared fullscreen behind the card. Remove
            // the hosted task explicitly, unless it was just sent to fullscreen
            // on purpose (fullscreen button / swipe down).
            var closingTaskId = 0
            if (!preserveHostedTaskOnDestroy) {
                // Only remove the fixed hosted task. If it is already gone,
                // never guess and delete another task that happens to be on
                // this display.
                var hostedTaskId = findHostedTask()?.taskId ?: 0
                if (hostedTaskId <= 0) {
                    val configuredTaskId = startCmd?.taskId ?: -1
                    if (configuredTaskId > 0 && hostedTaskExists(configuredTaskId)) {
                        hostedTaskId = configuredTaskId
                    }
                }
                if (hostedTaskId <= 0) {
                    // A window opened from the app list may be closed before the
                    // first task callback arrived. Only accept a single
                    // non-home task that matches the requested component.
                    val live = liveHostedTasks()
                    val component = startCmd?.componentName
                    if (live.size == 1 && component != null) {
                        val task = live[0]
                        val matches = task.topActivity?.packageName == component.packageName ||
                            task.baseActivity?.packageName == component.packageName
                        if (matches) hostedTaskId = task.taskId
                    }
                }
                if (hostedTaskId > 0) {
                    closingTaskId = hostedTaskId
                    runCatching {
                        Instances.activityTaskManager.invokeMethod(
                            "removeTask",
                            args(hostedTaskId),
                            argTypes(Integer.TYPE)
                        )
                        Log.i(TAG, "Closed hosted task $hostedTaskId")
                    }.onFailure { Log.w(TAG, "Unable to close hosted task $hostedTaskId", it) }
                }
            }
            if (closingTaskId > 0) {
                // Keep the virtual display alive until the task has really been
                // removed. Releasing it while the close transition is still
                // running reparents the task to the main display for a few
                // frames, which showed the app flashing at the top-left corner.
                releaseVirtualDisplayAfterTaskGone(closingTaskId)
            } else {
                releaseVirtualDisplayNow()
            }
        } else {
            val tid = currentTaskId
            YAMFManager.smoothFreeformTasks.remove(tid)
            YAMFManager.smoothFreeformBounds.remove(tid)
            if (!preserveHostedTaskOnDestroy && tid > 0) {
                runCatching {
                    Instances.activityTaskManager.invokeMethod(
                        "removeTask",
                        args(tid),
                        argTypes(Integer.TYPE)
                    )
                }.onFailure { Log.w(TAG, "Unable to remove smooth task $tid", it) }
            }
        }
        if (::binding.isInitialized) {
            smoothTouchListener?.let { listener ->
                runCatching {
                    XposedHelpers.callMethod(
                        binding.root.viewTreeObserver,
                        "removeOnComputeInternalInsetsListener",
                        listener
                    )
                }
            }
            smoothTouchListener = null
        }
        
        runMain { removeWindowViews() }
    }

    private fun releaseVirtualDisplayNow() {
        if (virtualDisplayReleased) return
        virtualDisplayReleased = true
        runCatching { textureSurface?.release() }
        textureSurface = null
        releaseBootstrapSurface()
        if (::virtualDisplay.isInitialized) {
            runCatching { virtualDisplay.surface = null }
            runCatching { virtualDisplay.release() }
        }
    }

    private fun releaseVirtualDisplayAfterTaskGone(taskId: Int) {
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val deadline = SystemClock.uptimeMillis() + 2000L
        fun taskStillExists(): Boolean = runCatching {
            Instances.activityTaskManager.getAllRootTaskInfos().any { it.taskId == taskId }
        }.getOrDefault(false)
        fun check() {
            if (!taskStillExists() || SystemClock.uptimeMillis() >= deadline) {
                releaseVirtualDisplayNow()
            } else {
                handler.postDelayed({ check() }, 40L)
            }
        }
        handler.postDelayed({ check() }, 40L)
    }

    private fun getTopRootTask(): ActivityTaskManager.RootTaskInfo? {
        return runCatching {
            Instances.activityTaskManager.getAllRootTaskInfosOnDisplay(displayId)
                .firstOrNull { it.visible }
        }.getOrNull()
    }

    private fun moveToTop() {
        if (isDestroyed) return
        // Never removeView/addView while the root view is dispatching a
        // MotionEvent: that detaches the SurfaceView mid-gesture and can throw
        // inside system_server. The actual overlay layer is raised afterwards
        // from the posted scheduleRaiseWindow() call.
        YAMFManager.moveToTop(windowId)
    }

    /**
     * Schedules raising this overlay window above the other YAMF windows once
     * the current touch event has finished dispatching. Touching a lower window
     * first lets its tap/drag complete, then brings it to the front.
     */
    private fun scheduleRaiseWindow() {
        if (raiseScheduled || raiseInProgress || isDestroyed) return
        raiseScheduled = true
        binding.root.post {
            raiseScheduled = false
            if (!isDestroyed) raiseWindowToFront()
        }
    }

    private fun raiseWindowToFront() {
        if (isDestroyed || raiseInProgress) return
        if (!binding.root.isAttachedToWindow) return
        if (captureInFlight) {
            // Re-adding the root destroys/recreates the SurfaceView while
            // PixelCopy is reading it; finish the capture first.
            binding.root.postDelayed({ if (!isDestroyed) scheduleRaiseWindow() }, 120L)
            return
        }
        val currentParams = binding.root.layoutParams as? WindowManager.LayoutParams ?: return
        raiseInProgress = true
        try {
            smoothTouchListener?.let { listener ->
                runCatching {
                    XposedHelpers.callMethod(
                        binding.root.viewTreeObserver,
                        "removeOnComputeInternalInsetsListener",
                        listener
                    )
                }
            }
            smoothTouchListener = null
            // Overlay windows from the same process keep their creation order;
            // re-adding the root is the supported way to move it on top.
            val removed = runCatching {
                Instances.windowManager.removeViewImmediate(binding.root)
            }.isSuccess
            if (!removed) {
                Log.w(TAG, "Unable to detach window for z-order raise")
                binding.root.post {
                    if (!isDestroyed) {
                        setupTouchableRegionListener()
                        binding.root.requestLayout()
                    }
                }
                return
            }
            var restored = runCatching {
                Instances.windowManager.addView(binding.root, currentParams)
            }.isSuccess
            if (!restored) {
                Log.w(TAG, "Unable to re-add window above the others; retrying rollback")
                restored = runCatching {
                    Instances.windowManager.addView(binding.root, currentParams)
                }.isSuccess
            }
            if (!restored) {
                Log.e(TAG, "Window could not be restored after z-order raise; closing it")
                binding.root.post { if (!isDestroyed) onDestroy() }
                return
            }
            YAMFManager.moveToTop(windowId)
            binding.root.post {
                if (!isDestroyed) {
                    setupTouchableRegionListener()
                    binding.root.requestLayout()
                    runCatching { attachRenderingSurfaceIfReady() }
                }
            }
        } finally {
            raiseInProgress = false
        }
    }

    private fun moveToTopIfNeed(event: MotionEvent) {
        if (event.action == MotionEvent.ACTION_UP && YAMFManager.isTop(windowId).not()) {
            scheduleRaiseWindow()
        }
        if (windowConfig.windowMode == 1) {
            updateSmoothBounds()
        }
    }

    private fun refreshSmoothWindowInset() {
        if (windowConfig.windowMode != 1 || isDestroyed || !binding.root.isAttachedToWindow) return
        val rootLoc = IntArray(2)
        binding.root.getLocationOnScreen(rootLoc)
        val lp = binding.root.layoutParams as? WindowManager.LayoutParams ?: return
        // The overlay window frame is offset from params.x/y by the system bar
        // inset (106 px on this phone); remember that offset without relying on
        // getLocationOnScreen while dragging/resizing.
        if (rootLoc[0] == 0 && rootLoc[1] == 0 && (lp.x != 0 || lp.y != 0)) return
        smoothInsetX = rootLoc[0] - lp.x
        smoothInsetY = rootLoc[1] - lp.y
        smoothInsetReady = true
    }

    private fun updateSmoothBounds() {
        if (windowConfig.windowMode != 1 || currentTaskId == -1 || isDestroyed) return
        if (isMini || isCollapsed || isUserResizing) return
        if (!smoothInsetReady) refreshSmoothWindowInset()
        if (!smoothInsetReady) return
        val location = IntArray(2)
        binding.cvParent.getLocationInWindow(location)
        val lp = binding.root.layoutParams as? WindowManager.LayoutParams
        val baseX = lp?.x ?: 0
        val baseY = lp?.y ?: 0
        val headerHeight = binding.ibSuper.height.takeIf { it > 0 } ?: 28.dpToPx().toInt()
        // Content rect below the header: window params + window frame inset +
        // in-window offset of the card.
        val left = baseX + smoothInsetX + location[0]
        val top = baseY + smoothInsetY + location[1] + headerHeight
        val width = binding.cvParent.width
        val height = binding.cvParent.height - headerHeight
        if (width <= 0 || height <= 0) return
        val rect = android.graphics.Rect(left, top, left + width, top + height)
        runCatching {
            if (YAMFManager.smoothFreeformBounds[currentTaskId] != rect) {
                YAMFManager.updateSmoothBounds(currentTaskId, rect)
            }
        }
    }

    /**
     * Internal-insets touch region:
     * - Smooth Freeform: only the chrome (header, handle, resize handles) consumes
     *   touches; the transparent content area passes them to the freeform task.
     * - Pinned legacy window: only the header (unpin button) and the bottom
     *   opacity handle consume touches; the window content passes touches
     *   through to the normal screen behind while the hosted app keeps running.
     * - Unpinned legacy window: default full-frame touch region.
     */
    private fun setupTouchableRegionListener() {
        runCatching {
            val vto = binding.root.viewTreeObserver
            val listenerClass = Class.forName(
                "android.view.ViewTreeObserver\$OnComputeInternalInsetsListener"
            )
            val listener = java.lang.reflect.Proxy.newProxyInstance(
                listenerClass.classLoader, arrayOf(listenerClass)
            ) { proxyObj, method, args ->
                when (method?.name) {
                    "onComputeInternalInsets" -> {
                        if (args != null && args.isNotEmpty()) {
                            runCatching {
                                val info = args[0]
                                when {
                                    windowConfig.windowMode == 1 -> {
                                        val region = android.graphics.Region()
                                        if (isCollapsed || isMini ||
                                            binding.clSuperLayout.visibility == View.VISIBLE
                                        ) {
                                            val w = binding.root.width
                                            val h = binding.root.height
                                            if (w > 0 && h > 0) {
                                                region.union(android.graphics.Rect(0, 0, w, h))
                                            }
                                        } else {
                                            addTouchableRect(region, binding.ibSuper)
                                            addTouchableRect(region, binding.rlBarControllerBottom)
                                            addTouchableRect(region, binding.ibLeftResize)
                                            addTouchableRect(region, binding.ibRightResize)
                                        }
                                        XposedHelpers.callMethod(info, "setTouchableInsets", 3)
                                        (XposedHelpers.getObjectField(
                                            info, "touchableRegion"
                                        ) as? android.graphics.Region)?.set(region)
                                    }
                                    isPinned && !isCollapsed && !isMini -> {
                                        val region = android.graphics.Region()
                                        addTouchableRect(region, binding.ibSuper)
                                        addTouchableRect(region, binding.rlBarControllerBottom)
                                        XposedHelpers.callMethod(info, "setTouchableInsets", 3)
                                        (XposedHelpers.getObjectField(
                                            info, "touchableRegion"
                                        ) as? android.graphics.Region)?.set(region)
                                    }
                                    else -> {
                                        // TOUCHABLE_INSETS_FRAME = 0 (default full window)
                                        XposedHelpers.callMethod(info, "setTouchableInsets", 0)
                                    }
                                }
                            }
                        }
                        null
                    }
                    "hashCode" -> System.identityHashCode(proxyObj)
                    "equals" -> proxyObj === args?.getOrNull(0)
                    "toString" -> "BetterYAMFTouchRegion"
                    else -> null
                }
            }
            XposedHelpers.callMethod(vto, "addOnComputeInternalInsetsListener", listener)
            smoothTouchListener = listener
        }.onFailure { Log.w(TAG, "Unable to install touchable region listener", it) }
    }

    private fun addTouchableRect(region: android.graphics.Region, view: View) {
        if (view.visibility != View.VISIBLE) return
        val loc = IntArray(2)
        view.getLocationInWindow(loc)
        val w = view.width
        val h = view.height
        if (w > 0 && h > 0) {
            region.union(android.graphics.Rect(loc[0], loc[1], loc[0] + w, loc[1] + h))
        }
    }

    private fun updateTask(taskInfo: android.app.TaskInfo) {
        // Keep the hosted root task fixed. A secondary task on the same
        // virtual display (document picker, chooser, share sheet...) must not
        // steal ownership of the window or its cleanup/controller state.
        val topActivity = taskInfo.topActivity ?: taskInfo.baseActivity ?: return
        val taskDescription = taskInfo.taskDescription
        val backgroundColor = taskDescription?.backgroundColor ?: Color.TRANSPARENT
        val signature = "${taskInfo.taskId}:$topActivity:$backgroundColor:${windowConfig.coloredController}"
        if (signature == lastTaskSignature) return
        lastTaskSignature = signature

        val userId = runCatching { taskInfo.getObjectAs<Int>("userId") }.getOrDefault(0)
        updateAppIcon(topActivity, userId)
        applyControllerColors(backgroundColor)
    }

    /**
     * Colored Controller paints the visible header (ibSuper) with the hosted
     * app's task background and gives the visible header icons a contrasting
     * tint. Transparent/unknown colors fall back to the default dark header.
     */
    private fun applyControllerColors(backgroundColor: Int) {
        val headerColor = ColorUtils.setAlphaComponent(backgroundColor, 0xFF)
        // Light/white task backgrounds (many games/apps use a white window
        // background) would give a white top bar, which looks wrong next to the
        // dark window chrome. Keep the default dark header for those and only
        // tint the header for dark/coloured task backgrounds.
        val useColoredHeader = windowConfig.coloredController && Color.alpha(backgroundColor) != 0 &&
            !MaterialColors.isColorLight(headerColor)
        if (useColoredHeader) {
            binding.ibSuper.backgroundTintList = ColorStateList.valueOf(headerColor)
            binding.rlBarControllerBottom.backgroundTintList = ColorStateList.valueOf(headerColor)
            val darkTheme = (context.resources.configuration.uiMode and
                Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            controllerContrastColor = if (MaterialColors.isColorLight(headerColor) xor darkTheme) {
                context.theme.getAttr(
                    com.google.android.material.R.attr.colorOnPrimaryContainer
                ).data
            } else {
                context.theme.getAttr(
                    com.google.android.material.R.attr.colorOnPrimary
                ).data
            }
        } else {
            binding.ibSuper.backgroundTintList = null
            binding.rlBarControllerBottom.backgroundTintList = null
            controllerContrastColor = null
        }
        updatePinState()
    }

    private fun updateAppIcon(componentName: android.content.ComponentName, userId: Int) {
        runCatching {
            val activityInfo = (Instances.iPackageManager as IPackageManagerHidden)
                .getActivityInfoCompat(componentName, 0, userId)
            binding.appIcon.setImageDrawable(AppInfoCache.getIcon(activityInfo))
            binding.appIcon.scaleType = ImageView.ScaleType.FIT_CENTER
        }.onFailure { error ->
            Log.w(TAG, "Unable to load icon for $componentName", error)
        }
    }

    fun onTaskMovedToFront(taskInfo: ActivityManager.RunningTaskInfo) {
        if (windowConfig.windowMode == 1) {
            // Smooth windows all have displayId 0; only track the task that
            // belongs to this overlay (bind a freshly launched one by component).
            if (currentTaskId == -1) {
                val top = taskInfo.topActivity
                if (top != null && top == startCmd?.componentName) {
                    currentTaskId = taskInfo.taskId
                }
            }
            if (taskInfo.taskId != currentTaskId) return
            hostedTaskValidationToken++
            updateTask(taskInfo)
            binding.cvParent.post { updateSmoothBounds() }
            return
        }
        val taskDisplayId = runCatching { taskInfo.getObject("displayId") as Int }.getOrDefault(-1)
        if (taskDisplayId != displayId) return
        if (isHomeTask(taskInfo)) {
            // The launcher/home becoming visible on our virtual display means
            // the hosted task is gone; the validation/watchdog tear down the
            // window if no non-home task remains.
            scheduleHostedTaskValidation(150L)
            return
        }
        // Bind the original hosted task when it is not known yet (fresh
        // launch) or after it disappeared. Never replace a live hosted task
        // with a secondary task on the same display.
        if (currentTaskId <= 0 || !hostedTaskExists(currentTaskId)) {
            currentTaskId = taskInfo.taskId
        }
        if (taskInfo.taskId != currentTaskId) return

        hostedTaskValidationToken++
        updateTask(taskInfo)
    }

    fun onTaskDescriptionChanged(taskInfo: ActivityManager.RunningTaskInfo) {
        if (windowConfig.windowMode == 1) {
            if (taskInfo.taskId != currentTaskId || !taskInfo.isVisible) return
            updateTask(taskInfo)
            return
        }
        val taskDisplayId = runCatching { taskInfo.getObject("displayId") as Int }.getOrDefault(-1)
        if (taskDisplayId != displayId || !taskInfo.isVisible) return
        if (isHomeTask(taskInfo)) return
        if (currentTaskId <= 0 || !hostedTaskExists(currentTaskId)) {
            currentTaskId = taskInfo.taskId
        }
        if (taskInfo.taskId != currentTaskId) return
        updateTask(taskInfo)
    }

    /**
     * Called by YAMFManager's task stack listener when a task is removed.
     * A secondary task disappearing must not close the window; the window is
     * torn down only when no non-home task remains on its display. onDestroy
     * only removes the fixed hosted task id, never a fallback task.
     */
    fun onHostedTaskRemoval(taskId: Int, removedDisplayId: Int) {
        if (isDestroyed) return
        if (windowConfig.windowMode == 1) {
            if (taskId == currentTaskId) onDestroy()
            return
        }
        if (removedDisplayId > 0 && removedDisplayId != displayId) return
        val live = liveHostedTasks()
        if (live.isEmpty()) {
            // Only a removal on this display or of the fixed hosted task can
            // end the window immediately. An unqualified removal from another
            // display (the int-only callback) lets the validation watchdog
            // decide after the normal grace period.
            if (removedDisplayId == displayId || taskId == currentTaskId) {
                onDestroy()
            } else if (removedDisplayId <= 0) {
                scheduleHostedTaskValidation(250L)
            }
            return
        }
        if (taskId == currentTaskId || currentTaskId <= 0 ||
            live.none { it.taskId == currentTaskId }) {
            val next = live.first()
            currentTaskId = next.taskId
            updateTask(next)
        }
    }

    /** Called by the task stack listener when the hosted smooth task leaves freeform. */
    fun onSmoothTaskLeftFreeform() {
        if (isDestroyed || windowConfig.windowMode != 1) return
        preserveHostedTaskOnDestroy = true
        onDestroy()
    }

    /**
     * Remove a virtual-display shell after its hosted task disappears. Some ROMs
     * omit onTaskRemoved after force-stop, or deliver it before currentTaskId is
     * known, which previously left only the display's navigation handle visible.
     */
    fun scheduleHostedTaskValidation(delayMs: Long = 300L) {
        if (isDestroyed || windowConfig.windowMode != 0 || displayId <= 0) return
        val token = ++hostedTaskValidationToken
        mainScope.launch {
            delay(delayMs)
            repeat(3) { pass ->
                if (isDestroyed || token != hostedTaskValidationToken) return@launch
                val live = liveHostedTasks()
                val fixed = if (currentTaskId > 0) live.firstOrNull { it.taskId == currentTaskId } else null
                if (fixed != null) {
                    updateTask(fixed)
                    return@launch
                }
                if (live.isNotEmpty()) {
                    val next = live.first()
                    currentTaskId = next.taskId
                    updateTask(next)
                    return@launch
                }
                if (pass < 2) delay(350L)
            }
            if (!isDestroyed && token == hostedTaskValidationToken &&
                SystemClock.uptimeMillis() - createdAt >= HOSTED_TASK_GRACE_MS) onDestroy()
        }
    }

    /** Low-frequency fallback for ROMs that never deliver task removal callbacks. */
    fun startHostedTaskWatchdog() {
        if (hostedTaskWatchdogStarted || isDestroyed || windowConfig.windowMode != 0 || displayId <= 0) return
        hostedTaskWatchdogStarted = true
        mainScope.launch {
            delay(2500L)
            var emptyChecks = 0
            while (!isDestroyed) {
                val live = liveHostedTasks()
                val fixed = if (currentTaskId > 0) live.firstOrNull { it.taskId == currentTaskId } else null
                if (fixed != null) {
                    emptyChecks = 0
                    delay(1200L)
                } else if (live.isNotEmpty()) {
                    val next = live.first()
                    currentTaskId = next.taskId
                    updateTask(next)
                    emptyChecks = 0
                    delay(1200L)
                } else {
                    // A cold app can need a few seconds to create its task.
                    // Destroying the window earlier made slow apps look like
                    // they never opened.
                    if (SystemClock.uptimeMillis() - createdAt >= HOSTED_TASK_GRACE_MS) {
                        emptyChecks++
                        if (emptyChecks >= 2) {
                            onDestroy()
                            return@launch
                        }
                    }
                    delay(500L)
                }
            }
        }
    }

    private fun liveHostedTasks(): List<ActivityTaskManager.RootTaskInfo> = runCatching {
        Instances.activityTaskManager.getAllRootTaskInfosOnDisplay(displayId)
            .filter { task ->
                task.taskId > 0 && task.numActivities > 0 &&
                    (task.topActivity != null || task.baseActivity != null) &&
                    !isHomeTask(task)
            }
    }.getOrDefault(emptyList())

    private fun hostedTaskExists(taskId: Int): Boolean {
        if (taskId <= 0) return false
        return runCatching {
            Instances.activityTaskManager.getAllRootTaskInfosOnDisplay(displayId)
                .any { it.taskId == taskId }
        }.getOrDefault(false)
    }

    private fun findHostedTask(): ActivityTaskManager.RootTaskInfo? {
        val fixedId = currentTaskId
        if (fixedId <= 0) return null
        return liveHostedTasks().firstOrNull { it.taskId == fixedId }
    }

    // ---------------------------------------------------------------------------
    // Orientation: the virtual display rotation is frozen, the display size is
    // resized to the orientation the hosted app asks for.
    // ---------------------------------------------------------------------------

    private fun startOrientationFollower() {
        if (orientationFollowerStarted || windowConfig.windowMode != 0) return
        orientationFollowerStarted = true
        // WMS creates the DisplayContent for a new virtual display a few frames
        // after createVirtualDisplay() returns. The first call then hit
        // "setIgnoreOrientationRequest() for a missing display" and was silently
        // dropped, leaving the virtual display free to rotate itself (which left
        // the content sideways). The call is idempotent, so retry it briefly.
        mainScope.launch {
            repeat(16) {
                if (isDestroyed) return@launch
                requestIgnoreOrientation()
                delay(80L)
            }
        }
        mainScope.launch {
            while (!isDestroyed) {
                delay(250L)
                // isResize is true during normal operation and false only while
                // closing/collapsing, so the follower must run when it is true.
                if (isResize && !isUserResizing) runCatching { followHostedOrientation() }
            }
        }
    }

    /** Freezes the rotation of the virtual display; safe to call repeatedly. */
    private fun requestIgnoreOrientation() {
        if (windowConfig.windowMode != 0 || displayId <= 0) return
        runCatching {
            Instances.iWindowManager.setIgnoreOrientationRequest(displayId, true)
        }.onSuccess {
            ignoreOrientationApplied = true
        }.onFailure {
            ignoreOrientationApplied = false
            Log.w(TAG, "setIgnoreOrientationRequest unavailable", it)
        }
    }

    /**
     * Orientation requested by the hosted top activity (0 portrait, 1 landscape),
     * or null when the app has no fixed preference.
     *
     * RootTaskInfo.configuration is the task/display configuration: with the
     * display rotation frozen it stays portrait even when a landscape activity is
     * letterboxed inside it, so it cannot tell us what the app asked for. Read the
     * ActivityRecord's requested configuration orientation instead.
     */
    private fun hostedAppOrientation(): Int? {
        val task = findHostedTask() ?: return null
        val requested = runCatching {
            val ams = YAMFManager.activityManagerService
            val wms = XposedHelpers.getObjectField(ams, "mWindowManager")
            val root = XposedHelpers.getObjectField(wms, "mRoot")
            val rootTask = XposedHelpers.callMethod(root, "getRootTask", task.taskId)
                ?: return@runCatching null
            val activity = XposedHelpers.callMethod(rootTask, "topRunningActivity")
                ?: XposedHelpers.callMethod(rootTask, "getTopNonFinishingActivity")
                ?: return@runCatching null
            XposedHelpers.callMethod(
                activity,
                "getRequestedConfigurationOrientation",
                false
            ) as? Int
        }.onFailure { error ->
            if (!orientationReadErrorLogged) {
                orientationReadErrorLogged = true
                Log.w(TAG, "Unable to read requested orientation for task ${task.taskId}", error)
            }
        }.getOrNull() ?: return null
        return when (requested) {
            Configuration.ORIENTATION_LANDSCAPE -> 1
            Configuration.ORIENTATION_PORTRAIT -> 0
            else -> null
        }
    }

    /**
     * WMS ignores the app's orientation request on the frozen display, so a
     * landscape app on the portrait display is letterboxed upright with a
     * landscape task configuration. Whenever that differs from the window
     * orientation, resize the display and the card to match: the app then fills
     * the display upright (no SurfaceFlinger rotation involved).
     */
    private fun followHostedOrientation() {
        if (isDestroyed || windowConfig.windowMode != 0 || !::virtualDisplay.isInitialized) return
        if (!ignoreOrientationApplied) return
        if (isMini || isCollapsed || isPinned || isUserResizing) return
        val appOrientation = hostedAppOrientation() ?: return
        val manual = manualOrientation
        if (manual != null) {
            // A force-rotated window keeps its orientation while the app still
            // requests the old one; release the override once the app itself
            // changes orientation.
            if (appOrientation != manualAppOrientation) {
                manualOrientation = null
                if (appOrientation != orientation) applyOrientation(appOrientation)
            }
            return
        }
        if (appOrientation != orientation) applyOrientation(appOrientation)
    }

    /** Resizes the virtual display and the card to portrait (0) or landscape (1). */
    private fun applyOrientation(target: Int) {
        if (isDestroyed || windowConfig.windowMode != 0 || !::virtualDisplay.isInitialized) return
        if (isPinned || isUserResizing) return
        if (target == orientation) return
        val currentRotation = runCatching { virtualDisplay.display.rotation }
            .getOrDefault(Surface.ROTATION_0)
        if (currentRotation != Surface.ROTATION_0) {
            // The freeze has not been applied yet; ask again and wait for the
            // display to settle before changing its base size.
            requestIgnoreOrientation()
            return
        }
        val fallbackW = windowConfig.defaultWindowWidth.dpToPx().toInt()
        val fallbackH = windowConfig.defaultWindowHeight.dpToPx().toInt()
        val curW = if (lastSurfaceWidth > 0) lastSurfaceWidth else
            (surfaceView.layoutParams?.width?.takeIf { it > 0 } ?: fallbackW)
        val curH = if (lastSurfaceHeight > 0) lastSurfaceHeight else
            (surfaceView.layoutParams?.height?.takeIf { it > 0 } ?: fallbackH)
        // Keep the user's current dimensions and only put the long side where
        // the requested orientation needs it. Depending on the old `orientation`
        // flag here broke after a free resize made the card's aspect differ.
        val shortSide = min(curW, curH)
        val longSide = if (curW > curH) curW else curH
        val targetW = if (target == 1) longSide else shortSide
        val targetH = if (target == 1) shortSide else longSide
        orientation = target
        Log.i(TAG, "Auto orientation target=$target ${curW}x${curH} -> ${targetW}x${targetH}")
        // Ignore stale surface callbacks while the card relayouts.
        suppressResizeUntil = SystemClock.uptimeMillis() + 400L
        binding.vSizePreviewer.updateLayoutParams {
            width = targetW
            height = targetH
        }
        surfaceView.updateLayoutParams {
            width = targetW
            height = targetH
        }
        if (lastSurfaceWidth != targetW || lastSurfaceHeight != targetH) {
            runCatching { virtualDisplay.resize(targetW, targetH, newDpi) }
            lastSurfaceWidth = targetW
            lastSurfaceHeight = targetH
            lastSurfaceDpi = newDpi
            lastSurfaceResizeTime = SystemClock.uptimeMillis()
        }
        updateBarControllerVisibility()
        keepInScreenShortly()
        binding.root.post {
            if (!isDestroyed) {
                originalWidth = binding.cvBackground.width
                originalHeight = binding.cvBackground.height
            }
        }
    }

    private fun keepInScreenShortly() {
        listOf(60L, 250L, 500L).forEach { delayMs ->
            binding.root.postDelayed({
                if (!isDestroyed) keepInScreen(animate = false)
            }, delayMs)
        }
    }

    /** Header button: force the card to the other orientation. */
    private fun manualRotate() {
        if (isDestroyed || windowConfig.windowMode != 0 || isMini || isCollapsed || isPinned) return
        if (!::virtualDisplay.isInitialized) return
        val target = if (orientation == 0) 1 else 0
        val appOrientation = hostedAppOrientation()
        if (appOrientation != null && appOrientation != target) {
            // App is locked to the current orientation: remember it so the
            // follower does not undo the user's choice.
            manualOrientation = target
            manualAppOrientation = appOrientation
        } else {
            manualOrientation = null
        }
        applyOrientation(target)
    }

    inner class RotationWatcher : IRotationWatcher.Stub() {
        override fun onRotationChanged(rotation: Int) {
            runMain {
                if (rotateLock.not())
                    rotate(rotation)
            }
        }
    }

    fun rotate(rotation: Int) {
        // With the orientation request ignored the display rotation stays 0 and
        // orientation is handled by followHostedOrientation(). A rotation event
        // here only means a ROM without setIgnoreOrientationRequest rotated the
        // display itself; the old fallback still swaps the card dimensions.
        if (ignoreOrientationApplied) {
            // The display should never rotate; if it did (e.g. the setting was
            // reset), re-apply the freeze before doing anything else.
            if (rotation != Surface.ROTATION_0) requestIgnoreOrientation()
            return
        }
        val isLandscape = rotation == 1 || rotation == 3
        val newOrientation = if (isLandscape) 1 else 0
        // Give the hosted app time to settle after its own rotation instead of
        // resizing the display underneath it.
        suppressResizeUntil = SystemClock.uptimeMillis() + 700L
        
        if (orientation != newOrientation) {
            orientation = newOrientation
            
            // Swap surface view dimensions if transitioning between portrait and landscape
            val surfaceWidth = surfaceView.width
            val surfaceHeight = surfaceView.height
            // A not-yet-laid-out surface reports 0; swapping zeros made the
            // window disappear until the next layout pass.
            if (surfaceWidth > 0 && surfaceHeight > 0) {
                binding.vSizePreviewer.updateLayoutParams {
                    width = surfaceHeight
                    height = surfaceWidth
                }
                surfaceView.updateLayoutParams {
                    width = surfaceHeight
                    height = surfaceWidth
                }
            }

            // Keep the handle below the window after rotation as well.
            updateBarControllerVisibility()
            
            // Rotation callback can precede new display metrics and WRAP_CONTENT layout.
            // Re-clamp over several frames with bounds corrected for this rotation.
            keepInScreenAfterRotation(rotation)
        }
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        val targetWidth = if (!isMini && !isCollapsed) width else width * 2 + halfWidth
        val targetHeight = if (!isMini && !isCollapsed) height else height * 2 + halfHeight
        if (!isMini && !isCollapsed) {
            halfWidth = width % 2
            halfHeight = height % 2
        }
        resizeVirtualDisplay(targetWidth, targetHeight)
        surface.setDefaultBufferSize(targetWidth, targetHeight)
        textureSurface?.release()
        textureSurface = Surface(surface).also { virtualDisplay.surface = it }
        releaseBootstrapSurface()
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        if (isDestroyed || isWindowTransitioning || isCollapsed || width <= 0 || height <= 0) return
        val targetWidth = if (!isMini) width else width * 2 + halfWidth
        val targetHeight = if (!isMini) height else height * 2 + halfHeight
        if (!isMini) {
            halfWidth = width % 2
            halfHeight = height % 2
        }
        if (targetWidth == lastSurfaceWidth && targetHeight == lastSurfaceHeight && lastSurfaceDpi == newDpi) return
        // Same coalescing as the SurfaceView path: while the user drags the
        // resize handles, commit once the size stabilises; otherwise apply the
        // new size now (throttled) like SurfaceHolder.Callback.surfaceChanged.
        if (isResize) {
            scheduleResizeCommit(150L) { resizeVirtualDisplay(targetWidth, targetHeight) }
            surface.setDefaultBufferSize(targetWidth, targetHeight)
            return
        }
        val now = SystemClock.uptimeMillis()
        if (now - lastSurfaceResizeTime < 100L) {
            scheduleResizeCommit((100L - (now - lastSurfaceResizeTime)).coerceAtLeast(1L)) {
                resizeVirtualDisplay(targetWidth, targetHeight)
            }
        } else {
            resizeVirtualDisplay(targetWidth, targetHeight)
        }
        surface.setDefaultBufferSize(targetWidth, targetHeight)
        binding.root.postDelayed({ if (!isDestroyed) keepInScreen(animate = false) }, 120L)
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        if (!virtualDisplayReleased && ::virtualDisplay.isInitialized) {
            runCatching { virtualDisplay.surface = null }
        }
        runCatching { textureSurface?.release() }
        textureSurface = null
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {

    }

    private fun resizeVirtualDisplay(width: Int, height: Int) {
        if (isDestroyed || !::virtualDisplay.isInitialized || width <= 0 || height <= 0) return
        // Skip stale callbacks fired while the card relayouts after an
        // orientation change, but retry once the suppression window ends so
        // the final size is never lost.
        val current = SystemClock.uptimeMillis()
        if (current < suppressResizeUntil) {
            resizeCommitHandler.postDelayed({
                if (!isDestroyed) resizeVirtualDisplay(width, height)
            }, suppressResizeUntil - current + 20L)
            return
        }
        // VirtualDisplay.resize() takes the base (unrotated) size. The display
        // rotation is normally frozen at 0, but keep the fallback consistent if
        // a ROM still rotated it.
        val displayRotation = runCatching { virtualDisplay.display.rotation }.getOrDefault(Surface.ROTATION_0)
        val rotated = displayRotation == Surface.ROTATION_90 || displayRotation == Surface.ROTATION_270
        val baseWidth = if (rotated) height else width
        val baseHeight = if (rotated) width else height
        if (lastSurfaceWidth == baseWidth && lastSurfaceHeight == baseHeight && lastSurfaceDpi == newDpi) return
        virtualDisplay.resize(baseWidth, baseHeight, newDpi)
        lastSurfaceWidth = baseWidth
        lastSurfaceHeight = baseHeight
        lastSurfaceDpi = newDpi
        lastSurfaceResizeTime = SystemClock.uptimeMillis()
    }

    private fun getRealScreenMetrics(): android.util.DisplayMetrics {
        return android.util.DisplayMetrics().also { metrics ->
            context.display?.getRealMetrics(metrics)
            if (metrics.widthPixels <= 0 || metrics.heightPixels <= 0) {
                metrics.setTo(context.resources.displayMetrics)
            }
        }
    }

    private fun finishMoveGesture(event: MotionEvent) {
        if (event.action != MotionEvent.ACTION_UP && event.action != MotionEvent.ACTION_CANCEL) return
        // GestureDetector has already started a fling from this ACTION_UP when
        // appropriate; cancelling unconditionally killed the inertia in the
        // same event. Only a cancelled gesture stops an in-flight fling.
        if (event.action == MotionEvent.ACTION_CANCEL) {
            xFlingAnimation?.cancel()
            yFlingAnimation?.cancel()
        }
        keepInScreen()
    }

    private fun getScreenSize(expectedRotation: Int? = null): Pair<Int, Int> {
        val metrics = getRealScreenMetrics()
        var width = metrics.widthPixels
        var height = metrics.heightPixels
        if (expectedRotation != null) {
            val expectedLandscape = expectedRotation == Surface.ROTATION_90 ||
                    expectedRotation == Surface.ROTATION_270
            if (expectedLandscape != (width > height)) {
                val oldWidth = width
                width = height
                height = oldWidth
            }
        }
        return width to height
    }

    /**
     * Overlay windows are positioned from the top-left of their content area,
     * while getLocationOnScreen includes the system-bar/cutout offset. Cache
     * that difference so drag clamps work in real screen coordinates.
     */
    private fun refreshLegacyFrameInset() {
        if (windowConfig.windowMode != 0 || isDestroyed || !::binding.isInitialized) return
        if (!binding.root.isAttachedToWindow) return
        val loc = IntArray(2)
        binding.root.getLocationOnScreen(loc)
        val lp = binding.root.layoutParams as? WindowManager.LayoutParams ?: return
        if (loc[0] == 0 && loc[1] == 0 && (lp.x != 0 || lp.y != 0)) return
        legacyFrameInsetX = loc[0] - lp.x
        legacyFrameInsetY = loc[1] - lp.y
        legacyFrameInsetReady = true
    }

    private fun frameInset(): Pair<Int, Int> {
        if (windowConfig.windowMode != 0) return 0 to 0
        if (!legacyFrameInsetReady) refreshLegacyFrameInset()
        return legacyFrameInsetX to legacyFrameInsetY
    }

    private fun keepInScreenAfterRotation(rotation: Int, pass: Int = 0) {
        binding.root.postOnAnimation {
            if (pass == 0) refreshLegacyFrameInset()
            keepInScreen(animate = false, expectedRotation = rotation)
            if (pass == 0 && windowConfig.windowMode == 1) {
                binding.root.postDelayed({
                    if (!isDestroyed) {
                        refreshSmoothWindowInset()
                        updateSmoothBounds()
                    }
                }, 350L)
            }
            // A landscape app takes a while to rebuild its window, so clamping
            // only during the first frames left the card hanging off the edge.
            if (pass < 5) {
                binding.root.postDelayed({ keepInScreenAfterRotation(rotation, pass + 1) }, 180L)
            }
        }
    }

    private fun keepInScreen(animate: Boolean = true, expectedRotation: Int? = null) {
        binding.root.post {
            if (isDestroyed || !binding.root.isAttachedToWindow) return@post
            val params = binding.root.layoutParams as? WindowManager.LayoutParams ?: return@post
            val (screenWidth, screenHeight) = getScreenSize(expectedRotation)

            // Collapsed the visible content is the ball, even if the view tree
            // still reports the old window size for a frame.
            val ballSize = 40.dpToPx().toInt()
            val windowWidth = if (isCollapsed) ballSize else binding.root.width
            val windowHeight = if (isCollapsed) ballSize else binding.root.height

            val (insetX, insetY) = frameInset()
            val minX = -insetX
            val minY = -insetY
            val maxX = (screenWidth - windowWidth - insetX).coerceAtLeast(minX)
            val maxY = (screenHeight - windowHeight - insetY).coerceAtLeast(minY)

            val targetX = params.x.coerceIn(minX, maxX)
            val targetY = params.y.coerceIn(minY, maxY)

            if (targetX == params.x && targetY == params.y) return@post

            keepInScreenAnimator?.cancel()

            if (animate) {
                val startX = params.x
                val startY = params.y
                keepInScreenAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 300
                    interpolator = DecelerateInterpolator()
                    addUpdateListener { animation ->
                        val fraction = animation.animatedValue as Float
                        params.x = (startX + (targetX - startX) * fraction).toInt()
                        params.y = (startY + (targetY - startY) * fraction).toInt()
                        runCatching {
                            Instances.windowManager.updateViewLayout(binding.root, params)
                        }
                        if (windowConfig.windowMode == 1) updateSmoothBounds()
                    }
                    start()
                }
            } else {
                params.x = targetX
                params.y = targetY
                runCatching {
                    Instances.windowManager.updateViewLayout(binding.root, params)
                }
                if (windowConfig.windowMode == 1) updateSmoothBounds()
            }
        }
    }

    private fun animateResizeCentered(
        view: View,
        startWidth: Int,
        endWidth: Int,
        startHeight: Int,
        endHeight: Int,
        onEnd: (() -> Unit)? = null
    ) {
        if (isDestroyed || !binding.root.isAttachedToWindow) return
        val params = binding.root.layoutParams as? WindowManager.LayoutParams ?: return
        val initialWindowWidth = binding.root.width
        val initialWindowHeight = binding.root.height
        val initialViewWidth = if (view.width > 0) view.width else startWidth
        val initialViewHeight = if (view.height > 0) view.height else startHeight
        val (insetX, insetY) = frameInset()
        
        val centerX = params.x + insetX + initialWindowWidth / 2
        val centerY = params.y + insetY + initialWindowHeight / 2

        animateResize(
            view, startWidth, endWidth, startHeight, endHeight, context,
            onUpdate = { currentViewWidth, currentViewHeight ->
                val currentParams = binding.root.layoutParams as? WindowManager.LayoutParams
                    ?: return@animateResize
                val displayMetrics = getRealScreenMetrics()
                val screenWidth = displayMetrics.widthPixels
                val screenHeight = displayMetrics.heightPixels
                
                val currentWindowWidth = initialWindowWidth + (currentViewWidth - initialViewWidth)
                val currentWindowHeight = initialWindowHeight + (currentViewHeight - initialViewHeight)
                
                // Keep window within screen boundaries during resize
                val targetX = centerX - currentWindowWidth / 2 - insetX
                val targetY = centerY - currentWindowHeight / 2 - insetY
                val minX = -insetX
                val minY = -insetY
                currentParams.x = targetX.coerceIn(
                    minX, (screenWidth - currentWindowWidth - insetX).coerceAtLeast(minX)
                )
                currentParams.y = targetY.coerceIn(
                    minY, (screenHeight - currentWindowHeight - insetY).coerceAtLeast(minY)
                )
                
                runCatching {
                    Instances.windowManager.updateViewLayout(binding.root, currentParams)
                }
            },
            onEnd = onEnd
        )
    }

    // minimizes the floating window a bar-less only-content floating window
    private fun changeMini(targetCorner: Int? = null) {
        if (isDestroyed || isWindowTransitioning) return
        xFlingAnimation?.cancel()
        yFlingAnimation?.cancel()
        cancelVirtualDisplayTouch()
        cancelResizeCommit()
        isWindowTransitioning = true
        isCollapsed = false
        isResize = false

        if (isMini) {
            isMini = false
            isResize = true
            if (surfaceView is SurfaceView) {
                binding.cvBackground.updateLayoutParams {
                    width = originalWidth
                    height = originalHeight
                }
                setBackgroundWrapContent()
                setParrentWrapContent()
                keepInScreen()
                updateBarControllerVisibility()
            } else {
                binding.cvBackground.updateLayoutParams {
                    width = originalWidth
                    height = originalHeight
                }
                animateScaleThenResize(
                    binding.cvBackground,
                    0.5F, 0.5F,
                    1F, 1F,
                    0.5F, 0.5F,
                    originalWidth, originalHeight,
                    context
                ){
                    setBackgroundWrapContent()
                    setParrentWrapContent()
                    bindingLeftBackGesture.root.visibility = View.VISIBLE
                    bindingRightBackGesture.root.visibility = View.VISIBLE
                    keepInScreen()
                    finishWindowTransition()
                }
            }

            binding.ibRightResize.visibility = View.VISIBLE
            binding.ibLeftResize.visibility = View.VISIBLE
            updateBarControllerVisibility()
            restoreSurfaceInteraction()
            if (surfaceView is SurfaceView) {
                binding.root.post { finishWindowTransition() }
            }

            return
        }
        else if (!isMini) {
            binding.rootClickMask.visibility = View.VISIBLE
            setBottomBarVisible(false)
            binding.rlBarControllerSide.visibility = View.GONE
            isMini = true

            if (windowConfig.surfaceView == 1) {
                binding.cvBackground.updateLayoutParams {
                    width = originalWidth/2
                    height = originalHeight/2
                }
                if (targetCorner != null) snapMiniToCorner(targetCorner) else keepInScreen()
                binding.root.post { if (!isDestroyed) finishWindowTransition() }
            } else {
                animateResizeCentered(
                    binding.cvBackground,
                    originalWidth, originalWidth/2,
                    originalHeight, originalHeight/2
                ){
                    bindingLeftBackGesture.root.visibility = View.GONE
                    bindingRightBackGesture.root.visibility = View.GONE
                    if (targetCorner != null) snapMiniToCorner(targetCorner) else keepInScreen()
                    finishWindowTransition()
                }
            }

            // No resize handles while the window is minimised: they stayed
            // active over an invisible window and grabbed touches.
            binding.ibRightResize.visibility = View.GONE
            binding.ibLeftResize.visibility = View.GONE
            surfaceView.setOnTouchListener(null)
            surfaceView.setOnGenericMotionListener(null)

            return
        }
    }

    private fun setBackgroundWrapContent() {
        val layoutParams = binding.cvBackground.layoutParams
        layoutParams.width = ViewGroup.LayoutParams.WRAP_CONTENT
        layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
        binding.cvBackground.layoutParams = layoutParams
    }

    private fun setParrentWrapContent() {
        val layoutParams = binding.cvParent.layoutParams
        layoutParams.width = ViewGroup.LayoutParams.WRAP_CONTENT
        layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
        binding.cvParent.layoutParams = layoutParams
    }

    private fun changeCollapsed() {
        if (isDestroyed || isWindowTransitioning) return
        cancelVirtualDisplayTouch()
        cancelResizeCommit()
        isWindowTransitioning = true
        isResize = false
        if (isCollapsed) {
            expandWindow()
            binding.ibLeftResize.visibility = View.VISIBLE
            binding.ibRightResize.visibility = View.VISIBLE
            bindingLeftBackGesture.root.visibility = View.VISIBLE
            bindingRightBackGesture.root.visibility = View.VISIBLE
        } else {
            binding.rootClickMask.visibility = View.VISIBLE
            setBottomBarVisible(false)
            binding.rlBarControllerSide.visibility = View.GONE
            binding.ibLeftResize.visibility = View.GONE
            binding.ibRightResize.visibility = View.GONE
            collapseWindow()
            bindingLeftBackGesture.root.visibility = View.GONE
            bindingRightBackGesture.root.visibility = View.GONE
        }
    }

    private fun expandWindow() {
        isCollapsed = false
        runCatching {
            binding.rootClickMask.updateLayoutParams {
                width = 0
                height = 0
            }
        }
        binding.background.visibility = View.VISIBLE
        binding.cvParent.setContentPadding(0, 0, 0, 0)

        animateResizeCentered(
            binding.appIcon, 40.dpToPx().toInt(), 0, 40.dpToPx().toInt(), 0) {
            binding.cvappIcon.visibility = View.GONE
            animateResizeCentered(binding.cvBackground, 0, originalWidth, 0, originalHeight) {
                setBackgroundWrapContent()
                setParrentWrapContent()
                updateBarControllerVisibility()

                binding.cvappIcon.visibility = View.GONE
                keepInScreen()
                restoreSurfaceInteraction()
                finishWindowTransition()
            }
        }
    }

    private fun collapseWindow() {
        isCollapsed = true
        binding.cvParent.setContentPadding(0, 0, 0, 0)
        binding.vSizePreviewer.visibility = View.GONE
        // The window keeps whatever fixed width it had (a previous resize left
        // it in pixels). Back to wrap_content so it really shrinks to the ball:
        // a half-screen-wide window could not be dragged past the middle.
        (binding.root.layoutParams as? WindowManager.LayoutParams)?.let { lp ->
            if (lp.width != ViewGroup.LayoutParams.WRAP_CONTENT ||
                lp.height != ViewGroup.LayoutParams.WRAP_CONTENT
            ) {
                lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                runCatching { Instances.windowManager.updateViewLayout(binding.root, lp) }
            }
        }

        animateResizeCentered(binding.cvBackground, binding.cvBackground.width, 0, binding.cvBackground.height, 0) {
            // The click mask is constrained to every side of the root, which is
            // what kept the window as big as the screen while only the ball was
            // visible: it swallowed touches over that whole invisible area.
            runCatching {
                binding.rootClickMask.updateLayoutParams {
                    width = 48.dpToPx().toInt()
                    height = 48.dpToPx().toInt()
                }
            }
            binding.cvappIcon.visibility = View.VISIBLE
            binding.cvappIcon.radius = 24.dpToPx()
            binding.background.visibility = View.GONE
            animateResizeCentered(binding.appIcon, 0, 40.dpToPx().toInt(), 0, 40.dpToPx().toInt()) {
                keepInScreen()
                finishWindowTransition(commitVd = false)
            }
        }
    }

    private fun snapMiniToCorner(corner: Int) {
        binding.root.post {
            if (isDestroyed || !isMini) return@post
            val metrics = getRealScreenMetrics()
            val (insetX, insetY) = frameInset()
            val maxVisibleX = (metrics.widthPixels - binding.root.width).coerceAtLeast(0)
            val maxVisibleY = (metrics.heightPixels - binding.root.height).coerceAtLeast(0)
            val margin = 12.dpToPx().toInt()
            val params = binding.root.layoutParams as? WindowManager.LayoutParams ?: return@post
            val visibleX = if (corner == 1 || corner == 3) {
                (maxVisibleX - margin).coerceAtLeast(0)
            } else {
                margin.coerceAtMost(maxVisibleX)
            }
            val visibleY = if (corner == 2 || corner == 3) {
                (maxVisibleY - margin).coerceAtLeast(0)
            } else {
                margin.coerceAtMost(maxVisibleY)
            }
            params.x = visibleX - insetX
            params.y = visibleY - insetY
            runCatching { Instances.windowManager.updateViewLayout(binding.root, params) }
        }
    }

    private fun isHomeTask(taskInfo: Any): Boolean {
        val activityType = runCatching {
            val configuration = taskInfo.getObject("configuration")
            val windowConfig = configuration.getObject("windowConfiguration")
            windowConfig.invokeMethod("getActivityType") as Int
        }.getOrDefault(0)
        if (activityType == 2) return true // ACTIVITY_TYPE_HOME

        val topActivity = runCatching {
            taskInfo.getObject("topActivity") as? android.content.ComponentName
        }.getOrNull()
        val baseActivity = runCatching {
            taskInfo.getObject("baseActivity") as? android.content.ComponentName
        }.getOrNull()
        val topPkg = topActivity?.packageName
        val basePkg = baseActivity?.packageName
        return YAMFManager.isLauncherPackage(topPkg) ||
            YAMFManager.isLauncherPackage(basePkg) ||
            (topPkg != null && topPkg == homePackage) ||
            (basePkg != null && basePkg == homePackage)
    }

    private fun calculateScreenInches(width: Int, height: Int): Float {
        val x = (width / context.resources.displayMetrics.xdpi).pow(2)
        val y = (height / context.resources.displayMetrics.ydpi).pow(2)

        return sqrt(x + y)
    }

    private fun calculateDpi(width: Int, height: Int, screenSizeInInches: Float): Int {
        val widthSqr = width.toFloat().pow(2)
        val heightSqr = height.toFloat().pow(2)
        val diagonalPixels = sqrt(widthSqr + heightSqr)

        return floor(diagonalPixels / screenSizeInInches).toInt()
    }

    /**
     * Same resize behaviour as the right handle, but the window grows towards
     * the left so its right edge stays where it is.
     */
    /**
     * Resize from the left edge.
     *
     * Android anchors windows on their top-left corner only, so keeping the
     * right edge still requires moving the window while its width changes.
     * Instead of asking the window manager to do both on every touch sample,
     * the window is expanded once to the left edge of the display when the
     * handle is grabbed and the content is translated so nothing appears to
     * move. The drag then only moves the preview inside that expanded window;
     * the final geometry is written once on release.
     */
    /** Offset of the content surface within the window root. */
    private fun contentOffsetInRoot(): IntArray {
        var x = 0
        var y = 0
        var view: View = surfaceView
        while (view !== binding.root) {
            x += view.left
            y += view.top
            view = view.parent as? View ?: break
        }
        return intArrayOf(x, y)
    }

    /**
     * Puts the size preview over the content. It is a direct child of the
     * window root, so no content card can clip it while it stretches.
     */
    private fun placePreviewAtContent(width: Int, height: Int, translationX: Float) {
        binding.vSizePreviewer.updateLayoutParams {
            (this as? androidx.constraintlayout.widget.ConstraintLayout.LayoutParams)?.let { lp ->
                lp.leftMargin = previewContentX
                lp.topMargin = previewContentY
            }
            this.width = width
            this.height = height
        }
        binding.vSizePreviewer.translationX = translationX
        binding.vSizePreviewer.visibility = View.VISIBLE
    }

    /**
     * Resize from the left edge.
     *
     * Android anchors windows on their top-left corner only, so keeping the
     * right edge still requires moving the window while its width changes.
     * The window is expanded once to the left edge of the display when the
     * handle is grabbed and the content is translated so nothing appears to
     * move. The drag then only moves the preview, which lives under the
     * window root and cannot be clipped; the final geometry is written once
     * on release.
     */
    private fun leftResize(ibResize: ImageButton) {
        ibResize.setOnTouchListener(object : View.OnTouchListener {
            var beginY = 0F
            var beginContentWidth = 0
            var beginContentHeight = 0
            var startWindowX = 0
            var rightEdge = 0

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                if (isPinned) return false
                val minWidth = 180.dpToPx().toInt()
                val minHeight = 220.dpToPx().toInt()
                val metrics = getRealScreenMetrics()
                val (insetX, insetY) = frameInset()

                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        isUserResizing = true
                        beginY = event.rawY
                        startWindowX = params.x
                        rightEdge = startWindowX + binding.root.width
                        beginContentWidth = surfaceView.width
                        beginContentHeight = surfaceView.height

                        val offset = contentOffsetInRoot()
                        previewContentX = offset[0]
                        previewContentY = offset[1]

                        // One window change for the whole gesture.
                        params.x = 0
                        params.width = rightEdge
                        runCatching {
                            Instances.windowManager.updateViewLayout(binding.root, params)
                        }
                        // Compensate so the content stays exactly where it was.
                        binding.root.translationX = startWindowX.toFloat()

                        // The preview rests over the untouched content.
                        placePreviewAtContent(beginContentWidth, beginContentHeight, 0f)
                        binding.cvParent.strokeWidth = 0
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val left = event.rawX.toInt()
                            .coerceIn(0, (rightEdge - minWidth).coerceAtLeast(0))
                        val width = (startWindowX + beginContentWidth - left).coerceAtLeast(1)
                        val height = (beginContentHeight + (event.rawY - beginY).toInt())
                            .coerceIn(minHeight, metrics.heightPixels)

                        // A root child at this translation shows its left edge
                        // at left + contentX on screen: the finger's edge,
                        // with the content's right side standing still.
                        binding.vSizePreviewer.translationX = (left - startWindowX).toFloat()
                        binding.vSizePreviewer.updateLayoutParams {
                            this.width = width
                            this.height = height
                        }
                    }

                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        isUserResizing = false
                        val left = event.rawX.toInt()
                            .coerceIn(0, (rightEdge - minWidth).coerceAtLeast(0))
                        val width = (startWindowX + beginContentWidth - left).coerceAtLeast(1)
                        val height = (beginContentHeight + (event.rawY - beginY).toInt())
                            .coerceIn(minHeight, metrics.heightPixels)

                        // Hide the preview before the window settles, so the
                        // last frame does not show it out of place.
                        binding.vSizePreviewer.visibility = View.GONE
                        binding.vSizePreviewer.translationX = 0f
                        binding.root.translationX = 0f

                        surfaceView.updateLayoutParams {
                            this.width = width
                            this.height = height
                        }
                        params.width = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                        params.x = left
                        runCatching {
                            Instances.windowManager.updateViewLayout(binding.root, params)
                        }

                        moveToTopIfNeed(event)
                        binding.cvParent.strokeWidth = 2.dpToPx().toInt()
                        keepInScreen()
                    }
                }
                return true
            }
        })
    }

    private fun rightResize(ibResize: ImageButton) {
        ibResize.setOnTouchListener(object : View.OnTouchListener {
            var beginX = 0F
            var beginY = 0F
            var beginWidth = 0
            var beginHeight = 0

            var offsetX = 0F
            var offsetY = 0F

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                if (isPinned) return false
                when(event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        isUserResizing = true
                        beginX = event.rawX
                        beginY = event.rawY
                        // The preview hangs under the window root; anchor it
                        // over the content before anything moves.
                        val offset = contentOffsetInRoot()
                        previewContentX = offset[0]
                        previewContentY = offset[1]
                        beginWidth = surfaceView.width
                        beginHeight = surfaceView.height
                        placePreviewAtContent(beginWidth, beginHeight, 0f)
                        binding.cvParent.strokeWidth = 0
                    }
                    MotionEvent.ACTION_MOVE -> {
                        offsetX = event.rawX - beginX
                        offsetY = event.rawY - beginY
                        val metrics = getRealScreenMetrics()
                        val (insetX, insetY) = frameInset()
                        val minWidth = 180.dpToPx().toInt()
                        val minHeight = 220.dpToPx().toInt()
                        val maxWidth = (metrics.widthPixels - insetX - params.x.coerceAtLeast(0))
                            .coerceAtLeast(minWidth)
                        val maxHeight = (metrics.heightPixels - insetY - params.y.coerceAtLeast(0))
                            .coerceAtLeast(minHeight)
                        val width = (beginWidth + offsetX.toInt()).coerceIn(minWidth, maxWidth.coerceAtLeast(minWidth))
                        val height = (beginHeight + offsetY.toInt()).coerceIn(minHeight, maxHeight.coerceAtLeast(minHeight))

                        placePreviewAtContent(width, height, 0f)
                        scheduleResizeCommit(250) {
                            surfaceView.updateLayoutParams {
                                this.width = width
                                this.height = height
                            }
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        isUserResizing = false
                        cancelResizeCommit()
                        binding.vSizePreviewer.post {
                            surfaceView.updateLayoutParams {
                                width = binding.vSizePreviewer.width
                                height = binding.vSizePreviewer.height
                            }
                        }

                        binding.vSizePreviewer.visibility = View.GONE
                        moveToTopIfNeed(event)
                        binding.cvParent.strokeWidth = 2.dpToPx().toInt()
                        keepInScreen()
                    }
                }
                return true
            }
        })
    }

    fun forwardMotionEvent(event: MotionEvent) {
        if (!isSuperShown) {
            val newEvent = MotionEvent.obtain(event)
            try {
                val method = setInputDisplayId
                val setDirectly = method != null && runCatching {
                    method.invoke(newEvent, displayId)
                }.isSuccess
                if (!setDirectly) {
                    newEvent.invokeMethod("setDisplayId", args(displayId), argTypes(Integer.TYPE))
                }
                // AOSP InputEventInjectionSync: NONE (async) = 0 and
                // WAIT_FOR_RESULT = 1. Keep the touch stream non-blocking on
                // system_server's main thread, which is what "async" means here.
                Instances.inputManager.injectInputEvent(newEvent, 0)
            } catch (error: Throwable) {
                if (!inputForwardingErrorLogged) {
                    inputForwardingErrorLogged = true
                    Log.e(TAG, "Unable to forward input to display $displayId", error)
                }
            } finally {
                newEvent.recycle()
            }
        }
    }

    private fun cancelVirtualDisplayTouch() {
        if (windowConfig.windowMode != 0 || displayId < 0) return
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        try {
            val method = setInputDisplayId
            val setDirectly = method != null && runCatching {
                method.invoke(cancel, displayId)
            }.isSuccess
            if (!setDirectly) {
                cancel.invokeMethod("setDisplayId", args(displayId), argTypes(Integer.TYPE))
            }
            Instances.inputManager.injectInputEvent(cancel, 0)
        } catch (error: Throwable) {
            Log.e(TAG, "Unable to cancel display input $displayId", error)
        } finally {
            cancel.recycle()
        }
    }

    private fun restoreSurfaceInteraction() {
        isSuperShown = false
        binding.clSuperLayout.animate().cancel()
        binding.clSuperLayout.visibility = View.GONE
        binding.rootClickMask.visibility = View.GONE
        surfaceView.visibility = if (windowConfig.windowMode == 1) View.INVISIBLE else View.VISIBLE
        surfaceView.isEnabled = true
        surfaceView.isClickable = true
        surfaceView.setOnTouchListener(surfaceOnTouchListener)
        surfaceView.setOnGenericMotionListener(surfaceOnGenericMotionListener)
        (surfaceView as? SurfaceView)?.holder?.surface?.takeIf { it.isValid }?.let { surface ->
            if (!isDestroyed && ::virtualDisplay.isInitialized) virtualDisplay.surface = surface
        }
        (surfaceView as? TextureView)?.surfaceTexture?.let { surfaceTexture ->
            if (!isDestroyed && ::virtualDisplay.isInitialized) {
                if (textureSurface == null || textureSurface?.isValid != true) {
                    textureSurface?.release()
                    textureSurface = Surface(surfaceTexture)
                }
                virtualDisplay.surface = textureSurface
            }
        }
        cancelVirtualDisplayTouch()
        YAMFManager.moveToTop(windowId)
        updateFocusedDisplay(displayId)
    }

    inner class SurfaceOnTouchListener : View.OnTouchListener {
        override fun onTouch(v: View, event: MotionEvent): Boolean {
            // Pinned window: swallow touches so the hosted app cannot be used
            // by accident (and nothing leaks through to the app below).
            if (isPinned) return true
            bindingLeftBackGesture.root.visibility = View.VISIBLE
            bindingRightBackGesture.root.visibility = View.VISIBLE
            forwardMotionEvent(event)
            moveToTopIfNeed(event)
            return true
        }
    }

    inner class SurfaceOnGenericMotionListener : View.OnGenericMotionListener {
        override fun onGenericMotion(v: View, event: MotionEvent): Boolean {
            if (isPinned) return true
            bindingLeftBackGesture.root.visibility = View.VISIBLE
            bindingRightBackGesture.root.visibility = View.VISIBLE
            forwardMotionEvent(event)
            return true
        }
    }

    private fun shouldRelaunchAfterUnlock(hosted: ActivityTaskManager.RootTaskInfo): Boolean {
        return runCatching {
            val taskVisible = runCatching { hosted.visible }.getOrDefault(false) ||
                runCatching { hosted.isVisible }.getOrDefault(false)
            if (!taskVisible) return@runCatching true
            val ams = YAMFManager.activityManagerService
            val wms = XposedHelpers.getObjectField(ams, "mWindowManager")
            val root = XposedHelpers.getObjectField(wms, "mRoot")
            val rootTask = XposedHelpers.callMethod(root, "getRootTask", hosted.taskId)
                ?: return@runCatching true
            val activity = runCatching {
                XposedHelpers.callMethod(rootTask, "getTopNonFinishingActivity")
            }.getOrNull() ?: runCatching {
                XposedHelpers.callMethod(rootTask, "topRunningActivity")
            }.getOrNull() ?: return@runCatching true
            val finishing = runCatching {
                XposedHelpers.getBooleanField(activity, "finishing")
            }.getOrDefault(false)
            if (finishing) return@runCatching false
            val stateName = runCatching {
                XposedHelpers.getObjectField(activity, "mState")?.toString()?.uppercase()
            }.getOrNull() ?: ""
            val resumed = stateName.contains("RESUMED")
            val visible = runCatching { XposedHelpers.getBooleanField(activity, "mVisible") }
                .getOrDefault(false) ||
                runCatching { XposedHelpers.getBooleanField(activity, "nowVisible") }
                    .getOrDefault(false)
            if (resumed && visible) {
                false
            } else {
                // If state could not be read, prefer the recovery relaunch.
                true
            }
        }.getOrDefault(true)
    }

    /**
     * Called when the device comes back from the lock screen. The virtual display
     * keeps its surface but stops drawing, so the window showed a black card until
     * something else forced a redraw.
     */
    fun onDeviceUnlocked() {
        runCatching {
            if (isDestroyed || !::virtualDisplay.isInitialized) return@runCatching
            requestIgnoreOrientation()
            val holder = (surfaceView as? SurfaceView)?.holder
            if (holder != null && holder.surface.isValid) {
                virtualDisplay.surface = holder.surface
            } else if (surfaceView is TextureView) {
                val texture = surfaceView as TextureView
                texture.surfaceTexture?.let { surfaceTexture ->
                    if (textureSurface == null || textureSurface?.isValid != true) {
                        textureSurface?.release()
                        textureSurface = Surface(surfaceTexture)
                    }
                    virtualDisplay.surface = textureSurface
                }
            }
            // While the phone was locked the hosted activity may have been
            // stopped and its window ended up GONE, leaving the card black.
            // Relaunching with CLEAR_TOP on every unlock recreated healthy
            // activities and lost their state, so only relaunch when the top
            // hosted activity is not confirmed visible and resumed.
            val hosted = findHostedTask()
            if (hosted != null && shouldRelaunchAfterUnlock(hosted)) {
                val component = hosted.topActivity ?: hosted.baseActivity ?: startCmd?.componentName
                val userId = runCatching { XposedHelpers.getIntField(hosted, "userId") }
                    .getOrNull() ?: startCmd?.userId ?: 0
                if (component != null) {
                    runCatching {
                        startActivity(
                            Instances.systemContext,
                            component,
                            userId,
                            displayId,
                            Intent.FLAG_ACTIVITY_CLEAR_TOP
                        )
                    }.onFailure { Log.w(TAG, "Unable to relaunch $component after unlocking", it) }
                }
            }
            binding.root.requestLayout()
            binding.root.invalidate()
            keepInScreen(animate = false)
            binding.root.postDelayed({
                if (!isDestroyed) {
                    runCatching { followHostedOrientation() }
                    requestIgnoreOrientation()
                }
            }, 500L)
        }.onFailure { Log.w(TAG, "Unable to restore the window after unlocking", it) }
    }

    private fun sendBackKeyToHostedWindow() {
        if (isDestroyed || isPinned || displayId < 0) return
        val hostedTaskId = currentTaskId
        YAMFManager.markSyntheticBack(displayId, hostedTaskId)
        val now = SystemClock.uptimeMillis()
        val events = arrayOf(
            KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0),
            KeyEvent(now, now + 30L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0)
        )
        var injectedAll = true
        for (event in events) {
            try {
                val applied = setInputDisplayId?.let { method ->
                    runCatching { method.invoke(event, displayId) }.isSuccess
                } ?: false
                if (!applied) {
                    runCatching { XposedHelpers.callMethod(event, "setDisplayId", displayId) }
                }
                val injected = runCatching {
                    Instances.inputManager.injectInputEvent(event, 0)
                }.getOrDefault(false)
                if (!injected) {
                    injectedAll = false
                    break
                }
            } catch (error: Throwable) {
                Log.e(TAG, "Unable to send back key to display $displayId", error)
                injectedAll = false
                break
            }
        }
        if (!injectedAll) {
            YAMFManager.clearSyntheticBack(displayId, hostedTaskId)
        }
    }

    private fun captureHostedWindow() {
        if (isDestroyed || isPinned || !::binding.isInitialized) return
        if (captureInFlight) {
            showCaptureToast("Captura en curso")
            return
        }
        captureInFlight = true
        val captureUserId = runCatching {
            findHostedTask()?.let { task ->
                XposedHelpers.getIntField(task, "userId")
            }
        }.getOrNull() ?: startCmd?.userId ?: 0
        try {
            when (val view = surfaceView) {
                is SurfaceView -> {
                    val width = view.width
                    val height = view.height
                    if (width <= 0 || height <= 0) {
                        captureInFlight = false
                        return
                    }
                    val bitmap = runCatching {
                        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    }.getOrNull()
                    if (bitmap == null) {
                        captureInFlight = false
                        showCaptureToast("No se pudo capturar la ventana")
                        return
                    }
                    val handler = Handler(Looper.getMainLooper())
                    runCatching {
                        PixelCopy.request(view, bitmap, { result ->
                            captureInFlight = false
                            if (result == PixelCopy.SUCCESS) {
                                offloadSaveCapturedBitmap(bitmap, captureUserId)
                            } else {
                                bitmap.recycle()
                                showCaptureToast("No se pudo capturar la ventana")
                            }
                        }, handler)
                    }.onFailure { error ->
                        captureInFlight = false
                        bitmap.recycle()
                        Log.e(TAG, "PixelCopy request failed", error)
                        showCaptureToast("No se pudo capturar la ventana")
                    }
                }
                is TextureView -> {
                    val bitmap = runCatching { view.bitmap }.getOrNull()
                    captureInFlight = false
                    if (bitmap != null) {
                        offloadSaveCapturedBitmap(bitmap, captureUserId)
                    } else {
                        showCaptureToast("No se pudo capturar la ventana")
                    }
                }
                else -> captureInFlight = false
            }
        } catch (t: Throwable) {
            captureInFlight = false
            throw t
        }
    }

    private fun showCaptureToast(message: String) {
        Handler(Looper.getMainLooper()).post {
            runCatching { TipUtil.showToast(message) }
        }
    }

    private fun offloadSaveCapturedBitmap(bitmap: Bitmap, userId: Int) {
        runCatching {
            captureExecutor.execute {
                saveCapturedBitmap(bitmap, userId)
            }
        }.onFailure { error ->
            bitmap.recycle()
            Log.w(TAG, "Unable to schedule screenshot save", error)
            showCaptureToast("No se pudo guardar la captura")
        }
    }

    private fun saveCapturedBitmap(bitmap: Bitmap, userId: Int) {
        val name = "YAMF_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
            .format(Date()) + ".png"
        var saved = false
        try {
            runCatching {
                // system_server cannot write the public Pictures directory directly
                // (SELinux media_rw_data_file denial) and MediaStore insert from
                // system_server also fails to open the pending file, so pass the
                // PNG bytes through the app's exported ServiceProvider (app process
                // inserts it into MediaStore with its own identity).
                val out = java.io.ByteArrayOutputStream()
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    throw IllegalStateException("PNG compress failed")
                }
                val bytes = out.toByteArray()
                val shared = SharedMemory.create("yamf_capture", bytes.size)
                var providerToken: Binder? = null
                try {
                    shared.mapReadWrite().put(bytes)
                    val extras = Bundle().apply {
                        putParcelable("shared", shared)
                        putString("name", name)
                    }
                    val token = Binder()
                    providerToken = token
                    var providerUserId = userId.coerceAtLeast(0)
                    var provider = ActivityManagerApis.getContentProviderExternal(
                        UserService.PROVIDER_AUTHORITY, providerUserId, token, null
                    )
                    if (provider == null && providerUserId != 0) {
                        runCatching {
                            ActivityManagerApis.removeContentProviderExternal(
                                UserService.PROVIDER_AUTHORITY, token
                            )
                        }
                        providerUserId = 0
                        val retryToken = Binder()
                        providerToken = retryToken
                        provider = ActivityManagerApis.getContentProviderExternal(
                            UserService.PROVIDER_AUTHORITY, providerUserId, retryToken, null
                        )
                    }
                    if (provider == null) {
                        throw IllegalStateException("Screenshot provider unavailable")
                    }
                    val attr = AttributionSource.Builder(1000)
                        .setPackageName("android")
                        .build()
                    val reply = provider.call(
                        attr, UserService.PROVIDER_AUTHORITY, "save_screenshot", null, extras
                    )
                    saved = reply?.getBoolean("saved", false) == true
                } finally {
                    runCatching { shared.close() }
                    providerToken?.let { token ->
                        runCatching {
                            ActivityManagerApis.removeContentProviderExternal(
                                UserService.PROVIDER_AUTHORITY, token
                            )
                        }.onFailure { Log.w(TAG, "Unable to release screenshot provider", it) }
                    }
                }
            }.onFailure { Log.w(TAG, "Screenshot save bridge failed", it) }
        } finally {
            bitmap.recycle()
        }
        showCaptureToast(
            if (saved) "Captura guardada en Pictures/YAMF"
            else "No se pudo guardar la captura"
        )
    }

    private fun markSurfaceTrustedOverlay() {
        if (isDestroyed || windowConfig.surfaceView != 0) return
        val view = surfaceView as? SurfaceView ?: return
        runCatching {
            val sc = XposedHelpers.callMethod(view, "getSurfaceControl") as? SurfaceControl
                ?: return@runCatching
            if (!sc.isValid) return@runCatching
            val tx = Class.forName("android.view.SurfaceControl\$Transaction")
                .getDeclaredConstructor().newInstance()
            try {
                XposedHelpers.callMethod(tx, "setTrustedOverlay", sc, true)
                XposedHelpers.callMethod(tx, "apply")
            } finally {
                runCatching { XposedHelpers.callMethod(tx, "close") }
            }
        }.onFailure { Log.w(TAG, "Unable to mark SurfaceView as trusted overlay", it) }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        markSurfaceTrustedOverlay()
        if (!isDestroyed && ::virtualDisplay.isInitialized) {
            virtualDisplay.surface = holder.surface
            releaseBootstrapSurface()
        }
    }

    private fun releaseBootstrapSurface() {
        bootstrapSurface?.release()
        bootstrapSurface = null
        bootstrapSurfaceTexture?.release()
        bootstrapSurfaceTexture = null
    }

    private fun attachRenderingSurfaceIfReady() {
        if (isDestroyed || !::virtualDisplay.isInitialized) return
        when (val view = surfaceView) {
            is SurfaceView -> {
                if (view.holder.surface.isValid) {
                    virtualDisplay.surface = view.holder.surface
                    releaseBootstrapSurface()
                } else {
                    binding.root.postDelayed(::attachRenderingSurfaceIfReady, 16L)
                }
            }
            is TextureView -> {
                view.surfaceTexture?.let { surfaceTexture ->
                    textureSurface?.release()
                    textureSurface = Surface(surfaceTexture).also { virtualDisplay.surface = it }
                    releaseBootstrapSurface()
                }
            }
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (isDestroyed || isWindowTransitioning || isCollapsed || width <= 0 || height <= 0) return
        val targetWidth = if (!isMini) width else width * 2 + halfWidth
        val targetHeight = if (!isMini) height else height * 2 + halfHeight
        if (!isMini) {
            halfWidth = width % 2
            halfHeight = height % 2
        }
        if (targetWidth == lastSurfaceWidth && targetHeight == lastSurfaceHeight && lastSurfaceDpi == newDpi) return
        if (isResize) {
            // While a resize gesture is active the SurfaceView reports a new
            // size every frame. Resizing the VirtualDisplay on each sample
            // forces a configuration change on the hosted app and restarts it;
            // coalesce them into the last size once the finger pauses.
            scheduleResizeCommit(150L) { resizeVirtualDisplay(targetWidth, targetHeight) }
            return
        }
        val now = SystemClock.uptimeMillis()
        if (now - lastSurfaceResizeTime < 100L) {
            scheduleResizeCommit((100L - (now - lastSurfaceResizeTime)).coerceAtLeast(1L)) {
                resizeVirtualDisplay(targetWidth, targetHeight)
            }
            return
        }
        resizeVirtualDisplay(targetWidth, targetHeight)
        // The window usually grows with the new surface; make sure it still fits.
        binding.root.postDelayed({ keepInScreen(animate = false) }, 120L)
        binding.root.postDelayed({ keepInScreen(animate = false) }, 400L)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        if (!virtualDisplayReleased && ::virtualDisplay.isInitialized) {
            runCatching { virtualDisplay.surface = null }
        }
    }

    private val moveGestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        var startX = 0
        var startY = 0
        var lastX = 0F
        var lastY = 0F
        var last2X = 0F
        var last2Y = 0F

        override fun onDown(e: MotionEvent): Boolean {
            xFlingAnimation?.cancel()
            yFlingAnimation?.cancel()
            keepInScreenAnimator?.cancel()
            if (isDestroyed || !binding.root.isAttachedToWindow) return false
            val params = binding.root.layoutParams as? WindowManager.LayoutParams ?: return false
            startX = params.x
            startY = params.y
            return true
        }


        override fun onScroll(
            e1: MotionEvent?,
            e2: MotionEvent,
            distanceX: Float,
            distanceY: Float
        ): Boolean {
            e1 ?: return false
            if (isPinned) return false
            if (isDestroyed || !binding.root.isAttachedToWindow) return false
            val params = binding.root.layoutParams as? WindowManager.LayoutParams ?: return false
            params.x = (startX + (e2.rawX - e1.rawX)).toInt()
            params.y = (startY + (e2.rawY - e1.rawY)).toInt()
            runCatching { Instances.windowManager.updateViewLayout(binding.root, params) }
            if (windowConfig.windowMode == 1) updateSmoothBounds()
            last2X = lastX
            last2Y = lastY
            lastX = e2.rawX
            lastY = e2.rawY
            return true
        }

        override fun onFling(
            e1: MotionEvent?,
            e2: MotionEvent,
            velocityX: Float,
            velocityY: Float
        ): Boolean {
            e1 ?: return false
            if (isPinned) return false
            if (e1.source == InputDevice.SOURCE_MOUSE) return false
            if (isDestroyed || !binding.root.isAttachedToWindow) return false
            val params = binding.root.layoutParams as? WindowManager.LayoutParams ?: return false
            val displayMetrics = getRealScreenMetrics()
            val screenWidth = displayMetrics.widthPixels
            val screenHeight = displayMetrics.heightPixels
            val windowWidth = binding.root.width
            val windowHeight = binding.root.height

            val minX = 0f
            val maxX = (screenWidth - windowWidth).toFloat()
            val minY = 0f
            val maxY = (screenHeight - windowHeight).toFloat()

            runCatching {
                if (sign(velocityX) != sign(e2.rawX - last2X)) return@runCatching
                xFlingAnimation = flingAnimationOf({
                    params.x = it.toInt()
                    runCatching { 
                        Instances.windowManager.updateViewLayout(binding.root, params)
                        if (windowConfig.windowMode == 1) updateSmoothBounds()
                    }
                }, {
                    params.x.toFloat()
                })
                    .setStartVelocity(velocityX)
                    // If already outside, don't set boundaries here to avoid instant snap.
                    // keepInScreen() will handle it after the fling or on release.
                    .apply {
                        if (params.x >= minX && params.x <= maxX) {
                            setMinValue(minX)
                            setMaxValue(maxX)
                        }
                    }
                xFlingAnimation?.addEndListener { _, _, _, _ ->
                    keepInScreen()
                }
                xFlingAnimation?.start()
            }
            runCatching {
                if (sign(velocityY) != sign(e2.rawY - last2Y)) return@runCatching
                yFlingAnimation = flingAnimationOf({
                    params.y = it.toInt()
                    runCatching { 
                        Instances.windowManager.updateViewLayout(binding.root, params)
                        if (windowConfig.windowMode == 1) updateSmoothBounds()
                    }
                }, {
                    params.y.toFloat()
                })
                    .setStartVelocity(velocityY)
                    .apply {
                        if (params.y >= minY && params.y <= maxY) {
                            setMinValue(minY)
                            setMaxValue(maxY)
                        }
                    }
                yFlingAnimation?.addEndListener { _, _, _, _ ->
                    keepInScreen()
                }
                yFlingAnimation?.start()
            }
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (isCollapsed) {
                isMini = false // Always restore to Normal window from Collapsed state
                changeCollapsed()
            } else if (isMini) {
                changeMini()
            }
            return true
        }
    })
}
