package com.buildsession.betterYAMF.manager.core.repository

import com.buildsession.betterYAMF.common.model.AppInfo
import com.buildsession.betterYAMF.manager.core.data.source.local.LocalDataSource
import com.buildsession.betterYAMF.manager.core.domain.repository.IReyamfRepository
import com.buildsession.betterYAMF.manager.utils.DataMapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import javax.inject.Inject

class ReyamfRepository @Inject constructor(
    private val localDataSource: LocalDataSource
) : IReyamfRepository {
    override fun insertAppInfo(appInfo: AppInfo) {
        // Callers run this off the main thread; keeping it synchronous lets
        // them refresh the sidebar list immediately after the row is written.
        localDataSource.insertAppInfo(DataMapper.appInfoToEntity(appInfo))
    }

    override fun getAppInfoList(): Flow<List<AppInfo>> =
        flow {
            emit(
                localDataSource.getAllAppInfo().map {
                    DataMapper.appInfoEntityToModel(it)
                }
            )
        }.flowOn(Dispatchers.IO)

    override fun deleteAppInfo(appInfo: AppInfo) {
        localDataSource.deleteAppInfo(DataMapper.appInfoToEntity(appInfo))
    }
}
