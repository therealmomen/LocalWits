package com.localmind.app.goal

import java.time.LocalDateTime
import java.time.Duration
import com.localmind.skills.Skill
import kotlinx.coroutines.flow.first
import com.localmind.data.settings.SettingsRepository
import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.localmind.data.agent.Goal
import com.localmind.data.agent.GoalDao
import com.localmind.data.agent.GoalState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** The goals of the user, and when each has its turn. [GoalRunner] works on them. */
@Singleton
class Goals @Inject constructor(@param:ApplicationContext private val context: Context, private val dao: GoalDao, private val settings: SettingsRepository) {
    val all: Flow<List<Goal>> = dao.observeAll()

    suspend fun add(objective: String, repeatMinutes: Long?, startInMinutes: Long = 0, cloud: Boolean? = null, plan: List<String> = emptyList()) {
        val now = System.currentTimeMillis()
        dao.insert(Goal(objective = objective.trim(), repeatMinutes = repeatMinutes?.coerceAtLeast(LEAST_MINUTES), nextRunAt = now + startInMinutes * 60_000, createdAt = now, cloud = cloud ?: settings.options.first().asksService, plan = plan.joinToString("\n") { it.replace("\n", " ") }.ifEmpty { null }))
        schedule()
    }

    /** Starts a skill that is a workflow. */
    suspend fun add(skill: Skill, input: String) {
        val wait = skill.at?.let { at ->
            val (hour, minute) = at.split(':').map(String::toInt)
            val now = LocalDateTime.now()
            val next = now.toLocalDate().atTime(hour, minute).let { if (it.isAfter(now)) it else it.plusDays(1) }
            Duration.between(now, next).toMinutes() + 1
        } ?: 0
        // What it is about comes first, because lists only show the beginning.
        add(if (input.isBlank()) skill.description else "${skill.name}: ${input.trim()}\n${skill.description}", skill.repeatMinutes, wait, plan = skill.steps(input.trim()))
    }

    suspend fun pause(id: Long) = change(id) { it.copy(state = GoalState.PAUSED) }

    /** Goes on with what is left of the plan, or begins again when nothing is. */
    suspend fun runNow(id: Long) {
        change(id) { goal ->
            val over = goal.state == GoalState.DONE || goal.state == GoalState.FAILED
            goal.copy(state = GoalState.WAITING, question = null, nextRunAt = System.currentTimeMillis(), steps = if (over) emptyList() else goal.steps)
        }
        schedule()
    }

    suspend fun answer(id: Long, text: String) {
        change(id) { it.copy(notes = (it.notes + "\n- ${it.question.orEmpty()} → ${text.trim()}").trim()) }
        runNow(id)
    }

    suspend fun delete(id: Long) = dao.delete(id)

    private suspend fun change(id: Long, change: (Goal) -> Goal) {
        dao.byId(id)?.let { dao.update(change(it)) }
    }

    /** Has Android wake the app when the next goal has its turn. */
    suspend fun schedule() {
        val next = dao.next() ?: return
        val request = OneTimeWorkRequestBuilder<GoalWorker>()
            .setInitialDelay((next.nextRunAt - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("goals", ExistingWorkPolicy.REPLACE, request)
    }

    private companion object {
        const val LEAST_MINUTES = 15L
    }
}
