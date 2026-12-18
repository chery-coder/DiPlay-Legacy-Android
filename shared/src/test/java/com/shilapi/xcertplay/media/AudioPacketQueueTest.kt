package com.shilapi.xcertplay.media

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class AudioPacketQueueTest {
    @Test fun lowLatencyAndNormalStreamsKeepBurstsAtTheirOwnLimit() {
        for ((buffer, budgetMs) in listOf(100 to 250, 300 to 600, 500 to 600, 1000 to 600)) {
            val trims = mutableListOf<Long>()
            val queue = AudioPacketQueue(48_000, buffer) { trims += it }
            val first = byteArrayOf(1)
            val next = byteArrayOf(2)
            queue.offer(first, 0)
            queue.offer(next, 48 * budgetMs)
            assertEquals(2, queue.size)
            assertEquals(0, queue.dropped)
            assertTrue(trims.isEmpty())
            queue.offer(byteArrayOf(3), 48 * (budgetMs + 1))
            assertEquals(listOf(budgetMs.toLong()), trims)
            assertEquals(1, queue.dropped)
            assertEquals(1, queue.takeDroppedCount())
            assertEquals(0, queue.dropped)
            assertSame(next, queue.poll(0)?.rtp)
            assertEquals(48 * (budgetMs + 1), queue.poll(0)?.sample)
            assertNull(queue.poll(0))
        }
    }

    @Test fun overrunKeepsNewestPacketAndOnlyReportsFirstTrim() {
        val trims = mutableListOf<Long>()
        val queue = AudioPacketQueue(1_000, 300) { trims += it }
        listOf(0, 5, 20, 600, 622, 1_300).forEach { queue.offer(byteArrayOf(), it) }
        assertEquals(listOf(600L), trims)
        assertEquals(5, queue.takeDroppedCount())
        assertEquals(1_300, queue.poll(0)?.sample)
        assertTrue(queue.isEmpty())
    }

    @Test fun boundedEvenWithZeroSampleRateOrDuplicateTimestamps() {
        for (rate in listOf(0, 44_100)) {
            val queue = AudioPacketQueue(rate, 300) {}
            val packets = List(200) { byteArrayOf(it.toByte()) }
            packets.forEach { queue.offer(it, 1) }
            assertEquals(192, queue.size)
            assertEquals(8, queue.takeDroppedCount())
            packets.drop(8).forEach { assertSame(it, queue.poll(0)?.rtp) }
            assertTrue(queue.isEmpty())
        }
    }

    @Test fun signedTimestampWrapPreservesTheRtpInterval() {
        val queue = AudioPacketQueue(1_000, 100) {}
        queue.offer(byteArrayOf(), Int.MAX_VALUE - 49)
        queue.offer(byteArrayOf(), Int.MIN_VALUE + 200)
        assertEquals(2, queue.size)
        queue.offer(byteArrayOf(), Int.MIN_VALUE + 201)
        assertEquals(1, queue.dropped)
        assertEquals(Int.MIN_VALUE + 200, queue.poll(0)?.sample)
        assertEquals(Int.MIN_VALUE + 201, queue.poll(0)?.sample)
    }

    @Test fun waitingAudioWorkerIsInterruptibleAtShutdown() {
        val queue = AudioPacketQueue(48_000, 300) {}
        val entered = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        val worker = thread(isDaemon = true) {
            entered.countDown()
            try {
                queue.poll(30_000)
            } catch (_: InterruptedException) {
                stopped.countDown()
            }
        }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            worker.interrupt()
            assertTrue(stopped.await(5, TimeUnit.SECONDS))
        } finally {
            worker.interrupt()
            worker.join(5_000)
        }
        assertFalse(worker.isAlive)
    }
}
