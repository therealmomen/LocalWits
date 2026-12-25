package com.localmind.app.goal

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.localmind.app.model.ModelService
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException

/** Wakes the app for its goals. Android may end this after ten minutes; then the work goes on later, from the last finished step. */
class GoalWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Parts {
        fun runner(): GoalRunner
    }

    override suspend fun doWork(): Result {
        val runner = EntryPointAccessors.fromApplication(applicationContext, Parts::class.java).runner()
        try {
            runner.start().join()
        } catch (e: CancellationException) {
            // The service with the loaded model may stay. Without it, Android can end the app at any time.
            if (!ModelService.running) runner.interrupt()
            throw e
        }
        return Result.success()
    }
}
