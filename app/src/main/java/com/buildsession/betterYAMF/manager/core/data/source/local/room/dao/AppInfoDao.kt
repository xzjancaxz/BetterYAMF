package com.buildsession.betterYAMF.manager.core.data.source.local.room.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.buildsession.betterYAMF.manager.core.data.source.local.room.entity.AppInfoEntity
import kotlinx.coroutines.flow.Flow

@Dao
abstract class AppInfoDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract fun insertAppInfo(appInfo: AppInfoEntity)

    @Query("SELECT * FROM sidebarApp")
    abstract fun getAppInfoList(): List<AppInfoEntity>

    @Query("SELECT * FROM sidebarApp")
    abstract fun observeAppInfoList(): Flow<List<AppInfoEntity>>

    @Delete
    abstract fun deleteAppInfo(appInfo: AppInfoEntity)

    @Query("SELECT COUNT(*) FROM sidebarApp")
    abstract fun countAppInfo(): Int

    @Query(
        "SELECT EXISTS(SELECT 1 FROM sidebarApp " +
            "WHERE packageName = :packageName AND className = :className AND userId = :userId)"
    )
    abstract fun exists(packageName: String, className: String, userId: Int): Boolean

    /**
     * Inserts or replaces one favorite while enforcing the global limit of 10
     * atomically, so quick double taps or the full app list cannot bypass it.
     */
    @Transaction
    open fun insertWithLimit(appInfo: AppInfoEntity, maxFavorites: Int): Boolean {
        if (exists(appInfo.packageName, appInfo.className, appInfo.userId)) {
            insertAppInfo(appInfo)
            return true
        }
        if (countAppInfo() >= maxFavorites) return false
        insertAppInfo(appInfo)
        return true
    }
}
