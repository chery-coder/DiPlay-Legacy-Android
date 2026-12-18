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
    // Wireless CarPlay (type=102 AAC-LC) delivers media in ~384 ms (48 kHz) / ~418 ms (44.1 kHz)
    // 18-packet bursts. Keep the media AudioTrack ring buffer large enough to absorb a full burst
    // even when the driver selects the 100 ms low-latency start threshold.
    const val MIN_MEDIA_TRACK_BUFFER_MILLIS = 500
    private const val MIN_TRACK_BUFFER_BYTES = 16 * 1024
    private const val MIN_START_BUFFER_BYTES = 4 * 1024
    const val DEFAULT_SYNC_BACKLOG_MS = 600L
    // Must strictly exceed a wireless type=102 burst (~384-418 ms) plus startup jitter, otherwise
    // AudioPacketQueue slices packets off every single burst and causes rhythmic audio dropouts.
    const val LOW_LATENCY_SYNC_BACKLOG_MS = DEFAULT_SYNC_BACKLOG_MS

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
        val capacityMillis = maxOf(sanitized + HEADROOM_MILLIS, MIN_MEDIA_TRACK_BUFFER_MILLIS)
        val capacity = (bytesPerSecond * capacityMillis / 1000).toInt()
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
