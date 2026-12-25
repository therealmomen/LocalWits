package com.localmind.data.di

import com.localmind.data.agent.ReminderDao
import com.localmind.data.MIGRATION_12_13
import com.localmind.data.memory.FactDao
import com.localmind.data.MIGRATION_11_12
import com.localmind.data.model.UsageDao
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import com.localmind.data.LocalMindDatabase
import com.localmind.data.WordLists
import com.localmind.data.MIGRATION_1_2
import com.localmind.data.MIGRATION_2_3
import com.localmind.data.MIGRATION_3_4
import com.localmind.data.MIGRATION_4_5
import com.localmind.data.MIGRATION_5_6
import com.localmind.data.MIGRATION_6_7
import com.localmind.data.MIGRATION_7_8
import com.localmind.data.MIGRATION_8_9
import com.localmind.data.MIGRATION_9_10
import com.localmind.data.MIGRATION_10_11
import com.localmind.data.agent.GoalDao
import com.localmind.data.chat.ChatDao
import com.localmind.data.model.BenchmarkDao
import com.localmind.data.model.DownloadDao
import com.localmind.data.model.ModelDao
import com.localmind.data.search.SearchDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal object DataModule {

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): LocalMindDatabase =
        Room.databaseBuilder(context, LocalMindDatabase::class.java, "localmind.db")
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13)
            .addCallback(WordLists)
            .build()

    @Provides
    fun chatDao(database: LocalMindDatabase): ChatDao = database.chatDao()

    @Provides
    fun modelDao(database: LocalMindDatabase): ModelDao = database.modelDao()

    @Provides
    fun benchmarkDao(database: LocalMindDatabase): BenchmarkDao = database.benchmarkDao()

    @Provides
    fun searchDao(database: LocalMindDatabase): SearchDao = database.searchDao()

    @Provides
    fun goalDao(database: LocalMindDatabase): GoalDao = database.goalDao()

    @Provides
    fun reminderDao(database: LocalMindDatabase): ReminderDao = database.reminderDao()

    @Provides
    fun factDao(database: LocalMindDatabase): FactDao = database.factDao()

    @Provides
    fun usageDao(database: LocalMindDatabase): UsageDao = database.usageDao()

    @Provides
    fun downloadDao(database: LocalMindDatabase): DownloadDao = database.downloadDao()

    @Provides
    @Singleton
    fun settingsStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            produceFile = { context.preferencesDataStoreFile("settings") },
        )
}
