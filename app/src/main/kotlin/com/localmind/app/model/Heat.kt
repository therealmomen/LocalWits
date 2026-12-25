package com.localmind.app.model

import android.content.Context
import android.os.PowerManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** How hot the phone is, as Android judges it. */
@Singleton
class Heat @Inject constructor(@ApplicationContext context: Context) {
    private val _status = MutableStateFlow(PowerManager.THERMAL_STATUS_NONE)

    /** One of PowerManager.THERMAL_STATUS_*. */
    val status: StateFlow<Int> = _status.asStateFlow()

    init {
        context.getSystemService(PowerManager::class.java).addThermalStatusListener { _status.value = it }
    }

    companion object {
        /** Android slows the phone down a lot; tools wait for it to cool. */
        const val HOT = PowerManager.THERMAL_STATUS_SEVERE

        /** Everything has been slowed down already; the model stops. */
        const val TOO_HOT = PowerManager.THERMAL_STATUS_CRITICAL
    }
}
