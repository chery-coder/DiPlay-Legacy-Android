/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 */
package com.shilapi.xcertplay.hicarreceiver

import io.github.gcbond.openhc.core.dmsdp.audio.AudioRoute
import io.github.gcbond.openhc.platform.media.AudioPlayer

/** One per playback thread. Input is decoded PCM16 LE, never the AAC or RTP payload. */
internal class HiCarPcmOutput(
    route: AudioRoute,
    private val router: HiCarAudioRouter,
    private val streamType: Int,
    private val onConfig: (HiCarAudioConfig) -> Unit,
    private val onAudio: (HiCarAudioChannel, ByteArray, Int, Int) -> Unit,
    private val isOpen: () -> Boolean,
) : AudioPlayer.PcmOutput {
    // Keep calls, assistant speech and ringtones on the head unit's own audio tracks.
    private val channel = when (route) {
        AudioRoute.MEDIA -> HiCarAudioChannel.MEDIA
        AudioRoute.NAVIGATION -> HiCarAudioChannel.NAVIGATION
        AudioRoute.VOICE, AudioRoute.CALL, AudioRoute.RINGTONE -> null
    }
    private var format: HiCarAudioConfig? = null

    override fun gain(): Float = if (channel == HiCarAudioChannel.MEDIA) router.mediaGain() else 1f

    override fun onPcm(sampleRate: Int, channels: Int, data: ByteArray, offset: Int, length: Int) {
        val output = channel ?: return
        if (!isOpen() || length <= 0 || offset < 0 || offset > data.size - length) return
        val current = format
        if (current == null || current.sampleRateHz != sampleRate || current.channelCount != channels) {
            val config = HiCarAudioConfig(output, sampleRate, channels, streamType)
            format = config
            router.configureChannel(config)
            onConfig(config)
        }
        if (isOpen() && router.onPcmPacket(output, data, offset, length) && isOpen()) {
            onAudio(output, data, offset, length)
        }
    }
}
