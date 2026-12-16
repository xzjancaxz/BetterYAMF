package com.buildsession.betterYAMF.manager.core.domain.repository

import com.buildsession.betterYAMF.common.model.AppInfo
import kotlinx.coroutines.flow.Flow

interface IReyamfRepository {
    /** Returns false when the 10-favorite limit is already reached. */
    fun insertAppInfo(appInfo: AppInfo): Boolean

    fun getAppInfoList(): Flow<List<AppInfo>>

    fun deleteAppInfo(appInfo: AppInfo)
}
