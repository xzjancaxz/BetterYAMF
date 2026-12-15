package com.buildsession.betterYAMF.manager.services

import android.content.Intent
import android.service.quicksettings.TileService
import com.buildsession.betterYAMF.manager.applist.AppListWindow

class QSNewWindowService : TileService() {
    override fun onClick() {
        super.onClick()
        YAMFManagerProxy.collapseStatusBarPanel()
        startService(Intent(this, AppListWindow::class.java))
    }
}
