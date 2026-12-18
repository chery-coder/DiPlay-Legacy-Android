package com.shilapi.xcertplay.media

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.shilapi.xcertplay.compat.isRealSdkAtLeast

internal fun audioTrackAttributesForFocus(track: AudioTrack, configured: AudioAttributes): AudioAttributes =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        try {
            track.audioAttributes
        } catch (_: Throwable) {
            configured
        }
    } else {
        configured
    }

/** Owns one focus request for all eligible tracks in a CarPlay sink. */
internal class AudioFocusCoordinator(
    context: Context?,
    private val enabled: Boolean,
    private val muteMediaOnTransientLoss: Boolean = true,
    private val report: (String) -> Unit = {},
    private val nowNs: () -> Long = System::nanoTime,
    /** Issue #290: true requests AUDIOFOCUS_GAIN for media; false keeps MAY_DUCK. */
    private val mediaFocusExclusive: Boolean = false,
    /** Issue #364: duck media on announcement frame activity (experimental). */
    private val announcementDuckEnabled: Boolean = false,
    /** IL2357: customizable media volume percent during navigation/announcement ducking (0..100). */
    initialDuckVolumePercent: Int = DEFAULT_DUCK_VOLUME_PERCENT,
) {
    private data class Entry(val channel: AudioChannel, val attributes: Any?, var appliedVolume: Float = FULL_VOLUME)

    private val manager = context?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val active = LinkedHashMap<AudioTrack, Entry>()
    private var request: Any? = null
    private var requestedChannel: AudioChannel? = null
    @Volatile private var duckedVolume: Float = initialDuckVolumePercent.coerceIn(0, 100) / 100f
    private var mediaVolume = FULL_VOLUME
    /** Issue #364: the volume the focus side last asked for, before the
     * announcement duck is composed in; [mediaVolume] stays the effective one. */
    private var focusVolume = FULL_VOLUME
    private var announcementDucking = false
    private var announcementChannel: AudioChannel? = null
    /** Wall clock of the last announcement-channel PCM write; only read by the release check. */
    @Volatile private var lastAnnouncementNanos = 0L
    @Volatile private var announcementTimerArmed = false
    private var closed = false
    private var focusGeneration = 0L
    private var currentListener = listenerFor(focusGeneration)
    /** Wall clock of the last accepted PCM write; only read by the idle check. */
    @Volatile private var lastRenderNanos = 0L
    @Volatile private var idleTimerArmed = false
    private val idleHandler by lazy { Handler(Looper.getMainLooper()) }
    @Volatile var onAudioFocusGain: (() -> Unit)? = null
    internal val listener: AudioManager.OnAudioFocusChangeListener get() = currentListener
    /** Diagnostic only: an AudioTrack playing PCM does not prove the vendor audio source is selected. */
    @Suppress("DEPRECATION")
    internal fun legacyOutputSnapshot(streamType: Int): String = runCatching {
        val audio = manager ?: return@runCatching "audioManager=unavailable"
        val activeStream = streamType.takeIf { it in 0..10 } ?: AudioManager.STREAM_MUSIC
        "a2dpOn=${audio.isBluetoothA2dpOn} musicActive=${audio.isMusicActive} " +
            "selectedStream=$activeStream volume=${audio.getStreamVolume(activeStream)}/" +
            "${audio.getStreamMaxVolume(activeStream)} " +
            "musicVolume=${audio.getStreamVolume(AudioManager.STREAM_MUSIC)}/" +
            "${audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}"
    }.getOrElse { "audioRouteDiagnostics=${it.javaClass.simpleName}" }

    /** Warns when the head unit's media volume would mute CarPlay audio. See issue #88. */
    internal fun musicVolumeWarning(): String? = musicVolumeWarning(manager)

    private fun listenerFor(generation: Long) = AudioManager.OnAudioFocusChangeListener { change ->
        synchronized(this) {
            if (change == AudioManager.AUDIOFOCUS_GAIN) {
                try { onAudioFocusGain?.invoke() } catch (_: Exception) {}
            }
            // Android may have queued callbacks before a request was abandoned or replaced.
            if (generation != focusGeneration || requestedChannel == null || active.isEmpty()) {
                // Dropping this silently hides the one window that matters: between a telephony
                // track closing and media reopening, a head unit that keeps focus looks like
                // nothing at all. Say the callback arrived and why it was not acted on.
                runCatching {
                    report("Audio: focus change=$change dropped" +
                        " stale=${generation != focusGeneration} noRequest=${requestedChannel == null}" +
                        " activeTracks=${active.size}")
                }
                return@synchronized
            }
            runCatching { report("Audio: focus change=$change activeTracks=${active.size}") }
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> setFocusVolume(duckedVolume)
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    if (muteMediaOnTransientLoss) {
                        // This reports a temporary Android focus owner, not a confirmed call.
                        Log.i(TAG, "Audio: muting media during transient focus loss")
                        setFocusVolume(0f)
                    }
                }
                AudioManager.AUDIOFOCUS_GAIN -> setFocusVolume(FULL_VOLUME)
                // Keep CarPlay audio running on permanent loss. Some head units
                // do not send a later gain callback after taking focus back.
            }
        }
    }

    @Synchronized
    fun acquire(track: AudioTrack, channel: AudioChannel, attributes: Any?) {
        // Issue #364: the announcement duck needs the per-track volume
        // bookkeeping even when system focus requests are off, so track
        // registration also runs for the duck alone; refreshRequest() itself
        // stays gated on the focus setting and issues no request then.
        if (closed || manager == null) return
        if (!enabled && !announcementDuckEnabled) return
        active[track] = Entry(channel, attributes)
        // Issue #214: navigation alone gets no sound on some head units because the audio
        // output stays muted without focus. Let a lone navigation track take focus to open
        // the path; when media/phone is already active, keep track in active set so media idle
        // does not abandon focus and mute guidance.
        if (channel == AudioChannel.NAVIGATION &&
            active.values.any { it.channel != AudioChannel.NAVIGATION }) {
            applyMediaVolume(track, active.getValue(track))
            return
        }
        refreshRequest()
        applyMediaVolume(track, active.getValue(track))
    }

    @Synchronized
    fun release(track: AudioTrack) {
        if (active.remove(track) != null) refreshRequest()
    }

    fun onExternalFocusChange(change: Int) {
        val current = synchronized(this) { currentListener }
        current.onAudioFocusChange(change)
    }

    @Synchronized
    fun setDuckVolumePercent(percent: Int) {
        val next = percent.coerceIn(0, 100) / 100f
        val wasFocusDucked = focusVolume < FULL_VOLUME && focusVolume > 0f
        duckedVolume = next
        if (closed) return
        if (wasFocusDucked) {
            focusVolume = next
        }
        if (announcementDucking) {
            cancelRampLocked()
            setMediaVolume(minOf(focusVolume, duckedVolume))
        } else if (wasFocusDucked) {
            cancelRampLocked()
            setMediaVolume(focusVolume)
        }
    }

    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        cancelRampLocked()
        active.clear()
        announcementDucking = false
        announcementTimerArmed = false
        announcementChannel = null
        refreshRequest()
    }

    private fun refreshRequest() {
        if (!enabled) return
        val primary = active.values.maxByOrNull { it.channel.focusPriority() }
        if (primary == null) {
            focusGeneration += 1
            cancelRampLocked()
            focusVolume = FULL_VOLUME
            mediaVolume = FULL_VOLUME
            abandonFocusLocked()
            return
        }
        if (requestedChannel == primary.channel) return
        focusGeneration += 1
        abandonFocusLocked()
        val gain = when (primary.channel) {
            // Issue #290: MAY_DUCK is the default because a permanent request on
            // STREAM_MUSIC made one head unit treat DiPlay as the sole owner of
            // the music stream (its own players denied output instead of ducking
            // CarPlay). But another unit's vendor stack answers MAY_DUCK with a
            // permanent duck to silence — the exclusive switch restores GAIN
            // for those units, at the cost of possibly muting other players.
            AudioChannel.MEDIA -> if (mediaFocusExclusive) AudioManager.AUDIOFOCUS_GAIN
                else AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
            AudioChannel.PHONE -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
            AudioChannel.ASSISTANT -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
            // Lone navigation takes transient focus so the head unit opens its audio path
            // (#214); it never ducks because nothing else is playing.
            AudioChannel.NAVIGATION -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        }
        currentListener = listenerFor(focusGeneration)
        val next: Any? = if (isRealSdkAtLeast(26)) AudioFocusRequest.Builder(gain)
            .setAudioAttributes(checkNotNull(primary.attributes) as AudioAttributes)
            .setOnAudioFocusChangeListener(currentListener, Handler(Looper.getMainLooper()))
            .build() else null
        request = next
        requestedChannel = primary.channel
        val result = if (isRealSdkAtLeast(26) && next != null) manager?.requestAudioFocus(next as AudioFocusRequest)
        else manager?.requestAudioFocus(currentListener, AudioManager.STREAM_MUSIC, gain)
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) setFocusVolume(FULL_VOLUME)
        val line = "Audio: focus requested channel=${primary.channel} gain=$gain granted=$result activeTracks=${active.size}"
        Log.i(TAG, line)
        runCatching { report(line) }
    }

    /** Abandons the live request without touching the per-track volume bookkeeping. */
    private fun abandonFocusLocked() {
        val abandoned = request
        request = null
        requestedChannel = null
        if (isRealSdkAtLeast(26)) abandoned?.let { manager?.abandonAudioFocusRequest(it as AudioFocusRequest) }
        else manager?.abandonAudioFocus(currentListener)
    }

    /**
     * Called from the audio writer on every accepted PCM write.
     *
     * CarPlay keeps its AudioTracks open for a whole session, so track lifetime is the wrong
     * signal for focus: a permanent request held while the phone played nothing took the head
     * unit's music stream away from its own players (issue report: 汽水音乐 and WeChat silent,
     * guidance fine because it uses a separate vendor stream). The request is therefore dropped
     * after a silent window and taken again by the next sample.
     */
    fun onPcmRendered() {
        lastRenderNanos = nowNs()
        synchronized(this) {
            if (closed || !enabled) return
            // Focus was given back while the tracks stayed open; the phone is audible again.
            if (requestedChannel == null && active.isNotEmpty()) refreshRequest()
            // Only a silent media stream is worth giving back: a call, a spoken assistant
            // reply or a guidance prompt is legitimately silent between utterances, and the
            // lease must survive that silence.
            if (requestedChannel != AudioChannel.MEDIA) return
            if (idleTimerArmed) return
            idleTimerArmed = true
        }
        idleHandler.postDelayed(idleRelease, IDLE_RELEASE_MILLIS)
    }

    private val idleRelease: Runnable = Runnable {
        val recheckMillis: Long
        synchronized(this) {
            idleTimerArmed = false
            if (closed || requestedChannel == null) return@Runnable
            // The primary channel may have changed while this was queued (a call started,
            // guidance began): only a silent media stream gives the lease back.
            if (requestedChannel != AudioChannel.MEDIA) return@Runnable
            // If navigation or telephony is active, keep focus lease alive so guidance is not muted.
            if (active.values.any { it.channel != AudioChannel.MEDIA }) return@Runnable
            val idleNanos = nowNs() - lastRenderNanos
            if (idleNanos < IDLE_RELEASE_NANOS) {
                recheckMillis = (IDLE_RELEASE_NANOS - idleNanos) / 1_000_000L + IDLE_RECHECK_MILLIS
                idleTimerArmed = true
            } else {
                focusGeneration += 1
                abandonFocusLocked()
                val line = "Audio: focus released after ${idleNanos / 1_000_000L}ms without PCM"
                Log.i(TAG, line)
                runCatching { report(line) }
                return@Runnable
            }
        }
        idleHandler.postDelayed(idleRelease, recheckMillis)
    }

    /**
     * Issue #364: focus events state the volume they want in [focusVolume];
     * the effective media volume composes that with the announcement duck,
     * so neither side can undo the other early. A focus gain during an
     * announcement does not restore full volume before the announcement
     * ends, and a transient-loss mute (0f) always wins over the duck level.
     * While the duck experiment is off the announcement flag is never set
     * and this is exactly the old direct setMediaVolume call.
     */
    private fun setFocusVolume(volume: Float) {
        focusVolume = volume
        if (announcementDucking) {
            cancelRampLocked()
            setMediaVolume(minOf(volume, DUCKED_VOLUME))
        } else if (volume < mediaVolume) {
            cancelRampLocked()
            setMediaVolume(volume)
        } else if (volume > mediaVolume) {
            if (announcementDuckEnabled) {
                startRampLocked(volume)
            } else {
                setMediaVolume(volume)
            }
        }
    }

    /**
     * Issues #364 & IKVN7Z (experimental, off by default): called from an announcement
     * channel's audio writer on every accepted PCM write. CarPlay keeps the
     * navigation track resident for a whole session, so track lifetime is
     * the wrong signal — only frames actually flowing count as an
     * announcement. While frames flow, media is ducked to [DUCKED_VOLUME]
     * (composed with the focus side via [setFocusVolume]); about
     * [ANNOUNCEMENT_RELEASE_MILLIS] after the last frame, the release check
     * restores whatever volume the focus side currently wants through a smooth ramp.
     */
    fun onAnnouncementFrame(channel: AudioChannel) {
        if (!announcementDuckEnabled || closed) return
        if (channel == AudioChannel.MEDIA) return
        lastAnnouncementNanos = nowNs()
        synchronized(this) {
            if (closed) return
            if (!announcementDucking) {
                announcementDucking = true
                announcementChannel = channel
                cancelRampLocked()
                val line = "Audio: announcement duck engaged channel=$channel"
                Log.i(TAG, line)
                runCatching { report(line) }
                setMediaVolume(minOf(focusVolume, duckedVolume))
            } else if (rampTargetVolume != null) {
                cancelRampLocked()
                setMediaVolume(minOf(focusVolume, duckedVolume))
            }
            if (announcementTimerArmed) return
            announcementTimerArmed = true
        }
        idleHandler.postDelayed(announcementRelease, ANNOUNCEMENT_RELEASE_MILLIS)
    }

    private val announcementRelease: Runnable = Runnable {
        val recheckMillis: Long
        synchronized(this) {
            announcementTimerArmed = false
            if (closed || !announcementDucking) return@Runnable
            val idleNanos = nowNs() - lastAnnouncementNanos
            if (idleNanos < ANNOUNCEMENT_RELEASE_NANOS) {
                recheckMillis = maxOf(20L, (ANNOUNCEMENT_RELEASE_NANOS - idleNanos) / 1_000_000L + ANNOUNCEMENT_RECHECK_MILLIS)
                announcementTimerArmed = true
            } else {
                announcementDucking = false
                val line = "Audio: announcement duck released channel=$announcementChannel" +
                    " after ${idleNanos / 1_000_000L}ms without announcement PCM"
                announcementChannel = null
                Log.i(TAG, line)
                runCatching { report(line) }
                startRampLocked(focusVolume)
                return@Runnable
            }
        }
        idleHandler.postDelayed(announcementRelease, recheckMillis)
    }

    private var rampTargetVolume: Float? = null

    private val volumeRampRunnable: Runnable = Runnable {
        synchronized(this) {
            if (closed || announcementDucking) {
                rampTargetVolume = null
                return@Runnable
            }
            val target = rampTargetVolume ?: return@Runnable
            val remaining = target - mediaVolume
            if (remaining <= 0.001f) {
                rampTargetVolume = null
                setMediaVolume(target)
                return@Runnable
            }
            val step = if (remaining > 0.16f) RAMP_STEP_COARSE else RAMP_STEP_FINE
            val nextVolume = minOf(target, mediaVolume + step)
            setMediaVolume(nextVolume)
            if (nextVolume < target) {
                idleHandler.postDelayed(volumeRampRunnable, RAMP_STEP_INTERVAL_MILLIS)
            } else {
                rampTargetVolume = null
            }
        }
    }

    private fun startRampLocked(target: Float) {
        if (closed || announcementDucking) {
            cancelRampLocked()
            return
        }
        if (target <= mediaVolume) {
            cancelRampLocked()
            setMediaVolume(target)
            return
        }
        rampTargetVolume = target
        idleHandler.removeCallbacks(volumeRampRunnable)
        idleHandler.postDelayed(volumeRampRunnable, RAMP_STEP_INTERVAL_MILLIS)
    }

    private fun cancelRampLocked() {
        if (rampTargetVolume != null) {
            rampTargetVolume = null
            runCatching { idleHandler.removeCallbacks(volumeRampRunnable) }
        }
    }

    private fun setMediaVolume(volume: Float) {
        mediaVolume = volume
        active.forEach { (track, entry) -> applyMediaVolume(track, entry) }
    }

    private fun applyMediaVolume(track: AudioTrack, entry: Entry) {
        // Telephony and assistant speech remain audible, and navigation never enters this map.
        // This changes only the renderer's relative gain, never Android's user stream volume.
        if (entry.channel != AudioChannel.MEDIA || entry.appliedVolume == mediaVolume) return
        val applied = runCatching { track.setStereoVolume(mediaVolume, mediaVolume) == AudioTrack.SUCCESS }.getOrDefault(false)
        if (applied) entry.appliedVolume = mediaVolume
    }

    private fun AudioChannel.focusPriority(): Int = when (this) {
        AudioChannel.MEDIA -> 3
        AudioChannel.PHONE -> 2
        AudioChannel.ASSISTANT -> 1
        AudioChannel.NAVIGATION -> 0
    }

    internal companion object {
        const val TAG = "DiPlay-AudioFocus"
        const val FULL_VOLUME = 1f
        const val DEFAULT_DUCK_VOLUME_PERCENT = 20
        const val DUCKED_VOLUME = 0.2f
        /**
         * Issues #364 & IKVN7Z: hold the duck briefly past the last announcement frame
         * so a prompt split into bursts does not pump the media volume. Shortened from
         * 1,500ms to 200ms with a smooth volume ramp-up on release.
         */
        const val ANNOUNCEMENT_RELEASE_MILLIS = 200L
        const val ANNOUNCEMENT_RELEASE_NANOS = ANNOUNCEMENT_RELEASE_MILLIS * 1_000_000L
        const val ANNOUNCEMENT_RECHECK_MILLIS = 50L
        /** Volume ramp recovery step sizes and cadence (Issue IKVN7Z). */
        const val RAMP_STEP_COARSE = 0.08f
        const val RAMP_STEP_FINE = 0.04f
        const val RAMP_STEP_INTERVAL_MILLIS = 25L
        /** CarPlay media may pause between songs; only a long silence gives focus back. */
        const val IDLE_RELEASE_MILLIS = 10_000L
        const val IDLE_RELEASE_NANOS = IDLE_RELEASE_MILLIS * 1_000_000L
        const val IDLE_RECHECK_MILLIS = 500L
    }
}
