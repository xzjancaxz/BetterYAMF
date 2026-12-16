package com.buildsession.betterYAMF.manager.utils

import com.buildsession.betterYAMF.common.model.AppInfo
import com.buildsession.betterYAMF.manager.core.data.source.local.room.entity.AppInfoEntity

object DataMapper {
    fun appInfoToEntity(appInfo: AppInfo): AppInfoEntity =
        AppInfoEntity(
            packageName = appInfo.activityInfo.packageName,
            className = appInfo.activityInfo.name,
            userId = appInfo.userId,
            userName = appInfo.userName,
            activityInfo = appInfo.activityInfo
        )

    fun appInfoEntityToModel(appInfoEntity: AppInfoEntity): AppInfo =
        AppInfo(
            activityInfo = appInfoEntity.activityInfo,
            userId = appInfoEntity.userId,
            userName = appInfoEntity.userName
        )
}
