package com.shilapi.xcertplay.airplay

/**
 * Detects a dead or silent main CarPlay screen stream after the Wi-Fi link drops without TCP FIN/RST.
 *
 * Unlike kernel TCP keepalive (which cannot be tuned safely on Android < API 29 and may be ignored
 * by vendor kernels), this watchdog observes decoded/incoming main-screen video activity and runs a
 * bounded active probe before tearing down a dead session:
 * 1. While main-screen video frames/configs arrive within [idleProbeMillis], no command is sent.
 * 2. After [idleProbeMillis] of video silence (which could be a genuinely static screen), it asks
 *    the phone for a keyframe up to [maxProbes] times spaced by [probeResponseMillis]. A live peer
 *    answers a `forceKeyFrame` command with a new IDR frame, resetting the watchdog silently.
 * 3. If all probes go unanswered with no video frame arriving, it inspects peer control/event
 *    channel liveness:
 *    - Control silent >= [controlSilentMillis] -> peer is gone -> [StallAction.CLOSE_SESSION].
 *    - Control recently active -> video stream wedged -> [StallAction.RECOVER_STREAM].
 */
internal class VideoIdleWatchdog(
    private val schedule: (delayMillis: Long, action: () -> Unit) -> () -> Unit,
    private val controlIdleMillis: () -> Long,
    private val onProbe: (attempt: Int, maxProbes: Int, videoIdleMs: Long, controlIdleMs: Long) -> Unit,
    private val onStall: (action: StallAction, videoIdleMs: Long, controlIdleMs: Long, probes: Int) -> Unit,
    private val onResumed: (videoIdleMs: Long, probes: Int) -> Unit = { _, _ -> },
    private val nowNanos: () -> Long = System::nanoTime,
    private val idleProbeMillis: Long = DEFAULT_IDLE_PROBE_MILLIS,
    private val probeResponseMillis: Long = DEFAULT_PROBE_RESPONSE_MILLIS,
    private val controlSilentMillis: Long = DEFAULT_CONTROL_SILENT_MILLIS,
    private val maxProbes: Int = DEFAULT_MAX_PROBES,
) {
    enum class StallAction { CLOSE_SESSION, RECOVER_STREAM }

    private sealed class TickOutcome {
        data class Probe(val attempt: Int, val videoIdleMs: Long) : TickOutcome()
        data class Stall(val videoIdleMs: Long, val probes: Int) : TickOutcome()
        data class Resumed(val videoIdleMs: Long, val probes: Int) : TickOutcome()
    }

    init {
        require(idleProbeMillis > 0L) { "idleProbeMillis must be positive" }
        require(probeResponseMillis > 0L) { "probeResponseMillis must be positive" }
        require(maxProbes >= 1) { "maxProbes must be at least 1" }
    }

    private val lock = Any()
    @Volatile private var lastVideoNanos: Long = 0L
    @Volatile private var probeAttempts: Int = 0
    private var lastProbeNanos: Long = 0L
    private var probeCycleIdleStartNanos: Long = 0L
    private var active: Boolean = false
    private var started: Boolean = false
    private var timerGen: Long = 0L
    private var cancelScheduled: (() -> Unit)? = null

    fun start() {
        synchronized(lock) {
            if (started) return
            started = true
            active = true
            lastVideoNanos = nowNanos()
            probeAttempts = 0
            lastProbeNanos = 0L
            probeCycleIdleStartNanos = 0L
            scheduleLocked(idleProbeMillis)
        }
    }

    fun onVideoActivity() {
        val now = nowNanos()
        val previousVideoNanos = lastVideoNanos
        lastVideoNanos = now
        // Fast path: 60 fps frame delivery stays lock-free while no probe cycle is in progress.
        if (probeAttempts == 0) return

        val resumedIdleMs: Long
        val probes: Int
        synchronized(lock) {
            if (!active || probeAttempts == 0) return
            probes = probeAttempts
            val anchor = if (probeCycleIdleStartNanos != 0L) probeCycleIdleStartNanos else previousVideoNanos
            resumedIdleMs = if (anchor == 0L) 0L else ((now - anchor).coerceAtLeast(0L)) / NANOS_PER_MILLIS
            probeAttempts = 0
            lastProbeNanos = 0L
            probeCycleIdleStartNanos = 0L
            scheduleLocked(idleProbeMillis)
        }
        onResumed(resumedIdleMs, probes)
    }

    fun cancel() {
        synchronized(lock) {
            active = false
            started = true
            probeAttempts = 0
            lastProbeNanos = 0L
            probeCycleIdleStartNanos = 0L
            timerGen++
            cancelScheduled?.invoke()
            cancelScheduled = null
        }
    }

    private fun scheduleLocked(delayMillis: Long) {
        val gen = ++timerGen
        cancelScheduled?.invoke()
        cancelScheduled = schedule(delayMillis) { onTimer(gen) }
    }

    private fun onTimer(gen: Long) {
        val outcome: TickOutcome? = synchronized(lock) {
            if (!active || gen != timerGen) return@synchronized null
            val now = nowNanos()
            val lastVideo = lastVideoNanos
            val videoIdleMs = ((now - lastVideo).coerceAtLeast(0L)) / NANOS_PER_MILLIS

            if (probeAttempts == 0) {
                if (videoIdleMs < idleProbeMillis) {
                    scheduleLocked((idleProbeMillis - videoIdleMs).coerceAtLeast(MIN_RECHECK_MILLIS))
                    null
                } else {
                    probeAttempts = 1
                    lastProbeNanos = now
                    probeCycleIdleStartNanos = lastVideo
                    scheduleLocked(probeResponseMillis)
                    TickOutcome.Probe(attempt = 1, videoIdleMs = videoIdleMs)
                }
            } else if (lastVideo >= lastProbeNanos) {
                val probes = probeAttempts
                val anchor = if (probeCycleIdleStartNanos != 0L) probeCycleIdleStartNanos else lastVideo
                val resumedIdleMs = ((lastVideo - anchor).coerceAtLeast(0L)) / NANOS_PER_MILLIS
                probeAttempts = 0
                lastProbeNanos = 0L
                probeCycleIdleStartNanos = 0L
                val nextDelay = (idleProbeMillis - videoIdleMs).coerceAtLeast(MIN_RECHECK_MILLIS)
                scheduleLocked(nextDelay)
                TickOutcome.Resumed(videoIdleMs = resumedIdleMs, probes = probes)
            } else {
                val probeElapsedMs = ((now - lastProbeNanos).coerceAtLeast(0L)) / NANOS_PER_MILLIS
                if (probeElapsedMs < probeResponseMillis) {
                    scheduleLocked((probeResponseMillis - probeElapsedMs).coerceAtLeast(MIN_RECHECK_MILLIS))
                    null
                } else if (probeAttempts < maxProbes) {
                    val nextAttempt = probeAttempts + 1
                    probeAttempts = nextAttempt
                    lastProbeNanos = now
                    scheduleLocked(probeResponseMillis)
                    TickOutcome.Probe(attempt = nextAttempt, videoIdleMs = videoIdleMs)
                } else {
                    val probes = probeAttempts
                    active = false
                    timerGen++
                    cancelScheduled = null
                    TickOutcome.Stall(videoIdleMs = videoIdleMs, probes = probes)
                }
            }
        }

        when (outcome) {
            is TickOutcome.Probe -> {
                val controlIdleMs = controlIdleMillis()
                onProbe(outcome.attempt, maxProbes, outcome.videoIdleMs, controlIdleMs)
            }
            is TickOutcome.Stall -> {
                val controlIdleMs = controlIdleMillis()
                val action = if (controlIdleMs >= controlSilentMillis) {
                    StallAction.CLOSE_SESSION
                } else {
                    StallAction.RECOVER_STREAM
                }
                onStall(action, outcome.videoIdleMs, controlIdleMs, outcome.probes)
            }
            is TickOutcome.Resumed -> onResumed(outcome.videoIdleMs, outcome.probes)
            null -> Unit
        }
    }

    companion object {
        const val DEFAULT_IDLE_PROBE_MILLIS = 10_000L
        const val DEFAULT_PROBE_RESPONSE_MILLIS = 4_000L
        const val DEFAULT_CONTROL_SILENT_MILLIS = 10_000L
        const val DEFAULT_MAX_PROBES = 2
        private const val MIN_RECHECK_MILLIS = 20L
        private const val NANOS_PER_MILLIS = 1_000_000L
    }
}
