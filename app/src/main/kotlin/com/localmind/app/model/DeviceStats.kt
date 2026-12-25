package com.localmind.app.model

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

data class DeviceStats(
    val appMemory: Long,
    val freeMemory: Long,
    val totalMemory: Long,
    /** How many processor cores the app keeps busy, for example 3.8. */
    val busyCores: Float,
    val batteryPercent: Int,
    val batteryCelsius: Float,
    /** One of PowerManager.THERMAL_STATUS_*. */
    val thermalStatus: Int,
)

/** The temperature of the battery, the only one every phone tells. */
fun batteryCelsius(context: Context): Float =
    (context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f

/** What the phone is doing, every two seconds. */
fun deviceStats(context: Context): Flow<DeviceStats> = flow {
    val power = context.getSystemService(PowerManager::class.java)
    var cpuBefore = Process.getElapsedCpuTime()
    var timeBefore = SystemClock.elapsedRealtime()
    delay(500)
    while (true) {
        val cpu = Process.getElapsedCpuTime()
        val time = SystemClock.elapsedRealtime()
        val memory = memoryInfo(context)
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        emit(
            DeviceStats(
                appMemory = Debug.getPss() * 1024,
                freeMemory = memory.availMem,
                totalMemory = memory.totalMem,
                busyCores = (cpu - cpuBefore).toFloat() / (time - timeBefore).coerceAtLeast(1),
                batteryPercent = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) ?: 0,
                batteryCelsius = (battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f,
                thermalStatus = power.currentThermalStatus,
            ),
        )
        cpuBefore = cpu
        timeBefore = time
        delay(2_000)
    }
}.flowOn(Dispatchers.IO)
