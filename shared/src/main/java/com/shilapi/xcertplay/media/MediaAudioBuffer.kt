package com.shilapi.xcertplay.media

/**
 * Jitter buffer for streams mapped to the media channel. Wireless CarPlay delivers audio over the same Wi-Fi link as
 * video; radio gaps of several hundred milliseconds are normal, so music needs a buffer that
 * outlasts them. Calls, Siri and navigation prompts keep the small low-latency buffer.
 */
object MediaAudioBuffer {
    const val LOW_LATENCY_MILLIS = 100
    const val DEFAULT_MILLIS = 300
    val presets = listOf(LOW_LATENCY_MILLIS, DEFAULT_MILLIS, 500, 1000)

    private const val HEADROOM_MILLIS = 200 // room above the start level so bursts after a gap fit
    // For the 100 ms low-latency preset, keep the AudioTrack ring buffer compact (200 ms) instead
    // of 500 ms: on legacy Android 6.0 / AudioFlinger head units, a 500 ms track delays hardware
    // start by ~500 ms and blocks write() in ~250 ms chunks, locking in ~400 ms of standing
    // latency even when startBytes is 100 ms. Wireless 384–418 ms bursts are safely absorbed by
    // AudioPacketQueue (500 ms backlog cap) and drained into the 200 ms track without dropping.
    private const val LOW_LATENCY_HEADROOM_MILLIS = 100
    private const val MIN_TRACK_BUFFER_BYTES = 16 * 1024
    private const val MIN_START_BUFFER_BYTES = 4 * 1024
    const val DEFAULT_SYNC_BACKLOG_MS = 600L
    // Strictly exceeds a wireless type=102 18-packet burst (~384 ms @ 48 kHz / ~418 ms @ 44.1 kHz)
    // plus jitter so steady-state packets never drop, while trimming oversized (~750 ms) initial
    // startup pre-roll that would otherwise lock in a permanent standing latency floor.
    const val LOW_LATENCY_SYNC_BACKLOG_MS = 500L

    fun sanitize(millis: Int): Int = millis.takeIf { it in presets } ?: DEFAULT_MILLIS

    /** Pre-decode backlog ceiling; must remain above wireless CarPlay media burst spans. */
    fun syncBacklogLimitMillis(mediaMillis: Int): Long =
        if (sanitize(mediaMillis) <= LOW_LATENCY_MILLIS) LOW_LATENCY_SYNC_BACKLOG_MS else DEFAULT_SYNC_BACKLOG_MS

    data class Plan(val trackBufferBytes: Int, val startBytes: Int)

    /** AudioTrack capacity and the amount to queue before play() for one output stream. */
    fun plan(isMedia: Boolean, sampleRate: Int, channels: Int, minBufferBytes: Int, mediaMillis: Int): Plan {
        val lowLatency = Plan(
            trackBufferBytes = maxOf(minBufferBytes * 4, MIN_TRACK_BUFFER_BYTES),
            startBytes = maxOf(minBufferBytes, MIN_START_BUFFER_BYTES),
        )
        if (!isMedia) return lowLatency
        val sanitized = sanitize(mediaMillis)
        val bytesPerSecond = sampleRate.toLong() * channels.coerceIn(1, 2) * 2
        val start = (bytesPerSecond * sanitized / 1000).toInt()
        val headroom = if (sanitized <= LOW_LATENCY_MILLIS) LOW_LATENCY_HEADROOM_MILLIS else HEADROOM_MILLIS
        val capacity = (bytesPerSecond * (sanitized + headroom) / 1000).toInt()
        return Plan(
            trackBufferBytes = maxOf(capacity, lowLatency.trackBufferBytes),
            startBytes = maxOf(start, lowLatency.startBytes),
        )
    }

    /**
     * The device may grant a smaller AudioTrack than requested. Writes block while the track is
     * paused and full, so the start level must stay below the real capacity or play() never runs.
     */
    fun startBytesFor(plannedStartBytes: Int, actualCapacityBytes: Int, writeChunkBytes: Int): Int {
        if (actualCapacityBytes <= 0) return plannedStartBytes
        return minOf(plannedStartBytes, actualCapacityBytes - writeChunkBytes).coerceAtLeast(writeChunkBytes)
    }
}
