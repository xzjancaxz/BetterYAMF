package com.buildsession.betterYAMF.manager.ui.main

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Menu
import android.widget.PopupMenu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import com.buildsession.betterYAMF.BuildConfig
import com.buildsession.betterYAMF.R
import com.buildsession.betterYAMF.common.getAttr
import com.buildsession.betterYAMF.common.ConfigStore
import com.buildsession.betterYAMF.common.pushLauncherConfig
import com.buildsession.betterYAMF.common.gson
import com.buildsession.betterYAMF.common.model.Config
import com.buildsession.betterYAMF.common.runMain
import com.buildsession.betterYAMF.databinding.ActivityMainBinding
import com.buildsession.betterYAMF.manager.applist.AppListWindow
import com.buildsession.betterYAMF.manager.services.YAMFManagerProxy
import com.buildsession.betterYAMF.manager.sidebar.Action
import com.buildsession.betterYAMF.manager.sidebar.SidebarMenuService
import com.buildsession.betterYAMF.manager.sidebar.SidebarService
import com.buildsession.betterYAMF.manager.ui.setting.SettingActivity
import com.buildsession.betterYAMF.manager.utils.TipUtil
import com.buildsession.betterYAMF.xposed.hook.HookLauncher
import com.buildsession.betterYAMF.xposed.IOpenCountListener

class MainActivity : AppCompatActivity() {

