package com.buildsession.betterYAMF.manager.ui.setting

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import com.buildsession.betterYAMF.R
import com.buildsession.betterYAMF.common.ConfigStore
import com.buildsession.betterYAMF.common.GestureTuning
import com.buildsession.betterYAMF.common.pushLauncherConfig
import com.buildsession.betterYAMF.common.gson
import com.buildsession.betterYAMF.databinding.ActivitySettingBinding
import com.buildsession.betterYAMF.manager.services.YAMFManagerProxy
import com.buildsession.betterYAMF.manager.sidebar.SidebarService
import com.buildsession.betterYAMF.common.model.Config as YAMFConfig
import kotlin.math.roundToInt

class SettingActivity : AppCompatActivity() {

    private var _binding: ActivitySettingBinding? = null
    private val binding get() = _binding

    companion object {
        private const val API_37 = 37
        val flags = listOf(
            "VIRTUAL_DISPLAY_FLAG_PUBLIC",
            "VIRTUAL_DISPLAY_FLAG_PRESENTATION",
            "VIRTUAL_DISPLAY_FLAG_SECURE",
            "VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY",
            "VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR",
            "VIRTUAL_DISPLAY_FLAG_CAN_SHOW_WITH_INSECURE_KEYGUARD",
            "VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH",
            "VIRTUAL_DISPLAY_FLAG_ROTATES_WITH_CONTENT",
            "VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL",
            "VIRTUAL_DISPLAY_FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS",
            "VIRTUAL_DISPLAY_FLAG_TRUSTED",
            "VIRTUAL_DISPLAY_FLAG_OWN_DISPLAY_GROUP",
            "VIRTUAL_DISPLAY_FLAG_ALWAYS_UNLOCKED",
            "VIRTUAL_DISPLAY_FLAG_TOUCH_FEEDBACK_DISABLED",
        )
    }

