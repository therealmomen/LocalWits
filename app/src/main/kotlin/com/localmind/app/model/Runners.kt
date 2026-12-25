package com.localmind.app.model

import android.content.Context
import com.localmind.app.di.AppScope
import com.localmind.data.model.InstalledModel
import com.localmind.data.model.UsageDao
import com.localmind.data.settings.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow

/** The model that answers. */
@Singleton
class Runners @Inject constructor(
    @ApplicationContext context: Context, @AppScope scope: CoroutineScope, library: ModelLibrary, settings: SettingsRepository, usage: UsageDao,
) {
    val local = ModelRunner(context, scope, library, settings, usage)
    val all = listOf(local)

    val currentModel: Flow<InstalledModel?> = local.currentModel

    /** Lets [model] answer from now on, and loads it if necessary. */
    suspend fun use(model: InstalledModel) {
        if (!isLoaded(model)) local.load(model)
    }

    /** Also while it is still loading. */
    fun isLoaded(model: InstalledModel): Boolean = when (val state = local.state.value) {
        is RunnerState.Loading -> state.model.id == model.id
        is RunnerState.Ready -> state.model.id == model.id
        else -> false
    }
}
