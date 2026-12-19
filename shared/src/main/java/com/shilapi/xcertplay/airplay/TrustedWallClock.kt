package com.shilapi.xcertplay.airplay

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Wall-clock time helper for offline head units whose RTC resets to an old epoch (such as
 * 2010-01-01 08:00) on boot when the car hotspot blocks internet NTP sync.
 *
 * When the Android system clock is already plausible (>= 2020-01-01 UTC), it is used verbatim.
 * Otherwise, DiPlay falls back to the latest plausible UTC epoch observed from AirPlay NTP or GPS,
 * projected forward on the monotonic clock so schedule-based day/night switching stays accurate.
 */
object TrustedWallClock {
    // 2020-01-01T00:00:00Z .. 2100-01-01T00:00:00Z
    const val MIN_PLAUSIBLE_EPOCH_MILLIS = 1_577_836_800_000L
    const val MAX_PLAUSIBLE_EPOCH_MILLIS = 4_102_444_800_000L
    private const val SIGNIFICANT_SHIFT_MILLIS = 30_000L

    private data class Anchor(
        val epochMillis: Long,
        val monoNanos: Long,
        val source: String,
    )

    private val lock = Any()
    @Volatile private var anchor: Anchor? = null
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile internal var systemClockMillis: () -> Long = System::currentTimeMillis
    @Volatile internal var monoClockNanos: () -> Long = System::nanoTime

    fun isPlausibleEpochMillis(epochMillis: Long): Boolean =
        epochMillis in MIN_PLAUSIBLE_EPOCH_MILLIS..MAX_PLAUSIBLE_EPOCH_MILLIS

    /**
     * Records a candidate UTC epoch from an external source (such as AirPlay NTP or GPS).
     * Non-wall-clock values (e.g. monotonic uptime timestamps) are rejected by the plausibility check.
     */
    fun recordExternalEpochMillis(epochMillis: Long, source: String): Boolean {
        if (!isPlausibleEpochMillis(epochMillis)) return false
        val nowNanos = monoClockNanos()
        val systemNow = systemClockMillis()
        var notify = false
        synchronized(lock) {
            val previous = anchor
            val previousProjected = previous?.let {
                it.epochMillis + ((nowNanos - it.monoNanos).coerceAtLeast(0L) / 1_000_000L)
            }
            anchor = Anchor(epochMillis, nowNanos, source)
            if (!isPlausibleEpochMillis(systemNow)) {
                notify = previousProjected == null ||
                    kotlin.math.abs(epochMillis - previousProjected) >= SIGNIFICANT_SHIFT_MILLIS
            }
        }
        if (notify) {
            for (listener in listeners) {
                runCatching { listener() }
            }
        }
        return true
    }

    /** Current UTC epoch in milliseconds, preferring a plausible system clock or anchored external time. */
    fun currentTimeMillis(): Long {
        val systemNow = systemClockMillis()
        if (isPlausibleEpochMillis(systemNow)) return systemNow
        val current = anchor ?: return systemNow
        val elapsedMillis = (monoClockNanos() - current.monoNanos).coerceAtLeast(0L) / 1_000_000L
        return current.epochMillis + elapsedMillis
    }

    fun hasTrustedExternalTime(): Boolean = anchor != null

    fun addListener(listener: () -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    internal fun resetForTests(
        systemClock: () -> Long = System::currentTimeMillis,
        monoClock: () -> Long = System::nanoTime,
    ) {
        synchronized(lock) {
            anchor = null
        }
        listeners.clear()
        systemClockMillis = systemClock
        monoClockNanos = monoClock
    }
}
