package com.shilapi.xcertplay.orchestration

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ControllerTeardownTest {
    @Test fun shutdownWaitsForCleanupAndExecutorBeforeSignallingCompletion() {
        val worker = Executors.newSingleThreadExecutor()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val diagnostics = CopyOnWriteArrayList<String>()
        val teardown = ControllerTeardown({ diagnostics.add(it) }, {}, { _, _ -> })
        try {
            teardown.finish(worker, System.nanoTime()) {
                started.countDown()
                release.await()
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertFalse(teardown.awaitClosed(0))
            assertFalse(worker.isShutdown)
            release.countDown()
            assertTrue(teardown.awaitClosed(5_000))
            assertTrue(worker.isTerminated)
            assertTrue(diagnostics.single().contains("executorTerminated=true"))
        } finally {
            release.countDown()
            worker.shutdownNow()
        }
    }

    @Test fun aBlockedResourceCannotPreventTheNextCloseOrTheShutdownBarrier() {
        val worker = Executors.newSingleThreadExecutor()
        val unblock = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val next = AtomicBoolean()
        val messages = CopyOnWriteArrayList<String>()
        val diagnostics = CopyOnWriteArrayList<String>()
        val teardown = ControllerTeardown(
            { diagnostics.add(it) }, { messages.add(it) }, { _, _ -> }, resourceTimeoutMillis = 250,
        )
        try {
            teardown.finish(worker, System.nanoTime()) {
                teardown.closeBestEffort("USB") {
                    try { unblock.await() } finally { finished.countDown() }
                }
                teardown.closeBestEffort("MFi") { next.set(true) }
            }
            assertTrue(teardown.awaitClosed(5_000))
            assertTrue(next.get())
            assertFalse(finished.await(0, TimeUnit.MILLISECONDS))
            assertTrue(messages.any { it.contains("USB teardown timed out") })
            assertTrue(diagnostics.first().contains("resource=USB completed=false timedOut=true"))
            assertTrue(diagnostics.last().contains("executorTerminated=true"))
        } finally {
            unblock.countDown()
            worker.shutdownNow()
            assertTrue(finished.await(5, TimeUnit.SECONDS))
        }
    }

    @Test fun aCloseFailureIsReportedOnceAndDoesNotAbortLaterResources() {
        val error = IOException("already disconnected")
        val failures = CopyOnWriteArrayList<Pair<String, Throwable>>()
        val diagnostics = mutableListOf<String>()
        val teardown = ControllerTeardown({ diagnostics.add(it) }, {}, { message, cause -> failures.add(message to cause) })
        teardown.closeBestEffort("wireless") { throw error }
        teardown.closeBestEffort("location") { }
        assertEquals("wireless teardown failed", failures.single().first)
        assertSame(error, failures.single().second)
        assertTrue(diagnostics[0].contains("resource=wireless completed=false timedOut=false"))
        assertTrue(diagnostics[1].contains("resource=location completed=true timedOut=false"))
    }

    @Test fun interruptedWaitPreservesInterruptAndDoesNotReportCompletion() {
        val teardown = ControllerTeardown({}, {}, { _, _ -> })
        assertThrows(IllegalArgumentException::class.java) { teardown.awaitClosed(-1L) }
        Thread.currentThread().interrupt()
        try {
            assertFalse(teardown.awaitClosed(1_000))
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
        assertFalse(teardown.awaitClosed(0))
    }
}