    private var _binding: ActivityMainBinding? = null
    private val binding get() = _binding
    lateinit var config: Config
    private var isApplyingConfig = false

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        // The Settings page usually returns RESULT_CANCELED even after the
        // user grants "Display over other apps"; check the real permission.
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(
                this,
                "Draw over other app permission not available. Closing the application",
                Toast.LENGTH_SHORT
            ).show()
            finish()
        }
    }

    companion object {
        const val TAG = "reYAMF_MainActivity"
    }

    private val openCountListener = object : IOpenCountListener.Stub() {
        override fun onUpdate(count: Int) {
            runMain {
                binding?.tvOpenCount?.text = count.toString()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        _binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding?.root)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }
        val typedValue = TypedValue()
        this@MainActivity.theme.resolveAttribute(android.R.attr.textColor, typedValue, true)
        binding?.toolbar?.overflowIcon?.setTint(typedValue.data)

        setSupportActionBar(binding?.toolbar)
        supportActionBar?.setDisplayShowTitleEnabled(false)

        initUi()

        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            runCatching { overlayPermissionLauncher.launch(intent) }.onFailure {
                Toast.makeText(
                    this,
                    "Draw over other app permission not available. Closing the application",
                    Toast.LENGTH_SHORT
                ).show()
                finish()
            }
        }
    }

    private fun initUi() {
        config = runCatching { ConfigStore.read() }.getOrElse { Config() }
        val buildTime = YAMFManagerProxy.buildTime
        when(buildTime) {
            0L -> {
                binding?.apply {
                    ivIcon.setImageResource(R.drawable.ic_error_outline_24)
                    tvActive.setText(R.string.not_activated)
                    tvVersion.visibility = View.GONE
                    val colorError = theme.getAttr(com.google.android.material.R.attr.colorError).data
                    val colorOnError = theme.getAttr(com.google.android.material.R.attr.colorOnError).data
                    mcvStatus.setCardBackgroundColor(colorError)
                    mcvStatus.outlineAmbientShadowColor = colorError
                    mcvStatus.outlineSpotShadowColor = colorError
                    tvActive.setTextColor(colorOnError)
                    tvVersion.setTextColor(colorOnError)
                    mcvInfo.visibility = View.GONE
                    mcvSideBar.visibility = View.GONE
                }
            }
            BuildConfig.BUILD_TIME -> {
                binding?.apply {
                    ivIcon.setImageResource(R.drawable.ic_round_check_circle_24)
                    tvActive.setText(R.string.activated)
                    tvVersion.text = buildString {
                        append(YAMFManagerProxy.versionName)
                        append(" (${YAMFManagerProxy.versionCode})")
                    }
                }
            }
            else -> {
                binding?.apply {
                    ivIcon.setImageResource(R.drawable.ic_warning_amber_24)
                    tvActive.setText(R.string.need_reboot)
                    tvVersion.text = buildString {
                        append("system: ${YAMFManagerProxy.versionName} (${YAMFManagerProxy.versionCode})\n")
                        append("module: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    }
                    mcvStatus.setCardBackgroundColor(MaterialColors.harmonizeWithPrimary(this@MainActivity, getColor(R.color.color_warning)))
                    mcvStatus.setOnClickListener {
                        MaterialAlertDialogBuilder(this@MainActivity)
                            .setTitle(R.string.need_reboot)
                            .setMessage(R.string.need_reboot_message)
                            .setPositiveButton(android.R.string.ok, null)
                            .show()
                    }
                }
            }
        }

        if (Build.VERSION.PREVIEW_SDK_INT != 0) {
            binding?.systemVersion?.text = buildString {
                append(Build.VERSION.CODENAME)
                append("Preview (API ${Build.VERSION.SDK_INT})")
            }
        } else {
            binding?.systemVersion?.text = buildString {
                append(Build.VERSION.RELEASE)
                append("(API ${Build.VERSION.SDK_INT})")
            }
        }
        binding?.tvBuildType?.text = BuildConfig.BUILD_TYPE

        binding?.apply {
            msSideBar.setOnCheckedChangeListener { _, isChecked ->
                if (isApplyingConfig) return@setOnCheckedChangeListener
                config.launchSideBarAtBoot = isChecked
                ConfigStore.update { it.launchSideBarAtBoot = isChecked }
            }
            msEnableSideBar.setOnCheckedChangeListener { _, isChecked ->
                if (isApplyingConfig) return@setOnCheckedChangeListener
                config.enableSidebar = isChecked
                innerClSidebar.visibility = if (isChecked) View.VISIBLE else View.GONE
                ConfigStore.update { it.enableSidebar = isChecked }

                // The switch owns the service now. Before it only saved the
                // value, so turning the sidebar off left the overlay running.
                if (isChecked) {
                    launchSidebar(Action.START.name)
                } else {
                    stopService(Intent(this@MainActivity, SidebarService::class.java))
                    stopService(Intent(this@MainActivity, SidebarMenuService::class.java))
                }
            }

            sliderTransparency.addOnChangeListener { _, value, fromUser ->
                if (fromUser) tvTransparencyValue.text = "${value.toInt()}"
            }
            sliderTransparency.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) {}
                override fun onStopTrackingTouch(slider: Slider) {
                    val value = slider.value.toInt()
                    tvTransparencyValue.text = "$value"
                    config.sidebarTransparency = value
                    ConfigStore.update { it.sidebarTransparency = value }
                    applySidebarConfigLive()
                }
            })

            sliderSidebarWidth.addOnChangeListener { _, value, fromUser ->
                if (fromUser) tvSidebarWidthValue.text = "${value.toInt()}"
            }
            sliderSidebarWidth.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) {}
                override fun onStopTrackingTouch(slider: Slider) {
                    val value = slider.value.toInt()
                    tvSidebarWidthValue.text = "$value"
                    config.sidebarWidth = value
                    ConfigStore.update { it.sidebarWidth = value }
                    applySidebarConfigLive()
                }
            })

            sliderSidebarHeight.addOnChangeListener { _, value, fromUser ->
                if (fromUser) tvSidebarHeightValue.text = "${value.toInt()}"
            }
            sliderSidebarHeight.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) {}
                override fun onStopTrackingTouch(slider: Slider) {
                    val value = slider.value.toInt()
                    tvSidebarHeightValue.text = "$value"
                    config.sidebarBarHeight = value
                    ConfigStore.update { it.sidebarBarHeight = value }
                    applySidebarConfigLive()
                }
            })

            renderSidebarConfig(config)
        }
    }

    private fun renderSidebarConfig(live: Config) {
        binding?.apply {
            isApplyingConfig = true
            try {
                msSideBar.isChecked = live.launchSideBarAtBoot
                msEnableSideBar.isChecked = live.enableSidebar
                innerClSidebar.visibility = if (live.enableSidebar) View.VISIBLE else View.GONE

                val transparency = live.sidebarTransparency.coerceIn(30, 100)
                sliderTransparency.value = transparency.toFloat()
                tvTransparencyValue.text = "$transparency"

                val width = live.sidebarWidth.coerceIn(2, 16)
                sliderSidebarWidth.value = width.toFloat()
                tvSidebarWidthValue.text = "$width"

                val barHeight = ((live.sidebarBarHeight.coerceIn(40, 200) / 5) * 5)
                    .coerceIn(40, 200)
                sliderSidebarHeight.value = barHeight.toFloat()
                tvSidebarHeightValue.text = "$barHeight"
            } finally {
                isApplyingConfig = false
            }
        }
    }

    /** Pushes the new slider values to the running bar instead of restarting it. */
    private fun applySidebarConfigLive() {
        // The sliders save through ConfigStore, so this screen's own copy is
        // stale; read the live values or the bar would get the previous ones.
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

    /** Pushes the current settings straight to the launcher process. */
    private fun notifyLauncher() = pushLauncherConfig()

    private fun launchSidebar(action: String) {
        startService(Intent(this, SidebarService::class.java))
    }

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when(item.itemId) {
            R.id.open_app_list -> {
                startService(Intent(this, AppListWindow::class.java))
                true
            }
            R.id.settings -> {
                startActivity(Intent(this, SettingActivity::class.java))
                true
            }
            R.id.github -> {
                startActivity(Intent(Intent.ACTION_VIEW).apply {
                    data = "https://github.com/xzjancaxz/BetterYAMF".toUri()
                })
                true
            }
            R.id.donate -> {
                startActivity(Intent(Intent.ACTION_VIEW).apply {
                    data = "https://linktr.ee/jxuanlie".toUri()
                })
                true
            }
            R.id.donate2 -> {
                startActivity(Intent(Intent.ACTION_VIEW).apply {
                    data = "https://duzhaokun123.github.io/donate.html".toUri()
                })
                true
            }
            else -> false
        }
    }

    override fun onResume() {
        super.onResume()
        // Register again so returning to the screen asks the service for the
        // current count even if an earlier callback was missed.
        YAMFManagerProxy.registerOpenCountListener(openCountListener)
        binding?.tvOpenCount?.text = YAMFManagerProxy.openWindowCount.toString()
        runCatching { ConfigStore.read() }.getOrNull()?.let { live ->
            config = live
            renderSidebarConfig(live)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        YAMFManagerProxy.unregisterOpenCountListener(openCountListener)
    }
}
