package com.shilapi.xcertplay.carlink.receiver

import com.shilapi.xcertplay.carlink.contract.CarLinkAudioChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarLinkAudioControllerTest {

    @Test
    fun requestsFocusLazilyOnlyWhenFirstChannelBecomesActiveAndAbandonsWhenIdle() {
        var focusRequests = 0
        var focusAbandons = 0
        val duckHistory = mutableListOf<Boolean>()
        val muteHistory = mutableListOf<Boolean>()

        val controller = CarLinkAudioController(
            requestSystemFocus = {
                focusRequests += 1
                true
            },
            abandonSystemFocus = { focusAbandons += 1 },
            onDuckApplied = { duckHistory.add(it) },
            onMuteApplied = { muteHistory.add(it) },
        )

        // Initially no focus requested (avoids muting OEM Bluetooth A2DP while silent).
        assertFalse(controller.snapshot().focusHeld)
        assertEquals(0, focusRequests)

        // Media channel activates -> requests focus once.
        val s1 = controller.onChannelStateChanged(CarLinkAudioChannel.MEDIA, active = true)
        assertTrue(s1.focusHeld)
        assertEquals(1, focusRequests)
        assertEquals(setOf(CarLinkAudioChannel.MEDIA), s1.activeChannels)

        // Navigation TTS overlays -> does not request focus again.
        val s2 = controller.onChannelStateChanged(CarLinkAudioChannel.NAVIGATION, active = true)
        assertEquals(1, focusRequests)
        assertEquals(setOf(CarLinkAudioChannel.MEDIA, CarLinkAudioChannel.NAVIGATION), s2.activeChannels)

        // Ducking and muting propagate cleanly.
        controller.setDucking(true)
        controller.setMuted(true)
        assertTrue(controller.snapshot().ducked)
        assertTrue(controller.snapshot().muted)

        // Navigation finishes, Media still active -> focus stays held.
        controller.onChannelStateChanged(CarLinkAudioChannel.NAVIGATION, active = false)
        assertEquals(0, focusAbandons)
        assertTrue(controller.snapshot().focusHeld)

        // Media finishes -> abandons focus and clears duck/mute.
        val s3 = controller.onChannelStateChanged(CarLinkAudioChannel.MEDIA, active = false)
        assertEquals(1, focusAbandons)
        assertFalse(s3.focusHeld)
        assertFalse(s3.hasActiveAudio)
        assertFalse(s3.ducked)
        assertFalse(s3.muted)
        assertEquals(listOf(true, false), duckHistory)
        assertEquals(listOf(true, false), muteHistory)
    }

    @Test
    fun resetAbandonsFocusAndClearsActiveChannels() {
        var focusAbandons = 0
        val controller = CarLinkAudioController(
            requestSystemFocus = { true },
            abandonSystemFocus = { focusAbandons += 1 },
        )

        controller.onChannelStateChanged(CarLinkAudioChannel.MEDIA, active = true)
        controller.reset()

        assertEquals(1, focusAbandons)
        assertFalse(controller.snapshot().focusHeld)
        assertFalse(controller.snapshot().hasActiveAudio)
    }
}
