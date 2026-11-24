/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's ICCOA CarLink receiver module (:carlinkreceiver),
 * licensed under the GNU Affero General Public License v3.0 (AGPL-3.0).
 * Informed by PiggyBackBayonet/MiAuto (AGPL-3.0) 30-second re-broadcast watchdog.
 */
package com.shilapi.xcertplay.carlink.receiver

import com.shilapi.xcertplay.carlink.contract.CarLinkState

/**
 * 30-second unconnected BLE re-broadcast watchdog.
 *
 * When a phone user accidentally dismisses the CarWith / Car+ / Jovi InCar pairing popup, the
 * phone will not show it again until BLE advertising cycles. This watchdog performs a periodic
 * `stopAdvertising -> startAdvertising` cycle every [intervalMs] (default 30,000 ms) ONLY while
 * the session is awaiting connection ([CarLinkState.ADVERTISING] or [CarLinkState.PAIRING]).
 *
 * The moment the session enters [CarLinkState.CONNECTING] or [CarLinkState.PROJECTING], the
 * watchdog suspends immediately and MUST NEVER interrupt an active session.
 */
class CarLinkBroadcastWatchdog(
    private val scheduler: CarLinkScheduler,
    private val intervalMs: Long = DEFAULT_INTERVAL_MS,
    private val stateProvider: () -> CarLinkState,
    private val onRebroadcast: () -> Unit,
) {
    private var pending: CarLinkScheduler.Cancellable? = null
    private var armed: Boolean = false
    private var rebroadcastCount: Int = 0

    @Synchronized
    fun onStateChanged(state: CarLinkState) {
        if (state.isAwaitingConnection) {
            armIfNeeded()
        } else {
            // Immediately suspend on CONNECTING, PROJECTING, IDLE, or ERROR.
            disarm()
        }
    }

    @Synchronized
    fun isArmed(): Boolean = armed

    @Synchronized
    fun rebroadcastCount(): Int = rebroadcastCount

    @Synchronized
    fun stop() {
        disarm()
    }

    private fun armIfNeeded() {
        if (armed) return
        armed = true
        scheduleNext()
    }

    private fun scheduleNext() {
        pending?.cancel()
        pending = scheduler.schedule(intervalMs) {
            val shouldCycle = synchronized(this) {
                if (!armed) return@synchronized false
                val current = stateProvider()
                if (!current.isAwaitingConnection) {
                    disarm()
                    return@synchronized false
                }
                rebroadcastCount += 1
                true
            }
            if (shouldCycle) {
                onRebroadcast()
                synchronized(this) {
                    if (armed && stateProvider().isAwaitingConnection) {
                        scheduleNext()
                    } else {
                        disarm()
                    }
                }
            }
        }
    }

    private fun disarm() {
        armed = false
        pending?.cancel()
        pending = null
    }

    companion object {
        const val DEFAULT_INTERVAL_MS = 30_000L
    }
}
