package com.localmind.app.di

import com.localmind.app.search.SearchModel
import com.localmind.data.search.MeaningSearch
import kotlinx.coroutines.flow.first
import com.localmind.data.settings.SettingsRepository
import android.content.Context
import com.localmind.app.remote.RemoteEngine
import com.localmind.data.SecretStore
import com.localmind.engine.Engine
import com.localmind.engine.litert.LiteRtEngine
import com.localmind.engine.llamacpp.LlamaEngine
import com.localmind.skills.SkillRunner
import com.localmind.skills.SkillStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** For work that goes on when the screen that started it is gone. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AppScope

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    @AppScope
    fun appScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Provides
    @Singleton
    fun engines(@ApplicationContext context: Context, secrets: SecretStore, settings: SettingsRepository): List<@JvmSuppressWildcards Engine> = 
        listOf(LlamaEngine(context), LiteRtEngine(context), RemoteEngine(secrets) { settings.options.first().privacy })

    @Provides
    fun meaningSearch(model: SearchModel): MeaningSearch = model

    @Provides
    @Singleton
    fun skillStore(@ApplicationContext context: Context) = SkillStore(context)

    @Provides
    @Singleton
    fun skillRunner(@ApplicationContext context: Context, store: SkillStore) = SkillRunner(context, store)
}
