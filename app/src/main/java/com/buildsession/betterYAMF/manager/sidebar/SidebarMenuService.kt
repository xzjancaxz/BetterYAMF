package com.buildsession.betterYAMF.manager.sidebar

import android.content.Intent
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.content.res.Resources
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.text.Editable
import android.text.TextWatcher
import android.view.WindowManager
import android.widget.Toast
import android.widget.LinearLayout
import androidx.appcompat.view.ContextThemeWrapper
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.graphics.toColorInt
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.github.kyuubiran.ezxhelper.utils.runOnMainThread
import com.juanarton.batterysense.batterymonitorservice.ServiceState
import com.juanarton.batterysense.batterymonitorservice.setServiceState
import com.buildsession.betterYAMF.R
import com.buildsession.betterYAMF.common.ConfigStore
import com.buildsession.betterYAMF.common.gson
import com.buildsession.betterYAMF.common.model.AppInfo
import com.buildsession.betterYAMF.common.runMain
import com.buildsession.betterYAMF.databinding.SidebarMenuLayoutBinding
import com.buildsession.betterYAMF.manager.adapter.AppListAdapter
import com.buildsession.betterYAMF.manager.adapter.SideBarAdapter
import com.buildsession.betterYAMF.manager.adapter.VerticalSpaceItemDecoration
import com.buildsession.betterYAMF.manager.core.data.source.local.LocalDataSource
import com.buildsession.betterYAMF.manager.core.domain.repository.IReyamfRepository
import com.buildsession.betterYAMF.manager.services.YAMFManagerProxy
import com.buildsession.betterYAMF.xposed.IAppListCallback
import com.buildsession.betterYAMF.xposed.utils.animateAlpha
import com.buildsession.betterYAMF.xposed.utils.animateResize
import com.buildsession.betterYAMF.xposed.utils.componentName
import com.buildsession.betterYAMF.xposed.utils.dpToPx
import com.buildsession.betterYAMF.xposed.utils.vibratePhone
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject
import com.buildsession.betterYAMF.common.model.Config as YAMFConfig

@AndroidEntryPoint
class SidebarMenuService() : LifecycleService() {
    companion object {
        const val TAG = "reYAMF_SideBar"
        const val SERVICE_NOTIFICATION_ID = 1
        const val SERVICE_NOTIF_CHANNEL_ID = "BatteryMonitorChannel"
    }

    @Inject
    lateinit var iReyamfRepository: IReyamfRepository

    lateinit var config: YAMFConfig
    private lateinit var binding: SidebarMenuLayoutBinding
    private lateinit var params : WindowManager.LayoutParams
    private lateinit var windowManager: WindowManager

    var userId = 0
    private lateinit var rvAdapter: SideBarAdapter
    private var orientation = 0
    private var isShown = false
    private var cardBgColor: ColorStateList = ColorStateList.valueOf(Color.WHITE)
    private var openedAt = 0L

    /* Everything shown in the embedded app picker. */
    private var menuAppAdapter: AppListAdapter? = null
    private val menuApps = mutableListOf<AppInfo>()
    private var favoriteCount = 0
    private var favoriteFlowJob: Job? = null
    private var isHiding = false
    private var menuFilterJob: Job? = null
    private val menuLabels = HashMap<String, String>()
    private var expandedMenuHeight = 0
    private var serviceStopped = false
    private var isDestroyedService = false


    private var colorString = "#FFFFFF"

    private val _showApp: MutableLiveData<List<AppInfo>> = MutableLiveData()
    private val showApp: LiveData<List<AppInfo>> = _showApp

    private var isServiceRunning = false
    private var barRestored = false

    override fun onBind(intent: Intent): IBinder? {
        super.onBind(intent)
        return null
    }

    override fun onCreate() {
        super.onCreate()

        if (!isServiceRunning) {
            isServiceRunning = true
            runCatching { initSidebar() }.onFailure { error ->
                Log.e(TAG, "SidebarMenuService init failed", error)
                if (this::binding.isInitialized && this::windowManager.isInitialized) {
                    runCatching { windowManager.removeView(binding.root) }
                }
                restoreBar()
                isServiceRunning = false
                stopSelf()
            }
        }
    }