    lateinit var config: YAMFConfig
    private var isApplyingConfig = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        _binding = ActivitySettingBinding.inflate(layoutInflater)
        setContentView(binding?.root)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }
        initData()
    }

    private fun initData() {
        binding?.apply {
            config = runCatching { ConfigStore.read() }.getOrElse { YAMFConfig() }
            if (Build.VERSION.SDK_INT >= API_37) config.windowMode = 0
            applyConfigToViews()

            btnResetConfig.setOnClickListener {
                MaterialAlertDialogBuilder(this@SettingActivity)
                    .setTitle(R.string.reset_config_title)
                    .setMessage(R.string.reset_config_message)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.reset) { _, _ ->
                        val defaults = YAMFConfig().also {
                            if (Build.VERSION.SDK_INT >= API_37) it.windowMode = 0
                        }
                        GestureTuning.upPercent = null
                        GestureTuning.sidePercent = null
                        config = defaults
                        YAMFManagerProxy.updateConfig(gson.toJson(defaults))
                        applyConfigToViews()
                        pushLauncherConfig()
                        notifySidebarLive()
                    }
                    .show()
            }
            btnFlags.setOnClickListener {
                val checks = BooleanArray(flags.size) { i -> config.flags and (1 shl i) != 0 }
                MaterialAlertDialogBuilder(this@SettingActivity)
                    .setTitle(R.string.flags)
                    .setMultiChoiceItems(flags.toTypedArray(), checks) { _, i, c ->
                        checks[i] = c
                    }
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val newFlags = checks.foldIndexed(0) { i, f, b -> if (b) f or (1 shl i) else f }
                        config.flags = newFlags
                        btnFlags.text = newFlags.toString()
                        ConfigStore.update { it.flags = newFlags }
                    }
                    .setNeutralButton("about") { _, _ ->
                        startActivity(Intent(Intent.ACTION_VIEW).apply {
                            data = "https://cs.android.com/android/platform/superproject/+/master:frameworks/base/core/java/android/hardware/display/DisplayManager.java".toUri()
                        })
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            btnWindowsfy.setOnClickListener {
                PopupMenu(this@SettingActivity, btnWindowsfy).apply {
                    listOf("Move Task", "Start Activity", "Hybrid").forEachIndexed { index, i ->
                        menu.add(i).setOnMenuItemClickListener {
                            btnWindowsfy.text = i
                            config.windowfy = index
                            ConfigStore.update { it.windowfy = index }
                            true
                        }
                    }
                }.show()
            }
            btnSurface.setOnClickListener {
                PopupMenu(this@SettingActivity, btnSurface).apply {
                    listOf("Surface View", "Texture View").forEachIndexed { index, i ->
                        menu.add(i).setOnMenuItemClickListener {
                            btnSurface.text = i
                            config.surfaceView = index
                            ConfigStore.update { it.surfaceView = index }
                            true
                        }
                    }
                }.show()
            }

            if (Build.VERSION.SDK_INT >= API_37) {
                btnWindowMode.isEnabled = false
                btnWindowMode.alpha = 0.65f
                config.windowMode = 0
            } else {
                btnWindowMode.setOnClickListener {
                    PopupMenu(this@SettingActivity, btnWindowMode).apply {
                        val modes = listOf(getString(R.string.window_mode_vd), getString(R.string.window_mode_freeform))
                        modes.forEachIndexed { index, i ->
                            menu.add(i).setOnMenuItemClickListener {
                                btnWindowMode.text = i
                                // This one was only changing the button label,
                                // so the choice never reached the config.
                                config.windowMode = index
                                ConfigStore.update { it.windowMode = index }
                                true
                            }
                        }
                    }.show()
                }
            }

            sliderRounded.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) {}
                override fun onStopTrackingTouch(slider: Slider) {
                    tvRoundedValue.text = "${slider.value.toInt()}"
                    ConfigStore.update { it.windowRoundedCorner = slider.value.toInt() }
                }
            })

            sliderGestureUp.addOnChangeListener { _, value, fromUser ->
                if (!fromUser) return@addOnChangeListener
                tvGestureUpValue.text = "${value.toInt()}%"
                GestureTuning.upPercent = value.toInt()
            }
            sliderGestureUp.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) {}
                override fun onStopTrackingTouch(slider: Slider) {
                    val value = slider.value.toInt()
                    tvGestureUpValue.text = "$value%"
                    GestureTuning.upPercent = null
                    ConfigStore.update { it.gestureUpPercent = value }
                    pushLauncherConfig()
                }
            })

            sliderGestureSide.addOnChangeListener { _, value, fromUser ->
                if (!fromUser) return@addOnChangeListener
                tvGestureSideValue.text = "${value.toInt()}%"
                GestureTuning.sidePercent = value.toInt()
            }
            sliderGestureSide.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) {}
                override fun onStopTrackingTouch(slider: Slider) {
                    val value = slider.value.toInt()
                    tvGestureSideValue.text = "$value%"
                    GestureTuning.sidePercent = null
                    ConfigStore.update { it.gestureSidePercent = value }
                    pushLauncherConfig()
                }
            })

            sliderAnimationSpeed.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) {}
                override fun onStopTrackingTouch(slider: Slider) {
                    tvAnimationSpeedValue.text = if (slider.value == 5100f) getString(R.string.default_speed) else "${slider.value.toInt()}"
                    ConfigStore.update { it.animationSpeed = slider.value }
                }
            })
        }
    }

    private fun applyConfigToViews() {
        binding?.apply {
            isApplyingConfig = true
            try {
                if (Build.VERSION.SDK_INT >= API_37) config.windowMode = 0
                etReduceDPI.setText(config.reduceDPI.toString())
                btnFlags.text = config.flags.toString()
                sColoerd.isChecked = config.coloredController
                sShowIMEinWindow.isChecked = config.showImeInWindow
                etSizeH.setText(config.defaultWindowHeight.toString())
                etSizeW.setText(config.defaultWindowWidth.toString())
                sHookLauncherHookRecents.isChecked = config.hookLauncher.hookRecents
                sHookLauncherHookTaskbar.isChecked = config.hookLauncher.hookTaskbar
                sHookLauncherHookPopup.isChecked = config.hookLauncher.hookPopup
                sHookLauncherHookTransientTaskbar.isChecked =
                    config.hookLauncher.hookTransientTaskbar
                sForcePreventRelaunch.isChecked = config.forcePreventRelaunch

                val rounded = config.windowRoundedCorner.coerceIn(0, 50)
                sliderRounded.value = rounded.toFloat()
                tvRoundedValue.text = "$rounded"
                val animationSpeed = ((config.animationSpeed.coerceIn(0f, 5100f) / 100f)
                    .roundToInt() * 100).coerceIn(0, 5100)
                sliderAnimationSpeed.value = animationSpeed.toFloat()
                tvAnimationSpeedValue.text = if (animationSpeed == 5100) {
                    getString(R.string.default_speed)
                } else {
                    "$animationSpeed"
                }
                btnPositionCorners.text = cornerLabel(config.dropCorner)
                btnPositionCorners.setOnClickListener {
                    val labels = listOf(
                        getString(R.string.corner_top_right),
                        getString(R.string.corner_top_left),
                        getString(R.string.corner_bottom_right),
                        getString(R.string.corner_bottom_left)
                    )
                    PopupMenu(this@SettingActivity, btnPositionCorners).apply {
                        labels.forEachIndexed { index, label ->
                            menu.add(label).setOnMenuItemClickListener {
                                btnPositionCorners.text = label
                                config.dropCorner = index
                                ConfigStore.update { it.dropCorner = index }
                                pushLauncherConfig()
                                true
                            }
                        }
                    }.show()
                }

                val gestureUp = config.gestureUpPercent.coerceIn(5, 50)
                sliderGestureUp.value = gestureUp.toFloat()
                tvGestureUpValue.text = "$gestureUp%"
                val gestureSide = config.gestureSidePercent.coerceIn(10, 100)
                sliderGestureSide.value = gestureSide.toFloat()
                tvGestureSideValue.text = "$gestureSide%"
                btnSurface.text = when (config.surfaceView) {
                    0 -> "Surface View"
                    1 -> "Texture View"
                    else -> "Unavailable"
                }
                btnWindowMode.text = if (Build.VERSION.SDK_INT >= API_37) {
                    "${getString(R.string.window_mode_vd)} (API 37 Safe)"
                } else {
                    when (config.windowMode) {
                        0 -> getString(R.string.window_mode_vd)
                        1 -> getString(R.string.window_mode_freeform)
                        else -> "Unavailable"
                    }
                }
                btnWindowsfy.text = when (config.windowfy) {
                    0 -> "Move Task"
                    1 -> "Start Activity"
                    2 -> "Hybrid"
                    else -> "Unavailable"
                }
                btnSidebarOpenMode.text = when (config.sidebarOpenMode) {
                    1 -> getString(R.string.sidebar_open_swipe)
                    else -> getString(R.string.sidebar_open_tap)
                }
                btnSidebarOpenMode.setOnClickListener {
                    PopupMenu(this@SettingActivity, btnSidebarOpenMode).apply {
                        val modes = listOf(
                            getString(R.string.sidebar_open_tap),
                            getString(R.string.sidebar_open_swipe)
                        )
                        modes.forEachIndexed { index, label ->
                            menu.add(label).setOnMenuItemClickListener {
                                btnSidebarOpenMode.text = label
                                config.sidebarOpenMode = index
                                ConfigStore.update { it.sidebarOpenMode = index }
                                notifySidebarLive()
                                true
                            }
                        }
                    }.show()
                }

                val focusSaver = View.OnFocusChangeListener { _, hasFocus ->
                    if (!hasFocus && !isApplyingConfig) saveTextFields()
                }
                etReduceDPI.setOnFocusChangeListener(focusSaver)
                etSizeH.setOnFocusChangeListener(focusSaver)
                etSizeW.setOnFocusChangeListener(focusSaver)

                // These switches used to be saved only in onDestroy() and the
                // launcher was never notified, so enabling a hook did nothing until
                // the next reboot. Save and push the config on every change.
                sHookLauncherHookRecents.setOnCheckedChangeListener { _, checked ->
                    if (isApplyingConfig) return@setOnCheckedChangeListener
                    config.hookLauncher.hookRecents = checked
                    ConfigStore.update { it.hookLauncher.hookRecents = checked }
                    pushLauncherConfig()
                }
                sHookLauncherHookTaskbar.setOnCheckedChangeListener { _, checked ->
                    if (isApplyingConfig) return@setOnCheckedChangeListener
                    config.hookLauncher.hookTaskbar = checked
                    ConfigStore.update { it.hookLauncher.hookTaskbar = checked }
                    pushLauncherConfig()
                }
                sHookLauncherHookPopup.setOnCheckedChangeListener { _, checked ->
                    if (isApplyingConfig) return@setOnCheckedChangeListener
                    config.hookLauncher.hookPopup = checked
                    ConfigStore.update { it.hookLauncher.hookPopup = checked }
                    pushLauncherConfig()
                }
                sHookLauncherHookTransientTaskbar.setOnCheckedChangeListener { _, checked ->
                    if (isApplyingConfig) return@setOnCheckedChangeListener
                    config.hookLauncher.hookTransientTaskbar = checked
                    ConfigStore.update { it.hookLauncher.hookTransientTaskbar = checked }
                    pushLauncherConfig()
                }
                sColoerd.setOnCheckedChangeListener { _, checked ->
                    if (isApplyingConfig) return@setOnCheckedChangeListener
                    config.coloredController = checked
                    ConfigStore.update { it.coloredController = checked }
                }
                sShowIMEinWindow.setOnCheckedChangeListener { _, checked ->
                    if (isApplyingConfig) return@setOnCheckedChangeListener
                    config.showImeInWindow = checked
                    ConfigStore.update { it.showImeInWindow = checked }
                }
                sForcePreventRelaunch.setOnCheckedChangeListener { _, checked ->
                    if (isApplyingConfig) return@setOnCheckedChangeListener
                    config.forcePreventRelaunch = checked
                    ConfigStore.update { it.forcePreventRelaunch = checked }
                }
            } finally {
                isApplyingConfig = false
            }
        }
    }

    private fun saveTextFields() {
        binding?.apply {
            ConfigStore.update { live ->
                live.reduceDPI = etReduceDPI.text.toString().toIntOrNull() ?: live.reduceDPI
                live.defaultWindowHeight =
                    etSizeH.text.toString().toIntOrNull() ?: live.defaultWindowHeight
                live.defaultWindowWidth =
                    etSizeW.text.toString().toIntOrNull() ?: live.defaultWindowWidth
            }
        }
    }

    private fun notifySidebarLive() {
        val live = ConfigStore.read()
        if (!live.enableSidebar) return
        val intent = Intent(this, SidebarService::class.java)
            .setAction(SidebarService.ACTION_APPLY_CONFIG)
            .putExtra(SidebarService.EXTRA_WIDTH, live.sidebarWidth)
            .putExtra(SidebarService.EXTRA_TRANSPARENCY, live.sidebarTransparency)
            .putExtra(SidebarService.EXTRA_BAR_HEIGHT, live.sidebarBarHeight)
            .putExtra(SidebarService.EXTRA_OPEN_MODE, live.sidebarOpenMode)
        runCatching { startService(intent) }
    }

    private fun cornerLabel(corner: Int): String = getString(
        when (corner) {
            1 -> R.string.corner_top_left
            2 -> R.string.corner_bottom_right
            3 -> R.string.corner_bottom_left
            else -> R.string.corner_top_right
        }
    )

    override fun onDestroy() {
        super.onDestroy()
        if (binding != null && !isApplyingConfig) saveTextFields()
        // Keep the launcher in sync with whatever was saved when leaving.
        pushLauncherConfig()
    }
}
