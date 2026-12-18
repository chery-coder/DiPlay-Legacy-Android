package com.shilapi.xcertplay.media

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.view.Surface
import com.shilapi.xcertplay.airplay.VideoCodec
import com.shilapi.xcertplay.compat.isRealSdkAtLeast
import com.shilapi.xcertplay.compat.realSdkInt
import java.io.Closeable
import java.nio.ByteBuffer

/** Serial MediaCodec video decoder: one worker owns configure and frame feeding. */
internal class VideoDecoder(
    streamType: Int,
    surface: Surface?,
    private val width: Int,
    private val height: Int,
    private val preferSoftwareHevcDecoder: Boolean,
    private val requestKeyFrame: () -> Unit,
    private val report: (String) -> Unit,
    statsLabel: String? = null,
    pacingDelayNanos: Long = 0L,
    /** Called on the worker as its last step, after it has released its codec. */
    private val onExit: (VideoDecoder) -> Unit = {},
) : Closeable {
    private val pacer = FramePacer()
    private val pacingDelay = if (pacingDelayNanos > 0) PacingDelay(pacingDelayNanos) else null
    // Per queued presentation time (decode thread only): when it was queued, and whether it is a paced
    // frame's local time rather than the queue time.
    private val queuedPresentationUs = LongArray(64)
    private val queuedAtNanos = LongArray(64)
    private val queuedPaced = BooleanArray(64)
    // Set on the paced frames queued just before a pause in the iPhone's frames: the decoder releases a
    // frame only once about two more are queued, so they waited for that pause, which no display delay
    // can hide.
    private val queuedBeforePause = BooleanArray(64)
    private val recentPacedSlots = IntArray(PAUSE_HELD_FRAMES) { -1 }
    private var queuedSlot = 0
    // The decoder releases a frame only once later input arrives, so a frame queued before a still-screen
    // gap waits for the next one; such waits are not decode time and are left out of the stats.
    private var lastQueuedNanos = 0L
    private var resumedAtNanos = 0L
    private var lastQueuedLocalNanos = 0L
    private val queue = VideoDecodeQueue()
    @Volatile private var running = true
    @Volatile private var decoder: MediaCodec? = null
    // Issue #315: worker-confined; set only by the ReleaseForReverse /
    // ResumeFromReverse jobs, read by feed/changeSurface/recover on the
    // same worker, so no synchronization is needed.
    private var reverseSuspended = false
    private var outputSurface: Surface? = surface
    private var parking: ParkedSurface? = null
    private var lastConfig: VideoJob.Config? = null
    private var renderedFrameLogged = false
    private var submittedFrameLogged = false
    // API 17 (Android 4.2) decoders often ignore csd-0/csd-1; the first frame
    // must carry SPS/PPS in-band or it fails to decode. Set on configure.
    private var inBandSpsPps: ByteArray? = null
    private var duplicateConfigLogged = false
    private var surfaceInvalidLogged = false
    private var failureReports = 0
    private val referenceChain = VideoReferenceChain()
    private var lastKeyFrameRequestNs = 0L
    private var consecutiveInputWithoutOutput = 0
    private var consecutiveDroppedWithoutKeyFrame = 0
    /** Issue #351: stale frames dropped while the pipeline is still rendering. */
    private var staleFramesDropped = 0
    /** Issue #346: consecutive output stalls; forces a decoder rebuild at threshold. */
    private val stallRebuildTracker = DecoderStallRebuildTracker()
    /** Issue #216: when the current wait for an acceptable keyframe began. */
    private var keyframeWaitStartedNs = 0L
    private var lastOutputRenderedNs = 0L
    private var surfaceAttachedAtNs = 0L
    // The main screen keeps the historical log format; other screens are labelled.
    private val stats = VideoStats(
        statsLabel ?: if (streamType == MAIN_SCREEN_TYPE) "" else " stream=$streamType",
        onWindow = { window ->
            if (streamType == MAIN_SCREEN_TYPE) runCatching { MeasuredDecodeStats.record(window) }
        },
    )
    private val thread = Thread(::run, "carplay-video").apply { isDaemon = true }

    fun start() { thread.start() }

    fun configure(codec: VideoCodec, codecData: ByteArray) {
        queue.offer(VideoJob.Config(codec, codecData))
    }

    fun submit(nalus: ByteArray, senderNanos: Long = 0L, arrivalNanos: Long = 0L) {
        stats.onReceived(nalus.size)
        // Pacing runs on the worker, in queue order: callbacks of a replaced stream may still deliver here.
        queue.offer(VideoJob.Frame(nalus, senderNanos = senderNanos, arrivalNanos = arrivalNanos))
    }

    fun setSurface(surface: Surface?) {
        if (surface != null) {
            queue.discardFrames()
        }
        queue.offer(VideoJob.SurfaceChanged(surface))
    }

    /** Issue #315: legacy reverse strategy — fully release the codec and stop the input pump. */
    fun suspendForReverse() {
        queue.offer(VideoJob.ReleaseForReverse)
    }

    /** Issue #315: legacy reverse strategy — cold-start the codec after the exit delay. */
    fun resumeFromReverse() {
        queue.offer(VideoJob.ResumeFromReverse)
    }

    /** Asks the worker to stop rendering to [surface], parking the codec when [park]. */
    fun requestDetach(surface: Surface, park: Boolean): SurfaceDetachRequest {
        check(Thread.currentThread() !== thread) { "detach from the decoder worker" }
        return SurfaceDetachRequest(surface, park).also { queue.offer(VideoJob.DetachSurface(it)) }
    }

    /** True once [request] is confirmed or the worker has exited; false when [deadlineNanos] passed first. */
    fun awaitDetach(request: SurfaceDetachRequest, deadlineNanos: Long): Boolean =
        request.await(deadlineNanos - System.nanoTime(), workerAlive = thread::isAlive)

    /** True once the worker has exited, so its codec is released. */
    val exited: Boolean get() = !thread.isAlive

    /**
     * After [close], waits until [deadlineNanos] for the worker to release its codec and exit. An
     * interrupt does not end the wait early; it is restored before returning.
     */
    fun awaitExitUntil(deadlineNanos: Long): Boolean {
        var interrupted = false
        try {
            while (thread.isAlive) {
                val leftMillis = (deadlineNanos - System.nanoTime()) / 1_000_000L
                if (leftMillis <= 0) break
                try { thread.join(leftMillis) } catch (_: InterruptedException) { interrupted = true }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
        return !thread.isAlive
    }

    fun refreshPicture() {
        queue.offer(VideoJob.RefreshPicture)
    }

    /** A frame was dropped before it reached this decoder (decrypt queue overflow). */
    fun notifyReferenceLost() {
        queue.offer(VideoJob.ReferenceLost)
    }

    override fun close() {
        running = false
        thread.interrupt()
    }

    private fun run() {
        try {
            while (running) {
                val job = queue.poll(5)
                try {
                    when (job) {
                        is VideoJob.Config -> configureDecoder(job)
                        is VideoJob.Frame -> {
                            if (System.nanoTime() - job.receivedNs > MAX_FRAME_AGE_NS) {
                                // Issue #351: when frames are still rendering, the
                                // decoder is behind but alive — drop just this stale
                                // frame instead of flushing the whole queue and
                                // rebuilding (that loop is what made slow-decode
                                // streams stutter). A genuine stall (nothing
                                // rendered recently) keeps the old path below.
                                if (System.nanoTime() - lastOutputRenderedNs < MIN_OUTPUT_STALL_NS) {
                                    staleFramesDropped++
                                    // IKT54J: the dropped frame may be a reference
                                    // for the frames behind it; feeding those
                                    // anyway decodes them against a missing
                                    // reference and the picture turns into mosaic
                                    // blocks until the next IDR. Hold the chain
                                    // instead: feed() now rejects non-IDR frames
                                    // and requests a keyframe, so the cost is a
                                    // brief freeze on the last good frame rather
                                    // than corrupted output. No flush or rebuild
                                    // happens, so the #351 stutter loop does not
                                    // come back.
                                    referenceChain.onReferenceLost()
                                    if (staleFramesDropped == 1 || staleFramesDropped % 30 == 0) {
                                        report("video stale frame dropped count=$staleFramesDropped (decoder behind; reference held until keyframe)")
                                    }
                                } else {
                                    queue.discardFrames()
                                    recover("video backlog exceeded 800 ms", allowRebuild = false)
                                }
                            } else feed(job.nalus, localTimeOf(job))
                        }
                        is VideoJob.SurfaceChanged -> changeSurface(job.surface)
                        is VideoJob.DetachSurface -> detach(job.request)
                        is VideoJob.ReleaseForReverse -> {
                            queue.discardFrames()
                            releaseDecoder()
                            consecutiveInputWithoutOutput = 0
                            consecutiveDroppedWithoutKeyFrame = 0
                            keyframeWaitStartedNs = 0L
                            referenceChain.reset()
                            reverseSuspended = true
                            report("video: decoder released for reverse (legacy cold start)")
                        }
                        is VideoJob.ResumeFromReverse -> {
                            reverseSuspended = false
                            if (outputSurface != null) {
                                releaseDecoder()
                                lastConfig?.let {
                                    configureDecoder(it)
                                    requestKeyFrameIfDue(force = true)
                                }
                            }
                        }
                        // Once per new surface, so it skips the rate limit an earlier request may still hold.
                        is VideoJob.RefreshPicture -> {
                            lastKeyFrameRequestNs = System.nanoTime()
                            referenceChain.reset()
                            requestKeyFrame()
                        }
                        is VideoJob.Resync -> recover("video queue overflow")
                        // A frame lost upstream broke the reference chain: dependent
                        // frames are rejected from here on, and the loop below keeps
                        // requesting a keyframe until one lands (issue #288).
                        is VideoJob.ReferenceLost -> referenceChain.onReferenceLost()
                        null -> Unit
                    }
                    decoder?.let(::drainOutput)
                    stats.logIfDue()?.let(report)
                    // Issue #315: while suspended for reverse, received frames
                    // are intentionally dropped and 0 are rendered; neither the
                    // degenerate recovery nor the keyframe loop may fire.
                    if (!reverseSuspended) {
                        if (outputSurface != null && stats.shouldRecoverDegeneratePipeline()) {
                            recover("pipeline receiving frames but 0 rendered", allowRebuild = false)
                        } else if (referenceChain.needsKeyFrame && lastConfig != null && outputSurface != null) {
                            requestKeyFrameIfDue()
                        }
                    }
                } catch (error: Exception) {
                    if (running) Log.e(TAG, "video decoder job failed: ${job?.javaClass?.simpleName}", error)
                    if (running) reportFailure("stage=${job?.javaClass?.simpleName ?: "drain"}", error)
                    releaseDecoder()
                    referenceChain.reset()
                    requestKeyFrameIfDue()
                } catch (error: LinkageError) {
                    if (running) reportFailure("stage=${job?.javaClass?.simpleName ?: "drain"}", error)
                    throw error
                }
            }
        } catch (_: InterruptedException) {
            // Worker shut down.
        } finally {
            releaseDecoder()
            // The codec is gone, so nothing renders to any surface or to the parking consumer any more.
            parking?.close()
            parking = null
            queue.drain().forEach { (it as? VideoJob.DetachSurface)?.request?.complete(DetachOutcome.RELEASED) }
            runCatching { onExit(this) }
        }
    }

    private fun configureDecoder(config: VideoJob.Config) {
        val previous = lastConfig
        if (
            decoder != null &&
            previous?.codec == config.codec &&
            previous.codecData.contentEquals(config.codecData)
        ) {
            if (!duplicateConfigLogged) {
                duplicateConfigLogged = true
                Log.i(TAG, "video decoder config unchanged; keeping existing decoder")
            }
            return
        }
        lastConfig = config
        duplicateConfigLogged = false
        releaseDecoder()
        referenceChain.reset()
        val surface = outputSurface ?: return
        if (!surface.isValid()) {
            // IKU53B: after the SurfaceView surface is destroyed (Activity
            // stopped), the worker can still hold the dead surface while
            // frames keep arriving; every rebuild then throws
            // IllegalArgumentException out of native_configure, for every
            // codec, forever. Wait quietly for a live surface instead of
            // hammering the OMX layer. Logged once per episode.
            if (!surfaceInvalidLogged) {
                surfaceInvalidLogged = true
                Log.w(TAG, "video decoder surface invalid; waiting for a live surface")
                report("decoder surface invalid; waiting for a live surface")
            }
            return
        }
        surfaceInvalidLogged = false
        val codec = config.codec
        val codecData = config.codecData
        val mime = if (codec == VideoCodec.H265) MediaFormat.MIMETYPE_VIDEO_HEVC
        else MediaFormat.MIMETYPE_VIDEO_AVC
        val csd = if (codec == VideoCodec.H265) {
            MediaCodecSupport.hevcCodecSpecificData(codecData).takeIf { it.isNotEmpty() }
                ?.let { listOf(it) } ?: emptyList()
        } else {
            val (sps, pps) = MediaCodecSupport.avcParameterSets(codecData)
            listOfNotNull(
                sps.takeIf { it.isNotEmpty() }?.let { START_CODE + it },
                pps.takeIf { it.isNotEmpty() }?.let { START_CODE + it },
            )
        }
        // Some vendor decoders (e.g. MediaTek c2.mtk.avc.decoder) reject the tuned
        // parameters with BAD_VALUE. Fall back to a minimal format, then to software.
        // Issue #326: AutoChips AC83xx chipsets (OMX.atc.video.decoder.avc) deadlock/hang on dynamic CarPlay AVC streams;
        // on those, prioritize the software decoder fallback directly. AC8317 field report
        // (2026-11-13): OMX.mtk.video.decoder.avc on the same AC83xx hardware hangs
        // identically and is covered by the same rule, scoped to ac83 hardware.
        // Issue #324 follow-up: HiSilicon/K3v2 (OMX.k3.video.decoder.avc) is different.
        // Its hardware decoder aborts in ACodec (CHECK(def.nBufferSize >= size)) only
        // when KEY_MAX_INPUT_SIZE forces a port buffer larger than the OMX port's
        // native capacity — and on KitKat it is the ONLY decoder that can decode
        // CarPlay's Main/High CABAC stream (the software decoder is Baseline-only
        // PacketVideo and fails every frame with -2). So for K3 the hardware
        // decoder is used first, with unconstrained native port sizing
        // (tuned = false sets neither KEY_MAX_INPUT_SIZE nor KEY_PRIORITY);
        // software stays only as a last resort if hardware configure throws.
        val defaultBroken = isKnownBrokenHardwareDecoder(mime)
        val nativeSizing = isNativeSizingHardwareDecoder(mime)
        val software = softwareDecoderName(mime)
        // Issue #324: API <= 19 H.264 decoders (such as SoftAVC / OMX.google.h264.decoder on KitKat/JellyBean)
        // or old vendor decoders fail or ignore csd-0/csd-1 without in-band Annex B headers.
        // Prepend SPS/PPS in-band to the first frame (Annex B format).
        inBandSpsPps = if (codec != VideoCodec.H265 && (realSdkInt() <= 19 || defaultBroken)) {
            val (sps, pps) = MediaCodecSupport.avcParameterSets(codecData)
            if (sps.isNotEmpty() && pps.isNotEmpty()) {
                START_CODE + sps + START_CODE + pps
            } else null
        } else null
        val attempts = selectVideoDecoderAttempts(defaultBroken, nativeSizing, software)
        when {
            defaultBroken && software != null ->
                Log.w(TAG, "default hardware decoder for $mime is known broken on this device; prioritizing software decoder: $software")
            nativeSizing ->
                Log.w(TAG, "default hardware decoder for $mime needs native port sizing on this device (api=${realSdkInt()}); trying hardware without forced input size first")
        }
        var next: MediaCodec? = null
        for (attempt in attempts) {
            next = tryConfigure(mime, csd, surface, attempt)
            if (next != null) break
        }
        if (next == null) {
            report("decoder configuration failed mime=$mime size=${width}x$height")
        }
        decoder = next
        renderedFrameLogged = false
        submittedFrameLogged = false
        if (next != null) {
            val decoderName = safeDecoderName(next)
            report("decoder=$decoderName mime=$mime size=${width}x$height")
            Log.i(
                TAG,
                "video decoder configured name=$decoderName mime=$mime size=${width}x$height",
            )
        }
    }

    /** MediaCodec.getName() only exists on API 21+; on older devices it throws NoSuchMethodError. */
    private fun safeDecoderName(codec: MediaCodec): String =
        if (isRealSdkAtLeast(Build.VERSION_CODES.LOLLIPOP)) {
            runCatching { codec.name }.getOrDefault("unknown")
        } else {
            "unknown"
        }

    private fun buildFormat(mime: String, csd: List<ByteArray>, tuned: Boolean): MediaFormat =
        MediaFormat.createVideoFormat(mime, width, height).apply {
            if (tuned) {
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_INPUT_SIZE)
                setInteger(MediaFormat.KEY_PRIORITY, 0)
            }
            csd.forEachIndexed { index, bytes -> setByteBuffer("csd-$index", ByteBuffer.wrap(bytes)) }
        }

    private fun tryConfigure(
        mime: String,
        csd: List<ByteArray>,
        surface: Surface,
        attempt: VideoDecoderAttempt,
    ): MediaCodec? {
        var candidate: MediaCodec? = null
        return try {
            val format = buildFormat(mime, csd, attempt.tuned)
            val codec = attempt.codecName?.let { MediaCodec.createByCodecName(it) } ?: createDecoder(mime)
            candidate = codec
            if (attempt.tuned && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                codec.codecInfo.getCapabilitiesForType(mime).isFeatureSupported("low-latency")) {
                format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            }
            val candidateName = attempt.codecName ?: safeDecoderName(codec)
            report("decoder configuring name=$candidateName tuned=${attempt.tuned} mime=$mime size=${width}x$height")
            codec.configure(format, surface, null, 0)
            codec.start()
            codec
        } catch (error: Exception) {
            runCatching { candidate?.release() }
            reportFailure("stage=configure tuned=${attempt.tuned} mime=$mime", error)
            Log.w(
                TAG,
                "video decoder configure failed name=${attempt.codecName ?: "default"} " +
                    "tuned=${attempt.tuned} mime=$mime size=${width}x$height",
                error,
            )
            null
        }
    }

    private fun isKnownBrokenHardwareDecoder(mime: String): Boolean {
        if (mime != MediaFormat.MIMETYPE_VIDEO_AVC && mime != MediaFormat.MIMETYPE_VIDEO_HEVC) return false
        val defaultDecoder = defaultDecoderName(mime) ?: return false
        return isBrokenHardwareAvcDecoder(defaultDecoder, Build.HARDWARE)
    }

    private fun isNativeSizingHardwareDecoder(mime: String): Boolean {
        val defaultDecoder = if (mime == MediaFormat.MIMETYPE_VIDEO_AVC) defaultDecoderName(mime) else null
        return needsNativePortSizing(defaultDecoder, realSdkInt())
    }

    private fun defaultDecoderName(mime: String): String? {
        if (isRealSdkAtLeast(Build.VERSION_CODES.Q)) {
            return MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull {
                !it.isEncoder && mime in it.supportedTypes
            }?.name
        }
        if (realSdkInt() >= 16) {
            @Suppress("DEPRECATION")
            return (0 until MediaCodecList.getCodecCount()).mapNotNull { i ->
                @Suppress("DEPRECATION")
                MediaCodecList.getCodecInfoAt(i)
            }.firstOrNull {
                !it.isEncoder && mime in it.supportedTypes
            }?.name
        }
        return null
    }

    private fun softwareDecoderName(mime: String): String? {
        if (isRealSdkAtLeast(Build.VERSION_CODES.Q)) {
            return MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull {
                !it.isEncoder && it.isSoftwareOnly && mime in it.supportedTypes
            }?.name
        }
        // Pre-Q (including T3 real API 19): MediaCodecList(REGULAR_CODECS) is API 21+.
        // Use the API 16 getCodecCount/getCodecInfoAt to find the software decoder
        // (OMX.google.*). Without this, a hardware decoder rejection on T3 has no
        // fallback and video fails entirely.
        if (realSdkInt() >= 16) {
            @Suppress("DEPRECATION")
            return (0 until MediaCodecList.getCodecCount()).mapNotNull { i ->
                @Suppress("DEPRECATION")
                MediaCodecList.getCodecInfoAt(i)
            }.firstOrNull {
                !it.isEncoder && it.name.startsWith("OMX.google.") && mime in it.supportedTypes
            }?.name
        }
        return null
    }

    private fun createDecoder(mime: String): MediaCodec {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            mime == MediaFormat.MIMETYPE_VIDEO_HEVC &&
            preferSoftwareHevcDecoder
        ) {
            val software = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull {
                !it.isEncoder && it.isSoftwareOnly && mime in it.supportedTypes
            }
            if (software != null) {
                try {
                    return MediaCodec.createByCodecName(software.name)
                } catch (error: Exception) {
                    Log.w(TAG, "software HEVC decoder unavailable name=${software.name}", error)
                }
            }
        }
        return MediaCodec.createDecoderByType(mime)
    }

    private fun localTimeOf(frame: VideoJob.Frame): Long =
        if (pacingDelay != null && frame.senderNanos > 0 && frame.arrivalNanos > 0) {
            pacer.localTime(frame.senderNanos, frame.arrivalNanos)
        } else 0L

    /** Completes [request] once the codec no longer renders to its surface, whatever happens here. */
    private fun detach(request: SurfaceDetachRequest) {
        var outcome = DetachOutcome.RELEASED
        try {
            outcome = detachAction(outputSurface, request.surface, request.park, decoder != null)
            when (outcome) {
                DetachOutcome.NOT_RENDERING -> Unit
                DetachOutcome.PARKED -> {
                    if (!isRealSdkAtLeast(23)) {
                        outcome = DetachOutcome.RELEASED
                        outputSurface = null
                        releaseDecoder()
                        Log.i(TAG, "video decoder detached (surface parking unsupported on API < 23)")
                    } else {
                        try {
                            val consumer = parking ?: ParkingOutput(width, height).also { parking = it }
                            checkNotNull(decoder).setOutputSurface(consumer.surface)
                            outputSurface = consumer.surface
                            Log.i(TAG, "video decoder parked off screen")
                        } catch (error: Exception) {
                            Log.w(TAG, "video decoder could not park; releasing it", error)
                            outcome = DetachOutcome.RELEASED
                            outputSurface = null
                            releaseDecoder()
                        }
                    }
                }
                DetachOutcome.RELEASED -> {
                    outputSurface = null
                    releaseDecoder()
                    Log.i(TAG, "video decoder detached from surface")
                }
            }
        } catch (error: Exception) {
            outcome = DetachOutcome.RELEASED
            outputSurface = null
            releaseDecoder()
            throw error
        } finally {
            request.complete(outcome)
        }
    }

    private fun changeSurface(surface: Surface?) {
        if (outputSurface === surface) return
        outputSurface = surface
        stats.reset()
        queue.discardFrames()
        consecutiveInputWithoutOutput = 0
        consecutiveDroppedWithoutKeyFrame = 0
        stallRebuildTracker.reset()
        keyframeWaitStartedNs = 0L
        val now = System.nanoTime()
        lastOutputRenderedNs = now
        surfaceAttachedAtNs = now
        if (reverseSuspended) {
            // Issue #315: a surface churn during reverse must only record
            // the new surface; the codec stays released until the delayed
            // cold start (ResumeFromReverse) runs.
            releaseDecoder()
            return
        }
        if (surface == null) {
            releaseDecoder()
            Log.i(TAG, "video decoder detached from surface")
            return
        }
        val codec = decoder
        if (codec != null && isRealSdkAtLeast(Build.VERSION_CODES.M)) {
            try {
                codec.setOutputSurface(surface)
                Log.i(TAG, "video decoder output surface updated")
                referenceChain.reset()
                requestKeyFrameIfDue(force = true)
                return
            } catch (error: Exception) {
                Log.w(TAG, "video decoder output surface update failed; reconfiguring", error)
            }
        }
        releaseDecoder()
        lastConfig?.let {
            configureDecoder(it)
            requestKeyFrameIfDue(force = true)
        }
    }

    private fun feed(nalus: ByteArray, presentNs: Long = 0L) {
        // Issue #315: the input pump is cut while suspended for reverse —
        // frames must be dropped here, not lazily rebuild the codec below.
        if (reverseSuspended) return
        val annexB = MediaCodecSupport.toAnnexB(nalus)
        val config = lastConfig ?: return
        if (outputSurface == null) return
        if (annexB.isEmpty()) { recover("invalid video access unit"); return }
        if (!referenceChain.accepts(annexB, config.codec)) {
            consecutiveDroppedWithoutKeyFrame++
            // Issue #216: keyframe requests repeat while waiting, but if the chain
            // tracker and the phone disagree about the reference state (or every
            // keyframe arrives damaged on a lossy link), well-formed frames can be
            // rejected forever without ever triggering a full reset — the picture
            // froze at shown=0 for minutes while rx stayed healthy. Escalate a
            // long wait to the same full recovery the stall paths use.
            val nowNs = System.nanoTime()
            if (keyframeWaitStartedNs == 0L) keyframeWaitStartedNs = nowNs
            if (nowNs - keyframeWaitStartedNs >= KEYFRAME_WAIT_ESCALATION_NS) {
                recover("keyframe wait exceeded ${KEYFRAME_WAIT_ESCALATION_NS / 1_000_000}ms with $consecutiveDroppedWithoutKeyFrame frames dropped")
                return
            }
            if (consecutiveDroppedWithoutKeyFrame >= 60) {
                // If we've dropped ~2 seconds of frames waiting for keyframe, force-request keyframe immediately
                requestKeyFrameIfDue(force = true)
                consecutiveDroppedWithoutKeyFrame = 0
            } else {
                requestKeyFrameIfDue()
            }
            return
        }
        consecutiveDroppedWithoutKeyFrame = 0
        keyframeWaitStartedNs = 0L
        if (decoder == null) configureDecoder(config)
        val codec = decoder ?: return
        if (!submittedFrameLogged) {
            submittedFrameLogged = true
            Log.i(
                TAG,
                "video decoder first input avcc=${nalus.size} annexB=${annexB.size}",
            )
        }
        // API 17: prepend SPS/PPS in-band to the first frame; old decoders
        // ignore csd-0/csd-1 and fail to decode without it.
        val spsPps = inBandSpsPps
        val frameData = if (spsPps != null) {
            inBandSpsPps = null
            Log.i(TAG, "video decoder prepending SPS/PPS in-band to first frame (${spsPps.size} bytes)")
            spsPps + annexB
        } else annexB
        val index = VideoInputPump.acquire(
            running = { running }, drain = { drainOutput(codec) },
            dequeue = { codec.dequeueInputBuffer(INPUT_TIMEOUT_US) },
        )
        if (index < 0) { recover("video decoder input stalled", allowRebuild = false); return }
        @Suppress("DEPRECATION")
        val input = if (isRealSdkAtLeast(Build.VERSION_CODES.LOLLIPOP)) codec.getInputBuffer(index) else codec.inputBuffers[index]
        checkNotNull(input) { "Decoder input buffer unavailable" }
        input.clear()
        if (frameData.size <= input.remaining()) {
            input.put(frameData)
            // A paced frame carries its local time; MediaCodec returns it with the decoded output.
            val presentationUs = if (presentNs > 0) presentNs / 1000 else System.nanoTime() / 1000
            codec.queueInputBuffer(index, 0, frameData.size, presentationUs, 0)
            val queuedNow = System.nanoTime()
            if (lastQueuedNanos != 0L && queuedNow - lastQueuedNanos > STILL_GAP_NS) resumedAtNanos = queuedNow
            lastQueuedNanos = queuedNow
            queuedPresentationUs[queuedSlot] = presentationUs
            queuedAtNanos[queuedSlot] = queuedNow
            queuedPaced[queuedSlot] = presentNs > 0
            queuedBeforePause[queuedSlot] = false
            if (presentNs > 0) {
                // A gap between consecutive iPhone frame times, not a decoder backlog, marks a pause.
                if (lastQueuedLocalNanos != 0L && presentNs - lastQueuedLocalNanos > SENDER_PAUSE_NS) {
                    recentPacedSlots.forEach { if (it >= 0) queuedBeforePause[it] = true }
                }
                lastQueuedLocalNanos = presentNs
                recentPacedSlots.copyInto(recentPacedSlots, 1, 0, PAUSE_HELD_FRAMES - 1)
                recentPacedSlots[0] = queuedSlot
            }
            queuedSlot = (queuedSlot + 1) % queuedPresentationUs.size
            referenceChain.onQueued()
            consecutiveInputWithoutOutput++
        } else {
            recover("video frame exceeded codec input capacity")
            return
        }
        drainOutput(codec)
        if (consecutiveInputWithoutOutput >= MAX_CONSECUTIVE_INPUT_WITHOUT_OUTPUT) {
            val now = System.nanoTime()
            val elapsedSinceOutputNs = now - lastOutputRenderedNs
            val elapsedSinceSurfaceAttachNs = now - surfaceAttachedAtNs
            // Allow 3.5s warm-up grace period after surface attach to prevent false positives on busy map streams (Issue #315, #320)
            if (elapsedSinceSurfaceAttachNs >= 3_500_000_000L && (lastOutputRenderedNs == 0L || elapsedSinceOutputNs >= MIN_OUTPUT_STALL_NS)) {
                // Issue #346: the first stalls only re-ask for a keyframe (existing
                // behavior); once the tracker counts repeated stalls, force a decoder
                // rebuild even though a keyframe wait is already in progress — on the
                // T3 unit the requested keyframes never unstick the wedged decoder,
                // so the wait never clears and the plain path never rebuilds.
                val forceRebuild = !reverseSuspended && stallRebuildTracker.onStall()
                val reason = "video decoder output stalled: $consecutiveInputWithoutOutput frames queued without output" +
                    if (forceRebuild) " (repeated stalls; forcing decoder rebuild)" else ""
                recover(reason, allowRebuild = false, forceRebuild = forceRebuild)
                return
            }
        }
    }

    private fun recover(reason: String, allowRebuild: Boolean = true, forceRebuild: Boolean = false) {
        // Issue #315: no recovery may resurrect the codec while it is
        // suspended for reverse; the delayed cold start owns the restart.
        if (reverseSuspended) return
        Log.w(TAG, "Video recovery: $reason; waiting for keyframe")
        // Issue #251: while a keyframe wait is already running, rebuilding the
        // decoder races the keyframe's arrival — the rebuild discards the
        // configured codec, an IDR that lands mid-rebuild is wasted, and the
        // wait restarts; on a busy control channel this looped hundreds of
        // times over tens of seconds while frames kept arriving. Only a
        // recovery that does not find a keyframe wait in progress rebuilds;
        // later ones just reset the (already broken) chain and re-ask. A
        // genuinely wedged codec still gets rebuilt once per keyframe cycle:
        // accepting an IDR clears the wait, so the next recovery rebuilds.
        // Queue backlog / frame drops keep the healthy decoder instance and only wait for IDR.
        // Issue #346: a forced rebuild bypasses the keyframe-wait gate: when the
        // decoder is genuinely wedged, the requested keyframes never arrive (or
        // never unstick it), so the wait never clears and the plain path would
        // never rebuild. The stall tracker rate-limits this to one forced rebuild
        // per REBUILD_AFTER_STALLS stalls.
        val rebuild = forceRebuild || (allowRebuild && !referenceChain.needsKeyFrame)
        consecutiveInputWithoutOutput = 0
        consecutiveDroppedWithoutKeyFrame = 0
        keyframeWaitStartedNs = 0L
        lastOutputRenderedNs = System.nanoTime()
        stats.onRecovery()
        report("recovery: $reason; waiting for keyframe")
        // Recreate with codec-specific data: flush can discard CSD before the first output.
        if (rebuild) releaseDecoder()
        referenceChain.reset()
        requestKeyFrameIfDue(force = true)
    }

    private fun requestKeyFrameIfDue(force: Boolean = false) {
        val now = System.nanoTime()
        if (!force && lastKeyFrameRequestNs != 0L && now - lastKeyFrameRequestNs < 1_000_000_000L) return
        lastKeyFrameRequestNs = now
        requestKeyFrame()
    }

    private fun queuedSlotOf(presentationUs: Long): Int =
        queuedPresentationUs.indices.firstOrNull { queuedPresentationUs[it] == presentationUs } ?: -1

    private fun drainOutput(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (running) {
            val index = codec.dequeueOutputBuffer(info, 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> logOutputFormat(codec.outputFormat)
                index >= 0 -> {
                    val render = outputSurface != null
                    // Parked output goes to the offscreen consumer: it keeps the codec's state, but it is
                    // not shown, so it is neither paced nor counted.
                    val shown = render && outputSurface !== parking?.surface
                    val now = System.nanoTime()
                    val slot = queuedSlotOf(info.presentationTimeUs)
                    val queued = if (slot >= 0) queuedAtNanos[slot] else 0L
                    val heldOverGap = queued in 1 until resumedAtNanos
                    if (queued > 0 && !heldOverGap) stats.onDecodeLatency(now - queued)
                    val delay = pacingDelay
                    val paced = shown && delay != null && slot >= 0 && queuedPaced[slot]
                    val localNs = info.presentationTimeUs * 1000
                    val pauseHeld = paced && queuedBeforePause[slot]
                    val targetNs = if (paced && delay != null) {
                        if (!heldOverGap && !pauseHeld) delay.onFrame(now - localNs)
                        stats.onPacingDelay(delay.nanos)
                        localNs + delay.nanos
                    } else 0L
                    if (isRealSdkAtLeast(21) && targetNs - now in 1..MAX_PACING_AHEAD_NS) {
                        codec.releaseOutputBuffer(index, targetNs)
                    } else {
                        if (shown && delay != null && !heldOverGap && !pauseHeld) stats.onLate()
                        codec.releaseOutputBuffer(index, render)
                    }
                    if (shown) {
                        stats.onRendered()
                        consecutiveInputWithoutOutput = 0
                        staleFramesDropped = 0
                        stallRebuildTracker.onOutput()
                        lastOutputRenderedNs = now
                    }
                    if (shown && !renderedFrameLogged) {
                        renderedFrameLogged = true
                        report("first frame rendered")
                        Log.i(TAG, "video decoder rendered first frame bytes=${info.size}")
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
                else -> return
            }
        }
    }

    private fun logOutputFormat(format: MediaFormat) {
        report("output format requested=${width}x${height} " +
            "coded=${format.intOrNull(MediaFormat.KEY_WIDTH)}x${format.intOrNull(MediaFormat.KEY_HEIGHT)} " +
            "crop=${format.intOrNull("crop-left")},${format.intOrNull("crop-top")}," +
            "${format.intOrNull("crop-right")},${format.intOrNull("crop-bottom")} " +
            "stride=${format.intOrNull(MediaFormat.KEY_STRIDE)} slice=${format.intOrNull(MediaFormat.KEY_SLICE_HEIGHT)} " +
            "color=${format.intOrNull(MediaFormat.KEY_COLOR_STANDARD)}/${format.intOrNull(MediaFormat.KEY_COLOR_RANGE)}/${format.intOrNull(MediaFormat.KEY_COLOR_TRANSFER)}")
        Log.i(
            TAG,
            "video decoder output format " +
                "size=${format.intOrNull(MediaFormat.KEY_WIDTH)}x" +
                "${format.intOrNull(MediaFormat.KEY_HEIGHT)} " +
                "stride=${format.intOrNull(MediaFormat.KEY_STRIDE)} " +
                "slice=${format.intOrNull(MediaFormat.KEY_SLICE_HEIGHT)} " +
                "standard=${format.intOrNull(MediaFormat.KEY_COLOR_STANDARD)} " +
                "range=${format.intOrNull(MediaFormat.KEY_COLOR_RANGE)} " +
                "transfer=${format.intOrNull(MediaFormat.KEY_COLOR_TRANSFER)}",
        )
    }

    private fun reportFailure(context: String, error: Throwable) {
        // A bad decoder can fail again on every frame; exported detail stays bounded per worker.
        if (failureReports >= 8) return
        failureReports++
        runCatching { report("decoder failed api=${Build.VERSION.SDK_INT} $context " +
            MediaFailureSummary.describe(error)) }
    }

    @Synchronized
    private fun releaseDecoder() {
        val codec = decoder
        decoder = null
        consecutiveInputWithoutOutput = 0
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
            // This surface is reused by decoder recovery and later sessions. Never call
            // lockCanvas here: its CPU producer stays connected until Surface destruction,
            // preventing MediaCodec from reconnecting. The host owns disconnect UI.
        }
    }

    private companion object {
        const val TAG = "xcertplay-usb"
        const val MAX_INPUT_SIZE = 8 * 1024 * 1024
        const val INPUT_TIMEOUT_US = 10_000L
        const val MAX_FRAME_AGE_NS = 800_000_000L
        // A paced frame more than this ahead is treated as a bad mapping and shown at once.
        const val MAX_PACING_AHEAD_NS = 1_000_000_000L
        // Longer input gaps are a still screen, not decoding work.
        const val STILL_GAP_NS = 500_000_000L
        // Consecutive frames this far apart in iPhone time are a pause in its frames: about four frame
        // intervals at 30 fps.
        const val SENDER_PAUSE_NS = 120_000_000L
        // Frames before a pause that wait for it: the decoder holds about two, sometimes three.
        const val PAUSE_HELD_FRAMES = 3
        const val MAX_CONSECUTIVE_INPUT_WITHOUT_OUTPUT = 30
        const val MIN_OUTPUT_STALL_NS = 1_500_000_000L
        /** Issue #216: a keyframe wait longer than this escalates to a full recovery. */
        const val KEYFRAME_WAIT_ESCALATION_NS = 5_000_000_000L
        val START_CODE = byteArrayOf(0x00, 0x00, 0x00, 0x01)
    }
}
