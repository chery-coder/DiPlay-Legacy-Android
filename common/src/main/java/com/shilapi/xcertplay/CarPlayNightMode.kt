package com.shilapi.xcertplay

import java.util.Calendar

/** Stable preference values; never persist enum ordinals. */
enum class CarPlayNightMode(val key: String) {
    SYSTEM("system"),
    AMBIENT("ambient"),
    DAY("day"),
    NIGHT("night"),
    SCHEDULE("schedule"),
    AMAP("amap");

    companion object {
        fun fromKey(key: String?): CarPlayNightMode = entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

data class CarPlayNightSchedule(val startMinute: Int = 18 * 60, val endMinute: Int = 6 * 60) {
    init {
        require(startMinute in 0 until 24 * 60 && endMinute in 0 until 24 * 60)
    }

    fun isNight(minuteOfDay: Int): Boolean = when {
        startMinute == endMinute -> false
        startMinute < endMinute -> minuteOfDay in startMinute until endMinute
        else -> minuteOfDay >= startMinute || minuteOfDay < endMinute
    }
}

internal data class NightTimeSnapshot(val minuteOfDay: Int, val millisUntilNextMinute: Long)

internal interface NightTimeSource {
    fun snapshot(): NightTimeSnapshot
}

internal object SystemNightTimeSource : NightTimeSource {
    override fun snapshot(): NightTimeSnapshot = Calendar.getInstance().apply {
        timeInMillis = com.shilapi.xcertplay.airplay.TrustedWallClock.currentTimeMillis()
    }.let {
        // Appearance and the next tick must use the same instant across a minute boundary.
        NightTimeSnapshot(
            it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE),
            60_000L - it.get(Calendar.SECOND) * 1_000L - it.get(Calendar.MILLISECOND),
        )
    }
}

/**
 * Process-wide observation of CarPlay's latest resolved day/night state so DiPlay's own screens
 * can follow CarPlay day/night mode (including live ambient-light transitions in CarPlayHostActivity).
 */
internal object CarPlayNightState {
    @Volatile var lastKnownNight: Boolean? = null
        private set
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<(Boolean) -> Unit>()

    fun update(night: Boolean) {
        val changed = lastKnownNight != night
        lastKnownNight = night
        if (changed) {
            for (listener in listeners) {
                runCatching { listener(night) }
            }
        }
    }

    fun addListener(listener: (Boolean) -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: (Boolean) -> Unit) {
        listeners.remove(listener)
    }

