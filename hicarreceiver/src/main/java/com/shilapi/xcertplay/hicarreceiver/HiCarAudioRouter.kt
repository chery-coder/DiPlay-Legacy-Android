/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's :hicarreceiver module (OpenHC Huawei HiCar integration).
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 * References GGBondLab/OpenHC (https://github.com/GGBondLab/OpenHC) and
 * LinkeZhang/OpenHC (https://github.com/LinkeZhang/OpenHC).
 */
package com.shilapi.xcertplay.hicarreceiver

/**
 * Dual-channel audio router with lazy focus acquisition for Huawei HiCar.
 *
 * - Separates music ([HiCarAudioChannel.MEDIA]), navigation TTS ([HiCarAudioChannel.NAVIGATION]),
 *   and voice call ([HiCarAudioChannel.VOICE_CALL]) streams using DiPlay's configurable stream
 *   channel numbers (e.g. `STREAM_MUSIC = 3`, BYD navigation stream `11` or `STREAM_NOTIFICATION = 5`).
 * - **Lazy audio focus**: never steals head-unit audio focus when HiCar opens an idle screen;
 *   focus is acquired only when actual non-silent PCM packets arrive on `MEDIA`, and released
 *   automatically after [idleReleaseTimeoutMs] of silence or on [reset].
 */
class HiCarAudioRouter(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val idleReleaseTimeoutMs: Long = DEFAULT_IDLE_RELEASE_MS,
    private val onRequestMediaFocus: () -> Boolean = { true },
    private val onAbandonMediaFocus: () -> Unit = {},
) {
    data class AudioStats(
        val mediaChunks: Long,
        val navigationChunks: Long,
        val voiceCallChunks: Long,
        val silentMediaChunks: Long,
        val mediaFocusHeld: Boolean,
        val mediaStreamType: Int,
        val navigationStreamType: Int,
    )

    private val lock = Any()
    private val configs = LinkedHashMap<HiCarAudioChannel, HiCarAudioConfig>()

    private var mediaChunks = 0L
    private var navigationChunks = 0L
    private var voiceCallChunks = 0L
    private var silentMediaChunks = 0L
    private var mediaFocusRequested = false
    private var mediaFocusHeld = false
    private var lastActiveMediaMs = 0L
    private var ducked = false
    private var muted = false

    init {
        configs[HiCarAudioChannel.MEDIA] = HiCarAudioConfig(
            channel = HiCarAudioChannel.MEDIA,
            sampleRateHz = 48_000,
            channelCount = 2,
            streamType = DEFAULT_MEDIA_STREAM,
        )
        configs[HiCarAudioChannel.NAVIGATION] = HiCarAudioConfig(
            channel = HiCarAudioChannel.NAVIGATION,
            sampleRateHz = 16_000,
            channelCount = 1,
            streamType = DEFAULT_NAVIGATION_STREAM,
        )
        configs[HiCarAudioChannel.VOICE_CALL] = HiCarAudioConfig(
            channel = HiCarAudioChannel.VOICE_CALL,
            sampleRateHz = 16_000,
            channelCount = 1,
            streamType = DEFAULT_VOICE_CALL_STREAM,
        )
    }

    fun configureChannel(config: HiCarAudioConfig) {
        synchronized(lock) {
            configs[config.channel] = config
        }
    }

    fun configFor(channel: HiCarAudioChannel): HiCarAudioConfig = synchronized(lock) {
        configs.getValue(channel)
    }

    fun setDucking(duck: Boolean) {
        synchronized(lock) { ducked = duck }
    }

    fun setMuted(mute: Boolean) {
        synchronized(lock) {
            muted = mute
            // A grant may arrive later than requestAudioFocus(), e.g. after a native call.
            mediaFocusHeld = mediaFocusRequested && !mute
        }
    }

    fun isDucked(): Boolean = synchronized(lock) { ducked }
    fun isMuted(): Boolean = synchronized(lock) { muted }

    fun mediaGain(): Float = synchronized(lock) {
        when {
            muted || !mediaFocusHeld -> 0f
            ducked -> 0.25f
            else -> 1f
        }
    }

    /**
     * Records an incoming PCM audio packet on [channel] and applies lazy media focus policy.
     * Returns true if the packet should be played out (not muted and non-empty).
     */
    fun onPcmPacket(channel: HiCarAudioChannel, pcm: ByteArray, offset: Int = 0, length: Int = pcm.size - offset): Boolean {
        if (length <= 0 || offset < 0 || offset > pcm.size - length) return false
        val hasAudioEnergy = hasNonZeroSample(pcm, offset, length)
        val now = clockMs()
        var needRequestFocus = false

        synchronized(lock) {
            when (channel) {
                HiCarAudioChannel.MEDIA -> {
                    if (hasAudioEnergy) {
                        lastActiveMediaMs = now
                        if (!mediaFocusRequested) {
                            // One request per burst. Do not fight a call or an OEM prompt
                            // for focus on every decoded audio packet.
                            mediaFocusRequested = true
                            needRequestFocus = true
                        }
                    } else {
                        silentMediaChunks++
                    }
                }
                HiCarAudioChannel.NAVIGATION -> {
                    navigationChunks++
                }
                HiCarAudioChannel.VOICE_CALL -> {
                    voiceCallChunks++
                }
            }
        }

        if (needRequestFocus) {
            val granted = runCatching { onRequestMediaFocus() }.getOrDefault(false)
            synchronized(lock) {
                if (granted && mediaFocusRequested && !muted) mediaFocusHeld = true
            }
        }

        return synchronized(lock) {
            when (channel) {
                HiCarAudioChannel.MEDIA -> {
                    val audible = mediaFocusHeld && !muted && hasAudioEnergy
                    if (audible) mediaChunks++
                    audible
                }
                HiCarAudioChannel.NAVIGATION,
                HiCarAudioChannel.VOICE_CALL -> true
            }
        }
    }

    /**
     * Releases media audio focus if no active media PCM has arrived within [idleReleaseTimeoutMs].
     */
    fun checkIdleFocusRelease(): Boolean {
        synchronized(lock) {
            if (!mediaFocusRequested || clockMs() - lastActiveMediaMs < idleReleaseTimeoutMs) return false
            mediaFocusRequested = false
            mediaFocusHeld = false
            muted = false
            ducked = false
        }
        runCatching { onAbandonMediaFocus() }
        return true
    }

    fun stats(): AudioStats = synchronized(lock) {
        AudioStats(
            mediaChunks = mediaChunks,
            navigationChunks = navigationChunks,
            voiceCallChunks = voiceCallChunks,
            silentMediaChunks = silentMediaChunks,
            mediaFocusHeld = mediaFocusHeld,
            mediaStreamType = configs.getValue(HiCarAudioChannel.MEDIA).streamType,
            navigationStreamType = configs.getValue(HiCarAudioChannel.NAVIGATION).streamType,
        )
    }

    fun reset() {
        val requested = synchronized(lock) {
            val wasRequested = mediaFocusRequested
            mediaFocusRequested = false
            mediaFocusHeld = false
            mediaChunks = 0L
            navigationChunks = 0L
            voiceCallChunks = 0L
            silentMediaChunks = 0L
            lastActiveMediaMs = 0L
            ducked = false
            muted = false
            wasRequested
        }
        if (requested) {
            runCatching { onAbandonMediaFocus() }
        }
    }

    private fun hasNonZeroSample(data: ByteArray, offset: Int, length: Int): Boolean {
        val end = (offset + length).coerceAtMost(data.size)
        var i = offset.coerceAtLeast(0)
        while (i < end) {
            if (data[i].toInt() != 0) return true
            i++
        }
        return false
    }

    companion object {
        const val DEFAULT_MEDIA_STREAM = 3 // AudioManager.STREAM_MUSIC
        const val DEFAULT_NAVIGATION_STREAM = 5 // AudioManager.STREAM_NOTIFICATION (overridable to BYD stream 11)
        const val DEFAULT_VOICE_CALL_STREAM = 0 // AudioManager.STREAM_VOICE_CALL
        const val DEFAULT_IDLE_RELEASE_MS = 3_000L
    }
}
