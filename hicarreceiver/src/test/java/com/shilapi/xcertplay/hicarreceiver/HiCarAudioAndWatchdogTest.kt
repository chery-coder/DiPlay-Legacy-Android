/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 */
package com.shilapi.xcertplay.hicarreceiver

import android.view.KeyEvent
import io.github.gcbond.openhc.core.dmsdp.audio.AudioRoute
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HiCarAudioAndWatchdogTest {

    @Test
    fun decodedOutputUsesActualFormatFocusAndBorrowedPcmSlice() {
        var requests = 0
        var open = true
        val router = HiCarAudioRouter(onRequestMediaFocus = { requests++; true })
        val configs = mutableListOf<HiCarAudioConfig>()
        val forwarded = mutableListOf<ByteArray>()
        val output = HiCarPcmOutput(
            AudioRoute.MEDIA, router, 3, { configs.add(it) },
            { channel, data, offset, length ->
                assertEquals(HiCarAudioChannel.MEDIA, channel)
                assertEquals(configs.last(), router.configFor(channel))
                forwarded.add(data.copyOfRange(offset, offset + length))
            },
            { open },
        )
        // A reused decoder buffer can contain unrelated non-zero bytes outside the valid region.
        val pcm = byteArrayOf(99, 0, 0, 1, 2, 3, 4, 99)
        output.onPcm(44_100, 1, pcm, 1, 2)
        assertEquals(0, requests)
        assertEquals(0f, output.gain(), 0f)
        assertTrue(forwarded.isEmpty())
        output.onPcm(44_100, 1, pcm, 3, 2)
        assertEquals(1f, output.gain(), 0f)
        assertArrayEquals(byteArrayOf(1, 2), forwarded.single())
        router.setDucking(true)
        assertEquals(0.25f, output.gain(), 0f)
        router.setMuted(true)
        output.onPcm(44_100, 1, pcm, 3, 2)
        assertEquals(0f, output.gain(), 0f)
        assertEquals(1, forwarded.size)
        router.setDucking(false)
        router.setMuted(false)
        output.onPcm(48_000, 2, pcm, 3, 4)
        assertEquals(1f, output.gain(), 0f)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), forwarded.last())
        open = false
        output.onPcm(48_000, 2, pcm, 3, 4)
        assertEquals(2, forwarded.size)
        assertEquals(1, requests)
        assertEquals(2L, router.stats().mediaChunks)
        assertEquals(1L, router.stats().silentMediaChunks)
        assertEquals(
            listOf(HiCarAudioConfig(HiCarAudioChannel.MEDIA, 44_100, 1, 3),
                HiCarAudioConfig(HiCarAudioChannel.MEDIA, 48_000, 2, 3)),
            configs,
        )
    }

    @Test
    fun navigationRemainsAudibleAndPrivateTracksStayLocal() {
        val router = HiCarAudioRouter()
        router.setMuted(true)
        router.setDucking(true)
        val configs = mutableListOf<HiCarAudioConfig>()
        val forwarded = mutableListOf<HiCarAudioChannel>()
        for (route in listOf(AudioRoute.CALL, AudioRoute.VOICE, AudioRoute.RINGTONE, AudioRoute.NAVIGATION)) {
            val output = HiCarPcmOutput(
                route, router, 11, { configs.add(it) },
                { channel, _, _, _ -> forwarded.add(channel) }, { true },
            )
            output.onPcm(16_000, 1, byteArrayOf(1, 2), 0, 2)
            assertEquals(1f, output.gain(), 0f)
        }
        assertEquals(HiCarAudioConfig(HiCarAudioChannel.NAVIGATION, 16_000, 1, 11), configs.single())
        assertEquals(HiCarAudioChannel.NAVIGATION, forwarded.single())
        assertEquals(1L, router.stats().navigationChunks)
        assertFalse(router.stats().mediaFocusHeld)
    }

    @Test
    fun delayedMediaFocusIsNotRequestedForEachPacketAndIsReleasedWhenIdle() {
        var now = 1L
        var requests = 0
        var abandoned = 0
        val router = HiCarAudioRouter(
            clockMs = { now },
            onRequestMediaFocus = { requests++; false },
            onAbandonMediaFocus = { abandoned++ },
        )
        val pcm = byteArrayOf(1, 2)
        repeat(3) { assertFalse(router.onPcmPacket(HiCarAudioChannel.MEDIA, pcm)) }
        assertEquals(1, requests)
        assertEquals(0f, router.mediaGain(), 0f)
        router.setMuted(false)
        assertTrue(router.onPcmPacket(HiCarAudioChannel.MEDIA, pcm))
        now += HiCarAudioRouter.DEFAULT_IDLE_RELEASE_MS
        assertTrue(router.checkIdleFocusRelease())
        assertFalse(router.checkIdleFocusRelease())
        assertEquals(1, abandoned)
        assertFalse(router.onPcmPacket(HiCarAudioChannel.MEDIA, pcm))
        assertEquals(2, requests)
        router.reset()
        router.setMuted(false)
        assertEquals(2, abandoned)
        assertEquals(0f, router.mediaGain(), 0f)
    }

    @Test
    fun frameArrivalDoesNotImplyRenderingAndRecoveryIsNotADrop() {
        var now = 1_000L
        val watchdog = HiCarVideoWatchdog(clockMs = { now })
        watchdog.onFrameReceived()
        watchdog.onProjectionStarted() // the main thread may process this after the first frame
        assertTrue(watchdog.snapshot().firstFrameReceived)
        assertEquals(1L, watchdog.snapshot().receivedFrames)
        assertEquals(0L, watchdog.snapshot().renderedFrames)
        watchdog.onFrameDropped()
        watchdog.onFrameReceived()
        watchdog.onFrameRendered()
        now += HiCarVideoWatchdog.DEFAULT_STALL_TIMEOUT_MS
        assertTrue(watchdog.checkStall {})
        assertEquals(2L, watchdog.snapshot().receivedFrames)
        assertEquals(1L, watchdog.snapshot().renderedFrames)
        assertEquals(1L, watchdog.snapshot().droppedFrames)
        watchdog.reset()
        assertEquals(0L, watchdog.snapshot().receivedFrames)
        assertEquals(0L, watchdog.snapshot().renderedFrames)
        assertEquals(0L, watchdog.snapshot().droppedFrames)
    }

    @Test
    fun audioRouterSeparatesChannelsAndUsesLazyMediaFocus() {
        var now = 10_000L
        var focusRequests = 0
        var focusAbandons = 0

        val router = HiCarAudioRouter(
            clockMs = { now },
            idleReleaseTimeoutMs = 3_000L,
            onRequestMediaFocus = {
                focusRequests++
                true
            },
            onAbandonMediaFocus = {
                focusAbandons++
            },
        )

        // Custom BYD navigation stream channel ID (11) stays independent of media stream (3).
        router.configureChannel(HiCarAudioConfig(HiCarAudioChannel.NAVIGATION, 16_000, 1, streamType = 11))
        assertEquals(11, router.configFor(HiCarAudioChannel.NAVIGATION).streamType)
        assertEquals(HiCarAudioRouter.DEFAULT_MEDIA_STREAM, router.configFor(HiCarAudioChannel.MEDIA).streamType)

        // Silent media PCM must NOT steal head-unit audio focus.
        val silence = ByteArray(64)
        assertFalse(router.onPcmPacket(HiCarAudioChannel.MEDIA, silence))
        assertEquals(0, focusRequests)
        assertFalse(router.stats().mediaFocusHeld)

        // Navigation TTS plays independently without requesting media focus.
        val navPcm = byteArrayOf(1, 2, 3, 4)
        assertTrue(router.onPcmPacket(HiCarAudioChannel.NAVIGATION, navPcm))
        assertEquals(0, focusRequests)
        assertEquals(1L, router.stats().navigationChunks)

        // Active media PCM acquires focus once.
        val musicPcm = byteArrayOf(0, 12, -8, 42)
        assertTrue(router.onPcmPacket(HiCarAudioChannel.MEDIA, musicPcm))
        assertTrue(router.onPcmPacket(HiCarAudioChannel.MEDIA, musicPcm))
        assertEquals(1, focusRequests)
        assertTrue(router.stats().mediaFocusHeld)

        // Idle timeout releases media focus automatically.
        now += 3_500L
        assertTrue(router.checkIdleFocusRelease())
        assertEquals(1, focusAbandons)
        assertFalse(router.stats().mediaFocusHeld)
    }

    @Test
    fun videoWatchdogTriggersBoundedStallRecovery() {
        var now = 1_000L
        val watchdog = HiCarVideoWatchdog(
            clockMs = { now },
            stallTimeoutMs = 4_000L,
            recoveryCooldownMs = 3_000L,
        )

        watchdog.onProjectionStarted()
        watchdog.onFrameReceived()

        var recoveries = 0
        now += 2_000L
        assertFalse(watchdog.checkStall { recoveries++ })
        assertEquals(0, recoveries)

        // Stall exceeds 4s -> triggers keyframe recovery.
        now += 2_500L
        assertTrue(watchdog.checkStall { recoveries++ })
        assertEquals(1, recoveries)

        // Within 3s cooldown -> suppressed.
        now += 1_000L
        assertFalse(watchdog.checkStall { recoveries++ })
        assertEquals(1, recoveries)

        // After cooldown with still no frames -> recovers again.
        now += 2_500L
        assertTrue(watchdog.checkStall { recoveries++ })
        assertEquals(2, recoveries)
        assertEquals(2, watchdog.snapshot().stallRecoveries)
    }

    @Test
    fun wheelKeyMapperAndHarmonyOsCompatProfiles() {
        assertEquals(HiCarWheelKey.PLAY_PAUSE, HiCarWheelKeyMapper.fromAndroidKeyCode(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        assertEquals(HiCarWheelKey.NEXT, HiCarWheelKeyMapper.fromAndroidKeyCode(KeyEvent.KEYCODE_MEDIA_NEXT))
        assertEquals(HiCarWheelKey.PREVIOUS, HiCarWheelKeyMapper.fromAndroidKeyCode(KeyEvent.KEYCODE_MEDIA_PREVIOUS))
        assertEquals(HiCarWheelKey.VOICE_ASSISTANT, HiCarWheelKeyMapper.fromAndroidKeyCode(KeyEvent.KEYCODE_VOICE_ASSIST))
        assertEquals(HiCarWheelKey.BACK, HiCarWheelKeyMapper.fromAndroidKeyCode(KeyEvent.KEYCODE_BACK))
        assertEquals(0x00CF, HiCarWheelKeyMapper.toOpenHcControlCode(HiCarWheelKey.VOICE_ASSISTANT))

        val hm4xLegacy = HiCarProtocolCompat.resolve(HarmonyOsProfile.HARMONY_4X, sdkInt = 25)
        assertTrue(hm4xLegacy.useLegacyAuthTlv)
        assertTrue(hm4xLegacy.preferIpv4SoftAp)
        assertTrue(hm4xLegacy.legacyAndroidWorkarounds)
        assertEquals(30, hm4xLegacy.maxFps)

        val hmNextModern = HiCarProtocolCompat.resolve(HarmonyOsProfile.HARMONY_NEXT, sdkInt = 31)
        assertFalse(hmNextModern.useLegacyAuthTlv)
        assertTrue(hmNextModern.requireStrictPinSalt)
        assertFalse(hmNextModern.legacyAndroidWorkarounds)
        assertEquals(60, hmNextModern.maxFps)
    }
}