    fun resetForTests() {
        lastKnownNight = null
        listeners.clear()
    }
}

/** Main-thread controller. Only its output is sent to CarPlay; Android theme is never changed. */
internal class CarPlayNightModeController(
    private val light: LightSource,
    private val scheduler: Scheduler,
    initialNight: Boolean,
    private val onNightChanged: (Boolean) -> Unit,
    private val timeSource: NightTimeSource = SystemNightTimeSource,
    private val amap: ExternalNightSource = NoopExternalNightSource,
) {
    interface LightSource {
        val available: Boolean
        fun start(onLux: (Float) -> Unit): Boolean
        fun stop()
    }

    interface ExternalNightSource {
        val lastKnownNight: Boolean?
        fun start(onNight: (Boolean) -> Unit): Boolean
        fun stop()
    }

    private object NoopExternalNightSource : ExternalNightSource {
        override val lastKnownNight: Boolean? = null
        override fun start(onNight: (Boolean) -> Unit): Boolean = false
        override fun stop() = Unit
    }

    interface Scheduler {
        fun postDelayed(task: Runnable, delayMillis: Long)
        fun remove(task: Runnable)
    }

    var night: Boolean = initialNight
        private set
    private var mode = CarPlayNightMode.SYSTEM
    private var systemNight = initialNight
    private var threshold = AmbientLightThreshold()
    private var delaySeconds = 2
    private var schedule = CarPlayNightSchedule()
    private var resumed = false
    private var listening = false
    private var amapListening = false
    private var pending: Boolean? = null
    private val transition = Runnable {
        val target = pending
        pending = null
        if (resumed && listening && mode == CarPlayNightMode.AMBIENT && target != null) {
            applyNight(target)
        }
    }
    private val scheduleTick = object : Runnable {
        override fun run() {
            if (!resumed || mode != CarPlayNightMode.SCHEDULE) return
            applySchedule()
        }
    }

    fun configure(
        mode: CarPlayNightMode,
        systemNight: Boolean,
        threshold: AmbientLightThreshold = AmbientLightThreshold(),
        delaySeconds: Int = 2,
        schedule: CarPlayNightSchedule = CarPlayNightSchedule(),
    ) {
        stopListening()
        this.mode = mode
        this.systemNight = systemNight
        this.threshold = threshold
        this.delaySeconds = delaySeconds.coerceIn(0, 60)
        this.schedule = schedule
        applyMode()
    }

    fun resume(systemNight: Boolean) {
        this.systemNight = systemNight
        resumed = true
        applyMode()
    }

    fun pause() {
        resumed = false
        stopListening()
    }

    fun systemChanged(night: Boolean) {
        systemNight = night
        val ambientFallback = mode == CarPlayNightMode.AMBIENT &&
            (!light.available || (resumed && !listening))
        val amapFallback = mode == CarPlayNightMode.AMAP && amap.lastKnownNight == null
        if (mode == CarPlayNightMode.SYSTEM || ambientFallback || amapFallback) applyNight(night)
    }

    /** Re-evaluates schedule mode immediately when trusted external time arrives (e.g. AirPlay NTP / GPS). */
    fun refreshSchedule() {
        if (mode == CarPlayNightMode.SCHEDULE) applySchedule()
    }

    private fun applyMode() {
        when (mode) {
            CarPlayNightMode.SYSTEM -> applyNight(systemNight)
            CarPlayNightMode.DAY -> applyNight(false)
            CarPlayNightMode.NIGHT -> applyNight(true)
            CarPlayNightMode.SCHEDULE -> applySchedule()
            CarPlayNightMode.AMAP -> {
                if (resumed && !amapListening) {
                    amapListening = amap.start(::onAmapNight)
                    if (!amapListening) amap.stop()
                }
                applyNight(amap.lastKnownNight ?: systemNight)
            }
            CarPlayNightMode.AMBIENT -> {
                if (!light.available) {
                    applyNight(systemNight)
                } else if (resumed && !listening) {
                    listening = light.start(::onLux)
                    if (!listening) {
                        light.stop()
                        applyNight(systemNight)
                    }
                }
            }
        }
    }

    private fun onLux(lux: Float) {
        if (!resumed || !listening || mode != CarPlayNightMode.AMBIENT) return
        val target = when {
            !lux.isFinite() || lux < 0f -> null
            !night && lux < threshold.lux.toFloat() -> true
            night && lux >= threshold.lux.toFloat() -> false
            else -> null
        }
        if (target == pending) return
        cancelPending()
        pending = target
        // TYPE_LIGHT is commonly on-change: a stable reading need not emit again.
        if (target != null) {
            if (delaySeconds == 0) transition.run()
            else scheduler.postDelayed(transition, delaySeconds * 1_000L)
        }
    }

    private fun onAmapNight(value: Boolean) {
        if (!resumed || !amapListening || mode != CarPlayNightMode.AMAP) return
        applyNight(value)
    }

    private fun stopListening() {
        if (listening) light.stop()
        listening = false
        if (amapListening) amap.stop()
        amapListening = false
        cancelPending()
        scheduler.remove(scheduleTick)
    }

    private fun applySchedule() {
        val time = timeSource.snapshot()
        applyNight(schedule.isNight(time.minuteOfDay))
        if (!resumed || mode != CarPlayNightMode.SCHEDULE) return
        scheduler.remove(scheduleTick)
        scheduler.postDelayed(scheduleTick, time.millisUntilNextMinute.coerceIn(1, 60_000))
    }

    private fun cancelPending() {
        scheduler.remove(transition)
        pending = null
    }

    private fun applyNight(value: Boolean) {
        if (value == night) return
        night = value
        onNightChanged(value)
    }
}
