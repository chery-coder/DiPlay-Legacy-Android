package com.shilapi.xcertplay.airplay

import android.util.Log
import java.util.concurrent.ConcurrentHashMap

enum class RoutePreference {
    AUTO,
    WIRED_ONLY,
    WIRELESS_ONLY;

    companion object {
        fun fromOrdinal(ordinal: Int): RoutePreference =
            entries.getOrNull(ordinal) ?: AUTO
    }
}

/**
 * Arbitrates audio and video streams between concurrent wired and wireless AirPlay sessions (IKTCRS §2, §4).
 *
 * Implements rendering-side selection (L1 packet discard) rather than rejecting SETUP, allowing
 * seamless failover between USB and Wi-Fi without tearing down the AirPlay session.
 */
class MediaRouteArbiter(
    var enabled: Boolean = true,
    var audioPreference: RoutePreference = RoutePreference.AUTO,
    var videoPreference: RoutePreference = RoutePreference.AUTO,
    private val logDiagnostic: (String) -> Unit = {},
) {
    internal class AudioCandidate(
        val session: AirPlaySession,
        val format: AudioFormat,
        var firstSample: Int?,
    ) {
        @Volatile var firstPacketNs: Long = 0L
        @Volatile var continuousSinceNs: Long = 0L
        @Volatile var lastPacketNs: Long = 0L
        @Volatile var packetCount: Long = 0L
    }

    private val audioCandidates = ConcurrentHashMap<AudioStreamId, ConcurrentHashMap<AirPlaySession, AudioCandidate>>()
    private val selectedAudioSession = ConcurrentHashMap<AudioStreamId, AirPlaySession>()

    private val videoCandidates = ConcurrentHashMap<Int, ConcurrentHashMap<AirPlaySession, Long>>()
    private val selectedVideoSession = ConcurrentHashMap<Int, AirPlaySession>()

    /** Test seam for time. */
    internal var nanoTimeSupplier: () -> Long = { System.nanoTime() }

    private fun log(message: String) {
        runCatching { Log.i(TAG, message) }
        runCatching { logDiagnostic(message) }
    }

    // --- Audio Arbitration ---

    fun onAudioStreamRegistered(session: AirPlaySession, id: AudioStreamId, format: AudioFormat, firstSample: Int?) {
        val streamCandidates = audioCandidates.getOrPut(id) { ConcurrentHashMap() }
        streamCandidates[session] = AudioCandidate(session, format, firstSample)
        evaluateAudioSelection(id)
    }

    fun onAudioStreamUnregistered(session: AirPlaySession, id: AudioStreamId): AirPlaySession? {
        val streamCandidates = audioCandidates[id] ?: return null
        streamCandidates.remove(session)
        val previouslySelected = selectedAudioSession[id]
        if (previouslySelected === session) {
            selectedAudioSession.remove(id)
            val newSelected = evaluateAudioSelection(id)
            return newSelected
        }
        return null
    }

    fun onAudioPacketReceived(session: AirPlaySession, id: AudioStreamId, rtp: ByteArray, sample: Int): Boolean {
        if (!enabled) return true
        val streamCandidates = audioCandidates[id] ?: return true
        val candidate = streamCandidates[session]
        val now = nanoTimeSupplier()
        if (candidate != null) {
            if (candidate.firstPacketNs == 0L) candidate.firstPacketNs = now
            if (candidate.lastPacketNs == 0L || (now - candidate.lastPacketNs > STARVE_THRESHOLD_NS)) {
                candidate.continuousSinceNs = now
            }
            candidate.lastPacketNs = now
            candidate.packetCount++
        }
        val currentSelected = selectedAudioSession[id]
        if (currentSelected == null) {
            evaluateAudioSelection(id)
        } else if (currentSelected !== session) {
            // Check if switch is needed (e.g. current selected starved or higher priority became stable)
            evaluateAudioSelection(id)
        }
        return selectedAudioSession[id] === session
    }

    @Synchronized
    fun evaluateAudioSelection(id: AudioStreamId): AirPlaySession? {
        val candidates = audioCandidates[id] ?: return null
        val activeSessions = candidates.keys.filter { !it.isClosed }
        if (activeSessions.isEmpty()) {
            selectedAudioSession.remove(id)
            return null
        }
        if (activeSessions.size == 1) {
            val sole = activeSessions.first()
            if (selectedAudioSession[id] !== sole) {
                setAudioSelected(id, sole)
            }
            return sole
        }

        val wiredSession = activeSessions.firstOrNull { it.transportTag == AirPlayTransportTag.WIRED }
        val wirelessSession = activeSessions.firstOrNull { it.transportTag == AirPlayTransportTag.WIRELESS }
        val now = nanoTimeSupplier()
        val current = selectedAudioSession[id]

        val target = when (audioPreference) {
            RoutePreference.AUTO, RoutePreference.WIRED_ONLY -> {
                if (wiredSession != null && wirelessSession != null) {
                    val wiredCand = candidates[wiredSession]
                    val wirelessCand = candidates[wirelessSession]
                    val wiredStarved = wiredCand == null || (now - wiredCand.lastPacketNs > STARVE_THRESHOLD_NS && wiredCand.lastPacketNs > 0L)
                    val wiredStable = wiredCand != null && wiredCand.continuousSinceNs > 0L && (now - wiredCand.continuousSinceNs >= DEBOUNCE_THRESHOLD_NS)

                    if (current === wirelessSession) {
                        // Switch back to wired only after 1s continuous packets on wired
                        if (wiredStable && !wiredStarved) {
                            wiredSession
                        } else {
                            wirelessSession
                        }
                    } else {
                        // Currently wired or none
                        if (wiredStarved && wirelessCand != null && (now - wirelessCand.lastPacketNs <= STARVE_THRESHOLD_NS)) {
                            if (audioPreference == RoutePreference.WIRED_ONLY) {
                                log("audio route fallback to=wifi reason=usb-starved")
                            }
                            wirelessSession
                        } else {
                            wiredSession
                        }
                    }
                } else wiredSession ?: wirelessSession ?: activeSessions.first()
            }
            RoutePreference.WIRELESS_ONLY -> {
                if (wirelessSession != null && wiredSession != null) {
                    val wirelessCand = candidates[wirelessSession]
                    val wiredCand = candidates[wiredSession]
                    val wirelessStarved = wirelessCand == null || (now - wirelessCand.lastPacketNs > STARVE_THRESHOLD_NS && wirelessCand.lastPacketNs > 0L)
                    val wirelessStable = wirelessCand != null && wirelessCand.continuousSinceNs > 0L && (now - wirelessCand.continuousSinceNs >= DEBOUNCE_THRESHOLD_NS)

                    if (current === wiredSession) {
                        if (wirelessStable && !wirelessStarved) {
                            wirelessSession
                        } else {
                            wiredSession
                        }
                    } else {
                        if (wirelessStarved && wiredCand != null && (now - wiredCand.lastPacketNs <= STARVE_THRESHOLD_NS)) {
                            log("audio route fallback to=wired reason=wifi-starved")
                            wiredSession
                        } else {
                            wirelessSession
                        }
                    }
                } else wirelessSession ?: wiredSession ?: activeSessions.first()
            }
        }

        if (selectedAudioSession[id] !== target) {
            setAudioSelected(id, target)
        }
        return target
    }

    private fun setAudioSelected(id: AudioStreamId, session: AirPlaySession?) {
        if (session == null) {
            selectedAudioSession.remove(id)
            return
        }
        selectedAudioSession[id] = session
        val routeName = if (session.transportTag == AirPlayTransportTag.WIRED) "usb-ipod" else "wifi"
        log("audio route selected=$routeName type=${id.type} audioType=${id.audioType}")
    }

    // --- Video Arbitration ---

    fun onScreenStreamStarted(session: AirPlaySession, type: Int) {
        val streamCandidates = videoCandidates.getOrPut(type) { ConcurrentHashMap() }
        streamCandidates[session] = nanoTimeSupplier()
        evaluateVideoSelection(type)
    }

    fun onScreenStreamEnded(session: AirPlaySession, type: Int): AirPlaySession? {
        val streamCandidates = videoCandidates[type] ?: return null
        streamCandidates.remove(session)
        val previouslySelected = selectedVideoSession[type]
        if (previouslySelected === session) {
            selectedVideoSession.remove(type)
            return evaluateVideoSelection(type)
        }
        return null
    }

    fun isScreenSelected(session: AirPlaySession, type: Int): Boolean {
        if (!enabled) return true
        val current = selectedVideoSession[type]
        if (current == null) {
            evaluateVideoSelection(type)
        }
        return selectedVideoSession[type] === session
    }

    @Synchronized
    fun evaluateVideoSelection(type: Int): AirPlaySession? {
        val candidates = videoCandidates[type] ?: return null
        val activeSessions = candidates.keys.filter { !it.isClosed }
        if (activeSessions.isEmpty()) {
            selectedVideoSession.remove(type)
            return null
        }
        if (activeSessions.size == 1) {
            val sole = activeSessions.first()
            if (selectedVideoSession[type] !== sole) {
                setVideoSelected(type, sole)
            }
            return sole
        }

        val wiredSession = activeSessions.firstOrNull { it.transportTag == AirPlayTransportTag.WIRED }
        val wirelessSession = activeSessions.firstOrNull { it.transportTag == AirPlayTransportTag.WIRELESS }
        val current = selectedVideoSession[type]

        val target = when (videoPreference) {
            RoutePreference.AUTO -> {
                // First-live / first-arrival wins
                current ?: activeSessions.minByOrNull { candidates[it] ?: Long.MAX_VALUE } ?: activeSessions.first()
            }
            RoutePreference.WIRED_ONLY -> {
                if (wiredSession != null) {
                    wiredSession
                } else {
                    if (wirelessSession != null) {
                        log("video route fallback to=wifi reason=usb-starved")
                        wirelessSession
                    } else activeSessions.first()
                }
            }
            RoutePreference.WIRELESS_ONLY -> {
                if (wirelessSession != null) {
                    wirelessSession
                } else {
                    if (wiredSession != null) {
                        log("video route fallback to=wired reason=wifi-starved")
                        wiredSession
                    } else activeSessions.first()
                }
            }
        }

        if (selectedVideoSession[type] !== target) {
            setVideoSelected(type, target)
        }
        return target
    }

    private fun setVideoSelected(type: Int, session: AirPlaySession?) {
        if (session == null) {
            selectedVideoSession.remove(type)
            return
        }
        selectedVideoSession[type] = session
        val routeName = if (session.transportTag == AirPlayTransportTag.WIRED) "wired" else "wifi"
        log("video route selected=$routeName type=$type")
    }

    fun onSessionClosed(session: AirPlaySession) {
        audioCandidates.forEach { (id, _) -> onAudioStreamUnregistered(session, id) }
        videoCandidates.forEach { (type, _) -> onScreenStreamEnded(session, type) }
    }

    companion object {
        private const val TAG = "DiPlay-RouteArbiter"
        internal const val STARVE_THRESHOLD_NS = 3_000_000_000L // 3s without packet -> starved
        internal const val DEBOUNCE_THRESHOLD_NS = 1_000_000_000L // 1s continuous packet -> stable
    }
}
