package ai.voxnexus.mt.demo.ui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Provider-neutral thermal severity levels mapped from Android [android.os.PowerManager] status codes.
 */
enum class ThermalLevel {
    UNAVAILABLE,
    NONE,
    LIGHT,
    MODERATE,
    SEVERE,
    CRITICAL,
    EMERGENCY,
    SHUTDOWN,
    ;

    val requiresPause: Boolean
        get() = this == SEVERE || this == CRITICAL || this == EMERGENCY || this == SHUTDOWN

    val isCooledDown: Boolean
        get() = !requiresPause
}

/**
 * Snapshot of current thermal and battery conditions for foreground EPUB orchestration.
 */
data class DeviceHealthSnapshot(
    val thermalLevel: ThermalLevel = ThermalLevel.UNAVAILABLE,
    val batteryPercent: Int? = null,
    val isCharging: Boolean? = null,
) {
    companion object {
        val UNKNOWN: DeviceHealthSnapshot = DeviceHealthSnapshot()
    }
}

/**
 * Pure-JVM testable abstraction for observing device thermal and battery state.
 */
interface DeviceHealthMonitor {
    val state: StateFlow<DeviceHealthSnapshot>

    fun close() {}
}

/**
 * Default no-op monitor used in pure-JVM tests and callers without Android runtime context.
 */
object NoOpDeviceHealthMonitor : DeviceHealthMonitor {
    private val _state = MutableStateFlow(DeviceHealthSnapshot.UNKNOWN)
    override val state: StateFlow<DeviceHealthSnapshot> = _state.asStateFlow()
}

enum class BatteryAdvisoryKind {
    LOW_BATTERY,
    UNPLUGGED_LONG_RUN,
}

data class EpubBatteryAdvisory(
    val kind: BatteryAdvisoryKind,
    val batteryPercent: Int?,
    val remainingBlocks: Int,
    val estimatedDurationMs: Long?,
)

/**
 * Shared M3 Stage 1 policies for thermal cooldown pause/resume and battery/charger advisories.
 */
object EpubThermalPolicy {
    const val DEFAULT_COOLDOWN_MS: Long = 30_000L
    const val DEFAULT_COOLDOWN_TICK_MS: Long = 1_000L
    const val LOW_BATTERY_THRESHOLD_PERCENT: Int = 20
    const val LONG_RUN_BLOCK_THRESHOLD: Int = 100

    fun mapAndroidThermalStatus(statusCode: Int): ThermalLevel = when {
        statusCode < 0 -> ThermalLevel.UNAVAILABLE
        statusCode == 0 -> ThermalLevel.NONE
        statusCode == 1 -> ThermalLevel.LIGHT
        statusCode == 2 -> ThermalLevel.MODERATE
        statusCode == 3 -> ThermalLevel.SEVERE
        statusCode == 4 -> ThermalLevel.CRITICAL
        statusCode == 5 -> ThermalLevel.EMERGENCY
        else -> ThermalLevel.SHUTDOWN
    }

    fun evaluateBatteryAdvisory(
        snapshot: DeviceHealthSnapshot,
        remainingBlocks: Int,
        estimatedDurationMs: Long? = null,
    ): EpubBatteryAdvisory? {
        if (remainingBlocks <= 0 || snapshot.isCharging == true) return null
        if (snapshot.isCharging == false &&
            snapshot.batteryPercent != null &&
            snapshot.batteryPercent <= LOW_BATTERY_THRESHOLD_PERCENT
        ) {
            return EpubBatteryAdvisory(
                kind = BatteryAdvisoryKind.LOW_BATTERY,
                batteryPercent = snapshot.batteryPercent,
                remainingBlocks = remainingBlocks,
                estimatedDurationMs = estimatedDurationMs,
            )
        }
        if (snapshot.isCharging == false && remainingBlocks >= LONG_RUN_BLOCK_THRESHOLD) {
            return EpubBatteryAdvisory(
                kind = BatteryAdvisoryKind.UNPLUGGED_LONG_RUN,
                batteryPercent = snapshot.batteryPercent,
                remainingBlocks = remainingBlocks,
                estimatedDurationMs = estimatedDurationMs,
            )
        }
        return null
    }
}

/**
 * Rolling window ETA estimator based on recent per-block active translation durations.
 */
class EpubEtaEstimator(
    private val windowSize: Int = DEFAULT_WINDOW_SIZE,
) {
    init {
        require(windowSize > 0) { "windowSize must be positive" }
    }

    private val lock = Any()
    private val samples = ArrayDeque<Long>()

    fun recordBlockDurationMs(durationMs: Long) {
        if (durationMs <= 0L) return
        synchronized(lock) {
            if (samples.size >= windowSize) {
                samples.removeFirst()
            }
            samples.addLast(durationMs)
        }
    }

    val sampleCount: Int
        get() = synchronized(lock) { samples.size }

    val averageBlockMs: Long?
        get() = synchronized(lock) {
            if (samples.isEmpty()) {
                null
            } else {
                var sum = 0L
                for (sample in samples) {
                    sum += sample
                }
                (sum / samples.size).coerceAtLeast(1L)
            }
        }

    fun estimateRemainingMs(remainingBlocks: Int): Long? {
        if (remainingBlocks <= 0) return null
        val avg = averageBlockMs ?: return null
        return avg * remainingBlocks.toLong()
    }

    fun reset() {
        synchronized(lock) {
            samples.clear()
        }
    }

    companion object {
        const val DEFAULT_WINDOW_SIZE: Int = 12
    }
}
