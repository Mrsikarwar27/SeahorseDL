package com.seahorsedl.app.di

import android.content.Context
import androidx.room.Room
import com.seahorsedl.app.data.db.DownloadTaskDao
import com.seahorsedl.app.data.db.HistoryDao
import com.seahorsedl.app.data.db.SeahorseDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): SeahorseDatabase =
        Room.databaseBuilder(context, SeahorseDatabase::class.java, SeahorseDatabase.NAME)
            .addMigrations(
                SeahorseDatabase.MIGRATION_1_2,
                SeahorseDatabase.MIGRATION_2_3,
                SeahorseDatabase.MIGRATION_3_4
            )
            .build()

    @Provides
    fun provideDownloadTaskDao(database: SeahorseDatabase): DownloadTaskDao =
        database.downloadTaskDao()

    @Provides
    fun provideHistoryDao(database: SeahorseDatabase): HistoryDao =
        database.historyDao()
}
