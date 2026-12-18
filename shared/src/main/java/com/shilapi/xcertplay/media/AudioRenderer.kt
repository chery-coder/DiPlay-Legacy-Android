package com.shilapi.xcertplay.media

import android.media.AudioAttributes
import android.media.AudioFormat as AndroidAudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import com.shilapi.xcertplay.airplay.AudioCodecKind
import com.shilapi.xcertplay.airplay.AudioFormat
import com.shilapi.xcertplay.airplay.toHexString
import com.shilapi.xcertplay.compat.isRealSdkAtLeast
import com.shilapi.xcertplay.compat.realSdkInt
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Issue #309: peak |sample| of a PCM16-LE chunk (the decoder output format
 * this file already assumes in its fade/gain passes). Silence reads 0, full
 * scale reads 32768. A trailing odd byte is ignored, like the fade pass.
 */
internal fun pcm16Peak(data: ByteArray, offset: Int, length: Int): Int {
    var peak = 0
    var i = offset
    val end = offset + length - 1
    while (i < end) {
        val sample = (data[i].toInt() and 0xff) or (data[i + 1].toInt() shl 8)
        val magnitude = if (sample == -32768) 32768 else if (sample < 0) -sample else sample
        if (magnitude > peak) peak = magnitude
        i += 2
    }
    return peak
}

