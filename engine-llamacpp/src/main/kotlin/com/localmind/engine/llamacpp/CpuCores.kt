package com.localmind.engine.llamacpp

import java.io.File

/**
 * How many threads to use when the user did not choose. All threads wait for the slowest one, so the small
 * power-saving cores of a phone would only hold the fast ones back.
 */
internal fun defaultThreads(maxFrequencies: List<Long>): Int {
    val slowest = maxFrequencies.minOrNull() ?: return 4
    val fast = maxFrequencies.count { it > slowest }
    return (if (fast == 0) maxFrequencies.size / 2 else fast).coerceIn(2, 6)
}

internal fun readMaxFrequencies(): List<Long> =
    (0 until Runtime.getRuntime().availableProcessors()).mapNotNull { cpu ->
        runCatching {
            File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq").readText().trim().toLong()
        }.getOrNull()
    }
