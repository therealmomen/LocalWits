package com.localmind.engine

import kotlin.math.abs

/** How long a model may think before it answers, from the shortest to the longest. */
enum class ThinkingLevel {
    OFF,
    MINIMAL,
    LOW,
    MEDIUM,
    HIGH,

    /** As long as the model wants, or the highest effort it knows. */
    MAX;

    /** The closest level that a model with only these [levels] can do. Null leaves the choice to the model. */
    fun nearestOf(levels: Collection<ThinkingLevel>): ThinkingLevel? = when {
        this in levels -> this
        this == OFF -> levels.minOrNull()
        // Someone who wants thoughts, however short, should not get none.
        else -> levels.filter { it != OFF }.sorted().minByOrNull { abs(it.ordinal - ordinal) }
    }
}
