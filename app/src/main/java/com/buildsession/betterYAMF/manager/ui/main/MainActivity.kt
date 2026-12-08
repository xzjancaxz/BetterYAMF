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
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.buildsession.betterYAMF.BuildConfig
import com.buildsession.betterYAMF.R
import com.buildsession.betterYAMF.common.getAttr
import com.buildsession.betterYAMF.common.ConfigStore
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
    private val CODE_DRAW_OVER_OTHER_APP_PERMISSION = 2084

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

        YAMFManagerProxy.registerOpenCountListener(openCountListener)
        initUi()

        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivityForResult(intent, CODE_DRAW_OVER_OTHER_APP_PERMISSION)
        } else {}
    }

    private fun initUi() {
        config = gson.fromJson(YAMFManagerProxy.configJson, Config::class.java)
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
                            .setPositiveButton(R.string.reboot) { _, _->
                                TipUtil.showTip(this@MainActivity, "do it yourself")
                            }
                            .show()
                    }
                    sliderTransparency.value = config.sidebarTransparency.toFloat()
                    tvTransparencyValue.text = "${config.sidebarTransparency}"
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
            msSideBar.isChecked = config.launchSideBarAtBoot
            msSideBar.setOnCheckedChangeListener { _, isChecked ->
                ConfigStore.update { it.launchSideBarAtBoot = isChecked }
            }

            if (config.enableSidebar) {
                innerClSidebar.visibility = View.VISIBLE
            } else {
                innerClSidebar.visibility = View.GONE
            }

            msEnableSideBar.isChecked = config.enableSidebar

            msEnableSideBar.setOnCheckedChangeListener { _, isChecked ->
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

            sliderTransparency.value = config.sidebarTransparency.toFloat()
            tvTransparencyValue.text = "${config.sidebarTransparency}"
            sliderTransparency.addOnChangeListener { _, value, fromUser ->
                if (!fromUser) return@addOnChangeListener
                tvTransparencyValue.text = "${value.toInt()}"
                ConfigStore.update { it.sidebarTransparency = value.toInt() }
                applySidebarConfigLive()
            }

            // Bottom corners are no longer offered; fall back to the top right.
            if (config.dropCorner > 1) {
                config.dropCorner = 0
                ConfigStore.update { it.dropCorner = 0 }
                notifyLauncher()
            }
            btnDropCorner.text = cornerLabel(config.dropCorner)
            btnDropCorner.setOnClickListener {
                // Only the top corners can be reached: during the gesture the
                // system drags the window upwards, so a bottom target is not a
                // place the finger can carry it to.
                val labels = listOf(
                    getString(R.string.corner_top_right),
                    getString(R.string.corner_top_left)
                )
                PopupMenu(this@MainActivity, btnDropCorner).apply {
                    labels.forEachIndexed { index, label ->
                        menu.add(label).setOnMenuItemClickListener {
                            btnDropCorner.text = label
                            ConfigStore.update { it.dropCorner = index }
                            // Tell the launcher directly. Asking the system
                            // service to relay it answered to this app instead,
                            // so the launcher kept its boot values.
                            notifyLauncher()
                            true
                        }
                    }
                }.show()
            }

            sliderSidebarWidth.value = config.sidebarWidth.toFloat()
            tvSidebarWidthValue.text = "${config.sidebarWidth}"
            sliderSidebarWidth.addOnChangeListener { _, value, fromUser ->
                if (!fromUser) return@addOnChangeListener
                tvSidebarWidthValue.text = "${value.toInt()}"
                ConfigStore.update { it.sidebarWidth = value.toInt() }
                applySidebarConfigLive()
            }
        }
    }

    /** Pushes the current settings straight to the launcher process. */
    private fun notifyLauncher() {
        val live = ConfigStore.read()
        val payload = Intent(HookLauncher.ACTION_RECEIVE_LAUNCHER_CONFIG).apply {
            putExtra(HookLauncher.EXTRA_HOOK_RECENT, live.hookLauncher.hookRecents)
            putExtra(HookLauncher.EXTRA_WINDOW_WIDTH, live.defaultWindowWidth)
            putExtra(HookLauncher.EXTRA_WINDOW_HEIGHT, live.defaultWindowHeight)
            putExtra(HookLauncher.EXTRA_HOOK_TASKBAR, live.hookLauncher.hookTaskbar)
            putExtra(HookLauncher.EXTRA_HOOK_POPUP, live.hookLauncher.hookPopup)
            putExtra(HookLauncher.EXTRA_HOOK_TRANSIENT_TASKBAR, live.hookLauncher.hookTransientTaskbar)
            putExtra(HookLauncher.EXTRA_DROP_CORNER, live.dropCorner)
        }
        LAUNCHER_PACKAGES.forEach { pkg ->
            runCatching { sendBroadcast(Intent(payload).apply { `package` = pkg }) }
        }
    }

    private fun cornerLabel(corner: Int): String = getString(
        when (corner) {
            1 -> R.string.corner_top_left
            2 -> R.string.corner_bottom_right
            3 -> R.string.corner_bottom_left
            else -> R.string.corner_top_right
        }
    )

    /** Pushes the new slider values to the running bar instead of restarting it. */
    private fun applySidebarConfigLive() {
        if (!config.enableSidebar) return
        val intent = Intent(this, SidebarService::class.java)
            .setAction(SidebarService.ACTION_APPLY_CONFIG)
            .putExtra(SidebarService.EXTRA_WIDTH, config.sidebarWidth)
            .putExtra(SidebarService.EXTRA_TRANSPARENCY, config.sidebarTransparency)
        runCatching { startService(intent) }
    }

    private val LAUNCHER_PACKAGES = listOf(
        "com.motorola.launcher3",
        "com.android.launcher3",
        "com.google.android.apps.nexuslauncher"
    )

    private fun launchSidebar(action: String) {
        startService(Intent(this, SidebarService::class.java))
    }

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when(item.itemId) {
            R.id.new_window -> {
                YAMFManagerProxy.createWindow()
                true
            }
            R.id.channel -> {
                startActivity(Intent(Intent.ACTION_VIEW).apply {
                    data = "https://t.me/+HjGegWE9jBM0N2Rl".toUri()
                })
                true
            }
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
                    data = "https://github.com/JuanArton/reYAMF".toUri()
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
            R.id.current_to_window -> {
                YAMFManagerProxy.currentToWindow()
                true
            }
            else -> false
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == CODE_DRAW_OVER_OTHER_APP_PERMISSION) {
            if (resultCode == RESULT_OK) {
                //startService(Intent(this, SidebarUserSpace::class.java))
            } else {
                Toast.makeText(
                    this,
                    "Draw over other app permission not available. Closing the application",
                    Toast.LENGTH_SHORT
                ).show()

                finish()
            }
        } else {
            super.onActivityResult(requestCode, resultCode, data)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        YAMFManagerProxy.unregisterOpenCountListener(openCountListener)
    }
}
