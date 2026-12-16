package com.buildsession.betterYAMF.manager.core.data.source.local.room.entity

import android.content.pm.ActivityInfo
import androidx.room.Entity

@Entity(
    tableName = "sidebarApp",
    primaryKeys = ["packageName", "className", "userId"]
)
data class AppInfoEntity(
    val packageName: String,
    val className: String,
    val userId: Int,
    val userName: String,
    val activityInfo: ActivityInfo
)
