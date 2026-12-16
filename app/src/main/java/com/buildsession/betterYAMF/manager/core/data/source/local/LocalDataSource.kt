package com.buildsession.betterYAMF.manager.core.data.source.local

import com.buildsession.betterYAMF.manager.core.data.source.local.room.dao.AppInfoDao
import com.buildsession.betterYAMF.manager.core.data.source.local.room.entity.AppInfoEntity
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LocalDataSource @Inject constructor(
    private val appInfoDao: AppInfoDao
) {
    fun insertAppInfo(appInfo: AppInfoEntity): Boolean =
        appInfoDao.insertWithLimit(appInfo, MAX_FAVORITES)

    fun getAllAppInfo(): List<AppInfoEntity> =
        appInfoDao.getAppInfoList()

    fun observeAppInfoList(): Flow<List<AppInfoEntity>> =
        appInfoDao.observeAppInfoList()

    fun deleteAppInfo(appInfoEntity: AppInfoEntity) =
        appInfoDao.deleteAppInfo(appInfoEntity)

    companion object {
        const val MAX_FAVORITES = 10
    }
}
