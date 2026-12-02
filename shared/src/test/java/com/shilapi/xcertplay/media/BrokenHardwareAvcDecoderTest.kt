package com.shilapi.xcertplay.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrokenHardwareAvcDecoderTest {
    @Test fun atcDecoderIsBrokenOnAnyHardware() {
        assertTrue(isBrokenHardwareAvcDecoder("OMX.atc.video.decoder.avc", "autochipsac83xx"))
        assertTrue(isBrokenHardwareAvcDecoder("OMX.atc.video.decoder.hevc", "autochipsac83xx"))
        assertTrue(isBrokenHardwareAvcDecoder("OMX.atc.video.decoder.avc", "something-else"))
        assertFalse(isBrokenHardwareAvcDecoder("OMX.google.hevc.decoder", "autochipsac83xx"))
    }

    @Test fun mtkDecoderIsBrokenOnlyOnAc83xxHardware() {
        assertTrue(isBrokenHardwareAvcDecoder("OMX.mtk.video.decoder.avc", "autochipsac83xx"))
        assertTrue(isBrokenHardwareAvcDecoder("OMX.mtk.video.decoder.avc", "AutoChipsAC83XX"))
        assertFalse(isBrokenHardwareAvcDecoder("OMX.mtk.video.decoder.avc", "mt8227"))
        assertFalse(isBrokenHardwareAvcDecoder("OMX.mtk.video.decoder.avc", "sun8i"))
        assertFalse(isBrokenHardwareAvcDecoder("OMX.mtk.video.decoder.avc", ""))
    }

    @Test fun decoderNameMatchIsCaseInsensitive() {
        assertTrue(isBrokenHardwareAvcDecoder("OMX.MTK.VIDEO.DECODER.AVC", "autochipsac83xx"))
    }

    @Test fun otherDecodersAreNotCovered() {
        assertFalse(isBrokenHardwareAvcDecoder("OMX.google.h264.decoder", "autochipsac83xx"))
        assertFalse(isBrokenHardwareAvcDecoder("c2.mtk.avc.decoder", "autochipsac83xx"))
        assertFalse(isBrokenHardwareAvcDecoder("OMX.k3.video.decoder.avc", "autochipsac83xx"))
        assertFalse(isBrokenHardwareAvcDecoder(null, "autochipsac83xx"))
    }

    @Test fun preMarshmallowDecodersAlwaysUseNativePortSizing() {
        // Android 4.2..5.1 (API 17..22) ACodec::setMinBufferSize aborts with SIGABRT on oversized KEY_MAX_INPUT_SIZE.
        assertTrue(needsNativePortSizing("OMX.qcom.video.decoder.avc", 21))
        assertTrue(needsNativePortSizing("OMX.qcom.video.decoder.avc", 22))
        assertTrue(needsNativePortSizing("OMX.allwinner.video.decoder.avc", 19))
        assertTrue(needsNativePortSizing(null, 17))
    }

    @Test fun marshmallowAndNewerOnlyForceNativePortSizingForK3() {
        assertTrue(needsNativePortSizing("OMX.k3.video.decoder.avc", 23))
        assertFalse(needsNativePortSizing("OMX.qcom.video.decoder.avc", 23))
        assertFalse(needsNativePortSizing("c2.qti.avc.decoder", 30))
        assertFalse(needsNativePortSizing(null, 29))
    }

    @Test fun decoderAttemptOrderSkipsTunedOnPreMarshmallow() {
        // HTC X920e (MSM8960, API 21): untuned hardware first, software fallback, never tuned 8MB input size.
        assertEquals(
            listOf(
                VideoDecoderAttempt(codecName = null, tuned = false),
                VideoDecoderAttempt(codecName = "OMX.google.h264.decoder", tuned = false),
            ),
            selectVideoDecoderAttempts(
                defaultBroken = false,
                nativeSizing = true,
                software = "OMX.google.h264.decoder",
            ),
        )
    }

    @Test fun brokenDecoderOnLegacyApiKeepsSoftwareFirstAndUntunedFallback() {
        assertEquals(
            listOf(
                VideoDecoderAttempt(codecName = "OMX.google.h264.decoder", tuned = false),
                VideoDecoderAttempt(codecName = null, tuned = false),
            ),
            selectVideoDecoderAttempts(
                defaultBroken = true,
                nativeSizing = true,
                software = "OMX.google.h264.decoder",
            ),
        )
    }

    @Test fun modernHardwareTriesTunedThenUntunedThenSoftware() {
        assertEquals(
            listOf(
                VideoDecoderAttempt(codecName = null, tuned = true),
                VideoDecoderAttempt(codecName = null, tuned = false),
                VideoDecoderAttempt(codecName = "c2.android.avc.decoder", tuned = false),
            ),
            selectVideoDecoderAttempts(
                defaultBroken = false,
                nativeSizing = false,
                software = "c2.android.avc.decoder",
            ),
        )
    }
}