/** Decodes AAC-LC/Opus to PCM and plays it, or plays wired LPCM directly. */
internal class AudioRenderer(
    val format: AudioFormat,
    private val advancedAudioChannelMapping: Boolean,
    private val telephonyDownlinkViaMusic: Boolean,
    private val audioFocusEnabled: Boolean,
    private val mediaChannel: Int,
    private val navigationChannel: Int,
    private val audioFocusCoordinator: AudioFocusCoordinator,
    private val navigationStreamType: Int,
    private val mediaBufferMillis: Int,
    private val report: (String) -> Unit,
    /** Receives the played call audio so the call microphone can cancel its echo. */
    private val echoReference: EchoReference? = null,
    voiceFilter: Boolean = false,
    /** Called when this call's track is routed to the earpiece; the sink moves the call to the loudspeaker. */
    var onRoutedToEarpiece: (() -> Unit)? = null,
    private var routingListener: Any? = null,
    /** Issues #253/#263 & IL0HDR: this stream's PCM volume in percent (100 = unchanged). */
    @Volatile private var volumePercent: Int = 100,
    private val onStalled: ((String) -> Unit)? = null,
    private val onPcmOutput: ((Int, Int, ByteArray, Int, Int) -> Unit)? = null,
) : Closeable {
    val isStarved: Boolean get() = zeroRxWindows >= STARVED_WINDOWS
    private var consecutiveRxWindows = 0

    private val pcmChannels = if (format.channels >= 2) 2 else 1
    private val voiceFilter = if (voiceFilter && format.sampleRate > 0) VoiceFilter(format.sampleRate, pcmChannels) else null
    private val gainRamper = PcmGainRamper(initialVolumePercent = volumePercent)

    fun updateVolumePercent(percent: Int) {
        volumePercent = percent
        gainRamper.setUserVolumePercent(percent)
    }

    fun setDuckGain(duckGain: Double, rampMs: Int) {
        gainRamper.setDuckGain(duckGain, rampMs)
    }

    // Keep absent framework types out of Dalvik's erased lambda/field casts on KitKat.
    private var trackAttributes: Any? = null
    private var mappedChannel: AudioChannel? = null
    private val queue = AudioPacketQueue(format.sampleRate, mediaBufferMillis) { backlogLimitMs ->
        Log.w(TAG, "audio backlog over ${backlogLimitMs}ms; dropping oldest packets to bound latency")
        report("Audio: backlog trimmed audioType=${format.audioType} limitMs=$backlogLimitMs")
    }
    @Volatile private var running = true
    @Volatile private var started = false
    private var codec: MediaCodec? = null
    /** Issue #272: state for recovering a decoder whose initial create failed. */
    private var codecMime: String? = null
    private var decoderCreateRetries = 0
    private var lastDecoderCreateRetryNanos = 0L
    /** Issue #272: bundled libopus path for ROMs with no MediaCodec Opus decoder at all. */
    private var softwareOpusDecoder: NativeOpusDecoder? = null
    private var track: AudioTrack? = null
    private var pcm = ByteArray(64 * 1024)
    private var playbackStarted = false
    private var prebufferBytes = 0
    private var startThresholdBytes = 0
    private var fadeApplied = false
    private var firstAacPayloadLogged = false
    private var firstOpusShortPacketLogged = false
    private var firstInputQueuedLogged = false
    private var inputQueued = 0
    private var inputDropped = 0
    private var shortOpusPackets = 0
    private var decoderUnavailablePackets = 0
    private var outputBuffers = 0
    private var firstPcmLogged = false
    private var firstPcmWriteReported = false
    private val packetsReceived = AtomicInteger()
    private val lastArrivalNs = AtomicLong()
    private val maxArrivalGapMs = AtomicLong()
    private val frameBytes = if (format.channels >= 2) 4 else 2
    private var totalWrittenFrames = 0L
    private var writtenFramesThisWindow = 0L
    private var pcmPeakThisWindow = 0
    private var writeErrorsThisWindow = 0
    private var lastWriteErrorCode: Int? = null
    private var zeroWritesThisWindow = 0
    private var partialWritesThisWindow = 0
    private var lastPlaybackHeadFrames: Long? = null
    private var maxWriteMs = 0L
    private var statsWindowStartNs = 0L
    /** IKTCRS: consecutive stats windows with zero received packets. */
    private var zeroRxWindows = 0
    private var statsLastUnderruns = 0
    private var bytesPerSecond = 0
    private val bufferProgress = AudioBufferProgress(if (format.channels >= 2) 4 else 2)
    private var underrunsAtPlaybackStart = 0
    private var lastPcmWriteNs = 0L
    private var rebufferCount = 0
    @Volatile
    private var diagnosticStage = "starting"
    private var lastDecoderOutputMetadata: String? = null
    private var decoderOutputReports = 0
    // Issue #170: set once the platform AAC decoder is proven degenerate and swapped out.
    private var softwareAacFallbackDone = false
    private enum class AacDecoderMode { ADTS_WITH_CSD0, ADTS_WITHOUT_CSD0, RAW_WITH_CSD0 }
    private var aacDecoderMode = if (realSdkInt() <= Build.VERSION_CODES.JELLY_BEAN_MR1) {
        AacDecoderMode.ADTS_WITHOUT_CSD0
    } else {
        AacDecoderMode.ADTS_WITH_CSD0
    }
    private val triedAacModes = mutableSetOf(aacDecoderMode)
    // IKTCRS: track worker loop heartbeats so submit() on the UDP receive thread can
    // report if the audio worker stalls (e.g. blocked in AudioTrack.write).
    private val workerProgressNs = AtomicLong(0L)
    private val lastStallReportNs = AtomicLong(0L)
    private val thread = Thread(::run, "carplay-audio").apply { isDaemon = true }

    fun start() {
        if (started) return
        started = true
        thread.start()
    }

    fun submit(rtp: ByteArray, sample: Int) {
        if (started) {
            packetsReceived.incrementAndGet()
            val now = System.nanoTime()
            val previous = lastArrivalNs.getAndSet(now)
            if (previous != 0L) {
                val gap = (now - previous) / 1_000_000L
                var old = maxArrivalGapMs.get()
                while (gap > old && !maxArrivalGapMs.compareAndSet(old, gap)) old = maxArrivalGapMs.get()
            }
            if (running) {
                val lastProgress = workerProgressNs.get()
                if (lastProgress != 0L && now - lastProgress >= WORKER_STALL_THRESHOLD_NS) {
                    val prevReport = lastStallReportNs.get()
                    if (now - prevReport >= WORKER_STALL_REPORT_INTERVAL_NS &&
                        lastStallReportNs.compareAndSet(prevReport, now)
                    ) {
                        val stalledMs = (now - lastProgress) / 1_000_000L
                        report(
                            "Audio: worker stalled audioType=${format.audioType} stage=$diagnosticStage " +
                                "stalledMs=$stalledMs queue=${queue.size} dropped=${queue.dropped} " +
                                "playing=$playbackStarted",
                        )
                    }
                }
            }
        }
        if (!started) return
        queue.offer(rtp, sample)
    }

    override fun close() {
        running = false
        thread.interrupt()
    }

    private fun run() {
        try {
            runCatching { report("Audio: starting api=${Build.VERSION.SDK_INT} " +
                "audioType=${format.audioType} codec=${format.codec} rate=${format.sampleRate} channels=${format.channels} " +
                "mapping=${if (advancedAudioChannelMapping) "automotive" else "mobile"} " +
                "mediaChannel=$mediaChannel navigationChannel=$navigationChannel volume=$volumePercent% focus=$audioFocusEnabled") }
            when (format.codec) {
                AudioCodecKind.AAC_LC -> configureCodec(MediaFormat.MIMETYPE_AUDIO_AAC)
                AudioCodecKind.OPUS -> configureCodec(MediaFormat.MIMETYPE_AUDIO_OPUS)
                AudioCodecKind.LPCM -> Unit
            }
            createTrack()
            diagnosticStage = "focus"
            requestAudioFocus()
            workerProgressNs.set(System.nanoTime())
            while (running) {
                workerProgressNs.set(System.nanoTime())
                try {
                    diagnosticStage = "packet"
                    queue.poll(AUDIO_POLL_MILLIS)?.let(::handle)
                    // Output becomes ready asynchronously, including after the last packet of a burst.
                    // Waiting for the next UDP packet can strand decoded sound for hundreds of ms.
                    diagnosticStage = "decoder-output"
                    codec?.let(::drainCodec)
                    diagnosticStage = "buffer-maintenance"
                    maintainPlaybackBuffer()
                    diagnosticStage = "stats"
                    logStatsIfDue()
                } catch (codecError: IllegalStateException) {
                    // IKYVZE: Android 4.2 (API 17) SoftAAC2 (OMX.google.aac.decoder) can reject
                    // ADTS+csd-0 or raw-AAC on the very first input buffer and enter fatal Error state.
                    // Step through untried AAC modes (ADTS-only without csd-0, raw-AAC with csd-0,
                    // ADTS with csd-0) before giving up.
                    val nextMode = if (running && format.codec == AudioCodecKind.AAC_LC && outputBuffers == 0) {
                        listOf(
                            AacDecoderMode.ADTS_WITHOUT_CSD0,
                            AacDecoderMode.RAW_WITH_CSD0,
                            AacDecoderMode.ADTS_WITH_CSD0,
                        ).firstOrNull { it !in triedAacModes }
                    } else {
                        null
                    }
                    if (nextMode != null) {
                        triedAacModes.add(nextMode)
                        aacDecoderMode = nextMode
                        report(
                            "Audio: AAC decoder failed before first output " +
                                "(${codecError.message ?: codecError.javaClass.simpleName}); " +
                                "switching to $nextMode software decoder",
                        )
                        val failedCodec = codec
                        codec = null
                        runCatching { failedCodec?.stop() }
                        runCatching { failedCodec?.release() }
                        codec = createConfiguredDecoder(MediaFormat.MIMETYPE_AUDIO_AAC, forceSoftware = true)
                            ?: createConfiguredDecoder(MediaFormat.MIMETYPE_AUDIO_AAC, forceSoftware = false)
                        if (codec == null) throw codecError
                    } else {
                        throw codecError
                    }
                }
            }
        } catch (_: InterruptedException) {
            // Worker shut down.
        } catch (error: Exception) {
            if (running) {
                Log.e(TAG, "audio renderer worker failed", error)
                reportFailure(error)
            }
        } catch (error: LinkageError) {
            // Record an unsupported platform API without changing the existing crash semantics.
            if (running) reportFailure(error)
            throw error
        } finally {
            runCatching { logStatsIfDue(force = true) }
            release()
        }
    }

    private fun configureCodec(mime: String) {
        if (codec != null || softwareOpusDecoder != null) return
        codecMime = mime
        // IKYVZE: AutoChips AC83xx (Android 4.2.2 / API 17) vendor OMX AAC decoders can
        // abort natively (SIGABRT) when configured for CarPlay media audio. Prefer the
        // software AAC decoder first on AC83xx, falling back to platform if absent.
        val preferSoftware = mime == MediaFormat.MIMETYPE_AUDIO_AAC &&
            Build.HARDWARE.lowercase(java.util.Locale.US).contains("ac83")
        if (preferSoftware) {
            report("Audio: prioritizing software decoder for $mime on ${Build.HARDWARE}")
            codec = createConfiguredDecoder(mime, forceSoftware = true)
                ?: createConfiguredDecoder(mime, forceSoftware = false)
            return
        }
        // IKTCRS: Android only added MediaCodec Opus support in API 21 (Android 5.0).
        // On API < 21, calling MediaCodec.createDecoderByType("audio/opus") always throws
        // IOException in native_setup and logs a misleading renderer-failed error before
        // falling back to our bundled libopus decoder. Go straight to NativeOpusDecoder.
        if (mime == MediaFormat.MIMETYPE_AUDIO_OPUS && !isRealSdkAtLeast(Build.VERSION_CODES.LOLLIPOP)) {
            softwareOpusDecoder = NativeOpusDecoder.create(format.sampleRate, format.channels)?.also {
                report(
                    "Audio: using bundled software Opus decoder directly on api=${realSdkInt()} " +
                        "rate=${format.sampleRate} channels=${format.channels}",
                )
            }
            if (softwareOpusDecoder == null) {
                report(
                    "Audio: bundled software Opus decoder unavailable on this device " +
                        "(${NativeOpusDecoder.failureReason ?: "unknown reason"}); " +
                        "this stream will stay silent",
                )
            }
            return
        }
        codec = createConfiguredDecoder(mime, forceSoftware = false)
        if (codec == null) {
            // Issue #272: creating the telephony Opus decoder can fail outright on
            // legacy OMX stacks (native_setup IOException), e.g. raced against the
            // media decoder's release at call start. Fall back to the software
            // decoder right away; feedCodec additionally retries creation while
            // packets keep arriving, so one transient failure cannot mute a stream.
            report("Audio: platform decoder unavailable for $mime; trying software decoder")
            codec = createConfiguredDecoder(mime, forceSoftware = true)
        }
        if (codec == null && mime == MediaFormat.MIMETYPE_AUDIO_OPUS) {
            // Issue #272 (field follow-up): some ROMs have no Opus decoder in
            // MediaCodec at all — the platform create and the OMX.google lookup
            // both come back empty, deterministically, so retries never recover.
            // The project already bundles libopus for the microphone; decode with
            // it and feed the PCM straight to the track.
            softwareOpusDecoder = NativeOpusDecoder.create(format.sampleRate, format.channels)?.also {
                report(
                    "Audio: no platform Opus decoder on this device; using bundled " +
                        "software Opus decoder rate=${format.sampleRate} channels=${format.channels}",
                )
            }
            if (softwareOpusDecoder == null) {
                // Issue #289: this failure used to be silent in reports (logcat
                // only), so a unit whose bundled decoder could not start showed
                // a "ready" stream that decoded zero packets with no explanation.
                report(
                    "Audio: bundled software Opus decoder unavailable on this device " +
                        "(${NativeOpusDecoder.failureReason ?: "unknown reason"}); " +
                        "this stream will stay silent",
                )
            }
        }
    }

    /** Issue #272: bounded, spaced retries of a failed decoder create. */
    private fun retryDecoderCreateIfDue() {
        val mime = codecMime ?: return
        if (decoderCreateRetries >= MAX_DECODER_CREATE_RETRIES) return
        val now = System.nanoTime()
        if (now - lastDecoderCreateRetryNanos < DECODER_CREATE_RETRY_INTERVAL_NANOS) return
        lastDecoderCreateRetryNanos = now
        decoderCreateRetries++
        report("Audio: retrying decoder create attempt=$decoderCreateRetries mime=$mime")
        configureCodec(mime)
    }

    /**
     * Builds, configures and starts an audio decoder without touching [codec], so the
     * degenerate-decoder fallback can construct the replacement before releasing the old one.
     */
    private fun createConfiguredDecoder(mime: String, forceSoftware: Boolean): MediaCodec? {
        diagnosticStage = "decoder-format"
        val mediaFormat = MediaFormat().apply {
            setString(MediaFormat.KEY_MIME, mime)
            setInteger(MediaFormat.KEY_SAMPLE_RATE, format.sampleRate)
            setInteger(MediaFormat.KEY_CHANNEL_COUNT, format.channels)
            // IKYVZE: Android <= 5.1 (API <= 22) legacy OMX audio decoders can SIGABRT in
            // ACodec::setMinBufferSize when KEY_MAX_INPUT_SIZE exceeds native port capacity.
            if (realSdkInt() > Build.VERSION_CODES.LOLLIPOP_MR1) {
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
            }
            if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) {
                when (aacDecoderMode) {
                    AacDecoderMode.ADTS_WITH_CSD0 -> {
                        setInteger(MediaFormat.KEY_IS_ADTS, 1)
                        setByteBuffer("csd-0", ByteBuffer.wrap(aacAudioSpecificConfig()))
                    }
                    AacDecoderMode.ADTS_WITHOUT_CSD0 -> {
                        setInteger(MediaFormat.KEY_IS_ADTS, 1)
                    }
                    AacDecoderMode.RAW_WITH_CSD0 -> {
                        setInteger(MediaFormat.KEY_AAC_PROFILE, AAC_OBJECT_TYPE_LC)
                        setByteBuffer("csd-0", ByteBuffer.wrap(aacAudioSpecificConfig()))
                    }
                }
            } else {
                setByteBuffer("csd-0", ByteBuffer.wrap(opusHead()))
                setByteBuffer("csd-1", ByteBuffer.wrap(opusCodecDelay()))
                setByteBuffer("csd-2", ByteBuffer.wrap(opusSeekPreRoll()))
            }
        }
        if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) {
            Log.i(
                TAG,
                "audio AAC config rate=${format.sampleRate} channels=${format.channels} " +
                    "csd0=${aacAudioSpecificConfig().toHexString()}",
            )
        }
        val softwareName = if (forceSoftware) findSoftwareDecoderName(mime) else null
        if (forceSoftware && softwareName == null) {
            report("Audio: no software decoder found for $mime on this device; keeping platform decoder")
            return null
        }
        return try {
            MediaCodecStartup.create(
                create = {
                    diagnosticStage = "decoder-create"
                    if (softwareName != null) MediaCodec.createByCodecName(softwareName)
                    else MediaCodec.createDecoderByType(mime)
                },
                configure = { diagnosticStage = "decoder-configure"; it.configure(mediaFormat, null, null, 0) },
                start = { diagnosticStage = "decoder-start"; it.start() },
                release = { it.release() },
            ).also {
                // A vendor name getter or diagnostic callback must not discard a started codec.
                // Use a dedicated API 21+ helper so Dalvik on API 17 does not fail class verification
                // on MediaCodec.getName() (added in API 18) and swallow the ready log.
                runCatching {
                    val name = if (isRealSdkAtLeast(Build.VERSION_CODES.LOLLIPOP)) {
                        codecNameApi21(it)
                    } else {
                        softwareName ?: "platform"
                    }
                    val modeTag = if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) " mode=$aacDecoderMode" else ""
                    Log.i(TAG, "audio decoder configured mime=$mime name=$name$modeTag")
                    report("Audio: decoder ready audioType=${format.audioType} codec=${format.codec} name=$name$modeTag")
                }
            }
        } catch (error: Exception) {
            Log.e(TAG, "audio decoder configuration failed mime=$mime", error)
            reportFailure(error)
            null
        }
    }

    /**
     * Issue #170: some vendor AAC decoders (seen on AutoChips AC822X, Android 4.2.2) accept the
     * stream but emit ~1 PCM frame per output buffer instead of ~1024, so the prebuffer start
     * threshold is never reached, the track never starts, and there is silence with no error
     * anywhere. When the decode yield is pathologically low after several seconds of streaming,
     * swap the platform decoder for the software one, once per renderer. Healthy decoders can
     * never trip this: nominal AAC-LC yield is 1024 frames per input.
     */
    private fun maybeFallbackDegenerateDecoder() {
        if (!running) return
        if (format.codec != AudioCodecKind.AAC_LC) return
        if (softwareAacFallbackDone || playbackStarted) return
        if (inputQueued < DEGENERATE_DECODER_MIN_INPUTS) return
        // Less than 1/16th of the nominal yield.
        if (totalWrittenFrames >= inputQueued * 64L) return
        softwareAacFallbackDone = true
        val inputs = inputQueued
        val frames = totalWrittenFrames
        val replacement = createConfiguredDecoder(MediaFormat.MIMETYPE_AUDIO_AAC, forceSoftware = true)
            ?: return
        val old = codec
        codec = replacement
        runCatching { old?.stop() }
        runCatching { old?.release() }
        // Reset decode-side state; the (correctly configured) AudioTrack is untouched, and the
        // queued packets feed the new decoder from the live stream.
        inputQueued = 0
        inputDropped = 0
        outputBuffers = 0
        totalWrittenFrames = 0
        prebufferBytes = 0
        firstPcmLogged = false
        firstPcmWriteReported = false
        firstInputQueuedLogged = false
        lastDecoderOutputMetadata = null
        decoderOutputReports = 0
        report(
            "Audio: platform AAC decoder degenerate (frames=$frames from inputs=$inputs); " +
                "switched to software decoder",
        )
        Log.i(TAG, "audio AAC decoder fallback to software after degenerate platform output")
    }

    /**
     * Pre-Q mirror of the video path's software-decoder lookup: MediaCodecList(REGULAR_CODECS)
     * is API 21+, so on older releases scan the legacy list for the well-known Google software
     * decoder. Dalvik-safe: isSoftwareOnly is only touched on API 29+.
     */
    private fun findSoftwareDecoderName(mime: String): String? {
        if (isRealSdkAtLeast(Build.VERSION_CODES.Q)) {
            return runCatching {
                MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull {
                    !it.isEncoder && it.isSoftwareOnly && mime in it.supportedTypes
                }?.name
            }.getOrNull()
        }
        if (realSdkInt() >= 16) {
            @Suppress("DEPRECATION")
            return runCatching {
                (0 until MediaCodecList.getCodecCount()).mapNotNull { i ->
                    @Suppress("DEPRECATION")
                    MediaCodecList.getCodecInfoAt(i)
                }.firstOrNull {
                    !it.isEncoder && it.name.startsWith("OMX.google.") && mime in it.supportedTypes
                }?.name
            }.getOrNull()
        }
        return null
    }

    private fun createTrack() {
        diagnosticStage = "track-buffer-size"
        val encoding = AndroidAudioFormat.ENCODING_PCM_16BIT
        val channelMask = if (format.channels >= 2) AndroidAudioFormat.CHANNEL_OUT_STEREO
        else AndroidAudioFormat.CHANNEL_OUT_MONO
        val minBuffer = AudioTrack.getMinBufferSize(format.sampleRate, channelMask, encoding)
        if (minBuffer <= 0) {
            Log.e(TAG, "AudioTrack buffer size unavailable rate=${format.sampleRate} channels=${format.channels}")
            runCatching { report("Audio: track unavailable api=${Build.VERSION.SDK_INT} stage=$diagnosticStage " +
                "audioType=${format.audioType} codec=${format.codec} rate=${format.sampleRate} " +
                "channels=${format.channels} minBufferResult=$minBuffer") }
            return
        }
        val selection = mappedSelection()
        mappedChannel = selection.channel
        val streamOverride = channelOverride(selection.channel)
        var attributes: Any? = if (isRealSdkAtLeast(21)) audioAttributesFor(selection, streamOverride) else null
        trackAttributes = attributes
        val plan = MediaAudioBuffer.plan(selection.channel == AudioChannel.MEDIA,
            format.sampleRate, format.channels, minBuffer, mediaBufferMillis)
        bytesPerSecond = format.sampleRate * frameBytes
        val built: AudioTrack
        var routeLabel: String
        diagnosticStage = "track-build"
        if (streamOverride == 0) {
            attributes = if (isRealSdkAtLeast(21)) audioAttributesFor(selection) else null
            routeLabel = "usage"
            built = if (isRealSdkAtLeast(Build.VERSION_CODES.M)) {
                AudioTrack.Builder()
                    .setAudioAttributes(checkNotNull(attributes) as AudioAttributes)
                    .setAudioFormat(pcmFormat(encoding, channelMask))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(plan.trackBufferBytes)
                    .build()
            } else {
                val preferredStream = streamType()
                routeLabel = "streamType=$preferredStream"
                LegacyAudioFallback.build(
                    createLegacy = {
                        @Suppress("DEPRECATION")
                        AudioTrack(preferredStream, format.sampleRate, channelMask, encoding,
                            plan.trackBufferBytes, AudioTrack.MODE_STREAM)
                    },
                    isInitialized = { it.state == AudioTrack.STATE_INITIALIZED },
                    release = { it.release() },
                    createFallback = {
                        routeLabel = "streamType=$preferredStream(fallback=STREAM_MUSIC)"
                        Log.w(TAG, "streamType=$preferredStream rejected by this ROM; falling back to STREAM_MUSIC")
                        @Suppress("DEPRECATION")
                        AudioTrack(AudioManager.STREAM_MUSIC, format.sampleRate, channelMask, encoding,
                            plan.trackBufferBytes, AudioTrack.MODE_STREAM)
                    },
                )
            }
        } else {
            val streamType = streamOverride
            routeLabel = "streamType=$streamType"
            built = LegacyAudioFallback.build(
                createLegacy = {
                    @Suppress("DEPRECATION")
                    AudioTrack(streamType, format.sampleRate, channelMask, encoding,
                        plan.trackBufferBytes, AudioTrack.MODE_STREAM)
                },
                isInitialized = { it.state == AudioTrack.STATE_INITIALIZED },
                release = { it.release() },
                createFallback = {
                    diagnosticStage = "track-fallback-build"
                    routeLabel = "streamType=$streamType(fallback=usage)"
                    Log.w(TAG, "streamType=$streamType rejected by this ROM; falling back to usage-based track")
                    attributes = if (isRealSdkAtLeast(21)) audioAttributesFor(selection) else null
                    if (isRealSdkAtLeast(Build.VERSION_CODES.M)) {
                        AudioTrack.Builder()
                            .setAudioAttributes(checkNotNull(attributes) as AudioAttributes)
                            .setAudioFormat(pcmFormat(encoding, channelMask))
                            .setTransferMode(AudioTrack.MODE_STREAM)
                            .setBufferSizeInBytes(plan.trackBufferBytes)
                            .build()
                    } else {
                        val fallbackStream = streamType()
                        LegacyAudioFallback.build(
                            createLegacy = {
                                @Suppress("DEPRECATION")
                                AudioTrack(fallbackStream, format.sampleRate, channelMask, encoding,
                                    plan.trackBufferBytes, AudioTrack.MODE_STREAM)
                            },
                            isInitialized = { it.state == AudioTrack.STATE_INITIALIZED },
                            release = { it.release() },
                            createFallback = {
                                Log.w(TAG, "streamType=$fallbackStream rejected by this ROM; falling back to STREAM_MUSIC")
                                @Suppress("DEPRECATION")
                                AudioTrack(AudioManager.STREAM_MUSIC, format.sampleRate, channelMask, encoding,
                                    plan.trackBufferBytes, AudioTrack.MODE_STREAM)
                            },
                        )
                    }
                },
            )
        }
        track = built
        // Port of upstream #797: listen for the call track being routed to the earpiece
        // (some phone-chip head units do this; nobody hears it in a car). API 24+ only,
        // guarded by SDK check to avoid VerifyError on API 17-23.
        if (format.audioType == AndroidMediaSink.TELEPHONY_AUDIO_TYPE &&
            isRealSdkAtLeast(Build.VERSION_CODES.N)) {
            runCatching {
                val listener = android.media.AudioRouting.OnRoutingChangedListener { routing ->
                    val device = routing.routedDevice
                    if (device?.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) {
                        onRoutedToEarpiece?.invoke()
                    }
                }
                built.addOnRoutingChangedListener(listener, Handler(Looper.getMainLooper()))
                routingListener = listener
            }
        }
        diagnosticStage = "track-attributes"
        trackAttributes = if (isRealSdkAtLeast(21)) attributes?.let {
            audioTrackAttributesForFocus(built, it as AudioAttributes)
        } else null
        diagnosticStage = "track-capacity"
        val capacityBytes = if (isRealSdkAtLeast(23)) built.bufferSizeInFrames * frameBytes else plan.trackBufferBytes
        startThresholdBytes = MediaAudioBuffer.startBytesFor(plan.startBytes, capacityBytes, PREBUFFER_WRITE_CHUNK_BYTES)
        val trackMetadata = runCatching {
            "api=${Build.VERSION.SDK_INT} trackState=${built.state} trackRate=${built.sampleRate} " +
                (if (isRealSdkAtLeast(21)) attributeDiagnostic(trackAttributes as? AudioAttributes) else "legacyStream=${streamType()} ") +
                "attributesSource=${if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "track" else "configured"}"
        }.getOrDefault("api=${Build.VERSION.SDK_INT} trackMetadata=unavailable")
        report("Audio: ready audioType=${format.audioType} codec=${format.codec} " +
            "rate=${format.sampleRate} channels=${format.channels} " +
            "route=$routeLabel " +
            "bufferMs=${capacityBytes * 1000L / bytesPerSecond} startMs=${startThresholdBytes * 1000L / bytesPerSecond} " +
            trackMetadata)
        // Issue #88: a near-zero STREAM_MUSIC volume is the most common "packets flow but
        // no sound" cause on head units; surface it loudly while the audio starts.
        audioFocusCoordinator.musicVolumeWarning()?.let { report(it) }
        Log.i(
            TAG,
            "audio track prepared type=${format.payloadType} audioType=${format.audioType} " +
                "codec=${format.codec} " +
                "rate=${format.sampleRate} channels=${format.channels} " +
                "route=$routeLabel " +
                "buffer=${capacityBytes * 1000L / bytesPerSecond}ms start=${startThresholdBytes * 1000L / bytesPerSecond}",
        )
        Log.i(
            TAG,
            "audio route type=${format.payloadType} audioType=${format.audioType} " +
                "mode=${if (advancedAudioChannelMapping) AudioChannelMappingMode.AUTOMOTIVE_BUS else AudioChannelMappingMode.MOBILE_COMPATIBLE} " +
                "channel=${selection.channel} usage=${effectiveUsage(selection)} " +
                "contentType=${effectiveContentType(selection)} " +
                "telephonyViaMusic=$telephonyDownlinkViaMusic " +
                "streamOverride=$streamOverride " +
                "focus=${if (audioFocusEnabled) "on" else "off"}",
        )
    }

    /** 0 uses usage-based routing; 1–20 attempt legacy stream types supported by the head unit. */
    private fun channelOverride(channel: AudioChannel): Int = when (channel) {
        AudioChannel.MEDIA -> mediaChannel
        AudioChannel.NAVIGATION -> navigationChannel
        else -> 0
    }

    /**
     * Issue #343-Q1: with the music-stream experiment on, the call downlink leaves
     * the telephony path on the usage layer too (the legacy stream type is switched
     * in AudioChannelMapper); channel stays PHONE, call mode and mic unchanged.
     */
    private fun effectiveUsage(selection: AudioChannelSelection): Int =
        if (telephonyDownlinkViaMusic && selection.channel == AudioChannel.PHONE) AudioAttributes.USAGE_MEDIA
        else usageFor(selection.channel)

    private fun effectiveContentType(selection: AudioChannelSelection): Int =
        if (telephonyDownlinkViaMusic && selection.channel == AudioChannel.PHONE) AudioAttributes.CONTENT_TYPE_MUSIC
        else contentTypeFor(selection.contentType)

    @RequiresApi(21)
    private fun audioAttributesFor(
        selection: AudioChannelSelection,
        streamOverride: Int,
    ): AudioAttributes {
        if (streamOverride in AudioManager.STREAM_SYSTEM..STREAM_ACCESSIBILITY_COMPAT) {
            // Android accepts only its defined legacy stream IDs here. BYD audio policy can
            // map these standard streams to vehicle outputs; arbitrary channel numbers are
            // not valid AudioAttributes legacy stream types.
            try {
                return AudioAttributes.Builder().setLegacyStreamType(streamOverride).build()
            } catch (error: Exception) {
                Log.w(TAG, "legacy audio stream $streamOverride rejected; keeping usage routing", error)
            }
        }
        return AudioAttributes.Builder()
            .setUsage(effectiveUsage(selection))
            .setContentType(effectiveContentType(selection))
            .build()
    }

    private fun mappedSelection(): AudioChannelSelection {
        val mode = if (advancedAudioChannelMapping) {
            AudioChannelMappingMode.AUTOMOTIVE_BUS
        } else {
            AudioChannelMappingMode.MOBILE_COMPATIBLE
        }
        return AudioChannelMapper.map(
            audioType = format.audioType,
            payloadType = format.payloadType,
            mode = mode,
            navigationStreamType = navigationStreamType,
            telephonyDownlinkViaMusic = telephonyDownlinkViaMusic,
        )
    }

    @RequiresApi(21)
    private fun audioAttributesFor(selection: AudioChannelSelection): AudioAttributes {
        if (selection.channel == AudioChannel.NAVIGATION &&
            selection.streamType in AudioManager.STREAM_VOICE_CALL..STREAM_ACCESSIBILITY_COMPAT) {
            try {
                return AudioAttributes.Builder().setLegacyStreamType(selection.streamType).build()
            } catch (error: Exception) {
                Log.w(TAG, "legacy navigation stream ${selection.streamType} rejected; keeping usage routing", error)
            }
        }
        return AudioAttributes.Builder()
            .setUsage(effectiveUsage(selection))
            .setContentType(effectiveContentType(selection))
            .build()
    }

    @RequiresApi(21)
    private fun attributeDiagnostic(attributes: AudioAttributes?): String =
        "usage=${attributes?.usage} contentType=${attributes?.contentType} "

    /**
     * Shares a sink-level focus request across all active non-navigation renderers.
     * Navigation normally takes no focus so it overlays media without ducking it, but a
     * lone navigation track takes focus so head units that mute output without focus
     * still play guidance (#214); the coordinator drops it again once media/phone starts.
     */
    private fun requestAudioFocus() {
        val channel = mappedChannel ?: return
        val attributes = trackAttributes
        track?.let { audioFocusCoordinator.acquire(it, channel, attributes) }
    }

    private fun abandonAudioFocus() {
        track?.let(audioFocusCoordinator::release)
    }

    @RequiresApi(Build.VERSION_CODES.LOLLIPOP)
    private fun pcmFormat(encoding: Int, channelMask: Int) = AndroidAudioFormat.Builder()
        .setSampleRate(format.sampleRate)
        .setChannelMask(channelMask)
        .setEncoding(encoding)
        .build()

    private fun streamType(): Int {
        val mode = if (advancedAudioChannelMapping) {
            AudioChannelMappingMode.AUTOMOTIVE_BUS
        } else {
            AudioChannelMappingMode.MOBILE_COMPATIBLE
        }
        return AudioChannelMapper.map(
            audioType = format.audioType,
            payloadType = format.payloadType,
            mode = mode,
            navigationStreamType = navigationStreamType,
            telephonyDownlinkViaMusic = telephonyDownlinkViaMusic,
        ).streamType
    }

    private fun aacAudioSpecificConfig(): ByteArray {
        val frequencyIndex = MediaCodecSupport.aacFrequencyIndex(format.sampleRate)
        val value = (AAC_OBJECT_TYPE_LC shl 11) or
            (frequencyIndex shl 7) or
            (format.channels.coerceIn(1, 7) shl 3)
        return byteArrayOf((value ushr 8).toByte(), value.toByte())
    }

    private fun usageFor(channel: AudioChannel): Int = when (channel) {
        AudioChannel.MEDIA -> AudioAttributes.USAGE_MEDIA
        AudioChannel.PHONE -> AudioAttributes.USAGE_VOICE_COMMUNICATION
        AudioChannel.ASSISTANT -> AudioAttributes.USAGE_ASSISTANT
        AudioChannel.NAVIGATION -> AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
    }

    private fun contentTypeFor(contentType: AudioContentType): Int = when (contentType) {
        AudioContentType.MUSIC -> AudioAttributes.CONTENT_TYPE_MUSIC
        AudioContentType.SPEECH -> AudioAttributes.CONTENT_TYPE_SPEECH
    }

    /** Minimal OpusHead CSD for the mono 48 kHz stream CarPlay negotiates. */
    private fun opusHead(): ByteArray {
        val head = ByteArray(19)
        "OpusHead".toByteArray(Charsets.US_ASCII).copyInto(head, 0)
        head[8] = 1
        head[9] = format.channels.toByte()
        head[10] = 0x38
        head[11] = 0x01
        head[12] = format.sampleRate.toByte()
        head[13] = (format.sampleRate ushr 8).toByte()
        head[14] = (format.sampleRate ushr 16).toByte()
        head[15] = (format.sampleRate ushr 24).toByte()
        return head
    }

    private fun opusCodecDelay(): ByteArray =
        java.nio.ByteBuffer.allocate(8)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putLong(OPUS_CODEC_DELAY_NANOS)
            .array()

    private fun opusSeekPreRoll(): ByteArray =
        java.nio.ByteBuffer.allocate(8)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putLong(OPUS_SEEK_PRE_ROLL_NANOS)
            .array()

    private fun handle(packet: AudioPacketQueue.Packet) {
        val rtp = packet.rtp
        val timestampUs = sampleTimestampUs(packet.sample)
        when (format.codec) {
            AudioCodecKind.LPCM -> writePcm(byteSwapS16(rtp.copyOfRange(12, rtp.size)))
            AudioCodecKind.AAC_LC -> {
                val accessUnit = rtp.copyOfRange(12, rtp.size)
                if (accessUnit.isNotEmpty()) {
                    if (!firstAacPayloadLogged) {
                        firstAacPayloadLogged = true
                        Log.i(
                            TAG,
                            "audio AAC access unit bytes=${accessUnit.size}",
                        )
                    }
                    val payload = if (aacDecoderMode == AacDecoderMode.RAW_WITH_CSD0) {
                        accessUnit
                    } else {
                        MediaCodecSupport.adtsFrame(accessUnit, format.sampleRate, format.channels)
                    }
                    feedCodec(payload, timestampUs)
                }
            }
            AudioCodecKind.OPUS -> {
                val accessUnit = rtp.copyOfRange(12, rtp.size)
                if (accessUnit.size < MIN_OPUS_PACKET_BYTES) {
                    shortOpusPackets++
                    if (!firstOpusShortPacketLogged) {
                        firstOpusShortPacketLogged = true
                        Log.i(
                            TAG,
                            "audio Opus skipping short packet bytes=${accessUnit.size}",
                        )
                    }
                    return
                }
                feedCodec(accessUnit, timestampUs)
            }
        }
    }

    private fun sampleTimestampUs(sample: Int): Long =
        (sample.toLong() and 0xffff_ffffL) * 1_000_000L / format.sampleRate

    private fun feedCodec(payload: ByteArray, presentationTimeUs: Long) {
        val codec = codec ?: run {
            // Issue #272: the bundled software decoder bypasses MediaCodec entirely.
            softwareOpusDecoder?.let { decoder ->
                decoder.decode(payload)?.let { pcmBytes ->
                    outputBuffers++
                    writePcm(pcmBytes)
                }
                return
            }
            decoderUnavailablePackets++
            retryDecoderCreateIfDue()
            return
        }
        diagnosticStage = "decoder-input"
        // Upstream #381: while a blocking track write holds this thread, decoded output fills
        // up and the decoder stops taking input. Dropping the packet after one 10 ms wait cut
        // ~21 ms of music every 10-20 s; drain the output and keep waiting instead.
        val index = VideoInputPump.acquire(
            running = { running }, drain = { drainCodec(codec) },
            dequeue = { codec.dequeueInputBuffer(INPUT_TIMEOUT_US) },
        )
        if (index < 0) {
            inputDropped++
            if (inputDropped == 1) {
                Log.w(
                    TAG,
                    "audio decoder input unavailable codec=${format.codec} " +
                        "queued=$inputQueued dropped=$inputDropped",
                )
            }
            return
        }
        @Suppress("DEPRECATION")
        val input = if (isRealSdkAtLeast(Build.VERSION_CODES.LOLLIPOP)) {
            codec.getInputBuffer(index)
        } else {
            codec.inputBuffers[index]
        } ?: return
        input.clear()
        if (payload.size <= input.remaining()) {
            input.put(payload)
            codec.queueInputBuffer(index, 0, payload.size, presentationTimeUs, 0)
            inputQueued++
            if (!firstInputQueuedLogged) {
                firstInputQueuedLogged = true
                Log.i(
                    TAG,
                    "audio decoder first input codec=${format.codec} bytes=${payload.size}",
                )
            }
        } else {
            codec.queueInputBuffer(index, 0, 0, 0, 0)
            inputDropped++
        }
        drainCodec(codec)
    }

    private fun drainCodec(codec: MediaCodec) {
        diagnosticStage = "decoder-output"
        val info = MediaCodec.BufferInfo()
        while (running) {
            diagnosticStage = "decoder-output"
            val index = codec.dequeueOutputBuffer(info, 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    // Vendor metadata inspection must not interrupt otherwise working playback.
                    if (decoderOutputReports < 4) runCatching {
                        val outputFormat = codec.outputFormat
                        val metadata = "rate=${outputFormat.intOrNull(MediaFormat.KEY_SAMPLE_RATE)} " +
                            "channels=${outputFormat.intOrNull(MediaFormat.KEY_CHANNEL_COUNT)} " +
                            "pcmEncoding=${outputFormat.intOrNull(MediaFormat.KEY_PCM_ENCODING)}"
                        if (metadata != lastDecoderOutputMetadata) {
                            lastDecoderOutputMetadata = metadata
                            decoderOutputReports++
                            report("Audio: decoded format audioType=${format.audioType} codec=${format.codec} $metadata")
                        }
                    }
                }
                index >= 0 -> {
                    val size = info.size
                    if (size > 0) {
                        outputBuffers++
                        if (outputBuffers == 1 || outputBuffers % DECODED_BUFFER_LOG_INTERVAL == 0) {
                            Log.i(
                                TAG,
                                "audio decoder output codec=${format.codec} " +
                                    "buffers=$outputBuffers bytes=$size " +
                                    "queued=$inputQueued dropped=$inputDropped",
                            )
                        }
                    }
                    if (size > 0) {
                        @Suppress("DEPRECATION")
                        val output = if (isRealSdkAtLeast(Build.VERSION_CODES.LOLLIPOP)) {
                            codec.getOutputBuffer(index)
                        } else {
                            codec.outputBuffers[index]
                        }
                        if (output != null) {
                            if (size > pcm.size) pcm = ByteArray(size)
                            output.position(info.offset)
                            output.limit(info.offset + size)
                            output.get(pcm, 0, size)
                            writePcm(pcm, 0, size)
                        }
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
                else -> return
            }
        }
    }

    /**
     * Issues #253/#263: scales this stream's PCM16 by the configured percent so the
     * driver can balance navigation against media even when the head unit offers a
     * single volume. Runs once per writePcm call, before the chunked track writes.
     */
    private fun applyStreamGain(data: ByteArray, offset: Int, length: Int) {
        gainRamper.processPcm16(
            data = data,
            offset = offset,
            length = length,
            sampleRate = format.sampleRate.coerceAtLeast(8000),
            channels = pcmChannels,
        )
    }

    private fun writePcm(data: ByteArray, offset: Int = 0, length: Int = data.size) {
        val track = track ?: return
        diagnosticStage = "track-write"
        if (!firstPcmLogged && length > 0) {
            firstPcmLogged = true
            Log.i(
                TAG,
                "audio first PCM type=${format.payloadType} bytes=$length",
            )
        }
        voiceFilter?.process(data, offset, length)
        if (!fadeApplied) {
            applyFadeIn(data, offset, length)
            fadeApplied = true
        }
        applyStreamGain(data, offset, length)
        if (length > 0 && format.sampleRate > 0) {
            onPcmOutput?.invoke(format.sampleRate, pcmChannels, data, offset, length)
        }
        var written = 0
        while (written < length && running) {
            val writeLength = if (playbackStarted) {
                length - written
            } else {
                minOf(length - written, PREBUFFER_WRITE_CHUNK_BYTES)
            }
            val writeStarted = System.nanoTime()
            diagnosticStage = "track-write"
            val count = if (isRealSdkAtLeast(Build.VERSION_CODES.M)) {
                track.write(data, offset + written, writeLength, AudioTrack.WRITE_BLOCKING)
            } else {
                track.write(data, offset + written, writeLength)
            }
            if (count > 0 && !firstPcmWriteReported) {
                firstPcmWriteReported = true
                report("Audio: first PCM write audioType=${format.audioType} bytes=$count api=${Build.VERSION.SDK_INT}")
                if (Build.VERSION.SDK_INT <= 22) {
                    val streamSnapshot = channelOverride(mappedChannel ?: AudioChannel.MEDIA).takeIf { it != 0 } ?: streamType()
                    report("Audio: legacy output state " + audioFocusCoordinator.legacyOutputSnapshot(streamSnapshot))
                }
            }
            maxWriteMs = maxOf(maxWriteMs, (System.nanoTime() - writeStarted) / 1_000_000L)
            if (count < 0) {
                writeErrorsThisWindow++
                lastWriteErrorCode = count
                break
            }
            if (count == 0) {
                zeroWritesThisWindow++
                break
            }
            if (count < writeLength) partialWritesThisWindow++
            // Issue #309: frame counts prove PCM flows but not that it is audible —
            // a phone-side duck stuck at silence looks identical in the stats. Track
            // the window peak so the next report can tell silence from sound.
            pcmPeakThisWindow = maxOf(pcmPeakThisWindow, pcm16Peak(data, offset + written, count))
            written += count
            // Keeps the focus lease alive only while audio is actually flowing.
            audioFocusCoordinator.onPcmRendered()
            // Issue #364: announcement frame activity drives the active-duck
            // experiment; the coordinator ignores media frames and stays
            // inert while the setting is off.
            mappedChannel?.let(audioFocusCoordinator::onAnnouncementFrame)
            val framesWritten = count / frameBytes
            totalWrittenFrames += framesWritten
            writtenFramesThisWindow += framesWritten
            bufferProgress.written(count)
            lastPcmWriteNs = System.nanoTime()
            if (!playbackStarted) {
                prebufferBytes += count
                if (prebufferBytes >= startThresholdBytes) {
                    startPlayback(track)
                    Log.i(TAG, "audio playback started type=${format.payloadType}")
                }
            }
            echoReference?.let { reference ->
                val pending = if (playbackStarted) {
                    totalWrittenFrames - (track.playbackHeadPosition.toLong() and 0xffffffffL)
                } else {
                    null
                }
                reference.append(data, offset + written - count, count, pcmChannels, pending, System.nanoTime())
            }
        }
    }

    private fun startPlayback(track: AudioTrack) {
        diagnosticStage = "track-play"
        underrunsAtPlaybackStart = track.compatUnderruns()
        try {
            track.play()
            playbackStarted = true
        } catch (error: IllegalStateException) {
            Log.w(TAG, "AudioTrack play failed state=${track.state}", error)
        }
    }

    private fun maintainPlaybackBuffer() {
        val track = track ?: return
        if (bufferProgress.shouldRebuffer(mappedChannel == AudioChannel.MEDIA, playbackStarted,
                track.compatUnderruns() > underrunsAtPlaybackStart, queue.isEmpty(), track.playbackHeadPosition)) {
            // The hardware buffer has actually drained. Pause without flushing or discarding PCM,
            // then use the configured start threshold again when music resumes.
            try {
                track.pause()
            } catch (error: IllegalStateException) {
                Log.w(TAG, "AudioTrack pause failed state=${track.state}", error)
            }
            playbackStarted = false
            prebufferBytes = 0
            rebufferCount++
        }
        // A short final burst may never reach the start threshold. Play it after a bounded wait.
        if (!playbackStarted && prebufferBytes > 0 && queue.isEmpty() &&
            System.nanoTime() - lastPcmWriteNs >= BUFFER_TAIL_WAIT_NS) {
            startPlayback(track)
        }
    }

    // Persist counters even during packet starvation, and flush before disconnect releases the track.
    private fun logStatsIfDue(force: Boolean = false) {
        val now = System.nanoTime()
        if (statsWindowStartNs == 0L) statsWindowStartNs = now
        if (!force && now - statsWindowStartNs < STATS_WINDOW_NS) return
        val underruns = track?.compatUnderruns() ?: 0
        val lastRx = lastArrivalNs.get()
        val currentTrack = track
        val playbackHeadFrames = currentTrack?.playbackHeadPosition
            ?.toLong()?.and(0xffff_ffffL)
        val playbackAdvanceFrames = playbackHeadFrames?.let { current ->
            val previous = lastPlaybackHeadFrames
            lastPlaybackHeadFrames = current
            previous?.let { (current - it) and 0xffff_ffffL }
        }
        val queuedFrames = playbackHeadFrames?.let { (totalWrittenFrames - it).coerceAtLeast(0L) }
        val windowRx = packetsReceived.getAndSet(0)
        val line = "audio stats audioType=${format.audioType} channel=$mappedChannel " +
            "routeType=${if (isRealSdkAtLeast(23)) currentTrack?.routedDevice?.type ?: -1 else -1} codec=${format.codec} " +
            "trackState=${currentTrack?.state ?: -1} playState=${currentTrack?.playState ?: -1} " +
            "sampleRate=${currentTrack?.sampleRate ?: format.sampleRate} " +
            "trackBufferFrames=${if (isRealSdkAtLeast(23)) currentTrack?.bufferSizeInFrames ?: -1 else -1} " +
            "rx=$windowRx " +
            "dropped=${queue.takeDroppedCount()} underruns=+${underruns - statsLastUnderruns} queue=${queue.size} " +
            "playing=$playbackStarted maxGapMs=${maxArrivalGapMs.getAndSet(0)} " +
            "sinceRxMs=${if (lastRx == 0L) -1 else (now - lastRx) / 1_000_000L} maxWriteMs=$maxWriteMs " +
            "writtenFrames=$writtenFramesThisWindow pcmPeak=$pcmPeakThisWindow totalWrittenFrames=$totalWrittenFrames " +
            "playbackHeadFrames=${playbackHeadFrames ?: -1} playbackAdvanceFrames=${playbackAdvanceFrames ?: -1} " +
            "estimatedQueuedFrames=${queuedFrames ?: -1} writeErrors=$writeErrorsThisWindow " +
            "lastWriteError=${lastWriteErrorCode ?: "none"} zeroWrites=$zeroWritesThisWindow " +
            "partialWrites=$partialWritesThisWindow " +
            "decoderDroppedTotal=$inputDropped outputBuffersTotal=$outputBuffers rebuffers=$rebufferCount ended=$force"
        Log.i(STATS_TAG, line)
        report(line)
        // IKTCRS: surface sustained receive starvation as its own one-shot
        // event. The per-window stats lines show rx=0, but a flat run of them
        // is easy to miss in a 28k-line report; one explicit line marks when
        // the phone stopped sending while this renderer stayed alive, which
        // separates "iPhone stopped pushing" from "we dropped it". Purely a
        // diagnostic: user-paused silence looks identical, so nothing acts on
        // it. Fires once per starvation episode; re-arms when packets resume.
        if (!force) {
            if (windowRx == 0) {
                zeroRxWindows++
                consecutiveRxWindows = 0
                if (zeroRxWindows == STARVED_WINDOWS) {
                    report(
                        "audio starved audioType=${format.audioType} " +
                            "(no packets for ${STARVED_WINDOWS * (STATS_WINDOW_NS / 1_000_000)}ms " +
                            "while the renderer is alive; informational only; if audio does not resume, try pause/play on phone)",
                    )
                }
            } else {
                zeroRxWindows = 0
                consecutiveRxWindows++
            }
            // IKTCRS §5 R1: recover stalled audio renderers when packets flow (rx > 0 for >=2 windows) but playback does not advance
            if (consecutiveRxWindows >= 2 && zeroRxWindows == 0) {
                val stalled = (playbackAdvanceFrames == 0L && totalWrittenFrames > 0L) ||
                    (currentTrack != null && currentTrack.state == AudioTrack.STATE_INITIALIZED && currentTrack.playState != AudioTrack.PLAYSTATE_PLAYING) ||
                    (currentTrack != null && currentTrack.state != AudioTrack.STATE_INITIALIZED) ||
                    (writeErrorsThisWindow > 0)
                if (stalled) {
                    onStalled?.invoke("stalled-with-packets")
                }
            }
        }
        if (format.codec != AudioCodecKind.LPCM) {
            // Keep this separate: the exported diagnostic recorder caps each line at 700 characters.
            val decoderLine = "Audio: decoder stats audioType=${format.audioType} codec=${format.codec} " +
                "inputQueuedTotal=$inputQueued inputDroppedTotal=$inputDropped " +
                "shortOpusPacketsTotal=$shortOpusPackets decoderUnavailablePacketsTotal=$decoderUnavailablePackets " +
                "outputBuffersTotal=$outputBuffers ended=$force"
            Log.i(STATS_TAG, decoderLine)
            runCatching { report(decoderLine) }
        }
        statsLastUnderruns = underruns
        maxWriteMs = 0L
        writtenFramesThisWindow = 0L
        pcmPeakThisWindow = 0
        writeErrorsThisWindow = 0
        lastWriteErrorCode = null
        zeroWritesThisWindow = 0
        partialWritesThisWindow = 0
        statsWindowStartNs = now
        // Runs on the worker thread once per stats window; see Issue #170.
        diagnosticStage = "decoder-health"
        maybeFallbackDegenerateDecoder()
    }

    private fun reportFailure(error: Throwable) {
        runCatching { report("Audio: renderer failed api=${Build.VERSION.SDK_INT} " +
            "audioType=${format.audioType} codec=${format.codec} stage=$diagnosticStage " +
            MediaFailureSummary.describe(error)) }
    }

    private fun applyFadeIn(data: ByteArray, offset: Int, length: Int) {
        val samples = (length - length % 2) / 2
        val fadeSamples = minOf(samples, maxOf(1, format.sampleRate / 100))
        for (index in 0 until fadeSamples) {
            val position = offset + index * 2
            val sample = (data[position].toInt() and 0xff) or (data[position + 1].toInt() shl 8)
            val scaled = (sample.toLong() * (index + 1) / fadeSamples).toInt()
            data[position] = scaled.toByte()
            data[position + 1] = (scaled shr 8).toByte()
        }
    }

    private fun byteSwapS16(source: ByteArray): ByteArray {
        for (index in 0 until source.size - 1 step 2) {
            val tmp = source[index]
            source[index] = source[index + 1]
            source[index + 1] = tmp
        }
        return source
    }

    @Synchronized
    private fun release() {
        abandonAudioFocus()
        softwareOpusDecoder?.close()
        softwareOpusDecoder = null
        val codec = codec
        this.codec = null
        if (codec != null) {
            try {
                codec.stop()
            } catch (_: Exception) {
                // Best effort.
            }
            try {
                codec.release()
            } catch (_: Exception) {
                // Best effort.
            }
        }
        val track = track
        this.track = null
        if (track != null) {
            // Port of upstream #797: remove the routing listener (API 24+ only).
            if (isRealSdkAtLeast(Build.VERSION_CODES.N)) {
                runCatching {
                    @Suppress("UNCHECKED_CAST")
                    val listener = routingListener as? android.media.AudioRouting.OnRoutingChangedListener
                    if (listener != null) track.removeOnRoutingChangedListener(listener)
                }
            }
            routingListener = null
            try {
                track.pause()
            } catch (_: Exception) {
                // Best effort.
            }
            try {
                track.flush()
            } catch (_: Exception) {
                // Best effort.
            }
            try {
                track.release()
            } catch (_: Exception) {
                // Best effort.
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.LOLLIPOP)
    private fun codecNameApi21(codec: MediaCodec): String = codec.name

    private fun AudioTrack.compatUnderruns(): Int =
        if (isRealSdkAtLeast(Build.VERSION_CODES.N)) underrunCount else 0

    private companion object {
        const val TAG = "xcertplay-usb"
        const val WORKER_STALL_THRESHOLD_NS = 10_000_000_000L
        const val WORKER_STALL_REPORT_INTERVAL_NS = 15_000_000_000L
        // AudioManager.STREAM_ACCESSIBILITY was added in API 26 (value 10). Keep compatibility for API < 26.
        const val STREAM_ACCESSIBILITY_COMPAT = 10
        const val AAC_OBJECT_TYPE_LC = 2
        const val MIN_OPUS_PACKET_BYTES = 1
        const val OPUS_CODEC_DELAY_NANOS = 6_500_000L
        const val OPUS_SEEK_PRE_ROLL_NANOS = 80_000_000L
        const val INPUT_TIMEOUT_US = 10_000L
        const val AUDIO_POLL_MILLIS = 10L
        /** Issue #272: decoder-create recovery budget for one audio stream. */
        const val MAX_DECODER_CREATE_RETRIES = 5
        const val DECODER_CREATE_RETRY_INTERVAL_NANOS = 1_000_000_000L
        const val BUFFER_TAIL_WAIT_NS = 500_000_000L
        const val PREBUFFER_WRITE_CHUNK_BYTES = 2 * 1024
        const val STATS_TAG = "DiPlay-AudioStats"
        const val STATS_WINDOW_NS = 5_000_000_000L
        /** IKTCRS: zero-rx stats windows (3 x 5 s = 15 s) before the one-shot
         * "audio starved" diagnostic line fires. */
        const val STARVED_WINDOWS = 3
        const val DECODED_BUFFER_LOG_INTERVAL = 50
        // Issue #170: inputs before the degenerate-decoder check may fire (~5 s of AAC-LC).
        const val DEGENERATE_DECODER_MIN_INPUTS = 120
    }
}
