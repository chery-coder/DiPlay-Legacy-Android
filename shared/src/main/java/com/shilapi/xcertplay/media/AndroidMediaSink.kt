package com.shilapi.xcertplay.media

import android.content.Context
import android.util.Log
import android.view.Surface
import com.shilapi.xcertplay.airplay.AudioFormat
import com.shilapi.xcertplay.airplay.AudioStreamId
import com.shilapi.xcertplay.airplay.MediaSink
import com.shilapi.xcertplay.airplay.MicrophoneConfig
import com.shilapi.xcertplay.airplay.VideoCodec
import java.util.concurrent.ConcurrentHashMap

/**
 * Android rendering backend for the CarPlay media engine. Video frames are
 * decoded with MediaCodec onto a Surface; audio streams are decoded to PCM and
 * played through AudioTrack. Each audio stream keeps its own track and usage so
 * media and navigation guidance stay independently routable. Call [close]
 * when the session tears down.
 */
class AndroidMediaSink(
    surface: Surface? = null,
    videoWidth: Int = 1280,
    videoHeight: Int = 720,
    preferSoftwareHevcDecoder: Boolean = false,
    private val advancedAudioChannelMapping: Boolean = false,
    /** Issue #343-Q1: route the call downlink through the music stream (experimental). */
    private val telephonyDownlinkViaMusic: Boolean = false,
    /** Issue #364: duck media while announcement audio flows (experimental). */
    announcementDuck: Boolean = false,
    private val audioFocusEnabled: Boolean = false,
    audioFocusAutoYield: Boolean = true,
    /** Issue #290: media focus exclusive mode; read per session, default keeps MAY_DUCK. */
    mediaFocusExclusive: Boolean = false,
    private val mediaChannel: Int = 0,
    private val navigationChannel: Int = 0,
    /** Issues #253/#263 & IL0HDR: per-stream PCM volume in percent (100 = unchanged). */
    mediaVolumePercent: Int = 100,
    navigationVolumePercent: Int = 100,
    callVolumePercent: Int = 100,
    siriVolumePercent: Int = 100,
    /** IL2357: media volume percent while ducked by navigation/prompts (0..100, default 20%). */
    duckVolumePercent: Int = DEFAULT_DUCK_VOLUME_PERCENT,
    context: Context? = null,
    private val navigationStreamType: Int = AudioChannelMapper.DEFAULT_NAVIGATION_STREAM_TYPE,
    onScreenStreamActiveChanged: ((Int, Boolean) -> Unit)? = null,
    private val mediaBufferMillis: Int = MediaAudioBuffer.DEFAULT_MILLIS,
    private val onAudioDiagnostic: (String) -> Unit = {},
    /** True while any music ("media") audio stream is running; called from media threads. */
    private val onMediaAudioChanged: (Boolean) -> Unit = {},
    /** Opt-in call echo cancellation, replacing a controllable platform canceller while available. */
    private val callEchoCancellation: Boolean = false,
    /** Cut the bass that head units add when they play a call as music. */
    private val callVoiceFilter: Boolean = false,
    private val callMicCompatibility: Boolean = false,
    /**
     * Smooth video: show main-screen frames at the iPhone's frame time plus a delay that starts here and
     * then follows how late the decoder releases frames ([PacingDelay]); 0 shows each as soon as it is
     * decoded. Only a SurfaceView honours the timestamps, so the host sets it with one.
     */
    private val videoPacingDelayMillis: Int = 0,
    /** IKTCRS §5 R1: automatically reopen stuck audio renderers when packets flow but playback has stalled. */
    private val audioRecoveryEnabled: Boolean = true,
) : MediaSink {
    // Each downlink publishes its own reference; a mic must match that stream and sample rate.
    private val callEchoReferences = ConcurrentHashMap<AudioStreamId, EchoReference>()
    @Volatile private var currentMediaVolumePercent: Int = mediaVolumePercent
    @Volatile private var currentNavigationVolumePercent: Int = navigationVolumePercent
    @Volatile private var currentCallVolumePercent: Int = callVolumePercent
    @Volatile private var currentSiriVolumePercent: Int = siriVolumePercent
    @Volatile private var currentDuckVolumePercent: Int = duckVolumePercent.coerceIn(0, 100)
    @Volatile private var audioDucked: Boolean = false
    @Volatile private var currentDuckGain: Double = 1.0
    private val appContext = context?.applicationContext
    private val callRouting = CallAudioRouting(appContext, onAudioDiagnostic)
    private val audioFocusCoordinator = AudioFocusCoordinator(
        appContext,
        audioFocusEnabled,
        audioFocusAutoYield,
        onAudioDiagnostic,
        mediaFocusExclusive = mediaFocusExclusive,
        announcementDuckEnabled = announcementDuck,
        initialDuckVolumePercent = currentDuckVolumePercent,
    )
    @Volatile private var externalAudioFocusGainListener: (() -> Unit)? = null

    init {
        audioFocusCoordinator.onAudioFocusGain = {
            // IKTCRS §5 D0: correlate focus gain with starved status to separate phone stall from focus drop
            audioRenderers.forEach { (id, renderer) ->
                if (renderer.isStarved) {
                    val line = "audio focus gained while starved type=${id.type} audioType=${id.audioType}"
                    Log.i(TAG, line)
                    runCatching { onAudioDiagnostic(line) }
                }
            }
            try { externalAudioFocusGainListener?.invoke() } catch (_: Exception) {}
        }
    }

    /** The media-key session may own Android's current focus request for this same sink. */
    fun onMediaAudioFocusChanged(change: Int) {
        audioFocusCoordinator.onExternalFocusChange(change)
    }

    fun setOnAudioFocusGainListener(listener: (() -> Unit)?) {
        externalAudioFocusGainListener = listener
    }

    private val videoDecoders = ConcurrentHashMap<Int, VideoDecoder>()
    // Surface capture, worker publication, retirement and detach snapshots share one ownership boundary.
    // Native codec work and waits never run under this lock.
    private val videoOwnershipLock = Any()
    // Closed decoders whose workers may still hold a codec on a surface until they exit; a surface
    // detach also waits for them.
    private val closingVideoDecoders = java.util.Collections.newSetFromMap(ConcurrentHashMap<VideoDecoder, Boolean>())
    // How long a surface detach waits for decoders to confirm, and then for an unconfirmed one to exit
    // after it is closed. Variables so tests can shorten them.
    internal var detachTimeoutNanos = 2_000_000_000L
    internal var detachGraceNanos = 500_000_000L
    private val mediaAudioTypes = mutableSetOf<AudioStreamId>()
    private val audioRenderers = ConcurrentHashMap<AudioStreamId, AudioRenderer>()
    private val microphoneUplinks = ConcurrentHashMap<AudioStreamId, MicrophoneUplink>()

    private val video = CarPlayVideoOutput(
        surface = surface,
        videoWidth = videoWidth,
        videoHeight = videoHeight,
        preferSoftwareHevcDecoder = preferSoftwareHevcDecoder,
        videoPacingDelayMillis = videoPacingDelayMillis,
        onScreenStreamActiveChanged = onScreenStreamActiveChanged,
        videoOwnershipLock = videoOwnershipLock,
        activeDecoders = { videoDecoders },
        closingVideoDecoders = closingVideoDecoders,
        retire = ::retire,
    )

    /** Optional raw H.264/H.265 tap for Browser Cast mirroring (main screen only). */
    interface RawVideoTap {
        fun onVideoConfig(type: Int, codec: VideoCodec, codecData: ByteArray)
        fun onVideoFrame(type: Int, naluBytes: ByteArray)
        fun onScreenStreamActive(type: Int, active: Boolean)
    }

    var rawVideoTap: RawVideoTap?
        get() = video.rawVideoTap
        set(value) { video.rawVideoTap = value }

    /** Optional raw PCM16LE tap `(sampleRateHz, channels, pcm, offset, length)` for Browser Cast. */
    @Volatile
    var rawAudioTap: ((Int, Int, ByteArray, Int, Int) -> Unit)? = null

    override fun setVideoRecoveryHandler(type: Int, handler: () -> Unit) =
        video.setVideoRecoveryHandler(type, handler)

    override fun setVideoDiagnosticHandler(type: Int, handler: (String) -> Unit) =
        video.setVideoDiagnosticHandler(type, handler)

    fun setSurface(type: Int, surface: Surface) = video.setSurface(type, surface)
    fun clearSurface(type: Int, surface: Surface) = video.clearSurface(type, surface)

    /**
     * Starts moving every decoder of this sink off [surface], which a SurfaceHolder destroy callback must
     * not return before. Each worker decides from the surface its codec actually renders to, after any
     * surface change queued before this: one already elsewhere has nothing to do. With [parkMain] the
     * main-screen decoder moves to an offscreen consumer it owns and keeps its state (smooth video, so the
     * picture can return at once); other decoders are released. Decoders closed earlier whose workers have
     * not exited yet are waited for too. [SurfaceDetach.await] returns the result.
     */
    fun beginSurfaceDetach(surface: Surface, parkMain: Boolean): SurfaceDetach =
        video.beginSurfaceDetach(surface, parkMain, detachTimeoutNanos, detachGraceNanos)

    /** A surface detach in flight across one sink's decoders; see [beginSurfaceDetach]. */
    class SurfaceDetach internal constructor(
        internal val requests: List<SurfaceDetachRequest>,
        private val steps: List<() -> Boolean>,
    ) {
        /**
         * Waits until every decoder has let go of the surface (moved, parked, released, or its worker
         * exited). False when one did not confirm in time and its worker, closed then, did not exit within
         * the grace period either; nothing more can be done from here, as with any native call that hangs.
         */
        fun await(): Boolean = steps.map { it() }.all { it }
    }

    /** Closes a stream's decoder and keeps it visible to surface detaches until its worker exits. */
    private fun retire(type: Int, decoder: VideoDecoder) {
        synchronized(videoOwnershipLock) {
            // A timed-out detach can reach here after the worker has already completed cleanup. Its
            // onExit removed both registrations; do not republish it after its sole release notification.
            if (videoDecoders[type] !== decoder && decoder !in closingVideoDecoders) return
            closingVideoDecoders += decoder
            videoDecoders.remove(type, decoder)
            decoder.close()
        }
    }

    /** After [close], waits up to [timeoutMillis] for this sink's decoders to release their codecs. */
    fun awaitVideoReleased(timeoutMillis: Long): Boolean = video.awaitVideoReleased(timeoutMillis)

    /** After [close], observes actual release of the tracked stream codecs, outside ownership locks. */
    fun whenVideoReleased(onReleased: () -> Unit) = video.whenVideoReleased(onReleased)

    /** True when this sink paces main-screen frames (smooth video); fixed for its lifetime. */
    val videoPacingEnabled: Boolean get() = videoPacingDelayMillis > 0

    /** Requests a keyframe for stream [type], e.g. after its surface came back. */
    fun refreshPicture(type: Int) = video.refreshPicture(type)

    /** Issue #315: legacy reverse strategy — release stream [type]'s decoder and stop its input pump. */
    fun suspendVideoForReverse(type: Int) = video.suspendVideoForReverse(type)

    /** Issue #315: legacy reverse strategy — cold-start stream [type]'s decoder after the exit delay. */
    fun resumeVideoFromReverse(type: Int) = video.resumeVideoFromReverse(type)

    /**
     * Also decodes stream [type] onto [surface] with its own decoder, one per [key], which
     * starts at the next keyframe it asks for; null stops it. The stream's own surface is not affected.
     */
    fun setMirrorSurface(type: Int, key: String, surface: Surface?) = video.setMirrorSurface(type, key, surface)

    fun setScreenStreamActiveChangedListener(listener: ((Int, Boolean) -> Unit)?) =
        video.setScreenStreamActiveChangedListener(listener)

    override fun onVideoCodec(type: Int, codec: VideoCodec) = video.onVideoCodec(type, codec)
    override fun onVideoConfig(type: Int, codecData: ByteArray) = video.onVideoConfig(type, codecData)
    override fun onVideoFrame(type: Int, naluBytes: ByteArray) = video.onVideoFrame(type, naluBytes, 0L, 0L)

    override fun onVideoFrame(type: Int, naluBytes: ByteArray, senderNanos: Long, arrivalNanos: Long) =
        video.onVideoFrame(type, naluBytes, senderNanos, arrivalNanos)

    override fun onVideoFrameDropped(type: Int) = video.onVideoFrameDropped(type)
    override fun onScreenStreamActive(type: Int, active: Boolean) = video.onScreenStreamActive(type, active)

    override fun onAudioStarted(id: AudioStreamId, format: AudioFormat, firstSample: Int) {
        audioRenderer(id, format).start()
        if (format.audioType == "media") updateMediaAudio(id, true)
    }

    override fun onAudioRtp(id: AudioStreamId, format: AudioFormat, rtp: ByteArray, sample: Int) {
        audioRenderer(id, format).submit(rtp, sample)
    }

    override fun onAudioStopped(id: AudioStreamId) {
        synchronized(this) {
            audioRenderers.remove(id)?.close()
            callEchoReferences.remove(id)
        }
        updateMediaAudio(id, false)
    }

    private fun updateMediaAudio(id: AudioStreamId, active: Boolean) {
        val (before, after) = synchronized(mediaAudioTypes) {
            val before = mediaAudioTypes.isNotEmpty()
            if (active) mediaAudioTypes.add(id) else mediaAudioTypes.remove(id)
            before to mediaAudioTypes.isNotEmpty()
        }
        if (before != after) onMediaAudioChanged(after)
    }

    override fun onMicrophoneStarted(id: AudioStreamId, config: MicrophoneConfig) {
        // This callback runs on the downlink thread; microphone failures must not stop playback.
        try {
            if (config.audioType == "telephony") {
                // Issue #290: the call volume boost does not need the communication
                // mode, so it runs even when mic compatibility skips the mode.
                callRouting.boostCallStreamVolume()
                // Issue #343: with the downlink on the music stream, entering the
                // communication mode is the one remaining difference from the
                // audible media path on firmware that takes over output routing
                // in that mode — skip it while the experiment is on.
                if (telephonyDownlinkViaMusic) {
                    runCatching {
                        onAudioDiagnostic("Audio: communication mode skipped for telephony; downlink via music stream (experimental)")
                    }
                } else if (!callMicCompatibility) {
                    callRouting.enterCommunicationMode(id)
                }
            }
            // Issue #272 follow-up: call echo complaints were undiagnosable because a
            // missing echo reference was silent — the uplink only logs when one is
            // present. State all three inputs whenever a call microphone starts.
            if (config.audioType == TELEPHONY_AUDIO_TYPE) {
                runCatching {
                    onAudioDiagnostic(
                        "Microphone: echo state aecSetting=$callEchoCancellation micCompatibility=$callMicCompatibility " +
                            "referencePresent=${callEchoReferences[id] != null}",
                    )
                }
            }
            val uplink = microphoneUplinks.computeIfAbsent(id) {
                MicrophoneUplink(
                    config = config,
                    onDiagnostic = onAudioDiagnostic,
                    echoReference = if (config.audioType == TELEPHONY_AUDIO_TYPE && !callMicCompatibility) callEchoReferences[id] else null,
                    callMicCompatibility = callMicCompatibility,
                    context = appContext,
                )
            }
            if (!uplink.start()) {
                microphoneUplinks.remove(id, uplink)
                callRouting.restoreAudioMode(id)
            }
        } catch (error: Exception) {
            Log.e("xcertplay-usb", "microphone start failed stream=$id", error)
            MicrophoneCaptureStats.reportStartFailure(config, error, onAudioDiagnostic)
            onMicrophoneStopped(id)
        }
    }

    override fun onMicrophoneStopped(id: AudioStreamId) {
        try {
            microphoneUplinks.remove(id)?.close()
        } finally {
            callRouting.restoreAudioMode(id)
        }
    }

    fun close() {
        video.close()
        // Audio workers close asynchronously; none may reacquire focus after their sink closes.
        audioFocusCoordinator.close()
        audioRenderers.values.forEach(AudioRenderer::close)
        audioRenderers.clear()
        callEchoReferences.clear()
        val hadMedia = synchronized(mediaAudioTypes) { mediaAudioTypes.isNotEmpty().also { mediaAudioTypes.clear() } }
        if (hadMedia) onMediaAudioChanged(false)
        try {
            microphoneUplinks.values.forEach(MicrophoneUplink::close)
        } finally {
            microphoneUplinks.clear()
            callRouting.restoreAudioMode(null)
        }
    }

    internal fun reopenAudioRenderer(id: AudioStreamId, reason: String) {
        if (!audioRecoveryEnabled) return
        val line = "audio renderer reopened type=${id.type} audioType=${id.audioType} reason=$reason"
        Log.w(TAG, line)
        runCatching { onAudioDiagnostic(line) }
        val closed = synchronized(this) {
            audioRenderers.remove(id)
        }
        closed?.close()
    }

    @Synchronized
    private fun audioRenderer(id: AudioStreamId, format: AudioFormat): AudioRenderer {
        val existing = audioRenderers[id]
        if (existing?.format == format) return existing
        existing?.close()
        // A replacement owns a fresh ring: the old worker can still finish a blocking write.
        val echoReference = if (callEchoCancellation && format.audioType == TELEPHONY_AUDIO_TYPE && format.sampleRate > 0) {
            EchoReference(format.sampleRate).also { callEchoReferences[id] = it }
        } else {
            callEchoReferences.remove(id)
            null
        }
        return AudioRenderer(
            format,
            advancedAudioChannelMapping,
            telephonyDownlinkViaMusic,
            audioFocusEnabled,
            mediaChannel,
            navigationChannel,
            audioFocusCoordinator,
            navigationStreamType,
            mediaBufferMillis,
            onAudioDiagnostic,
            echoReference,
            callVoiceFilter && format.audioType == TELEPHONY_AUDIO_TYPE,
            volumePercent = volumePercentFor(format),
            onStalled = { reason -> reopenAudioRenderer(id, reason) },
            onPcmOutput = { rate, ch, buf, off, len ->
                rawAudioTap?.invoke(rate, ch, buf, off, len)
            },
        ).also {
            // Port of upstream #797: if the call lands on the earpiece, move it to the loudspeaker.
            if (format.audioType == TELEPHONY_AUDIO_TYPE) it.onRoutedToEarpiece = { callRouting.moveCallToLoudspeaker(id) }
            audioRenderers[id] = it
            if (format.audioType.equals("media", ignoreCase = true) && currentDuckGain < 1.0) {
                it.setDuckGain(currentDuckGain, 0)
            }
            registerActiveSink(this)
        }
    }

    override fun onAudioDuck(ducked: Boolean, volume: Float, durationMs: Int) {
        audioDucked = ducked
        val target = if (ducked) currentDuckVolumePercent / 100.0 else 1.0
        val rampMs = durationMs.coerceIn(PcmGainRamper.MIN_DUCK_RAMP_MS, PcmGainRamper.MAX_RAMP_MS)
        currentDuckGain = target
        audioRenderers.values.forEach { renderer ->
            if (renderer.format.audioType.equals("media", ignoreCase = true)) {
                renderer.setDuckGain(target, rampMs)
            }
        }
    }

    /** Updates the music ducking ratio (0..100%) immediately without reconnecting. */
    fun updateDuckVolumePercent(percent: Int) {
        val clean = percent.coerceIn(0, 100)
        currentDuckVolumePercent = clean
        audioFocusCoordinator.setDuckVolumePercent(clean)
        if (audioDucked) {
            val target = clean / 100.0
            currentDuckGain = target
            audioRenderers.values.forEach { renderer ->
                if (renderer.format.audioType.equals("media", ignoreCase = true)) {
                    renderer.setDuckGain(target, PcmGainRamper.DEFAULT_SLIDER_RAMP_MS)
                }
            }
        }
    }

    internal fun volumePercentFor(format: AudioFormat): Int = resolveVolumePercent(
        format = format,
        mediaPercent = currentMediaVolumePercent,
        navigationPercent = currentNavigationVolumePercent,
        callPercent = currentCallVolumePercent,
        siriPercent = currentSiriVolumePercent,
    )

    /** Updates per-stream PCM gains immediately for all active audio renderers without reconnecting. */
    fun updateStreamVolumes(
        mediaPercent: Int,
        navigationPercent: Int,
        callPercent: Int,
        siriPercent: Int,
    ) {
        currentMediaVolumePercent = mediaPercent.coerceIn(0, 150)
        currentNavigationVolumePercent = navigationPercent.coerceIn(0, 150)
        currentCallVolumePercent = callPercent.coerceIn(0, 150)
        currentSiriVolumePercent = siriPercent.coerceIn(0, 150)
        audioRenderers.values.forEach { renderer ->
            renderer.updateVolumePercent(volumePercentFor(renderer.format))
        }
    }

    companion object {
        internal const val TAG = "xcertplay-usb"
        internal const val TELEPHONY_AUDIO_TYPE = "telephony"
        const val DEFAULT_DUCK_VOLUME_PERCENT = 20
        private val activeInstances = java.util.concurrent.CopyOnWriteArrayList<java.lang.ref.WeakReference<AndroidMediaSink>>()

        internal fun resolveVolumePercent(
            format: AudioFormat,
            mediaPercent: Int,
            navigationPercent: Int,
            callPercent: Int,
            siriPercent: Int,
        ): Int = when {
            format.audioType.equals("media", ignoreCase = true) -> mediaPercent
            format.audioType.equals(TELEPHONY_AUDIO_TYPE, ignoreCase = true) -> callPercent
            format.audioType.equals("speechrecognition", ignoreCase = true) ||
                format.audioType.equals("assistant", ignoreCase = true) -> siriPercent
            format.audioType.equals("navigation", ignoreCase = true) ||
                format.audioType.equals("alert", ignoreCase = true) ||
                (format.payloadType == 101 && format.audioType.equals("default", ignoreCase = true)) -> navigationPercent
            else -> 100
        }

        private fun registerActiveSink(sink: AndroidMediaSink) {
            if (activeInstances.any { it.get() === sink }) return
            activeInstances.add(java.lang.ref.WeakReference(sink))
        }

        /** Broadcasts live stream volume changes from Settings to any active CarPlay audio sink. */
        fun updateActiveStreamVolumes(
            mediaPercent: Int,
            navigationPercent: Int,
            callPercent: Int,
            siriPercent: Int,
        ) {
            val stale = mutableListOf<java.lang.ref.WeakReference<AndroidMediaSink>>()
            for (ref in activeInstances) {
                val sink = ref.get()
                if (sink == null) {
                    stale.add(ref)
                } else {
                    sink.updateStreamVolumes(mediaPercent, navigationPercent, callPercent, siriPercent)
                }
            }
            if (stale.isNotEmpty()) activeInstances.removeAll(stale)
        }

        /** Broadcasts live ducking ratio changes from Settings to any active CarPlay audio sink. */
        fun updateActiveDuckVolume(percent: Int) {
            val stale = mutableListOf<java.lang.ref.WeakReference<AndroidMediaSink>>()
            for (ref in activeInstances) {
                val sink = ref.get()
                if (sink == null) {
                    stale.add(ref)
                } else {
                    sink.updateDuckVolumePercent(percent)
                }
            }
            if (stale.isNotEmpty()) activeInstances.removeAll(stale)
        }
    }
}
