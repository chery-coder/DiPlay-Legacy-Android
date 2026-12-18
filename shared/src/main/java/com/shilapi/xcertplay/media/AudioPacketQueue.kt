package com.shilapi.xcertplay.media

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bounded bridge between the RTP receiver and the single audio worker. Timestamps are
 * in stream samples. Subtract before widening so a 32-bit RTP clock wrap stays continuous.
 */
internal class AudioPacketQueue(
    private val sampleRate: Int,
    mediaBufferMillis: Int,
    private val onFirstTrim: (Long) -> Unit,
) {
    data class Packet(val rtp: ByteArray, val sample: Int)

    private val queue = LinkedBlockingQueue<Packet>(MAX_QUEUED_PACKETS)
    private val backlogLimitMs = MediaAudioBuffer.syncBacklogLimitMillis(mediaBufferMillis)
    private val packetsDropped = AtomicInteger()
    private val reportedTrim = AtomicBoolean()

    val size: Int get() = queue.size
    val dropped: Int get() = packetsDropped.get()
    fun takeDroppedCount(): Int = packetsDropped.getAndSet(0)

    fun isEmpty(): Boolean = queue.isEmpty()

    fun poll(timeoutMillis: Long): Packet? = queue.poll(timeoutMillis, TimeUnit.MILLISECONDS)

    fun offer(rtp: ByteArray, sample: Int) {
        // Drop the oldest packets when sustained decoder starvation builds excessive
        // latency. Keep complete bursts after a brief Wi-Fi gap inside the time budget.
        var trimmedBacklog = false
        if (sampleRate > 0) {
            var guard = 0
            while (guard++ < MAX_QUEUED_PACKETS) {
                val head = queue.peek() ?: break
                val backlogMs = (sample - head.sample).toLong() * 1_000L / sampleRate
                if (backlogMs <= backlogLimitMs) break
                if (queue.poll() == null) break
                packetsDropped.incrementAndGet()
                trimmedBacklog = true
            }
        }
        if (!queue.offer(Packet(rtp, sample))) {
            // Hard cap raced: make room from the oldest end, never the newest.
            // Exactly one packet is lost either way (the polled oldest, or the
            // incoming one if a racing submitter refilled the slot).
            queue.poll()
            queue.offer(Packet(rtp, sample))
            packetsDropped.incrementAndGet()
            trimmedBacklog = true
        }
        if (trimmedBacklog && reportedTrim.compareAndSet(false, true)) onFirstTrim(backlogLimitMs)
    }

    private companion object {
        // Holds a burst after a Wi-Fi gap (~4 s of AAC) instead of dropping it.
        const val MAX_QUEUED_PACKETS = 192
    }
}
