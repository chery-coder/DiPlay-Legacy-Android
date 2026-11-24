/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's ICCOA CarLink receiver module (:carlinkreceiver),
 * licensed under the GNU Affero General Public License v3.0 (AGPL-3.0).
 */
package com.shilapi.xcertplay.carlink.receiver

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Lightweight scheduling abstraction so watchdog timers and retry backoffs can run on a single
 * daemon thread in production and deterministically with a fake clock in unit tests.
 */
interface CarLinkScheduler {
    fun interface Cancellable {
        fun cancel()
    }

    fun schedule(delayMs: Long, task: Runnable): Cancellable

    fun shutdown() {}
}

class ExecutorCarLinkScheduler(
    threadName: String = "carlink-session-scheduler",
) : CarLinkScheduler {

    private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, threadName).apply { isDaemon = true }
    }

    override fun schedule(delayMs: Long, task: Runnable): CarLinkScheduler.Cancellable {
        val future = executor.schedule(task, delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
        return CarLinkScheduler.Cancellable { future.cancel(false) }
    }

    override fun shutdown() {
        executor.shutdownNow()
    }
}
