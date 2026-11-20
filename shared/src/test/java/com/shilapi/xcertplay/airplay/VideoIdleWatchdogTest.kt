package com.shilapi.xcertplay.airplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoIdleWatchdogTest {
    private class FakeClock(var nanos: Long = 1_000_000_000L) {
        fun advanceMs(ms: Long) {
            nanos += ms * 1_000_000L
        }
    }

    private data class ScheduledTask(
        val runAtMs: Long,
        val action: () -> Unit,
        var cancelled: Boolean = false,
    )

    private class FakeScheduler(private val clock: FakeClock) {
        private val tasks = mutableListOf<ScheduledTask>()
        private val nowMs: Long get() = clock.nanos / 1_000_000L

        fun schedule(delayMs: Long, action: () -> Unit): () -> Unit {
            val task = ScheduledTask(nowMs + delayMs, action)
            tasks += task
            return { task.cancelled = true }
        }

        fun advanceAndRunDue(ms: Long) {
            val targetMs = nowMs + ms
            while (true) {
                val due = tasks.filter { !it.cancelled && it.runAtMs <= targetMs }
                    .minByOrNull { it.runAtMs } ?: break
                tasks.remove(due)
                if (due.runAtMs > nowMs) {
                    clock.advanceMs(due.runAtMs - nowMs)
                }
                due.action()
            }
            if (targetMs > nowMs) {
                clock.advanceMs(targetMs - nowMs)
            }
        }

        fun runPendingStaleTasks() {
            val copy = tasks.toList()
            tasks.clear()
            copy.forEach { it.action() }
        }
    }

    @Test
    fun activeFramesPreventProbingAndStalling() {
        val clock = FakeClock()
        val scheduler = FakeScheduler(clock)
        val probes = mutableListOf<Int>()
        val stalls = mutableListOf<VideoIdleWatchdog.StallAction>()
        var controlIdleMs = 0L

        val watchdog = VideoIdleWatchdog(
            schedule = scheduler::schedule,
            controlIdleMillis = { controlIdleMs },
            onProbe = { attempt, _, _, _ -> probes += attempt },
            onStall = { action, _, _, _ -> stalls += action },
            nowNanos = { clock.nanos },
            idleProbeMillis = 10_000L,
            probeResponseMillis = 4_000L,
            controlSilentMillis = 10_000L,
            maxProbes = 2,
        )

        watchdog.start()
        repeat(6) {
            scheduler.advanceAndRunDue(5_000L)
            watchdog.onVideoActivity()
            controlIdleMs += 5_000L
        }
        scheduler.advanceAndRunDue(5_000L)

        assertTrue(probes.isEmpty())
        assertTrue(stalls.isEmpty())
    }

    @Test
    fun staticScreenTriggersProbeAndResumesCleanlyOnFrame() {
        val clock = FakeClock()
        val scheduler = FakeScheduler(clock)
        val probes = mutableListOf<Int>()
        val resumed = mutableListOf<Pair<Long, Int>>()
        val stalls = mutableListOf<VideoIdleWatchdog.StallAction>()

        val watchdog = VideoIdleWatchdog(
            schedule = scheduler::schedule,
            controlIdleMillis = { 500L },
            onProbe = { attempt, _, _, _ -> probes += attempt },
            onStall = { action, _, _, _ -> stalls += action },
            onResumed = { idleMs, probeCount -> resumed += idleMs to probeCount },
            nowNanos = { clock.nanos },
            idleProbeMillis = 10_000L,
            probeResponseMillis = 4_000L,
            controlSilentMillis = 10_000L,
            maxProbes = 2,
        )

        watchdog.start()
        scheduler.advanceAndRunDue(10_000L)
        assertEquals(listOf(1), probes)

        // Phone answers forceKeyFrame 1s later.
        clock.advanceMs(1_000L)
        watchdog.onVideoActivity()
        assertEquals(listOf(11_000L to 1), resumed)
        assertTrue(stalls.isEmpty())

        // Next idle cycle must start cleanly from probe 1 again, not probe 2.
        scheduler.advanceAndRunDue(10_000L)
        assertEquals(listOf(1, 1), probes)
        assertTrue(stalls.isEmpty())
    }

    @Test
    fun frameAfterSecondProbeResetsWithoutStalling() {
        val clock = FakeClock()
        val scheduler = FakeScheduler(clock)
        val probes = mutableListOf<Int>()
        val resumed = mutableListOf<Pair<Long, Int>>()
        val stalls = mutableListOf<VideoIdleWatchdog.StallAction>()

        val watchdog = VideoIdleWatchdog(
            schedule = scheduler::schedule,
            controlIdleMillis = { 100L },
            onProbe = { attempt, _, _, _ -> probes += attempt },
            onStall = { action, _, _, _ -> stalls += action },
            onResumed = { idleMs, probeCount -> resumed += idleMs to probeCount },
            nowNanos = { clock.nanos },
            idleProbeMillis = 10_000L,
            probeResponseMillis = 4_000L,
            controlSilentMillis = 10_000L,
            maxProbes = 2,
        )

        watchdog.start()
        scheduler.advanceAndRunDue(10_000L)
        scheduler.advanceAndRunDue(4_000L)
        assertEquals(listOf(1, 2), probes)

        clock.advanceMs(1_500L)
        watchdog.onVideoActivity()
        assertEquals(listOf(15_500L to 2), resumed)

        // Waiting another 4s after resuming does not fire a stall.
        scheduler.advanceAndRunDue(4_000L)
        assertTrue(stalls.isEmpty())
    }

    @Test
    fun unansweredProbesWithSilentControlCloseSessionOnce() {
        val clock = FakeClock()
        val scheduler = FakeScheduler(clock)
        val probes = mutableListOf<Int>()
        val stalls = mutableListOf<Triple<VideoIdleWatchdog.StallAction, Long, Int>>()
        var controlIdleMs = 0L

        val watchdog = VideoIdleWatchdog(
            schedule = scheduler::schedule,
            controlIdleMillis = { controlIdleMs },
            onProbe = { attempt, _, _, _ -> probes += attempt },
            onStall = { action, videoIdleMs, _, probeCount ->
                stalls += Triple(action, videoIdleMs, probeCount)
            },
            nowNanos = { clock.nanos },
            idleProbeMillis = 10_000L,
            probeResponseMillis = 4_000L,
            controlSilentMillis = 10_000L,
            maxProbes = 2,
        )

        watchdog.start()
        controlIdleMs = 10_000L
        scheduler.advanceAndRunDue(10_000L)
        controlIdleMs = 14_000L
        scheduler.advanceAndRunDue(4_000L)
        controlIdleMs = 18_000L
        scheduler.advanceAndRunDue(4_000L)

        assertEquals(listOf(1, 2), probes)
        assertEquals(listOf(Triple(VideoIdleWatchdog.StallAction.CLOSE_SESSION, 18_000L, 2)), stalls)

        // Further time elapsing must not fire onStall a second time.
        scheduler.advanceAndRunDue(20_000L)
        assertEquals(1, stalls.size)
    }

    @Test
    fun unansweredProbesWithLiveControlRecoverStreamOnce() {
        val clock = FakeClock()
        val scheduler = FakeScheduler(clock)
        val probes = mutableListOf<Int>()
        val stalls = mutableListOf<Triple<VideoIdleWatchdog.StallAction, Long, Int>>()

        val watchdog = VideoIdleWatchdog(
            schedule = scheduler::schedule,
            controlIdleMillis = { 1_200L },
            onProbe = { attempt, _, _, _ -> probes += attempt },
            onStall = { action, videoIdleMs, _, probeCount ->
                stalls += Triple(action, videoIdleMs, probeCount)
            },
            nowNanos = { clock.nanos },
            idleProbeMillis = 10_000L,
            probeResponseMillis = 4_000L,
            controlSilentMillis = 10_000L,
            maxProbes = 2,
        )

        watchdog.start()
        scheduler.advanceAndRunDue(18_000L)

        assertEquals(listOf(1, 2), probes)
        assertEquals(listOf(Triple(VideoIdleWatchdog.StallAction.RECOVER_STREAM, 18_000L, 2)), stalls)
    }

    @Test
    fun cancelPreventsPendingProbesAndStaleTimerCallbacks() {
        val clock = FakeClock()
        val scheduler = FakeScheduler(clock)
        val probes = mutableListOf<Int>()
        val stalls = mutableListOf<VideoIdleWatchdog.StallAction>()

        val watchdog = VideoIdleWatchdog(
            schedule = scheduler::schedule,
            controlIdleMillis = { 50_000L },
            onProbe = { attempt, _, _, _ -> probes += attempt },
            onStall = { action, _, _, _ -> stalls += action },
            nowNanos = { clock.nanos },
            idleProbeMillis = 10_000L,
            probeResponseMillis = 4_000L,
            controlSilentMillis = 10_000L,
            maxProbes = 2,
        )

        watchdog.start()
        watchdog.cancel()
        scheduler.advanceAndRunDue(30_000L)
        // Even if a previously scheduled action slipped past cancellation into the executor,
        // timerGen / active must drop it cleanly.
        scheduler.runPendingStaleTasks()

        assertTrue(probes.isEmpty())
        assertTrue(stalls.isEmpty())
    }
}