    /**
     * A new start can arrive while the previous menu instance is still shutting
     * down. Android then reuses this instance instead of calling onCreate(), so
     * without this hook the start was silently ignored and the bar stayed
     * hidden. Re-attach the menu window for the new request.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (this::binding.isInitialized && barRestored) {
            reopenMenuWindow()
        }
        return START_NOT_STICKY
    }

    private fun reopenMenuWindow() {
        if (isShown && binding.root.isAttachedToWindow) {
            SidebarBarBridge.menuShown?.invoke()
            return
        }
        if (!this::windowManager.isInitialized || !Settings.canDrawOverlays(this)) {
            restoreBar()
            stopSelf()
            return
        }
        barRestored = false
        isHiding = false
        isShown = false
        runCatching {
            if (binding.root.isAttachedToWindow) windowManager.removeView(binding.root)
            binding.root.alpha = 0f
            windowManager.addView(binding.root, params)
        }.onSuccess {
            openedAt = SystemClock.uptimeMillis()
            sideOnRight = config.sidebarOnRight
            config = runCatching { ConfigStore.read() }.getOrNull() ?: config
            showMenu()
        }.onFailure { error ->
            Log.w(TAG, "SidebarMenuService: unable to reopen menu window", error)
            restoreBar()
            stopSelf()
        }
    }

    /**
     * Same as the bar: the window has to go when the service does, otherwise it
     * stays attached while the app process is still alive.
     */
    override fun onDestroy() {
        isDestroyedService = true
        // Restore the bar before detaching the last menu overlay window so the
        // process never has zero overlay windows (which lets a task-removed
        // process be killed by the system on this ROM).
        restoreBar()
        runCatching { rvAdapter.dispose() }
        runCatching { menuAppAdapter?.dispose() }
        if (this::binding.isInitialized) {
            runCatching { windowManager.removeView(binding.root) }
        }
        setServiceState(this, ServiceState.STOPPED)
        isServiceRunning = false
        super.onDestroy()
    }

    private fun initSidebar() {
        val themedContext = ContextThemeWrapper(this, R.style.Theme_Reyamf)
        val inflater = LayoutInflater.from(themedContext)
        binding = SidebarMenuLayoutBinding.inflate(inflater)

        config = ConfigStore.read()
        binding.cvSideBarMenu.layoutParams = binding.cvSideBarMenu.layoutParams.apply {
            width = 3.dpToPx().toInt()
            height = config.sidebarBarHeight.coerceIn(40, 200).dpToPx().toInt().coerceAtLeast(1)
        }

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        )

        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS

        // TOP|START makes params.x/y absolute from the display corner;
        // NO_GRAVITY made the window manager centre it instead.
        params.gravity = Gravity.TOP or Gravity.START

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        if (!Settings.canDrawOverlays(this)) {
            Log.w("reYAMF", "SidebarMenuService: overlay permission missing")
            isServiceRunning = false
            setServiceState(this, ServiceState.STOPPED)
            restoreBar()
            stopSelf()
            return
        }
        binding.root.alpha = 0f
        runCatching { windowManager.addView(binding.root, params) }.onFailure { error ->
            Log.w("reYAMF", "SidebarMenuService: unable to add menu window", error)
            isServiceRunning = false
            setServiceState(this, ServiceState.STOPPED)
            restoreBar()
            stopSelf()
            return
        }

        openedAt = SystemClock.uptimeMillis()
        orientation = if (isLandscape()) 1 else 0

        cardBgColor = binding.cvSideBarMenu.cardBackgroundColor
        sideOnRight = config.sidebarOnRight

        // The window fills the screen so a tap outside closes the menu; the
        // card itself is placed with a translation, which is also what the
        // drag handle moves.
        binding.root.post {
            applyStoredPosition()
            handleSidebarDrag()
        }

