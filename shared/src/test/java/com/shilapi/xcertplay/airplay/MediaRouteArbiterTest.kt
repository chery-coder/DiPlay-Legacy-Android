package com.shilapi.xcertplay.airplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Socket

class MediaRouteArbiterTest {

    private fun mockSession(transport: AirPlayTransportTag): AirPlaySession {
        return AirPlaySession(
            socket = Socket(),
            config = AirPlayConfig(
                deviceName = "test",
                deviceId = "02:00:00:00:00:02",
                btMac = "02:00:00:00:00:01",
                sourceVersion = "1.0",
                main = AirPlayDisplayConfig(widthPixels = 800, heightPixels = 480),
            ),
            identity = AirPlayIdentity.generate(),
            pairings = PairingStore(),
            mfi = null,
            listener = object : AirPlaySessionListener {},
            media = object : AirPlayMediaHandler {},
            transportTag = transport,
        )
    }

    @Test
    fun singleWiredSessionSelectsWiredAudioAndVideo() {
        val logs = mutableListOf<String>()
        val arbiter = MediaRouteArbiter(logDiagnostic = logs::add)
        val wired = mockSession(AirPlayTransportTag.WIRED)
        val audioId = AudioStreamId(100, "media")
        val format = AudioFormat(AudioCodecKind.AAC_LC, 44100, 2, 100, "media")

        arbiter.onAudioStreamRegistered(wired, audioId, format, 0)
        assertTrue(arbiter.onAudioPacketReceived(wired, audioId, ByteArray(10), 0))
        assertTrue(logs.any { it.contains("audio route selected=usb-ipod type=100 audioType=media") })

        arbiter.onScreenStreamStarted(wired, 110)
        assertTrue(arbiter.isScreenSelected(wired, 110))
        assertTrue(logs.any { it.contains("video route selected=wired type=110") })
    }

    @Test
    fun singleWirelessSessionSelectsWirelessAudioAndVideo() {
        val logs = mutableListOf<String>()
        val arbiter = MediaRouteArbiter(logDiagnostic = logs::add)
        val wireless = mockSession(AirPlayTransportTag.WIRELESS)
        val audioId = AudioStreamId(100, "media")
        val format = AudioFormat(AudioCodecKind.AAC_LC, 44100, 2, 100, "media")

        arbiter.onAudioStreamRegistered(wireless, audioId, format, 0)
        assertTrue(arbiter.onAudioPacketReceived(wireless, audioId, ByteArray(10), 0))
        assertTrue(logs.any { it.contains("audio route selected=wifi type=100 audioType=media") })

        arbiter.onScreenStreamStarted(wireless, 110)
        assertTrue(arbiter.isScreenSelected(wireless, 110))
        assertTrue(logs.any { it.contains("video route selected=wifi type=110") })
    }

    @Test
    fun dualLinkAudioPrefersWiredAndFallsBackAfterThreeSecondsSilence() {
        val logs = mutableListOf<String>()
        var virtualTimeNs = 1_000_000_000L
        val arbiter = MediaRouteArbiter(logDiagnostic = logs::add).apply {
            nanoTimeSupplier = { virtualTimeNs }
        }
        val wired = mockSession(AirPlayTransportTag.WIRED)
        val wireless = mockSession(AirPlayTransportTag.WIRELESS)
        val audioId = AudioStreamId(100, "media")
        val format = AudioFormat(AudioCodecKind.AAC_LC, 44100, 2, 100, "media")

        arbiter.onAudioStreamRegistered(wired, audioId, format, 0)
        arbiter.onAudioStreamRegistered(wireless, audioId, format, 0)

        // Both send initial packets: wired is chosen by default
        assertTrue(arbiter.onAudioPacketReceived(wired, audioId, ByteArray(10), 0))
        assertFalse(arbiter.onAudioPacketReceived(wireless, audioId, ByteArray(10), 0))
        assertEquals(wired, arbiter.evaluateAudioSelection(audioId))

        // Time advances 3.5s; wired stops sending, wireless continues
        virtualTimeNs += 3_500_000_000L
        assertTrue(arbiter.onAudioPacketReceived(wireless, audioId, ByteArray(10), 100))
        assertFalse(arbiter.onAudioPacketReceived(wired, audioId, ByteArray(10), 100))
        assertEquals(wireless, arbiter.evaluateAudioSelection(audioId))
        assertTrue(logs.any { it.contains("audio route selected=wifi type=100 audioType=media") })

        // Wired starts sending again; must be debounced for 1s before switching back
        virtualTimeNs += 100_000_000L // +100ms
        arbiter.onAudioPacketReceived(wired, audioId, ByteArray(10), 200)
        assertEquals(wireless, arbiter.evaluateAudioSelection(audioId)) // Still wireless!

        virtualTimeNs += 1_000_000_000L // +1s
        arbiter.onAudioPacketReceived(wired, audioId, ByteArray(10), 300)
        assertEquals(wired, arbiter.evaluateAudioSelection(audioId)) // Now switches back to wired
        assertTrue(logs.any { it.contains("audio route selected=usb-ipod type=100 audioType=media") })
    }

