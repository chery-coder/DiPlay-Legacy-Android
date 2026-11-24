/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's ICCOA CarLink receiver module (:carlinkreceiver),
 * licensed under the GNU Affero General Public License v3.0 (AGPL-3.0).
 */
package com.shilapi.xcertplay.carlink.receiver

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class CarLinkSchedulerTest {

    @Test
    fun executorSchedulerExecutesTaskAfterDelay() {
        val scheduler = ExecutorCarLinkScheduler("test-scheduler")
        val latch = CountDownLatch(1)
        val executed = AtomicBoolean(false)

        try {
            scheduler.schedule(20L) {
                executed.set(true)
                latch.countDown()
            }
            assertTrue("Task should execute within 1 second", latch.await(1, TimeUnit.SECONDS))
            assertTrue(executed.get())
        } finally {
            scheduler.shutdown()
        }
    }

    @Test
    fun executorSchedulerCanCancelPendingTask() {
        val scheduler = ExecutorCarLinkScheduler("test-cancel-scheduler")
        val executed = AtomicBoolean(false)

        try {
            val cancellable = scheduler.schedule(200L) {
                executed.set(true)
            }
            cancellable.cancel()
            Thread.sleep(300L)
            assertFalse("Cancelled task must not run", executed.get())
        } finally {
            scheduler.shutdown()
        }
    }

    @Test
    fun executorSchedulerShutdownIsIdempotent() {
        val scheduler = ExecutorCarLinkScheduler("test-shutdown-scheduler")
        scheduler.shutdown()
        scheduler.shutdown()
    }
}