        showApp.observe(this) { sidebarApp ->
            val receivedApps = mutableListOf<AppInfo>()
            YAMFManagerProxy.getAppListAsync(object : IAppListCallback.Stub() {
                override fun onAppListReceived(appList: MutableList<AppInfo>) {
                    receivedApps.addAll(appList)
                }

                override fun onAppListFinished() {
                    lifecycleScope.launch(Dispatchers.Main) {
                        val installed = receivedApps.toList()
                        val commonApps = sidebarApp.filter { app1 ->
                            installed.any { app2 ->
                                app1.activityInfo.componentName == app2.activityInfo.componentName &&
                                    app1.userId == app2.userId
                            }
                        }.toMutableList()

                        // Favorites whose component/user no longer exists can never
                        // be shown, edited or removed from the grid, yet Room's
                        // transactional limit still counts them. Prune them when the
                        // module returns a non-empty installed list.
                        if (installed.isNotEmpty()) {
                            val valid = installed.map { it.activityInfo.componentName to it.userId }.toHashSet()
                            val orphans = sidebarApp.filter { app ->
                                (app.activityInfo.componentName to app.userId) !in valid
                            }
                            if (orphans.isNotEmpty()) {
                                lifecycleScope.launch(Dispatchers.IO) {
                                    val removed = orphans.count { orphan ->
                                        runCatching { iReyamfRepository.deleteAppInfo(orphan) }.isSuccess
                                    }
                                    if (removed > 0) {
                                        withContext(Dispatchers.Main) { getSidebarApp(showLoading = false) }
                                    }
                                }
                            }
                        }

                        favoriteCount = commonApps.size
                        rvAdapter.setData(commonApps)
                        rvAdapter.notifyDataSetChanged()
                        binding.rvSideBarMenu.scrollToPosition(0)
                        binding.cpiLoading.isVisible = false
                    }
                }
            })
        }

