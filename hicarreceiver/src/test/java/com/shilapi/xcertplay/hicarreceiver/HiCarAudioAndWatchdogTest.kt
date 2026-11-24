/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 */
package com.shilapi.xcertplay.hicarreceiver

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HiCarAudioAndWatchdogTest {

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
