package com.shilapi.xcertplay.media

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.util.Log
import com.shilapi.xcertplay.airplay.AudioStreamId
import com.shilapi.xcertplay.compat.isRealSdkAtLeast

/** Saves and restores the head unit's call route for the stream that owns it. */
internal class CallAudioRouting(
    appContext: Context?,
    private val onAudioDiagnostic: (String) -> Unit,
) {
    private val audioManager = if (isRealSdkAtLeast(Build.VERSION_CODES.M)) {
        appContext?.getSystemService(AudioManager::class.java)
    } else {
        @Suppress("DEPRECATION")
        appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    private val audioModeLock = Any()
    private var communicationModeStream: AudioStreamId? = null
    private var savedAudioMode = AudioManager.MODE_NORMAL

    /**
     * Issue #290: raise the telephony stream to max for the call. This does not
     * need the communication mode, so it also runs when mic compatibility (or
     * the music-stream experiment) skips entering that mode; restoreAudioMode
     * puts the saved volume back when the call ends.
     */
    fun boostCallStreamVolume() {
        val manager = audioManager ?: return
        synchronized(audioModeLock) {
            if (savedCallStreamVolume != null) return
            val callMax = runCatching { manager.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL) }.getOrNull()
            val callNow = runCatching { manager.getStreamVolume(AudioManager.STREAM_VOICE_CALL) }.getOrNull()
            if (callMax != null && callNow != null && callNow < callMax) {
                savedCallStreamVolume = callNow
                runCatching { manager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, callMax, 0) }
                runCatching { onAudioDiagnostic("Audio: call volume boosted stream=VOICE_CALL from=$callNow to=$callMax") }
            }
        }
    }

    fun enterCommunicationMode(id: AudioStreamId) {
        val manager = audioManager ?: return
        synchronized(audioModeLock) {
            if (communicationModeStream != null) return
            // Select the HAL communication path before AudioRecord is created.
            savedAudioMode = manager.mode
            // Issue #343-Q2: the remedy below may turn the speakerphone on; remember
            // the pre-call state so teardown restores it instead of leaking it on.
            savedSpeakerphoneOn = manager.isSpeakerphoneOn
            manager.mode = AudioManager.MODE_IN_COMMUNICATION
            communicationModeStream = id
            earpieceFallbackTried = false
            Log.i("xcertplay-usb", "audio mode $savedAudioMode -> ${manager.mode} for telephony stream=$id")
            runCatching {
                // Some vendor audio services silently refuse the mode change (the
                // readback stays NORMAL); platform echo cancellation hangs off this
                // mode, so flag the refusal explicitly in the report (issue #272).
                onAudioDiagnostic("Audio: mode entered communication from=$savedAudioMode" +
                    " now=${manager.mode} stream=$id" +
                    " modeRefused=${manager.mode != AudioManager.MODE_IN_COMMUNICATION}" +
                    " speakerphone=${manager.isSpeakerphoneOn} scoOn=${manager.isBluetoothScoOn}")
            }
            // Issue #343: the earpiece remedy (upstream #797) only exists on
            // API 24+, where the routing listener can observe it — but a
            // pre-24 head unit in communication mode with the speakerphone
            // off and no SCO link routes VOICE_CALL to a built-in earpiece
            // it does not have, so the call is silent while PCM flows fine
            // (proven on the 5.1.1 reporter's logs: route=streamType=0,
            // volume 7/7, first PCM write done, still no sound). Pre-24 has
            // no routing callback, so derive the same condition from
            // AudioManager state and apply the same loudspeaker remedy,
            // once per call (moveCallToLoudspeaker guards that). It stays
            // off when SCO is on (the call is already audible over BT) or
            // the speakerphone is already on.
            if (!isRealSdkAtLeast(Build.VERSION_CODES.N) &&
                manager.mode == AudioManager.MODE_IN_COMMUNICATION &&
                !manager.isSpeakerphoneOn && !manager.isBluetoothScoOn
            ) {
                moveCallToLoudspeaker(id)
            }
            boostCallStreamVolume()
        }
    }

    /**
     * Port of upstream #797: some phone-chip head units route CarPlay calls to the
     * built-in earpiece, which nobody hears in a car. When detected, force the
     * loudspeaker on. Once per call, only in communication mode.
     */
    private var earpieceFallbackTried = false // guarded by audioModeLock
    private var savedCallStreamVolume: Int? = null // guarded by audioModeLock
    private var savedSpeakerphoneOn: Boolean? = null // guarded by audioModeLock
    fun moveCallToLoudspeaker(id: AudioStreamId) {
        val manager = audioManager ?: return
        val line = synchronized(audioModeLock) {
            if (communicationModeStream != id || earpieceFallbackTried) return
            earpieceFallbackTried = true
            runCatching { manager.isSpeakerphoneOn = true }
            "Audio: call routed to the earpiece; forced loudspeaker on stream=$id"
        }
        runCatching { onAudioDiagnostic(line) }
    }

    fun restoreAudioMode(id: AudioStreamId?) {
        val manager = audioManager ?: return
        synchronized(audioModeLock) {
            val active = communicationModeStream
            if (active != null && id != null && id != active) return
            // Issue #290: the call volume is saved and boosted independently of
            // the communication mode (mic-compatibility calls never enter it),
            // so restore it before the mode early-return below.
            savedCallStreamVolume?.let { saved ->
                savedCallStreamVolume = null
                runCatching { manager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, saved, 0) }
                runCatching { onAudioDiagnostic("Audio: call volume restored stream=VOICE_CALL to=$saved") }
            }
            if (active == null) return
            communicationModeStream = null
            val line = try {
                manager.mode = savedAudioMode
                if (manager.mode != savedAudioMode) {
                    // Some vendor audio services drop the first restore after a call
                    // (issue #251: the mode stayed IN_COMMUNICATION, and later calls
                    // were then routed by the car as if still in a call). Retry once
                    // and report whether the readback now matches.
                    manager.mode = savedAudioMode
                    Log.i("xcertplay-usb", "audio mode restore needed a retry, now ${manager.mode}")
                }
                Log.i("xcertplay-usb", "audio mode restored to ${manager.mode}")
                "Audio: mode restored requested=$savedAudioMode now=${manager.mode} stream=$active" +
                    " modeRestoreFailed=${manager.mode != savedAudioMode}"
            } catch (error: RuntimeException) {
                Log.w("xcertplay-usb", "could not restore audio mode $savedAudioMode", error)
                "Audio: mode restore failed requested=$savedAudioMode now=${manager.mode}" +
                    " error=${error.javaClass.simpleName}"
            }
            savedSpeakerphoneOn?.let { saved ->
                savedSpeakerphoneOn = null
                runCatching { manager.isSpeakerphoneOn = saved }
                runCatching { onAudioDiagnostic("Audio: speakerphone restored to=$saved") }
            }
            runCatching { onAudioDiagnostic(line) }
        }
    }
}