        handleSidebar()
    }

    private fun handleSidebar() {

        binding.ivExtraTool.setOnClickListener {
            if (isHiding) return@setOnClickListener
            // The panel is the app picker now: tap toggles it, tap again closes.
            if (binding.cvExtraTool.isVisible) hideExtraTool() else showExtraTool()
        }

        binding.root.setOnClickListener {
            // The touch that opened the menu can still arrive at the brand new
            // full screen window and close it straight away. Ignore it.
            if (!isHiding && SystemClock.uptimeMillis() - openedAt > 300) hideMenu()
        }

        binding.root.addOnLayoutChangeListener {  _, _, _, _, _, _, _, _, _ ->
            var newOrientation = 0
            val displayManager = getSystemService(DISPLAY_SERVICE) as DisplayManager
            val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
            val rotation = display?.rotation ?: Surface.ROTATION_0

            when (rotation) {
                Surface.ROTATION_0, Surface.ROTATION_180 -> {
                    applyStoredPosition()
                    newOrientation = 0
                }
                Surface.ROTATION_90, Surface.ROTATION_270 -> {
                    applyStoredPosition()
                    newOrientation = 1
                }
            }


            if (orientation != newOrientation) {
                orientation = newOrientation
            }
        }

        val longClickListener: (AppInfo) -> Unit = { app ->
            if (!isHiding) {
                lifecycleScope.launch(Dispatchers.IO) {
                    runCatching { iReyamfRepository.deleteAppInfo(app) }
                    runOnMainThread { getSidebarApp(showLoading = false) }
                }
            }
        }

        val clickListener: (AppInfo) -> Unit = { app ->
            // A second tap during the closing animation used to schedule another
            // createWindowUserspace() and open the app twice.
            if (!isHiding) {
                hideMenu()
                // The service dies together with the menu and takes its lifecycle
                // scope with it, so the launch must not live in that scope.
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    YAMFManagerProxy.createWindowUserspace(app)
                }, 200)
            }
        }

        rvAdapter = SideBarAdapter(clickListener, arrayListOf(), longClickListener)

        // Two parallel columns; the parent ScrollView lets up to 20 favorites scroll.
        binding.rvSideBarMenu.layoutManager = GridLayoutManager(this@SidebarMenuService, 2)
        binding.rvSideBarMenu.adapter = rvAdapter

        // The embedded app picker in the extra tool card.
        val menuClick: (AppInfo) -> Unit = { app ->
            if (!isHiding) {
                hideExtraTool()
                hideMenu()
                // The service dies with the menu and takes its lifecycle scope, so
                // the launch runs on the main handler instead.
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    YAMFManagerProxy.createWindowUserspace(app)
                }, 200)
            }
        }

        val menuLongClick: (AppInfo) -> Unit = menuLongClick@ { app ->
            if (isHiding) return@menuLongClick
            if (favoriteCount >= LocalDataSource.MAX_FAVORITES) {
                Toast.makeText(this, getString(R.string.favorites_full), Toast.LENGTH_SHORT).show()
            } else {
                lifecycleScope.launch(Dispatchers.IO) {
                    val added = runCatching {
                        iReyamfRepository.insertAppInfo(app)
                    }.getOrDefault(false)
                    runOnMainThread {
                        if (added) {
                            vibratePhone(this@SidebarMenuService)
                            Toast.makeText(
                                this@SidebarMenuService,
                                getString(R.string.app_added_to_sidebar),
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            Toast.makeText(
                                this@SidebarMenuService,
                                getString(R.string.favorites_full),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        // Room Flow emits immediately; this also refreshes the loading state.
                        getSidebarApp(showLoading = false)
                    }
                }
            }
        }

        menuAppAdapter = AppListAdapter(menuClick, arrayListOf(), menuLongClick)
        binding.rvMenuApps.layoutManager = GridLayoutManager(this@SidebarMenuService, 4)
        binding.rvMenuApps.adapter = menuAppAdapter

        binding.etMenuSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, a: Int, b: Int, c: Int) {}

            override fun onTextChanged(text: CharSequence?, a: Int, b: Int, c: Int) {}

            override fun afterTextChanged(text: Editable?) {
                menuFilterJob?.cancel()
                menuFilterJob = lifecycleScope.launch(Dispatchers.Main) {
                    delay(120L)
                    applyMenuAppFilterNow()
                }
            }
        })
        binding.rvSideBarMenu.isVerticalScrollBarEnabled = false

        if (binding.rvSideBarMenu.itemDecorationCount == 0) {
            binding.rvSideBarMenu.addItemDecoration(VerticalSpaceItemDecoration(8.dpToPx().toInt()))
        }

        showMenu()
    }

    private fun showMenu() {
        if (!isShown) {
            isHiding = false
            isShown = true
            SidebarBarBridge.menuShown?.invoke()
            binding.root.elevation = 8.dpToPx()

            binding.cvSideBarMenu.strokeWidth = 1.dpToPx().toInt()
            binding.cvExtraTool.strokeWidth = 1.dpToPx().toInt()

            val layout = binding.llSidebarMenu
            val params1 = layout.layoutParams as ConstraintLayout.LayoutParams
            val position = if (orientation == 0) config.portraitY else config.landscapeY
            val (_, screenHeight) = SidebarGeometry.fullScreenSize(this)
            params1.topMargin =
                (screenHeight / 2 + position) - 75.dpToPx().toInt()
            layout.layoutParams = params1

            val targetHeight = calculateMenuHeightPx()
            expandedMenuHeight = targetHeight
            updateMenuHeightViews(targetHeight)

            animateResize(
                binding.cvSideBarMenu,
                3.dpToPx().toInt(), 126.dpToPx().toInt(),
                barHeightPx(), targetHeight, this@SidebarMenuService
            ) {
                binding.sideBarMenu.visibility = View.VISIBLE
                animateAlpha(binding.rvSideBarMenu, 0F, 1F)
                getSidebarApp()
            }
        }
    }

    private fun updateMenuHeightViews(height: Int) {
        runCatching {
            binding.sideBarMenu.updateLayoutParams { this.height = height }
            binding.cvExtraTool.updateLayoutParams { this.height = height }
        }
    }

    private fun calculateMenuHeightPx(): Int {
        val (_, screenHeight) = SidebarGeometry.fullScreenSize(this)
        val rootHeight = binding.root.height.takeIf { it > 0 } ?: screenHeight
        val margin = 24.dpToPx().toInt()
        val maxHeight = (minOf(rootHeight, screenHeight) - margin).coerceAtLeast(barHeightPx())
        val preferred = 420.dpToPx().toInt()
        return minOf(preferred, maxHeight).coerceAtLeast(barHeightPx())
    }

    private fun hideMenu() {
        if (isHiding) return
        isHiding = true
        isShown = false
        setWindowFocusable(false)
        vibratePhone(this)
        binding.root.elevation = 0.dpToPx()

        animateAlpha(binding.rvSideBarMenu, 1F, 0F)
        val menuHeight = expandedMenuHeight.coerceAtLeast(barHeightPx())
        val finish: () -> Unit = {
            binding.sideBarMenu.visibility = View.GONE
            binding.cvSideBarMenu.setCardBackgroundColor(colorString.toColorInt())
            binding.cvSideBarMenu.strokeWidth = 0
            binding.cvSideBarMenu.visibility = View.INVISIBLE
            binding.cvSideBarMenu.visibility = View.VISIBLE
            stopService()
        }
        if (binding.cvExtraTool.isVisible) {
            animateAlpha(binding.cvExtraTool, 1f, 0f) {
                animateResize(
                    binding.cvSideBarMenu,
                    126.dpToPx().toInt(), 3.dpToPx().toInt(),
                    menuHeight, barHeightPx(), this
                ) { finish() }
            }
        } else {
            animateResize(
                binding.cvSideBarMenu,
                126.dpToPx().toInt(), 3.dpToPx().toInt(),
                menuHeight, barHeightPx(), this
            ) { finish() }
        }
        // ViewPropertyAnimator cancels withEndAction when another animation
        // touches the same view (e.g. tapping the picker dots during close).
        // Keep a timer so the full-screen overlay can never stay stuck.
        binding.root.postDelayed({
            if (isHiding) runCatching { stopService() }
        }, 900L)
    }

    private fun showExtraTool() {
        if (isHiding) return
        // The search box needs keyboard input, so the overlay has to accept
        // focus while the picker is open.
        setWindowFocusable(true)
        binding.etMenuSearch.setText("")
        animateAlpha(binding.cvExtraTool, 0f, 1f)
        loadMenuApps()
    }

    private fun hideExtraTool() {
        if (isHiding) return
        setWindowFocusable(false)
        animateAlpha(binding.cvExtraTool, 1f, 0f)
    }

    private fun setWindowFocusable(focusable: Boolean) {
        runCatching {
            if (focusable) {
                params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            } else {
                params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            }
            windowManager.updateViewLayout(binding.root, params)
        }
    }

    private fun menuLabelKey(app: AppInfo): String =
        "${app.userId}:${app.activityInfo.packageName}/${app.activityInfo.name}"

    private fun menuLabelFor(app: AppInfo): String =
        menuLabels[menuLabelKey(app)] ?: app.activityInfo.packageName.lowercase(Locale.ROOT)

    private fun loadMenuApps() {
        val received = mutableListOf<AppInfo>()
        YAMFManagerProxy.getAppListAsync(object : IAppListCallback.Stub() {
            override fun onAppListReceived(appList: MutableList<AppInfo>) {
                received.addAll(appList)
            }

            override fun onAppListFinished() {
                val snapshot = synchronized(received) { received.toList() }
                // lifecycleScope is cancelled with the service; never touch views
                // from a GlobalScope coroutine after onDestroy.
                lifecycleScope.launch(Dispatchers.Main) {
                    if (isDestroyedService) return@launch
                    val labels = withContext(Dispatchers.IO) {
                        val pm = packageManager
                        val out = HashMap<String, String>(snapshot.size * 2)
                        snapshot.forEach { app ->
                            out[menuLabelKey(app)] = runCatching {
                                app.activityInfo.loadLabel(pm).toString()
                                    .lowercase(Locale.ROOT)
                            }.getOrDefault("")
                        }
                        out
                    }
                    synchronized(menuApps) {
                        menuApps.clear()
                        menuApps.addAll(snapshot)
                    }
                    menuLabels.clear()
                    menuLabels.putAll(labels)
                    applyMenuAppFilterNow()
                }
            }
        })
    }

    private fun applyMenuAppFilterNow() {
        if (isDestroyedService || !this::binding.isInitialized) return
        val query = binding.etMenuSearch.text.toString().trim().lowercase(Locale.ROOT)
        val apps = synchronized(menuApps) { menuApps.toList() }
        val filtered = (if (query.isEmpty()) apps else apps.filter { app ->
            menuLabelFor(app).contains(query)
        }).sortedBy { app -> menuLabelFor(app) }
        menuAppAdapter?.setData(filtered)
        menuAppAdapter?.notifyDataSetChanged()
    }

    private fun barHeightPx(): Int =
        config.sidebarBarHeight.coerceIn(40, 200).dpToPx().toInt().coerceAtLeast(1)

    private fun getSidebarApp(showLoading: Boolean = true) {
        if (showLoading) binding.cpiLoading.isVisible = true
        if (favoriteFlowJob?.isActive != true) {
            favoriteFlowJob = lifecycleScope.launch {
                iReyamfRepository.getAppInfoList().collect {
                    _showApp.value = it
                }
            }
        } else {
            // Re-dispatch the latest favorites so opening the menu refreshes
            // the grid without creating extra lingering collectors.
            _showApp.value = _showApp.value
        }
    }

    private fun isLandscape(): Boolean =
        resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun configY(landscape: Boolean): Int =
        if (landscape) config.landscapeY else config.portraitY

    /**
     * Puts the card back on its edge and at the stored height. The side comes
     * from the config, never from an arbitrary horizontal offset.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!this::binding.isInitialized) return
        orientation = if (newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE) 1 else 0
        binding.root.post {
            if (!isDestroyedService && this::binding.isInitialized && isShown) {
                val height = calculateMenuHeightPx()
                expandedMenuHeight = height
                updateMenuHeightViews(height)
                runCatching {
                    if (!isHiding) {
                        binding.cvSideBarMenu.updateLayoutParams { this.height = height }
                    }
                    applyStoredPosition()
                }
            }
        }
    }

    private fun applyStoredPosition(rightSide: Boolean = sideOnRight) {
        val landscape = isLandscape()
        val (screenWidth, fullScreenHeight) = SidebarGeometry.fullScreenSize(this)
        val rootHeight = binding.root.height.takeIf { it > 0 } ?: fullScreenHeight
        val card = binding.llSidebarMenu

        val maxX = (screenWidth - card.width).coerceAtLeast(0)
        val maxY = (rootHeight - card.height).coerceAtLeast(0)

        val targetX = if (rightSide) maxX else 0
        val targetY = configY(landscape).coerceIn(0, maxY)

        card.translationX = (targetX - card.left).toFloat()
        card.translationY = (targetY - card.top).toFloat()

        // Mirror the card the same way the bar does: the thin strip and the
        // content flip to the inner side so both halves look alike.
        card.layoutDirection =
            if (rightSide) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        // ...but the app grids must keep the order the user set. With RTL the
        // GridLayoutManager lays the items right to left, which looked like the
        // whole list had been reversed.
        binding.rvSideBarMenu.layoutDirection = View.LAYOUT_DIRECTION_LTR
        binding.rvMenuApps.layoutDirection = View.LAYOUT_DIRECTION_LTR
        // The search field is inside the RTL-mirrored card; keep its cursor
        // and text LTR so it doesn't appear on the opposite side.
        binding.etMenuSearch.layoutDirection = View.LAYOUT_DIRECTION_LTR

        binding.root.alpha = 1f
    }

    private fun cardY(): Int = binding.llSidebarMenu.top + binding.llSidebarMenu.translationY.toInt()

    /**
     * The handle only moves the card up and down. Horizontally it sticks to an
     * edge, and it swaps sides as soon as its centre crosses the middle.
     */
    /**
     * Side the menu is currently showing. The stored config only changes when
     * the drag ends, so anything that re-applies the layout in between (the
     * root layout listener fires on every relayout) has to use this value
     * instead of the config or it undoes the change instantly.
     */
    @Volatile private var sideOnRight = true

    private fun handleSidebarDrag() {
        val handle = binding.dragHandle
        val card = binding.llSidebarMenu

        var downX = 0f
        var downY = 0f
        var startX = 0f
        var startY = 0f
        var onRight = sideOnRight

        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // Without this the ScrollView around the card steals the
                    // vertical movement and the drag turns into a scroll.
                    handle.parent?.requestDisallowInterceptTouchEvent(true)
                    downX = event.rawX
                    downY = event.rawY
                    startX = card.translationX
                    startY = card.translationY
                    onRight = sideOnRight
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val (screenWidth, fullScreenHeight) = SidebarGeometry.fullScreenSize(this@SidebarMenuService)
                    val rootHeight = binding.root.height.takeIf { it > 0 } ?: fullScreenHeight
                    val minY = -card.top.toFloat()
                    // Defensive clamp even if a rotation/short screen makes the
                    // card taller than the available root height (maxY < minY
                    // used to throw IllegalArgumentException in coerceIn).
                    val maxY = (rootHeight - card.height - card.top).toFloat().coerceAtLeast(minY)
                    card.translationY = (startY + (event.rawY - downY)).coerceIn(minY, maxY)

                    // Use where the finger wants the card, not the snapped
                    // translation, otherwise the centre never crosses the middle.
                    val intendedX = startX + (event.rawX - downX)
                    val side = SidebarGeometry.isOnRight(
                        card.left + intendedX.toInt() + card.width / 2,
                        screenWidth
                    )
                    if (side != onRight) {
                        onRight = side
                        sideOnRight = side
                        // Re-apply the whole layout for the new side: the mirror,
                        // the extra tool card and the snap must move together.
                        applyStoredPosition(onRight)
                        // Rebase the drag origin; otherwise the next MOVE still
                        // compares against the old side/startX and oscillates.
                        startX = card.translationX
                        startY = card.translationY
                        downX = event.rawX
                        downY = event.rawY
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    savePosition(onRight)
                    true
                }

                else -> false
            }
        }
    }

    private fun savePosition(onRight: Boolean) {
        val y = cardY()

        // Only the position is written here. Saving a whole config snapshot
        // would undo whatever was changed in the app meanwhile.
        sideOnRight = onRight
        config.sidebarOnRight = onRight
        if (isLandscape()) config.landscapeY = y else config.portraitY = y
        ConfigStore.update { live ->
            if (isLandscape()) live.landscapeY = y else live.portraitY = y
            live.sidebarOnRight = onRight
        }
    }

    private fun restoreBar() {
        if (barRestored) return
        barRestored = true
        // The bar service stays alive while this menu is open, so show it
        // directly instead of stopping/restarting a service while the app is
        // in the background (which could leave the sidebar without its bar).
        val bridge = SidebarBarBridge.showBar
        if (bridge != null) {
            bridge.invoke()
        } else if (runCatching { ConfigStore.read().enableSidebar }.getOrDefault(true)) {
            runCatching { startService(Intent(this, SidebarService::class.java)) }
        }
    }

    private fun stopService() {
        if (serviceStopped) return
        serviceStopped = true
        // Add the bar back first, then remove the menu window: there is never a
        // gap with zero overlay windows.
        restoreBar()
        try {
            windowManager.removeView(binding.root)
            stopSelf()
        } catch (e: Exception) {
            Log.d("reYAMF", "Sidebar killed")
        }
        setServiceState(this, ServiceState.STOPPED)
    }
}
