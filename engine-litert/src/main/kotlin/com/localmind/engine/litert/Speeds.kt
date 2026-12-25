package com.localmind.engine.litert

import java.io.File

/** Tokens per second. */
internal data class Speed(val read: Double, val write: Double) {
    /** For a question with some context and an answer of usual length. */
    val replySeconds get() = 400 / read + 150 / write

    /** Fast enough that nobody has to look for something better. */
    val isGood get() = read >= 60 && write >= 5
}

/** How fast a model is on this phone; null where it was not measured, or did not finish in time. */
internal data class Speeds(val gpu: Speed, val cpu: Speed?) {
    /** The graphics processor also leaves the other one to the apps, so the CPU has to be clearly faster. */
    val cpuIsBetter get() = cpu != null && cpu.replySeconds < 0.8 * gpu.replySeconds

    fun write(file: File, modelBytes: Long) =
        file.writeText(listOfNotNull(VERSION, modelBytes, gpu.read, gpu.write, cpu?.read, cpu?.write).joinToString(" "))

    companion object {
        private const val VERSION = 1

        /** Null when it has to be measured. */
        fun read(file: File, modelBytes: Long): Speeds? {
            val parts = (if (file.exists()) file.readText() else return null).trim().split(' ')
            val numbers = parts.map { it.toDoubleOrNull() ?: return null }
            if (numbers.size != 4 && numbers.size != 6) return null
            if (parts[0] != "$VERSION" || parts[1] != "$modelBytes" || numbers.any { it <= 0 }) return null
            return Speeds(Speed(numbers[2], numbers[3]), if (numbers.size == 6) Speed(numbers[4], numbers[5]) else null)
        }
    }
}
