package com.localmind.app.model

import android.content.Context
import com.localmind.app.di.AppScope
import com.localmind.app.remote.isRemote
import com.localmind.data.model.InstalledModel
import com.localmind.data.model.UsageDao
import com.localmind.data.settings.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** One model on the phone and one of a service. They do not wait for each other. */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class Runners @Inject constructor(
    @ApplicationContext context: Context, @AppScope scope: CoroutineScope, library: ModelLibrary, private val settings: SettingsRepository, usage: UsageDao,
) {
    val local = ModelRunner(context, scope, library, settings, usage, cloud = false)
    val cloud = ModelRunner(context, scope, library, settings, usage, cloud = true)
    val all = listOf(local, cloud)

    /** The one that answers: that of the model which was chosen last. */
    val current: StateFlow<ModelRunner> = settings.options.map { of(it.asksService) }.stateIn(scope, SharingStarted.Eagerly, local)

    val currentModel: Flow<InstalledModel?> = current.flatMapLatest { it.currentModel }

    /** Like [current], also right after the start of the app. */
    suspend fun now(): ModelRunner = of(settings.options.first().asksService)

    fun of(cloud: Boolean) = if (cloud) this.cloud else local

    fun of(model: InstalledModel) = of(model.isRemote)

    /** Lets [model] answer from now on, and loads it if necessary. */
    suspend fun use(model: InstalledModel) {
        settings.changeOptions { it.copy(cloud = model.isRemote) }
        if (!isLoaded(model)) of(model).load(model)
    }

    /** Also while it is still loading. */
    fun isLoaded(model: InstalledModel): Boolean = when (val state = of(model).state.value) {
        is RunnerState.Loading -> state.model.id == model.id
        is RunnerState.Ready -> state.model.id == model.id
        else -> false
    }
}
