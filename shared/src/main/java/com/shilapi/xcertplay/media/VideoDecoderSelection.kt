package com.shilapi.xcertplay.media

import android.os.Build

/**
 * Pure decision behind the video decoder ordering: true when the default AVC decoder is
 * known to hang on dynamic CarPlay streams, so the software decoder must be tried first.
 *
 * Issue #326: OMX.atc.video.decoder.avc on AutoChips AC83xx head units hangs/deadlocks
 * when decoding dynamic bitstreams. AC8317 field report (2026-11-13, Android 4.2.2):
 * OMX.mtk.video.decoder.avc on the same AC83xx hardware shows the identical hang — the
 * tuned configure is rejected, the untuned configure renders one frame, then the decoder
 * stalls with frames arriving but 0 rendered until a keyframe arrives. The MTK branch is
 * scoped to AC83xx hardware (Build.HARDWARE reports an ac83 token) so other MediaTek
 * units keep their working hardware decoder.
 */
internal fun isBrokenHardwareAvcDecoder(decoderName: String?, hardware: String): Boolean {
    if (decoderName == null) return false
    if (decoderName.startsWith("OMX.atc.video.decoder", ignoreCase = true)) return true
    if (!decoderName.startsWith("OMX.mtk.video.decoder", ignoreCase = true)) return false
    return hardware.lowercase(java.util.Locale.US).contains("ac83")
}

/**
 * Pre-Marshmallow AOSP ACodec::setMinBufferSize (API 16..22, Android 4.2..5.1)
 * aborts the process with native SIGABRT (`CHECK(def.nBufferSize >= size)`)
 * whenever `KEY_MAX_INPUT_SIZE` (8 MB in tuned format) exceeds an OMX decoder's
 * hardware input port capacity — observed on HiSilicon K3v2 (`OMX.k3.video.decoder.avc`,
 * issue #324) and Qualcomm MSM8960/APQ8064 (`OMX.qcom.video.decoder.avc` on HTC X920e,
 * Android 5.0.2 / API 21). `KEY_PRIORITY` was also only added in API 23 and
 * `KEY_LOW_LATENCY` in API 30, so tuned configure has no benefit on API <= 22.
 */
internal fun needsNativePortSizing(decoderName: String?, sdkInt: Int): Boolean {
    if (sdkInt <= Build.VERSION_CODES.LOLLIPOP_MR1) return true
    if (decoderName == null) return false
    return decoderName.startsWith("OMX.k3.video.decoder", ignoreCase = true)
}

internal data class VideoDecoderAttempt(val codecName: String?, val tuned: Boolean)

internal fun selectVideoDecoderAttempts(
    defaultBroken: Boolean,
    nativeSizing: Boolean,
    software: String?,
): List<VideoDecoderAttempt> = when {
    defaultBroken && software != null -> {
        val hwFallbacks = if (nativeSizing) {
            listOf(VideoDecoderAttempt(codecName = null, tuned = false))
        } else {
            listOf(
                VideoDecoderAttempt(codecName = null, tuned = true),
                VideoDecoderAttempt(codecName = null, tuned = false),
            )
        }
        listOf(VideoDecoderAttempt(software, tuned = false)) + hwFallbacks
    }
    nativeSizing -> {
        listOf(VideoDecoderAttempt(codecName = null, tuned = false)) +
            software?.let { listOf(VideoDecoderAttempt(it, tuned = false)) }.orEmpty()
    }
    else -> {
        listOf(
            VideoDecoderAttempt(codecName = null, tuned = true),
            VideoDecoderAttempt(codecName = null, tuned = false),
        ) + software?.let { listOf(VideoDecoderAttempt(it, tuned = false)) }.orEmpty()
    }
}
