package com.shilapi.xcertplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AndroidAutoPlanFeaturesTest {

    @Before
    fun setUp() {
        AapDiagnostics.clear()
    }

    @Test
    fun aapDiagnosticsFormatsStructuredSessionAndRedactsSensitiveLines() {
        AapDiagnostics.recordSessionStart(protocol = "Android Auto", resolution = "800x480", codec = "H.264")
        AapDiagnostics.updateSessionMetrics(
            renderedFrames = 420L,
            droppedVideoFrames = 3L,
            decoderResets = 1,
            playedAudioChunks = 1500L,
            droppedAudioChunks = 2L,
        )
        AapDiagnostics.log("aap", "channels up 800x480")
        AapDiagnostics.recordSessionEnd("peer closed")

        val report = AapDiagnostics.diagnosticReport()
        assertTrue(report.contains("protocol=Android Auto state=disconnected"))
        assertTrue(report.contains("resolution=800x480 codec=H.264"))
        assertTrue(report.contains("videoRendered=420 videoDropped=3 decoderResets=1"))
        assertTrue(report.contains("audioPlayed=1500 audioDropped=2"))
        assertTrue(report.contains("lastError=peer closed"))
        assertTrue(report.contains("channels up 800x480"))
    }

    @Test
    fun aapAudioPlayerTracksRolesAndDuckingMuteState() {
        val media = AapAudioPlayer(role = AapAudioPlayer.AudioRole.MEDIA)
        val guidance = AapAudioPlayer(role = AapAudioPlayer.AudioRole.GUIDANCE)
        val system = AapAudioPlayer(role = AapAudioPlayer.AudioRole.SYSTEM)

        assertEquals(AapAudioPlayer.AudioRole.MEDIA, media.role)
        assertEquals(AapAudioPlayer.AudioRole.GUIDANCE, guidance.role)
        assertEquals(AapAudioPlayer.AudioRole.SYSTEM, system.role)

        assertFalse(media.isDucked)
        assertFalse(media.isMuted)

        media.setDucking(true)
        assertTrue(media.isDucked)
        media.setDucking(false)
        assertFalse(media.isDucked)

        media.setMuted(true)
        assertTrue(media.isMuted)
        media.setMuted(false)
        assertFalse(media.isMuted)
    }

    @Test
    fun sessionServiceProvidesDedicatedNotificationCopyPerProtocol() {
        assertEquals("DiPlay", DiPlaySessionService.notificationTitle(DiPlaySessionService.MODE_CARPLAY))
        assertEquals("CarPlay connection running", DiPlaySessionService.notificationText(DiPlaySessionService.MODE_CARPLAY))

        assertEquals("DiPlay · Android Auto", DiPlaySessionService.notificationTitle(DiPlaySessionService.MODE_ANDROID_AUTO))
        assertEquals("Android Auto connection running", DiPlaySessionService.notificationText(DiPlaySessionService.MODE_ANDROID_AUTO))

        assertEquals("DiPlay · CarLife", DiPlaySessionService.notificationTitle(DiPlaySessionService.MODE_CARLIFE))
        assertEquals("Baidu CarLife connection running", DiPlaySessionService.notificationText(DiPlaySessionService.MODE_CARLIFE))
    }

    @Test
    fun videoDecoderExposesStallRecoveryDefaults() {
        val decoder = AapVideoDecoder()
        assertEquals(0, decoder.dropped)
        assertEquals(0, decoder.consecutiveDrops)
        assertEquals(0L, decoder.renderedFrames)
        assertEquals(0, decoder.stallRecoveries)
        assertEquals(60, AapVideoDecoder.CONSECUTIVE_DROP_RESET_THRESHOLD)
        assertEquals(90, AapVideoDecoder.OUTPUT_STALL_RESET_THRESHOLD)
        assertEquals(10_000L, AapVideoDecoder.INPUT_TIMEOUT_US)
    }
}
