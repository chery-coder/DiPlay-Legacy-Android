package com.shilapi.xcertplay.airplay

import java.util.Calendar
import java.util.SimpleTimeZone
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Wall-clock time helper for offline head units whose RTC resets to an old epoch (such as
 * 2010-01-01 08:00) or an outdated ROM build date when the car hotspot blocks internet NTP sync.
 *
 * When the Android system clock is already plausible and agrees with the external reference
 * within [CLOCK_SKEW_OVERRIDE_MILLIS], it is used verbatim. Otherwise, DiPlay uses the latest
 * plausible UTC epoch (and optional timezone offset) observed from iAP2 DeviceTimeUpdate (0x4E0B),
 * GPS, or AirPlay NTP, projected forward on the monotonic clock so schedule-based day/night
 * switching stays aligned with the iPhone's real local time.
 */
object TrustedWallClock {
    // 2020-01-01T00:00:00Z .. 2100-01-01T00:00:00Z
    const val MIN_PLAUSIBLE_EPOCH_MILLIS = 1_577_836_800_000L
    const val MAX_PLAUSIBLE_EPOCH_MILLIS = 4_102_444_800_000L
    const val CLOCK_SKEW_OVERRIDE_MILLIS = 5 * 60_000L
    private const val SIGNIFICANT_SHIFT_MILLIS = 30_000L
    private const val TIMEZONE_SKEW_OVERRIDE_MINUTES = 15
    private const val MIN_UTC_OFFSET_MINUTES = -12 * 60
    private const val MAX_UTC_OFFSET_MINUTES = 14 * 60

    private data class Anchor(
        val epochMillis: Long,
        val monoNanos: Long,
        val source: String,
        val utcOffsetMinutes: Int?,
    )

    private val lock = Any()
    @Volatile private var anchor: Anchor? = null
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile internal var systemClockMillis: () -> Long = System::currentTimeMillis
    @Volatile internal var monoClockNanos: () -> Long = System::nanoTime

    fun isPlausibleEpochMillis(epochMillis: Long): Boolean =
        epochMillis in MIN_PLAUSIBLE_EPOCH_MILLIS..MAX_PLAUSIBLE_EPOCH_MILLIS

    /**
     * Records a candidate UTC epoch from an external source (such as iAP2 0x4E0B DeviceTimeUpdate,
     * GPS, or AirPlay NTP). Non-wall-clock values (e.g. monotonic uptime timestamps) are rejected.
     */
    fun recordExternalEpochMillis(
        epochMillis: Long,
        source: String,
        utcOffsetMinutes: Int? = null,
    ): Boolean {
        if (!isPlausibleEpochMillis(epochMillis)) return false
        val safeOffset = utcOffsetMinutes?.takeIf { it in MIN_UTC_OFFSET_MINUTES..MAX_UTC_OFFSET_MINUTES }
        val nowNanos = monoClockNanos()
        val systemNow = systemClockMillis()
        var notify = false
        synchronized(lock) {
            val previous = anchor
            val previousProjected = previous?.let { project(it, nowNanos) }
            val wasOverriding = previous != null && previousProjected != null &&
                shouldOverrideSystem(systemNow, previousProjected, previous.utcOffsetMinutes)
            val resolvedOffset = safeOffset ?: previous?.utcOffsetMinutes
            val next = Anchor(epochMillis, nowNanos, source, resolvedOffset)
            anchor = next
            val nowOverriding = shouldOverrideSystem(systemNow, epochMillis, resolvedOffset)
            if (nowOverriding) {
                val timeChanged = !wasOverriding ||
                    kotlin.math.abs(epochMillis - previousProjected!!) >= SIGNIFICANT_SHIFT_MILLIS
                val offsetChanged = previous?.utcOffsetMinutes != resolvedOffset
                notify = timeChanged || offsetChanged
            }
        }
        if (notify) {
            for (listener in listeners) {
                runCatching { listener() }
            }
        }
        return true
    }

    /** Current UTC epoch in milliseconds, preferring external time when the system clock is unsynced or skewed. */
    fun currentTimeMillis(): Long {
        val systemNow = systemClockMillis()
        val current = anchor ?: return systemNow
        val projected = project(current, monoClockNanos())
        return if (shouldOverrideEpoch(systemNow, projected)) projected else systemNow
    }

    /**
     * Current local [Calendar], applying the iPhone's timezone offset from iAP2 DeviceTimeUpdate
     * whenever the head unit's system clock or timezone is unsynced/skewed.
     */
    fun localCalendar(): Calendar {
        val systemNow = systemClockMillis()
        val current = anchor
        if (current != null) {
            val projected = project(current, monoClockNanos())
            if (shouldOverrideSystem(systemNow, projected, current.utcOffsetMinutes)) {
                val tz = current.utcOffsetMinutes?.let { SimpleTimeZone(it * 60_000, "iAP2") }
                    ?: TimeZone.getDefault()
                return Calendar.getInstance(tz).apply { timeInMillis = projected }
            }
        }
        return Calendar.getInstance().apply { timeInMillis = systemNow }
    }

    fun hasTrustedExternalTime(): Boolean = anchor != null

    fun activeSource(): String {
        val systemNow = systemClockMillis()
        val current = anchor ?: return "system"
        val projected = project(current, monoClockNanos())
        return if (shouldOverrideSystem(systemNow, projected, current.utcOffsetMinutes)) {
            current.source
        } else {
            "system"
        }
    }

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

    private fun project(anchor: Anchor, nowNanos: Long): Long {
        val elapsedMillis = (nowNanos - anchor.monoNanos).coerceAtLeast(0L) / 1_000_000L
        return anchor.epochMillis + elapsedMillis
    }

    private fun shouldOverrideEpoch(systemNow: Long, projectedEpoch: Long): Boolean =
        !isPlausibleEpochMillis(systemNow) ||
            kotlin.math.abs(projectedEpoch - systemNow) >= CLOCK_SKEW_OVERRIDE_MILLIS

    private fun shouldOverrideSystem(
        systemNow: Long,
        projectedEpoch: Long,
        externalUtcOffsetMinutes: Int?,
    ): Boolean {
        if (shouldOverrideEpoch(systemNow, projectedEpoch)) return true
        if (externalUtcOffsetMinutes == null) return false
        val systemOffsetMinutes = TimeZone.getDefault().getOffset(projectedEpoch) / 60_000
        return kotlin.math.abs(systemOffsetMinutes - externalUtcOffsetMinutes) >= TIMEZONE_SKEW_OVERRIDE_MINUTES
    }
}
