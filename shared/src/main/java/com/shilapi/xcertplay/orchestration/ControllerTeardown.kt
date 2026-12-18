package com.shilapi.xcertplay.orchestration

import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Owns the shutdown barrier and deadlines. Never wait for stalled device I/O on the main thread. */
internal class ControllerTeardown(
    private val diagnostic: (String) -> Unit,
    private val log: (String) -> Unit,
    private val logError: (String, Throwable) -> Unit,
    private val resourceTimeoutMillis: Long = TEARDOWN_RESOURCE_TIMEOUT_MILLIS,
) {
    private val teardownComplete = CountDownLatch(1)

    fun finish(executor: ExecutorService, teardownStarted: Long, closeResources: () -> Unit) {
        Thread(
            {
                try {
                    closeResources()
                } finally {
                    executor.shutdownNow()
                    var executorTerminated = false
                    try {
                        executorTerminated = executor.awaitTermination(EXECUTOR_CLOSE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                    diagnostic(
                        "teardown end elapsedMs=${elapsedMillis(teardownStarted)} " +
                            "executorTerminated=$executorTerminated",
                    )
                    teardownComplete.countDown()
                }
            },
            "xcertplay-controller-teardown",
        ).apply {
            isDaemon = true
            start()
        }
    }

    fun awaitClosed(timeoutMillis: Long): Boolean {
        require(timeoutMillis >= 0) { "timeoutMillis must not be negative" }
        return try {
            teardownComplete.await(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    fun closeBestEffort(name: String, close: () -> Unit) {
        val started = System.nanoTime()
        val completed = AtomicBoolean(false)
        var timedOut = false
        // Issue #281: a close can block indefinitely on a dead channel (e.g. the
        // wireless stack closing an RFCOMM channel whose peer is gone). Teardown ran
        // every close inline on one thread, so a single stuck resource wedged the
        // whole teardown: no "teardown end" line, the session executor never shut
        // down, and the app could not start again. Bound each close; a stuck one is
        // abandoned on its daemon thread as a zombie and teardown moves on.
        val done = CountDownLatch(1)
        val worker = Thread(
            {
                try {
                    close()
                    completed.set(true)
                } catch (error: Throwable) {
                    logError("$name teardown failed", error)
                } finally {
                    done.countDown()
                }
            },
            "xcertplay-teardown-close",
        )
        worker.isDaemon = true
        worker.start()
        try {
            if (!done.await(resourceTimeoutMillis, TimeUnit.MILLISECONDS)) {
                timedOut = true
                log("$name teardown timed out; abandoning the stuck close")
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            diagnostic(
                "teardown resource=$name completed=${completed.get()} timedOut=$timedOut " +
                    "elapsedMs=${elapsedMillis(started)}",
            )
        }
    }

    private fun elapsedMillis(startedNanos: Long): Long =
        ((System.nanoTime() - startedNanos) / 1_000_000L).coerceAtLeast(0)

    companion object {
        private const val EXECUTOR_CLOSE_TIMEOUT_MILLIS = 2_000L
        /** Issue #281: per-resource bound for teardown closes; a stuck close is abandoned. */
        private const val TEARDOWN_RESOURCE_TIMEOUT_MILLIS = 3_000L
    }
}