    @Test
    fun wiredOnlyPreferenceFallsBackWithDiagnosticLogWhenWiredStarved() {
        val logs = mutableListOf<String>()
        var virtualTimeNs = 1_000_000_000L
        val arbiter = MediaRouteArbiter(
            audioPreference = RoutePreference.WIRED_ONLY,
            logDiagnostic = logs::add,
        ).apply {
            nanoTimeSupplier = { virtualTimeNs }
        }
        val wired = mockSession(AirPlayTransportTag.WIRED)
        val wireless = mockSession(AirPlayTransportTag.WIRELESS)
        val audioId = AudioStreamId(100, "media")
        val format = AudioFormat(AudioCodecKind.AAC_LC, 44100, 2, 100, "media")

        arbiter.onAudioStreamRegistered(wired, audioId, format, 0)
        arbiter.onAudioStreamRegistered(wireless, audioId, format, 0)
        arbiter.onAudioPacketReceived(wired, audioId, ByteArray(10), 0)
        arbiter.onAudioPacketReceived(wireless, audioId, ByteArray(10), 0)

        // Wired starved
        virtualTimeNs += 3_500_000_000L
        arbiter.onAudioPacketReceived(wireless, audioId, ByteArray(10), 100)
        assertEquals(wireless, arbiter.evaluateAudioSelection(audioId))
        assertTrue(logs.any { it.contains("audio route fallback to=wifi reason=usb-starved") })
    }

    @Test
    fun videoFirstLiveSelectedAndSwitchesOnEnded() {
        val logs = mutableListOf<String>()
        val arbiter = MediaRouteArbiter(logDiagnostic = logs::add)
        val wired = mockSession(AirPlayTransportTag.WIRED)
        val wireless = mockSession(AirPlayTransportTag.WIRELESS)

        arbiter.onScreenStreamStarted(wireless, 110)
        assertTrue(arbiter.isScreenSelected(wireless, 110))

        arbiter.onScreenStreamStarted(wired, 110)
        assertTrue(arbiter.isScreenSelected(wireless, 110)) // Wireless came first!

        // Wireless screen stream ended
        arbiter.onScreenStreamEnded(wireless, 110)
        assertTrue(arbiter.isScreenSelected(wired, 110)) // Switches to wired
        assertTrue(logs.any { it.contains("video route selected=wired type=110") })
    }

    @Test
    fun disabledArbiterAllowsAllPackets() {
        val arbiter = MediaRouteArbiter(enabled = false)
        val wired = mockSession(AirPlayTransportTag.WIRED)
        val wireless = mockSession(AirPlayTransportTag.WIRELESS)
        val audioId = AudioStreamId(100, "media")

        assertTrue(arbiter.onAudioPacketReceived(wired, audioId, ByteArray(10), 0))
        assertTrue(arbiter.onAudioPacketReceived(wireless, audioId, ByteArray(10), 0))
        assertTrue(arbiter.isScreenSelected(wired, 110))
        assertTrue(arbiter.isScreenSelected(wireless, 110))
    }
}
