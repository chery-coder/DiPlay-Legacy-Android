package com.shilapi.xcertplay.media

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaAudioBufferTest {
    @Test
    fun `music buffers the chosen delay plus headroom`() {
        // 48 kHz stereo 16-bit = 192 000 bytes/s.
        val plan = MediaAudioBuffer.plan(true, 48_000, 2, minBufferBytes = 7_680, mediaMillis = 500)
        assertEquals(96_000, plan.startBytes)
        assertEquals(134_400, plan.trackBufferBytes)
    }

    @Test
    fun `all streams mapped to media receive the music buffer`() {
        val selection = AudioChannelMapper.map(
            "compatibility", 100, AudioChannelMappingMode.AUTOMOTIVE_BUS,
        )
        val plan = MediaAudioBuffer.plan(selection.channel == AudioChannel.MEDIA,
            48_000, 2, minBufferBytes = 7_680, mediaMillis = 500)
        assertEquals(96_000, plan.startBytes)
    }

    @Test
    fun `calls and prompts keep the low-latency buffer`() {
        val plan = MediaAudioBuffer.plan(false, 16_000, 1, minBufferBytes = 1_280, mediaMillis = 1000)
        assertEquals(4 * 1024, plan.startBytes)
        assertEquals(16 * 1024, plan.trackBufferBytes)
        val guidance = AudioChannelMapper.map("default", 100, AudioChannelMappingMode.AUTOMOTIVE_BUS)
        assertEquals(plan, MediaAudioBuffer.plan(guidance.channel == AudioChannel.MEDIA,
            16_000, 1, minBufferBytes = 1_280, mediaMillis = 1000))
    }

    @Test
    fun `unknown delay falls back to the default`() {
        assertEquals(MediaAudioBuffer.DEFAULT_MILLIS, MediaAudioBuffer.sanitize(250))
        assertEquals(57_600, MediaAudioBuffer.plan(true, 48_000, 2, 7_680, mediaMillis = 42).startBytes)
    }

    @Test
    fun `low latency preset uses compact track buffer while keeping wireless burst backlog ceiling`() {
        val plan = MediaAudioBuffer.plan(true, 48_000, 2, minBufferBytes = 7_680, mediaMillis = 100)
        assertEquals(19_200, plan.startBytes)
        // Compact 200 ms ring buffer (38 400 B at 48 kHz stereo) avoids legacy AudioFlinger
        // ~500 ms startup pre-fill while AudioPacketQueue absorbs ~384–418 ms wireless bursts.
        assertEquals(38_400, plan.trackBufferBytes)
        assertEquals(500L, MediaAudioBuffer.LOW_LATENCY_SYNC_BACKLOG_MS)
        assertEquals(MediaAudioBuffer.LOW_LATENCY_SYNC_BACKLOG_MS, MediaAudioBuffer.syncBacklogLimitMillis(100))
        assertEquals(MediaAudioBuffer.DEFAULT_SYNC_BACKLOG_MS, MediaAudioBuffer.syncBacklogLimitMillis(300))
        assertEquals(MediaAudioBuffer.DEFAULT_SYNC_BACKLOG_MS, MediaAudioBuffer.syncBacklogLimitMillis(1000))
        // Default 300 ms preset keeps 500 ms track buffer unchanged.
        val defaultPlan = MediaAudioBuffer.plan(true, 48_000, 2, minBufferBytes = 7_680, mediaMillis = 300)
        assertEquals(57_600, defaultPlan.startBytes)
        assertEquals(96_000, defaultPlan.trackBufferBytes)
    }

    @Test
    fun `start level stays below a smaller granted buffer`() {
        assertEquals(98_000, MediaAudioBuffer.startBytesFor(192_000, 100_000, 2_048 - 48))
        assertEquals(57_600, MediaAudioBuffer.startBytesFor(57_600, 134_400, 2_048))
        assertEquals(57_600, MediaAudioBuffer.startBytesFor(57_600, 0, 2_048))
    }
}
