package com.shilapi.xcertplay.media

import com.shilapi.xcertplay.airplay.AudioCodecKind
import com.shilapi.xcertplay.airplay.AudioFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmGainRamperTest {
    private fun constantStereoPcm(frames: Int, value: Short): ByteArray {
        val out = ByteArray(frames * 4)
        val lo = (value.toInt() and 0xff).toByte()
        val hi = ((value.toInt() shr 8) and 0xff).toByte()
        var i = 0
        while (i < out.size) {
            out[i] = lo
            out[i + 1] = hi
            i += 2
        }
        return out
    }

    private fun readSample(buf: ByteArray, sampleIndex: Int): Short {
        val i = sampleIndex * 2
        return ((buf[i].toInt() and 0xff) or (buf[i + 1].toInt() shl 8)).toShort()
    }

    @Test
    fun unityGainLeavesBufferUntouched() {
        val ramper = PcmGainRamper(initialVolumePercent = 100)
        val buf = constantStereoPcm(64, 10_000)
        val expected = buf.copyOf()
        ramper.processPcm16(buf, 0, buf.size, sampleRate = 48_000, channels = 2)
        assertArrayEquals(expected, buf)
    }

    @Test
    fun zeroPercentMutesBufferCompletely() {
        val ramper = PcmGainRamper(initialVolumePercent = 0)
        val buf = constantStereoPcm(64, 12_000)
        ramper.processPcm16(buf, 0, buf.size, sampleRate = 48_000, channels = 2)
        assertTrue(buf.all { it == 0.toByte() })
    }

    @Test
    fun sliderChangeRampsSmoothlyWithoutStepJump() {
        val ramper = PcmGainRamper(initialVolumePercent = 100)
        ramper.setUserVolumePercent(50, rampMs = 20) // 960 frames at 48 kHz
        val buf = constantStereoPcm(1000, 10_000)
        ramper.processPcm16(buf, 0, buf.size, sampleRate = 48_000, channels = 2)

        val firstLeft = readSample(buf, 0).toInt()
        val firstRight = readSample(buf, 1).toInt()
        val midLeft = readSample(buf, 480 * 2).toInt()
        val lastLeft = readSample(buf, 999 * 2).toInt()

        // Stereo channels share identical gain per frame
        assertEquals(firstLeft, firstRight)
        // Smooth transition rather than an immediate jump to 5000
        assertTrue("Expected gradual start near 10000, got $firstLeft", firstLeft in 9900..10000)
        assertTrue("Expected midpoint near 7500, got $midLeft", midLeft in 7400..7600)
        assertEquals(5000, lastLeft)
        assertEquals(0.5, ramper.currentGain(), 1e-4)
    }

    @Test
    fun duckAndUnduckComposeWithUserVolumeAndRampSmoothly() {
        val ramper = PcmGainRamper(initialVolumePercent = 120)
        assertEquals(1.2, ramper.currentGain(), 1e-4)

        // Duck to 0.2 over 50 ms (2400 frames at 48 kHz) -> target = 0.24
        ramper.setDuckGain(0.2, rampMs = 50)
        val duckBuf = constantStereoPcm(2500, 10_000)
        ramper.processPcm16(duckBuf, 0, duckBuf.size, sampleRate = 48_000, channels = 2)
        assertEquals(0.24, ramper.currentGain(), 1e-4)
        assertEquals(2400, readSample(duckBuf, 2499 * 2).toInt())

        // Unduck back to 1.0 over 50 ms -> target = 1.20
        ramper.setDuckGain(1.0, rampMs = 50)
        val unduckBuf = constantStereoPcm(2500, 10_000)
        ramper.processPcm16(unduckBuf, 0, unduckBuf.size, sampleRate = 48_000, channels = 2)
        assertEquals(1.2, ramper.currentGain(), 1e-4)
        assertEquals(12_000, readSample(unduckBuf, 2499 * 2).toInt())
    }

    @Test
    fun resolveVolumePercentMapsAllFourChannelsIncludingType101Default() {
        fun fmt(type: Int, audioType: String) = AudioFormat(
            codec = AudioCodecKind.LPCM,
            sampleRate = 48_000,
            channels = 2,
            payloadType = type,
            audioType = audioType,
        )
        assertEquals(70, AndroidMediaSink.resolveVolumePercent(fmt(102, "media"), 70, 80, 90, 110))
        assertEquals(80, AndroidMediaSink.resolveVolumePercent(fmt(101, "default"), 70, 80, 90, 110))
        assertEquals(80, AndroidMediaSink.resolveVolumePercent(fmt(100, "alert"), 70, 80, 90, 110))
        assertEquals(90, AndroidMediaSink.resolveVolumePercent(fmt(100, "telephony"), 70, 80, 90, 110))
        assertEquals(110, AndroidMediaSink.resolveVolumePercent(fmt(100, "speechRecognition"), 70, 80, 90, 110))
        assertEquals(110, AndroidMediaSink.resolveVolumePercent(fmt(100, "assistant"), 70, 80, 90, 110))
    }
}
