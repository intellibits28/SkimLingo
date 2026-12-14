package ai.voxnexus.mt.demo.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android runtime [DeviceHealthMonitor] reading [PowerManager] thermal status (API 29+,
 * safely returning [ThermalLevel.UNAVAILABLE] on API 28) and [Intent.ACTION_BATTERY_CHANGED].
 */
class AndroidDeviceHealthMonitor(
    context: Context,
) : DeviceHealthMonitor {
    private val appContext = context.applicationContext
    private val powerManager = appContext.getSystemService(PowerManager::class.java)
    private val closed = AtomicBoolean(false)

    private val _state = MutableStateFlow(readInitialSnapshot())
    override val state: StateFlow<DeviceHealthSnapshot> = _state.asStateFlow()

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            val (percent, charging) = extractBatteryState(intent)
            _state.update { it.copy(batteryPercent = percent, isCharging = charging) }
        }
    }

    private val thermalListener: Any? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        PowerManager.OnThermalStatusChangedListener { status ->
            _state.update {
                it.copy(thermalLevel = EpubThermalPolicy.mapAndroidThermalStatus(status))
            }
        }
    } else {
        null
    }

    init {
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                batteryReceiver,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val listener = thermalListener as? PowerManager.OnThermalStatusChangedListener
            if (listener != null) {
                runCatching {
                    powerManager?.addThermalStatusListener(listener)
                }
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching {
            appContext.unregisterReceiver(batteryReceiver)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val listener = thermalListener as? PowerManager.OnThermalStatusChangedListener
            if (listener != null) {
                runCatching {
                    powerManager?.removeThermalStatusListener(listener)
                }
            }
        }
    }

    private fun readInitialSnapshot(): DeviceHealthSnapshot {
        val initialBattery = runCatching {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val (percent, charging) = extractBatteryState(initialBattery)
        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                powerManager?.currentThermalStatus?.let(EpubThermalPolicy::mapAndroidThermalStatus)
            }.getOrNull() ?: ThermalLevel.UNAVAILABLE
        } else {
            ThermalLevel.UNAVAILABLE
        }
        return DeviceHealthSnapshot(
            thermalLevel = thermal,
            batteryPercent = percent,
            isCharging = charging,
        )
    }

    private fun extractBatteryState(intent: Intent?): Pair<Int?, Boolean?> {
        if (intent == null) return null to null
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val percent = if (level >= 0 && scale > 0) {
            ((level * 100) / scale).coerceIn(0, 100)
        } else {
            null
        }
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val isCharging = when {
            status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL -> true
            plugged > 0 -> true
            status != -1 -> false
            else -> null
        }
        return percent to isCharging
    }
}
