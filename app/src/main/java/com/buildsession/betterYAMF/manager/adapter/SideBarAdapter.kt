package com.buildsession.betterYAMF.manager.adapter

import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.PorterDuff
import android.graphics.drawable.Drawable
import android.util.Log
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.wear.widget.RoundedDrawable
import com.buildsession.betterYAMF.R
import com.buildsession.betterYAMF.common.model.AppInfo
import com.buildsession.betterYAMF.databinding.SidebarItemviewBinding
import com.buildsession.betterYAMF.manager.services.YAMFManagerProxy
import com.buildsession.betterYAMF.xposed.IAppIconCallback
import com.buildsession.betterYAMF.xposed.IAppListCallback
import com.buildsession.betterYAMF.xposed.utils.componentName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SideBarAdapter (
    private val onClick: (AppInfo) -> Unit,
    private val sideBarApp: ArrayList<AppInfo>,
    private val onLongClick: (AppInfo) -> Unit
) : RecyclerView.Adapter<SideBarAdapter.ViewHolder>() {

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun dispose() {
        ioScope.cancel()
    }

    fun setData(items: List<AppInfo>?) {
        sideBarApp.apply {
            clear()
            items?.let { addAll(it) }
        }
    }

    override fun onCreateViewHolder(
        parent: ViewGroup,
        viewType: Int
    ): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.sidebar_itemview, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) = holder.bind(sideBarApp[position])

    override fun getItemCount(): Int = sideBarApp.size

    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)
        holder.recycle()
    }

    inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView){
        private val binding = SidebarItemviewBinding.bind(itemView)
        private var currentApp: AppInfo? = null
        private var iconJob: Job? = null

        fun bind(appInfo: AppInfo) {
            currentApp = appInfo
            iconJob?.cancel()
            binding.apply {
                ivAppIcon.setImageDrawable(null)
                ivAppIcon.setOnClickListener {
                    onClick(appInfo)
                }
                ivAppIcon.setOnLongClickListener {
                    onLongClick(appInfo)
                    true
                }

                if (appInfo.userId == 0) {
                    mcvWorkIconBg.visibility = View.INVISIBLE
                } else {
                    mcvWorkIconBg.visibility = View.VISIBLE
                }
            }
            val appContext = binding.root.context.applicationContext
            iconJob = ioScope.launch {
                val iconDrawable = try {
                    appContext.packageManager.getActivityIcon(appInfo.activityInfo.componentName)
                } catch (e: PackageManager.NameNotFoundException) {
                    ContextCompat.getDrawable(appContext, R.drawable.work_icon)
                }
                withContext(Dispatchers.Main) {
                    if (currentApp === appInfo) {
                        binding.ivAppIcon.setImageDrawable(iconDrawable)
                    }
                }
            }
        }

        fun recycle() {
            currentApp = null
            iconJob?.cancel()
            iconJob = null
        }

        fun parseComponentInfo(componentInfo: String): Pair<String, String>? {
            val regex = Regex("ComponentInfo\\{(.+?)/(.+?)\\}")
            val match = regex.find(componentInfo)
            return match?.let {
                val (packageName, className) = it.destructured
                packageName to className
            }
        }
    }
}
