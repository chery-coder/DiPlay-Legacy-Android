package com.shilapi.xcertplay.media

import com.shilapi.xcertplay.airplay.VideoCodec
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class AndroidMediaSinkTapTest {
    @Test fun browserCastReceivesBothFramePathsAndNoLateCallbacksAfterClose() {
        val sink = AndroidMediaSink()
        val states = mutableListOf<Pair<Int, Boolean>>()
        val codecs = mutableListOf<VideoCodec>()
        val frames = mutableListOf<ByteArray>()
        val config = byteArrayOf(1)
        val first = byteArrayOf(0, 0, 0, 1, 0x41, 1)
        val second = first.copyOf().apply { this[lastIndex] = 2 }
        val tap = object : AndroidMediaSink.RawVideoTap {
            override fun onVideoConfig(type: Int, codec: VideoCodec, codecData: ByteArray) {
                assertEquals(110, type)
                assertSame(config, codecData)
                codecs += codec
            }

            override fun onVideoFrame(type: Int, naluBytes: ByteArray) {
                assertEquals(110, type)
                frames += naluBytes
            }

            override fun onScreenStreamActive(type: Int, active: Boolean) {
                states += type to active
            }
        }
        sink.rawVideoTap = tap
        try {
            sink.onScreenStreamActive(110, true)
            sink.onVideoCodec(110, VideoCodec.H265)
            sink.onVideoConfig(110, config)
            sink.onVideoFrame(110, first)
            sink.onVideoFrame(110, second, 10L, System.nanoTime())
            sink.rawVideoTap = null
            sink.onVideoFrame(110, first)
            sink.rawVideoTap = tap
            sink.onScreenStreamActive(110, false)
            sink.onScreenStreamActive(110, true)
            sink.onVideoConfig(110, config)
        } finally {
            sink.close()
        }
        assertTrue(sink.awaitVideoReleased(5_000))
        sink.onVideoConfig(110, config)
        sink.onVideoFrame(110, second)
        sink.onScreenStreamActive(110, true)

        assertEquals(listOf(110 to true, 110 to false, 110 to true), states)
        assertEquals(listOf(VideoCodec.H265, VideoCodec.H264), codecs)
        assertEquals(2, frames.size)
        assertSame(first, frames[0])
        assertSame(second, frames[1])
    }
}
