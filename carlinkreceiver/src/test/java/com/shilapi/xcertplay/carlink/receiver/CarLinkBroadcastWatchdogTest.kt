package com.shilapi.xcertplay.carlink.receiver

import com.shilapi.xcertplay.carlink.contract.CarLinkState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

internal class FakeCarLinkScheduler : CarLinkScheduler {
    data class Entry(
        val runAtMs: Long,
        val task: Runnable,
        var cancelled: Boolean = false,
    )

    var nowMs: Long = 0L
        private set

    private val entries = mutableListOf<Entry>()

    override fun schedule(delayMs: Long, task: Runnable): CarLinkScheduler.Cancellable {
        val entry = Entry(nowMs + delayMs, task)
        entries.add(entry)
        return CarLinkScheduler.Cancellable { entry.cancelled = true }
    }

    fun advanceBy(deltaMs: Long) {
        val target = nowMs + deltaMs
        while (true) {
            val next = entries
                .filter { !it.cancelled && it.runAtMs <= target }
                .minByOrNull { it.runAtMs }
                ?: break
            entries.remove(next)
            nowMs = next.runAtMs
            next.task.run()
        }
        nowMs = target
    }
}

class CarLinkBroadcastWatchdogTest {

    @Test
    fun cyclesAdvertisingEvery30SecondsWhileUnconnected() {
        val scheduler = FakeCarLinkScheduler()
        var state = CarLinkState.ADVERTISING
        var cycles = 0

        val watchdog = CarLinkBroadcastWatchdog(
            scheduler = scheduler,
            intervalMs = 30_000L,
            stateProvider = { state },
            onRebroadcast = { cycles += 1 },
        )

        watchdog.onStateChanged(state)
        assertTrue(watchdog.isArmed())

        scheduler.advanceBy(29_999L)
        assertEquals(0, cycles)

        scheduler.advanceBy(1L)
        assertEquals(1, cycles)

        scheduler.advanceBy(60_000L)
        assertEquals(3, cycles)
        assertEquals(3, watchdog.rebroadcastCount())
    }

    @Test
    fun suspendsImmediatelyInConnectingAndProjectingStates() {
        val scheduler = FakeCarLinkScheduler()
        var state = CarLinkState.ADVERTISING
        var cycles = 0

        val watchdog = CarLinkBroadcastWatchdog(
            scheduler = scheduler,
            intervalMs = 30_000L,
            stateProvider = { state },
            onRebroadcast = { cycles += 1 },
        )

        watchdog.onStateChanged(CarLinkState.ADVERTISING)
        scheduler.advanceBy(15_000L)

        // Transition to CONNECTING must disarm immediately and never fire.
        state = CarLinkState.CONNECTING
        watchdog.onStateChanged(state)
        assertFalse(watchdog.isArmed())

        scheduler.advanceBy(120_000L)
        assertEquals(0, cycles)

        // PROJECTING also keeps watchdog disarmed.
        state = CarLinkState.PROJECTING
        watchdog.onStateChanged(state)
        scheduler.advanceBy(120_000L)
        assertEquals(0, cycles)
    }
}
