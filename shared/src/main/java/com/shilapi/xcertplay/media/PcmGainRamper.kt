package com.shilapi.xcertplay.media

import java.util.Arrays
import kotlin.math.abs

/**
 * Pure PCM16LE per-frame linear gain ramper.
 *
 * Smoothly interpolates between gain changes caused by live Settings volume sliders
 * and CarPlay `duckAudio` / `unduckAudio` commands so transitions never click or pop.
 */
class PcmGainRamper(
    initialVolumePercent: Int = 100,
    initialDuckGain: Double = 1.0,
) {
    private val lock = Any()
    private var userGain: Double = initialVolumePercent.coerceIn(MIN_VOLUME_PERCENT, MAX_VOLUME_PERCENT) / 100.0
    private var duckGain: Double = initialDuckGain.coerceIn(0.0, 1.0)
    private var targetGain: Double = userGain * duckGain
    private var currentGain: Double = targetGain
    private var pendingRampMs: Int = 0
    private var rampStepPerFrame: Double = 0.0
    private var remainingRampFrames: Int = 0

    fun currentGain(): Double = synchronized(lock) { currentGain }

    fun targetGain(): Double = synchronized(lock) { targetGain }

    fun setUserVolumePercent(percent: Int, rampMs: Int = DEFAULT_SLIDER_RAMP_MS) {
        synchronized(lock) {
            userGain = percent.coerceIn(MIN_VOLUME_PERCENT, MAX_VOLUME_PERCENT) / 100.0
            updateTargetLocked(rampMs)
        }
    }

    fun setDuckGain(gain: Double, rampMs: Int = DEFAULT_DUCK_RAMP_MS) {
        synchronized(lock) {
            duckGain = gain.coerceIn(0.0, 1.0)
            updateTargetLocked(rampMs)
        }
    }

    private fun updateTargetLocked(rampMs: Int) {
        val nextTarget = userGain * duckGain
        if (abs(nextTarget - targetGain) < EPSILON && remainingRampFrames == 0 && abs(nextTarget - currentGain) < EPSILON) {
            targetGain = nextTarget
            currentGain = nextTarget
            return
        }
        targetGain = nextTarget
        pendingRampMs = rampMs.coerceIn(0, MAX_RAMP_MS)
        remainingRampFrames = -1 // Armed: compute exact step count using actual stream sampleRate
    }

    /**
     * Scales signed 16-bit little-endian PCM frames in-place.
     * Each frame contains [channels] interleaved samples, all sharing the same gain step.
     */
    fun processPcm16(
        data: ByteArray,
        offset: Int,
        length: Int,
        sampleRate: Int,
        channels: Int,
    ) {
        val safeChannels = channels.coerceAtLeast(1)
        val frameBytes = safeChannels * 2
        if (length < frameBytes) return
        val frameCount = length / frameBytes
        val safeSampleRate = sampleRate.coerceAtLeast(8000)

        var gain: Double
        var target: Double
        var step: Double
        var remFrames: Int

        synchronized(lock) {
            target = targetGain
            if (remainingRampFrames < 0) {
                val frames = ((safeSampleRate.toLong() * pendingRampMs) / 1000L).toInt()
                if (frames <= 0 || abs(target - currentGain) < EPSILON) {
                    currentGain = target
                    remainingRampFrames = 0
                    rampStepPerFrame = 0.0
                } else {
                    remainingRampFrames = frames
                    rampStepPerFrame = (target - currentGain) / frames.toDouble()
                }
            }
            gain = currentGain
            step = rampStepPerFrame
            remFrames = remainingRampFrames
        }

        // Fast paths when gain is steady across the entire buffer.
        if (remFrames == 0) {
            if (abs(gain - 1.0) < EPSILON) return
            if (gain <= EPSILON) {
                Arrays.fill(data, offset, offset + length, 0.toByte())
                return
            }
            val end = offset + frameCount * frameBytes
            var i = offset
            while (i < end) {
                val sample = (data[i].toInt() and 0xff) or (data[i + 1].toInt() shl 8)
                val scaled = (sample * gain).toInt().coerceIn(-32768, 32767)
                data[i] = (scaled and 0xff).toByte()
                data[i + 1] = ((scaled shr 8) and 0xff).toByte()
                i += 2
            }
            return
        }

        // Linear per-frame ramp path.
        var pos = offset
        for (f in 0 until frameCount) {
            if (remFrames > 0) {
                gain += step
                remFrames--
                if (remFrames == 0) {
                    gain = target
                }
            }
            for (c in 0 until safeChannels) {
                val sample = (data[pos].toInt() and 0xff) or (data[pos + 1].toInt() shl 8)
                val scaled = (sample * gain).toInt().coerceIn(-32768, 32767)
                data[pos] = (scaled and 0xff).toByte()
                data[pos + 1] = ((scaled shr 8) and 0xff).toByte()
                pos += 2
            }
        }

        synchronized(lock) {
            // Only write back ramp state if no concurrent target update re-armed us.
            if (remainingRampFrames >= 0 && abs(targetGain - target) < EPSILON) {
                currentGain = gain
                remainingRampFrames = remFrames
                if (remFrames == 0) rampStepPerFrame = 0.0
            }
        }
    }

    companion object {
        const val MIN_VOLUME_PERCENT = 0
        const val MAX_VOLUME_PERCENT = 150
        const val DEFAULT_SLIDER_RAMP_MS = 30
        const val DEFAULT_DUCK_RAMP_MS = 150
        const val MIN_DUCK_RAMP_MS = 20
        const val MAX_RAMP_MS = 1000
        private const val EPSILON = 1e-6
    }
}
