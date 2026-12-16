package com.buildsession.betterYAMF.manager.di

import android.content.Context
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.buildsession.betterYAMF.manager.core.data.source.local.room.ReyamfDatabase
import com.buildsession.betterYAMF.manager.core.data.source.local.room.dao.AppInfoDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
class DatabaseModule {
    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): ReyamfDatabase {
        return Room.databaseBuilder(
            context,
            ReyamfDatabase::class.java,
            "reyamf.db"
        )
            .addMigrations(MIGRATION_4_5)
            .build()
    }

    @Provides
    @Singleton
    fun provideAppInfoDao(database: ReyamfDatabase): AppInfoDao = database.appInfoDao()

    companion object {
        /**
         * v4 used the whole parceled ActivityInfo as primary key. v5 uses the
         * stable package/class/user identity and keeps the original ActivityInfo
         * payload so favorites keep launching exactly as before. No row is
         * dropped: unreadable legacy rows are copied to a backup table.
         */
        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `sidebarApp_new` (" +
                        "`packageName` TEXT NOT NULL, " +
                        "`className` TEXT NOT NULL, " +
                        "`userId` INTEGER NOT NULL, " +
                        "`userName` TEXT NOT NULL, " +
                        "`activityInfo` TEXT NOT NULL, " +
                        "PRIMARY KEY(`packageName`, `className`, `userId`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `sidebarApp_legacy_backup` (" +
                        "`activityInfo` TEXT NOT NULL, " +
                        "`userId` INTEGER NOT NULL, " +
                        "`userName` TEXT NOT NULL)"
                )
                val cursor = db.query("SELECT activityInfo, userId, userName FROM sidebarApp")
                try {
                    while (cursor.moveToNext()) {
                        val encoded = cursor.getString(0)
                        val userId = cursor.getInt(1)
                        val userName = cursor.getString(2) ?: ""
                        val info = runCatching {
                            decodeActivityInfo(encoded)
                        }.getOrNull()
                        if (info == null || info.packageName.isNullOrBlank() ||
                            info.name.isNullOrBlank()
                        ) {
                            db.execSQL(
                                "INSERT OR IGNORE INTO `sidebarApp_legacy_backup` " +
                                    "(activityInfo, userId, userName) VALUES (?, ?, ?)",
                                arrayOf<Any>(encoded, userId, userName)
                            )
                        } else {
                            db.execSQL(
                                "INSERT OR REPLACE INTO `sidebarApp_new` " +
                                    "(packageName, className, userId, userName, activityInfo) " +
                                    "VALUES (?, ?, ?, ?, ?)",
                                arrayOf<Any>(info.packageName, info.name, userId, userName, encoded)
                            )
                        }
                    }
                } finally {
                    cursor.close()
                }
                db.execSQL("DROP TABLE `sidebarApp`")
                db.execSQL("ALTER TABLE `sidebarApp_new` RENAME TO `sidebarApp`")
            }
        }

        private fun decodeActivityInfo(encoded: String): android.content.pm.ActivityInfo {
            val bytes = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
            val parcel = android.os.Parcel.obtain()
            try {
                parcel.unmarshall(bytes, 0, bytes.size)
                parcel.setDataPosition(0)
                return android.content.pm.ActivityInfo.CREATOR.createFromParcel(parcel)
            } finally {
                parcel.recycle()
            }
        }
    }
}
